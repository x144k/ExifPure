package com.pureframe.exif.data.local

import com.pureframe.exif.data.model.ExportResult
import com.pureframe.exif.data.model.Photo
import com.pureframe.exif.data.model.StripMode

interface MetadataStripper {
    fun createCleanCopy(
        photo: Photo,
        mode: StripMode = StripMode.ALL,
        outputDir: String = DEFAULT_OUTPUT_DIR
    ): Result<ExportResult>

    companion object {
        const val MAX_EXPORT_BYTES = 200L * 1024 * 1024

        /** Folder under Pictures/ that clean copies go to unless the user picks another. */
        const val DEFAULT_OUTPUT_DIR = "EXIFPure/Clean"
    }
}
