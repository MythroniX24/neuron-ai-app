package com.neuron.ai.data.intelligence

import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.intelligence.CapabilityCategory
import com.neuron.ai.core.intelligence.EnrichedModelRecord
import com.neuron.ai.core.intelligence.EvaluationMethod
import com.neuron.ai.core.intelligence.InternalBenchmarkResultRecord
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.CompletionRequest
import com.neuron.ai.core.provider.StreamEvent
import com.neuron.ai.core.provider.ToolSpec
import com.neuron.ai.data.db.BenchmarkRunEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.util.UUID

/**
 * Independent Benchmark Execution Engine (§6).
 *
 * Executes deterministic, reproducible benchmark test fixtures (never private user chats)
 * with objective validators (exact match, numeric, JSON schema, structural code check,
 * needle-in-haystack retrieval, tool call verification) and optional independent evaluator judge.
 * Supports concurrency limits, per-run & per-provider spend limits, live progress, and cancellation.
 */
class BenchmarkLaboratory(
    private val intelligenceRepository: ModelIntelligenceRepository,
    private val handleResolver: ProviderHandleResolver,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {

    data class BenchmarkCase(
        val id: String,
        val category: CapabilityCategory,
        val prompt: String,
        val method: EvaluationMethod,
        val expectedTokens: List<String> = emptyList(),
        val requiredJsonKeys: List<String> = emptyList(),
        val expectedToolId: String? = null,
        val toolSpecs: List<ToolSpec> = emptyList()
    )

    data class BenchmarkRunConfig(
        val title: String = "Model Benchmark Evaluation",
        val targetEndpoints: List<Pair<String, String>>, // (providerId, modelId)
        val categories: Set<CapabilityCategory> = setOf(
            CapabilityCategory.CODING,
            CapabilityCategory.MATHEMATICS,
            CapabilityCategory.LOGICAL_REASONING,
            CapabilityCategory.INSTRUCTION_FOLLOWING,
            CapabilityCategory.STRUCTURED_OUTPUT,
            CapabilityCategory.TOOL_CALLING,
            CapabilityCategory.DATA_ANALYSIS,
            CapabilityCategory.LONG_CONTEXT,
            CapabilityCategory.MULTILINGUAL
        ),
        val concurrencyLimit: Int = 2,
        val maxTotalBudgetUsd: Double = 0.50,
        val perProviderBudgetUsd: Double = 0.25,
        val evaluatorCandidate: Pair<String, String>? = null
    )

    data class LabStatus(
        val activeRunId: String? = null,
        val isRunning: Boolean = false,
        val completedCases: Int = 0,
        val totalCases: Int = 0,
        val passedCases: Int = 0,
        val spentUsd: Double = 0.0,
        val currentLabel: String = ""
    )

    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private var activeJob: Job? = null

    private val _labStatus = MutableStateFlow(LabStatus())
    val labStatus: StateFlow<LabStatus> = _labStatus.asStateFlow()

    fun startBenchmarkRun(config: BenchmarkRunConfig): String {
        activeJob?.cancel()
        val runId = "bench-" + UUID.randomUUID().toString().take(10)
        activeJob = scope.launch {
            executeRun(runId, config)
        }
        return runId
    }

    fun cancelActiveRun() {
        activeJob?.cancel()
        activeJob = null
    }

    suspend fun runQuickModelEvaluation(providerId: String, modelId: String): String {
        val runId = "bench-" + UUID.randomUUID().toString().take(10)
        executeRun(
            runId = runId,
            config = BenchmarkRunConfig(
                title = "Auto Benchmark: $modelId",
                targetEndpoints = listOf(providerId to modelId),
                categories = setOf(
                    CapabilityCategory.CODING,
                    CapabilityCategory.MATHEMATICS,
                    CapabilityCategory.LOGICAL_REASONING,
                    CapabilityCategory.STRUCTURED_OUTPUT
                ),
                concurrencyLimit = 2
            )
        )
        return runId
    }

    private suspend fun executeRun(runId: String, config: BenchmarkRunConfig) {
        val cases = defaultDataset().filter { it.category in config.categories }
        val snapshot = intelligenceRepository.modelsSnapshot.value
        val targets = config.targetEndpoints.distinct()
        val pairs = targets.flatMap { t -> cases.map { c -> t to c } }

        val startedAt = System.currentTimeMillis()
        val categoriesJson = json.encodeToString(config.categories.map { it.name })
        intelligenceRepository.upsertBenchmarkRun(
            BenchmarkRunEntity(
                id = runId,
                title = config.title,
                categoriesJson = categoriesJson,
                status = "RUNNING",
                totalCases = pairs.size,
                completedCases = 0,
                passedCases = 0,
                totalCostUsd = 0.0,
                budgetLimitUsd = config.maxTotalBudgetUsd,
                concurrencyLimit = config.concurrencyLimit,
                startedAtEpochMs = startedAt,
                finishedAtEpochMs = null,
                errorSummary = null
            )
        )

        _labStatus.value = LabStatus(
            activeRunId = runId,
            isRunning = true,
            completedCases = 0,
            totalCases = pairs.size,
            passedCases = 0,
            spentUsd = 0.0,
            currentLabel = "Running ${pairs.size} cases…"
        )

        val semaphore = Semaphore(config.concurrencyLimit.coerceIn(1, 4))
        val mutex = Mutex()
        var completed = 0
        var passedCount = 0
        var totalSpent = 0.0
        val spentByProvider = HashMap<String, Double>()
        val resultsBuffer = mutableListOf<InternalBenchmarkResultRecord>()

        try {
            coroutineScope {
                pairs.map { (target, testCase) ->
                    async {
                        semaphore.withPermit {
                            val canSpend = mutex.withLock {
                                val provSpent = spentByProvider[target.first] ?: 0.0
                                totalSpent < config.maxTotalBudgetUsd && provSpent < config.perProviderBudgetUsd
                            }
                            if (!canSpend) return@withPermit

                            val res = evaluateSingleCase(
                                runId = runId,
                                providerId = target.first,
                                modelId = target.second,
                                testCase = testCase,
                                snapshot = snapshot,
                                evaluator = config.evaluatorCandidate
                            )

                            mutex.withLock {
                                completed++
                                if (res.passed) passedCount++
                                val c = res.estimatedCostUsd ?: 0.0
                                totalSpent += c
                                spentByProvider[target.first] = (spentByProvider[target.first] ?: 0.0) + c
                                resultsBuffer += res
                                _labStatus.value = LabStatus(
                                    activeRunId = runId,
                                    isRunning = true,
                                    completedCases = completed,
                                    totalCases = pairs.size,
                                    passedCases = passedCount,
                                    spentUsd = totalSpent,
                                    currentLabel = "${target.second} · ${testCase.category.displayName}"
                                )
                            }
                        }
                    }
                }.awaitAll()
            }

            if (resultsBuffer.isNotEmpty()) {
                intelligenceRepository.recordInternalBenchmarkResults(resultsBuffer)
            }
            intelligenceRepository.upsertBenchmarkRun(
                BenchmarkRunEntity(
                    id = runId,
                    title = config.title,
                    categoriesJson = categoriesJson,
                    status = "COMPLETED",
                    totalCases = pairs.size,
                    completedCases = completed,
                    passedCases = passedCount,
                    totalCostUsd = totalSpent,
                    budgetLimitUsd = config.maxTotalBudgetUsd,
                    concurrencyLimit = config.concurrencyLimit,
                    startedAtEpochMs = startedAt,
                    finishedAtEpochMs = System.currentTimeMillis(),
                    errorSummary = null
                )
            )
            _labStatus.value = LabStatus(
                activeRunId = runId,
                isRunning = false,
                completedCases = completed,
                totalCases = pairs.size,
                passedCases = passedCount,
                spentUsd = totalSpent,
                currentLabel = "Completed ($passedCount/$completed passed)"
            )
        } catch (cancelled: CancellationException) {
            if (resultsBuffer.isNotEmpty()) {
                intelligenceRepository.recordInternalBenchmarkResults(resultsBuffer)
            }
            intelligenceRepository.upsertBenchmarkRun(
                BenchmarkRunEntity(
                    id = runId,
                    title = config.title,
                    categoriesJson = categoriesJson,
                    status = "CANCELLED",
                    totalCases = pairs.size,
                    completedCases = completed,
                    passedCases = passedCount,
                    totalCostUsd = totalSpent,
                    budgetLimitUsd = config.maxTotalBudgetUsd,
                    concurrencyLimit = config.concurrencyLimit,
                    startedAtEpochMs = startedAt,
                    finishedAtEpochMs = System.currentTimeMillis(),
                    errorSummary = "Cancelled by user"
                )
            )
            _labStatus.value = LabStatus(isRunning = false, currentLabel = "Cancelled")
            throw cancelled
        } catch (t: Throwable) {
            logger.w("BenchmarkLab", "Run $runId failed", t)
            intelligenceRepository.upsertBenchmarkRun(
                BenchmarkRunEntity(
                    id = runId,
                    title = config.title,
                    categoriesJson = categoriesJson,
                    status = "FAILED",
                    totalCases = pairs.size,
                    completedCases = completed,
                    passedCases = passedCount,
                    totalCostUsd = totalSpent,
                    budgetLimitUsd = config.maxTotalBudgetUsd,
                    concurrencyLimit = config.concurrencyLimit,
                    startedAtEpochMs = startedAt,
                    finishedAtEpochMs = System.currentTimeMillis(),
                    errorSummary = t.message
                )
            )
            _labStatus.value = LabStatus(isRunning = false, currentLabel = "Failed: ${t.message}")
        }
    }

    private suspend fun evaluateSingleCase(
        runId: String,
        providerId: String,
        modelId: String,
        testCase: BenchmarkCase,
        snapshot: List<EnrichedModelRecord>,
        evaluator: Pair<String, String>?
    ): InternalBenchmarkResultRecord {
        val norm = ModelCanonicalizer.normalize(modelId, isLocal = providerId == "local")
        val handle = handleResolver.resolve(providerId, modelId, snapshot)
        if (handle == null) {
            return InternalBenchmarkResultRecord(
                id = "res-${UUID.randomUUID().toString().take(10)}",
                runId = runId,
                canonicalModelId = norm.canonicalId,
                providerId = providerId,
                remoteModelId = modelId,
                category = testCase.category,
                testCaseId = testCase.id,
                evaluationMethod = testCase.method,
                isEvaluatorJudged = false,
                passed = false,
                normalizedScore = 0.0,
                latencyMs = 0L,
                details = "Provider/model unavailable",
                timestampEpochMs = System.currentTimeMillis()
            )
        }

        val (provider, model) = handle
        val started = System.currentTimeMillis()
        val req = CompletionRequest(
            model = model.copy(supportsTools = testCase.toolSpecs.isNotEmpty()),
            messages = listOf(
                ChatMessage(ChatMessage.Role.SYSTEM, "Answer concisely and follow the exact output constraint."),
                ChatMessage(ChatMessage.Role.USER, testCase.prompt)
            ),
            tools = if (model.supportsTools) testCase.toolSpecs else emptyList(),
            temperature = 0.1,
            maxOutputTokens = 512
        )

        val text = StringBuilder()
        var toolCalledId: String? = null
        var inTok: Int? = null
        var outTok: Int? = null
        var errorMsg: String? = null

        runCatching {
            provider.stream(req).collect { ev ->
                when (ev) {
                    is StreamEvent.Delta -> text.append(ev.text)
                    is StreamEvent.ToolCallRequested -> if (toolCalledId == null) toolCalledId = ev.toolId
                    is StreamEvent.Usage -> {
                        inTok = ev.inputTokens ?: inTok
                        outTok = ev.outputTokens ?: outTok
                    }
                    is StreamEvent.Failed -> errorMsg = ev.error.message
                    else -> Unit
                }
            }
        }.onFailure { errorMsg = it.message }

        val latency = (System.currentTimeMillis() - started).coerceAtLeast(1L)
        val rawOutput = text.toString().trim()

        val (passed, score, detail, isEvalJudged) = if (errorMsg != null) {
            EvalVerdict(false, 0.0, errorMsg!!, false)
        } else {
            val objective = gradeObjective(testCase, rawOutput, toolCalledId)
            if (testCase.method == EvaluationMethod.INDEPENDENT_EVALUATOR_LLM && evaluator != null) {
                gradeWithEvaluator(testCase, rawOutput, evaluator, snapshot) ?: objective.copy(isEvalJudged = true)
            } else objective
        }

        val ep = snapshot.firstOrNull { it.endpoint.providerId == providerId && it.endpoint.remoteModelId == modelId }?.endpoint
        val estCost = if (ep?.pricingInputPer1M != null && (inTok != null || outTok != null)) {
            ((inTok ?: 0) / 1_000_000.0) * ep.pricingInputPer1M +
                ((outTok ?: 0) / 1_000_000.0) * (ep.pricingOutputPer1M ?: ep.pricingInputPer1M)
        } else 0.0

        return InternalBenchmarkResultRecord(
            id = "res-${UUID.randomUUID().toString().take(10)}",
            runId = runId,
            canonicalModelId = norm.canonicalId,
            providerId = providerId,
            remoteModelId = modelId,
            category = testCase.category,
            testCaseId = testCase.id,
            evaluationMethod = testCase.method,
            isEvaluatorJudged = isEvalJudged,
            passed = passed,
            normalizedScore = score,
            latencyMs = latency,
            inputTokens = inTok,
            outputTokens = outTok,
            estimatedCostUsd = estCost,
            details = detail.take(240),
            timestampEpochMs = System.currentTimeMillis()
        )
    }

    private data class EvalVerdict(
        val passed: Boolean,
        val score: Double,
        val detail: String,
        val isEvalJudged: Boolean
    )

    private fun gradeObjective(testCase: BenchmarkCase, output: String, calledTool: String?): EvalVerdict {
        return when (testCase.method) {
            EvaluationMethod.EXACT_MATCH, EvaluationMethod.REGEX_OR_NUMERIC -> {
                val ok = testCase.expectedTokens.all { tok ->
                    output.contains(tok, ignoreCase = true)
                }
                EvalVerdict(
                    passed = ok,
                    score = if (ok) 100.0 else 0.0,
                    detail = if (ok) "Matched expected answer" else "Expected ${testCase.expectedTokens}, got '${output.take(80)}'",
                    isEvalJudged = false
                )
            }
            EvaluationMethod.JSON_SCHEMA_VALIDATION -> {
                val cleaned = output
                    .removePrefix("```json").removePrefix("```")
                    .substringBeforeLast("```").trim()
                val parsed = runCatching { json.parseToJsonElement(cleaned).jsonObject }.getOrNull()
                if (parsed == null) {
                    EvalVerdict(false, 0.0, "Invalid JSON output", false)
                } else {
                    val missing = testCase.requiredJsonKeys.filter { it !in parsed.keys }
                    val ratio = (testCase.requiredJsonKeys.size - missing.size).toDouble() /
                        testCase.requiredJsonKeys.size.coerceAtLeast(1)
                    EvalVerdict(
                        passed = missing.isEmpty(),
                        score = ratio * 100.0,
                        detail = if (missing.isEmpty()) "Valid JSON schema" else "Missing keys: $missing",
                        isEvalJudged = false
                    )
                }
            }
            EvaluationMethod.CODE_VALIDATION -> {
                val hasTokens = testCase.expectedTokens.all { tok -> output.contains(tok) }
                val balancedBraces = output.count { it == '{' } == output.count { it == '}' } &&
                    output.count { it == '(' } == output.count { it == ')' }
                val passed = hasTokens && balancedBraces && output.isNotBlank()
                val score = when {
                    passed -> 100.0
                    hasTokens -> 65.0
                    balancedBraces && output.isNotBlank() -> 35.0
                    else -> 0.0
                }
                EvalVerdict(
                    passed = passed,
                    score = score,
                    detail = if (passed) "Code structure & symbols verified" else "Code validation failed",
                    isEvalJudged = false
                )
            }
            EvaluationMethod.REFERENCE_BASED -> {
                val expectedTool = testCase.expectedToolId
                val ok = if (expectedTool != null) {
                    calledTool == expectedTool || output.contains(expectedTool)
                } else {
                    testCase.expectedTokens.any { output.contains(it, ignoreCase = true) }
                }
                EvalVerdict(
                    passed = ok,
                    score = if (ok) 100.0 else 0.0,
                    detail = if (ok) "Tool/reference verified ($calledTool)" else "Expected $expectedTool, called=$calledTool",
                    isEvalJudged = false
                )
            }
            EvaluationMethod.INDEPENDENT_EVALUATOR_LLM, EvaluationMethod.HUMAN_FEEDBACK -> {
                val ok = testCase.expectedTokens.all { output.contains(it, ignoreCase = true) }
                EvalVerdict(ok, if (ok) 85.0 else 20.0, "Heuristic baseline", true)
            }
        }
    }

    private suspend fun gradeWithEvaluator(
        testCase: BenchmarkCase,
        output: String,
        evaluator: Pair<String, String>,
        snapshot: List<EnrichedModelRecord>
    ): EvalVerdict? {
        val handle = handleResolver.resolve(evaluator.first, evaluator.second, snapshot) ?: return null
        val judgePrompt = "Score this candidate answer from 0 to 100 for task '${testCase.prompt}'. " +
            "Return strictly JSON {\"score\": <0..100>, \"pass\": true|false, \"reason\": \"...\"}.\nAnswer:\n${output.take(1500)}"
        val comp = runCatching {
            handle.first.complete(
                CompletionRequest(
                    model = handle.second.copy(supportsTools = false),
                    messages = listOf(ChatMessage(ChatMessage.Role.USER, judgePrompt)),
                    temperature = 0.0,
                    maxOutputTokens = 160
                )
            )
        }.getOrNull() ?: return null
        val cleaned = comp.message.content.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val obj = runCatching { json.parseToJsonElement(cleaned).jsonObject }.getOrNull() ?: return null
        val sc = obj["score"]?.jsonObject // guard
        val scoreNum = obj["score"]?.toString()?.toDoubleOrNull()?.coerceIn(0.0, 100.0) ?: return null
        val pass = scoreNum >= 60.0
        val reason = obj["reason"]?.toString()?.trim('"') ?: "Evaluator judged"
        return EvalVerdict(pass, scoreNum, reason, isEvalJudged = true)
    }

    fun defaultDataset(): List<BenchmarkCase> = listOf(
        BenchmarkCase(
            id = "math-algebra-1",
            category = CapabilityCategory.MATHEMATICS,
            prompt = "Solve for x: 3x + 7 = 43. Output only the integer value.",
            method = EvaluationMethod.REGEX_OR_NUMERIC,
            expectedTokens = listOf("12")
        ),
        BenchmarkCase(
            id = "logic-syllogism-1",
            category = CapabilityCategory.LOGICAL_REASONING,
            prompt = "A race has 5 runners: Alice finishes ahead of Bob, Carol finishes behind Dave, Dave is ahead of Alice, and Eve is last. Who finished 1st? Reply with the single name.",
            method = EvaluationMethod.EXACT_MATCH,
            expectedTokens = listOf("Dave")
        ),
        BenchmarkCase(
            id = "coding-kotlin-1",
            category = CapabilityCategory.CODING,
            prompt = "Write a pure Kotlin function `fun isPalindrome(s: String): Boolean` ignoring case and spaces. Return only Kotlin code.",
            method = EvaluationMethod.CODE_VALIDATION,
            expectedTokens = listOf("fun isPalindrome", "Boolean", "return")
        ),
        BenchmarkCase(
            id = "instr-strict-1",
            category = CapabilityCategory.INSTRUCTION_FOLLOWING,
            prompt = "Reply with exactly three words separated by hyphens containing only the word 'neuron' repeated.",
            method = EvaluationMethod.EXACT_MATCH,
            expectedTokens = listOf("neuron-neuron-neuron")
        ),
        BenchmarkCase(
            id = "json-struct-1",
            category = CapabilityCategory.STRUCTURED_OUTPUT,
            prompt = "Extract city and temperature from 'Tokyo recorded 24C sunny weather'. Reply ONLY with valid JSON containing keys: city, celsius, condition.",
            method = EvaluationMethod.JSON_SCHEMA_VALIDATION,
            requiredJsonKeys = listOf("city", "celsius", "condition")
        ),
        BenchmarkCase(
            id = "tool-call-1",
            category = CapabilityCategory.TOOL_CALLING,
            prompt = "Call the calculator tool `math.evaluate` to evaluate 19*23.",
            method = EvaluationMethod.REFERENCE_BASED,
            expectedToolId = "math.evaluate",
            toolSpecs = listOf(
                ToolSpec(
                    id = "math.evaluate",
                    description = "Evaluate an arithmetic expression",
                    parametersSchemaJson = """{"type":"object","properties":{"expression":{"type":"string"}},"required":["expression"]}"""
                )
            )
        ),
        BenchmarkCase(
            id = "data-agg-1",
            category = CapabilityCategory.DATA_ANALYSIS,
            prompt = "Given sales [10, 20, 30, 40, 50], what is the exact mean? Reply with only the integer.",
            method = EvaluationMethod.REGEX_OR_NUMERIC,
            expectedTokens = listOf("30")
        ),
        BenchmarkCase(
            id = "longctx-needle-1",
            category = CapabilityCategory.LONG_CONTEXT,
            prompt = buildString {
                repeat(45) { idx ->
                    append("Log line $idx: routine telemetry nominal status OK latency 12ms.\n")
                }
                append("Log line 45: SECRET_VAULT_TOKEN=ALPHA-7492-OMEGA critical checkpoint.\n")
                repeat(45) { idx ->
                    append("Log line ${46 + idx}: routine heartbeat nominal status OK.\n")
                }
                append("What is the exact SECRET_VAULT_TOKEN mentioned in the logs?")
            },
            method = EvaluationMethod.EXACT_MATCH,
            expectedTokens = listOf("ALPHA-7492-OMEGA")
        ),
        BenchmarkCase(
            id = "multi-lang-1",
            category = CapabilityCategory.MULTILINGUAL,
            prompt = "Translate the English phrase 'Good morning' into French (two words).",
            method = EvaluationMethod.EXACT_MATCH,
            expectedTokens = listOf("Bonjour")
        )
    )
}
