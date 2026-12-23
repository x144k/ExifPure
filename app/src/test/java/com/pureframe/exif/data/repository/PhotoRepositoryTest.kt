package com.pureframe.exif.data.repository

import com.pureframe.exif.data.local.MetadataStripper
import com.pureframe.exif.data.model.DeleteResult
import com.pureframe.exif.data.model.StripMode
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
