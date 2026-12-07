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

/**
 * WorkManager background worker executing scheduled AI prompts with full tool access
 * (web search, files, MCP, RAG, etc.), persisting the reply into a chat, and
 * posting an AI summary notification.
 */
class ScheduledTaskWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val taskId = inputData.getString(KEY_TASK_ID) ?: return Result.failure()
        val container = (applicationContext as? NeuronApplication)?.container ?: return Result.failure()
        val scheduler = container.scheduledTaskManager
        val task = scheduler.getById(taskId) ?: return Result.success()

        scheduler.markRunning(task.id)
        val startedMs = System.currentTimeMillis()

        val providers = container.providerRepository
        val config = providers.config(task.providerId ?: providers.defaultProviderId.value)
            ?: providers.enabledConfig()
        val modelId = task.modelId
            ?: providers.defaultModelId.value
            ?: config?.defaultModelId
            ?: config?.modelIds?.firstOrNull()

        val provider = config?.let { providers.provider(it.id) }
        if (config == null || provider == null || modelId.isNullOrBlank()) {
            val err = "No enabled AI provider configured for scheduled task."
            scheduler.markCompleted(task.id, ScheduledRunStatus.FAILED, err)
            return Result.failure()
        }

        val conversationId = task.conversationId ?: "sched-chat-${task.id}"
        val conversations = container.conversationRepository
        if (conversations.getConversation(conversationId) == null) {
            conversations.createConversation(
                title = "Scheduled: ${task.title}",
                id = conversationId,
                providerId = config.id,
                modelId = modelId
            )
        }

        conversations.appendMessage(
            conversationId = conversationId,
            role = Message.Role.USER,
            content = task.prompt
        )

        val capabilityModel = Model(
            id = modelId,
            displayName = modelId,
            supportsVision = ModelCapabilities.estimateVision(modelId, config.visionEnabled),
            supportsTools = ModelCapabilities.estimateTools(modelId, config.toolsEnabled),
            contextWindowTokens = ModelCapabilities.estimateContextWindow(modelId)
        )

        val registeredToolIds = container.toolRegistry.tools.first().map { it.id }.toSet()
        // Exclude schedule.create inside a scheduled worker run to avoid self-spawning loops.
        val allowedToolIds = registeredToolIds.filterNot { it == "schedule.create" }.toSet()

        val agent = ToolUsingAgent(
            provider = provider,
            model = capabilityModel,
            toolRegistry = container.toolRegistry,
            toolExecutor = container.toolExecutor,
            logger = container.logger
        )

        val textBuffer = StringBuilder()
        val stepRecords = mutableListOf<AgentStepRecord>()
        var failureMessage: String? = null
        val customInstructionsEnabled = container.settingsRepository.customInstructionsEnabled.first()
        val customInstructions = if (customInstructionsEnabled) {
            container.settingsRepository.customInstructions.first().takeIf { it.isNotBlank() }
        } else null

        runCatching {
            agent.run(
                AgentGoal(
                    instruction = task.prompt,
                    conversationId = conversationId,
                    systemPromptSuffix = customInstructions,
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
                        val rec = AgentStepMapper.toRecord(event.activity)
                        stepRecords.removeAll { it.stepId == rec.stepId }
                        stepRecords.add(rec)
                    }
                    is AgentEvent.ActivityUpdated -> {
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
                    providerId = config.id,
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
        scheduler.markCompleted(task.id, status, summary)

        AgentRunService.notifyTaskCompleted(
            context = applicationContext,
            conversationId = conversationId,
            userPrompt = "[Scheduled: ${task.title}] ${task.prompt}",
            assistantReply = reply.takeIf { it.isNotBlank() },
            errorMessage = failureMessage,
            provider = provider,
            modelId = modelId,
            settingsRepository = container.settingsRepository
        )

        return if (status == ScheduledRunStatus.SUCCESS) Result.success() else Result.retry()
    }

    companion object {
        const val KEY_TASK_ID = "task_id"
    }
}
