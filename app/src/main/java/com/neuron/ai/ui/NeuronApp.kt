package com.neuron.ai.ui

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.navigation.NavController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.navigation.NavType
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.chat.ChatScreen
import com.neuron.ai.ui.conversations.ConversationsScreen
import com.neuron.ai.ui.drawer.AppDrawer
import com.neuron.ai.ui.navigation.Routes
import com.neuron.ai.ui.permissions.PermissionDialogHost
import com.neuron.ai.ui.providers.ProvidersScreen
import com.neuron.ai.ui.providers.ProviderEditScreen
import com.neuron.ai.ui.settings.LocalModelSettingsScreen
import com.neuron.ai.ui.settings.SettingsScreen
import com.neuron.ai.ui.tasks.TasksScreen
import kotlinx.coroutines.launch

/**
 * App shell: a hamburger drawer wraps the whole NavHost so every screen gets
 * the sidebar. The drawer's chat list always reflects the conversation repo.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NeuronApp(
    container: AppContainer,
    pendingNavigationRoute: kotlinx.coroutines.flow.StateFlow<String?>? = null,
    onConsumePendingRoute: () -> Unit = {}
) {
    val navController = rememberNavController()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var activeConversationId by rememberSaveable { mutableStateOf<String?>(null) }

    androidx.compose.runtime.LaunchedEffect(pendingNavigationRoute) {
        pendingNavigationRoute?.collect { route ->
            if (!route.isNullOrBlank()) {
                navController.navigate(route) {
                    launchSingleTop = true
                }
                onConsumePendingRoute()
            }
        }
    }

    val openDrawer: () -> Unit = remember(scope, drawerState) {
        { scope.launch { drawerState.open() } }
    }
    val closeDrawerAnd: (() -> Unit) -> Unit = remember(scope, drawerState) {
        { action ->
            scope.launch {
                drawerState.close()
                action()
            }
        }
    }
    val isDrawerVisibleState = remember(drawerState) {
        derivedStateOf {
            drawerState.currentValue != DrawerValue.Closed ||
                drawerState.targetValue != DrawerValue.Closed
        }
    }

    val drawerContent: @Composable () -> Unit = remember(container, navController, closeDrawerAnd) {
        {
            AppDrawer(
                container = container,
                activeConversationId = activeConversationId,
                isDrawerVisibleState = isDrawerVisibleState,
                onOpenChat = { conversationId ->
                    closeDrawerAnd { navController.navigate(Routes.chat(conversationId)) }
                },
                onNewChat = {
                    closeDrawerAnd {
                        // Drop the old HOME entry (and anything above it) so a new
                        // chat starts fresh — no stacked screens, a brand-new
                        // conversation id each time.
                        navController.popBackStack(Routes.HOME, inclusive = true)
                        navController.navigate(Routes.HOME) { launchSingleTop = true }
                    }
                },
                onOpenSettings = {
                    closeDrawerAnd { navController.navigate(Routes.SETTINGS) }
                },
                onOpenTerminal = {
                    closeDrawerAnd { navController.navigate(Routes.TERMINAL) }
                }
            )
        }
    }

    val initialSetupSnapshot = remember(container) {
        container.settingsRepository.initialSetupCompletedSnapshot()
    }
    val initialSetupCompleted by container.settingsRepository.hasCompletedInitialSetup
        .collectAsStateWithLifecycle(initialValue = initialSetupSnapshot)

    var drawerGesturesEnabled by remember { mutableStateOf(true) }
    DisposableEffect(navController) {
        val listener = NavController.OnDestinationChangedListener { _, dest, _ ->
            val route = dest.route
            drawerGesturesEnabled = route == Routes.HOME ||
                route == Routes.CHAT ||
                route == Routes.CHAT_NEW_PROMPT
        }
        navController.addOnDestinationChangedListener(listener)
        onDispose { navController.removeOnDestinationChangedListener(listener) }
    }

    val onPopBack: () -> Unit = remember(navController) { { navController.popBackStack() } }
    val onNavSettings: () -> Unit = remember(navController) { { navController.navigate(Routes.SETTINGS) } }
    val onNavConversations: () -> Unit = remember(navController) { { navController.navigate(Routes.CONVERSATIONS) } }
    val onNavTerminal: () -> Unit = remember(navController) { { navController.navigate(Routes.TERMINAL) } }
    val onNavStudyDecks: () -> Unit = remember(navController) { { navController.navigate(Routes.STUDY_DECKS) } }
    val onNavChat: (String) -> Unit = remember(navController) { { cid -> navController.navigate(Routes.chat(cid)) } }
    val onNavDebugConsole: (String?, String?) -> Unit = remember(navController) {
        { failedModelId, reason ->
            navController.navigate(Routes.debugConsole(failedModelId = failedModelId, reason = reason))
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = drawerGesturesEnabled,
        drawerContent = { drawerContent() }
    ) {
        // Every screen paints the APP theme background here at the root —
        // screens themselves (chat, settings) have transparent roots, so
        // without this the XML window (which follows SYSTEM night mode, not
        // the app theme setting) bleeds through as white in app-dark mode.
        // The matching CONTENT color is provided globally too: Compose only
        // sets LocalContentColor inside a Surface, and texts outside one
        // (settings rows, chat header area) otherwise keep the black default
        // and vanish on the dark background.
        CompositionLocalProvider(
            LocalContentColor provides MaterialTheme.colorScheme.onBackground
        ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
        ) {
        PermissionDialogHost(container.permissionManager) {
            com.neuron.ai.ui.update.UpdatePromptGate(
                container = container,
                onOpenUpdate = { navController.navigate(Routes.APP_UPDATE) }
            )
            val isSetupDone = initialSetupCompleted
            if (isSetupDone == null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                )
            } else {
                val startDest = if (!isSetupDone) Routes.ONBOARDING else Routes.HOME
                val quizScope = androidx.compose.runtime.rememberCoroutineScope()
                val onQuizSaveResult: (com.neuron.ai.core.study.QuizSpec, Double) -> Unit =
                    remember(container, quizScope) {
                        { spec, pct ->
                            quizScope.launch {
                                container.quizRepository.recordAttempt(spec, pct)
                            }
                        }
                    }
                val onOpenQuizArena: () -> Unit = remember(navController) {
                    { navController.navigate(Routes.QUIZ_ARENA) }
                }
                androidx.compose.runtime.CompositionLocalProvider(
                    com.neuron.ai.ui.study.LocalQuizSaveResult provides onQuizSaveResult,
                    com.neuron.ai.ui.study.LocalOpenQuizArena provides onOpenQuizArena
                ) {
                val navEasing = remember { CubicBezierEasing(0.2f, 0f, 0f, 1f) }
                NavHost(
                    navController = navController,
                    startDestination = startDest,
                    enterTransition = {
                        slideInHorizontally(tween(220, easing = navEasing)) { it / 5 } +
                            fadeIn(tween(150, easing = FastOutSlowInEasing), initialAlpha = 0.88f)
                    },
                    exitTransition = {
                        slideOutHorizontally(tween(200, easing = navEasing)) { -it / 8 } +
                            fadeOut(tween(150, easing = FastOutSlowInEasing), targetAlpha = 0.92f)
                    },
                    popEnterTransition = {
                        slideInHorizontally(tween(200, easing = navEasing)) { -it / 8 } +
                            fadeIn(tween(140, easing = FastOutSlowInEasing), initialAlpha = 0.90f)
                    },
                    popExitTransition = {
                        slideOutHorizontally(tween(220, easing = navEasing)) { it / 5 } +
                            fadeOut(tween(160, easing = FastOutSlowInEasing))
                    }
                ) {
                composable(Routes.HOME) {
                    // Unified chat surface: "Home" IS the chat screen. A fresh
                    // conversation id is minted per visit; the ViewModel lazily
                    // creates the backing conversation with THIS id on first
                    // send or capability change. One screen — the composer (+
                    // icon included) is identical from the very first frame.
                    val newChatId = rememberSaveable { java.util.UUID.randomUUID().toString() }
                    LaunchedEffect(newChatId) { activeConversationId = newChatId }
                    ChatScreen(
                        container = container,
                        conversationId = newChatId,
                        isDrawerVisibleState = isDrawerVisibleState,
                        onOpenMenu = openDrawer,
                        onOpenSettings = onNavSettings,
                        onOpenConversations = onNavConversations,
                        onOpenTerminalScreen = onNavTerminal,
                        onOpenBrowserScreen = remember(navController, newChatId) {
                            { navController.navigate(Routes.liveBrowser(newChatId)) }
                        },
                        onOpenWorkspaceScreen = remember(navController, newChatId) {
                            { navController.navigate(Routes.workspace(newChatId)) }
                        },
                        onOpenChat = onNavChat,
                        onOpenStudyDecks = onNavStudyDecks,
                        onOpenDebugConsole = onNavDebugConsole
                    )
                }

                composable(Routes.CHAT) { entry ->
                    val conversationId =
                        entry.arguments?.getString("conversationId").orEmpty()
                    LaunchedEffect(conversationId) {
                        if (conversationId.isNotBlank()) activeConversationId = conversationId
                    }
                    ChatScreen(
                        container = container,
                        conversationId = conversationId,
                        isDrawerVisibleState = isDrawerVisibleState,
                        onOpenMenu = openDrawer,
                        onOpenSettings = onNavSettings,
                        onOpenConversations = onNavConversations,
                        onOpenTerminalScreen = onNavTerminal,
                        onOpenBrowserScreen = remember(navController, conversationId) {
                            { navController.navigate(Routes.liveBrowser(conversationId)) }
                        },
                        onOpenWorkspaceScreen = remember(navController, conversationId) {
                            { navController.navigate(Routes.workspace(conversationId)) }
                        },
                        onOpenChat = onNavChat,
                        onOpenStudyDecks = onNavStudyDecks,
                        onOpenDebugConsole = onNavDebugConsole
                    )
                }

                composable(
                    route = Routes.CHAT_NEW_PROMPT,
                    arguments = listOf(navArgument("prompt") {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = null
                    })
                ) { entry ->
                    val newChatId = rememberSaveable { java.util.UUID.randomUUID().toString() }
                    LaunchedEffect(newChatId) { activeConversationId = newChatId }
                    val initialPrompt = entry.arguments?.getString("prompt")
                    ChatScreen(
                        container = container,
                        conversationId = newChatId,
                        initialPrompt = initialPrompt,
                        isDrawerVisibleState = isDrawerVisibleState,
                        onOpenMenu = openDrawer,
                        onOpenSettings = onNavSettings,
                        onOpenConversations = onNavConversations,
                        onOpenTerminalScreen = onNavTerminal,
                        onOpenBrowserScreen = remember(navController, newChatId) {
                            { navController.navigate(Routes.liveBrowser(newChatId)) }
                        },
                        onOpenWorkspaceScreen = remember(navController, newChatId) {
                            { navController.navigate(Routes.workspace(newChatId)) }
                        },
                        onOpenChat = onNavChat,
                        onOpenStudyDecks = onNavStudyDecks,
                        onOpenDebugConsole = onNavDebugConsole
                    )
                }

                composable(Routes.SETTINGS) {
                    SettingsScreen(
                        container = container,
                        onBack = onPopBack,
                        onOpenPersonalIntelligence = remember(navController) { { navController.navigate(Routes.PERSONAL_INTELLIGENCE) } },
                        onOpenProviders = remember(navController) { { navController.navigate(Routes.PROVIDERS) } },
                        onOpenLocalAi = remember(navController) { { navController.navigate(Routes.LOCAL_AI) } },
                        onOpenConnectedApps = remember(navController) { { navController.navigate(Routes.CONNECTED_APPS) } },
                        onOpenAppUpdate = remember(navController) { { navController.navigate(Routes.APP_UPDATE) } },
                        onOpenVoiceSettings = remember(navController) { { navController.navigate(Routes.VOICE_SETTINGS) } },
                        onOpenNotifications = remember(navController) { { navController.navigate(Routes.NOTIFICATIONS) } },
                        onOpenSchedules = remember(navController) { { navController.navigate(Routes.SCHEDULES) } },
                        onOpenOnboarding = remember(navController) { { navController.navigate(Routes.ONBOARDING) } },
                        onOpenTerminal = onNavTerminal,
                        onOpenAdbWireless = remember(navController) { { navController.navigate(Routes.ADB_WIRELESS) } },
                        onOpenDebugConsole = remember(navController) { { navController.navigate(Routes.debugConsole()) } },
                        onOpenVaultBackup = remember(navController) { { navController.navigate(Routes.VAULT_BACKUP) } },
                        onOpenModelIntelligence = remember(navController) { { navController.navigate(Routes.MODEL_INTELLIGENCE) } },
                        onOpenAutoRouting = remember(navController) { { navController.navigate(Routes.AUTO_ROUTING) } }
                    )
                }

                composable(Routes.MODEL_INTELLIGENCE) {
                    com.neuron.ai.ui.settings.ModelIntelligenceScreen(
                        container = container,
                        onBack = { navController.popBackStack() }
                    )
                }

                composable(Routes.AUTO_ROUTING) {
                    com.neuron.ai.ui.settings.AutoRoutingScreen(
                        container = container,
                        onBack = { navController.popBackStack() }
                    )
                }

                composable(Routes.VAULT_BACKUP) {
                    com.neuron.ai.ui.settings.VaultBackupScreen(
                        container = container,
                        onBack = { navController.popBackStack() }
                    )
                }

                composable(Routes.NOTIFICATIONS) {
                    com.neuron.ai.ui.settings.NotificationsScreen(
                        container = container,
                        onBack = { navController.popBackStack() }
                    )
                }

                composable(Routes.SCHEDULES) {
                    com.neuron.ai.ui.tasks.SchedulesScreen(
                        container = container,
                        onBack = { navController.popBackStack() },
                        onOpenChat = { cid -> navController.navigate(Routes.chat(cid)) }
                    )
                }

                composable(Routes.PERSONAL_INTELLIGENCE) {
                    com.neuron.ai.ui.settings.PersonalIntelligenceScreen(
                        container = container,
                        onBack = { navController.popBackStack() },
                        onOpenCustomInstructions = { navController.navigate(Routes.CUSTOM_INSTRUCTIONS) },
                        onOpenSkills = { navController.navigate(Routes.SKILLS) },
                        onOpenMemory = { navController.navigate(Routes.MEMORY) },
                        onOpenMcp = { navController.navigate(Routes.MCP) },
                        onOpenKnowledge = { navController.navigate(Routes.KNOWLEDGE) },
                        onOpenStudyDecks = { navController.navigate(Routes.STUDY_DECKS) },
                        onOpenQuizArena = { navController.navigate(Routes.QUIZ_ARENA) }
                    )
                }

                composable(Routes.STUDY_DECKS) {
                    com.neuron.ai.ui.study.StudyDecksScreen(
                        container = container,
                        onBack = { navController.popBackStack() }
                    )
                }

                composable(Routes.QUIZ_ARENA) {
                    com.neuron.ai.ui.study.QuizArenaScreen(
                        quizRepository = container.quizRepository,
                        onBack = { navController.popBackStack() }
                    )
                }

                composable(Routes.MEMORY) {
                    com.neuron.ai.ui.settings.MemoryScreen(
                        container = container,
                        onBack = { navController.popBackStack() }
                    )
                }

                composable(Routes.MCP) {
                    com.neuron.ai.ui.settings.McpScreen(
                        container = container,
                        onBack = { navController.popBackStack() }
                    )
                }

                composable(Routes.KNOWLEDGE) {
                    com.neuron.ai.ui.settings.KnowledgeBaseScreen(
                        container = container,
                        onBack = { navController.popBackStack() },
                        onOpenChat = { cid -> navController.navigate(Routes.chat(cid)) }
                    )
                }

                composable(Routes.CUSTOM_INSTRUCTIONS) {
                    com.neuron.ai.ui.settings.CustomInstructionsScreen(
                        container = container,
                        onBack = { navController.popBackStack() }
                    )
                }

                composable(Routes.SKILLS) {
                    com.neuron.ai.ui.skills.SkillsScreen(
                        container = container,
                        onBack = { navController.popBackStack() },
                        onOpenDiscoverGitHub = { navController.navigate(Routes.SKILLS_DISCOVER) },
                        onOpenEditor = { skillId -> navController.navigate(Routes.skillEditor(skillId)) },
                        onMakeSkillWithAi = { prompt ->
                            navController.navigate(Routes.chatNewPrompt(prompt)) {
                                popUpTo(Routes.HOME) { inclusive = false }
                            }
                        }
                    )
                }

                composable(Routes.SKILLS_DISCOVER) {
                    com.neuron.ai.ui.skills.GitHubSkillsScreen(
                        container = container,
                        onBack = { navController.popBackStack() }
                    )
                }

                composable(
                    route = Routes.SKILL_EDITOR,
                    arguments = listOf(navArgument("skillId") {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = null
                    })
                ) { entry ->
                    com.neuron.ai.ui.skills.SkillEditorScreen(
                        container = container,
                        skillId = entry.arguments?.getString("skillId"),
                        onBack = { navController.popBackStack() }
                    )
                }

                composable(Routes.CONNECTED_APPS) {
                    com.neuron.ai.ui.settings.ConnectedAppsScreen(
                        container = container,
                        onBack = { navController.popBackStack() }
                    )
                }

                composable(
                    route = Routes.DEBUG_CONSOLE,
                    arguments = listOf(
                        navArgument("failedModel") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        },
                        navArgument("reason") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        }
                    )
                ) { entry ->
                    val failedModelId = entry.arguments?.getString("failedModel")
                        ?.takeIf { it.isNotBlank() && it != "{failedModel}" }
                    val reason = entry.arguments?.getString("reason")
                        ?.takeIf { it.isNotBlank() && it != "{reason}" }
                    com.neuron.ai.ui.settings.DebugConsoleScreen(
                        container = container,
                        onBack = { navController.popBackStack() },
                        failedModelId = failedModelId,
                        reason = reason
                    )
                }

                composable(Routes.LOCAL_AI) {
                    com.neuron.ai.ui.settings.LocalAiScreen(
                        container = container,
                        onBack = { navController.popBackStack() },
                        onOpenModelSettings = { modelId ->
                            navController.navigate(Routes.localModelSettings(modelId))
                        }
                    )
                }

                composable(
                    route = Routes.LOCAL_MODEL_SETTINGS,
                    arguments = listOf(navArgument("modelId") {
                        type = NavType.StringType
                    })
                ) { entry ->
                    LocalModelSettingsScreen(
                        container = container,
                        modelId = entry.arguments?.getString("modelId").orEmpty(),
                        onBack = { navController.popBackStack() }
                    )
                }

                composable(Routes.CONVERSATIONS) {
                    ConversationsScreen(
                        container = container,
                        onOpenChat = { navController.navigate(Routes.chat(it)) },
                        onBack = { navController.popBackStack() }
                    )
                }

                composable(Routes.PROVIDERS) {
                    ProvidersScreen(
                        container = container,
                        onBack = { navController.popBackStack() },
                        onEditProvider = { navController.navigate(Routes.providerEdit(it)) },
                        onAddProvider = { navController.navigate(Routes.providerEdit(null)) },
                        onSelectPreset = { presetId ->
                            navController.navigate(Routes.providerEdit(null, presetId = presetId))
                        },
                        onOpenOmniRoute = { navController.navigate(Routes.OMNIROUTE) }
                    )
                }

                composable(Routes.OMNIROUTE) {
                    com.neuron.ai.ui.providers.OmniRouteScreen(
                        container = container,
                        onBack = { navController.popBackStack() },
                        onOpenDashboardInBrowser = { dashboardUrl ->
                            navController.navigate(
                                Routes.liveBrowser("omniroute-dashboard", initialUrl = dashboardUrl)
                            )
                        }
                    )
                }

                composable(Routes.ADB_WIRELESS) {
                    com.neuron.ai.ui.settings.AdbWirelessScreen(
                        container = container,
                        onBack = { navController.popBackStack() },
                        onOpenTerminal = { navController.navigate(Routes.TERMINAL) },
                        onOpenSetup = { navController.navigate(Routes.ONBOARDING) }
                    )
                }

                composable(
                    route = Routes.PROVIDER_EDIT,
                    arguments = listOf(
                        navArgument("providerId") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        },
                        navArgument("presetId") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        }
                    )
                ) { entry ->
                    ProviderEditScreen(
                        container = container,
                        providerId = entry.arguments?.getString("providerId"),
                        presetId = entry.arguments?.getString("presetId"),
                        onBack = { navController.popBackStack() }
                    )
                }

                composable(Routes.TASKS) {
                    TasksScreen(
                        container = container,
                        onBack = { navController.popBackStack() },
                        onOpenSchedules = { navController.navigate(Routes.SCHEDULES) }
                    )
                }

                composable(Routes.APP_UPDATE) {
                    com.neuron.ai.ui.update.AppUpdateScreen(
                        container = container,
                        onBack = { navController.popBackStack() }
                    )
                }

                composable(Routes.VOICE_SETTINGS) {
                    com.neuron.ai.ui.settings.VoiceSettingsScreen(
                        container = container,
                        onBack = { navController.popBackStack() },
                        onOpenSttModels = { navController.navigate(Routes.VOICE_STT_MODELS) },
                        onOpenTtsVoices = { navController.navigate(Routes.VOICE_TTS_VOICES) },
                        onOpenCloudApis = { navController.navigate(Routes.VOICE_CLOUD_APIS) },
                        onOpenTuning = { navController.navigate(Routes.VOICE_TUNING) }
                    )
                }

                composable(Routes.VOICE_STT_MODELS) {
                    com.neuron.ai.ui.settings.VoiceSttModelsScreen(
                        container = container,
                        onBack = { navController.popBackStack() }
                    )
                }

                composable(Routes.VOICE_TTS_VOICES) {
                    com.neuron.ai.ui.settings.VoiceTtsVoicesScreen(
                        container = container,
                        onBack = { navController.popBackStack() }
                    )
                }

                composable(Routes.VOICE_CLOUD_APIS) {
                    com.neuron.ai.ui.settings.VoiceCloudApisScreen(
                        container = container,
                        onBack = { navController.popBackStack() }
                    )
                }

                composable(Routes.VOICE_TUNING) {
                    com.neuron.ai.ui.settings.VoiceTuningScreen(
                        container = container,
                        onBack = { navController.popBackStack() }
                    )
                }

                composable(Routes.ONBOARDING) {
                    com.neuron.ai.ui.onboarding.OnboardingScreen(
                        container = container,
                        onFinished = {
                            navController.navigate(Routes.HOME) {
                                popUpTo(Routes.ONBOARDING) { inclusive = true }
                            }
                        },
                        onOpenTerminal = { navController.navigate(Routes.TERMINAL) },
                        onBack = if (navController.previousBackStackEntry != null) {
                            { navController.popBackStack() }
                        } else null
                    )
                }

                composable(Routes.TERMINAL) {
                    com.neuron.ai.ui.terminal.TerminalScreen(
                        container = container,
                        onBack = { navController.popBackStack() }
                    )
                }

                composable(
                    route = Routes.LIVE_BROWSER,
                    arguments = listOf(
                        navArgument("conversationId") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = "default"
                        },
                        navArgument("url") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        }
                    )
                ) { entry ->
                    val cid = entry.arguments?.getString("conversationId")
                        ?.takeIf { it.isNotBlank() } ?: activeConversationId ?: "default"
                    val initialUrl = entry.arguments?.getString("url")
                    com.neuron.ai.ui.browser.LiveBrowserScreen(
                        browserManager = container.browserManager,
                        contextKey = cid,
                        initialUrl = initialUrl,
                        onBack = { navController.popBackStack() }
                    )
                }

                composable(
                    route = Routes.WORKSPACE,
                    arguments = listOf(
                        navArgument("conversationId") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = "default"
                        }
                    )
                ) { entry ->
                    val cid = entry.arguments?.getString("conversationId")
                        ?.takeIf { it.isNotBlank() } ?: activeConversationId ?: "default"
                    com.neuron.ai.ui.workspace.WorkspaceScreen(
                        container = container,
                        conversationId = cid,
                        onBack = { navController.popBackStack() }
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
