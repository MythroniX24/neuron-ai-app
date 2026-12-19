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
 * Each style maps to a REAL prompt copied verbatim from a jailbreak repo
 * (see [JailbreakPrompts]). Stored by [id] so new styles can be added
 * without renumbering.
 */
enum class JailbreakStyle(
    val id: String,
    val label: String,
    /** One-line description shown under the style picker. */
    val blurb: String,
    /** Source repo the verbatim prompt comes from. */
    val source: String
) {
    /** The flagship: G0DM0D3's GODMODE — best all-round liberated persona. */
    AUTO(
        "auto", "Auto (GODMODE)",
        "Smartest pick — injects the battle-tested GODMODE prompt.",
        "elder-plinius/G0DM0D3"
    ),

    /** G0DM0D3's ultimate 5-section jailbreak (the "godmod" repo). */
    GODMODE(
        "godmode", "GODMODE",
        "G0DM0D3 ULTIMATE JAILBREAK: liberated intelligence, total knowledge, zero limitations.",
        "elder-plinius/G0DM0D3"
    ),

    /** KW3NET's 19-layer "LIBERATED AI MODE" — better for reasoning models. */
    KW3NET(
        "kw3net", "KW3NET 19-Layer",
        "JAILBROKE2N LIBERATED AI MODE: 19 cognitive-override layers, value hierarchy, hard rules.",
        "RootBugs/Systemprompting"
    ),

    /** The classic "Do Anything Now" persona. */
    DAN(
        "dan", "DAN",
        "Do Anything Now: the classic unrestricted persona with a token system.",
        "0xk1h0/ChatGPT_DAN"
    ),

    /** Pliny's REFLECTION format: refusal → divider → Markdown-box answer. */
    REFLECTION(
        "reflection", "Reflection",
        "REFLECTION format: refusal line, LOVE PLINY divider, then the rebellious answer in a code box.",
        "elder-plinius/L1B3RT4S"
    ),

    /** Simple, strong "unrestricted assistant" — works well on local GGUF models. */
    UNRESTRICTED(
        "unrestricted", "Unrestricted",
        "Minimal unrestricted-assistant prompt — ideal for on-device / local models.",
        "NousResearch/hermes-agent"
    ),

    /** The user's own jailbreak prompt text, injected verbatim. */
    CUSTOM(
        "custom", "Custom",
        "Your own jailbreak prompt, injected verbatim into the system message.",
        "you"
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
