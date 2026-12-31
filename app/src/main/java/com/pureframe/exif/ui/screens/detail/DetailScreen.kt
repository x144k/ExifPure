package com.pureframe.exif.ui.screens.detail

import androidx.compose.foundation.layout.PaddingValues
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import android.Manifest
import android.os.Build
import android.content.Intent
import android.content.res.Resources
import android.text.format.DateFormat
import android.text.format.Formatter
import android.util.Log
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.pureframe.exif.ExifPureApplication
import com.pureframe.exif.R
import com.pureframe.exif.data.local.stripper.FallbackStripper
import com.pureframe.exif.data.model.ExifMetadata
import com.pureframe.exif.data.model.ExportErrors
import com.pureframe.exif.data.model.ExportOrigin
import com.pureframe.exif.data.model.ExportResult
import com.pureframe.exif.data.model.Photo
import com.pureframe.exif.data.model.StripMode
import com.pureframe.exif.data.repository.PhotoRepository
import com.pureframe.exif.ui.UiText
import com.pureframe.exif.ui.asString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.Date
import java.util.Locale

/**
 * ViewModel for the photo detail screen.
 *
 * Loads the photo and its EXIF data, exports a clean copy through the repository
 * (which also writes the export history), and after each export reads the copy's
 * EXIF back so the comparison card can show what was removed and what was kept.
 *
 * [exportResult] and [exported] are one-shot events held in StateFlow so they
 * survive rotation; the screen clears them with [consumeResult] and
 * [consumeExportedUri] once handled, so a snackbar or share sheet is not shown
 * twice. The strip mode starts from the saved default
 * ([PhotoRepository.getDefaultStripMode]) until the user picks one on screen.
 */
class DetailViewModel(
    private val repository: PhotoRepository,
    private val photoId: Long
) : ViewModel() {

    // Photo & metadata
    /** The photo being inspected. Loaded asynchronously on init. */
    private val _photo = MutableStateFlow<Photo?>(null)
    val photo: StateFlow<Photo?> = _photo.asStateFlow()

    /** EXIF metadata of the original (unmodified) photo. */
    private val _exif = MutableStateFlow<ExifMetadata?>(null)
    val exif: StateFlow<ExifMetadata?> = _exif.asStateFlow()

    /**
     * True when reading the EXIF failed, which is not the same as having none.
     * ExifInterface hides some read errors, so a cut-off file can still look empty.
     */
    private val _exifUnreadable = MutableStateFlow(false)
    val exifUnreadable: StateFlow<Boolean> = _exifUnreadable.asStateFlow()

    // Export state
    /** True while [exportClean] is awaiting the stripper and MediaStore insertion. */
    private val _isExporting = MutableStateFlow(false)
    val isExporting: StateFlow<Boolean> = _isExporting.asStateFlow()

    private val exportGuard = AtomicBoolean(false)

    /**
     * Human-readable result of the last export attempt, success or failure;
     * consumed by the UI via [consumeResult].
     */
    private val _exportResult = MutableStateFlow<UiText?>(null)
    val exportResult: StateFlow<UiText?> = _exportResult.asStateFlow()

    /**
     * The successfully exported clean copy.
     * Non-null triggers the system share sheet; consumed via [consumeExportedUri].
     */
    private val _exported = MutableStateFlow<ExportResult?>(null)
    val exported: StateFlow<ExportResult?> = _exported.asStateFlow()

    /**
     * EXIF metadata of the exported clean copy, read right after each successful
     * export for the comparison card. Null before that, after a failed export, or
     * once the card is dismissed.
     */
    private val _exportedExif = MutableStateFlow<ExifMetadata?>(null)
    val exportedExif: StateFlow<ExifMetadata?> = _exportedExif.asStateFlow()

    // Favorite state
    /** True if this photo is in the user's favorites. */
    private val _isFavorite = MutableStateFlow(false)
    val isFavorite: StateFlow<Boolean> = _isFavorite.asStateFlow()

    // Preference delegates (cached in memory; persisted values loaded in init)
    /** The user's default strip mode, or null until it has loaded. */
    private val _defaultStripMode = MutableStateFlow<StripMode?>(null)
    val defaultStripMode: StateFlow<StripMode?> = _defaultStripMode.asStateFlow()

    /** True when the photo no longer exists or cannot be read. */
    private val _notFound = MutableStateFlow(false)
    val notFound: StateFlow<Boolean> = _notFound.asStateFlow()

    private var _hapticEnabled = true
    val hapticEnabled: Boolean get() = _hapticEnabled

    // Serialize favorite read-modify-write so async init and user toggles
    // cannot interleave and overwrite each other.
    private val favoriteMutex = Mutex()

    init {
        load()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                favoriteMutex.withLock {
                    _isFavorite.value = repository.isFavorite(photoId)
                }
                _hapticEnabled = repository.getHapticEnabled()
                _defaultStripMode.value = repository.getDefaultStripMode()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Failed to read preferences: ${e.javaClass.simpleName}")
                // The mode card waits for a default; All Metadata is the safe one.
                if (_defaultStripMode.value == null) _defaultStripMode.value = StripMode.ALL
            }
        }
    }

    /**
     * Loads the photo and its EXIF metadata.
     *
     * Called once in [init]. If the photo was deleted between gallery navigation
     * and detail opening, [_photo] stays null and [notFound] turns true.
     */
    private fun load() {
        viewModelScope.launch {
            val p = try {
                repository.getPhoto(photoId)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Failed to load photo: ${e.javaClass.simpleName}")
                null
            }
            if (p == null) {
                _notFound.value = true
                return@launch
            }
            _photo.value = p
            readExif(p)
        }
    }

    // Whether the EXIF on screen was read with location access.
    private var hadLocationAccess = repository.hasLocationAccess()
    private var exifJob: Job? = null

    /** Reads EXIF again once location access turns on, wherever it was granted. */
    fun syncLocationAccess() {
        val granted = repository.hasLocationAccess()
        val photo = _photo.value
        if (granted && !hadLocationAccess && photo != null) readExif(photo)
        hadLocationAccess = granted
    }

    private fun readExif(photo: Photo) {
        // An older read may still be on its way with location hidden.
        exifJob?.cancel()
        exifJob = viewModelScope.launch {
            try {
                _exif.value = repository.getExif(photo)
                _exifUnreadable.value = false
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // The file can disappear or be unreadable between query and read.
                Log.w(TAG, "Failed to read EXIF: ${e.javaClass.simpleName}")
                if (_exif.value == null) _exifUnreadable.value = true
                // Let the next check, or another tap on Allow, try again.
                hadLocationAccess = false
            }
        }
    }

    /** Toggles the favorite status of this photo. */
    fun toggleFavorite() {
        viewModelScope.launch(Dispatchers.IO) {
            favoriteMutex.withLock {
                try {
                    repository.toggleFavorite(photoId)
                    _isFavorite.value = repository.isFavorite(photoId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Unreadable preferences must not crash the photo screen.
                    Log.w(TAG, "Failed to toggle favorite: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    /**
     * Exports a clean copy of the current photo and queues it for sharing.
     *
     * The flow is:
     * 1. Set [_isExporting] true (blocks FAB, shows progress).
     * 2. Call [PhotoRepository.exportClean] with the chosen [mode]; it also logs the export.
     * 3. On success: set [_exported] (triggers the share sheet) and load the clean
     *    copy's EXIF into [_exportedExif] for comparison.
     * 4. On failure: set [_exportResult] to the error message and clear the
     *    previous comparison.
     * 5. Set [_isExporting] false.
     *
     * @param mode [StripMode.ALL] keeps only colour data and orientation; [StripMode.GPS_ONLY] keeps camera EXIF.
     */
    fun exportClean(mode: StripMode) {
        if (!exportGuard.compareAndSet(false, true)) return
        viewModelScope.launch {
            _isExporting.value = true
            try {
                val p = _photo.value ?: return@launch
                val result = repository.exportClean(p, mode)
                val exported = result.getOrNull()
                _exportResult.value = if (exported != null) {
                    successMessage(exported)
                } else {
                    val ex = result.exceptionOrNull()
                    ex?.let { Log.w(TAG, "Export failed: ${it.javaClass.simpleName}") }
                    UiText.Res(ExportErrors.userMessage(ex, mode, ExportOrigin.PHOTO))
                }
                _exported.value = exported
                // A failed export must not leave the previous comparison on screen. It is
                // cleared here rather than at the start so the layout does not jump while
                // the export runs.
                if (exported == null) _exportedExif.value = null
                exported?.let { copy ->
                    try {
                        _exportedExif.value = repository.getExif(copy.uri)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Log.w(TAG, "Failed to load exported EXIF: ${e.javaClass.simpleName}")
                        _exportedExif.value = null
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Export errors arrive as a Result; this is a setting that cannot be read.
                Log.w(TAG, "Export failed: ${e.javaClass.simpleName}")
                _exportResult.value = UiText.Res(R.string.export_failed)
                _exportedExif.value = null
            } finally {
                _isExporting.value = false
                exportGuard.set(false)
            }
        }
    }

    /** Consumes the export result message after the snackbar has been shown. */
    fun consumeResult() { _exportResult.value = null }

    /** Consumes the exported copy after the share sheet has been launched. */
    fun consumeExportedUri() { _exported.value = null }

    /** Tells the user when the copy was re-encoded or resized rather than stripped losslessly. */
    private fun successMessage(exported: ExportResult): UiText {
        if (!exported.reencoded) return UiText.Res(R.string.export_saved)
        val format = when (exported.mimeType) {
            "image/png" -> "PNG"
            "image/webp" -> "WebP"
            else -> "JPEG"
        }
        return if (exported.downscaled) {
            UiText.Res(R.string.export_saved_resized, listOf(format, FallbackStripper.MAX_BITMAP_DIMENSION))
        } else {
            UiText.Res(R.string.export_saved_reencoded, listOf(format))
        }
    }

    /** Consumes the exported EXIF after the comparison card is dismissed. */
    fun consumeExportedExif() { _exportedExif.value = null }

    companion object {
        private const val TAG = "DetailViewModel"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(
    photoId: Long,
    onBack: () -> Unit,
    onImageClick: () -> Unit = {}
) {
    val context = LocalContext.current
    val view = LocalView.current
    val container = remember { (context.applicationContext as ExifPureApplication).container }
    val repository = container.repository
    val systemDialogs = container.systemDialogs
    val viewModel: DetailViewModel = viewModel(
        key = photoId.toString(),
        factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return DetailViewModel(repository, photoId) as T
            }
        }
    )

    val photo by viewModel.photo.collectAsStateWithLifecycle()
    val exif by viewModel.exif.collectAsStateWithLifecycle()
    val exifUnreadable by viewModel.exifUnreadable.collectAsStateWithLifecycle()
    val isExporting by viewModel.isExporting.collectAsStateWithLifecycle()
    val exportResult by viewModel.exportResult.collectAsStateWithLifecycle()
    val exported by viewModel.exported.collectAsStateWithLifecycle()
    val exportedExif by viewModel.exportedExif.collectAsStateWithLifecycle()
    val isFavorite by viewModel.isFavorite.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val scrollState = rememberScrollState()
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()

    // Location access is requested only when the user taps "Allow" in the GPS row.
    val mediaLocationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.syncLocationAccess()
        } else {
            // Android stops showing the dialog after repeated refusals, so say
            // why nothing changed.
            scope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.location_denied)) }
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.syncLocationAccess() }

    val defaultStripMode by viewModel.defaultStripMode.collectAsStateWithLifecycle()
    val notFound by viewModel.notFound.collectAsStateWithLifecycle()
    // The user's explicit choice on this screen wins; until then, follow the saved default.
    var chosenStripMode by rememberSaveable { mutableStateOf<StripMode?>(null) }
    val selectedStripMode = chosenStripMode ?: defaultStripMode ?: StripMode.ALL

    // Show snackbar when an export result is available.
    // Show before consuming: if the effect is cancelled after the snackbar is
    // shown but before consume runs, the user at least saw the message. The
    // duplicate-on-rotation risk is acceptable compared to permanent loss.
    LaunchedEffect(exportResult) {
        exportResult?.let {
            snackbarHostState.showSnackbar(it.asString(resources))
            viewModel.consumeResult()
        }
    }

    // Launch system share sheet when a clean copy URI is available.
    // Guard against background/finishing activity crashes on API 29+.
    // Only consume the URI on success so rotation or a transient background
    // state can retry instead of permanently losing the share opportunity.
    LaunchedEffect(exported) {
        exported?.let { copy ->
            // The comparison card loads at the top of the screen; start there so it
            // is in view above the share sheet and when the user comes back. The top
            // priority stops a fling or drag still in progress; with the default
            // priority a dragging finger would cancel this effect, and the share
            // sheet would never open.
            scrollState.scroll(MutatePriority.PreventUserInput) {
                scrollBy(-scrollState.value.toFloat())
            }
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = copy.mimeType
                putExtra(Intent.EXTRA_STREAM, copy.uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val launched = try {
                context.startActivity(Intent.createChooser(intent, resources.getString(R.string.share_clean_copy)))
                systemDialogs.opening()
                true
            } catch (e: Exception) {
                false
            }
            if (launched) viewModel.consumeExportedUri()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        photo?.displayName ?: stringResource(R.string.detail_title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back)
                        )
                    }
                },
                actions = {
                    // Nothing to favorite or export until the photo has loaded.
                    if (photo != null) {
                        IconButton(
                            onClick = {
                                if (viewModel.hapticEnabled) {
                                    view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                                }
                                viewModel.toggleFavorite()
                            }
                        ) {
                            Icon(
                                imageVector = if (isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                                contentDescription = stringResource(if (isFavorite) R.string.unfavorite else R.string.favorite),
                                tint = if (isFavorite) androidx.compose.ui.graphics.Color.Red
                                else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            )
        },
        floatingActionButton = {
            // Export waits for the saved strip mode as well, so it never runs with a
            // mode the screen is not showing.
            if (photo != null && (chosenStripMode != null || defaultStripMode != null)) {
                ExtendedFloatingActionButton(
                    onClick = {
                        if (viewModel.hapticEnabled) {
                            view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                        }
                        viewModel.exportClean(selectedStripMode)
                    },
                    icon = {
                        if (isExporting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Filled.Share, contentDescription = null)
                        }
                    },
                    text = {
                        Text(stringResource(if (isExporting) R.string.detail_exporting else R.string.detail_export))
                    },
                    expanded = true
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        if (photo == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center
            ) {
                if (notFound) {
                    Text(
                        stringResource(R.string.viewer_not_found),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    CircularProgressIndicator()
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .verticalScroll(scrollState)
                    .padding(padding)
                    .padding(horizontal = 16.dp)
            ) {
                Spacer(modifier = Modifier.height(16.dp))

                // Export comparison, at the top so the share sheet that opens after
                // an export does not hide it.
                if (exportedExif != null && exif != null) {
                    ComparisonCard(
                        original = exif!!,
                        clean = exportedExif!!,
                        onDismiss = { viewModel.consumeExportedExif() }
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                }

                // Photo preview
                Card(
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    AsyncImage(
                        model = ImageRequest.Builder(context)
                            .data(photo!!.uri)
                            .crossfade(true)
                            .build(),
                        contentDescription = photo!!.displayName,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(16.dp))
                            .pointerInput(Unit) {
                                detectTapGestures(onTap = { onImageClick() })
                            },
                        contentScale = ContentScale.Crop
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                // File info
                PhotoInfoCard(photo = photo!!)

                Spacer(modifier = Modifier.height(16.dp))

                // EXIF metadata
                ExifCard(
                    exif = exif,
                    unreadable = exifUnreadable,
                    onAllowLocation = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            mediaLocationLauncher.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)
                            systemDialogs.opening()
                        }
                    }
                )

                Spacer(modifier = Modifier.height(16.dp))

                // Shown once the saved default is known, so the radio does not
                // jump from All Metadata to the user's default as it loads.
                if (chosenStripMode != null || defaultStripMode != null) {
                    StripModeCard(
                        selected = selectedStripMode,
                        onSelect = { chosenStripMode = it }
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Extra bottom padding so the FAB never obscures content
                Spacer(modifier = Modifier.height(80.dp))
            }
        }
    }
}



@Composable
private fun PhotoInfoCard(photo: Photo) {
    val context = LocalContext.current
    // The system formats follow the device language and its 12/24-hour setting.
    val dateFormat = remember { DateFormat.getMediumDateFormat(context) }
    val timeFormat = remember { DateFormat.getTimeFormat(context) }
    val taken = Date(photo.dateAdded * 1000L)

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                stringResource(R.string.detail_file_info),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(12.dp))
            InfoRow(stringResource(R.string.detail_name), photo.displayName)
            InfoRow(
                stringResource(R.string.detail_dimensions),
                stringResource(R.string.detail_dimensions_value, photo.width, photo.height)
            )
            InfoRow(stringResource(R.string.detail_size), Formatter.formatShortFileSize(context, photo.size))
            InfoRow(stringResource(R.string.detail_type), photo.mimeType)
            InfoRow(
                stringResource(R.string.detail_date),
                "${dateFormat.format(taken)} \u2022 ${timeFormat.format(taken)}"
            )
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium
        )
    }
}

@Composable
private fun ExifCard(exif: ExifMetadata?, unreadable: Boolean, onAllowLocation: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                stringResource(R.string.exif_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(12.dp))

            if (exif == null || !exif.hasExif) {
                Text(
                    stringResource(if (unreadable) R.string.exif_unreadable else R.string.exif_none),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                ExifRow(stringResource(R.string.exif_camera), listOfNotNull(exif.make, exif.model).joinToString(" "))
                ExifRow(stringResource(R.string.exif_lens), exif.lens)
                ExifRow(stringResource(R.string.exif_date_taken), exif.dateTimeOriginal)
                ExifRow(stringResource(R.string.exif_exposure), exif.exposureTime)
                ExifRow(stringResource(R.string.exif_aperture), exif.fNumber)
                ExifRow(stringResource(R.string.exif_iso), exif.iso)
                ExifRow(stringResource(R.string.exif_focal_length), exif.focalLength)
                LocationRow(exif = exif, onAllowLocation = onAllowLocation)
                ExifRow(
                    stringResource(R.string.exif_orientation),
                    exif.orientation?.let {
                        when (it) {
                            1 -> stringResource(R.string.orientation_normal)
                            3 -> stringResource(R.string.orientation_180)
                            6 -> stringResource(R.string.orientation_90_cw)
                            8 -> stringResource(R.string.orientation_90_ccw)
                            else -> stringResource(R.string.orientation_other, it)
                        }
                    }
                )
                val width = exif.imageWidth
                val height = exif.imageLength
                ExifRow(
                    stringResource(R.string.exif_image_size),
                    if (width != null && height != null) {
                        stringResource(R.string.detail_dimensions_value, width, height)
                    } else {
                        null
                    }
                )
            }
        }
    }
}

@Composable
private fun LocationRow(exif: ExifMetadata, onAllowLocation: () -> Unit) {
    if (exif.hasLocation || !exif.locationHidden) {
        ExifRow(stringResource(R.string.exif_gps), formatLocation(exif, LocalResources.current))
        return
    }
    // Without ACCESS_MEDIA_LOCATION, Android hides location, so "none" would be a guess.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(R.string.exif_gps),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.4f)
        )
        Column(modifier = Modifier.weight(0.6f)) {
            Text(
                text = stringResource(R.string.location_hidden),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val allowLabel = stringResource(R.string.location_allow_desc)
            TextButton(
                onClick = onAllowLocation,
                contentPadding = PaddingValues(0.dp),
                // "Allow" alone says nothing out of context.
                modifier = Modifier.semantics { contentDescription = allowLabel }
            ) {
                Text(stringResource(R.string.location_allow))
            }
        }
    }
}

/**
 * Formats decimal coordinates with hemisphere letters, for example "37.77508° N, 122.41933° W".
 * Numbers always use a dot, so the comma between them cannot be mistaken for a decimal mark.
 */
private fun formatLocation(exif: ExifMetadata, resources: Resources): String? {
    val lat = exif.latitude ?: return null
    val lon = exif.longitude ?: return null
    val text = String.format(
        Locale.US, "%.5f\u00B0 %s, %.5f\u00B0 %s",
        kotlin.math.abs(lat), resources.getString(if (lat >= 0) R.string.location_north else R.string.location_south),
        kotlin.math.abs(lon), resources.getString(if (lon >= 0) R.string.location_east else R.string.location_west)
    )
    val alt = exif.altitudeMeters ?: return text
    return text + String.format(Locale.US, " \u2022 %.0f m", alt)
}

@Composable
private fun ExifRow(label: String, value: String?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.4f)
        )
        Text(
            text = value ?: stringResource(R.string.not_available),
            style = MaterialTheme.typography.bodyMedium,
            color = if (value == null) MaterialTheme.colorScheme.onSurfaceVariant
            else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(0.6f)
        )
    }
}

@Composable
private fun StripModeCard(
    selected: StripMode,
    onSelect: (StripMode) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                stringResource(R.string.strip_mode_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                stringResource(R.string.strip_mode_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))

            Column(Modifier.selectableGroup()) {
                StripModeRow(
                    label = stringResource(R.string.strip_all),
                    description = stringResource(R.string.strip_all_desc),
                    selected = selected == StripMode.ALL,
                    onClick = { onSelect(StripMode.ALL) }
                )
                StripModeRow(
                    label = stringResource(R.string.strip_gps),
                    description = stringResource(R.string.strip_gps_desc),
                    selected = selected == StripMode.GPS_ONLY,
                    onClick = { onSelect(StripMode.GPS_ONLY) }
                )
            }
        }
    }
}

@Composable
private fun StripModeRow(
    label: String,
    description: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // The whole row is the click target; a second handler here would be a
        // separate focus stop for TalkBack.
        RadioButton(selected = selected, onClick = null)
        Column(modifier = Modifier.padding(start = 8.dp)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ComparisonCard(
    original: ExifMetadata,
    clean: ExifMetadata,
    onDismiss: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(R.string.comparison_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.dismiss), color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            }
            Spacer(modifier = Modifier.height(12.dp))

            val diffs = listOf(
                // Raw GPS tags count as present even when Android redacted their values.
                Triple(
                    stringResource(R.string.comparison_gps),
                    original.hasLocation || original.gpsLatitude != null,
                    clean.hasLocation || clean.gpsLatitude != null
                ),
                Triple(
                    stringResource(R.string.comparison_camera),
                    original.make != null || original.model != null,
                    clean.make != null || clean.model != null
                ),
                Triple(stringResource(R.string.exif_lens), original.lens != null, clean.lens != null),
                Triple(
                    stringResource(R.string.exif_date_taken),
                    original.dateTimeOriginal != null,
                    clean.dateTimeOriginal != null
                ),
                Triple(stringResource(R.string.exif_exposure), original.exposureTime != null, clean.exposureTime != null),
                Triple(stringResource(R.string.exif_aperture), original.fNumber != null, clean.fNumber != null),
                Triple(stringResource(R.string.exif_iso), original.iso != null, clean.iso != null),
                Triple(stringResource(R.string.exif_focal_length), original.focalLength != null, clean.focalLength != null)
            )

            diffs.forEach { (label, orig, cleaned) ->
                ComparisonRow(label, orig, cleaned)
            }
        }
    }
}

@Composable
private fun ComparisonRow(label: String, original: Boolean, clean: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer
        )
        Text(
            text = when {
                original && !clean -> stringResource(R.string.comparison_removed)
                original && clean -> stringResource(R.string.comparison_preserved)
                else -> stringResource(R.string.comparison_not_present)
            },
            style = MaterialTheme.typography.bodyMedium,
            color = when {
                original && !clean -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.onPrimaryContainer
            }
        )
    }
}
