package com.neuron.ai.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.neuron.ai.data.agent.ToolUsingAgent
import com.neuron.ai.di.AppContainer
import kotlinx.coroutines.flow.first

class ChatViewModelFactory(
    private val container: AppContainer,
    private val conversationId: String
) : ViewModelProvider.Factory {

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass.isAssignableFrom(ChatViewModel::class.java)) {
            "Unknown ViewModel: $modelClass"
        }
        // Conversation-scoped tool environment; registers this chat's
        // workspace/terminal/coding tools into the shared registry (same ids
        // replace on chat switch — one active chat screen at a time).
        // Registration is suspend; the factory runs it blockingly because
        // ViewModel creation is synchronous by design.
        // Milestone 3: the context engine injects relevant, scope-filtered
        // memory (global preferences + this conversation's project memory)
        // into each turn — never the whole store.
        val contextEngine = com.neuron.ai.ui.chat.ChatContextEngine(
            memoryBlockProvider = {
                val manager = container.memoryManager
                val workspaceId = container.memoryWorkspaceScopeProvider()
                val prefs = manager.relevant(
                    com.neuron.ai.core.memory.MemoryType.USER_PREFERENCE,
                    com.neuron.ai.data.memory.SCOPE_GLOBAL,
                    10
                )
                val project = workspaceId?.let { wsId ->
                    manager.relevant(com.neuron.ai.core.memory.MemoryType.PROJECT, wsId, 10)
                }.orEmpty()
                (prefs + project).take(16).ifEmpty { null }?.joinToString("\n") { entry ->
                    "- ${entry.key}: ${entry.value}"
                }
            }
        )
        return ChatViewModel(
            conversationId = conversationId,
            conversations = container.conversationRepository,
            providers = container.providerRepository,
            tasks = container.taskManager,
            dispatchers = container.dispatchers,
            logger = container.logger,
            agentFactory = { provider, model, toolIds ->
                ToolUsingAgent(
                    provider = provider,
                    model = model,
                    toolRegistry = container.toolRegistry,
                    toolExecutor = container.toolExecutor,
                    logger = container.logger,
                    maxSteps = 44,
                    spilloverStore = container.spilloverResultStore,
                    precomputeManager = container.backgroundPrecomputeManager,
                    secretRedactor = container.globalSecretsVault::redact
                )
            },
            defaultModelId = container.providerRepository.defaultModelId.value,
            toolIdsProvider = { container.toolRegistry.tools.first().map { it.id }.toSet() },
            importAttachmentFn = { uri -> container.attachmentStore.importFromUri(uri) },
            localModels = container.localModelRepository,
            localAiProvider = container.localAiProvider,
            importCaptureFn = { file -> container.attachmentStore.importCapture(file) },
            workspaces = container.workspaceManager,
            terminalManager = container.terminalManager,
            browserManager = container.browserManager,
            contextEngine = contextEngine,
            // Phase-3 shadow: run the orchestrator alongside the legacy
            // context engine; ChatViewModel.buildHistory() logs both and
            // still returns the legacy result until verified (§14.3).
            orchestrator = container.contextOrchestrator,
            attachmentStore = container.attachmentStore,
            settings = container.settingsRepository,
            imageResolver = container.comparisonImageResolver,
            skillStore = container.skillStore,
            appContext = container.appContext,
            applicationScope = container.backgroundAgentScope,
            ragRepository = container.ragRepository,
            deviceStorageRoot = container.deviceStorageRoot,
            parallelOrchestrator = container.parallelOrchestrator,
            healthMonitor = container.providerHealthMonitor,
            memoryExtractionEngine = container.memoryExtractionEngine,
            turnRegistry = container.chatTurnRegistry,
            toolSpecsProvider = {
                val allSpecs = container.toolRegistry.tools.first().map {
                    com.neuron.ai.core.provider.ToolSpec(it.id, it.description, it.parametersSchemaJson)
                }
                com.neuron.ai.core.agent.ToolDiscoveryEngine.selectActiveSpecs(allSpecs, emptySet())
            },
            contextSnapshotSink = { snap -> container.latestContextSnapshot.value = snap },
            onMemoryUpdated = { container.contextCoordinatorBridge.bumpMemoryRevision() },
            checkpointManager = container.workspaceCheckpointManager,
            spilloverStore = container.spilloverResultStore,
            onTurnStartedSink = { convId, turnId -> container.setActiveCheckpointTurnId(convId, turnId) },
            ensureConversationToolsReady = { container.ensureConversationToolsRegistered(conversationId) },
            projectRepository = container.projectRepository,
            secretsVault = container.globalSecretsVault
        ) as T
    }
}
