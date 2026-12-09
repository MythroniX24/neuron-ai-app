package com.neuron.ai.ui.workspace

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
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.FindReplace
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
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
import com.neuron.ai.core.editor.EditorFontFamilyOption
import com.neuron.ai.core.editor.EditorSettings
import com.neuron.ai.core.editor.OpenEditorTab
import kotlin.math.max

@Composable
fun CodeEditorArea(
    openTabs: List<OpenEditorTab>,
    activeTab: OpenEditorTab?,
    settings: EditorSettings,
    palette: EditorColorScheme,
    showFindReplace: Boolean,
    findQuery: String,
    replaceQuery: String,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onTextChange: (String, Int, Int) -> Unit,
    onSaveActive: () -> Unit,
    onUndoActive: () -> Unit,
    onInsertTab: () -> Unit,
    onToggleFindReplace: () -> Unit,
    onFindQueryChange: (String) -> Unit,
    onReplaceQueryChange: (String) -> Unit,
    onReplaceNext: () -> Unit,
    onReplaceAll: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.surfaceBg)
    ) {
        // Multi-file Tab Strip + compact Save/Undo/Indent tools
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
                    modifier = Modifier.padding(end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onInsertTab,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardTab,
                            contentDescription = "Insert Indent",
                            tint = palette.gutterText,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    IconButton(
                        onClick = onUndoActive,
                        enabled = activeTab.undoStack.isNotEmpty(),
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Undo,
                            contentDescription = "Undo",
                            tint = if (activeTab.undoStack.isNotEmpty()) palette.text else palette.gutterText.copy(alpha = 0.4f),
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    IconButton(
                        onClick = onSaveActive,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Save,
                            contentDescription = "Save File",
                            tint = if (activeTab.isDirty) Color(0xFF1D72E8) else palette.gutterText,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    IconButton(
                        onClick = onToggleFindReplace,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.FindReplace,
                            contentDescription = "Find & Replace",
                            tint = if (showFindReplace) Color(0xFF1D72E8) else palette.gutterText,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = palette.border, thickness = 1.dp)

        AnimatedVisibility(
            visible = showFindReplace && activeTab != null,
            enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(140))
        ) {
            Column {
                FindAndReplaceBar(
                    findQuery = findQuery,
                    replaceQuery = replaceQuery,
                    palette = palette,
                    onFindQueryChange = onFindQueryChange,
                    onReplaceQueryChange = onReplaceQueryChange,
                    onReplaceNext = onReplaceNext,
                    onReplaceAll = onReplaceAll,
                    onClose = onToggleFindReplace
                )
                HorizontalDivider(color = palette.border, thickness = 1.dp)
            }
        }

        Crossfade(
            targetState = activeTab?.filePath,
            animationSpec = tween(180),
            label = "editorTabSwitch",
            modifier = Modifier.weight(1f).fillMaxWidth()
        ) { targetPath ->
            val shownTab = openTabs.firstOrNull { it.filePath == targetPath } ?: activeTab
            if (shownTab == null) {
                EmptyEditorPlaceholder(palette = palette)
            } else {
                SyntaxCodeCanvas(
                    tab = shownTab,
                    settings = settings,
                    palette = palette,
                    findQuery = if (showFindReplace) findQuery else "",
                    onTextChange = onTextChange
                )
            }
        }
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
    palette: EditorColorScheme,
    onFindQueryChange: (String) -> Unit,
    onReplaceQueryChange: (String) -> Unit,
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

    // Re-sync when VM updates content externally (Undo, Replace All, Auto-indent)
    LaunchedEffect(tab.content, tab.selectionStart, tab.selectionEnd) {
        if (textFieldValue.text != tab.content) {
            textFieldValue = TextFieldValue(
                text = tab.content,
                selection = TextRange(
                    tab.selectionStart.coerceIn(0, tab.content.length),
                    tab.selectionEnd.coerceIn(0, tab.content.length)
                )
            )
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
    val logicalLines = remember(textFieldValue.text) { textFieldValue.text.split('\n') }

    val gutterWidthDp = remember(logicalLineStarts.size, settings.showLineNumbers, fontSizeSp) {
        if (!settings.showLineNumbers) 0.dp
        else {
            val digits = logicalLineStarts.size.toString().length.coerceAtLeast(2)
            (16 + digits * (fontSizeSp * 0.62f)).dp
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
            .imePadding()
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
                if (layout == null) {
                    val step = (fontSizeSp * 1.48f).sp.toPx()
                    logicalLineStarts.indices.forEach { idx ->
                        val label = (idx + 1).toString()
                        val measured = textMeasurer.measure(label, gutterTextStyle)
                        val x = size.width - measured.size.width - 8.dp.toPx()
                        drawText(measured, topLeft = Offset(x.coerceAtLeast(4f), topPadPx + idx * step))
                    }
                } else {
                    val textLen = textFieldValue.text.length
                    for (idx in logicalLineStarts.indices) {
                        val offset = logicalLineStarts[idx].coerceIn(0, textLen)
                        val visualLine = layout.getLineForOffset(offset)
                        val y = topPadPx + layout.getLineTop(visualLine) + 1.dp.toPx()
                        val label = (idx + 1).toString()
                        val measured = textMeasurer.measure(label, gutterTextStyle)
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
                val tabStop = settings.tabSize.coerceIn(2, 8)
                val textLen = textFieldValue.text.length
                for (idx in logicalLines.indices) {
                    val line = logicalLines[idx]
                    var leadingSpaces = 0
                    for (ch in line) {
                        if (ch == ' ') leadingSpaces++
                        else if (ch == '\t') leadingSpaces += tabStop
                        else break
                    }
                    val indentLevels = leadingSpaces / tabStop
                    if (indentLevels > 0 && idx < logicalLineStarts.size) {
                        val offset = logicalLineStarts[idx].coerceIn(0, textLen)
                        val visualLineStart = layout.getLineForOffset(offset)
                        val lineEndOffset = if (idx + 1 < logicalLineStarts.size) {
                            (logicalLineStarts[idx + 1] - 1).coerceIn(offset, textLen)
                        } else textLen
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
                                    strokeWidth = 1.dp.toPx()
                                )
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
private fun EmptyEditorPlaceholder(palette: EditorColorScheme) {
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
            tint = Color(0xFF1D72E8).copy(alpha = 0.65f),
            modifier = Modifier.size(44.dp)
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = "No file open",
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = palette.text
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Tap any file in the Explorer or use + to create a new file.",
            fontSize = 12.sp,
            color = palette.gutterText
        )
    }
}
