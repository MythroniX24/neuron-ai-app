package com.neuron.ai.context.budget

import com.neuron.ai.context.model.ContextItem
import com.neuron.ai.core.conversation.Attachment
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.ProposedToolCall
import com.neuron.ai.core.provider.ToolSpec
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * Multi-script, code-density, and multimodal token estimator + live API usage calibrator.
 *
 * Unlike flat `length / 4`, accurately accounts for:
 *  - Devanagari / CJK / emoji UTF density (~1.5 chars/token)
 *  - Code / JSON / URLs (~2.8 chars/token)
 *  - Standard ASCII prose (~4.0 chars/token)
 *  - ProposedToolCall serialization overhead
 *  - Image/vision attachment token allowances
 */
object ContextTokenEstimator {

    private const val IMAGE_ATTACHMENT_TOKENS = 850
    private const val DOC_ATTACHMENT_MANIFEST_TOKENS = 48
    private const val PER_MESSAGE_FRAMING_TOKENS = 4

    private val calibrationFactors = ConcurrentHashMap<String, Float>()

    fun estimateTextTokens(text: String): Int {
        if (text.isEmpty()) return 0
        var asciiAlphaNum = 0
        var codeSymbols = 0
        var nonAscii = 0

        for (i in 0 until text.length) {
            val ch = text[i]
            when {
                ch.code > 127 -> nonAscii++
                ch.isLetterOrDigit() || ch == ' ' -> asciiAlphaNum++
                else -> codeSymbols++
            }
        }

        val proseTok = asciiAlphaNum / 4.0
        val codeTok = codeSymbols / 2.2
        val nonAsciiTok = nonAscii / 1.5
        return (proseTok + codeTok + nonAsciiTok).roundToInt().coerceAtLeast(1)
    }

    fun estimateToolCallsTokens(toolCalls: List<ProposedToolCall>): Int {
        if (toolCalls.isEmpty()) return 0
        return toolCalls.sumOf { tc ->
            8 + estimateTextTokens(tc.toolId) + estimateTextTokens(tc.argumentsJson)
        }
    }

    fun estimateAttachmentsTokens(attachments: List<Attachment>): Int {
        if (attachments.isEmpty()) return 0
        return attachments.sumOf { att ->
            if (att.isImage) IMAGE_ATTACHMENT_TOKENS else DOC_ATTACHMENT_MANIFEST_TOKENS
        }
    }

    fun estimateItemTokens(item: ContextItem): Int =
        estimateTextTokens(item.content) +
            estimateToolCallsTokens(item.toolCalls) +
            estimateAttachmentsTokens(item.attachments)

    fun estimateMessageTokens(message: ChatMessage): Int =
        PER_MESSAGE_FRAMING_TOKENS +
            estimateTextTokens(message.content) +
            estimateToolCallsTokens(message.toolCalls) +
            estimateAttachmentsTokens(message.attachments)

    fun estimateMessagesTokens(
        messages: List<ChatMessage>,
        providerId: String? = null,
        modelId: String? = null
    ): Int {
        val raw = messages.sumOf { estimateMessageTokens(it) }
        val factor = calibrationFactorFor(providerId, modelId)
        return (raw * factor).roundToInt()
    }

    fun estimateToolSpecsTokens(tools: List<ToolSpec>): Int {
        if (tools.isEmpty()) return 0
        return tools.sumOf { spec ->
            14 + estimateTextTokens(spec.id) +
                estimateTextTokens(spec.description) +
                estimateTextTokens(spec.parametersSchemaJson)
        }
    }

    fun recordUsageCalibration(
        providerId: String?,
        modelId: String?,
        estimatedPromptTokens: Int,
        actualPromptTokens: Int?
    ) {
        if (actualPromptTokens == null || actualPromptTokens <= 50 || estimatedPromptTokens <= 50) return
        val key = calibrationKey(providerId, modelId) ?: return
        val ratio = (actualPromptTokens.toFloat() / estimatedPromptTokens.toFloat()).coerceIn(0.70f, 1.65f)
        val prev = calibrationFactors[key] ?: 1.0f
        // Smooth EMA so single outlier payloads don't swing budgeting wildly.
        val blended = (prev * 0.7f + ratio * 0.3f).coerceIn(0.75f, 1.60f)
        calibrationFactors[key] = blended
    }

    fun calibrationFactorFor(providerId: String?, modelId: String?): Float {
        val key = calibrationKey(providerId, modelId) ?: return 1.0f
        return calibrationFactors[key] ?: 1.0f
    }

    private fun calibrationKey(providerId: String?, modelId: String?): String? {
        val p = providerId?.trim()?.lowercase().orEmpty()
        val m = modelId?.trim()?.lowercase().orEmpty()
        if (p.isBlank() && m.isBlank()) return null
        return "$p::$m"
    }
}
