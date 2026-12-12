package com.pureframe.exif.data.model

data class ExportLogEntry(
    val id: String,
    val originalName: String,
    val exportedName: String,
    val stripMode: String,
    val timestamp: Long,
    val mimeType: String
) {
    companion object {
        /** Stored [stripMode] values; the history screen maps them to translated labels. */
        const val MODE_ALL = "All Metadata"
        const val MODE_GPS = "GPS Only"
    }
}
