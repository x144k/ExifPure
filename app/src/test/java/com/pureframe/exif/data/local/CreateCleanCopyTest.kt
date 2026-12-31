package com.pureframe.exif.data.local

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import com.pureframe.exif.data.local.stripper.bytes
import com.pureframe.exif.data.local.stripper.jpegSegment
import com.pureframe.exif.data.model.StripMode
import com.pureframe.exif.data.repository.FakePrefs
import com.pureframe.exif.data.repository.testPhoto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/** Saves copies the way Android 7 to 9 does, because unit tests run as an Android version below 10. */
class CreateCleanCopyTest {

    @get:Rule
    val pictures = TemporaryFolder()

    private val jpeg = bytes(0xFF, 0xD8) + jpegSegment(0xDA, bytes(1, 1, 0, 0, 0x3F, 0)) + bytes(0x12, 0x34, 0xFF, 0xD9)
    // Named .png on purpose: the copy gets the extension of the data in it.
    private val photo = testPhoto(1, "holiday.png")
    private val copyUri = mock(Uri::class.java)
    private val saved = ByteArrayOutputStream()
    private val resolver = mock(ContentResolver::class.java).also {
        `when`(it.openInputStream(photo.uri)).thenAnswer { ByteArrayInputStream(jpeg) }
        `when`(it.insert(any(), any())).thenReturn(copyUri)
        `when`(it.openOutputStream(copyUri)).thenReturn(saved)
    }
    private var path = ""

    private fun export() = mockStatic(Environment::class.java).use { env ->
        env.`when`<File> { Environment.getExternalStoragePublicDirectory(any()) }.thenReturn(pictures.root)
        mockConstruction(ContentValues::class.java) { values, _ ->
            `when`(values.put(eq("_data"), anyString())).then { path = it.getArgument(1); null }
        }.use {
            val context = mock(Context::class.java)
            `when`(context.contentResolver).thenReturn(resolver)
            MetadataStripperImpl(context, FakePrefs()).createCleanCopy(photo, StripMode.ALL, "Trips/Clean")
        }
    }

    @Test
    fun savedInChosenFolderWithRealExtension() {
        val result = export().getOrThrow()
        assertEquals(File(pictures.root, "Trips/Clean/${result.filename}").path, path)
        assertTrue(result.filename, result.filename.endsWith(".jpg"))
        assertTrue("MediaStore does not create the folder", File(path).parentFile!!.isDirectory)
        assertArrayEquals(jpeg, saved.toByteArray())
        verify(resolver, never()).delete(any(), any(), any())
    }

    @Test
    fun cancelledExport_leavesNoCopy() {
        `when`(resolver.openOutputStream(copyUri)).thenAnswer {
            Thread.currentThread().interrupt()
            saved
        }
        val result = export()
        assertTrue("The flag stays set", Thread.interrupted())
        assertTrue("$result", result.exceptionOrNull() is InterruptedException)
        verify(resolver).delete(copyUri, null, null)
    }
}
