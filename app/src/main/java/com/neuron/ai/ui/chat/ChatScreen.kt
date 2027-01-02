package com.neuron.ai.ui.chat

import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.Image
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import com.neuron.ai.ui.theme.LocalAppDarkMode
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import com.neuron.ai.core.conversation.Attachment
import com.neuron.ai.ui.components.AudioWaveformVisualizer
import com.neuron.ai.ui.components.BrandMark
import com.neuron.ai.ui.components.NeuronMotion
import com.neuron.ai.ui.components.messageEntrance
import com.neuron.ai.ui.components.neuronPulse
import com.neuron.ai.ui.components.rememberHapticFeedback
import com.neuron.ai.ui.components.pressScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.neuron.ai.core.conversation.ComparisonBlocksParser
import com.neuron.ai.core.conversation.Message
import com.neuron.ai.core.settings.ReplySpacingProfile
import com.neuron.ai.core.voice.SttEngineType
import com.neuron.ai.core.voice.SttSessionState
import com.neuron.ai.core.voice.VoiceFallbackNotice
import com.neuron.ai.core.voice.VoiceSettings
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.components.ChatComposer
import com.neuron.ai.ui.markdown.MarkdownBlocksView
import com.neuron.ai.ui.markdown.MarkdownText
import com.neuron.ai.ui.theme.MinTouchTarget
import com.neuron.ai.ui.theme.Spacing
import com.neuron.ai.core.error.NeuronError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun greeting(): String {
    val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
    return when (hour) {
        in 5..11 -> "Good morning"
        in 12..16 -> "Good afternoon"
        in 17..21 -> "Good evening"
        else -> "Working late"
    }
}

/**
 * Phase 1 chat: persistent conversation with streaming responses, markdown,
 * LaTeX, attachments, model selector and agent activity.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    container: AppContainer,
    conversationId: String,
    initialPrompt: String? = null,
    isDrawerVisibleState: State<Boolean>? = null,
    onOpenMenu: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenConversations: () -> Unit = {},
    onOpenTerminalScreen: () -> Unit = {},
    onOpenBrowserScreen: () -> Unit = {},
    onOpenWorkspaceScreen: () -> Unit = {},
    onOpenChat: (String) -> Unit = {},
    onOpenStudyDecks: () -> Unit = {},
    /** When a local-model load/runtime failure happens AFTER backends are ready,
     *  the error banner offers a one-tap jump here — the caller routes to
     *  Settings → Debug console (Routes.debugConsole(...)) so the llama.cpp log
     *  is visible immediately.
     *  When the caller passes [failedModelId]/[failedReason], the Debug console
     *  highlights the relevant model and pre-fills the copy-report affordance. */
    onOpenDebugConsole: (failedModelId: String?, failedReason: String?) -> Unit = { _, _ -> }
) {
    val viewModel: ChatViewModel = viewModel(
        key = conversationId,
        factory = ChatViewModelFactory(container, conversationId)
    )

    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val isStreamingNow by remember(viewModel) {
        viewModel.generationState.map { it is GenerationState.Streaming }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = false)
    val isGenerationIdle by remember(viewModel) {
        viewModel.generationState.map { it is GenerationState.Idle }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = true)
    val hasFailed by remember(viewModel) {
        viewModel.generationState.map { it is GenerationState.Failed }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = false)
    val liveRunStepCount by remember(viewModel) {
        viewModel.liveAgentRun.map { it?.steps?.size ?: 0 }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = 0)
    val comparisonImages by viewModel.comparisonImages.collectAsStateWithLifecycle()
    val missingImages by viewModel.missingImages.collectAsStateWithLifecycle()
    val conversation by viewModel.conversation.collectAsStateWithLifecycle()
    val conversationHydrated by viewModel.conversationHydrated.collectAsStateWithLifecycle()
    val conversationStartsEmpty by viewModel.conversationStartsEmpty.collectAsStateWithLifecycle()
    val defaultSelection by viewModel.defaultSelection.collectAsStateWithLifecycle()
    val justFinishedMessageId by viewModel.justFinishedMessageId.collectAsStateWithLifecycle()
    val liveWorkExpanded by viewModel.liveWorkExpanded.collectAsStateWithLifecycle()
    val liveDraftMessageId by viewModel.liveDraftMessageId.collectAsStateWithLifecycle()
    var activeSourcesSheet by remember { mutableStateOf<List<com.neuron.ai.core.conversation.WebSource>?>(null) }
    // TOOL rows are agent plumbing, not chat messages. Their output is shown
    // inside the new timeline rows; rendering them here produced the old
    // standalone "Ran command / Web search" cards beside the new UI.
    // While streaming is live, hide the active crash-checkpoint draft row from
    // the persisted list so StreamingTurnSlot never renders a duplicate copy.
    val visibleMessages = remember(messages, isStreamingNow, liveDraftMessageId) {
        messages.filter {
            (it.role == Message.Role.USER || it.role == Message.Role.ASSISTANT) &&
                !(isStreamingNow && liveDraftMessageId != null && it.id == liveDraftMessageId)
        }
    }
    val feedItems = remember(visibleMessages) {
        ChatFeedChunker.buildItems(visibleMessages)
    }
    val lastVisibleMessageId = visibleMessages.lastOrNull()?.id
    var selectTextMessage by remember { mutableStateOf<Message?>(null) }
    val toolMessages = remember(messages) {
        messages.filter { it.role == Message.Role.TOOL }
    }
    val toolResultByCallId = remember(toolMessages) {
        val map = HashMap<String, String>()
        for (msg in toolMessages) {
            val callId = msg.metadata?.toolCallId
            if (!callId.isNullOrBlank()) {
                map[callId] = msg.content.take(4_000)
            }
        }
        map
    }
    val fullResultResolver = remember(toolResultByCallId) {
        { callId: String -> toolResultByCallId[callId] }
    }

    val draftState = rememberSaveable(conversationId) { mutableStateOf("") }
    val editingMessageIdState = rememberSaveable(conversationId) { mutableStateOf<String?>(null) }
    val auraPulseState = remember { mutableIntStateOf(0) }
    val composerFocusEngagedState = remember { mutableStateOf(false) }
    val lastAuraPulseAtMsRef = remember { longArrayOf(0L) }
    val triggerAuraPulse: (Boolean) -> Unit = remember(auraPulseState) {
        { force ->
            val now = android.os.SystemClock.elapsedRealtime()
            if (force || now - lastAuraPulseAtMsRef[0] >= 1_800L) {
                lastAuraPulseAtMsRef[0] = now
                auraPulseState.intValue++
            }
        }
    }
    val turnScrollState = remember(conversationId) { container.chatTurnRegistry.stateFor(conversationId) }
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = turnScrollState.savedScrollIndex.coerceAtLeast(0),
        initialFirstVisibleItemScrollOffset = if (turnScrollState.savedScrollIndex >= 0) turnScrollState.savedScrollOffset.coerceAtLeast(0) else 0
    )
    val hasDraftTextState = remember {
        derivedStateOf { draftState.value.isNotBlank() }
    }
    var hasStartedTurn by rememberSaveable(conversationId) { mutableStateOf(false) }
    val isHeroVisible = shouldShowChatHero(
        hydrated = conversationHydrated,
        startsEmpty = conversationStartsEmpty,
        hasStartedTurn = hasStartedTurn,
        visibleMessageCount = visibleMessages.size,
        isGenerationIdle = isGenerationIdle,
        isStreaming = isStreamingNow,
        hasFailed = hasFailed,
        justFinishedMessageId = justFinishedMessageId
    )
    val hasChatMessages = visibleMessages.isNotEmpty() ||
        isStreamingNow ||
        hasFailed ||
        justFinishedMessageId != null ||
        hasStartedTurn ||
        (conversationHydrated && !conversationStartsEmpty)
    val onShowSourcesStable = remember { { list: List<com.neuron.ai.core.conversation.WebSource> -> activeSourcesSheet = list } }
    val onImagesNeededStable = remember(viewModel) { { queries: List<String> -> viewModel.requestComparisonImages(queries) } }
    val onJustFinishedConsumedStable = remember(viewModel) { { id: String -> viewModel.consumeJustFinishedMessage(id) } }

    // Message ids that already played their entrance animation. Plain HashSet avoids
    // triggering LazyColumn recompositions whenever rows scroll into view.
    val entranceSeen = remember(conversationId) { HashSet<String>() }
    var initialPromptSent by rememberSaveable(conversationId) { mutableStateOf(false) }

    LaunchedEffect(viewModel) { viewModel.loadConversation() }

    var userScrolledUp by remember(conversationId) { mutableStateOf(turnScrollState.savedScrolledUp) }
    var hasRestoredInitialScroll by remember(conversationId) { mutableStateOf(false) }

    // Restore exact per-conversation scroll offset once hydrated feed items are available,
    // and continuously save the current position so leaving/reopening lands on the exact same spot.
    LaunchedEffect(conversationId, conversationHydrated, feedItems.isNotEmpty()) {
        if (!hasRestoredInitialScroll && conversationHydrated && feedItems.isNotEmpty()) {
            val savedIdx = turnScrollState.savedScrollIndex
            if (savedIdx in feedItems.indices) {
                listState.scrollToItem(savedIdx, turnScrollState.savedScrollOffset.coerceAtLeast(0))
            } else if (savedIdx >= feedItems.size) {
                listState.scrollToItem(feedItems.lastIndex, scrollOffset = 10_000)
            } else if (!turnScrollState.savedScrolledUp) {
                listState.scrollToItem(feedItems.lastIndex, scrollOffset = 10_000)
            }
            hasRestoredInitialScroll = true
        }
    }

    LaunchedEffect(listState, conversationId) {
        androidx.compose.runtime.snapshotFlow {
            Triple(
                listState.firstVisibleItemIndex,
                listState.firstVisibleItemScrollOffset,
                listState.canScrollForward
            )
        }.collect { (idx, off, canFwd) ->
            if (hasRestoredInitialScroll && feedItems.isNotEmpty()) {
                turnScrollState.savedScrollIndex = idx
                turnScrollState.savedScrollOffset = off
                turnScrollState.savedScrolledUp = userScrolledUp || canFwd
            }
        }
    }

    DisposableEffect(conversationId) {
        onDispose {
            if (hasRestoredInitialScroll && feedItems.isNotEmpty()) {
                turnScrollState.savedScrollIndex = listState.firstVisibleItemIndex
                turnScrollState.savedScrollOffset = listState.firstVisibleItemScrollOffset
                turnScrollState.savedScrolledUp = userScrolledUp || listState.canScrollForward
            }
        }
    }

    LaunchedEffect(initialPrompt, conversationId) {
        val pending = initialPrompt?.trim()
        if (!pending.isNullOrBlank() && !initialPromptSent) {
            initialPromptSent = true
            hasStartedTurn = true
            userScrolledUp = false
            viewModel.send(pending)
        }
    }

    // When the user drags or scrolls up away from the bottom, cancel auto-scroll immediately
    // so the auto-scroll never fights the user's finger.
    LaunchedEffect(listState) {
        androidx.compose.runtime.snapshotFlow { listState.isScrollInProgress }
            .collect { scrolling ->
                if (scrolling) {
                    if (listState.canScrollForward) {
                        userScrolledUp = true
                    }
                } else {
                    if (!listState.canScrollForward) {
                        userScrolledUp = false
                    }
                }
            }
    }

    // Re-anchor to the bottom once a finished turn finishes its expand->collapse settle
    // so huge completed turns never strand out of view after collapsing.
    LaunchedEffect(justFinishedMessageId) {
        if (justFinishedMessageId != null && !userScrolledUp) {
            kotlinx.coroutines.delay(480L)
            if (!userScrolledUp && !listState.isScrollInProgress && feedItems.isNotEmpty()) {
                val targetIdx = feedItems.lastIndex
                val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                if (lastVisible >= targetIdx - 4) {
                    listState.scrollToItem(targetIdx, scrollOffset = 10_000)
                }
            }
        }
    }

    LaunchedEffect(feedItems.size, hasFailed) {
        // Streaming auto-scroll is handled exclusively by the loop below so
        // animateScrollToItem never competes with streaming scrollToItem.
        val settlingJustFinished = justFinishedMessageId != null
        if (!hasRestoredInitialScroll || isStreamingNow || settlingJustFinished) return@LaunchedEffect
        val extra = if (hasFailed) 1 else 0
        val target = feedItems.size + extra
        if (target > 0 && !userScrolledUp && !listState.isScrollInProgress) {
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            if (lastVisible >= target - 4) {
                listState.animateScrollToItem(target - 1, scrollOffset = 10_000)
            }
        }
    }
    LaunchedEffect(isStreamingNow) {
        if (isStreamingNow) {
            var lastScrolledLen = -1
            var lastScrolledSize = -1
            var lastScrolledSteps = -1
            while (viewModel.generationState.value is GenerationState.Streaming) {
                val curBuf = (viewModel.generationState.value as? GenerationState.Streaming)?.buffer
                val curLen = curBuf?.length ?: 0
                val curSize = feedItems.size
                val curSteps = liveRunStepCount
                if (!userScrolledUp && !listState.isScrollInProgress &&
                    (curLen > 0 || curSteps > 0) &&
                    (curLen != lastScrolledLen || curSize != lastScrolledSize || curSteps != lastScrolledSteps)
                ) {
                    val target = curSize + 1
                    val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                    if (lastVisible >= target - 4) {
                        listState.scrollToItem(target - 1, scrollOffset = 10_000)
                        lastScrolledLen = curLen
                        lastScrolledSize = curSize
                        lastScrolledSteps = curSteps
                    }
                }
                kotlinx.coroutines.delay(140)
            }
        }
    }

    val isStreaming = isStreamingNow
    val context = androidx.compose.ui.platform.LocalContext.current
    val haptic = rememberHapticFeedback()

    // ---- Voice & Speech (STT & TTS): isolated state objects so high-frequency audioLevel/TTS word ticks never recompose ChatScreen ----
    val voiceSettingsState = container.voiceSettingsRepository.voiceSettings.collectAsStateWithLifecycle(
        initialValue = VoiceSettings()
    )
    val sttManager = container.speechToTextManager
    val isVoiceListening by sttManager.isListening.collectAsStateWithLifecycle()
    val isProcessingSpeech by remember(sttManager) {
        sttManager.sessionState.map { it is SttSessionState.Processing }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = false)
    val sttFallbackNotice by sttManager.fallbackNotice.collectAsStateWithLifecycle()
    val ttsManager = container.textToSpeechManager
    val isTtsSpeaking by ttsManager.isSpeaking.collectAsStateWithLifecycle()
    val ttsUtteranceId by ttsManager.currentUtteranceId.collectAsStateWithLifecycle()
    val ttsFallbackNotice by ttsManager.fallbackNotice.collectAsStateWithLifecycle()
    val ttsError by ttsManager.lastError.collectAsStateWithLifecycle()
    var voiceBaseDraft by remember { mutableStateOf("") }

    LaunchedEffect(ttsError) {
        val msg = ttsError
        if (!msg.isNullOrBlank()) {
            android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show()
            ttsManager.clearError()
        }
    }

    val pendingShare by container.pendingShare.collectAsStateWithLifecycle()
    LaunchedEffect(pendingShare) {
        val payload = pendingShare ?: return@LaunchedEffect
        payload.attachments.forEach { att -> viewModel.addDraftAttachment(att) }
        if (!payload.text.isNullOrBlank()) {
            val cur = draftState.value
            draftState.value = if (cur.isBlank()) payload.text else "$cur\n${payload.text}"
        }
        container.pendingShare.value = null
    }

    val speechIntentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()
            if (!spoken.isNullOrBlank()) {
                draftState.value = if (voiceBaseDraft.isEmpty()) spoken else "$voiceBaseDraft $spoken"
            }
        }
    }

    val keyboardController = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current

    fun launchSpeechIntentFallback() {
        voiceBaseDraft = draftState.value.trim()
        runCatching {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to Neuron…")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, java.util.Locale.getDefault().toLanguageTag())
            }
            speechIntentLauncher.launch(intent)
        }.onFailure { e ->
            android.widget.Toast.makeText(context, "Voice input not supported: ${e.message}", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    fun startSttCapture() {
        voiceBaseDraft = draftState.value.trim()
        sttManager.startListening(
            onPartial = { partial ->
                val clean = partial.trim()
                if (clean.isNotBlank()) {
                    draftState.value = if (voiceBaseDraft.isEmpty()) clean else "$voiceBaseDraft $clean"
                }
            },
            onFinal = { finalResult ->
                val clean = finalResult.trim()
                if (clean.isNotBlank()) {
                    val composed = if (voiceBaseDraft.isEmpty()) clean else "$voiceBaseDraft $clean"
                    if (voiceSettingsState.value.autoSendVoice && editingMessageIdState.value == null) {
                        userScrolledUp = false
                        hasStartedTurn = true
                        viewModel.send(composed)
                        draftState.value = ""
                    } else {
                        draftState.value = composed
                    }
                }
            },
            onError = { error ->
                if (voiceSettingsState.value.sttEngine == SttEngineType.SYSTEM &&
                    (error.contains("not available", ignoreCase = true) || error.contains("Client error", ignoreCase = true))
                ) {
                    launchSpeechIntentFallback()
                } else {
                    android.widget.Toast.makeText(context, error, android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    val recordAudioPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            startSttCapture()
        } else {
            android.widget.Toast.makeText(context, "Microphone permission required for voice input", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    fun toggleVoiceInput() {
        if (isVoiceListening || isProcessingSpeech) {
            sttManager.finishListening()
        } else {
            val hasPermission = androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.RECORD_AUDIO
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED

            if (hasPermission) {
                keyboardController?.hide()
                focusManager.clearFocus()
                if (voiceSettingsState.value.sttEngine == SttEngineType.SYSTEM && !sttManager.isRecognitionAvailable()) {
                    launchSpeechIntentFallback()
                } else {
                    startSttCapture()
                }
            } else {
                recordAudioPermissionLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    // ---- Terminal + Browser panel state -------------------------------------------
    val pendingVoiceTrigger by container.pendingVoiceTrigger.collectAsStateWithLifecycle()
    LaunchedEffect(pendingVoiceTrigger) {
        if (pendingVoiceTrigger) {
            container.pendingVoiceTrigger.value = false
            toggleVoiceInput()
        }
    }
    var showTerminal by rememberSaveable(conversationId) { mutableStateOf(false) }
    var terminalSession by remember { mutableStateOf<com.neuron.ai.data.terminal.TerminalSession?>(null) }
    val screenScope = rememberCoroutineScope()

    // ---- Attachment & header overlay menus -----------------------------------------
    val activeHeaderMenuState = remember { mutableStateOf<ChatHeaderMenu?>(null) }
    var showAttachmentSheet by rememberSaveable(conversationId) { mutableStateOf(false) }
    val permissionPolicy by container.permissionManager.mode.collectAsStateWithLifecycle(
        initialValue = com.neuron.ai.core.permissions.PermissionMode.ASK_WHEN_NEEDED
    )
    val permissionMode = permissionPolicy.storageKey

    BackHandler(enabled = activeHeaderMenuState.value != null || showAttachmentSheet || showTerminal) {
        when {
            activeHeaderMenuState.value != null -> activeHeaderMenuState.value = null
            showTerminal -> showTerminal = false
            showAttachmentSheet -> showAttachmentSheet = false
        }
    }

    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importAttachment(uri)
        }
    }

    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.importAttachment(uri)
        }
    }

    // Camera capture state must SURVIVE the activity recreation that happens
    // while the camera app is in the foreground — otherwise the capture file
    // (and the whole flow) is lost and the photo never lands in the draft.
    var pendingCapturePath by androidx.compose.runtime.saveable.rememberSaveable {
        mutableStateOf("")
    }
    val cameraLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { captured ->
        val path = pendingCapturePath
        pendingCapturePath = ""
        if (captured && path.isNotEmpty()) {
            viewModel.importCameraCapture(java.io.File(path))
        }
    }

    val cameraPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val path = pendingCapturePath
        if (granted && path.isNotEmpty()) {
            cameraLauncher.launch(
                androidx.core.content.FileProvider.getUriForFile(
                    context,
                    context.packageName + ".fileprovider",
                    java.io.File(path)
                )
            )
        } else if (!granted) {
            pendingCapturePath = ""
        }
    }

    val launchCamera: () -> Unit = {
        val file = container.attachmentStore.createCaptureDestination()
        pendingCapturePath = file.absolutePath
        val granted = androidx.core.content.ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.CAMERA
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (granted) {
            cameraLauncher.launch(
                androidx.core.content.FileProvider.getUriForFile(
                    context,
                    context.packageName + ".fileprovider",
                    file
                )
            )
        } else {
            cameraPermission.launch(android.Manifest.permission.CAMERA)
        }
    }

    // A2UI cards can carry buttons and forms: a click becomes a normal user
    // turn so the agent reacts with its tools and its own UI.
    androidx.compose.runtime.CompositionLocalProvider(
        com.neuron.ai.ui.a2ui.LocalA2uiAction provides androidx.compose.runtime.remember(viewModel) {
            { request: com.neuron.ai.ui.a2ui.A2uiActionRequest ->
                viewModel.send(request.toUserMessage())
            }
        },
        com.neuron.ai.ui.chat.LocalQuestionSubmit provides androidx.compose.runtime.remember(viewModel) {
            { answer: String ->
                viewModel.submitQuestionAnswer(answer)
            }
        },
        com.neuron.ai.ui.components.LocalComparisonImages provides comparisonImages,
        com.neuron.ai.ui.components.LocalMissingImages provides missingImages,
        com.neuron.ai.ui.components.LocalOnImagesNeeded provides viewModel::requestComparisonImages,
        com.neuron.ai.ui.components.LocalEntityImageResolver provides container.comparisonImageResolver
    ) {
    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val viewportInsets = WindowInsets.navigationBars.union(WindowInsets.ime)
    val topAuraHeight = if (hasChatMessages) 180.dp else 320.dp
    val bottomAuraHeight = if (hasChatMessages) 104.dp else 172.dp
    val showLiveTurn = shouldShowLiveTurnSlot(
        visibleMessageCount = visibleMessages.size,
        hasStartedTurn = hasStartedTurn,
        isStreaming = isStreamingNow,
        hasFailed = hasFailed
    )
    val overlayOpen = showAttachmentSheet || showTerminal

    ChatTopAuraSlot(
        listState = listState,
        auraPulseState = auraPulseState,
        hasChatMessages = hasChatMessages,
        isDrawerVisibleState = isDrawerVisibleState,
        overlayOpen = overlayOpen,
        modifier = Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .height(topAuraHeight)
    )

    selectTextMessage?.let { targetMsg ->
        val dialogClipboard = androidx.compose.ui.platform.LocalClipboardManager.current
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { selectTextMessage = null },
            title = { Text("Select text", style = MaterialTheme.typography.titleMedium) },
            text = {
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(
                        text = targetMsg.content,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier
                            .heightIn(max = 360.dp)
                            .verticalScroll(rememberScrollState())
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        dialogClipboard.setText(androidx.compose.ui.text.AnnotatedString(targetMsg.content))
                        selectTextMessage = null
                    }
                ) { Text("Copy all") }
            },
            dismissButton = {
                TextButton(onClick = { selectTextMessage = null }) { Text("Close") }
            }
        )
    }

    // Single inset-aware viewport container so keyboard / nav insets measure ONCE
    // without BoxWithConstraints subcomposition or bottomDockHeightPx feedback loops.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(viewportInsets)
    ) {
        ChatBottomAuraSlot(
            listState = listState,
            focusEngagedState = composerFocusEngagedState,
            hasDraftTextState = hasDraftTextState,
            auraPulseState = auraPulseState,
            hasChatMessages = hasChatMessages,
            isDrawerVisibleState = isDrawerVisibleState,
            overlayOpen = overlayOpen,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(bottomAuraHeight)
        )

        Column(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                if (isHeroVisible) {
                    CenteredScrollableHeroViewport(
                        topPadding = statusBarTop + 56.dp,
                        bottomPadding = Spacing.sm,
                        modifier = Modifier.fillMaxSize()
                    ) {
                        EmptyChatHero(
                            onSuggestion = { suggestion ->
                                draftState.value = suggestion.prompt
                                triggerAuraPulse(true)
                            },
                            externalPulseState = auraPulseState,
                            onAuraTapped = { triggerAuraPulse(true) }
                        )
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            top = statusBarTop + 56.dp,
                            bottom = Spacing.sm
                        ),
                        verticalArrangement = Arrangement.Top
                    ) {
            items(
                items = feedItems,
                key = { it.key },
                contentType = { it.contentType }
            ) { item ->
                val isJustFinishedTurn = item.messageId == justFinishedMessageId
                val shouldAnimateEntrance = remember(item.messageId, item.isFirstItemOfMessage, lastVisibleMessageId) {
                    item.isFirstItemOfMessage &&
                        entranceSeen.add(item.messageId) &&
                        !isJustFinishedTurn &&
                        (item.messageId == lastVisibleMessageId)
                }
                val messageTopGap = if (item.topGapMessageBoundary) Spacing.md else 0.dp
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(
                            start = Spacing.lg,
                            end = Spacing.lg,
                            top = messageTopGap
                        )
                        .let { base ->
                            if (shouldAnimateEntrance) {
                                base.messageEntrance(fromEnd = item is ChatFeedChunker.UserMessageItem, enabled = true)
                            } else {
                                base
                            }
                        }
                ) {
                    when (item) {
                        is ChatFeedChunker.UserMessageItem -> {
                            val onEditAndResend = remember(item.message.id, item.message.content) {
                                {
                                    editingMessageIdState.value = item.message.id
                                    draftState.value = item.message.content
                                }
                            }
                            val onSelectUserText = remember(item.message.id) {
                                { selectTextMessage = item.message }
                            }
                            UserMessageBubbleRow(
                                message = item.message,
                                onEditAndResend = onEditAndResend,
                                onSelectText = onSelectUserText
                            )
                        }

                        is ChatFeedChunker.AssistantWorkHeaderItem -> {
                            AssistantWorkHeaderRow(
                                message = item.message,
                                persistedSteps = item.steps,
                                replySpacing = item.replySpacing,
                                justFinished = isJustFinishedTurn,
                                initialWorkExpanded = if (isJustFinishedTurn) liveWorkExpanded else false,
                                onJustFinishedConsumed = onJustFinishedConsumedStable,
                                fullResultResolver = fullResultResolver
                            )
                        }

                        is ChatFeedChunker.AssistantMarkdownChunkItem -> {
                            val isSpeakingThis = isTtsSpeaking && ttsUtteranceId == item.messageId
                            val speechProgress = if (isSpeakingThis) {
                                ttsManager.activeSpeechProgress.collectAsStateWithLifecycle().value
                            } else {
                                null
                            }
                            val (localWord, localOcc) = if (speechProgress != null) {
                                ChatFeedChunker.resolveLocalTtsHighlight(
                                    precedingTextBlocks = item.precedingTextBlocks,
                                    chunkBlocks = item.blocks,
                                    highlightWord = speechProgress.word,
                                    globalOccurrence = speechProgress.wordOccurrence
                                )
                            } else {
                                null to 0
                            }
                            AssistantMarkdownChunkRow(
                                item = item,
                                activeHighlightWord = localWord,
                                activeHighlightOccurrence = localOcc
                            )
                        }

                        is ChatFeedChunker.AssistantPresentedItem -> {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(start = Spacing.sm, end = Spacing.sm)
                            ) {
                                PresentedPayloadCard(
                                    payload = item.placement.payload,
                                    replySpacing = item.replySpacing,
                                    comparisonImages = comparisonImages,
                                    missingImages = missingImages,
                                    onImagesNeeded = onImagesNeededStable,
                                    onOpenStudyDecks = onOpenStudyDecks
                                )
                                Spacer(Modifier.height(Spacing.sm * item.replySpacing.gap.blockGapScale))
                            }
                        }

                        is ChatFeedChunker.AssistantComparisonBlockItem -> {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(start = Spacing.sm, end = Spacing.sm)
                            ) {
                                ComparisonBlockWidget(
                                    block = item.block,
                                    imageUrls = comparisonImages,
                                    missingQueries = missingImages,
                                    onImagesNeeded = onImagesNeededStable
                                )
                                Spacer(Modifier.height(Spacing.sm * item.replySpacing.gap.blockGapScale))
                            }
                        }

                        is ChatFeedChunker.AssistantFooterItem -> {
                            val message = item.message
                            val isSpeakingThis = isTtsSpeaking && ttsUtteranceId == message.id
                            val onReadAloud = remember(message.id, isSpeakingThis, ttsManager) {
                                {
                                    if (isSpeakingThis) ttsManager.stop()
                                    else ttsManager.speak(
                                        com.neuron.ai.core.conversation.PresentationLayout.stripMarkers(message.content),
                                        message.id
                                    )
                                }
                            }
                            val onRetryFromHere = remember(message.id, viewModel) { { viewModel.retryFrom(message.id) } }
                            val onFeedback = remember(message.id, viewModel) { { rating: Int -> viewModel.submitMessageFeedback(message.id, rating) } }
                            val onRetryStronger = remember(message.id, viewModel) { { viewModel.retryWithStrongerModel(message.id) } }
                            val onForkChat = remember(message.id, viewModel, onOpenChat) {
                                {
                                    viewModel.forkFromMessage(message.id) { branchId -> onOpenChat(branchId) }
                                }
                            }
                            val onExportPdf = remember(message.id, message.content, conversation?.title, context, viewModel) {
                                {
                                    val title = conversation?.title?.takeIf { it.isNotBlank() && it != "New chat" }
                                        ?: "Neuron AI Response"
                                    viewModel.exportTextToPdf(title, message.content) { info ->
                                        if (info == null) {
                                            android.widget.Toast.makeText(context, "Could not export PDF", android.widget.Toast.LENGTH_SHORT).show()
                                        } else {
                                            android.widget.Toast.makeText(context, "Saved ${info.fileName}", android.widget.Toast.LENGTH_SHORT).show()
                                            val uri = runCatching {
                                                androidx.core.content.FileProvider.getUriForFile(
                                                    context,
                                                    "${context.packageName}.fileprovider",
                                                    java.io.File(info.filePath)
                                                )
                                            }.getOrNull()
                                            if (uri != null) {
                                                val intent = Intent(Intent.ACTION_VIEW).apply {
                                                    setDataAndType(uri, info.mimeType)
                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                                                }
                                                runCatching { context.startActivity(intent) }
                                            }
                                        }
                                    }
                                }
                            }
                            AssistantFooterRow(
                                item = item,
                                isSpeakingThisMessage = isSpeakingThis,
                                onReadAloud = onReadAloud,
                                onRetryFromHere = onRetryFromHere,
                                onFeedback = onFeedback,
                                onRetryStronger = onRetryStronger,
                                comparisonImages = comparisonImages,
                                missingImages = missingImages,
                                onImagesNeeded = onImagesNeededStable,
                                onShowSources = onShowSourcesStable,
                                onForkChat = onForkChat,
                                onExportPdf = onExportPdf,
                                onSelectText = { selectTextMessage = message },
                                onOpenStudyDecks = onOpenStudyDecks,
                                onContinueInterrupted = if (
                                    !isStreamingNow &&
                                    message.id == lastVisibleMessageId &&
                                    message.metadata?.isInterrupted == true
                                ) {
                                    { viewModel.send("Continue from where you left off.") }
                                } else null
                            )
                        }
                    }
                }
            }

            if (showLiveTurn) {
                item(key = "__live_turn__", contentType = "live_turn") {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(
                                start = Spacing.lg,
                                end = Spacing.lg,
                                top = if (feedItems.isNotEmpty()) Spacing.md else 0.dp
                            )
                    ) {
                        StreamingTurnSlot(
                            viewModel = viewModel,
                            modelIdForError = conversation?.modelId,
                            comparisonImages = comparisonImages,
                            missingImages = missingImages,
                            onShowSources = onShowSourcesStable,
                            onOpenStudyDecks = onOpenStudyDecks,
                            onOpenDebugConsole = onOpenDebugConsole
                        )
                    }
                }
            }
                    }
                }

                ChatJumpToLatestFab(
                    listState = listState,
                    onJump = {
                        haptic.click()
                        userScrolledUp = false
                        screenScope.launch {
                            val last = (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                            listState.animateScrollToItem(last, scrollOffset = 10_000)
                        }
                    },
                    modifier = Modifier.align(Alignment.BottomEnd)
                )
            }

            // Floating bottom dock isolated in its own recompose scope so keystrokes,
            // voice audio-level ticks, and composer state flows never recompose ChatScreen.
            ChatBottomDockSection(
                viewModel = viewModel,
                conversationId = conversationId,
                draftState = draftState,
                editingMessageIdState = editingMessageIdState,
                isStreaming = isStreaming,
                onSendComplete = {
                    userScrolledUp = false
                    hasStartedTurn = true
                },
                onAttach = { showAttachmentSheet = true },
                onToggleVoiceInput = { toggleVoiceInput() },
                onCancelVoiceInput = { sttManager.stopListening() },
                isVoiceListening = isVoiceListening,
                isProcessingSpeech = isProcessingSpeech,
                sttSessionStateFlow = sttManager.sessionState,
                audioLevelFlow = sttManager.audioLevel,
                voiceFallbackNotice = sttFallbackNotice ?: ttsFallbackNotice,
                onDismissVoiceFallback = {
                    sttManager.clearFallbackNotice()
                    ttsManager.clearFallbackNotice()
                },
                permissionMode = permissionMode,
                onOpenTerminal = {
                    val existing = terminalSession
                    if (existing != null) {
                        showTerminal = true
                    } else {
                        screenScope.launch {
                            terminalSession = viewModel.terminalSession()
                            showTerminal = true
                        }
                    }
                },
                onComposerFocusChange = { focused ->
                    composerFocusEngagedState.value = focused
                    if (focused) triggerAuraPulse(false)
                },
                onComposerInteract = { triggerAuraPulse(false) },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }

    // In-Compose floating scrim & spring-animated panels for Model Selector,
    // Reasoning Effort, and Quick Tools (zero PopupWindow allocation stalls).
    ChatHeaderMenuOverlaySlot(
        viewModel = viewModel,
        conversation = conversation,
        defaultSelection = defaultSelection,
        activeHeaderMenuState = activeHeaderMenuState,
        onOpenWorkspace = onOpenWorkspaceScreen,
        onOpenTerminal = onOpenTerminalScreen,
        onOpenBrowser = onOpenBrowserScreen,
        modifier = Modifier.fillMaxSize()
    )

    // Headerless floating top controls isolated in their own slot so model catalog /
    // routing / local-load / menu-toggle updates only recompose this top chrome bar.
    FloatingChatControlsSlot(
        viewModel = viewModel,
        conversation = conversation,
        defaultSelection = defaultSelection,
        isThinking = isStreaming,
        activeHeaderMenuState = activeHeaderMenuState,
        onOpenMenu = onOpenMenu,
        modifier = Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = Spacing.md, vertical = 6.dp)
    )

    // Presentation: dim scrim + bottom-docked sheet covering the composer cleanly.
    // Gated by AnimatedVisibility for smooth slide-in and slide-out.
    androidx.compose.animation.AnimatedVisibility(
        visible = showAttachmentSheet,
        enter = fadeIn(tween(150)) + slideInVertically(tween(210, easing = FastOutSlowInEasing)) { it },
        exit = fadeOut(tween(120)) + slideOutVertically(tween(170, easing = FastOutSlowInEasing)) { it },
        modifier = Modifier.fillMaxSize()
    ) {
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.5f))
                    .clickable(indication = null, interactionSource = remember {
                        androidx.compose.foundation.interaction.MutableInteractionSource()
                    }) { showAttachmentSheet = false }
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
            ) {
                AttachmentSheet(
                    onDismiss = { showAttachmentSheet = false },
                    onCamera = launchCamera,
                    onPhotos = {
                        photoPicker.launch(
                            androidx.activity.result.PickVisualMediaRequest(
                                ActivityResultContracts.PickVisualMedia.ImageOnly
                            )
                        )
                    },
                    onFiles = { filePicker.launch(arrayOf("*/*")) },
                    permissionMode = permissionMode,
                    onPermissionModeChange = { nextMode ->
                        screenScope.launch {
                            container.permissionManager.setMode(
                                com.neuron.ai.core.permissions.PermissionMode.fromKey(nextMode)
                            )
                        }
                    }
                )
            }
        }
    }

    // ---- Draggable terminal panel over the chat (inside the overlay Box) --------
    // AnimatedVisibility stays MOUNTED (not nested inside a session-null
    // check): composing it fresh with visible=true skips the enter animation,
    // which is why the panel previously teleported in with no slide.
    if (showTerminal) {
        Box(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.35f))
                .clickable(
                    indication = null,
                    interactionSource = remember {
                        androidx.compose.foundation.interaction.MutableInteractionSource()
                    }
                ) { showTerminal = false }
        )
    }

    androidx.compose.animation.AnimatedVisibility(
        visible = showTerminal,
        enter = slideInVertically(tween(280, easing = FastOutSlowInEasing)) { it } +
            fadeIn(tween(200)),
        exit = slideOutVertically(tween(220, easing = FastOutSlowInEasing)) { it } +
            fadeOut(tween(160)),
        modifier = Modifier.align(Alignment.BottomCenter)
    ) {
        terminalSession?.let { session ->
            Box(Modifier.statusBarsPadding().navigationBarsPadding()) {
                TerminalPanel(
                    session = session,
                    onDismiss = { showTerminal = false },
                    onOpenFullScreen = {
                        showTerminal = false
                        onOpenTerminalScreen()
                    }
                )
            }
        }
    }

    activeSourcesSheet?.let { sources ->
        SourcesSheet(
            sources = sources,
            onDismiss = { activeSourcesSheet = null }
        )
    }
    }
    }
}

private enum class ChatHeaderMenu {
    MODEL,
    EFFORT,
    TOOLS
}

@Composable
private fun FloatingChatControlsSlot(
    viewModel: ChatViewModel,
    conversation: com.neuron.ai.core.conversation.Conversation?,
    defaultSelection: Pair<String, String>?,
    isThinking: Boolean,
    activeHeaderMenuState: MutableState<ChatHeaderMenu?>,
    onOpenMenu: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeModelId = conversation?.modelId ?: defaultSelection?.second
    val activeProviderId = conversation?.providerId ?: defaultSelection?.first
    val activeAutoDisplay by viewModel.activeAutoModelDisplay.collectAsStateWithLifecycle()
    val routingPreference by viewModel.routingPreference.collectAsStateWithLifecycle()
    val lastRoutingDecision by viewModel.lastRoutingDecision.collectAsStateWithLifecycle()
    val mergedModelOptions by viewModel.mergedModelOptions.collectAsStateWithLifecycle()
    val storedEffort by viewModel.selectedReasoningEffort.collectAsStateWithLifecycle()
    val activeOption = remember(mergedModelOptions, activeProviderId, activeModelId) {
        if (activeProviderId == ChatViewModel.AUTO_PROVIDER_ID || activeModelId == ChatViewModel.AUTO_MODEL_ID) {
            null
        } else {
            mergedModelOptions.firstOrNull {
                (it.modelId == activeModelId || it.variantIdsByEffort.values.any { v -> v == activeModelId }) &&
                    (activeProviderId == null || it.providerId == activeProviderId)
            }
        }
    }
    val availableEfforts = activeOption?.supportedReasoningEfforts.orEmpty()
    val activeEffort = remember(storedEffort, availableEfforts) {
        resolveEffortSelection(storedEffort, availableEfforts)
    }

    FloatingChatControls(
        modelName = activeModelId,
        hasModels = mergedModelOptions.isNotEmpty(),
        selectedProviderId = activeProviderId,
        availableEfforts = availableEfforts,
        selectedEffort = activeEffort,
        autoResolvedModel = activeAutoDisplay ?: lastRoutingDecision?.selected?.displayName,
        routingMode = routingPreference.mode,
        activeMenu = activeHeaderMenuState.value,
        onActiveMenuChange = { activeHeaderMenuState.value = it },
        onOpenMenu = {
            activeHeaderMenuState.value = null
            onOpenMenu()
        },
        isThinking = isThinking,
        modifier = modifier
    )
}

@Composable
private fun FloatingChatControls(
    modelName: String?,
    hasModels: Boolean,
    selectedProviderId: String?,
    onOpenMenu: () -> Unit,
    isThinking: Boolean,
    availableEfforts: List<String> = emptyList(),
    selectedEffort: String? = null,
    autoResolvedModel: String? = null,
    routingMode: com.neuron.ai.core.intelligence.RoutingMode =
        com.neuron.ai.core.intelligence.RoutingMode.BALANCED,
    activeMenu: ChatHeaderMenu? = null,
    onActiveMenuChange: (ChatHeaderMenu?) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val keyboardController = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val titleInteraction = remember { MutableInteractionSource() }
    val menuInteraction = remember { MutableInteractionSource() }
    val effortInteraction = remember { MutableInteractionSource() }
    val toolsInteraction = remember { MutableInteractionSource() }

    val isDark = LocalAppDarkMode.current
    val basePillBg = if (isDark) {
        MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.88f)
    } else {
        MaterialTheme.colorScheme.surface.copy(alpha = 0.90f)
    }
    val pillBorder = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)

    val isModelOpen = activeMenu == ChatHeaderMenu.MODEL
    val isEffortOpen = activeMenu == ChatHeaderMenu.EFFORT
    val isToolsOpen = activeMenu == ChatHeaderMenu.TOOLS

    val modelBg by animateColorAsState(
        targetValue = if (isModelOpen) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.90f) else basePillBg,
        animationSpec = tween(180, easing = FastOutSlowInEasing),
        label = "modelPillBg"
    )
    val modelBorder by animateColorAsState(
        targetValue = when {
            isModelOpen -> MaterialTheme.colorScheme.primary.copy(alpha = 0.72f)
            isThinking -> MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
            else -> pillBorder
        },
        animationSpec = tween(180, easing = FastOutSlowInEasing),
        label = "modelPillBorder"
    )
    val modelChevronRotation by animateFloatAsState(
        targetValue = if (isModelOpen) 180f else 0f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f),
        label = "modelChevronRotation"
    )

    val effortBg by animateColorAsState(
        targetValue = if (isEffortOpen) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.90f) else basePillBg,
        animationSpec = tween(180, easing = FastOutSlowInEasing),
        label = "effortPillBg"
    )
    val effortBorder by animateColorAsState(
        targetValue = if (isEffortOpen) MaterialTheme.colorScheme.primary.copy(alpha = 0.72f) else pillBorder,
        animationSpec = tween(180, easing = FastOutSlowInEasing),
        label = "effortPillBorder"
    )
    val effortChevronRotation by animateFloatAsState(
        targetValue = if (isEffortOpen) 180f else 0f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f),
        label = "effortChevronRotation"
    )

    val toolsBg by animateColorAsState(
        targetValue = if (isToolsOpen) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.90f) else basePillBg,
        animationSpec = tween(180, easing = FastOutSlowInEasing),
        label = "toolsPillBg"
    )
    val toolsBorder by animateColorAsState(
        targetValue = if (isToolsOpen) MaterialTheme.colorScheme.primary.copy(alpha = 0.72f) else pillBorder,
        animationSpec = tween(180, easing = FastOutSlowInEasing),
        label = "toolsPillBorder"
    )
    val toolsRotation by animateFloatAsState(
        targetValue = if (isToolsOpen) 90f else 0f,
        animationSpec = spring(dampingRatio = 0.76f, stiffness = 400f),
        label = "toolsBtnRotation"
    )

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.weight(1f).padding(end = 6.dp)
        ) {
            // Floating 3-lines menu button pill
            Surface(
                shape = CircleShape,
                color = basePillBg,
                border = BorderStroke(1.dp, pillBorder),
                shadowElevation = 0.dp,
                tonalElevation = 0.dp,
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .pressScale(menuInteraction)
                    .clickable(
                        interactionSource = menuInteraction,
                        indication = null,
                        onClick = onOpenMenu
                    )
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.Menu,
                        contentDescription = "Open menu",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            // Floating model selector pill
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = modelBg,
                shadowElevation = 0.dp,
                tonalElevation = 0.dp,
                border = BorderStroke(1.dp, modelBorder),
                modifier = Modifier
                    .weight(1f, fill = false)
                    .clip(RoundedCornerShape(20.dp))
                    .pressScale(titleInteraction)
                    .clickable(
                        interactionSource = titleInteraction,
                        indication = null
                    ) {
                        keyboardController?.hide()
                        onActiveMenuChange(if (isModelOpen) null else ChatHeaderMenu.MODEL)
                    }
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp)
                ) {
                    if (isThinking) {
                        BrandMark(
                            Modifier
                                .size(18.dp)
                                .neuronPulse(enabled = true)
                        )
                        Spacer(Modifier.width(6.dp))
                    } else {
                        Text(
                            text = "✦",
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold
                            ),
                            modifier = Modifier.padding(end = 6.dp)
                        )
                    }
                    val isAutoActive = selectedProviderId == ChatViewModel.AUTO_PROVIDER_ID ||
                        modelName == ChatViewModel.AUTO_MODEL_ID
                    val pillDisplayText = when {
                        !hasModels && modelName.isNullOrBlank() -> "Add a model"
                        isAutoActive -> {
                            val sub = autoResolvedModel?.let { shortModelName(it) }
                            if (!sub.isNullOrBlank()) "Auto · $sub" else "Auto (${routingMode.displayName})"
                        }
                        else -> shortModelName(modelName)
                    }
                    Text(
                        text = pillDisplayText,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.SemiBold
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 185.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Outlined.KeyboardArrowDown,
                        contentDescription = "Switch model",
                        modifier = Modifier
                            .size(16.dp)
                            .graphicsLayer { rotationZ = modelChevronRotation },
                        tint = if (isModelOpen) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Reasoning / Thinking Effort selector pill
            AnimatedVisibility(
                visible = availableEfforts.isNotEmpty(),
                enter = fadeIn(tween(180)) + expandHorizontally(tween(200, easing = NeuronMotion.PanelEnterEasing)),
                exit = fadeOut(tween(140)) + shrinkHorizontally(tween(160))
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = effortBg,
                    shadowElevation = 0.dp,
                    tonalElevation = 0.dp,
                    border = BorderStroke(1.dp, effortBorder),
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .pressScale(effortInteraction)
                        .clickable(
                            interactionSource = effortInteraction,
                            indication = null
                        ) {
                            keyboardController?.hide()
                            onActiveMenuChange(if (isEffortOpen) null else ChatHeaderMenu.EFFORT)
                        }
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Psychology,
                            contentDescription = "Reasoning effort",
                            modifier = Modifier.size(15.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = formatEffortBadge(selectedEffort),
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1
                        )
                        Spacer(Modifier.width(2.dp))
                        Icon(
                            imageVector = Icons.Outlined.KeyboardArrowDown,
                            contentDescription = "Select effort",
                            modifier = Modifier
                                .size(14.dp)
                                .graphicsLayer { rotationZ = effortChevronRotation },
                            tint = if (isEffortOpen) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Top-right quick tools toggle pill
        Surface(
            shape = CircleShape,
            color = toolsBg,
            border = BorderStroke(1.dp, toolsBorder),
            shadowElevation = 0.dp,
            tonalElevation = 0.dp,
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .pressScale(toolsInteraction)
                .clickable(
                    interactionSource = toolsInteraction,
                    indication = null
                ) {
                    keyboardController?.hide()
                    onActiveMenuChange(if (isToolsOpen) null else ChatHeaderMenu.TOOLS)
                }
        ) {
            Box(contentAlignment = Alignment.Center) {
                Crossfade(
                    targetState = isToolsOpen,
                    animationSpec = tween(150),
                    label = "toolsIconCrossfade"
                ) { open ->
                    Icon(
                        imageVector = if (open) Icons.Outlined.Close else Icons.Outlined.Apps,
                        contentDescription = "Quick tools (Workspace, Terminal & Live Browser)",
                        tint = if (open) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .size(19.dp)
                            .graphicsLayer { rotationZ = toolsRotation }
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatHeaderMenuOverlaySlot(
    viewModel: ChatViewModel,
    conversation: com.neuron.ai.core.conversation.Conversation?,
    defaultSelection: Pair<String, String>?,
    activeHeaderMenuState: MutableState<ChatHeaderMenu?>,
    onOpenWorkspace: () -> Unit,
    onOpenTerminal: () -> Unit,
    onOpenBrowser: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeMenu = activeHeaderMenuState.value
    val isDark = LocalAppDarkMode.current

    val dismiss = { activeHeaderMenuState.value = null }

    Box(modifier = modifier) {
        AnimatedVisibility(
            visible = activeMenu != null,
            enter = fadeIn(tween(180, easing = FastOutSlowInEasing)),
            exit = fadeOut(tween(145, easing = FastOutSlowInEasing))
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.scrim.copy(alpha = if (isDark) 0.44f else 0.24f))
                    .clickable(
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() }
                    ) { dismiss() }
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .imePadding()
                .padding(top = 56.dp, start = Spacing.md, end = Spacing.md)
        ) {
            // 1. Model Selector smooth spring panel
            AnimatedVisibility(
                visible = activeMenu == ChatHeaderMenu.MODEL,
                enter = NeuronMotion.floatingPanelEnter(TransformOrigin(0.32f, 0f)),
                exit = NeuronMotion.floatingPanelExit(TransformOrigin(0.32f, 0f)),
                modifier = Modifier.align(Alignment.TopStart)
            ) {
                val activeModelId = conversation?.modelId ?: defaultSelection?.second
                val activeProviderId = conversation?.providerId ?: defaultSelection?.first
                val activeAutoDisplay by viewModel.activeAutoModelDisplay.collectAsStateWithLifecycle()
                val routingPreference by viewModel.routingPreference.collectAsStateWithLifecycle()
                val lastRoutingDecision by viewModel.lastRoutingDecision.collectAsStateWithLifecycle()
                val mergedModelOptions by viewModel.mergedModelOptions.collectAsStateWithLifecycle()
                val localLoadState by viewModel.localLoadState.collectAsStateWithLifecycle()

                ModelSelectorPanelCard(
                    modelOptions = mergedModelOptions,
                    localLoadState = localLoadState,
                    selectedModelId = activeModelId,
                    selectedProviderId = activeProviderId,
                    autoResolvedModel = activeAutoDisplay ?: lastRoutingDecision?.selected?.displayName,
                    routingMode = routingPreference.mode,
                    onSelectRoutingMode = viewModel::setRoutingMode,
                    onSelectModel = { providerId, modelId ->
                        viewModel.setModel(providerId, modelId)
                        dismiss()
                    },
                    onDismiss = dismiss
                )
            }

            // 2. Reasoning Effort smooth spring panel
            AnimatedVisibility(
                visible = activeMenu == ChatHeaderMenu.EFFORT,
                enter = NeuronMotion.floatingPanelEnter(TransformOrigin(0.55f, 0f)),
                exit = NeuronMotion.floatingPanelExit(TransformOrigin(0.55f, 0f)),
                modifier = Modifier.align(Alignment.TopStart)
            ) {
                val activeModelId = conversation?.modelId ?: defaultSelection?.second
                val activeProviderId = conversation?.providerId ?: defaultSelection?.first
                val mergedModelOptions by viewModel.mergedModelOptions.collectAsStateWithLifecycle()
                val storedEffort by viewModel.selectedReasoningEffort.collectAsStateWithLifecycle()
                val activeOption = remember(mergedModelOptions, activeProviderId, activeModelId) {
                    if (activeProviderId == ChatViewModel.AUTO_PROVIDER_ID || activeModelId == ChatViewModel.AUTO_MODEL_ID) {
                        null
                    } else {
                        mergedModelOptions.firstOrNull {
                            (it.modelId == activeModelId || it.variantIdsByEffort.values.any { v -> v == activeModelId }) &&
                                (activeProviderId == null || it.providerId == activeProviderId)
                        }
                    }
                }
                val availableEfforts = activeOption?.supportedReasoningEfforts.orEmpty()
                val activeEffort = remember(storedEffort, availableEfforts) {
                    resolveEffortSelection(storedEffort, availableEfforts)
                }

                EffortSelectorPanelCard(
                    availableEfforts = availableEfforts,
                    selectedEffort = activeEffort,
                    onSelectEffort = { level ->
                        viewModel.setReasoningEffort(level)
                        dismiss()
                    }
                )
            }

            // 3. Quick Tools smooth spring panel (anchored top-right)
            AnimatedVisibility(
                visible = activeMenu == ChatHeaderMenu.TOOLS,
                enter = NeuronMotion.floatingPanelEnter(TransformOrigin(0.92f, 0f)),
                exit = NeuronMotion.floatingPanelExit(TransformOrigin(0.92f, 0f)),
                modifier = Modifier.align(Alignment.TopEnd)
            ) {
                val terminalEnabled by viewModel.terminalEnabled.collectAsStateWithLifecycle()
                val browserEnabled by viewModel.browserEnabled.collectAsStateWithLifecycle()
                val activeProj by viewModel.activeProject.collectAsStateWithLifecycle()
                val workspaceLabel = when (
                    if (conversation == null) {
                        com.neuron.ai.data.workspace.WorkspaceManagerImpl.APP_WORKSPACE_ID
                    } else {
                        conversation.workspaceId
                    }
                ) {
                    null -> activeProj?.name?.let { "$it (No folder)" } ?: "No workspace"
                    com.neuron.ai.data.workspace.WorkspaceManagerImpl.APP_WORKSPACE_ID ->
                        activeProj?.name?.let { "$it · App workspace" } ?: "App workspace"
                    else -> activeProj?.name?.let { "$it · Workspace" } ?: "Folder active"
                }

                QuickToolsPanelCard(
                    workspaceLabel = workspaceLabel,
                    hasWorkspace = conversation?.workspaceId != null,
                    terminalEnabled = terminalEnabled,
                    browserEnabled = browserEnabled,
                    onOpenWorkspace = {
                        dismiss()
                        onOpenWorkspace()
                    },
                    onOpenTerminal = {
                        dismiss()
                        onOpenTerminal()
                    },
                    onOpenBrowser = {
                        dismiss()
                        onOpenBrowser()
                    }
                )
            }
        }
    }
}

@Composable
private fun ModelSelectorPanelCard(
    modelOptions: List<ModelOption>,
    localLoadState: com.neuron.ai.data.local.LocalLoadState,
    selectedModelId: String?,
    selectedProviderId: String?,
    autoResolvedModel: String?,
    routingMode: com.neuron.ai.core.intelligence.RoutingMode,
    onSelectRoutingMode: (com.neuron.ai.core.intelligence.RoutingMode) -> Unit,
    onSelectModel: (providerId: String, modelId: String) -> Unit,
    onDismiss: () -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    val normalizedQuery = searchQuery.trim().lowercase()

    val localOptions = remember(modelOptions, normalizedQuery) {
        modelOptions.filter { option ->
            option.providerId == ChatViewModel.LOCAL_PROVIDER_ID &&
                (normalizedQuery.isEmpty() ||
                    (option.displayName ?: option.modelId).lowercase().contains(normalizedQuery))
        }
    }
    val cloudOptions = remember(modelOptions, normalizedQuery) {
        modelOptions.filter { option ->
            option.providerId != ChatViewModel.LOCAL_PROVIDER_ID &&
                (normalizedQuery.isEmpty() ||
                    option.modelId.lowercase().contains(normalizedQuery) ||
                    option.providerName.lowercase().contains(normalizedQuery))
        }
    }
    val showAutoCard = normalizedQuery.isEmpty() || "auto router".contains(normalizedQuery)
    val autoSelected = selectedProviderId == ChatViewModel.AUTO_PROVIDER_ID ||
        selectedModelId == ChatViewModel.AUTO_MODEL_ID

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 4.dp,
        shadowElevation = 8.dp,
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
        ),
        modifier = Modifier
            .fillMaxWidth(0.96f)
            .widthIn(min = 270.dp, max = 368.dp)
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() }
            ) { /* absorb panel background taps */ }
    ) {
        Column(modifier = Modifier.padding(top = Spacing.md, bottom = Spacing.sm)) {
            // Header row
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg, vertical = 2.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "✦",
                        style = MaterialTheme.typography.titleSmall.copy(
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        )
                    )
                    Text(
                        text = "Select Model",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                    )
                    if (modelOptions.isNotEmpty()) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                        ) {
                            Text(
                                text = "${modelOptions.size}",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = "Close model selector",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            if (modelOptions.size > 6) {
                Spacer(Modifier.height(6.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    border = BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.lg)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            textStyle = MaterialTheme.typography.bodySmall.copy(
                                color = MaterialTheme.colorScheme.onSurface
                            ),
                            modifier = Modifier.weight(1f),
                            decorationBox = { inner ->
                                if (searchQuery.isEmpty()) {
                                    Text(
                                        text = "Filter models or providers…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                                    )
                                }
                                inner()
                            }
                        )
                        if (searchQuery.isNotEmpty()) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = "Clear search",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .size(16.dp)
                                    .clickable { searchQuery = "" }
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            if (modelOptions.isEmpty()) {
                Text(
                    text = "No models yet — add a provider in Settings → AI Providers",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.md)
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 390.dp),
                    contentPadding = PaddingValues(bottom = Spacing.xs)
                ) {
                    if (showAutoCard) {
                        item(key = "auto-router-card") {
                            val autoInteraction = remember { MutableInteractionSource() }
                            val autoBg by animateColorAsState(
                                targetValue = if (autoSelected) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.52f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.34f)
                                },
                                animationSpec = tween(180),
                                label = "autoCardBg"
                            )
                            val autoBorder by animateColorAsState(
                                targetValue = if (autoSelected) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                                },
                                animationSpec = tween(180),
                                label = "autoCardBorder"
                            )
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = autoBg,
                                border = BorderStroke(1.dp, autoBorder),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = Spacing.md, vertical = 2.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .pressScale(autoInteraction, pressedScale = 0.985f)
                                    .clickable(
                                        interactionSource = autoInteraction,
                                        indication = null
                                    ) {
                                        onSelectModel(ChatViewModel.AUTO_PROVIDER_ID, ChatViewModel.AUTO_MODEL_ID)
                                    }
                            ) {
                                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                text = "✦ Auto Router",
                                                style = MaterialTheme.typography.bodyMedium.copy(
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                            )
                                            val autoSub = if (autoSelected && !autoResolvedModel.isNullOrBlank()) {
                                                "Active: ${shortModelName(autoResolvedModel)} · ${routingMode.displayName}"
                                            } else {
                                                "Intelligent routing (${routingMode.displayName})"
                                            }
                                            Text(
                                                text = autoSub,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        if (autoSelected) {
                                            Icon(
                                                Icons.Outlined.Check,
                                                contentDescription = "Selected",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        com.neuron.ai.core.intelligence.RoutingMode.entries.forEach { modeItem ->
                                            val activeMode = routingMode == modeItem
                                            val chipInteraction = remember { MutableInteractionSource() }
                                            val chipBg by animateColorAsState(
                                                targetValue = if (activeMode) MaterialTheme.colorScheme.primary
                                                else MaterialTheme.colorScheme.surface,
                                                animationSpec = tween(160),
                                                label = "routeChipBg"
                                            )
                                            val chipBorder by animateColorAsState(
                                                targetValue = if (activeMode) MaterialTheme.colorScheme.primary
                                                else MaterialTheme.colorScheme.outlineVariant,
                                                animationSpec = tween(160),
                                                label = "routeChipBorder"
                                            )
                                            Surface(
                                                shape = RoundedCornerShape(10.dp),
                                                color = chipBg,
                                                border = BorderStroke(1.dp, chipBorder),
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .pressScale(chipInteraction, pressedScale = 0.94f)
                                                    .clickable(
                                                        interactionSource = chipInteraction,
                                                        indication = null
                                                    ) {
                                                        onSelectRoutingMode(modeItem)
                                                        if (!autoSelected) {
                                                            onSelectModel(ChatViewModel.AUTO_PROVIDER_ID, ChatViewModel.AUTO_MODEL_ID)
                                                        }
                                                    }
                                            ) {
                                                Text(
                                                    text = modeItem.displayName,
                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                        fontWeight = if (activeMode) FontWeight.SemiBold else FontWeight.Medium
                                                    ),
                                                    color = if (activeMode) MaterialTheme.colorScheme.onPrimary
                                                    else MaterialTheme.colorScheme.onSurface,
                                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (localOptions.isNotEmpty()) {
                        item(key = "section-local-header") {
                            Text(
                                text = "ON-DEVICE",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = androidx.compose.ui.unit.TextUnit(0.8f, androidx.compose.ui.unit.TextUnitType.Sp)
                                ),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = Spacing.lg, vertical = 8.dp)
                            )
                        }
                        items(
                            items = localOptions,
                            key = { "local-${it.modelId}" }
                        ) { option ->
                            val selected = option.modelId == selectedModelId &&
                                selectedProviderId == ChatViewModel.LOCAL_PROVIDER_ID
                            val loadingThis = localLoadState is com.neuron.ai.data.local.LocalLoadState.Loading &&
                                localLoadState.modelId == option.modelId
                            val subtitle = when (localLoadState) {
                                is com.neuron.ai.data.local.LocalLoadState.Loading ->
                                    if (loadingThis) "Loading weights…" else "On-device GGUF"
                                is com.neuron.ai.data.local.LocalLoadState.Failed ->
                                    if (localLoadState.modelId == option.modelId) {
                                        "Load failed — ${localLoadState.reason}"
                                    } else "On-device GGUF"
                                is com.neuron.ai.data.local.LocalLoadState.Ready ->
                                    if (localLoadState.modelId == option.modelId) "Active in memory" else "On-device GGUF"
                                else -> "On-device GGUF"
                            }
                            val isError = localLoadState is com.neuron.ai.data.local.LocalLoadState.Failed &&
                                localLoadState.modelId == option.modelId

                            ModelOptionRow(
                                title = option.displayName ?: option.modelId.removePrefix("local-"),
                                subtitle = subtitle,
                                subtitleError = isError,
                                selected = selected,
                                onClick = { onSelectModel(option.providerId, option.modelId) },
                                modifier = Modifier.animateItem(
                                    fadeInSpec = tween(180),
                                    fadeOutSpec = tween(140),
                                    placementSpec = spring(dampingRatio = 0.85f, stiffness = 380f)
                                )
                            )
                        }
                    }

                    if (cloudOptions.isNotEmpty()) {
                        item(key = "section-cloud-header") {
                            Text(
                                text = "CLOUD MODELS",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = androidx.compose.ui.unit.TextUnit(0.8f, androidx.compose.ui.unit.TextUnitType.Sp)
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = Spacing.lg, vertical = 8.dp)
                            )
                        }
                        items(
                            items = cloudOptions,
                            key = { "cloud-${it.providerId}-${it.modelId}" }
                        ) { option ->
                            val selected = (option.modelId == selectedModelId ||
                                option.variantIdsByEffort.values.any { it == selectedModelId }) &&
                                (selectedProviderId == null || option.providerId == selectedProviderId)
                            ModelOptionRow(
                                title = shortModelName(option.modelId),
                                subtitle = option.providerName,
                                subtitleError = false,
                                selected = selected,
                                onClick = { onSelectModel(option.providerId, option.modelId) },
                                modifier = Modifier.animateItem(
                                    fadeInSpec = tween(180),
                                    fadeOutSpec = tween(140),
                                    placementSpec = spring(dampingRatio = 0.85f, stiffness = 380f)
                                )
                            )
                        }
                    }

                    if (!showAutoCard && localOptions.isEmpty() && cloudOptions.isEmpty()) {
                        item(key = "empty-filter") {
                            Text(
                                text = "No models match \"$searchQuery\"",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.md)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelOptionRow(
    title: String,
    subtitle: String,
    subtitleError: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val rowInteraction = remember { MutableInteractionSource() }
    val bgColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.56f)
        } else {
            Color.Transparent
        },
        animationSpec = tween(160),
        label = "modelRowBg"
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
        } else {
            Color.Transparent
        },
        animationSpec = tween(160),
        label = "modelRowBorder"
    )
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = bgColor,
        border = if (selected) BorderStroke(1.dp, borderColor) else null,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.md, vertical = 2.dp)
            .clip(RoundedCornerShape(14.dp))
            .pressScale(rowInteraction, pressedScale = 0.985f)
            .clickable(
                interactionSource = rowInteraction,
                indication = null,
                onClick = onClick
            )
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                    ),
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (subtitleError) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Outlined.Check,
                    contentDescription = "Selected",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun EffortSelectorPanelCard(
    availableEfforts: List<String>,
    selectedEffort: String?,
    onSelectEffort: (String) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 4.dp,
        shadowElevation = 8.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
        modifier = Modifier
            .widthIn(min = 210.dp, max = 270.dp)
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() }
            ) {}
    ) {
        Column(modifier = Modifier.padding(vertical = Spacing.sm)) {
            Text(
                text = "REASONING EFFORT",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = androidx.compose.ui.unit.TextUnit(0.8f, androidx.compose.ui.unit.TextUnitType.Sp)
                ),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = Spacing.lg, vertical = 6.dp)
            )
            availableEfforts.forEach { level ->
                val isSelected = level.equals(selectedEffort, ignoreCase = true)
                val itemInteraction = remember { MutableInteractionSource() }
                val bg by animateColorAsState(
                    targetValue = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.56f)
                    else Color.Transparent,
                    animationSpec = tween(160),
                    label = "effortItemBg"
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = bg,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.sm, vertical = 2.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .pressScale(itemInteraction, pressedScale = 0.97f)
                        .clickable(
                            interactionSource = itemInteraction,
                            indication = null
                        ) { onSelectEffort(level) }
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = formatEffortMenuLabel(level),
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                            ),
                            color = if (isSelected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Outlined.Check,
                                contentDescription = "Selected",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickToolsPanelCard(
    workspaceLabel: String,
    hasWorkspace: Boolean,
    terminalEnabled: Boolean,
    browserEnabled: Boolean,
    onOpenWorkspace: () -> Unit,
    onOpenTerminal: () -> Unit,
    onOpenBrowser: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 4.dp,
        shadowElevation = 8.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
        modifier = Modifier
            .widthIn(min = 240.dp, max = 285.dp)
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() }
            ) {}
    ) {
        Column(modifier = Modifier.padding(vertical = Spacing.sm)) {
            Text(
                text = "QUICK TOOLS",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = androidx.compose.ui.unit.TextUnit(0.8f, androidx.compose.ui.unit.TextUnitType.Sp)
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Spacing.lg, vertical = 6.dp)
            )
            QuickToolPanelRow(
                icon = Icons.Outlined.FolderOpen,
                title = "Workspace",
                subtitle = workspaceLabel,
                active = hasWorkspace,
                onClick = onOpenWorkspace
            )
            QuickToolPanelRow(
                icon = Icons.Outlined.Terminal,
                title = "Terminal",
                subtitle = if (terminalEnabled) "Shell active" else "Open command shell",
                active = terminalEnabled,
                onClick = onOpenTerminal
            )
            QuickToolPanelRow(
                icon = Icons.Outlined.Language,
                title = "Live Browser",
                subtitle = if (browserEnabled) "Autonomous browser" else "Watch & control webview",
                active = browserEnabled,
                onClick = onOpenBrowser
            )
        }
    }
}

@Composable
private fun QuickToolPanelRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    active: Boolean,
    onClick: () -> Unit
) {
    val rowInteraction = remember { MutableInteractionSource() }
    val tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = Color.Transparent,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.sm, vertical = 2.dp)
            .clip(RoundedCornerShape(14.dp))
            .pressScale(rowInteraction, pressedScale = 0.97f)
            .clickable(
                interactionSource = rowInteraction,
                indication = null,
                onClick = onClick
            )
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = tint.copy(alpha = 0.12f),
                modifier = Modifier.size(34.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

/**
 * Strips the provider/namespace prefix from a raw model id for display:
 * "openai/gpt-oss-120b" → "gpt-oss-120b", "accounts/fireworks/models/llama" →
 * "llama". The full id stays in use internally — this is label-only.
 */
private fun shortModelName(rawModelId: String?): String {
    if (rawModelId.isNullOrBlank()) return "Select a model"
    return rawModelId.substringAfterLast('/').ifBlank { rawModelId }
}

/**
 * One attachment tile for a [message] row — the sent-file strip in chat.
 * Images render the thumbnail; other files render a document tile with the
 * file name (never a fake preview).
 */
@Composable
private fun MessageAttachmentTile(attachment: Attachment) {
    val context = LocalContext.current
    Surface(
        shape = AttachmentTileShape,
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.size(64.dp)
    ) {
        if (attachment.isImage) {
            val file = remember(attachment.localPath) {
                java.io.File(context.filesDir, attachment.localPath)
            }
            com.neuron.ai.ui.components.NeuronAsyncImage(
                model = file,
                contentDescription = attachment.displayName,
                contentScale = ContentScale.Crop,
                minHeight = 64.dp,
                modifier = Modifier.fillMaxSize().clip(AttachmentTileShape)
            )
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.padding(6.dp)
            ) {
                Text(
                    text = "📄",
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = attachment.displayName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun UserMessageBubbleRow(
    message: Message,
    onEditAndResend: () -> Unit,
    onSelectText: () -> Unit
) {
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    var showMenu by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End
    ) {
        Column(horizontalAlignment = Alignment.End) {
            if (message.attachments.isNotEmpty()) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    modifier = Modifier.padding(bottom = Spacing.xs)
                ) {
                    message.attachments.take(4).forEach { attachment ->
                        MessageAttachmentTile(attachment)
                    }
                }
            }
            if (showMenu) {
                androidx.compose.material3.DropdownMenu(
                    expanded = true,
                    onDismissRequest = { showMenu = false }
                ) {
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text("Copy") },
                        leadingIcon = {
                            Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                        },
                        onClick = {
                            showMenu = false
                            clipboard.setText(androidx.compose.ui.text.AnnotatedString(message.content))
                        }
                    )
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text("Select text") },
                        leadingIcon = {
                            Icon(Icons.Outlined.TextFields, contentDescription = null, modifier = Modifier.size(18.dp))
                        },
                        onClick = {
                            showMenu = false
                            onSelectText()
                        }
                    )
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text("Edit & resend") },
                        leadingIcon = {
                            Icon(Icons.Outlined.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                        },
                        onClick = {
                            showMenu = false
                            onEditAndResend()
                        }
                    )
                }
            }
            val isDark = LocalAppDarkMode.current
            val bubbleShape = RoundedCornerShape(
                topStart = 20.dp,
                topEnd = 20.dp,
                bottomStart = 20.dp,
                bottomEnd = 6.dp
            )
            val bubbleGradient = if (isDark) {
                Brush.linearGradient(
                    listOf(Color(0xFF312E81), Color(0xFF4338CA), Color(0xFF4F46E5))
                )
            } else {
                Brush.linearGradient(
                    listOf(Color(0xFF4F46E5), Color(0xFF6366F1))
                )
            }
            Surface(
                shape = bubbleShape,
                color = Color.Transparent,
                shadowElevation = 0.dp,
                border = BorderStroke(
                    1.dp,
                    if (isDark) Color(0xFFA5B4FC).copy(alpha = 0.28f)
                    else Color.White.copy(alpha = 0.20f)
                ),
                modifier = Modifier
                    .widthIn(max = 316.dp)
                    .clip(bubbleShape)
                    .background(bubbleGradient)
                    .combinedClickable(
                        onClick = {},
                        onLongClick = { showMenu = true }
                    )
            ) {
                Text(
                    text = message.content,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        color = Color.White
                    ),
                    modifier = Modifier.padding(horizontal = Spacing.lg, vertical = 11.dp)
                )
            }
        }
    }
}

@Composable
private fun AssistantWorkHeaderRow(
    message: Message,
    persistedSteps: List<com.neuron.ai.core.conversation.AgentStepRecord>,
    replySpacing: ReplySpacingProfile,
    justFinished: Boolean,
    initialWorkExpanded: Boolean,
    onJustFinishedConsumed: (String) -> Unit,
    fullResultResolver: (String) -> String?
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = Spacing.sm, end = Spacing.sm)
    ) {
        val normalizedSteps = remember(persistedSteps) {
            if (persistedSteps.any { it.status == com.neuron.ai.core.conversation.AgentStepRecord.STATUS_RUNNING }) {
                markRunningStepsFailed(persistedSteps)
            } else {
                persistedSteps
            }
        }
        var workExpanded by rememberSaveable(message.id) {
            mutableStateOf(if (justFinished) initialWorkExpanded else false)
        }
        LaunchedEffect(message.id, justFinished) {
            if (justFinished) {
                if (workExpanded) {
                    kotlinx.coroutines.delay(140L)
                    workExpanded = false
                }
                onJustFinishedConsumed(message.id)
            }
        }
        AgentTurnHeader(
            elapsedMs = runDurationMs(
                steps = normalizedSteps,
                fallbackMs = message.metadata?.generationMs
            ),
            expanded = workExpanded,
            isLive = false,
            onToggle = { workExpanded = !workExpanded }
        )
        AnimatedVisibility(
            visible = workExpanded,
            enter = expandVertically(
                expandFrom = Alignment.Top,
                animationSpec = tween(240, easing = FastOutSlowInEasing)
            ) + fadeIn(tween(180)),
            exit = shrinkVertically(
                shrinkTowards = Alignment.Top,
                animationSpec = tween(300, easing = FastOutSlowInEasing)
            ) + fadeOut(tween(200))
        ) {
            AgentTimelineCard(
                steps = normalizedSteps,
                replySpacing = replySpacing,
                fullResultResolver = fullResultResolver,
                modifier = Modifier.padding(bottom = Spacing.xs)
            )
        }
    }
}

@Composable
private fun AssistantMarkdownChunkRow(
    item: ChatFeedChunker.AssistantMarkdownChunkItem,
    activeHighlightWord: String?,
    activeHighlightOccurrence: Int
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = Spacing.sm, end = Spacing.sm)
    ) {
        MarkdownBlocksView(
            blocks = item.blocks,
            spacing = item.replySpacing,
            highlightWord = activeHighlightWord,
            highlightOccurrence = activeHighlightOccurrence,
            selectable = false,
            studioFiles = item.studioFiles
        )
        if (item.bottomPadScale > 0f) {
            Spacer(Modifier.height(Spacing.sm * item.bottomPadScale))
        }
    }
}

@Composable
private fun AssistantFooterRow(
    item: ChatFeedChunker.AssistantFooterItem,
    isSpeakingThisMessage: Boolean,
    onReadAloud: () -> Unit,
    onRetryFromHere: () -> Unit,
    onFeedback: (Int) -> Unit,
    onRetryStronger: () -> Unit,
    comparisonImages: Map<String, String>,
    missingImages: Set<String>,
    onImagesNeeded: (List<String>) -> Unit,
    onShowSources: (List<com.neuron.ai.core.conversation.WebSource>) -> Unit,
    onForkChat: () -> Unit,
    onExportPdf: () -> Unit,
    onSelectText: () -> Unit,
    onOpenStudyDecks: () -> Unit,
    onContinueInterrupted: (() -> Unit)? = null
) {
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val message = item.message
    val replySpacing = item.replySpacing

    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = Spacing.sm, end = Spacing.sm)
    ) {
        message.metadata?.mediaGalleries
            ?.takeIf { it.isNotEmpty() }
            ?.let { galleries ->
                MediaGallerySection(
                    galleries = galleries,
                    modifier = Modifier.padding(top = Spacing.sm, bottom = Spacing.xs)
                )
            }
        message.metadata?.swarmTeams
            ?.takeIf { it.isNotEmpty() }
            ?.let { teams ->
                Column(
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                    modifier = Modifier.padding(top = Spacing.sm)
                ) {
                    teams.forEach { team -> TeamSwarmProgressCard(payload = team) }
                }
            }
        message.metadata?.generatedDocuments
            ?.takeIf { it.isNotEmpty() }
            ?.let { docs ->
                Column(
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                    modifier = Modifier.padding(top = Spacing.sm)
                ) {
                    docs.forEach { doc -> GeneratedDocumentCard(doc = doc) }
                }
            }
        message.metadata?.generated3dAssets
            ?.takeIf { it.isNotEmpty() }
            ?.let { assets ->
                Column(
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                    modifier = Modifier.padding(top = Spacing.sm)
                ) {
                    assets.forEach { asset -> Generated3DAssetCard(asset = asset) }
                }
            }
        message.metadata?.flashcardDecks
            ?.takeIf { it.isNotEmpty() }
            ?.let { decks ->
                Column(
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                    modifier = Modifier.padding(top = Spacing.sm)
                ) {
                    decks.forEach { deck ->
                        FlashcardDeckCard(payload = deck, onOpenStudyDecks = onOpenStudyDecks)
                    }
                }
            }
        message.metadata?.richRecommendations
            ?.takeIf { it.isNotEmpty() }
            ?.let { sets ->
                RichRecommendationSection(
                    recommendations = sets,
                    responseSpacing = replySpacing.paragraph,
                    imageUrls = comparisonImages,
                    missingQueries = missingImages,
                    onImagesNeeded = onImagesNeeded,
                    modifier = Modifier.padding(top = Spacing.md)
                )
            }

        val sources = remember(message.metadata) {
            ChatViewModel.extractSourcesFromMetadata(message.metadata)
        }
        if (sources.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = Spacing.xs, end = Spacing.xs),
                horizontalArrangement = Arrangement.End
            ) {
                SourcesBadge(
                    sources = sources,
                    onClick = { onShowSources(sources) }
                )
            }
        }

        if (message.metadata?.isInterrupted == true && onContinueInterrupted != null) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = Spacing.sm, bottom = Spacing.xs)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Stopped mid-turn · Progress saved",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    FilledTonalButton(
                        onClick = onContinueInterrupted,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier.height(30.dp)
                    ) {
                        Text("Continue", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }

        AssistantMessageBottomBar(
            isSpeakingThisMessage = isSpeakingThisMessage,
            cachedTokens = message.metadata?.cachedTokens,
            feedbackRating = message.metadata?.userFeedbackRating ?: 0,
            onCopy = {
                clipboard.setText(
                    androidx.compose.ui.text.AnnotatedString(
                        com.neuron.ai.core.conversation.PresentationLayout.stripMarkers(message.content)
                    )
                )
            },
            onReadAloud = onReadAloud,
            onRetry = onRetryFromHere,
            onFeedback = onFeedback,
            onRetryStronger = onRetryStronger,
            onForkChat = onForkChat,
            onExportPdf = onExportPdf,
            onSelectText = onSelectText
        )
    }
}

/**
 * Isolates high-frequency streaming token buffers, elapsed clocks, and live step updates
 * strictly inside the bottom LazyColumn item so ChatScreen and visible messages NEVER
 * recompose while streaming or scrolling.
 */
@Composable
private fun StreamingTurnSlot(
    viewModel: ChatViewModel,
    modelIdForError: String?,
    comparisonImages: Map<String, String>,
    missingImages: Set<String>,
    onShowSources: (List<com.neuron.ai.core.conversation.WebSource>) -> Unit,
    onOpenStudyDecks: () -> Unit,
    onOpenDebugConsole: (failedModelId: String?, failedReason: String?) -> Unit
) {
    val generation by viewModel.generationState.collectAsStateWithLifecycle()
    val liveRun by viewModel.liveAgentRun.collectAsStateWithLifecycle()
    val liveReplySpacing by viewModel.liveReplySpacing.collectAsStateWithLifecycle()
    val liveRichRecommendations by viewModel.liveRichRecommendations.collectAsStateWithLifecycle()
    val liveComparisonBlocks by viewModel.liveComparisonBlocks.collectAsStateWithLifecycle()
    val liveMediaGalleries by viewModel.liveMediaGalleries.collectAsStateWithLifecycle()
    val liveFlashcardDecks by viewModel.liveFlashcardDecks.collectAsStateWithLifecycle()
    val liveGeneratedDocuments by viewModel.liveGeneratedDocuments.collectAsStateWithLifecycle()
    val liveGenerated3dAssets by viewModel.liveGenerated3dAssets.collectAsStateWithLifecycle()
    val livePresentedItems by viewModel.livePresentedItems.collectAsStateWithLifecycle()
    val liveSwarmTeams by viewModel.liveSwarmTeams.collectAsStateWithLifecycle()
    val liveWebSources by viewModel.liveWebSources.collectAsStateWithLifecycle()
    val liveWorkExpanded by viewModel.liveWorkExpanded.collectAsStateWithLifecycle()

    when (val gen = generation) {
        is GenerationState.Streaming -> {
            LiveAgentTurn(
                run = liveRun,
                buffer = gen.buffer,
                replySpacing = liveReplySpacing,
                workExpanded = liveWorkExpanded,
                onToggleWorkExpanded = { viewModel.setLiveWorkExpanded(!liveWorkExpanded) },
                richRecommendations = liveRichRecommendations,
                comparisonBlocks = liveComparisonBlocks,
                mediaGalleries = liveMediaGalleries,
                flashcardDecks = liveFlashcardDecks,
                generatedDocuments = liveGeneratedDocuments,
                generated3dAssets = liveGenerated3dAssets,
                presentedItems = livePresentedItems,
                swarmTeams = liveSwarmTeams,
                liveWebSources = liveWebSources,
                comparisonImages = comparisonImages,
                missingImages = missingImages,
                onImagesNeeded = viewModel::requestComparisonImages,
                onShowSources = onShowSources,
                onOpenStudyDecks = onOpenStudyDecks
            )
        }
        is GenerationState.Failed -> {
            val diagnosticsAvailable = gen.error is NeuronError.Provider &&
                gen.openDiagnostics == true &&
                viewModel.localAiProvider != null
            FailedErrorCard(
                error = gen.error,
                displayName = modelIdForError,
                showDiagnostics = diagnosticsAvailable,
                onRetry = { viewModel.retry() },
                onDismiss = { viewModel.clearError() },
                onOpenDiagnostics = {
                    val failedModelId = (viewModel.localLoadState.value as? com.neuron.ai.data.local.LocalLoadState.Failed)?.modelId
                    onOpenDebugConsole(failedModelId, gen.error.message)
                }
            )
        }
        GenerationState.Idle -> Unit
    }
}

/**
 * The live turn is ONE agent surface: duration header → Thought/tools →
 * streaming answer. Both the old activity list and the new timeline records
 * arrive here through [AgentRunState].
 */
@Composable
private fun LiveAgentTurn(
    run: AgentRunState?,
    buffer: String,
    replySpacing: ReplySpacingProfile,
    workExpanded: Boolean = true,
    onToggleWorkExpanded: () -> Unit = {},
    richRecommendations: List<com.neuron.ai.core.conversation.RichRecommendationSet> = emptyList(),
    comparisonBlocks: List<com.neuron.ai.core.conversation.ComparisonPlacement> = emptyList(),
    mediaGalleries: List<com.neuron.ai.core.conversation.MediaGallerySet> = emptyList(),
    flashcardDecks: List<com.neuron.ai.core.study.FlashcardDeckPayload> = emptyList(),
    generatedDocuments: List<com.neuron.ai.core.doc.GeneratedDocumentInfo> = emptyList(),
    generated3dAssets: List<com.neuron.ai.core.studio3d.Studio3DAssetPayload> = emptyList(),
    presentedItems: List<com.neuron.ai.core.conversation.PresentedItemPlacement> = emptyList(),
    swarmTeams: List<com.neuron.ai.core.agent.SwarmProgressPayload> = emptyList(),
    liveWebSources: List<com.neuron.ai.core.conversation.WebSource> = emptyList(),
    comparisonImages: Map<String, String> = emptyMap(),
    missingImages: Set<String> = emptySet(),
    onImagesNeeded: (List<String>) -> Unit = {},
    onShowSources: ((List<com.neuron.ai.core.conversation.WebSource>) -> Unit)? = null,
    onOpenStudyDecks: () -> Unit = {}
) {
    Column(Modifier.fillMaxWidth()) {
        AgentTurnHeader(
            elapsedMs = run?.elapsedMs ?: 0L,
            expanded = workExpanded,
            isLive = true,
            onToggle = onToggleWorkExpanded
        )
        AnimatedVisibility(
            visible = workExpanded && run?.steps?.isNotEmpty() == true,
            enter = expandVertically(tween(200, easing = FastOutSlowInEasing)) + fadeIn(tween(160)),
            exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(120))
        ) {
            AgentTimelineCard(
                steps = run?.steps.orEmpty(),
                replySpacing = replySpacing,
                modifier = Modifier.padding(bottom = Spacing.xs)
            )
        }
        // A comparison fence that is still open or a partial [[present:... marker
        // is hidden while streaming so raw syntax never flickers on screen.
        val streamed = remember(buffer) { ComparisonBlocksParser.splitPendingStream(buffer) }
        val cleanVisible = remember(streamed.visible) {
            com.neuron.ai.core.conversation.PresentationLayout.stripPendingMarkerTail(streamed.visible)
        }
        if (comparisonBlocks.isEmpty() && presentedItems.isEmpty()) {
            StreamingBubble(
                text = cleanVisible,
                replySpacing = replySpacing,
                elapsedMs = run?.elapsedMs ?: 0L
            )
        } else {
            val segments = remember(streamed.visible, presentedItems, comparisonBlocks) {
                com.neuron.ai.core.conversation.PresentationLayout.buildSegments(
                    markdown = streamed.visible,
                    presentedItems = presentedItems,
                    legacyComparisons = comparisonBlocks,
                    stripTrailingPartialMarker = true
                )
            }
            Column(
                modifier = Modifier.padding(
                    start = Spacing.sm,
                    end = Spacing.sm,
                    top = Spacing.md
                ),
                verticalArrangement = Arrangement.spacedBy(Spacing.md * replySpacing.gap.blockGapScale)
            ) {
                segments.forEach { segment ->
                    when (segment) {
                        is com.neuron.ai.core.conversation.PresentationSegment.Text -> MarkdownText(
                            markdown = segment.text,
                            spacing = replySpacing,
                            selectable = false
                        )
                        is com.neuron.ai.core.conversation.PresentationSegment.Comparison -> ComparisonBlockWidget(
                            block = segment.block,
                            imageUrls = comparisonImages,
                            missingQueries = missingImages,
                            onImagesNeeded = onImagesNeeded
                        )
                        is com.neuron.ai.core.conversation.PresentationSegment.Presented -> PresentedPayloadCard(
                            payload = segment.placement.payload,
                            replySpacing = replySpacing,
                            comparisonImages = comparisonImages,
                            missingImages = missingImages,
                            onImagesNeeded = onImagesNeeded,
                            onOpenStudyDecks = onOpenStudyDecks
                        )
                    }
                }
            }
        }
        if (streamed.hasPendingBlock) {
            Column(Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xs)) {
                ComparisonStreamSkeleton(replySpacing)
            }
        }
        if (mediaGalleries.isNotEmpty()) {
            MediaGallerySection(
                galleries = mediaGalleries,
                modifier = Modifier.padding(top = Spacing.sm, start = Spacing.sm, end = Spacing.sm)
            )
        }
        if (swarmTeams.isNotEmpty()) {
            Column(
                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                modifier = Modifier.padding(top = Spacing.sm, start = Spacing.sm, end = Spacing.sm)
            ) {
                swarmTeams.forEach { team -> TeamSwarmProgressCard(payload = team) }
            }
        }
        if (generatedDocuments.isNotEmpty()) {
            Column(
                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                modifier = Modifier.padding(top = Spacing.sm, start = Spacing.sm, end = Spacing.sm)
            ) {
                generatedDocuments.forEach { doc -> GeneratedDocumentCard(doc = doc) }
            }
        }
        if (generated3dAssets.isNotEmpty()) {
            Column(
                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                modifier = Modifier.padding(top = Spacing.sm, start = Spacing.sm, end = Spacing.sm)
            ) {
                generated3dAssets.forEach { asset -> Generated3DAssetCard(asset = asset) }
            }
        }
        if (flashcardDecks.isNotEmpty()) {
            Column(
                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                modifier = Modifier.padding(top = Spacing.sm, start = Spacing.sm, end = Spacing.sm)
            ) {
                flashcardDecks.forEach { deck ->
                    FlashcardDeckCard(payload = deck, onOpenStudyDecks = onOpenStudyDecks)
                }
            }
        }
        if (richRecommendations.isNotEmpty()) {
            RichRecommendationSection(
                recommendations = richRecommendations,
                responseSpacing = replySpacing.paragraph,
                imageUrls = comparisonImages,
                missingQueries = missingImages,
                onImagesNeeded = onImagesNeeded,
                modifier = Modifier.padding(top = Spacing.md)
            )
        }
        // Interactive live Sources box at the bottom right
        if (liveWebSources.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = Spacing.xs, end = Spacing.sm),
                horizontalArrangement = Arrangement.End
            ) {
                SourcesBadge(
                    sources = liveWebSources,
                    onClick = { onShowSources?.invoke(liveWebSources) }
                )
            }
        }
    }
}

@Composable
private fun StreamingBubble(
    text: String,
    replySpacing: ReplySpacingProfile,
    elapsedMs: Long = 0L
) {
    val safeStreamingText = remember(text) {
        com.neuron.ai.ui.markdown.StreamingMarkdownSanitizer.sanitizeForStreaming(text)
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = Spacing.sm, end = Spacing.sm)
    ) {
        if (safeStreamingText.isEmpty()) {
            PreGenerationLoadingCard(elapsedMs = elapsedMs)
        } else {
            MarkdownText(markdown = safeStreamingText, spacing = replySpacing, streaming = true)
            BlinkingCaret()
        }
    }
}

@Composable
private fun PreGenerationLoadingCard(elapsedMs: Long) {
    val phases = remember {
        listOf(
            "Brewing thoughts…",
            "Cooking up a response…",
            "Thinking…",
            "Generating response…"
        )
    }
    var phaseIndex by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(1_800L)
            phaseIndex = (phaseIndex + 1) % phases.size
        }
    }

    val infiniteTransition = rememberInfiniteTransition(label = "preGenLoading")
    val dot1AlphaState = infiniteTransition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(550, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "dot1"
    )
    val dot2AlphaState = infiniteTransition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(550, delayMillis = 160, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "dot2"
    )
    val dot3AlphaState = infiniteTransition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(550, delayMillis = 320, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "dot3"
    )

    val skeletonPulseState = infiniteTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.72f,
        animationSpec = infiniteRepeatable(
            animation = tween(750, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "preGenSkeletonPulse"
    )

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.36f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                    modifier = Modifier.size(28.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.Psychology,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .size(17.dp)
                                .graphicsLayer {
                                    val pulse = skeletonPulseState.value
                                    val s = 0.94f + 0.12f * pulse
                                    scaleX = s
                                    scaleY = s
                                    alpha = 0.65f + 0.35f * pulse
                                }
                        )
                    }
                }

                Text(
                    text = phases[phaseIndex],
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val primaryColor = MaterialTheme.colorScheme.primary
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .graphicsLayer { alpha = dot1AlphaState.value }
                            .clip(CircleShape)
                            .background(primaryColor)
                    )
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .graphicsLayer { alpha = dot2AlphaState.value }
                            .clip(CircleShape)
                            .background(primaryColor)
                    )
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .graphicsLayer { alpha = dot3AlphaState.value }
                            .clip(CircleShape)
                            .background(primaryColor)
                    )
                }

                if (elapsedMs >= 1_000L) {
                    Text(
                        text = "${elapsedMs / 1_000L}s",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(
                    Modifier
                        .fillMaxWidth(0.85f)
                        .height(10.dp)
                        .graphicsLayer { alpha = skeletonPulseState.value }
                        .clip(MaterialTheme.shapes.small)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                )
                Box(
                    Modifier
                        .fillMaxWidth(0.62f)
                        .height(10.dp)
                        .graphicsLayer { alpha = skeletonPulseState.value * 0.88f }
                        .clip(MaterialTheme.shapes.small)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                )
            }
        }
    }
}

/** Small blinking caret under the streaming text — “still writing” signal. */
@Composable
private fun BlinkingCaret() {
    val transition = rememberInfiniteTransition(label = "caret")
    val alphaState = transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(500, easing = androidx.compose.animation.core.LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "caretAlpha"
    )
    Text(
        text = "▍",
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .padding(top = 2.dp)
            .graphicsLayer { alpha = alphaState.value }
    )
}

/**
 * The composer: attach, text input, and a single trailing action that
 * morphs with state (attach+send when idle, stop while streaming,
 * regenerate after a failure).
 */
@Composable
private fun AssistantMessageBottomBar(
    isSpeakingThisMessage: Boolean,
    cachedTokens: Int? = null,
    feedbackRating: Int = 0,
    onCopy: () -> Unit,
    onReadAloud: () -> Unit,
    onRetry: () -> Unit,
    onFeedback: ((Int) -> Unit)? = null,
    onRetryStronger: (() -> Unit)? = null,
    onForkChat: (() -> Unit)? = null,
    onExportPdf: (() -> Unit)? = null,
    onSelectText: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    var copied by remember { mutableStateOf(false) }
    val haptic = rememberHapticFeedback()

    LaunchedEffect(copied) {
        if (copied) {
            kotlinx.coroutines.delay(2000)
            copied = false
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = Spacing.xs, start = Spacing.xs),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(
            onClick = {
                haptic.confirmation()
                onCopy()
                copied = true
            },
            modifier = Modifier.size(32.dp)
        ) {
            Icon(
                imageVector = if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                contentDescription = if (copied) "Copied" else "Copy message",
                tint = if (copied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                modifier = Modifier.size(16.dp)
            )
        }

        IconButton(
            onClick = {
                haptic.click()
                onReadAloud()
            },
            modifier = Modifier.size(32.dp)
        ) {
            Icon(
                imageVector = if (isSpeakingThisMessage) Icons.Outlined.Stop else Icons.Outlined.VolumeUp,
                contentDescription = if (isSpeakingThisMessage) "Stop speaking" else "Read aloud",
                tint = if (isSpeakingThisMessage) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                modifier = Modifier.size(17.dp)
            )
        }

        IconButton(
            onClick = {
                haptic.click()
                onRetry()
            },
            modifier = Modifier.size(32.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.Refresh,
                contentDescription = "Retry from here",
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                modifier = Modifier.size(17.dp)
            )
        }

        if (onFeedback != null) {
            IconButton(
                onClick = {
                    haptic.click()
                    onFeedback(1)
                },
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    imageVector = if (feedbackRating > 0) Icons.Filled.ThumbUp else Icons.Outlined.ThumbUp,
                    contentDescription = "Helpful response",
                    tint = if (feedbackRating > 0) Color(0xFF10B981)
                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                    modifier = Modifier.size(15.dp)
                )
            }
            IconButton(
                onClick = {
                    haptic.click()
                    onFeedback(-1)
                },
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    imageVector = if (feedbackRating < 0) Icons.Filled.ThumbDown else Icons.Outlined.ThumbDown,
                    contentDescription = "Poor response",
                    tint = if (feedbackRating < 0) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                    modifier = Modifier.size(15.dp)
                )
            }
        }

        if (onForkChat != null || onExportPdf != null || onRetryStronger != null || onSelectText != null) {
            var showMoreMenu by remember { mutableStateOf(false) }
            Box {
                IconButton(
                    onClick = {
                        haptic.click()
                        showMoreMenu = true
                    },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.MoreVert,
                        contentDescription = "More message actions",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                        modifier = Modifier.size(16.dp)
                    )
                }
                if (showMoreMenu) {
                    DropdownMenu(
                        expanded = true,
                        onDismissRequest = { showMoreMenu = false }
                    ) {
                        if (onSelectText != null) {
                            DropdownMenuItem(
                                text = { Text("Select text") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Outlined.TextFields,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                },
                                onClick = {
                                    showMoreMenu = false
                                    haptic.click()
                                    onSelectText()
                                }
                            )
                        }
                        if (onRetryStronger != null) {
                            DropdownMenuItem(
                                text = { Text("Try stronger model") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Outlined.AutoAwesome,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                },
                                onClick = {
                                    showMoreMenu = false
                                    haptic.click()
                                    onRetryStronger()
                                }
                            )
                        }
                        if (onForkChat != null) {
                            DropdownMenuItem(
                                text = { Text("Branch chat from here") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Outlined.AccountTree,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                },
                                onClick = {
                                    showMoreMenu = false
                                    haptic.click()
                                    onForkChat()
                                }
                            )
                        }
                        if (onExportPdf != null) {
                            DropdownMenuItem(
                                text = { Text("Save as PDF") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Outlined.PictureAsPdf,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                },
                                onClick = {
                                    showMoreMenu = false
                                    haptic.click()
                                    onExportPdf()
                                }
                            )
                        }
                    }
                }
            }
        }

        if (cachedTokens != null && cachedTokens > 0) {
            val formatted = if (cachedTokens >= 1_000) {
                String.format(java.util.Locale.US, "%.1fk cached", cachedTokens / 1000f)
            } else {
                "$cachedTokens cached"
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.09f),
                modifier = Modifier.padding(start = 4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Bolt,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(11.dp)
                    )
                    Text(
                        text = formatted,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatBottomDockSection(
    viewModel: ChatViewModel,
    conversationId: String,
    draftState: MutableState<String>,
    editingMessageIdState: MutableState<String?>,
    isStreaming: Boolean,
    onSendComplete: () -> Unit,
    onAttach: () -> Unit,
    onToggleVoiceInput: () -> Unit,
    onCancelVoiceInput: () -> Unit,
    isVoiceListening: Boolean,
    isProcessingSpeech: Boolean,
    sttSessionStateFlow: StateFlow<SttSessionState>,
    audioLevelFlow: StateFlow<Float>,
    voiceFallbackNotice: VoiceFallbackNotice?,
    onDismissVoiceFallback: () -> Unit,
    permissionMode: String,
    onOpenTerminal: () -> Unit,
    onComposerFocusChange: (Boolean) -> Unit,
    onComposerInteract: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = rememberHapticFeedback()
    val draft by draftState
    val editingMessageId by editingMessageIdState
    val draftAttachments by viewModel.draftAttachments.collectAsStateWithLifecycle()
    val attachmentNotice by viewModel.attachmentNotice.collectAsStateWithLifecycle()
    val referencedConversations by viewModel.referencedConversations.collectAsStateWithLifecycle()
    val queuedMessage by viewModel.queuedMessage.collectAsStateWithLifecycle()
    val checkpointStatusMessage by viewModel.checkpointStatusMessage.collectAsStateWithLifecycle()
    val activeQuestionCard by viewModel.activeQuestionCard.collectAsStateWithLifecycle()
    val terminalEnabled by viewModel.terminalEnabled.collectAsStateWithLifecycle()
    val agentMode by viewModel.agentMode.collectAsStateWithLifecycle()
    val checkpointFileCount by viewModel.checkpointFileCount.collectAsStateWithLifecycle()

    Column(modifier = modifier) {
        if (editingMessageId != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg, vertical = Spacing.xs)
            ) {
                Text(
                    text = "Editing message",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = {
                        editingMessageIdState.value = null
                        draftState.value = ""
                    }
                ) { Text("Cancel") }
            }
        }

        attachmentNotice?.let { notice ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg, vertical = Spacing.xs)
            ) {
                Text(
                    text = notice,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = viewModel::clearAttachmentNotice) { Text("Dismiss") }
            }
        }

        if (draftAttachments.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg, vertical = Spacing.xs),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                draftAttachments.take(4).forEach { attachment ->
                    Box {
                        MessageAttachmentTile(attachment)
                        val removeInteraction = remember {
                            androidx.compose.foundation.interaction.MutableInteractionSource()
                        }
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .size(18.dp)
                                .align(Alignment.TopEnd)
                                .offset(x = 6.dp, y = (-6).dp)
                                .pressScale(removeInteraction, pressedScale = 0.8f)
                                .clickable(
                                    interactionSource = removeInteraction,
                                    indication = null
                                ) { viewModel.removeDraftAttachment(attachment.id) }
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = "Remove ${attachment.displayName}",
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.padding(3.dp)
                            )
                        }
                    }
                }
            }
        }

        if (referencedConversations.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                referencedConversations.take(3).forEach { ref ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Outlined.Forum, contentDescription = null, modifier = Modifier.size(12.dp))
                            Text(
                                text = "@${ref.title}",
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = "Remove @${ref.title}",
                                modifier = Modifier
                                    .size(14.dp)
                                    .clickable { viewModel.removeReferencedConversation(ref.id) }
                            )
                        }
                    }
                }
            }
        }

        val mentionMatch = remember(draft) {
            if (draft.contains('@')) MENTION_REGEX.find(draft) else null
        }
        if (mentionMatch != null) {
            val allConversations by viewModel.allConversations.collectAsStateWithLifecycle()
            val needle = mentionMatch.groupValues[1].trim().lowercase()
            val candidates = remember(draft, allConversations, conversationId) {
                allConversations
                    .filter { it.id != conversationId }
                    .filter { needle.isEmpty() || it.title.lowercase().contains(needle) }
                    .take(5)
            }
            if (candidates.isNotEmpty()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.lg, vertical = Spacing.xs),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(modifier = Modifier.padding(6.dp)) {
                        Text(
                            text = "Reference a past chat",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                        candidates.forEach { conv ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        viewModel.addReferencedConversation(conv)
                                        draftState.value = draft.removeRange(mentionMatch.range).trimEnd()
                                            .let { if (it.isEmpty()) "" else "$it " }
                                    }
                                    .padding(horizontal = 8.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Outlined.Forum, contentDescription = null, modifier = Modifier.size(15.dp))
                                Text(
                                    text = conv.title,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }
        }

        queuedMessage?.let { queued ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg, vertical = Spacing.xs)
            ) {
                Text(
                    text = "⏳ Queued: $queued",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (isStreaming) {
                    TextButton(onClick = viewModel::steerQueuedNow) { Text("Steer now") }
                }
                TextButton(onClick = viewModel::cancelQueuedMessage) { Text("Undo") }
            }
        }

        checkpointStatusMessage?.let { statusMsg ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg, vertical = 2.dp)
            ) {
                Text(
                    text = statusMsg,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = viewModel::dismissCheckpointStatus) { Text("OK") }
            }
        }

        var retainedQuestionCard by remember {
            mutableStateOf<com.neuron.ai.core.conversation.QuestionCardPayload?>(null)
        }
        LaunchedEffect(activeQuestionCard) {
            if (activeQuestionCard != null) {
                retainedQuestionCard = activeQuestionCard
            }
        }
        AnimatedVisibility(
            visible = activeQuestionCard != null,
            enter = expandVertically(
                expandFrom = Alignment.Bottom,
                animationSpec = tween(260, easing = FastOutSlowInEasing)
            ) + slideInVertically(
                initialOffsetY = { it / 3 },
                animationSpec = tween(260, easing = FastOutSlowInEasing)
            ) + fadeIn(tween(220)),
            exit = shrinkVertically(
                shrinkTowards = Alignment.Bottom,
                animationSpec = tween(200, easing = FastOutSlowInEasing)
            ) + slideOutVertically(
                targetOffsetY = { it / 4 },
                animationSpec = tween(200, easing = FastOutSlowInEasing)
            ) + fadeOut(tween(150))
        ) {
            val cardToShow = activeQuestionCard ?: retainedQuestionCard
            cardToShow?.let { card ->
                InteractiveQuestionCard(
                    payload = card,
                    onOptionSelected = { answer ->
                        viewModel.submitQuestionAnswer(answer)
                    },
                    onDismiss = viewModel::dismissQuestionCard,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.lg, vertical = Spacing.xs)
                )
            }
        }

        ComposerBar(
            draft = draft,
            onDraftChange = { draftState.value = it },
            onAttach = onAttach,
            onSend = {
                haptic.click()
                onSendComplete()
                val targetEditId = editingMessageId
                if (targetEditId != null) {
                    editingMessageIdState.value = null
                    viewModel.editAndResend(targetEditId, draft)
                } else {
                    viewModel.send(draft)
                }
                draftState.value = ""
            },
            onStop = {
                haptic.click()
                viewModel.stop()
            },
            onRegenerate = {
                haptic.click()
                viewModel.regenerate()
            },
            onToggleVoiceInput = {
                haptic.click()
                onToggleVoiceInput()
            },
            onCancelVoiceInput = {
                haptic.click()
                onCancelVoiceInput()
            },
            hasAttachments = draftAttachments.isNotEmpty(),
            isVoiceListening = isVoiceListening,
            isProcessingSpeech = isProcessingSpeech,
            sttSessionStateFlow = sttSessionStateFlow,
            audioLevelFlow = audioLevelFlow,
            voiceFallbackNotice = voiceFallbackNotice,
            onDismissVoiceFallback = onDismissVoiceFallback,
            permissionMode = permissionMode,
            agentMode = agentMode,
            onToggleAgentMode = viewModel::toggleAgentMode,
            checkpointFileCount = checkpointFileCount,
            onUndoCheckpoint = viewModel::undoLatestCheckpoint,
            terminalEnabled = terminalEnabled,
            onOpenTerminal = onOpenTerminal,
            isStreaming = isStreaming,
            onComposerFocusChange = onComposerFocusChange,
            onComposerInteract = onComposerInteract,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = Spacing.md, end = Spacing.md, top = 4.dp, bottom = 10.dp)
        )
    }
}

@Composable
private fun ComposerBar(
    draft: String,
    onDraftChange: (String) -> Unit,
    onAttach: () -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onRegenerate: () -> Unit,
    onToggleVoiceInput: () -> Unit = {},
    onCancelVoiceInput: () -> Unit = {},
    hasAttachments: Boolean = false,
    isVoiceListening: Boolean = false,
    isProcessingSpeech: Boolean = false,
    sttSessionStateFlow: StateFlow<SttSessionState>,
    audioLevelFlow: StateFlow<Float>,
    voiceFallbackNotice: VoiceFallbackNotice? = null,
    onDismissVoiceFallback: () -> Unit = {},
    permissionMode: String = "ask_when_needed",
    agentMode: com.neuron.ai.core.agent.AgentMode = com.neuron.ai.core.agent.AgentMode.ACT,
    onToggleAgentMode: () -> Unit = {},
    checkpointFileCount: Int = 0,
    onUndoCheckpoint: () -> Unit = {},
    terminalEnabled: Boolean = false,
    onOpenTerminal: () -> Unit = {},
    isStreaming: Boolean,
    onComposerFocusChange: (Boolean) -> Unit = {},
    onComposerInteract: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val keyboardController = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    var isFocused by remember { mutableStateOf(false) }

    val isVoiceActive = isVoiceListening || isProcessingSpeech
    val canSend = draft.isNotBlank() || hasAttachments
    val isEngaged = isFocused || canSend || isVoiceActive

    val composerShape = RoundedCornerShape(24.dp)
    val primaryColor = MaterialTheme.colorScheme.primary
    val tertiaryColor = MaterialTheme.colorScheme.tertiary
    // Permanent gradient outline all around the prompt box, cached across keystrokes.
    val borderWidth = if (isEngaged) 1.6.dp else 1.35.dp
    val borderBrush = remember(isVoiceActive, isEngaged, primaryColor, tertiaryColor) {
        if (isVoiceActive) {
            Brush.linearGradient(
                listOf(
                    primaryColor.copy(alpha = 0.92f),
                    Color(0xFF06B6D4).copy(alpha = 0.85f),
                    tertiaryColor.copy(alpha = 0.88f)
                )
            )
        } else {
            val alphaBoost = if (isEngaged) 0.88f else 0.58f
            Brush.linearGradient(
                listOf(
                    Color(0xFF8B5CF6).copy(alpha = alphaBoost),
                    Color(0xFF3B82F6).copy(alpha = alphaBoost * 0.9f),
                    Color(0xFF06B6D4).copy(alpha = alphaBoost)
                )
            )
        }
    }

    val modeBadge = when (permissionMode) {
        "ask_every_time" -> Triple("Strict", Icons.Outlined.Lock, Color(0xFFF59E0B))
        "fully_automated" -> Triple("Auto", Icons.Outlined.Bolt, Color(0xFF10B981))
        else -> Triple("Smart", Icons.Outlined.VerifiedUser, MaterialTheme.colorScheme.primary)
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        // Explicit fallback notice whenever AI / Cloud STT or TTS switches to System engine
        AnimatedVisibility(
            visible = voiceFallbackNotice != null,
            enter = expandVertically(tween(200)) + fadeIn(tween(200)),
            exit = shrinkVertically(tween(180)) + fadeOut(tween(150))
        ) {
            voiceFallbackNotice?.let { notice ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.85f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.WarningAmber,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = notice.bannerMessage,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = onDismissVoiceFallback,
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = "Dismiss fallback notice",
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                }
            }
        }

        val isDark = LocalAppDarkMode.current
        val composerSolidBg = if (isDark) Color(0xFF151821) else Color(0xFFFFFFFF)
        // Opaque crisp composer pill rendered with pure clip + background + border
        // (zero Material3 Surface RenderNode layer = zero black corner artifacts above IME,
        // while keeping the outer margins around the pill completely transparent).
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(composerShape)
                .background(composerSolidBg, composerShape)
                .border(borderWidth, borderBrush, composerShape)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Dedicated spacious live audio waveform strip above the input row (collects audioLevel strictly inside itself)
                AnimatedVisibility(
                    visible = isVoiceActive,
                    enter = expandVertically(tween(200)) + fadeIn(tween(180)),
                    exit = shrinkVertically(tween(160)) + fadeOut(tween(130))
                ) {
                    val sttSessionState by sttSessionStateFlow.collectAsStateWithLifecycle()
                    val audioLevel by audioLevelFlow.collectAsStateWithLifecycle()
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(
                                                if (isProcessingSpeech) MaterialTheme.colorScheme.tertiary
                                                else MaterialTheme.colorScheme.error
                                            )
                                            .neuronPulse(enabled = true)
                                    )
                                    val statusText = when (val st = sttSessionState) {
                                        is SttSessionState.Listening -> {
                                            val secs = (st.elapsedMs / 1000L).coerceAtLeast(0L)
                                            val timer = String.format(java.util.Locale.US, "%d:%02d", secs / 60, secs % 60)
                                            if (st.elapsedMs > 0L) "${st.engineLabel} · $timer" else st.engineLabel
                                        }
                                        is SttSessionState.Processing -> st.engineLabel
                                        SttSessionState.Idle -> "Listening…"
                                    }
                                    Text(
                                        text = statusText,
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if ((sttSessionState as? SttSessionState.Listening)?.isFallbackToSystem == true) {
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = MaterialTheme.colorScheme.secondaryContainer
                                        ) {
                                            Text(
                                                text = "Fallback → System",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }

                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(14.dp))
                                            .clickable(onClick = onCancelVoiceInput)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.Close,
                                                contentDescription = "Cancel voice input",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(14.dp)
                                            )
                                            Text(
                                                text = "Cancel",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    if (!isProcessingSpeech) {
                                        Surface(
                                            shape = RoundedCornerShape(14.dp),
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(14.dp))
                                                .clickable(onClick = onToggleVoiceInput)
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Outlined.Check,
                                                    contentDescription = "Finish voice input",
                                                    tint = MaterialTheme.colorScheme.onPrimary,
                                                    modifier = Modifier.size(14.dp)
                                                )
                                                Text(
                                                    text = "Done",
                                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                                    color = MaterialTheme.colorScheme.onPrimary
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            if (isProcessingSpeech) {
                                LinearProgressIndicator(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                )
                            } else {
                                AudioWaveformVisualizer(
                                    audioLevel = audioLevel,
                                    barCount = 28,
                                    maxHeight = 34.dp,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                        thickness = 0.7.dp
                    )
                }

                // Tier 1: Compact, ergonomic message input field
                BasicTextField(
                    value = draft,
                    onValueChange = onDraftChange,
                    minLines = 1,
                    maxLines = 5,
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        color = MaterialTheme.colorScheme.onSurface
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged {
                            isFocused = it.isFocused
                            onComposerFocusChange(it.isFocused)
                        }
                        .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 8.dp),
                    decorationBox = { innerTextField ->
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            if (draft.isEmpty()) {
                                Text(
                                    text = when {
                                        isProcessingSpeech -> "Transcribing speech…"
                                        isVoiceListening -> "Speak now…"
                                        else -> "Ask Neuron anything…"
                                    },
                                    style = MaterialTheme.typography.bodyLarge.copy(
                                        fontWeight = if (isVoiceActive) FontWeight.Medium else FontWeight.Normal
                                    ),
                                    color = if (isVoiceActive) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
                                    }
                                )
                            }
                            innerTextField()
                        }
                    }
                )

                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                    thickness = 0.6.dp,
                    modifier = Modifier.padding(horizontal = 14.dp)
                )

                // Tier 2: Purposeful action & status toolbar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 10.dp, top = 7.dp, bottom = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val attachInteraction = remember { MutableInteractionSource() }
                        val permInteraction = remember { MutableInteractionSource() }
                        val planActInteraction = remember { MutableInteractionSource() }

                        // + Attach & Capabilities trigger
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)),
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .pressScale(attachInteraction)
                                .clickable(
                                    interactionSource = attachInteraction,
                                    indication = null
                                ) {
                                    keyboardController?.hide()
                                    focusManager.clearFocus()
                                    onAttach()
                                }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Outlined.Add,
                                    contentDescription = "Attach and capabilities",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }

                        // Active Permission Mode interactive badge
                        val (modeLabel, modeIcon, modeAccent) = modeBadge
                        Surface(
                            shape = CircleShape,
                            color = modeAccent.copy(alpha = 0.10f),
                            border = BorderStroke(1.dp, modeAccent.copy(alpha = 0.25f)),
                            modifier = Modifier
                                .clip(CircleShape)
                                .pressScale(permInteraction)
                                .clickable(
                                    interactionSource = permInteraction,
                                    indication = null
                                ) {
                                    keyboardController?.hide()
                                    focusManager.clearFocus()
                                    onAttach()
                                }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Icon(
                                    imageVector = modeIcon,
                                    contentDescription = "Permission mode",
                                    tint = modeAccent,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = modeLabel,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = modeAccent,
                                    maxLines = 1
                                )
                            }
                        }

                        // Compact Plan / Act mode toggle pill (keeps same chat & cache warm!)
                        val isPlanMode = agentMode == com.neuron.ai.core.agent.AgentMode.PLAN
                        val planActAccent by animateColorAsState(
                            targetValue = if (isPlanMode) Color(0xFF6366F1) else MaterialTheme.colorScheme.onSurfaceVariant,
                            animationSpec = tween(180),
                            label = "planActAccent"
                        )
                        val planActBg by animateColorAsState(
                            targetValue = if (isPlanMode) Color(0xFF6366F1).copy(alpha = 0.14f)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            animationSpec = tween(180),
                            label = "planActBg"
                        )
                        val planActBorder by animateColorAsState(
                            targetValue = if (isPlanMode) Color(0xFF6366F1).copy(alpha = 0.45f)
                            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                            animationSpec = tween(180),
                            label = "planActBorder"
                        )
                        Surface(
                            shape = CircleShape,
                            color = planActBg,
                            border = BorderStroke(1.dp, planActBorder),
                            modifier = Modifier
                                .clip(CircleShape)
                                .pressScale(planActInteraction)
                                .clickable(
                                    interactionSource = planActInteraction,
                                    indication = null,
                                    onClick = onToggleAgentMode
                                )
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
                            ) {
                                Icon(
                                    imageVector = if (isPlanMode) Icons.Outlined.AccountTree else Icons.Outlined.Bolt,
                                    contentDescription = if (isPlanMode) "Plan mode (read-only)" else "Act mode",
                                    tint = planActAccent,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = if (isPlanMode) "Plan" else "Act",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = planActAccent,
                                    maxLines = 1
                                )
                            }
                        }

                        // Shell shortcut badge when terminal capability is enabled
                        if (terminalEnabled) {
                            val shellInteraction = remember { MutableInteractionSource() }
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .pressScale(shellInteraction)
                                    .clickable(
                                        interactionSource = shellInteraction,
                                        indication = null,
                                        onClick = onOpenTerminal
                                    )
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Terminal,
                                        contentDescription = "Open terminal",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = "Shell",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1
                                    )
                                }
                            }
                        }

                        // One-tap Turn Checkpoint rollback when files were mutated in the latest turn
                        if (checkpointFileCount > 0 && !isStreaming) {
                            val undoInteraction = remember { MutableInteractionSource() }
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .pressScale(undoInteraction)
                                    .clickable(
                                        interactionSource = undoInteraction,
                                        indication = null,
                                        onClick = onUndoCheckpoint
                                    )
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Refresh,
                                        contentDescription = "Undo latest AI file edit",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = "Undo ($checkpointFileCount)",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val micInteraction = remember { MutableInteractionSource() }
                        val stopInteraction = remember { MutableInteractionSource() }
                        val sendInteraction = remember { MutableInteractionSource() }
                        val sendReadyScale by animateFloatAsState(
                            targetValue = if (canSend) 1f else 0.90f,
                            animationSpec = spring(dampingRatio = 0.72f, stiffness = 440f),
                            label = "sendReadyScale"
                        )
                        val sendBgColor by animateColorAsState(
                            targetValue = if (canSend) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                            animationSpec = tween(180),
                            label = "sendBgColor"
                        )

                        Surface(
                            shape = CircleShape,
                            color = if (isVoiceActive) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                            },
                            border = BorderStroke(
                                1.dp,
                                if (isVoiceActive) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                            ),
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .pressScale(micInteraction)
                                .clickable(
                                    interactionSource = micInteraction,
                                    indication = null,
                                    enabled = !isProcessingSpeech,
                                    onClick = onToggleVoiceInput
                                )
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = if (isVoiceListening) Icons.Outlined.Stop else Icons.Outlined.Mic,
                                    contentDescription = if (isVoiceListening) "Finish voice input" else "Voice input",
                                    tint = if (isVoiceActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = if (isVoiceListening) Modifier.size(18.dp).neuronPulse(enabled = true) else Modifier.size(18.dp)
                                )
                            }
                        }

                        // Streaming: STOP first, send second when draft exists. Idle: send (zero SizeTransform relayout).
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (isStreaming) {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .pressScale(stopInteraction)
                                        .clickable(
                                            interactionSource = stopInteraction,
                                            indication = null,
                                            onClick = onStop
                                        )
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Outlined.Close,
                                            contentDescription = "Stop generating",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                            if (!isStreaming) {
                                Surface(
                                    shape = CircleShape,
                                    color = sendBgColor,
                                    modifier = Modifier
                                        .size(36.dp)
                                        .graphicsLayer {
                                            scaleX = sendReadyScale
                                            scaleY = sendReadyScale
                                        }
                                        .clip(CircleShape)
                                        .pressScale(sendInteraction)
                                        .clickable(
                                            interactionSource = sendInteraction,
                                            indication = null,
                                            enabled = canSend,
                                            onClick = onSend
                                        )
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.Send,
                                            contentDescription = "Send",
                                            tint = if (canSend) MaterialTheme.colorScheme.onPrimary
                                            else MaterialTheme.colorScheme.outline.copy(alpha = 0.75f),
                                            modifier = Modifier.size(17.dp)
                                        )
                                    }
                                }
                            } else if (canSend) {
                                Spacer(Modifier.width(4.dp))
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .pressScale(sendInteraction)
                                        .clickable(
                                            interactionSource = sendInteraction,
                                            indication = null,
                                            onClick = onSend
                                        )
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.Send,
                                            contentDescription = "Queue message",
                                            tint = MaterialTheme.colorScheme.onPrimary,
                                            modifier = Modifier.size(17.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } // Column (inner Surface content)
        } // Surface
    } // Column (outer ComposerBar)
}

@Composable
private fun FailedErrorCard(
    error: NeuronError,
    displayName: String?,
    showDiagnostics: Boolean,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    onOpenDiagnostics: () -> Unit
) {
    // One durable error card per failed turn — the app never crashes; the
    // raw provider message is shown so the user can see what actually failed
    // (load reason / thermal / empty response / capability refusal / …).
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
        tonalElevation = 3.dp
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(Spacing.md)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Outlined.ErrorOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(Spacing.sm))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Generation failed",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    displayName?.let { name ->
                        Text(
                            text = "for $name",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.7f)
                        )
                    }
                }
            }

            Spacer(Modifier.height(Spacing.sm))

            Text(
                text = error.message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.padding(bottom = Spacing.sm)
            )

            val errorButtonColors = ButtonDefaults.textButtonColors(
                contentColor = MaterialTheme.colorScheme.onErrorContainer
            )

            if (showDiagnostics) {
                TextButton(
                    onClick = onOpenDiagnostics,
                    colors = errorButtonColors,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("See why ▸ go to Debug console")
                }
                Spacer(Modifier.height(Spacing.xs))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onDismiss, colors = errorButtonColors) { Text("Dismiss") }
                Spacer(Modifier.width(Spacing.sm))
                TextButton(onClick = onRetry, colors = errorButtonColors) { Text("Retry") }
            }
        }
    }
}

private fun resolveEffortSelection(stored: String?, available: List<String>): String? =
    ChatViewModel.resolveValidEffort(stored, available)

private fun formatEffortBadge(effort: String?): String = when (effort?.lowercase()?.trim()) {
    "minimal" -> "Min"
    "low" -> "Low"
    "medium" -> "Med"
    "high" -> "High"
    "xhigh" -> "XHigh"
    "max" -> "Max"
    "none", "off" -> "Off"
    else -> effort?.replaceFirstChar { it.uppercase() } ?: "Med"
}

private val MENTION_REGEX = Regex("""(?:^|\s)@([^\s@]{0,24})$""")
private val AttachmentTileShape = RoundedCornerShape(10.dp)
private val JumpToLatestShape = RoundedCornerShape(50)

@Composable
private fun ChatTopAuraSlot(
    listState: androidx.compose.foundation.lazy.LazyListState,
    auraPulseState: androidx.compose.runtime.IntState,
    hasChatMessages: Boolean,
    isDrawerVisibleState: State<Boolean>?,
    overlayOpen: Boolean,
    modifier: Modifier = Modifier
) {
    val paused by remember(listState, isDrawerVisibleState, overlayOpen) {
        androidx.compose.runtime.derivedStateOf {
            listState.isScrollInProgress || overlayOpen || (isDrawerVisibleState?.value == true)
        }
    }
    TopHeaderAura(
        interactionPulseState = auraPulseState,
        hasMessages = hasChatMessages,
        paused = paused,
        modifier = modifier
    )
}

@Composable
private fun ChatBottomAuraSlot(
    listState: androidx.compose.foundation.lazy.LazyListState,
    focusEngagedState: State<Boolean>,
    hasDraftTextState: State<Boolean>,
    auraPulseState: androidx.compose.runtime.IntState,
    hasChatMessages: Boolean,
    isDrawerVisibleState: State<Boolean>?,
    overlayOpen: Boolean,
    modifier: Modifier = Modifier
) {
    val paused by remember(listState, isDrawerVisibleState, overlayOpen) {
        androidx.compose.runtime.derivedStateOf {
            listState.isScrollInProgress || overlayOpen || (isDrawerVisibleState?.value == true)
        }
    }
    ComposerBottomAura(
        focusEngaged = focusEngagedState.value || hasDraftTextState.value,
        interactionPulseState = auraPulseState,
        hasMessages = hasChatMessages,
        paused = paused,
        modifier = modifier
    )
}

@Composable
private fun CenteredScrollableHeroViewport(
    topPadding: androidx.compose.ui.unit.Dp,
    bottomPadding: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Layout(
        modifier = modifier,
        content = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(top = topPadding, bottom = bottomPadding),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                content()
            }
        }
    ) { measurables, constraints ->
        val placeable = measurables[0].measure(constraints.copy(minHeight = 0))
        val yOffset = ((constraints.maxHeight - placeable.height) / 2).coerceAtLeast(0)
        layout(constraints.maxWidth, constraints.maxHeight) {
            placeable.placeRelative(0, yOffset)
        }
    }
}

@Composable
private fun ChatJumpToLatestFab(
    listState: androidx.compose.foundation.lazy.LazyListState,
    onJump: () -> Unit,
    modifier: Modifier = Modifier
) {
    val showJumpToLatest by remember {
        androidx.compose.runtime.derivedStateOf { listState.canScrollForward }
    }
    androidx.compose.animation.AnimatedVisibility(
        visible = showJumpToLatest,
        enter = fadeIn(tween(140)) + slideInVertically(tween(180)) { it / 2 },
        exit = fadeOut(tween(120)) + slideOutVertically(tween(160)) { it / 2 },
        modifier = modifier
            .zIndex(4f)
            .padding(end = Spacing.lg, bottom = Spacing.sm)
    ) {
        Surface(
            onClick = onJump,
            shape = JumpToLatestShape,
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.96f),
            tonalElevation = 2.dp,
            shadowElevation = 2.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
            modifier = Modifier.size(MinTouchTarget)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.KeyboardArrowDown,
                    contentDescription = "Jump to latest",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

private fun formatEffortMenuLabel(effort: String): String = when (effort.lowercase().trim()) {
    "minimal" -> "Minimal"
    "low" -> "Low"
    "medium" -> "Medium"
    "high" -> "High"
    "xhigh" -> "Extra High"
    "max" -> "Max"
    "none", "off" -> "Off"
    else -> effort.replaceFirstChar { it.uppercase() }
}
