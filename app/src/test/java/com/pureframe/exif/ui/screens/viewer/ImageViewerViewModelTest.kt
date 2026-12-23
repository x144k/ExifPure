package com.pureframe.exif.ui.screens.viewer

import com.pureframe.exif.data.repository.FakeExif
import com.pureframe.exif.data.repository.FakeMediaStore
import com.pureframe.exif.data.repository.FakePrefs
import com.pureframe.exif.data.repository.FakeStripper
import com.pureframe.exif.data.repository.PhotoRepository
import com.pureframe.exif.data.repository.testPhoto
import com.pureframe.exif.ui.screens.onMain
import com.pureframe.exif.ui.screens.waitUntil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ImageViewerViewModelTest {

    private val photo = testPhoto(1)
    private val mediaStore = FakeMediaStore(listOf(photo, testPhoto(2)))
    private val repository = PhotoRepository(mediaStore, FakeExif(), FakeStripper(), FakePrefs())

    @Test
    fun load_byId() {
        val viewModel = onMain { ImageViewerViewModel(repository, 1) }
        waitUntil("the photo") { viewModel.photo.value != null }
        assertEquals(photo, viewModel.photo.value)
        assertFalse(viewModel.notFound.value)
    }

    @Test
    fun load_unknownId_notFound() {
        val viewModel = onMain { ImageViewerViewModel(repository, 99) }
        waitUntil("not found") { viewModel.notFound.value }
        assertNull(viewModel.photo.value)
    }

    @Test
    fun load_failure_notFound() {
        mediaStore.error = SecurityException("access revoked")
        val viewModel = onMain { ImageViewerViewModel(repository, 1) }
        waitUntil("not found") { viewModel.notFound.value }
        assertNull(viewModel.photo.value)
    }
}
