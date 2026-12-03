package com.neuron.ai.ui.terminal

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Tab
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.neuron.ai.data.terminal.LinuxEnvironment
import com.neuron.ai.data.terminal.TerminalLine
import com.neuron.ai.data.terminal.TerminalSession
import com.neuron.ai.data.terminal.TerminalState
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.components.screenContentEntrance
import com.neuron.ai.ui.theme.MinTouchTarget
import com.neuron.ai.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val TerminalBg = Color(0xFF0C0D0E)
private val TerminalSurface = Color(0xFF14171A)
private val TerminalBorder = Color(0xFF22272E)
private val TerminalGreen = Color(0xFF10B981)
private val TerminalCyan = Color(0xFF38BDF8)
private val TerminalYellow = Color(0xFFFBBF24)
private val TerminalRed = Color(0xFFF87171)
private val TerminalText = Color(0xFFE5E7EB)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalScreen(
    container: AppContainer,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    var showSessionsDrawer by rememberSaveable { mutableStateOf(false) }
    val sessions by container.terminalManager.activeSessions.collectAsStateWithLifecycle()
    var activeSessionKey by rememberSaveable { mutableStateOf("termux-fullscreen") }
    var nextSessionNumber by rememberSaveable { mutableIntStateOf(2) }
    var ctrlActive by remember { mutableStateOf(false) }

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

    var inputState by remember(activeSessionKey) { mutableStateOf(TextFieldValue("")) }
    var historyIndex by remember(activeSessionKey) { mutableIntStateOf(-1) }
    val history = remember(session, output.size) { session.historySnapshot() }

    val listState = rememberLazyListState()
    val inputFocusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    fun focusCommandBar() {
        runCatching {
            inputFocusRequester.requestFocus()
            keyboardController?.show()
        }
    }

    LaunchedEffect(activeSessionKey) {
        kotlinx.coroutines.delay(140)
        focusCommandBar()
    }

    BackHandler(enabled = showSessionsDrawer) {
        showSessionsDrawer = false
    }

    // Auto-scroll when new output arrives
    LaunchedEffect(activeSessionKey, output.size) {
        if (output.isNotEmpty()) {
            listState.animateScrollToItem(output.size - 1)
        }
    }

    fun submitCommand() {
        val cmd = inputState.text.trim()
        if (cmd.isNotEmpty() && !isRunning) {
            inputState = TextFieldValue("")
            historyIndex = -1
            ctrlActive = false
            scope.launch {
                session.execute(cmd)
            }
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

    fun createNewSession() {
        val key = "termux-$nextSessionNumber"
        nextSessionNumber += 1
        container.terminalManager.sessionFor(key, null, workspaceDir)
        activeSessionKey = key
        showSessionsDrawer = false
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(TerminalBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        Column(
            modifier = Modifier.fillMaxSize()
        ) {
            // Header TopAppBar
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = if (isRunning) TerminalYellow else TerminalGreen,
                            modifier = Modifier.size(10.dp)
                        ) {}

                        Column {
                            Text(
                                text = runtimeStatus.activeShellName,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = FontFamily.Monospace
                                ),
                                color = TerminalText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = workingDir.path.replace(context.filesDir.path, "~"),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace
                                ),
                                color = TerminalCyan,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "Back",
                            tint = TerminalText
                        )
                    }
                },
                actions = {
                    if (isRunning) {
                        IconButton(onClick = { session.stop() }) {
                            Icon(
                                imageVector = Icons.Outlined.Stop,
                                contentDescription = "Interrupt (^C)",
                                tint = TerminalRed
                            )
                        }
                    }

                    IconButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(output.joinToString("\n") { it.text }))
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ContentCopy,
                            contentDescription = "Copy output",
                            tint = TerminalText.copy(alpha = 0.7f)
                        )
                    }

                    IconButton(onClick = { session.clearOutput() }) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = "Clear",
                            tint = TerminalText.copy(alpha = 0.7f)
                        )
                    }

                    IconButton(onClick = { showSessionsDrawer = true }) {
                        Icon(
                            imageVector = Icons.Outlined.Tab,
                            contentDescription = "Sessions",
                            tint = TerminalText
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = TerminalSurface
                )
            )

            // Terminal Console Output Stream
            SelectionContainer(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = Spacing.md, vertical = Spacing.xs)
                        .screenContentEntrance(),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (output.isEmpty()) {
                        item(key = "empty-banner") {
                            Column(
                                modifier = Modifier.padding(vertical = Spacing.md),
                                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                            ) {
                                Text(
                                    text = "Neuron Shell [${runtimeStatus.activeShellName}]",
                                    style = TextStyle(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (session.isRealTermux) TerminalGreen else TerminalYellow
                                    )
                                )
                                val missingTermux = com.neuron.ai.data.terminal.LinuxDistro.TERMUX !in runtimeStatus.installedDistros
                                val missingAlpine = com.neuron.ai.data.terminal.LinuxDistro.ALPINE !in runtimeStatus.installedDistros
                                if ((missingTermux || missingAlpine) && runtimeStatus.hasProot) {
                                    Text(
                                        text = if (runtimeStatus.installedDistros.isEmpty()) {
                                            "Install a Linux rootfs for full pkg / apt / apk package support:"
                                        } else {
                                            "Optional additional rootfs:"
                                        },
                                        style = TextStyle(
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 12.sp,
                                            color = TerminalText.copy(alpha = 0.72f)
                                        )
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (missingTermux) {
                                            FilledTonalButton(
                                                onClick = {
                                                    container.linuxBootstrapInstaller.install(
                                                        com.neuron.ai.data.terminal.LinuxDistro.TERMUX
                                                    )
                                                },
                                                colors = ButtonDefaults.filledTonalButtonColors(
                                                    containerColor = TerminalGreen.copy(alpha = 0.18f),
                                                    contentColor = TerminalGreen
                                                ),
                                                shape = RoundedCornerShape(8.dp)
                                            ) {
                                                Text("Install Termux (~30MB)", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                                            }
                                        }
                                        if (missingAlpine) {
                                            FilledTonalButton(
                                                onClick = {
                                                    container.linuxBootstrapInstaller.install(
                                                        com.neuron.ai.data.terminal.LinuxDistro.ALPINE
                                                    )
                                                },
                                                colors = ButtonDefaults.filledTonalButtonColors(
                                                    containerColor = TerminalCyan.copy(alpha = 0.18f),
                                                    contentColor = TerminalCyan
                                                ),
                                                shape = RoundedCornerShape(8.dp)
                                            ) {
                                                Text("Install Alpine (~3MB)", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                                            }
                                        }
                                    }
                                }
                                Text(
                                    text = "Quick commands (tap to run):",
                                    style = TextStyle(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        color = TerminalText.copy(alpha = 0.6f)
                                    )
                                )
                                val starters = when (runtimeStatus.activeMode) {
                                    com.neuron.ai.data.terminal.LinuxEnvironment.ShellMode.INBUILT_PROOT_TERMUX,
                                    com.neuron.ai.data.terminal.LinuxEnvironment.ShellMode.SYSTEM_TERMUX_APP ->
                                        listOf("uname -a", "ls -la", "bash --version | head -n1", "pkg update", "which apt python3")
                                    com.neuron.ai.data.terminal.LinuxEnvironment.ShellMode.INBUILT_PROOT_ALPINE ->
                                        listOf("cat /etc/alpine-release", "ls -la", "uname -a", "apk update", "which sh apk")
                                    else -> listOf("uname -a", "ls -la", "pwd", "id")
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    starters.forEach { sampleCmd ->
                                        AccessoryKey(
                                            label = "$ $sampleCmd",
                                            color = TerminalCyan
                                        ) {
                                            if (!isRunning) {
                                                scope.launch { session.execute(sampleCmd) }
                                            } else {
                                                inputState = TextFieldValue(sampleCmd, TextRange(sampleCmd.length))
                                            }
                                        }
                                    }
                                }
                                when (val st = installState) {
                                    is com.neuron.ai.data.terminal.LinuxInstallState.Downloading -> {
                                        Text(
                                            text = "Downloading ${st.distro.displayName}… ${st.percent}%",
                                            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TerminalCyan)
                                        )
                                    }
                                    is com.neuron.ai.data.terminal.LinuxInstallState.Extracting -> {
                                        Text(
                                            text = "${st.message} ${st.percent}%",
                                            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TerminalCyan)
                                        )
                                    }
                                    is com.neuron.ai.data.terminal.LinuxInstallState.Verifying -> {
                                        Text(
                                            text = "Verifying ${st.distro.displayName}…",
                                            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TerminalYellow)
                                        )
                                    }
                                    is com.neuron.ai.data.terminal.LinuxInstallState.Completed -> {
                                        Text(
                                            text = "Installed: ${st.verificationOutput}",
                                            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TerminalGreen)
                                        )
                                    }
                                    is com.neuron.ai.data.terminal.LinuxInstallState.Error -> {
                                        Text(
                                            text = "Install error: ${st.message}",
                                            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TerminalRed)
                                        )
                                    }
                                    com.neuron.ai.data.terminal.LinuxInstallState.Idle -> Unit
                                }
                            }
                        }
                    }

                    items(output, key = { "${it.seq}-${it.atEpochMs}" }) { line ->
                        val color = when {
                            line.stream == TerminalLine.Stream.STDERR -> TerminalRed
                            line.text.startsWith("$ ") -> TerminalCyan
                            line.text.startsWith("^C") -> TerminalYellow
                            line.stream == TerminalLine.Stream.SYSTEM -> TerminalGreen
                            else -> TerminalText
                        }

                        Text(
                            text = line.text,
                            style = TextStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                                color = color
                            )
                        )
                    }
                }
            }

            // Virtual Accessory Keys Toolbar (Termux Extra Keys)
            Surface(
                color = TerminalSurface,
                modifier = Modifier.fillMaxWidth(),
                border = BorderStroke(1.dp, TerminalBorder)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AccessoryKey(label = "ESC") {
                        ctrlActive = false
                        inputState = TextFieldValue("")
                    }
                    AccessoryKey(label = "TAB") { insertText("    ") }
                    AccessoryKey(
                        label = "CTRL",
                        color = if (ctrlActive) TerminalGreen else TerminalCyan,
                        selected = ctrlActive
                    ) { ctrlActive = !ctrlActive }
                    AccessoryKey(label = "CTRL-C", color = TerminalRed) {
                        ctrlActive = false
                        session.stop()
                    }
                    AccessoryKey(label = "↑", color = TerminalCyan) { historyUp() }
                    AccessoryKey(label = "↓", color = TerminalCyan) { historyDown() }
                    AccessoryKey(label = "←", color = TerminalCyan) { moveCursor(-1) }
                    AccessoryKey(label = "→", color = TerminalCyan) { moveCursor(1) }
                    AccessoryKey(label = "clear") { session.clearOutput() }
                    AccessoryKey(label = "/") { insertText("/") }
                    AccessoryKey(label = "-") { insertText("-") }
                    AccessoryKey(label = "~") { insertText("~") }
                    AccessoryKey(label = "|") { insertText("|") }
                    AccessoryKey(label = "&") { insertText("&") }
                    AccessoryKey(label = ";") { insertText(";") }
                    AccessoryKey(label = ">") { insertText(">") }
                    AccessoryKey(label = "..") { insertText("..") }
                    AccessoryKey(label = "&&") { insertText(" && ") }
                    AccessoryKey(label = "||") { insertText(" || ") }
                }
            }

            // Command Prompt Row
            Surface(
                color = TerminalSurface,
                border = BorderStroke(1.dp, TerminalGreen.copy(alpha = 0.32f)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.sm, vertical = 6.dp)
                    .clickable { focusCommandBar() }
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(horizontal = Spacing.md, vertical = 4.dp)
                ) {
                    Text(
                        text = "$ ",
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            color = TerminalGreen
                        )
                    )

                    Box(
                        contentAlignment = Alignment.CenterStart,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 38.dp)
                            .padding(horizontal = 4.dp)
                    ) {
                        if (inputState.text.isEmpty()) {
                            Text(
                                text = "Type command (ls, pwd, pkg, apk, python3)…",
                                style = TextStyle(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 13.sp,
                                    color = TerminalText.copy(alpha = 0.38f)
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        BasicTextField(
                            value = inputState,
                            onValueChange = { updated ->
                                if (ctrlActive && updated.text.length > inputState.text.length) {
                                    val added = updated.text.lastOrNull()?.lowercaseChar()
                                    ctrlActive = false
                                    when (added) {
                                        'c' -> session.stop()
                                        'l' -> session.clearOutput()
                                        'u' -> inputState = TextFieldValue("")
                                        else -> inputState = updated
                                    }
                                } else {
                                    inputState = updated
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(inputFocusRequester),
                            textStyle = TextStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 14.sp,
                                color = TerminalText
                            ),
                            cursorBrush = SolidColor(TerminalGreen),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                imeAction = ImeAction.Send,
                                autoCorrectEnabled = false
                            ),
                            keyboardActions = KeyboardActions(
                                onSend = { submitCommand() },
                                onDone = { submitCommand() }
                            )
                        )
                    }

                    if (isRunning) {
                        IconButton(
                            onClick = { session.stop() },
                            modifier = Modifier.size(MinTouchTarget)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Stop,
                                contentDescription = "Stop",
                                tint = TerminalRed,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    } else {
                        IconButton(
                            onClick = { submitCommand() },
                            enabled = inputState.text.isNotBlank(),
                            modifier = Modifier.size(MinTouchTarget)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.Send,
                                contentDescription = "Run",
                                tint = if (inputState.text.isNotBlank()) TerminalGreen else TerminalText.copy(alpha = 0.3f),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }

        // Sessions Drawer Overlay
        AnimatedVisibility(
            visible = showSessionsDrawer,
            enter = fadeIn(tween(200)),
            exit = fadeOut(tween(150)),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { showSessionsDrawer = false }
            ) {
                Surface(
                    color = TerminalSurface,
                    border = BorderStroke(1.dp, TerminalBorder),
                    modifier = Modifier
                        .width(290.dp)
                        .fillMaxHeight()
                        .align(Alignment.CenterEnd)
                        .animateEnterExit(
                            enter = slideInHorizontally(tween(260, easing = FastOutSlowInEasing)) { it },
                            exit = slideOutHorizontally(tween(200, easing = FastOutSlowInEasing)) { it }
                        )
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { /* consume clicks inside drawer */ }
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .navigationBarsPadding()
                    ) {
                        // Drawer Header
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Sessions",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = FontFamily.Monospace
                                ),
                                color = TerminalText
                            )
                            IconButton(onClick = { showSessionsDrawer = false }) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = "Close",
                                    tint = TerminalText
                                )
                            }
                        }
                        HorizontalDivider(color = TerminalBorder, thickness = 1.dp)

                        // Sessions List
                        LazyColumn(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(Spacing.md),
                            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                        ) {
                            items(sessions, key = { it.contextKey }) { sessionInfo ->
                                val isActive = sessionInfo.contextKey == activeSessionKey
                                val sessionTitle = when {
                                    sessionInfo.contextKey == "termux-fullscreen" -> "Main Session"
                                    sessionInfo.contextKey.startsWith("termux-") ->
                                        "Session ${sessionInfo.contextKey.removePrefix("termux-")}"
                                    else -> sessionInfo.contextKey
                                }

                                val subtitle = when {
                                    sessionInfo.workspaceId != null -> "Workspace: ${sessionInfo.workspaceId}"
                                    isActive -> "Current"
                                    else -> sessionInfo.state.value.name.lowercase()
                                }

                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable {
                                            activeSessionKey = sessionInfo.contextKey
                                            showSessionsDrawer = false
                                        },
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (isActive) TerminalGreen.copy(alpha = 0.14f) else TerminalBg,
                                    border = if (isActive) {
                                        BorderStroke(1.5.dp, TerminalGreen)
                                    } else {
                                        BorderStroke(1.dp, TerminalBorder)
                                    }
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Outlined.Terminal,
                                                    contentDescription = null,
                                                    tint = if (isActive) TerminalGreen else TerminalCyan,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                                Text(
                                                    text = sessionTitle,
                                                    style = MaterialTheme.typography.bodyMedium.copy(
                                                        fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                                                        fontFamily = FontFamily.Monospace
                                                    ),
                                                    color = TerminalText,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false)
                                                )
                                                if (isActive) {
                                                    Icon(
                                                        imageVector = Icons.Outlined.Check,
                                                        contentDescription = "Active",
                                                        tint = TerminalGreen,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            }
                                            if (subtitle.isNotBlank()) {
                                                Text(
                                                    text = subtitle,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = TerminalText.copy(alpha = 0.6f),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                        if (!isActive) {
                                            IconButton(
                                                onClick = {
                                                    container.terminalManager.closeSession(sessionInfo.contextKey)
                                                }
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Outlined.Close,
                                                    contentDescription = "Close session",
                                                    tint = TerminalText.copy(alpha = 0.65f),
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        HorizontalDivider(color = TerminalBorder, thickness = 1.dp)

                        FilledTonalButton(
                            onClick = { createNewSession() },
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = TerminalGreen.copy(alpha = 0.18f),
                                contentColor = TerminalGreen
                            ),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(Spacing.md)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Add,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(Spacing.sm))
                            Text(
                                text = "New Session",
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AccessoryKey(
    label: String,
    color: Color = TerminalText,
    selected: Boolean = false,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (selected) color.copy(alpha = 0.18f) else TerminalBg,
        border = BorderStroke(1.dp, if (selected) color else TerminalBorder),
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 11.sp,
                    color = color
                )
            )
        }
    }
}
