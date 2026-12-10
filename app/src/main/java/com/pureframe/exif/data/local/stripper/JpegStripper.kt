package com.pureframe.exif.data.local.stripper

import com.pureframe.exif.data.model.StripMode
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * Removes metadata from a JPEG without re-compression.
 *
 * The walker copies structural segments (frame and scan headers, tables,
 * restart markers and entropy-coded data) verbatim. Metadata segments (APPn
 * and COM) must pass an allowlist; everything else is dropped.
 *
 * Kept in both modes:
 * - APP0 "JFIF" (pixel density)
 * - APP2 "ICC_PROFILE" (colour profile)
 * - APP14 "Adobe" (colour transform needed to decode some CMYK/YCCK files)
 *
 * [StripMode.GPS_ONLY] also keeps APP1 "Exif" after [TiffGpsScrubber] wipes its
 * GPS IFD. [StripMode.ALL] replaces the first APP1 "Exif" before the image data
 * with a new one that holds only the orientation (see [OrientationExif]), so
 * rotated photos still display upright. XMP, IPTC, C2PA/JUMBF, MPF, comments and
 * all other APPn segments are dropped in both modes, because they can carry
 * location or identity.
 *
 * Restart, TEM and stray SOI markers outside a scan are dropped. Decoders
 * ignore them there, but ExifInterface reads a length after any marker, so
 * keeping them could make it parse kept bytes as EXIF.
 *
 * After each scan the walker returns to marker parsing, so metadata segments
 * between progressive scans are filtered too. Bytes after EOI (MPF secondary
 * images, HDR gain maps, motion-photo videos, vendor trailers) are discarded.
 */
object JpegStripper {

    private const val SOI = 0xD8
    private const val EOI = 0xD9
    private const val SOS = 0xDA
    private const val TEM = 0x01
    private const val APP0 = 0xE0
    private const val APP1 = 0xE1
    private const val APP2 = 0xE2
    private const val APP14 = 0xEE
    private const val COM = 0xFE

    private val JFIF = "JFIF\u0000".toByteArray(Charsets.ISO_8859_1)
    private val EXIF = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1)
    private val ICC_PROFILE = "ICC_PROFILE\u0000".toByteArray(Charsets.ISO_8859_1)
    private val ADOBE = "Adobe".toByteArray(Charsets.ISO_8859_1)

    /**
     * @param input Raw JPEG bytes. Must begin with `0xFFD8` (SOI).
     * @param output Stream to write the cleaned JPEG.
     * @param mode Which metadata to remove.
     * @throws IllegalArgumentException if the input does not start with SOI.
     * @throws IllegalStateException if the data ends early or a segment length is invalid.
     * @throws com.pureframe.exif.data.local.GpsStripUnsafeException in GPS-only mode,
     *         if the EXIF block cannot be scrubbed safely.
     */
    fun strip(input: InputStream, output: OutputStream, mode: StripMode = StripMode.ALL) {
        val reader = BufferedInputStream(input)
        val writer = BufferedOutputStream(output)

        require(reader.read() == 0xFF && reader.read() == SOI) {
            "Invalid JPEG: expected SOI marker 0xFFD8 at offset 0"
        }
        writer.write(0xFF)
        writer.write(SOI)

        // Readers only look for EXIF before the first scan, so only one written there counts.
        var orientationPending = mode == StripMode.ALL
        var marker = readMarker(reader)
        while (true) {
            when {
                marker == EOI -> {
                    writer.write(0xFF)
                    writer.write(EOI)
                    writer.flush()
                    return
                }
                isStandalone(marker) -> marker = readMarker(reader)
                marker == SOS -> {
                    orientationPending = false
                    copySegment(reader, writer, marker)
                    marker = copyScanData(reader, writer)
                }
                marker in APP0..0xEF || marker == COM -> {
                    val payload = readPayload(reader)
                    if (orientationPending && marker == APP1 && payload.startsWith(EXIF)) {
                        orientationPending = false
                        OrientationExif.read(payload, EXIF.size)?.let {
                            writeSegment(writer, APP1, EXIF + OrientationExif.tiff(it))
                        }
                    } else if (keepMetadata(marker, payload, mode)) {
                        writeSegment(writer, marker, payload)
                    }
                    marker = readMarker(reader)
                }
                else -> {
                    copySegment(reader, writer, marker)
                    marker = readMarker(reader)
                }
            }
        }
    }

    /**
     * Decides whether a metadata segment survives. In GPS-only mode an EXIF
     * payload is scrubbed in place before it is kept.
     */
    private fun keepMetadata(marker: Int, payload: ByteArray, mode: StripMode): Boolean = when {
        marker == APP0 -> payload.startsWith(JFIF)
        marker == APP2 -> payload.startsWith(ICC_PROFILE)
        marker == APP14 -> payload.startsWith(ADOBE)
        marker == APP1 && mode == StripMode.GPS_ONLY && payload.startsWith(EXIF) -> {
            TiffGpsScrubber.scrub(payload, EXIF.size)
            true
        }
        else -> false
    }

    /** Markers that have no length field. */
    private fun isStandalone(marker: Int) = marker in 0xD0..0xD7 || marker == TEM || marker == SOI

    /**
     * Reads the next marker, skipping fill bytes (`0xFF`) and any stray bytes
     * between segments.
     *
     * @return The marker identifier byte (e.g., `0xE1` for APP1).
     */
    private fun readMarker(reader: InputStream): Int {
        while (true) {
            val b = reader.read()
            if (b == -1) throw IllegalStateException("Unexpected EOF while reading JPEG marker")
            if (b != 0xFF) continue
            var m = reader.read()
            while (m == 0xFF) m = reader.read()
            if (m == -1) throw IllegalStateException("Unexpected EOF while reading JPEG marker")
            if (m != 0x00) return m
        }
    }

    /**
     * Copies entropy-coded scan data. Byte-stuffed `0xFF00` pairs and restart
     * markers stay inside the scan; fill bytes are dropped.
     *
     * @return The marker that ends the scan, for the caller to process.
     */
    private fun copyScanData(reader: InputStream, writer: OutputStream): Int {
        while (true) {
            val b = reader.read()
            if (b == -1) throw IllegalStateException("Unexpected EOF in JPEG entropy data")
            if (b != 0xFF) {
                writer.write(b)
                continue
            }
            var next = reader.read()
            while (next == 0xFF) next = reader.read()
            if (next == -1) throw IllegalStateException("Unexpected EOF in JPEG entropy data")
            if (next == 0x00 || next in 0xD0..0xD7) {
                writer.write(0xFF)
                writer.write(next)
            } else {
                return next
            }
        }
    }

    private fun readLength(reader: InputStream): Int {
        val high = reader.read()
        val low = reader.read()
        if (high == -1 || low == -1) throw IllegalStateException("Unexpected EOF reading segment length")
        val length = (high shl 8) or low
        if (length < 2) throw IllegalStateException("Invalid JPEG segment length: $length")
        return length
    }

    private fun readPayload(reader: InputStream): ByteArray {
        val size = readLength(reader) - 2
        val data = ByteArray(size)
        var read = 0
        while (read < size) {
            val r = reader.read(data, read, size - read)
            if (r <= 0) throw IllegalStateException("Unexpected EOF reading segment payload")
            read += r
        }
        return data
    }

    private fun writeSegment(writer: OutputStream, marker: Int, payload: ByteArray) {
        val length = payload.size + 2
        writer.write(0xFF)
        writer.write(marker)
        writer.write((length shr 8) and 0xFF)
        writer.write(length and 0xFF)
        writer.write(payload)
    }

    /** Copies a length-prefixed segment, including its marker, verbatim. */
    private fun copySegment(reader: InputStream, writer: OutputStream, marker: Int) {
        val length = readLength(reader)
        writer.write(0xFF)
        writer.write(marker)
        writer.write((length shr 8) and 0xFF)
        writer.write(length and 0xFF)
        val buf = ByteArray(minOf(8192, length))
        var remaining = length - 2
        while (remaining > 0) {
            val r = reader.read(buf, 0, minOf(buf.size, remaining))
            if (r <= 0) throw IllegalStateException("Unexpected EOF copying segment payload")
            writer.write(buf, 0, r)
            remaining -= r
        }
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean {
        if (size < prefix.size) return false
        for (i in prefix.indices) if (this[i] != prefix[i]) return false
        return true
    }
}
