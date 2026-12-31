package com.pureframe.exif.data.local

import android.content.ContentResolver
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import com.pureframe.exif.data.model.ImageTooLargeException
import com.pureframe.exif.data.model.NotAnImageException
import com.pureframe.exif.data.model.Photo
import kotlinx.coroutines.CancellationException

class UriDataSourceImpl(private val resolver: ContentResolver) : UriDataSource {

    override fun getPhoto(uri: Uri): Photo {
        val type = resolver.getType(uri)
            ?: throw IllegalArgumentException("Shared item has no type")
        if (!type.startsWith("image/")) throw NotAnImageException()
        var displayName = uri.lastPathSegment ?: "shared_image"
        var mimeType = type
        var size = 0L
        var width = 0
        var height = 0

        val projection = arrayOf(
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT
        )
        try {
            resolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
                        .takeIf { it >= 0 }
                        ?.let { displayName = (cursor.getString(it) ?: displayName).take(255) }
                    cursor.getColumnIndex(MediaStore.Images.Media.MIME_TYPE)
                        .takeIf { it >= 0 }
                        ?.let { cursor.getString(it)?.let { m -> mimeType = m } }
                    cursor.getColumnIndex(MediaStore.Images.Media.SIZE)
                        .takeIf { it >= 0 }
                        ?.let { size = cursor.getLong(it) }
                    cursor.getColumnIndex(MediaStore.Images.Media.WIDTH)
                        .takeIf { it >= 0 }
                        ?.let { width = cursor.getInt(it) }
                    cursor.getColumnIndex(MediaStore.Images.Media.HEIGHT)
                        .takeIf { it >= 0 }
                        ?.let { height = cursor.getInt(it) }
                }
            }
        } catch (e: SecurityException) {
            throw e
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "Primary query failed for image: ${e.javaClass.simpleName}")
        }

        if (displayName == uri.lastPathSegment) {
            try {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                .takeIf { it >= 0 }
                                ?.let { displayName = (cursor.getString(it) ?: displayName).take(255) }
                        }
                    }
            } catch (e: SecurityException) {
                throw e
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "OpenableColumns query failed for image: ${e.javaClass.simpleName}")
            }
        }
        if (size == 0L) {
            try {
                resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            cursor.getColumnIndex(OpenableColumns.SIZE)
                                .takeIf { it >= 0 }
                                ?.let { size = cursor.getLong(it) }
                        }
                    }
            } catch (e: SecurityException) {
                throw e
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Size query failed for image: ${e.javaClass.simpleName}")
            }
        }

        if (size == 0L) {
            try {
                resolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    afd.length.takeIf { it > 0 }?.let { size = it }
                }
            } catch (e: SecurityException) {
                throw e
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "AssetFileDescriptor probe failed for image: ${e.javaClass.simpleName}")
            }
        }

        // Reject unknown or explicitly negative sizes (-1 from some providers).
        if (size < 0L || size > MetadataStripper.MAX_EXPORT_BYTES) {
            throw ImageTooLargeException("Image exceeds 200 MB size limit or size is unknown")
        }

        // BitmapFactory returns -1 for unknown dimensions; treat non-positive
        // values as missing so we attempt a fallback decode.
        if (width <= 0 || height <= 0) {
            try {
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, options)
                }
                width = options.outWidth
                height = options.outHeight
            } catch (e: SecurityException) {
                throw e
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Bounds decode failed for image: ${e.javaClass.simpleName}")
            }
        }

        // If dimensions are still unknown after the fallback decode, reject the
        // image so downstream code does not divide by zero computing aspect ratio.
        if (width <= 0 || height <= 0) {
            throw IllegalArgumentException("Cannot determine image dimensions")
        }

        val nowSec = System.currentTimeMillis() / 1000
        return Photo(
            id = -1L,
            uri = uri,
            displayName = displayName,
            dateAdded = nowSec,
            dateModified = nowSec,
            width = width,
            height = height,
            size = size,
            mimeType = mimeType,
            bucketDisplayName = null,
            bucketId = null
        )
    }

    private companion object {
        const val TAG = "UriDataSource"
    }
}
