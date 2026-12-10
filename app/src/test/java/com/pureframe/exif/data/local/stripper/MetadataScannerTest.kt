package com.pureframe.exif.data.local.stripper

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.zip.CRC32

class MetadataScannerTest {

    private val prefix = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1)

    private fun blocks(data: ByteArray) = MetadataScanner.exifBlocks(ByteArrayInputStream(data))

    private fun jpegSegment(marker: Int, payload: ByteArray): ByteArray {
        val length = payload.size + 2
        return byteArrayOf(0xFF.toByte(), marker.toByte(), (length shr 8).toByte(), length.toByte()) + payload
    }

    private fun jpeg(vararg segments: ByteArray): ByteArray {
        val sos = jpegSegment(0xDA, byteArrayOf(0x01, 0x01, 0x00, 0x00))
        var out = byteArrayOf(0xFF.toByte(), 0xD8.toByte())
        for (s in segments) out += s
        return out + sos + byteArrayOf(0x12, 0x34) + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
    }

    private fun pngChunk(type: String, data: ByteArray): ByteArray {
        val typeBytes = type.toByteArray(Charsets.ISO_8859_1)
        val crc = CRC32().apply { update(typeBytes); update(data) }.value.toInt()
        fun int(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
        return int(data.size) + typeBytes + data + int(crc)
    }

    private val pngSignature = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    private fun webpChunk(type: String, data: ByteArray): ByteArray {
        val size = data.size
        val header = type.toByteArray(Charsets.ISO_8859_1) +
            byteArrayOf(size.toByte(), (size shr 8).toByte(), (size shr 16).toByte(), (size shr 24).toByte())
        return header + data + if (size % 2 == 1) byteArrayOf(0) else byteArrayOf()
    }

    @Test
    fun jpeg_exifBeforeScan_found() {
        val tiff = OrientationExif.tiff(6)
        val data = jpeg(
            jpegSegment(0xE0, "JFIF\u0000".toByteArray(Charsets.ISO_8859_1)),
            jpegSegment(0xE1, prefix + tiff),
            jpegSegment(0xE1, "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.ISO_8859_1))
        )
        val found = blocks(data)
        assertEquals(1, found.size)
        assertArrayEquals(tiff, found[0])
    }

    @Test
    fun jpeg_noExif_empty() {
        assertTrue(blocks(jpeg()).isEmpty())
    }

    @Test(expected = IOException::class)
    fun jpeg_truncatedSegment_throws() {
        val data = jpeg(jpegSegment(0xE1, prefix + OrientationExif.tiff(6)))
        blocks(data.copyOf(20))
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

    @Test(expected = IOException::class)
    fun png_missingIend_throws() {
        blocks(pngSignature + pngChunk("IHDR", ByteArray(13)))
    }

    @Test
    fun webp_exifChunk_found() {
        val tiff = testTiff(false, makeEntry(false))
        val body = "WEBP".toByteArray(Charsets.ISO_8859_1) + webpChunk("VP8L", ByteArray(5)) + webpChunk("EXIF", prefix + tiff)
        val size = body.size
        val data = "RIFF".toByteArray(Charsets.ISO_8859_1) +
            byteArrayOf(size.toByte(), (size shr 8).toByte(), (size shr 16).toByte(), (size shr 24).toByte()) + body
        val found = blocks(data)
        assertEquals(1, found.size)
        assertArrayEquals(tiff, found[0])
    }

    @Test(expected = IOException::class)
    fun unknownFormat_throws() {
        blocks(byteArrayOf(1, 2, 3))
    }

    @Test
    fun jpeg_straySoi_skipped() {
        val tiff = OrientationExif.tiff(5)
        val data = jpeg(byteArrayOf(0xFF.toByte(), 0xD8.toByte()), jpegSegment(0xE1, prefix + tiff))
        assertArrayEquals(tiff, blocks(data).single())
    }

    @Test
    fun strippedJpeg_passesOrientationCheck() {
        // What OutputVerifier does with a real All Metadata copy.
        val source = jpeg(
            jpegSegment(0xE0, "JFIF\u0000".toByteArray(Charsets.ISO_8859_1)),
            byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xD8.toByte()), // fill byte and a stray SOI
            jpegSegment(0xE1, prefix + testTiff(true, makeEntry(true), orientationEntry(6, true))),
            jpegSegment(0xE2, "ICC_PROFILE\u0000".toByteArray(Charsets.ISO_8859_1) + ByteArray(8)),
            jpegSegment(0xDB, ByteArray(65))
        )
        val out = java.io.ByteArrayOutputStream()
        JpegStripper.strip(ByteArrayInputStream(source), out)
        val found = blocks(out.toByteArray())
        assertEquals(1, found.size)
        assertTrue(OrientationExif.isOrientationOnly(found[0]))
    }
}
