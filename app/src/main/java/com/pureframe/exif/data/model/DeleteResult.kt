package com.pureframe.exif.data.model

import android.app.PendingIntent

/** Outcome of a delete request. */
sealed class DeleteResult {
    data class Success(val count: Int) : DeleteResult()

    /**
     * Android must ask the user first; launch [pendingIntent] and retry once it
     * returns. [deleted] counts photos removed before the request (Android 10 only).
     */
    data class NeedsConsent(val pendingIntent: PendingIntent, val deleted: Int = 0) : DeleteResult()
}
