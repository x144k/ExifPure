package com.pureframe.exif.data.local.stripper

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrientationExifTest {

    @Test
    fun read_bigEndian() {
        val tiff = testTiff(false, makeEntry(false), orientationEntry(6, false))
        assertEquals(6, OrientationExif.read(tiff))
    }

    @Test
    fun read_littleEndian_withOffset() {
        val tiff = testTiff(true, makeEntry(true), orientationEntry(8, true))
        val data = exifPrefix + tiff
        assertEquals(8, OrientationExif.read(data, 6))
    }

    @Test
    fun read_longValue() {
        assertEquals(6, OrientationExif.read(testTiff(true, 0x0112 to le16(4) + le32(1) + le32(6))))
        assertEquals(6, OrientationExif.read(testTiff(false, 0x0112 to be16(4) + be32(1) + be32(6))))
    }

    @Test
    fun read_ifd0NotAfterHeader() {
        val ifd0 = testTiff(true, orientationEntry(5, true)).drop(8).toByteArray()
        assertEquals(5, OrientationExif.read(tiffHeader(ifd0 = 20) + ByteArray(12) + ifd0))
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
