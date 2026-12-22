package com.neuron.ai.ui.providers

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.neuron.ai.core.provider.ProviderConfig
import com.neuron.ai.data.provider.OmniRouteManager
import com.neuron.ai.data.provider.ProviderPreset
import com.neuron.ai.data.provider.ProviderPresets
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.components.NeuronAnimatedSwitch
import com.neuron.ai.ui.components.pressScale
import com.neuron.ai.ui.components.screenContentEntrance
import com.neuron.ai.ui.components.staggeredEntrance
import com.neuron.ai.ui.theme.Spacing
import kotlinx.coroutines.delay

private val ProviderCardShape = RoundedCornerShape(18.dp)
private val ProviderBadgeIconShape = RoundedCornerShape(12.dp)
private val PresetCardShape = RoundedCornerShape(16.dp)
private val PresetBadgeIconShape = RoundedCornerShape(11.dp)
private val SearchFieldShape = RoundedCornerShape(14.dp)
private val FabShape = RoundedCornerShape(16.dp)
private val AntigravityAccent = Color(0xFF3B82F6)

/**
 * Redesigned AI Providers hub: unified list of active/configured endpoints alongside
 * the full searchable catalog of prebuilt providers (including Google Antigravity OAuth).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProvidersScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onEditProvider: (String) -> Unit,
    onAddProvider: () -> Unit,
    onSelectPreset: (String) -> Unit = { onAddProvider() },
    onOpenOmniRoute: () -> Unit = {}
) {
    val viewModel: ProvidersViewModel =
        viewModel(factory = ProvidersViewModelFactory(container))
    val configs by viewModel.configs.collectAsStateWithLifecycle()

    var deleting by remember { mutableStateOf<ProviderConfig?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf<ProviderPreset.Category?>(null) }

    // Gate list item entrance stagger strictly to the initial screen mount so fast scrolling
    // or searching never delays/pops newly visible cards at 240ms.
    var initialEntranceDone by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(340L)
        initialEntranceDone = true
    }

    val activeCount = remember(configs) { configs.count { it.enabled } }
    val filteredPresets = remember(searchQuery, selectedCategory) {
        ProviderPresets.search(searchQuery, selectedCategory)
    }

    val navBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val listContentPadding = remember(navBottomPadding) {
        PaddingValues(
            start = Spacing.lg,
            end = Spacing.lg,
            top = Spacing.xs,
            bottom = 96.dp + navBottomPadding
        )
    }

    Scaffold(
        modifier = Modifier.statusBarsPadding(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        floatingActionButton = {
            FloatingActionButton(
                onClick = onAddProvider,
                shape = FabShape,
                modifier = Modifier.navigationBarsPadding()
            ) {
                Icon(Icons.Outlined.Add, contentDescription = "Add custom provider")
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .screenContentEntrance()
        ) {
            TopAppBar(
                title = {
                    Column {
                        Text("AI Providers", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
                        Text(
                            text = "$activeCount active · ${ProviderPresets.ALL.size} built-in presets",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )

            LazyColumn(
                contentPadding = listContentPadding,
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                if (configs.isNotEmpty()) {
                    item(key = "hdr-configured", contentType = "header") {
                        Text(
                            text = "YOUR PROVIDERS",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold
                            ),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .padding(top = 4.dp, bottom = 2.dp)
                                .staggeredEntrance(0, enabled = !initialEntranceDone)
                        )
                    }

                    itemsIndexed(
                        items = configs,
                        key = { _, c -> "cfg-${c.id}" },
                        contentType = { _, _ -> "configured" }
                    ) { idx, config ->
                        ConfiguredProviderCard(
                            config = config,
                            index = idx + 1,
                            animateEntrance = !initialEntranceDone,
                            onEdit = {
                                if (config.id == OmniRouteManager.OMNIROUTE_PROVIDER_ID) {
                                    onOpenOmniRoute()
                                } else {
                                    onEditProvider(config.id)
                                }
                            },
                            onDelete = { deleting = config },
                            onToggleEnabled = { viewModel.setEnabled(config.id, it) }
                        )
                    }
                }

                item(key = "hdr-catalog", contentType = "catalogHeader") {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .padding(top = if (configs.isNotEmpty()) Spacing.md else 4.dp)
                            .staggeredEntrance(configs.size + 1, enabled = !initialEntranceDone)
                    ) {
                        Text(
                            text = "ADD A PREBUILT PROVIDER",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold
                            ),
                            color = MaterialTheme.colorScheme.primary
                        )

                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text("Search providers (Antigravity, OpenAI, Claude, Groq…)") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.Search,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            trailingIcon = {
                                AnimatedVisibility(visible = searchQuery.isNotEmpty(), enter = fadeIn(), exit = fadeOut()) {
                                    IconButton(onClick = { searchQuery = "" }) {
                                        Icon(Icons.Outlined.Close, contentDescription = "Clear", modifier = Modifier.size(16.dp))
                                    }
                                }
                            },
                            singleLine = true,
                            shape = SearchFieldShape,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                        ) {
                            FilterChip(
                                selected = selectedCategory == null,
                                onClick = { selectedCategory = null },
                                label = { Text("All (${ProviderPresets.ALL.size})") }
                            )
                            ProviderPreset.Category.entries.forEach { category ->
                                FilterChip(
                                    selected = selectedCategory == category,
                                    onClick = {
                                        selectedCategory = if (selectedCategory == category) null else category
                                    },
                                    label = { Text(category.label) }
                                )
                            }
                        }
                    }
                }

                items(
                    items = filteredPresets,
                    key = { "preset-${it.id}" },
                    contentType = { "preset" }
                ) { preset ->
                    PresetCatalogCard(
                        preset = preset,
                        animateEntrance = !initialEntranceDone,
                        onClick = {
                            if (preset.id == OmniRouteManager.OMNIROUTE_PROVIDER_ID) {
                                onOpenOmniRoute()
                            } else {
                                onSelectPreset(preset.id)
                            }
                        }
                    )
                }
            }
        }
    }

    deleting?.let { config ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete provider?") },
            text = {
                Text(
                    "“${config.displayName}” will be removed and its stored credentials " +
                        "erased from secure storage.",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.delete(config.id)
                    deleting = null
                }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun ConfiguredProviderCard(
    config: ProviderConfig,
    index: Int,
    animateEntrance: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val isAntigravity = config.kind == ProviderConfig.Kind.ANTIGRAVITY
    val primaryColor = MaterialTheme.colorScheme.primary
    val accent = if (isAntigravity) AntigravityAccent else primaryColor
    val badgeBrush = remember(accent) {
        Brush.linearGradient(listOf(accent.copy(alpha = 0.22f), accent.copy(alpha = 0.08f)))
    }

    Surface(
        onClick = onEdit,
        interactionSource = interaction,
        shape = ProviderCardShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            width = if (config.enabled) 1.dp else 0.7.dp,
            color = if (config.enabled) accent.copy(alpha = 0.38f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .staggeredEntrance(index, enabled = animateEntrance)
            .pressScale(interaction, pressedScale = 0.985f)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(42.dp)
                    .clip(ProviderBadgeIconShape)
                    .background(badgeBrush)
            ) {
                if (isAntigravity) {
                    Icon(
                        imageVector = Icons.Outlined.AutoAwesome,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(20.dp)
                    )
                } else {
                    Text(
                        text = config.displayName.take(1).uppercase(),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = accent
                    )
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = config.displayName,
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (isAntigravity) {
                        Surface(
                            shape = CircleShape,
                            color = accent.copy(alpha = 0.14f)
                        ) {
                            Text(
                                text = "OAuth",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = accent,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                val models = config.modelIds.size
                Text(
                    text = if (models == 0) "Not loaded" else "$models model${if (models == 1) "" else "s"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (config.enabled) accent else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            IconButton(onClick = onEdit, modifier = Modifier.size(36.dp)) {
                Icon(
                    imageVector = Icons.Outlined.Edit,
                    contentDescription = "Edit",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                Icon(
                    imageVector = Icons.Outlined.Delete,
                    contentDescription = "Delete",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(Modifier.width(4.dp))
            NeuronAnimatedSwitch(
                checked = config.enabled,
                onCheckedChange = onToggleEnabled,
                accentColor = accent
            )
        }
    }
}

@Composable
private fun PresetCatalogCard(
    preset: ProviderPreset,
    animateEntrance: Boolean,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val accent = Color(preset.accentHex)

    Surface(
        onClick = onClick,
        interactionSource = interaction,
        shape = PresetCardShape,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f),
        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .staggeredEntrance(index = 0, stepDelayMs = 0, enabled = animateEntrance)
            .pressScale(interaction, pressedScale = 0.98f)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(40.dp)
                    .clip(PresetBadgeIconShape)
                    .background(accent.copy(alpha = 0.16f))
            ) {
                Text(
                    text = preset.displayName.take(1).uppercase(),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = accent
                )
            }

            Spacer(Modifier.width(12.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = preset.displayName,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                preset.badge?.let { badge ->
                    Surface(
                        shape = CircleShape,
                        color = accent.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = badge,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = accent,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.width(8.dp))

            Icon(
                imageVector = if (preset.id == "antigravity") Icons.Outlined.AutoAwesome else Icons.Outlined.Key,
                contentDescription = "Configure",
                tint = accent.copy(alpha = 0.8f),
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
