package com.pureframe.exif.data.local.stripper

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import com.pureframe.exif.data.model.NotEnoughMemoryException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.concurrent.thread

/** Runs [FallbackStripper] with a stubbed decoder; real decoding needs a device. */
class FallbackStripperTest {

    private val uri = mock(Uri::class.java)
    private var source = ByteArray(100)
    private val resolver = mock(ContentResolver::class.java).also {
        `when`(it.openInputStream(uri)).thenAnswer { ByteArrayInputStream(source) }
    }
    private var tempCopy = File("")

    /** Runs [export] on a [width] x [height] image and returns the sample sizes it tried to decode at. */
    private fun decodesOf(width: Int, height: Int, decode: () -> Bitmap?, export: () -> Unit): List<Int> {
        val tried = mutableListOf<Int>()
        mockStatic(BitmapFactory::class.java).use { factory ->
            factory.`when`<Any?> { BitmapFactory.decodeFile(anyString(), any()) }.thenAnswer {
                tempCopy = File(it.getArgument<String>(0))
                assertTrue(tempCopy.exists())
                val options = it.getArgument<BitmapFactory.Options>(1)
                if (options.inJustDecodeBounds) {
                    options.outWidth = width
                    options.outHeight = height
                    null
                } else {
                    tried += options.inSampleSize
                    decode()
                }
            }
            export()
        }
        return tried
    }

    private fun strip() = FallbackStripper.strip(resolver, uri, ByteArrayOutputStream())

    @Test
    fun outOfMemory_retriedOnceSmaller() {
        val tried = decodesOf(4000, 3000, { throw OutOfMemoryError() }) {
            assertThrows(NotEnoughMemoryException::class.java) { strip() }
        }
        assertEquals(listOf(1, 2), tried)
    }

    @Test
    fun nullDecode_retriedOnceSmaller() {
        // Android 8 and later return null instead of throwing when memory runs out.
        val tried = decodesOf(4000, 3000, { null }) {
            assertFails<IllegalArgumentException>("Could not decode image") { strip() }
        }
        assertEquals(listOf(1, 2), tried)
    }

    @Test
    fun unreadableFile_notRetried() {
        val tried = decodesOf(-1, -1, { null }) {
            assertFails<IllegalArgumentException>("Could not decode image") { strip() }
        }
        assertEquals(listOf(1), tried)
    }

    @Test
    fun damagedExif_ignored() {
        // Reading the orientation runs out of memory or stack; the image itself is still decoded.
        for (tiff in listOf(hugeMakeTiff, nestedSubIfdsTiff())) {
            source = pngWithExif(tiff)
            val tried = decodesOf(-1, -1, { null }) {
                assertFails<IllegalArgumentException>("Could not decode image") { strip() }
            }
            assertEquals(listOf(1), tried)
        }
    }

    @Test
    fun orientation_applied() {
        source = pngWithExif(testTiff(true, orientationEntry(6, true)))
        val bitmap = mock(Bitmap::class.java)
        `when`(bitmap.width).thenReturn(40)
        `when`(bitmap.height).thenReturn(30)
        `when`(bitmap.compress(any(), anyInt(), any())).thenReturn(true)
        mockConstruction(Matrix::class.java).use { matrices ->
            mockStatic(Bitmap::class.java).use { bitmaps ->
                bitmaps.`when`<Any?> {
                    Bitmap.createBitmap(any(Bitmap::class.java), anyInt(), anyInt(), anyInt(), anyInt(), any(), anyBoolean())
                }.thenReturn(bitmap)
                decodesOf(40, 30, { bitmap }) { strip() }
            }
            verify(matrices.constructed().single()).postRotate(90f)
        }
    }

    @Test
    fun failedExport_deletesTempCopy() {
        // The temp file is a full copy of the original, metadata included.
        decodesOf(4000, 3000, { throw OutOfMemoryError() }) {
            assertThrows(NotEnoughMemoryException::class.java) { strip() }
        }
        assertFalse(tempCopy.exists())
    }

    @Test
    fun cancelledWhileWaiting_stops() {
        // Only one image is converted at a time, so the second one waits for the first.
        var second: Throwable? = null
        decodesOf(4000, 3000, {
            val waiting = thread { second = runCatching { strip() }.exceptionOrNull() }
            val end = System.nanoTime() + 5_000_000_000
            while (waiting.state !in setOf(Thread.State.TIMED_WAITING, Thread.State.BLOCKED) && System.nanoTime() < end) Thread.sleep(2)
            waiting.interrupt()
            waiting.join(5_000)
            null
        }) { assertThrows(IllegalArgumentException::class.java) { strip() } }
        assertTrue("$second", second is InterruptedException)
    }
}
