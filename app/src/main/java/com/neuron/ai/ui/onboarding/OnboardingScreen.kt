package com.neuron.ai.ui.onboarding

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.neuron.ai.data.terminal.LinuxDistro
import com.neuron.ai.data.terminal.LinuxEnvironment
import com.neuron.ai.data.terminal.LinuxInstallState
import com.neuron.ai.data.terminal.LinuxRuntimeStatus
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.components.NeuronSlidingPillTrack
import com.neuron.ai.ui.components.neuronScreenPaneTransition
import com.neuron.ai.ui.components.screenContentEntrance
import com.neuron.ai.ui.theme.LocalAppDarkMode
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing
import kotlinx.coroutines.launch
import java.util.Locale

private enum class SetupScreenStep {
    PERMISSIONS,
    PACKAGES
}

/**
 * Clean 2-screen Environment Setup:
 * 1) Permissions screen (All Files Storage, Microphone, Notifications)
 * 2) Package & Linux Runtime Download screen (fast download progress, Python/Git essentials, live install logs)
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OnboardingScreen(
    container: AppContainer,
    onFinished: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onOpenTerminal: () -> Unit = {},
    onBack: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val installer = container.linuxBootstrapInstaller

    val installState by installer.installState.collectAsStateWithLifecycle()
    val runtimeStatus by installer.runtimeStatus.collectAsStateWithLifecycle()
    val installLogs by installer.installLogs.collectAsStateWithLifecycle()

    var currentStep by rememberSaveable { mutableStateOf(SetupScreenStep.PERMISSIONS) }
    var selectedDistro by rememberSaveable { mutableStateOf(LinuxDistro.TERMUX) }
    var finishing by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        LinuxEnvironment.initialize(context)
        installer.refreshStatus()
        if (installState != LinuxInstallState.Idle) {
            currentStep = SetupScreenStep.PACKAGES
        }
    }

    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    fun checkNotificationsEnabled(): Boolean {
        val osEnabled = androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return osEnabled
        val permGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        return permGranted || osEnabled
    }

    var hasNotificationPermission by remember { mutableStateOf(checkNotificationsEnabled()) }
    var notificationPromptedOnce by rememberSaveable { mutableStateOf(false) }

    fun openNotificationSettings() {
        val pkgIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(pkgIntent) }.onFailure {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:${context.packageName}")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                )
            }
        }
    }

    fun checkStorage(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Environment.isExternalStorageManager()
    } else {
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
    }

    var hasStoragePermission by remember { mutableStateOf(checkStorage()) }
    var hasContactsPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasStoragePermission = checkStorage()
                hasMicPermission = ContextCompat.checkSelfPermission(
                    context, Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                hasNotificationPermission = checkNotificationsEnabled()
                hasContactsPermission = ContextCompat.checkSelfPermission(
                    context, Manifest.permission.READ_CONTACTS
                ) == PackageManager.PERMISSION_GRANTED
                installer.refreshStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val storageLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { hasStoragePermission = it }
    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { hasMicPermission = it }
    val contactsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { hasContactsPermission = it }
    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val enabledNow = granted || checkNotificationsEnabled()
        hasNotificationPermission = enabledNow
        if (!enabledNow) {
            // Android 13-15 on targetSdk 28 can suppress the runtime dialog after first denial
            // or before notification settings are enabled — open App Notification Settings directly.
            openNotificationSettings()
        }
    }

    fun completeSetup() {
        if (finishing) return
        finishing = true
        scope.launch {
            container.settingsRepository.setCompletedInitialSetup(true)
            onFinished()
        }
    }

    BackHandler(enabled = currentStep == SetupScreenStep.PACKAGES) {
        currentStep = SetupScreenStep.PERMISSIONS
    }

    val isDark = LocalAppDarkMode.current
    val screenBg = if (isDark) Color(0xFF0B1020) else Color(0xFFF5F7FB)

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(screenBg)
            .statusBarsPadding()
            .navigationBarsPadding(),
        containerColor = screenBg,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = if (currentStep == SetupScreenStep.PERMISSIONS) "Permissions Setup" else "Package & Linux Setup",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 19.sp
                            )
                        )
                        Text(
                            text = if (currentStep == SetupScreenStep.PERMISSIONS) "Screen 1 of 2" else "Screen 2 of 2",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    val handleBack: (() -> Unit)? = when {
                        currentStep == SetupScreenStep.PACKAGES -> { { currentStep = SetupScreenStep.PERMISSIONS } }
                        onBack != null -> onBack
                        else -> null
                    }
                    if (handleBack != null) {
                        IconButton(onClick = handleBack) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                        }
                    }
                },
                actions = {
                    if (onBack == null && currentStep == SetupScreenStep.PERMISSIONS) {
                        TextButton(onClick = { completeSetup() }, enabled = !finishing) {
                            Text("Skip")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = screenBg)
            )
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 3.dp,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.lg, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (currentStep == SetupScreenStep.PERMISSIONS) {
                        Button(
                            onClick = { currentStep = SetupScreenStep.PACKAGES },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                        ) {
                            Text(
                                text = "Next: Package Download",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                            )
                            Spacer(Modifier.width(8.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    } else {
                        OutlinedButton(
                            onClick = { currentStep = SetupScreenStep.PERMISSIONS },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.height(50.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = null,
                                modifier = Modifier.size(17.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Permissions")
                        }
                        Button(
                            onClick = { completeSetup() },
                            enabled = !finishing,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(50.dp)
                        ) {
                            Text(
                                text = if (onBack != null) "Done" else "Continue to Neuron",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                            )
                            Spacer(Modifier.width(6.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .screenContentEntrance()
        ) {
            // Crisp 2-Screen Step Pill Switcher
            SetupStepSwitcher(
                current = currentStep,
                onSelect = { currentStep = it },
                modifier = Modifier.padding(horizontal = Spacing.lg, vertical = 6.dp)
            )

            AnimatedContent(
                targetState = currentStep,
                transitionSpec = {
                    neuronScreenPaneTransition(forward = targetState.ordinal >= initialState.ordinal)
                },
                label = "setupScreenTransition",
                modifier = Modifier.weight(1f)
            ) { step ->
                when (step) {
                    SetupScreenStep.PERMISSIONS -> PermissionsSetupPage(
                        hasStoragePermission = hasStoragePermission,
                        hasMicPermission = hasMicPermission,
                        hasContactsPermission = hasContactsPermission,
                        hasNotificationPermission = hasNotificationPermission,
                        onGrantStorage = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                runCatching {
                                    context.startActivity(
                                        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                                            data = Uri.parse("package:${context.packageName}")
                                        }
                                    )
                                }.onFailure {
                                    runCatching {
                                        context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                                    }
                                }
                            } else {
                                storageLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                            }
                        },
                        onGrantMic = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                        onGrantContacts = { contactsLauncher.launch(Manifest.permission.READ_CONTACTS) },
                        onGrantNotifications = {
                            com.neuron.ai.data.agent.AgentRunService.ensureChannels(context)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                if (notificationPromptedOnce) {
                                    openNotificationSettings()
                                } else {
                                    notificationPromptedOnce = true
                                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            } else {
                                openNotificationSettings()
                            }
                        }
                    )

                    SetupScreenStep.PACKAGES -> PackagesDownloadPage(
                        selectedDistro = selectedDistro,
                        onSelectDistro = { selectedDistro = it },
                        installState = installState,
                        runtimeStatus = runtimeStatus,
                        installLogs = installLogs,
                        onInstall = { installer.install(selectedDistro) },
                        onInstallEssentials = { installer.installEssentials(selectedDistro) },
                        onUninstall = { installer.uninstall(it) },
                        onCancel = { installer.cancelInstall() },
                        onResetError = { installer.resetError() }
                    )
                }
            }
        }
    }
}

@Composable
private fun SetupStepSwitcher(
    current: SetupScreenStep,
    onSelect: (SetupScreenStep) -> Unit,
    modifier: Modifier = Modifier
) {
    val steps = remember {
        listOf(
            Triple(SetupScreenStep.PERMISSIONS, "1. Permissions", Icons.Outlined.Security),
            Triple(SetupScreenStep.PACKAGES, "2. Packages", Icons.Outlined.Inventory2)
        )
    }
    NeuronSlidingPillTrack(
        segmentCount = steps.size,
        selectedIndex = current.ordinal,
        modifier = modifier,
        trackColor = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        pillColor = MaterialTheme.colorScheme.primary,
        trackPadding = 4.dp,
        segmentGap = 6.dp,
        pillHeight = 40.dp
    ) {
        steps.forEach { (step, label, icon) ->
            val active = current == step
            val fg by animateColorAsState(
                targetValue = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                animationSpec = tween(240, easing = FastOutSlowInEasing),
                label = "setupStepFg"
            )
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onSelect(step) }
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = label,
                    fontSize = 13.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    color = fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun PermissionsSetupPage(
    hasStoragePermission: Boolean,
    hasMicPermission: Boolean,
    hasContactsPermission: Boolean,
    hasNotificationPermission: Boolean,
    onGrantStorage: () -> Unit,
    onGrantMic: () -> Unit,
    onGrantContacts: () -> Unit,
    onGrantNotifications: () -> Unit
) {
    val showNotif = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    val totalCount = if (showNotif) 4 else 3
    val grantedCount = listOfNotNull(
        hasStoragePermission,
        hasMicPermission,
        hasContactsPermission,
        hasNotificationPermission.takeIf { showNotif }
    ).count { it }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.lg, vertical = Spacing.md),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Hero Banner
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.horizontalGradient(
                            listOf(
                                Color(0xFF4F46E5).copy(alpha = 0.12f),
                                Color(0xFF0EA5E9).copy(alpha = 0.08f)
                            )
                        )
                    )
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF4F46E5)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Security,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(25.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Essential Permissions",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "$grantedCount of $totalCount active",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (grantedCount == totalCount) Color(0xFF10B981) else MaterialTheme.colorScheme.primary
                    )
                }
                StatusBadge(
                    text = if (grantedCount == totalCount) "Ready" else "Setup",
                    active = grantedCount == totalCount
                )
            }
        }

        PermissionCard(
            icon = Icons.Outlined.Folder,
            accent = Color(0xFF2563EB),
            title = "All Files Storage",
            subtitle = "Read & edit code workspaces, GGUF models, and browser downloads.",
            granted = hasStoragePermission,
            onGrant = onGrantStorage
        )

        PermissionCard(
            icon = Icons.Outlined.Mic,
            accent = Color(0xFF7C3AED),
            title = "Microphone",
            subtitle = "Voice chat conversations and offline speech recognition.",
            granted = hasMicPermission,
            onGrant = onGrantMic
        )

        PermissionCard(
            icon = Icons.Outlined.Contacts,
            accent = Color(0xFF0284C7),
            title = "Contacts",
            subtitle = "Fast contact lookup for direct messaging & calling playbooks.",
            granted = hasContactsPermission,
            onGrant = onGrantContacts
        )

        if (showNotif) {
            PermissionCard(
                icon = Icons.Outlined.Notifications,
                accent = Color(0xFF059669),
                title = "Notifications",
                subtitle = "Scheduled AI task completion alerts and background updates.",
                granted = hasNotificationPermission,
                onGrant = onGrantNotifications
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PackagesDownloadPage(
    selectedDistro: LinuxDistro,
    onSelectDistro: (LinuxDistro) -> Unit,
    installState: LinuxInstallState,
    runtimeStatus: LinuxRuntimeStatus,
    installLogs: List<String>,
    onInstall: () -> Unit,
    onInstallEssentials: () -> Unit,
    onUninstall: (LinuxDistro) -> Unit,
    onCancel: () -> Unit,
    onResetError: () -> Unit
) {
    val isBusy = installState is LinuxInstallState.Downloading ||
        installState is LinuxInstallState.Extracting ||
        installState is LinuxInstallState.Verifying ||
        installState is LinuxInstallState.InstallingTools
    val selectedInstalled = selectedDistro in runtimeStatus.installedDistros
    val logListState = rememberLazyListState()
    val clipboard = LocalClipboardManager.current
    var logsCopied by remember { mutableStateOf(false) }

    LaunchedEffect(logsCopied) {
        if (logsCopied) {
            kotlinx.coroutines.delay(2_000L)
            logsCopied = false
        }
    }

    LaunchedEffect(installLogs.size) {
        if (installLogs.isNotEmpty()) {
            logListState.animateScrollToItem(installLogs.lastIndex)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.lg, vertical = Spacing.md),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Hero Runtime Header
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.horizontalGradient(
                            listOf(
                                Color(0xFF059669).copy(alpha = 0.12f),
                                Color(0xFF0284C7).copy(alpha = 0.08f)
                            )
                        )
                    )
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(Color(0xFF059669)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Terminal,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Linux & Python Runtime",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = runtimeStatus.activeShellName +
                                if (runtimeStatus.totalDiskMb > 0.5f) {
                                    " · ${String.format(Locale.US, "%.1f MB", runtimeStatus.totalDiskMb)}"
                                } else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    StatusBadge(
                        text = if (runtimeStatus.installedDistros.isNotEmpty()) "Installed" else "Not Installed",
                        active = runtimeStatus.installedDistros.isNotEmpty()
                    )
                }

                if (runtimeStatus.installedDistros.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        StatusBadge(
                            text = if (runtimeStatus.hasPython) "Python ✓" else "Python missing",
                            active = runtimeStatus.hasPython
                        )
                        StatusBadge(
                            text = if (runtimeStatus.hasGit) "Git ✓" else "Git missing",
                            active = runtimeStatus.hasGit
                        )
                        StatusBadge(
                            text = if (runtimeStatus.hasCurl) "cURL ✓" else "cURL missing",
                            active = runtimeStatus.hasCurl
                        )
                    }
                }
            }
        }

        // Termux Environment Card (single unified Linux/Python runtime)
        listOf(LinuxDistro.TERMUX).forEach { distro ->
            val isSelected = selectedDistro == distro
            val isInstalled = distro in runtimeStatus.installedDistros
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(
                    width = if (isSelected) 2.dp else 1.dp,
                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .clickable(enabled = !isBusy) { onSelectDistro(distro) }
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = distro.displayName,
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
                        )
                        Text(
                            text = "${distro.subtitle} · ${distro.approxSizeLabel}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "Includes Python 3, Git, cURL, unzip & jq",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (isInstalled) {
                        StatusBadge(text = "Ready", active = true)
                        if (!isBusy) {
                            IconButton(
                                onClick = { onUninstall(distro) },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteOutline,
                                    contentDescription = "Remove ${distro.displayName}",
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Download / Extract / Tools Dual Progress (Top = Overall, Bottom = Current Package/File)
        when (val st = installState) {
            is LinuxInstallState.Downloading -> {
                val speedLabel = if (st.speedBytesPerSec > 0L) {
                    String.format(Locale.US, " · %.2f MB/s", st.speedBytesPerSec / (1024f * 1024f))
                } else ""
                val sizeLabel = if (st.totalBytes > 0L) {
                    String.format(
                        Locale.US,
                        "%.1f / %.1f MB (%d%%)%s",
                        st.bytesRead / (1024f * 1024f),
                        st.totalBytes / (1024f * 1024f),
                        st.percent,
                        speedLabel
                    )
                } else {
                    String.format(Locale.US, "%.1f MB%s", st.bytesRead / (1024f * 1024f), speedLabel)
                }
                ProgressBlock(
                    overallTitle = "Overall Setup · ${st.overallPercent}%",
                    overallProgress = st.overallPercent / 100f,
                    itemTitle = st.itemTitle,
                    itemSubtitle = sizeLabel,
                    itemProgress = if (st.totalBytes > 0L) st.percent / 100f else null,
                    onCancel = onCancel
                )
            }
            is LinuxInstallState.Extracting -> {
                ProgressBlock(
                    overallTitle = "Overall Setup · ${st.overallPercent}%",
                    overallProgress = st.overallPercent / 100f,
                    itemTitle = st.itemTitle,
                    itemSubtitle = "${st.percent}%",
                    itemProgress = st.percent / 100f,
                    onCancel = onCancel
                )
            }
            is LinuxInstallState.Verifying -> {
                ProgressBlock(
                    overallTitle = "Overall Setup · ${st.overallPercent}%",
                    overallProgress = st.overallPercent / 100f,
                    itemTitle = "Verifying ${st.distro.displayName} PRoot shell",
                    itemSubtitle = "Testing shell execution & permissions…",
                    itemProgress = null,
                    onCancel = null
                )
            }
            is LinuxInstallState.InstallingTools -> {
                ProgressBlock(
                    overallTitle = "Overall Setup · ${st.overallPercent}%",
                    overallProgress = st.overallPercent / 100f,
                    itemTitle = "Package: ${st.itemTitle}",
                    itemSubtitle = st.itemPercent?.let { "$it% · ${st.message}" } ?: st.message,
                    itemProgress = (st.itemPercent ?: st.percent) / 100f,
                    onCancel = onCancel
                )
            }
            is LinuxInstallState.Completed -> {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFF10B981).copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, Color(0xFF10B981).copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Installed: ${st.verificationOutput}",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = Color(0xFF059669),
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
            is LinuxInstallState.Error -> {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = st.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = onResetError, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Outlined.Close, contentDescription = "Dismiss", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
            LinuxInstallState.Idle -> Unit
        }

        // Primary Download Actions (no clutter)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = onInstall,
                enabled = !isBusy,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
            ) {
                Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (isBusy) "Installing…" else if (selectedInstalled) "Reinstall ${selectedDistro.displayName}" else "Download & Install",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (selectedInstalled && (!runtimeStatus.hasPython || !runtimeStatus.hasGit) && !isBusy) {
                FilledTonalButton(
                    onClick = onInstallEssentials,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.height(48.dp)
                ) {
                    Text("Install Python & Git")
                }
            }
        }

        // Live Package & Installation Console Logs
        AnimatedVisibility(visible = installLogs.isNotEmpty() || isBusy) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color(0xFF0F172A),
                border = BorderStroke(1.dp, Color(0xFF1E293B)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "LIVE INSTALL LOGS (${installLogs.size})",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            color = Color(0xFF38BDF8)
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (isBusy) {
                                Text(
                                    text = "BG SYNC",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace,
                                    color = Color(0xFF10B981)
                                )
                            }
                            if (installLogs.isNotEmpty()) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = Color(0xFF1E293B),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            clipboard.setText(AnnotatedString(installLogs.joinToString("\n")))
                                            logsCopied = true
                                        }
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (logsCopied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                                            contentDescription = "Copy install logs",
                                            tint = if (logsCopied) Color(0xFF34D399) else Color(0xFF94A3B8),
                                            modifier = Modifier.size(13.dp)
                                        )
                                        Text(
                                            text = if (logsCopied) "Copied" else "Copy",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            fontFamily = FontFamily.Monospace,
                                            color = if (logsCopied) Color(0xFF34D399) else Color(0xFFE2E8F0)
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    LazyColumn(
                        state = logListState,
                        contentPadding = PaddingValues(vertical = 2.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 90.dp, max = 230.dp)
                    ) {
                        itemsIndexed(
                            items = installLogs,
                            key = { idx, _ -> idx }
                        ) { _, line ->
                            Text(
                                text = line,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                color = when {
                                    line.startsWith("[error]") || line.contains("error", ignoreCase = true) -> Color(0xFFF87171)
                                    line.startsWith("[done]") || line.startsWith("[verify] OK") -> Color(0xFF34D399)
                                    line.startsWith("[fetch]") || line.startsWith("[setup]") -> Color(0xFF60A5FA)
                                    else -> Color(0xFFE2E8F0)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionCard(
    icon: ImageVector,
    accent: Color,
    title: String,
    subtitle: String,
    granted: Boolean,
    onGrant: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = 1.dp,
            color = if (granted) Color(0xFF10B981).copy(alpha = 0.45f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(enabled = !granted, onClick = onGrant)
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(accent.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(21.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(10.dp))
            if (granted) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF10B981).copy(alpha = 0.14f))
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CheckCircle,
                        contentDescription = "Granted",
                        tint = Color(0xFF10B981),
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "Granted",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Color(0xFF10B981)
                    )
                }
            } else {
                FilledTonalButton(
                    onClick = onGrant,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = accent.copy(alpha = 0.15f),
                        contentColor = accent
                    )
                ) {
                    Text("Allow", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun StatusBadge(text: String, active: Boolean) {
    val color = if (active) Color(0xFF10B981) else MaterialTheme.colorScheme.primary
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = color.copy(alpha = 0.14f)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = color,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun ProgressBlock(
    overallTitle: String,
    overallProgress: Float,
    itemTitle: String,
    itemSubtitle: String,
    itemProgress: Float?,
    onCancel: (() -> Unit)?
) {
    val animatedOverall by animateFloatAsState(
        targetValue = overallProgress.coerceIn(0f, 1f),
        animationSpec = tween(220, easing = FastOutSlowInEasing),
        label = "setupOverallProgress"
    )
    val animatedItem by animateFloatAsState(
        targetValue = (itemProgress ?: 0f).coerceIn(0f, 1f),
        animationSpec = tween(180, easing = FastOutSlowInEasing),
        label = "setupItemProgress"
    )
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = overallTitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f)
                )
                if (onCancel != null) {
                    TextButton(onClick = onCancel) {
                        Text("Cancel", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            LinearProgressIndicator(
                progress = { animatedOverall },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(4.dp))
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = itemTitle,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = itemSubtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (itemProgress != null) {
                    LinearProgressIndicator(
                        progress = { animatedItem },
                        color = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(4.dp))
                    )
                } else {
                    LinearProgressIndicator(
                        color = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(4.dp))
                    )
                }
            }
        }
    }
}
