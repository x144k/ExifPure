package com.pureframe.exif.data.local.stripper

import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/**
 * Byte-level scan of a finished clean copy. It does not rely on the strippers'
 * parsers, so it can catch output that slipped past them.
 */
object MetadataScanner {

    /** Markers that only appear inside an XMP packet. Long enough to rule out chance matches. */
    private val XMP_MARKERS = listOf(
        "<x:xmpmeta",
        "http://ns.adobe.com/xap/1.0/",
        "http://ns.adobe.com/xmp/extension/"
    ).map { it.toByteArray(Charsets.ISO_8859_1) }

    /** Returns true if [input] contains an XMP packet marker anywhere. */
    fun containsXmp(input: InputStream): Boolean {
        val overlap = XMP_MARKERS.maxOf { it.size } - 1
        val buffer = ByteArray(64 * 1024 + overlap)
        var carried = 0
        while (true) {
            val read = input.read(buffer, carried, buffer.size - carried)
            if (read <= 0) return false
            val filled = carried + read
            if (XMP_MARKERS.any { indexOf(buffer, filled, it) >= 0 }) return true
            carried = minOf(overlap, filled)
            System.arraycopy(buffer, filled - carried, buffer, 0, carried)
        }
    }

    /**
     * Returns the TIFF data of every EXIF block a reader would find: JPEG APP1
     * "Exif" segments before the first scan, PNG `eXIf` chunks, and WebP `EXIF`
     * chunks (without the "Exif" prefix some writers add).
     *
     * @throws IOException if the container structure is cut short or invalid, or
     *         the file is not JPEG, PNG or WebP (the only formats exports produce).
     *         HEIF and TIFF can hold EXIF too, so an unknown format fails closed.
     */
    fun exifBlocks(input: InputStream): List<ByteArray> {
        val buffered = input.buffered()
        val head = ByteArray(4)
        buffered.mark(head.size)
        var headRead = 0
        while (headRead < head.size) {
            val r = buffered.read(head, headRead, head.size - headRead)
            if (r <= 0) break
            headRead += r
        }
        buffered.reset()
        val data = DataInputStream(buffered)
        val blocks = mutableListOf<ByteArray>()
        try {
            when {
                headRead >= 2 && head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() -> {
                    skipFully(data, 2) // SOI
                    jpegExif(data, blocks)
                }
                headRead == 4 && head.contentEquals(PNG_HEAD) -> {
                    skipFully(data, 8) // signature
                    while (true) {
                        val length = data.readInt().toLong() and 0xFFFFFFFFL
                        val type = String(ByteArray(4).also { data.readFully(it) }, Charsets.ISO_8859_1)
                        if (type == "eXIf") blocks += readBlock(data, length) else skipFully(data, length)
                        skipFully(data, 4) // CRC
                        if (type == "IEND") break
                    }
                }
                headRead == 4 && head.contentEquals(RIFF) -> {
                    skipFully(data, 12) // "RIFF", size, "WEBP"
                    while (true) {
                        val first = data.read()
                        if (first == -1) break
                        val type = ByteArray(4).also { it[0] = first.toByte(); data.readFully(it, 1, 3) }
                        val length = Integer.reverseBytes(data.readInt()).toLong() and 0xFFFFFFFFL
                        if (String(type, Charsets.ISO_8859_1) == "EXIF") {
                            val block = readBlock(data, length)
                            val start = if (block.startsWithExifPrefix()) EXIF_PREFIX.size else 0
                            blocks += block.copyOfRange(start, block.size)
                        } else {
                            skipFully(data, length)
                        }
                        if (length % 2 == 1L) skipFully(data, 1) // chunks are padded to even sizes
                    }
                }
                else -> throw IOException("Unexpected format for a clean copy")
            }
        } catch (e: EOFException) {
            throw IOException("Clean copy ends inside its structure", e)
        }
        return blocks
    }

    /** Walks JPEG segments after SOI up to the first scan, where readers stop looking for EXIF. */
    private fun jpegExif(data: DataInputStream, blocks: MutableList<ByteArray>) {
        while (true) {
            if (data.readUnsignedByte() != 0xFF) throw IOException("Expected a JPEG marker")
            var marker = data.readUnsignedByte()
            while (marker == 0xFF) marker = data.readUnsignedByte()
            if (marker == 0xDA || marker == 0xD9) return
            // Markers without a length field. JpegStripper drops them outside a scan, so clean copies have none.
            if (marker in 0xD0..0xD7 || marker == 0x01 || marker == 0xD8) continue
            val length = data.readUnsignedShort()
            if (length < 2) throw IOException("Invalid JPEG segment length")
            if (marker == 0xE1) {
                val payload = readBlock(data, length - 2L)
                if (payload.startsWithExifPrefix()) blocks += payload.copyOfRange(EXIF_PREFIX.size, payload.size)
            } else {
                skipFully(data, length - 2L)
            }
        }
    }

    private fun readBlock(data: DataInputStream, length: Long): ByteArray {
        if (length > MAX_BLOCK) throw IOException("Metadata block too large to check")
        return ByteArray(length.toInt()).also { data.readFully(it) }
    }

    private fun skipFully(data: DataInputStream, count: Long) {
        var remaining = count
        while (remaining > 0) {
            val skipped = data.skip(remaining)
            if (skipped <= 0) {
                data.readByte() // throws EOFException at the end of the file
                remaining--
            } else {
                remaining -= skipped
            }
        }
    }

    private fun ByteArray.startsWithExifPrefix(): Boolean =
        size >= EXIF_PREFIX.size && copyOfRange(0, EXIF_PREFIX.size).contentEquals(EXIF_PREFIX)

    private val EXIF_PREFIX = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1)
    private val PNG_HEAD = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
    private val RIFF = "RIFF".toByteArray(Charsets.ISO_8859_1)

    /** Larger than any block the strippers keep (PNG eXIf is capped at 4 MB, JPEG at 64 KB). */
    private const val MAX_BLOCK = 8L * 1024 * 1024

    private fun indexOf(hay: ByteArray, length: Int, needle: ByteArray): Int {
        val first = needle[0]
        outer@ for (i in 0..length - needle.size) {
            if (hay[i] != first) continue
            for (j in 1 until needle.size) if (hay[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}
