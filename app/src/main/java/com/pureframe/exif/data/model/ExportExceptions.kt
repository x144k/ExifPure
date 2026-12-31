package com.pureframe.exif.data.model

import androidx.annotation.StringRes
import com.pureframe.exif.R
import java.io.EOFException

/**
 * Thrown when an input image exceeds the maximum allowed export size.
 * Used uniformly across [com.pureframe.exif.data.local.MetadataStripper], [com.pureframe.exif.data.local.stripper.FallbackStripper],
 * and [com.pureframe.exif.data.local.UriDataSource] so that callers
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

/** Thrown when a finished clean copy cannot be read or walked, so nothing about it is known. It is discarded too. */
class ExportUncheckedException(message: String) : Exception(message)

/** Thrown when an export gives up waiting for another image's re-encode. */
class ConverterBusyException(message: String = "Another image is still being converted") : Exception(message)

/** Thrown when an item shared by another app is not an image. */
class NotAnImageException(message: String = "Shared item is not an image") : Exception(message)

/** Thrown when a re-encode still runs out of memory after retrying at a smaller size. */
class NotEnoughMemoryException(message: String = "Not enough memory to convert this image") : Exception(message)

/** Thrown when the source image cannot be opened for reading. */
class SourceUnreadableException(message: String = "Cannot read source image") : Exception(message)

/** Thrown when MediaStore refuses to create or open the clean copy. */
class StorageWriteException(message: String) : Exception(message)

/** Where an export started; it decides which advice an error message gives. */
enum class ExportOrigin {
    /** The photo screen, which has its own strip mode picker. */
    PHOTO,
    /** Gallery batch export; it uses the default mode from Settings. */
    GALLERY,
    /** Another app shared the image in; the default mode from Settings applies here too. */
    SHARE
}

/**
 * Maps export failures to one set of user-facing messages, so the gallery,
 * detail and share flows report the same failure the same way.
 */
object ExportErrors {
    @StringRes
    fun userMessage(error: Throwable?, mode: StripMode, origin: ExportOrigin): Int {
        // Only the photo screen can switch modes on the spot; elsewhere the
        // advice has to point at the default in Settings.
        val canPickMode = origin == ExportOrigin.PHOTO
        return when (error) {
            null -> R.string.export_failed
            is ImageTooLargeException -> R.string.export_error_too_large
            is GpsStripUnsafeException ->
                if (canPickMode) R.string.export_error_gps_unsafe else R.string.export_error_gps_unsafe_default
            // GPS Only keeps EXIF, where a leftover can hide; All Metadata drops it.
            is ExportVerificationException -> when {
                mode != StripMode.GPS_ONLY -> R.string.export_error_verification
                canPickMode -> R.string.export_error_verification_gps
                else -> R.string.export_error_verification_gps_default
            }
            // GPS Only also keeps damaged EXIF that cannot be read back.
            is ExportUncheckedException -> when {
                mode != StripMode.GPS_ONLY -> R.string.export_error_unchecked
                canPickMode -> R.string.export_error_unchecked_gps
                else -> R.string.export_error_unchecked_gps_default
            }
            is ConverterBusyException -> R.string.export_error_busy
            is SourceUnreadableException -> R.string.export_error_unreadable
            is NotEnoughMemoryException -> R.string.export_error_no_memory
            is StorageWriteException -> R.string.export_error_storage
            // Shared images are read through the other app's provider; everything
            // else comes from MediaStore.
            is SecurityException ->
                if (origin == ExportOrigin.SHARE) R.string.export_error_access_share else R.string.export_error_access
            is IllegalArgumentException, is IllegalStateException, is EOFException -> R.string.export_error_corrupted
            else -> R.string.export_failed
        }
    }
}
