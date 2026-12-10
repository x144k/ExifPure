package com.pureframe.exif.data.local.stripper

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Builds a TIFF block with one IFD whose entries hold inline 4-byte values.
 * Each entry is (tag, type, count, value bytes).
 */
internal fun testTiff(little: Boolean, vararg entries: Pair<Int, ByteArray>): ByteArray {
    fun u16(v: Int) = if (little) byteArrayOf(v.toByte(), (v shr 8).toByte())
    else byteArrayOf((v shr 8).toByte(), v.toByte())
    fun u32(v: Int) = if (little) byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
    else byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())

    var out = (if (little) "II" else "MM").toByteArray(Charsets.ISO_8859_1) + u16(42) + u32(8) + u16(entries.size)
    for ((tag, rest) in entries) out += u16(tag) + rest
    return out + u32(0)
}

/** Entry body for an orientation SHORT, in the given byte order. */
internal fun orientationEntry(value: Int, little: Boolean): Pair<Int, ByteArray> {
    val type = if (little) byteArrayOf(3, 0) else byteArrayOf(0, 3)
    val count = if (little) byteArrayOf(1, 0, 0, 0) else byteArrayOf(0, 0, 0, 1)
    val v = if (little) byteArrayOf(value.toByte(), 0, 0, 0) else byteArrayOf(0, value.toByte(), 0, 0)
    return 0x0112 to (type + count + v)
}

/** Entry body for a 4-byte inline ASCII Make ("Cam"). */
internal fun makeEntry(little: Boolean): Pair<Int, ByteArray> {
    val type = if (little) byteArrayOf(2, 0) else byteArrayOf(0, 2)
    val count = if (little) byteArrayOf(4, 0, 0, 0) else byteArrayOf(0, 0, 0, 4)
    return 0x010F to (type + count + "Cam\u0000".toByteArray(Charsets.ISO_8859_1))
}

class OrientationExifTest {

    @Test
    fun read_bigEndian() {
        val tiff = testTiff(false, makeEntry(false), orientationEntry(6, false))
        assertEquals(6, OrientationExif.read(tiff))
    }

    @Test
    fun read_littleEndian_withOffset() {
        val tiff = testTiff(true, makeEntry(true), orientationEntry(8, true))
        val data = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + tiff
        assertEquals(8, OrientationExif.read(data, 6))
    }

    @Test
    fun read_normalOrMissing_null() {
        assertNull(OrientationExif.read(testTiff(true, orientationEntry(1, true))))
        assertNull(OrientationExif.read(testTiff(true, makeEntry(true))))
    }

    @Test
    fun read_outOfRange_null() {
        assertNull(OrientationExif.read(testTiff(false, orientationEntry(9, false))))
        assertNull(OrientationExif.read(testTiff(false, orientationEntry(0, false))))
    }

    @Test
    fun read_malformed_null() {
        assertNull(OrientationExif.read(ByteArray(20) { 0x42 }))
        val tiff = testTiff(false, orientationEntry(6, false))
        // Cut inside the entry: the value is unreachable.
        assertNull(OrientationExif.read(tiff.copyOf(14)))
        // IFD0 offset past the end.
        val badOffset = tiff.copyOf().also { it[7] = 0x7F }
        assertNull(OrientationExif.read(badOffset))
    }

    @Test
    fun tiff_roundTrips() {
        for (value in 2..8) {
            val block = OrientationExif.tiff(value)
            assertEquals(OrientationExif.SIZE, block.size)
            assertEquals(value, OrientationExif.read(block))
            assertTrue(OrientationExif.isOrientationOnly(block))
        }
    }

    @Test
    fun tiff_matchesHandBuiltBlock() {
        assertArrayEquals(testTiff(false, orientationEntry(6, false)), OrientationExif.tiff(6))
    }

    @Test
    fun isOrientationOnly_rejectsOtherTags() {
        assertFalse(OrientationExif.isOrientationOnly(testTiff(false, makeEntry(false), orientationEntry(6, false))))
        // Same orientation, little-endian: valid EXIF but not the block the strippers write.
        assertFalse(OrientationExif.isOrientationOnly(testTiff(true, orientationEntry(6, true))))
        assertFalse(OrientationExif.isOrientationOnly(OrientationExif.tiff(6) + byteArrayOf(0)))
    }
}
