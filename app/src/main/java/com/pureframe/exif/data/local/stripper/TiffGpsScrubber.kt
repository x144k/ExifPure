package com.pureframe.exif.data.local.stripper

import com.pureframe.exif.data.local.GpsStripUnsafeException

/**
 * Wipes the GPS IFD of a TIFF/EXIF structure in place.
 *
 * Every GPS IFD entry and every out-of-line value it points to is overwritten
 * with zeros, and the entry count is set to zero. The GPS pointer in IFD0 stays
 * valid and points to an empty IFD, so no other offset in the block changes.
 *
 * The scrubber fails closed: when it cannot prove that it reached every GPS
 * byte, it throws [GpsStripUnsafeException] instead of returning the data
 * untouched.
 *
 * Values that Android has already redacted (zeroed value offsets) are skipped,
 * because an offset inside the 8-byte TIFF header cannot hold GPS data.
 */
internal object TiffGpsScrubber {

    private const val TAG_GPS_IFD = 0x8825
    private const val TYPE_LONG = 4
    private const val TYPE_IFD = 13
    private const val HEADER_SIZE = 8
    private const val ENTRY_SIZE = 12
    private const val MAX_ENTRIES = 1000
    private const val MAX_IFD_CHAIN = 8

    /**
     * @param data Buffer that holds the TIFF structure.
     * @param tiffStart Offset of the TIFF header ("II*\0" or "MM\0*") in [data].
     * @return true if a GPS IFD was found and wiped; false if there is none.
     * @throws GpsStripUnsafeException if the structure cannot be handled safely.
     */
    fun scrub(data: ByteArray, tiffStart: Int = 0): Boolean {
        val tiff = Tiff(data, tiffStart)
        val ifd0 = tiff.u32(4)
        val ifd0End = tiff.requireIfd(ifd0, "IFD0")

        var found = false
        var ifd = ifd0
        val visited = HashSet<Long>()
        var depth = 0
        while (ifd != 0L && depth < MAX_IFD_CHAIN && visited.add(ifd)) {
            // IFD0 must be valid. Later IFDs (thumbnail) are scanned only if valid,
            // because the GPS pointer belongs in IFD0 by specification.
            val end = if (depth == 0) ifd0End else tiff.ifdEndOrNull(ifd) ?: break
            val count = tiff.u16(ifd)
            for (i in 0 until count) {
                val entry = ifd + 2 + i.toLong() * ENTRY_SIZE
                if (tiff.u16(entry) != TAG_GPS_IFD) continue
                val type = tiff.u16(entry + 2)
                val valueCount = tiff.u32(entry + 4)
                if ((type != TYPE_LONG && type != TYPE_IFD) || valueCount != 1L) {
                    throw GpsStripUnsafeException("Unexpected GPS pointer format (type $type)")
                }
                val gps = tiff.u32(entry + 8)
                if (gps != 0L) {
                    wipeGpsIfd(tiff, gps, ifd0, ifd0End)
                    found = true
                }
            }
            ifd = if (end + 4 <= tiff.length) tiff.u32(end) else 0L
            depth++
        }
        return found
    }

    private fun wipeGpsIfd(tiff: Tiff, gps: Long, ifd0: Long, ifd0End: Long) {
        if (gps < HEADER_SIZE || gps + 2 > tiff.length) {
            throw GpsStripUnsafeException("GPS pointer is out of range")
        }
        val count = tiff.u16(gps)
        if (count > MAX_ENTRIES) throw GpsStripUnsafeException("GPS IFD has too many entries")
        val tableEnd = gps + 2 + count.toLong() * ENTRY_SIZE
        if (tableEnd > tiff.length) throw GpsStripUnsafeException("GPS IFD is truncated")
        if (gps < ifd0End && ifd0 < tableEnd) throw GpsStripUnsafeException("GPS IFD overlaps IFD0")

        for (i in 0 until count) {
            val entry = gps + 2 + i.toLong() * ENTRY_SIZE
            val type = tiff.u16(entry + 2)
            val valueCount = tiff.u32(entry + 4)
            val unit = typeSize(type)
                ?: if (valueCount == 0L) 0 else throw GpsStripUnsafeException("Unknown GPS value type $type")
            val size = unit * valueCount
            if (size > 4) {
                val offset = tiff.u32(entry + 8)
                if (offset >= HEADER_SIZE) {
                    if (offset + size > tiff.length) throw GpsStripUnsafeException("GPS value is out of range")
                    tiff.zero(offset, size)
                }
            }
            tiff.zero(entry, ENTRY_SIZE.toLong())
        }
        tiff.zero(gps, 2)
        // Clear the next-IFD pointer that now follows the empty entry table.
        if (gps + 6 <= tiff.length) tiff.zero(gps + 2, 4)
    }

    /** Byte size of one value of a TIFF field type, or null for an unknown type. */
    private fun typeSize(type: Int): Int? = when (type) {
        1, 2, 6, 7 -> 1        // BYTE, ASCII, SBYTE, UNDEFINED
        3, 8 -> 2              // SHORT, SSHORT
        4, 9, 11, 13 -> 4      // LONG, SLONG, FLOAT, IFD
        5, 10, 12 -> 8         // RATIONAL, SRATIONAL, DOUBLE
        16, 17, 18 -> 8        // LONG8, SLONG8, IFD8 (BigTIFF)
        else -> null
    }

    /** Bounds-checked view of a TIFF structure inside a larger buffer. */
    private class Tiff(private val data: ByteArray, private val start: Int) {
        val length: Long = (data.size - start).toLong()
        private val littleEndian: Boolean

        init {
            if (start < 0 || length < HEADER_SIZE) throw GpsStripUnsafeException("EXIF block is too short")
            littleEndian = when {
                data[start] == 'I'.code.toByte() && data[start + 1] == 'I'.code.toByte() -> true
                data[start] == 'M'.code.toByte() && data[start + 1] == 'M'.code.toByte() -> false
                else -> throw GpsStripUnsafeException("Unrecognised EXIF byte order")
            }
            if (u16(2) != 42) throw GpsStripUnsafeException("Unrecognised EXIF header")
        }

        /** Validates an IFD at [offset] and returns the offset of its next-IFD pointer. */
        fun requireIfd(offset: Long, name: String): Long =
            ifdEndOrNull(offset) ?: throw GpsStripUnsafeException("$name is out of range")

        fun ifdEndOrNull(offset: Long): Long? {
            if (offset < HEADER_SIZE || offset + 2 > length) return null
            val count = u16(offset)
            if (count > MAX_ENTRIES) return null
            val end = offset + 2 + count.toLong() * ENTRY_SIZE
            return if (end <= length) end else null
        }

        fun u16(offset: Long): Int {
            val i = index(offset, 2)
            val a = data[i].toInt() and 0xFF
            val b = data[i + 1].toInt() and 0xFF
            return if (littleEndian) a or (b shl 8) else (a shl 8) or b
        }

        fun u32(offset: Long): Long {
            val i = index(offset, 4)
            val b0 = (data[i].toLong() and 0xFF)
            val b1 = (data[i + 1].toLong() and 0xFF)
            val b2 = (data[i + 2].toLong() and 0xFF)
            val b3 = (data[i + 3].toLong() and 0xFF)
            return if (littleEndian) b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
            else (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
        }

        fun zero(offset: Long, size: Long) {
            val i = index(offset, size)
            data.fill(0, i, i + size.toInt())
        }

        private fun index(offset: Long, size: Long): Int {
            if (offset < 0 || size < 0 || offset + size > length) {
                throw GpsStripUnsafeException("EXIF read out of range")
            }
            return start + offset.toInt()
        }
    }
}
