package com.pureframe.exif.data.local.stripper

import androidx.exifinterface.media.ExifInterface
import com.pureframe.exif.data.model.GpsStripUnsafeException
import com.pureframe.exif.data.model.StripMode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.random.Random

/**
 * Regression tests for the 2026-11 privacy audit. Most cases below once leaked
 * data or failed open; the rest pin behaviour the fixes must not break.
 */
class StripperPrivacyRegressionTest {

    private fun rd16(d: ByteArray, o: Int) = (d[o].toInt() and 0xFF) or ((d[o + 1].toInt() and 0xFF) shl 8)

    private val soi = bytes(0xFF, 0xD8)
    private val eoi = bytes(0xFF, 0xD9)
    private val dqt = jpegSegment(0xDB, ByteArray(65) { if (it == 0) 0 else 1 })
    private val sof0 = jpegSegment(0xC0, bytes(8, 0, 1, 0, 1, 1, 1, 0x11, 0))
    private val sos = jpegSegment(0xDA, bytes(1, 1, 0, 0, 0x3F, 0))
    private val entropy = bytes(0x12, 0x34, 0xFF, 0x00, 0x56)

    private fun jpeg(vararg preSos: ByteArray, afterScan: ByteArray = eoi): ByteArray {
        var out = soi
        preSos.forEach { out += it }
        return out + dqt + sof0 + sos + entropy + afterScan
    }

    private fun stripJpeg(input: ByteArray, mode: StripMode) =
        ByteArrayOutputStream().also { JpegStripper.strip(ByteArrayInputStream(input), it, mode) }.toByteArray()

    private fun stripPng(input: ByteArray, mode: StripMode) =
        ByteArrayOutputStream().also { PngStripper.strip(ByteArrayInputStream(input), it, mode) }.toByteArray()

    /**
     * Little-endian TIFF with a GPS IFD holding GPSLatitudeRef ("N") and
     * GPSLatitude (37/1, 46/1, 3012/100). Returns the TIFF bytes, the GPS IFD
     * offset, and the offset of the latitude values.
     */
    private data class Tiff(val bytes: ByteArray, val gpsOffset: Int, val latOffset: Int)

    private fun tiffWithGps(pointerType: Int = 4, gpsFirst: Boolean = false, latOffsetOverride: Int? = null): Tiff {
        val header = latin1("II") + le16(42)
        val gpsIfdLen = 2 + 2 * 12 + 4
        val ifd0Len = 2 + 2 * 12 + 4
        val ifd0Off: Int
        val gpsOff: Int
        if (!gpsFirst) {
            ifd0Off = 8; gpsOff = 8 + ifd0Len
        } else {
            gpsOff = 8; ifd0Off = 8 + gpsIfdLen + 24
        }
        val latOff = gpsOff + gpsIfdLen
        val make = latin1("Pixel\u0000")
        val makeOff = if (!gpsFirst) latOff + 24 else ifd0Off + ifd0Len
        // IFD0: Make (out-of-line ASCII) + GPS pointer
        val ifd0 = le16(2) +
            le16(0x010F) + le16(2) + le32(make.size) + le32(makeOff) +
            le16(0x8825) + le16(pointerType) + le32(1) + le32(gpsOff) +
            le32(0)
        val gpsIfd = le16(2) +
            le16(0x0001) + le16(2) + le32(2) + bytes('N'.code, 0, 0, 0) +
            le16(0x0002) + le16(5) + le32(3) + le32(latOffsetOverride ?: latOff) +
            le32(0)
        val lat = le32(37) + le32(1) + le32(46) + le32(1) + le32(3012) + le32(100)
        val body = if (!gpsFirst) header + le32(ifd0Off) + ifd0 + gpsIfd + lat + make
        else header + le32(ifd0Off) + gpsIfd + lat + ifd0 + make
        return Tiff(body, gpsOff, latOff)
    }

    private fun exifApp1(tiff: ByteArray) = jpegSegment(0xE1, exifPrefix + tiff)

    private fun assertGpsWiped(tiffBytes: ByteArray, gpsOffset: Int, latOffset: Int) {
        assertEquals("GPS entry count", 0, rd16(tiffBytes, gpsOffset))
        val table = tiffBytes.copyOfRange(gpsOffset, gpsOffset + 2 + 2 * 12 + 4)
        assertTrue("GPS entries must be zeroed", table.all { it == 0.toByte() })
        val lat = tiffBytes.copyOfRange(latOffset, latOffset + 24)
        assertTrue("Latitude values must be zeroed", lat.all { it == 0.toByte() })
    }

    private fun tiffOf(out: ByteArray): ByteArray {
        val start = indexOf(out, exifPrefix) + exifPrefix.size
        return out.copyOfRange(start, out.size)
    }

    /** GPS-only mode must refuse the block, and for the expected reason. */
    private fun assertRejected(message: String, tiff: ByteArray) {
        assertFails<GpsStripUnsafeException>(message) { stripJpeg(jpeg(exifApp1(tiff)), StripMode.GPS_ONLY) }
    }

    @Test
    fun gpsOnly_gpsWiped_makeKept() {
        val t = tiffWithGps()
        val out = stripJpeg(jpeg(exifApp1(t.bytes)), StripMode.GPS_ONLY)
        assertGpsWiped(tiffOf(out), t.gpsOffset, t.latOffset)
        assertTrue("Camera make must survive", contains(out, "Pixel"))
    }

    @Test
    fun gpsOnly_ifdTypePointer_wiped() {
        val t = tiffWithGps(pointerType = 13)
        val out = stripJpeg(jpeg(exifApp1(t.bytes)), StripMode.GPS_ONLY)
        assertGpsWiped(tiffOf(out), t.gpsOffset, t.latOffset)
    }

    @Test
    fun gpsOnly_gpsBeforeIfd0_wiped() {
        val t = tiffWithGps(gpsFirst = true)
        val out = stripJpeg(jpeg(exifApp1(t.bytes)), StripMode.GPS_ONLY)
        assertGpsWiped(tiffOf(out), t.gpsOffset, t.latOffset)
    }

    @Test
    fun gpsOnly_xmpIptcC2pa_dropped() {
        val xmp = jpegSegment(0xE1, latin1("http://ns.adobe.com/xap/1.0/\u0000<x:xmpmeta exif:GPSLatitude=\"37,46.502N\"/>"))
        val iptc = jpegSegment(0xED, latin1("Photoshop 3.0\u00008BIM City=Springfield"))
        val c2pa = jpegSegment(0xEB, latin1("JP\u0000\u0001jumbc2pa.manifest"))
        val out = stripJpeg(jpeg(exifApp1(tiffWithGps().bytes), xmp, iptc, c2pa), StripMode.GPS_ONLY)
        assertFalse(contains(out, "GPSLatitude"))
        assertFalse(contains(out, "Springfield"))
        assertFalse(contains(out, "c2pa"))
    }

    @Test
    fun gpsOnly_redactedValues_headerKept() {
        // Android's media redaction zeroes value bytes; a zero offset must be skipped.
        val t = tiffWithGps(latOffsetOverride = 0)
        val out = stripJpeg(jpeg(exifApp1(t.bytes)), StripMode.GPS_ONLY)
        val tiff = tiffOf(out)
        assertArrayEquals("TIFF header intact", t.bytes.copyOfRange(0, 8), tiff.copyOfRange(0, 8))
        assertEquals(0, rd16(tiff, t.gpsOffset))
    }

    @Test
    fun gpsOnly_nullPointer_unchanged() {
        val header = tiffHeader()
        val ifd0 = le16(1) + le16(0x8825) + le16(4) + le32(1) + le32(0) + le32(0)
        val app1 = exifApp1(header + ifd0)
        val input = jpeg(app1)
        assertArrayEquals(input, stripJpeg(input, StripMode.GPS_ONLY))
    }

    @Test
    fun gpsOnly_valuePastEnd_throws() {
        assertRejected("GPS value is out of range", tiffWithGps(latOffsetOverride = 5000).bytes)
    }

    @Test
    fun gpsOnly_unknownType_throws() {
        val t = tiffWithGps().bytes
        // Set GPSLatitude type (second GPS entry, +2) to an undefined TIFF type.
        val typeOffset = 8 + (2 + 2 * 12 + 4) + 2 + 12 + 2
        t[typeOffset] = 99
        assertRejected("Unknown GPS value type 99", t)
    }

    @Test
    fun gpsOnly_iptcAndMakerNote_dropped() {
        val make = latin1("Pixel\u0000")
        val iptc = latin1("City=Springfield")
        val makerNote = latin1("Panasonic\u0000Landmark=Springfield")
        val ifd0Off = 8
        val exifOff = ifd0Off + 2 + 3 * 12 + 4
        val makeOff = exifOff + 2 + 12 + 4
        val iptcOff = makeOff + make.size
        val noteOff = iptcOff + iptc.size
        val tiff = tiffHeader(ifd0Off) +
            le16(3) + ifdEntry(0x010F, 2, make.size, makeOff) + ifdEntry(0x83BB, 7, iptc.size, iptcOff) +
            ifdEntry(0x8769, 4, 1, exifOff) + le32(0) +
            le16(1) + ifdEntry(0x927C, 7, makerNote.size, noteOff) + le32(0) +
            make + iptc + makerNote

        val out = tiffOf(stripJpeg(jpeg(exifApp1(tiff)), StripMode.GPS_ONLY))

        assertFalse(contains(out, "Springfield"))
        assertTrue(contains(out, "Pixel"))
        // IFD0 keeps Make and the Exif pointer in order; the Exif IFD is left empty.
        assertEquals(2, rd16(out, ifd0Off))
        assertEquals(0x010F, rd16(out, ifd0Off + 2))
        assertEquals(0x8769, rd16(out, ifd0Off + 2 + 12))
        assertEquals(0, rd16(out, exifOff))
    }

    @Test
    fun gpsOnly_oversizedMakerNote_dropped() {
        // The MakerNote claims 4000 bytes starting at IFD0's table, so it runs over
        // both IFD tables and past the block. It must be dropped and zeroed without
        // failing the export or touching the tables.
        val make = latin1("Pixel\u0000")
        val note = latin1("Landmark=Springfield")
        val ifd0Off = 8 + make.size
        val exifOff = ifd0Off + 2 + 2 * 12 + 4
        val tiff = tiffHeader(ifd0Off) + make +
            le16(2) + ifdEntry(0x010F, 2, make.size, 8) + ifdEntry(0x8769, 4, 1, exifOff) + le32(0) +
            le16(1) + ifdEntry(0x927C, 7, 4000, ifd0Off) + le32(0) +
            note

        val out = tiffOf(stripJpeg(jpeg(exifApp1(tiff)), StripMode.GPS_ONLY))

        assertFalse(contains(out, "Springfield"))
        assertTrue(contains(out, "Pixel"))
        assertEquals(2, rd16(out, ifd0Off))
        assertEquals(0x010F, rd16(out, ifd0Off + 2))
        assertEquals(0x8769, rd16(out, ifd0Off + 2 + 12))
        assertEquals(0, rd16(out, exifOff))
    }

    @Test
    fun gpsOnly_makerNotePastEnd_throws() {
        val note = latin1("Landmark=Springfield")
        val tiff = tiffHeader() +
            le16(1) + ifdEntry(0x927C, 7, note.size, 5000) + le32(0) + note
        assertRejected("EXIF value is out of range", tiff)
    }

    @Test
    fun gpsOnly_emptyGpsBeforeExif_throws() {
        // Clearing the empty GPS IFD's next pointer would wipe the Exif IFD count
        // that starts right after it, hiding the MakerNote from the scrubber.
        val ifd0Off = 8
        val gpsOff = ifd0Off + 2 + 2 * 12 + 4
        val exifOff = gpsOff + 2
        val tiff = tiffHeader(ifd0Off) +
            le16(2) + ifdEntry(0x8769, 4, 1, exifOff) + ifdEntry(0x8825, 4, 1, gpsOff) + le32(0) +
            le16(0) +
            le16(1) + ifdEntry(0x927C, 7, 20, exifOff + 18) + le32(0) + latin1("Landmark=Springfield")
        assertRejected("GPS IFD overlaps another IFD", tiff)
    }

    @Test
    fun gpsOnly_twoExifIfds_throws() {
        val ifd0Off = 8
        val exifA = ifd0Off + 2 + 2 * 12 + 4
        val exifB = exifA + 6
        val tiff = tiffHeader(ifd0Off) +
            le16(2) + ifdEntry(0x8769, 4, 1, exifA) + ifdEntry(0x8769, 4, 1, exifB) + le32(0) +
            le16(0) + le32(0) + le16(0) + le32(0)
        assertRejected("More than one Exif IFD", tiff)
    }

    @Test
    fun gpsOnly_twoGpsIfds_throws() {
        // IFD0 and the Exif IFD point to different GPS IFDs.
        val ifd0Off = 8
        val exifOff = ifd0Off + 2 + 2 * 12 + 4
        val gpsA = exifOff + 2 + 12 + 4
        val gpsB = gpsA + 6
        val tiff = tiffHeader(ifd0Off) +
            le16(2) + ifdEntry(0x8769, 4, 1, exifOff) + ifdEntry(0x8825, 4, 1, gpsA) + le32(0) +
            le16(1) + ifdEntry(0x8825, 4, 1, gpsB) + le32(0) +
            le16(0) + le32(0) + le16(0) + le32(0)
        assertRejected("More than one GPS IFD", tiff)
    }

    @Test
    fun gpsOnly_pointerInExif_wiped() {
        val ifd0Off = 8
        val exifOff = ifd0Off + 2 + 12 + 4
        val gpsOff = exifOff + 2 + 12 + 4
        val latOff = gpsOff + 2 + 12 + 4
        val tiff = tiffHeader(ifd0Off) +
            le16(1) + ifdEntry(0x8769, 4, 1, exifOff) + le32(0) +
            le16(1) + ifdEntry(0x8825, 4, 1, gpsOff) + le32(0) +
            le16(1) + ifdEntry(0x0002, 5, 3, latOff) + le32(0) +
            le32(37) + le32(1) + le32(46) + le32(1) + le32(3012) + le32(100)

        val out = tiffOf(stripJpeg(jpeg(exifApp1(tiff)), StripMode.GPS_ONLY))

        assertEquals(0, rd16(out, gpsOff))
        assertTrue(out.copyOfRange(latOff, latOff + 24).all { it == 0.toByte() })
    }

    @Test
    fun gpsOnly_samePointerTwice_wiped() {
        // Some writers repeat the GPS pointer in the Exif IFD. That is one GPS IFD, not two.
        val ifd0Off = 8
        val exifOff = ifd0Off + 2 + 2 * 12 + 4
        val gpsOff = exifOff + 2 + 12 + 4
        val latOff = gpsOff + 2 + 12 + 4
        val tiff = tiffHeader(ifd0Off) +
            le16(2) + ifdEntry(0x8769, 4, 1, exifOff) + ifdEntry(0x8825, 4, 1, gpsOff) + le32(0) +
            le16(1) + ifdEntry(0x8825, 4, 1, gpsOff) + le32(0) +
            le16(1) + ifdEntry(0x0002, 5, 3, latOff) + le32(0) +
            le32(37) + le32(1) + le32(46) + le32(1) + le32(3012) + le32(100)

        val out = stripJpeg(jpeg(exifApp1(tiff)), StripMode.GPS_ONLY)

        val expected = tiff.copyOfRange(0, gpsOff) + ByteArray(tiff.size - gpsOff)
        assertArrayEquals(jpeg(exifApp1(expected)), out)
    }

    @Test
    fun gpsOnly_pointerInIfd1_wiped() {
        val ifd0Off = 8
        val ifd1Off = ifd0Off + 2 + 4
        val gpsOff = ifd1Off + 2 + 12 + 4
        val latOff = gpsOff + 2 + 12 + 4
        val tiff = tiffHeader(ifd0Off) +
            le16(0) + le32(ifd1Off) +
            le16(1) + ifdEntry(0x8825, 4, 1, gpsOff) + le32(0) +
            le16(1) + ifdEntry(0x0002, 5, 3, latOff) + le32(0) +
            le32(37) + le32(1) + le32(46) + le32(1) + le32(3012) + le32(100)

        val out = stripJpeg(jpeg(exifApp1(tiff)), StripMode.GPS_ONLY)

        val expected = tiff.copyOfRange(0, gpsOff) + ByteArray(tiff.size - gpsOff)
        assertArrayEquals(jpeg(exifApp1(expected)), out)
    }

    @Test
    fun gpsOnly_dropBeforeIfd1_keepsNextPointer() {
        // Dropping the IPTC entry moves IFD0's next pointer up; the thumbnail IFD must stay reachable.
        val iptc = latin1("City=Springfield")
        val ifd0Off = 8
        val iptcOff = ifd0Off + 2 + 2 * 12 + 4
        val ifd1Off = iptcOff + iptc.size
        val iso = ifdEntry(0x8827, 3, 1, 100)
        val ifd1 = le16(1) + ifdEntry(0x0103, 3, 1, 6) + le32(0)
        val tiff = tiffHeader(ifd0Off) +
            le16(2) + ifdEntry(0x83BB, 7, iptc.size, iptcOff) + iso + le32(ifd1Off) + iptc + ifd1

        val out = stripJpeg(jpeg(exifApp1(tiff)), StripMode.GPS_ONLY)

        val expected = tiffHeader(ifd0Off) + le16(1) + iso + le32(ifd1Off) + ByteArray(12) + ByteArray(iptc.size) + ifd1
        assertArrayEquals(jpeg(exifApp1(expected)), out)
    }

    /**
     * Nine IFDs of 1000 MakerNotes that all claim the same 64 MB. Zeroing them one
     * at a time would write over 500 GB; merged, it is one pass over the block per
     * IFD. Real blocks are at most 4 MB, but the larger size makes the gap obvious.
     */
    @Test(timeout = 2_000)
    fun scrub_repeatedValues_zeroedOnce() {
        val ifdSize = 2 + 1000 * 12 + 4
        val dataOff = 8 + 9 * ifdSize
        val tiff = ByteArray(64 * 1024 * 1024) { 0x41 }
        val makerNote = ifdEntry(0x927C, 7, tiff.size - dataOff, dataOff)
        tiffHeader().copyInto(tiff)
        for (i in 0 until 9) {
            val start = 8 + i * ifdSize
            le16(1000).copyInto(tiff, start)
            for (k in 0 until 1000) makerNote.copyInto(tiff, start + 2 + k * 12)
            le32(if (i < 7) start + ifdSize else 0).copyInto(tiff, start + ifdSize - 4)
        }
        // IFD0 starts with the Exif pointer, so the ninth IFD does not lengthen the chain.
        ifdEntry(0x8769, 4, 1, 8 + 8 * ifdSize).copyInto(tiff, 10)

        TiffGpsScrubber.scrub(tiff)

        assertTrue((dataOff until tiff.size).all { tiff[it] == 0.toByte() })
    }

    @Test
    fun gpsOnly_longChain_throws() {
        // Nine chained empty IFDs; the scrubber follows at most eight.
        var tiff = tiffHeader()
        for (i in 0 until 9) tiff += le16(0) + le32(if (i < 8) 8 + (i + 1) * 6 else 0)
        assertRejected("Too many chained IFDs", tiff)
    }

    @Test
    fun gpsOnly_badExifPointer_throws() {
        val tiff = tiffHeader() + le16(1) + ifdEntry(0x8769, 4, 1, 5000) + le32(0)
        assertRejected("Exif IFD is out of range", tiff)
    }

    @Test
    fun gpsOnly_exifInIfd1_wiped() {
        // ExifInterface follows an Exif pointer in the thumbnail IFD, so the scrubber must too.
        val ifd0Off = 8
        val ifd1Off = ifd0Off + 2 + 4
        val exifOff = ifd1Off + 2 + 12 + 4
        val gpsOff = exifOff + 2 + 12 + 4
        val latOff = gpsOff + 2 + 12 + 4
        val tiff = tiffHeader(ifd0Off) +
            le16(0) + le32(ifd1Off) +
            le16(1) + ifdEntry(0x8769, 4, 1, exifOff) + le32(0) +
            le16(1) + ifdEntry(0x8825, 4, 1, gpsOff) + le32(0) +
            le16(1) + ifdEntry(0x0002, 5, 3, latOff) + le32(0) +
            le32(37) + le32(1) + le32(46) + le32(1) + le32(3012) + le32(100)

        val out = tiffOf(stripJpeg(jpeg(exifApp1(tiff)), StripMode.GPS_ONLY))

        assertEquals(0, rd16(out, gpsOff))
        assertTrue(out.copyOfRange(latOff, latOff + 24).all { it == 0.toByte() })
    }

    @Test
    fun gpsOnly_gpsAfterExif_throws() {
        // The Exif IFD's next pointer leads to an IFD holding a GPS pointer. The
        // Exif IFD needs an entry, because ExifInterface stops at an empty one.
        val ifd0Off = 8
        val exifOff = ifd0Off + 2 + 12 + 4
        val sideOff = exifOff + 2 + 12 + 4
        val gpsOff = sideOff + 2 + 12 + 4
        val latOff = gpsOff + 2 + 12 + 4
        val tiff = tiffHeader(ifd0Off) +
            le16(1) + ifdEntry(0x8769, 4, 1, exifOff) + le32(0) +
            le16(1) + ifdEntry(0x8827, 3, 1, 100) + le32(sideOff) +
            le16(1) + ifdEntry(0x8825, 4, 1, gpsOff) + le32(0) +
            le16(1) + ifdEntry(0x0002, 5, 3, latOff) + le32(0) +
            le32(37) + le32(1) + le32(46) + le32(1) + le32(3012) + le32(100)
        assertRejected("Linked IFD holds more metadata", tiff)
    }

    @Test
    fun gpsOnly_xmpInInterop_throws() {
        val ifd0Off = 8
        val exifOff = ifd0Off + 2 + 12 + 4
        val interopOff = exifOff + 2 + 12 + 4
        val tiff = tiffHeader(ifd0Off) +
            le16(1) + ifdEntry(0x8769, 4, 1, exifOff) + le32(0) +
            le16(1) + ifdEntry(0xA005, 4, 1, interopOff) + le32(0) +
            le16(1) + le16(0x02BC) + le16(7) + le32(4) + latin1("<x:x") + le32(0)
        assertRejected("Linked IFD holds more metadata", tiff)
    }

    @Test
    fun gpsOnly_iptcInSubIfd_throws() {
        val ifd0Off = 8
        val subOff = ifd0Off + 2 + 12 + 4
        val tiff = tiffHeader(ifd0Off) +
            le16(1) + ifdEntry(0x014A, 4, 1, subOff) + le32(0) +
            le16(1) + le16(0x83BB) + le16(7) + le32(4) + latin1("City") + le32(0)
        assertRejected("Linked IFD holds more metadata", tiff)
    }

    @Test
    fun gpsOnly_interopInIfd1_throws() {
        // IFD1 doubles as the Exif IFD, and its Interop IFD holds XMP.
        val ifd0Off = 8
        val ifd1Off = ifd0Off + 2 + 12 + 4
        val interopOff = ifd1Off + 2 + 12 + 4
        val tiff = tiffHeader(ifd0Off) +
            le16(1) + ifdEntry(0x8769, 4, 1, ifd1Off) + le32(ifd1Off) +
            le16(1) + ifdEntry(0xA005, 4, 1, interopOff) + le32(0) +
            le16(1) + le16(0x02BC) + le16(7) + le32(4) + latin1("<x:x") + le32(0)
        assertRejected("Linked IFD holds more metadata", tiff)
    }

    @Test
    fun gpsOnly_iptcInSecondSubIfd_throws() {
        val ifd0Off = 8
        val arrayOff = ifd0Off + 2 + 12 + 4
        val subA = arrayOff + 8
        val subB = subA + 2 + 4
        val tiff = tiffHeader(ifd0Off) +
            le16(1) + ifdEntry(0x014A, 4, 2, arrayOff) + le32(0) +
            le32(subA) + le32(subB) +
            le16(0) + le32(0) +
            le16(1) + le16(0x83BB) + le16(7) + le32(4) + latin1("City") + le32(0)
        assertRejected("Linked IFD holds more metadata", tiff)
    }

    @Test
    fun gpsOnly_shortInterop_throws() {
        // Readers decode a SHORT pointer from the first two bytes, not all four.
        val ifd0Off = 8
        val exifOff = ifd0Off + 2 + 12 + 4
        val tiff = tiffHeader(ifd0Off) +
            le16(1) + ifdEntry(0x8769, 4, 1, exifOff) + le32(0) +
            le16(1) + ifdEntry(0xA005, 3, 1, exifOff) + le32(0)
        assertRejected("Unexpected Interop pointer format (type 3)", tiff)
    }

    @Test
    fun gpsOnly_dropRevealsIfd_throws() {
        // The Interop IFD claims 1029 entries, too many to fit, so the checks skip
        // it. Zeroing the dropped MakerNote clears the high byte of that count,
        // which leaves a valid 5-entry IFD with a GPS pointer in its second entry.
        val ifd0Off = 8
        val exifOff = ifd0Off + 2 + 12 + 4
        val interopOff = exifOff + 2 + 2 * 12 + 4
        val gpsOff = interopOff + 2 + 5 * 12 + 4
        val latOff = gpsOff + 2 + 12 + 4
        val filler = ifdEntry(0x1000, 3, 1, 0)
        val tiff = tiffHeader(ifd0Off) +
            le16(1) + ifdEntry(0x8769, 4, 1, exifOff) + le32(0) +
            le16(2) + ifdEntry(0x927C, 7, 5, interopOff + 1) + ifdEntry(0xA005, 4, 1, interopOff) + le32(0) +
            le16(1029) + filler + ifdEntry(0x8825, 4, 1, gpsOff) + filler + filler + filler + le32(0) +
            le16(1) + ifdEntry(0x0002, 5, 3, latOff) + le32(0) +
            le32(37) + le32(1) + le32(46) + le32(1) + le32(3012) + le32(100)
        assertRejected("Linked IFD holds more metadata", tiff)
    }

    @Test
    fun gpsOnly_interop_kept() {
        // A normal Interop IFD ("R98") must not trip the check on IFDs behind the Exif IFD.
        val ifd0Off = 8
        val exifOff = ifd0Off + 2 + 12 + 4
        val interopOff = exifOff + 2 + 12 + 4
        val tiff = tiffHeader(ifd0Off) +
            le16(1) + ifdEntry(0x8769, 4, 1, exifOff) + le32(0) +
            le16(1) + ifdEntry(0xA005, 4, 1, interopOff) + le32(0) +
            le16(1) + le16(0x0001) + le16(2) + le32(4) + latin1("R98\u0000") + le32(0)

        val out = tiffOf(stripJpeg(jpeg(exifApp1(tiff)), StripMode.GPS_ONLY))

        assertArrayEquals(tiff, out.copyOfRange(0, tiff.size))
    }

    @Test
    fun gpsOnly_bigEndian_wiped() {
        fun beEntry(tag: Int, type: Int, count: Int, value: Int) = be16(tag) + be16(type) + be32(count) + be32(value)
        val ifd0Off = 8
        val gpsOff = ifd0Off + 2 + 2 * 12 + 4
        val latOff = gpsOff + 2 + 12 + 4
        val makeOff = latOff + 24
        val tiff = latin1("MM") + be16(42) + be32(ifd0Off) +
            be16(2) + beEntry(0x010F, 2, 6, makeOff) + beEntry(0x8825, 4, 1, gpsOff) + be32(0) +
            be16(1) + beEntry(0x0002, 5, 3, latOff) + be32(0) +
            be32(37) + be32(1) + be32(46) + be32(1) + be32(3012) + be32(100) +
            latin1("Pixel\u0000")

        val out = tiffOf(stripJpeg(jpeg(exifApp1(tiff)), StripMode.GPS_ONLY))

        assertEquals(0, rd16(out, gpsOff))
        assertTrue(out.copyOfRange(gpsOff, makeOff).all { it == 0.toByte() })
        assertTrue(contains(out, "Pixel"))
    }

    @Test
    fun all_jpeg_allowlistOnly() {
        val jfif = jpegSegment(0xE0, latin1("JFIF\u0000\u0001\u0001\u0000\u0000\u0001\u0000\u0001\u0000\u0000"))
        val icc = jpegSegment(0xE2, latin1("ICC_PROFILE\u0000\u0001\u0001profile"))
        val adobe = jpegSegment(0xEE, latin1("Adobe\u0000d\u0000\u0000\u0000\u0000\u0001"))
        val mpf = jpegSegment(0xE2, latin1("MPF\u0000II*\u0000"))
        val c2pa = jpegSegment(0xEB, latin1("JP\u0000\u0001jumbc2pa.manifest"))
        val ducky = jpegSegment(0xEC, latin1("Ducky\u0000copyright"))
        val com = jpegSegment(0xFE, latin1("owner: alice"))
        val out = stripJpeg(jpeg(jfif, icc, adobe, exifApp1(tiffWithGps().bytes), mpf, c2pa, ducky, com), StripMode.ALL)

        assertArrayEquals(jpeg(jfif, icc, adobe), out)
    }

    @Test
    fun all_jpeg_exifBetweenScans_dropped() {
        val lateExif = exifApp1(tiffWithGps().bytes)
        val dht = jpegSegment(0xC4, bytes(0x10, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0))
        val input = jpeg(afterScan = lateExif + dht + sos + entropy + eoi)
        val out = stripJpeg(input, StripMode.ALL)
        assertFalse(contains(out, "Exif\u0000\u0000"))
        assertArrayEquals(jpeg(afterScan = dht + sos + entropy + eoi), out)
    }

    @Test
    fun all_jpeg_fillBeforeEoi_accepted() {
        val out = stripJpeg(jpeg(afterScan = bytes(0xFF, 0xFF, 0xFF, 0xD9)), StripMode.ALL)
        assertArrayEquals(jpeg(), out)
    }

    @Test
    fun all_jpeg_trailer_dropped() {
        val trailer = latin1("SEFHvendor-trailer ftypmp42")
        val out = stripJpeg(jpeg(afterScan = eoi + trailer), StripMode.ALL)
        assertArrayEquals(jpeg(), out)
    }

    private val ihdr = pngChunk("IHDR", bytes(0, 0, 0, 1, 0, 0, 0, 1, 8, 2, 0, 0, 0))
    private val idat = pngChunk("IDAT", bytes(0x78, 0x9C, 0x63, 0, 0, 0, 2, 0, 1))
    private val iend = pngChunk("IEND", ByteArray(0))

    private fun png(vararg extra: ByteArray, trailer: ByteArray = ByteArray(0)): ByteArray {
        var out = pngSignature + ihdr
        extra.forEach { out += it }
        return out + idat + iend + trailer
    }

    @Test
    fun all_png_allowlistOnly() {
        val srgb = pngChunk("sRGB", bytes(0))
        val phys = pngChunk("pHYs", bytes(0, 0, 0x0B, 0x13, 0, 0, 0x0B, 0x13, 1))
        val cabx = pngChunk("caBX", latin1("jumbc2pa.manifest"))
        val priv = pngChunk("prVt", latin1("owner=alice"))
        val text = pngChunk("tEXt", latin1("Author\u0000alice"))
        val exif = pngChunk("eXIf", tiffWithGps().bytes)
        val out = stripPng(png(srgb, phys, cabx, priv, text, exif, trailer = latin1("trailing")), StripMode.ALL)
        assertArrayEquals(png(srgb, phys), out)
    }

    @Test
    fun png_animationChunks_kept() {
        val actl = pngChunk("acTL", be32(2) + be32(0))
        val fctl = pngChunk("fcTL", be32(0) + be32(1) + be32(1) + be32(0) + be32(0) + be16(1) + be16(10) + bytes(0, 0))
        val fdat = pngChunk("fdAT", be32(1) + bytes(0x78, 0x9C, 0x63, 0, 0, 0, 2, 0, 1))
        val input = pngSignature + ihdr + actl + fctl + idat + fctl + fdat + iend
        for (mode in StripMode.entries) assertArrayEquals(input, stripPng(input, mode))
    }

    @Test
    fun gpsOnly_png_gpsWiped_textDropped() {
        val t = tiffWithGps()
        val itxt = pngChunk("iTXt", latin1("XML:com.adobe.xmp\u0000\u0000\u0000\u0000\u0000exif:GPSLatitude=\"37,46.5N\""))
        val out = stripPng(png(pngChunk("eXIf", t.bytes), itxt), StripMode.GPS_ONLY)
        assertFalse(contains(out, "GPSLatitude"))
        val start = indexOf(out, latin1("eXIf")) + 4
        assertGpsWiped(out.copyOfRange(start, out.size), t.gpsOffset, t.latOffset)
        assertTrue("Camera make must survive", contains(out, "Pixel"))
    }

    /**
     * Mutates valid inputs at random (fixed seed). The strippers must either
     * succeed or throw one of the documented exceptions. A successful output
     * must be a fixed point: stripping it again changes nothing, which shows
     * that nothing outside the policy survived the first pass. ExifInterface,
     * a parser the strippers do not share, must find no location in it either.
     */
    @Test(timeout = 60_000)
    fun mutations_failCleanly() {
        val random = Random(20261128)
        val seeds = listOf(
            jpeg(exifApp1(tiffWithGps().bytes), jpegSegment(0xE2, latin1("ICC_PROFILE\u0000\u0001\u0001x"))) to true,
            png(pngChunk("eXIf", tiffWithGps().bytes), pngChunk("sRGB", bytes(0))) to false
        )
        for ((seed, _) in seeds) assertTrue("ExifInterface must see the seed's location", hasLocation(seed))
        repeat(3000) { i ->
            val (seed, isJpeg) = seeds[i % seeds.size]
            val input = seed.copyOf()
            repeat(1 + random.nextInt(4)) { input[random.nextInt(input.size)] = random.nextInt(256).toByte() }
            for (mode in StripMode.entries) {
                val out = try {
                    if (isJpeg) stripJpeg(input, mode) else stripPng(input, mode)
                } catch (_: IllegalArgumentException) {
                    continue
                } catch (_: IllegalStateException) {
                    continue
                } catch (_: GpsStripUnsafeException) {
                    continue
                } catch (e: Exception) {
                    fail("Unexpected ${e.javaClass.simpleName} for mutation $i in $mode: ${e.message}")
                    return
                }
                val again = if (isJpeg) stripJpeg(out, mode) else stripPng(out, mode)
                assertArrayEquals("Output must be a fixed point (mutation $i, $mode)", out, again)
                assertFalse("Location left behind (mutation $i, $mode)", hasLocation(out))
            }
        }
    }

    private fun hasLocation(image: ByteArray): Boolean {
        val exif = try {
            ExifInterface(ByteArrayInputStream(image))
        } catch (_: VirtualMachineError) {
            return false // A mutated size or link; OutputVerifier refuses such a copy.
        }
        return exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE) != null ||
            exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE_REF) != null
    }
}
