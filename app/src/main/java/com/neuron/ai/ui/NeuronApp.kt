package com.neuron.ai.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.neuron.ai.core.study.QuizSpec
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.browser.LiveBrowserScreen
import com.neuron.ai.ui.chat.ChatScreen
import com.neuron.ai.ui.components.NeuronMotion
import com.neuron.ai.ui.conversations.ConversationsScreen
import com.neuron.ai.ui.drawer.AppDrawer
import com.neuron.ai.ui.navigation.Routes
import com.neuron.ai.ui.onboarding.OnboardingScreen
import com.neuron.ai.ui.permissions.PermissionDialogHost
import com.neuron.ai.ui.projects.ProjectDetailScreen
import com.neuron.ai.ui.projects.ProjectKnowledgeScreen
import com.neuron.ai.ui.projects.ProjectSecretsScreen
import com.neuron.ai.ui.projects.ProjectSettingsScreen
import com.neuron.ai.ui.projects.ProjectsScreen
import com.neuron.ai.ui.providers.OmniRouteScreen
import com.neuron.ai.ui.providers.ProviderEditScreen
import com.neuron.ai.ui.providers.ProvidersScreen
import com.neuron.ai.ui.search.ChatSearchScreen
import com.neuron.ai.ui.settings.AdbWirelessScreen
import com.neuron.ai.ui.settings.AutoRoutingScreen
import com.neuron.ai.ui.settings.ConnectedAppsScreen
import com.neuron.ai.ui.settings.CustomInstructionsScreen
import com.neuron.ai.ui.settings.DebugConsoleScreen
import com.neuron.ai.ui.settings.DeviceTelemetryScreen
import com.neuron.ai.ui.settings.GlobalSecretsScreen
import com.neuron.ai.ui.settings.KnowledgeBaseScreen
import com.neuron.ai.ui.settings.LocalAiScreen
import com.neuron.ai.ui.settings.LocalModelSettingsScreen
import com.neuron.ai.ui.settings.McpScreen
import com.neuron.ai.ui.settings.MemoryScreen
import com.neuron.ai.ui.settings.ModelIntelligenceScreen
import com.neuron.ai.ui.settings.NotificationsScreen
import com.neuron.ai.ui.settings.PersonalIntelligenceScreen
import com.neuron.ai.ui.settings.SettingsScreen
import com.neuron.ai.ui.settings.VaultBackupScreen
import com.neuron.ai.ui.settings.VirtualScreenMonitorScreen
import com.neuron.ai.ui.settings.VirtualScreenSettingsScreen
import com.neuron.ai.ui.settings.VoiceCloudApisScreen
import com.neuron.ai.ui.settings.VoiceSettingsScreen
import com.neuron.ai.ui.settings.VoiceSttModelsScreen
import com.neuron.ai.ui.settings.VoiceTtsVoicesScreen
import com.neuron.ai.ui.settings.VoiceTuningScreen
import com.neuron.ai.ui.skills.GitHubSkillsScreen
import com.neuron.ai.ui.skills.SkillEditorScreen
import com.neuron.ai.ui.skills.SkillsScreen
import com.neuron.ai.ui.study.LocalOpenQuizArena
import com.neuron.ai.ui.study.LocalQuizSaveResult
import com.neuron.ai.ui.study.QuizArenaScreen
import com.neuron.ai.ui.study.StudyDecksScreen
import com.neuron.ai.ui.tasks.SchedulesScreen
import com.neuron.ai.ui.tasks.TasksScreen
import com.neuron.ai.ui.terminal.TerminalScreen
import com.neuron.ai.ui.update.AppUpdateScreen
import com.neuron.ai.ui.update.UpdatePromptGate
import com.neuron.ai.ui.workspace.WorkspaceScreen
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Root app shell hosting the global [ModalNavigationDrawer], opaque full-width parallax [NavHost]
 * transitions, permission prompts, and update gates.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NeuronApp(
    container: AppContainer,
    pendingNavigationRoute: StateFlow<String?>? = null,
    onConsumePendingRoute: () -> Unit = {}
) {
    val navController = rememberNavController()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var activeConversationId by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(pendingNavigationRoute) {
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
                val closeJob = launch { drawerState.close() }
                // Let the drawer glide clear smoothly before starting route slide so animations never fight.
                delay(150L)
                action()
                closeJob.join()
            }
        }
    }
    val isDrawerVisibleState = remember(drawerState) {
        derivedStateOf {
            drawerState.currentValue != DrawerValue.Closed ||
                drawerState.targetValue != DrawerValue.Closed
        }
    }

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

    val navigator = remember(navController) { NeuronNavigator(navController) }

    val drawerContent: @Composable () -> Unit = remember(container, navigator, closeDrawerAnd) {
        {
            AppDrawer(
                container = container,
                activeConversationId = activeConversationId,
                isDrawerVisibleState = isDrawerVisibleState,
                onOpenChat = { cid -> closeDrawerAnd { navigator.openChat(cid) } },
                onNewChat = { closeDrawerAnd { navigator.openNewChat() } },
                onOpenSearch = { closeDrawerAnd { navigator.openChatSearch() } },
                onOpenProjects = { closeDrawerAnd { navigator.openProjects() } },
                onOpenSettings = { closeDrawerAnd { navigator.openSettings() } },
                onOpenTerminal = { closeDrawerAnd { navigator.openTerminal() } }
            )
        }
    }

    val initialSetupSnapshot = remember(container) {
        container.settingsRepository.initialSetupCompletedSnapshot()
    }
    val initialSetupCompleted by container.settingsRepository.hasCompletedInitialSetup
        .collectAsStateWithLifecycle(initialValue = initialSetupSnapshot)

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = drawerGesturesEnabled,
        scrimColor = MaterialTheme.colorScheme.scrim.copy(alpha = 0.36f),
        drawerContent = { drawerContent() }
    ) {
        CompositionLocalProvider(
            LocalContentColor provides MaterialTheme.colorScheme.onBackground
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
            ) {
                PermissionDialogHost(container.permissionManager) {
                    val isSetupDone = initialSetupCompleted
                    UpdatePromptGate(
                        container = container,
                        isSetupDone = (isSetupDone == true),
                        onOpenUpdate = navigator.openAppUpdate
                    )

                    if (isSetupDone == null) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.background)
                        )
                    } else {
                        val quizScope = rememberCoroutineScope()
                        val onQuizSaveResult: (QuizSpec, Double) -> Unit = remember(container, quizScope) {
                            { spec, pct ->
                                quizScope.launch { container.quizRepository.recordAttempt(spec, pct) }
                            }
                        }
                        CompositionLocalProvider(
                            LocalQuizSaveResult provides onQuizSaveResult,
                            LocalOpenQuizArena provides navigator.openQuizArena
                        ) {
                            NeuronNavigationHost(
                                container = container,
                                navController = navController,
                                navigator = navigator,
                                startDestination = if (!isSetupDone) Routes.ONBOARDING else Routes.HOME,
                                isDrawerVisibleState = isDrawerVisibleState,
                                onOpenDrawer = openDrawer,
                                onActiveConversationChanged = { cid -> activeConversationId = cid },
                                activeConversationProvider = { activeConversationId }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Stable
private class NeuronNavigator(private val navController: NavHostController) {
    val popBack: () -> Unit = { navController.popBackStack() }
    val openSettings: () -> Unit = { navController.navigate(Routes.SETTINGS) }
    val openChatSearch: () -> Unit = { navController.navigate(Routes.CHAT_SEARCH) }
    val openProjects: () -> Unit = { navController.navigate(Routes.PROJECTS) }
    val openProjectDetail: (String) -> Unit = { pid -> navController.navigate(Routes.projectDetail(pid)) }
    val openProjectSettings: (String) -> Unit = { pid -> navController.navigate(Routes.projectSettings(pid)) }
    val openProjectKnowledge: (String) -> Unit = { pid -> navController.navigate(Routes.projectKnowledge(pid)) }
    val openProjectSecrets: (String) -> Unit = { pid -> navController.navigate(Routes.projectSecrets(pid)) }
    val openWorkspaceEditor: (String?, String?) -> Unit = { cid, wsId ->
        navController.navigate(Routes.workspace(cid, wsId))
    }
    val openConversations: () -> Unit = { navController.navigate(Routes.CONVERSATIONS) }
    val openTerminal: () -> Unit = { navController.navigate(Routes.TERMINAL) }
    val openStudyDecks: () -> Unit = { navController.navigate(Routes.STUDY_DECKS) }
    val openQuizArena: () -> Unit = { navController.navigate(Routes.QUIZ_ARENA) }
    val openPersonalIntelligence: () -> Unit = { navController.navigate(Routes.PERSONAL_INTELLIGENCE) }
    val openProviders: () -> Unit = { navController.navigate(Routes.PROVIDERS) }
    val openLocalAi: () -> Unit = { navController.navigate(Routes.LOCAL_AI) }
    val openConnectedApps: () -> Unit = { navController.navigate(Routes.CONNECTED_APPS) }
    val openAppUpdate: () -> Unit = { navController.navigate(Routes.APP_UPDATE) }
    val openVoiceSettings: () -> Unit = { navController.navigate(Routes.VOICE_SETTINGS) }
    val openNotifications: () -> Unit = { navController.navigate(Routes.NOTIFICATIONS) }
    val openSchedules: () -> Unit = { navController.navigate(Routes.SCHEDULES) }
    val openOnboarding: () -> Unit = { navController.navigate(Routes.ONBOARDING) }
    val openAdbWireless: () -> Unit = { navController.navigate(Routes.ADB_WIRELESS) }
    val openDeviceVirtualScreen: () -> Unit = { navController.navigate(Routes.DEVICE_VIRTUAL_SCREEN) }
    val openDeviceTelemetry: () -> Unit = { navController.navigate(Routes.DEVICE_TELEMETRY) }
    val openDeviceVScreenSettings: () -> Unit = { navController.navigate(Routes.DEVICE_VSCREEN_SETTINGS) }
    val openVaultBackup: () -> Unit = { navController.navigate(Routes.VAULT_BACKUP) }
    val openModelIntelligence: () -> Unit = { navController.navigate(Routes.MODEL_INTELLIGENCE) }
    val openAutoRouting: () -> Unit = { navController.navigate(Routes.AUTO_ROUTING) }
    val openCustomInstructions: () -> Unit = { navController.navigate(Routes.CUSTOM_INSTRUCTIONS) }
    val openSkills: () -> Unit = { navController.navigate(Routes.SKILLS) }
    val openSkillsDiscover: () -> Unit = { navController.navigate(Routes.SKILLS_DISCOVER) }
    val openMemory: () -> Unit = { navController.navigate(Routes.MEMORY) }
    val openMcp: () -> Unit = { navController.navigate(Routes.MCP) }
    val openKnowledge: () -> Unit = { navController.navigate(Routes.KNOWLEDGE) }
    val openGlobalSecrets: () -> Unit = { navController.navigate(Routes.GLOBAL_SECRETS) }
    val openOmniRoute: () -> Unit = { navController.navigate(Routes.OMNIROUTE) }
    val openVoiceSttModels: () -> Unit = { navController.navigate(Routes.VOICE_STT_MODELS) }
    val openVoiceTtsVoices: () -> Unit = { navController.navigate(Routes.VOICE_TTS_VOICES) }
    val openVoiceCloudApis: () -> Unit = { navController.navigate(Routes.VOICE_CLOUD_APIS) }
    val openVoiceTuning: () -> Unit = { navController.navigate(Routes.VOICE_TUNING) }

    val openChat: (String) -> Unit = { cid -> navController.navigate(Routes.chat(cid)) }
    val openSkillEditor: (String?) -> Unit = { id -> navController.navigate(Routes.skillEditor(id)) }
    val openLocalModelSettings: (String) -> Unit = { id -> navController.navigate(Routes.localModelSettings(id)) }
    val openEditProvider: (String) -> Unit = { id -> navController.navigate(Routes.providerEdit(id)) }
    val openAddProvider: () -> Unit = { navController.navigate(Routes.providerEdit(null)) }
    val openSelectPreset: (String) -> Unit = { presetId -> navController.navigate(Routes.providerEdit(null, presetId = presetId)) }
    val openDebugConsole: (String?, String?) -> Unit = { modelId, reason ->
        navController.navigate(Routes.debugConsole(failedModelId = modelId, reason = reason))
    }
    val openDefaultDebugConsole: () -> Unit = { navController.navigate(Routes.debugConsole()) }
    val openDashboardInBrowser: (String) -> Unit = { url ->
        navController.navigate(Routes.liveBrowser("omniroute-dashboard", initialUrl = url))
    }
    val makeSkillWithAi: (String) -> Unit = { prompt ->
        navController.navigate(Routes.chatNewPrompt(prompt)) {
            popUpTo(Routes.HOME) { inclusive = false }
        }
    }
    val finishOnboarding: () -> Unit = {
        navController.navigate(Routes.HOME) {
            popUpTo(Routes.ONBOARDING) { inclusive = true }
        }
    }
    fun openNewChat() {
        navController.popBackStack(Routes.HOME, inclusive = true)
        navController.navigate(Routes.HOME) { launchSingleTop = true }
    }
}

@Composable
private fun NeuronNavigationHost(
    container: AppContainer,
    navController: NavHostController,
    navigator: NeuronNavigator,
    startDestination: String,
    isDrawerVisibleState: State<Boolean>,
    onOpenDrawer: () -> Unit,
    onActiveConversationChanged: (String) -> Unit,
    activeConversationProvider: () -> String?
) {
    NavHost(
        navController = navController,
        startDestination = startDestination,
        enterTransition = { routeEnterTransition(initialState, targetState) },
        exitTransition = { routeExitTransition(initialState, targetState) },
        popEnterTransition = { routePopEnterTransition(initialState, targetState) },
        popExitTransition = { routePopExitTransition(initialState, targetState) }
    ) {
        composable(Routes.HOME) {
            val newChatId = rememberSaveable { UUID.randomUUID().toString() }
            LaunchedEffect(newChatId) { onActiveConversationChanged(newChatId) }
            OpaqueRouteSurface {
                ChatScreen(
                    container = container,
                    conversationId = newChatId,
                    isDrawerVisibleState = isDrawerVisibleState,
                    onOpenMenu = onOpenDrawer,
                    onOpenSettings = navigator.openSettings,
                    onOpenConversations = navigator.openConversations,
                    onOpenTerminalScreen = navigator.openTerminal,
                    onOpenBrowserScreen = remember(navController, newChatId) {
                        { navController.navigate(Routes.liveBrowser(newChatId)) }
                    },
                    onOpenWorkspaceScreen = remember(navController, newChatId) {
                        { navController.navigate(Routes.workspace(newChatId)) }
                    },
                    onOpenChat = navigator.openChat,
                    onOpenStudyDecks = navigator.openStudyDecks,
                    onOpenDebugConsole = navigator.openDebugConsole
                )
            }
        }

        composable(Routes.CHAT) { entry ->
            val conversationId = entry.arguments?.getString("conversationId").orEmpty()
            LaunchedEffect(conversationId) {
                if (conversationId.isNotBlank()) onActiveConversationChanged(conversationId)
            }
            OpaqueRouteSurface {
                ChatScreen(
                    container = container,
                    conversationId = conversationId,
                    isDrawerVisibleState = isDrawerVisibleState,
                    onOpenMenu = onOpenDrawer,
                    onOpenSettings = navigator.openSettings,
                    onOpenConversations = navigator.openConversations,
                    onOpenTerminalScreen = navigator.openTerminal,
                    onOpenBrowserScreen = remember(navController, conversationId) {
                        { navController.navigate(Routes.liveBrowser(conversationId)) }
                    },
                    onOpenWorkspaceScreen = remember(navController, conversationId) {
                        { navController.navigate(Routes.workspace(conversationId)) }
                    },
                    onOpenChat = navigator.openChat,
                    onOpenStudyDecks = navigator.openStudyDecks,
                    onOpenDebugConsole = navigator.openDebugConsole
                )
            }
        }

        composable(
            route = Routes.CHAT_NEW_PROMPT,
            arguments = listOf(
                navArgument("prompt") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }
            )
        ) { entry ->
            val newChatId = rememberSaveable { UUID.randomUUID().toString() }
            LaunchedEffect(newChatId) { onActiveConversationChanged(newChatId) }
            OpaqueRouteSurface {
                ChatScreen(
                    container = container,
                    conversationId = newChatId,
                    initialPrompt = entry.arguments?.getString("prompt"),
                    isDrawerVisibleState = isDrawerVisibleState,
                    onOpenMenu = onOpenDrawer,
                    onOpenSettings = navigator.openSettings,
                    onOpenConversations = navigator.openConversations,
                    onOpenTerminalScreen = navigator.openTerminal,
                    onOpenBrowserScreen = remember(navController, newChatId) {
                        { navController.navigate(Routes.liveBrowser(newChatId)) }
                    },
                    onOpenWorkspaceScreen = remember(navController, newChatId) {
                        { navController.navigate(Routes.workspace(newChatId)) }
                    },
                    onOpenChat = navigator.openChat,
                    onOpenStudyDecks = navigator.openStudyDecks,
                    onOpenDebugConsole = navigator.openDebugConsole
                )
            }
        }

        composable(Routes.SETTINGS) {
            OpaqueRouteSurface {
                SettingsScreen(
                    container = container,
                    onBack = navigator.popBack,
                    onOpenPersonalIntelligence = navigator.openPersonalIntelligence,
                    onOpenProviders = navigator.openProviders,
                    onOpenLocalAi = navigator.openLocalAi,
                    onOpenConnectedApps = navigator.openConnectedApps,
                    onOpenAppUpdate = navigator.openAppUpdate,
                    onOpenVoiceSettings = navigator.openVoiceSettings,
                    onOpenNotifications = navigator.openNotifications,
                    onOpenSchedules = navigator.openSchedules,
                    onOpenOnboarding = navigator.openOnboarding,
                    onOpenTerminal = navigator.openTerminal,
                    onOpenAdbWireless = navigator.openAdbWireless,
                    onOpenDebugConsole = navigator.openDefaultDebugConsole,
                    onOpenVaultBackup = navigator.openVaultBackup,
                    onOpenModelIntelligence = navigator.openModelIntelligence,
                    onOpenAutoRouting = navigator.openAutoRouting
                )
            }
        }

        composable(Routes.CHAT_SEARCH) {
            OpaqueRouteSurface {
                ChatSearchScreen(
                    container = container,
                    onBack = navigator.popBack,
                    onOpenChat = { cid ->
                        navController.navigate(Routes.chat(cid)) {
                            popUpTo(Routes.HOME) { inclusive = false }
                        }
                    }
                )
            }
        }
        composable(Routes.PROJECTS) {
            OpaqueRouteSurface {
                ProjectsScreen(
                    container = container,
                    onBack = navigator.popBack,
                    onOpenProject = navigator.openProjectDetail
                )
            }
        }
        composable(
            route = Routes.PROJECT_DETAIL,
            arguments = listOf(navArgument("projectId") { type = NavType.StringType })
        ) { entry ->
            val projectId = entry.arguments?.getString("projectId").orEmpty()
            OpaqueRouteSurface {
                ProjectDetailScreen(
                    container = container,
                    projectId = projectId,
                    onBack = navigator.popBack,
                    onOpenChat = navigator.openChat,
                    onOpenWorkspaceEditor = navigator.openWorkspaceEditor,
                    onOpenProjectSettings = navigator.openProjectSettings
                )
            }
        }
        composable(
            route = Routes.PROJECT_SETTINGS,
            arguments = listOf(navArgument("projectId") { type = NavType.StringType })
        ) { entry ->
            val projectId = entry.arguments?.getString("projectId").orEmpty()
            OpaqueRouteSurface {
                ProjectSettingsScreen(
                    container = container,
                    projectId = projectId,
                    onBack = navigator.popBack,
                    onOpenKnowledge = navigator.openProjectKnowledge,
                    onOpenSecrets = navigator.openProjectSecrets,
                    onProjectDeleted = {
                        navController.popBackStack(Routes.PROJECTS, inclusive = false)
                    }
                )
            }
        }
        composable(
            route = Routes.PROJECT_KNOWLEDGE,
            arguments = listOf(navArgument("projectId") { type = NavType.StringType })
        ) { entry ->
            val projectId = entry.arguments?.getString("projectId").orEmpty()
            OpaqueRouteSurface {
                ProjectKnowledgeScreen(
                    container = container,
                    projectId = projectId,
                    onBack = navigator.popBack
                )
            }
        }
        composable(
            route = Routes.PROJECT_SECRETS,
            arguments = listOf(navArgument("projectId") { type = NavType.StringType })
        ) { entry ->
            val projectId = entry.arguments?.getString("projectId").orEmpty()
            OpaqueRouteSurface {
                ProjectSecretsScreen(
                    container = container,
                    projectId = projectId,
                    onBack = navigator.popBack
                )
            }
        }
        composable(Routes.MODEL_INTELLIGENCE) {
            OpaqueRouteSurface { ModelIntelligenceScreen(container = container, onBack = navigator.popBack) }
        }
        composable(Routes.AUTO_ROUTING) {
            OpaqueRouteSurface { AutoRoutingScreen(container = container, onBack = navigator.popBack) }
        }
        composable(Routes.VAULT_BACKUP) {
            OpaqueRouteSurface { VaultBackupScreen(container = container, onBack = navigator.popBack) }
        }
        composable(Routes.NOTIFICATIONS) {
            OpaqueRouteSurface { NotificationsScreen(container = container, onBack = navigator.popBack) }
        }
        composable(Routes.SCHEDULES) {
            OpaqueRouteSurface {
                SchedulesScreen(
                    container = container,
                    onBack = navigator.popBack,
                    onOpenChat = navigator.openChat
                )
            }
        }
        composable(Routes.PERSONAL_INTELLIGENCE) {
            OpaqueRouteSurface {
                PersonalIntelligenceScreen(
                    container = container,
                    onBack = navigator.popBack,
                    onOpenCustomInstructions = navigator.openCustomInstructions,
                    onOpenSkills = navigator.openSkills,
                    onOpenMemory = navigator.openMemory,
                    onOpenMcp = navigator.openMcp,
                    onOpenKnowledge = navigator.openKnowledge,
                    onOpenGlobalSecrets = navigator.openGlobalSecrets,
                    onOpenStudyDecks = navigator.openStudyDecks,
                    onOpenQuizArena = navigator.openQuizArena
                )
            }
        }
        composable(Routes.STUDY_DECKS) {
            OpaqueRouteSurface { StudyDecksScreen(container = container, onBack = navigator.popBack) }
        }
        composable(Routes.QUIZ_ARENA) {
            OpaqueRouteSurface { QuizArenaScreen(quizRepository = container.quizRepository, onBack = navigator.popBack) }
        }
        composable(Routes.MEMORY) {
            OpaqueRouteSurface { MemoryScreen(container = container, onBack = navigator.popBack) }
        }
        composable(Routes.MCP) {
            OpaqueRouteSurface { McpScreen(container = container, onBack = navigator.popBack) }
        }
        composable(Routes.KNOWLEDGE) {
            OpaqueRouteSurface {
                KnowledgeBaseScreen(
                    container = container,
                    onBack = navigator.popBack,
                    onOpenChat = navigator.openChat
                )
            }
        }
        composable(Routes.GLOBAL_SECRETS) {
            OpaqueRouteSurface { GlobalSecretsScreen(container = container, onBack = navigator.popBack) }
        }
        composable(Routes.CUSTOM_INSTRUCTIONS) {
            OpaqueRouteSurface { CustomInstructionsScreen(container = container, onBack = navigator.popBack) }
        }
        composable(Routes.SKILLS) {
            OpaqueRouteSurface {
                SkillsScreen(
                    container = container,
                    onBack = navigator.popBack,
                    onOpenDiscoverGitHub = navigator.openSkillsDiscover,
                    onOpenEditor = navigator.openSkillEditor,
                    onMakeSkillWithAi = navigator.makeSkillWithAi
                )
            }
        }
        composable(Routes.SKILLS_DISCOVER) {
            OpaqueRouteSurface { GitHubSkillsScreen(container = container, onBack = navigator.popBack) }
        }
        composable(
            route = Routes.SKILL_EDITOR,
            arguments = listOf(
                navArgument("skillId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }
            )
        ) { entry ->
            OpaqueRouteSurface {
                SkillEditorScreen(
                    container = container,
                    skillId = entry.arguments?.getString("skillId"),
                    onBack = navigator.popBack
                )
            }
        }
        composable(Routes.CONNECTED_APPS) {
            OpaqueRouteSurface { ConnectedAppsScreen(container = container, onBack = navigator.popBack) }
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
            OpaqueRouteSurface {
                DebugConsoleScreen(
                    container = container,
                    onBack = navigator.popBack,
                    failedModelId = failedModelId,
                    reason = reason
                )
            }
        }
        composable(Routes.LOCAL_AI) {
            OpaqueRouteSurface {
                LocalAiScreen(
                    container = container,
                    onBack = navigator.popBack,
                    onOpenModelSettings = navigator.openLocalModelSettings
                )
            }
        }
        composable(
            route = Routes.LOCAL_MODEL_SETTINGS,
            arguments = listOf(navArgument("modelId") { type = NavType.StringType })
        ) { entry ->
            OpaqueRouteSurface {
                LocalModelSettingsScreen(
                    container = container,
                    modelId = entry.arguments?.getString("modelId").orEmpty(),
                    onBack = navigator.popBack
                )
            }
        }
        composable(Routes.CONVERSATIONS) {
            OpaqueRouteSurface {
                ConversationsScreen(
                    container = container,
                    onOpenChat = navigator.openChat,
                    onBack = navigator.popBack
                )
            }
        }
        composable(Routes.PROVIDERS) {
            OpaqueRouteSurface {
                ProvidersScreen(
                    container = container,
                    onBack = navigator.popBack,
                    onEditProvider = navigator.openEditProvider,
                    onAddProvider = navigator.openAddProvider,
                    onSelectPreset = navigator.openSelectPreset,
                    onOpenOmniRoute = navigator.openOmniRoute
                )
            }
        }
        composable(Routes.OMNIROUTE) {
            OpaqueRouteSurface {
                OmniRouteScreen(
                    container = container,
                    onBack = navigator.popBack,
                    onOpenDashboardInBrowser = navigator.openDashboardInBrowser
                )
            }
        }
        composable(Routes.ADB_WIRELESS) {
            OpaqueRouteSurface {
                AdbWirelessScreen(
                    container = container,
                    onBack = navigator.popBack,
                    onOpenTerminal = navigator.openTerminal,
                    onOpenSetup = navigator.openOnboarding,
                    onOpenVirtualScreen = navigator.openDeviceVirtualScreen,
                    onOpenTelemetry = navigator.openDeviceTelemetry,
                    onOpenVScreenSettings = navigator.openDeviceVScreenSettings
                )
            }
        }
        composable(Routes.DEVICE_VIRTUAL_SCREEN) {
            OpaqueRouteSurface {
                VirtualScreenMonitorScreen(
                    container = container,
                    onBack = navigator.popBack,
                    onOpenSettings = navigator.openDeviceVScreenSettings,
                    onOpenSetup = navigator.openAdbWireless
                )
            }
        }
        composable(Routes.DEVICE_TELEMETRY) {
            OpaqueRouteSurface {
                DeviceTelemetryScreen(
                    container = container,
                    onBack = navigator.popBack
                )
            }
        }
        composable(Routes.DEVICE_VSCREEN_SETTINGS) {
            OpaqueRouteSurface {
                VirtualScreenSettingsScreen(
                    container = container,
                    onBack = navigator.popBack
                )
            }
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
            OpaqueRouteSurface {
                ProviderEditScreen(
                    container = container,
                    providerId = entry.arguments?.getString("providerId"),
                    presetId = entry.arguments?.getString("presetId"),
                    onBack = navigator.popBack
                )
            }
        }
        composable(Routes.TASKS) {
            OpaqueRouteSurface {
                TasksScreen(
                    container = container,
                    onBack = navigator.popBack,
                    onOpenSchedules = navigator.openSchedules
                )
            }
        }
        composable(Routes.APP_UPDATE) {
            OpaqueRouteSurface { AppUpdateScreen(container = container, onBack = navigator.popBack) }
        }
        composable(Routes.VOICE_SETTINGS) {
            OpaqueRouteSurface {
                VoiceSettingsScreen(
                    container = container,
                    onBack = navigator.popBack,
                    onOpenSttModels = navigator.openVoiceSttModels,
                    onOpenTtsVoices = navigator.openVoiceTtsVoices,
                    onOpenCloudApis = navigator.openVoiceCloudApis,
                    onOpenTuning = navigator.openVoiceTuning
                )
            }
        }
        composable(Routes.VOICE_STT_MODELS) {
            OpaqueRouteSurface { VoiceSttModelsScreen(container = container, onBack = navigator.popBack) }
        }
        composable(Routes.VOICE_TTS_VOICES) {
            OpaqueRouteSurface { VoiceTtsVoicesScreen(container = container, onBack = navigator.popBack) }
        }
        composable(Routes.VOICE_CLOUD_APIS) {
            OpaqueRouteSurface { VoiceCloudApisScreen(container = container, onBack = navigator.popBack) }
        }
        composable(Routes.VOICE_TUNING) {
            OpaqueRouteSurface { VoiceTuningScreen(container = container, onBack = navigator.popBack) }
        }
        composable(Routes.ONBOARDING) {
            OpaqueRouteSurface {
                OnboardingScreen(
                    container = container,
                    onFinished = navigator.finishOnboarding,
                    onOpenTerminal = navigator.openTerminal,
                    onBack = if (navController.previousBackStackEntry != null) navigator.popBack else null
                )
            }
        }
        composable(Routes.TERMINAL) {
            OpaqueRouteSurface { TerminalScreen(container = container, onBack = navigator.popBack) }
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
                ?.takeIf { it.isNotBlank() } ?: activeConversationProvider() ?: "default"
            OpaqueRouteSurface {
                LiveBrowserScreen(
                    browserManager = container.browserManager,
                    contextKey = cid,
                    initialUrl = entry.arguments?.getString("url"),
                    onBack = navigator.popBack
                )
            }
        }
        composable(
            route = Routes.WORKSPACE,
            arguments = listOf(
                navArgument("conversationId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = "default"
                },
                navArgument("workspaceId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }
            )
        ) { entry ->
            val cid = entry.arguments?.getString("conversationId")
                ?.takeIf { it.isNotBlank() } ?: activeConversationProvider() ?: "default"
            val wsId = entry.arguments?.getString("workspaceId")?.takeIf { it.isNotBlank() }
            OpaqueRouteSurface {
                WorkspaceScreen(
                    container = container,
                    conversationId = cid,
                    explicitWorkspaceId = wsId,
                    onBack = navigator.popBack
                )
            }
        }
    }
}

/**
 * Guarantees every destination paints an opaque full-bleed background so incoming
 * and exiting horizontal slide/parallax sheets never bleed transparently through one another.
 */
@Composable
private fun OpaqueRouteSurface(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        content()
    }
}

@Suppress("UNUSED_PARAMETER")
private fun routeEnterTransition(
    from: NavBackStackEntry,
    to: NavBackStackEntry
): EnterTransition =
    slideInHorizontally(tween(NeuronMotion.NAV_ENTER_MS, easing = NeuronMotion.NavEnterEasing)) { it }

@Suppress("UNUSED_PARAMETER")
private fun routeExitTransition(
    from: NavBackStackEntry,
    to: NavBackStackEntry
): ExitTransition =
    slideOutHorizontally(tween(NeuronMotion.NAV_EXIT_MS, easing = NeuronMotion.NavExitEasing)) {
        -(it * 0.24f).toInt()
    } + fadeOut(tween(NeuronMotion.NAV_EXIT_MS, easing = NeuronMotion.NavExitEasing), targetAlpha = 0.88f)

@Suppress("UNUSED_PARAMETER")
private fun routePopEnterTransition(
    from: NavBackStackEntry,
    to: NavBackStackEntry
): EnterTransition =
    slideInHorizontally(tween(NeuronMotion.NAV_ENTER_MS, easing = NeuronMotion.NavEnterEasing)) {
        -(it * 0.24f).toInt()
    } + fadeIn(tween(NeuronMotion.NAV_ENTER_MS, easing = NeuronMotion.NavEnterEasing), initialAlpha = 0.88f)

@Suppress("UNUSED_PARAMETER")
private fun routePopExitTransition(
    from: NavBackStackEntry,
    to: NavBackStackEntry
): ExitTransition =
    slideOutHorizontally(tween(NeuronMotion.NAV_EXIT_MS, easing = NeuronMotion.NavExitEasing)) { it }
