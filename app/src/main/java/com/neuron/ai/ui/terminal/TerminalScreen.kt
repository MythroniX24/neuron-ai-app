package com.neuron.ai.ui.terminal

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Tab
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.neuron.ai.data.terminal.TerminalLine
import com.neuron.ai.data.terminal.TerminalManager
import com.neuron.ai.data.terminal.TerminalSession
import com.neuron.ai.data.terminal.TerminalState
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.theme.Spacing
import kotlinx.coroutines.launch
import java.io.File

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

    // Session management state
    var showSessionsDrawer by remember { mutableStateOf(false) }
    val sessions = container.terminalManager.activeSessions.collectAsStateWithLifecycle()
    var activeSessionId by remember { mutableStateOf("termux-fullscreen") }

    val session: TerminalSession = remember {
        val workspaceDir = com.neuron.ai.data.terminal.LinuxEnvironment.getWorkspaceDir(context)
        com.neuron.ai.data.terminal.LinuxEnvironment.initialize(context)
        container.terminalManager.sessionFor(activeSessionId, null, 
            com.neuron.ai.data.terminal.LinuxEnvironment.getWorkspaceDir(context))
    }

    val output by session.output.collectAsStateWithLifecycle()
    val state by session.state.collectAsStateWithLifecycle()
    val workingDir by session.workingDirFlow.collectAsStateWithLifecycle()
    val lastExit by session.lastExitCode.collectAsStateWithLifecycle()
    val isRunning = state == TerminalState.RUNNING

    var inputState by remember { mutableStateOf(TextFieldValue("")) }
    var historyIndex by remember { mutableIntStateOf(-1) }
    val history = remember(output) { session.historySnapshot() }

    val listState = rememberLazyListState()

    // Update session when activeSessionId changes
    LaunchedEffect(activeSessionId) {
        val workspaceDir = com.neuron.ai.data.terminal.LinuxEnvironment.getWorkspaceDir(context)
        val newSession = container.terminalManager.sessionFor(activeSessionId, null,
            com.neuron.ai.data.terminal.LinuxEnvironment.getWorkspaceDir(context))
        // Session reference will be updated by the remember block above
    }

    // Auto-scroll when new output arrives
    LaunchedEffect(output.size) {
        if (output.isNotEmpty()) {
            listState.animateScrollToItem(output.size - 1)
        }
    }

    fun submitCommand() {
        val cmd = inputState.text.trim()
        if (cmd.isNotEmpty() && !isRunning) {
            inputState = TextFieldValue("")
            historyIndex = -1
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
        inputState = TextFieldValue(target, androidx.compose.ui.text.TextRange(target.length))
    }

    fun historyDown() {
        if (history.isEmpty() || historyIndex == -1) return
        val nextIndex = historyIndex + 1
        if (nextIndex < history.size) {
            historyIndex = nextIndex
            val target = history[nextIndex]
            inputState = TextFieldValue(target, androidx.compose.ui.text.TextRange(target.length))
        } else {
            historyIndex = -1
            inputState = TextFieldValue("")
        }
    }

    fun insertText(text: String) {
        val current = inputState.text
        val selection = inputState.selection
        val newText = current.substring(0, selection.start) + text + current.substring(selection.end)
        val newPos = selection.start + text.length
        inputState = TextFieldValue(newText, androidx.compose.ui.text.TextRange(newPos))
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(TerminalBg)
            .statusBarsPadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .navigationBarsPadding()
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
                                text = "Neuron Termux Shell",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = FontFamily.Monospace
                                ),
                                color = TerminalText
                            )
                            Text(
                                text = workingDir.path.replace(context.filesDir.path, "~"),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace
                                ),
                                color = TerminalCyan,
                                maxLines = 1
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
                            imageVector = Icons.Outlined.Add,
                            contentDescription = "New session",
                            tint = TerminalText
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = TerminalSurface
                )
            )

            // Terminal Console Output Stream
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.md, vertical = Spacing.xs),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                if (output.isEmpty()) {
        item {
            Column(modifier = Modifier.padding(vertical = Spacing.lg)) {
                if (!session.isRealTermux) {
                    Text(
                        text = "⚠ Linux / Termux Environment Not Installed",
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = TerminalRed
                        )
                    )
                    Spacer(Modifier.height(Spacing.sm))
                    Text(
                        text = "The in-built Linux/Termux shell could not be found on this device.\n" +
                            "Only the Android system shell is available as a fallback.\n\n" +
                            "To get the full Termux experience:\n" +
                            "1. Install Termux from F-Droid or GitHub\n" +
                            "2. Open the app once to initialize\n" +
                            "3. Return here — Neuron will detect it automatically\n\n" +
                            "Or use Settings → Storage Access to configure.",
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            color = TerminalText.copy(alpha = 0.7f)
                        )
                    )
                } else {
                    Text(
                        text = "Neuron Linux & Termux Environment [${session.shellInfo.name}]",
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = TerminalGreen
                        )
                    )
                    Text(
                        text = "Type commands below or use virtual accessory keys. Run 'help' or explore files in workspace.",
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            color = TerminalText.copy(alpha = 0.6f)
                        )
                    )
                }
            }
        }
    }

                items(output) { line ->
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

            // Virtual Accessory Keys Toolbar (Termux Extra Keys)
            Surface(
                color = TerminalSurface,
                modifier = Modifier.fillMaxWidth(),
                border = androidx.compose.foundation.BorderStroke(1.dp, TerminalBorder)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Row 1: ESC, TAB, CTRL, ALT, arrow keys, CTRL-C
                    AccessoryKey(label = "ESC") { inputState = TextFieldValue("") }
                    AccessoryKey(label = "TAB") { insertText("    ") }
                    AccessoryKey(label = "CTRL", color = TerminalCyan) { /* TODO: Ctrl modifier */ }
                    AccessoryKey(label = "ALT", color = TerminalCyan) { /* TODO: Alt modifier */ }
                    AccessoryKey(label = "CTRL-C", color = TerminalRed) { session.stop() }
                    AccessoryKey(label = "↑", color = TerminalCyan) { historyUp() }
                    AccessoryKey(label = "↓", color = TerminalCyan) { historyDown() }
                    AccessoryKey(label = "←", color = TerminalCyan) { /* TODO: Left arrow */ }
                    AccessoryKey(label = "→", color = TerminalCyan) { /* TODO: Right arrow */ }

                    // Row 2: Special chars and commands
                    AccessoryKey(label = "ESC") { inputState = TextFieldValue("") }
                    AccessoryKey(label = "TAB") { insertText("    ") }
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
                color = TerminalBg,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.md, vertical = Spacing.sm)
                ) {
                    Text(
                        text = "neuron:~$ ",
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            color = TerminalGreen
                        )
                    )

                    BasicTextField(
                        value = inputState,
                        onValueChange = { inputState = it },
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 4.dp),
                        textStyle = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            color = TerminalText
                        ),
                        cursorBrush = SolidColor(TerminalGreen),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            imeAction = ImeAction.Send,
                            autoCorrectEnabled = false
                        ),
                        keyboardActions = KeyboardActions(
                            onSend = { submitCommand() }
                        )
                    )

                    IconButton(
                        onClick = { submitCommand() },
                        enabled = inputState.text.isNotBlank() && !isRunning,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.Send,
                            contentDescription = "Run",
                            tint = if (inputState.text.isNotBlank() && !isRunning) TerminalGreen else TerminalText.copy(alpha = 0.3f),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
}

// Sessions Drawer
AnimatedVisibility(
    visible = showSessionsDrawer,
    enter = fadeIn(tween(200)) + slideInHorizontally(tween(300, easing = FastOutSlowInEasing)) { it / 2 },
    exit = fadeOut(tween(150)) + slideOutHorizontally(tween(200, easing = FastOutSlowInEasing)) { -it / 2 }
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.5f))
            .clickable { showSessionsDrawer = false }
    ) {
        AnimatedVisibility(
            visible = showSessionsDrawer,
            enter = slideInHorizontally(tween(300, easing = FastOutSlowInEasing)) { -it / 4 } + fadeIn(tween(200)),
            exit = slideOutHorizontally(tween(200, easing = FastOutSlowInEasing)) { it / 4 } + fadeOut(tween(150))
        ) {
            Box(
                modifier = Modifier
                    .width(280.dp)
                    .fillMaxHeight()
                    .background(TerminalSurface)
                    .align(Alignment.CenterRight)
                    .padding(bottom = 56.dp)
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    // Drawer Header
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.md, vertical = Spacing.md)
                            .background(TerminalSurface)
                            .border(bottom = BorderStroke(1.dp, TerminalBorder))
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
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
                    }
                }

                    // Sessions List
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(Spacing.md),
                        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                    ) {
                        items(sessions) { sessionInfo ->
                            val isActive = sessionInfo.id == activeSessionId
                            val isCurrent = sessionInfo.id == session.id
                            
                            val sessionTitle = when {
                                sessionInfo.id == "termux-fullscreen" -> "Main Session"
                                sessionInfo.id.startsWith("termux-") -> "Session ${sessionInfo.id.removePrefix("termux-")}"
                                else -> sessionInfo.id
                            }

                            val subtitle = when {
                                sessionInfo.workspaceId != null -> "Workspace: ${sessionInfo.workspaceId}"
                                isCurrent -> "Current"
                                else -> ""
                            }

                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { 
                                        activeSessionId = sessionInfo.id
                                        showSessionsDrawer = false
                                    }
                                    .padding(Spacing.md),
                                shape = RoundedCornerShape(12.dp),
                                color = if (isActive) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                border = if (isActive) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else BorderStroke(1.dp, TerminalBorder),
                                tonalElevation = if (isActive) 4.dp else 1.dp
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = Spacing.sm),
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
                                                tint = if (isActive) MaterialTheme.colorScheme.onPrimaryContainer else TerminalCyan,
                                                modifier = Modifier.size(20.dp)
                                            )
                                            Text(
                                                text = sessionTitle,
                                                style = MaterialTheme.typography.bodyMedium.copy(
                                                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                                                    fontFamily = FontFamily.Monospace
                                                ),
                                                color = if (isActive) MaterialTheme.colorScheme.onPrimaryContainer else TerminalText
                                            )
                                            if (isActive) {
                                                Icon(
                                                    imageVector = Icons.Outlined.Check,
                                                    contentDescription = "Active",
                                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }
                                        if (subtitle.isNotBlank()) {
                                            Text(
                                                text = subtitle,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = TerminalText.copy(alpha = 0.6f)
                                            )
                                        }
                                    }
                                    if (!isActive) {
                                        IconButton(onClick = { 
                                            container.terminalManager.closeSession(sessionInfo.id)
                                        }) {
                                            Icon(
                                                imageVector = Icons.Outlined.Close,
                                                contentDescription = "Close session",
                                                tint = TerminalText.copy(alpha = 0.6f),
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
    label: String,
    color: Color = TerminalText,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = TerminalBg,
        border = androidx.compose.foundation.BorderStroke(1.dp, TerminalBorder),
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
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
