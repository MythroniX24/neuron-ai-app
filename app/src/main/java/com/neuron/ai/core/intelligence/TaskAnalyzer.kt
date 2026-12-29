package com.neuron.ai.core.intelligence

import com.neuron.ai.core.conversation.Attachment
import com.neuron.ai.core.provider.ChatMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Deterministic-first request analyzer (§7).
 *
 * Inspects prompt structure, domain vocabulary, attachments, tools, requested output format,
 * privacy hints, and history length to synthesize a [TaskProfile] in <2ms without network I/O.
 *
 * Optionally refines ambiguous/complex requests through a caller-supplied lightweight LLM hook
 * strictly when configured and complexity/ambiguity warrants it — never blocks routine turns.
 */
object TaskAnalyzer {

    private val CODE_FENCE_REGEX = Regex("```([a-zA-Z0-9_+-]*)")
    private val INLINE_CODE_REGEX = Regex("`[^`\\n]+`")
    private val STACK_TRACE_REGEX = Regex(
        "(?i)(exception|traceback|stacktrace|nullpointerexception|assertionerror|syntaxerror|" +
            "compile failed|unresolved reference|segfault|exit code [1-9]|at [a-z0-9_.]+\\()"
    )
    private val CODING_KEYWORDS = Regex(
        "(?i)\\b(code|function|class|refactor|implement|api|endpoint|algorithm|compile|gradle|" +
            "compose|kotlin|java|python|typescript|javascript|rust|golang|sql|regex|script|" +
            "repository|architecture|unit test|widget|html|css|react|android|" +
            "website|webpage|app bana|code likh|program likh|coding)\\b"
    )
    private val CREATION_BUILD_KEYWORDS = Regex(
        "(?i)\\b(build|create|develop|craft|generate|webapp|web app|landing page|dashboard|" +
            "portfolio|game|snake|tetris|chess|calculator|tracker|converter|simulation|frontend|backend|" +
            "full[- ]?stack|bana do|banao|bnado|tayyar kar|tayyar karo|design kar|design karo|likh do)\\b"
    )
    private val SPATIAL_3D_KEYWORDS = Regex(
        "(?i)\\b(3d|studio3d|three\\.?js|3d model|3d car|car model|sports car|supercar|hypercar|" +
            "vehicle|character rig|sculpt|glb|gltf|stl|obj|usdz|fbx|pathtrace|raytrace|ocean waves)\\b"
    )
    private val NO_CODE_NEGATION_REGEX = Regex(
        "(?i)\\b(code mat|no code|without code|sirf concept|only explain)\\b"
    )
    private val DEBUG_KEYWORDS = Regex(
        "(?i)\\b(debug|fix bug|crash|error|failing|doesn't work|broken|regression|root cause|" +
            "race condition|memory leak|anr|exception|" +
            "fix kar|fix karo|sahi kar|sahi karo|nahi chal|kaam nahi|crash ho|phas gaya)\\b"
    )
    private val MATH_KEYWORDS = Regex(
        "(?i)\\b(solve|equation|integral|derivative|matrix|eigen|probability|theorem|proof|" +
            "calculus|algebra|geometry|trigonometry|polynomial|prime|factorial|statistics)\\b|[∫∑∏√±≈≠≤≥^]"
    )
    private val REASONING_KEYWORDS = Regex(
        "(?i)\\b(compare|trade-off|tradeoff|design|architect|evaluate|analyze|deduce|" +
            "why|strategy|plan|step by step|verify|critique|synthesize|logic|puzzle|" +
            "research|deep dive|investigate|comprehensive|report|survey|literature|" +
            "samjhao|kyu|kaise|antar batao|compare kar|detail me|khoj)\\b"
    )
    private val RESEARCH_KEYWORDS = Regex(
        "(?i)\\b(research|deep research|deep dive|investigate|comprehensive|case study|" +
            "whitepaper|literature review|market analysis|benchmark comparison|research kar|research karo)\\b"
    )
    private val SCIENCE_KEYWORDS = Regex(
        "(?i)\\b(physics|chemistry|biology|quantum|thermodynamics|molecule|reaction|" +
            "genetics|neuroscience|astrophysics|hypothesis|experiment|stoichiometry)\\b"
    )
    private val CREATIVE_KEYWORDS = Regex(
        "(?i)\\b(story|poem|essay|script|dialogue|novel|tagline|creative|rewrite|tone|" +
            "blog post|lyrics|brainstorm|metaphor)\\b"
    )
    private val DATA_KEYWORDS = Regex(
        "(?i)\\b(csv|dataset|dataframe|pandas|table|chart|metrics|correlation|regression|" +
            "distribution|kpi|cohort|summarize numbers|aggregate|spreadsheet|xlsx)\\b"
    )
    private val JSON_KEYWORDS = Regex(
        "(?i)\\b(json|schema|structured output|extract fields|yaml|toml|xml payload|strict format)\\b"
    )
    private val SENSITIVE_KEYWORDS = Regex(
        "(?i)\\b(private|confidential|offline|on-device|local only|do not send|sensitive|" +
            "secret|ssn|medical record|bank statement)\\b"
    )
    private val MULTILINGUAL_KEYWORDS = Regex(
        "(?i)\\b(translate|translation|hindi|spanish|french|german|japanese|arabic|chinese|" +
            "korean|hinglish|urdu|portuguese|russian|localize)\\b"
    )
    private val AGENTIC_KEYWORDS = Regex(
        "(?i)\\b(search the web|browse|open browser|terminal|run command|execute|schedule|" +
            "create file|edit file|check github|google drive|email|calendar|deploy|research|investigate|find sources)\\b"
    )
    private val LANGUAGE_HINTS = listOf(
        "kotlin" to "kotlin",
        "python" to "python",
        "typescript" to "typescript",
        "javascript" to "javascript",
        "rust" to "rust",
        "java " to "java",
        "sql" to "sql",
        "c++" to "cpp",
        "golang" to "go",
        "html" to "html"
    )

    fun analyze(
        prompt: String,
        attachments: List<Attachment> = emptyList(),
        history: List<ChatMessage> = emptyList(),
        toolsAvailable: Boolean = false,
        routingPreference: RoutingPreferenceConfig = RoutingPreferenceConfig()
    ): TaskProfile {
        val startedNs = System.nanoTime()
        val trimmed = prompt.trim()
        val lower = trimmed.lowercase()

        val hasImages = attachments.any { it.isImage } ||
            history.takeLast(if (routingPreference.contextAwareRoutingEnabled) 4 else 2).any { msg ->
                msg.attachments.any { it.isImage }
            }
        val hasAudio = attachments.any {
            it.mimeType.startsWith("audio/", ignoreCase = true)
        }
        val hasDocs = attachments.any { it.isText || it.kind == Attachment.Kind.PDF } ||
            (routingPreference.contextAwareRoutingEnabled && history.takeLast(3).any { msg ->
                msg.attachments.any { it.isText || it.kind == Attachment.Kind.PDF }
            })
        val hasCodeFence = CODE_FENCE_REGEX.containsMatchIn(trimmed)
        val hasInlineCode = INLINE_CODE_REGEX.containsMatchIn(trimmed)
        val hasStackTrace = STACK_TRACE_REGEX.containsMatchIn(trimmed)
        val nonAsciiRatio = if (trimmed.isEmpty()) 0.0 else {
            trimmed.count { it.code > 127 }.toDouble() / trimmed.length
        }

        // Context-aware signal extraction from recent conversation history + compacted summary
        val contextSummary = if (routingPreference.contextAwareRoutingEnabled && history.isNotEmpty()) {
            extractRoutingContextSummary(history, routingPreference.contextHistoryTurns)
        } else null
        val isFollowUp = SemanticPrototypeBank.isAnaphoricFollowUp(trimmed)
        val recentHistoryLower = contextSummary?.lowercase().orEmpty()
        val contextHasRecentErrors = recentHistoryLower.contains("exception") ||
            recentHistoryLower.contains("error") ||
            recentHistoryLower.contains("failed") ||
            recentHistoryLower.contains("crash")
        val contextHasCode = recentHistoryLower.contains("```") ||
            CODING_KEYWORDS.containsMatchIn(recentHistoryLower)
        val contextHasMath = MATH_KEYWORDS.containsMatchIn(recentHistoryLower)
        val contextHasData = DATA_KEYWORDS.containsMatchIn(recentHistoryLower)

        // NadirClaw + LiteLLM multi-turn signals: active agentic cycles + stalled tool loop detection
        val toolMessagesCount = history.count { it.role == ChatMessage.Role.TOOL }
        val recentToolSignatures = history
            .filter { it.role == ChatMessage.Role.ASSISTANT && it.toolCalls.isNotEmpty() }
            .flatMap { msg -> msg.toolCalls.map { "${it.toolId}(${it.argumentsJson.take(120)})" } }
        val isStalledLoop = TurnSignalDetector.detectStalledToolLoop(recentToolSignatures)

        val inheritFromContext = routingPreference.contextAwareRoutingEnabled &&
            contextSummary != null &&
            (isFollowUp || contextHasRecentErrors || toolMessagesCount > 0)

        val isDebug = hasStackTrace || DEBUG_KEYWORDS.containsMatchIn(trimmed) || isStalledLoop ||
            (inheritFromContext && contextHasRecentErrors && !isTrivialGreeting(trimmed))
        val isResearch = RESEARCH_KEYWORDS.containsMatchIn(trimmed)
        val noCodeNegated = !hasCodeFence && !hasInlineCode && NO_CODE_NEGATION_REGEX.containsMatchIn(trimmed)
        val isCreationBuild = !noCodeNegated && CREATION_BUILD_KEYWORDS.containsMatchIn(trimmed)
        val is3dDesign = !noCodeNegated && SPATIAL_3D_KEYWORDS.containsMatchIn(trimmed)
        val isCoding = hasCodeFence || hasInlineCode ||
            (!noCodeNegated && (isCreationBuild || is3dDesign)) ||
            (!noCodeNegated && CODING_KEYWORDS.containsMatchIn(trimmed) && !(isResearch && !lower.contains("code") && !lower.contains("implement") && !lower.contains("script"))) ||
            (inheritFromContext && contextHasCode && !isTrivialGreeting(trimmed) && !isResearch)
        val isMath = MATH_KEYWORDS.containsMatchIn(trimmed) ||
            (inheritFromContext && contextHasMath && !isTrivialGreeting(trimmed))
        val isScience = SCIENCE_KEYWORDS.containsMatchIn(trimmed)
        val isData = DATA_KEYWORDS.containsMatchIn(trimmed) ||
            (inheritFromContext && contextHasData && !isTrivialGreeting(trimmed))
        val isJson = JSON_KEYWORDS.containsMatchIn(trimmed)
        val isCreative = CREATIVE_KEYWORDS.containsMatchIn(trimmed)
        val isMultilingual = nonAsciiRatio > 0.12 || MULTILINGUAL_KEYWORDS.containsMatchIn(trimmed)
        val isAgentic = toolsAvailable && (AGENTIC_KEYWORDS.containsMatchIn(trimmed) || isResearch || is3dDesign ||
            (isCreationBuild && (lower.contains("file") || lower.contains("project") || lower.contains("workspace") || lower.contains("app") || lower.contains("website"))))
        val isReasoning = REASONING_KEYWORDS.containsMatchIn(trimmed) ||
            isResearch ||
            isCreationBuild ||
            is3dDesign ||
            (inheritFromContext && (contextHasRecentErrors || isStalledLoop))

        val historyChars = history.sumOf { it.content.length }
        val totalChars = historyChars + trimmed.length
        val estimatedTokens = ((totalChars / 3.6).toInt() + if (hasImages) 1_200 else 0).coerceAtLeast(128)
        val isLongContext = estimatedTokens >= 12_000 || attachments.size >= 2 || hasDocs && trimmed.length > 1500

        val category = when {
            hasImages -> TaskCategory.MULTIMODAL_VISION
            hasAudio -> TaskCategory.AUDIO_PROCESSING
            isDebug -> TaskCategory.DEBUGGING
            isResearch -> TaskCategory.LOGICAL_REASONING
            isLongContext && (isCoding || lower.contains("codebase") || lower.contains("repository")) ->
                TaskCategory.CODEBASE_ANALYSIS
            isLongContext -> TaskCategory.LONG_CONTEXT_RETRIEVAL
            isCoding && trimmed.length > 420 -> TaskCategory.CODEBASE_ANALYSIS
            isCoding -> TaskCategory.CODING
            isData -> TaskCategory.DATA_ANALYSIS
            isMath -> TaskCategory.MATHEMATICS
            isScience -> TaskCategory.SCIENTIFIC_ANALYSIS
            isJson -> TaskCategory.STRUCTURED_EXTRACTION
            isAgentic -> TaskCategory.AGENTIC_WORKFLOW
            isMultilingual && !isReasoning -> TaskCategory.MULTILINGUAL
            isCreative -> TaskCategory.CREATIVE_WRITING
            isReasoning -> TaskCategory.LOGICAL_REASONING
            else -> TaskCategory.SIMPLE_QA
        }

        val capabilities = linkedSetOf<CapabilityCategory>().apply {
            addAll(category.primaryCapabilities)
            if (hasImages) add(CapabilityCategory.VISION)
            if (hasAudio) add(CapabilityCategory.AUDIO)
            if (isCoding || isDebug) add(CapabilityCategory.CODING)
            if (isDebug) add(CapabilityCategory.DEBUGGING)
            if (isMath) add(CapabilityCategory.MATHEMATICS)
            if (isScience) add(CapabilityCategory.SCIENTIFIC_REASONING)
            if (isReasoning || isDebug || isMath || isScience) add(CapabilityCategory.LOGICAL_REASONING)
            if (isJson) add(CapabilityCategory.STRUCTURED_OUTPUT)
            if (isAgentic) {
                add(CapabilityCategory.TOOL_CALLING)
                add(CapabilityCategory.AGENTIC)
            }
            if (isLongContext) add(CapabilityCategory.LONG_CONTEXT)
            if (isMultilingual) add(CapabilityCategory.MULTILINGUAL)
        }.toList()

        val complexityScore = buildComplexityScore(
            trimmed = trimmed,
            estimatedTokens = estimatedTokens,
            inheritFromContext = inheritFromContext,
            hasImages = hasImages,
            hasDocs = hasDocs,
            hasCodeFence = hasCodeFence,
            hasStackTrace = hasStackTrace,
            isDebug = isDebug,
            isCoding = isCoding,
            isMath = isMath,
            isScience = isScience,
            isReasoning = isReasoning,
            isAgentic = isAgentic,
            toolMessagesCount = toolMessagesCount,
            isStalledLoop = isStalledLoop,
            capabilityCount = capabilities.size
        ) + (if (isResearch) 3 else 0) + (if (isCreationBuild) 2 else 0) + (if (is3dDesign) 2 else 0)
        val complexity = when {
            complexityScore >= 7 -> TaskComplexity.LEVEL_4_EXPERT
            complexityScore >= 4 -> TaskComplexity.LEVEL_3_COMPLEX
            complexityScore >= 2 -> TaskComplexity.LEVEL_2_MEDIUM
            else -> TaskComplexity.LEVEL_1_SIMPLE
        }

        val inputModalities = buildSet {
            add(Modality.TEXT)
            if (hasImages) add(Modality.IMAGE)
            if (hasAudio) add(Modality.AUDIO)
            if (hasCodeFence || isCoding) add(Modality.CODE)
            if (hasDocs) add(Modality.DOCUMENT)
        }

        val outputFormat = when {
            lower.contains("html") || lower.contains("game") || lower.contains("mini app") -> OutputFormat.HTML_APP
            lower.contains("diagram") || lower.contains("mindmap") || lower.contains("timeline") || lower.contains("chart") ->
                OutputFormat.DIAGRAM
            isJson -> OutputFormat.JSON
            lower.contains("table") || lower.contains("compare") -> OutputFormat.MARKDOWN_TABLE
            isCoding || isDebug -> OutputFormat.CODE
            else -> OutputFormat.PROSE
        }

        val detectedLang = CODE_FENCE_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
            ?: LANGUAGE_HINTS.firstOrNull { (k, _) -> lower.contains(k) }?.second
            ?: if (routingPreference.contextAwareRoutingEnabled && !contextSummary.isNullOrBlank()) {
                CODE_FENCE_REGEX.find(contextSummary)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
                    ?: LANGUAGE_HINTS.firstOrNull { (k, _) -> recentHistoryLower.contains(k) }?.second
            } else null

        val privacyRequirement = when {
            routingPreference.mode == RoutingMode.LOCAL_ONLY -> PrivacyRequirement.LOCAL_ONLY
            lower.contains("local only") || lower.contains("offline only") -> PrivacyRequirement.LOCAL_ONLY
            routingPreference.mode == RoutingMode.PRIVACY_FIRST || SENSITIVE_KEYWORDS.containsMatchIn(trimmed) ->
                PrivacyRequirement.SENSITIVE
            else -> PrivacyRequirement.NORMAL
        }

        val contextRequirement = when {
            estimatedTokens >= 12_000 -> "high"
            estimatedTokens >= 3_500 -> "medium"
            else -> "low"
        }

        val toolCallingRequired = isAgentic ||
            is3dDesign && toolsAvailable ||
            (toolsAvailable && (lower.contains("search") || lower.contains("file") || lower.contains("workspace") ||
                lower.contains("terminal") || lower.contains("github") || lower.contains("google") || lower.contains("weather") ||
                lower.contains("latest") || lower.contains("today") || lower.contains("news") || lower.contains("price")))

        val priority = when (routingPreference.mode) {
            RoutingMode.MAXIMUM_QUALITY -> PriorityMode.QUALITY
            RoutingMode.FASTEST -> PriorityMode.SPEED
            RoutingMode.ECONOMY -> PriorityMode.COST
            else -> if (complexity >= TaskComplexity.LEVEL_3_COMPLEX) PriorityMode.QUALITY else PriorityMode.BALANCED
        }

        val wordCount = trimmed.split(Regex("\\s+")).count { it.isNotBlank() }
        val isAmbiguous = wordCount in 4..40 &&
            capabilities.size <= 2 &&
            category == TaskCategory.SIMPLE_QA &&
            (isReasoning || trimmed.contains("?"))

        val multiStepKeywords = listOf(" and then ", " plus ", " also review ", " compare ", " full analysis ", " end-to-end ", " architecture")
        val supportsMultiModel = routingPreference.multiModelOrchestrationEnabled &&
            complexity >= TaskComplexity.LEVEL_3_COMPLEX &&
            !toolCallingRequired &&
            (trimmed.length > 260 || multiStepKeywords.count { lower.contains(it) } >= 2 ||
                (isCoding && isReasoning) || lower.contains("review"))

        val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
        return TaskProfile(
            category = category,
            complexity = complexity,
            requiredCapabilities = capabilities,
            reasoningRequired = complexity >= TaskComplexity.LEVEL_3_COMPLEX || isReasoning || isMath || isDebug || isScience,
            inputModalities = inputModalities,
            outputFormat = outputFormat,
            estimatedContextTokens = estimatedTokens,
            contextRequirement = contextRequirement,
            toolCallingRequired = toolCallingRequired,
            programmingLanguage = detectedLang,
            privacyRequirement = privacyRequirement,
            costPreference = priority,
            latencyPriority = if (routingPreference.mode == RoutingMode.FASTEST) PriorityMode.SPEED else PriorityMode.BALANCED,
            isAmbiguous = isAmbiguous,
            supportsMultiModelDecomposition = supportsMultiModel,
            analysisSource = if (!contextSummary.isNullOrBlank() && inheritFromContext) "deterministic+context" else "deterministic",
            analysisTimeMs = elapsedMs,
            contextSummaryUsed = contextSummary?.take(220)
        )
    }

    fun isTrivialGreeting(prompt: String): Boolean {
        val clean = prompt.trim().lowercase().replace(Regex("[!?.,]+$"), "")
        if (clean.isEmpty() || clean.length > 26) return false
        return clean in setOf(
            "hi", "hii", "hiii", "hello", "hey", "yo", "sup",
            "ok", "okay", "k", "yes", "no", "haan", "hn", "acha", "thik", "theek",
            "thanks", "thank you", "thx", "ty", "bye", "namaste", "good morning", "good night"
        )
    }

    fun isFastGreetingBypass(
        prompt: String,
        attachments: List<Attachment>,
        history: List<ChatMessage>
    ): Boolean {
        if (attachments.isNotEmpty()) return false
        if (!isTrivialGreeting(prompt)) return false
        val recentErr = history.takeLast(2).any { msg ->
            msg.role == ChatMessage.Role.TOOL && msg.content.contains("error", ignoreCase = true)
        }
        return !recentErr
    }

    /**
     * Extracts a compact, token-efficient summary of recent turns, compacted state,
     * tool failures, and programming language clues for context-aware routing.
     */
    fun extractRoutingContextSummary(history: List<ChatMessage>, maxTurns: Int = 6): String? {
        if (history.isEmpty()) return null
        val windowCount = (maxTurns * 2).coerceIn(2, 16)
        val compactedSummary = history.firstOrNull {
            it.role == ChatMessage.Role.SYSTEM && it.content.contains("COMPACTED", ignoreCase = true)
        }?.content?.take(360)
        val recent = history
            .filter { it.role != ChatMessage.Role.SYSTEM }
            .takeLast(windowCount)
            .mapNotNull { msg ->
                val txt = msg.content.trim()
                if (txt.isEmpty()) return@mapNotNull null
                val prefix = when (msg.role) {
                    ChatMessage.Role.USER -> "User"
                    ChatMessage.Role.ASSISTANT -> "Assistant"
                    ChatMessage.Role.TOOL -> "Tool"
                    ChatMessage.Role.SYSTEM -> "Sys"
                }
                val snippet = txt.replace(Regex("\\s+"), " ").take(180)
                "$prefix: $snippet"
            }
        val combined = buildList {
            if (!compactedSummary.isNullOrBlank()) add(compactedSummary)
            addAll(recent)
        }.joinToString("\n").trim()
        return combined.take(1200).takeIf { it.isNotBlank() }
    }

    /**
     * Merges semantic classification from [SemanticRouterEngine] (ONNX or pure-Kotlin subword)
     * with deterministic structural signals while preserving hard modality/debug safety rules.
     */
    fun mergeSemanticClassification(
        base: TaskProfile,
        semantic: SemanticRouterClassification?,
        preference: RoutingPreferenceConfig
    ): TaskProfile {
        if (semantic == null || !preference.semanticRouterEnabled) return base

        val hasHardVision = Modality.IMAGE in base.inputModalities
        val hasHardAudio = Modality.AUDIO in base.inputModalities
        val hasHardCode = Modality.CODE in base.inputModalities
        val isOnnxEngine = semantic.engineSource.startsWith("onnx:")

        val effectiveMinConf = preference.semanticMinConfidence.coerceIn(0.20, 0.90)
        val trustedSemantic = semantic.confidence >= effectiveMinConf
        val highConfidenceOverride = semantic.confidence >= maxOf(
            effectiveMinConf,
            if (isOnnxEngine) 0.58 else 0.72
        )
        val mergedCategory = when {
            hasHardVision -> TaskCategory.MULTIMODAL_VISION
            hasHardAudio -> TaskCategory.AUDIO_PROCESSING
            !trustedSemantic -> base.category
            base.category == TaskCategory.DEBUGGING && semantic.category in setOf(
                TaskCategory.SIMPLE_QA,
                TaskCategory.CREATIVE_WRITING,
                TaskCategory.MULTILINGUAL,
                TaskCategory.CODING,
                TaskCategory.CODEBASE_ANALYSIS
            ) -> TaskCategory.DEBUGGING
            // Negation guard: if user said "don't write code, just explain", semantic QA overrides naive keyword match
            !hasHardCode && semantic.category in setOf(TaskCategory.SIMPLE_QA, TaskCategory.LOGICAL_REASONING) &&
                base.category == TaskCategory.CODING && semantic.codingNeed < 0.35 -> semantic.category
            base.category == TaskCategory.SIMPLE_QA -> semantic.category
            // Preserve strong structural categories unless semantic classifier is high-confidence
            highConfidenceOverride -> semantic.category
            else -> base.category
        }

        val complexityTrustGate = minOf(effectiveMinConf, 0.20)
        val strongSemanticControl = (isOnnxEngine && semantic.confidence >= 0.45) ||
            (!isOnnxEngine && semantic.confidence >= 0.65)
        val hasHardComplexityFloor = Modality.CODE in base.inputModalities ||
            hasHardVision ||
            base.category == TaskCategory.DEBUGGING ||
            (base.reasoningRequired && base.complexity >= TaskComplexity.LEVEL_3_COMPLEX) ||
            base.complexity == TaskComplexity.LEVEL_4_EXPERT
        val mergedComplexity = when {
            semantic.confidence < complexityTrustGate -> base.complexity
            // Never escalate a pure trivial greeting beyond simple
            semantic.category == TaskCategory.SIMPLE_QA && semantic.complexity == TaskComplexity.LEVEL_1_SIMPLE &&
                !hasHardCode -> TaskComplexity.LEVEL_1_SIMPLE
            // Trusted ONNX / high-confidence semantic classification refines complexity cleanly both up & down
            strongSemanticControl && !hasHardComplexityFloor -> semantic.complexity
            // Allow semantic refinement upward on simple base turns
            base.complexity == TaskComplexity.LEVEL_1_SIMPLE && semantic.complexity >= TaskComplexity.LEVEL_2_MEDIUM ->
                semantic.complexity
            else -> maxOf(base.complexity, semantic.complexity)
        }

        val mergedCapabilities = linkedSetOf<CapabilityCategory>().apply {
            addAll(base.requiredCapabilities)
            addAll(mergedCategory.primaryCapabilities)
            if (semantic.codingNeed >= 0.65) add(CapabilityCategory.CODING)
            if (semantic.reasoningNeed >= 0.72) add(CapabilityCategory.LOGICAL_REASONING)
            if (semantic.agenticNeed >= 0.65) {
                add(CapabilityCategory.TOOL_CALLING)
                add(CapabilityCategory.AGENTIC)
            }
        }.toList()

        val mergedReasoning = when {
            mergedComplexity >= TaskComplexity.LEVEL_3_COMPLEX -> true
            trustedSemantic -> semantic.reasoningNeed >= 0.62 || base.reasoningRequired
            else -> base.reasoningRequired
        }
        val mergedToolRequired = base.toolCallingRequired || (
            trustedSemantic &&
                semantic.agenticNeed >= 0.72 &&
                (base.category == TaskCategory.AGENTIC_WORKFLOW || mergedCategory == TaskCategory.AGENTIC_WORKFLOW)
            )

        return base.copy(
            category = mergedCategory,
            complexity = mergedComplexity,
            requiredCapabilities = mergedCapabilities,
            reasoningRequired = mergedReasoning,
            toolCallingRequired = mergedToolRequired,
            analysisSource = semantic.engineSource + if (base.contextSummaryUsed != null) "+ctx" else "",
            analysisTimeMs = base.analysisTimeMs + semantic.latencyMs,
            semanticConfidence = semantic.confidence
        )
    }

    /**
     * Optional LLM refinement hook: invoked ONLY when [TaskProfile.isAmbiguous] or
     * complexity >= LEVEL_3_COMPLEX AND the caller opted into LLM task analysis.
     */
    suspend fun refineWithOptionalLlm(
        baseProfile: TaskProfile,
        prompt: String,
        llmClassifier: (suspend (String) -> String?)?
    ): TaskProfile {
        if (llmClassifier == null || (!baseProfile.isAmbiguous && baseProfile.complexity < TaskComplexity.LEVEL_3_COMPLEX)) {
            return baseProfile
        }
        val startedNs = System.nanoTime()
        val systemInstruction =
            "Classify this user prompt strictly as JSON with keys: category, complexity (low|medium|high|expert), " +
                "capabilities (array), tool_calling (boolean), reasoning_required (boolean). No prose.\nPrompt: ${prompt.take(1200)}"
        val raw = runCatching { llmClassifier(systemInstruction) }.getOrNull() ?: return baseProfile
        return mergeLlmJson(baseProfile, raw, ((System.nanoTime() - startedNs) / 1_000_000L))
    }

    internal fun mergeLlmJson(base: TaskProfile, rawJson: String, elapsedMs: Long): TaskProfile {
        val cleaned = rawJson.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val obj = runCatching { Json.parseToJsonElement(cleaned).jsonObject }.getOrNull() ?: return base
        val parsedCategory = obj["category"]?.jsonPrimitive?.content?.uppercase()?.let { cat ->
            TaskCategory.entries.firstOrNull { it.name == cat || it.name.contains(cat) }
        }
        val parsedComplexity = when (obj["complexity"]?.jsonPrimitive?.content?.lowercase()) {
            "low", "simple" -> TaskComplexity.LEVEL_1_SIMPLE
            "medium" -> TaskComplexity.LEVEL_2_MEDIUM
            "high", "complex" -> TaskComplexity.LEVEL_3_COMPLEX
            "expert" -> TaskComplexity.LEVEL_4_EXPERT
            else -> base.complexity
        }
        val parsedCaps = obj["capabilities"]?.jsonArray?.mapNotNull { el ->
            val key = el.jsonPrimitive.content.uppercase()
            CapabilityCategory.entries.firstOrNull { it.name == key || it.name.contains(key) }
        }?.takeIf { it.isNotEmpty() }
        val toolsNeeded = obj["tool_calling"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: base.toolCallingRequired
        val reasoningNeeded = obj["reasoning_required"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: base.reasoningRequired

        return base.copy(
            category = parsedCategory ?: base.category,
            complexity = maxOf(base.complexity, parsedComplexity),
            requiredCapabilities = parsedCaps ?: base.requiredCapabilities,
            toolCallingRequired = toolsNeeded,
            reasoningRequired = reasoningNeeded,
            analysisSource = "deterministic+llm",
            analysisTimeMs = base.analysisTimeMs + elapsedMs
        )
    }

    private fun buildComplexityScore(
        trimmed: String,
        estimatedTokens: Int,
        inheritFromContext: Boolean,
        hasImages: Boolean,
        hasDocs: Boolean,
        hasCodeFence: Boolean,
        hasStackTrace: Boolean,
        isDebug: Boolean,
        isCoding: Boolean,
        isMath: Boolean,
        isScience: Boolean,
        isReasoning: Boolean,
        isAgentic: Boolean,
        toolMessagesCount: Int,
        isStalledLoop: Boolean,
        capabilityCount: Int
    ): Int {
        var score = 0
        if (trimmed.length > 160) score += 1
        if (trimmed.length > 600) score += 2
        if (estimatedTokens >= 8_000 && (trimmed.length > 80 || inheritFromContext)) score += 2
        if (hasImages || hasDocs) score += 1
        if (hasCodeFence || hasStackTrace) score += 2
        if (isCoding || isDebug) score += 1
        if (isMath || isScience) score += 1
        if (isReasoning) score += 2
        if (isAgentic) score += 1
        if (toolMessagesCount >= 2) score += 1
        if (isStalledLoop) score += 3
        if (capabilityCount >= 3) score += 1
        val questionCount = trimmed.count { it == '?' }
        if (questionCount >= 2 && trimmed.length > 90) score += 1
        val numberedSteps = Regex("""(?m)^\s*(\d+\.|[-*])\s+""").findAll(trimmed).count()
        if (numberedSteps >= 3) score += 2
        return score
    }
}
