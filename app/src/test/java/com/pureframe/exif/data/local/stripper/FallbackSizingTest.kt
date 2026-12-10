package com.pureframe.exif.data.local.stripper

import org.junit.Assert.assertEquals
import org.junit.Test

/** The size math in [FallbackStripper]; decoding itself needs a device. */
class FallbackSizingTest {

    private val max = FallbackStripper.MAX_BITMAP_DIMENSION

    @Test
    fun justOverLimit_decodedFullThenScaled() {
        // Halving would give 2048 px; the decode stays full size and is scaled to fit.
        assertEquals(1, FallbackStripper.sampleSizeFor(4097, 3073))
        assertEquals(max to 3072, FallbackStripper.fitSize(4097, 3073))
    }

    @Test
    fun commonCameraSizes() {
        assertEquals(1, FallbackStripper.sampleSizeFor(4624, 3472)) // 16 MP
        assertEquals(1, FallbackStripper.sampleSizeFor(6000, 4000)) // 24 MP
        assertEquals(2, FallbackStripper.sampleSizeFor(8160, 6120)) // 50 MP
        assertEquals(4, FallbackStripper.sampleSizeFor(16320, 12240)) // 200 MP
    }

    @Test
    fun withinLimit_untouched() {
        assertEquals(1, FallbackStripper.sampleSizeFor(max, max))
        assertEquals(max to 100, FallbackStripper.fitSize(max, 100))
    }

    @Test
    fun unknownSize_noSampling() {
        assertEquals(1, FallbackStripper.sampleSizeFor(0, 0))
        assertEquals(1, FallbackStripper.fitSampleSize(-1, 10))
    }

    @Test
    fun fitSampleSize_powerOfTwoFit() {
        assertEquals(2, FallbackStripper.fitSampleSize(4097, 3073))
        assertEquals(1, FallbackStripper.fitSampleSize(max, max))
        assertEquals(4, FallbackStripper.fitSampleSize(16320, 12240))
    }

    @Test
    fun thinImage_keepsOnePixel() {
        // 65535 x 7 scaled to 4096 px long would round the short side to 0.
        assertEquals(max to 1, FallbackStripper.fitSize(65535, 7))
        assertEquals(1 to max, FallbackStripper.fitSize(1, 16383))
    }

    @Test
    fun hugeInput_noOverflow() {
        // 2^31 / 2^19 = 4095 px a side, the first decode inside the pixel budget.
        assertEquals(1 shl 19, FallbackStripper.sampleSizeFor(Int.MAX_VALUE, Int.MAX_VALUE))
    }
}
