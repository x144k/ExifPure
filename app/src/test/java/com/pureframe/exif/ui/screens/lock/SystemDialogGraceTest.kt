package com.pureframe.exif.ui.screens.lock

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemDialogGraceTest {

    @Test
    fun pauseAfterOpening_excused() {
        val grace = SystemDialogGrace()
        grace.opening(now = 10_000)
        assertTrue(grace.consume(pausedAt = 10_150))
    }

    @Test
    fun secondPause_notExcused() {
        val grace = SystemDialogGrace()
        grace.opening(now = 10_000)
        grace.consume(pausedAt = 10_150)
        assertFalse(grace.consume(pausedAt = 10_300))
    }

    @Test
    fun noMark_notExcused() {
        assertFalse(SystemDialogGrace().consume(pausedAt = 10_000))
    }

    @Test
    fun staleMark_notExcused() {
        // A dialog that never paused the app must not excuse a later departure.
        val grace = SystemDialogGrace()
        grace.opening(now = 10_000)
        assertFalse(grace.consume(pausedAt = 16_000))
    }

    @Test
    fun pauseBeforeMark_notExcused() {
        val grace = SystemDialogGrace()
        grace.opening(now = 10_000)
        assertFalse(grace.consume(pausedAt = 9_000))
    }

    @Test
    fun clearedMark_notExcused() {
        // The activity was stopped while the dialog was open: the user left.
        val grace = SystemDialogGrace()
        grace.opening(now = 10_000)
        grace.clear()
        assertFalse(grace.consume(pausedAt = 10_150))
    }
}
