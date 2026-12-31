package com.pureframe.exif.ui.screens.share

import android.net.Uri
import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.pureframe.exif.R
import com.pureframe.exif.data.local.UriDataSource
import com.pureframe.exif.data.model.ExportErrors
import com.pureframe.exif.data.model.ExportOrigin
import com.pureframe.exif.data.model.ImageTooLargeException
import com.pureframe.exif.data.model.NotAnImageException
import com.pureframe.exif.data.model.StripMode
import com.pureframe.exif.data.repository.PhotoRepository
import com.pureframe.exif.ui.UiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicBoolean

sealed class ShareUiState {
    data object Idle : ShareUiState()
    data class Processing(val current: Int, val total: Int) : ShareUiState()
    data class Success(val results: List<ShareResult>) : ShareUiState()
    data class Error(val message: UiText) : ShareUiState()
}

data class ShareResult(
    val originalName: String,
    val success: Boolean,
    val cleanUri: Uri? = null,
    val mimeType: String? = null,
    @param:StringRes val error: Int? = null
)

class ShareViewModel(
    private val repository: PhotoRepository,
    private val sharedImages: UriDataSource,
    private val uris: List<Uri>,
    private val readTimeoutMs: Long = READ_TIMEOUT_MS,
    private val exportTimeoutMs: Long = EXPORT_TIMEOUT_MS
) : ViewModel() {

    private val _uiState = MutableStateFlow<ShareUiState>(ShareUiState.Idle)
    val uiState: StateFlow<ShareUiState> = _uiState.asStateFlow()

    private val isProcessing = AtomicBoolean(false)

    /** Runs calls that wait on the sharing app, so a hung provider cannot block [viewModelScope]. */
    private val providerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCleared() {
        providerScope.cancel()
    }

    fun startProcessing() {
        // Single concurrency gate: AtomicBoolean CAS. We intentionally do NOT
        // pre-check _uiState.value because that creates a TOCTOU race between
        // the read and the CAS. The AtomicBoolean alone is sufficient.
        if (!isProcessing.compareAndSet(false, true)) return

        viewModelScope.launch {
            try {
                if (uris.isEmpty()) {
                    _uiState.value = ShareUiState.Error(UiText.Res(R.string.share_no_images))
                    return@launch
                }
                if (uris.size > MAX_URI_COUNT) {
                    _uiState.value = ShareUiState.Error(UiText.Res(R.string.share_too_many, listOf(MAX_URI_COUNT)))
                    return@launch
                }

                _uiState.value = ShareUiState.Processing(0, uris.size)
                val defaultMode = repository.getDefaultStripMode()
                val results = mutableListOf<ShareResult>()

                uris.forEachIndexed { index, uri ->
                    _uiState.value = ShareUiState.Processing(index + 1, uris.size)
                    process(uri, index + 1, defaultMode)?.let { results.add(it) }
                }

                if (results.isEmpty()) {
                    _uiState.value = ShareUiState.Error(UiText.Res(R.string.share_no_images))
                    return@launch
                }

                _uiState.value = ShareUiState.Success(results)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Batch processing failed: ${e.javaClass.simpleName}")
                _uiState.value = ShareUiState.Error(UiText.Res(R.string.share_processing_failed))
            } finally {
                isProcessing.set(false)
            }
        }
    }

    /** Makes the clean copy of image [number]; null when the item is not an image and is left out. */
    private suspend fun process(uri: Uri, number: Int, mode: StripMode): ShareResult? {
        var name = uri.lastPathSegment ?: "unknown"
        fun failed(@StringRes error: Int) = ShareResult(originalName = name, success = false, error = error)

        val photo = try {
            withTimeLimit(readTimeoutMs) { sharedImages.getPhoto(uri) }
        } catch (e: TimeoutCancellationException) {
            return failed(R.string.export_error_timeout_share)
        } catch (e: CancellationException) {
            throw e
        } catch (e: NotAnImageException) {
            return null
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read image #$number: ${e.javaClass.simpleName}")
            return failed(
                when (e) {
                    is SecurityException -> R.string.export_error_access_share
                    is ImageTooLargeException -> R.string.export_error_too_large
                    is IllegalArgumentException -> R.string.export_error_corrupted
                    else -> R.string.export_error_unreadable
                }
            )
        }
        name = photo.displayName

        val exportResult = try {
            withTimeLimit(exportTimeoutMs) { repository.exportShared(photo, mode) }
        } catch (e: TimeoutCancellationException) {
            Log.w(TAG, "Export timed out for image #$number")
            return failed(R.string.export_error_timeout)
        }
        val exported = exportResult.getOrElse { e ->
            Log.w(TAG, "Export failed for image #$number: ${e.javaClass.simpleName}")
            return failed(ExportErrors.userMessage(e, mode, ExportOrigin.SHARE))
        }
        return ShareResult(name, success = true, cleanUri = exported.uri, mimeType = exported.mimeType)
    }

    /**
     * Provider calls block and ignore cancellation, so [block] runs in its own
     * scope. On timeout the coroutine stops waiting and abandons the call instead
     * of hanging the share screen; a provider that truly hangs still holds its
     * thread.
     */
    private suspend fun <T> withTimeLimit(limitMs: Long, block: suspend () -> T): T {
        val pending = providerScope.async { block() }
        return try {
            withTimeout(limitMs) { pending.await() }
        } catch (e: TimeoutCancellationException) {
            pending.cancel()
            throw e
        }
    }

    class Factory(
        private val repository: PhotoRepository,
        private val sharedImages: UriDataSource,
        private val uris: List<Uri>
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ShareViewModel(repository, sharedImages, uris) as T
        }
    }

    companion object {
        private const val TAG = "ShareViewModel"
        private const val MAX_URI_COUNT = 50

        /** For the name, size and dimensions, which a working provider answers at once. */
        private const val READ_TIMEOUT_MS = 10_000L

        /** For the whole export: a large photo from a slow app, or a wait for another conversion. */
        private const val EXPORT_TIMEOUT_MS = 120_000L
    }
}
