package com.neuron.ai.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.BrightnessAuto
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.neuron.ai.core.settings.ThemeMode
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.components.BrandMark
import com.neuron.ai.ui.components.rememberHapticFeedback
import com.neuron.ai.ui.components.screenContentEntrance

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onOpenPersonalIntelligence: () -> Unit = {},
    onOpenProviders: () -> Unit = {},
    onOpenLocalAi: () -> Unit = {},
    onOpenDebugConsole: () -> Unit = {},
    onOpenConnectedApps: () -> Unit = {},
    onOpenAppUpdate: () -> Unit = {},
    onOpenVoiceSettings: () -> Unit = {},
    onOpenNotifications: () -> Unit = {},
    onOpenSchedules: () -> Unit = {},
    onOpenOnboarding: () -> Unit = {},
    onOpenTerminal: () -> Unit = {}
) {
    val viewModel: SettingsViewModel =
        viewModel(factory = SettingsViewModelFactory(container))
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val isConnectorsConnected by viewModel.isConnectorsConnected.collectAsStateWithLifecycle()
    val isUpdateAvailable by viewModel.isUpdateAvailable.collectAsStateWithLifecycle()
    val haptic = rememberHapticFeedback()
    val scope = rememberCoroutineScope()

    var showAppearanceSheet by remember { mutableStateOf(false) }

    val isDark = com.neuron.ai.ui.theme.LocalAppDarkMode.current
    val screenBg = if (isDark) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surfaceContainer
    val cardBg = MaterialTheme.colorScheme.surface
    val cardBorderColor = MaterialTheme.colorScheme.outline

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(screenBg)
            .statusBarsPadding()
    ) {
        TopAppBar(
            title = {
                Text(
                    text = "Settings",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 20.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurface
                )
            },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = "Back",
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = screenBg,
                scrolledContainerColor = screenBg
            ),
            scrollBehavior = scrollBehavior
        )

        if (scrollBehavior.state.contentOffset < -5f) {
            HorizontalDivider(
                color = cardBorderColor.copy(alpha = 0.6f),
                thickness = 0.8.dp
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .screenContentEntrance()
        ) {
            // =================================================================
            // Group 1: Intelligence & AI
            // =================================================================
            SectionLabel(text = "Intelligence & Models")

            SettingsGroupCard(
                backgroundColor = cardBg,
                borderColor = cardBorderColor
            ) {
                SettingsItemRow(
                    icon = Icons.Outlined.Psychology,
                    iconTint = Color(0xFF8B5CF6),
                    title = "Personal Intelligence",
                    onClick = onOpenPersonalIntelligence
                )

                RowDivider(borderColor = cardBorderColor)

                SettingsItemRow(
                    icon = Icons.Outlined.Hub,
                    iconTint = MaterialTheme.colorScheme.primary,
                    title = "AI Providers",
                    onClick = onOpenProviders
                )

                RowDivider(borderColor = cardBorderColor)

                SettingsItemRow(
                    icon = Icons.Outlined.Memory,
                    iconTint = Color(0xFF10B981),
                    title = "Local AI",
                    onClick = onOpenLocalAi
                )

                RowDivider(borderColor = cardBorderColor)

                SettingsItemRow(
                    icon = Icons.Outlined.Extension,
                    iconTint = Color(0xFF3B82F6),
                    title = "Connectors",
                    trailing = {
                        if (isConnectorsConnected) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                            ) {
                                Text(
                                    text = "Connected",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 11.sp
                                    ),
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                            Spacer(Modifier.width(4.dp))
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                            modifier = Modifier.size(20.dp)
                        )
                    },
                    onClick = onOpenConnectedApps
                )
            }

            Spacer(Modifier.height(12.dp))

            // =================================================================
            // Group 2: Environment & System
            // =================================================================
            SectionLabel(text = "Preferences & Runtime")

            SettingsGroupCard(
                backgroundColor = cardBg,
                borderColor = cardBorderColor
            ) {
                SettingsItemRow(
                    icon = Icons.Outlined.Palette,
                    iconTint = Color(0xFF8B5CF6),
                    title = "Appearance",
                    trailing = {
                        Text(
                            text = themeMode.label,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.Normal,
                                fontSize = 14.sp
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                            modifier = Modifier.size(20.dp)
                        )
                    },
                    onClick = {
                        haptic.click()
                        showAppearanceSheet = true
                    }
                )

                RowDivider(borderColor = cardBorderColor)

                SettingsItemRow(
                    icon = Icons.Outlined.Mic,
                    iconTint = Color(0xFF06B6D4),
                    title = "Voice & Speech",
                    onClick = onOpenVoiceSettings
                )

                RowDivider(borderColor = cardBorderColor)

                SettingsItemRow(
                    icon = Icons.Outlined.NotificationsNone,
                    iconTint = Color(0xFFEC4899),
                    title = "Notifications",
                    onClick = onOpenNotifications
                )

                RowDivider(borderColor = cardBorderColor)

                SettingsItemRow(
                    icon = Icons.Outlined.Schedule,
                    iconTint = Color(0xFFF59E0B),
                    title = "Scheduled Tasks",
                    onClick = onOpenSchedules
                )

                RowDivider(borderColor = cardBorderColor)

                SettingsItemRow(
                    icon = Icons.Outlined.Terminal,
                    iconTint = Color(0xFF10B981),
                    title = "Linux & Termux Shell",
                    onClick = onOpenTerminal
                )

                RowDivider(borderColor = cardBorderColor)

                SettingsItemRow(
                    icon = Icons.Outlined.Tune,
                    iconTint = Color(0xFF0EA5E9),
                    title = "Environment Setup",
                    onClick = onOpenOnboarding
                )

                RowDivider(borderColor = cardBorderColor)

                SettingsItemRow(
                    icon = Icons.Outlined.Terminal,
                    iconTint = Color(0xFFF59E0B),
                    title = "Debug Console",
                    onClick = onOpenDebugConsole
                )

                RowDivider(borderColor = cardBorderColor)

                SettingsItemRow(
                    icon = Icons.Outlined.SystemUpdate,
                    iconTint = Color(0xFF6366F1),
                    title = "Check for Updates",
                    trailing = {
                        if (isUpdateAvailable) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = Color(0xFF6366F1).copy(alpha = 0.12f)
                            ) {
                                Text(
                                    text = "Update",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 11.sp
                                    ),
                                    color = Color(0xFF6366F1),
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        } else {
                            Text(
                                text = "v${com.neuron.ai.BuildConfig.VERSION_NAME}",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.Normal,
                                    fontSize = 13.sp
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                            modifier = Modifier.size(20.dp)
                        )
                    },
                    onClick = onOpenAppUpdate
                )

                RowDivider(borderColor = cardBorderColor)

                var showVaultDialog by remember { mutableStateOf(false) }
                var vaultPassphrase by remember { mutableStateOf("") }
                var vaultStatus by remember { mutableStateOf<String?>(null) }
                var vaultBusy by remember { mutableStateOf(false) }
                val androidContext = androidx.compose.ui.platform.LocalContext.current

                val exportVaultLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.CreateDocument("application/octet-stream")
                ) { uri ->
                    if (uri == null) return@rememberLauncherForActivityResult
                    val pass = vaultPassphrase
                    vaultBusy = true
                    vaultStatus = null
                    scope.launch {
                        runCatching {
                            val (bytes, summary) = container.vaultBackupManager.exportEncryptedVault(pass)
                            androidContext.contentResolver.openOutputStream(uri)?.use { out ->
                                out.write(bytes)
                            } ?: error("Cannot open destination URI")
                            summary
                        }.onSuccess { s ->
                            vaultStatus = "Exported ${s.conversationCount} chats, ${s.memoryCount} memories, ${s.skillCount} skills (${s.byteSize / 1024} KB)"
                        }.onFailure { err ->
                            vaultStatus = "Export failed: ${err.message}"
                        }
                        vaultBusy = false
                    }
                }

                val importVaultLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri ->
                    if (uri == null) return@rememberLauncherForActivityResult
                    val pass = vaultPassphrase
                    vaultBusy = true
                    vaultStatus = null
                    scope.launch {
                        runCatching {
                            val bytes = androidContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                                ?: error("Cannot read selected .neuron file")
                            container.vaultBackupManager.importEncryptedVault(bytes, pass)
                        }.onSuccess { s ->
                            vaultStatus = "Restored ${s.conversationCount} chats, ${s.messageCount} msgs, ${s.memoryCount} memories, ${s.skillCount} skills"
                        }.onFailure { err ->
                            vaultStatus = "Restore failed: ${err.message}"
                        }
                        vaultBusy = false
                    }
                }

                SettingsItemRow(
                    icon = Icons.Outlined.Lock,
                    iconTint = Color(0xFF10B981),
                    title = "Encrypted Vault Backup (.neuron)",
                    onClick = { showVaultDialog = true }
                )

                if (showVaultDialog) {
                    AlertDialog(
                        onDismissRequest = { if (!vaultBusy) showVaultDialog = false },
                        title = { Text("Encrypted .neuron Vault") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    "AES-256-GCM + PBKDF2 encrypted backup of chats, memories, flashcards, quizzes, schedules & skills.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                OutlinedTextField(
                                    value = vaultPassphrase,
                                    onValueChange = { vaultPassphrase = it },
                                    label = { Text("Vault passphrase (min 4 chars)") },
                                    singleLine = true,
                                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                if (!vaultStatus.isNullOrBlank()) {
                                    Text(
                                        text = vaultStatus.orEmpty(),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (vaultStatus!!.startsWith("Export failed") || vaultStatus!!.startsWith("Restore failed"))
                                            MaterialTheme.colorScheme.error
                                        else Color(0xFF10B981)
                                    )
                                }
                            }
                        },
                        confirmButton = {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    enabled = !vaultBusy && vaultPassphrase.length >= 4,
                                    onClick = { importVaultLauncher.launch(arrayOf("*/*")) }
                                ) {
                                    Text("Restore")
                                }
                                Button(
                                    enabled = !vaultBusy && vaultPassphrase.length >= 4,
                                    onClick = {
                                        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US)
                                            .format(java.util.Date())
                                        exportVaultLauncher.launch("neuron-vault-$stamp.neuron")
                                    }
                                ) {
                                    Text("Export .neuron")
                                }
                            }
                        },
                        dismissButton = {
                            TextButton(
                                enabled = !vaultBusy,
                                onClick = { showVaultDialog = false }
                            ) {
                                Text("Close")
                            }
                        }
                    )
                }
            }

            // =================================================================
            // Footer
            // =================================================================
            Spacer(Modifier.height(40.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenAppUpdate)
                    .padding(bottom = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                BrandMark(modifier = Modifier.size(34.dp))
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "Neuron-AI",
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.3.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "Version ${com.neuron.ai.BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                )
            }
        }
    }

    if (showAppearanceSheet) {
        AppearanceBottomSheet(
            currentTheme = themeMode,
            onSelectTheme = { selectedMode ->
                viewModel.setThemeMode(selectedMode)
                showAppearanceSheet = false
            },
            onDismiss = { showAppearanceSheet = false },
            isDark = isDark,
            cardBorderColor = cardBorderColor
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium.copy(
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.5.sp
        ),
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
        modifier = Modifier.padding(start = 4.dp, bottom = 8.dp, top = 16.dp)
    )
}

@Composable
private fun SettingsGroupCard(
    backgroundColor: Color,
    borderColor: Color,
    content: @Composable () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = backgroundColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
        ) {
            content()
        }
    }
}

@Composable
private fun SettingsItemRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    trailing: @Composable () -> Unit = {
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
            modifier = Modifier.size(20.dp)
        )
    },
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .background(iconTint.copy(alpha = 0.12f), RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(20.dp)
            )
        }

        Spacer(Modifier.width(14.dp))

        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontWeight = FontWeight.Medium,
                fontSize = 15.sp
            ),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )

        Row(verticalAlignment = Alignment.CenterVertically) {
            trailing()
        }
    }
}

@Composable
private fun RowDivider(borderColor: Color) {
    HorizontalDivider(
        modifier = Modifier.padding(start = 66.dp, end = 16.dp),
        thickness = 0.6.dp,
        color = borderColor.copy(alpha = 0.5f)
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppearanceBottomSheet(
    currentTheme: ThemeMode,
    onSelectTheme: (ThemeMode) -> Unit,
    onDismiss: () -> Unit,
    isDark: Boolean,
    cardBorderColor: Color
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = if (isDark) MaterialTheme.colorScheme.surface else Color.White,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(vertical = 12.dp)
                    .size(width = 36.dp, height = 4.dp)
                    .background(
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f),
                        CircleShape
                    )
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 24.dp)
        ) {
            Text(
                text = "Appearance",
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 18.sp
                ),
                color = MaterialTheme.colorScheme.onSurface
            )

            Spacer(Modifier.height(16.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ThemeCard(
                    title = "Light",
                    icon = Icons.Outlined.LightMode,
                    selected = currentTheme == ThemeMode.LIGHT,
                    onClick = { onSelectTheme(ThemeMode.LIGHT) },
                    cardBorderColor = cardBorderColor,
                    modifier = Modifier.weight(1f)
                )

                ThemeCard(
                    title = "Dark",
                    icon = Icons.Outlined.DarkMode,
                    selected = currentTheme == ThemeMode.DARK,
                    onClick = { onSelectTheme(ThemeMode.DARK) },
                    cardBorderColor = cardBorderColor,
                    modifier = Modifier.weight(1f)
                )

                ThemeCard(
                    title = "System",
                    icon = Icons.Outlined.BrightnessAuto,
                    selected = currentTheme == ThemeMode.SYSTEM,
                    onClick = { onSelectTheme(ThemeMode.SYSTEM) },
                    cardBorderColor = cardBorderColor,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun ThemeCard(
    title: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    cardBorderColor: Color,
    modifier: Modifier = Modifier
) {
    val brandPurple = MaterialTheme.colorScheme.primary
    val borderColor = if (selected) brandPurple else cardBorderColor
    val borderWidth = if (selected) 2.dp else 1.dp
    val cardBackground = if (selected) {
        brandPurple.copy(alpha = 0.08f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
    }

    Surface(
        modifier = modifier
            .height(96.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = cardBackground,
        border = BorderStroke(borderWidth, borderColor)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(vertical = 12.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) brandPurple else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp)
            )
            Spacer(Modifier.height(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        fontSize = 13.sp
                    ),
                    color = if (selected) brandPurple else MaterialTheme.colorScheme.onSurface
                )
                if (selected) {
                    Icon(
                        imageVector = Icons.Outlined.Check,
                        contentDescription = "Selected",
                        tint = brandPurple,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
        }
    }
}
