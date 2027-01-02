package com.neuron.ai.di

import android.content.Context
import com.neuron.ai.core.agent.ToolExecutor
import com.neuron.ai.core.agent.ToolRegistry
import com.neuron.ai.core.conversation.ConversationRepository
import com.neuron.ai.core.coroutines.DefaultDispatcherProvider
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.integration.BrowserManager
import com.neuron.ai.core.integration.google.GoogleConnectorRepository
import com.neuron.ai.core.log.AndroidLogger
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.memory.MemoryStore
import com.neuron.ai.core.permissions.PermissionManager
import com.neuron.ai.core.security.SecureCredentialStore
import com.neuron.ai.core.security.SecureCredentialStoreFactory
import com.neuron.ai.core.settings.SettingsRepository
import com.neuron.ai.core.settings.SettingsRepositoryImpl
import com.neuron.ai.core.task.TaskManager
import com.neuron.ai.core.web.PageFetcher
import com.neuron.ai.core.web.SearchProvider
import com.neuron.ai.data.agent.DefaultAgentRuntime
import com.neuron.ai.data.agent.DefaultToolExecutor
import com.neuron.ai.data.attachment.AttachmentStore
import com.neuron.ai.data.browser.AndroidBrowserManager
import com.neuron.ai.data.conversation.RoomConversationRepository
import com.neuron.ai.data.db.NeuronDatabase
import com.neuron.ai.data.db.RoomTaskRecordStore
import com.neuron.ai.data.db.toDomain
import com.neuron.ai.data.memory.MemoryManager
import com.neuron.ai.data.memory.RoomMemoryStore
import com.neuron.ai.data.permissions.SessionPermissionManager
import com.neuron.ai.data.provider.ProviderRepository
import com.neuron.ai.data.task.DefaultTaskManager
import com.neuron.ai.data.terminal.TerminalManager
import com.neuron.ai.data.tool.InMemoryToolRegistry
import com.neuron.ai.data.tool.SafeTools
import com.neuron.ai.data.web.DuckDuckGoSearchProvider
import com.neuron.ai.data.web.HttpPageFetcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

/**
 * Hand-rolled dependency container: one explicit place where every
 * collaborator is created. Milestone 3 adds web search, the browser manager,
 * memory and the context engine — all wired through abstractions.
 */
class AppContainer(context: Context) {

    /** App context exposed for ViewModels that need system services (Local AI import picker). */
    val appContext: Context = context.applicationContext

    init {
        // Milestone 5: ggml discovers runtime backends (per-ISA CPU variants,
        // Vulkan GPU) by dlopen'ing the .so files shipped in the app's native
        // library directory. The actual dlopen work happens lazily on the
        // inference thread (inside LocalEngineLoader.load), not here.
        com.neuron.ai.data.local.LocalEngineLoader.setBackendDir(
            context.applicationInfo.nativeLibraryDir
        )
    }

    val logger: Logger = AndroidLogger()

    val dispatchers: DispatcherProvider = DefaultDispatcherProvider()

    val sharedOkHttpClient: okhttp3.OkHttpClient by lazy {
        okhttp3.OkHttpClient.Builder()
            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(45, java.util.concurrent.TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    val secureCredentials: SecureCredentialStore by lazy {
        SecureCredentialStoreFactory.create(context, logger)
    }

    val globalSecretsVault: com.neuron.ai.core.security.GlobalSecretsVault by lazy {
        com.neuron.ai.core.security.GlobalSecretsVault(
            context = context,
            credentials = secureCredentials,
            dispatchers = dispatchers,
            logger = logger
        )
    }

    val settingsRepository: SettingsRepository =
        SettingsRepositoryImpl(context, dispatchers)

    val json: Json = Json { ignoreUnknownKeys = true }

    val database: NeuronDatabase by lazy { NeuronDatabase.get(context) }

    val conversationRepository: ConversationRepository by lazy {
        RoomConversationRepository(database.conversationDao(), dispatchers, json, database = database)
    }

    val projectRepository: com.neuron.ai.data.project.RoomProjectRepository by lazy {
        com.neuron.ai.data.project.RoomProjectRepository(
            projectDao = database.projectDao(),
            conversationDao = database.conversationDao(),
            filesDir = context.filesDir,
            dispatchers = dispatchers,
            json = json,
            secretsVault = globalSecretsVault
        )
    }

    val hybridChatSearchRepository: com.neuron.ai.data.search.HybridChatSearchRepository by lazy {
        com.neuron.ai.data.search.HybridChatSearchRepository(
            conversationDao = database.conversationDao(),
            projectDao = database.projectDao(),
            dispatchers = dispatchers,
            vectorIndex = com.neuron.ai.data.context.SemanticVectorIndex(
                dao = database.contextStorageDao(),
                semanticRouterEngine = semanticRouterEngine
            ),
            semanticRouterEngine = semanticRouterEngine
        )
    }

    val attachmentStore: AttachmentStore by lazy {
        AttachmentStore(context, dispatchers, logger)
    }

    val providerRepository: ProviderRepository by lazy {
        ProviderRepository(
            context = context,
            credentials = secureCredentials,
            dispatchers = dispatchers,
            logger = logger,
            deferInitialLoad = true,
            globalSecretsVault = globalSecretsVault
        ).apply {
            imageLoader = { attachmentId -> attachmentStore.readBytesById(attachmentId) }
        }
    }

    // ---- Local AI (on-device inference) -------------------------------------

    /**
     * Milestone 7: thermal/battery watcher. Started with the container so the
     * throttle policy always sees live device health; the pure policy (not
     * this class) decides what to do about it.
     */
    val deviceHealthMonitor: com.neuron.ai.data.local.DeviceHealthMonitor by lazy {
        com.neuron.ai.data.local.DeviceHealthMonitor(
            context = context,
            logger = logger,
            deferInitialRead = true
        ).also { it.start(deferRefresh = true) }
    }

    /** GGUF model registry: imports, ticks, single-active load state. */
    val localModelRepository: com.neuron.ai.data.local.LocalModelRepository by lazy {
        com.neuron.ai.data.local.LocalModelRepository(
            context = context,
            dispatchers = dispatchers,
            logger = logger,
            healthMonitor = deviceHealthMonitor,
            deferInitialLoad = true
        )
    }

    /** The local model as JUST ANOTHER AiProvider for the whole stack. */
    val localAiProvider: com.neuron.ai.data.local.LocalAiProvider by lazy {
        com.neuron.ai.data.local.LocalAiProvider(
            localModelRepository,
            // Milestone 9: the vision projector needs the raw image bytes.
            readImageBytes = { attachmentId -> attachmentStore.readBytesById(attachmentId) }
        )
    }

    /** Hugging Face Hub search (free API, no key). */
    val hfHubClient: com.neuron.ai.data.local.HfHubClient by lazy {
        com.neuron.ai.data.local.HfHubClient(client = sharedOkHttpClient)
    }

    /** Background GGUF downloads with pause/resume/checksum/restart survival. */
    val downloadManager: com.neuron.ai.data.local.ModelDownloadManager by lazy {
        com.neuron.ai.data.local.ModelDownloadManager(
            context = context,
            repository = localModelRepository,
            dispatchers = dispatchers,
            logger = logger,
            hub = hfHubClient,
            httpClient = sharedOkHttpClient
        )
    }

    // ---- Model Intelligence & Parallel Auto Routing Engine -----------------

    val circuitBreakerRegistry: com.neuron.ai.core.intelligence.CircuitBreakerRegistry by lazy {
        com.neuron.ai.core.intelligence.CircuitBreakerRegistry()
    }

    val modelIntelligenceRepository: com.neuron.ai.data.intelligence.ModelIntelligenceRepository by lazy {
        com.neuron.ai.data.intelligence.ModelIntelligenceRepository(
            dao = database.intelligenceDao(),
            dispatchers = dispatchers,
            json = json
        )
    }

    val modelDiscoveryService: com.neuron.ai.data.intelligence.ModelDiscoveryService by lazy {
        com.neuron.ai.data.intelligence.ModelDiscoveryService(
            providerRepository = providerRepository,
            localModelRepository = localModelRepository,
            credentials = secureCredentials,
            intelligenceRepository = modelIntelligenceRepository,
            dispatchers = dispatchers,
            logger = logger,
            httpClient = sharedOkHttpClient,
            json = json
        )
    }

    val externalBenchmarkCollector: com.neuron.ai.data.intelligence.ExternalBenchmarkCollector by lazy {
        com.neuron.ai.data.intelligence.ExternalBenchmarkCollector(
            intelligenceRepository = modelIntelligenceRepository,
            credentials = secureCredentials,
            dispatchers = dispatchers,
            logger = logger,
            httpClient = sharedOkHttpClient,
            json = json
        )
    }

    val providerHealthMonitor: com.neuron.ai.data.intelligence.ProviderHealthMonitor by lazy {
        com.neuron.ai.data.intelligence.ProviderHealthMonitor(
            intelligenceRepository = modelIntelligenceRepository,
            providerRepository = providerRepository,
            deviceHealthMonitor = deviceHealthMonitor,
            circuitBreakers = circuitBreakerRegistry,
            dispatchers = dispatchers,
            logger = logger
        )
    }

    val providerHandleResolver: com.neuron.ai.data.intelligence.ProviderHandleResolver by lazy {
        com.neuron.ai.data.intelligence.DefaultProviderHandleResolver(
            providerRepository = providerRepository,
            localAiProvider = localAiProvider
        )
    }

    val faultManager: com.neuron.ai.data.intelligence.FaultManager by lazy {
        com.neuron.ai.data.intelligence.FaultManager(
            handleResolver = providerHandleResolver,
            healthMonitor = providerHealthMonitor,
            intelligenceRepository = modelIntelligenceRepository,
            circuitBreakers = circuitBreakerRegistry,
            json = json
        )
    }

    val semanticRouterEngine: com.neuron.ai.core.intelligence.SemanticRouterEngine by lazy {
        com.neuron.ai.data.intelligence.OnnxSemanticRouterEngine(
            context = context,
            httpClient = sharedOkHttpClient,
            settingsRepository = settingsRepository,
            dispatchers = dispatchers,
            logger = logger
        )
    }

    val parallelOrchestrator: com.neuron.ai.data.intelligence.ParallelOrchestrator by lazy {
        com.neuron.ai.data.intelligence.ParallelOrchestrator(
            intelligenceRepository = modelIntelligenceRepository,
            discoveryService = modelDiscoveryService,
            settingsRepository = settingsRepository,
            faultManager = faultManager,
            handleResolver = providerHandleResolver,
            dispatchers = dispatchers,
            logger = logger,
            semanticRouterEngine = semanticRouterEngine
        )
    }

    val benchmarkLaboratory: com.neuron.ai.data.intelligence.BenchmarkLaboratory by lazy {
        com.neuron.ai.data.intelligence.BenchmarkLaboratory(
            intelligenceRepository = modelIntelligenceRepository,
            handleResolver = providerHandleResolver,
            dispatchers = dispatchers,
            logger = logger,
            json = json
        )
    }

    // ---- Google connectors (Drive/Gmail/Sheets/Docs) -----------------------
    //
    // Every Google REST call runs on the connector Worker. The device holds
    // only an opaque backend session token; the Google refresh token is
    // encrypted on the backend and never reaches the app.
    /**
     * In-app diagnostics feed (Google connect, card images, backend calls).
     * Settings → Debug console renders it; nothing here is ever sent anywhere.
     */
    val diagnostics: com.neuron.ai.core.diagnostics.DiagnosticsLog by lazy {
        com.neuron.ai.core.diagnostics.DiagnosticsLog()
    }

    /**
     * Facts about the installed APK — notably the signing SHA-1 the Android
     * OAuth client has to contain. A CI debug APK and a local debug build do
     * not share one, which is the usual cause of Google's DEVELOPER_ERROR.
     */
    val buildInfo: com.neuron.ai.data.diagnostics.BuildInfo by lazy {
        com.neuron.ai.data.diagnostics.BuildDiagnostics.read(context)
    }

    val googleBackendClient: com.neuron.ai.data.google.GoogleBackendClient by lazy {
        com.neuron.ai.data.google.GoogleBackendClient(
            dispatchers = dispatchers,
            diagnostics = diagnostics
        )
    }

    val googleConnectorRepository: GoogleConnectorRepository by lazy {
        com.neuron.ai.data.google.GoogleConnectorRepositoryImpl(
            backend = googleBackendClient,
            credentials = secureCredentials,
            dispatchers = dispatchers,
            logger = logger,
            deferInitialLoad = true
        )
    }

    /** Google consent helper: returns a server auth code, never a token. */
    val googleSignInHelper: com.neuron.ai.data.google.GoogleSignInHelper by lazy {
        com.neuron.ai.data.google.GoogleSignInHelper(context, diagnostics)
    }

    /** Read-only connector diagnostics shared by Connected apps and Debug console. */
    val googleConnectorDiagnostics: com.neuron.ai.data.google.GoogleConnectorDiagnostics by lazy {
        com.neuron.ai.data.google.GoogleConnectorDiagnostics(
            helper = googleSignInHelper,
            backend = googleBackendClient,
            repository = googleConnectorRepository,
            build = buildInfo
        )
    }

    val googleTools: List<com.neuron.ai.core.agent.Tool> by lazy {
        com.neuron.ai.data.tool.GoogleConnectorTools.all(googleConnectorRepository)
    }

    val gitHubRepository: com.neuron.ai.core.integration.github.GitHubRepository by lazy {
        com.neuron.ai.data.github.GitHubRepositoryImpl(
            credentials = secureCredentials,
            dispatchers = dispatchers,
            httpClient = sharedOkHttpClient,
            deferInitialLoad = true
        )
    }

    val gitHubTools: List<com.neuron.ai.core.agent.Tool> by lazy {
        com.neuron.ai.data.tool.GitHubConnectorTools.all(gitHubRepository)
    }

    /** In-app GitHub release updater with streaming downloads and package installation. */
    val appUpdateManager: com.neuron.ai.data.update.AppUpdateManager by lazy {
        com.neuron.ai.data.update.AppUpdateManager(
            context = context,
            dispatchers = dispatchers,
            gitHubTokenProvider = {
                secureCredentials.get(com.neuron.ai.data.github.GitHubRepositoryImpl.KEY_TOKEN)
            },
            client = sharedOkHttpClient,
            deferChannelInit = true
        )
    }

    // ---- Voice & Speech (TTS and STT) --------------------------------------
    val voiceSettingsRepository: com.neuron.ai.core.voice.VoiceSettingsRepository by lazy {
        com.neuron.ai.core.voice.VoiceSettingsRepositoryImpl(
            context = context,
            dispatchers = dispatchers,
            credentials = secureCredentials,
            globalSecretsVault = globalSecretsVault
        )
    }

    val voiceModelManager: com.neuron.ai.data.voice.VoiceModelManager by lazy {
        com.neuron.ai.data.voice.VoiceModelManager(context, dispatchers, logger, sharedOkHttpClient)
    }

    val textToSpeechManager: com.neuron.ai.data.voice.TextToSpeechManager by lazy {
        com.neuron.ai.data.voice.TextToSpeechManager(
            context = context,
            settingsRepository = voiceSettingsRepository,
            modelManager = voiceModelManager,
            dispatchers = dispatchers,
            logger = logger,
            httpClient = sharedOkHttpClient
        )
    }

    val speechToTextManager: com.neuron.ai.data.voice.SpeechToTextManager by lazy {
        com.neuron.ai.data.voice.SpeechToTextManager(
            context = context,
            settingsRepository = voiceSettingsRepository,
            modelManager = voiceModelManager,
            dispatchers = dispatchers,
            logger = logger
        )
    }

    val permissionManager: PermissionManager = SessionPermissionManager(
        initialMode = com.neuron.ai.core.permissions.PermissionMode.fromKey(
            settingsRepository.initialPermissionModeSnapshot()
        ),
        onModeChanged = { next ->
            settingsRepository.setPermissionMode(next.storageKey)
        }
    )

    val toolRegistry: ToolRegistry = InMemoryToolRegistry()

    val toolExecutor: ToolExecutor =
        DefaultToolExecutor(toolRegistry, permissionManager, logger, timeoutCeilingMs = 600_000L)

    val agentRuntime: DefaultAgentRuntime = DefaultAgentRuntime(dispatchers)

    val backgroundAgentScope: CoroutineScope = CoroutineScope(SupervisorJob() + dispatchers.io)

    val chatTurnRegistry: com.neuron.ai.ui.chat.ChatTurnRegistry =
        com.neuron.ai.ui.chat.ChatTurnRegistry()

    val spilloverResultStore: com.neuron.ai.context.compression.SpilloverResultStore =
        com.neuron.ai.context.compression.SpilloverResultStore(
            secretRedactor = { text -> globalSecretsVault.redact(text) }
        )

    val backgroundPrecomputeManager: com.neuron.ai.context.compaction.BackgroundPrecomputeManager by lazy {
        com.neuron.ai.context.compaction.BackgroundPrecomputeManager(backgroundAgentScope)
    }

    val workspaceCheckpointManager: com.neuron.ai.data.workspace.WorkspaceCheckpointManager by lazy {
        com.neuron.ai.data.workspace.WorkspaceCheckpointManager(java.io.File(context.filesDir, "checkpoints"))
    }

    private val activeCheckpointTurnIds = java.util.concurrent.ConcurrentHashMap<String, String>()
    fun setActiveCheckpointTurnId(conversationId: String, turnId: String) {
        activeCheckpointTurnIds[conversationId] = turnId
    }

    val workspaceManager: com.neuron.ai.data.workspace.WorkspaceManagerImpl by lazy {
        com.neuron.ai.data.workspace.WorkspaceManagerImpl(
            filesDir = context.filesDir,
            dispatchers = dispatchers,
            deferInitialLoad = true
        )
    }

    /**
     * Shared-storage root for the agent's file tools, or null until the user
     * grants "All files access" (Settings → Storage access). Null makes the
     * tools explain the missing permission instead of failing obscurely.
     */
    val deviceStorageRoot: () -> java.io.File? = {
        com.neuron.ai.data.storage.DeviceStorage.root(context)
    }

    val terminalManager: TerminalManager by lazy { TerminalManager(dispatchers, context) }

    val linuxBootstrapInstaller: com.neuron.ai.data.terminal.LinuxBootstrapInstaller by lazy {
        com.neuron.ai.data.terminal.LinuxBootstrapInstaller(
            context = context,
            dispatchers = dispatchers,
            logger = logger,
            httpClient = sharedOkHttpClient,
            deferStatusRefresh = true
        )
    }

    val deviceControlManager: com.neuron.ai.data.device.DeviceControlManager by lazy {
        com.neuron.ai.data.device.DeviceControlManager(
            context = context,
            dispatchers = dispatchers,
            terminalManager = terminalManager,
            linuxBootstrapInstaller = linuxBootstrapInstaller,
            deferInitialLoad = true
        )
    }

    // ---- Personal Intelligence: Skills --------------------------------------
    val skillStore: com.neuron.ai.core.skills.SkillStore by lazy {
        com.neuron.ai.data.skills.SkillRepositoryImpl(
            context = context,
            dispatchers = dispatchers,
            logger = logger,
            deferInitialLoad = true
        )
    }

    val gitHubSkillsCatalog: com.neuron.ai.data.skills.GitHubSkillsCatalog by lazy {
        com.neuron.ai.data.skills.GitHubSkillsCatalog(
            context = context,
            dispatchers = dispatchers,
            logger = logger,
            gitHubTokenProvider = {
                secureCredentials.get(com.neuron.ai.data.github.GitHubRepositoryImpl.KEY_TOKEN)
            },
            httpClient = sharedOkHttpClient
        )
    }

    val skillTools: List<com.neuron.ai.core.agent.Tool> by lazy {
        com.neuron.ai.data.tool.SkillTools.all(skillStore)
    }

    // ---- Milestone 3 services --------------------------------------------------------------

    /** Real web search over the user's own network — no paid API, no backend. */
    val searchProvider: SearchProvider by lazy { DuckDuckGoSearchProvider(dispatchers) }

    /**
     * Orchestrated search (fast/reliable web search architecture): parallel
     * fan-out across registered adapters behind the stable [SearchProvider]
     * interface, per-provider circuit breakers, TTL cache, dedup + rerank.
     * Add future adapters (incl. self-hosted) to the registry list only.
     */
    val searchOrchestrator: com.neuron.ai.data.web.SearchOrchestrator by lazy {
        com.neuron.ai.data.web.SearchOrchestrator(
            registry = com.neuron.ai.data.web.SearchProviderRegistry(
                providers = listOf(
                    searchProvider, // DuckDuckGo HTML — keyless scrape
                    com.neuron.ai.data.web.SearxngSearchProvider(dispatchers), // SearXNG JSON — Perplexica engine
                    com.neuron.ai.data.web.BingHtmlSearchProvider(dispatchers), // keyless scrape
                    com.neuron.ai.data.web.MojeekSearchProvider(dispatchers) // keyless, independent index
                ),
                logger = logger
            ),
            cache = com.neuron.ai.data.web.SearchCache(),
            logger = logger
        )
    }

    /** Bounded page fetcher/extractor used by web tools. */
    val pageFetcher: PageFetcher by lazy { HttpPageFetcher(dispatchers) }

    @Volatile
    private var searxngBaseUrlCache: String = ""

    val searxngImageEngine: com.neuron.ai.data.web.SearxngImageEngine by lazy {
        com.neuron.ai.data.web.SearxngImageEngine(
            dispatchers = dispatchers,
            logger = logger,
            customBaseUrlProvider = { searxngBaseUrlCache }
        )
    }

    /**
     * Hybrid ultra-accurate image resolver combining SearXNG meta-search,
     * Wikidata P18 entities, Wikipedia REST/Search, Bing Images, Wikimedia Commons,
     * and Openverse with cross-engine consensus reranking + URL liveness checks.
     */
    val comparisonImageResolver: com.neuron.ai.data.web.WikipediaImageResolver by lazy {
        com.neuron.ai.data.web.WikipediaImageResolver(
            dispatchers = dispatchers,
            logger = logger,
            diagnostics = diagnostics,
            cacheFile = java.io.File(context.cacheDir, "neuron_image_index.json"),
            searxngEngine = searxngImageEngine
        )
    }

    /** Real WebView-backed browser sessions, keyed per conversation. */
    val browserManager: BrowserManager by lazy {
        AndroidBrowserManager(context, dispatchers, sharedOkHttpClient)
    }

    /** Embedded localhost static/SPA HTTP server manager for deploying & testing sites in-app. */
    val localWebServerManager: com.neuron.ai.data.web.LocalWebServerManager by lazy {
        com.neuron.ai.data.web.LocalWebServerManager(dispatchers)
    }

    /** Secret-filtered, scope-isolated memory. */
    val memoryStore: MemoryStore by lazy { RoomMemoryStore(context, database, dispatchers) }

    /** Conversation context scope for the memory tools, resolved per chat. */
    var memoryWorkspaceScopeProvider: suspend () -> String? = { null }

    /** Active conversation id resolved per chat for scheduled tasks. */
    var activeScheduleConversationProvider: () -> String? = { null }

    val memoryManager: MemoryManager by lazy { MemoryManager(memoryStore) }

    val memoryExtractionEngine: com.neuron.ai.data.memory.MemoryExtractionEngine by lazy {
        com.neuron.ai.data.memory.MemoryExtractionEngine(memoryManager)
    }

    val memoryTools: List<com.neuron.ai.core.agent.Tool> by lazy {
        MemoryManager.Tools(memoryManager, permissionManager) {
            memoryWorkspaceScopeProvider()
        }.all
    }

    val historicalContextTools: List<com.neuron.ai.core.agent.Tool> by lazy {
        com.neuron.ai.data.tool.HistoricalContextTools.all(
            dao = database.conversationDao(),
            memoryManager = memoryManager,
            workspaceScopeProvider = { memoryWorkspaceScopeProvider() },
            conversationIdProvider = { activeScheduleConversationProvider() },
            dispatchers = dispatchers,
            spilloverStore = spilloverResultStore
        )
    }

    val parallelExecuteTool: com.neuron.ai.data.tool.ParallelExecuteTool by lazy {
        com.neuron.ai.data.tool.ParallelExecuteTool(
            toolRegistry = toolRegistry,
            toolExecutor = toolExecutor,
            activeModeProvider = {
                activeScheduleConversationProvider()?.let { cid ->
                    chatTurnRegistry.stateFor(cid).agentMode.value
                } ?: com.neuron.ai.core.agent.AgentMode.ACT
            },
            secretRedactor = globalSecretsVault::redact
        )
    }

    // ---- Feature #4: MCP Client & Dynamic Server Registry --------------------
    val mcpClient: com.neuron.ai.data.mcp.McpClient by lazy {
        com.neuron.ai.data.mcp.McpClient(dispatchers = dispatchers, logger = logger)
    }

    val mcpServerManager: com.neuron.ai.data.mcp.McpServerManager by lazy {
        com.neuron.ai.data.mcp.McpServerManager(
            dao = database.mcpDao(),
            client = mcpClient,
            toolRegistry = toolRegistry,
            dispatchers = dispatchers,
            logger = logger
        )
    }

    val mcpTools: List<com.neuron.ai.core.agent.Tool> by lazy {
        com.neuron.ai.data.tool.McpTools.all(mcpServerManager, permissionManager)
    }

    // ---- Feature #1: Scheduled AI Tasks (WorkManager) ------------------------
    val scheduledTaskManager: com.neuron.ai.data.schedule.ScheduledTaskManager by lazy {
        com.neuron.ai.data.schedule.ScheduledTaskManager(
            context = context,
            dao = database.scheduledTaskDao(),
            dispatchers = dispatchers,
            logger = logger
        )
    }

    val scheduledTaskTools: List<com.neuron.ai.core.agent.Tool> by lazy {
        com.neuron.ai.data.tool.ScheduledTaskTools.all(
            manager = scheduledTaskManager,
            activeConversationProvider = { activeScheduleConversationProvider() },
            defaultModelProvider = {
                providerRepository.defaultProviderId.value to providerRepository.defaultModelId.value
            }
        )
    }

    // ---- Feature #3: Offline Knowledge Base & Chat History RAG ---------------
    val ragRepository: com.neuron.ai.data.rag.RagRepository by lazy {
        com.neuron.ai.data.rag.RagRepository(
            ragDao = database.ragDao(),
            conversationDao = database.conversationDao(),
            dispatchers = dispatchers,
            logger = logger
        )
    }

    val ragTools: List<com.neuron.ai.core.agent.Tool> by lazy {
        com.neuron.ai.data.tool.RagTools.all(
            ragRepository,
            deviceStorageRoot,
            dispatchers,
            spilloverStore = spilloverResultStore
        )
    }

    // ---- Feature #5: Smart Android Device & Virtual Screen Automation --------
    val deviceTools: List<com.neuron.ai.core.agent.Tool> by lazy {
        com.neuron.ai.data.tool.DeviceTools.all(
            context = context,
            dispatchers = dispatchers,
            virtualScreenProvider = { deviceControlManager.virtualScreen },
            deviceControlManagerProvider = { deviceControlManager }
        )
    }

    // ---- Document Studio (#4): Real PDF / DOCX / XLSX / CSV Export ----------
    val documentStudioTools: List<com.neuron.ai.core.agent.Tool> by lazy {
        com.neuron.ai.data.tool.DocumentStudioTools.all(
            context = context,
            storageRootProvider = deviceStorageRoot,
            dispatchers = dispatchers
        )
    }

    // ---- Headless AI 3D Studio: Modeling, Animation, Physics, Ocean & Video -
    val studio3dEngineManager: com.neuron.ai.data.studio3d.Studio3DEngineManager by lazy {
        com.neuron.ai.data.studio3d.Studio3DEngineManager(
            context = context,
            dispatchers = dispatchers,
            logger = logger
        )
    }

    val studio3dTools: List<com.neuron.ai.core.agent.Tool> by lazy {
        com.neuron.ai.data.tool.Studio3DTools.all(
            context = context,
            engine = studio3dEngineManager,
            workspaceDirProvider = {
                val cid = activeScheduleConversationProvider()
                val conv = if (cid != null) conversationRepository.getConversation(cid) else null
                val ws = conv?.workspaceId?.let { workspaceManager.get(it) }
                ws?.rootPath?.let { java.io.File(it) }
                    ?: deviceStorageRoot()?.let { java.io.File(it, "Download/NeuronAI") }
                    ?: context.filesDir
            },
            externalStorageRootProvider = deviceStorageRoot
        )
    }

    // ---- YouTube & Video Deep Analyzer (#11) + Image Analyzer ----------------
    val youTubeTranscriptExtractor: com.neuron.ai.data.web.YouTubeTranscriptExtractor by lazy {
        com.neuron.ai.data.web.YouTubeTranscriptExtractor(dispatchers)
    }

    val mediaVision: com.neuron.ai.data.media.MediaVision by lazy {
        com.neuron.ai.data.media.MediaVision()
    }

    val imageAnalyzerTool: com.neuron.ai.data.tool.ImageAnalyzerTool by lazy {
        com.neuron.ai.data.tool.ImageAnalyzerTool(
            vision = mediaVision,
            dispatchers = dispatchers,
            attachmentFileProvider = { id -> attachmentStore.fileById(id) },
            deviceRootProvider = deviceStorageRoot,
            appFilesDirProvider = { context.filesDir },
            logger = logger
        )
    }

    val videoAnalyzerTool: com.neuron.ai.data.tool.VideoAnalyzerTool by lazy {
        com.neuron.ai.data.tool.VideoAnalyzerTool(
            extractor = youTubeTranscriptExtractor,
            mediaVision = mediaVision,
            dispatchers = dispatchers,
            attachmentFileProvider = { id -> attachmentStore.fileById(id) },
            deviceRootProvider = deviceStorageRoot,
            appFilesDirProvider = { context.filesDir },
            tempDirProvider = { context.cacheDir },
            logger = logger
        )
    }

    // ---- Notification Reader, Calendar & Contacts (#10) --------------------
    val androidContextTools: List<com.neuron.ai.core.agent.Tool> by lazy {
        com.neuron.ai.data.tool.AndroidContextTools.all(
            context = context,
            notificationDao = database.notificationLogDao(),
            dispatchers = dispatchers
        )
    }

    // ---- Interactive Flashcards & SM-2 Spaced Repetition (#16) -------------
    val flashcardRepository: com.neuron.ai.data.study.FlashcardRepository by lazy {
        com.neuron.ai.data.study.FlashcardRepository(database.flashcardDao(), dispatchers)
    }

    val studyTools: List<com.neuron.ai.core.agent.Tool> by lazy {
        com.neuron.ai.data.tool.StudyTools.all(
            repo = flashcardRepository,
            activeConversationProvider = { activeScheduleConversationProvider() }
        )
    }

    // ---- Interactive Quiz & Mock Test Arena (#14) ---------------------------
    val quizRepository: com.neuron.ai.data.study.QuizRepository by lazy {
        com.neuron.ai.data.study.QuizRepository(database.quizDao(), dispatchers)
    }

    val quizTools: List<com.neuron.ai.core.agent.Tool> by lazy {
        com.neuron.ai.data.tool.QuizTools.all(quizRepository)
    }

    // ---- Encrypted .neuron Vault Backup & Restore (#18) --------------------
    val vaultBackupManager: com.neuron.ai.data.security.VaultBackupManager by lazy {
        com.neuron.ai.data.security.VaultBackupManager(
            database = database,
            settingsRepository = settingsRepository,
            skillStore = skillStore,
            dispatchers = dispatchers
        )
    }

    // ---- OmniRoute Universal AI Gateway Manager ----------------------------
    val omniRouteManager: com.neuron.ai.data.provider.OmniRouteManager by lazy {
        com.neuron.ai.data.provider.OmniRouteManager(
            terminalManager = terminalManager,
            providerRepository = providerRepository,
            settingsRepository = settingsRepository,
            dispatchers = dispatchers
        )
    }

    // ---- Cross-Chat Search (#17) -------------------------------------------
    val crossChatSearchTool: com.neuron.ai.data.tool.CrossChatSearchTool by lazy {
        com.neuron.ai.data.tool.CrossChatSearchTool(database.conversationDao(), dispatchers)
    }

    // ---- Live Web / GitHub / Price Watchdogs (#18) -------------------------
    val watchdogManager: com.neuron.ai.data.schedule.WatchdogManager by lazy {
        com.neuron.ai.data.schedule.WatchdogManager(
            context = context,
            dao = database.watchdogDao(),
            pageFetcher = pageFetcher,
            dispatchers = dispatchers,
            logger = logger
        )
    }

    val watchdogTools: List<com.neuron.ai.core.agent.Tool> by lazy {
        com.neuron.ai.data.tool.WatchdogTools.all(watchdogManager)
    }

    // ---- Parallel Agent Swarm Teams (#5) -----------------------------------
    val teamSwarmTool: com.neuron.ai.data.agent.TeamSwarmTool by lazy {
        com.neuron.ai.data.agent.TeamSwarmTool(
            activeProviderResolver = {
                val cfg = providerRepository.config(providerRepository.defaultProviderId.value)
                    ?: providerRepository.enabledConfig()
                val prov = cfg?.let { providerRepository.provider(it.id) }
                val mid = providerRepository.defaultModelId.value
                    ?: cfg?.defaultModelId
                    ?: cfg?.modelIds?.firstOrNull()
                if (prov != null && !mid.isNullOrBlank()) {
                    val caps = com.neuron.ai.core.provider.Model(
                        id = mid,
                        displayName = mid,
                        supportsTools = com.neuron.ai.data.provider.ModelCapabilities.estimateTools(mid, true)
                    )
                    prov to caps
                } else null
            },
            toolRegistry = toolRegistry,
            toolExecutor = toolExecutor,
            logger = logger,
            activeModeProvider = {
                activeScheduleConversationProvider()?.let { cid ->
                    chatTurnRegistry.stateFor(cid).agentMode.value
                } ?: com.neuron.ai.core.agent.AgentMode.ACT
            },
            secretRedactor = globalSecretsVault::redact
        )
    }

    // ---- Feature #4: Share-to-Neuron & Widget Deep-Links ---------------------
    data class SharedContentPayload(
        val text: String? = null,
        val attachments: List<com.neuron.ai.core.conversation.Attachment> = emptyList()
    )

    val pendingShare = kotlinx.coroutines.flow.MutableStateFlow<SharedContentPayload?>(null)
    val pendingVoiceTrigger = kotlinx.coroutines.flow.MutableStateFlow(false)

    val taskManager: DefaultTaskManager by lazy {
        DefaultTaskManager(
            dispatchers,
            RoomTaskRecordStore(database.taskDao())
        )
    }

    val latestContextSnapshot = kotlinx.coroutines.flow.MutableStateFlow<com.neuron.ai.context.model.ContextDebugSnapshot?>(null)

    val contextCoordinatorBridge: com.neuron.ai.data.context.ContextCoordinatorBridge by lazy {
        com.neuron.ai.data.context.ContextCoordinatorBridge(
            conversationDao = database.conversationDao(),
            ragDao = database.ragDao(),
            memoryManager = memoryManager,
            workspaceManager = workspaceManager,
            vectorIndex = com.neuron.ai.data.context.SemanticVectorIndex(
                dao = database.contextStorageDao(),
                semanticRouterEngine = semanticRouterEngine
            ),
            json = json,
            semanticEnabledProvider = {
                runCatching { settingsRepository.routingPreference.first().semanticMemorySearchEnabled }
                    .getOrDefault(true)
            }
        )
    }

    /**
     * Unified context orchestrator (CONTEXT_ARCHITECTURE.md §5):
     * runs KV-prefix-stable assembly with FTS4 + cached ONNX E5 RRF recall,
     * rolling Room compaction checkpoints, query-aware memory, workspace & RAG providers,
     * and content-addressed caching.
     */
    val contextOrchestrator: com.neuron.ai.context.orchestrator.ContextOrchestrator by lazy {
        com.neuron.ai.context.orchestrator.ContextOrchestrator(
            conversationProvider = com.neuron.ai.context.providers.ConversationContextProvider(
                spilloverStore = spilloverResultStore
            ),
            memoryProvider = com.neuron.ai.context.providers.MemoryContextProvider.withQuerySearch(
                relevant = { type, scopeId, limit ->
                    memoryManager.relevant(type, scopeId, limit)
                },
                querySearch = { query, conversationId, workspaceId, limit ->
                    contextCoordinatorBridge.searchMemoryForContext(query, conversationId, workspaceId, limit)
                }
            ),
            taskProvider = com.neuron.ai.context.providers.TaskContextProvider {
                taskManager.tasks.first()
            },
            messagesProvider = { conversationId ->
                conversationRepository.messagesOf(conversationId).first()
            },
            compactionManager = com.neuron.ai.context.compaction.CompactionManager(
                checkpointStore = com.neuron.ai.data.context.RoomCompactionCheckpointStore(
                    dao = database.contextStorageDao(),
                    json = json
                )
            ),
            historicalRecallProvider = { currentConvId, workspaceId, query ->
                contextCoordinatorBridge.recallCrossChatHistory(currentConvId, workspaceId, query)
            },
            workspaceProvider = com.neuron.ai.context.providers.WorkspaceContextProvider { workspaceId, conversationId ->
                contextCoordinatorBridge.loadWorkspaceSnapshot(workspaceId, conversationId)
            },
            ragProvider = com.neuron.ai.context.providers.RagContextProvider { query, limit ->
                contextCoordinatorBridge.searchRagForContext(query, limit)
            },
            revisionProvider = { contextCoordinatorBridge.revisions() }
        )
    }

    /**
     * Registers conversation-scoped tools (filesystem, coding IDE, terminal, Python, ADB, Chromium browser, localhost server)
     * so BOTH interactive chat turns and background scheduled AI workers share full tool capabilities cleanly.
     */
    @Volatile
    private var registeredToolsConversationId: String? = null
    private val conversationToolsMutex = kotlinx.coroutines.sync.Mutex()

    suspend fun ensureConversationToolsRegistered(conversationId: String) {
        toolsReady.await()
        if (registeredToolsConversationId == conversationId) return
        conversationToolsMutex.withLock {
            if (registeredToolsConversationId == conversationId) return
            val repo = conversationRepository as? com.neuron.ai.data.conversation.RoomConversationRepository ?: return
            val toolEnv = com.neuron.ai.ui.chat.ConversationToolEnv(
                conversationId = conversationId,
                conversations = repo,
                workspaces = workspaceManager,
                dispatchers = dispatchers,
                deviceRoot = deviceStorageRoot,
                permissions = permissionManager,
                runtimeSyntaxChecker = { hostFile, workingDir ->
                    com.neuron.ai.data.terminal.LinuxEnvironment.runQuickRuntimeSyntaxCheck(
                        context = appContext,
                        hostFile = hostFile,
                        workingDir = workingDir
                    )
                },
                spilloverStore = spilloverResultStore,
                checkpointManager = workspaceCheckpointManager,
                activeTurnIdProvider = { activeCheckpointTurnIds[conversationId] },
                agentModeProvider = { chatTurnRegistry.stateFor(conversationId).agentMode.value },
                globalSecretsVault = globalSecretsVault,
                appContext = appContext
            )
            val plansDir = java.io.File(appContext.filesDir, "plans")
            val browserContextKey = conversationId
            val convTools = buildList {
                add(com.neuron.ai.data.tool.PresentTool(
                    resolveLocalFile = { path, explicitName ->
                        val wsResolved = runCatching { toolEnv.activeWorkspace()?.resolve(path) }.getOrNull()
                        val ref = wsResolved?.takeIf { it.exists() && it.isFile }?.let { f ->
                            val nm = explicitName?.takeIf { it.isNotBlank() } ?: f.name
                            com.neuron.ai.ui.files.FileRef(
                                name = nm,
                                uri = android.net.Uri.fromFile(f),
                                file = f,
                                sizeBytes = f.length(),
                                mime = com.neuron.ai.ui.files.FileRef.mimeFor(nm)
                            )
                        } ?: com.neuron.ai.ui.files.FileRef.resolveAsync(appContext, path, explicitName)
                        ref?.let { r ->
                            val resolvedPath = r.file?.absolutePath ?: r.uri.toString()
                            val ext = r.extension.uppercase()
                            val mime = r.mime ?: com.neuron.ai.ui.files.FileRef.mimeFor(r.name) ?: "application/octet-stream"
                            com.neuron.ai.core.conversation.PresentedFileEntry(
                                path = resolvedPath,
                                name = r.name,
                                format = ext,
                                mimeType = mime,
                                sizeBytes = r.sizeBytes ?: 0L,
                                detail = listOfNotNull(
                                    ext.ifBlank { null },
                                    r.sizeLabel.takeIf { it != "unknown size" }
                                ).joinToString(" · ")
                            )
                        }
                    },
                    readFileText = { path, maxChars ->
                        val wsResolved = runCatching { toolEnv.activeWorkspace()?.resolve(path) }.getOrNull()
                        if (wsResolved != null && wsResolved.exists() && wsResolved.isFile) {
                            runCatching { wsResolved.readText().take(maxChars) }.getOrNull()
                        } else {
                            com.neuron.ai.ui.files.FileRef.resolveAsync(appContext, path)?.readText(appContext, maxChars)
                        }
                    }
                ))
                add(com.neuron.ai.data.tool.PlanModeTools.PlanWriteTool(plansDir) { conversationId })
                add(com.neuron.ai.data.tool.PlanModeTools.PlanReadTool(plansDir) { conversationId })
                add(com.neuron.ai.data.tool.PlanModeTools.PlanSubmitTool(plansDir) { conversationId })
                add(com.neuron.ai.data.tool.WorkspaceTools.ListDir(toolEnv))
                add(com.neuron.ai.data.tool.WorkspaceTools.ReadFile(toolEnv))
                add(com.neuron.ai.data.tool.WorkspaceTools.WriteFile(toolEnv))
                add(com.neuron.ai.data.tool.WorkspaceTools.MakeDir(toolEnv))
                add(com.neuron.ai.data.tool.WorkspaceTools.Rename(toolEnv))
                add(com.neuron.ai.data.tool.WorkspaceTools.Move(toolEnv))
                add(com.neuron.ai.data.tool.WorkspaceTools.Copy(toolEnv))
                add(com.neuron.ai.data.tool.WorkspaceTools.Delete(toolEnv))
                add(com.neuron.ai.data.tool.WorkspaceTools.Search(toolEnv))
                add(com.neuron.ai.data.tool.WorkspaceTools.Metadata(toolEnv))
                add(com.neuron.ai.data.tool.CodingTools.ReadCode(toolEnv))
                add(com.neuron.ai.data.tool.CodingTools.GrepCode(toolEnv))
                add(com.neuron.ai.data.tool.CodingTools.GlobFiles(toolEnv))
                add(com.neuron.ai.data.tool.CodingTools.OutlineCode(toolEnv))
                add(com.neuron.ai.data.tool.CodingTools.EditCode(toolEnv))
                add(com.neuron.ai.data.tool.CodingTools.ApplyPatch(toolEnv))
                add(com.neuron.ai.data.tool.CodingTools.Diff(toolEnv))
                add(com.neuron.ai.data.tool.CodingTools.Rollback(toolEnv))
                add(com.neuron.ai.data.tool.CodingTools.RepoMap(toolEnv))
                add(com.neuron.ai.data.tool.CodeAuditTool(toolEnv))
                addAll(com.neuron.ai.data.tool.CodingLspTools.all(toolEnv))
                add(com.neuron.ai.data.tool.CodingTools.RunBuild(toolEnv, terminalManager, permissionManager))
                add(com.neuron.ai.data.tool.CodingTools.RunTests(toolEnv, terminalManager, permissionManager))
                add(
                    com.neuron.ai.data.tool.VerifyUiTool(
                        env = toolEnv,
                        browserManager = browserManager,
                        contextKey = conversationId,
                        terminalManager = terminalManager,
                        permissions = permissionManager,
                        deviceControlManager = deviceControlManager
                    )
                )
                add(com.neuron.ai.data.tool.TerminalTool(toolEnv, terminalManager, permissionManager))
                add(com.neuron.ai.data.tool.PythonTool(toolEnv, terminalManager, permissionManager))
                addAll(
                    com.neuron.ai.data.tool.SecretsAndHttpTools.all(
                        vault = globalSecretsVault,
                        permissions = permissionManager,
                        httpClient = sharedOkHttpClient,
                        projectIdProvider = { toolEnv.activeProjectId() }
                    )
                )
                addAll(com.neuron.ai.data.tool.TuiTools.all(toolEnv, terminalManager, permissionManager))
                addAll(com.neuron.ai.data.tool.AdbTools.all(toolEnv, terminalManager, permissionManager, deviceControlManager))
                add(com.neuron.ai.data.tool.BrowserTools.OpenUrl(toolEnv, permissionManager, browserManager, browserContextKey))
                add(com.neuron.ai.data.tool.BrowserTools.ReadPage(toolEnv, permissionManager, browserManager, browserContextKey))
                add(com.neuron.ai.data.tool.BrowserTools.FindOnPage(toolEnv, permissionManager, browserManager, browserContextKey))
                add(com.neuron.ai.data.tool.BrowserTools.GetLinks(toolEnv, permissionManager, browserManager, browserContextKey))
                add(com.neuron.ai.data.tool.BrowserTools.ClickElement(toolEnv, permissionManager, browserManager, browserContextKey))
                add(com.neuron.ai.data.tool.BrowserTools.TypeText(toolEnv, permissionManager, browserManager, browserContextKey))
                add(com.neuron.ai.data.tool.BrowserTools.SelectOption(toolEnv, permissionManager, browserManager, browserContextKey))
                add(com.neuron.ai.data.tool.BrowserTools.ScrollPage(toolEnv, permissionManager, browserManager, browserContextKey))
                add(com.neuron.ai.data.tool.BrowserTools.WaitFor(toolEnv, permissionManager, browserManager, browserContextKey))
                add(com.neuron.ai.data.tool.BrowserTools.ManageTabs(toolEnv, permissionManager, browserManager, browserContextKey))
                add(com.neuron.ai.data.tool.BrowserTools.BatchActions(toolEnv, permissionManager, browserManager, browserContextKey))
                add(com.neuron.ai.data.tool.BrowserTools.DownloadFile(toolEnv, permissionManager, browserManager, browserContextKey))
                add(com.neuron.ai.data.tool.BrowserTools.ManageDownloads(toolEnv, permissionManager, browserManager, browserContextKey))
                addAll(com.neuron.ai.data.tool.WebServerTools.all(toolEnv, localWebServerManager))
            }
            val inMemory = toolRegistry as? InMemoryToolRegistry
            if (inMemory != null) inMemory.registerAll(convTools)
            else convTools.forEach { toolRegistry.register(it) }
            memoryWorkspaceScopeProvider = {
                conversationRepository.getConversation(conversationId)?.workspaceId
            }
            activeScheduleConversationProvider = { conversationId }
            registeredToolsConversationId = conversationId
        }
    }

    private val initScope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val toolsReady = kotlinx.coroutines.CompletableDeferred<Unit>()

    init {
        com.neuron.ai.core.error.CrashRecorder.onBeforeCrashFlush = {
            chatTurnRegistry.flushAllActiveOnCrash()
        }
        com.neuron.ai.core.diagnostics.CodingEngineTelemetry.diagnosticsLog = diagnostics
        com.neuron.ai.core.diagnostics.CodingEngineTelemetry.spilloverStatsProvider = {
            spilloverResultStore.stats()
        }
        // Register tools & run startup background services off the main thread so cold launch renders immediately without UI stutter.
        initScope.launch {
            try {
                val workspace = java.io.File(context.filesDir, "workspace")
                val baseTools = buildList {
                    add(com.neuron.ai.data.tool.ToolSearchTool { toolRegistry.tools.first() })
                    add(SafeTools.CurrentTime())
                    add(SafeTools.Calculator())
                    add(SafeTools.TextStats())
                    add(SafeTools.FileRead(workspace))
                    add(SafeTools.FileSearch(workspace))
                    add(com.neuron.ai.data.tool.WebTools.WebSearch(searchOrchestrator, pageFetcher))
                    add(com.neuron.ai.data.tool.WebTools.WebRead(pageFetcher))
                    add(com.neuron.ai.data.tool.WebTools.WebReadBatch(pageFetcher))
                    add(com.neuron.ai.data.tool.WebTools.ImageSearch(comparisonImageResolver, pageFetcher))
                    add(com.neuron.ai.data.tool.ShowImagesTool())
                    add(com.neuron.ai.data.tool.RichItemsTool())
                    add(com.neuron.ai.data.tool.ComparisonTool())
                    add(com.neuron.ai.data.tool.PresentTool(
                        resolveLocalFile = { path, explicitName ->
                            com.neuron.ai.ui.files.FileRef.resolveAsync(appContext, path, explicitName)?.let { r ->
                                val ext = r.extension.uppercase()
                                com.neuron.ai.core.conversation.PresentedFileEntry(
                                    path = r.file?.absolutePath ?: r.uri.toString(),
                                    name = r.name,
                                    format = ext,
                                    mimeType = r.mime ?: com.neuron.ai.ui.files.FileRef.mimeFor(r.name) ?: "application/octet-stream",
                                    sizeBytes = r.sizeBytes ?: 0L,
                                    detail = listOfNotNull(
                                        ext.ifBlank { null },
                                        r.sizeLabel.takeIf { it != "unknown size" }
                                    ).joinToString(" · ")
                                )
                            }
                        },
                        readFileText = { path, maxChars ->
                            com.neuron.ai.ui.files.FileRef.resolveAsync(appContext, path)?.readText(appContext, maxChars)
                        }
                    ))
                    add(com.neuron.ai.data.tool.ReplySpacingTool())
                    add(com.neuron.ai.data.tool.QuestionTool())
                    addAll(memoryTools)
                    addAll(historicalContextTools)
                    add(parallelExecuteTool)
                    addAll(skillTools)
                    addAll(mcpTools)
                    addAll(scheduledTaskTools)
                    addAll(ragTools)
                    addAll(deviceTools)
                    addAll(documentStudioTools)
                    addAll(studio3dTools)
                    add(imageAnalyzerTool)
                    add(videoAnalyzerTool)
                    addAll(androidContextTools)
                    addAll(studyTools)
                    addAll(quizTools)
                    add(crossChatSearchTool)
                    addAll(watchdogTools)
                    add(teamSwarmTool)
                    addAll(googleTools)
                    addAll(gitHubTools)
                    addAll(
                        com.neuron.ai.data.tool.SecretsAndHttpTools.all(
                            vault = globalSecretsVault,
                            permissions = permissionManager,
                            httpClient = sharedOkHttpClient
                        )
                    )
                    addAll(
                        com.neuron.ai.data.tool.AiConfigAndVoiceTools.all(
                            providerRepository = providerRepository,
                            modelDiscoveryService = modelDiscoveryService,
                            omniRouteManager = omniRouteManager,
                            voiceSettingsRepository = voiceSettingsRepository,
                            voiceModelManager = voiceModelManager,
                            secretsVault = globalSecretsVault,
                            permissions = permissionManager
                        )
                    )
                }
                val inMemory = toolRegistry as? InMemoryToolRegistry
                if (inMemory != null) inMemory.registerAll(baseTools)
                else baseTools.forEach { toolRegistry.register(it) }
                mcpServerManager.syncToolsIntoRegistry()
            } finally {
                toolsReady.complete(Unit)
            }
        }

        initScope.launch {
            settingsRepository.searxngBaseUrl.collect { url ->
                searxngBaseUrlCache = url
            }
        }
        initScope.launch {
            settingsRepository.permissionMode.collect { modeKey ->
                (permissionManager as? SessionPermissionManager)?.syncModeFromStorage(
                    com.neuron.ai.core.permissions.PermissionMode.fromKey(modeKey)
                )
            }
        }
        initScope.launch {
            // Warm up Keystore, HTTP pool, notification channels & disk stores on IO off Frame 1
            // so opening the drawer or any Settings screen never hits synchronous IPC/disk work.
            runCatching { sharedOkHttpClient }
            runCatching { secureCredentials.get("__warmup") }
            providerRepository.ensureLoaded()
            localModelRepository.ensureManifestLoaded()
            (skillStore as? com.neuron.ai.data.skills.SkillRepositoryImpl)?.ensureLoaded()
            workspaceManager.ensureLoaded()
            taskManager.restore()
            (googleConnectorRepository as? com.neuron.ai.data.google.GoogleConnectorRepositoryImpl)?.ensureLoaded()
            (gitHubRepository as? com.neuron.ai.data.github.GitHubRepositoryImpl)?.ensureLoaded()
            runCatching { buildInfo }
            runCatching { voiceSettingsRepository }
            runCatching { deviceHealthMonitor.refreshSnapshotNow() }
            runCatching { downloadManager.restoreAsync() }
            // Yield so Frame 1 renders cleanly before catalog/network enrichment begins.
            kotlinx.coroutines.delay(500L)
            // Fast offline seed from Room / configured IDs immediately (<5ms)
            modelDiscoveryService.syncAllCatalogs(includeRemoteProbe = false)
            kotlinx.coroutines.delay(1_200L)
            if (googleConnectorRepository.configured) googleConnectorRepository.syncAccounts()
            omniRouteManager.startIfAutoEnabled()
            modelDiscoveryService.syncAllCatalogs(includeRemoteProbe = true)
            externalBenchmarkCollector.ensureAutoEnriched()
            kotlinx.coroutines.delay(1_200L)
            runCatching { studio3dEngineManager.preWarm() }
        }
        var autoRefreshJob: kotlinx.coroutines.Job? = null
        fun scheduleAutoIntelligenceRefresh() {
            autoRefreshJob?.cancel()
            autoRefreshJob = initScope.launch {
                kotlinx.coroutines.delay(500)
                modelDiscoveryService.syncAllCatalogs(includeRemoteProbe = true)
                externalBenchmarkCollector.ensureAutoEnriched()
            }
        }
        initScope.launch {
            providerRepository.configs.drop(1).collect {
                com.neuron.ai.core.intelligence.SessionPinCache.clear()
                runCatching { modelDiscoveryService.syncAllCatalogs(includeRemoteProbe = false) }
                scheduleAutoIntelligenceRefresh()
            }
        }
        initScope.launch {
            localModelRepository.models.drop(1).collect {
                scheduleAutoIntelligenceRefresh()
            }
        }
    }

    /**
     * Releases reclaimable caches, idle Chromium WebViews, offscreen 3D FBOs, and
     * idle ONNX sessions under Android memory pressure without interrupting active turns.
     */
    fun trimMemory(level: Int) {
        runCatching { studio3dEngineManager.trimMemory(level) }
        runCatching { browserManager.trimMemory(level) }
        runCatching {
            (semanticRouterEngine as? com.neuron.ai.data.intelligence.OnnxSemanticRouterEngine)?.trimMemory(level)
        }
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        ) {
            runCatching { com.neuron.ai.ui.chat.ChatFeedChunker.clearCache() }
            runCatching { com.neuron.ai.data.terminal.LspClientManager.shutdownAll() }
        }
    }
}
