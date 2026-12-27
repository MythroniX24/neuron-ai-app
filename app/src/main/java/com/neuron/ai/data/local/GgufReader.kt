package com.neuron.ai.data.local

import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.InputStream

/**
 * Minimal, dependency-free GGUF header/metadata reader used by the Local AI
 * import flow. Reads ONLY the header and metadata section — tensor data is
 * never touched. Bounds are enforced on every count/length so a corrupt or
 * hostile file can never drive unbounded reads.
 *
 * Spec: https://github.com/ggml-org/ggml/blob/master/docs/gguf.md
 * (little-endian; v1 is legacy and rejected — everything shipped for years
 * is v2/v3).
 */
object GgufReader {

    /** Everything the Settings UI needs about an imported model file. */
    data class GgufInfo(
        val version: Int,
        val tensorCount: Long,
        val architecture: String?,
        val quantization: String?,
        val contextLength: Long?,
        val blockCount: Long?,
        val metadataKVCount: Int,
        /**
         * Milestone 6: the GGUF ships a chat template that DECLARES tool
         * calling (a Jinja template with a tools / tool_calls block). This is
         * the only honest signal a local file gives about tool support, so
         * capability-aware routing keys off it instead of guessing.
         */
        val declaresToolCalling: Boolean = false
    )

    /** Hard ceiling on one metadata VALUE (strings/arrays) — malformed files fail fast. */
    private const val MAX_VALUE_BYTES = 8L * 1024 * 1024
    /** Total metadata budget — a hostile file cannot make us read forever. */
    private const val MAX_TOTAL_METADATA_BYTES = 32L * 1024 * 1024
    /** Metadata KV pair count ceiling (real models have < 100). */
    private const val MAX_KV_COUNT = 20_000
    /** Total nested/scalar element ceiling across all skipped arrays. */
    private const val MAX_ARRAY_ELEMENTS = 4_000_000L

    private class MetadataBudget(
        var remainingBytes: Long = MAX_TOTAL_METADATA_BYTES,
        var remainingElements: Long = MAX_ARRAY_ELEMENTS
    ) {
        fun consumeBytes(bytes: Long) {
            if (bytes < 0 || bytes > remainingBytes) {
                throw InvalidGgufException("GGUF metadata exceeds byte budget ($MAX_TOTAL_METADATA_BYTES bytes)")
            }
            remainingBytes -= bytes
        }

        fun consumeElements(count: Long) {
            if (count < 0 || count > remainingElements) {
                throw InvalidGgufException("GGUF array element count exceeds limit ($MAX_ARRAY_ELEMENTS)")
            }
            remainingElements -= count
        }
    }

    class InvalidGgufException(message: String) : Exception(message)

    /** True when the file's first bytes are the GGUF magic — format, not extension, check. */
    fun looksLikeGguf(file: File): Boolean =
        try {
            FileInputStream(file).use { stream ->
                val magic = ByteArray(4)
                if (readFully(stream, magic)) {
                    magic[0] == 'G'.code.toByte() && magic[1] == 'G'.code.toByte() &&
                        magic[2] == 'U'.code.toByte() && magic[3] == 'F'.code.toByte()
                } else {
                    false
                }
            }
        } catch (_: Exception) {
            false
        }

    /**
     * Parses the header + metadata. Throws [InvalidGgufException] with the
     * ACTUAL reason on any malformed input — failed imports are reported,
     * never silently dropped.
     */
    fun parse(file: File): GgufInfo {
        if (!file.exists() || file.length() < 24) {
            throw InvalidGgufException("File is too small to be a GGUF model")
        }
        FileInputStream(file).use { stream ->
            val magic = ByteArray(4)
            if (!readFully(stream, magic) ||
                magic[0] != 'G'.code.toByte() || magic[1] != 'G'.code.toByte() ||
                magic[2] != 'U'.code.toByte() || magic[3] != 'F'.code.toByte()
            ) {
                throw InvalidGgufException("Not a GGUF file (missing GGUF magic bytes)")
            }
            val version = readU32Le(stream).toInt()
            if (version !in 2..3) {
                throw InvalidGgufException("Unsupported GGUF version: $version (need v2/v3)")
            }
            val tensorCount = readU64Le(stream)
            val kvCount = readU64Le(stream)
            if (kvCount < 0 || kvCount > MAX_KV_COUNT) {
                throw InvalidGgufException("Metadata count $kvCount exceeds sanity limit")
            }

            var architecture: String? = null
            var quantization: String? = null
            var contextLength: Long? = null
            var blockCount: Long? = null
            var declaresToolCalling = false
            val budget = MetadataBudget()

            // Each KV pair: key(string) + type(uint32) + value. The TYPE is
            // ALWAYS consumed first — dispatching on it keeps the stream in
            // sync even for keys/values we don't care about.
            repeat(kvCount.toInt()) {
                val key = readString(stream, budget)
                val type = readU32Le(stream).toInt()
                when {
                    key == "general.architecture" && type == TYPE_STRING ->
                        architecture = readString(stream, budget)
                    key == "general.quantization" && type == TYPE_STRING ->
                        quantization = readString(stream, budget)
                    key.endsWith(".context_length") && type == TYPE_UINT32 ->
                        contextLength = readU32Le(stream)
                    key.endsWith(".block_count") && type == TYPE_UINT32 ->
                        blockCount = readU32Le(stream)
                    key == "tokenizer.chat_template" && type == TYPE_STRING ->
                        declaresToolCalling = declaresTools(readString(stream, budget))
                    else -> skipTypedValue(stream, type, budget)
                }
            }

            return GgufInfo(
                version = version,
                tensorCount = tensorCount,
                architecture = architecture,
                quantization = quantization,
                contextLength = contextLength,
                blockCount = blockCount,
                metadataKVCount = kvCount.toInt(),
                declaresToolCalling = declaresToolCalling
            )
        }
    }

    /**
     * True when the model's own chat template declares tool calling. Matching
     * is deliberately conservative: a template that never mentions tools is
     * treated as "no tool support" (under-promising, never over-promising).
     */
    private fun declaresTools(chatTemplate: String): Boolean {
        val lower = chatTemplate.lowercase()
        return lower.contains("tool_calls") ||
            lower.contains("tools") ||
            lower.contains("function_call")
    }

    // ---- Value readers (all little-endian) ---------------------------------

    /**
     * GGUF value type ids, EXACTLY as the spec numbers them
     * (gguf.md: `enum gguf_type`). Getting these wrong desyncs the stream:
     * a STRING (8) read as a fixed-width number consumes only the 8-byte
     * length prefix and leaves the string body behind, so every later key
     * length is garbage — which is exactly how a perfectly good download
     * used to be rejected with "Metadata string too long (13612586462316
     * bytes)". The first KV of every real GGUF is general.architecture
     * (STRING), so this broke EVERY file.
     */
    private const val TYPE_UINT8 = 0
    private const val TYPE_INT8 = 1
    private const val TYPE_UINT16 = 2
    private const val TYPE_INT16 = 3
    private const val TYPE_UINT32 = 4
    private const val TYPE_INT32 = 5
    private const val TYPE_FLOAT32 = 6
    private const val TYPE_BOOL = 7
    private const val TYPE_STRING = 8
    private const val TYPE_ARRAY = 9
    private const val TYPE_UINT64 = 10
    private const val TYPE_INT64 = 11
    private const val TYPE_FLOAT64 = 12

    private fun readString(stream: InputStream, budget: MetadataBudget): String {
        val len = readU64Le(stream)
        if (len < 0 || len > MAX_VALUE_BYTES) throw InvalidGgufException("Metadata string too long ($len bytes)")
        budget.consumeBytes(len)
        val bytes = ByteArray(len.toInt())
        if (!readFully(stream, bytes)) throw EOFException("Truncated GGUF metadata")
        return String(bytes, Charsets.UTF_8)
    }

    /**
     * Skips the VALUE of one metadata entry whose uint32 type has ALREADY
     * been consumed by the caller.
     */
    private fun skipTypedValue(stream: InputStream, type: Int, budget: MetadataBudget) {
        when (type) {
            TYPE_UINT8, TYPE_INT8, TYPE_BOOL -> skip(stream, 1, budget)
            TYPE_UINT16, TYPE_INT16 -> skip(stream, 2, budget)
            TYPE_UINT32, TYPE_INT32, TYPE_FLOAT32 -> skip(stream, 4, budget)
            TYPE_UINT64, TYPE_INT64, TYPE_FLOAT64 -> skip(stream, 8, budget)
            TYPE_STRING -> skipStringValue(stream, budget)
            TYPE_ARRAY -> skipArray(stream, readArrayHeader(stream, budget), budget, depth = 0)
            else -> throw InvalidGgufException("Unknown metadata value type: $type")
        }
    }

    /** Consumes one STRING value: u64 byte length, then that many bytes. */
    private fun skipStringValue(stream: InputStream, budget: MetadataBudget) {
        val len = readU64Le(stream)
        if (len < 0 || len > MAX_VALUE_BYTES) throw InvalidGgufException("String value too long")
        skip(stream, len, budget)
    }

    /** Reads an ARRAY header and returns element type + count, bounds-checked. */
    private fun readArrayHeader(stream: InputStream, budget: MetadataBudget): Pair<Int, Long> {
        val elemType = readU32Le(stream).toInt()
        val count = readU64Le(stream)
        if (count < 0 || count > MAX_VALUE_BYTES) {
            throw InvalidGgufException("Array value too large ($count elements)")
        }
        budget.consumeElements(count)
        if (elemType !in TYPE_UINT8..TYPE_FLOAT64) {
            throw InvalidGgufException("Unknown array element type: $elemType")
        }
        return elemType to count
    }

    /** Array skipping: element sizes per GGUF type; nested arrays recurse with depth cap. */
    private fun skipArray(stream: InputStream, header: Pair<Int, Long>, budget: MetadataBudget, depth: Int = 0) {
        if (depth > 8) throw InvalidGgufException("GGUF array nesting too deep")
        val elemType = header.first
        val count = header.second
        when (elemType) {
            TYPE_UINT8, TYPE_INT8, TYPE_BOOL -> skip(stream, count, budget)
            TYPE_UINT16, TYPE_INT16 -> skip(stream, count * 2, budget)
            TYPE_UINT32, TYPE_INT32, TYPE_FLOAT32 -> skip(stream, count * 4, budget)
            TYPE_UINT64, TYPE_INT64, TYPE_FLOAT64 -> skip(stream, count * 8, budget)
            TYPE_STRING -> repeat(count.toInt()) { skipStringValue(stream, budget) }
            TYPE_ARRAY -> repeat(count.toInt()) {
                skipArray(stream, readArrayHeader(stream, budget), budget, depth + 1)
            }
            else -> throw InvalidGgufException("Unknown array element type: $elemType")
        }
    }

    private fun readU32Le(stream: InputStream): Long {
        val b = ByteArray(4)
        if (!readFully(stream, b)) throw EOFException("Truncated GGUF header")
        return (b[0].toLong() and 0xFF) or
            ((b[1].toLong() and 0xFF) shl 8) or
            ((b[2].toLong() and 0xFF) shl 16) or
            ((b[3].toLong() and 0xFF) shl 24)
    }

    private fun readU64Le(stream: InputStream): Long {
        val b = ByteArray(8)
        if (!readFully(stream, b)) throw EOFException("Truncated GGUF metadata")
        var result = 0L
        for (i in 7 downTo 0) {
            result = (result shl 8) or (b[i].toLong() and 0xFF)
        }
        return result
    }

    private fun skip(stream: InputStream, count: Long, budget: MetadataBudget) {
        budget.consumeBytes(count)
        var remaining = count
        val buffer = ByteArray(64 * 1024)
        while (remaining > 0) {
            val chunk = minOf(remaining, buffer.size.toLong()).toInt()
            val n = stream.read(buffer, 0, chunk)
            if (n < 0) throw EOFException("Truncated GGUF metadata")
            remaining -= n
        }
    }

    private fun readFully(stream: InputStream, buffer: ByteArray): Boolean {
        var off = 0
        while (off < buffer.size) {
            val n = stream.read(buffer, off, buffer.size - off)
            if (n < 0) return false
            off += n
        }
        return true
    }
}
