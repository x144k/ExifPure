package com.pureframe.exif.data.repository

import com.pureframe.exif.data.local.MetadataStripper
import com.pureframe.exif.data.model.DeleteResult
import com.pureframe.exif.data.model.StripMode
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch

class PhotoRepositoryTest {

    @Test
    fun batchExport_processesAllPhotos() = runBlocking {
        val repo = PhotoRepository(FakeMediaStore(), FakeExif(), FakeStripper(), FakePrefs())
        val photos = listOf(testPhoto(1), testPhoto(2), testPhoto(3))

        val results = repo.batchExport(photos, StripMode.ALL)

        assertEquals(3, results.size)
        assertTrue(results.all { it.isSuccess })
    }

    @Test
    fun batchExport_handlesFailures() = runBlocking {
        val stripper = FakeStripper().apply { for (id in 1L..2L) failures[id] = Exception("strip failed") }
        val repo = PhotoRepository(FakeMediaStore(), FakeExif(), stripper, FakePrefs())
        val photos = listOf(testPhoto(1), testPhoto(2))

        val results = repo.batchExport(photos, StripMode.ALL)

        assertEquals(2, results.size)
        assertTrue(results.all { it.isFailure })
    }

    @Test
    fun batchExport_logsSuccessfulExports() = runBlocking {
        val prefs = FakePrefs()
        val repo = PhotoRepository(FakeMediaStore(), FakeExif(), FakeStripper(), prefs)

        repo.batchExport(listOf(testPhoto(1)), StripMode.ALL)

        assertEquals(1, prefs.getExportLogs().size)
    }

    @Test
    fun batchExport_chunksLargeLists() = runBlocking {
        val repo = PhotoRepository(FakeMediaStore(), FakeExif(), FakeStripper(), FakePrefs())
        val photos = (1..120).map { testPhoto(it.toLong()) }

        val results = repo.batchExport(photos, StripMode.ALL)

        assertEquals(120, results.size)
        assertTrue(results.all { it.isSuccess })
    }

    @Test
    fun exportClean_returnsUriOnSuccess() = runBlocking {
        val repo = PhotoRepository(FakeMediaStore(), FakeExif(), FakeStripper(), FakePrefs())

        val result = repo.exportClean(testPhoto(1), StripMode.ALL)

        assertTrue(result.isSuccess)
        assertTrue(result.getOrNull() != null)
    }

    @Test
    fun preferenceAccessors_delegateToStorage() = runBlocking {
        val prefs = FakePrefs()
        val repo = PhotoRepository(FakeMediaStore(), FakeExif(), FakeStripper(), prefs)

        prefs.hapticEnabled = false
        assertFalse(repo.getHapticEnabled())

        prefs.defaultStripMode = "gps"
        assertEquals(StripMode.GPS_ONLY, repo.getDefaultStripMode())
        prefs.defaultStripMode = "unknown"
        assertEquals(StripMode.ALL, repo.getDefaultStripMode())
    }

    @Test
    fun deletePhotos_delegatesToMediaStore() = runBlocking {
        val mediaStore = FakeMediaStore()
        val repo = PhotoRepository(mediaStore, FakeExif(), FakeStripper(), FakePrefs())
        val photos = listOf(testPhoto(1), testPhoto(2))

        val result = repo.deletePhotos(photos)

        assertTrue(result is DeleteResult.Success)
        assertEquals(2, (result as DeleteResult.Success).count)
    }

    @Test
    fun outputDir_emptyMeansDefault() = runBlocking {
        val prefs = FakePrefs().apply { outputDirName = "Mine" }
        val repo = PhotoRepository(FakeMediaStore(), FakeExif(), FakeStripper(), prefs)

        assertEquals(MetadataStripper.DEFAULT_OUTPUT_DIR, repo.setOutputDirName("   "))
        assertEquals(MetadataStripper.DEFAULT_OUTPUT_DIR, prefs.outputDirName)
    }

    @Test
    fun outputDir_trimmedAndSaved() = runBlocking {
        val prefs = FakePrefs()
        val repo = PhotoRepository(FakeMediaStore(), FakeExif(), FakeStripper(), prefs)

        assertEquals("Clean/Shared", repo.setOutputDirName("  Clean/Shared "))
        assertEquals("Clean/Shared", prefs.outputDirName)
    }

    @Test
    fun outputDir_unsafeNameNotSaved() = runBlocking {
        val prefs = FakePrefs().apply { outputDirName = "Mine" }
        val repo = PhotoRepository(FakeMediaStore(), FakeExif(), FakeStripper(), prefs)

        for (name in listOf("../Escape", "/abs", "a//b", "bad:name")) {
            assertEquals(null, repo.setOutputDirName(name))
        }
        assertEquals("Mine", prefs.outputDirName)
    }

    @Test
    fun settingWrites_keepTheirOrder() = runBlocking {
        val prefs = FakePrefs().apply { slowAllWrites = true }
        val repo = PhotoRepository(FakeMediaStore(), FakeExif(), FakeStripper(), prefs)

        // Started without waiting, like quick taps in Settings; the last one must win.
        val writes = (1..50).map { i ->
            launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                repo.setDefaultStripMode(if (i % 2 == 0) "gps" else "all")
            }
        }
        writes.joinAll()

        assertEquals("gps", prefs.defaultStripMode)
    }

    @Test
    fun hungSharingApp_doesNotBlockOwnExports() = runBlocking {
        val gate = CountDownLatch(1)
        val stripper = FakeStripper().apply { this.gate = gate }
        val repo = PhotoRepository(FakeMediaStore(), FakeExif(), stripper, FakePrefs())
        // More stalled shares than there are export threads.
        val shares = List(6) { launch(Dispatchers.IO) { repo.exportShared(testPhoto(it.toLong()), StripMode.ALL) } }
        while (stripper.exported.size < 4) delay(2)

        stripper.gate = null
        val own = withTimeoutOrNull(3_000) { repo.exportClean(testPhoto(10), StripMode.ALL) }
        gate.countDown()
        shares.forEach { it.join() }
        assertTrue("$own", own?.isSuccess == true)
    }

    @Test
    fun cancelledExport_isInterrupted() = runBlocking {
        val stripper = FakeStripper().apply { gate = CountDownLatch(1) }
        val prefs = FakePrefs()
        val repo = PhotoRepository(FakeMediaStore(), FakeExif(), stripper, prefs)
        val exports = listOf(
            launch(Dispatchers.IO) { repo.exportClean(testPhoto(1), StripMode.ALL) },
            launch(Dispatchers.IO) { repo.batchExport(listOf(testPhoto(2)), StripMode.ALL) }
        )
        while (stripper.exported.size < 2) delay(2)

        exports.forEach { it.cancelAndJoin() }
        assertEquals(2, stripper.interrupted.get())
        assertTrue(prefs.getExportLogs().isEmpty())
    }

    @Test
    fun cancelledBatch_logsCopiesAlreadySaved() = runBlocking {
        val prefs = FakePrefs()
        val stripper = FakeStripper()
        val repo = PhotoRepository(FakeMediaStore(), FakeExif(), stripper, prefs)
        // The first chunk of 50 finishes, then the second one stalls.
        stripper.stallFrom = 51
        val batch = launch(Dispatchers.IO) { repo.batchExport(List(60) { testPhoto(it + 1L) }, StripMode.ALL) }
        while (stripper.exported.size < 51) delay(2)
        batch.cancelAndJoin()
        assertEquals(50, prefs.getExportLogs().size)
    }
}
