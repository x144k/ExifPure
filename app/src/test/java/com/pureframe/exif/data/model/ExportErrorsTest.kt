package com.pureframe.exif.data.model

import com.pureframe.exif.R
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.EOFException
import java.io.IOException

class ExportErrorsTest {

    private fun message(error: Throwable?, mode: StripMode = StripMode.ALL, origin: ExportOrigin = ExportOrigin.PHOTO) =
        ExportErrors.userMessage(error, mode, origin)

    @Test
    fun gpsUnsafe_photoScreen_pointsToPicker() {
        assertEquals(R.string.export_error_gps_unsafe, message(GpsStripUnsafeException("x"), StripMode.GPS_ONLY))
    }

    @Test
    fun gpsUnsafe_galleryAndShare_pointToSettings() {
        for (origin in listOf(ExportOrigin.GALLERY, ExportOrigin.SHARE)) {
            assertEquals(
                R.string.export_error_gps_unsafe_default,
                message(GpsStripUnsafeException("x"), StripMode.GPS_ONLY, origin)
            )
        }
    }

    @Test
    fun verification_allMetadata_noAdvice() {
        for (origin in ExportOrigin.entries) {
            assertEquals(R.string.export_error_verification, message(ExportVerificationException("x"), origin = origin))
        }
    }

    @Test
    fun unchecked_gpsOnly_suggestsAllMetadata() {
        val error = ExportUncheckedException("x")
        assertEquals(R.string.export_error_unchecked, message(error))
        assertEquals(R.string.export_error_unchecked_gps, message(error, StripMode.GPS_ONLY))
        assertEquals(R.string.export_error_unchecked_gps_default, message(error, StripMode.GPS_ONLY, ExportOrigin.SHARE))
    }

    @Test
    fun verification_gpsOnly_suggestsAllMetadata() {
        val error = ExportVerificationException("x")
        assertEquals(R.string.export_error_verification_gps, message(error, StripMode.GPS_ONLY))
        assertEquals(
            R.string.export_error_verification_gps_default,
            message(error, StripMode.GPS_ONLY, ExportOrigin.GALLERY)
        )
        assertEquals(
            R.string.export_error_verification_gps_default,
            message(error, StripMode.GPS_ONLY, ExportOrigin.SHARE)
        )
    }

    @Test
    fun accessDenied_namesSharingAppOnlyForShares() {
        assertEquals(R.string.export_error_access_share, message(SecurityException(), origin = ExportOrigin.SHARE))
        assertEquals(R.string.export_error_access, message(SecurityException(), origin = ExportOrigin.GALLERY))
        assertEquals(R.string.export_error_access, message(SecurityException()))
    }

    @Test
    fun otherErrors_sameEverywhere() {
        val cases = mapOf(
            ImageTooLargeException() to R.string.export_error_too_large,
            SourceUnreadableException() to R.string.export_error_unreadable,
            NotEnoughMemoryException() to R.string.export_error_no_memory,
            StorageWriteException("x") to R.string.export_error_storage,
            IllegalArgumentException() to R.string.export_error_corrupted,
            IllegalStateException() to R.string.export_error_corrupted,
            EOFException() to R.string.export_error_corrupted,
            IOException() to R.string.export_failed,
        )
        for ((error, expected) in cases) {
            for (origin in ExportOrigin.entries) {
                assertEquals(error.javaClass.simpleName, expected, message(error, StripMode.GPS_ONLY, origin))
            }
        }
        assertEquals(R.string.export_failed, message(null))
    }
}
