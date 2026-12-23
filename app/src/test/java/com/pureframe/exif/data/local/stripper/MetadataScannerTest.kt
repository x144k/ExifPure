package com.pureframe.exif.data.local.stripper

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

class MetadataScannerTest {

    private fun blocks(data: ByteArray) = MetadataScanner.exifBlocks(ByteArrayInputStream(data))

    private fun jpeg(vararg segments: ByteArray): ByteArray {
        val sos = jpegSegment(0xDA, byteArrayOf(0x01, 0x01, 0x00, 0x00))
        var out = byteArrayOf(0xFF.toByte(), 0xD8.toByte())
        for (s in segments) out += s
        return out + sos + byteArrayOf(0x12, 0x34) + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
    }

    private fun webpChunk(type: String, data: ByteArray) =
        latin1(type) + le32(data.size) + data + ByteArray(data.size % 2)

    private fun webp(exif: ByteArray): ByteArray {
        val body = latin1("WEBP") + webpChunk("VP8L", ByteArray(5)) + webpChunk("EXIF", exif)
        return latin1("RIFF") + le32(body.size) + body
    }

    @Test
    fun jpeg_exifBeforeScan_found() {
        val tiff = OrientationExif.tiff(6)
        val data = jpeg(
            jpegSegment(0xE0, latin1("JFIF\u0000")),
            jpegSegment(0xE1, exifPrefix + tiff),
            jpegSegment(0xE1, latin1("http://ns.adobe.com/xap/1.0/\u0000"))
        )
        val found = blocks(data)
        assertEquals(1, found.size)
        assertArrayEquals(tiff, found[0])
    }

    @Test
    fun jpeg_noExif_empty() {
        assertTrue(blocks(jpeg()).isEmpty())
    }

    @Test
    fun jpeg_truncatedSegment_throws() {
        val data = jpeg(jpegSegment(0xE1, exifPrefix + OrientationExif.tiff(6)))
        assertFails<IOException>("Clean copy ends inside its structure") { blocks(data.copyOf(20)) }
    }

    @Test
    fun png_everyExifChunk_found() {
        val a = OrientationExif.tiff(3)
        val b = testTiff(true, makeEntry(true))
        val data = pngSignature + pngChunk("IHDR", ByteArray(13)) + pngChunk("eXIf", a) +
            pngChunk("IDAT", ByteArray(5)) + pngChunk("eXIf", b) + pngChunk("IEND", byteArrayOf())
        val found = blocks(data)
        assertEquals(2, found.size)
        assertArrayEquals(a, found[0])
        assertArrayEquals(b, found[1])
    }

    @Test
    fun png_missingIend_throws() {
        assertFails<IOException>("Clean copy ends inside its structure") {
            blocks(pngSignature + pngChunk("IHDR", ByteArray(13)))
        }
    }

    @Test
    fun webp_exifChunk_found() {
        val tiff = testTiff(false, makeEntry(false))
        assertArrayEquals(tiff, blocks(webp(tiff)).single())
        // Some writers put the JPEG prefix in front.
        assertArrayEquals(tiff, blocks(webp(exifPrefix + tiff)).single())
    }

    @Test
    fun unknownFormat_throws() {
        assertFails<IOException>("Unexpected format for a clean copy") { blocks(byteArrayOf(1, 2, 3)) }
    }

    @Test
    fun jpeg_straySoi_skipped() {
        val tiff = OrientationExif.tiff(5)
        val data = jpeg(byteArrayOf(0xFF.toByte(), 0xD8.toByte()), jpegSegment(0xE1, exifPrefix + tiff))
        assertArrayEquals(tiff, blocks(data).single())
    }

    @Test
    fun strippedJpeg_passesOrientationCheck() {
        // What OutputVerifier does with a real All Metadata copy.
        val source = jpeg(
            jpegSegment(0xE0, latin1("JFIF\u0000")),
            byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xD8.toByte()), // fill byte and a stray SOI
            jpegSegment(0xE1, exifPrefix + testTiff(true, makeEntry(true), orientationEntry(6, true))),
            jpegSegment(0xE2, latin1("ICC_PROFILE\u0000") + ByteArray(8)),
            jpegSegment(0xDB, ByteArray(65))
        )
        val out = ByteArrayOutputStream()
        JpegStripper.strip(ByteArrayInputStream(source), out)
        val found = blocks(out.toByteArray())
        assertEquals(1, found.size)
        assertTrue(OrientationExif.isOrientationOnly(found[0]))
    }

    @Test
    fun strippedPng_passesOrientationCheck() {
        val source = pngSignature + pngChunk("IHDR", ByteArray(13)) +
            pngChunk("eXIf", testTiff(true, makeEntry(true), orientationEntry(6, true))) +
            pngChunk("IDAT", ByteArray(5)) + pngChunk("IEND", byteArrayOf())
        val out = ByteArrayOutputStream()
        PngStripper.strip(ByteArrayInputStream(source), out)
        assertTrue(OrientationExif.isOrientationOnly(blocks(out.toByteArray()).single()))
    }
}
