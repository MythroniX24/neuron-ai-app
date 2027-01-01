package com.neuron.ai.ui.chat

import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.CompletionRequest
import com.neuron.ai.core.provider.Model
import com.neuron.ai.core.provider.AIProvider

/**
 * AI-generated concise topic titles (2-3 words) summarizing the first conversation turn.
 * Returns null if the provider call fails or produces no usable title so the caller
 * can retry with another model without copying the first words of the prompt verbatim.
 */
object AiNaming {

    private const val MAX_TITLE_CHARS = 34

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
        val prompt = "Write a concise 2 to 3 word topic title (max 34 characters) for this chat.\n" +
            "- NEVER copy the opening words of the user's message verbatim; summarize the actual topic/intent.\n" +
            "- Examples: 'hi mujhe python sikhao' -> 'Python Learning Guide', 'fix crash in login' -> 'Login Crash Fix'.\n" +
            "- Reply immediately with ONLY the 2-3 word title — no quotes, no markdown, no labels, no reasoning.\n\n" +
            contextBlock

        val attempts = listOf(
            listOf(
                ChatMessage(
                    role = ChatMessage.Role.SYSTEM,
                    content = "Summarize the chat into an original 2-3 word title. Output ONLY the title."
                ),
                ChatMessage(role = ChatMessage.Role.USER, content = prompt)
            ),
            listOf(ChatMessage(role = ChatMessage.Role.USER, content = prompt))
        )
        val rawPromptTokens = firstMessage.trim().lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
        for (messages in attempts) {
            val title = runCatching {
                provider.complete(
                    CompletionRequest(
                        model = Model(id = modelId, displayName = modelId),
                        messages = messages,
                        temperature = 0.25,
                        maxOutputTokens = 400,
                        reasoningEffort = "low"
                    )
                ).message.content
            }.getOrNull()?.let { sanitize(it, rawPromptTokens) }
            if (title != null) return title
        }
        return null
    }

    /** Cleans model output: strips <think> blocks, quotes/markdown/prefixes, caps at 3 words. */
    fun sanitize(raw: String, rawPromptTokens: List<String> = emptyList()): String? {
        val withoutThink = raw
            .replace(Regex("(?is)<think>.*?</think>"), " ")
            .replace(Regex("(?is)<think>.*$"), " ")
        val firstLine = withoutThink
            .lineSequence()
            .map { it.trim() }
            .firstOrNull { line -> line.any { it.isLetterOrDigit() } }
            ?: return null
        val cleaned = firstLine
            .replace(Regex("^(?i)(title|chat title|subject|topic)\\s*[:\\-]\\s*"), "")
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
        val words = cleaned.split(" ").filter { it.isNotBlank() }
        val titled = words.take(3).joinToString(" ")
        if (rawPromptTokens.size >= 4 && words.size >= 2) {
            val opening3 = rawPromptTokens.take(3).joinToString(" ")
            if (titled.equals(opening3, ignoreCase = true)) {
                return null
            }
        }
        val finalTitle = if (titled.length > MAX_TITLE_CHARS) {
            titled.take(MAX_TITLE_CHARS).trimEnd() + "…"
        } else {
            titled
        }
        return finalTitle.replaceFirstChar { it.uppercaseChar() }
    }
}
