package com.pureframe.exif.data.local

import android.net.Uri
import com.pureframe.exif.data.model.ExifMetadata

/**
 * Reads EXIF metadata from an image [Uri].
 */
interface ExifDataSource {
    suspend fun getMetadata(uri: Uri): ExifMetadata

    /** True when [getMetadata] can see real location; Android 10+ hides it without permission. */
    fun hasLocationAccess(): Boolean
}
