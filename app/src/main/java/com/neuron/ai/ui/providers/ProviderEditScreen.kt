package com.neuron.ai.ui.providers

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Login
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.neuron.ai.core.provider.ProviderConfig
import com.neuron.ai.data.provider.ProviderPreset
import com.neuron.ai.data.provider.ProviderPresets
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.components.NeuronAnimatedSwitch
import com.neuron.ai.ui.components.screenContentEntrance
import com.neuron.ai.ui.components.staggeredEntrance
import com.neuron.ai.ui.theme.Spacing

/**
 * Add/edit provider. New providers start from a preset (OpenAI, Gemini, Groq,
 * xAI…); models can be loaded straight from the endpoint and picked as chips.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ProviderEditScreen(
    container: AppContainer,
    providerId: String?,
    presetId: String? = null,
    onBack: () -> Unit
) {
    val viewModel: ProvidersViewModel =
        viewModel(factory = ProvidersViewModelFactory(container))
    val form by viewModel.form.collectAsStateWithLifecycle()
    val context = LocalContext.current

    fun openExternalUrl(url: String) {
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }
    }

    LaunchedEffect(providerId, presetId) {
        viewModel.loadForEdit(providerId, presetId)
    }
    LaunchedEffect(form.saved) { if (form.saved) onBack() }

    // Auto-expand saved models checklist when editing an existing provider or after Fetch Models.
    var modelsExpanded by remember { mutableStateOf(providerId != null) }
    var modelSearchQuery by remember { mutableStateOf("") }
    var showApiKey by remember { mutableStateOf(false) }
    var showPresetSheet by remember { mutableStateOf(false) }

    LaunchedEffect(form.discoveredModels.size) {
        if (form.discoveredModels.isNotEmpty()) {
            modelsExpanded = true
        }
    }

    if (showPresetSheet) {
        ProviderSwitcherBottomSheet(
            selectedPresetId = form.presetId,
            onSelectPreset = { id ->
                viewModel.applyPreset(id)
                showPresetSheet = false
            },
            onDismiss = { showPresetSheet = false }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .imePadding()
            .screenContentEntrance()
    ) {
        TopAppBar(
            title = {
                Text(
                    if (providerId == null) "Configure Provider" else "Edit Provider",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                )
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

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            // Compact Selected Provider header card (replaces the giant 30+ chip wall)
            if (providerId == null) {
                SelectedProviderHeaderCard(
                    preset = ProviderPresets.byId(form.presetId),
                    onSwitchClick = { showPresetSheet = true },
                    modifier = Modifier.staggeredEntrance(0)
                )
            }

            // Connection & Credentials card
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .staggeredEntrance(1)
            ) {
                Column(
                    modifier = Modifier.padding(Spacing.md),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    Text(
                        text = "CONNECTION",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary
                    )

                    OutlinedTextField(
                        value = form.name,
                        onValueChange = { value -> viewModel.updateForm { it.copy(name = value) } },
                        label = { Text("Provider name") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (form.kind == ProviderConfig.Kind.ANTIGRAVITY) {
                        AntigravitySignInCard(
                            form = form,
                            onSignIn = { viewModel.startAntigravitySignIn(asFallbackAccount = false, onLaunchBrowser = ::openExternalUrl) },
                            onAddFallbackAccount = { viewModel.startAntigravitySignIn(asFallbackAccount = true, onLaunchBrowser = ::openExternalUrl) },
                            onPromoteAccount = viewModel::promoteAntigravityAccount,
                            onRemoveAccount = viewModel::removeAntigravityAccount,
                            onOpenBrowserAgain = {
                                form.pendingAuthUrl?.let(::openExternalUrl)
                            },
                            onCancel = viewModel::cancelAntigravitySignIn,
                            onManualInputChanged = { text ->
                                viewModel.updateForm { it.copy(manualCallbackInput = text) }
                            },
                            onSubmitManualCallback = viewModel::submitManualAntigravityCallback
                        )
                    } else {
                        OutlinedTextField(
                            value = form.baseUrl,
                            onValueChange = { value -> viewModel.updateForm { it.copy(baseUrl = value) } },
                            label = { Text("Base URL") },
                            placeholder = { Text("https://api.openai.com/v1") },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        )

                        val currentPreset = ProviderPresets.byId(form.presetId)
                        val isKeyOptional = currentPreset?.requiresApiKey == false
                        OutlinedTextField(
                            value = form.apiKey,
                            onValueChange = { value -> viewModel.updateForm { it.copy(apiKey = value) } },
                            label = {
                                Text(
                                    when {
                                        isKeyOptional -> "API key (Optional)"
                                        providerId == null -> "API key"
                                        else -> "API key (unchanged if blank)"
                                    }
                                )
                            },
                            visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { showApiKey = !showApiKey }) {
                                    Icon(
                                        imageVector = if (showApiKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                        contentDescription = if (showApiKey) "Hide API key" else "Show API key"
                                    )
                                }
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        )

                        // Fallback API keys pool (auto-rotates when primary key hits quota/429/401)
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                            modifier = Modifier.padding(top = 4.dp)
                        )
                        Text(
                            text = "Backup / Fallback API Keys (${form.fallbackApiKeys.size})",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        form.fallbackApiKeys.forEachIndexed { idx, keyVal ->
                            val masked = if (keyVal.length > 8) "${keyVal.take(4)}••••${keyVal.takeLast(4)}" else "••••••••"
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = "Backup #${idx + 1}: $masked",
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    IconButton(
                                        onClick = { viewModel.removeFallbackApiKey(idx) },
                                        modifier = Modifier.size(30.dp)
                                    ) {
                                        Icon(
                                            Icons.Outlined.DeleteOutline,
                                            contentDescription = "Remove backup key",
                                            modifier = Modifier.size(16.dp),
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                            }
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            OutlinedTextField(
                                value = form.newFallbackKeyInput,
                                onValueChange = { v -> viewModel.updateForm { it.copy(newFallbackKeyInput = v) } },
                                label = { Text("Add backup API key") },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f)
                            )
                            FilledTonalButton(
                                onClick = viewModel::addFallbackApiKey,
                                enabled = form.newFallbackKeyInput.isNotBlank(),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Add")
                            }
                        }
                    }
                }
            }

            // ---- Discover & Select Models ----------------------------------------
            val chevronRotation by animateFloatAsState(
                targetValue = if (modelsExpanded) 180f else 0f,
                animationSpec = spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow),
                label = "modelsChevronRotation"
            )
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .staggeredEntrance(2)
                    .animateContentSize(
                        animationSpec = spring(dampingRatio = 0.86f, stiffness = 360f)
                    )
            ) {
                Column(Modifier.padding(Spacing.md)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Button(
                            onClick = viewModel::loadModels,
                            enabled = !form.isLoadingModels && (
                                form.kind == ProviderConfig.Kind.ANTIGRAVITY || form.baseUrl.isNotBlank()
                            ),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.CloudDownload,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(if (form.isLoadingModels) "Fetching Models…" else "Fetch Models")
                        }
                        if (form.isLoadingModels) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp).align(Alignment.CenterVertically),
                                strokeWidth = 2.dp
                            )
                        }
                        if (form.discoveredModels.isNotEmpty()) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                                modifier = Modifier
                                    .align(Alignment.CenterVertically)
                                    .clickable { modelsExpanded = !modelsExpanded }
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                ) {
                                    Text(
                                        text = "${form.discoveredModels.size} found" +
                                            if (form.selectedModels.isNotEmpty()) " • ${form.selectedModels.size} picked" else "",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Icon(
                                        imageVector = Icons.Outlined.KeyboardArrowDown,
                                        contentDescription = if (modelsExpanded) "Collapse models" else "Expand models",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .size(16.dp)
                                            .graphicsLayer { rotationZ = chevronRotation }
                                    )
                                }
                            }
                        }
                    }

                    form.modelsError?.let { message ->
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = Spacing.sm)
                        )
                    }

                    AnimatedVisibility(
                        visible = modelsExpanded && form.discoveredModels.isNotEmpty(),
                        enter = expandVertically(
                            animationSpec = spring(dampingRatio = 0.85f, stiffness = 360f),
                            expandFrom = Alignment.Top
                        ) + fadeIn(tween(240, easing = FastOutSlowInEasing)),
                        exit = shrinkVertically(
                            animationSpec = tween(240, easing = FastOutSlowInEasing),
                            shrinkTowards = Alignment.Top
                        ) + fadeOut(tween(180))
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                        Spacer(Modifier.height(Spacing.sm))
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                            thickness = 0.8.dp
                        )
                        Spacer(Modifier.height(Spacing.sm))

                        // Search Models Input
                        OutlinedTextField(
                            value = modelSearchQuery,
                            onValueChange = { modelSearchQuery = it },
                            placeholder = {
                                Text(
                                    "Search models (e.g. llama, gpt, deepseek)…",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.Search,
                                    contentDescription = "Search",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            trailingIcon = {
                                if (modelSearchQuery.isNotBlank()) {
                                    IconButton(
                                        onClick = { modelSearchQuery = "" },
                                        modifier = Modifier.size(44.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Close,
                                            contentDescription = "Clear search",
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        )

                        val filteredModels = remember(form.discoveredModels, modelSearchQuery) {
                            if (modelSearchQuery.isBlank()) form.discoveredModels
                            else form.discoveredModels.filter { it.contains(modelSearchQuery, ignoreCase = true) }
                        }

                        // Quick Selection Controls
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = Spacing.xs)
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                                TextButton(
                                    onClick = {
                                        viewModel.updateForm { it.copy(selectedModels = it.selectedModels + filteredModels) }
                                    },
                                    enabled = filteredModels.isNotEmpty()
                                ) {
                                    Text(
                                        text = if (modelSearchQuery.isBlank()) "Select All" else "Select Matches (${filteredModels.size})",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                                    )
                                }
                                if (form.selectedModels.isNotEmpty()) {
                                    TextButton(
                                        onClick = {
                                            viewModel.updateForm { it.copy(selectedModels = emptySet()) }
                                        }
                                    ) {
                                        Text(
                                            "Clear (${form.selectedModels.size})",
                                            style = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.error)
                                        )
                                    }
                                }
                            }
                            Text(
                                text = "${filteredModels.size} of ${form.discoveredModels.size}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        if (filteredModels.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = Spacing.md),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "No models match \"$modelSearchQuery\"",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 280.dp)
                                    .padding(top = Spacing.xs),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                items(filteredModels, key = { it }) { modelId ->
                                    val isSelected = modelId in form.selectedModels
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
                                                else MaterialTheme.colorScheme.surface.copy(alpha = 0.6f),
                                        border = BorderStroke(
                                            0.8.dp,
                                            if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                                            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { viewModel.toggleModel(modelId) }
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                        ) {
                                            Checkbox(
                                                checked = isSelected,
                                                onCheckedChange = { viewModel.toggleModel(modelId) },
                                                modifier = Modifier.size(22.dp)
                                            )
                                            Spacer(Modifier.width(10.dp))
                                            Text(
                                                text = modelId,
                                                style = MaterialTheme.typography.bodyMedium.copy(
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 13.sp,
                                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                                                ),
                                                color = if (isSelected) MaterialTheme.colorScheme.primary
                                                       else MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (form.selectedModels.isNotEmpty()) {
                            Spacer(Modifier.height(Spacing.xs))
                            Text(
                                text = "✓ ${form.selectedModels.size} models selected to be enabled for this provider",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = Spacing.xs)
                            )
                        }
                        }
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(Spacing.md),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    Text(
                        text = "ADVANCED & CAPABILITIES",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary
                    )

                    OutlinedTextField(
                        value = form.modelIdsText,
                        onValueChange = { value ->
                            viewModel.updateForm { it.copy(modelIdsText = value) }
                        },
                        label = { Text("Manual model IDs") },
                        placeholder = { Text("gpt-4o-mini, llama-3.1-70b (comma separated)") },
                        supportingText = {
                            Text("Optional if you selected discovered models above.")
                        },
                        minLines = 1,
                        maxLines = 3,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = form.headersText,
                        onValueChange = { value ->
                            viewModel.updateForm { it.copy(headersText = value) }
                        },
                        label = { Text("Custom headers") },
                        placeholder = { Text("X-Custom-Header: value (one per line)") },
                        minLines = 1,
                        maxLines = 3,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                        modifier = Modifier.padding(vertical = 2.dp)
                    )

                    ToggleRow(
                        title = "Vision",
                        subtitle = "Send image attachments to this provider",
                        checked = form.visionEnabled,
                        onChecked = { checked ->
                            viewModel.updateForm { it.copy(visionEnabled = checked) }
                        }
                    )

                    ToggleRow(
                        title = "Tool calling",
                        subtitle = "Let the agent use built-in tools",
                        checked = form.toolsEnabled,
                        onChecked = { checked ->
                            viewModel.updateForm { it.copy(toolsEnabled = checked) }
                        }
                    )
                }
            }

            form.testResult?.let { result ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (result == ProviderFormState.TestResult.SUCCESS) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                    } else {
                        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = when (result) {
                            ProviderFormState.TestResult.SUCCESS ->
                                "✓ Connection successful"
                            ProviderFormState.TestResult.FAILURE ->
                                "✕ " + (form.testMessage ?: "Connection failed")
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (result == ProviderFormState.TestResult.SUCCESS) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                        modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.sm)
                    )
                }
            }

            val antigravityReady = form.kind != ProviderConfig.Kind.ANTIGRAVITY ||
                form.antigravityBundleJson != null ||
                form.antigravityProjectId != null
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(top = Spacing.sm, bottom = Spacing.lg),
                horizontalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                OutlinedButton(
                    onClick = viewModel::testConnection,
                    enabled = !form.isTesting &&
                        antigravityReady &&
                        (form.kind == ProviderConfig.Kind.ANTIGRAVITY || form.baseUrl.isNotBlank()),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (form.isTesting) "Testing…" else "Test connection")
                }
                Button(
                    onClick = { viewModel.save(providerId) },
                    enabled = !form.isSaving &&
                        form.name.isNotBlank() &&
                        antigravityReady &&
                        (form.kind == ProviderConfig.Kind.ANTIGRAVITY || form.baseUrl.isNotBlank()),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (form.isSaving) "Saving…" else "Save")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AntigravitySignInCard(
    form: ProviderFormState,
    onSignIn: () -> Unit,
    onAddFallbackAccount: () -> Unit,
    onPromoteAccount: (Int) -> Unit,
    onRemoveAccount: (Int) -> Unit,
    onOpenBrowserAgain: () -> Unit,
    onCancel: () -> Unit,
    onManualInputChanged: (String) -> Unit,
    onSubmitManualCallback: () -> Unit
) {
    val isSignedIn = form.antigravityAccounts.isNotEmpty() ||
        form.antigravityBundleJson != null ||
        !form.antigravityEmail.isNullOrBlank() ||
        !form.antigravityProjectId.isNullOrBlank()

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Text(
                text = "Google Antigravity Accounts (${form.antigravityAccounts.size.coerceAtLeast(if (isSignedIn) 1 else 0)})",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )
            if (form.antigravityAccounts.isNotEmpty()) {
                form.antigravityAccounts.forEachIndexed { idx, acc ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = (acc.email?.takeIf { it.isNotBlank() } ?: "Google Account #${idx + 1}"),
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (idx == 0) "Primary · ${acc.projectId.ifBlank { "default" }}" else "Fallback #$idx · ${acc.projectId.ifBlank { "default" }}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (idx == 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (idx > 0) {
                                TextButton(onClick = { onPromoteAccount(idx) }) {
                                    Text("Primary", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            if (form.antigravityAccounts.size > 1) {
                                IconButton(
                                    onClick = { onRemoveAccount(idx) },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        Icons.Outlined.DeleteOutline,
                                        contentDescription = "Remove account",
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            } else if (isSignedIn) {
                Text(
                    text = buildString {
                        append("✓ Connected")
                        form.antigravityEmail?.let { append(" as $it") }
                        form.antigravityProjectId?.takeIf { it.isNotBlank() }?.let {
                            append(" · Project $it")
                        }
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            } else {
                Text(
                    text = "Sign in with one or more Google accounts. Backup accounts activate automatically on quota/429 limits.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                Button(
                    onClick = onSignIn,
                    enabled = !form.isAntigravitySigningIn,
                    shape = RoundedCornerShape(10.dp)
                ) {
                    if (form.isAntigravitySigningIn) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Waiting…")
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.Login,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (isSignedIn) "Refresh Primary" else "Sign in with Google")
                    }
                }
                if (isSignedIn && !form.isAntigravitySigningIn) {
                    OutlinedButton(
                        onClick = onAddFallbackAccount,
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Add Fallback Account")
                    }
                }
                if (form.isAntigravitySigningIn) {
                    TextButton(onClick = onCancel) { Text("Cancel") }
                }
            }

            form.antigravityStatus?.let { status ->
                Text(
                    text = status,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            form.antigravityError?.let { error ->
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            if (form.pendingVerifier != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                Text(
                    text = "If Google finishes in your browser on localhost without returning automatically, copy the address bar URL (or code) and paste it below:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = form.manualCallbackInput,
                    onValueChange = onManualInputChanged,
                    label = { Text("Callback URL or code") },
                    placeholder = { Text("http://localhost:51121/oauth-callback?code=...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    OutlinedButton(
                        onClick = onSubmitManualCallback,
                        enabled = form.manualCallbackInput.isNotBlank()
                    ) {
                        Text("Complete Sign-In")
                    }
                    TextButton(onClick = onOpenBrowserAgain) {
                        Text("Re-open Browser")
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectedProviderHeaderCard(
    preset: ProviderPreset?,
    onSwitchClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accentColor = preset?.let { Color(it.accentHex) } ?: MaterialTheme.colorScheme.primary
    val title = preset?.displayName ?: "Custom OpenAI-Compatible"
    val badgeText = preset?.badge ?: preset?.category?.label ?: "Custom"

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = accentColor.copy(alpha = 0.08f),
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.25f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md, vertical = Spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(accentColor.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                if (preset?.id == "antigravity") {
                    Icon(
                        imageVector = Icons.Outlined.AutoAwesome,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(20.dp)
                    )
                } else {
                    Text(
                        text = title.take(1).uppercase(),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = accentColor
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Surface(
                    shape = CircleShape,
                    color = accentColor.copy(alpha = 0.14f),
                    modifier = Modifier.padding(top = 3.dp)
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = accentColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }
            TextButton(onClick = onSwitchClick) {
                Icon(
                    imageVector = Icons.Outlined.SwapHoriz,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text("Switch")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProviderSwitcherBottomSheet(
    selectedPresetId: String?,
    onSelectPreset: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var search by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf<ProviderPreset.Category?>(null) }

    val filteredPresets = remember(search, selectedCategory) {
        val byCat = if (selectedCategory == null) {
            ProviderPresets.ALL
        } else {
            ProviderPresets.ALL.filter { it.category == selectedCategory }
        }
        val q = search.trim()
        if (q.isEmpty()) byCat
        else byCat.filter {
            it.displayName.contains(q, ignoreCase = true) ||
                it.id.contains(q, ignoreCase = true) ||
                (it.badge?.contains(q, ignoreCase = true) == true)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Text(
                text = "Switch Provider (${ProviderPresets.ALL.size})",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
            )
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text("Search providers…") },
                leadingIcon = {
                    Icon(Icons.Outlined.Search, contentDescription = null)
                },
                trailingIcon = if (search.isNotEmpty()) {
                    {
                        IconButton(onClick = { search = "" }) {
                            Icon(Icons.Outlined.Close, contentDescription = "Clear")
                        }
                    }
                } else null,
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = selectedCategory == null,
                    onClick = { selectedCategory = null },
                    label = { Text("All") }
                )
                ProviderPreset.Category.entries.forEach { cat ->
                    FilterChip(
                        selected = selectedCategory == cat,
                        onClick = { selectedCategory = cat },
                        label = { Text(cat.label) }
                    )
                }
            }
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp),
                contentPadding = PaddingValues(bottom = Spacing.lg),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(filteredPresets, key = { it.id }) { preset ->
                    val isSelected = preset.id == selectedPresetId
                    val accent = Color(preset.accentHex)
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (isSelected) accent.copy(alpha = 0.12f)
                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                        border = if (isSelected) BorderStroke(1.dp, accent.copy(alpha = 0.45f)) else null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelectPreset(preset.id) }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(accent.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = preset.displayName.take(1).uppercase(),
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = accent
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Text(
                                text = preset.displayName,
                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                                modifier = Modifier.weight(1f)
                            )
                            preset.badge?.let { badge ->
                                Surface(
                                    shape = CircleShape,
                                    color = accent.copy(alpha = 0.14f)
                                ) {
                                    Text(
                                        text = badge,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = accent,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            if (isSelected) {
                                Spacer(Modifier.width(6.dp))
                                Icon(
                                    imageVector = Icons.Outlined.Check,
                                    contentDescription = "Selected",
                                    tint = accent,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChecked: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onChecked(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(Spacing.sm))
        NeuronAnimatedSwitch(checked = checked, onCheckedChange = onChecked)
    }
}
