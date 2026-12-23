package com.pureframe.exif.data.local.stripper

import com.pureframe.exif.data.model.GpsStripUnsafeException
import com.pureframe.exif.data.model.StripMode
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** [JpegStripper] in GPS-only mode. */
class JpegGpsOnlyTest {

    private fun strip(input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        JpegStripper.strip(ByteArrayInputStream(input), out, StripMode.GPS_ONLY)
        return out.toByteArray()
    }

    private fun jpeg(insertAfterSoi: ByteArray = byteArrayOf()): ByteArray {
        val sos = jpegSegment(0xDA, bytes(0x03, 0x01, 0x01, 0x00))
        return bytes(0xFF, 0xD8) + insertAfterSoi + sos + bytes(0, 1, 2, 3) + bytes(0xFF, 0xD9)
    }

    private fun jpegWithExif(tiff: ByteArray) = jpeg(jpegSegment(0xE1, exifPrefix + tiff))

    /** IFD0 with a single GPS pointer entry. */
    private fun gpsPointer(type: Int = 4, offset: Int = 26) = le16(1) + ifdEntry(0x8825, type, 1, offset) + le32(0)

    @Test
    fun strip_gps_wiped() {
        val gpsIfd = le16(1) + ifdEntry(0x0000, 1, 1, 2) + le32(0)

        val cleaned = strip(jpegWithExif(tiffHeader() + gpsPointer() + gpsIfd))

        assertArrayEquals(jpegWithExif(tiffHeader() + gpsPointer() + ByteArray(gpsIfd.size)), cleaned)
    }

    @Test
    fun strip_gps_bigEndian_wiped() {
        val start = latin1("MM") + be16(42) + be32(8) +
            be16(1) + be16(0x8825) + be16(4) + be32(1) + be32(26) + be32(0)
        val gpsIfd = be16(1) + be16(0x0000) + be16(1) + be32(1) + be32(2) + be32(0)

        val cleaned = strip(jpegWithExif(start + gpsIfd))

        assertArrayEquals(jpegWithExif(start + ByteArray(gpsIfd.size)), cleaned)
    }

    @Test
    fun strip_noGps_unchanged() {
        val original = jpegWithExif(testTiff(true, makeEntry(true)))
        assertArrayEquals(original, strip(original))
    }

    @Test
    fun strip_noApp1_unchanged() {
        assertArrayEquals(jpeg(), strip(jpeg()))
    }

    @Test
    fun strip_app1NotExif_dropped() {
        // Non-EXIF APP1 (XMP and similar) can carry location, so GPS-only mode drops it.
        assertArrayEquals(jpeg(), strip(jpeg(jpegSegment(0xE1, latin1("XMP\u0000")))))
    }

    @Test
    fun strip_truncatedApp1_throws() {
        assertFails<IllegalStateException>("Unexpected EOF reading segment payload") {
            strip(bytes(0xFF, 0xD8, 0xFF, 0xE1, 0x00, 0xFF, 0xD9))
        }
    }

    @Test
    fun strip_badByteOrder_throws() {
        assertFails<GpsStripUnsafeException>("Unrecognised EXIF byte order") {
            strip(jpegWithExif(latin1("XX") + le16(42) + le32(8)))
        }
    }

    @Test
    fun strip_gpsOverIfd0_throws() {
        assertFails<GpsStripUnsafeException>("GPS IFD overlaps another IFD") {
            strip(jpegWithExif(tiffHeader() + gpsPointer(offset = 8)))
        }
    }

    @Test
    fun strip_gpsWrongType_throws() {
        assertFails<GpsStripUnsafeException>("Unexpected GPS pointer format (type 1)") {
            strip(jpegWithExif(tiffHeader() + gpsPointer(type = 1)))
        }
    }

    @Test
    fun strip_gpsPastEnd_throws() {
        assertFails<GpsStripUnsafeException>("GPS pointer is out of range") {
            strip(jpegWithExif(tiffHeader() + gpsPointer(offset = 1000)))
        }
    }
}
