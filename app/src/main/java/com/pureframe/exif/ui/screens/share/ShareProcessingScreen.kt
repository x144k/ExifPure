package com.pureframe.exif.ui.screens.share

import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pureframe.exif.ExifPureApplication
import com.pureframe.exif.R
import com.pureframe.exif.ui.UiText
import com.pureframe.exif.ui.asString


@Composable
fun ShareProcessingScreen(
    viewModel: ShareViewModel,
    onFinish: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    var shareError by rememberSaveable { mutableStateOf<Int?>(null) }

    // Only auto-start when the ViewModel is truly idle. After a config
    // change the state may already be Success or Error; re-firing would
    // restart processing without user action.
    LaunchedEffect(Unit) {
        if (viewModel.uiState.value is ShareUiState.Idle) {
            viewModel.startProcessing()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.6f)),
        contentAlignment = Alignment.Center
    ) {
        val status = when (val state = uiState) {
            is ShareUiState.Success -> resultTitle(state.results)
            // The catch-all error already says "Processing failed"; do not read it twice.
            is ShareUiState.Error -> if (state.message == UiText.Res(R.string.share_processing_failed)) {
                stringResource(R.string.share_processing_failed)
            } else {
                stringResource(R.string.share_failed_status, state.message.asString())
            }
            else -> stringResource(R.string.share_processing)
        }
        Card(
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .padding(16.dp),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            )
        ) {
            // TalkBack reads the outcome from this small node: it stays while the
            // content below is swapped, so its text changing fires the live region.
            // A live region on the new content would never fire, and one on the card
            // itself would hide the card's text.
            Box(
                Modifier
                    .size(1.dp)
                    .semantics {
                        liveRegion = LiveRegionMode.Polite
                        contentDescription = status
                    }
            )
            AnimatedContent(
                targetState = uiState,
                contentKey = { it::class.simpleName },
                label = "share_state"
            ) { state ->
                when (state) {
                    is ShareUiState.Idle -> {
                        IdleContent()
                    }
                    is ShareUiState.Processing -> {
                        ProcessingContent(state.current, state.total)
                    }
                    is ShareUiState.Success -> {
                        SuccessContent(
                            results = state.results,
                            shareError = shareError,
                            onShare = { cleanUris ->
                                shareError = null
                                val intent = if (cleanUris.size == 1) {
                                    Intent(Intent.ACTION_SEND).apply {
                                        type = "image/*"
                                        putExtra(Intent.EXTRA_STREAM, cleanUris.first())
                                    }
                                } else {
                                    Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                                        type = "image/*"
                                        putParcelableArrayListExtra(
                                            Intent.EXTRA_STREAM,
                                            ArrayList(cleanUris)
                                        )
                                    }
                                }
                                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                val chooser = Intent.createChooser(intent, resources.getString(R.string.share_clean_copy)).apply {
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                try {
                                    context.startActivity(chooser)
                                    (context.applicationContext as ExifPureApplication).container.systemDialogs.opening()
                                } catch (_: android.content.ActivityNotFoundException) {
                                    shareError = R.string.share_no_app
                                } catch (e: Exception) {
                                    shareError = R.string.share_unavailable
                                }
                            },
                            onDone = {
                                shareError = null
                                onFinish()
                            }
                        )
                    }
                    is ShareUiState.Error -> {
                        ErrorContent(
                            message = state.message.asString(),
                            onRetry = {
                                shareError = null
                                viewModel.startProcessing()
                            },
                            onCancel = onFinish
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun IdleContent() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        CircularProgressIndicator()
    }
}

@Composable
private fun ProcessingContent(current: Int, total: Int) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(48.dp),
            strokeWidth = 4.dp
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = stringResource(R.string.share_processing),
            style = MaterialTheme.typography.titleMedium
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.share_progress, current, total),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SuccessContent(
    results: List<ShareResult>,
    @StringRes shareError: Int?,
    onShare: (List<Uri>) -> Unit,
    onDone: () -> Unit
) {
    val successCount = results.count { it.success }
    val failedCount = results.size - successCount
    val cleanUris = results.mapNotNull { it.cleanUri }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(20.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Every image can fail, so the header icon follows the outcome.
            val allFailed = successCount == 0
            Icon(
                imageVector = if (allFailed) Icons.Default.Error else Icons.Default.CheckCircle,
                contentDescription = stringResource(
                    if (allFailed) R.string.export_failed else R.string.share_export_succeeded
                ),
                tint = if (allFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column {
                val firstError = results.firstOrNull { !it.success }?.error
                Text(
                    text = resultTitle(results),
                    style = MaterialTheme.typography.titleMedium
                )
                if (failedCount > 0) {
                    Text(
                        text = stringResource(firstError ?: R.string.export_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        if (results.size > 1) {
            Spacer(modifier = Modifier.height(12.dp))
            LazyColumn(
                modifier = Modifier.height(120.dp)
            ) {
                items(results) { result ->
                    ResultRow(result)
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        if (cleanUris.isNotEmpty()) {
            Button(
                onClick = { onShare(cleanUris) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.share_clean_copies))
            }
            if (shareError != null) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(shareError),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
        }

        OutlinedButton(
            onClick = onDone,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.done))
        }
    }
}

@Composable
private fun resultTitle(results: List<ShareResult>): String {
    val successCount = results.count { it.success }
    val failedCount = results.size - successCount
    return when {
        successCount == 1 && failedCount == 0 -> stringResource(R.string.export_saved)
        successCount == 0 && failedCount == 1 -> stringResource(R.string.export_failed)
        failedCount == 0 -> pluralStringResource(R.plurals.share_saved_count, successCount, successCount)
        else -> pluralStringResource(R.plurals.share_saved_and_failed, failedCount, successCount, failedCount)
    }
}

@Composable
private fun ResultRow(result: ShareResult) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (result.success) Icons.Default.CheckCircle else Icons.Default.Error,
            contentDescription = stringResource(
                if (result.success) R.string.share_export_succeeded else R.string.export_failed
            ),
            tint = if (result.success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = result.originalName,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun ErrorContent(
    message: String,
    onRetry: () -> Unit,
    onCancel: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = Icons.Default.Error,
            // The title below says the same, so the icon is not read out.
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(48.dp)
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.share_processing_failed),
            style = MaterialTheme.typography.titleMedium
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(16.dp))
        Button(
            onClick = onRetry,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.retry))
        }
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedButton(
            onClick = onCancel,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.cancel))
        }
    }
}
