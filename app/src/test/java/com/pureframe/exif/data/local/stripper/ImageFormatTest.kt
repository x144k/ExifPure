package com.pureframe.exif.data.local.stripper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class ImageFormatTest {

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun ascii(s: String) = s.toByteArray(Charsets.ISO_8859_1)
    private fun padded(b: ByteArray) = b + ByteArray(32)

    @Test
    fun detect_bySignature_notByName() {
        assertEquals(ImageFormat.JPEG, ImageFormatSniffer.detect(padded(bytes(0xFF, 0xD8, 0xFF, 0xE1))))
        assertEquals(ImageFormat.PNG, ImageFormatSniffer.detect(padded(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))))
        assertEquals(ImageFormat.WEBP, ImageFormatSniffer.detect(padded(ascii("RIFF") + bytes(0, 0, 0, 0) + ascii("WEBPVP8 "))))
        assertEquals(ImageFormat.GIF, ImageFormatSniffer.detect(padded(ascii("GIF89a"))))
        assertEquals(ImageFormat.BMP, ImageFormatSniffer.detect(padded(ascii("BM"))))
        assertEquals(ImageFormat.HEIF, ImageFormatSniffer.detect(padded(bytes(0, 0, 0, 0x18) + ascii("ftypheic"))))
        assertEquals(ImageFormat.AVIF, ImageFormatSniffer.detect(padded(bytes(0, 0, 0, 0x1C) + ascii("ftypavif"))))
        assertEquals(ImageFormat.UNKNOWN, ImageFormatSniffer.detect(padded(ascii("hello"))))
        assertEquals(ImageFormat.UNKNOWN, ImageFormatSniffer.detect(ByteArray(0)))
    }

    @Test
    fun losslessWebp_isDetectedFromFirstChunk() {
        val lossless = padded(ascii("RIFF") + bytes(0, 0, 0, 0) + ascii("WEBPVP8L"))
        val lossy = padded(ascii("RIFF") + bytes(0, 0, 0, 0) + ascii("WEBPVP8 "))
        assertTrue(ImageFormatSniffer.isLosslessWebp(lossless))
        assertFalse(ImageFormatSniffer.isLosslessWebp(lossy))
    }

    private fun chunk(fourcc: String, payload: ByteArray): ByteArray {
        val size = payload.size
        val padding = if (size % 2 == 1) ByteArray(1) else ByteArray(0)
        return ascii(fourcc) + bytes(size and 0xFF, (size shr 8) and 0xFF, (size shr 16) and 0xFF, 0) + payload + padding
    }

    private fun webp(vararg chunks: ByteArray) = ascii("RIFF") + bytes(0, 0, 0, 0) + ascii("WEBP") + chunks.reduce { a, c -> a + c }

    @Test
    fun losslessWebp_extendedLayout() {
        val vp8x = chunk("VP8X", ByteArray(10))
        // Odd-sized ICC profile, so the padding byte must be skipped.
        val icc = chunk("ICCP", ByteArray(3001))
        assertTrue(ImageFormatSniffer.isLosslessWebp(webp(vp8x, icc, chunk("VP8L", ByteArray(20)))))
        assertFalse(ImageFormatSniffer.isLosslessWebp(webp(vp8x, chunk("ALPH", ByteArray(5)), chunk("VP8 ", ByteArray(20)))))
        val frame = chunk("ANMF", ByteArray(16) + chunk("VP8L", ByteArray(20)))
        assertTrue(ImageFormatSniffer.isLosslessWebp(webp(vp8x, chunk("ANIM", ByteArray(6)), frame)))
        // The image chunk lies past the bytes we were given.
        assertFalse(ImageFormatSniffer.isLosslessWebp(webp(vp8x, icc, chunk("VP8L", ByteArray(20))).copyOf(100)))
    }

    @Test
    fun fallbackTarget_preservesTransparencyAndLosslessness() {
        assertEquals(OutputFormat.PNG, OutputFormat.forFallback(ImageFormat.GIF, false))
        assertEquals(OutputFormat.PNG, OutputFormat.forFallback(ImageFormat.BMP, false))
        assertEquals(OutputFormat.WEBP_LOSSLESS, OutputFormat.forFallback(ImageFormat.WEBP, true))
        assertEquals(OutputFormat.WEBP_LOSSY, OutputFormat.forFallback(ImageFormat.WEBP, false))
        assertEquals(OutputFormat.JPEG, OutputFormat.forFallback(ImageFormat.HEIF, false))
        assertEquals(OutputFormat.JPEG, OutputFormat.forFallback(ImageFormat.AVIF, false))
        assertEquals(OutputFormat.JPEG, OutputFormat.forFallback(ImageFormat.UNKNOWN, false))
    }

    @Test
    fun extension_alwaysMatchesWrittenBytes() {
        // A HEIC re-encoded as JPEG must not keep the .heic extension.
        assertEquals("jpg", OutputFormat.extensionFor(OutputFormat.JPEG, "HEIC"))
        assertEquals("jpeg", OutputFormat.extensionFor(OutputFormat.JPEG, "JPEG"))
        assertEquals("png", OutputFormat.extensionFor(OutputFormat.PNG, "gif"))
        assertEquals("png", OutputFormat.extensionFor(OutputFormat.PNG, "jpg"))
        assertEquals("webp", OutputFormat.extensionFor(OutputFormat.WEBP_LOSSY, ""))
        assertEquals("image/jpeg", OutputFormat.JPEG.mimeType)
    }

    @Test
    fun xmpScan_findsPacketAcrossBufferBoundary() {
        val marker = ascii("<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">")
        // Place the marker so it straddles the scanner's 64 KiB read boundary.
        val data = ByteArray(64 * 1024 - 4) { 0x11 } + marker + ByteArray(100)
        assertTrue(MetadataScanner.containsXmp(ByteArrayInputStream(data)))
        assertFalse(MetadataScanner.containsXmp(ByteArrayInputStream(ByteArray(200_000) { (it % 251).toByte() })))
    }
}
