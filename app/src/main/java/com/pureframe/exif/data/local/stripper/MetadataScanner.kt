package com.pureframe.exif.data.local.stripper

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
