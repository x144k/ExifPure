package com.pureframe.exif.data.local

import android.net.Uri
import com.pureframe.exif.data.model.Photo

/** Describes images that other apps share, which have no MediaStore row to read. */
interface UriDataSource {
    /**
     * Asks the sharing app's provider about [uri]. Blocks for as long as that
     * app takes to answer, so callers need their own time limit.
     *
     * @throws com.pureframe.exif.data.model.NotAnImageException if the item is something else.
     */
    fun getPhoto(uri: Uri): Photo
}
