package com.pureframe.exif.data.repository

import android.net.Uri
import com.pureframe.exif.data.local.ExifDataSource
import com.pureframe.exif.data.local.MediaStoreDataSource
import com.pureframe.exif.data.local.MetadataStripper
import com.pureframe.exif.data.local.PreferenceStorage
import com.pureframe.exif.data.local.UriDataSource
import com.pureframe.exif.data.model.DeleteResult
import com.pureframe.exif.data.model.ExifMetadata
import com.pureframe.exif.data.model.ExportLogEntry
import com.pureframe.exif.data.model.ExportResult
import com.pureframe.exif.data.model.Photo
import com.pureframe.exif.data.model.StripMode
import kotlinx.coroutines.CompletableDeferred
import org.mockito.Mockito.mock
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

// In-memory stand-ins for the data sources, shared by the repository and ViewModel tests.
// They are called from several threads at once, like the real ones.

internal fun testPhoto(id: Long, name: String = "photo_$id.jpg", bucketId: String? = "1") = Photo(
    id = id,
    uri = mock(Uri::class.java),
    displayName = name,
    dateAdded = id,
    dateModified = id,
    width = 100,
    height = 100,
    size = 1000L,
    mimeType = "image/jpeg",
    bucketId = bucketId,
    bucketDisplayName = "Camera"
)

internal class FakeMediaStore(@Volatile var photos: List<Photo> = emptyList()) : MediaStoreDataSource {
    @Volatile var error: Exception? = null
    /** Answers for the next delete calls, in order; after that every delete succeeds. */
    val deleteResults = CopyOnWriteArrayList<DeleteResult>()

    /** When set, loading the list waits here until the test lets it go on. */
    @Volatile var loadGate: CompletableDeferred<Unit>? = null

    override suspend fun getPhotos(): List<Photo> {
        loadGate?.await()
        return error?.let { throw it } ?: photos
    }
    override suspend fun getPhotoById(id: Long) = error?.let { throw it } ?: photos.find { it.id == id }
    override suspend fun delete(uris: List<Uri>): DeleteResult {
        error?.let { throw it }
        val result = deleteResults.removeFirstOrNull() ?: DeleteResult.Success(uris.size)
        if (result is DeleteResult.Success) photos = photos.filter { it.uri !in uris }
        return result
    }
}

internal class FakeExif : ExifDataSource {
    val metadata = ConcurrentHashMap<Uri, ExifMetadata>()
    val unreadable: MutableSet<Uri> = ConcurrentHashMap.newKeySet()

    val reads = AtomicInteger()

    override suspend fun getMetadata(uri: Uri): ExifMetadata {
        reads.incrementAndGet()
        if (uri in unreadable) throw IOException("unreadable")
        return metadata[uri] ?: ExifMetadata.EMPTY
    }
    @Volatile var locationAccess = true
    override fun hasLocationAccess() = locationAccess
}

/** Answers for the sharing app; an unknown URI fails like a provider that lost the image. */
internal class FakeUriSource : UriDataSource {
    val answers = ConcurrentHashMap<Uri, () -> Photo>()

    override fun getPhoto(uri: Uri): Photo = answers[uri]?.invoke() ?: throw IOException("gone")
}

internal class FakeStripper : MetadataStripper {
    val failures = ConcurrentHashMap<Long, Exception>()
    val exported = CopyOnWriteArrayList<Pair<Long, StripMode>>()
    /** When set, exports wait here until the test lets them go on. */
    @Volatile var gate: CountDownLatch? = null
    /** Exports of photos with this ID or a higher one wait until they are cancelled. */
    @Volatile var stallFrom = Long.MAX_VALUE
    /** Counts exports that were told to stop while they waited at [gate]. */
    val interrupted = AtomicInteger()
    @Volatile var result = ExportResult(mock(Uri::class.java), "clean.jpg")

    override fun createCleanCopy(photo: Photo, mode: StripMode, outputDir: String): Result<ExportResult> {
        exported += photo.id to mode
        try {
            gate?.await(5, TimeUnit.SECONDS)
            if (photo.id >= stallFrom) Thread.sleep(5_000)
        } catch (e: InterruptedException) {
            interrupted.incrementAndGet()
            return Result.failure(e)
        }
        return failures[photo.id]?.let { Result.failure(it) } ?: Result.success(result)
    }
}

internal class FakePrefs : PreferenceStorage {
    /** When set, reading the strip mode or folder name, or changing a favorite, throws it. */
    @Volatile var error: Exception? = null
    // Slow "all" writes let a later "gps" write overtake them if writes ran in parallel.
    @Volatile var slowAllWrites = false
    @Volatile var selectionWrites = 0
    /** When set, reading the saved selection waits here until the test lets it go on. */
    @Volatile var selectionGate: CountDownLatch? = null

    override var outputDirName = MetadataStripper.DEFAULT_OUTPUT_DIR
        get() = error?.let { throw it } ?: field
    override var defaultStripMode = "all"
        get() = error?.let { throw it } ?: field
        set(v) {
            if (slowAllWrites && v == "all") Thread.sleep(5)
            field = v
        }
    override var sortOrder = "date_added_desc"
    override var galleryViewMode = "photos"
    override var gridSize = "medium"
    override var fallbackQuality = 95
    override var hapticEnabled = true
    override var silentShareEnabled = false
    override var appLockEnabled = false

    private val favorites: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    private val logs = CopyOnWriteArrayList<ExportLogEntry>()
    @Volatile private var selected = emptySet<Long>()

    override fun getFavoriteIds() = favorites.toSet()
    override fun toggleFavorite(id: Long) {
        error?.let { throw it }
        if (!favorites.remove(id)) favorites.add(id)
    }
    override fun isFavorite(id: Long) = id in favorites
    override fun clearFavorites() = favorites.clear()
    override fun getSelectedIds(): Set<Long> {
        selectionGate?.await(5, TimeUnit.SECONDS)
        return selected
    }
    override fun setSelectedIds(ids: Set<Long>) {
        selected = ids
        selectionWrites++
    }
    override fun addExportLog(entry: ExportLogEntry) {
        logs.add(entry)
    }
    override fun getExportLogs() = logs.toList()
    override fun clearExportLogs() = logs.clear()
}
