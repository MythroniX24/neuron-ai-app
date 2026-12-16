package com.neuron.ai.data.intelligence

import android.util.JsonReader
import android.util.JsonToken
import com.neuron.ai.core.intelligence.SemanticRouterTokenizerType
import java.io.File
import java.io.InputStreamReader
import java.text.Normalizer

/**
 * Memory-safe streaming HuggingFace `tokenizer.json` runtime supporting both WordPiece
 * (BERT / MiniLM / BGE) and Unigram SentencePiece (XLM-RoBERTa / Multilingual-E5).
 *
 * Uses streaming [JsonReader] instead of full-file JSON DOM parsing so 250k-vocab
 * multilingual `tokenizer.json` files (~17 MB) never spike Java heap or OOM on Android.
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

    val vocabSize: Int get() = vocabToId.size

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
        var cleaned = Normalizer.normalize(text.trim(), Normalizer.Form.NFKC)
            .replace(Regex("\\s+"), " ")
        if (lowercase) cleaned = cleaned.lowercase()
        if (cleaned.isEmpty()) return emptyList()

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
            if (id != unkId || out.lastOrNull() != unkId) {
                out += id
            }
        }
    }

    companion object {
        fun loadFromFile(
            tokenizerFile: File,
            expectedType: SemanticRouterTokenizerType
        ): HfTokenizer {
            var detectedType = expectedType
            var normalizerLower = false
            val addedTokens = HashMap<String, Int>()
            val vocabMap = HashMap<String, Int>(32_768)
            var unigramScoreList: ArrayList<Float>? = null
            var maxLen = 16
            var unkIdFromModel: Int? = null

            tokenizerFile.inputStream().buffered(64 * 1024).use { fis ->
                JsonReader(InputStreamReader(fis, Charsets.UTF_8)).use { reader ->
                    reader.beginObject()
                    while (reader.hasNext()) {
                        when (reader.nextName()) {
                            "normalizer" -> {
                                normalizerLower = readNormalizerLowercase(reader)
                            }
                            "added_tokens" -> {
                                readAddedTokens(reader, addedTokens)
                            }
                            "model" -> {
                                reader.beginObject()
                                while (reader.hasNext()) {
                                    when (reader.nextName()) {
                                        "type" -> {
                                            val t = nextStringOrNull(reader)?.lowercase()
                                            detectedType = when (t) {
                                                "unigram" -> SemanticRouterTokenizerType.UNIGRAM
                                                "wordpiece" -> SemanticRouterTokenizerType.WORDPIECE
                                                else -> expectedType
                                            }
                                        }
                                        "unk_id" -> {
                                            unkIdFromModel = nextIntOrNull(reader)
                                        }
                                        "vocab" -> {
                                            if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                                                val scores = ArrayList<Float>(250_500)
                                                reader.beginArray()
                                                var idx = 0
                                                while (reader.hasNext()) {
                                                    reader.beginArray()
                                                    val piece = if (reader.hasNext()) nextStringOrNull(reader) ?: "" else ""
                                                    val score = if (reader.hasNext()) nextDoubleOrNull(reader)?.toFloat() ?: -20f else -20f
                                                    while (reader.hasNext()) reader.skipValue()
                                                    reader.endArray()
                                                    vocabMap[piece] = idx
                                                    scores.add(score)
                                                    if (piece.length > maxLen && !piece.startsWith('<')) maxLen = piece.length
                                                    idx++
                                                }
                                                reader.endArray()
                                                unigramScoreList = scores
                                            } else if (reader.peek() == JsonToken.BEGIN_OBJECT) {
                                                reader.beginObject()
                                                while (reader.hasNext()) {
                                                    val token = reader.nextName()
                                                    val id = nextIntOrNull(reader) ?: continue
                                                    vocabMap[token] = id
                                                    val strippedLen = if (token.startsWith("##")) token.length - 2 else token.length
                                                    if (strippedLen > maxLen) maxLen = strippedLen
                                                }
                                                reader.endObject()
                                            } else {
                                                reader.skipValue()
                                            }
                                        }
                                        else -> reader.skipValue()
                                    }
                                }
                                reader.endObject()
                            }
                            else -> reader.skipValue()
                        }
                    }
                    reader.endObject()
                }
            }

            addedTokens.forEach { (tok, id) -> vocabMap.putIfAbsent(tok, id) }
            if (vocabMap.isEmpty()) error("Empty vocab in ${tokenizerFile.name}")

            return if (detectedType == SemanticRouterTokenizerType.UNIGRAM || unigramScoreList != null) {
                val clsId = vocabMap["<s>"] ?: vocabMap["[CLS]"] ?: 0
                val padId = vocabMap["<pad>"] ?: vocabMap["[PAD]"] ?: 1
                val sepId = vocabMap["</s>"] ?: vocabMap["[SEP]"] ?: 2
                val unkId = vocabMap["<unk>"] ?: vocabMap["[UNK]"] ?: unkIdFromModel ?: 3
                HfTokenizer(
                    type = SemanticRouterTokenizerType.UNIGRAM,
                    vocabToId = vocabMap,
                    unigramScores = unigramScoreList?.toFloatArray(),
                    maxPieceLen = maxLen.coerceIn(16, 36),
                    clsId = clsId,
                    sepId = sepId,
                    padId = padId,
                    unkId = unkId,
                    lowercase = normalizerLower
                )
            } else {
                val clsId = vocabMap["[CLS]"] ?: 101
                val sepId = vocabMap["[SEP]"] ?: 102
                val padId = vocabMap["[PAD]"] ?: 0
                val unkId = vocabMap["[UNK]"] ?: 100
                HfTokenizer(
                    type = SemanticRouterTokenizerType.WORDPIECE,
                    vocabToId = vocabMap,
                    unigramScores = null,
                    maxPieceLen = maxLen.coerceIn(16, 48),
                    clsId = clsId,
                    sepId = sepId,
                    padId = padId,
                    unkId = unkId,
                    lowercase = normalizerLower || !vocabMap.containsKey("The")
                )
            }
        }

        private fun readNormalizerLowercase(reader: JsonReader): Boolean {
            if (reader.peek() == JsonToken.NULL) {
                reader.nextNull()
                return false
            }
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                reader.skipValue()
                return false
            }
            var lower = false
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "lowercase" -> if (nextBooleanOrNull(reader) == true) lower = true
                    "type" -> if (nextStringOrNull(reader).equals("Lowercase", ignoreCase = true)) lower = true
                    "normalizers" -> {
                        if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                            reader.beginArray()
                            while (reader.hasNext()) {
                                if (readNormalizerLowercase(reader)) lower = true
                            }
                            reader.endArray()
                        } else {
                            reader.skipValue()
                        }
                    }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            return lower
        }

        private fun readAddedTokens(reader: JsonReader, out: MutableMap<String, Int>) {
            if (reader.peek() != JsonToken.BEGIN_ARRAY) {
                reader.skipValue()
                return
            }
            reader.beginArray()
            while (reader.hasNext()) {
                if (reader.peek() == JsonToken.BEGIN_OBJECT) {
                    var content: String? = null
                    var id: Int? = null
                    reader.beginObject()
                    while (reader.hasNext()) {
                        when (reader.nextName()) {
                            "content" -> content = nextStringOrNull(reader)
                            "id" -> id = nextIntOrNull(reader)
                            else -> reader.skipValue()
                        }
                    }
                    reader.endObject()
                    if (content != null && id != null) out[content] = id
                } else {
                    reader.skipValue()
                }
            }
            reader.endArray()
        }

        private fun nextStringOrNull(reader: JsonReader): String? =
            if (reader.peek() == JsonToken.NULL) {
                reader.nextNull(); null
            } else runCatching { reader.nextString() }.getOrNull()

        private fun nextIntOrNull(reader: JsonReader): Int? =
            if (reader.peek() == JsonToken.NULL) {
                reader.nextNull(); null
            } else runCatching { reader.nextInt() }.getOrNull()

        private fun nextDoubleOrNull(reader: JsonReader): Double? =
            if (reader.peek() == JsonToken.NULL) {
                reader.nextNull(); null
            } else runCatching { reader.nextDouble() }.getOrNull()

        private fun nextBooleanOrNull(reader: JsonReader): Boolean? =
            if (reader.peek() == JsonToken.NULL) {
                reader.nextNull(); null
            } else runCatching { reader.nextBoolean() }.getOrNull()
    }
}
