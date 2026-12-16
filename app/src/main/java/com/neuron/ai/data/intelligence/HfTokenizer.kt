package com.neuron.ai.data.intelligence

import com.neuron.ai.core.intelligence.SemanticRouterTokenizerType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.text.Normalizer

/**
 * Pure-Kotlin HuggingFace `tokenizer.json` runtime supporting both WordPiece
 * (BERT / MiniLM / BGE) and Unigram SentencePiece (XLM-RoBERTa / Multilingual-E5).
 */
class HfTokenizer private constructor(
    private val type: SemanticRouterTokenizerType,
    private val vocabToId: Map<String, Int>,
    private val unigramScores: FloatArray?,
    private val maxPieceLen: Int,
    private val clsId: Int,
    private val sepId: Int,
    private val padId: Int,
    private val unkId: Int,
    private val lowercase: Boolean
) {

    data class EncodedBatch(
        val inputIds: LongArray,
        val attentionMask: LongArray,
        val tokenTypeIds: LongArray,
        val seqLen: Int
    )

    fun encode(text: String, maxSeqLen: Int = 128): EncodedBatch {
        val rawTokens = when (type) {
            SemanticRouterTokenizerType.WORDPIECE -> encodeWordPiece(text)
            SemanticRouterTokenizerType.UNIGRAM -> encodeUnigram(text)
            SemanticRouterTokenizerType.NONE -> emptyList()
        }
        val maxContent = (maxSeqLen - 2).coerceAtLeast(1)
        val clipped = if (rawTokens.size > maxContent) rawTokens.subList(0, maxContent) else rawTokens
        val actualLen = clipped.size + 2
        val inputIds = LongArray(actualLen)
        val attentionMask = LongArray(actualLen)
        val tokenTypeIds = LongArray(actualLen)

        inputIds[0] = clsId.toLong()
        attentionMask[0] = 1L
        for (i in clipped.indices) {
            inputIds[i + 1] = clipped[i].toLong()
            attentionMask[i + 1] = 1L
        }
        inputIds[actualLen - 1] = sepId.toLong()
        attentionMask[actualLen - 1] = 1L
        return EncodedBatch(inputIds, attentionMask, tokenTypeIds, actualLen)
    }

    private fun encodeWordPiece(text: String): List<Int> {
        var normalized = Normalizer.normalize(text, Normalizer.Form.NFKC)
        if (lowercase) normalized = normalized.lowercase()

        // Strip combining accents if BERT uncased style & split punctuation cleanly
        val basicTokens = splitBertBasicTokens(normalized)
        val outputIds = ArrayList<Int>(basicTokens.size * 2)
        for (tok in basicTokens) {
            if (tok.length > 100) {
                outputIds += unkId
                continue
            }
            var start = 0
            val subIds = ArrayList<Int>(4)
            var matchedAll = true
            while (start < tok.length) {
                var end = minOf(tok.length, start + maxPieceLen)
                var curId = -1
                while (end > start) {
                    val piece = if (start == 0) tok.substring(start, end) else "##" + tok.substring(start, end)
                    val id = vocabToId[piece]
                    if (id != null) {
                        curId = id
                        break
                    }
                    end--
                }
                if (curId == -1) {
                    matchedAll = false
                    break
                }
                subIds += curId
                start = end
            }
            if (matchedAll) outputIds.addAll(subIds) else outputIds += unkId
        }
        return outputIds
    }

    private fun splitBertBasicTokens(text: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        for (ch in text) {
            when {
                ch.isWhitespace() -> {
                    if (sb.isNotEmpty()) {
                        out += sb.toString()
                        sb.clear()
                    }
                }
                isPunctuationOrSymbol(ch) || isCjkChar(ch) -> {
                    if (sb.isNotEmpty()) {
                        out += sb.toString()
                        sb.clear()
                    }
                    out += ch.toString()
                }
                else -> sb.append(ch)
            }
        }
        if (sb.isNotEmpty()) out += sb.toString()
        return out
    }

    private fun isPunctuationOrSymbol(ch: Char): Boolean {
        val t = Character.getType(ch)
        return t == Character.CONNECTOR_PUNCTUATION.toInt() ||
            t == Character.DASH_PUNCTUATION.toInt() ||
            t == Character.START_PUNCTUATION.toInt() ||
            t == Character.END_PUNCTUATION.toInt() ||
            t == Character.INITIAL_QUOTE_PUNCTUATION.toInt() ||
            t == Character.FINAL_QUOTE_PUNCTUATION.toInt() ||
            t == Character.OTHER_PUNCTUATION.toInt() ||
            t == Character.MATH_SYMBOL.toInt() ||
            t == Character.CURRENCY_SYMBOL.toInt() ||
            t == Character.MODIFIER_SYMBOL.toInt() ||
            t == Character.OTHER_SYMBOL.toInt()
    }

    private fun isCjkChar(ch: Char): Boolean {
        val c = ch.code
        return (c in 0x4E00..0x9FFF) || (c in 0x3400..0x4DBF) || (c in 0xAC00..0xD7AF)
    }

    private fun encodeUnigram(text: String): List<Int> {
        val scores = unigramScores ?: return emptyList()
        val cleaned = Normalizer.normalize(text.trim(), Normalizer.Form.NFKC)
            .replace(Regex("\\s+"), " ")
        if (cleaned.isEmpty()) return emptyList()

        // Split by spaces cleanly and prepend SentencePiece metaspace `\u2581`
        val words = cleaned.split(' ')
        val out = ArrayList<Int>(words.size * 2)
        for (word in words) {
            if (word.isEmpty()) continue
            val chunk = "\u2581$word"
            viterbiSegment(chunk, scores, out)
        }
        return out
    }

    private fun viterbiSegment(chunk: String, scores: FloatArray, out: MutableList<Int>) {
        val n = chunk.length
        if (n == 0) return
        val bestScore = FloatArray(n + 1) { Float.NEGATIVE_INFINITY }
        val backPtr = IntArray(n + 1) { -1 }
        val tokenAt = IntArray(n + 1) { unkId }
        bestScore[0] = 0f

        for (i in 0 until n) {
            if (bestScore[i].isInfinite() && bestScore[i] < 0f) continue
            val maxEnd = minOf(n, i + maxPieceLen)
            var foundKnown = false
            for (j in (i + 1)..maxEnd) {
                val sub = chunk.substring(i, j)
                val id = vocabToId[sub]
                if (id != null && id in scores.indices) {
                    val cand = bestScore[i] + scores[id]
                    if (cand > bestScore[j]) {
                        bestScore[j] = cand
                        backPtr[j] = i
                        tokenAt[j] = id
                    }
                    foundKnown = true
                }
            }
            // Fallback single-character `<unk>` step when char isn't in Unigram table
            if (!foundKnown || bestScore[i + 1].isInfinite()) {
                val fallback = bestScore[i] - 40f
                if (fallback > bestScore[i + 1]) {
                    bestScore[i + 1] = fallback
                    backPtr[i + 1] = i
                    tokenAt[i + 1] = unkId
                }
            }
        }

        val reversed = ArrayList<Int>()
        var cur = n
        while (cur > 0) {
            val prev = backPtr[cur]
            if (prev < 0) break
            reversed += tokenAt[cur]
            cur = prev
        }
        for (i in reversed.lastIndex downTo 0) {
            val id = reversed[i]
            // Coalesce consecutive `<unk>` ids cleanly
            if (id != unkId || out.lastOrNull() != unkId) {
                out += id
            }
        }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun loadFromFile(
            tokenizerFile: File,
            expectedType: SemanticRouterTokenizerType
        ): HfTokenizer {
            val root = json.parseToJsonElement(tokenizerFile.readText()).jsonObject
            val modelObj = root["model"]?.jsonObject
                ?: error("Missing 'model' section in ${tokenizerFile.name}")
            val detectedType = when (modelObj["type"]?.jsonPrimitive?.content?.lowercase()) {
                "unigram" -> SemanticRouterTokenizerType.UNIGRAM
                "wordpiece" -> SemanticRouterTokenizerType.WORDPIECE
                else -> expectedType
            }
            val normalizerLower = detectLowercase(root["normalizer"]?.jsonObject)

            return when (detectedType) {
                SemanticRouterTokenizerType.UNIGRAM -> buildUnigram(root, modelObj, normalizerLower)
                SemanticRouterTokenizerType.WORDPIECE -> buildWordPiece(root, modelObj, normalizerLower)
                SemanticRouterTokenizerType.NONE -> error("Unsupported tokenizer type NONE")
            }
        }

        private fun detectLowercase(norm: JsonObject?): Boolean {
            if (norm == null) return false
            if (norm["lowercase"]?.jsonPrimitive?.booleanOrNull == true) return true
            val nested = norm["normalizers"] as? JsonArray ?: return false
            return nested.any { el ->
                val o = el as? JsonObject ?: return@any false
                o["type"]?.jsonPrimitive?.content.equals("Lowercase", ignoreCase = true) ||
                    o["lowercase"]?.jsonPrimitive?.booleanOrNull == true
            }
        }

        private fun buildWordPiece(
            root: JsonObject,
            modelObj: JsonObject,
            lowercase: Boolean
        ): HfTokenizer {
            val vocabObj = modelObj["vocab"]?.jsonObject ?: error("WordPiece tokenizer missing vocab map")
            val vocab = HashMap<String, Int>(vocabObj.size * 2)
            var maxLen = 16
            for ((k, v) in vocabObj) {
                val id = v.jsonPrimitive.intOrNull ?: continue
                vocab[k] = id
                val strippedLen = if (k.startsWith("##")) k.length - 2 else k.length
                if (strippedLen > maxLen) maxLen = strippedLen
            }
            addExtraAddedTokens(root, vocab)
            val clsId = vocab["[CLS]"] ?: 101
            val sepId = vocab["[SEP]"] ?: 102
            val padId = vocab["[PAD]"] ?: 0
            val unkId = vocab["[UNK]"] ?: 100
            return HfTokenizer(
                type = SemanticRouterTokenizerType.WORDPIECE,
                vocabToId = vocab,
                unigramScores = null,
                maxPieceLen = maxLen.coerceIn(16, 48),
                clsId = clsId,
                sepId = sepId,
                padId = padId,
                unkId = unkId,
                lowercase = lowercase || !vocab.containsKey("The")
            )
        }

        private fun buildUnigram(
            root: JsonObject,
            modelObj: JsonObject,
            lowercase: Boolean
        ): HfTokenizer {
            val vocabArr = modelObj["vocab"]?.jsonArray ?: error("Unigram tokenizer missing vocab array")
            val n = vocabArr.size
            val vocab = HashMap<String, Int>(n * 2)
            val scores = FloatArray(n)
            var maxLen = 16
            for (idx in 0 until n) {
                val pair = vocabArr[idx].jsonArray
                val piece = pair[0].jsonPrimitive.content
                val score = pair[1].jsonPrimitive.doubleOrNull?.toFloat() ?: -20f
                vocab[piece] = idx
                scores[idx] = score
                if (piece.length > maxLen && !piece.startsWith('<')) maxLen = piece.length
            }
            addExtraAddedTokens(root, vocab)
            val clsId = vocab["<s>"] ?: vocab["[CLS]"] ?: 0
            val padId = vocab["<pad>"] ?: vocab["[PAD]"] ?: 1
            val sepId = vocab["</s>"] ?: vocab["[SEP]"] ?: 2
            val unkId = vocab["<unk>"] ?: vocab["[UNK]"] ?: modelObj["unk_id"]?.jsonPrimitive?.intOrNull ?: 3
            return HfTokenizer(
                type = SemanticRouterTokenizerType.UNIGRAM,
                vocabToId = vocab,
                unigramScores = scores,
                maxPieceLen = maxLen.coerceIn(16, 36),
                clsId = clsId,
                sepId = sepId,
                padId = padId,
                unkId = unkId,
                lowercase = lowercase
            )
        }

        private fun addExtraAddedTokens(root: JsonObject, vocab: MutableMap<String, Int>) {
            val added = root["added_tokens"] as? JsonArray ?: return
            for (el in added) {
                val obj = el as? JsonObject ?: continue
                val content = obj["content"]?.jsonPrimitive?.content ?: continue
                val id = obj["id"]?.jsonPrimitive?.intOrNull ?: continue
                vocab.putIfAbsent(content, id)
            }
        }
    }
}
