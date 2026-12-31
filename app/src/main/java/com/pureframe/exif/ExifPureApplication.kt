package com.pureframe.exif

import android.app.Application
import com.pureframe.exif.data.local.MetadataStripperImpl
import com.pureframe.exif.data.local.stripper.FallbackStripper
import com.pureframe.exif.di.AppContainer
import java.io.File

class ExifPureApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        deleteStaleExportFiles()
    }

    /**
     * Export temp files can outlive a killed process, and the fallback temp
     * file holds a copy of the original image with its metadata. A half-written
     * clean copy can stay behind in the gallery folder too. Remove any that are
     * older than a few minutes, so a running export is never touched.
     */
    private fun deleteStaleExportFiles() {
        Thread {
            val cutoff = System.currentTimeMillis() - STALE_TEMP_AGE_MS
            val prefixes = listOf(MetadataStripperImpl.TEMP_PREFIX, FallbackStripper.TEMP_PREFIX)
            cacheDir.listFiles()?.forEach { file: File ->
                if (file.isFile && file.name.endsWith(".tmp") &&
                    prefixes.any { file.name.startsWith(it) } &&
                    file.lastModified() < cutoff
                ) {
                    file.delete()
                }
            }
            MetadataStripperImpl.deleteStalePendingCopies(this, cutoff)
        }.apply {
            name = "ExifPure-TempCleanup"
            isDaemon = true
            start()
        }
    }

    private companion object {
        const val STALE_TEMP_AGE_MS = 10 * 60 * 1000L
    }
}
