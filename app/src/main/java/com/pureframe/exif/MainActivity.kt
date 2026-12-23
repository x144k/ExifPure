package com.pureframe.exif

import android.os.Bundle
import android.view.WindowManager
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.pureframe.exif.ui.LocalAppContainer
import com.pureframe.exif.ui.navigation.Screen
import com.pureframe.exif.ui.screens.gallery.GalleryScreen
import com.pureframe.exif.ui.screens.detail.DetailScreen
import com.pureframe.exif.ui.screens.history.ExportHistoryScreen
import com.pureframe.exif.ui.screens.lock.AppLockScreen
import com.pureframe.exif.ui.screens.lock.SystemDialogGrace
import com.pureframe.exif.ui.screens.settings.SettingsScreen
import com.pureframe.exif.ui.screens.splash.SplashFlareScreen
import com.pureframe.exif.ui.screens.viewer.ImageViewerScreen
import com.pureframe.exif.data.local.EncryptedPreferenceStorage
import com.pureframe.exif.ui.theme.ExifPureTheme

class MainActivity : FragmentActivity() {

    // Set to true when the activity enters the background (not just config change).
    // Used to trigger the lock screen on resume without relying on ON_STOP,
    // which is unreliable on API < 28 and during split-screen transitions.
    private var wasBackgrounded = false
    private var lastPauseTime = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

        wasBackgrounded = savedInstanceState?.getBoolean("was_bg", false) ?: false
        // If restoring from an older version that did not save lastPauseTime,
        // use -1 as a sentinel so the lock check is skipped rather than
        // treating a missing value as epoch zero (which would always trigger).
        lastPauseTime = if (savedInstanceState?.containsKey("last_pause_time") == true) {
            savedInstanceState.getLong("last_pause_time")
        } else {
            -1L
        }

        val container = (application as ExifPureApplication).container
        val activity = this@MainActivity

        setContent {
            CompositionLocalProvider(LocalAppContainer provides container) {
                val themeMode by container.themeModeFlow.collectAsState()
                val darkTheme = when (themeMode) {
                    EncryptedPreferenceStorage.VALUE_DARK -> true
                    EncryptedPreferenceStorage.VALUE_LIGHT -> false
                    else -> isSystemInDarkTheme()
                }
                ExifPureTheme(darkTheme = darkTheme) {
                    var showFlare by rememberSaveable { mutableStateOf(true) }
                    var isLocked by rememberSaveable { mutableStateOf(container.prefs.appLockEnabled) }
                    val navController = rememberNavController()

                    val lifecycleOwner = LocalLifecycleOwner.current
                    // Lock on resume only if the app was genuinely backgrounded.
                    // ON_PAUSE starts the clock because ON_STOP can arrive late, and is not
                    // sent while the activity stays visible (multi-window). ON_STOP only
                    // cancels the system-dialog excuse below.
                    DisposableEffect(lifecycleOwner) {
                        val observer = LifecycleEventObserver { _, event ->
                            when (event) {
                                Lifecycle.Event.ON_PAUSE -> {
                                    // Use the captured activity reference instead of casting the
                                    // lifecycle owner, which may be a wrapper that is not an Activity.
                                    // Do not treat rotation or resize as backgrounding.
                                    if (!activity.isChangingConfigurations) {
                                        wasBackgrounded = true
                                        lastPauseTime = System.currentTimeMillis()
                                    }
                                }
                                Lifecycle.Event.ON_STOP -> {
                                    // Hidden, not just covered by a dialog: a dialog opened
                                    // before this no longer excuses the pause. The mark lives
                                    // in the container, so this holds even if the activity is
                                    // recreated (theme or language change) while away.
                                    if (!activity.isChangingConfigurations) container.systemDialogs.clear()
                                }
                                Lifecycle.Event.ON_RESUME -> {
                                    // Only lock if the app was genuinely backgrounded for
                                    // more than a brief moment. Closing a share sheet, permission
                                    // or delete prompt the app opened itself does not lock, however
                                    // long it stayed open, as long as the app was never hidden.
                                    val goneFor = System.currentTimeMillis() - lastPauseTime
                                    val ownDialog = container.systemDialogs.consume(lastPauseTime)
                                    if (wasBackgrounded && lastPauseTime >= 0 && container.prefs.appLockEnabled &&
                                        goneFor > SystemDialogGrace.LOCK_AFTER_MS && !ownDialog
                                    ) {
                                        isLocked = true
                                    }
                                    // Always reset so a later resume without backgrounding
                                    // does not incorrectly lock (e.g. after disabling lock).
                                    wasBackgrounded = false
                                }
                                else -> { /* no-op */ }
                            }
                        }
                        lifecycleOwner.lifecycle.addObserver(observer)
                        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                    }

                    if (showFlare) {
                        SplashFlareScreen(onFinished = { showFlare = false })
                    } else if (isLocked) {
                        AppLockScreen(onUnlock = { isLocked = false })
                    } else {
                        // The old screen still takes taps while it fades out, so a double tap
                        // on Back would close the gallery too and leave the app blank.
                        val goBack: () -> Unit = {
                            if (navController.previousBackStackEntry != null) navController.popBackStack()
                        }
                        NavHost(navController, startDestination = Screen.Gallery.route) {
                            composable(Screen.Gallery.route) {
                                GalleryScreen(
                                    onPhotoClick = { photo ->
                                        navController.navigate(Screen.Detail.createRoute(photo.id)) {
                                            launchSingleTop = true
                                        }
                                    },
                                    onSettingsClick = {
                                        navController.navigate(Screen.Settings.route) {
                                            launchSingleTop = true
                                        }
                                    }
                                )
                            }
                            composable(Screen.Detail.route) { backStack ->
                                val id = backStack.arguments?.getString("photoId")?.toLongOrNull()
                                if (id != null) {
                                    DetailScreen(
                                        photoId = id,
                                        onBack = goBack,
                                        onImageClick = {
                                            navController.navigate(Screen.Viewer.createRoute(id)) {
                                                launchSingleTop = true
                                            }
                                        }
                                    )
                                }
                            }
                            composable(Screen.Viewer.route) { backStack ->
                                val id = backStack.arguments?.getString("photoId")?.toLongOrNull()
                                if (id != null) {
                                    ImageViewerScreen(
                                        photoId = id,
                                        onBack = goBack
                                    )
                                }
                            }
                            composable(Screen.History.route) {
                                ExportHistoryScreen(onBack = goBack)
                            }
                            composable(Screen.Settings.route) {
                                SettingsScreen(
                                    onBack = goBack,
                                    onHistoryClick = {
                                        navController.navigate(Screen.History.route) {
                                            launchSingleTop = true
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("was_bg", wasBackgrounded)
        outState.putLong("last_pause_time", lastPauseTime)
    }
}
