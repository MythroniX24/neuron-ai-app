package com.neuron.ai.core.intelligence

import kotlin.math.exp
import kotlin.math.sqrt

data class SemanticAnchorSpec(
    val id: String,
    val category: TaskCategory,
    val complexity: TaskComplexity,
    val reasoningWeight: Double,
    val codingWeight: Double,
    val agenticWeight: Double,
    val text: String
)

object SemanticVectorMath {
    fun l2Normalize(v: FloatArray): FloatArray {
        var sumSq = 0.0
        for (x in v) sumSq += x * x
        if (sumSq <= 1e-12) return v
        val inv = (1.0 / sqrt(sumSq)).toFloat()
        val out = FloatArray(v.size)
        for (i in v.indices) out[i] = v[i] * inv
        return out
    }

    fun cosine(a: FloatArray, b: FloatArray): Double {
        val len = minOf(a.size, b.size)
        if (len == 0) return 0.0
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in 0 until len) {
            val av = a[i].toDouble()
            val bv = b[i].toDouble()
            dot += av * bv
            na += av * av
            nb += bv * bv
        }
        val denom = sqrt(na * nb)
        return if (denom <= 1e-12) 0.0 else (dot / denom).coerceIn(-1.0, 1.0)
    }

    fun blendNormalized(a: FloatArray, b: FloatArray, wa: Double, wb: Double): FloatArray {
        val len = minOf(a.size, b.size)
        if (len == 0) return a
        val out = FloatArray(len)
        for (i in 0 until len) {
            out[i] = (a[i] * wa + b[i] * wb).toFloat()
        }
        return l2Normalize(out)
    }
}

/**
 * Deterministic 128-dim signed-hash char/word n-gram embedder with negation-pair features.
 * Zero dependencies; powers instant `<1ms` subword routing & unit tests whenever ONNX isn't loaded.
 */
object PureSubwordHashEmbedder {
    const val DIM = 128

    private val NEGATIONS = setOf("not", "no", "never", "dont", "don't", "mat", "na", "nahi", "nhi", "without", "bina")

    private val HINGLISH_SYNONYM_MAP = mapOf(
        "krash" to "crash",
        "cras" to "crash",
        "shi" to "fix",
        "sahi" to "fix",
        "thk" to "fix",
        "thik" to "fix",
        "khrab" to "broken",
        "btao" to "explain",
        "batao" to "explain",
        "samjhao" to "explain",
        "smjhao" to "explain",
        "likho" to "write",
        "bnao" to "build",
        "banao" to "build",
        "dhundho" to "search",
        "khul" to "open",
        "kholo" to "open",
        "chala" to "run",
        "tez" to "fast",
        "jldi" to "fast",
        "jaldi" to "fast"
    )

    fun embed(text: String): FloatArray {
        val vec = FloatArray(DIM)
        val clean = text.lowercase().trim()
        if (clean.isEmpty()) return vec

        val rawWords = clean.split(Regex("[^\\p{L}\\p{N}_]+")).filter { it.isNotEmpty() }
        val normalizedWords = rawWords.map { HINGLISH_SYNONYM_MAP[it] ?: it }

        for (i in normalizedWords.indices) {
            val w = normalizedWords[i]
            addHashedFeature(vec, "w:$w", 2.0f)
            // Negation-aware bigrams so "don't code" / "code mat likho" separates cleanly from "write code"
            if (i > 0) {
                val prev = normalizedWords[i - 1]
                val negWeight = if (prev in NEGATIONS || w in NEGATIONS) 3.0f else 1.4f
                addHashedFeature(vec, "b:${prev}_$w", negWeight)
            }
            if (w.length >= 3) {
                val padded = "<$w>"
                for (j in 0..padded.length - 3) {
                    addHashedFeature(vec, "c3:${padded.substring(j, j + 3)}", 0.65f)
                }
            }
            if (w.length >= 4) {
                val padded = "<$w>"
                for (j in 0..padded.length - 4) {
                    addHashedFeature(vec, "c4:${padded.substring(j, j + 4)}", 0.75f)
                }
            }
        }
        return SemanticVectorMath.l2Normalize(vec)
    }

    private fun addHashedFeature(vec: FloatArray, token: String, weight: Float) {
        var h1 = -2128831035
        var h2 = 0x9e3779b9.toInt()
        for (ch in token) {
            val code = ch.code
            h1 = (h1 xor code) * 16777619
            h2 = ((h2 shl 5) + h2) xor code
        }
        val idx1 = (h1 and 0x7FFFFFFF) % DIM
        val idx2 = (h2 and 0x7FFFFFFF) % DIM
        val sign1 = if ((h1 ushr 31) == 0) 1f else -1f
        val sign2 = if ((h2 ushr 31) == 0) 1f else -1f
        vec[idx1] += sign1 * weight
        vec[idx2] += sign2 * (weight * 0.5f)
    }
}

/**
 * Curated multilingual (English + Hinglish + technical) semantic anchor bank covering every
 * [TaskCategory] & [TaskComplexity] level, plus soft-voting classification and negation/follow-up guards.
 */
object SemanticPrototypeBank {

    const val BANK_SCHEMA_VERSION = 2

    val ANCHORS: List<SemanticAnchorSpec> = listOf(
        // LEVEL_1_SIMPLE: greetings, tiny quick answers, conceptual no-code queries
        SemanticAnchorSpec("simple_greet_en", TaskCategory.SIMPLE_QA, TaskComplexity.LEVEL_1_SIMPLE, 0.05, 0.0, 0.0,
            "hi hello hey good morning how are you ok okay thanks thank you bye yo"),
        SemanticAnchorSpec("simple_greet_hi", TaskCategory.SIMPLE_QA, TaskComplexity.LEVEL_1_SIMPLE, 0.05, 0.0, 0.0,
            "namaste kaise ho bhai haan acha thik hai shukriya theek hai bolo kya haal kya chal raha hai"),
        SemanticAnchorSpec("simple_fact", TaskCategory.SIMPLE_QA, TaskComplexity.LEVEL_1_SIMPLE, 0.15, 0.0, 0.0,
            "what is the capital of france define photosynthesis short one line answer quick fact who invented"),
        SemanticAnchorSpec("simple_concept_short", TaskCategory.SIMPLE_QA, TaskComplexity.LEVEL_1_SIMPLE, 0.22, 0.0, 0.0,
            "what does this term mean quick definition basic difference between A and B simple one sentence answer"),
        SemanticAnchorSpec("simple_casual_hinglish", TaskCategory.SIMPLE_QA, TaskComplexity.LEVEL_1_SIMPLE, 0.15, 0.0, 0.0,
            "bhai ye kya hota hai chota sa jawab do bas ek line me batao normal baat simple answer"),
        SemanticAnchorSpec("simple_nocode_explain", TaskCategory.SIMPLE_QA, TaskComplexity.LEVEL_1_SIMPLE, 0.25, 0.0, 0.0,
            "do not write code just explain the concept in simple words code mat likho sirf concept samjhao theory batao"),
        SemanticAnchorSpec("medium_explain_en", TaskCategory.SIMPLE_QA, TaskComplexity.LEVEL_2_MEDIUM, 0.35, 0.05, 0.05,
            "explain how this works with a quick example how does tcp handshake work summarize key points overview tutorial"),
        SemanticAnchorSpec("medium_explain_hi", TaskCategory.SIMPLE_QA, TaskComplexity.LEVEL_2_MEDIUM, 0.35, 0.05, 0.05,
            "ye kaise kaam karta hai example ke sath samjhao detail me overview aur points batao"),
        SemanticAnchorSpec("medium_guide_list", TaskCategory.SIMPLE_QA, TaskComplexity.LEVEL_2_MEDIUM, 0.32, 0.05, 0.05,
            "give me tips best practices checklist recommendations steps to learn a topic guide"),

        // CODING (LEVEL_2 / LEVEL_3 / LEVEL_4)
        SemanticAnchorSpec("code_quick", TaskCategory.CODING, TaskComplexity.LEVEL_2_MEDIUM, 0.45, 0.95, 0.1,
            "write a python function sort list kotlin helper regex snippet html button css style react component"),
        SemanticAnchorSpec("code_hinglish", TaskCategory.CODING, TaskComplexity.LEVEL_2_MEDIUM, 0.50, 0.95, 0.15,
            "ye function likh do android app code banao python script likho kotlin class implement karo webpage banao"),
        SemanticAnchorSpec("code_ui_frontend", TaskCategory.CODING, TaskComplexity.LEVEL_2_MEDIUM, 0.45, 0.92, 0.15,
            "build responsive landing page interactive html css javascript game dashboard component animation"),
        SemanticAnchorSpec("code_complex", TaskCategory.CODEBASE_ANALYSIS, TaskComplexity.LEVEL_3_COMPLEX, 0.85, 0.98, 0.25,
            "refactor architecture multi-module repository concurrency coroutines mutex database schema migration full implementation"),
        SemanticAnchorSpec("code_arch_hi", TaskCategory.CODEBASE_ANALYSIS, TaskComplexity.LEVEL_3_COMPLEX, 0.85, 0.96, 0.25,
            "pura architecture design karo code optimize karo multi module project refactor aur backend API banao"),
        SemanticAnchorSpec("code_expert_arch", TaskCategory.CODEBASE_ANALYSIS, TaskComplexity.LEVEL_4_EXPERT, 0.96, 0.98, 0.30,
            "design distributed fault-tolerant consensus engine custom compiler optimization memory allocator zero-copy pipeline"),

        // DEBUGGING (LEVEL_2 / LEVEL_3 / LEVEL_4)
        SemanticAnchorSpec("debug_quick", TaskCategory.DEBUGGING, TaskComplexity.LEVEL_2_MEDIUM, 0.60, 0.88, 0.15,
            "syntax error typo undefined variable minor warning missing semicolon small fix in snippet"),
        SemanticAnchorSpec("debug_en", TaskCategory.DEBUGGING, TaskComplexity.LEVEL_3_COMPLEX, 0.85, 0.92, 0.20,
            "fix crash nullpointerexception build failed error exception stacktrace bug not working regression failing test"),
        SemanticAnchorSpec("debug_hinglish", TaskCategory.DEBUGGING, TaskComplexity.LEVEL_3_COMPLEX, 0.85, 0.90, 0.20,
            "app bar bar crash ho rahi hai error fix karo ye kaam nahi kar raha sahi karo bug aa raha hai compile fail"),
        SemanticAnchorSpec("debug_deep", TaskCategory.DEBUGGING, TaskComplexity.LEVEL_4_EXPERT, 0.95, 0.95, 0.25,
            "race condition deadlock memory leak intermittent production failure native segfault root cause analysis"),

        // REASONING / ARCHITECTURE / RESEARCH / COMPARISON
        SemanticAnchorSpec("research_deep_en", TaskCategory.LOGICAL_REASONING, TaskComplexity.LEVEL_3_COMPLEX, 0.90, 0.10, 0.35,
            "research deep architecture benchmarks comparative evaluation detailed technical report tradeoffs analysis"),
        SemanticAnchorSpec("research_deep_hi", TaskCategory.LOGICAL_REASONING, TaskComplexity.LEVEL_3_COMPLEX, 0.88, 0.10, 0.35,
            "is topic par deep research karo ache se khoj karke detail analysis comparisons pros cons batao"),
        SemanticAnchorSpec("reason_compare", TaskCategory.LOGICAL_REASONING, TaskComplexity.LEVEL_3_COMPLEX, 0.90, 0.15, 0.05,
            "compare tradeoffs pros and cons evaluate strategy step by step reasoning analyze deeply antar batao kyu aur kaise"),
        SemanticAnchorSpec("reason_expert", TaskCategory.LOGICAL_REASONING, TaskComplexity.LEVEL_4_EXPERT, 0.96, 0.15, 0.05,
            "formal logical proof game theory paradox strategic system tradeoff multi-constraint deduction verify edge cases"),
        SemanticAnchorSpec("reason_hinglish", TaskCategory.LOGICAL_REASONING, TaskComplexity.LEVEL_2_MEDIUM, 0.72, 0.10, 0.05,
            "soch kar batao kaunsa option best rahega reason samjhao detail me compare karke batao"),

        // MATH & SCIENCE
        SemanticAnchorSpec("math_basic", TaskCategory.MATHEMATICS, TaskComplexity.LEVEL_2_MEDIUM, 0.72, 0.05, 0.0,
            "calculate percentage equation ratio quadratic formula compound interest algebra problem step by step"),
        SemanticAnchorSpec("math_solve", TaskCategory.MATHEMATICS, TaskComplexity.LEVEL_3_COMPLEX, 0.92, 0.10, 0.0,
            "solve differential equation integral calculus matrix eigenvalues probability theorem proof geometry olympiad"),
        SemanticAnchorSpec("science_analyze", TaskCategory.SCIENTIFIC_ANALYSIS, TaskComplexity.LEVEL_3_COMPLEX, 0.88, 0.05, 0.0,
            "physics quantum mechanics chemistry reaction stoichiometry thermodynamics biology genetics hypothesis"),

        // DATA, CHARTS & STRUCTURED OUTPUT
        SemanticAnchorSpec("data_analyze", TaskCategory.DATA_ANALYSIS, TaskComplexity.LEVEL_2_MEDIUM, 0.55, 0.45, 0.10,
            "analyze csv spreadsheet pandas dataframe kpi metrics correlation statistics table summary plot bar pie chart"),
        SemanticAnchorSpec("data_visualize_hi", TaskCategory.DATA_ANALYSIS, TaskComplexity.LEVEL_2_MEDIUM, 0.50, 0.35, 0.05,
            "data ko chart graph mindmap timeline diagram me dikhao numbers compare karke visual banao"),
        SemanticAnchorSpec("json_extract", TaskCategory.STRUCTURED_EXTRACTION, TaskComplexity.LEVEL_2_MEDIUM, 0.40, 0.50, 0.05,
            "extract fields strictly into json schema yaml toml xml structured output format parse data"),

        // AGENTIC / TOOLS / BROWSER / TERMINAL
        SemanticAnchorSpec("quick_web_lookup", TaskCategory.AGENTIC_WORKFLOW, TaskComplexity.LEVEL_2_MEDIUM, 0.30, 0.05, 0.85,
            "check today weather current stock price live cricket score latest news headline quick web search"),
        SemanticAnchorSpec("quick_web_lookup_hi", TaskCategory.AGENTIC_WORKFLOW, TaskComplexity.LEVEL_2_MEDIUM, 0.30, 0.05, 0.85,
            "aaj ka mausam live score latest news price online check karke batao abhi google search karo"),
        SemanticAnchorSpec("agentic_tools_en", TaskCategory.AGENTIC_WORKFLOW, TaskComplexity.LEVEL_3_COMPLEX, 0.70, 0.45, 0.98,
            "open live browser click login run terminal shell command edit workspace files check github repo deploy localhost"),
        SemanticAnchorSpec("agentic_tools_hi", TaskCategory.AGENTIC_WORKFLOW, TaskComplexity.LEVEL_3_COMPLEX, 0.70, 0.45, 0.98,
            "website kholo browser chalao file create edit karo terminal me python git run karo workspace me project banao"),

        // CREATIVE & MULTILINGUAL
        SemanticAnchorSpec("creative_write", TaskCategory.CREATIVE_WRITING, TaskComplexity.LEVEL_2_MEDIUM, 0.30, 0.0, 0.0,
            "write a creative story poem essay blog post screenplay dialogue tagline rewrite tone"),
        SemanticAnchorSpec("creative_write_hi", TaskCategory.CREATIVE_WRITING, TaskComplexity.LEVEL_2_MEDIUM, 0.30, 0.0, 0.0,
            "ek acchi kahani shayari kavita caption blog ya speech likho creative andaz me"),
        SemanticAnchorSpec("translate_multi", TaskCategory.MULTILINGUAL, TaskComplexity.LEVEL_1_SIMPLE, 0.20, 0.0, 0.0,
            "translate this sentence to hindi english spanish french japanese grammar localize meaning anuvad karo"),
        SemanticAnchorSpec("grammar_rewrite", TaskCategory.MULTILINGUAL, TaskComplexity.LEVEL_1_SIMPLE, 0.22, 0.0, 0.0,
            "rewrite email professionally fix english grammar polish tone make it concise clear")
    )

    fun schemaDigest(): Int =
        BANK_SCHEMA_VERSION * 10_000 + ANCHORS.size * 31 + (ANCHORS.sumOf { it.text.hashCode() } and 0x7FFF)

    private val FOLLOWUP_REGEX = Regex(
        """(?i)\b(this|that|it|them|these|those|above|previous|continue|proceed|retry|again|faster|cleaner|better|isse|isko|iska|ispe|usko|uska|wahi|aage|phir se|dubara)\b"""
    )

    fun isAnaphoricFollowUp(prompt: String): Boolean {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty()) return false
        val words = trimmed.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.size <= 3 && trimmed.length <= 24) return true
        return words.size <= 9 && FOLLOWUP_REGEX.containsMatchIn(trimmed)
    }

    fun classifyFromEmbedding(
        embedding: FloatArray,
        rawPrompt: String,
        anchors: List<Pair<SemanticAnchorSpec, FloatArray>>,
        contextWeightUsed: Double,
        engineSource: String,
        latencyMs: Long
    ): SemanticRouterClassification {
        if (anchors.isEmpty()) {
            return SemanticRouterClassification(
                category = TaskCategory.SIMPLE_QA,
                complexity = TaskComplexity.LEVEL_1_SIMPLE,
                complexityScore = 0.2,
                reasoningNeed = 0.2,
                codingNeed = 0.0,
                agenticNeed = 0.0,
                confidence = 0.0,
                contextWeightUsed = contextWeightUsed,
                matchedAnchorPreview = "none",
                engineSource = engineSource,
                latencyMs = latencyMs,
                promptEmbedding = embedding
            )
        }

        // Mean-center embeddings across anchors so dense transformer anisotropy (0.78..0.85 baseline)
        // cancels out and true semantic topic/complexity angles stand out sharply.
        val dim = embedding.size
        val meanAnchor = FloatArray(dim)
        if (dim > 0) {
            for ((_, vec) in anchors) {
                val n = minOf(dim, vec.size)
                for (d in 0 until n) meanAnchor[d] += vec[d]
            }
            val invCount = 1f / anchors.size.coerceAtLeast(1)
            for (d in 0 until dim) meanAnchor[d] *= invCount
        }

        fun centeredVec(v: FloatArray): FloatArray {
            if (dim == 0 || v.size != dim) return v
            val res = FloatArray(dim)
            for (d in 0 until dim) res[d] = v[d] - meanAnchor[d]
            return SemanticVectorMath.l2Normalize(res)
        }

        val centeredQuery = centeredVec(embedding)
        val scored = anchors.map { (spec, vec) ->
            val rawCos = SemanticVectorMath.cosine(embedding, vec)
            val cCos = SemanticVectorMath.cosine(centeredQuery, centeredVec(vec))
            Triple(spec, cCos, rawCos)
        }.sortedByDescending { it.second }

        val top = scored.first()
        val maxCos = top.second
        // Keep only competitive top-K anchors within 0.14 cosine margin of top match so noisy tail anchors don't dilute routing
        val topK = scored.take(4).filterIndexed { idx, cand ->
            idx == 0 || cand.second >= (maxCos - 0.14).coerceAtLeast(0.05)
        }

        // Sharp softmax temperature on centered cosines
        val temp = 12.0
        val expWeights = topK.map { (_, cos, _) -> exp((cos - maxCos) * temp) }
        val sumWeights = expWeights.sum().coerceAtLeast(1e-9)

        val categoryScores = mutableMapOf<TaskCategory, Double>()
        var weightedComplexity = 0.0
        var weightedReasoning = 0.0
        var weightedCoding = 0.0
        var weightedAgentic = 0.0

        topK.forEachIndexed { i, (spec, _, _) ->
            val w = expWeights[i] / sumWeights
            categoryScores[spec.category] = (categoryScores[spec.category] ?: 0.0) + w
            val compScalar = when (spec.complexity) {
                TaskComplexity.LEVEL_1_SIMPLE -> 0.15
                TaskComplexity.LEVEL_2_MEDIUM -> 0.46
                TaskComplexity.LEVEL_3_COMPLEX -> 0.76
                TaskComplexity.LEVEL_4_EXPERT -> 0.96
            }
            weightedComplexity += compScalar * w
            weightedReasoning += spec.reasoningWeight * w
            weightedCoding += spec.codingWeight * w
            weightedAgentic += spec.agenticWeight * w
        }

        val bestCategory = categoryScores.maxByOrNull { it.value }?.key ?: top.first.category
        val mappedComplexity = when {
            weightedComplexity >= 0.85 -> TaskComplexity.LEVEL_4_EXPERT
            weightedComplexity >= 0.58 -> TaskComplexity.LEVEL_3_COMPLEX
            weightedComplexity >= 0.30 -> TaskComplexity.LEVEL_2_MEDIUM
            else -> TaskComplexity.LEVEL_1_SIMPLE
        }

        // Confidence calibrated for centered-embedding space (typical ONNX E5 centered matches are +0.12..+0.45)
        val runnerUpCos = scored.firstOrNull { it.first.category != bestCategory }?.second ?: 0.0
        val margin = (maxCos - runnerUpCos).coerceAtLeast(0.0)
        val confidence = ((maxCos.coerceAtLeast(0.0) * 1.45) + (margin * 2.20)).coerceIn(0.05, 0.99)
        val preview = topK.take(3).joinToString(" | ") { (s, cCos, rCos) ->
            val fmt = java.util.Locale.US
            "${s.id}(c=${String.format(fmt, "%.2f", cCos)},r=${String.format(fmt, "%.2f", rCos)})"
        }

        return SemanticRouterClassification(
            category = bestCategory,
            complexity = mappedComplexity,
            complexityScore = weightedComplexity.coerceIn(0.0, 1.0),
            reasoningNeed = weightedReasoning.coerceIn(0.0, 1.0),
            codingNeed = weightedCoding.coerceIn(0.0, 1.0),
            agenticNeed = weightedAgentic.coerceIn(0.0, 1.0),
            confidence = confidence,
            contextWeightUsed = contextWeightUsed,
            matchedAnchorPreview = preview,
            engineSource = engineSource,
            latencyMs = latencyMs,
            promptEmbedding = embedding
        )
    }
}
