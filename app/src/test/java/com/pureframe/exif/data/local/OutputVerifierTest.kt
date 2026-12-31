package com.pureframe.exif.data.local

import com.pureframe.exif.data.local.stripper.OrientationExif
import com.pureframe.exif.data.local.stripper.assertFails
import com.pureframe.exif.data.local.stripper.bytes
import com.pureframe.exif.data.local.stripper.exifPrefix
import com.pureframe.exif.data.local.stripper.hugeMakeTiff
import com.pureframe.exif.data.local.stripper.ifdEntry
import com.pureframe.exif.data.local.stripper.jpegSegment
import com.pureframe.exif.data.local.stripper.latin1
import com.pureframe.exif.data.local.stripper.le16
import com.pureframe.exif.data.local.stripper.le32
import com.pureframe.exif.data.local.stripper.makeEntry
import com.pureframe.exif.data.local.stripper.nestedSubIfdsTiff
import com.pureframe.exif.data.local.stripper.orientationEntry
import com.pureframe.exif.data.local.stripper.pngChunk
import com.pureframe.exif.data.local.stripper.pngSignature
import com.pureframe.exif.data.local.stripper.testTiff
import com.pureframe.exif.data.local.stripper.tiffHeader
import com.pureframe.exif.data.model.ExportUncheckedException
import com.pureframe.exif.data.model.ExportVerificationException
import com.pureframe.exif.data.model.StripMode
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Runs the real ExifInterface; only the Android framework classes under it are stubs. */
class OutputVerifierTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun verify(data: ByteArray, mode: StripMode) =
        OutputVerifier.verify(folder.newFile().apply { writeBytes(data) }, mode)

    private fun assertRejected(message: String, data: ByteArray, vararg modes: StripMode) {
        for (mode in modes) assertFails<ExportVerificationException>(message) { verify(data, mode) }
    }

    /** A copy that cannot be checked is refused as well, but not reported as holding metadata. */
    private fun assertUnchecked(data: ByteArray, vararg modes: StripMode) {
        for (mode in modes) {
            assertFails<ExportUncheckedException>("Clean copy could not be read for verification") { verify(data, mode) }
        }
    }

    private val both = StripMode.entries.toTypedArray()

    private fun jpeg(vararg segments: ByteArray): ByteArray {
        var out = bytes(0xFF, 0xD8)
        segments.forEach { out += it }
        return out + jpegSegment(0xDA, bytes(1, 1, 0, 0, 0x3F, 0)) + bytes(0x12, 0x34, 0xFF, 0xD9)
    }

    private fun exif(tiff: ByteArray) = jpegSegment(0xE1, exifPrefix + tiff)

    private fun png(vararg chunks: ByteArray): ByteArray {
        var out = pngSignature + pngChunk("IHDR", bytes(0, 0, 0, 1, 0, 0, 0, 1, 8, 0, 0, 0, 0))
        chunks.forEach { out += it }
        return out + pngChunk("IDAT", bytes(0x78, 0x9C, 0x63, 0, 0, 0, 2, 0, 1)) + pngChunk("IEND", byteArrayOf())
    }

    @Test
    fun noMetadata_accepted() {
        for (mode in both) {
            verify(jpeg(), mode)
            verify(png(), mode)
        }
    }

    @Test
    fun orientationBlock_accepted() {
        for (mode in both) {
            verify(jpeg(exif(OrientationExif.tiff(6))), mode)
            verify(png(pngChunk("eXIf", OrientationExif.tiff(6))), mode)
        }
    }

    @Test
    fun gps_rejected() {
        // One tag at a time: readers can show each of them without the others.
        val rationals = le32(37) + le32(1) + le32(46) + le32(1) + le32(3012) + le32(100)
        val entries = listOf(0x02 to 3, 0x04 to 3, 0x06 to 1, 0x14 to 3, 0x16 to 3)
            .map { (tag, count) -> ifdEntry(tag, 5, count, 44) } +
            // GPSProcessingMethod, GPSAreaInformation and GPSDateStamp hold short text.
            listOf(0x1B to 7, 0x1C to 7, 0x1D to 2).map { (tag, type) -> ifdEntry(tag, type, 4, 0x00636261) }
        for (entry in entries) {
            val tiff = tiffHeader() + le16(1) + ifdEntry(0x8825, 4, 1, 26) + le32(0) +
                le16(1) + entry + le32(0) + rationals
            assertRejected("GPS data found in clean copy", jpeg(exif(tiff)), *both)
            assertRejected("GPS data found in clean copy", png(pngChunk("eXIf", tiff)), *both)
        }
    }

    @Test
    fun xmp_rejected() {
        val packet = latin1("http://ns.adobe.com/xap/1.0/\u0000<x:xmpmeta/>")
        assertRejected("XMP packet found in clean copy", jpeg(jpegSegment(0xE1, packet)), *both)
        // Anywhere in the file, not only where a reader would look.
        assertRejected("XMP packet found in clean copy", jpeg() + packet, *both)
    }

    @Test
    fun xmpTag_rejected() {
        // Text the XMP scan does not recognise, stored under the XMP tag.
        val tiff = tiffHeader() + le16(1) + ifdEntry(0x02BC, 1, 4, 0x41414141) + le32(0)
        assertRejected("XMP or maker note found in clean copy", jpeg(exif(tiff)), *both)
    }

    @Test
    fun makerNote_rejected() {
        val tiff = tiffHeader() + le16(1) + ifdEntry(0x8769, 4, 1, 26) + le32(0) +
            le16(1) + ifdEntry(0x927C, 7, 4, 0x41414141) + le32(0)
        assertRejected("XMP or maker note found in clean copy", jpeg(exif(tiff)), *both)
    }

    @Test
    fun cameraMake_rejectedInAllOnly() {
        val data = jpeg(exif(testTiff(true, makeEntry(true))))
        verify(data, StripMode.GPS_ONLY)
        assertRejected("EXIF data found in clean copy", data, StripMode.ALL)
    }

    @Test
    fun unlistedTag_rejectedInAllOnly() {
        // ISO is not on the verifier's tag list; the byte comparison has to catch it.
        val tiff = tiffHeader() + le16(1) + ifdEntry(0x8769, 4, 1, 26) + le32(0) +
            le16(1) + ifdEntry(0x8827, 3, 1, 100) + le32(0)
        verify(jpeg(exif(tiff)), StripMode.GPS_ONLY)
        assertRejected("EXIF data found in clean copy", jpeg(exif(tiff)), StripMode.ALL)
    }

    @Test
    fun foreignOrientationBlock_rejectedInAll() {
        // Same tag in the other byte order, so not a block the strippers wrote.
        val data = jpeg(exif(testTiff(true, orientationEntry(6, true))))
        assertRejected("EXIF data found in clean copy", data, StripMode.ALL)
    }

    @Test
    fun twoOrientationBlocks_rejectedInAll() {
        val block = pngChunk("eXIf", OrientationExif.tiff(6))
        assertRejected("EXIF data found in clean copy", png(block, block), StripMode.ALL)
    }

    @Test
    fun damagedExif_rejected() {
        assertUnchecked(jpeg(exif(hugeMakeTiff)), *both)
        assertUnchecked(png(pngChunk("eXIf", nestedSubIfdsTiff())), *both)
    }

    @Test
    fun missingCopy_rejected() {
        assertFails<ExportUncheckedException>("Clean copy could not be read for verification") {
            OutputVerifier.verify(File(folder.root, "missing"), StripMode.ALL)
        }
    }

    @Test
    fun truncatedCopy_rejectedInAll() {
        assertUnchecked(png().copyOf(40), StripMode.ALL)
    }
}
