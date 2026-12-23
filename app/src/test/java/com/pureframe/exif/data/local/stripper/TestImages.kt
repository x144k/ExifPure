package com.pureframe.exif.data.local.stripper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32

// Builders for the small hand-made JPEG, PNG and TIFF data the export tests use.

internal fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
internal fun latin1(s: String) = s.toByteArray(Charsets.ISO_8859_1)

internal fun le16(v: Int) = bytes(v, v shr 8)
internal fun le32(v: Int) = bytes(v, v shr 8, v shr 16, v shr 24)
internal fun be16(v: Int) = bytes(v shr 8, v)
internal fun be32(v: Int) = bytes(v shr 24, v shr 16, v shr 8, v)

internal val exifPrefix = latin1("Exif\u0000\u0000")
internal val pngSignature = bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

internal fun jpegSegment(marker: Int, payload: ByteArray) = bytes(0xFF, marker) + be16(payload.size + 2) + payload

internal fun pngChunk(type: String, data: ByteArray): ByteArray {
    val crc = CRC32().apply { update(latin1(type)); update(data) }.value.toInt()
    return be32(data.size) + latin1(type) + data + be32(crc)
}

/** A 12-byte little-endian IFD entry. */
internal fun ifdEntry(tag: Int, type: Int, count: Int, value: Int) = le16(tag) + le16(type) + le32(count) + le32(value)

/** Little-endian TIFF header with IFD0 at [ifd0]. */
internal fun tiffHeader(ifd0: Int = 8) = latin1("II") + le16(42) + le32(ifd0)

/**
 * Builds a TIFF block with one IFD whose entries hold inline 4-byte values.
 * Each entry is (tag, type, count, value bytes).
 */
internal fun testTiff(little: Boolean, vararg entries: Pair<Int, ByteArray>): ByteArray {
    fun u16(v: Int) = if (little) le16(v) else be16(v)
    fun u32(v: Int) = if (little) le32(v) else be32(v)

    var out = latin1(if (little) "II" else "MM") + u16(42) + u32(8) + u16(entries.size)
    for ((tag, rest) in entries) out += u16(tag) + rest
    return out + u32(0)
}

/** Entry body for an orientation SHORT, in the given byte order. */
internal fun orientationEntry(value: Int, little: Boolean): Pair<Int, ByteArray> = 0x0112 to
    if (little) le16(3) + le32(1) + le16(value) + le16(0) else be16(3) + be32(1) + be16(value) + be16(0)

/** Entry body for a 4-byte inline ASCII Make ("Cam"). */
internal fun makeEntry(little: Boolean): Pair<Int, ByteArray> = 0x010F to
    (if (little) le16(2) + le32(4) else be16(2) + be32(4)) + latin1("Cam\u0000")

/** EXIF whose Make claims 2 GB, an array size the JVM refuses however large the heap is. */
internal val hugeMakeTiff = tiffHeader() + le16(1) + ifdEntry(0x010F, 2, 0x7FFFFFFF, 26) + le32(0) + latin1("Cam\u0000")

/** PNG holding only a header and EXIF. ExifInterface stops at a PNG that does not start with IHDR. */
internal fun pngWithExif(tiff: ByteArray) =
    pngSignature + pngChunk("IHDR", be32(1) + be32(1) + bytes(8, 0, 0, 0, 0)) + pngChunk("eXIf", tiff)

/** IFDs nested through SubIFD pointers, deep enough to overflow the stack in ExifInterface. */
internal fun nestedSubIfdsTiff(levels: Int = 50_000): ByteArray {
    val out = ByteArrayOutputStream()
    out.write(tiffHeader())
    for (i in 1..levels) out.write(le16(1) + ifdEntry(0x014A, 4, 1, 8 + i * 18) + le32(0))
    return out.toByteArray()
}

internal fun indexOf(hay: ByteArray, needle: ByteArray): Int {
    outer@ for (i in 0..hay.size - needle.size) {
        for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
        return i
    }
    return -1
}

internal fun contains(hay: ByteArray, s: String) = indexOf(hay, latin1(s)) >= 0

/** Checks the message too, so a test cannot pass because something else went wrong first. */
internal inline fun <reified T : Throwable> assertFails(message: String, crossinline block: () -> Unit) {
    val e = assertThrows(T::class.java) { block() }
    assertEquals(message, e.message)
}
