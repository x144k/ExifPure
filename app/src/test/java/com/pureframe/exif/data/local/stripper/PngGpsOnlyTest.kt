package com.pureframe.exif.data.local.stripper

import com.pureframe.exif.data.model.GpsStripUnsafeException
import com.pureframe.exif.data.model.StripMode
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** [PngStripper] in GPS-only mode. Comparing whole files also checks the rewritten chunk CRC. */
class PngGpsOnlyTest {

    private fun strip(input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        PngStripper.strip(ByteArrayInputStream(input), out, StripMode.GPS_ONLY)
        return out.toByteArray()
    }

    private fun png(insertBeforeIdat: ByteArray = byteArrayOf()) =
        pngSignature + pngChunk("IHDR", bytes(0, 0, 0, 1, 0, 0, 0, 1, 8, 0, 0, 0, 0)) + insertBeforeIdat +
            pngChunk("IDAT", bytes(0x78, 0x9C, 0x63, 0, 0, 0, 2, 0, 1)) + pngChunk("IEND", byteArrayOf())

    private fun pngWithExif(tiff: ByteArray) = png(pngChunk("eXIf", tiff))

    /** IFD0 with a single GPS pointer entry. */
    private fun gpsPointer(type: Int = 4, offset: Int = 26) = le16(1) + ifdEntry(0x8825, type, 1, offset) + le32(0)

    private val gpsIfd = le16(1) + ifdEntry(0x0000, 1, 1, 2) + le32(0)

    @Test
    fun strip_gps_wiped() {
        val cleaned = strip(pngWithExif(tiffHeader() + gpsPointer() + gpsIfd))

        assertArrayEquals(pngWithExif(tiffHeader() + gpsPointer() + ByteArray(gpsIfd.size)), cleaned)
    }

    @Test
    fun strip_gps_bigEndian_wiped() {
        val start = latin1("MM") + be16(42) + be32(8) +
            be16(1) + be16(0x8825) + be16(4) + be32(1) + be32(26) + be32(0)
        val bigEndianGps = be16(1) + be16(0x0000) + be16(1) + be32(1) + be32(2) + be32(0)

        val cleaned = strip(pngWithExif(start + bigEndianGps))

        assertArrayEquals(pngWithExif(start + ByteArray(bigEndianGps.size)), cleaned)
    }

    @Test
    fun strip_twoExifChunks_bothWiped() {
        // PNG allows one eXIf, but a reader may use either, so both are scrubbed.
        val dirty = pngChunk("eXIf", tiffHeader() + gpsPointer() + gpsIfd)
        val clean = pngChunk("eXIf", tiffHeader() + gpsPointer() + ByteArray(gpsIfd.size))

        assertArrayEquals(png(clean + clean), strip(png(dirty + dirty)))
    }

    @Test
    fun strip_locationBlocks_dropped() {
        val make = latin1("Pixel\u0000")
        val xmp = latin1("City=Springfield")
        val xmpOffset = 8 + 2 + 2 * 12 + 4 + make.size
        val tiff = tiffHeader() +
            le16(2) + ifdEntry(0x010F, 2, make.size, xmpOffset - make.size) +
            ifdEntry(0x02BC, 1, xmp.size, xmpOffset) + le32(0) + make + xmp
        val expected = tiffHeader() +
            le16(1) + ifdEntry(0x010F, 2, make.size, xmpOffset - make.size) + ByteArray(16) + make + ByteArray(xmp.size)

        assertArrayEquals(pngWithExif(expected), strip(pngWithExif(tiff)))
    }

    @Test
    fun strip_noExif_unchanged() {
        assertArrayEquals(png(), strip(png()))
    }

    @Test
    fun strip_oversizedChunk_throws() {
        assertFails<IllegalArgumentException>("PNG chunk exceeds maximum allowed size") {
            strip(pngSignature + be32(StripperConstants.MAX_CHUNK_LENGTH + 1) + latin1("eXIf") + bytes(0))
        }
    }

    @Test
    fun strip_oversizedExif_throws() {
        assertFails<IllegalArgumentException>("PNG eXIf chunk exceeds maximum allowed size") {
            strip(pngSignature + be32(4 * 1024 * 1024 + 1) + latin1("eXIf") + bytes(0))
        }
    }

    @Test
    fun strip_truncatedChunk_throws() {
        // One byte of data where the length says 10.
        assertFails<IllegalStateException>("Unexpected EOF reading PNG chunk data") {
            strip(pngSignature + be32(10) + latin1("eXIf") + bytes(0))
        }
    }

    @Test
    fun strip_badByteOrder_throws() {
        assertFails<GpsStripUnsafeException>("Unrecognised EXIF byte order") {
            strip(pngWithExif(latin1("XX") + le16(42) + le32(8)))
        }
    }

    @Test
    fun strip_gpsOverIfd0_throws() {
        assertFails<GpsStripUnsafeException>("GPS IFD overlaps another IFD") {
            strip(pngWithExif(tiffHeader() + gpsPointer(offset = 8)))
        }
    }

    @Test
    fun strip_gpsWrongType_throws() {
        assertFails<GpsStripUnsafeException>("Unexpected GPS pointer format (type 1)") {
            strip(pngWithExif(tiffHeader() + gpsPointer(type = 1)))
        }
    }

    @Test
    fun strip_gpsPastEnd_throws() {
        assertFails<GpsStripUnsafeException>("GPS pointer is out of range") {
            strip(pngWithExif(tiffHeader() + gpsPointer(offset = 1000)))
        }
    }
}
