package com.neuron.ai.ui.workspace

import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardTab
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.FindReplace
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.neuron.ai.core.editor.CodeDiagnostic
import com.neuron.ai.core.editor.EditorFontFamilyOption
import com.neuron.ai.core.editor.EditorSettings
import com.neuron.ai.core.editor.EditorTabKind
import com.neuron.ai.core.editor.OpenEditorTab
import com.neuron.ai.ui.components.NeuronAsyncImage
import com.neuron.ai.ui.files.FileRef
import com.neuron.ai.ui.files.openExternally
import java.io.File
import kotlin.math.max

@Composable
fun CodeEditorArea(
    openTabs: List<OpenEditorTab>,
    activeTab: OpenEditorTab?,
    settings: EditorSettings,
    palette: EditorColorScheme,
    showFindReplace: Boolean,
    findCaseSensitive: Boolean,
    findQuery: String,
    replaceQuery: String,
    cursorLine: Int,
    cursorCol: Int,
    diagnostics: List<CodeDiagnostic>,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onCloseOtherTabs: (String) -> Unit,
    onCloseAllTabs: () -> Unit,
    onReloadActiveTab: () -> Unit,
    onSaveAllTabs: () -> Unit,
    onTextChange: (String, Int, Int) -> Unit,
    onSaveActive: () -> Unit,
    onUndoActive: () -> Unit,
    onRedoActive: () -> Unit,
    onInsertTab: () -> Unit,
    onInsertSnippet: (snippet: String, cursorOffsetFromEnd: Int) -> Unit,
    onFormatCode: () -> Unit,
    onToggleComment: () -> Unit,
    onDuplicateLine: () -> Unit,
    onMoveLine: (up: Boolean) -> Unit,
    onToggleOutline: () -> Unit,
    onToggleDiagnostics: () -> Unit,
    onGoToLineClick: () -> Unit,
    onToggleFindReplace: () -> Unit,
    onToggleFindCaseSensitive: () -> Unit,
    onFindQueryChange: (String) -> Unit,
    onReplaceQueryChange: (String) -> Unit,
    onReplaceNext: () -> Unit,
    onReplaceAll: () -> Unit,
    onOpenExplorer: () -> Unit,
    onQuickOpenFile: () -> Unit = {},
    onOpenSnippets: () -> Unit = {},
    onShowDocStats: () -> Unit = {},
    onToggleTerminal: () -> Unit = {},
    onCopyFilePath: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var showTabOverflow by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.surfaceBg)
    ) {
        // Multi-file Tab Strip + IDE Quick Tools
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(42.dp)
                .background(palette.surfaceBg),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically
            ) {
                openTabs.forEach { tab ->
                    val isActive = tab.filePath == activeTab?.filePath
                    EditorTabItem(
                        tab = tab,
                        isActive = isActive,
                        palette = palette,
                        onClick = { onSelectTab(tab.filePath) },
                        onClose = { onCloseTab(tab.filePath) }
                    )
                }
            }

            if (activeTab != null) {
                Row(
                    modifier = Modifier.padding(end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (!activeTab.isMediaTab) {
                        IconButton(
                            onClick = onUndoActive,
                            enabled = activeTab.undoStack.isNotEmpty(),
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Undo,
                                contentDescription = "Undo",
                                tint = if (activeTab.undoStack.isNotEmpty()) palette.text else palette.gutterText.copy(alpha = 0.35f),
                                modifier = Modifier.size(17.dp)
                            )
                        }
                        IconButton(
                            onClick = onSaveActive,
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Save,
                                contentDescription = "Save File",
                                tint = if (activeTab.isDirty) Color(0xFF1D72E8) else palette.gutterText,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                    Box {
                        IconButton(
                            onClick = { showTabOverflow = true },
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = "IDE Tools & Tab Menu",
                                tint = palette.text,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                        DropdownMenu(
                            expanded = showTabOverflow,
                            onDismissRequest = { showTabOverflow = false },
                            modifier = Modifier.background(palette.surfaceBg)
                        ) {
                            if (!activeTab.isMediaTab && activeTab.redoStack.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = { Text("Redo", fontSize = 13.sp, color = palette.text) },
                                    onClick = { showTabOverflow = false; onRedoActive() }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Quick Open File…", fontSize = 13.sp, color = Color(0xFF1D72E8), fontWeight = FontWeight.Medium) },
                                onClick = { showTabOverflow = false; onQuickOpenFile() }
                            )
                            if (!activeTab.isMediaTab) {
                                DropdownMenuItem(
                                    text = { Text("Find & Replace", fontSize = 13.sp, color = palette.text) },
                                    onClick = { showTabOverflow = false; onToggleFindReplace() }
                                )
                                DropdownMenuItem(
                                    text = { Text("Go to Line…", fontSize = 13.sp, color = palette.text) },
                                    onClick = { showTabOverflow = false; onGoToLineClick() }
                                )
                                HorizontalDivider(color = palette.border)
                                DropdownMenuItem(
                                    text = { Text("Format Document", fontSize = 13.sp, color = palette.text) },
                                    onClick = { showTabOverflow = false; onFormatCode() }
                                )
                                DropdownMenuItem(
                                    text = { Text("Toggle Comment", fontSize = 13.sp, color = palette.text) },
                                    onClick = { showTabOverflow = false; onToggleComment() }
                                )
                                DropdownMenuItem(
                                    text = { Text("Duplicate Line", fontSize = 13.sp, color = palette.text) },
                                    onClick = { showTabOverflow = false; onDuplicateLine() }
                                )
                                DropdownMenuItem(
                                    text = { Text("Move Line Up / Down (↑)", fontSize = 13.sp, color = palette.text) },
                                    onClick = { showTabOverflow = false; onMoveLine(true) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Insert Code Snippet…", fontSize = 13.sp, color = palette.text) },
                                    onClick = { showTabOverflow = false; onOpenSnippets() }
                                )
                                HorizontalDivider(color = palette.border)
                                DropdownMenuItem(
                                    text = { Text("Code Outline (Symbols)", fontSize = 13.sp, color = palette.text) },
                                    onClick = { showTabOverflow = false; onToggleOutline() }
                                )
                                DropdownMenuItem(
                                    text = { Text("Problems (${diagnostics.size})", fontSize = 13.sp, color = palette.text) },
                                    onClick = { showTabOverflow = false; onToggleDiagnostics() }
                                )
                                DropdownMenuItem(
                                    text = { Text("Document Statistics…", fontSize = 13.sp, color = palette.text) },
                                    onClick = { showTabOverflow = false; onShowDocStats() }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Toggle IDE Terminal", fontSize = 13.sp, color = palette.text) },
                                onClick = { showTabOverflow = false; onToggleTerminal() }
                            )
                            HorizontalDivider(color = palette.border)
                            if (!activeTab.isMediaTab) {
                                DropdownMenuItem(
                                    text = { Text("Save All", fontSize = 13.sp, color = palette.text) },
                                    onClick = { showTabOverflow = false; onSaveAllTabs() }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Copy File Path", fontSize = 13.sp, color = palette.text) },
                                onClick = { showTabOverflow = false; onCopyFilePath() }
                            )
                            DropdownMenuItem(
                                text = { Text("Reload From Disk", fontSize = 13.sp, color = palette.text) },
                                onClick = { showTabOverflow = false; onReloadActiveTab() }
                            )
                            DropdownMenuItem(
                                text = { Text("Close Other Tabs", fontSize = 13.sp, color = palette.text) },
                                onClick = { showTabOverflow = false; onCloseOtherTabs(activeTab.filePath) }
                            )
                            DropdownMenuItem(
                                text = { Text("Close All Tabs", fontSize = 13.sp, color = Color(0xFFDC2626)) },
                                onClick = { showTabOverflow = false; onCloseAllTabs() }
                            )
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = palette.border, thickness = 1.dp)

        // Find & Replace Bar (code files only)
        AnimatedVisibility(
            visible = showFindReplace && activeTab != null && !activeTab.isMediaTab,
            enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(140))
        ) {
            val matchCount = remember(activeTab?.content, findQuery, findCaseSensitive) {
                if (activeTab == null || findQuery.isEmpty()) 0
                else {
                    val opts = if (findCaseSensitive) emptySet() else setOf(RegexOption.IGNORE_CASE)
                    Regex(Regex.escape(findQuery), opts).findAll(activeTab.content).count()
                }
            }
            Column {
                FindAndReplaceBar(
                    findQuery = findQuery,
                    replaceQuery = replaceQuery,
                    caseSensitive = findCaseSensitive,
                    matchCount = matchCount,
                    palette = palette,
                    onFindQueryChange = onFindQueryChange,
                    onReplaceQueryChange = onReplaceQueryChange,
                    onToggleCaseSensitive = onToggleFindCaseSensitive,
                    onReplaceNext = onReplaceNext,
                    onReplaceAll = onReplaceAll,
                    onClose = onToggleFindReplace
                )
                HorizontalDivider(color = palette.border, thickness = 1.dp)
            }
        }

        // Main Editor / Media Canvas
        Crossfade(
            targetState = activeTab?.filePath,
            animationSpec = tween(180),
            label = "editorTabSwitch",
            modifier = Modifier.weight(1f).fillMaxWidth()
        ) { targetPath ->
            val shownTab = openTabs.firstOrNull { it.filePath == targetPath } ?: activeTab
            when {
                shownTab == null -> {
                    EmptyEditorPlaceholder(palette = palette, onOpenExplorer = onOpenExplorer)
                }
                shownTab.tabKind == EditorTabKind.IMAGE -> {
                    WorkspaceImageViewer(
                        tab = shownTab,
                        palette = palette
                    )
                }
                shownTab.tabKind == EditorTabKind.VIDEO -> {
                    WorkspaceVideoPlayer(
                        tab = shownTab,
                        palette = palette
                    )
                }
                else -> {
                    SyntaxCodeCanvas(
                        tab = shownTab,
                        cursorLine = cursorLine,
                        settings = settings,
                        palette = palette,
                        findQuery = if (showFindReplace) findQuery else "",
                        onTextChange = onTextChange
                    )
                }
            }
        }

        if (activeTab != null && !activeTab.isMediaTab) {
            HorizontalDivider(color = palette.border, thickness = 1.dp)

            // Quick Coding Symbol Accessory Bar
            IdeSymbolAccessoryBar(
                palette = palette,
                onInsertTab = onInsertTab,
                onInsertSnippet = onInsertSnippet,
                onToggleComment = onToggleComment,
                onDuplicateLine = onDuplicateLine,
                onMoveLineUp = { onMoveLine(true) },
                onMoveLineDown = { onMoveLine(false) }
            )

            HorizontalDivider(color = palette.border, thickness = 1.dp)

            // Bottom IDE Status Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.outerBg)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Ln $cursorLine, Col $cursorCol",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF1D4ED8),
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(palette.surfaceBg)
                            .clickable(onClick = onGoToLineClick)
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                    Text(
                        text = activeTab.language.label,
                        fontSize = 11.sp,
                        color = palette.gutterText,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "Sp:${settings.tabSize}",
                        fontSize = 10.5.sp,
                        color = palette.gutterText
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val hasIssues = diagnostics.isNotEmpty()
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(if (hasIssues) Color(0xFFFEF3C7) else Color(0xFFDCFCE7))
                            .clickable(onClick = onToggleDiagnostics)
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = if (hasIssues) Icons.Outlined.WarningAmber else Icons.Outlined.CheckCircle,
                            contentDescription = "Problems",
                            tint = if (hasIssues) Color(0xFFB45309) else Color(0xFF15803D),
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = if (hasIssues) "${diagnostics.size}" else "0",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (hasIssues) Color(0xFFB45309) else Color(0xFF15803D)
                        )
                    }
                    Text(
                        text = if (activeTab.isDirty) "Modified" else "Saved",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (activeTab.isDirty) Color(0xFF1D72E8) else palette.gutterText
                    )
                }
            }
        } else if (activeTab != null) {
            HorizontalDivider(color = palette.border, thickness = 1.dp)
            val fileObj = remember(activeTab.filePath, activeTab.lastModifiedMs) { File(activeTab.filePath) }
            val sizeLabel = remember(activeTab.filePath, activeTab.lastModifiedMs) {
                val b = if (fileObj.exists()) fileObj.length() else 0L
                when {
                    b >= 1_048_576 -> String.format(java.util.Locale.US, "%.1f MB", b / 1_048_576.0)
                    b >= 1_024 -> "${b / 1_024} KB"
                    else -> "$b B"
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.outerBg)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (activeTab.tabKind == EditorTabKind.IMAGE) "Image Preview" else "Video Player",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.text
                )
                Text(
                    text = "${activeTab.fileName.substringAfterLast('.', "").uppercase()} · $sizeLabel",
                    fontSize = 10.5.sp,
                    color = palette.gutterText
                )
            }
        }
    }
}

@Composable
private fun IdeSymbolAccessoryBar(
    palette: EditorColorScheme,
    onInsertTab: () -> Unit,
    onInsertSnippet: (String, Int) -> Unit,
    onToggleComment: () -> Unit,
    onDuplicateLine: () -> Unit,
    onMoveLineUp: () -> Unit,
    onMoveLineDown: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .background(palette.outerBg.copy(alpha = 0.65f))
            .padding(horizontal = 8.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SymbolPill(label = "⇥", palette = palette, onClick = onInsertTab)
        SymbolPill(label = "{ }", palette = palette) { onInsertSnippet("{}", 1) }
        SymbolPill(label = "( )", palette = palette) { onInsertSnippet("()", 1) }
        SymbolPill(label = "[ ]", palette = palette) { onInsertSnippet("[]", 1) }
        SymbolPill(label = "\" \"", palette = palette) { onInsertSnippet("\"\"", 1) }
        SymbolPill(label = "=", palette = palette) { onInsertSnippet(" = ", 0) }
        SymbolPill(label = "->", palette = palette) { onInsertSnippet(" -> ", 0) }
        SymbolPill(label = ";", palette = palette) { onInsertSnippet(";", 0) }
        SymbolPill(label = ":", palette = palette) { onInsertSnippet(": ", 0) }
        SymbolPill(label = "< >", palette = palette) { onInsertSnippet("<>", 1) }
    }
}

@Composable
private fun SymbolPill(
    label: String,
    palette: EditorColorScheme,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(palette.surfaceBg)
            .border(1.dp, palette.border, RoundedCornerShape(7.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
            color = palette.text
        )
    }
}

@Composable
private fun EditorTabItem(
    tab: OpenEditorTab,
    isActive: Boolean,
    palette: EditorColorScheme,
    onClick: () -> Unit,
    onClose: () -> Unit
) {
    val tabBg by animateColorAsState(
        targetValue = if (isActive) palette.activeTabBg else palette.outerBg.copy(alpha = 0.5f),
        animationSpec = tween(180),
        label = "tabBg"
    )
    val indicatorColor by animateColorAsState(
        targetValue = if (isActive) Color(0xFF1D72E8) else Color.Transparent,
        animationSpec = tween(200),
        label = "tabIndicator"
    )
    Column(
        modifier = Modifier
            .fillMaxHeight()
            .background(tabBg)
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            LanguageFileBadge(fileName = tab.fileName, palette = palette)
            Text(
                text = tab.fileName,
                fontSize = 12.5.sp,
                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                color = if (isActive) palette.text else palette.gutterText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (tab.isDirty) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF1D72E8))
                )
            }
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onClose),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Close ${tab.fileName}",
                    tint = palette.gutterText,
                    modifier = Modifier.size(13.dp)
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp)
                .background(indicatorColor)
        )
    }
    VerticalDivider(color = palette.border, thickness = 1.dp)
}

@Composable
private fun FindAndReplaceBar(
    findQuery: String,
    replaceQuery: String,
    caseSensitive: Boolean,
    matchCount: Int,
    palette: EditorColorScheme,
    onFindQueryChange: (String) -> Unit,
    onReplaceQueryChange: (String) -> Unit,
    onToggleCaseSensitive: () -> Unit,
    onReplaceNext: () -> Unit,
    onReplaceAll: () -> Unit,
    onClose: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.outerBg.copy(alpha = 0.7f))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            CompactEditorInput(
                value = findQuery,
                placeholder = "Find in file...",
                palette = palette,
                onValueChange = onFindQueryChange,
                modifier = Modifier.weight(1f)
            )
            CompactEditorInput(
                value = replaceQuery,
                placeholder = "Replace...",
                palette = palette,
                onValueChange = onReplaceQueryChange,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "Aa",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = if (caseSensitive) Color.White else palette.text,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (caseSensitive) Color(0xFF1D72E8) else palette.surfaceBg)
                    .border(1.dp, palette.border, RoundedCornerShape(6.dp))
                    .clickable(onClick = onToggleCaseSensitive)
                    .padding(horizontal = 6.dp, vertical = 5.dp)
            )
            if (findQuery.isNotEmpty()) {
                Text(
                    text = "$matchCount",
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF1D4ED8)
                )
            }
            Text(
                text = "Next",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFF1D4ED8),
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xFFDBEAFE))
                    .clickable(onClick = onReplaceNext)
                    .padding(horizontal = 8.dp, vertical = 5.dp)
            )
            Text(
                text = "All",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xFF1D72E8))
                    .clickable(onClick = onReplaceAll)
                    .padding(horizontal = 8.dp, vertical = 5.dp)
            )
            IconButton(onClick = onClose, modifier = Modifier.size(24.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = "Close Find", tint = palette.gutterText, modifier = Modifier.size(15.dp))
            }
        }
    }
}

@Composable
private fun CompactEditorInput(
    value: String,
    placeholder: String,
    palette: EditorColorScheme,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .height(30.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(palette.surfaceBg)
            .border(1.dp, palette.border, RoundedCornerShape(7.dp))
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        if (value.isEmpty()) {
            Text(text = placeholder, fontSize = 11.5.sp, color = palette.gutterText, maxLines = 1)
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(color = palette.text, fontSize = 11.5.sp),
            cursorBrush = SolidColor(Color(0xFF1D72E8)),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun SyntaxCodeCanvas(
    tab: OpenEditorTab,
    cursorLine: Int,
    settings: EditorSettings,
    palette: EditorColorScheme,
    findQuery: String,
    onTextChange: (String, Int, Int) -> Unit
) {
    var textFieldValue by remember(tab.filePath) {
        mutableStateOf(
            TextFieldValue(
                text = tab.content,
                selection = TextRange(
                    tab.selectionStart.coerceIn(0, tab.content.length),
                    tab.selectionEnd.coerceIn(0, tab.content.length)
                )
            )
        )
    }

    // Re-sync when VM updates content or jumps cursor externally (Undo, Redo, Go To Line, Snippet, Format)
    LaunchedEffect(tab.content, tab.selectionStart, tab.selectionEnd) {
        val desiredRange = TextRange(
            tab.selectionStart.coerceIn(0, tab.content.length),
            tab.selectionEnd.coerceIn(0, tab.content.length)
        )
        if (textFieldValue.text != tab.content || textFieldValue.selection != desiredRange) {
            textFieldValue = TextFieldValue(text = tab.content, selection = desiredRange)
        }
    }

    val fontFamily = when (settings.fontFamily) {
        EditorFontFamilyOption.MONOSPACE -> FontFamily.Monospace
        EditorFontFamilyOption.SANS_SERIF -> FontFamily.SansSerif
        EditorFontFamilyOption.SERIF -> FontFamily.Serif
    }
    val fontSizeSp = settings.fontSizeSp.coerceIn(10, 22)
    val codeTextStyle = remember(fontSizeSp, fontFamily, palette.text) {
        TextStyle(
            color = palette.text,
            fontSize = fontSizeSp.sp,
            lineHeight = (fontSizeSp * 1.48f).sp,
            fontFamily = fontFamily
        )
    }
    val gutterTextStyle = remember(fontSizeSp, palette.gutterText) {
        TextStyle(
            color = palette.gutterText,
            fontSize = max(10, fontSizeSp - 1).sp,
            fontFamily = FontFamily.Monospace
        )
    }

    val visualTransformation = remember(tab.language, settings.syntaxHighlighting, palette, findQuery) {
        CodeSyntaxHighlighter.visualTransformation(
            language = tab.language,
            enabled = settings.syntaxHighlighting,
            palette = palette,
            findQuery = findQuery
        )
    }

    val verticalScroll = rememberScrollState()
    val horizontalScroll = rememberScrollState()
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()

    var layoutResult by remember(tab.filePath) { mutableStateOf<TextLayoutResult?>(null) }

    val logicalLineStarts = remember(textFieldValue.text) {
        val text = textFieldValue.text
        val starts = ArrayList<Int>(64)
        starts.add(0)
        for (i in text.indices) {
            if (text[i] == '\n') starts.add(i + 1)
        }
        starts
    }
    val gutterMeasureCache = remember(fontSizeSp, palette.gutterText) {
        HashMap<Long, TextLayoutResult>(256)
    }
    val currentGutterStyle = remember(gutterTextStyle) {
        gutterTextStyle.copy(color = Color(0xFF1D72E8), fontWeight = FontWeight.Bold)
    }
    fun measureLineLabel(lineNumber: Int, isCurrent: Boolean): TextLayoutResult {
        val cacheKey = (lineNumber.toLong() shl 1) or if (isCurrent) 1L else 0L
        gutterMeasureCache[cacheKey]?.let { return it }
        val style = if (isCurrent) currentGutterStyle else gutterTextStyle
        val measured = textMeasurer.measure(lineNumber.toString(), style)
        if (gutterMeasureCache.size >= 4096) gutterMeasureCache.clear()
        gutterMeasureCache[cacheKey] = measured
        return measured
    }

    val gutterWidthDp = remember(logicalLineStarts.size, settings.showLineNumbers, fontSizeSp) {
        if (!settings.showLineNumbers) 0.dp
        else {
            val digits = logicalLineStarts.size.toString().length.coerceAtLeast(2)
            (18 + digits * (fontSizeSp * 0.62f)).dp
        }
    }

    val topPaddingDp = 10.dp
    val bottomPaddingDp = 80.dp
    val codeStartPaddingDp = 10.dp
    val spaceWidthPx = remember(codeTextStyle) {
        textMeasurer.measure(" ", style = codeTextStyle).size.width.toFloat().coerceAtLeast(6f)
    }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.surfaceBg)
            .verticalScroll(verticalScroll)
    ) {
        if (settings.showLineNumbers) {
            Canvas(
                modifier = Modifier
                    .width(gutterWidthDp)
                    .height(
                        with(density) {
                            val layoutHeight = layoutResult?.size?.height?.toDp() ?: 320.dp
                            layoutHeight + topPaddingDp + bottomPaddingDp
                        }
                    )
                    .background(palette.gutterBg)
            ) {
                val layout = layoutResult
                val topPadPx = topPaddingDp.toPx()
                val scrollTop = verticalScroll.value.toFloat()
                val viewH = verticalScroll.viewportSize.toFloat().let { if (it > 0f) it else 2_000f }
                val visMinY = (scrollTop - topPadPx - 120f).coerceAtLeast(0f)
                val visMaxY = (scrollTop - topPadPx + viewH + 120f).coerceAtLeast(visMinY + 200f)
                if (layout == null) {
                    val step = (fontSizeSp * 1.48f).sp.toPx()
                    if (logicalLineStarts.isNotEmpty() && step > 0f) {
                        val firstIdx = ((visMinY / step).toInt() - 1).coerceIn(0, logicalLineStarts.lastIndex)
                        val lastIdx = ((visMaxY / step).toInt() + 1).coerceIn(firstIdx, logicalLineStarts.lastIndex)
                        for (idx in firstIdx..lastIdx) {
                            val measured = measureLineLabel(idx + 1, isCurrent = false)
                            val x = size.width - measured.size.width - 8.dp.toPx()
                            drawText(measured, topLeft = Offset(x.coerceAtLeast(4f), topPadPx + idx * step))
                        }
                    }
                } else if (logicalLineStarts.isNotEmpty() && layout.lineCount > 0) {
                    val textLen = textFieldValue.text.length
                    val firstVisLine = layout.getLineForVerticalPosition(visMinY).coerceIn(0, layout.lineCount - 1)
                    val lastVisLine = layout.getLineForVerticalPosition(visMaxY).coerceIn(firstVisLine, layout.lineCount - 1)
                    val minOffset = layout.getLineStart(firstVisLine)
                    val maxOffset = layout.getLineEnd(lastVisLine)
                    val rawSearch = logicalLineStarts.binarySearch(minOffset)
                    val startIdx = if (rawSearch >= 0) rawSearch else (-rawSearch - 2).coerceIn(0, logicalLineStarts.lastIndex)
                    for (idx in startIdx until logicalLineStarts.size) {
                        val offset = logicalLineStarts[idx].coerceIn(0, textLen)
                        if (offset > maxOffset) break
                        val isCurrent = (idx + 1) == cursorLine
                        val visualLine = layout.getLineForOffset(offset)
                        val y = topPadPx + layout.getLineTop(visualLine) + 1.dp.toPx()
                        val measured = measureLineLabel(idx + 1, isCurrent = isCurrent)
                        val x = (size.width - measured.size.width - 8.dp.toPx()).coerceAtLeast(4f)
                        drawText(measured, topLeft = Offset(x, y))
                    }
                }
            }
        }

        val editorFieldModifier = Modifier
            .weight(1f)
            .let { mod -> if (!settings.wordWrap) mod.horizontalScroll(horizontalScroll) else mod }
            .padding(
                start = codeStartPaddingDp,
                end = 10.dp,
                top = topPaddingDp,
                bottom = bottomPaddingDp
            )
            .drawBehind {
                val layout = layoutResult ?: return@drawBehind
                val textLen = textFieldValue.text.length

                // Active Cursor Line Highlight
                if (settings.highlightCurrentLine) {
                    val activeLineIdx = (cursorLine - 1).coerceIn(0, logicalLineStarts.lastIndex)
                    val startOff = logicalLineStarts[activeLineIdx].coerceIn(0, textLen)
                    val endOff = if (activeLineIdx + 1 < logicalLineStarts.size) {
                        (logicalLineStarts[activeLineIdx + 1] - 1).coerceIn(startOff, textLen)
                    } else textLen
                    val vStart = layout.getLineForOffset(startOff)
                    val vEnd = layout.getLineForOffset(endOff)
                    val bandTop = layout.getLineTop(vStart)
                    val bandBottom = layout.getLineBottom(vEnd)
                    drawRect(
                        color = palette.activeRowBg.copy(alpha = 0.42f),
                        topLeft = Offset(-codeStartPaddingDp.toPx(), bandTop),
                        size = Size(size.width + codeStartPaddingDp.toPx() + 10.dp.toPx(), (bandBottom - bandTop).coerceAtLeast(1f))
                    )
                }

                // Vertical Indentation Guides (viewport-culled via binary search so large files stay 60fps)
                if (settings.showIndentGuides && logicalLineStarts.isNotEmpty() && layout.lineCount > 0) {
                    val tabStop = settings.tabSize.coerceIn(2, 8)
                    val fullText = textFieldValue.text
                    val topPadPx = topPaddingDp.toPx()
                    val scrollTop = verticalScroll.value.toFloat()
                    val viewH = verticalScroll.viewportSize.toFloat().let { if (it > 0f) it else 2_000f }
                    val visMinY = (scrollTop - topPadPx - 120f).coerceAtLeast(0f)
                    val visMaxY = (scrollTop - topPadPx + viewH + 120f).coerceAtLeast(visMinY + 200f)
                    val firstVisLine = layout.getLineForVerticalPosition(visMinY).coerceIn(0, layout.lineCount - 1)
                    val lastVisLine = layout.getLineForVerticalPosition(visMaxY).coerceIn(firstVisLine, layout.lineCount - 1)
                    val minOffset = layout.getLineStart(firstVisLine)
                    val maxOffset = layout.getLineEnd(lastVisLine)
                    val rawSearch = logicalLineStarts.binarySearch(minOffset)
                    val startIdx = if (rawSearch >= 0) rawSearch else (-rawSearch - 2).coerceIn(0, logicalLineStarts.lastIndex)
                    val strokePx = 1.dp.toPx()
                    for (idx in startIdx until logicalLineStarts.size) {
                        val offset = logicalLineStarts[idx].coerceIn(0, textLen)
                        if (offset > maxOffset) break
                        val lineEndOffset = if (idx + 1 < logicalLineStarts.size) {
                            (logicalLineStarts[idx + 1] - 1).coerceIn(offset, textLen)
                        } else textLen
                        var leadingSpaces = 0
                        var p = offset
                        while (p < lineEndOffset) {
                            val ch = fullText[p]
                            if (ch == ' ') leadingSpaces++
                            else if (ch == '\t') leadingSpaces += tabStop
                            else break
                            p++
                        }
                        val indentLevels = leadingSpaces / tabStop
                        if (indentLevels > 0) {
                            val visualLineStart = layout.getLineForOffset(offset)
                            val visualLineEnd = layout.getLineForOffset(lineEndOffset)
                            val yTop = layout.getLineTop(visualLineStart)
                            val yBottom = layout.getLineBottom(visualLineEnd)
                            for (level in 1..indentLevels) {
                                val x = level * tabStop * spaceWidthPx
                                if (x < size.width) {
                                    drawLine(
                                        color = palette.indentGuide,
                                        start = Offset(x, yTop),
                                        end = Offset(x, yBottom),
                                        strokeWidth = strokePx
                                    )
                                }
                            }
                        }
                    }
                }
            }

        Box(modifier = editorFieldModifier) {
            BasicTextField(
                value = textFieldValue,
                onValueChange = { next ->
                    textFieldValue = next
                    onTextChange(next.text, next.selection.start, next.selection.end)
                },
                textStyle = codeTextStyle,
                cursorBrush = SolidColor(Color(0xFF1D72E8)),
                visualTransformation = visualTransformation,
                onTextLayout = { layoutResult = it },
                modifier = if (settings.wordWrap) Modifier.fillMaxWidth() else Modifier
            )
        }
    }
}

@Composable
private fun EmptyEditorPlaceholder(
    palette: EditorColorScheme,
    onOpenExplorer: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = Icons.Outlined.Code,
            contentDescription = null,
            tint = Color(0xFF1D72E8).copy(alpha = 0.72f),
            modifier = Modifier.size(48.dp)
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = "Neuron Coding IDE",
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            color = palette.text
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Tap the Explorer menu (≡) to browse files, upload folders, or create code.",
            fontSize = 12.5.sp,
            color = palette.gutterText
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = "Open File Explorer",
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF1D72E8))
                .clickable(onClick = onOpenExplorer)
                .padding(horizontal = 16.dp, vertical = 10.dp)
        )
    }
}

@Composable
private fun WorkspaceImageViewer(
    tab: OpenEditorTab,
    palette: EditorColorScheme
) {
    val context = LocalContext.current
    val file = remember(tab.filePath, tab.lastModifiedMs) { File(tab.filePath) }
    val isSvg = remember(tab.fileName) { tab.fileName.substringAfterLast('.', "").equals("svg", ignoreCase = true) }

    if (!file.exists()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Image file not found on disk.", color = palette.gutterText, fontSize = 13.sp)
        }
        return
    }

    var scale by remember(tab.filePath, tab.lastModifiedMs) { mutableFloatStateOf(1f) }
    var offsetX by remember(tab.filePath, tab.lastModifiedMs) { mutableFloatStateOf(0f) }
    var offsetY by remember(tab.filePath, tab.lastModifiedMs) { mutableFloatStateOf(0f) }
    var svgWebView by remember(tab.filePath) { mutableStateOf<WebView?>(null) }

    DisposableEffect(tab.filePath) {
        onDispose {
            svgWebView?.let { wv ->
                wv.stopLoading()
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.destroy()
            }
            svgWebView = null
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0B0F17))
            .clipToBounds()
    ) {
        if (isSvg) {
            key(tab.filePath, tab.lastModifiedMs) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            setBackgroundColor(android.graphics.Color.TRANSPARENT)
                            settings.allowFileAccess = true
                            settings.allowFileAccessFromFileURLs = false
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                            settings.useWideViewPort = true
                            settings.loadWithOverviewMode = true
                            loadUrl(file.toURI().toString())
                        }.also { svgWebView = it }
                    }
                )
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(tab.filePath, tab.lastModifiedMs) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val nextScale = (scale * zoom).coerceIn(1f, 5f)
                            scale = nextScale
                            if (nextScale > 1.01f) {
                                offsetX += pan.x
                                offsetY += pan.y
                            } else {
                                offsetX = 0f
                                offsetY = 0f
                            }
                        }
                    }
                    .pointerInput(tab.filePath, tab.lastModifiedMs) {
                        detectTapGestures(
                            onDoubleTap = {
                                if (scale > 1.1f) {
                                    scale = 1f
                                    offsetX = 0f
                                    offsetY = 0f
                                } else {
                                    scale = 2.5f
                                }
                            }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                key(tab.filePath, tab.lastModifiedMs) {
                    NeuronAsyncImage(
                        model = Uri.fromFile(file),
                        contentDescription = tab.fileName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(12.dp)
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                translationX = offsetX
                                translationY = offsetY
                            }
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (!isSvg && scale > 1.05f) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xCC0F172A),
                    modifier = Modifier.clickable {
                        scale = 1f
                        offsetX = 0f
                        offsetY = 0f
                    }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Outlined.RestartAlt, contentDescription = "Reset zoom", tint = Color.White, modifier = Modifier.size(14.dp))
                        Text("${String.format(java.util.Locale.US, "%.1f", scale)}×", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = Color(0xCC0F172A),
                modifier = Modifier.clickable {
                    FileRef.resolve(context, tab.filePath, tab.fileName)?.let { ref ->
                        openExternally(context, ref)
                    }
                }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Outlined.OpenInNew, contentDescription = "Open externally", tint = Color.White, modifier = Modifier.size(14.dp))
                    Text("Open", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
private fun WorkspaceVideoPlayer(
    tab: OpenEditorTab,
    palette: EditorColorScheme
) {
    val context = LocalContext.current
    val file = remember(tab.filePath, tab.lastModifiedMs) { File(tab.filePath) }
    var videoViewRef by remember(tab.filePath, tab.lastModifiedMs) { mutableStateOf<VideoView?>(null) }

    if (!file.exists()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Video file not found on disk.", color = palette.gutterText, fontSize = 13.sp)
        }
        return
    }

    DisposableEffect(tab.filePath, tab.lastModifiedMs) {
        onDispose {
            runCatching { videoViewRef?.stopPlayback() }
            videoViewRef = null
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        key(tab.filePath, tab.lastModifiedMs) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    VideoView(ctx).apply {
                        val ctrl = MediaController(ctx)
                        ctrl.setAnchorView(this)
                        setMediaController(ctrl)
                        setVideoPath(file.absolutePath)
                        setOnPreparedListener { mp ->
                            mp.isLooping = true
                            start()
                        }
                    }.also { videoViewRef = it }
                }
            )
        }

        Surface(
            shape = RoundedCornerShape(10.dp),
            color = Color(0xCC0F172A),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(10.dp)
                .clickable {
                    FileRef.resolve(context, tab.filePath, tab.fileName)?.let { ref ->
                        openExternally(context, ref)
                    }
                }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(Icons.Outlined.OpenInNew, contentDescription = "Open externally", tint = Color.White, modifier = Modifier.size(14.dp))
                Text("Open", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}
