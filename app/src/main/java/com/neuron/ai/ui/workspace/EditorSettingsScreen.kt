package com.neuron.ai.ui.workspace

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neuron.ai.core.editor.EditorFontFamilyOption
import com.neuron.ai.core.editor.EditorSettings
import com.neuron.ai.core.editor.EditorThemePreset
import com.neuron.ai.core.workspace.Workspace
import com.neuron.ai.ui.components.screenContentEntrance

@Composable
fun EditorSettingsScreen(
    settings: EditorSettings,
    palette: EditorColorScheme,
    activeWorkspace: Workspace?,
    allowOutsideWorkspace: Boolean,
    askPermissionOutsideWorkspace: Boolean,
    onUpdateSettings: (EditorSettings) -> Unit,
    onUpdateWorkspacePolicy: (allowOutside: Boolean, askPermOutside: Boolean) -> Unit,
    onChangeWorkspace: () -> Unit,
    onClose: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.outerBg)
            .systemBarsPadding()
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(palette.surfaceBg)
                    .border(1.dp, palette.border, RoundedCornerShape(11.dp))
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back to Editor",
                    tint = Color(0xFF1D4ED8),
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = "Editor Settings",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = palette.text
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 6.dp)
                .screenContentEntrance(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Typography & Appearance
            SettingsGroupCard(title = "Appearance & Font", palette = palette) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text("Font Size", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = palette.text)
                        Text("${settings.fontSizeSp} sp", fontSize = 12.sp, color = palette.gutterText)
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StepperButton(
                            icon = Icons.Rounded.Remove,
                            contentDescription = "Decrease font size",
                            enabled = settings.fontSizeSp > 10,
                            palette = palette,
                            onClick = { onUpdateSettings(settings.copy(fontSizeSp = (settings.fontSizeSp - 1).coerceAtLeast(10))) }
                        )
                        Text(
                            text = "${settings.fontSizeSp}",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.text,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                        StepperButton(
                            icon = Icons.Rounded.Add,
                            contentDescription = "Increase font size",
                            enabled = settings.fontSizeSp < 22,
                            palette = palette,
                            onClick = { onUpdateSettings(settings.copy(fontSizeSp = (settings.fontSizeSp + 1).coerceAtMost(22))) }
                        )
                    }
                }

                HorizontalDivider(color = palette.border)

                Column(modifier = Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Font Family", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = palette.text)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        EditorFontFamilyOption.entries.forEach { option ->
                            ChoiceChipPill(
                                label = option.label,
                                selected = settings.fontFamily == option,
                                palette = palette,
                                onClick = { onUpdateSettings(settings.copy(fontFamily = option)) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                HorizontalDivider(color = palette.border)

                Column(modifier = Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Editor Theme", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = palette.text)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        EditorThemePreset.entries.forEach { preset ->
                            ChoiceChipPill(
                                label = preset.label,
                                selected = settings.theme == preset,
                                palette = palette,
                                onClick = { onUpdateSettings(settings.copy(theme = preset)) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            // Code Behavior
            SettingsGroupCard(title = "Code & Saving", palette = palette) {
                Column(modifier = Modifier.padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Tab Size", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = palette.text)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        listOf(2, 4, 8).forEach { size ->
                            ChoiceChipPill(
                                label = "$size spaces",
                                selected = settings.tabSize == size,
                                palette = palette,
                                onClick = { onUpdateSettings(settings.copy(tabSize = size)) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                HorizontalDivider(color = palette.border)
                SettingsToggleRow(
                    title = "Word Wrap",
                    subtitle = "Wrap long lines within screen width",
                    checked = settings.wordWrap,
                    palette = palette,
                    onCheckedChange = { onUpdateSettings(settings.copy(wordWrap = it)) }
                )
                HorizontalDivider(color = palette.border)
                SettingsToggleRow(
                    title = "Line Numbers",
                    subtitle = "Show line numbers gutter",
                    checked = settings.showLineNumbers,
                    palette = palette,
                    onCheckedChange = { onUpdateSettings(settings.copy(showLineNumbers = it)) }
                )
                HorizontalDivider(color = palette.border)
                SettingsToggleRow(
                    title = "Syntax Highlighting",
                    subtitle = "Color keywords, strings, comments, tags",
                    checked = settings.syntaxHighlighting,
                    palette = palette,
                    onCheckedChange = { onUpdateSettings(settings.copy(syntaxHighlighting = it)) }
                )
                HorizontalDivider(color = palette.border)
                SettingsToggleRow(
                    title = "Auto-Indent",
                    subtitle = "Keep indentation on new lines",
                    checked = settings.autoIndent,
                    palette = palette,
                    onCheckedChange = { onUpdateSettings(settings.copy(autoIndent = it)) }
                )
                HorizontalDivider(color = palette.border)
                SettingsToggleRow(
                    title = "Auto-Save",
                    subtitle = "Automatically write edits to disk",
                    checked = settings.autoSave,
                    palette = palette,
                    onCheckedChange = { onUpdateSettings(settings.copy(autoSave = it)) }
                )
                HorizontalDivider(color = palette.border)
                SettingsToggleRow(
                    title = "Highlight Active Line",
                    subtitle = "Highlight the row containing the text cursor",
                    checked = settings.highlightCurrentLine,
                    palette = palette,
                    onCheckedChange = { onUpdateSettings(settings.copy(highlightCurrentLine = it)) }
                )
                HorizontalDivider(color = palette.border)
                SettingsToggleRow(
                    title = "Auto-Close Brackets & Quotes",
                    subtitle = "Automatically pair (), [], {}, \"\", '' while typing",
                    checked = settings.autoCloseBrackets,
                    palette = palette,
                    onCheckedChange = { onUpdateSettings(settings.copy(autoCloseBrackets = it)) }
                )
                HorizontalDivider(color = palette.border)
                SettingsToggleRow(
                    title = "Indentation Guides",
                    subtitle = "Render vertical alignment guides across indented blocks",
                    checked = settings.showIndentGuides,
                    palette = palette,
                    onCheckedChange = { onUpdateSettings(settings.copy(showIndentGuides = it)) }
                )
                HorizontalDivider(color = palette.border)
                SettingsToggleRow(
                    title = "Show Hidden Files (.*)",
                    subtitle = "Display dotfiles such as .env and .gitignore in Explorer",
                    checked = settings.showHiddenFiles,
                    palette = palette,
                    onCheckedChange = { onUpdateSettings(settings.copy(showHiddenFiles = it)) }
                )
            }

            // Workspace Switch & AI File Access Policy
            SettingsGroupCard(title = "Workspace & AI Access", palette = palette) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FolderOpen,
                        contentDescription = null,
                        tint = Color(0xFF1D72E8),
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = activeWorkspace?.name ?: "No Workspace",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = activeWorkspace?.rootPath ?: "Free access across allowed storage",
                            fontSize = 11.5.sp,
                            color = palette.gutterText,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = onChangeWorkspace,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1D72E8)),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("Switch", fontSize = 12.sp, color = Color.White)
                    }
                }

                HorizontalDivider(color = palette.border)
                SettingsToggleRow(
                    title = "Allow Outside Workspace",
                    subtitle = "Let AI read & edit files outside workspace folder",
                    checked = allowOutsideWorkspace,
                    palette = palette,
                    onCheckedChange = { allow ->
                        onUpdateWorkspacePolicy(allow, askPermissionOutsideWorkspace)
                    }
                )
                HorizontalDivider(color = palette.border)
                SettingsToggleRow(
                    title = "Require Approval Outside",
                    subtitle = "Ask permission before editing external files",
                    checked = askPermissionOutsideWorkspace,
                    enabled = allowOutsideWorkspace,
                    palette = palette,
                    onCheckedChange = { ask ->
                        onUpdateWorkspacePolicy(allowOutsideWorkspace, ask)
                    }
                )
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun SettingsGroupCard(
    title: String,
    palette: EditorColorScheme,
    content: @Composable () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(palette.surfaceBg)
            .border(1.dp, palette.border, RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Text(
            text = title,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Bold,
            color = Color(0xFF1D72E8),
            modifier = Modifier.padding(bottom = 6.dp)
        )
        content()
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    palette: EditorColorScheme,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = if (enabled) palette.text else palette.gutterText
            )
            Text(
                text = subtitle,
                fontSize = 11.5.sp,
                color = palette.gutterText
            )
        }
        Spacer(Modifier.width(10.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = Color(0xFF1D72E8)
            )
        )
    }
}

@Composable
private fun ChoiceChipPill(
    label: String,
    selected: Boolean,
    palette: EditorColorScheme,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Color(0xFF1D72E8) else palette.outerBg)
            .border(
                1.dp,
                if (selected) Color(0xFF1D72E8) else palette.border,
                RoundedCornerShape(10.dp)
            )
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (selected) Color.White else palette.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun StepperButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    enabled: Boolean,
    palette: EditorColorScheme,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(palette.outerBg)
            .border(1.dp, palette.border, RoundedCornerShape(9.dp))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (enabled) Color(0xFF1D4ED8) else palette.gutterText.copy(alpha = 0.4f),
            modifier = Modifier.size(16.dp)
        )
    }
}
