package com.pureframe.exif.data.local

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.pureframe.exif.data.local.stripper.FallbackStripper
import com.pureframe.exif.data.local.stripper.ImageFormat
import com.pureframe.exif.data.local.stripper.ImageFormatSniffer
import com.pureframe.exif.data.local.stripper.JpegStripper
import com.pureframe.exif.data.local.stripper.OutputFormat
import com.pureframe.exif.data.local.stripper.PngStripper
import com.pureframe.exif.data.model.ExportResult
import com.pureframe.exif.data.model.ImageTooLargeException
import com.pureframe.exif.data.model.Photo
import com.pureframe.exif.data.model.SourceUnreadableException
import com.pureframe.exif.data.model.StorageWriteException
import com.pureframe.exif.data.model.StripMode
import com.pureframe.exif.util.FilenameGenerator
import kotlinx.coroutines.CancellationException
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

class MetadataStripperImpl(
    private val context: Context,
    private val prefs: PreferenceStorage
) : MetadataStripper {

    private val resolver: ContentResolver = context.contentResolver

    /**
     * Creates a clean copy of [photo] with metadata stripped according to [mode].
     *
     * The format is detected from the file signature, not from the declared
     * MIME type. JPEG and PNG are stripped losslessly; other formats are
     * re-encoded. The finished file is verified by [OutputVerifier] before it
     * is published to MediaStore, and it is saved under the MIME type and
     * extension of the bytes actually written.
     *
     * **Dispatcher contract:** This function performs blocking I/O and must be
     * called from a coroutine running on [Dispatchers.IO] (or an equivalent
     * I/O dispatcher). Callers are responsible for dispatching; this method
     * does **not** wrap itself in [withContext] so that concurrency limits
     * imposed by the caller (e.g. [Dispatchers.IO.limitedParallelism]) are
     * respected rather than silently bypassed.
     */
    override fun createCleanCopy(
        photo: Photo,
        mode: StripMode,
        outputDir: String
    ): Result<ExportResult> {
        val safeDir = sanitizeOutputDir(outputDir)

        var insertedUri: Uri? = null
        var success = false

        return try {
            val temp = File.createTempFile(TEMP_PREFIX, ".tmp")
            try {
                val source = redactedSource(photo.uri)
                // A photo deleted since the gallery loaded is "unreadable", not a generic failure.
                val opened = try {
                    resolver.openInputStream(source)
                } catch (_: FileNotFoundException) {
                    null
                }
                val written = opened?.use { stream ->
                    val input = BufferedInputStream(
                        LimitedInputStream(stream, MetadataStripper.MAX_EXPORT_BYTES),
                        64 * 1024
                    )
                    val header = peek(input, ImageFormatSniffer.HEADER_SIZE)
                    FileOutputStream(temp).use { out -> writeClean(source, input, header, out, mode) }
                } ?: throw SourceUnreadableException()

                // Fail before anything is published if forbidden metadata remains.
                OutputVerifier.verify(temp, mode)

                val extension = OutputFormat.extensionFor(
                    written.format,
                    photo.displayName.substringAfterLast(".", "")
                )
                val randomName = FilenameGenerator.generate(extension)

                val relativePath = "${Environment.DIRECTORY_PICTURES}/$safeDir"
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, randomName)
                    put(MediaStore.Images.Media.MIME_TYPE, written.format.mimeType)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    } else {
                        // Before Android 10, MediaStore ignores the name above and saves
                        // everything as Pictures/<time>.jpg unless it is given a path. It
                        // creates the file itself, but not the folder.
                        @Suppress("DEPRECATION")
                        val pictures = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
                        val dir = File(pictures, safeDir)
                        dir.mkdirs()
                        @Suppress("DEPRECATION")
                        put(MediaStore.Images.Media.DATA, File(dir, randomName).path)
                    }
                }

                val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                } else MediaStore.Images.Media.EXTERNAL_CONTENT_URI

                val uri = resolver.insert(collection, values)
                    ?: throw StorageWriteException("MediaStore insert failed")
                insertedUri = uri

                val output = resolver.openOutputStream(uri)
                    ?: throw StorageWriteException("Cannot write to MediaStore")

                output.use { out ->
                    FileInputStream(temp).use { it.copyTo(out) }
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    values.clear()
                    values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                }

                // Cancelled meanwhile, for example because the share screen stopped
                // waiting and reported a failure. The cleanup below removes the copy.
                if (Thread.currentThread().isInterrupted) throw InterruptedException()

                success = true
                Result.success(
                    ExportResult(
                        uri = uri,
                        filename = randomName,
                        mimeType = written.format.mimeType,
                        reencoded = written.reencoded,
                        downscaled = written.downscaled
                    )
                )
            } finally {
                val orphan = insertedUri
                if (!success && orphan != null) {
                    try {
                        resolver.delete(orphan, null, null)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Log.w(TAG, "Failed to delete orphan MediaStore entry: ${e.javaClass.simpleName}")
                    }
                }
                if (!temp.delete()) {
                    temp.deleteOnExit()
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Result.failure(e)
        }
    }

    private data class Written(val format: OutputFormat, val reencoded: Boolean, val downscaled: Boolean)

    private fun writeClean(
        source: Uri,
        input: BufferedInputStream,
        header: ByteArray,
        out: FileOutputStream,
        mode: StripMode
    ): Written = when (val format = ImageFormatSniffer.detect(header)) {
        ImageFormat.JPEG -> {
            JpegStripper.strip(input, out, mode)
            Written(OutputFormat.JPEG, reencoded = false, downscaled = false)
        }
        ImageFormat.PNG -> {
            PngStripper.strip(input, out, mode)
            Written(OutputFormat.PNG, reencoded = false, downscaled = false)
        }
        else -> {
            // Re-encoding writes no metadata at all, in either mode.
            val lossless = format == ImageFormat.WEBP &&
                ImageFormatSniffer.isLosslessWebp(peek(input, ImageFormatSniffer.WEBP_SCAN_SIZE))
            val target = OutputFormat.forFallback(format, lossless)
            val result = FallbackStripper.strip(resolver, source, out, prefs.fallbackQuality, target)
            Written(target, reencoded = true, downscaled = result.downscaled)
        }
    }

    /**
     * Once the user allows location access for the inspector, MediaStore stops
     * redacting location in plain reads. Exports then read a redacted copy, so
     * the strippers never see real coordinates. Redacted URIs exist from
     * Android 12 and only for MediaStore items; anything else is read as is.
     */
    private fun redactedSource(uri: Uri): Uri {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || uri.authority != MediaStore.AUTHORITY) return uri
        // Without location access, plain reads are already redacted.
        if (!ExifDataSourceImpl.hasMediaLocationPermission(context)) return uri
        return try {
            val redacted = MediaStore.getRedactedUri(resolver, uri) ?: return uri
            // A share grant covers only the original URI, so without broad photo
            // access the redacted copy may not open even though the original does.
            val readable = resolver.openFileDescriptor(redacted, "r")?.use { true } ?: false
            if (readable) redacted else uri
        } catch (e: Exception) {
            // Only this extra layer is lost; the strippers still remove location.
            Log.w(TAG, "Redacted read unavailable: ${e.javaClass.simpleName}")
            uri
        }
    }

    /** Reads up to [count] leading bytes and rewinds [input]. */
    private fun peek(input: BufferedInputStream, count: Int): ByteArray {
        input.mark(count)
        val buf = ByteArray(count)
        var n = 0
        while (n < count) {
            val r = input.read(buf, n, count - n)
            if (r <= 0) break
            n += r
        }
        input.reset()
        return buf.copyOf(n)
    }

    companion object {
        private val SAFE_DIR_PATTERN = Regex("^[a-zA-Z0-9._ -]+")
        private const val TAG = "MetadataStripper"

        /** Prefix of export temp files; [com.pureframe.exif.ExifPureApplication] removes stale ones. */
        const val TEMP_PREFIX = "clean"

        /**
         * Removes copies that a killed process left half-written. They stay hidden
         * from every other app, and Android itself only clears them after a week.
         * Only rows created before [cutoffMs] go, so a running export is not touched.
         */
        fun deleteStalePendingCopies(context: Context, cutoffMs: Long) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
            val resolver = context.contentResolver
            val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val projection = arrayOf(MediaStore.Images.Media._ID)
            val selection = "${MediaStore.Images.Media.IS_PENDING} = 1 AND " +
                "${MediaStore.Images.Media.OWNER_PACKAGE_NAME} = ? AND ${MediaStore.Images.Media.DATE_ADDED} < ?"
            val args = arrayOf(context.packageName, (cutoffMs / 1000).toString())
            try {
                val cursor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val query = Bundle().apply {
                        putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                        putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
                        putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_ONLY)
                    }
                    resolver.query(collection, projection, query, null)
                } else {
                    @Suppress("DEPRECATION")
                    resolver.query(MediaStore.setIncludePending(collection), projection, selection, args, null)
                }
                cursor?.use {
                    while (it.moveToNext()) {
                        resolver.delete(ContentUris.withAppendedId(collection, it.getLong(0)), null, null)
                    }
                }
            } catch (e: RuntimeException) {
                Log.w(TAG, "Failed to remove unfinished copies: ${e.javaClass.simpleName}")
            }
        }

        fun sanitizeOutputDir(dir: String): String {
            val trimmed = dir.trim()
            if (trimmed.isEmpty()) return MetadataStripper.DEFAULT_OUTPUT_DIR
            if (trimmed.startsWith("/")) return MetadataStripper.DEFAULT_OUTPUT_DIR
            if (trimmed.contains("\\")) return MetadataStripper.DEFAULT_OUTPUT_DIR

            val parts = trimmed.split("/")
            if (parts.any { it.isEmpty() }) return MetadataStripper.DEFAULT_OUTPUT_DIR
            if (parts.any { it == "." || it == ".." }) return MetadataStripper.DEFAULT_OUTPUT_DIR
            if (parts.any { !SAFE_DIR_PATTERN.matches(it) }) return MetadataStripper.DEFAULT_OUTPUT_DIR

            return trimmed
        }
    }

    internal class LimitedInputStream(
        private val wrapped: InputStream,
        private val maxBytes: Long
    ) : InputStream() {
        private var bytesRead = 0L

        override fun read(): Int {
            if (bytesRead >= maxBytes) throw ImageTooLargeException()
            val b = wrapped.read()
            if (b != -1) bytesRead++
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val remaining = maxBytes - bytesRead
            if (remaining <= 0) throw ImageTooLargeException()
            val toRead = len.coerceAtMost(remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            if (toRead == 0) return 0
            val read = wrapped.read(b, off, toRead)
            if (read == -1) return -1
            if (read == 0) throw IOException("Stream returned zero bytes")
            if (read > 0) bytesRead += read
            return read
        }

        override fun available(): Int {
            val remaining = (maxBytes - bytesRead).coerceAtLeast(0)
            return wrapped.available().coerceAtMost(
                remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            )
        }

        override fun skip(n: Long): Long {
            val toSkip = n.coerceAtMost(maxBytes - bytesRead).coerceAtLeast(0)
            if (toSkip == 0L && n > 0) {
                throw ImageTooLargeException()
            }
            if (toSkip == 0L) return 0L
            val skipped = wrapped.skip(toSkip)
            if (skipped < 0) throw IOException("Invalid skip return from underlying stream")
            bytesRead += skipped
            return skipped
        }

        override fun close() = wrapped.close()
    }
}
