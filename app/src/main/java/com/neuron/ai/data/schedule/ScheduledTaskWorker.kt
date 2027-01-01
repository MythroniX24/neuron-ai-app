package com.neuron.ai.data.schedule

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.neuron.ai.NeuronApplication
import com.neuron.ai.core.agent.AgentEvent
import com.neuron.ai.core.agent.AgentGoal
import com.neuron.ai.core.agent.AgentStepMapper
import com.neuron.ai.core.agent.ToolPolicy
import com.neuron.ai.core.conversation.AgentStepRecord
import com.neuron.ai.core.conversation.Message
import com.neuron.ai.core.conversation.MessageMetadata
import com.neuron.ai.core.provider.Model
import com.neuron.ai.core.schedule.ScheduledRunStatus
import com.neuron.ai.data.agent.AgentRunService
import com.neuron.ai.data.agent.ToolUsingAgent
import com.neuron.ai.data.provider.ModelCapabilities
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * WorkManager background worker executing scheduled AI prompts and autonomous AI self-requests
 * with FULL app tool access (files, coding, terminal, Python, browser, localhost server,
 * web search, GitHub, Google, ADB, notifications, schedules), persisting results into chat,
 * recording run telemetry logs, and posting summary notifications when enabled.
 */
class ScheduledTaskWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val taskId = inputData.getString(KEY_TASK_ID) ?: return Result.failure()
        val isManual = inputData.getBoolean(KEY_MANUAL_RUN, false)
        val chainDepth = inputData.getInt(KEY_CHAIN_DEPTH, 0)

        val container = (applicationContext as? NeuronApplication)?.container ?: return Result.failure()
        container.providerRepository.ensureLoaded()
        container.workspaceManager.ensureLoaded()
        val scheduler = container.scheduledTaskManager
        val task = scheduler.getById(taskId) ?: return Result.success()
        if (!task.enabled && !isManual) {
            return Result.success()
        }
        if (chainDepth > MAX_CHAIN_DEPTH) {
            scheduler.markCompleted(
                id = task.id,
                status = ScheduledRunStatus.FAILED,
                summary = "Blocked: exceeded max worker chain depth ($MAX_CHAIN_DEPTH)."
            )
            return Result.failure()
        }

        scheduler.markRunning(task.id)
        val startedMs = System.currentTimeMillis()

        val providers = container.providerRepository
        val isAutoTask = task.providerId == com.neuron.ai.data.intelligence.ParallelOrchestrator.AUTO_PROVIDER_ID ||
            task.modelId == com.neuron.ai.data.intelligence.ParallelOrchestrator.AUTO_MODEL_ID

        val conversationId = task.conversationId ?: "sched-chat-${task.id}"
        val conversations = container.conversationRepository

        // Ensure ALL conversation-scoped tools (filesystem, coding, terminal, Python, browser,
        // web.serve, ADB) are registered even when WorkManager wakes in a cold background process.
        container.ensureConversationToolsRegistered(conversationId)

        val resolvedPair: Triple<com.neuron.ai.core.provider.AIProvider, Model, String>? = if (isAutoTask) {
            val decision = container.parallelOrchestrator.planRoute(
                conversationId = conversationId,
                prompt = task.prompt,
                toolsAvailable = true
            )
            val chosen = decision.selected
            if (chosen != null) {
                val (autoProv, autoMod) = container.parallelOrchestrator.createAutoProvider(conversationId, decision)
                Triple(autoProv, autoMod, chosen.providerId)
            } else null
        } else {
            val config = providers.config(task.providerId ?: providers.defaultProviderId.value)
                ?: providers.enabledConfig()
            val modelId = task.modelId
                ?: providers.defaultModelId.value
                ?: config?.defaultModelId
                ?: config?.modelIds?.firstOrNull()
            val provider = config?.let { providers.provider(it.id) }
            if (config != null && provider != null && !modelId.isNullOrBlank()) {
                val cap = Model(
                    id = modelId,
                    displayName = modelId,
                    supportsVision = ModelCapabilities.estimateVision(modelId, config.visionEnabled),
                    supportsTools = ModelCapabilities.estimateTools(modelId, config.toolsEnabled),
                    contextWindowTokens = ModelCapabilities.estimateContextWindow(modelId)
                )
                Triple(provider, cap, config.id)
            } else null
        }

        if (resolvedPair == null) {
            val err = "No enabled AI provider configured for scheduled task."
            scheduler.markCompleted(
                id = task.id,
                status = ScheduledRunStatus.FAILED,
                summary = err,
                durationMs = System.currentTimeMillis() - startedMs
            )
            return Result.failure()
        }

        val (provider, capabilityModel, resolvedProviderId) = resolvedPair
        val modelId = capabilityModel.id

        if (conversations.getConversation(conversationId) == null) {
            conversations.createConversation(
                title = "Worker: ${task.title}",
                id = conversationId,
                providerId = resolvedProviderId,
                modelId = modelId
            )
        }

        conversations.appendMessage(
            conversationId = conversationId,
            role = Message.Role.USER,
            content = task.prompt
        )

        val registeredToolIds = container.toolRegistry.tools.first().map { it.id }.toSet()
        // Allow AI workers to schedule follow-ups & self-requests cleanly up to MAX_CHAIN_DEPTH.
        val selfSpawnTools = setOf("schedule.create", "schedule.send_self", "schedule.run_now")
        val allowedToolIds = if (chainDepth >= MAX_CHAIN_DEPTH) {
            registeredToolIds.filterNot { it in selfSpawnTools }.toSet()
        } else {
            registeredToolIds
        }

        val agent = ToolUsingAgent(
            provider = provider,
            model = capabilityModel,
            toolRegistry = container.toolRegistry,
            toolExecutor = container.toolExecutor,
            logger = container.logger,
            secretRedactor = container.globalSecretsVault::redact
        )

        val textBuffer = StringBuilder()
        val stepRecords = mutableListOf<AgentStepRecord>()
        val toolsUsed = linkedSetOf<String>()
        var failureMessage: String? = null
        val customInstructionsEnabled = container.settingsRepository.customInstructionsEnabled.first()
        val customInstructions = if (customInstructionsEnabled) {
            container.settingsRepository.customInstructions.first().takeIf { it.isNotBlank() }
        } else null

        val workerGuidance = buildString {
            append("AUTONOMOUS SCHEDULED WORKER CONTEXT:\n")
            append("- Task: ${task.title} (id=${task.id}, run=${task.runCount + 1}, depth=$chainDepth/$MAX_CHAIN_DEPTH)\n")
            append("- You are executing autonomously inside a background Neuron worker with access to all enabled app tools.\n")
            if (chainDepth < MAX_CHAIN_DEPTH) {
                append("- You may schedule follow-up checks or send delayed self-requests via `schedule.create` / `schedule.send_self` if additional async work is needed.")
            }
            if (!customInstructions.isNullOrBlank()) {
                append("\n\n").append(customInstructions)
            }
        }

        val historyMessages = conversations.messagesOf(conversationId).first()
            .filter { it.role == Message.Role.USER || it.role == Message.Role.ASSISTANT }
            .dropLast(1)
            .takeLast(8)
            .map { msg ->
                com.neuron.ai.core.provider.ChatMessage(
                    role = if (msg.role == Message.Role.USER) com.neuron.ai.core.provider.ChatMessage.Role.USER else com.neuron.ai.core.provider.ChatMessage.Role.ASSISTANT,
                    content = msg.content.take(4_000)
                )
            }

        runCatching {
            withContext(ScheduledTaskManager.WorkerChainDepthElement(chainDepth)) {
                agent.run(
                    AgentGoal(
                        instruction = task.prompt,
                        conversationId = conversationId,
                        history = historyMessages,
                        systemPromptSuffix = workerGuidance,
                        toolPolicy = if (capabilityModel.supportsTools) {
                            ToolPolicy.Only(allowedToolIds)
                        } else {
                            ToolPolicy.Only(emptySet())
                        }
                    )
                ).collect { event ->
                    when (event) {
                        is AgentEvent.TextDelta -> textBuffer.append(event.text)
                        is AgentEvent.TextBuffer -> {
                            textBuffer.clear()
                            textBuffer.append(event.text)
                        }
                        is AgentEvent.ActivityStarted -> {
                            event.activity.toolId?.let { toolsUsed += it }
                            val rec = AgentStepMapper.toRecord(event.activity)
                            stepRecords.removeAll { it.stepId == rec.stepId }
                            stepRecords.add(rec)
                        }
                        is AgentEvent.ActivityUpdated -> {
                            event.activity.toolId?.let { toolsUsed += it }
                            val rec = AgentStepMapper.toRecord(event.activity)
                            stepRecords.removeAll { it.stepId == rec.stepId }
                            stepRecords.add(rec)
                        }
                        is AgentEvent.Finished -> {
                            if (textBuffer.isBlank() && event.summary.isNotBlank()) {
                                textBuffer.append(event.summary)
                            }
                        }
                        is AgentEvent.Failed -> {
                            failureMessage = event.message
                        }
                        else -> Unit
                    }
                }
            }
        }.onFailure { err ->
            failureMessage = err.message ?: "Scheduled run failed"
        }

        val reply = textBuffer.toString().trim()
        val elapsed = System.currentTimeMillis() - startedMs
        if (reply.isNotBlank()) {
            conversations.appendMessage(
                conversationId = conversationId,
                role = Message.Role.ASSISTANT,
                content = reply,
                metadata = MessageMetadata(
                    providerId = resolvedProviderId,
                    modelId = modelId,
                    isError = failureMessage != null,
                    generationMs = elapsed,
                    agentSteps = stepRecords.toList()
                )
            )
        }

        val status = if (failureMessage == null && reply.isNotBlank()) {
            ScheduledRunStatus.SUCCESS
        } else {
            ScheduledRunStatus.FAILED
        }
        val summary = (failureMessage ?: reply).lineSequence().firstOrNull { it.isNotBlank() }?.take(180)
        scheduler.markCompleted(
            id = task.id,
            status = status,
            summary = summary,
            durationMs = elapsed,
            toolsUsed = toolsUsed.toList()
        )

        if (task.notifyOnComplete) {
            AgentRunService.notifyTaskCompleted(
                context = applicationContext,
                conversationId = conversationId,
                userPrompt = "[Worker: ${task.title}] ${task.prompt}",
                assistantReply = reply.takeIf { it.isNotBlank() },
                errorMessage = failureMessage,
                provider = provider,
                modelId = modelId,
                settingsRepository = container.settingsRepository
            )
        }

        if (status == ScheduledRunStatus.SUCCESS) return Result.success()
        return if (isTransientFailure(failureMessage) && runAttemptCount < 2) {
            Result.retry()
        } else {
            Result.failure()
        }
    }

    private fun isTransientFailure(message: String?): Boolean {
        val m = message?.lowercase().orEmpty()
        if (m.isEmpty()) return false
        return m.contains("timeout") ||
            m.contains("timed out") ||
            m.contains("429") ||
            m.contains("502") ||
            m.contains("503") ||
            m.contains("504") ||
            m.contains("rate limit") ||
            m.contains("network") ||
            m.contains("socket") ||
            m.contains("connect") ||
            m.contains("temporarily") ||
            m.contains("unavailable")
    }

    companion object {
        const val KEY_TASK_ID = "task_id"
        const val KEY_MANUAL_RUN = "manual_run"
        const val KEY_CHAIN_DEPTH = "chain_depth"
        const val MAX_CHAIN_DEPTH = 4
    }
}
