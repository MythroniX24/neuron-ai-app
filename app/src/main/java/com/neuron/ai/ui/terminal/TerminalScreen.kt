package com.neuron.ai.ui.terminal

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.neuron.ai.data.terminal.LinuxDistro
import com.neuron.ai.data.terminal.LinuxEnvironment
import com.neuron.ai.data.terminal.LinuxInstallState
import com.neuron.ai.data.terminal.LinuxRuntimeStatus
import com.neuron.ai.data.terminal.TerminalLine
import com.neuron.ai.data.terminal.TerminalSession
import com.neuron.ai.data.terminal.TerminalState
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val TermuxBg = Color(0xFF000000)
private val TermuxDrawerBg = Color(0xFF121212)
private val TermuxKeyBarBg = Color(0xFF0D0D0D)
private val TermuxKeySurface = Color(0xFF171717)
private val TermuxDivider = Color(0xFF222222)
private val TermuxText = Color(0xFFFFFFFF)
private val TermuxMuted = Color(0xFF9E9E9E)
private val TermuxGreen = Color(0xFF4ADE80)
private val TermuxCyan = Color(0xFF38BDF8)
private val TermuxRed = Color(0xFFEF5350)

/**
 * Authentic Termux Android UI and interactive console experience:
 * - Pure #000000 edge-to-edge terminal canvas extending behind transparent system bars
 * - Real ANSI SGR color rendering and persistent working directory across commands
 * - Inline `$ ` shell prompt directly inside the console stream (tap anywhere to type)
 * - Classic 2-row Termux Extra Keys bar (ESC / - HOME ↑ END PGUP + TAB CTRL ALT ← ↓ → PGDN)
 *   with sticky CTRL/ALT modifiers (`^C` stop, `^L` clear, `^D` close, `TAB` completion)
 * - Authentic left slide-out Sessions Navigation Drawer + KEYBOARD / NEW SESSION footer
 */
@Composable
fun TerminalScreen(
    container: AppContainer,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)

    val sessions by container.terminalManager.activeSessions.collectAsStateWithLifecycle()
    var activeSessionKey by rememberSaveable { mutableStateOf("termux-fullscreen") }
    var nextSessionNumber by rememberSaveable { mutableIntStateOf(2) }
    var ctrlActive by remember { mutableStateOf(false) }
    var altActive by remember { mutableStateOf(false) }
    var keyboardVisible by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            LinuxEnvironment.initialize(context)
        }
        container.linuxBootstrapInstaller.refreshStatus()
    }

    val runtimeStatus by container.linuxBootstrapInstaller.runtimeStatus.collectAsStateWithLifecycle()
    val installState by container.linuxBootstrapInstaller.installState.collectAsStateWithLifecycle()

    val workspaceDir = remember(context) {
        LinuxEnvironment.getWorkspaceDir(context)
    }

    val session: TerminalSession = remember(activeSessionKey) {
        container.terminalManager.sessionFor(activeSessionKey, null, workspaceDir)
    }

    val output by session.output.collectAsStateWithLifecycle()
    val state by session.state.collectAsStateWithLifecycle()
    val workingDir by session.workingDirFlow.collectAsStateWithLifecycle()
    val isRunning = state == TerminalState.RUNNING || state == TerminalState.STOPPING
    val promptDirLabel = remember(workingDir, workspaceDir) {
        TerminalConsoleHelper.formatTermuxPromptDir(workingDir, workspaceDir)
    }

    var inputState by remember(activeSessionKey) { mutableStateOf(TextFieldValue("")) }
    var historyIndex by remember(activeSessionKey) { mutableIntStateOf(-1) }
    val history = remember(activeSessionKey, output.size) { session.historySnapshot() }

    val listState = rememberLazyListState()
    val inputFocusRequester = remember { FocusRequester() }

    fun showKeyboard() {
        keyboardVisible = true
        runCatching {
            inputFocusRequester.requestFocus()
            keyboardController?.show()
        }
    }

    fun toggleKeyboard() {
        if (keyboardVisible) {
            keyboardVisible = false
            keyboardController?.hide()
        } else {
            showKeyboard()
        }
    }

    LaunchedEffect(activeSessionKey) {
        showKeyboard()
    }

    BackHandler(enabled = drawerState.isOpen) {
        scope.launch { drawerState.close() }
    }

    // Keep viewport scrolled to the active `$ ` prompt row as new output lines arrive.
    LaunchedEffect(activeSessionKey, output.size) {
        val lastItemIndex = output.size + 1 // +1 welcome banner, +1 inline prompt row
        listState.animateScrollToItem(lastItemIndex.coerceAtLeast(0))
    }

    fun interruptProcess() {
        ctrlActive = false
        altActive = false
        if (isRunning) {
            session.stop()
        } else {
            inputState = TextFieldValue("")
            historyIndex = -1
        }
    }

    fun handleControlCombo(keyChar: Char): Boolean {
        return when (keyChar.lowercaseChar()) {
            'c' -> {
                interruptProcess()
                true
            }
            'l' -> {
                ctrlActive = false
                session.clearOutput()
                true
            }
            'd' -> {
                ctrlActive = false
                if (!isRunning && inputState.text.isEmpty()) {
                    if (sessions.size > 1 && activeSessionKey != "termux-fullscreen") {
                        val fallbackKey = sessions.firstOrNull { it.contextKey != activeSessionKey }?.contextKey
                            ?: "termux-fullscreen"
                        container.terminalManager.closeSession(activeSessionKey)
                        activeSessionKey = fallbackKey
                    } else {
                        onBack()
                    }
                }
                true
            }
            'u' -> {
                ctrlActive = false
                inputState = TextFieldValue("")
                true
            }
            'a' -> {
                ctrlActive = false
                inputState = inputState.copy(selection = TextRange(0))
                true
            }
            'e' -> {
                ctrlActive = false
                inputState = inputState.copy(selection = TextRange(inputState.text.length))
                true
            }
            else -> {
                ctrlActive = false
                false
            }
        }
    }

    fun submitCommand() {
        val raw = inputState.text.trim()
        ctrlActive = false
        altActive = false
        if (raw.isEmpty() || isRunning) return

        inputState = TextFieldValue("")
        historyIndex = -1

        when (raw) {
            "clear" -> {
                session.recordCommand(raw)
                session.clearOutput()
                return
            }
            "exit" -> {
                session.recordCommand(raw)
                if (sessions.size > 1 && activeSessionKey != "termux-fullscreen") {
                    val nextKey = sessions.firstOrNull { it.contextKey != activeSessionKey }?.contextKey
                        ?: "termux-fullscreen"
                    container.terminalManager.closeSession(activeSessionKey)
                    activeSessionKey = nextKey
                } else {
                    onBack()
                }
                return
            }
        }

        val currentPromptEcho = "$promptDirLabel \$ $raw"
        scope.launch {
            session.execute(
                command = raw,
                persistWorkingDir = true,
                showExitSummary = false,
                promptEcho = currentPromptEcho
            )
        }
    }

    fun historyUp() {
        if (history.isEmpty()) return
        val nextIndex = if (historyIndex == -1) history.size - 1 else (historyIndex - 1).coerceAtLeast(0)
        historyIndex = nextIndex
        val target = history[nextIndex]
        inputState = TextFieldValue(target, TextRange(target.length))
    }

    fun historyDown() {
        if (history.isEmpty() || historyIndex == -1) return
        val nextIndex = historyIndex + 1
        if (nextIndex < history.size) {
            historyIndex = nextIndex
            val target = history[nextIndex]
            inputState = TextFieldValue(target, TextRange(target.length))
        } else {
            historyIndex = -1
            inputState = TextFieldValue("")
        }
    }

    fun moveCursor(delta: Int) {
        val currentPos = inputState.selection.end
        val nextPos = (currentPos + delta).coerceIn(0, inputState.text.length)
        inputState = inputState.copy(selection = TextRange(nextPos))
    }

    fun insertText(text: String) {
        val current = inputState.text
        val start = inputState.selection.min.coerceIn(0, current.length)
        val end = inputState.selection.max.coerceIn(0, current.length)
        val newText = current.substring(0, start) + text + current.substring(end)
        val newPos = start + text.length
        inputState = TextFieldValue(newText, TextRange(newPos))
    }

    fun performTabCompletion() {
        val completed = TerminalConsoleHelper.completeTerminalInput(
            input = inputState.text,
            cursorPos = inputState.selection.end,
            workingDir = workingDir
        )
        if (completed != null) {
            inputState = TextFieldValue(completed.text, TextRange(completed.cursor))
        } else {
            insertText("  ")
        }
    }

    fun scrollConsoleByLines(deltaLines: Int) {
        scope.launch {
            val target = (listState.firstVisibleItemIndex + deltaLines)
                .coerceIn(0, (output.size + 1).coerceAtLeast(0))
            listState.animateScrollToItem(target)
        }
    }

    fun createNewSession() {
        val key = "termux-$nextSessionNumber"
        nextSessionNumber += 1
        container.terminalManager.sessionFor(key, null, workspaceDir)
        activeSessionKey = key
        scope.launch { drawerState.close() }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            TermuxSessionsDrawerContent(
                sessions = sessions,
                activeSessionKey = activeSessionKey,
                workspaceDir = workspaceDir,
                runtimeStatus = runtimeStatus,
                installState = installState,
                onSelectSession = { key ->
                    activeSessionKey = key
                    scope.launch { drawerState.close() }
                },
                onCloseSession = { key ->
                    if (key == activeSessionKey && sessions.size > 1) {
                        activeSessionKey = sessions.first { it.contextKey != key }.contextKey
                    }
                    container.terminalManager.closeSession(key)
                },
                onNewSession = ::createNewSession,
                onToggleKeyboard = {
                    scope.launch { drawerState.close() }
                    toggleKeyboard()
                },
                onInstallDistro = { distro -> container.linuxBootstrapInstaller.install(distro) },
                onCancelInstall = { container.linuxBootstrapInstaller.cancelInstall() }
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(TermuxBg)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
        ) {
            // Minimal Termux header strip (subtle so focus stays 100% on the black terminal screen)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(TermuxBg)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = { scope.launch { drawerState.open() } },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Menu,
                        contentDescription = "Sessions Drawer",
                        tint = TermuxMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }

                val activeIndex = sessions.indexOfFirst { it.contextKey == activeSessionKey }
                    .let { if (it < 0) 1 else it + 1 }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (isRunning) TermuxGreen else TermuxCyan)
                    )
                    Text(
                        text = "[$activeIndex] ${runtimeStatus.activeShellName}",
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = TermuxMuted
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (isRunning) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = TermuxRed.copy(alpha = 0.2f),
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .clickable { interruptProcess() }
                        ) {
                            Text(
                                text = "^C",
                                style = TextStyle(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = TermuxRed
                                ),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                IconButton(
                    onClick = {
                        val pasted = clipboard.getText()?.text
                        if (!pasted.isNullOrEmpty()) {
                            insertText(pasted)
                            showKeyboard()
                        }
                    },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentPaste,
                        contentDescription = "Paste",
                        tint = TermuxMuted,
                        modifier = Modifier.size(16.dp)
                    )
                }
                IconButton(
                    onClick = {
                        val allText = output.joinToString("\n") { it.text }
                        clipboard.setText(AnnotatedString(allText))
                    },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = "Copy output",
                        tint = TermuxMuted,
                        modifier = Modifier.size(16.dp)
                    )
                }
                IconButton(
                    onClick = { session.clearOutput() },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = "Clear screen",
                        tint = TermuxMuted,
                        modifier = Modifier.size(16.dp)
                    )
                }
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = "Close Terminal",
                        tint = TermuxMuted,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }

            // Pure black console stream + inline `$ ` prompt directly inside (tap anywhere to type)
            SelectionContainer(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(TermuxBg)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { showKeyboard() }
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 10.dp),
                    contentPadding = PaddingValues(top = 6.dp, bottom = 14.dp)
                ) {
                    if (output.isEmpty()) {
                        item(key = "termux-motd") {
                            TermuxWelcomeBanner(runtimeStatus = runtimeStatus)
                        }
                    }

                    items(output, key = { it.seq }) { line ->
                        TermuxOutputLine(line = line)
                    }

                    // Live inline prompt right below the last line — identical to real Termux!
                    item(key = "inline-prompt") {
                        Row(
                            verticalAlignment = Alignment.Top,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 2.dp)
                        ) {
                            if (isRunning) {
                                Text(
                                    text = "▌ running (${state.name.lowercase()}) — tap ^C or CTRL+C",
                                    style = TextStyle(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 13.5.sp,
                                        color = TermuxGreen.copy(alpha = 0.85f)
                                    )
                                )
                            } else {
                                Text(
                                    text = "$promptDirLabel \$ ",
                                    style = TextStyle(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = TermuxGreen
                                    )
                                )
                            }
                            BasicTextField(
                                value = inputState,
                                onValueChange = { next ->
                                    if (ctrlActive && next.text.length == inputState.text.length + 1) {
                                        val typed = next.text.getOrNull(
                                            (next.selection.end - 1).coerceIn(0, next.text.lastIndex)
                                        )
                                        if (typed != null && handleControlCombo(typed)) {
                                            return@BasicTextField
                                        }
                                    }
                                    if (altActive) altActive = false
                                    inputState = next
                                    historyIndex = -1
                                },
                                singleLine = true,
                                cursorBrush = SolidColor(TermuxText),
                                textStyle = TextStyle(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 14.sp,
                                    color = if (isRunning) TermuxMuted else TermuxText
                                ),
                                keyboardOptions = KeyboardOptions(
                                    imeAction = ImeAction.Send,
                                    autoCorrectEnabled = false,
                                    capitalization = KeyboardCapitalization.None
                                ),
                                keyboardActions = KeyboardActions(
                                    onSend = { submitCommand() },
                                    onDone = { submitCommand() }
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .focusRequester(inputFocusRequester)
                            )
                        }
                    }
                }
            }

            // Authentic 2-row Termux Extra Keys bar
            TermuxExtraKeysBar(
                ctrlActive = ctrlActive,
                altActive = altActive,
                onEsc = {
                    ctrlActive = false
                    altActive = false
                    if (isRunning) interruptProcess() else inputState = TextFieldValue("")
                },
                onSlash = { insertText("/") },
                onDash = { insertText("-") },
                onHome = { inputState = inputState.copy(selection = TextRange(0)) },
                onUp = ::historyUp,
                onEnd = { inputState = inputState.copy(selection = TextRange(inputState.text.length)) },
                onPgUp = { scrollConsoleByLines(-10) },
                onTab = ::performTabCompletion,
                onCtrl = { ctrlActive = !ctrlActive },
                onAlt = { altActive = !altActive },
                onLeft = { moveCursor(-1) },
                onDown = ::historyDown,
                onRight = { moveCursor(1) },
                onPgDn = { scrollConsoleByLines(10) }
            )
        }
    }
}

@Composable
private fun TermuxWelcomeBanner(runtimeStatus: LinuxRuntimeStatus) {
    val motd = remember(runtimeStatus) {
        buildAnnotatedString {
            withStyle(SpanStyle(color = TermuxText, fontWeight = FontWeight.SemiBold)) {
                append("Welcome to Termux!\n\n")
            }
            withStyle(SpanStyle(color = TermuxMuted)) {
                append("Runtime:    ${runtimeStatus.activeShellName}\n")
                append("Arch:       ${LinuxEnvironment.cpuArch()}\n\n")
                append("Working with packages:\n")
                append(" * Search:  ")
            }
            withStyle(SpanStyle(color = TermuxCyan)) { append("pkg search <query>\n") }
            withStyle(SpanStyle(color = TermuxMuted)) { append(" * Install: ") }
            withStyle(SpanStyle(color = TermuxCyan)) { append("pkg install <package>\n") }
            withStyle(SpanStyle(color = TermuxMuted)) { append(" * Upgrade: ") }
            withStyle(SpanStyle(color = TermuxCyan)) { append("pkg upgrade\n") }
        }
    }
    Text(
        text = motd,
        style = TextStyle(
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp,
            lineHeight = 18.sp
        ),
        modifier = Modifier.padding(bottom = 8.dp)
    )
}

@Composable
private fun TermuxOutputLine(line: TerminalLine) {
    val isPrompt = line.stream == TerminalLine.Stream.SYSTEM && line.text.contains(" $ ")
    val baseColor = when (line.stream) {
        TerminalLine.Stream.STDOUT -> TermuxText
        TerminalLine.Stream.STDERR -> TermuxRed
        TerminalLine.Stream.SYSTEM -> if (isPrompt) TermuxGreen else TermuxMuted
    }
    val annotated = remember(line.seq, line.text, baseColor) {
        TerminalConsoleHelper.parseAnsiToAnnotatedString(line.text, baseColor)
    }
    Text(
        text = annotated,
        style = TextStyle(
            fontFamily = FontFamily.Monospace,
            fontSize = 13.5.sp,
            lineHeight = 18.sp
        ),
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun TermuxExtraKeysBar(
    ctrlActive: Boolean,
    altActive: Boolean,
    onEsc: () -> Unit,
    onSlash: () -> Unit,
    onDash: () -> Unit,
    onHome: () -> Unit,
    onUp: () -> Unit,
    onEnd: () -> Unit,
    onPgUp: () -> Unit,
    onTab: () -> Unit,
    onCtrl: () -> Unit,
    onAlt: () -> Unit,
    onLeft: () -> Unit,
    onDown: () -> Unit,
    onRight: () -> Unit,
    onPgDn: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(TermuxKeyBarBg)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        HorizontalDivider(color = TermuxDivider, thickness = 0.7.dp)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            TermuxExtraKey("ESC", onEsc, Modifier.weight(1f))
            TermuxExtraKey("/", onSlash, Modifier.weight(1f))
            TermuxExtraKey("-", onDash, Modifier.weight(1f))
            TermuxExtraKey("HOME", onHome, Modifier.weight(1f))
            TermuxExtraKey("↑", onUp, Modifier.weight(1f))
            TermuxExtraKey("END", onEnd, Modifier.weight(1f))
            TermuxExtraKey("PGUP", onPgUp, Modifier.weight(1f))
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            TermuxExtraKey("TAB", onTab, Modifier.weight(1f))
            TermuxExtraKey("CTRL", onCtrl, Modifier.weight(1f), active = ctrlActive)
            TermuxExtraKey("ALT", onAlt, Modifier.weight(1f), active = altActive)
            TermuxExtraKey("←", onLeft, Modifier.weight(1f))
            TermuxExtraKey("↓", onDown, Modifier.weight(1f))
            TermuxExtraKey("→", onRight, Modifier.weight(1f))
            TermuxExtraKey("PGDN", onPgDn, Modifier.weight(1f))
        }
    }
}

@Composable
private fun TermuxExtraKey(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false
) {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = if (active) TermuxGreen.copy(alpha = 0.22f) else TermuxKeySurface,
        border = if (active) BorderStroke(1.dp, TermuxGreen) else null,
        modifier = modifier
            .height(34.dp)
            .clip(RoundedCornerShape(4.dp))
            .clickable(onClick = onClick)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    color = if (active) TermuxGreen else TermuxText
                ),
                maxLines = 1
            )
        }
    }
}

@Composable
private fun TermuxSessionsDrawerContent(
    sessions: List<TerminalSession>,
    activeSessionKey: String,
    workspaceDir: java.io.File,
    runtimeStatus: LinuxRuntimeStatus,
    installState: LinuxInstallState,
    onSelectSession: (String) -> Unit,
    onCloseSession: (String) -> Unit,
    onNewSession: () -> Unit,
    onToggleKeyboard: () -> Unit,
    onInstallDistro: (LinuxDistro) -> Unit,
    onCancelInstall: () -> Unit
) {
    ModalDrawerSheet(
        drawerContainerColor = TermuxDrawerBg,
        drawerContentColor = TermuxText,
        modifier = Modifier.width(280.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.md, vertical = Spacing.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Terminal,
                    contentDescription = null,
                    tint = TermuxGreen,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "Termux Sessions",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        color = TermuxText
                    )
                )
            }
            HorizontalDivider(color = TermuxDivider)

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 6.dp)
            ) {
                items(sessions.indices.toList(), key = { sessions[it].contextKey }) { index ->
                    val s = sessions[index]
                    val isActive = s.contextKey == activeSessionKey
                    val dir by s.workingDirFlow.collectAsStateWithLifecycle()
                    val dirLabel = TerminalConsoleHelper.formatTermuxPromptDir(dir, workspaceDir)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (isActive) Color(0xFF1F2937) else Color.Transparent)
                            .clickable { onSelectSession(s.contextKey) }
                            .padding(horizontal = Spacing.md, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "[${index + 1}]",
                            style = TextStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (isActive) TermuxGreen else TermuxMuted
                            )
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = dirLabel,
                                style = TextStyle(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 14.sp,
                                    color = TermuxText,
                                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = s.state.collectAsStateWithLifecycle().value.name.lowercase(),
                                style = TextStyle(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = TermuxMuted
                                )
                            )
                        }
                        if (sessions.size > 1) {
                            IconButton(
                                onClick = { onCloseSession(s.contextKey) },
                                modifier = Modifier.size(30.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = "Close session",
                                    tint = TermuxMuted,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }

                // Compact quick-setup block if PRoot Termux / Alpine isn't installed yet
                if (runtimeStatus.installedDistros.isEmpty() || installState !is LinuxInstallState.Idle) {
                    item(key = "distro-setup") {
                        HorizontalDivider(
                            color = TermuxDivider,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                        DrawerDistroQuickSetup(
                            installState = installState,
                            onInstall = onInstallDistro,
                            onCancel = onCancelInstall
                        )
                    }
                }
            }

            HorizontalDivider(color = TermuxDivider)

            // Classic Termux bottom drawer action bar: KEYBOARD | NEW SESSION
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(onClick = onToggleKeyboard),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Keyboard,
                        contentDescription = null,
                        tint = TermuxText,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "KEYBOARD",
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = TermuxText
                        )
                    )
                }
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(TermuxDivider)
                )
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(onClick = onNewSession),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = null,
                        tint = TermuxGreen,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "NEW SESSION",
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = TermuxGreen
                        )
                    )
                }
            }
        }
    }
}

@Composable
private fun DrawerDistroQuickSetup(
    installState: LinuxInstallState,
    onInstall: (LinuxDistro) -> Unit,
    onCancel: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.md, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "INSTALL REAL PACKAGE MANAGER",
            style = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = TermuxMuted
            )
        )
        when (installState) {
            is LinuxInstallState.Downloading -> {
                Text(
                    text = "Downloading ${installState.distro.displayName} (${installState.percent}%)",
                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TermuxCyan)
                )
                LinearProgressIndicator(
                    progress = { (installState.percent / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                    color = TermuxGreen
                )
                Text(
                    text = "Cancel",
                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TermuxRed),
                    modifier = Modifier.clickable(onClick = onCancel)
                )
            }
            is LinuxInstallState.Extracting -> {
                Text(
                    text = installState.message,
                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TermuxCyan)
                )
                LinearProgressIndicator(
                    progress = { (installState.percent / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                    color = TermuxGreen
                )
            }
            is LinuxInstallState.Verifying -> {
                Text(
                    text = "Verifying ${installState.distro.displayName}…",
                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TermuxGreen)
                )
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = TermuxGreen)
            }
            is LinuxInstallState.InstallingTools -> {
                Text(
                    text = installState.message,
                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = TermuxCyan),
                    maxLines = 2
                )
                LinearProgressIndicator(
                    progress = { (installState.percent / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                    color = TermuxGreen
                )
            }
            is LinuxInstallState.Error -> {
                Text(
                    text = installState.message,
                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = TermuxRed)
                )
                DistroInstallButtons(onInstall)
            }
            is LinuxInstallState.Idle,
            is LinuxInstallState.Completed -> DistroInstallButtons(onInstall)
        }
    }
}

@Composable
private fun DistroInstallButtons(onInstall: (LinuxDistro) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        LinuxDistro.entries.forEach { distro ->
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = TermuxKeySurface,
                border = BorderStroke(1.dp, TermuxDivider),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onInstall(distro) }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Download,
                        contentDescription = null,
                        tint = TermuxCyan,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = distro.displayName,
                            style = TextStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = TermuxText
                            )
                        )
                        Text(
                            text = "${distro.subtitle} (${distro.approxSizeLabel})",
                            style = TextStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = TermuxMuted
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
