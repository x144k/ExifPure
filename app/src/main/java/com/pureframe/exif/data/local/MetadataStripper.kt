package com.pureframe.exif.data.local

import android.net.Uri
import com.pureframe.exif.data.model.Photo
import com.pureframe.exif.data.model.StripMode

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

interface MetadataStripper {
    fun createCleanCopy(
        photo: Photo,
        mode: StripMode = StripMode.ALL,
        outputDir: String = "EXIFPure/Clean"
    ): Result<ExportResult>

    companion object {
        const val MAX_EXPORT_BYTES = 200L * 1024 * 1024
    }
}
