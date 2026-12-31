package com.pureframe.exif.data.repository

import android.net.Uri
import android.util.Log
import com.pureframe.exif.data.local.EncryptedPreferenceStorage
import com.pureframe.exif.data.local.ExifDataSource
import com.pureframe.exif.data.local.MediaStoreDataSource
import com.pureframe.exif.data.local.MetadataStripper
import com.pureframe.exif.data.local.MetadataStripperImpl
import com.pureframe.exif.data.local.PreferenceStorage
import com.pureframe.exif.data.model.DeleteResult
import com.pureframe.exif.data.model.ExifMetadata
import com.pureframe.exif.data.model.ExportLogEntry
import com.pureframe.exif.data.model.ExportResult
import com.pureframe.exif.data.model.Photo
import com.pureframe.exif.data.model.StripMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.util.UUID

class PhotoRepository(
    private val mediaStore: MediaStoreDataSource,
    private val exif: ExifDataSource,
    private val stripper: MetadataStripper,
    private val prefs: PreferenceStorage
) {
    // Singleton dispatcher so the 4-way concurrency cap is respected across
    // multiple concurrent batchExport calls, not just within one invocation.
    private val exportDispatcher = Dispatchers.IO.limitedParallelism(4)

    // Images from other apps are read through those apps, which can stall for good.
    // They get threads of their own, so a hung app cannot use up the ones above.
    private val sharedExportDispatcher = Dispatchers.IO.limitedParallelism(4)

    // Preference writes run one at a time in the order they were made, so two
    // quick taps on the same setting cannot land out of order.
    private val prefsWriter = Dispatchers.IO.limitedParallelism(1)

    suspend fun getPhotos(): List<Photo> = withContext(Dispatchers.IO) {
        mediaStore.getPhotos()
    }

    suspend fun getPhoto(id: Long): Photo? = withContext(Dispatchers.IO) {
        mediaStore.getPhotoById(id)
    }

    suspend fun getExif(photo: Photo): ExifMetadata = getExif(photo.uri)

    suspend fun getExif(uri: Uri): ExifMetadata = withContext(Dispatchers.IO) {
        exif.getMetadata(uri)
    }

    suspend fun exportClean(photo: Photo, mode: StripMode = StripMode.ALL): Result<ExportResult> =
        export(photo, mode, exportDispatcher)

    /** [exportClean] for an image that another app shared. */
    suspend fun exportShared(photo: Photo, mode: StripMode): Result<ExportResult> =
        export(photo, mode, sharedExportDispatcher)

    // Interruptible, so a cancelled export stops waiting for its turn to convert
    // and does not save a copy nobody is told about.
    private suspend fun export(photo: Photo, mode: StripMode, dispatcher: CoroutineDispatcher): Result<ExportResult> {
        return runInterruptible(dispatcher) { exportAndLog(photo, mode) }
    }

    /** Blocking. Logs right after the copy is saved, so a batch cancelled halfway still lists what it saved. */
    private fun exportAndLog(photo: Photo, mode: StripMode): Result<ExportResult> {
        val result = stripper.createCleanCopy(photo, mode, outputDir = prefs.outputDirName)
        result.getOrNull()?.let { exported ->
            try {
                logExport(photo, exported.filename, mode)
            } catch (e: Exception) {
                // Logging must not crash or break the export Result contract.
                // Re-throw cancellation so callers can clean up properly.
                if (e is CancellationException) throw e
                // The class name only: messages can hold file names.
                Log.w(TAG, "Export logging failed: ${e.javaClass.simpleName}")
            }
        }
        return result
    }

    suspend fun batchExport(photos: List<Photo>, mode: StripMode): List<Result<Uri>> {
        // Process in chunks of 50 so that selecting hundreds of photos does not
        // create an unbounded number of coroutine objects. The exportDispatcher
        // still limits active concurrency to 4 within each chunk.
        val exportResults = photos.chunked(50).flatMap { chunk ->
            coroutineScope {
                chunk.map { photo ->
                    async(exportDispatcher) {
                        try {
                            runInterruptible { exportAndLog(photo, mode) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Result.failure<ExportResult>(e)
                        }
                    }
                }.awaitAll()
            }
        }

        return exportResults.map { it.map { r -> r.uri } }
    }

    // Adding an entry rewrites the whole list, so parallel exports take turns.
    @Synchronized
    private fun logExport(photo: Photo, exportedName: String, mode: StripMode) {
        prefs.addExportLog(ExportLogEntry(
            id = UUID.randomUUID().toString(),
            originalName = photo.displayName,
            exportedName = exportedName,
            stripMode = if (mode == StripMode.ALL) ExportLogEntry.MODE_ALL else ExportLogEntry.MODE_GPS,
            timestamp = System.currentTimeMillis(),
            mimeType = photo.mimeType
        ))
    }

    suspend fun getExportLogs(): List<ExportLogEntry> = withContext(Dispatchers.IO) {
        prefs.getExportLogs()
    }

    suspend fun clearExportLogs() = withContext(Dispatchers.IO) {
        prefs.clearExportLogs()
    }

    suspend fun getFavoriteIds(): Set<Long> = withContext(Dispatchers.IO) {
        prefs.getFavoriteIds()
    }

    suspend fun toggleFavorite(photoId: Long) = withContext(Dispatchers.IO) {
        prefs.toggleFavorite(photoId)
    }

    suspend fun isFavorite(photoId: Long): Boolean = withContext(Dispatchers.IO) {
        prefs.isFavorite(photoId)
    }

    suspend fun getSelectedIds(): Set<Long> = withContext(Dispatchers.IO) {
        prefs.getSelectedIds()
    }

    suspend fun setSelectedIds(ids: Set<Long>) = withContext(Dispatchers.IO) {
        prefs.setSelectedIds(ids)
    }

    suspend fun deletePhotos(photos: List<Photo>): DeleteResult = withContext(Dispatchers.IO) {
        mediaStore.delete(photos.map { it.uri })
    }

    suspend fun deletePhotosByUri(uris: List<Uri>): DeleteResult = withContext(Dispatchers.IO) {
        mediaStore.delete(uris)
    }

    // Typed preference accessors so callers do not bypass the repository.

    /** The saved default mode; anything other than the GPS value means "remove all". */
    suspend fun getDefaultStripMode(): StripMode = withContext(Dispatchers.IO) {
        if (prefs.defaultStripMode == EncryptedPreferenceStorage.STRIP_GPS) StripMode.GPS_ONLY else StripMode.ALL
    }

    suspend fun getHapticEnabled(): Boolean = withContext(Dispatchers.IO) {
        prefs.hapticEnabled
    }

    suspend fun getGalleryViewMode(): String = withContext(Dispatchers.IO) {
        prefs.galleryViewMode
    }

    suspend fun getSortOrder(): String = withContext(Dispatchers.IO) {
        prefs.sortOrder
    }

    suspend fun getGridSize(): String = withContext(Dispatchers.IO) {
        prefs.gridSize
    }

    /** A cheap permission check, so it is fine to call while composing. */
    fun hasLocationAccess(): Boolean = exif.hasLocationAccess()

    // A write that has started finishes even when the screen that made it
    // closes and cancels its scope, so a quick back press cannot drop it.
    private suspend fun write(block: PreferenceStorage.() -> Unit) =
        withContext(NonCancellable + prefsWriter) { prefs.block() }

    suspend fun setSortOrder(order: String) = write { sortOrder = order }

    suspend fun setGalleryViewMode(mode: String) = write { galleryViewMode = mode }

    suspend fun setGridSize(size: String) = write { gridSize = size }

    suspend fun setDefaultStripMode(mode: String) = write { defaultStripMode = mode }

    suspend fun setHapticEnabled(enabled: Boolean) = write { hapticEnabled = enabled }

    suspend fun setSilentShareEnabled(enabled: Boolean) = write { silentShareEnabled = enabled }

    suspend fun setFallbackQuality(quality: Int) = write { fallbackQuality = quality }

    /**
     * Written at once on the caller's thread, unlike the other settings: the screen
     * lock check that turns the lock off resumes MainActivity straight away, and its
     * resume check must already see the new value. apply() keeps the disk write off
     * the main thread.
     */
    fun setAppLockEnabled(enabled: Boolean) {
        prefs.appLockEnabled = enabled
    }

    suspend fun clearFavorites() = write { clearFavorites() }

    /**
     * Saves the export folder; an empty name means the default one. Returns the
     * name saved, or null without saving when export would not use the name as
     * typed (it would quietly fall back to the default folder).
     */
    suspend fun setOutputDirName(name: String): String? {
        val checked = checkOutputDirName(name) ?: return null
        write { outputDirName = checked }
        return checked
    }

    /** The name [setOutputDirName] would save, or null if it would refuse it. */
    fun checkOutputDirName(name: String): String? {
        val trimmed = name.trim().ifEmpty { MetadataStripper.DEFAULT_OUTPUT_DIR }
        return trimmed.takeIf { MetadataStripperImpl.sanitizeOutputDir(it) == it }
    }

    companion object {
        private const val TAG = "PhotoRepository"
    }
}
