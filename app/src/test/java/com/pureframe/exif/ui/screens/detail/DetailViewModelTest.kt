package com.pureframe.exif.ui.screens.detail

import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.pureframe.exif.R
import com.pureframe.exif.data.model.ExifMetadata
import com.pureframe.exif.data.model.ExportResult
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
import kotlinx.coroutines.job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import java.io.IOException
import java.util.concurrent.CountDownLatch

class DetailViewModelTest {

    private val photo = testPhoto(1)
    private val mediaStore = FakeMediaStore(listOf(photo))
    private val exif = FakeExif()
    private val stripper = FakeStripper()
    private val prefs = FakePrefs()

    private val original = ExifMetadata.EMPTY.copy(make = "Cam", hasExif = true, latitude = 12.0, longitude = 65.0)
    private val cleaned = ExifMetadata.EMPTY.copy(orientation = 6)

    private fun viewModel() = onMain { DetailViewModel(PhotoRepository(mediaStore, exif, stripper, prefs), 1) }

    /** A photo screen that finished loading. */
    private fun loaded(): DetailViewModel {
        exif.metadata[photo.uri] = original
        exif.metadata[stripper.result.uri] = cleaned
        return viewModel().also { vm ->
            waitUntil("the photo and its EXIF") { vm.exif.value != null && vm.defaultStripMode.value != null }
        }
    }

    private fun DetailViewModel.export(mode: StripMode = StripMode.ALL) {
        onMain { exportClean(mode) }
        waitUntil("the export") { exportResult.value != null && !isExporting.value }
    }

    @Test
    fun load_photoAndExif() {
        val vm = loaded()
        assertEquals(photo, vm.photo.value)
        assertEquals(original, vm.exif.value)
        assertFalse(vm.exifUnreadable.value)
        assertFalse(vm.notFound.value)
    }

    @Test
    fun locationAllowedElsewhere_readAgain() {
        exif.locationAccess = false
        val vm = loaded()
        val seen = original.copy(altitudeMeters = 5.0)
        exif.metadata[photo.uri] = seen
        onMain { vm.syncLocationAccess() }
        assertEquals("Still no access", original, vm.exif.value)

        exif.locationAccess = true
        onMain { vm.syncLocationAccess() }
        waitUntil("the new EXIF") { vm.exif.value == seen }
    }

    @Test
    fun failedReadAfterAllow_canBeRetried() {
        exif.locationAccess = false
        val vm = loaded()
        exif.unreadable += photo.uri
        exif.locationAccess = true
        val before = exif.reads.get()
        onMain { vm.syncLocationAccess() }
        waitUntil("the failed read") { exif.reads.get() > before }
        assertEquals("The old EXIF stays", original, vm.exif.value)

        val seen = original.copy(altitudeMeters = 5.0)
        exif.metadata[photo.uri] = seen
        exif.unreadable.clear()
        waitUntil("the retry") {
            onMain { vm.syncLocationAccess() }
            vm.exif.value == seen
        }
    }

    @Test
    fun load_missingPhoto_notFound() {
        mediaStore.photos = emptyList()
        val vm = viewModel()
        waitUntil("not found") { vm.notFound.value }
        assertNull(vm.photo.value)
    }

    @Test
    fun load_failure_notFound() {
        mediaStore.error = SecurityException("access revoked")
        val vm = viewModel()
        waitUntil("not found") { vm.notFound.value }
        assertNull(vm.photo.value)
    }

    @Test
    fun unreadableExif_reportedUntilReloadWorks() {
        exif.locationAccess = false
        exif.unreadable += photo.uri
        val vm = viewModel()
        waitUntil("the failed read") { vm.exifUnreadable.value }
        assertNull(vm.exif.value)
        assertFalse("The photo itself is still there", vm.notFound.value)

        exif.metadata[photo.uri] = original
        exif.unreadable.clear()
        exif.locationAccess = true
        onMain { vm.syncLocationAccess() }
        waitUntil("the reload") { !vm.exifUnreadable.value }
        assertEquals(original, vm.exif.value)
    }

    @Test
    fun unreadablePrefs_defaultToAllMetadata() {
        prefs.defaultStripMode = "gps"
        prefs.error = IOException("broken")
        val vm = viewModel()
        waitUntil("the default mode") { vm.defaultStripMode.value != null }
        assertEquals(StripMode.ALL, vm.defaultStripMode.value)
    }

    @Test
    fun export_showsCopyOnce() {
        val vm = loaded()
        vm.export(StripMode.GPS_ONLY)

        assertEquals(listOf(1L to StripMode.GPS_ONLY), stripper.exported)
        assertEquals(UiText.Res(R.string.export_saved), vm.exportResult.value)
        assertEquals(stripper.result, vm.exported.value)
        assertEquals(cleaned, vm.exportedExif.value)

        vm.consumeResult()
        vm.consumeExportedUri()
        assertNull(vm.exportResult.value)
        assertNull(vm.exported.value)
        assertEquals("The comparison stays until it is dismissed", cleaned, vm.exportedExif.value)
        vm.consumeExportedExif()
        assertNull(vm.exportedExif.value)
    }

    @Test
    fun export_secondTapIgnored() {
        val gate = CountDownLatch(1)
        stripper.gate = gate
        val vm = loaded()
        onMain {
            vm.exportClean(StripMode.ALL)
            vm.exportClean(StripMode.GPS_ONLY)
        }
        waitUntil("the first export") { stripper.exported.isNotEmpty() && vm.isExporting.value }
        gate.countDown()
        waitUntil("the export to finish") { vm.exported.value != null && !vm.isExporting.value }
        assertEquals(listOf(1L to StripMode.ALL), stripper.exported)
    }

    @Test
    fun failedExport_clearsComparison() {
        val vm = loaded()
        vm.export()
        vm.consumeResult()

        stripper.failures[1] = GpsStripUnsafeException("unsafe")
        vm.export(StripMode.GPS_ONLY)
        assertEquals(UiText.Res(R.string.export_error_gps_unsafe), vm.exportResult.value)
        assertNull(vm.exported.value)
        assertNull(vm.exportedExif.value)
    }

    @Test
    fun export_unreadablePrefs_doNotCrash() {
        val vm = loaded()
        prefs.error = IOException("broken")
        vm.export()
        assertEquals(UiText.Res(R.string.export_failed), vm.exportResult.value)
        assertTrue(stripper.exported.isEmpty())
    }

    @Test
    fun export_saysWhenReencoded() {
        val uri = mock(Uri::class.java)
        stripper.result = ExportResult(uri, "clean.png", "image/png", reencoded = true)
        val vm = loaded()
        vm.export()
        assertEquals(UiText.Res(R.string.export_saved_reencoded, listOf("PNG")), vm.exportResult.value)

        vm.consumeResult()
        stripper.result = ExportResult(uri, "clean.jpg", "image/jpeg", reencoded = true, downscaled = true)
        vm.export()
        assertEquals(UiText.Res(R.string.export_saved_resized, listOf("JPEG", 4096)), vm.exportResult.value)
    }

    @Test
    fun favorite_toggledAndSaved() {
        val vm = loaded()
        assertFalse(vm.isFavorite.value)
        vm.toggleFavorite()
        waitUntil("the favorite") { vm.isFavorite.value }
        assertTrue(prefs.isFavorite(1))
        vm.toggleFavorite()
        waitUntil("the favorite to go") { !vm.isFavorite.value }
        assertFalse(prefs.isFavorite(1))
    }

    @Test
    fun favorite_unreadablePrefs_doNotCrash() {
        val vm = loaded()
        prefs.error = IOException("broken")
        vm.toggleFavorite()
        waitUntil("the failed attempt") { vm.viewModelScope.coroutineContext.job.children.none() }

        prefs.error = null
        vm.toggleFavorite()
        waitUntil("the favorite") { vm.isFavorite.value }
    }
}
