package com.pureframe.exif.data.local

import java.io.EOFException

/**
 * Thrown when an input image exceeds the maximum allowed export size.
 * Used uniformly across [MetadataStripper], [com.pureframe.exif.data.local.stripper.FallbackStripper],
 * and [com.pureframe.exif.ui.screens.share.ShareViewModel] so that callers
 * can surface a consistent user-facing message.
 */
class ImageTooLargeException(message: String = "Image exceeds 200 MB size limit") : Exception(message)

/**
 * Thrown when "Remove GPS Only" cannot prove that it removed every GPS value,
 * for example because the EXIF structure is malformed or unusual. The export
 * fails instead of writing a file that might still contain location data.
 */
class GpsStripUnsafeException(message: String) : Exception(message)

/**
 * Thrown when the independent check of a finished clean copy still finds
 * metadata that the selected strip mode must remove. The copy is discarded.
 */
class ExportVerificationException(message: String) : Exception(message)

/** Thrown when a re-encode still runs out of memory after retrying at a smaller size. */
class NotEnoughMemoryException(message: String = "Not enough memory to convert this image") : Exception(message)

/** Thrown when the source image cannot be opened for reading. */
class SourceUnreadableException(message: String = "Cannot read source image") : Exception(message)

/** Thrown when MediaStore refuses to create or open the clean copy. */
class StorageWriteException(message: String) : Exception(message)

/**
 * Maps export failures to one set of user-facing messages, so the gallery,
 * detail and share flows report the same failure the same way.
 */
object ExportErrors {
    const val TOO_LARGE = "Image exceeds 200 MB size limit"
    const val GPS_UNSAFE = "Can't safely remove only GPS from this image. Use Remove All Metadata."
    const val VERIFICATION = "Export stopped: the clean copy still contained metadata"
    const val UNREADABLE = "Unable to read this image"
    const val STORAGE = "Unable to save to device storage"
    const val CORRUPTED = "Unsupported or corrupted image"
    const val NO_MEMORY = "Not enough memory to convert this image"
    const val ACCESS_DENIED = "Access denied by the sharing app"
    const val GENERIC = "Export failed"

    fun userMessage(error: Throwable?): String = when (error) {
        null -> GENERIC
        is ImageTooLargeException -> TOO_LARGE
        is GpsStripUnsafeException -> GPS_UNSAFE
        is ExportVerificationException -> VERIFICATION
        is SourceUnreadableException -> UNREADABLE
        is NotEnoughMemoryException -> NO_MEMORY
        is StorageWriteException -> STORAGE
        is SecurityException -> ACCESS_DENIED
        is IllegalArgumentException, is IllegalStateException, is EOFException -> CORRUPTED
        else -> GENERIC
    }
}
