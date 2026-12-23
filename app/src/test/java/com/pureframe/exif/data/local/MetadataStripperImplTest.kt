package com.pureframe.exif.data.local

import com.pureframe.exif.data.local.MetadataStripperImpl.LimitedInputStream
import com.pureframe.exif.data.local.stripper.assertFails
import com.pureframe.exif.data.model.ImageTooLargeException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

class MetadataStripperImplTest {

    private fun limited(size: Int, max: Long) = LimitedInputStream(ByteArrayInputStream(ByteArray(size) { it.toByte() }), max)

    @Test
    fun limit_shortStream_readToEnd() {
        assertArrayEquals(ByteArray(10) { it.toByte() }, limited(10, 11).readBytes())
    }

    @Test
    fun limit_reached_throws() {
        val input = limited(10, 4)
        // Asking for more returns only what the limit allows.
        assertEquals(4, input.read(ByteArray(8), 0, 8))
        assertThrows(ImageTooLargeException::class.java) { input.read(ByteArray(8), 0, 8) }
        assertThrows(ImageTooLargeException::class.java) { input.read() }
    }

    @Test
    fun limit_singleReads_counted() {
        val input = limited(10, 2)
        assertEquals(0, input.read())
        assertEquals(1, input.read())
        assertThrows(ImageTooLargeException::class.java) { input.read() }
    }

    @Test
    fun available_cappedAtLimit() {
        val input = limited(10, 4)
        assertEquals(4, input.available())
        input.read()
        assertEquals(3, input.available())
    }

    @Test
    fun skip_countsTowardsLimit() {
        val input = limited(10, 4)
        assertEquals(0, input.skip(0))
        assertEquals(4, input.skip(100))
        assertThrows(ImageTooLargeException::class.java) { input.skip(1) }
    }

    @Test
    fun brokenProvider_throws() {
        // A provider's stream can return nonsense; a negative skip would lower the count.
        val broken = object : InputStream() {
            override fun read() = 0
            override fun read(b: ByteArray, off: Int, len: Int) = 0
            override fun skip(n: Long) = -5L
        }
        val input = LimitedInputStream(broken, 100)
        assertFails<IOException>("Invalid skip return from underlying stream") { input.skip(5) }
        assertFails<IOException>("Stream returned zero bytes") { input.read(ByteArray(4), 0, 4) }
    }

    @Test
    fun outputDir_safeNames_kept() {
        for (dir in listOf("Clean", "EXIFPure/Clean", "My photos_2.0-a")) {
            assertEquals(dir, MetadataStripperImpl.sanitizeOutputDir(dir))
        }
        assertEquals("Clean", MetadataStripperImpl.sanitizeOutputDir("  Clean "))
    }

    @Test
    fun outputDir_unsafeNames_replaced() {
        val unsafe = listOf(
            "", "  ", "/sdcard", "..", "../DCIM", "a/../../b", "a/./b", "a//b", "a/", "a\\b", "a:b", "a\u0000b", "a\nb", "caf\u00E9"
        )
        for (dir in unsafe) {
            assertEquals("for \"$dir\"", MetadataStripper.DEFAULT_OUTPUT_DIR, MetadataStripperImpl.sanitizeOutputDir(dir))
        }
    }
}
