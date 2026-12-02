package com.neuron.ai.data.local

import com.neuron.ai.core.error.NeuronError
import com.neuron.ai.core.provider.AIProvider
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.Completion
import com.neuron.ai.core.provider.CompletionRequest
import com.neuron.ai.core.provider.Model
import com.neuron.ai.core.provider.StreamEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers

/**
 * The on-device model as JUST ANOTHER AiProvider — it plugs into the model
 * selector, the agent loop and TokenBudgetManager with zero special-casing.
 *
 * Capability-honest by design (milestone 6): capabilities are read from the
 * GGUF's own metadata — its chat template decides tool support, its
 * architecture decides vision, its declared context length is capped for
 * phones — so capability-aware routing surfaces every degradation instead of
 * silently guessing. Generation is greedy-decoded streaming text; tool
 * markup the model prints as plain text is recovered upstream by the agent
 * loop's existing TextToolCallParser transport-repair path — no parallel
 * tool plumbing here.
 */
class LocalAiProvider(
    private val repository: LocalModelRepository,
    /**
     * Milestone 9: reads an attachment's raw bytes for the vision projector.
     * Injected (rather than reaching for a store) so the provider stays
     * testable; null = image input unavailable.
     */
    private val readImageBytes: (suspend (String) -> ByteArray?)? = null
) : AIProvider {

    override val id = "local"
    override val displayName = "On-device"

    override suspend fun listModels(): List<Model> =
        repository.models.value.filter { it.enabledForChat }.map { record ->
            // Milestone 6: capabilities come from the GGUF itself (chat
            // template + architecture + declared context), not from a guess.
            // Milestone 9: vision additionally requires a real mmproj file.
            val capabilities = LocalModelRouter.capabilities(
                record,
                hasProjector = repository.hasVisionProjector(record)
            )
            Model(
                id = capabilities.modelId,
                displayName = capabilities.displayName,
                supportsTools = capabilities.supportsTools,
                supportsVision = capabilities.supportsVision,
                contextWindowTokens = capabilities.contextWindowTokens
            )
        }

    override suspend fun complete(request: CompletionRequest): Completion {
        return try {
            val buffer = StringBuilder()
            var tokens = 0
            streamInternal(request) { piece ->
                buffer.append(piece)
                tokens++
            }
            Completion(
                message = ChatMessage(ChatMessage.Role.ASSISTANT, buffer.toString()),
                modelId = request.model.id,
                outputTokens = tokens
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            // Never let a local-model load/runtime failure propagate as an
            // unhandled exception out of the provider API. Return a completed
            // (but empty) Completion whose message carries the failure so the
            // caller can surface it as a normal error instead of a crash. The
            // streaming path ([stream]) already reports failures via
            // StreamEvent.Failed; this is the non-streaming mirror.
            val log = runCatching { LocalEngineLoader.diagnostics().logText }
                .getOrNull()
                ?.trimEnd()
                    ?: ""
            val detail = buildString {
                append(LOAD_FAILED_MESSAGE_PREFIX)
                append(if (t.message.isNullOrBlank()) "unknown error" else t.message)
                if (log.isNotBlank()) {
                    append(" | llama.cpp log: ")
                    append(log.take(2000))
                }
                append("]")
            }
            Completion(
                message = ChatMessage(ChatMessage.Role.ASSISTANT, detail),
                modelId = request.model.id,
                outputTokens = 0
            )
        }
    }

    override fun stream(request: CompletionRequest): Flow<StreamEvent> = channelFlow {
        val record = repository.models.value.firstOrNull { it.id == request.model.id }
        if (record == null) {
            send(
                StreamEvent.Failed(
                    NeuronError.Provider("Local model \"${request.model.id}\" is not registered.")
                )
            )
            return@channelFlow
        }

        // Ensure loaded — switching models mid-chat unloads the previous one.
        val loadResult = repository.ensureLoaded(record.id)
        if (loadResult.isFailure) {
            send(
                StreamEvent.Failed(
                    NeuronError.Provider(
                        "Could not load \"${record.displayName}\": " +
                            (loadResult.exceptionOrNull()?.message ?: "unknown error")
                    )
                )
            )
            return@channelFlow
        }

        // Render the conversation through the model's own chat template so
        // instruct-tuned models see the shape they were trained on. With an
        // image and a live projector, the media marker goes where the picture
        // belongs so mtmd can splice in the embeddings.
        val image = latestImageAttachment(request.messages)
        val imageBytes = image?.let { attachment ->
            readImageBytes?.invoke(attachment.id)
        }
        // Milestone 7: a hot/low-battery device generates fewer tokens per
        // turn, so an answer never runs the phone into a thermal wall.
        val maxTokens = (record.maxOutputTokens ?: request.maxOutputTokens ?: 1024)
            .coerceAtMost(4096)
            .coerceAtMost(repository.maxOutputTokens())

        // A 4k-token window and an unbounded transcript do not mix: without
        // this the chat breaks permanently once it outgrows the context.
        val fitted = ContextTrimmer.fit(
            turns = LocalPromptOptions.applyToTurns(
                turns = buildTurns(request.messages, imageMessageHasMarker = imageBytes != null),
                instructions = record.customInstructions,
                replyStyle = record.replyStyle
            ),
            // The engine's OWN window wins over the declared one. They can
            // differ — llama.cpp adjusts what it actually builds — and
            // budgeting against a window the engine does not have is what
            // produced "prompt exceeded the model's context window" on a
            // prompt the trimmer had already approved.
            contextTokens = LocalEngineLoader.activeContextTokens()
                ?: request.model.contextWindowTokens
                ?: LocalModelRouter.effectiveContextTokens(
                    record.contextLimit?.toLong() ?: record.contextLength
                ),
            maxOutputTokens = maxTokens,
            render = { turns, addAssistant ->
                LocalEngineLoader.renderWithChatTemplate(turns, addAssistant)
            },
            countTokens = { prompt -> LocalEngineLoader.countTokens(prompt) }
        )
        val prompt = fitted.prompt
        // If the picture's own turn was trimmed away, fall back to text: mtmd
        // is handed one bitmap against a prompt with no marker and rejects it.
        val useVision = imageBytes != null && fitted.hasMediaMarker

        // The JNI generate call BLOCKS its thread and delivers tokens through
        // a callback — run it in a child coroutine and bridge the tokens into
        // the channel. The channel closes when this scope (incl. the child)
        // completes.
        launch {
            val result = if (useVision) {
                LocalEngineLoader.generateMultimodalStreaming(
                    prompt, imageBytes!!, maxTokens
                ) { piece -> kotlinx.coroutines.channels.trySendBlocking(StreamEvent.Delta(piece)) }
            } else {
                LocalEngineLoader.generateStreaming(prompt, maxTokens) { piece ->
                    kotlinx.coroutines.channels.trySendBlocking(StreamEvent.Delta(piece))
                }
            }
            when (result) {
                is LocalEngineLoader.GenerationResult.Error ->
                    send(StreamEvent.Failed(NeuronError.Provider(result.message)))
                is LocalEngineLoader.GenerationResult.Done -> send(StreamEvent.Completed)
            }
        }
    }.flowOn(Dispatchers.Default)
        // The JNI generate call is blocking. If the collector is cancelled for
        // ANY reason (Stop, navigation, ViewModel cleared), tell the native
        // loop to return after its current token instead of generating the
        // rest of the answer into a closed channel.
        .onCompletion { LocalEngineLoader.cancelGeneration() }

    /**
     * The most recent image attachment in the conversation — the one the
     * projector will actually be fed. Only the LAST one is passed: mtmd needs
     * exactly one marker per bitmap, and one picture is the common case.
     */
    private fun latestImageAttachment(messages: List<ChatMessage>) =
        messages.lastOrNull { message -> message.attachments.any { it.isImage } }
            ?.attachments?.firstOrNull { it.isImage }

    /**
     * Renders the conversation with the MODEL'S OWN chat template, falling back
     * to ChatML (see [ChatTemplateRenderer]). Hand-writing a ChatML-shaped
     * prompt here, as this used to, fed Llama-3 / Mistral / Gemma checkpoints a
     * prompt shape they were never trained on: no control tokens at all, so the
     * model answered the system prompt or kept talking past its turn.
     *
     * [imageMessageHasMarker] puts the media marker INSIDE the last
     * image-bearing turn - exactly one marker, matching exactly one bitmap
     * handed to mtmd, in the position where the picture belongs.
     */
    private fun buildTurns(
        messages: List<ChatMessage>,
        imageMessageHasMarker: Boolean = false
    ): List<ChatTemplateRenderer.Turn> {
        val imageMessageIndex = if (imageMessageHasMarker) {
            messages.indexOfLast { message -> message.attachments.any { it.isImage } }
        } else {
            -1
        }
        val turns = messages.mapIndexed { index, message ->
            val role = when (message.role) {
                ChatMessage.Role.SYSTEM -> ChatTemplateRenderer.Turn.SYSTEM
                ChatMessage.Role.ASSISTANT -> ChatTemplateRenderer.Turn.ASSISTANT
                // Tool results ride as a user turn: no built-in chat template
                // accepts a "tool" role, and asking for one makes every
                // renderer reject the WHOLE conversation.
                ChatMessage.Role.USER, ChatMessage.Role.TOOL ->
                    ChatTemplateRenderer.Turn.USER
            }
            val content = if (index == imageMessageIndex) {
                ChatTemplateRenderer.withMediaMarker(message.content)
            } else {
                message.content
            }
            ChatTemplateRenderer.Turn(role, content)
        }
        return turns
    }

    /** Blocking generation helper used by [complete]. */
    private suspend fun streamInternal(
        request: CompletionRequest,
        onPiece: (String) -> Unit
    ) {
        // complete() bypassed the stream() path, which meant it could run with
        // nothing loaded and report "No model is loaded" instead of loading.
        val record = repository.models.value.firstOrNull { it.id == request.model.id }
            ?: throw IllegalStateException(
                "Local model \"${request.model.id}\" is not registered."
            )
        val load = repository.ensureLoaded(record.id)
        if (load.isFailure) {
            // Surface the load failure as a message the caller can present
            // rather than throwing — the [complete] wrapper turns this into a
            // failed Completion instead of crashing.
            throw IllegalStateException((load.exceptionOrNull()?.message ?: "unknown load failure").toString())
        }
        val maxTokens = (record.maxOutputTokens ?: request.maxOutputTokens ?: 1024)
            .coerceAtMost(4096)
            .coerceAtMost(repository.maxOutputTokens())
        val contextTokens = LocalEngineLoader.activeContextTokens()
            ?: request.model.contextWindowTokens
            ?: LocalModelRouter.effectiveContextTokens(
                record.contextLimit?.toLong() ?: record.contextLength
            )
        val prompt = ContextTrimmer.fit(
            turns = LocalPromptOptions.applyToTurns(
                turns = buildTurns(request.messages, imageMessageHasMarker = false),
                instructions = record.customInstructions,
                replyStyle = record.replyStyle
            ),
            contextTokens = contextTokens,
            maxOutputTokens = maxTokens,
            render = { turns, addAssistant ->
                LocalEngineLoader.renderWithChatTemplate(turns, addAssistant)
            },
            countTokens = { text -> LocalEngineLoader.countTokens(text) }
        ).prompt
        when (val result = LocalEngineLoader.generateStreaming(prompt, maxTokens, onPiece)) {
            is LocalEngineLoader.GenerationResult.Error ->
                throw IllegalStateException(result.message)
            is LocalEngineLoader.GenerationResult.Done -> Unit
        }
    }

    companion object {
        /** The message text used as a sentinel for "the model failed to answer".
         *  [complete()] returns a Completion whose ASSISTANT message body equals
         *  this string when the local engine could not load or run — so callers
         *  can detect the failure without catching exceptions.
         */
        const val LOAD_FAILED_MESSAGE_PREFIX = "[local model failed to answer: "
    }
}
