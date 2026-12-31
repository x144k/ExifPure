package com.pureframe.exif.data.local

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import com.pureframe.exif.data.model.ExifMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream

/**
 * Reads EXIF for the inspector.
 *
 * On Android 10 and later, MediaStore redacts photo location unless the app
 * holds ACCESS_MEDIA_LOCATION. When the user has granted that permission,
 * inspection reads the original. Exports read a redacted copy on Android 12+
 * where possible (see [MetadataStripperImpl]), so redaction stays as a second
 * layer of defence.
 */
class ExifDataSourceImpl(private val context: Context) : ExifDataSource {

    private val resolver = context.contentResolver

    override suspend fun getMetadata(uri: Uri): ExifMetadata = withContext(Dispatchers.IO) {
        val original = openOriginalOrNull(uri)
        if (original != null) return@withContext original.use { read(it, locationHidden = false) }

        // Without location access, MediaStore redacts location in this stream on Android 10+.
        // With it, the stream is complete even when the original could not be opened.
        val hidden = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && uri.authority == MediaStore.AUTHORITY &&
            !hasMediaLocationPermission(context)
        resolver.openInputStream(uri)?.use { read(it, hidden) }
            ?: ExifMetadata.EMPTY.copy(locationHidden = hidden)
    }

    /** Opens the unredacted original, or returns null when that is not possible or not permitted. */
    private fun openOriginalOrNull(uri: Uri): InputStream? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || uri.authority != MediaStore.AUTHORITY) return null
        if (!hasMediaLocationPermission(context)) return null
        return try {
            resolver.openInputStream(MediaStore.setRequireOriginal(uri))
        } catch (_: SecurityException) {
            null // The permission can be revoked between the check and the open.
        } catch (_: UnsupportedOperationException) {
            null // Some providers do not support original access.
        }
    }

    private fun read(stream: InputStream, locationHidden: Boolean): ExifMetadata = try {
        parse(ExifInterface(stream), locationHidden)
    } catch (e: VirtualMachineError) {
        // ExifInterface allocates whatever size a tag claims and recurses into every
        // linked IFD, so a damaged photo can exhaust the heap or the stack. Callers
        // already handle IOException.
        throw IOException("EXIF data is damaged", e)
    }

    private fun parse(exif: ExifInterface, locationHidden: Boolean): ExifMetadata {
        val latLong = exif.latLong?.takeIf { it.size == 2 && it.all(Double::isFinite) }
        val altitude = exif.getAttribute(ExifInterface.TAG_GPS_ALTITUDE)
            ?.let { exif.getAltitude(Double.NaN) }
            ?.takeIf { it.isFinite() }
        return ExifMetadata(
            make = exif.getAttribute(ExifInterface.TAG_MAKE),
            model = exif.getAttribute(ExifInterface.TAG_MODEL),
            lens = exif.getAttribute(ExifInterface.TAG_LENS_MODEL),
            dateTimeOriginal = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL),
            exposureTime = exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME),
            fNumber = exif.getAttribute(ExifInterface.TAG_F_NUMBER),
            iso = exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY),
            focalLength = exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH),
            gpsLatitude = exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE),
            gpsLongitude = exif.getAttribute(ExifInterface.TAG_GPS_LONGITUDE),
            gpsAltitude = exif.getAttribute(ExifInterface.TAG_GPS_ALTITUDE),
            imageWidth = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0).takeIf { it > 0 },
            imageLength = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0).takeIf { it > 0 },
            orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED),
            hasExif = exif.getAttribute(ExifInterface.TAG_MAKE) != null ||
                    exif.getAttribute(ExifInterface.TAG_MODEL) != null ||
                    exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) != null ||
                    exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE) != null ||
                    exif.getAttribute(ExifInterface.TAG_GPS_LONGITUDE) != null ||
                    exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME) != null ||
                    exif.getAttribute(ExifInterface.TAG_F_NUMBER) != null ||
                    exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY) != null,
            latitude = latLong?.get(0),
            longitude = latLong?.get(1),
            altitudeMeters = altitude,
            locationHidden = locationHidden
        )
    }

    override fun hasLocationAccess(): Boolean = hasMediaLocationPermission(context)

    companion object {
        /** True when inspection can read unredacted location (always true below Android 10). */
        fun hasMediaLocationPermission(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_MEDIA_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
    }
}
