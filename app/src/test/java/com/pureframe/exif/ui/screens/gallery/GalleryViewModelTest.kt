package com.pureframe.exif.ui.screens.gallery

import android.app.Activity
import android.app.PendingIntent
import androidx.lifecycle.SavedStateHandle
import com.pureframe.exif.R
import com.pureframe.exif.data.model.DeleteResult
import com.pureframe.exif.data.model.ExifMetadata
import com.pureframe.exif.data.model.GpsStripUnsafeException
import com.pureframe.exif.data.model.StripMode
import com.pureframe.exif.data.repository.FakeExif
import com.pureframe.exif.data.repository.FakeMediaStore
import com.pureframe.exif.data.repository.FakePrefs
import com.pureframe.exif.data.repository.FakeStripper
import com.pureframe.exif.data.repository.PhotoRepository
import com.pureframe.exif.data.repository.testPhoto
import com.pureframe.exif.ui.UiText
import com.pureframe.exif.ui.screens.onMain
import com.pureframe.exif.ui.screens.waitUntil
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import java.io.IOException
import java.util.concurrent.CountDownLatch

class GalleryViewModelTest {

    private val photos = listOf(testPhoto(1, "b.jpg"), testPhoto(2, "a.jpg", "2"), testPhoto(3, "c.jpg", null))
    private val mediaStore = FakeMediaStore(photos)
    private val exif = FakeExif()
    private val stripper = FakeStripper()
    private val prefs = FakePrefs()
    private val state = SavedStateHandle()

    private val withGps = ExifMetadata.EMPTY.copy(hasExif = true, latitude = 12.0, longitude = 65.0)

    private fun viewModel(state: SavedStateHandle = this.state) =
        onMain { GalleryViewModel(PhotoRepository(mediaStore, exif, stripper, prefs), state) }

    /** A gallery that finished loading. Selection is read last and then saved back once. */
    private fun loaded(state: SavedStateHandle = this.state): GalleryViewModel {
        val savedBefore = prefs.selectionWrites
        return viewModel(state).also { vm ->
            waitUntil("the photos and the selection") {
                vm.photos.value == mediaStore.photos && !vm.isLoading.value && prefs.selectionWrites > savedBefore
            }
        }
    }

    private fun GalleryViewModel.waitForShown(vararg ids: Long) =
        waitUntil("photos ${ids.toList()}") { displayedPhotos.value.map { it.id } == ids.toList() }

    private fun GalleryViewModel.waitForResult(): UiText? {
        waitUntil("a result") { batchResult.value != null && !isBusy.value }
        return batchResult.value
    }

    // Selection

    @Test
    fun selection_lifecycle() {
        val vm = loaded()
        vm.enterSelectionMode(1)
        waitUntil("selection mode") { vm.isSelectionMode.value }
        vm.toggleSelection(2)
        assertEquals(setOf(1L, 2L), vm.selectedIds.value)
        waitUntil("the selection to be saved") { prefs.getSelectedIds() == setOf(1L, 2L) }

        vm.toggleSelection(1)
        vm.toggleSelection(2)
        waitUntil("selection mode to end") { !vm.isSelectionMode.value }
        waitUntil("the empty selection to be saved") { prefs.getSelectedIds().isEmpty() }
    }

    @Test
    fun selection_restoredAfterRestart() {
        prefs.setSelectedIds(setOf(1, 3))
        val vm = loaded()
        assertEquals(setOf(1L, 3L), vm.selectedIds.value)
    }

    /** Holds the saved selection back until the photos are on screen and [then] has run. */
    private fun restoredLate(saved: Set<Long>, then: (GalleryViewModel) -> Unit = {}): GalleryViewModel {
        prefs.setSelectedIds(saved)
        val gate = CountDownLatch(1)
        prefs.selectionGate = gate
        val writes = prefs.selectionWrites
        val vm = viewModel()
        waitUntil("the photos") { vm.photos.value == photos && !vm.isLoading.value }
        then(vm)
        gate.countDown()
        waitUntil("the selection") { prefs.selectionWrites > writes }
        return vm
    }

    @Test
    fun selection_restoredLate_dropsDeletedPhotos() {
        assertEquals(setOf(1L), restoredLate(saved = setOf(1, 99)).selectedIds.value)
    }

    @Test
    fun selection_restoredLate_keepsNewChoice() {
        val vm = restoredLate(saved = setOf(1)) { it.enterSelectionMode(2) }
        assertEquals(setOf(2L), vm.selectedIds.value)
    }

    @Test
    fun refresh_dropsSelectionOfDeletedPhotos() {
        val vm = loaded()
        vm.enterSelectionMode(1)
        vm.toggleSelection(2)
        mediaStore.photos = photos.drop(1)
        vm.refresh()
        waitUntil("the selection") { vm.selectedIds.value == setOf(2L) }
    }

    @Test
    fun selection_survivesRevokedPhotoAccess() {
        // Android restarts the app when access goes away, and then returns no photos.
        prefs.setSelectedIds(setOf(1, 2))
        mediaStore.photos = emptyList()
        val vm = loaded()
        // Loads after the selection is back, whichever of the two came first at the start.
        onMain { vm.refresh() }
        waitUntil("the empty list") { !vm.isLoading.value }
        assertEquals(setOf(1L, 2L), vm.selectedIds.value)
        assertEquals(setOf(1L, 2L), prefs.getSelectedIds())
        assertFalse(vm.isSelectionMode.value)

        mediaStore.photos = photos.drop(1)
        vm.refresh()
        waitUntil("the selection") { vm.isSelectionMode.value && vm.selectedIds.value == setOf(2L) }
    }

    // Batch export

    @Test
    fun batchExport_sharesAndClearsSelection() {
        val vm = loaded()
        vm.enterSelectionMode(1)
        vm.toggleSelection(3)
        vm.batchExportAndShare(StripMode.GPS_ONLY)

        assertEquals(UiText.Plural(R.plurals.gallery_exported_count, 2), vm.waitForResult())
        assertEquals(setOf(1L to StripMode.GPS_ONLY, 3L to StripMode.GPS_ONLY), stripper.exported.toSet())
        assertEquals(List(2) { stripper.result.uri }, vm.shareUris.value)
        assertEquals(emptySet<Long>(), vm.selectedIds.value)

        vm.consumeBatchResult()
        vm.consumeShareUris()
        assertNull(vm.batchResult.value)
        assertTrue(vm.shareUris.value.isEmpty())
    }

    @Test
    fun batchExport_partialFailure() {
        stripper.failures[2] = GpsStripUnsafeException("unsafe")
        val vm = loaded()
        vm.enterSelectionMode(1)
        vm.toggleSelection(2)
        vm.toggleSelection(3)
        vm.batchExportAndShare(StripMode.GPS_ONLY)

        val reason = UiText.Res(R.string.export_error_gps_unsafe_default)
        assertEquals(UiText.Plural(R.plurals.gallery_export_partial, 1, listOf(2, 1, "a.jpg", reason)), vm.waitForResult())
        assertEquals(List(2) { stripper.result.uri }, vm.shareUris.value)
        assertEquals(emptySet<Long>(), vm.selectedIds.value)
    }

    @Test
    fun batchExport_manyFailures_firstNamesListed() {
        mediaStore.photos = List(6) { testPhoto(it.toLong(), "$it.jpg") }
        for (id in 1L..5L) stripper.failures[id] = IOException("broken")
        val vm = loaded()
        mediaStore.photos.forEach { vm.toggleSelection(it.id) }
        vm.batchExportAndShare(StripMode.ALL)

        val names = UiText.Plural(R.plurals.gallery_export_failed_more, 2, listOf("1.jpg, 2.jpg, 3.jpg", 2))
        val reason = UiText.Res(R.string.export_failed)
        assertEquals(UiText.Plural(R.plurals.gallery_export_partial, 5, listOf(1, 5, names, reason)), vm.waitForResult())
    }

    @Test
    fun batchExport_allFailed_keepsSelection() {
        stripper.failures[2] = GpsStripUnsafeException("unsafe")
        val vm = loaded()
        vm.enterSelectionMode(2)
        vm.batchExportAndShare(StripMode.GPS_ONLY)

        val reason = UiText.Res(R.string.export_error_gps_unsafe_default)
        assertEquals(UiText.Res(R.string.gallery_export_failed, listOf(reason)), vm.waitForResult())
        assertTrue(vm.shareUris.value.isEmpty())
        assertEquals("Kept for another try", setOf(2L), vm.selectedIds.value)
    }

    @Test
    fun batchExport_blocksSecondExportAndDelete() {
        val gate = CountDownLatch(1)
        stripper.gate = gate
        val vm = loaded()
        onMain {
            vm.enterSelectionMode(1)
            vm.batchExportAndShare(StripMode.ALL)
            vm.batchExportAndShare(StripMode.ALL)
            vm.deleteSelected()
        }
        waitUntil("the export") { stripper.exported.isNotEmpty() && vm.isBusy.value }
        gate.countDown()

        assertEquals(UiText.Plural(R.plurals.gallery_exported_count, 1), vm.waitForResult())
        assertEquals(1, stripper.exported.size)
        assertEquals("Nothing deleted", photos, mediaStore.photos)
    }

    // Favorites

    @Test
    fun favorite_savedAndFiltered() {
        val vm = loaded()
        vm.toggleFavorite(2)
        waitUntil("the favorite") { vm.favoriteIds.value == setOf(2L) }
        assertTrue(prefs.isFavorite(2))
        vm.toggleShowFavoritesOnly()
        vm.waitForShown(2)
    }

    @Test
    fun refreshFavorites_seesOtherScreens() {
        val vm = loaded()
        prefs.toggleFavorite(3)
        prefs.defaultStripMode = "gps"
        vm.refreshFavorites()
        waitUntil("the changes") { vm.favoriteIds.value == setOf(3L) && vm.defaultStripMode == StripMode.GPS_ONLY }
    }

    // Loading

    @Test
    fun refresh_failureShownUntilItWorks() {
        mediaStore.error = SecurityException("access revoked")
        val vm = viewModel()
        waitUntil("the error") { vm.error.value == R.string.gallery_load_failed && !vm.isLoading.value }

        mediaStore.error = null
        vm.refresh()
        waitUntil("the photos") { vm.photos.value == photos && !vm.isLoading.value }
        assertNull(vm.error.value)
    }

    @Test
    fun refresh_replaced_keepsSpinner() {
        val vm = loaded()
        val gate = CompletableDeferred<Unit>()
        mediaStore.loadGate = gate
        onMain { vm.refresh() }
        waitUntil("the first refresh") { vm.isLoading.value }
        onMain { vm.refresh() }
        repeat(50) {
            assertTrue("The second refresh is still loading", vm.isLoading.value)
            Thread.sleep(2)
        }
        gate.complete(Unit)
        waitUntil("the end") { !vm.isLoading.value }
    }

    @Test
    fun unreadablePrefs_reportedAndPhotosStillLoad() {
        prefs.error = IOException("broken")
        val vm = loaded()
        assertEquals(R.string.gallery_prefs_failed, vm.error.value)
        assertEquals(StripMode.ALL, vm.defaultStripMode)
        vm.waitForShown(3, 2, 1)
    }

    @Test
    fun sortOrder_appliedAndSaved() {
        val vm = loaded()
        vm.waitForShown(3, 2, 1)
        vm.setSortOrder("name_asc")
        vm.waitForShown(2, 1, 3)
        assertEquals("name_asc", prefs.sortOrder)
    }

    // Filters

    @Test
    fun openAlbum_clearsFilters() {
        val vm = loaded()
        assertEquals(setOf("1", "2", "unknown"), vm.albums.value.map { it.bucketId }.toSet())
        vm.onSearchQueryChange("a.jpg")
        vm.toggleShowFavoritesOnly()
        vm.waitForShown()

        // Photos without a bucket share one album.
        vm.openAlbum(vm.albums.value.single { it.bucketId == "unknown" })
        vm.waitForShown(3)
        vm.closeAlbum()
        vm.waitForShown(3, 2, 1)
    }

    @Test
    fun albumAndSearch_restoredAfterProcessDeath() {
        val before = loaded()
        before.openAlbum(before.albums.value.single { it.bucketId == "2" })
        before.onSearchQueryChange("a.jpg")
        fun saved() = state.keys().associateWith { state.get<Any?>(it) }
        waitUntil("the saved state") { saved().values.containsAll(listOf("2", "a.jpg")) }

        val vm = loaded(SavedStateHandle(saved()))
        assertEquals("2", vm.currentAlbum.value?.bucketId)
        assertEquals("a.jpg", vm.searchQuery.value)
        vm.waitForShown(2)
    }

    @Test
    fun hasGps_scansAndFilters() {
        exif.metadata[photos[0].uri] = withGps
        exif.metadata[photos[1].uri] = ExifMetadata.EMPTY.copy(hasExif = true)
        val vm = loaded()
        assertTrue(vm.setFilterHasGps(true))
        assertFalse("A double tap must not turn it off again", vm.setFilterHasGps(true))
        vm.waitForShown(1)
        vm.setFilterHasGps(false)
        vm.toggleFilterWithExif()
        vm.waitForShown(2, 1)
    }

    @Test
    fun refresh_readsFailedPhotosAgain() {
        exif.metadata[photos[0].uri] = withGps
        exif.unreadable += photos[0].uri
        val vm = loaded()
        vm.setFilterHasGps(true)
        waitUntil("the failed read") { vm.exifCache.value[1]?.scanFailed == true }
        waitUntil("the count") { vm.unreadableCount.value == 1 }
        vm.onSearchQueryChange("a.jpg")
        waitUntil("no unreadable photo in the search") { vm.unreadableCount.value == 0 }
        vm.clearSearch()

        exif.unreadable.clear()
        vm.refresh()
        vm.waitForShown(1)
        waitUntil("the count to clear") { vm.unreadableCount.value == 0 }
    }

    @Test
    fun locationAllowed_dropsRedactedResults() {
        exif.locationAccess = false
        // Before location access, Android hides the coordinates from the first scan.
        exif.metadata[photos[0].uri] = ExifMetadata.EMPTY.copy(hasExif = true, locationHidden = true)
        val vm = loaded()
        vm.setFilterHasGps(true)
        waitUntil("the first scan") { vm.exifCache.value.size == 3 }
        vm.waitForShown()

        exif.metadata[photos[0].uri] = withGps
        vm.syncLocationAccess()
        exif.locationAccess = true
        vm.syncLocationAccess()
        vm.waitForShown(1)
    }

    // Delete. Unit tests run as an Android version below 11, where the app deletes
    // the photos itself and asks again for each protected one.

    @Test
    fun delete_reportsAndReloads() {
        val vm = loaded()
        vm.enterSelectionMode(1)
        vm.deleteSelected()
        assertEquals(UiText.Plural(R.plurals.gallery_deleted_count, 1), vm.waitForResult())
        waitUntil("the reload") { vm.photos.value == photos.drop(1) }
        assertEquals(emptySet<Long>(), vm.selectedIds.value)
    }

    private fun askFirst(vararg deletedPerRound: Int) = deletedPerRound.map { deleted ->
        DeleteResult.NeedsConsent(mock(PendingIntent::class.java), deleted).also { mediaStore.deleteResults += it }
    }

    /** Starts deleting photos 1 and 2 and waits for the first permission dialog. */
    private fun startDelete(first: DeleteResult.NeedsConsent): GalleryViewModel {
        val vm = loaded()
        vm.enterSelectionMode(1)
        vm.toggleSelection(2)
        vm.deleteSelected()
        vm.waitForDialog(first)
        return vm
    }

    private fun GalleryViewModel.waitForDialog(round: DeleteResult.NeedsConsent) {
        waitUntil("the permission dialog") {
            deleteConsentIntent.value === round.pendingIntent && !deleteProgress.value
        }
        consumeDeleteConsentIntent()
    }

    @Test
    fun delete_asksPerProtectedPhoto() {
        val (first, second) = askFirst(1, 1)
        mediaStore.deleteResults += DeleteResult.Success(1)
        val vm = startDelete(first)
        vm.retryDeleteAfterConsent(Activity.RESULT_OK)
        vm.waitForDialog(second)
        vm.retryDeleteAfterConsent(Activity.RESULT_OK)
        assertEquals(UiText.Plural(R.plurals.gallery_deleted_count, 3), vm.waitForResult())
    }

    @Test
    fun delete_cancelled_reportsPhotosAlreadyGone() {
        val vm = startDelete(askFirst(1).single())
        vm.retryDeleteAfterConsent(Activity.RESULT_CANCELED)
        assertEquals(UiText.Plural(R.plurals.gallery_deleted_count, 1), vm.waitForResult())
        assertEquals(emptySet<Long>(), vm.selectedIds.value)
    }

    @Test
    fun delete_stopsWhenPermissionDoesNotHelp() {
        val vm = startDelete(askFirst(0, 0).first())
        vm.retryDeleteAfterConsent(Activity.RESULT_OK)
        assertEquals(UiText.Res(R.string.gallery_delete_failed), vm.waitForResult())
        assertNull("No second dialog", vm.deleteConsentIntent.value)
    }

    @Test
    fun delete_failure_keepsSelection() {
        val vm = loaded()
        vm.enterSelectionMode(1)
        mediaStore.error = SecurityException("refused")
        vm.deleteSelected()
        assertEquals(UiText.Res(R.string.gallery_delete_failed), vm.waitForResult())
        assertEquals(setOf(1L), vm.selectedIds.value)
    }
}
