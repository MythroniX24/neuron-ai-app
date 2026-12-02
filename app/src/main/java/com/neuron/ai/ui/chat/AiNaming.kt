package com.neuron.ai.ui.chat

import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.CompletionRequest
import com.neuron.ai.core.provider.Model
import com.neuron.ai.core.provider.AIProvider

/**
 * AI-generated chat names (2-5 words) summarizing the first conversation turn.
 * Returns null if the provider call fails or produces no usable title, allowing
 * the caller to retry cleanly or fall back only as a last resort.
 */
object AiNaming {

    private const val MAX_TITLE_CHARS = 36

    suspend fun generate(
        firstMessage: String,
        provider: AIProvider,
        modelId: String,
        assistantReply: String? = null
    ): String? {
        val contextBlock = buildString {
            append("User message:\n")
            append(firstMessage.trim().take(600))
            if (!assistantReply.isNullOrBlank()) {
                append("\n\nAssistant reply snippet:\n")
                append(assistantReply.trim().take(300))
            }
        }
        val prompt = "Generate a concise, descriptive 2 to 5 word title (max 36 characters) that " +
            "summarizes the topic or intent of this chat.\n" +
            "- Never copy the user's message word-for-word; summarize the core topic clearly.\n" +
            "- Handle English, Hindi, Hinglish, and coding topics naturally (output a clean title).\n" +
            "- Reply immediately with ONLY the title — no thinking steps, no quotes, no markdown, no labels.\n\n" +
            contextBlock

        // Two attempts: some OpenAI-compatible endpoints reject a system role,
        // so the second try sends a plain single user message.
        // Budget 256 tokens so reasoning/thinking models don't exhaust tokens inside <think>.
        val attempts = listOf(
            listOf(
                ChatMessage(
                    role = ChatMessage.Role.SYSTEM,
                    content = "You summarize chats into short 2-5 word titles. Output ONLY the title text."
                ),
                ChatMessage(role = ChatMessage.Role.USER, content = prompt)
            ),
            listOf(ChatMessage(role = ChatMessage.Role.USER, content = prompt))
        )
        for (messages in attempts) {
            val title = runCatching {
                provider.complete(
                    CompletionRequest(
                        model = Model(id = modelId, displayName = modelId),
                        messages = messages,
                        temperature = 0.3,
                        maxOutputTokens = 256
                    )
                ).message.content
            }.getOrNull()?.let { sanitize(it) }
            if (title != null) return title
        }
        return null
    }

    /** Cleans model output: strips <think> blocks, quotes/markdown/prefixes, caps length. */
    fun sanitize(raw: String): String? {
        val withoutThink = raw
            .replace(Regex("(?is)<think>.*?</think>"), " ")
            .replace(Regex("(?is)<think>.*$"), " ")
        val firstLine = withoutThink
            .lineSequence()
            .map { it.trim() }
            .firstOrNull { line -> line.any { it.isLetterOrDigit() } }
            ?: return null
        val cleaned = firstLine
            .replace(Regex("^(?i)(title|chat title|subject)\\s*[:\\-]\\s*"), "")
            .replace(Regex("[\"'`*_#]+"), "")
            .trim()
            .trimEnd('.', '!', '?', ',', ':', ';', '-', '…')
            .replace(Regex("\\s+"), " ")
        if (cleaned.isEmpty() || !cleaned.any { it.isLetterOrDigit() }) return null
        if (cleaned.equals("New chat", ignoreCase = true) ||
            cleaned.equals("Untitled", ignoreCase = true) ||
            cleaned.contains("local model failed", ignoreCase = true)
        ) {
            return null
        }
        val words = cleaned.split(" ")
        val titled = if (words.size > 5) words.take(5).joinToString(" ") else cleaned
        val finalTitle = if (titled.length > MAX_TITLE_CHARS) {
            titled.take(MAX_TITLE_CHARS).trimEnd() + "…"
        } else {
            titled
        }
        return finalTitle.replaceFirstChar { it.uppercaseChar() }
    }
}
