package com.pureframe.exif.ui.screens.lock

/**
 * Tells the app lock that a pause came from a system dialog the app opened
 * itself (share sheet, permission or delete prompt) rather than from the user
 * leaving. Those dialogs only pause the activity, and closing one should not
 * ask for the fingerprint again however long it stayed open. A screen that
 * hides the app (Home, or a full-screen share target) stops the activity, which
 * calls [clear] then, so the lock still applies. Stops can arrive late, so a
 * very quick round trip to such a screen may still be excused.
 */
class SystemDialogGrace {
    @Volatile
    private var openedAt = -1L

    /**
     * Call right after starting a system dialog. The pause it causes is posted to
     * the main thread, so it always lands after this; a launch that threw never
     * gets here and leaves no mark.
     */
    fun opening(now: Long = System.currentTimeMillis()) {
        openedAt = now
    }

    /** Drops the mark; called when the activity is stopped, not just paused. */
    fun clear() {
        openedAt = -1L
    }

    /**
     * True when the pause at [pausedAt] (wall clock, like `MainActivity.lastPauseTime`)
     * followed [opening] within a few seconds. Clears the mark either way, so it
     * covers one pause only.
     */
    fun consume(pausedAt: Long): Boolean {
        val at = openedAt
        openedAt = -1L
        // The window covers a dialog that takes a moment to appear; a mark left
        // by a launch that failed should not excuse a later, unrelated pause.
        return at >= 0 && pausedAt - at in 0..OPEN_WINDOW_MS
    }

    companion object {
        /** Away for longer than this (and not in an own dialog) locks the app. */
        const val LOCK_AFTER_MS = 2_000L

        private const val OPEN_WINDOW_MS = 5_000L
    }
}
