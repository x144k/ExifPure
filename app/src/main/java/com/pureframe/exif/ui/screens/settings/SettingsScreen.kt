package com.pureframe.exif.ui.screens.settings

import android.app.Activity
import android.app.KeyguardManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.pureframe.exif.BuildConfig
import com.pureframe.exif.ExifPureApplication
import com.pureframe.exif.R
import com.pureframe.exif.data.local.EncryptedPreferenceStorage
import com.pureframe.exif.data.repository.PhotoRepository
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onHistoryClick: () -> Unit = {}
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val container = remember { (context.applicationContext as ExifPureApplication).container }
    val prefs = container.prefs
    val repository = container.repository
    val scope = rememberCoroutineScope()

    // Writes go through the repository. Starting undispatched queues each one at
    // the tap itself, so they keep their order and leaving the screen right away
    // cannot drop one.
    fun save(block: suspend PhotoRepository.() -> Unit) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) { repository.block() }
    }

    var theme by remember { mutableStateOf(prefs.themeMode) }
    var outputDir by remember { mutableStateOf(prefs.outputDirName) }
    var defaultStrip by remember { mutableStateOf(prefs.defaultStripMode) }
    var sortOrder by remember { mutableStateOf(prefs.sortOrder) }
    var gridSize by remember { mutableStateOf(prefs.gridSize) }
    var quality by remember { mutableFloatStateOf(prefs.fallbackQuality.toFloat()) }
    var haptic by remember { mutableStateOf(prefs.hapticEnabled) }
    var silentShare by remember { mutableStateOf(prefs.silentShareEnabled) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
        Column(
            modifier = Modifier
                .padding(padding)
                .verticalScroll(rememberScrollState())
        ) {
            Card(modifier = Modifier.padding(16.dp)) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        stringResource(R.string.settings_appearance_layout),
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(Modifier.height(12.dp))

                    Text(stringResource(R.string.settings_theme), style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(4.dp))
                    Column(Modifier.selectableGroup()) {
                        ThemeRow(stringResource(R.string.theme_system), EncryptedPreferenceStorage.VALUE_SYSTEM, theme) { theme = it; container.setThemeMode(it) }
                        ThemeRow(stringResource(R.string.theme_light), EncryptedPreferenceStorage.VALUE_LIGHT, theme) { theme = it; container.setThemeMode(it) }
                        ThemeRow(stringResource(R.string.theme_dark), EncryptedPreferenceStorage.VALUE_DARK, theme) { theme = it; container.setThemeMode(it) }
                    }

                    Spacer(Modifier.height(16.dp))

                    Text(stringResource(R.string.settings_grid_size), style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(4.dp))
                    Column(Modifier.selectableGroup()) {
                        ThemeRow(stringResource(R.string.grid_small), EncryptedPreferenceStorage.GRID_SMALL, gridSize) { gridSize = it; save { setGridSize(it) } }
                        ThemeRow(stringResource(R.string.grid_medium), EncryptedPreferenceStorage.GRID_MEDIUM, gridSize) { gridSize = it; save { setGridSize(it) } }
                        ThemeRow(stringResource(R.string.grid_large), EncryptedPreferenceStorage.GRID_LARGE, gridSize) { gridSize = it; save { setGridSize(it) } }
                    }

                    Spacer(Modifier.height(16.dp))

                    Text(stringResource(R.string.settings_sort_order), style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(4.dp))
                    Column(Modifier.selectableGroup()) {
                        ThemeRow(stringResource(R.string.sort_date_added_desc), EncryptedPreferenceStorage.SORT_DATE_ADDED_DESC, sortOrder) { sortOrder = it; save { setSortOrder(it) } }
                        ThemeRow(stringResource(R.string.sort_date_added_asc), EncryptedPreferenceStorage.SORT_DATE_ADDED_ASC, sortOrder) { sortOrder = it; save { setSortOrder(it) } }
                        ThemeRow(stringResource(R.string.sort_name_asc), EncryptedPreferenceStorage.SORT_NAME_ASC, sortOrder) { sortOrder = it; save { setSortOrder(it) } }
                        ThemeRow(stringResource(R.string.sort_name_desc), EncryptedPreferenceStorage.SORT_NAME_DESC, sortOrder) { sortOrder = it; save { setSortOrder(it) } }
                        ThemeRow(stringResource(R.string.sort_size_desc), EncryptedPreferenceStorage.SORT_SIZE_DESC, sortOrder) { sortOrder = it; save { setSortOrder(it) } }
                    }
                }
            }

            Card(modifier = Modifier.padding(16.dp)) {
                // The whole row toggles, so tapping the label works and TalkBack
                // reads label and state as one switch.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = haptic,
                            role = Role.Switch,
                            onValueChange = { haptic = it; save { setHapticEnabled(it) } }
                        )
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.settings_haptic), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.settings_haptic_desc), style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = haptic, onCheckedChange = null)
                }
            }

            Card(modifier = Modifier.padding(16.dp)) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        stringResource(R.string.settings_export_behavior),
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(Modifier.height(12.dp))

                    Text(stringResource(R.string.settings_default_strip), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.settings_default_strip_desc), style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(4.dp))
                    Column(Modifier.selectableGroup()) {
                        ThemeRow(stringResource(R.string.strip_all), EncryptedPreferenceStorage.STRIP_ALL, defaultStrip) { defaultStrip = it; save { setDefaultStripMode(it) } }
                        ThemeRow(stringResource(R.string.strip_gps), EncryptedPreferenceStorage.STRIP_GPS, defaultStrip) { defaultStrip = it; save { setDefaultStripMode(it) } }
                    }

                    Spacer(Modifier.height(16.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(
                                value = silentShare,
                                role = Role.Switch,
                                onValueChange = { silentShare = it; save { setSilentShareEnabled(it) } }
                            )
                            .heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.settings_silent_share), style = MaterialTheme.typography.bodyMedium)
                            Text(stringResource(R.string.settings_silent_share_desc), style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = silentShare, onCheckedChange = null)
                    }
                }
            }

            Card(modifier = Modifier.padding(16.dp)) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        stringResource(R.string.settings_export_output),
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(Modifier.height(12.dp))

                    Text(stringResource(R.string.settings_save_location), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.settings_save_location_desc), style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(4.dp))
                    OutlinedTextField(
                        value = outputDir,
                        onValueChange = { outputDir = it },
                        label = { Text(stringResource(R.string.settings_subdir_name)) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = {
                            // Null means export would not use the name as typed.
                            val saved = repository.checkOutputDirName(outputDir)
                            if (saved != null) {
                                outputDir = saved
                                save { setOutputDirName(saved) }
                            }
                            Toast.makeText(
                                context,
                                resources.getString(
                                    if (saved != null) R.string.settings_save_location_confirmed
                                    else R.string.settings_save_location_invalid
                                ),
                                Toast.LENGTH_LONG
                            ).show()
                        },
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Text(stringResource(R.string.save))
                    }

                    Spacer(Modifier.height(16.dp))

                    Text(stringResource(R.string.settings_fallback_quality), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.settings_fallback_quality_desc), style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(4.dp))
                    Slider(
                        value = quality,
                        onValueChange = { quality = it },
                        valueRange = 50f..100f,
                        steps = 49,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(stringResource(R.string.settings_quality_percent, quality.toInt()), style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = { save { setFallbackQuality(quality.toInt()) } },
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Text(stringResource(R.string.save))
                    }
                }
            }

            Card(modifier = Modifier.padding(16.dp)) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(stringResource(R.string.settings_history), style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = onHistoryClick,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.settings_view_history))
                    }
                }
            }

            Card(modifier = Modifier.padding(16.dp)) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(stringResource(R.string.settings_security), style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    LockSettings()
                }
            }

            Card(modifier = Modifier.padding(16.dp)) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(stringResource(R.string.settings_data), style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = { save { clearFavorites() } },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.settings_clear_favorites))
                    }
                }
            }

            Card(modifier = Modifier.padding(16.dp)) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(stringResource(R.string.settings_about), style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.settings_version, BuildConfig.VERSION_NAME), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.about_tagline), style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(4.dp))
                    Text(stringResource(R.string.about_privacy), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun LockSettings() {
    val context = LocalContext.current
    val resources = LocalResources.current
    val container = remember { (context.applicationContext as ExifPureApplication).container }
    val prefs = container.prefs

    var lockEnabled by remember { mutableStateOf(prefs.appLockEnabled) }

    fun saveLock(enabled: Boolean) = container.repository.setAppLockEnabled(enabled)
    var showAuthError by remember { mutableStateOf<String?>(null) }
    // True while a prompt or the screen lock check is open, so a second tap on
    // the switch cannot stack another one on top.
    var authInFlight by remember { mutableStateOf(false) }

    fun turnOff() {
        saveLock(false)
        lockEnabled = false
        showAuthError = null
    }

    // Without a strong biometric, turning the lock off goes through the device
    // screen lock instead, like Disable Lock on the lock screen.
    val credentialLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        authInFlight = false
        if (result.resultCode == Activity.RESULT_OK) {
            turnOff()
        } else {
            showAuthError = resources.getString(R.string.lock_auth_failed)
        }
    }

    fun turnOffWithScreenLock() {
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        if (keyguard == null || !keyguard.isDeviceSecure) {
            // No screen lock is set, so there is nothing to check the user against.
            turnOff()
            return
        }
        @Suppress("DEPRECATION") // BiometricPrompt cannot offer credential-only auth on all supported APIs.
        val intent = keyguard.createConfirmDeviceCredentialIntent(
            resources.getString(R.string.lock_disable),
            resources.getString(R.string.lock_disable_confirm)
        )
        if (intent == null) {
            showAuthError = resources.getString(R.string.lock_screen_lock_unavailable)
            return
        }
        try {
            authInFlight = true
            credentialLauncher.launch(intent)
            container.systemDialogs.opening()
        } catch (_: RuntimeException) {
            authInFlight = false
            showAuthError = resources.getString(R.string.lock_screen_lock_unavailable)
        }
    }

    val canAuthStrong = remember {
        if (Build.VERSION.SDK_INT >= 29) {
            val biometricManager = BiometricManager.from(context)
            biometricManager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
                BiometricManager.BIOMETRIC_SUCCESS
        } else false
    }

    fun requestAuthBeforeToggle(targetState: Boolean, onResult: (Boolean) -> Unit) {
        val activity = context as? FragmentActivity ?: run {
            onResult(false)
            return
        }
        // A prompt started now would never call back, leaving the switch blocked.
        if (activity.isFinishing || activity.supportFragmentManager.isStateSaved) {
            onResult(false)
            return
        }
        val executor = ContextCompat.getMainExecutor(context)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    authInFlight = false
                    onResult(true)
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    authInFlight = false
                    onResult(false)
                }
                override fun onAuthenticationFailed() {
                    // Not final: the prompt stays open for another attempt. Errors
                    // and cancellation arrive through onAuthenticationError.
                }
            }
        )
        authInFlight = true
        try {
            prompt.authenticate(
                BiometricPrompt.PromptInfo.Builder()
                    .setTitle(resources.getString(R.string.lock_title))
                    .setSubtitle(resources.getString(R.string.lock_verify_to_change))
                    .setNegativeButtonText(resources.getString(R.string.lock_cancel))
                    .build()
            )
        } catch (_: RuntimeException) {
            // The prompt could not be built or added; leave the setting as it is
            // and let the switch work again.
            authInFlight = false
            onResult(false)
        }
    }

    fun onLockToggle(checked: Boolean) {
        if (authInFlight) return
        if (!canAuthStrong && !checked) {
            turnOffWithScreenLock()
        } else {
            requestAuthBeforeToggle(checked) { success ->
                if (success) {
                    saveLock(checked)
                    lockEnabled = checked
                    showAuthError = null
                } else {
                    showAuthError = resources.getString(R.string.lock_auth_failed)
                }
            }
        }
    }

    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(
                    value = lockEnabled,
                    enabled = canAuthStrong || lockEnabled,
                    role = Role.Switch,
                    onValueChange = ::onLockToggle
                )
                .padding(vertical = 4.dp)
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_biometric_lock), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.settings_biometric_lock_desc), style = MaterialTheme.typography.bodySmall)
            }
            Switch(
                checked = lockEnabled,
                enabled = canAuthStrong || lockEnabled,
                onCheckedChange = null
            )
        }
        if (!canAuthStrong && !lockEnabled) {
            Text(
                stringResource(R.string.lock_no_strong_biometric),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
        showAuthError?.let {
            Text(
                it,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

@Composable
private fun ThemeRow(label: String, value: String, current: String, onSelect: (String) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = current == value,
                role = Role.RadioButton,
                onClick = { onSelect(value) }
            )
            .padding(vertical = 4.dp)
            // The radio no longer pads itself to 48 dp now that the row takes the click.
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // The row handles the click; see the switch rows above.
        RadioButton(selected = current == value, onClick = null)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}
