package com.neuron.ai.ui.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material.icons.outlined.Refresh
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
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.neuron.ai.data.terminal.LinuxDistro
import com.neuron.ai.data.terminal.LinuxEnvironment
import com.neuron.ai.data.terminal.LinuxInstallState
import com.neuron.ai.data.terminal.LinuxRuntimeStatus
import com.neuron.ai.data.terminal.TerminalManager
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.theme.Spacing
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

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
 * 200% Real Termux Android terminal powered by official `com.termux.view.TerminalView`,
 * `com.termux.terminal.TerminalEmulator`, and `libtermux.so` POSIX PTY running an
 * interactive login shell (`/data/data/com.neuron.ai/files/usr/bin/login` -> `bash -l`)
 * with full VT100/xterm-256color, alternate screen (`nano`/`vim`/`htop`), progress bars,
 * native text selection, pinch-to-zoom, persistent sessions, and Termux Extra Keys.
 */
@Composable
fun TerminalScreen(
    container: AppContainer,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)

    val termuxSessions by container.terminalManager.termuxSessions.collectAsStateWithLifecycle()
    var activeSessionKey by rememberSaveable { mutableStateOf("termux-1") }
    var nextSessionNumber by rememberSaveable { mutableIntStateOf(2) }
    var ctrlActive by remember { mutableStateOf(false) }
    var altActive by remember { mutableStateOf(false) }
    var fnMode by remember { mutableStateOf(false) }
    var sessionUiVersion by remember { mutableIntStateOf(0) }
    var textSizePx by remember { mutableIntStateOf(with(density) { 12.5.sp.toPx().roundToInt() }.coerceIn(22, 64)) }

    var terminalViewRef by remember { mutableStateOf<TerminalView?>(null) }

    LaunchedEffect(activeSessionKey) {
        withContext(Dispatchers.IO) {
            LinuxEnvironment.initialize(context)
        }
        container.linuxBootstrapInstaller.refreshStatus()
        if (container.terminalManager.termuxSessions.value.none { it.key == activeSessionKey }) {
            container.terminalManager.getOrCreateTermuxSession(activeSessionKey)
            sessionUiVersion++
        }
    }

    val runtimeStatus by container.linuxBootstrapInstaller.runtimeStatus.collectAsStateWithLifecycle()
    val installState by container.linuxBootstrapInstaller.installState.collectAsStateWithLifecycle()

    // When a newly installed Termux bootstrap finishes, restart idle/fallback default session natively.
    var prevInstallWasCompleted by remember { mutableStateOf(false) }
    LaunchedEffect(installState) {
        val done = installState is LinuxInstallState.Completed
        if (done && !prevInstallWasCompleted) {
            prevInstallWasCompleted = true
            container.linuxBootstrapInstaller.refreshStatus()
            container.terminalManager.getOrCreateTermuxSession(activeSessionKey, forceRestart = true)
            sessionUiVersion++
        } else if (!done) {
            prevInstallWasCompleted = false
        }
    }

    val activeHolder = remember(termuxSessions, activeSessionKey, sessionUiVersion) {
        termuxSessions.firstOrNull { it.key == activeSessionKey }
    }
    val activeSession = activeHolder?.session

    fun showSoftKeyboard(tv: TerminalView? = terminalViewRef) {
        val view = tv ?: return
        view.requestFocus()
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
    }

    fun toggleSoftKeyboard(tv: TerminalView? = terminalViewRef) {
        val view = tv ?: return
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        view.requestFocus()
        @Suppress("DEPRECATION")
        imm.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0)
    }

    fun copyToClipboard(text: String) {
        if (text.isEmpty()) return
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("Termux", text))
    }

    fun pasteFromClipboardInto(session: TerminalSession?) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clip = cm.primaryClip ?: return
        if (clip.itemCount > 0) {
            val txt = clip.getItemAt(0).coerceToText(context)?.toString()
            if (!txt.isNullOrEmpty()) {
                session?.write(txt)
            }
        }
    }

    fun restartActiveSession() {
        container.terminalManager.getOrCreateTermuxSession(activeSessionKey, forceRestart = true)
        sessionUiVersion++
    }

    val sessionClient = remember(context) {
        object : TerminalSessionClient {
            override fun onTextChanged(changedSession: TerminalSession) {
                terminalViewRef?.onScreenUpdated()
            }

            override fun onTitleChanged(changedSession: TerminalSession) {
                sessionUiVersion++
            }

            override fun onSessionFinished(finishedSession: TerminalSession) {
                sessionUiVersion++
                terminalViewRef?.onScreenUpdated()
            }

            override fun onCopyTextToClipboard(session: TerminalSession, text: String?) {
                if (!text.isNullOrEmpty()) copyToClipboard(text)
            }

            override fun onPasteTextFromClipboard(session: TerminalSession?) {
                pasteFromClipboardInto(session ?: activeSession)
            }

            override fun onBell(session: TerminalSession) = Unit

            override fun onColorsChanged(session: TerminalSession) {
                terminalViewRef?.onScreenUpdated()
            }

            override fun onTerminalCursorStateChange(state: Boolean) {
                terminalViewRef?.setTerminalCursorBlinkerState(state, true)
            }

            override fun setTerminalShellPid(session: TerminalSession, pid: Int) {
                sessionUiVersion++
            }

            override fun getTerminalCursorStyle(): Int = TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK
            override fun logError(tag: String?, message: String?) = Unit
            override fun logWarn(tag: String?, message: String?) = Unit
            override fun logInfo(tag: String?, message: String?) = Unit
            override fun logDebug(tag: String?, message: String?) = Unit
            override fun logVerbose(tag: String?, message: String?) = Unit
            override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) = Unit
            override fun logStackTrace(tag: String?, e: Exception?) = Unit
            override fun hasLogLevelDebug(): Boolean = false
            override fun hasLogLevelVerbose(): Boolean = false
        }
    }

    // Bind live delegating client so TerminalSession stays connected to current TerminalScreen UI.
    DisposableEffect(activeHolder, sessionClient) {
        activeHolder?.clientDelegate?.delegate = sessionClient
        onDispose {
            activeHolder?.clientDelegate?.delegate = null
        }
    }

    val viewClient = remember {
        object : TerminalViewClient {
            override fun onScale(scale: Float): Float {
                if (scale in 0.85f..1.18f) {
                    val updated = (textSizePx * scale).roundToInt().coerceIn(22, 72)
                    if (updated != textSizePx) {
                        textSizePx = updated
                        terminalViewRef?.setTextSize(updated)
                    }
                    return 1.0f
                }
                return scale
            }

            override fun onSingleTapUp(e: MotionEvent?) {
                showSoftKeyboard()
            }

            override fun shouldBackButtonBeMappedToEscape(): Boolean = false
            override fun shouldEnforceCharBasedInput(): Boolean = true
            override fun shouldUseCtrlSpaceWorkaround(): Boolean = false
            override fun isTerminalViewSelected(): Boolean = true
            override fun copyModeChanged(copyMode: Boolean) = Unit

            override fun onKeyDown(keyCode: Int, e: KeyEvent?, session: TerminalSession?): Boolean {
                if (session != null && !session.isRunning &&
                    (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER)
                ) {
                    restartActiveSession()
                    return true
                }
                val isModifierOnly = keyCode == KeyEvent.KEYCODE_CTRL_LEFT ||
                    keyCode == KeyEvent.KEYCODE_CTRL_RIGHT ||
                    keyCode == KeyEvent.KEYCODE_ALT_LEFT ||
                    keyCode == KeyEvent.KEYCODE_ALT_RIGHT ||
                    keyCode == KeyEvent.KEYCODE_SHIFT_LEFT ||
                    keyCode == KeyEvent.KEYCODE_SHIFT_RIGHT
                if (!isModifierOnly && (ctrlActive || altActive)) {
                    // TerminalView reads ctrlActive/altActive first or via event; clear on release/next frame
                    terminalViewRef?.post {
                        ctrlActive = false
                        altActive = false
                    }
                }
                return false
            }

            override fun onKeyUp(keyCode: Int, e: KeyEvent?): Boolean = false
            override fun onLongPress(event: MotionEvent?): Boolean = false

            override fun readControlKey(): Boolean = ctrlActive
            override fun readAltKey(): Boolean = altActive
            override fun readShiftKey(): Boolean = false
            override fun readFnKey(): Boolean = false

            override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession?): Boolean {
                if (ctrlActive || altActive) {
                    terminalViewRef?.post {
                        ctrlActive = false
                        altActive = false
                    }
                }
                return false
            }

            override fun onEmulatorSet() {
                terminalViewRef?.setTerminalCursorBlinkerState(true, true)
            }

            override fun logError(tag: String?, message: String?) = Unit
            override fun logWarn(tag: String?, message: String?) = Unit
            override fun logInfo(tag: String?, message: String?) = Unit
            override fun logDebug(tag: String?, message: String?) = Unit
            override fun logVerbose(tag: String?, message: String?) = Unit
            override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) = Unit
            override fun logStackTrace(tag: String?, e: Exception?) = Unit
        }
    }

    // Re-attach session to TerminalView whenever activeSession changes.
    LaunchedEffect(activeSession, terminalViewRef) {
        val tv = terminalViewRef ?: return@LaunchedEffect
        val sess = activeSession ?: return@LaunchedEffect
        if (tv.currentSession !== sess) {
            tv.attachSession(sess)
        }
        tv.onScreenUpdated()
        tv.post { showSoftKeyboard(tv) }
    }
    LaunchedEffect(textSizePx, terminalViewRef) {
        val tv = terminalViewRef ?: return@LaunchedEffect
        if (tv.tag != textSizePx) {
            tv.tag = textSizePx
            tv.setTextSize(textSizePx)
            tv.onScreenUpdated()
        }
    }

    fun sendKey(keyCode: Int) {
        val tv = terminalViewRef ?: return
        val down = KeyEvent(KeyEvent.ACTION_DOWN, keyCode)
        tv.onKeyDown(keyCode, down)
    }

    fun sendChar(codePoint: Int) {
        val tv = terminalViewRef
        val sess = activeSession ?: return
        if (tv != null) {
            tv.inputCodePoint(InputDevice.SOURCE_KEYBOARD, codePoint, ctrlActive, altActive)
            ctrlActive = false
            altActive = false
        } else {
            sess.writeCodePoint(altActive, codePoint)
            ctrlActive = false
            altActive = false
        }
    }

    BackHandler(enabled = drawerState.isOpen) {
        scope.launch { drawerState.close() }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            TermuxSessionsDrawerContent(
                sessions = termuxSessions,
                activeSessionKey = activeSessionKey,
                sessionUiVersion = sessionUiVersion,
                runtimeStatus = runtimeStatus,
                installState = installState,
                onSelectSession = { key ->
                    activeSessionKey = key
                    scope.launch { drawerState.close() }
                },
                onCloseSession = { key ->
                    if (key == activeSessionKey && termuxSessions.size > 1) {
                        activeSessionKey = termuxSessions.first { it.key != key }.key
                    }
                    container.terminalManager.closeTermuxSession(key)
                    sessionUiVersion++
                },
                onNewSession = {
                    var candidateNum = nextSessionNumber
                    while (termuxSessions.any { it.key == "termux-$candidateNum" }) {
                        candidateNum += 1
                    }
                    val key = "termux-$candidateNum"
                    nextSessionNumber = candidateNum + 1
                    container.terminalManager.getOrCreateTermuxSession(key)
                    activeSessionKey = key
                    sessionUiVersion++
                    scope.launch { drawerState.close() }
                },
                onToggleKeyboard = {
                    scope.launch { drawerState.close() }
                    toggleSoftKeyboard()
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
            // Minimal Termux header strip
            val activeIndex = remember(termuxSessions, activeSessionKey, sessionUiVersion) {
                termuxSessions.indexOfFirst { it.key == activeSessionKey }.let { if (it < 0) 1 else it + 1 }
            }
            val isRunning = remember(activeSession, sessionUiVersion) {
                activeSession?.isRunning == true
            }
            val liveTitle = remember(activeSession, sessionUiVersion, runtimeStatus) {
                activeSession?.title?.takeIf { it.isNotBlank() } ?: runtimeStatus.activeShellName
            }

            val emulator = activeSession?.emulator
            val isAltScreen = remember(activeSession, sessionUiVersion) {
                emulator?.isAlternateBufferActive == true
            }
            val dimsLabel = remember(activeSession, sessionUiVersion) {
                emulator?.let { "${it.mColumns}×${it.mRows}" }
            }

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

                val emulator = activeSession?.emulator
            val isAltScreen = remember(activeSession, sessionUiVersion) {
                emulator?.isAlternateBufferActive == true
            }
            val dimsLabel = remember(activeSession, sessionUiVersion) {
                emulator?.let { "${it.mColumns}×${it.mRows}" }
            }

            Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (isRunning) TermuxGreen else TermuxRed)
                    )
                    Text(
                        text = buildString {
                            append("[$activeIndex] $liveTitle")
                            if (dimsLabel != null) append(" · $dimsLabel")
                        },
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = TermuxMuted
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (isAltScreen) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = TermuxCyan.copy(alpha = 0.18f)
                        ) {
                            Text(
                                text = "TUI",
                                style = TextStyle(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = TermuxCyan
                                ),
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                            )
                        }
                    }
                    if (!isRunning && activeSession != null) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = TermuxCyan.copy(alpha = 0.2f),
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .clickable { restartActiveSession() }
                        ) {
                            val emulator = activeSession?.emulator
            val isAltScreen = remember(activeSession, sessionUiVersion) {
                emulator?.isAlternateBufferActive == true
            }
            val dimsLabel = remember(activeSession, sessionUiVersion) {
                emulator?.let { "${it.mColumns}×${it.mRows}" }
            }

            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Refresh,
                                    contentDescription = "Restart session",
                                    tint = TermuxCyan,
                                    modifier = Modifier.size(12.dp)
                                )
                                Spacer(Modifier.width(3.dp))
                                Text(
                                    text = "Restart",
                                    style = TextStyle(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = TermuxCyan
                                    )
                                )
                            }
                        }
                    } else {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = TermuxRed.copy(alpha = 0.18f),
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .clickable { activeSession?.write("\u0003") }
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
                    onClick = { pasteFromClipboardInto(activeSession) },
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
                        val tv = terminalViewRef
                        val txt = tv?.selectedText?.takeIf { it.isNotEmpty() }
                            ?: activeSession?.emulator?.screen?.transcriptText
                            ?: ""
                        copyToClipboard(txt)
                        tv?.stopTextSelectionMode()
                    },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = "Copy transcript",
                        tint = TermuxMuted,
                        modifier = Modifier.size(16.dp)
                    )
                }
                IconButton(
                    onClick = { activeSession?.write("\u000C") },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = "Clear screen (Ctrl+L)",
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

            // Real Termux TerminalView canvas (VT100/xterm-256color, alternate screen, nano/vim/htop, live PTY)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(TermuxBg)
            ) {
                AndroidView(
                    factory = { ctx ->
                        TerminalView(ctx, null).apply {
                            setBackgroundColor(android.graphics.Color.BLACK)
                            // Initialize mRenderer via setTextSize before setTypeface (mRenderer is null initially).
                            setTextSize(textSizePx)
                            setTypeface(Typeface.MONOSPACE)
                            tag = textSizePx
                            isFocusable = true
                            isFocusableInTouchMode = true
                            setTerminalViewClient(viewClient)
                            activeSession?.let { attachSession(it) }
                            post { terminalViewRef = this }
                        }
                    },
                    update = { tv ->
                        val sess = activeSession
                        if (sess != null && tv.currentSession !== sess) {
                            tv.attachSession(sess)
                        }
                        if (tv.tag != textSizePx) {
                            tv.tag = textSizePx
                            tv.setTextSize(textSizePx)
                        }
                    },
                    onRelease = { tv ->
                        if (terminalViewRef === tv) {
                            terminalViewRef = null
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }

            // Authentic 2-row Termux Extra Keys bar (with FN toggle for F1–F10 & ~ / |)
            TermuxExtraKeysBar(
                ctrlActive = ctrlActive,
                altActive = altActive,
                fnMode = fnMode,
                onToggleFn = { fnMode = !fnMode },
                onEsc = {
                    ctrlActive = false
                    altActive = false
                    activeSession?.write("\u001B")
                },
                onSlash = { sendChar('/'.code) },
                onDash = { sendChar('-'.code) },
                onTilde = { sendChar('~'.code) },
                onPipe = { sendChar('|'.code) },
                onHome = { sendKey(KeyEvent.KEYCODE_MOVE_HOME) },
                onUp = { sendKey(KeyEvent.KEYCODE_DPAD_UP) },
                onEnd = { sendKey(KeyEvent.KEYCODE_MOVE_END) },
                onPgUp = { sendKey(KeyEvent.KEYCODE_PAGE_UP) },
                onTab = { sendChar('\t'.code) },
                onCtrl = { ctrlActive = !ctrlActive },
                onAlt = { altActive = !altActive },
                onLeft = { sendKey(KeyEvent.KEYCODE_DPAD_LEFT) },
                onDown = { sendKey(KeyEvent.KEYCODE_DPAD_DOWN) },
                onRight = { sendKey(KeyEvent.KEYCODE_DPAD_RIGHT) },
                onPgDn = { sendKey(KeyEvent.KEYCODE_PAGE_DOWN) },
                onFnKey = { num ->
                    val seq = when (num) {
                        1 -> "\u001BOP"
                        2 -> "\u001BOQ"
                        3 -> "\u001BOR"
                        4 -> "\u001BOS"
                        5 -> "\u001B[15~"
                        6 -> "\u001B[17~"
                        7 -> "\u001B[18~"
                        8 -> "\u001B[19~"
                        9 -> "\u001B[20~"
                        10 -> "\u001B[21~"
                        else -> ""
                    }
                    if (seq.isNotEmpty()) activeSession?.write(seq)
                }
            )
        }
    }
}

@Composable
private fun TermuxExtraKeysBar(
    ctrlActive: Boolean,
    altActive: Boolean,
    fnMode: Boolean,
    onToggleFn: () -> Unit,
    onEsc: () -> Unit,
    onSlash: () -> Unit,
    onDash: () -> Unit,
    onTilde: () -> Unit,
    onPipe: () -> Unit,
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
    onPgDn: () -> Unit,
    onFnKey: (Int) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(TermuxKeyBarBg)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        HorizontalDivider(color = TermuxDivider, thickness = 0.7.dp)
        if (fnMode) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                TermuxExtraKey("ESC", onEsc, Modifier.weight(1f))
                (1..5).forEach { n ->
                    TermuxExtraKey("F$n", { onFnKey(n) }, Modifier.weight(1f))
                }
                TermuxExtraKey("FN", onToggleFn, Modifier.weight(1f), active = true)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                TermuxExtraKey("~", onTilde, Modifier.weight(1f))
                (6..10).forEach { n ->
                    TermuxExtraKey("F$n", { onFnKey(n) }, Modifier.weight(1f))
                }
                TermuxExtraKey("|", onPipe, Modifier.weight(1f))
            }
        } else {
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
                TermuxExtraKey("FN", onToggleFn, Modifier.weight(0.9f), active = false)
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
                TermuxExtraKey("~", onTilde, Modifier.weight(0.9f))
            }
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
    sessions: List<TerminalManager.TermuxUiSessionHolder>,
    activeSessionKey: String,
    sessionUiVersion: Int,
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
            val emulator = activeSession?.emulator
            val isAltScreen = remember(activeSession, sessionUiVersion) {
                emulator?.isAlternateBufferActive == true
            }
            val dimsLabel = remember(activeSession, sessionUiVersion) {
                emulator?.let { "${it.mColumns}×${it.mRows}" }
            }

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
                    text = "Termux (${runtimeStatus.activeShellName})",
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        color = TermuxText
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            HorizontalDivider(color = TermuxDivider)

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 6.dp)
            ) {
                items(sessions, key = { it.key }) { holder ->
                    val index = sessions.indexOf(holder)
                    val isActive = holder.key == activeSessionKey
                    val s = holder.session
                    val label = s.title?.takeIf { it.isNotBlank() }
                        ?: s.cwd?.substringAfterLast('/')?.ifBlank { "/" }
                        ?: "bash"
                    val emulator = activeSession?.emulator
            val isAltScreen = remember(activeSession, sessionUiVersion) {
                emulator?.isAlternateBufferActive == true
            }
            val dimsLabel = remember(activeSession, sessionUiVersion) {
                emulator?.let { "${it.mColumns}×${it.mRows}" }
            }

            Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (isActive) Color(0xFF1F2937) else Color.Transparent)
                            .clickable { onSelectSession(holder.key) }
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
                                text = buildString {
                                    if (holder.key.startsWith("ai-tui-")) append("[AI] ")
                                    append(label)
                                },
                                style = TextStyle(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 14.sp,
                                    color = if (holder.key.startsWith("ai-tui-")) TermuxCyan else TermuxText,
                                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (s.isRunning) "running · pid ${s.pid}" else "exited (${s.exitStatus})",
                                style = TextStyle(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = TermuxMuted
                                )
                            )
                        }
                        if (sessions.size > 1) {
                            IconButton(
                                onClick = { onCloseSession(holder.key) },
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

            val emulator = activeSession?.emulator
            val isAltScreen = remember(activeSession, sessionUiVersion) {
                emulator?.isAlternateBufferActive == true
            }
            val dimsLabel = remember(activeSession, sessionUiVersion) {
                emulator?.let { "${it.mColumns}×${it.mRows}" }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                val emulator = activeSession?.emulator
            val isAltScreen = remember(activeSession, sessionUiVersion) {
                emulator?.isAlternateBufferActive == true
            }
            val dimsLabel = remember(activeSession, sessionUiVersion) {
                emulator?.let { "${it.mColumns}×${it.mRows}" }
            }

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
                val emulator = activeSession?.emulator
            val isAltScreen = remember(activeSession, sessionUiVersion) {
                emulator?.isAlternateBufferActive == true
            }
            val dimsLabel = remember(activeSession, sessionUiVersion) {
                emulator?.let { "${it.mColumns}×${it.mRows}" }
            }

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
                val emulator = activeSession?.emulator
            val isAltScreen = remember(activeSession, sessionUiVersion) {
                emulator?.isAlternateBufferActive == true
            }
            val dimsLabel = remember(activeSession, sessionUiVersion) {
                emulator?.let { "${it.mColumns}×${it.mRows}" }
            }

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
