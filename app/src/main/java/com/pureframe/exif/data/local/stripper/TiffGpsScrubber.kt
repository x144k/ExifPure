package com.pureframe.exif.data.local.stripper

import com.pureframe.exif.data.model.GpsStripUnsafeException


/**
 * Wipes the GPS IFD of a TIFF/EXIF structure in place.
 *
 * Every GPS IFD entry and every out-of-line value it points to is overwritten
 * with zeros, and the entry count is set to zero. The GPS pointer stays valid
 * and points to an empty IFD, so no other offset in the block changes.
 *
 * Blocks inside EXIF that can repeat the location (XMP, IPTC-NAA, Photoshop
 * data and the vendor MakerNote, which holds city names on some cameras) are
 * removed too: their entries are dropped from the IFD and their values zeroed.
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
    private const val TAG_EXIF_IFD = 0x8769
    private const val TAG_INTEROP_IFD = 0xA005
    private const val TAG_SUB_IFDS = 0x014A
    private const val TYPE_LONG = 4
    private const val TYPE_IFD = 13
    private const val HEADER_SIZE = 8
    private const val ENTRY_SIZE = 12
    private const val MAX_ENTRIES = 1000
    private const val MAX_IFD_CHAIN = 8

    /** XMP, IPTC-NAA, Photoshop image resources and MakerNote. */
    private val LOCATION_BLOCK_TAGS = setOf(0x02BC, 0x83BB, 0x8649, 0x927C)

    /** Tags that lead a reader to location data: IFD pointers and location blocks. */
    private val HIDING_TAGS = LOCATION_BLOCK_TAGS + setOf(TAG_GPS_IFD, TAG_EXIF_IFD, TAG_INTEROP_IFD, TAG_SUB_IFDS)

    /** Start (inclusive) and end (exclusive) of an IFD's entry table. */
    private class Ifd(val start: Long, val end: Long)

    /**
     * @param data Buffer that holds the TIFF structure.
     * @param tiffStart Offset of the TIFF header ("II*\0" or "MM\0*") in [data].
     * @return true if a GPS IFD was found and wiped; false if there is none.
     * @throws GpsStripUnsafeException if the structure cannot be handled safely.
     */
    fun scrub(data: ByteArray, tiffStart: Int = 0): Boolean {
        val found = scrubOnce(data, tiffStart)
        // The checks run on the original bytes, and zeroing a dropped value can turn
        // a broken IFD they ignored into a valid one. A second pass over the result
        // must find nothing left to change.
        val firstPass = data.copyOf()
        scrubOnce(data, tiffStart)
        if (!data.contentEquals(firstPass)) throw GpsStripUnsafeException("EXIF changed on a second pass")
        return found
    }

    private fun scrubOnce(data: ByteArray, tiffStart: Int): Boolean {
        val tiff = Tiff(data, tiffStart)
        val ifds = collectIfds(tiff)

        var gpsIfd: Long? = null
        for (ifd in ifds) {
            val count = tiff.u16(ifd.start)
            for (i in 0 until count) {
                val entry = entryAt(ifd.start, i)
                if (tiff.u16(entry) != TAG_GPS_IFD) continue
                val gps = pointerValue(tiff, entry, "GPS")
                if (gps == 0L || gps == gpsIfd) continue
                // Two GPS IFDs can overlap so that wiping one hides the other's values.
                if (gpsIfd != null) throw GpsStripUnsafeException("More than one GPS IFD")
                gpsIfd = gps
                wipeGpsIfd(tiff, gps, ifds)
            }
        }
        // Done after the GPS pass, because dropping entries moves them within the table.
        for (ifd in ifds) removeLocationBlocks(tiff, ifd, ifds)
        return gpsIfd != null
    }

    /**
     * Finds every IFD that can hold a GPS pointer or a location block: IFD0,
     * the IFDs chained after it (the thumbnail), and the Exif IFD. The spec puts
     * the GPS pointer in IFD0, but some writers place it in the Exif IFD. The
     * other IFDs readers can reach are only checked, see [checkSideIfds].
     */
    private fun collectIfds(tiff: Tiff): List<Ifd> {
        val ifd0 = tiff.u32(4)
        val ifds = mutableListOf(Ifd(ifd0, tiff.requireIfd(ifd0, "IFD0")))
        val visited = hashSetOf(ifd0)
        var next = nextIfd(tiff, ifds[0])
        while (next != 0L && visited.add(next)) {
            // Stopping early would leave later IFDs unchecked, so a longer chain fails closed.
            if (ifds.size == MAX_IFD_CHAIN) throw GpsStripUnsafeException("Too many chained IFDs")
            // Chained IFDs are only scanned when valid; readers ignore a broken chain too.
            val end = tiff.ifdEndOrNull(next) ?: break
            ifds += Ifd(next, end)
            next = nextIfd(tiff, ifds.last())
        }

        // The Exif pointer belongs in IFD0, but ExifInterface follows one in any
        // chained IFD too, so look in all of them.
        var exifIfd: Long? = null
        var exifTable: Ifd? = null
        for (ifd in ifds.toList()) {
            for (i in 0 until tiff.u16(ifd.start)) {
                val entry = entryAt(ifd.start, i)
                if (tiff.u16(entry) != TAG_EXIF_IFD) continue
                val exif = pointerValue(tiff, entry, "Exif")
                if (exif == 0L || exif == exifIfd) continue
                // Valid EXIF has one Exif IFD, and every extra IFD multiplies the work below.
                if (exifIfd != null) throw GpsStripUnsafeException("More than one Exif IFD")
                exifIfd = exif
                // An Exif IFD that is also in the IFD0 chain is scanned there already.
                if (!visited.add(exif)) continue
                // A broken Exif IFD pointer could hide a MakerNote or GPS pointer we cannot reach.
                exifTable = Ifd(exif, tiff.requireIfd(exif, "Exif IFD")).also { ifds += it }
            }
        }
        checkSideIfds(tiff, ifds, exifTable, visited)
        return ifds
    }

    /**
     * Readers also follow Interop and SubIFD pointers in any IFD, plus the Exif
     * IFD's next pointer (valid EXIF leaves it at zero) and any Exif pointer
     * inside it. Writers that skip the next pointer leave value bytes there, so
     * these IFDs are checked but never edited: one that holds an IFD pointer or
     * a location block fails closed, and an invalid one is ignored, as for the
     * IFD0 chain.
     */
    private fun checkSideIfds(tiff: Tiff, ifds: List<Ifd>, exif: Ifd?, visited: MutableSet<Long>) {
        val pending = ArrayDeque<Long>()
        if (exif != null) pending += nextIfd(tiff, exif)
        for (ifd in ifds) {
            for (i in 0 until tiff.u16(ifd.start)) {
                val entry = entryAt(ifd.start, i)
                when (tiff.u16(entry)) {
                    TAG_INTEROP_IFD -> pending += pointerValue(tiff, entry, "Interop")
                    TAG_SUB_IFDS -> pending += subIfdOffsets(tiff, entry)
                    TAG_EXIF_IFD -> if (ifd === exif) pending += pointerValue(tiff, entry, "Exif")
                }
            }
        }
        var checked = 0
        while (pending.isNotEmpty()) {
            val offset = pending.removeFirst()
            if (offset == 0L || !visited.add(offset)) continue
            val end = tiff.ifdEndOrNull(offset) ?: continue
            if (++checked > MAX_IFD_CHAIN) throw GpsStripUnsafeException("Too many chained IFDs")
            for (i in 0 until tiff.u16(offset)) {
                if (tiff.u16(entryAt(offset, i)) in HIDING_TAGS) {
                    throw GpsStripUnsafeException("Linked IFD holds more metadata")
                }
            }
            pending += nextIfd(tiff, Ifd(offset, end))
        }
    }

    /**
     * The offset in a single-IFD pointer entry. Readers decode pointers by their
     * type, so any type other than LONG or IFD could lead them somewhere this
     * scrubber does not look, and fails closed.
     */
    private fun pointerValue(tiff: Tiff, entry: Long, what: String): Long {
        val type = tiff.u16(entry + 2)
        if ((type != TYPE_LONG && type != TYPE_IFD) || tiff.u32(entry + 4) != 1L) {
            throw GpsStripUnsafeException("Unexpected $what pointer format (type $type)")
        }
        return tiff.u32(entry + 8)
    }

    /** The IFD offsets of a SubIFDs entry: one stored inline, or an array of them. */
    private fun subIfdOffsets(tiff: Tiff, entry: Long): List<Long> {
        val type = tiff.u16(entry + 2)
        if (type != TYPE_LONG && type != TYPE_IFD) {
            throw GpsStripUnsafeException("Unexpected SubIFD pointer format (type $type)")
        }
        val count = tiff.u32(entry + 4)
        if (count == 0L) return emptyList()
        if (count == 1L) return listOf(tiff.u32(entry + 8))
        if (count > MAX_IFD_CHAIN) throw GpsStripUnsafeException("Too many SubIFDs")
        val array = tiff.u32(entry + 8)
        if (array < HEADER_SIZE || array + count * 4 > tiff.length) return emptyList()
        return (0 until count).map { tiff.u32(array + it * 4) }
    }

    private fun nextIfd(tiff: Tiff, ifd: Ifd): Long =
        if (ifd.end + 4 <= tiff.length) tiff.u32(ifd.end) else 0L

    private fun entryAt(ifd: Long, index: Int): Long = ifd + 2 + index.toLong() * ENTRY_SIZE

    private fun overlapsAny(start: Long, end: Long, ifds: List<Ifd>): Boolean =
        ifds.any { start < it.end + 4 && it.start < end }

    /**
     * Drops location-carrying entries from [ifd]. The kept entries move up so
     * the table stays sorted with no gaps, the next-IFD pointer moves with them,
     * and the dropped values are zeroed wherever they lie outside an IFD table.
     */
    private fun removeLocationBlocks(tiff: Tiff, ifd: Ifd, ifds: List<Ifd>) {
        val count = tiff.u16(ifd.start)
        val drop = (0 until count).filter { tiff.u16(entryAt(ifd.start, it)) in LOCATION_BLOCK_TAGS }.toSet()
        if (drop.isEmpty()) return

        // Read every value range before writing. These entries are removed anyway,
        // so a value that runs past the block or into an IFD table is not a reason
        // to fail; it is cut to the block, and the IFD tables are skipped below.
        // A value that starts outside the block points nowhere, so its real bytes
        // could be anywhere: that still fails closed.
        val values = drop.mapNotNull { outOfLineValue(tiff, entryAt(ifd.start, it), "EXIF") }
            .map { (offset, size) ->
                if (offset >= tiff.length) throw GpsStripUnsafeException("EXIF value is out of range")
                offset to minOf(offset + size, tiff.length)
            }

        var kept = 0
        for (i in 0 until count) {
            if (i in drop) continue
            if (kept != i) tiff.copy(entryAt(ifd.start, i), entryAt(ifd.start, kept), ENTRY_SIZE.toLong())
            kept++
        }
        val newEnd = entryAt(ifd.start, kept)
        if (ifd.end + 4 <= tiff.length) {
            tiff.copy(ifd.end, newEnd, 4)
            tiff.zero(newEnd + 4, ifd.end - newEnd)
        } else {
            tiff.zero(newEnd, ifd.end - newEnd)
        }
        tiff.putU16(ifd.start, kept)
        zeroOutsideIfds(tiff, values, ifds)
    }

    /**
     * Zeroes each [start, end) range except where it covers an IFD table or its
     * next pointer. Ranges are handled in order and never revisited, so the work
     * stays one pass over the block however many entries point at the same bytes.
     */
    private fun zeroOutsideIfds(tiff: Tiff, ranges: List<Pair<Long, Long>>, ifds: List<Ifd>) {
        val tables = ifds.map { it.start to it.end + 4 }.sortedBy { it.first }
        var done = 0L
        for ((start, end) in ranges.sortedBy { it.first }) {
            var from = maxOf(start, done)
            for ((tableStart, tableEnd) in tables) {
                if (tableEnd <= from || tableStart >= end) continue
                if (tableStart > from) tiff.zero(from, tableStart - from)
                from = maxOf(from, tableEnd)
            }
            if (from < end) tiff.zero(from, end - from)
            done = maxOf(done, end)
        }
    }

    /**
     * Offset and size of an entry's value when it is stored outside the entry,
     * or null when it fits inline or its offset falls inside the TIFF header
     * (already redacted). The range is not checked against the block; callers
     * decide how to treat that.
     */
    private fun outOfLineValue(tiff: Tiff, entry: Long, what: String): Pair<Long, Long>? {
        val type = tiff.u16(entry + 2)
        val valueCount = tiff.u32(entry + 4)
        val unit = typeSize(type)
            ?: if (valueCount == 0L) 0 else throw GpsStripUnsafeException("Unknown $what value type $type")
        val size = unit * valueCount
        if (size <= 4) return null
        val offset = tiff.u32(entry + 8)
        // An offset inside the 8-byte header cannot hold data; Android's redaction leaves these.
        if (offset < HEADER_SIZE) return null
        return offset to size
    }

    private fun wipeGpsIfd(tiff: Tiff, gps: Long, ifds: List<Ifd>) {
        if (gps < HEADER_SIZE || gps + 2 > tiff.length) {
            throw GpsStripUnsafeException("GPS pointer is out of range")
        }
        val count = tiff.u16(gps)
        if (count > MAX_ENTRIES) throw GpsStripUnsafeException("GPS IFD has too many entries")
        val tableEnd = gps + 2 + count.toLong() * ENTRY_SIZE
        if (tableEnd > tiff.length) throw GpsStripUnsafeException("GPS IFD is truncated")
        // The wipe writes up to gps + 6 even for an empty table (the next pointer below).
        if (overlapsAny(gps, maxOf(tableEnd, gps + 6), ifds)) {
            throw GpsStripUnsafeException("GPS IFD overlaps another IFD")
        }

        // Read every value range before zeroing anything, so wiping one entry
        // cannot hide the value of an entry it overlaps.
        val values = (0 until count).mapNotNull { outOfLineValue(tiff, entryAt(gps, it), "GPS") }
        if (values.any { (offset, size) -> offset + size > tiff.length }) {
            throw GpsStripUnsafeException("GPS value is out of range")
        }
        if (values.any { (offset, size) -> overlapsAny(offset, offset + size, ifds) }) {
            throw GpsStripUnsafeException("GPS value overlaps an IFD")
        }
        tiff.zero(gps + 2, count.toLong() * ENTRY_SIZE)
        // The values were checked above not to touch an IFD; this just merges them,
        // so many entries pointing at the same bytes still cost one pass.
        zeroOutsideIfds(tiff, values.map { (offset, size) -> offset to offset + size }, ifds)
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

        fun putU16(offset: Long, value: Int) {
            val i = index(offset, 2)
            val lo = (value and 0xFF).toByte()
            val hi = ((value shr 8) and 0xFF).toByte()
            if (littleEndian) { data[i] = lo; data[i + 1] = hi } else { data[i] = hi; data[i + 1] = lo }
        }

        fun copy(from: Long, to: Long, size: Long) {
            System.arraycopy(data, index(from, size), data, index(to, size), size.toInt())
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
