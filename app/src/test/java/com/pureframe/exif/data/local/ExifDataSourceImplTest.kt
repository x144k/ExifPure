package com.pureframe.exif.data.local

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import com.pureframe.exif.data.local.stripper.assertFails
import com.pureframe.exif.data.local.stripper.bytes
import com.pureframe.exif.data.local.stripper.exifPrefix
import com.pureframe.exif.data.local.stripper.hugeMakeTiff
import com.pureframe.exif.data.local.stripper.jpegSegment
import com.pureframe.exif.data.local.stripper.makeEntry
import com.pureframe.exif.data.local.stripper.nestedSubIfdsTiff
import com.pureframe.exif.data.local.stripper.pngWithExif
import com.pureframe.exif.data.local.stripper.testTiff
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import java.io.ByteArrayInputStream
import java.io.IOException

class ExifDataSourceImplTest {

    private val uri = mock(Uri::class.java)

    private fun jpeg(tiff: ByteArray) = bytes(0xFF, 0xD8) + jpegSegment(0xE1, exifPrefix + tiff) + bytes(0xFF, 0xD9)

    private fun read(image: ByteArray) = runBlocking {
        val resolver = mock(ContentResolver::class.java)
        `when`(resolver.openInputStream(uri)).thenReturn(ByteArrayInputStream(image))
        val context = mock(Context::class.java)
        `when`(context.contentResolver).thenReturn(resolver)
        ExifDataSourceImpl(context).getMetadata(uri)
    }

    @Test
    fun getMetadata_readsMake() {
        assertEquals("Cam", read(jpeg(testTiff(true, makeEntry(true)))).make)
    }

    @Test
    fun getMetadata_hugeValue_throwsIoException() {
        assertFails<IOException>("EXIF data is damaged") { read(jpeg(hugeMakeTiff)) }
    }

    @Test
    fun getMetadata_deepNesting_throwsIoException() {
        assertFails<IOException>("EXIF data is damaged") { read(pngWithExif(nestedSubIfdsTiff())) }
    }
}
