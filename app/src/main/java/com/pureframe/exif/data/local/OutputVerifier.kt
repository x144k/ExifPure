package com.pureframe.exif.data.local

import androidx.exifinterface.media.ExifInterface
import com.pureframe.exif.data.local.stripper.MetadataScanner
import com.pureframe.exif.data.local.stripper.OrientationExif
import com.pureframe.exif.data.model.ExportUncheckedException
import com.pureframe.exif.data.model.ExportVerificationException
import com.pureframe.exif.data.model.StripMode
import java.io.File
import java.io.FileInputStream
import java.io.IOException

/**
 * Independent check of a finished clean copy, run before it is published.
 *
 * It reads the file with [ExifInterface] (a different parser from the
 * strippers) and scans the raw bytes for XMP. In "Remove All Metadata" mode it
 * also walks the file's EXIF blocks itself: the only one allowed is the
 * orientation block the strippers write. If the copy still holds data the
 * selected mode must remove, the export fails instead of reporting success.
 */
internal object OutputVerifier {

    private val GPS_TAGS = listOf(
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_ALTITUDE,
        ExifInterface.TAG_GPS_DEST_LATITUDE,
        ExifInterface.TAG_GPS_DEST_LONGITUDE,
        ExifInterface.TAG_GPS_AREA_INFORMATION,
        ExifInterface.TAG_GPS_PROCESSING_METHOD,
        ExifInterface.TAG_GPS_DATESTAMP
    )

    private val IDENTIFYING_TAGS = listOf(
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_DATETIME,
        ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_SOFTWARE,
        ExifInterface.TAG_ARTIST,
        ExifInterface.TAG_COPYRIGHT,
        ExifInterface.TAG_CAMERA_OWNER_NAME,
        ExifInterface.TAG_BODY_SERIAL_NUMBER,
        ExifInterface.TAG_LENS_MODEL,
        ExifInterface.TAG_LENS_SERIAL_NUMBER,
        ExifInterface.TAG_IMAGE_UNIQUE_ID,
        ExifInterface.TAG_USER_COMMENT,
        ExifInterface.TAG_MAKER_NOTE
    )

    private val LOCATION_BLOCK_TAGS = listOf(ExifInterface.TAG_XMP, ExifInterface.TAG_MAKER_NOTE)

    /**
     * @throws ExportVerificationException if forbidden metadata remains in [file].
     * @throws ExportUncheckedException if [file] cannot be read, or in "Remove All Metadata" mode its structure is broken.
     */
    fun verify(file: File, mode: StripMode) {
        val hasXmp = try {
            FileInputStream(file).use { MetadataScanner.containsXmp(it) }
        } catch (_: IOException) {
            throw ExportUncheckedException("Clean copy could not be read for verification")
        }
        if (hasXmp) {
            throw ExportVerificationException("XMP packet found in clean copy")
        }

        val exif = try {
            ExifInterface(file)
        } catch (_: IOException) {
            // ExifInterface handles parse errors itself, so this means the copy
            // could not be read at all, and an unread copy is not a verified one.
            throw ExportUncheckedException("Clean copy could not be read for verification")
        } catch (_: VirtualMachineError) {
            // GPS Only keeps damaged tags, and ExifInterface can run out of memory or stack on them.
            throw ExportUncheckedException("Clean copy could not be read for verification")
        }
        if (exif.latLong != null || GPS_TAGS.any { exif.getAttribute(it) != null }) {
            throw ExportVerificationException("GPS data found in clean copy")
        }
        // Both modes remove these, because they can repeat the location.
        if (LOCATION_BLOCK_TAGS.any { exif.getAttribute(it) != null }) {
            throw ExportVerificationException("XMP or maker note found in clean copy")
        }
        if (mode == StripMode.ALL && IDENTIFYING_TAGS.any { exif.getAttribute(it) != null }) {
            throw ExportVerificationException("EXIF data found in clean copy")
        }
        if (mode == StripMode.ALL) verifyOrientationOnly(file)
    }

    /** ExifInterface cannot list every tag, so the EXIF blocks are compared byte for byte. */
    private fun verifyOrientationOnly(file: File) {
        val blocks = try {
            FileInputStream(file).use { MetadataScanner.exifBlocks(it) }
        } catch (_: IOException) {
            throw ExportUncheckedException("Clean copy could not be read for verification")
        }
        if (blocks.size > 1 || blocks.any { !OrientationExif.isOrientationOnly(it) }) {
            throw ExportVerificationException("EXIF data found in clean copy")
        }
    }
}
