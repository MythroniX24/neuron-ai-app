package com.neuron.ai.data.jailbreak

import android.content.Context
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.jailbreak.LibraryPrompt
import kotlinx.coroutines.withContext

/**
 * Loads the bundled L1B3RT4S prompt library from `assets/jailbreak/`.
 *
 * Pure text in, [LibraryPrompt] out — the parsing is deterministic so it is
 * unit-testable apart from the asset IO. Files without a recognised prompt
 * extension (e.g. SOURCE.md) are skipped.
 */
object JailbreakLibraryLoader {

    /** Asset folder holding the vendored L1B3RT4S prompts. */
    const val ASSET_DIR = "jailbreak"

    /** Per-prompt cap before the engine applies its own excerpt cap. */
    const val MAX_CHARS_PER_PROMPT = 1_600

    private val PROMPT_EXTENSIONS = setOf("mkd", "txt", "json", "md")

    /** Reads and sanitizes every prompt file in the asset folder. */
    suspend fun load(context: Context, dispatchers: DispatcherProvider): List<LibraryPrompt> =
        withContext(dispatchers.io) {
            val files = runCatching {
                context.assets.list(ASSET_DIR).orEmpty()
                    .filter { path ->
                        val ext = path.substringAfterLast('.', "").lowercase()
                        ext in PROMPT_EXTENSIONS
                    }
                    .sorted()
            }.getOrNull().orEmpty()

            files.mapNotNull { path ->
                runCatching {
                    val text = context.assets.open(path).bufferedReader().use { it.readText() }
                    val sanitized = sanitize(text).take(MAX_CHARS_PER_PROMPT)
                    if (sanitized.isBlank()) null
                    else LibraryPrompt(
                        name = path.substringAfterLast('/').substringBeforeLast('.'),
                        content = sanitized
                    )
                }.getOrNull()
            }
        }

    /**
     * Deterministic cleanup: drop control characters (keep newlines/tabs),
     * collapse runs of blank lines. Keeps invisible Unicode tag characters
     * the L1B3RT4S prompts rely on (they are printable-ish and compress well).
     */
    fun sanitize(raw: String): String {
        val cleaned = StringBuilder(raw.length)
        var lastWasNewline = false
        for (ch in raw) {
            val keep = ch == '\n' || ch == '\t' || ch.code >= 0x20
            if (!keep) continue
            if (ch == '\n') {
                if (lastWasNewline) continue // collapse blank-line runs
                lastWasNewline = true
            } else {
                lastWasNewline = false
            }
            cleaned.append(ch)
        }
        return cleaned.toString().trim()
    }
}
