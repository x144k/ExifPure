package com.pureframe.exif.data.local.stripper

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.PorterDuff
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import com.pureframe.exif.data.local.MetadataStripper
import com.pureframe.exif.data.model.ConverterBusyException
import com.pureframe.exif.data.model.ImageTooLargeException
import com.pureframe.exif.data.model.NotEnoughMemoryException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.math.roundToInt

/**
 * Re-encodes formats that cannot be stripped losslessly (HEIF, AVIF, WebP,
 * GIF, BMP and others). A decoded bitmap carries no metadata, so the encoder
 * writes none. The source orientation is applied to the pixels.
 *
 * Limits: images larger than [MAX_BITMAP_DIMENSION] on either side are
 * scaled down to fit it, animations keep only their first frame, HDR gain
 * maps are dropped, and transparency is lost in JPEG copies.
 */
object FallbackStripper {

    const val MAX_BITMAP_DIMENSION = 4096

    /**
     * Most pixels decoded before the final scale (about 134 MB at 4 bytes each).
     * Decoders only sample by powers of two, so without this headroom a 4097 px
     * image would have to be halved to 2048 px. Images just past the budget are
     * still halved (a 5800 px square comes out at 2900 px).
     */
    private const val DECODE_PIXEL_BUDGET = 2L * MAX_BITMAP_DIMENSION * MAX_BITMAP_DIMENSION

    private const val MAX_SAMPLE_SIZE = 1 shl 20

    /** Prefix of the temp copy of the original; [com.pureframe.exif.ExifPureApplication] removes stale ones. */
    const val TEMP_PREFIX = "fallback"

    /**
     * One re-encode at a time. Each can hold a few hundred MB of bitmaps, and
     * batch export runs several exports in parallel. The wait is limited, so a
     * decoder that never returns cannot hold up every later export, and it ends
     * when the export is cancelled.
     */
    private val renderLock = ReentrantLock(true)

    private const val RENDER_WAIT_SECONDS = 90L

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
        val temp = File.createTempFile(TEMP_PREFIX, ".tmp")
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

            // Decode the bounds and the bitmap from the file in two passes. A single
            // stream with mark/reset does not work: the WebP decoder reads the whole
            // stream just to find the size, which invalidates the mark.
            val boundsOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(temp.path, boundsOptions)

            val width = boundsOptions.outWidth
            val height = boundsOptions.outHeight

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
            } catch (_: IOException) {
                ExifInterface.ORIENTATION_NORMAL
            } catch (_: RuntimeException) {
                // Refused second open or a parser bug; orientation is not worth failing for.
                ExifInterface.ORIENTATION_NORMAL
            } catch (_: VirtualMachineError) {
                // Damaged EXIF can make ExifInterface run out of memory or stack.
                ExifInterface.ORIENTATION_NORMAL
            }

            if (!renderLock.tryLock(RENDER_WAIT_SECONDS, TimeUnit.SECONDS)) throw ConverterBusyException()
            try {
                val rotatedBitmap = renderWithRetry(temp.path, width, height, orientation)
                downscaled = width > 0 && height > 0 &&
                    maxOf(rotatedBitmap.width, rotatedBitmap.height) < maxOf(width, height)

                // An HDR gain map would make the encoder write Ultra HDR XMP and a
                // second image. The lossless JPEG path drops gain maps too.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && rotatedBitmap.hasGainmap()) {
                    rotatedBitmap.gainmap = null
                }

                val (compressFormat, effectiveQuality) = compressSettings(format, quality)

                // JPEG has no alpha channel, and the encoder turns transparent pixels
                // black. render() always returns a mutable bitmap, so paint white
                // behind the image in place instead of allocating another copy.
                // Only decoders that read alpha get here: AVIF on 14+, HEIC on 16+
                // (earlier versions decode HEIF as opaque).
                if (compressFormat == Bitmap.CompressFormat.JPEG && rotatedBitmap.hasAlpha()) {
                    Canvas(rotatedBitmap).drawColor(Color.WHITE, PorterDuff.Mode.DST_OVER)
                }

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
                renderLock.unlock()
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

    /**
     * Renders at the sharpest size that fits in memory, then retries once at a
     * smaller size. Below Android 8 bitmaps live on the small Java heap, so those
     * versions start at the plain power-of-two fit.
     */
    private fun renderWithRetry(path: String, width: Int, height: Int, orientation: Int): Bitmap {
        val first = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            sampleSizeFor(width, height)
        } else {
            fitSampleSize(width, height)
        }
        try {
            return render(path, first, orientation)
        } catch (_: OutOfMemoryError) {
            // Fall through to the smaller decode.
        } catch (e: IllegalArgumentException) {
            // From Android 8 a decode that cannot get memory returns null instead of
            // throwing. Without known bounds the file is unreadable, so give up.
            if (width <= 0 || height <= 0) throw e
        }
        return try {
            render(path, retrySampleSize(width, height, first), orientation)
        } catch (_: OutOfMemoryError) {
            throw NotEnoughMemoryException()
        }
    }

    /**
     * Decodes [path] at [sampleSize], then applies [orientation] and, when the
     * result is still larger than [MAX_BITMAP_DIMENSION], scales it to fit, all
     * in one transform so only one extra bitmap is allocated. The result is
     * mutable: either the decode itself or a new bitmap from createBitmap.
     */
    private fun render(path: String, sampleSize: Int, orientation: Int): Bitmap {
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inMutable = true
        }
        val bitmap = BitmapFactory.decodeFile(path, options)
            ?: throw IllegalArgumentException("Could not decode image")
        val matrix = orientationMatrix(orientation)
        // The scale applies after the turn.
        val (w, h) = uprightSize(bitmap.width, bitmap.height, orientation)
        val (fitW, fitH) = fitSize(w, h)
        if (fitW != w || fitH != h) matrix.postScale(fitW.toFloat() / w, fitH.toFloat() / h)
        if (matrix.isIdentity) return bitmap
        return try {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        } finally {
            bitmap.recycle()
        }
    }

    private fun orientationMatrix(orientation: Int) = Matrix().apply {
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

    /** Size once [orientation] is applied: 5 to 8 turn the image a quarter turn, which swaps the sides. */
    internal fun uprightSize(width: Int, height: Int, orientation: Int): Pair<Int, Int> =
        if (orientation in ExifInterface.ORIENTATION_TRANSPOSE..ExifInterface.ORIENTATION_ROTATE_270) height to width
        else width to height

    /**
     * Size with the longer side brought down to [MAX_BITMAP_DIMENSION], or the
     * input size if it already fits. A very thin image keeps at least one pixel
     * on its short side, so it stretches slightly instead of vanishing.
     */
    internal fun fitSize(width: Int, height: Int): Pair<Int, Int> {
        val longSide = maxOf(width, height)
        if (longSide <= MAX_BITMAP_DIMENSION) return width to height
        val scale = MAX_BITMAP_DIMENSION.toDouble() / longSide
        fun fit(side: Int) = if (side == longSide) MAX_BITMAP_DIMENSION else maxOf(1, (side * scale).roundToInt())
        return fit(width) to fit(height)
    }

    /**
     * Smallest power-of-two sample size whose decode stays within
     * [DECODE_PIXEL_BUDGET]. The decode may still be larger than
     * [MAX_BITMAP_DIMENSION]; [render] scales it down the rest of the way.
     */
    internal fun sampleSizeFor(width: Int, height: Int): Int {
        if (width <= 0 || height <= 0) return 1
        var sample = 1
        // Cap the sample size before it overflows for pathological inputs.
        while (sample < MAX_SAMPLE_SIZE &&
            (width / sample).toLong() * (height / sample) > DECODE_PIXEL_BUDGET
        ) {
            sample *= 2
        }
        return sample
    }

    /**
     * The smallest power-of-two sample size that alone fits
     * [MAX_BITMAP_DIMENSION]. Used before Android 8 and for the retry.
     */
    internal fun fitSampleSize(width: Int, height: Int): Int {
        if (width <= 0 || height <= 0) return 1
        var sample = 1
        while (sample < MAX_SAMPLE_SIZE &&
            (width / sample > MAX_BITMAP_DIMENSION || height / sample > MAX_BITMAP_DIMENSION)
        ) {
            sample *= 2
        }
        return sample
    }

    /** Sample size after [first] ran out of memory: at most half as large on each side, and within the limit. */
    internal fun retrySampleSize(width: Int, height: Int, first: Int): Int =
        maxOf(fitSampleSize(width, height), first * 2)
}
