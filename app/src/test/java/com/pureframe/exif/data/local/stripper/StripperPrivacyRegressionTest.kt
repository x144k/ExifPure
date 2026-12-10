package com.pureframe.exif.data.local.stripper

import com.pureframe.exif.data.local.GpsStripUnsafeException
import com.pureframe.exif.data.model.StripMode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import kotlin.random.Random

/**
 * Regression tests for the 2026-11 privacy audit. Each case below once leaked
 * data or failed open. The tests pin the fixed behaviour.
 */
class StripperPrivacyRegressionTest {

    // ---------- byte helpers ----------
    private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun le16(v: Int) = b(v and 0xFF, (v shr 8) and 0xFF)
    private fun le32(v: Int) = b(v and 0xFF, (v shr 8) and 0xFF, (v shr 16) and 0xFF, (v ushr 24) and 0xFF)
    private fun rd16(d: ByteArray, o: Int) = (d[o].toInt() and 0xFF) or ((d[o + 1].toInt() and 0xFF) shl 8)
    private fun latin1(s: String) = s.toByteArray(Charsets.ISO_8859_1)

    private fun seg(marker: Int, payload: ByteArray): ByteArray {
        val len = payload.size + 2
        return b(0xFF, marker, (len shr 8) and 0xFF, len and 0xFF) + payload
    }

    private val soi = b(0xFF, 0xD8)
    private val eoi = b(0xFF, 0xD9)
    private val dqt = seg(0xDB, ByteArray(65) { if (it == 0) 0 else 1 })
    private val sof0 = seg(0xC0, b(8, 0, 1, 0, 1, 1, 1, 0x11, 0))
    private val sos = seg(0xDA, b(1, 1, 0, 0, 0x3F, 0))
    private val entropy = b(0x12, 0x34, 0xFF, 0x00, 0x56)

    private fun jpeg(vararg preSos: ByteArray, afterScan: ByteArray = eoi): ByteArray {
        var out = soi
        preSos.forEach { out += it }
        return out + dqt + sof0 + sos + entropy + afterScan
    }

    private fun stripJpeg(input: ByteArray, mode: StripMode) =
        ByteArrayOutputStream().also { JpegStripper.strip(ByteArrayInputStream(input), it, mode) }.toByteArray()

    private fun stripPng(input: ByteArray, mode: StripMode) =
        ByteArrayOutputStream().also { PngStripper.strip(ByteArrayInputStream(input), it, mode) }.toByteArray()

    private fun indexOf(hay: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..hay.size - needle.size) {
            for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    private fun contains(hay: ByteArray, s: String) = indexOf(hay, latin1(s)) >= 0

    private val exifHeader = latin1("Exif\u0000\u0000")

    /**
     * Little-endian TIFF with a GPS IFD holding GPSLatitudeRef ("N") and
     * GPSLatitude (37/1, 46/1, 3012/100). Returns the TIFF bytes, the GPS IFD
     * offset, and the offset of the latitude values.
     */
    private data class Tiff(val bytes: ByteArray, val gpsOffset: Int, val latOffset: Int)

    private fun tiffWithGps(pointerType: Int = 4, gpsFirst: Boolean = false, latOffsetOverride: Int? = null): Tiff {
        val header = b('I'.code, 'I'.code) + le16(42)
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
            le16(0x0001) + le16(2) + le32(2) + b('N'.code, 0, 0, 0) +
            le16(0x0002) + le16(5) + le32(3) + le32(latOffsetOverride ?: latOff) +
            le32(0)
        val lat = le32(37) + le32(1) + le32(46) + le32(1) + le32(3012) + le32(100)
        val body = if (!gpsFirst) header + le32(ifd0Off) + ifd0 + gpsIfd + lat + make
        else header + le32(ifd0Off) + gpsIfd + lat + ifd0 + make
        return Tiff(body, gpsOff, latOff)
    }

    private fun exifApp1(tiff: ByteArray) = seg(0xE1, exifHeader + tiff)

    private fun assertGpsWiped(tiffBytes: ByteArray, gpsOffset: Int, latOffset: Int) {
        assertEquals("GPS entry count", 0, rd16(tiffBytes, gpsOffset))
        val table = tiffBytes.copyOfRange(gpsOffset, gpsOffset + 2 + 2 * 12 + 4)
        assertTrue("GPS entries must be zeroed", table.all { it == 0.toByte() })
        val lat = tiffBytes.copyOfRange(latOffset, latOffset + 24)
        assertTrue("Latitude values must be zeroed", lat.all { it == 0.toByte() })
    }

    private fun tiffOf(out: ByteArray): ByteArray {
        val start = indexOf(out, exifHeader) + exifHeader.size
        return out.copyOfRange(start, out.size)
    }

    // ---------- GPS-only mode: JPEG ----------

    @Test
    fun gpsOnly_jpeg_wipesEntriesAndValues_keepsCameraInfo() {
        val t = tiffWithGps()
        val out = stripJpeg(jpeg(exifApp1(t.bytes)), StripMode.GPS_ONLY)
        assertGpsWiped(tiffOf(out), t.gpsOffset, t.latOffset)
        assertTrue("Camera make must survive", contains(out, "Pixel"))
    }

    @Test
    fun gpsOnly_jpeg_ifdTypedPointer_isWiped() {
        val t = tiffWithGps(pointerType = 13)
        val out = stripJpeg(jpeg(exifApp1(t.bytes)), StripMode.GPS_ONLY)
        assertGpsWiped(tiffOf(out), t.gpsOffset, t.latOffset)
    }

    @Test
    fun gpsOnly_jpeg_gpsIfdBeforeIfd0_isWiped() {
        val t = tiffWithGps(gpsFirst = true)
        val out = stripJpeg(jpeg(exifApp1(t.bytes)), StripMode.GPS_ONLY)
        assertGpsWiped(tiffOf(out), t.gpsOffset, t.latOffset)
    }

    @Test
    fun gpsOnly_jpeg_dropsXmpIptcAndC2pa() {
        val xmp = seg(0xE1, latin1("http://ns.adobe.com/xap/1.0/\u0000<x:xmpmeta exif:GPSLatitude=\"37,46.502N\"/>"))
        val iptc = seg(0xED, latin1("Photoshop 3.0\u00008BIM City=Springfield"))
        val c2pa = seg(0xEB, latin1("JP\u0000\u0001jumbc2pa.manifest"))
        val out = stripJpeg(jpeg(exifApp1(tiffWithGps().bytes), xmp, iptc, c2pa), StripMode.GPS_ONLY)
        assertFalse(contains(out, "GPSLatitude"))
        assertFalse(contains(out, "Springfield"))
        assertFalse(contains(out, "c2pa"))
    }

    @Test
    fun gpsOnly_jpeg_alreadyRedactedValues_doNotThrowOrCorruptHeader() {
        // Android's media redaction zeroes value bytes; a zero offset must be skipped.
        val t = tiffWithGps(latOffsetOverride = 0)
        val out = stripJpeg(jpeg(exifApp1(t.bytes)), StripMode.GPS_ONLY)
        val tiff = tiffOf(out)
        assertArrayEquals("TIFF header intact", t.bytes.copyOfRange(0, 8), tiff.copyOfRange(0, 8))
        assertEquals(0, rd16(tiff, t.gpsOffset))
    }

    @Test
    fun gpsOnly_jpeg_nullGpsPointer_isNoOp() {
        val header = b('I'.code, 'I'.code) + le16(42) + le32(8)
        val ifd0 = le16(1) + le16(0x8825) + le16(4) + le32(1) + le32(0) + le32(0)
        val app1 = exifApp1(header + ifd0)
        val input = jpeg(app1)
        assertArrayEquals(input, stripJpeg(input, StripMode.GPS_ONLY))
    }

    @Test(expected = GpsStripUnsafeException::class)
    fun gpsOnly_jpeg_valueOutOfRange_failsClosed() {
        stripJpeg(jpeg(exifApp1(tiffWithGps(latOffsetOverride = 5000).bytes)), StripMode.GPS_ONLY)
    }

    @Test(expected = GpsStripUnsafeException::class)
    fun gpsOnly_jpeg_unknownValueType_failsClosed() {
        val t = tiffWithGps().bytes
        // Set GPSLatitude type (second GPS entry, +2) to an undefined TIFF type.
        val typeOffset = 8 + (2 + 2 * 12 + 4) + 2 + 12 + 2
        t[typeOffset] = 99
        stripJpeg(jpeg(exifApp1(t)), StripMode.GPS_ONLY)
    }

    // ---------- GPS-only mode: location outside the GPS IFD ----------

    private fun entry(tag: Int, type: Int, count: Int, value: Int) = le16(tag) + le16(type) + le32(count) + le32(value)

    @Test
    fun gpsOnly_jpeg_dropsIptcAndMakerNoteInsideExif() {
        val make = latin1("Pixel\u0000")
        val iptc = latin1("City=Springfield")
        val makerNote = latin1("Panasonic\u0000Landmark=Springfield")
        val ifd0Off = 8
        val exifOff = ifd0Off + 2 + 3 * 12 + 4
        val makeOff = exifOff + 2 + 12 + 4
        val iptcOff = makeOff + make.size
        val noteOff = iptcOff + iptc.size
        val tiff = b('I'.code, 'I'.code) + le16(42) + le32(ifd0Off) +
            le16(3) + entry(0x010F, 2, make.size, makeOff) + entry(0x83BB, 7, iptc.size, iptcOff) +
            entry(0x8769, 4, 1, exifOff) + le32(0) +
            le16(1) + entry(0x927C, 7, makerNote.size, noteOff) + le32(0) +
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
    fun gpsOnly_jpeg_oversizedMakerNote_isDropped() {
        // The MakerNote claims 4000 bytes starting at IFD0's table, so it runs over
        // both IFD tables and past the block. It must be dropped and zeroed without
        // failing the export or touching the tables.
        val make = latin1("Pixel\u0000")
        val note = latin1("Landmark=Springfield")
        val ifd0Off = 8 + make.size
        val exifOff = ifd0Off + 2 + 2 * 12 + 4
        val tiff = b('I'.code, 'I'.code) + le16(42) + le32(ifd0Off) + make +
            le16(2) + entry(0x010F, 2, make.size, 8) + entry(0x8769, 4, 1, exifOff) + le32(0) +
            le16(1) + entry(0x927C, 7, 4000, ifd0Off) + le32(0) +
            note

        val out = tiffOf(stripJpeg(jpeg(exifApp1(tiff)), StripMode.GPS_ONLY))

        assertFalse(contains(out, "Springfield"))
        assertTrue(contains(out, "Pixel"))
        assertEquals(2, rd16(out, ifd0Off))
        assertEquals(0x010F, rd16(out, ifd0Off + 2))
        assertEquals(0x8769, rd16(out, ifd0Off + 2 + 12))
        assertEquals(0, rd16(out, exifOff))
    }

    @Test(expected = GpsStripUnsafeException::class)
    fun gpsOnly_jpeg_makerNoteOffsetPastEnd_failsClosed() {
        val note = latin1("Landmark=Springfield")
        val tiff = b('I'.code, 'I'.code) + le16(42) + le32(8) +
            le16(1) + entry(0x927C, 7, note.size, 5000) + le32(0) + note
        stripJpeg(jpeg(exifApp1(tiff)), StripMode.GPS_ONLY)
    }

    @Test(expected = GpsStripUnsafeException::class)
    fun gpsOnly_jpeg_emptyGpsIfdBeforeExifIfd_failsClosed() {
        // Clearing the empty GPS IFD's next pointer would wipe the Exif IFD count
        // that starts right after it, hiding the MakerNote from the scrubber.
        val ifd0Off = 8
        val gpsOff = ifd0Off + 2 + 2 * 12 + 4
        val exifOff = gpsOff + 2
        val tiff = b('I'.code, 'I'.code) + le16(42) + le32(ifd0Off) +
            le16(2) + entry(0x8769, 4, 1, exifOff) + entry(0x8825, 4, 1, gpsOff) + le32(0) +
            le16(0) +
            le16(1) + entry(0x927C, 7, 20, exifOff + 18) + le32(0) + latin1("Landmark=Springfield")
        stripJpeg(jpeg(exifApp1(tiff)), StripMode.GPS_ONLY)
    }

    @Test(expected = GpsStripUnsafeException::class)
    fun gpsOnly_jpeg_secondExifIfd_failsClosed() {
        val ifd0Off = 8
        val exifA = ifd0Off + 2 + 2 * 12 + 4
        val exifB = exifA + 6
        val tiff = b('I'.code, 'I'.code) + le16(42) + le32(ifd0Off) +
            le16(2) + entry(0x8769, 4, 1, exifA) + entry(0x8769, 4, 1, exifB) + le32(0) +
            le16(0) + le32(0) + le16(0) + le32(0)
        stripJpeg(jpeg(exifApp1(tiff)), StripMode.GPS_ONLY)
    }

    @Test(expected = GpsStripUnsafeException::class)
    fun gpsOnly_jpeg_secondGpsIfd_failsClosed() {
        // IFD0 and the Exif IFD point to different GPS IFDs.
        val ifd0Off = 8
        val exifOff = ifd0Off + 2 + 2 * 12 + 4
        val gpsA = exifOff + 2 + 12 + 4
        val gpsB = gpsA + 6
        val tiff = b('I'.code, 'I'.code) + le16(42) + le32(ifd0Off) +
            le16(2) + entry(0x8769, 4, 1, exifOff) + entry(0x8825, 4, 1, gpsA) + le32(0) +
            le16(1) + entry(0x8825, 4, 1, gpsB) + le32(0) +
            le16(0) + le32(0) + le16(0) + le32(0)
        stripJpeg(jpeg(exifApp1(tiff)), StripMode.GPS_ONLY)
    }

    @Test
    fun gpsOnly_jpeg_gpsPointerInExifIfd_isWiped() {
        val ifd0Off = 8
        val exifOff = ifd0Off + 2 + 12 + 4
        val gpsOff = exifOff + 2 + 12 + 4
        val latOff = gpsOff + 2 + 12 + 4
        val tiff = b('I'.code, 'I'.code) + le16(42) + le32(ifd0Off) +
            le16(1) + entry(0x8769, 4, 1, exifOff) + le32(0) +
            le16(1) + entry(0x8825, 4, 1, gpsOff) + le32(0) +
            le16(1) + entry(0x0002, 5, 3, latOff) + le32(0) +
            le32(37) + le32(1) + le32(46) + le32(1) + le32(3012) + le32(100)

        val out = tiffOf(stripJpeg(jpeg(exifApp1(tiff)), StripMode.GPS_ONLY))

        assertEquals(0, rd16(out, gpsOff))
        assertTrue(out.copyOfRange(latOff, latOff + 24).all { it == 0.toByte() })
    }

    @Test(expected = GpsStripUnsafeException::class)
    fun gpsOnly_jpeg_longIfdChain_failsClosed() {
        // Nine chained empty IFDs; the scrubber follows at most eight.
        var tiff = b('I'.code, 'I'.code) + le16(42) + le32(8)
        for (i in 0 until 9) tiff += le16(0) + le32(if (i < 8) 8 + (i + 1) * 6 else 0)
        stripJpeg(jpeg(exifApp1(tiff)), StripMode.GPS_ONLY)
    }

    @Test(expected = GpsStripUnsafeException::class)
    fun gpsOnly_jpeg_badExifPointer_failsClosed() {
        val tiff = b('I'.code, 'I'.code) + le16(42) + le32(8) + le16(1) + entry(0x8769, 4, 1, 5000) + le32(0)
        stripJpeg(jpeg(exifApp1(tiff)), StripMode.GPS_ONLY)
    }

    @Test
    fun gpsOnly_jpeg_exifPointerInIfd1_isWiped() {
        // ExifInterface follows an Exif pointer in the thumbnail IFD, so the scrubber must too.
        val ifd0Off = 8
        val ifd1Off = ifd0Off + 2 + 4
        val exifOff = ifd1Off + 2 + 12 + 4
        val gpsOff = exifOff + 2 + 12 + 4
        val latOff = gpsOff + 2 + 12 + 4
        val tiff = b('I'.code, 'I'.code) + le16(42) + le32(ifd0Off) +
            le16(0) + le32(ifd1Off) +
            le16(1) + entry(0x8769, 4, 1, exifOff) + le32(0) +
            le16(1) + entry(0x8825, 4, 1, gpsOff) + le32(0) +
            le16(1) + entry(0x0002, 5, 3, latOff) + le32(0) +
            le32(37) + le32(1) + le32(46) + le32(1) + le32(3012) + le32(100)

        val out = tiffOf(stripJpeg(jpeg(exifApp1(tiff)), StripMode.GPS_ONLY))

        assertEquals(0, rd16(out, gpsOff))
        assertTrue(out.copyOfRange(latOff, latOff + 24).all { it == 0.toByte() })
    }

    private fun assertLinkedIfdRejected(tiff: ByteArray, message: String = "Linked IFD holds more metadata") {
        val e = assertThrows(GpsStripUnsafeException::class.java) {
            stripJpeg(jpeg(exifApp1(tiff)), StripMode.GPS_ONLY)
        }
        assertEquals(message, e.message)
    }

    @Test
    fun gpsOnly_jpeg_gpsBehindExifNextPointer_failsClosed() {
        // The Exif IFD's next pointer leads to an IFD holding a GPS pointer. The
        // Exif IFD needs an entry, because ExifInterface stops at an empty one.
        val ifd0Off = 8
        val exifOff = ifd0Off + 2 + 12 + 4
        val sideOff = exifOff + 2 + 12 + 4
        val gpsOff = sideOff + 2 + 12 + 4
        val latOff = gpsOff + 2 + 12 + 4
        val tiff = b('I'.code, 'I'.code) + le16(42) + le32(ifd0Off) +
            le16(1) + entry(0x8769, 4, 1, exifOff) + le32(0) +
            le16(1) + entry(0x8827, 3, 1, 100) + le32(sideOff) +
            le16(1) + entry(0x8825, 4, 1, gpsOff) + le32(0) +
            le16(1) + entry(0x0002, 5, 3, latOff) + le32(0) +
            le32(37) + le32(1) + le32(46) + le32(1) + le32(3012) + le32(100)
        assertLinkedIfdRejected(tiff)
    }

    @Test
    fun gpsOnly_jpeg_xmpInInteropIfd_failsClosed() {
        val ifd0Off = 8
        val exifOff = ifd0Off + 2 + 12 + 4
        val interopOff = exifOff + 2 + 12 + 4
        val tiff = b('I'.code, 'I'.code) + le16(42) + le32(ifd0Off) +
            le16(1) + entry(0x8769, 4, 1, exifOff) + le32(0) +
            le16(1) + entry(0xA005, 4, 1, interopOff) + le32(0) +
            le16(1) + le16(0x02BC) + le16(7) + le32(4) + latin1("<x:x") + le32(0)
        assertLinkedIfdRejected(tiff)
    }

    @Test
    fun gpsOnly_jpeg_iptcInSubIfd_failsClosed() {
        val ifd0Off = 8
        val subOff = ifd0Off + 2 + 12 + 4
        val tiff = b('I'.code, 'I'.code) + le16(42) + le32(ifd0Off) +
            le16(1) + entry(0x014A, 4, 1, subOff) + le32(0) +
            le16(1) + le16(0x83BB) + le16(7) + le32(4) + latin1("City") + le32(0)
        assertLinkedIfdRejected(tiff)
    }

    @Test
    fun gpsOnly_jpeg_interopInIfd1_failsClosed() {
        // IFD1 doubles as the Exif IFD, and its Interop IFD holds XMP.
        val ifd0Off = 8
        val ifd1Off = ifd0Off + 2 + 12 + 4
        val interopOff = ifd1Off + 2 + 12 + 4
        val tiff = b('I'.code, 'I'.code) + le16(42) + le32(ifd0Off) +
            le16(1) + entry(0x8769, 4, 1, ifd1Off) + le32(ifd1Off) +
            le16(1) + entry(0xA005, 4, 1, interopOff) + le32(0) +
            le16(1) + le16(0x02BC) + le16(7) + le32(4) + latin1("<x:x") + le32(0)
        assertLinkedIfdRejected(tiff)
    }

    @Test
    fun gpsOnly_jpeg_iptcInSecondSubIfd_failsClosed() {
        val ifd0Off = 8
        val arrayOff = ifd0Off + 2 + 12 + 4
        val subA = arrayOff + 8
        val subB = subA + 2 + 4
        val tiff = b('I'.code, 'I'.code) + le16(42) + le32(ifd0Off) +
            le16(1) + entry(0x014A, 4, 2, arrayOff) + le32(0) +
            le32(subA) + le32(subB) +
            le16(0) + le32(0) +
            le16(1) + le16(0x83BB) + le16(7) + le32(4) + latin1("City") + le32(0)
        assertLinkedIfdRejected(tiff)
    }

    @Test
    fun gpsOnly_jpeg_shortInteropPointer_failsClosed() {
        // Readers decode a SHORT pointer from the first two bytes, not all four.
        val ifd0Off = 8
        val exifOff = ifd0Off + 2 + 12 + 4
        val tiff = b('I'.code, 'I'.code) + le16(42) + le32(ifd0Off) +
            le16(1) + entry(0x8769, 4, 1, exifOff) + le32(0) +
            le16(1) + entry(0xA005, 3, 1, exifOff) + le32(0)
        assertLinkedIfdRejected(tiff, "Unexpected Interop pointer format (type 3)")
    }

    @Test
    fun gpsOnly_jpeg_dropRevealsLinkedIfd_failsClosed() {
        // The Interop IFD claims 1029 entries, too many to fit, so the checks skip
        // it. Zeroing the dropped MakerNote clears the high byte of that count,
        // which leaves a valid 5-entry IFD with a GPS pointer in its second entry.
        val ifd0Off = 8
        val exifOff = ifd0Off + 2 + 12 + 4
        val interopOff = exifOff + 2 + 2 * 12 + 4
        val gpsOff = interopOff + 2 + 5 * 12 + 4
        val latOff = gpsOff + 2 + 12 + 4
        val filler = entry(0x1000, 3, 1, 0)
        val tiff = b('I'.code, 'I'.code) + le16(42) + le32(ifd0Off) +
            le16(1) + entry(0x8769, 4, 1, exifOff) + le32(0) +
            le16(2) + entry(0x927C, 7, 5, interopOff + 1) + entry(0xA005, 4, 1, interopOff) + le32(0) +
            le16(1029) + filler + entry(0x8825, 4, 1, gpsOff) + filler + filler + filler + le32(0) +
            le16(1) + entry(0x0002, 5, 3, latOff) + le32(0) +
            le32(37) + le32(1) + le32(46) + le32(1) + le32(3012) + le32(100)
        assertLinkedIfdRejected(tiff)
    }

    @Test
    fun gpsOnly_jpeg_interopIfd_isKept() {
        // A normal Interop IFD ("R98") must not trip the check on IFDs behind the Exif IFD.
        val ifd0Off = 8
        val exifOff = ifd0Off + 2 + 12 + 4
        val interopOff = exifOff + 2 + 12 + 4
        val tiff = b('I'.code, 'I'.code) + le16(42) + le32(ifd0Off) +
            le16(1) + entry(0x8769, 4, 1, exifOff) + le32(0) +
            le16(1) + entry(0xA005, 4, 1, interopOff) + le32(0) +
            le16(1) + le16(0x0001) + le16(2) + le32(4) + latin1("R98\u0000") + le32(0)

        val out = tiffOf(stripJpeg(jpeg(exifApp1(tiff)), StripMode.GPS_ONLY))

        assertArrayEquals(tiff, out.copyOfRange(0, tiff.size))
    }

    @Test
    fun gpsOnly_jpeg_bigEndian_isWiped() {
        fun be16(v: Int) = b((v shr 8) and 0xFF, v and 0xFF)
        fun be32(v: Int) = b((v ushr 24) and 0xFF, (v shr 16) and 0xFF, (v shr 8) and 0xFF, v and 0xFF)
        fun beEntry(tag: Int, type: Int, count: Int, value: Int) = be16(tag) + be16(type) + be32(count) + be32(value)
        val ifd0Off = 8
        val gpsOff = ifd0Off + 2 + 2 * 12 + 4
        val latOff = gpsOff + 2 + 12 + 4
        val makeOff = latOff + 24
        val tiff = b('M'.code, 'M'.code) + be16(42) + be32(ifd0Off) +
            be16(2) + beEntry(0x010F, 2, 6, makeOff) + beEntry(0x8825, 4, 1, gpsOff) + be32(0) +
            be16(1) + beEntry(0x0002, 5, 3, latOff) + be32(0) +
            be32(37) + be32(1) + be32(46) + be32(1) + be32(3012) + be32(100) +
            latin1("Pixel\u0000")

        val out = tiffOf(stripJpeg(jpeg(exifApp1(tiff)), StripMode.GPS_ONLY))

        assertEquals(0, rd16(out, gpsOff))
        assertTrue(out.copyOfRange(gpsOff, makeOff).all { it == 0.toByte() })
        assertTrue(contains(out, "Pixel"))
    }

    // ---------- All-metadata mode: JPEG ----------

    @Test
    fun all_jpeg_keepsOnlyAllowlistedSegments() {
        val jfif = seg(0xE0, latin1("JFIF\u0000\u0001\u0001\u0000\u0000\u0001\u0000\u0001\u0000\u0000"))
        val icc = seg(0xE2, latin1("ICC_PROFILE\u0000\u0001\u0001profile"))
        val adobe = seg(0xEE, latin1("Adobe\u0000d\u0000\u0000\u0000\u0000\u0001"))
        val mpf = seg(0xE2, latin1("MPF\u0000II*\u0000"))
        val c2pa = seg(0xEB, latin1("JP\u0000\u0001jumbc2pa.manifest"))
        val ducky = seg(0xEC, latin1("Ducky\u0000copyright"))
        val com = seg(0xFE, latin1("owner: alice"))
        val out = stripJpeg(jpeg(jfif, icc, adobe, exifApp1(tiffWithGps().bytes), mpf, c2pa, ducky, com), StripMode.ALL)

        assertArrayEquals(jpeg(jfif, icc, adobe), out)
    }

    @Test
    fun all_jpeg_metadataBetweenScans_isDropped() {
        val lateExif = exifApp1(tiffWithGps().bytes)
        val dht = seg(0xC4, b(0x10, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0))
        val input = jpeg(afterScan = lateExif + dht + sos + entropy + eoi)
        val out = stripJpeg(input, StripMode.ALL)
        assertFalse(contains(out, "Exif\u0000\u0000"))
        assertArrayEquals(jpeg(afterScan = dht + sos + entropy + eoi), out)
    }

    @Test
    fun all_jpeg_fillBytesBeforeEoi_areAccepted() {
        val out = stripJpeg(jpeg(afterScan = b(0xFF, 0xFF, 0xFF, 0xD9)), StripMode.ALL)
        assertArrayEquals(jpeg(), out)
    }

    @Test
    fun all_jpeg_trailingDataAfterEoi_isDropped() {
        val trailer = latin1("SEFHvendor-trailer ftypmp42")
        val out = stripJpeg(jpeg(afterScan = eoi + trailer), StripMode.ALL)
        assertArrayEquals(jpeg(), out)
    }

    // ---------- PNG ----------

    private fun chunk(type: String, data: ByteArray): ByteArray {
        val t = latin1(type)
        val crc = CRC32().apply { update(t); update(data) }.value.toInt()
        val len = data.size
        return b((len ushr 24) and 0xFF, (len shr 16) and 0xFF, (len shr 8) and 0xFF, len and 0xFF) + t + data +
            b((crc ushr 24) and 0xFF, (crc shr 16) and 0xFF, (crc shr 8) and 0xFF, crc and 0xFF)
    }

    private val pngSig = b(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val ihdr = chunk("IHDR", b(0, 0, 0, 1, 0, 0, 0, 1, 8, 2, 0, 0, 0))
    private val idat = chunk("IDAT", b(0x78, 0x9C, 0x63, 0, 0, 0, 2, 0, 1))
    private val iend = chunk("IEND", ByteArray(0))

    private fun png(vararg extra: ByteArray, trailer: ByteArray = ByteArray(0)): ByteArray {
        var out = pngSig + ihdr
        extra.forEach { out += it }
        return out + idat + iend + trailer
    }

    @Test
    fun all_png_keepsOnlyCriticalAndRenderingChunks() {
        val srgb = chunk("sRGB", b(0))
        val phys = chunk("pHYs", b(0, 0, 0x0B, 0x13, 0, 0, 0x0B, 0x13, 1))
        val cabx = chunk("caBX", latin1("jumbc2pa.manifest"))
        val priv = chunk("prVt", latin1("owner=alice"))
        val text = chunk("tEXt", latin1("Author\u0000alice"))
        val exif = chunk("eXIf", tiffWithGps().bytes)
        val out = stripPng(png(srgb, phys, cabx, priv, text, exif, trailer = latin1("trailing")), StripMode.ALL)
        assertArrayEquals(png(srgb, phys), out)
    }

    @Test
    fun gpsOnly_png_wipesExifGps_andDropsTextChunks() {
        val t = tiffWithGps()
        val itxt = chunk("iTXt", latin1("XML:com.adobe.xmp\u0000\u0000\u0000\u0000\u0000exif:GPSLatitude=\"37,46.5N\""))
        val out = stripPng(png(chunk("eXIf", t.bytes), itxt), StripMode.GPS_ONLY)
        assertFalse(contains(out, "GPSLatitude"))
        val start = indexOf(out, latin1("eXIf")) + 4
        assertGpsWiped(out.copyOfRange(start, out.size), t.gpsOffset, t.latOffset)
        assertTrue("Camera make must survive", contains(out, "Pixel"))
    }

    // ---------- Robustness: seeded mutations ----------

    /**
     * Mutates valid inputs at random (fixed seed). The strippers must either
     * succeed or throw one of the documented exceptions. A successful output
     * must be a fixed point: stripping it again changes nothing, which shows
     * that nothing outside the policy survived the first pass.
     */
    @Test(timeout = 60_000)
    fun mutatedInputs_failCleanly_andOutputsAreFixedPoints() {
        val random = Random(20261128)
        val seeds = listOf(
            jpeg(exifApp1(tiffWithGps().bytes), seg(0xE2, latin1("ICC_PROFILE\u0000\u0001\u0001x"))) to true,
            png(chunk("eXIf", tiffWithGps().bytes), chunk("sRGB", b(0))) to false
        )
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
            }
        }
    }
}
