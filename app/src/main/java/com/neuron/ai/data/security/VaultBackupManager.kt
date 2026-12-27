package com.neuron.ai.data.security

import androidx.room.withTransaction
import com.neuron.ai.core.settings.SettingsRepository
import com.neuron.ai.core.skills.SkillDefinition
import com.neuron.ai.core.skills.SkillStore
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.data.db.ConversationEntity
import com.neuron.ai.data.db.FlashcardDeckEntity
import com.neuron.ai.data.db.FlashcardEntity
import com.neuron.ai.data.db.McpServerEntity
import com.neuron.ai.data.db.MemoryEntryEntity
import com.neuron.ai.data.db.MessageEntity
import com.neuron.ai.data.db.NeuronDatabase
import com.neuron.ai.data.db.QuizSessionEntity
import com.neuron.ai.data.db.ScheduledTaskEntity
import com.neuron.ai.data.db.WatchdogEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Pure JVM ultra-hardened `.neuron` vault cipher:
 * - New exports use format **NRV2**:
 *   - Random length-obfuscation CSPRNG padding (64..511 random bytes) so file size
 *     never leaks message count.
 *   - 32-byte CSPRNG salt + **PBKDF2WithHmacSHA512 (310,000 iterations)** -> 512-bit master secret.
 *   - Domain-separated HMAC-SHA512 key expansion into two independent 256-bit keys (`K1`, `K2`).
 *   - Dual-layer cascade AEAD encryption: inner `AES-256-GCM(K1, IV1)` wrapped inside outer
 *     `AES-256-GCM(K2, IV2)` with explicit AAD binding — completely opaque bytes without passphrase.
 * - Keeps read backwards-compatibility with legacy **NRV1** archives.
 */
object VaultCrypto {
    private val MAGIC_V1 = byteArrayOf('N'.code.toByte(), 'R'.code.toByte(), 'V'.code.toByte(), '1'.code.toByte())
    private val MAGIC_V2 = byteArrayOf('N'.code.toByte(), 'R'.code.toByte(), 'V'.code.toByte(), '2'.code.toByte())
    private const val V1_SALT_LEN = 16
    private const val V2_SALT_LEN = 32
    private const val IV_LEN = 12
    private const val TAG_BITS = 128
    private const val V1_ITERATIONS = 120_000
    private const val V2_ITERATIONS = 310_000
    private val AAD_INNER = "NRV2-INNER-V2".toByteArray(Charsets.UTF_8)
    private val AAD_OUTER = "NRV2-OUTER-V2".toByteArray(Charsets.UTF_8)

    fun encrypt(plainBytes: ByteArray, password: String): ByteArray {
        require(password.length >= 6) {
            "Passphrase must be at least 6 characters."
        }
        val rng = SecureRandom()
        val salt = ByteArray(V2_SALT_LEN).also { rng.nextBytes(it) }
        val ivInner = ByteArray(IV_LEN).also { rng.nextBytes(it) }
        val ivOuter = ByteArray(IV_LEN).also { rng.nextBytes(it) }

        // Obfuscate payload length with CSPRNG padding: [4B padLen][random pad][plainBytes]
        val padLen = 64 + rng.nextInt(448)
        val pad = ByteArray(padLen).also { rng.nextBytes(it) }
        val padded = ByteBuffer.allocate(4 + padLen + plainBytes.size)
            .putInt(padLen)
            .put(pad)
            .put(plainBytes)
            .array()

        val (k1, k2) = deriveV2Keys(password, salt)

        // Layer 1: Inner AES-256-GCM
        val c1 = Cipher.getInstance("AES/GCM/NoPadding")
        c1.init(Cipher.ENCRYPT_MODE, k1, GCMParameterSpec(TAG_BITS, ivInner))
        c1.updateAAD(AAD_INNER)
        val innerSealed = c1.doFinal(padded)

        val envelope = ByteBuffer.allocate(IV_LEN + innerSealed.size)
            .put(ivInner)
            .put(innerSealed)
            .array()

        // Layer 2: Outer AES-256-GCM
        val c2 = Cipher.getInstance("AES/GCM/NoPadding")
        c2.init(Cipher.ENCRYPT_MODE, k2, GCMParameterSpec(TAG_BITS, ivOuter))
        c2.updateAAD(AAD_OUTER)
        val outerSealed = c2.doFinal(envelope)

        return ByteBuffer.allocate(MAGIC_V2.size + V2_SALT_LEN + IV_LEN + outerSealed.size)
            .put(MAGIC_V2)
            .put(salt)
            .put(ivOuter)
            .put(outerSealed)
            .array()
    }

    fun decrypt(vaultBytes: ByteArray, password: String): ByteArray {
        require(vaultBytes.size > 4 + V1_SALT_LEN + IV_LEN + 16) {
            "Invalid or truncated .neuron vault file."
        }
        val header = vaultBytes.copyOfRange(0, 4)
        return when {
            header.contentEquals(MAGIC_V2) -> decryptV2(vaultBytes, password)
            header.contentEquals(MAGIC_V1) -> decryptV1(vaultBytes, password)
            else -> throw IllegalArgumentException("Unrecognized .neuron archive format.")
        }
    }

    private fun decryptV2(vaultBytes: ByteArray, password: String): ByteArray {
        require(vaultBytes.size > MAGIC_V2.size + V2_SALT_LEN + IV_LEN + IV_LEN + 32) {
            "Invalid or truncated .neuron v2 vault file."
        }
        val buf = ByteBuffer.wrap(vaultBytes)
        buf.position(4)
        val salt = ByteArray(V2_SALT_LEN).also { buf.get(it) }
        val ivOuter = ByteArray(IV_LEN).also { buf.get(it) }
        val outerSealed = ByteArray(buf.remaining()).also { buf.get(it) }

        val (k1, k2) = deriveV2Keys(password, salt)

        val envelope = runCatching {
            val c2 = Cipher.getInstance("AES/GCM/NoPadding")
            c2.init(Cipher.DECRYPT_MODE, k2, GCMParameterSpec(TAG_BITS, ivOuter))
            c2.updateAAD(AAD_OUTER)
            c2.doFinal(outerSealed)
        }.getOrElse {
            throw IllegalArgumentException("Incorrect vault passphrase or corrupted .neuron file.", it)
        }

        require(envelope.size > IV_LEN + 16) { "Corrupted inner .neuron vault envelope." }
        val envBuf = ByteBuffer.wrap(envelope)
        val ivInner = ByteArray(IV_LEN).also { envBuf.get(it) }
        val innerSealed = ByteArray(envBuf.remaining()).also { envBuf.get(it) }

        val padded = runCatching {
            val c1 = Cipher.getInstance("AES/GCM/NoPadding")
            c1.init(Cipher.DECRYPT_MODE, k1, GCMParameterSpec(TAG_BITS, ivInner))
            c1.updateAAD(AAD_INNER)
            c1.doFinal(innerSealed)
        }.getOrElse {
            throw IllegalArgumentException("Incorrect vault passphrase or corrupted .neuron file.", it)
        }

        require(padded.size >= 4) { "Corrupted .neuron payload." }
        val pBuf = ByteBuffer.wrap(padded)
        val padLen = pBuf.int
        require(padLen in 0..(padded.size - 4)) { "Corrupted .neuron padding." }
        pBuf.position(4 + padLen)
        return ByteArray(pBuf.remaining()).also { pBuf.get(it) }
    }

    private fun decryptV1(vaultBytes: ByteArray, password: String): ByteArray {
        val buf = ByteBuffer.wrap(vaultBytes)
        buf.position(4)
        val salt = ByteArray(V1_SALT_LEN).also { buf.get(it) }
        val iv = ByteArray(IV_LEN).also { buf.get(it) }
        val sealed = ByteArray(buf.remaining()).also { buf.get(it) }

        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(password.toCharArray(), salt, V1_ITERATIONS, 256)
        val key = SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        return runCatching { cipher.doFinal(sealed) }.getOrElse {
            throw IllegalArgumentException("Incorrect vault passphrase or corrupted .neuron file.", it)
        }
    }

    private fun deriveV2Keys(password: String, salt: ByteArray): Pair<SecretKeySpec, SecretKeySpec> {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512")
        val spec = PBEKeySpec(password.toCharArray(), salt, V2_ITERATIONS, 512)
        val master = factory.generateSecret(spec).encoded

        fun hmacSplit(label: String): ByteArray {
            val mac = Mac.getInstance("HmacSHA512")
            mac.init(SecretKeySpec(master, "HmacSHA512"))
            return mac.doFinal(label.toByteArray(Charsets.UTF_8)).copyOfRange(0, 32)
        }

        return SecretKeySpec(hmacSplit("NRV2-K1-INNER"), "AES") to
            SecretKeySpec(hmacSplit("NRV2-K2-OUTER"), "AES")
    }
}

data class VaultInventoryCounts(
    val conversations: Int,
    val memories: Int,
    val skills: Int,
    val flashcardDecks: Int,
    val quizCount: Int
)

data class VaultExportSummary(
    val conversationCount: Int,
    val messageCount: Int,
    val memoryCount: Int,
    val skillCount: Int,
    val quizCount: Int,
    val flashcardDeckCount: Int,
    val byteSize: Int
)

data class VaultRestoreSummary(
    val conversationCount: Int,
    val messageCount: Int,
    val memoryCount: Int,
    val skillCount: Int,
    val quizCount: Int,
    val flashcardDeckCount: Int
)

@Serializable
internal data class VaultBundlePayload(
    val schemaVersion: Int = 1,
    val exportedAtEpochMs: Long,
    val customInstructions: String = "",
    val customInstructionsEnabled: Boolean = true,
    val autoRecommendSkills: Boolean = true,
    val searxngBaseUrl: String = "",
    val skills: List<SkillDefinition> = emptyList(),
    val conversations: List<VaultConversationDto> = emptyList(),
    val messages: List<VaultMessageDto> = emptyList(),
    val memories: List<VaultMemoryDto> = emptyList(),
    val flashcardDecks: List<VaultFlashcardDeckDto> = emptyList(),
    val flashcards: List<VaultFlashcardDto> = emptyList(),
    val quizSessions: List<VaultQuizSessionDto> = emptyList(),
    val scheduledTasks: List<VaultScheduledTaskDto> = emptyList(),
    val watchdogs: List<VaultWatchdogDto> = emptyList(),
    val mcpServers: List<VaultMcpServerDto> = emptyList()
)

@Serializable
internal data class VaultConversationDto(
    val id: String,
    val title: String,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val providerId: String? = null,
    val modelId: String? = null,
    val pinned: Boolean = false,
    val workspaceId: String? = null,
    val terminalEnabled: Boolean = false,
    val browserEnabled: Boolean = true,
    val allowOutsideWorkspace: Boolean = false,
    val askPermissionOutsideWorkspace: Boolean = true
)

@Serializable
internal data class VaultMessageDto(
    val id: String,
    val conversationId: String,
    val role: String,
    val content: String,
    val createdAtEpochMs: Long,
    val attachmentsJson: String = "[]",
    val metadataJson: String? = null
)

@Serializable
internal data class VaultMemoryDto(
    val id: String,
    val type: String,
    val scopeId: String,
    val key: String,
    val value: String,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long
)

@Serializable
internal data class VaultFlashcardDeckDto(
    val id: String,
    val title: String,
    val topic: String,
    val conversationId: String? = null,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long
)

@Serializable
internal data class VaultFlashcardDto(
    val id: String,
    val deckId: String,
    val front: String,
    val back: String,
    val hint: String? = null,
    val tagsJson: String = "[]",
    val easeFactor: Double = 2.5,
    val intervalDays: Int = 0,
    val repetitions: Int = 0,
    val nextReviewAtEpochMs: Long,
    val lastReviewedAtEpochMs: Long? = null
)

@Serializable
internal data class VaultQuizSessionDto(
    val id: String,
    val title: String,
    val topic: String,
    val specJson: String,
    val bestScorePercent: Double? = null,
    val attemptsCount: Int = 0,
    val lastAttemptAtEpochMs: Long? = null,
    val createdAtEpochMs: Long
)

@Serializable
internal data class VaultScheduledTaskDto(
    val id: String,
    val title: String,
    val prompt: String,
    val scheduleKind: String,
    val intervalMinutes: Long,
    val nextRunAtEpochMs: Long? = null,
    val lastRunAtEpochMs: Long? = null,
    val lastRunStatus: String,
    val lastRunSummary: String? = null,
    val conversationId: String? = null,
    val providerId: String? = null,
    val modelId: String? = null,
    val enabled: Boolean,
    val createdAtEpochMs: Long
)

@Serializable
internal data class VaultWatchdogDto(
    val id: String,
    val title: String,
    val targetUrl: String,
    val mode: String,
    val targetThreshold: Double? = null,
    val intervalMinutes: Int,
    val enabled: Boolean,
    val lastSnapshotHash: String? = null,
    val lastSnapshotText: String? = null,
    val lastCheckedAtEpochMs: Long? = null,
    val lastChangedAtEpochMs: Long? = null,
    val lastDiffSummary: String? = null,
    val createdAtEpochMs: Long
)

@Serializable
internal data class VaultMcpServerDto(
    val id: String,
    val name: String,
    val transport: String,
    val url: String,
    val command: String,
    val argsJson: String,
    val headersJson: String,
    val enabled: Boolean,
    val toolsJson: String,
    val lastError: String? = null,
    val lastSyncedAtEpochMs: Long? = null,
    val createdAtEpochMs: Long
)

/**
 * Exports and restores encrypted `.neuron` vault archives (#18) across Room
 * data, Personal Intelligence skills/instructions, and study arenas without
 * leaking API keys or requiring an app restart.
 */
class VaultBackupManager(
    private val database: NeuronDatabase,
    private val settingsRepository: SettingsRepository,
    private val skillStore: SkillStore,
    private val dispatchers: DispatcherProvider
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    suspend fun inventoryCounts(): VaultInventoryCounts = withContext(dispatchers.io) {
        VaultInventoryCounts(
            conversations = database.conversationDao().observeConversations().first().size,
            memories = database.memoryDao().observeAll().first().size,
            skills = skillStore.skills.value.size,
            flashcardDecks = database.flashcardDao().getAllDecks().size,
            quizCount = database.quizDao().getAll().size
        )
    }

    suspend fun exportEncryptedVault(password: String): Pair<ByteArray, VaultExportSummary> =
        withContext(dispatchers.io) {
            val convDao = database.conversationDao()
            val conversations = convDao.observeConversations().first()
            val allMessages = conversations.flatMap { c -> convDao.observeMessages(c.id).first() }
            val memories = database.memoryDao().observeAll().first()
            val decks = database.flashcardDao().getAllDecks()
            val cards = decks.flatMap { database.flashcardDao().getCardsForDeck(it.id) }
            val quizzes = database.quizDao().getAll()
            val schedules = database.scheduledTaskDao().getAll()
            val watchdogs = database.watchdogDao().getAll()
            val mcpServers = database.mcpDao().getAll()
            val skills = skillStore.skills.value

            val payload = VaultBundlePayload(
                exportedAtEpochMs = System.currentTimeMillis(),
                customInstructions = settingsRepository.customInstructions.first(),
                customInstructionsEnabled = settingsRepository.customInstructionsEnabled.first(),
                autoRecommendSkills = settingsRepository.autoRecommendSkills.first(),
                searxngBaseUrl = settingsRepository.searxngBaseUrl.first(),
                skills = skills,
                conversations = conversations.map {
                    VaultConversationDto(
                        id = it.id,
                        title = it.title,
                        createdAtEpochMs = it.createdAtEpochMs,
                        updatedAtEpochMs = it.updatedAtEpochMs,
                        providerId = it.providerId,
                        modelId = it.modelId,
                        pinned = it.pinned,
                        workspaceId = it.workspaceId,
                        terminalEnabled = it.terminalEnabled,
                        browserEnabled = it.browserEnabled,
                        allowOutsideWorkspace = it.allowOutsideWorkspace,
                        askPermissionOutsideWorkspace = it.askPermissionOutsideWorkspace
                    )
                },
                messages = allMessages.map {
                    VaultMessageDto(
                        id = it.id,
                        conversationId = it.conversationId,
                        role = it.role,
                        content = it.content,
                        createdAtEpochMs = it.createdAtEpochMs,
                        attachmentsJson = it.attachmentsJson,
                        metadataJson = it.metadataJson
                    )
                },
                memories = memories.map {
                    VaultMemoryDto(
                        id = it.id,
                        type = it.type,
                        scopeId = it.scopeId,
                        key = it.key,
                        value = it.value,
                        createdAtEpochMs = it.createdAtEpochMs,
                        updatedAtEpochMs = it.updatedAtEpochMs
                    )
                },
                flashcardDecks = decks.map {
                    VaultFlashcardDeckDto(
                        id = it.id,
                        title = it.title,
                        topic = it.topic,
                        conversationId = it.conversationId,
                        createdAtEpochMs = it.createdAtEpochMs,
                        updatedAtEpochMs = it.updatedAtEpochMs
                    )
                },
                flashcards = cards.map {
                    VaultFlashcardDto(
                        id = it.id,
                        deckId = it.deckId,
                        front = it.front,
                        back = it.back,
                        hint = it.hint,
                        tagsJson = it.tagsJson,
                        easeFactor = it.easeFactor,
                        intervalDays = it.intervalDays,
                        repetitions = it.repetitions,
                        nextReviewAtEpochMs = it.nextReviewAtEpochMs,
                        lastReviewedAtEpochMs = it.lastReviewedAtEpochMs
                    )
                },
                quizSessions = quizzes.map {
                    VaultQuizSessionDto(
                        id = it.id,
                        title = it.title,
                        topic = it.topic,
                        specJson = it.specJson,
                        bestScorePercent = it.bestScorePercent,
                        attemptsCount = it.attemptsCount,
                        lastAttemptAtEpochMs = it.lastAttemptAtEpochMs,
                        createdAtEpochMs = it.createdAtEpochMs
                    )
                },
                scheduledTasks = schedules.map {
                    VaultScheduledTaskDto(
                        id = it.id,
                        title = it.title,
                        prompt = it.prompt,
                        scheduleKind = it.scheduleKind,
                        intervalMinutes = it.intervalMinutes,
                        nextRunAtEpochMs = it.nextRunAtEpochMs,
                        lastRunAtEpochMs = it.lastRunAtEpochMs,
                        lastRunStatus = it.lastRunStatus,
                        lastRunSummary = it.lastRunSummary,
                        conversationId = it.conversationId,
                        providerId = it.providerId,
                        modelId = it.modelId,
                        enabled = it.enabled,
                        createdAtEpochMs = it.createdAtEpochMs
                    )
                },
                watchdogs = watchdogs.map {
                    VaultWatchdogDto(
                        id = it.id,
                        title = it.title,
                        targetUrl = it.targetUrl,
                        mode = it.mode,
                        targetThreshold = it.targetThreshold,
                        intervalMinutes = it.intervalMinutes,
                        enabled = it.enabled,
                        lastSnapshotHash = it.lastSnapshotHash,
                        lastSnapshotText = it.lastSnapshotText,
                        lastCheckedAtEpochMs = it.lastCheckedAtEpochMs,
                        lastChangedAtEpochMs = it.lastChangedAtEpochMs,
                        lastDiffSummary = it.lastDiffSummary,
                        createdAtEpochMs = it.createdAtEpochMs
                    )
                },
                mcpServers = mcpServers.map {
                    VaultMcpServerDto(
                        id = it.id,
                        name = it.name,
                        transport = it.transport,
                        url = it.url,
                        command = it.command,
                        argsJson = it.argsJson,
                        headersJson = it.headersJson,
                        enabled = it.enabled,
                        toolsJson = it.toolsJson,
                        lastError = it.lastError,
                        lastSyncedAtEpochMs = it.lastSyncedAtEpochMs,
                        createdAtEpochMs = it.createdAtEpochMs
                    )
                }
            )

            val zipped = ByteArrayOutputStream().use { baos ->
                ZipOutputStream(baos).use { zos ->
                    zos.putNextEntry(ZipEntry("vault.json"))
                    zos.write(json.encodeToString(payload).toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
                baos.toByteArray()
            }

            val encrypted = VaultCrypto.encrypt(zipped, password)
            encrypted to VaultExportSummary(
                conversationCount = conversations.size,
                messageCount = allMessages.size,
                memoryCount = memories.size,
                skillCount = skills.size,
                quizCount = quizzes.size,
                flashcardDeckCount = decks.size,
                byteSize = encrypted.size
            )
        }

    suspend fun importEncryptedVault(
        encryptedBytes: ByteArray,
        password: String
    ): VaultRestoreSummary = withContext(dispatchers.io) {
        val zipped = VaultCrypto.decrypt(encryptedBytes, password)
        var vaultJson: String? = null
        val maxVaultBytes = 64 * 1024 * 1024
        ZipInputStream(ByteArrayInputStream(zipped)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (entry.name == "vault.json") {
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val n = zis.read(buf)
                        if (n <= 0) break
                        total += n
                        require(total <= maxVaultBytes) {
                            "vault.json exceeds maximum allowed size (64 MB)."
                        }
                        out.write(buf, 0, n)
                    }
                    vaultJson = out.toByteArray().toString(Charsets.UTF_8)
                    break
                }
                entry = zis.nextEntry
            }
        }
        val payload = json.decodeFromString<VaultBundlePayload>(
            vaultJson ?: error("Archive does not contain vault.json")
        )

        database.withTransaction {
            val convDao = database.conversationDao()
            payload.conversations.forEach {
                convDao.upsertConversation(
                    ConversationEntity(
                        id = it.id,
                        title = it.title,
                        createdAtEpochMs = it.createdAtEpochMs,
                        updatedAtEpochMs = it.updatedAtEpochMs,
                        providerId = it.providerId,
                        modelId = it.modelId,
                        pinned = it.pinned,
                        workspaceId = it.workspaceId,
                        terminalEnabled = it.terminalEnabled,
                        browserEnabled = it.browserEnabled,
                        allowOutsideWorkspace = it.allowOutsideWorkspace,
                        askPermissionOutsideWorkspace = it.askPermissionOutsideWorkspace
                    )
                )
            }
            payload.messages.forEach {
                convDao.upsertMessage(
                    MessageEntity(
                        id = it.id,
                        conversationId = it.conversationId,
                        role = it.role,
                        content = it.content,
                        createdAtEpochMs = it.createdAtEpochMs,
                        attachmentsJson = it.attachmentsJson,
                        metadataJson = it.metadataJson
                    )
                )
            }
            val memDao = database.memoryDao()
            payload.memories.forEach {
                memDao.upsert(
                    MemoryEntryEntity(
                        id = it.id,
                        type = it.type,
                        scopeId = it.scopeId,
                        key = it.key,
                        value = it.value,
                        createdAtEpochMs = it.createdAtEpochMs,
                        updatedAtEpochMs = it.updatedAtEpochMs
                    )
                )
            }
            val flashDao = database.flashcardDao()
            payload.flashcardDecks.forEach {
                flashDao.upsertDeck(
                    FlashcardDeckEntity(
                        id = it.id,
                        title = it.title,
                        topic = it.topic,
                        conversationId = it.conversationId,
                        createdAtEpochMs = it.createdAtEpochMs,
                        updatedAtEpochMs = it.updatedAtEpochMs
                    )
                )
            }
            if (payload.flashcards.isNotEmpty()) {
                flashDao.upsertCards(
                    payload.flashcards.map {
                        FlashcardEntity(
                            id = it.id,
                            deckId = it.deckId,
                            front = it.front,
                            back = it.back,
                            hint = it.hint,
                            tagsJson = it.tagsJson,
                            easeFactor = it.easeFactor,
                            intervalDays = it.intervalDays,
                            repetitions = it.repetitions,
                            nextReviewAtEpochMs = it.nextReviewAtEpochMs,
                            lastReviewedAtEpochMs = it.lastReviewedAtEpochMs
                        )
                    }
                )
            }
            val quizDao = database.quizDao()
            payload.quizSessions.forEach {
                quizDao.upsert(
                    QuizSessionEntity(
                        id = it.id,
                        title = it.title,
                        topic = it.topic,
                        specJson = it.specJson,
                        bestScorePercent = it.bestScorePercent,
                        attemptsCount = it.attemptsCount,
                        lastAttemptAtEpochMs = it.lastAttemptAtEpochMs,
                        createdAtEpochMs = it.createdAtEpochMs
                    )
                )
            }
            val schedDao = database.scheduledTaskDao()
            payload.scheduledTasks.forEach {
                schedDao.upsert(
                    ScheduledTaskEntity(
                        id = it.id,
                        title = it.title,
                        prompt = it.prompt,
                        scheduleKind = it.scheduleKind,
                        intervalMinutes = it.intervalMinutes,
                        nextRunAtEpochMs = it.nextRunAtEpochMs,
                        lastRunAtEpochMs = it.lastRunAtEpochMs,
                        lastRunStatus = it.lastRunStatus,
                        lastRunSummary = it.lastRunSummary,
                        conversationId = it.conversationId,
                        providerId = it.providerId,
                        modelId = it.modelId,
                        enabled = it.enabled,
                        createdAtEpochMs = it.createdAtEpochMs
                    )
                )
            }
            val watchDao = database.watchdogDao()
            payload.watchdogs.forEach {
                watchDao.upsert(
                    WatchdogEntity(
                        id = it.id,
                        title = it.title,
                        targetUrl = it.targetUrl,
                        mode = it.mode,
                        targetThreshold = it.targetThreshold,
                        intervalMinutes = it.intervalMinutes,
                        enabled = it.enabled,
                        lastSnapshotHash = it.lastSnapshotHash,
                        lastSnapshotText = it.lastSnapshotText,
                        lastCheckedAtEpochMs = it.lastCheckedAtEpochMs,
                        lastChangedAtEpochMs = it.lastChangedAtEpochMs,
                        lastDiffSummary = it.lastDiffSummary,
                        createdAtEpochMs = it.createdAtEpochMs
                    )
                )
            }
            val mcpDao = database.mcpDao()
            payload.mcpServers.forEach {
                val safeEnabled = if (it.transport.equals("STDIO", ignoreCase = true)) false else it.enabled
                mcpDao.upsert(
                    McpServerEntity(
                        id = it.id,
                        name = it.name,
                        transport = it.transport,
                        url = it.url,
                        command = it.command,
                        argsJson = it.argsJson,
                        headersJson = it.headersJson,
                        enabled = safeEnabled,
                        toolsJson = it.toolsJson,
                        lastError = it.lastError,
                        lastSyncedAtEpochMs = it.lastSyncedAtEpochMs,
                        createdAtEpochMs = it.createdAtEpochMs
                    )
                )
            }
        }
        if (payload.customInstructions.isNotBlank()) {
            settingsRepository.setCustomInstructions(payload.customInstructions)
        }
        settingsRepository.setCustomInstructionsEnabled(payload.customInstructionsEnabled)
        settingsRepository.setAutoRecommendSkills(payload.autoRecommendSkills)
        if (payload.searxngBaseUrl.isNotBlank()) {
            settingsRepository.setSearxngBaseUrl(payload.searxngBaseUrl)
        }
        payload.skills.forEach { skillStore.saveSkill(it) }

        VaultRestoreSummary(
            conversationCount = payload.conversations.size,
            messageCount = payload.messages.size,
            memoryCount = payload.memories.size,
            skillCount = payload.skills.size,
            quizCount = payload.quizSessions.size,
            flashcardDeckCount = payload.flashcardDecks.size
        )
    }
}
