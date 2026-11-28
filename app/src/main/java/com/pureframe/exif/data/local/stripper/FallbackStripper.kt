package com.pureframe.exif.data.local.stripper

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import com.pureframe.exif.data.local.ImageTooLargeException
import com.pureframe.exif.data.local.MetadataStripper
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * Re-encodes formats that cannot be stripped losslessly (HEIF, AVIF, WebP,
 * GIF, BMP and others). A decoded bitmap carries no metadata, so the encoder
 * writes none. The source orientation is applied to the pixels.
 *
 * Limits: images larger than [MAX_BITMAP_DIMENSION] on either side are
 * downsampled to bound memory use, animations keep only their first frame,
 * and HDR gain maps are dropped.
 */
object FallbackStripper {

    const val MAX_BITMAP_DIMENSION = 4096

    /** What the re-encode did, so the UI can tell the user. */
    data class Result(val downscaled: Boolean)

    fun strip(
        contentResolver: ContentResolver,
        uri: Uri,
        output: OutputStream,
        quality: Int = 95,
        format: OutputFormat = OutputFormat.JPEG
    ): Result {
        var downscaled = false
        val temp = File.createTempFile("fallback", ".tmp")
        try {
            contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(temp).use { out ->
                    // Copy with a hard byte limit to prevent DoS from
                    // malicious content providers that lie about size.
                    var copied = 0L
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        if (read == 0) throw IOException("Stream returned zero bytes")
                        copied += read
                        if (copied > MetadataStripper.MAX_EXPORT_BYTES) {
                            throw ImageTooLargeException()
                        }
                        out.write(buffer, 0, read)
                    }
                }
            } ?: throw IllegalArgumentException("Could not read image")

            // Decode bounds and full bitmap from a single stream using mark/reset.
            val bitmap = BufferedInputStream(FileInputStream(temp), DEFAULT_BUFFER_SIZE).use { stream ->
                // Allow the buffer to grow up to 256 KiB so that images with
                // large EXIF headers do not invalidate the mark before reset.
                stream.mark(256 * 1024)

                val boundsOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeStream(stream, null, boundsOptions)

                val width = boundsOptions.outWidth
                val height = boundsOptions.outHeight

                val sampleSize = if (width > 0 && height > 0) {
                    calculateInSampleSize(width, height, MAX_BITMAP_DIMENSION, MAX_BITMAP_DIMENSION)
                } else 1

                stream.reset()

                downscaled = sampleSize > 1
                val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sampleSize }
                BitmapFactory.decodeStream(stream, null, decodeOptions)
            } ?: throw IllegalArgumentException("Could not decode image")

            // Read orientation from the original source and apply it so the
            // exported image matches the visual orientation of the original.
            // If the source becomes unreadable between the temp copy and this
            // read (e.g. user deletion), fall back to no rotation rather than
            // failing the entire export.
            val orientation = try {
                contentResolver.openInputStream(uri)?.use { stream ->
                    val exif = ExifInterface(stream)
                    exif.getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                } ?: ExifInterface.ORIENTATION_NORMAL
            } catch (_: Exception) {
                ExifInterface.ORIENTATION_NORMAL
            }

            val matrix = Matrix().apply {
                when (orientation) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
                    ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
                    ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
                    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
                    ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
                    ExifInterface.ORIENTATION_TRANSPOSE -> {
                        postRotate(90f)
                        postScale(-1f, 1f)
                    }
                    ExifInterface.ORIENTATION_TRANSVERSE -> {
                        postRotate(270f)
                        postScale(-1f, 1f)
                    }
                }
            }

            val rotatedBitmap = if (matrix.isIdentity) {
                bitmap
            } else {
                Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
                    .also { bitmap.recycle() }
            }

            // An HDR gain map would make the encoder write Ultra HDR XMP and a
            // second image. The lossless JPEG path drops gain maps too.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && rotatedBitmap.hasGainmap()) {
                rotatedBitmap.gainmap = null
            }

            val (compressFormat, effectiveQuality) = compressSettings(format, quality)

            // compress() returns false when the output stream fails mid-write
            // (e.g. disk full). Treat this as a fatal error rather than silently
            // producing a truncated file. Recycle in finally so the bitmap is
            // always freed even if the OutputStream throws during compression.
            try {
                if (!rotatedBitmap.compress(compressFormat, effectiveQuality, output)) {
                    throw IOException("Bitmap compression failed")
                }
            } finally {
                // Native bitmap memory is not reclaimed until GC on API < 30.
                // Explicitly recycle to prevent native OOM during batch exports.
                rotatedBitmap.recycle()
            }
        } finally {
            if (!temp.delete()) {
                temp.deleteOnExit()
            }
        }
        return Result(downscaled)
    }

    @Suppress("DEPRECATION")
    private fun compressSettings(format: OutputFormat, quality: Int): Pair<Bitmap.CompressFormat, Int> =
        when (format) {
            OutputFormat.JPEG -> Bitmap.CompressFormat.JPEG to quality
            OutputFormat.PNG -> Bitmap.CompressFormat.PNG to 100
            OutputFormat.WEBP_LOSSY ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY to quality
                else Bitmap.CompressFormat.WEBP to minOf(quality, 99)
            OutputFormat.WEBP_LOSSLESS ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSLESS to 100
                // On API 29 the legacy WEBP format is lossless at quality 100; older
                // versions only offer lossy WebP.
                else Bitmap.CompressFormat.WEBP to 100
        }

    private fun calculateInSampleSize(
        srcWidth: Int, srcHeight: Int,
        reqWidth: Int, reqHeight: Int
    ): Int {
        var inSampleSize = 1
        // Cap inSampleSize before it overflows for pathological inputs.
        while (inSampleSize < Int.MAX_VALUE / 2 &&
            (srcWidth / inSampleSize > reqWidth || srcHeight / inSampleSize > reqHeight)
        ) {
            inSampleSize *= 2
        }
        return inSampleSize
    }
}
