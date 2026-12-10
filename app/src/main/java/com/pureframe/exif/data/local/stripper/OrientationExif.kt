package com.pureframe.exif.data.local.stripper

/**
 * The one piece of EXIF that "Remove All Metadata" keeps: the orientation tag.
 *
 * Lossless exports keep the pixels exactly as the camera stored them, so a
 * photo taken in portrait often needs the orientation tag to display upright.
 * The strippers read the tag from the source and write it back as a tiny EXIF
 * block built from scratch, so nothing else from the original EXIF survives.
 * [OrientationExif.isOrientationOnly] lets the verifier accept exactly that block.
 */
internal object OrientationExif {

    private const val TAG_ORIENTATION = 0x0112
    private const val TYPE_SHORT = 3
    private const val TYPE_LONG = 4
    private const val MAX_ENTRIES = 1000

    /** Size of the block written by [tiff]: header, one-entry IFD0, next-IFD pointer. */
    const val SIZE = 26

    /**
     * Reads the orientation from IFD0 of the TIFF structure at [tiffStart].
     * Returns a value from 2 to 8, or null when the tag is missing, says
     * "normal" (1), is out of range, or the structure cannot be read.
     */
    fun read(data: ByteArray, tiffStart: Int = 0): Int? {
        if (tiffStart < 0 || data.size - tiffStart < 8) return null
        val little = when {
            data[tiffStart] == 'I'.code.toByte() && data[tiffStart + 1] == 'I'.code.toByte() -> true
            data[tiffStart] == 'M'.code.toByte() && data[tiffStart + 1] == 'M'.code.toByte() -> false
            else -> return null
        }
        val reader = Reader(data, tiffStart, little)
        if (reader.u16(2) != 42) return null
        val ifd0 = reader.u32(4) ?: return null
        val count = reader.u16(ifd0) ?: return null
        if (count > MAX_ENTRIES) return null
        for (i in 0 until count) {
            val entry = ifd0 + 2 + i * 12L
            if (reader.u16(entry) != TAG_ORIENTATION) continue
            if (reader.u32(entry + 4) != 1L) return null
            val value = when (reader.u16(entry + 2)) {
                TYPE_SHORT -> reader.u16(entry + 8)?.toLong()
                TYPE_LONG -> reader.u32(entry + 8)
                else -> null
            }
            return value?.toInt()?.takeIf { it in 2..8 }
        }
        return null
    }

    /** A big-endian TIFF block whose only entry is the orientation [value]. */
    fun tiff(value: Int): ByteArray {
        require(value in 2..8) { "Orientation out of range: $value" }
        return byteArrayOf(
            'M'.code.toByte(), 'M'.code.toByte(), 0, 42, // byte order, TIFF magic
            0, 0, 0, 8,                                // IFD0 right after the header
            0, 1,                                      // one entry
            0x01, 0x12, 0, TYPE_SHORT.toByte(),        // orientation, SHORT
            0, 0, 0, 1,                                // one value
            0, value.toByte(), 0, 0,                   // the value, padded to 4 bytes
            0, 0, 0, 0                                 // no next IFD
        )
    }

    /** True if [data] from [start] to its end is exactly a block written by [tiff]. */
    fun isOrientationOnly(data: ByteArray, start: Int = 0): Boolean {
        if (data.size - start != SIZE) return false
        val value = read(data, start) ?: return false
        return data.copyOfRange(start, data.size).contentEquals(tiff(value))
    }

    /** Bounds-checked reads; null means the offset falls outside the block. */
    private class Reader(private val data: ByteArray, private val start: Int, private val little: Boolean) {
        fun u16(offset: Long): Int? {
            val i = index(offset, 2) ?: return null
            val a = data[i].toInt() and 0xFF
            val b = data[i + 1].toInt() and 0xFF
            return if (little) a or (b shl 8) else (a shl 8) or b
        }

        fun u32(offset: Long): Long? {
            val i = index(offset, 4) ?: return null
            var v = 0L
            for (k in 0 until 4) {
                val byte = data[i + if (little) 3 - k else k].toLong() and 0xFF
                v = (v shl 8) or byte
            }
            return v
        }

        private fun index(offset: Long, size: Int): Int? {
            if (offset < 0 || offset > data.size - start - size) return null
            return (start + offset).toInt()
        }
    }
}
