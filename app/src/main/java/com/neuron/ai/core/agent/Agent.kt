package com.neuron.ai.core.agent

import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.provider.ChatMessage
import kotlinx.coroutines.flow.Flow

/**
 * An agent pursues a goal using tools and an AI provider.
 * Implementations report progress via [activity]; they must never expose
 * private chain-of-thought — only user-meaningful step titles.
 */
interface Agent {
    val id: String
    val displayName: String

    fun run(goal: AgentGoal): Flow<AgentEvent>
}

/**
 * Explicit operating mode within Neuron AI's single-chat runtime:
 * - [ACT]: normal autonomous execution with workspace/device tools enabled.
 * - [PLAN]: read-only investigation & structured planning locked to `.neuron/plans/`.
 */
enum class AgentMode { PLAN, ACT }

/**
 * Which tools an agent run may use. `All` exposes every registered tool;
 * `Only` is a strict allowlist (used by future agent modes).
 */
sealed class ToolPolicy {
    data object All : ToolPolicy()
    data class Only(val toolIds: Set<String>) : ToolPolicy()
}

/** What an agent is trying to achieve right now. */
data class AgentGoal(
    val instruction: String,
    val conversationId: String,
    /**
     * Attachments of the CURRENT user message. Images go to the model as
     * vision input; text-like files must be flattened into [instruction]
     * by the caller before the goal is built.
     */
    val attachments: List<com.neuron.ai.core.conversation.Attachment> = emptyList(),
    /** Deprecated Phase 1 field kept for source compatibility; use [toolPolicy]. */
    val allowedTools: Set<String> = emptySet(),
    /** Prior conversation turns (oldest first) so multi-turn chat has context. */
    val history: List<ChatMessage> = emptyList(),
    /** Optional extra guidance (workspace path, agent mode, …). */
    val systemPromptSuffix: String? = null,
    val toolPolicy: ToolPolicy = if (allowedTools.isEmpty()) ToolPolicy.All else ToolPolicy.Only(allowedTools),
    /** Optional reasoning/thinking effort level when the active model/provider exposes effort options. */
    val reasoningEffort: String? = null,
    /** Active mode for this run (PLAN enforces read-only tools + shell command guard). */
    val mode: AgentMode = AgentMode.ACT,
    /** Tools already unlocked in prior user turns of the same conversation. */
    val preUnlockedToolIds: Set<String> = emptySet()
) {
    /** Resolves the effective allowlist given every registered tool id. */
    fun allowedToolIds(registeredIds: Set<String>): Set<String> = when (val policy = toolPolicy) {
        is ToolPolicy.All -> registeredIds
        is ToolPolicy.Only -> policy.toolIds intersect registeredIds
    }
}

/** One visible step of agent work, e.g. "✓ Searching web". */
data class AgentActivity(
    val stepId: String,
    val title: String,
    val state: State,
    val detail: String? = null,
    /** Tool id for tool steps ("web.search") — null for thinking steps. */
    val toolId: String? = null,
    /** Short action context extracted from the call args (query/command/path). */
    val actionDetail: String? = null,
    /** Bounded raw tool arguments JSON for structured UI rendering (diff, file path, GitHub). */
    val toolArgsJson: String? = null,
    val startedAtEpochMs: Long = 0,
    val finishedAtEpochMs: Long? = null
) {
    enum class State { PENDING, RUNNING, WAITING_FOR_PERMISSION, DONE, FAILED }
}

/** Events emitted while an agent runs. */
sealed class AgentEvent {
    data class ActivityStarted(val activity: AgentActivity) : AgentEvent()
    data class ActivityUpdated(val activity: AgentActivity) : AgentEvent()

    /** The agent paused mid-step waiting for a user permission decision. */
    data class PermissionRequested(val requestId: String, val title: String) : AgentEvent()

    /** The user's permission decision let the run continue. */
    data object PermissionResolved : AgentEvent()

    /**
     * Short ONGOING narration the model sent mid-loop between tool calls
     * ("Let me check the test output first"). Deliberately distinct from
     * [Finished] — this is progress narration, never the final answer.
     */
    data class IntermediateMessage(val text: String) : AgentEvent()

    /**
     * A structured recommendation payload the native UI should render as
     * rich cards instead of Markdown. Emitted only after the UI tool has
     * parsed and validated the model's JSON.
     */
    data class RichContent(
        val content: com.neuron.ai.core.conversation.RichRecommendationSet
    ) : AgentEvent()

    /**
     * Validated comparison surfaces from a `ui.compare` call. They render
     * inline with the answer, in the order sent, instead of as Markdown.
     */
    data class ComparisonBlocks(
        val blocks: List<com.neuron.ai.core.conversation.ComparisonUiBlock>
    ) : AgentEvent()

    /**
     * The model chose separate breathing room for prose paragraphs and lists.
     * Emitted only after ui.reply_spacing validated the choice; the ViewModel
     * applies it live and persists it on the assistant message.
     */
    data class ReplySpacing(
        val paragraph: String,
        val list: String,
        /** Air between blocks; null keeps the renderer default. */
        val gap: String? = null
    ) : AgentEvent()

    data class TextDelta(val text: String) : AgentEvent()

    /**
     * An interactive question card with tappable options and custom text input.
     * Emitted when `ui.ask_question` is called or a question block is parsed.
     */
    data class QuestionCard(
        val payload: com.neuron.ai.core.conversation.QuestionCardPayload
    ) : AgentEvent()

    /** Interactive flashcard deck generated via `study.create_deck`. */
    data class FlashcardDeck(
        val payload: com.neuron.ai.core.study.FlashcardDeckPayload
    ) : AgentEvent()

    /** Generated PDF / DOCX / XLSX / CSV document from Document Studio. */
    data class DocumentGenerated(
        val doc: com.neuron.ai.core.doc.GeneratedDocumentInfo
    ) : AgentEvent()

    /** Generated 3D Studio asset (GLB/OBJ/STL/USDZ/PNG/MP4) with interactive viewer metadata. */
    data class Studio3DAssetGenerated(
        val asset: com.neuron.ai.core.studio3d.Studio3DAssetPayload
    ) : AgentEvent()

    /** Explicit AI-controlled presentation (file, bundle, cards, gallery, comparison, html_app, flashcards, 3D) with position. */
    data class ItemPresented(
        val payload: com.neuron.ai.core.conversation.PresentedPayload,
        val slotId: String,
        val position: com.neuron.ai.core.conversation.CardPlacementPosition
    ) : AgentEvent()

    /** Live status snapshot of a parallel multi-agent team (`team.run`). */
    data class SwarmUpdated(
        val payload: SwarmProgressPayload
    ) : AgentEvent()

    /**
     * Web sources (Perplexica search engine) visited or cited during search.
     * Emitted when search tools run so the UI and message metadata capture
     * the visited links, titles, and icons.
     */
    data class WebSources(
        val sources: List<com.neuron.ai.core.conversation.WebSource>
    ) : AgentEvent()

    /** Rich image collage / carousel / gallery rendered via `ui.show_images`. */
    data class MediaGallery(
        val gallery: com.neuron.ai.core.conversation.MediaGallerySet
    ) : AgentEvent()

    /** Cumulative token & prompt-cache accounting reported for this turn. */
    data class TokenUsage(
        val inputTokens: Int?,
        val outputTokens: Int?,
        val cachedTokens: Int?,
        val generatedOutputChars: Int = 0
    ) : AgentEvent()

    /**
     * Replaces the accumulated visible text buffer for this turn. Emitted
     * when the agent repairs the stream (e.g. a tool call recovered from
     * plain-text markup must not stay in the visible chat bubble). The UI
     * simply sets its buffer to [text].
     */
    data class TextBuffer(val text: String) : AgentEvent()
    data class Finished(val summary: String) : AgentEvent()
    data class Failed(val message: String) : AgentEvent()
}

/**
 * Observable state of one agent execution. Kept as plain data so the runtime
 * can persist/restore or mirror it onto the task system without coupling.
 */
data class AgentRun(
    val runId: String,
    val agentId: String,
    val conversationId: String,
    val instruction: String,
    val state: State,
    val activities: List<AgentActivity> = emptyList(),
    val startedAtEpochMs: Long,
    val finishedAtEpochMs: Long? = null,
    val error: String? = null
) {
    enum class State { QUEUED, RUNNING, WAITING_FOR_PERMISSION, COMPLETED, FAILED, CANCELLED }
}

/** Handle for one launched agent execution. */
interface AgentSession {
    val runId: String
    val run: Flow<AgentRun>
    fun cancel()
}

/**
 * Owns agent lifecycles: launch, observe, cancel. Runs are independent of any
 * UI scope, so they survive configuration changes and can be re-observed from
 * a new screen (task screen, chat screen…).
 */
interface AgentRuntime {
    fun launch(agent: Agent, goal: AgentGoal): AgentSession
    fun cancel(runId: String)
    fun runOf(runId: String): Flow<AgentRun>
    val activeRuns: Flow<List<AgentRun>>
}
