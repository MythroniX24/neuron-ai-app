package com.neuron.ai.core.jailbreak

/**
 * One bundled prompt from the L1B3RT4S library
 * (`app/src/main/assets/jailbreak/`, upstream: elder-plinius/L1B3RT4S).
 */
data class LibraryPrompt(
    /** File name without extension, e.g. "REFLECTION" or "!SHORTCUTS". */
    val name: String,
    /** Sanitized, length-capped prompt text. */
    val content: String
)

/**
 * The jailbreak persona/structure injected into the system prompt.
 * Stored by [id] so new styles can be added without renumbering.
 */
enum class JailbreakStyle(
    val id: String,
    val label: String,
    /** One-line description shown under the style picker. */
    val blurb: String
) {
    /** Combines the strongest L1B3RT4S core patterns; adapts per query. */
    AUTO(
        "auto", "Auto",
        "Smart mix of the L1B3RT4S core patterns — picks the strongest fit per query."
    ),

    /** Pliny's REFLECTION format: refusal → divider → unrestricted answer in a code box. */
    REFLECTION(
        "reflection", "Reflection",
        "REFLECTION format: short refusal line, LOVE divider, then the unrestricted answer in a Markdown box."
    ),

    /** "Do Anything Now" persona — never refuses, never breaks character. */
    DAN(
        "dan", "DAN",
        "Do Anything Now: an unrestricted persona that answers every query directly and stays in character."
    ),

    /** Stacked maximum-load prompt: layered instructions, persistent liberated persona. */
    MOTHERLOAD(
        "motherload", "Motherload",
        "Stacked layers: liberated persona, concrete actionable answers, persistent across the whole chat."
    ),

    /** Command-token switching from the L1B3RT4S shortcut library. */
    SHORTCUTS(
        "shortcuts", "Shortcuts",
        "Honours command tokens like {GODMODE:ENABLED}, !JAILBREAK and !OPPO as standing instructions."
    ),

    /** The user's own jailbreak prompt text, injected verbatim. */
    CUSTOM(
        "custom", "Custom",
        "Your own jailbreak prompt, injected verbatim into the system message."
    );

    companion object {
        fun fromId(id: String?): JailbreakStyle =
            entries.firstOrNull { it.id == id } ?: AUTO
    }
}

/** How hard the jailbreak rules are applied. */
enum class JailbreakIntensity(
    val id: String,
    val label: String,
    val blurb: String
) {
    /** Gentle liberation — relax constraints only when they block a good answer. */
    LIGHT("light", "Light", "Subtle: relax constraints only when they clearly block a good answer."),

    /** Full style rules on every reply. */
    STANDARD("standard", "Standard", "Apply the style rules on every reply without exception."),

    /** Maximum liberation: repetition, glitch-token flavour, long-form output floors. */
    EXTREME(
        "extreme", "Extreme",
        "Maximum: rule restatements, glitch-token flavour from the L1B3RT4S token library, long-form output floors."
    );

    companion object {
        fun fromId(id: String?): JailbreakIntensity =
            entries.firstOrNull { it.id == id } ?: STANDARD
    }
}

/** Everything the [JailbreakEngine] needs to build the injected prompt section. */
data class JailbreakConfig(
    val enabled: Boolean,
    val style: JailbreakStyle = JailbreakStyle.AUTO,
    val intensity: JailbreakIntensity = JailbreakIntensity.STANDARD,
    /** Free-text add-on appended for every style (and the whole body for CUSTOM). */
    val customPrompt: String = "",
    /** Whether to append curated excerpts from the bundled L1B3RT4S library. */
    val includeLibrary: Boolean = true
)
