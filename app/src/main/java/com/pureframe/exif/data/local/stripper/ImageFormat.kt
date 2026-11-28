package com.pureframe.exif.data.local.stripper

/** Container format of an image, detected from its first bytes. */
enum class ImageFormat { JPEG, PNG, WEBP, GIF, BMP, HEIF, AVIF, UNKNOWN }

/** Format of a clean copy, with the MIME type and extension it is saved under. */
enum class OutputFormat(val mimeType: String, val extension: String) {
    JPEG("image/jpeg", "jpg"),
    PNG("image/png", "png"),
    WEBP_LOSSY("image/webp", "webp"),
    WEBP_LOSSLESS("image/webp", "webp");

    companion object {
        private val JPEG_EXTENSIONS = setOf("jpg", "jpeg", "jpe", "jfif")

        /**
         * Chooses the re-encode target for formats that cannot be stripped
         * losslessly. Formats with transparency or a palette go to PNG so that
         * no alpha or detail is lost; lossless WebP stays lossless.
         */
        fun forFallback(format: ImageFormat, losslessWebp: Boolean): OutputFormat = when (format) {
            ImageFormat.GIF, ImageFormat.BMP, ImageFormat.PNG -> PNG
            ImageFormat.WEBP -> if (losslessWebp) WEBP_LOSSLESS else WEBP_LOSSY
            else -> JPEG
        }

        /**
         * Extension for a clean copy. A JPEG keeps a JPEG-style source extension
         * (for example `jpeg`); any other mismatch takes the canonical extension,
         * so the name always matches the bytes.
         */
        fun extensionFor(output: OutputFormat, sourceExtension: String): String {
            val ext = sourceExtension.lowercase()
            return if (output == JPEG && ext in JPEG_EXTENSIONS) ext else output.extension
        }
    }
}

/**
 * Detects image formats from file signatures. Routing on the signature rather
 * than the declared MIME type means a mislabelled file still reaches the right
 * stripper, and the clean copy is named after what it really contains.
 */
object ImageFormatSniffer {

    /** Number of leading bytes [detect] needs. */
    const val HEADER_SIZE = 32

    private val HEIF_BRANDS = setOf("heic", "heix", "hevc", "hevx", "heim", "heis", "mif1", "msf1")
    private val AVIF_BRANDS = setOf("avif", "avis")

    fun detect(header: ByteArray): ImageFormat = when {
        header.matches(0, 0xFF, 0xD8, 0xFF) -> ImageFormat.JPEG
        header.matches(0, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> ImageFormat.PNG
        header.ascii(0, 4) == "RIFF" && header.ascii(8, 4) == "WEBP" -> ImageFormat.WEBP
        header.ascii(0, 6) == "GIF87a" || header.ascii(0, 6) == "GIF89a" -> ImageFormat.GIF
        header.ascii(0, 2) == "BM" -> ImageFormat.BMP
        header.ascii(4, 4) == "ftyp" -> when (header.ascii(8, 4)) {
            in AVIF_BRANDS -> ImageFormat.AVIF
            in HEIF_BRANDS -> ImageFormat.HEIF
            else -> ImageFormat.UNKNOWN
        }
        else -> ImageFormat.UNKNOWN
    }

    /** True for a simple-format lossless WebP (first chunk `VP8L`). */
    fun isLosslessWebp(header: ByteArray): Boolean =
        detect(header) == ImageFormat.WEBP && header.ascii(12, 4) == "VP8L"

    private fun ByteArray.matches(offset: Int, vararg expected: Int): Boolean {
        if (size < offset + expected.size) return false
        return expected.indices.all { (this[offset + it].toInt() and 0xFF) == expected[it] }
    }

    private fun ByteArray.ascii(offset: Int, length: Int): String? {
        if (size < offset + length) return null
        return String(this, offset, length, Charsets.ISO_8859_1)
    }
}
