package com.neuron.ai

import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.neuron.ai.core.settings.ThemeMode
import com.neuron.ai.data.storage.DeviceStorage
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.NeuronApp
import com.neuron.ai.ui.theme.NeuronTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var container: AppContainer
    private var hasPromptedStorageOnLaunch = false
    private val pendingNavigationRoute = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        container = (application as NeuronApplication).container

        // Handle notification deep-links, Share-to-Neuron intents, and Home Widget triggers.
        handleIncomingIntent(intent)

        // Startup storage permission flow: prompt user immediately on app launch if missing
        checkStoragePermissionOnLaunch()

        setContent {
            val settings = container.settingsRepository
            val initialTheme = remember { settings.initialThemeModeSnapshot() }
            val themeMode by settings.themeMode
                .collectAsStateWithLifecycle(initialValue = initialTheme)

            // SYSTEM must follow the OS setting, not force light.
            val darkMode = when (themeMode) {
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
            }

            NeuronTheme(darkMode = darkMode) {
                // Sync system-bar icon appearance when darkMode changes without re-running on frame 1 redundantly.
                val view = androidx.compose.ui.platform.LocalView.current
                val lastSyncedDarkMode = remember { arrayOfNulls<Boolean>(1) }
                if (!view.isInEditMode) {
                    androidx.compose.runtime.LaunchedEffect(darkMode) {
                        val window = (view.context as? android.app.Activity)?.window
                        if (window != null) {
                            if (lastSyncedDarkMode[0] != null) {
                                enableEdgeToEdge(
                                    statusBarStyle = SystemBarStyle.auto(
                                        AndroidColor.TRANSPARENT,
                                        AndroidColor.TRANSPARENT
                                    ) { darkMode },
                                    navigationBarStyle = SystemBarStyle.auto(
                                        AndroidColor.TRANSPARENT,
                                        AndroidColor.TRANSPARENT
                                    ) { darkMode }
                                )
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                    window.isNavigationBarContrastEnforced = false
                                    window.isStatusBarContrastEnforced = false
                                }
                            }
                            lastSyncedDarkMode[0] = darkMode
                            window.setBackgroundDrawable(
                                android.graphics.drawable.ColorDrawable(
                                    if (darkMode) 0xFF0B0D10.toInt() else 0xFFFFFFFF.toInt()
                                )
                            )
                            val controller =
                                androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
                            controller.isAppearanceLightStatusBars = !darkMode
                            controller.isAppearanceLightNavigationBars = !darkMode
                        }
                    }
                }
                // One full-screen image viewer above every screen: a tapped
                // picture (reply image or card thumbnail) opens here with a
                // close cross and a download button.
                // In-app file viewer (code with syntax highlighting, HTML with
                // a Preview tab, download) sits above every screen so chat
                // cards can open a file without leaving the app.
                com.neuron.ai.ui.files.FileViewerHost {
                    com.neuron.ai.ui.files.ArtifactStudioHost {
                        com.neuron.ai.ui.components.ImageViewerHost {
                            NeuronApp(
                                container = container,
                                pendingNavigationRoute = pendingNavigationRoute,
                                onConsumePendingRoute = { pendingNavigationRoute.value = null }
                            )
                            // Full-screen report left by the PREVIOUS run when it crashed.
                            // Rendered as a dialog so it sits above every screen, and it
                            // shows nothing at all after a clean launch.
                            com.neuron.ai.ui.CrashReportGate()
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        intent.getStringExtra("navigate_to")?.let { route ->
            pendingNavigationRoute.value = route
            intent.removeExtra("navigate_to")
        }
        val widgetAction = intent.getStringExtra(com.neuron.ai.ui.widget.NeuronQuickWidgetProvider.EXTRA_WIDGET_ACTION)
        if (widgetAction == com.neuron.ai.ui.widget.NeuronQuickWidgetProvider.ACTION_VOICE) {
            container.pendingVoiceTrigger.value = true
            intent.removeExtra(com.neuron.ai.ui.widget.NeuronQuickWidgetProvider.EXTRA_WIDGET_ACTION)
        }

        when (intent.action) {
            Intent.ACTION_SEND -> {
                val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()?.takeIf { it.isNotBlank() }
                val sharedSubject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim()?.takeIf { it.isNotBlank() }
                val combinedText = listOfNotNull(sharedSubject, sharedText)
                    .distinct()
                    .joinToString("\n\n")
                    .takeIf { it.isNotBlank() }

                @Suppress("DEPRECATION")
                val streamUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }

                if (combinedText != null || streamUri != null) {
                    // Consume once to avoid re-importing the same share on configuration/process recreation.
                    intent.action = null
                    intent.removeExtra(Intent.EXTRA_TEXT)
                    intent.removeExtra(Intent.EXTRA_SUBJECT)
                    intent.removeExtra(Intent.EXTRA_STREAM)
                    lifecycleScope.launch(container.dispatchers.io) {
                        val imported = streamUri?.let { container.attachmentStore.importFromUri(it) }
                        container.pendingShare.value = AppContainer.SharedContentPayload(
                            text = combinedText,
                            attachments = listOfNotNull(imported)
                        )
                        pendingNavigationRoute.value = com.neuron.ai.ui.navigation.Routes.HOME
                    }
                }
            }

            Intent.ACTION_SEND_MULTIPLE -> {
                val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()?.takeIf { it.isNotBlank() }
                @Suppress("DEPRECATION")
                val uris: List<Uri> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
                } else {
                    intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
                }
                if (sharedText != null || uris.isNotEmpty()) {
                    // Consume once to avoid re-importing the same share on configuration/process recreation.
                    intent.action = null
                    intent.removeExtra(Intent.EXTRA_TEXT)
                    intent.removeExtra(Intent.EXTRA_STREAM)
                    lifecycleScope.launch(container.dispatchers.io) {
                        val imported = uris.take(5).mapNotNull { container.attachmentStore.importFromUri(it) }
                        container.pendingShare.value = AppContainer.SharedContentPayload(
                            text = sharedText,
                            attachments = imported
                        )
                        pendingNavigationRoute.value = com.neuron.ai.ui.navigation.Routes.HOME
                    }
                }
            }
        }
    }

    private var storageCheckScheduled = false

    override fun onResume() {
        super.onResume()
        if (!hasPromptedStorageOnLaunch && !storageCheckScheduled) {
            checkStoragePermissionOnLaunch()
        }
    }

    private fun checkStoragePermissionOnLaunch() {
        if (!hasPromptedStorageOnLaunch && !storageCheckScheduled) {
            storageCheckScheduled = true
            lifecycleScope.launch(container.dispatchers.io) {
                kotlinx.coroutines.delay(350L)
                val setupDone = container.settingsRepository.hasCompletedInitialSetup.first()
                if (setupDone && !hasPromptedStorageOnLaunch) {
                    hasPromptedStorageOnLaunch = true
                    val prefs = getSharedPreferences("neuron_launch_prefs", Context.MODE_PRIVATE)
                    val alreadyPrompted = prefs.getBoolean("has_prompted_storage_launch", false)
                    if (!alreadyPrompted && !DeviceStorage.hasAccess(this@MainActivity)) {
                        prefs.edit().putBoolean("has_prompted_storage_launch", true).apply()
                        kotlinx.coroutines.withContext(container.dispatchers.main) {
                            promptStorageAccess()
                        }
                    }
                }
            }
        }
    }

    private fun promptStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val intent = DeviceStorage.accessIntent(this)
                ?: Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName")
                )
            runCatching { startActivity(intent) }
        } else {
            requestPermissions(
                arrayOf(
                    android.Manifest.permission.READ_EXTERNAL_STORAGE,
                    android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                ),
                1001
            )
        }
    }
}
