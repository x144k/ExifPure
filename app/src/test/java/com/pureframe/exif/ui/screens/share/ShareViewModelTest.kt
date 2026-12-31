package com.pureframe.exif.ui.screens.share

import android.net.Uri
import com.pureframe.exif.R
import com.pureframe.exif.data.model.ExportResult
import com.pureframe.exif.data.model.GpsStripUnsafeException
import com.pureframe.exif.data.model.ImageTooLargeException
import com.pureframe.exif.data.model.NotAnImageException
import com.pureframe.exif.data.model.Photo
import com.pureframe.exif.data.model.StripMode
import com.pureframe.exif.data.repository.FakeExif
import com.pureframe.exif.data.repository.FakeMediaStore
import com.pureframe.exif.data.repository.FakePrefs
import com.pureframe.exif.data.repository.FakeStripper
import com.pureframe.exif.data.repository.FakeUriSource
import com.pureframe.exif.data.repository.PhotoRepository
import com.pureframe.exif.data.repository.testPhoto
import com.pureframe.exif.ui.UiText
import com.pureframe.exif.ui.screens.onMain
import com.pureframe.exif.ui.screens.waitUntil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ShareViewModelTest {

    private val source = FakeUriSource()
    private val stripper = FakeStripper()
    private val prefs = FakePrefs()
    private var lastId = 0L

    /** An item in the share, for which the sharing app gives [answer]. */
    private fun shared(answer: (Photo) -> Photo = { it }): Uri {
        val photo = testPhoto(++lastId)
        source.answers[photo.uri] = { answer(photo) }
        return photo.uri
    }

    private fun process(vararg uris: Uri, readTimeoutMs: Long = 5_000, exportTimeoutMs: Long = 5_000): ShareUiState {
        val repository = PhotoRepository(FakeMediaStore(), FakeExif(), stripper, prefs)
        val vm = onMain { ShareViewModel(repository, source, uris.toList(), readTimeoutMs, exportTimeoutMs) }
        onMain { vm.startProcessing() }
        waitUntil("the share") { vm.uiState.value is ShareUiState.Success || vm.uiState.value is ShareUiState.Error }
        return vm.uiState.value
    }

    private fun ShareUiState.results() = (this as ShareUiState.Success).results
    private fun ShareUiState.errors() = results().map { it.error }

    @Test
    fun images_exportedInDefaultMode() {
        prefs.defaultStripMode = "gps"
        stripper.result = ExportResult(mock(Uri::class.java), "clean.png", mimeType = "image/png")
        val copy = ShareResult("photo_1.jpg", success = true, cleanUri = stripper.result.uri, mimeType = "image/png")

        assertEquals(listOf(copy, copy.copy(originalName = "photo_2.jpg")), process(shared(), shared()).results())
        assertEquals(listOf(1L to StripMode.GPS_ONLY, 2L to StripMode.GPS_ONLY), stripper.exported)
    }

    @Test
    fun failures_reportedPerImage() {
        stripper.failures[5] = GpsStripUnsafeException("unsafe")
        val state = process(
            shared { throw SecurityException() },
            shared { throw ImageTooLargeException() },
            shared { throw IllegalArgumentException() },
            mock(Uri::class.java),
            shared().also { lastId = 4 },
            shared()
        )
        assertEquals(
            listOf(
                R.string.export_error_access_share,
                R.string.export_error_too_large,
                R.string.export_error_corrupted,
                R.string.export_error_unreadable,
                null,
                R.string.export_error_gps_unsafe_default
            ),
            state.errors()
        )
    }

    @Test
    fun otherFiles_leftOut() {
        val notImage = shared { throw NotAnImageException() }
        assertEquals(listOf("photo_2.jpg"), process(notImage, shared()).results().map { it.originalName })
        assertEquals(ShareUiState.Error(UiText.Res(R.string.share_no_images)), process(notImage))
    }

    @Test
    fun emptyOrTooMany_refused() {
        assertEquals(ShareUiState.Error(UiText.Res(R.string.share_no_images)), process())
        assertEquals(
            ShareUiState.Error(UiText.Res(R.string.share_too_many, listOf(50))),
            process(*Array(51) { shared() })
        )
        assertTrue(stripper.exported.isEmpty())
    }

    @Test
    fun appThatNeverAnswers_skipped() {
        val gate = CountDownLatch(1)
        val hung = shared { gate.await(5, TimeUnit.SECONDS); it }
        val state = process(hung, shared(), readTimeoutMs = 1_000)
        gate.countDown()
        assertEquals(listOf(R.string.export_error_timeout_share, null), state.errors())
    }

    @Test
    fun appThatStallsDuringExport_skippedAndStopped() {
        stripper.gate = CountDownLatch(1)
        val state = process(shared(), exportTimeoutMs = 200)
        assertEquals(listOf(R.string.export_error_timeout), state.errors())
        // It must not save a copy later that was reported as failed.
        waitUntil("the export to stop") { stripper.interrupted.get() == 1 }
    }
}
