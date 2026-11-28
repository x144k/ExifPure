package com.pureframe.exif.data.model

/**
 * EXIF summary shown by the inspector.
 *
 * @property gpsLatitude Raw GPS latitude as stored (rationals), or null.
 * @property latitude Decimal latitude (negative = south), or null when absent or invalid.
 * @property longitude Decimal longitude (negative = west), or null when absent or invalid.
 * @property altitudeMeters GPS altitude in metres, or null.
 * @property locationHidden True when Android may have redacted location from
 *           the bytes the app read, because the user has not granted
 *           ACCESS_MEDIA_LOCATION. A null location then means "unknown", not "none".
 */
data class ExifMetadata(
    val make: String?,
    val model: String?,
    val lens: String?,
    val dateTimeOriginal: String?,
    val exposureTime: String?,
    val fNumber: String?,
    val iso: String?,
    val focalLength: String?,
    val gpsLatitude: String?,
    val gpsLongitude: String?,
    val gpsAltitude: String?,
    val imageWidth: Int?,
    val imageLength: Int?,
    val orientation: Int?,
    val hasExif: Boolean,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val altitudeMeters: Double? = null,
    val locationHidden: Boolean = false
) {
    /** True when the file holds a usable GPS position. */
    val hasLocation: Boolean get() = latitude != null && longitude != null

    companion object {
        val EMPTY = ExifMetadata(
            null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, false
        )
    }
}
