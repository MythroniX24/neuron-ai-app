package com.neuron.ai.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.components.NeuronAnimatedSwitch
import com.neuron.ai.ui.components.screenContentEntrance
import com.neuron.ai.ui.components.staggeredEntrance
import com.neuron.ai.ui.theme.LocalAppDarkMode
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CustomInstructionsScreen(
    container: AppContainer,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val savedInstructions by container.settingsRepository.customInstructions
        .collectAsStateWithLifecycle(initialValue = "")
    val enabled by container.settingsRepository.customInstructionsEnabled
        .collectAsStateWithLifecycle(initialValue = true)

    var draftText by remember(savedInstructions) { mutableStateOf(savedInstructions) }
    var showSavedBanner by remember { mutableStateOf(false) }

    LaunchedEffect(showSavedBanner) {
        if (showSavedBanner) {
            delay(2_000)
            showSavedBanner = false
        }
    }

    val presets = remember {
        listOf(
            "Hindi" to "Always reply clearly in natural Hindi.",
            "Concise" to "Keep responses concise, direct, and free of filler.",
            "Architect" to "Think like a Principal Engineer focused on security, clean modular code, and real verification.",
            "Step-by-Step" to "Break answers into crisp numbered steps with examples."
        )
    }

    val isDark = LocalAppDarkMode.current
    val screenBg = if (isDark) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surfaceContainer
    val cardBg = MaterialTheme.colorScheme.surface
    val cardBorderColor = MaterialTheme.colorScheme.outline

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(screenBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        TopAppBar(
            title = {
                Text(
                    text = "Custom Instructions",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 20.sp
                    )
                )
            },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = screenBg)
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.lg, vertical = Spacing.sm)
                .screenContentEntrance(),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            AnimatedVisibility(visible = showSavedBanner) {
                Surface(
                    shape = RoundedCornerShape(Radius.md),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = Spacing.md, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("Custom instructions saved", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(Radius.lg),
                color = cardBg,
                border = BorderStroke(1.dp, cardBorderColor),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            scope.launch {
                                container.settingsRepository.setCustomInstructionsEnabled(!enabled)
                            }
                        }
                        .padding(horizontal = Spacing.lg, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Enable Custom Instructions",
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                        modifier = Modifier.weight(1f)
                    )
                    NeuronAnimatedSwitch(
                        checked = enabled,
                        onCheckedChange = { checked ->
                            scope.launch {
                                container.settingsRepository.setCustomInstructionsEnabled(checked)
                            }
                        }
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                presets.forEach { (label, text) ->
                    FilterChip(
                        selected = draftText.contains(text),
                        onClick = {
                            draftText = if (draftText.isBlank()) text else "${draftText.trim()}\n$text"
                        },
                        label = { Text("+ $label") }
                    )
                }
            }

            OutlinedTextField(
                value = draftText,
                onValueChange = { draftText = it },
                label = { Text("Instructions") },
                placeholder = { Text("Reply style, language, role, formatting rules…") },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 220.dp, max = 380.dp),
                shape = RoundedCornerShape(Radius.md)
            )
        }

        Surface(
            color = cardBg,
            border = BorderStroke(1.dp, cardBorderColor.copy(alpha = 0.5f))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg, vertical = Spacing.md),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                if (draftText.isNotBlank()) {
                    OutlinedButton(
                        onClick = {
                            draftText = ""
                            scope.launch {
                                container.settingsRepository.setCustomInstructions("")
                                showSavedBanner = true
                            }
                        },
                        shape = RoundedCornerShape(Radius.md),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Clear")
                    }
                }
                Button(
                    onClick = {
                        scope.launch {
                            container.settingsRepository.setCustomInstructions(draftText.trim())
                            container.settingsRepository.setCustomInstructionsEnabled(true)
                            showSavedBanner = true
                        }
                    },
                    shape = RoundedCornerShape(Radius.md),
                    modifier = Modifier.weight(1.4f)
                ) {
                    Text("Save")
                }
            }
        }
    }
}
