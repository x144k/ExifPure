package com.pureframe.exif.ui.screens.viewer

import android.util.Log
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import com.pureframe.exif.ExifPureApplication
import com.pureframe.exif.R
import com.pureframe.exif.data.model.Photo
import com.pureframe.exif.data.repository.PhotoRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class ImageViewerViewModel(
    private val repository: PhotoRepository,
    private val photoId: Long
) : ViewModel() {
    private val _photo = MutableStateFlow<Photo?>(null)
    val photo: StateFlow<Photo?> = _photo.asStateFlow()

    /** True when the photo no longer exists or cannot be read. */
    private val _notFound = MutableStateFlow(false)
    val notFound: StateFlow<Boolean> = _notFound.asStateFlow()

    init {
        viewModelScope.launch {
            val p = try {
                repository.getPhoto(photoId)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Failed to load photo: ${e.javaClass.simpleName}")
                null
            }
            if (p == null) _notFound.value = true else _photo.value = p
        }
    }

    companion object {
        private const val TAG = "ImageViewerViewModel"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImageViewerScreen(
    photoId: Long,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val viewModel: ImageViewerViewModel = viewModel(
        key = photoId.toString(),
        factory = remember(photoId) {
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    val app = context.applicationContext as ExifPureApplication
                    return ImageViewerViewModel(app.container.repository, photoId) as T
                }
            }
        }
    )
    val photo by viewModel.photo.collectAsState()
    val notFound by viewModel.notFound.collectAsState()
    var imageState by remember { mutableStateOf<AsyncImagePainter.State>(AsyncImagePainter.State.Empty) }

    // Pinch, pan and the double-tap animation all write these two values, so the
    // gesture always starts from what is on screen.
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val coroutineScope = rememberCoroutineScope()
    var zoomAnimation by remember { mutableStateOf<Job?>(null) }

    // Double tap zooms to 3x, or back out to fit when already zoomed in.
    fun toggleZoom() {
        val target = if (scale < 2f) 3f else 1f
        val startScale = scale
        val startOffset = offset
        zoomAnimation?.cancel()
        zoomAnimation = coroutineScope.launch {
            animate(0f, 1f, animationSpec = tween(200)) { t, _ ->
                scale = startScale + (target - startScale) * t
                if (target == 1f) offset = lerp(startOffset, Offset.Zero, t)
            }
        }
    }

    // Pan limits follow the area the image is drawn in, so they stay right after
    // a rotation (the activity handles rotation itself and keeps this state).
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    fun clamp(o: Offset, s: Float): Offset {
        if (s <= 1f) return Offset.Zero
        val maxX = (s - 1) * viewSize.width * 0.5f
        val maxY = (s - 1) * viewSize.height * 0.5f
        return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
    }

    val zoomLabel = stringResource(R.string.viewer_zoom)
    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        // A pinch takes over from a double-tap animation still running.
        zoomAnimation?.cancel()
        val newScale = (scale * zoomChange).coerceIn(1f, 5f)
        offset = clamp(offset + panChange * newScale, newScale)
        scale = newScale
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        photo?.displayName ?: stringResource(R.string.viewer_title),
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
                }
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(Color.Black)
                .onSizeChanged {
                    viewSize = it
                    offset = clamp(offset, scale)
                },
            contentAlignment = Alignment.Center
        ) {
            photo?.let { p ->
                AsyncImage(
                    model = p.uri,
                    contentDescription = p.displayName,
                    // Coil sizes the request to this full-screen box, so even very
                    // large photos are decoded at about screen resolution.
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onDoubleTap = { toggleZoom() }
                            )
                        }
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        }
                        .transformable(state = transformState)
                        // Pinch and double tap have no TalkBack equivalent; this action does
                        // what a double tap does.
                        .semantics {
                            if (imageState is AsyncImagePainter.State.Success) {
                                customActions = listOf(
                                    CustomAccessibilityAction(zoomLabel) { toggleZoom(); true }
                                )
                            }
                        },
                    contentScale = ContentScale.Fit,
                    onState = { imageState = it }
                )
            }
            when {
                notFound -> Text(stringResource(R.string.viewer_not_found), color = Color.White)
                photo == null || imageState is AsyncImagePainter.State.Empty ||
                    imageState is AsyncImagePainter.State.Loading ->
                    CircularProgressIndicator(color = Color.White)
                imageState is AsyncImagePainter.State.Error ->
                    Text(stringResource(R.string.viewer_load_failed), color = Color.White)
            }
        }
    }
}
