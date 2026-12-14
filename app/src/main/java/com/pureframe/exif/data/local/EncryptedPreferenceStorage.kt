package com.pureframe.exif.data.local

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.io.IOException
import java.security.KeyStore
import javax.crypto.AEADBadTagException

class EncryptedPreferenceStorage(context: Context) : PreferenceStorage {
    // MasterKey creation hits the Android Keystore and can take 100-300 ms on
    // cold start. Keep it lazy so the EncryptedPreferenceStorage constructor
    // itself is fast and safe to call on the main thread.
    private val prefs by lazy { openOrReset(context.applicationContext) }

    /**
     * Opens the encrypted preferences. If they cannot be decrypted (for example
     * after a restore without the original Keystore key), the store is reset to
     * defaults instead of crashing the app on every start.
     *
     * A reset wipes favourites and history and turns the app lock off, so it
     * only happens when the data is provably unreadable: the key no longer
     * matches the data (as after a restore, where a new key is created), or the
     * keyset no longer parses. Any other failure, such as the Keystore being
     * briefly unavailable, is rethrown: one crash that keeps the data beats a
     * silent wipe. A Keystore that stays broken crashes every start until the
     * user clears the app's data, which still never turns the lock off silently.
     */
    @SuppressLint("ApplySharedPref") // The clear must finish before the store is reopened.
    private fun openOrReset(context: Context): SharedPreferences {
        try {
            return open(context)
        } catch (e: Exception) {
            Log.w(TAG, "Encrypted preferences failed to open (${e.javaClass.simpleName}); retrying")
        }
        // The Keystore can fail for a moment right after boot or an app update.
        SystemClock.sleep(RETRY_DELAY_MS)
        try {
            return open(context)
        } catch (e: Exception) {
            // Tink rethrows the original error, so a Keystore outage can look much like a
            // wrong key. Only a bad tag (wrong key) or an IOException (keyset that no
            // longer parses) proves the data is unreadable.
            val unreadable = e is IOException ||
                generateSequence<Throwable>(e) { it.cause }.any { it is AEADBadTagException }
            if (!unreadable) throw e
            Log.w(TAG, "Encrypted preferences unreadable (${e.javaClass.simpleName}); resetting to defaults")
        }
        context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        try {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                .deleteEntry(MasterKey.DEFAULT_MASTER_KEY_ALIAS)
        } catch (e: Exception) {
            // A missing or undeletable key is fine; open() creates a new one. Kept
            // broad on purpose: a crash here would come back on every start.
            Log.w(TAG, "Old key not deleted (${e.javaClass.simpleName})")
        }
        return open(context)
    }

    private fun open(context: Context): SharedPreferences {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            context,
            FILE_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    var themeMode: String
        get() = prefs.getString(KEY_THEME, VALUE_SYSTEM) ?: VALUE_SYSTEM
        set(v) = prefs.edit().putString(KEY_THEME, v).apply()

    override var outputDirName: String
        get() = prefs.getString(KEY_OUTPUT_DIR, MetadataStripper.DEFAULT_OUTPUT_DIR) ?: MetadataStripper.DEFAULT_OUTPUT_DIR
        set(v) = prefs.edit().putString(KEY_OUTPUT_DIR, v).apply()

    override var defaultStripMode: String
        get() = prefs.getString(KEY_DEFAULT_STRIP, STRIP_ALL) ?: STRIP_ALL
        set(v) = prefs.edit().putString(KEY_DEFAULT_STRIP, v).apply()

    override var sortOrder: String
        get() = prefs.getString(KEY_SORT, SORT_DATE_ADDED_DESC) ?: SORT_DATE_ADDED_DESC
        set(v) = prefs.edit().putString(KEY_SORT, v).apply()

    override var galleryViewMode: String
        get() = prefs.getString(KEY_GALLERY_VIEW, VIEW_PHOTOS) ?: VIEW_PHOTOS
        set(v) = prefs.edit().putString(KEY_GALLERY_VIEW, v).apply()

    override var gridSize: String
        get() = prefs.getString(KEY_GRID, GRID_MEDIUM) ?: GRID_MEDIUM
        set(v) = prefs.edit().putString(KEY_GRID, v).apply()

    override var fallbackQuality: Int
        get() = prefs.getInt(KEY_QUALITY, 95)
        set(v) = prefs.edit().putInt(KEY_QUALITY, v).apply()

    override var hapticEnabled: Boolean
        get() = prefs.getBoolean(KEY_HAPTIC, true)
        set(v) = prefs.edit().putBoolean(KEY_HAPTIC, v).apply()

    override var silentShareEnabled: Boolean
        get() = prefs.getBoolean(KEY_SILENT_SHARE, false)
        set(v) = prefs.edit().putBoolean(KEY_SILENT_SHARE, v).apply()

    override fun getFavoriteIds(): Set<Long> {
        return prefs.getStringSet(KEY_FAVORITES, emptySet())
            ?.mapNotNull { it.toLongOrNull() }
            ?.toSet() ?: emptySet()
    }

    override fun toggleFavorite(id: Long) {
        val current = prefs.getStringSet(KEY_FAVORITES, emptySet())?.toMutableSet() ?: mutableSetOf()
        val key = id.toString()
        if (current.contains(key)) current.remove(key) else current.add(key)
        prefs.edit().putStringSet(KEY_FAVORITES, current).apply()
    }

    override fun isFavorite(id: Long): Boolean {
        return prefs.getStringSet(KEY_FAVORITES, emptySet())?.contains(id.toString()) ?: false
    }

    override fun getSelectedIds(): Set<Long> {
        return prefs.getStringSet(KEY_SELECTED_IDS, emptySet())
            ?.mapNotNull { it.toLongOrNull() }
            ?.toSet() ?: emptySet()
    }

    override fun setSelectedIds(ids: Set<Long>) {
        // Use commit() for selection because the user may kill the app immediately
        // after selecting photos, and an async apply() may not finish writing.
        // This runs on Dispatchers.IO via the repository, so it does not block UI.
        prefs.edit().putStringSet(KEY_SELECTED_IDS, ids.map { it.toString() }.toSet()).commit()
    }

    override fun clearFavorites() {
        prefs.edit().remove(KEY_FAVORITES).apply()
    }

    override fun addExportLog(entry: com.pureframe.exif.data.model.ExportLogEntry) {
        val current = getExportLogs().toMutableList()
        current.add(0, entry)
        if (current.size > 50) current.removeAt(current.lastIndex)
        val json = current.joinToString("\n") {
            val orig = it.originalName.replace("|", "_").replace("\n", " ").replace("\r", " ")
            val exp = it.exportedName.replace("|", "_").replace("\n", " ").replace("\r", " ")
            "${it.id}|$orig|$exp|${it.stripMode}|${it.timestamp}|${it.mimeType}"
        }
        prefs.edit().putString(KEY_EXPORT_LOG, json).apply()
    }

    override fun getExportLogs(): List<com.pureframe.exif.data.model.ExportLogEntry> {
        val raw = prefs.getString(KEY_EXPORT_LOG, "") ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        return raw.split("\n").mapNotNull { line ->
            val parts = line.split("|")
            if (parts.size == 6) {
                try {
                    com.pureframe.exif.data.model.ExportLogEntry(
                        id = parts[0],
                        originalName = parts[1],
                        exportedName = parts[2],
                        stripMode = parts[3],
                        timestamp = parts[4].toLong(),
                        mimeType = parts[5]
                    )
                } catch (_: NumberFormatException) {
                    null // a damaged entry is skipped, the rest of the history stays
                }
            } else null
        }
    }

    override fun clearExportLogs() {
        prefs.edit().remove(KEY_EXPORT_LOG).apply()
    }

    override var appLockEnabled: Boolean
        get() = prefs.getBoolean(KEY_APP_LOCK, false)
        set(v) = prefs.edit().putBoolean(KEY_APP_LOCK, v).apply()

    var appLockPinHash: String?
        get() = prefs.getString(KEY_APP_LOCK_PIN, null)
        set(v) = prefs.edit().putString(KEY_APP_LOCK_PIN, v).apply()

    var useBiometric: Boolean
        get() = prefs.getBoolean(KEY_USE_BIOMETRIC, false)
        set(v) = prefs.edit().putBoolean(KEY_USE_BIOMETRIC, v).apply()

    companion object {
        private const val TAG = "PreferenceStorage"
        private const val FILE_NAME = "exifpure_prefs"
        private const val RETRY_DELAY_MS = 300L

        const val KEY_THEME = "theme"
        const val KEY_OUTPUT_DIR = "output_dir"
        const val KEY_DEFAULT_STRIP = "default_strip"
        const val KEY_SORT = "sort_order"
        const val KEY_GALLERY_VIEW = "gallery_view_mode"
        const val KEY_GRID = "grid_size"
        const val KEY_QUALITY = "fallback_quality"
        const val KEY_HAPTIC = "haptic_enabled"
        const val KEY_SILENT_SHARE = "silent_share"
        const val KEY_EXPORT_LOG = "export_log"
        const val KEY_APP_LOCK = "app_lock"
        const val KEY_APP_LOCK_PIN = "app_lock_pin"
        const val KEY_USE_BIOMETRIC = "use_biometric"
        const val KEY_FAVORITES = "favorites"
        const val KEY_SELECTED_IDS = "selected_ids"

        const val VALUE_SYSTEM = "system"
        const val VALUE_LIGHT = "light"
        const val VALUE_DARK = "dark"

        const val STRIP_ALL = "all"
        const val STRIP_GPS = "gps"

        const val SORT_DATE_ADDED_DESC = "date_added_desc"
        const val SORT_DATE_ADDED_ASC = "date_added_asc"
        const val SORT_NAME_ASC = "name_asc"
        const val SORT_NAME_DESC = "name_desc"
        const val SORT_SIZE_DESC = "size_desc"

        const val GRID_SMALL = "small"
        const val GRID_MEDIUM = "medium"
        const val GRID_LARGE = "large"

        const val VIEW_PHOTOS = "photos"
        const val VIEW_ALBUMS = "albums"
    }
}
