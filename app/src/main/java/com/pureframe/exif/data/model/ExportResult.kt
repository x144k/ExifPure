package com.pureframe.exif.data.model

import android.net.Uri

/**
 * A published clean copy.
 *
 * @property mimeType MIME type of the bytes actually written, which can differ
 *           from the source when the image was re-encoded.
 * @property reencoded True when the image could not be stripped losslessly and
 *           was decoded and encoded again.
 * @property downscaled True when the re-encode also reduced the resolution.
 */
data class ExportResult(
    val uri: Uri,
    val filename: String,
    val mimeType: String = "image/*",
    val reencoded: Boolean = false,
    val downscaled: Boolean = false
)
