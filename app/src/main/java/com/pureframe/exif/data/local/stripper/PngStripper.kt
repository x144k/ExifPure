package com.pureframe.exif.data.local.stripper

import com.pureframe.exif.data.model.StripMode
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32

/**
 * Removes metadata from a PNG without re-compression.
 *
 * Critical chunks (upper-case first letter, such as `IHDR`, `PLTE`, `IDAT`,
 * `IEND`) are always kept, because a decoder needs them. Ancillary chunks must
 * be on [ANCILLARY_ALLOWLIST], which holds only rendering information
 * (transparency, colour, gamma, physical size, animation). All other ancillary
 * chunks are dropped, including text chunks (`tEXt`, `zTXt`, `iTXt`,
 * which carry XMP and raw EXIF profiles), `tIME`, and `caBX` (C2PA).
 *
 * [StripMode.GPS_ONLY] also keeps `eXIf` after [TiffGpsScrubber] wipes its GPS
 * IFD, and recomputes the chunk CRC. [StripMode.ALL] replaces `eXIf` with a new
 * one that holds only the orientation (see [OrientationExif]), so rotated
 * images still display upright.
 *
 * Chunk data is streamed, so memory use stays small. Only `eXIf` is buffered.
 */
object PngStripper {

    private const val MAX_CHUNK_LENGTH = StripperConstants.MAX_CHUNK_LENGTH
    private const val MAX_EXIF_CHUNK_LENGTH = 4 * 1024 * 1024

    private val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val CHUNK_IEND = chunkType("IEND")
    private val CHUNK_EXIF = chunkType("eXIf")
    private val EXIF_HEADER = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1)

    private val ANCILLARY_ALLOWLIST = setOf(
        "tRNS", "gAMA", "cHRM", "sRGB", "iCCP", "sBIT", "bKGD", "pHYs",
        "hIST", "sPLT", "cICP", "mDCV", "cLLI", "acTL", "fcTL", "fdAT"
    ).map(::chunkType).toSet()

    private fun chunkType(name: String): Int =
        (name[0].code shl 24) or (name[1].code shl 16) or (name[2].code shl 8) or name[3].code

    /** Bit 5 of the first type byte is clear for critical chunks. */
    private fun isCritical(type: Int) = (type ushr 24) and 0x20 == 0

    /**
     * @param input Raw PNG bytes. Must begin with the 8-byte PNG signature.
     * @param output Stream to write the cleaned PNG.
     * @param mode Which metadata to remove.
     * @throws IllegalArgumentException if the signature is wrong or a chunk exceeds the size limit.
     * @throws IllegalStateException if the data ends early.
     * @throws com.pureframe.exif.data.local.GpsStripUnsafeException in GPS-only mode,
     *         if the `eXIf` chunk cannot be scrubbed safely.
     */
    fun strip(input: InputStream, output: OutputStream, mode: StripMode = StripMode.ALL) {
        val reader = DataInputStream(input.buffered())
        val writer = DataOutputStream(output.buffered())

        val sig = ByteArray(8)
        eof("PNG signature") { reader.readFully(sig) }
        require(sig.contentEquals(SIGNATURE)) { "Not a valid PNG file: signature mismatch" }
        writer.write(sig)

        val buffer = ByteArray(8192)
        var exifSeen = false
        while (true) {
            val length = eof("PNG chunk length") { reader.readInt().toLong() and 0xFFFFFFFFL }
            if (length > MAX_CHUNK_LENGTH) {
                throw IllegalArgumentException("PNG chunk exceeds maximum allowed size")
            }
            val type = eof("PNG chunk type") { reader.readInt() }

            when {
                type == CHUNK_EXIF && mode == StripMode.GPS_ONLY -> {
                    if (length > MAX_EXIF_CHUNK_LENGTH) {
                        throw IllegalArgumentException("PNG eXIf chunk exceeds maximum allowed size")
                    }
                    val data = ByteArray(length.toInt())
                    eof("PNG chunk data") { reader.readFully(data) }
                    eof("PNG chunk CRC") { reader.readInt() }
                    TiffGpsScrubber.scrub(data, 0)
                    writeChunk(writer, type, data)
                }
                // PNG allows one eXIf; an oversized one is dropped like any other metadata.
                type == CHUNK_EXIF && !exifSeen && length <= MAX_EXIF_CHUNK_LENGTH -> {
                    exifSeen = true
                    val data = ByteArray(length.toInt())
                    eof("PNG chunk data") { reader.readFully(data) }
                    eof("PNG chunk CRC") { reader.readInt() }
                    // Some writers put the JPEG "Exif" header in front of the TIFF data.
                    val start = if (data.startsWith(EXIF_HEADER)) EXIF_HEADER.size else 0
                    OrientationExif.read(data, start)?.let { writeChunk(writer, type, OrientationExif.tiff(it)) }
                }
                type == CHUNK_IEND || isCritical(type) || type in ANCILLARY_ALLOWLIST -> {
                    writer.writeInt(length.toInt())
                    writer.writeInt(type)
                    transfer(reader, writer, length + 4, buffer) // data + CRC
                    if (type == CHUNK_IEND) {
                        writer.flush()
                        return
                    }
                }
                else -> transfer(reader, null, length + 4, buffer)
            }
        }
    }

    private fun writeChunk(writer: DataOutputStream, type: Int, data: ByteArray) {
        val crc = CRC32().apply {
            update(intToBytes(type))
            update(data)
        }.value.toInt()
        writer.writeInt(data.size)
        writer.writeInt(type)
        writer.write(data)
        writer.writeInt(crc)
    }

    /** Copies (or, with a null [writer], skips) exactly [count] bytes. */
    private fun transfer(reader: InputStream, writer: OutputStream?, count: Long, buffer: ByteArray) {
        var remaining = count
        while (remaining > 0) {
            val r = reader.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (r <= 0) throw IllegalStateException("Unexpected EOF reading PNG chunk data")
            writer?.write(buffer, 0, r)
            remaining -= r
        }
    }

    private fun ByteArray.startsWith(prefix: ByteArray) =
        size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

    private fun intToBytes(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())

    private inline fun <T> eof(what: String, block: () -> T): T = try {
        block()
    } catch (_: EOFException) {
        throw IllegalStateException("Unexpected EOF reading $what")
    }
}
