package com.neuron.ai.data.db

import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.FtsOptions
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "conversations",
    indices = [Index("projectId")]
)
data class ConversationEntity(
    @PrimaryKey val id: String,
    val title: String,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val providerId: String?,
    val modelId: String?,
    /** Pinned chats float to the top of every list. */
    val pinned: Boolean = false,
    /** Workspace attached to this conversation (null = none). */
    val workspaceId: String? = null,
    /** Per-conversation Terminal capability (AI terminal access), default OFF. */
    val terminalEnabled: Boolean = false,
    /** Per-conversation AI Browser capability, default ON. */
    val browserEnabled: Boolean = true,
    /** Whether AI may access files outside an attached workspace root. */
    val allowOutsideWorkspace: Boolean = false,
    /** Whether AI must prompt before touching files outside workspace root. */
    val askPermissionOutsideWorkspace: Boolean = true,
    /** Project this conversation belongs to (null = non-project chat). */
    val projectId: String? = null
)

@Entity(tableName = "projects")
data class ProjectEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String = "",
    val knowledgePrompt: String = "",
    val knowledgeFilesJson: String = "[]",
    val workspaceId: String? = null,
    val colorHex: Long = 0xFF2563EBL,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long
)

@Entity(
    tableName = "messages",
    indices = [Index("conversationId")]
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val role: String,
    val content: String,
    val createdAtEpochMs: Long,
    /** JSON-encoded list of attachments; decoded via kotlinx-serialization. */
    val attachmentsJson: String,
    /** JSON-encoded MessageMetadata, or null. */
    val metadataJson: String?
)

/**
 * Persisted task rows so running/finished work survives process death.
 * Status is stored by enum name; unknown names decode to FAILED.
 */
@Entity(tableName = "tasks")
data class TaskEntity(
    @PrimaryKey val id: String,
    val title: String,
    val status: String,
    val conversationId: String?,
    val activity: String?,
    val completedSteps: Int?,
    val totalSteps: Int?,
    val error: String?,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long
)

/**
 * Persisted memory entries (Milestone 3). Secret-filtered at write time;
 * PROJECT entries are scoped per workspace, CONVERSATION per chat — no
 * cross-scope leakage. Values are user-inspectable and deletable.
 */
@Entity(tableName = "memory", indices = [Index("type", "scopeId")])
data class MemoryEntryEntity(
    @PrimaryKey val id: String,
    val type: String,
    val scopeId: String,
    val key: String,
    val value: String,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long
)

@Entity(tableName = "scheduled_tasks")
data class ScheduledTaskEntity(
    @PrimaryKey val id: String,
    val title: String,
    val prompt: String,
    val scheduleKind: String,
    val intervalMinutes: Long,
    val nextRunAtEpochMs: Long?,
    val lastRunAtEpochMs: Long?,
    val lastRunStatus: String,
    val lastRunSummary: String?,
    val conversationId: String?,
    val providerId: String?,
    val modelId: String?,
    val enabled: Boolean,
    val createdAtEpochMs: Long,
    val dailyTimeHhMm: String? = null,
    val delaySeconds: Long? = null,
    val runCount: Int = 0,
    val maxRuns: Int? = null,
    val notifyOnComplete: Boolean = true,
    val requireNetwork: Boolean = true,
    val requireCharging: Boolean = false,
    val lastDurationMs: Long? = null,
    val lastToolsUsedJson: String? = null,
    val recentLogsJson: String? = null
)

@Entity(tableName = "rag_documents")
data class RagDocumentEntity(
    @PrimaryKey val id: String,
    val title: String,
    val sourcePath: String,
    val sourceType: String,
    val mimeType: String,
    val chunkCount: Int,
    val charCount: Int,
    val createdAtEpochMs: Long
)

@Entity(tableName = "rag_chunks", indices = [Index("documentId")])
data class RagChunkEntity(
    @PrimaryKey val id: String,
    val documentId: String,
    val chunkIndex: Int,
    val title: String,
    val content: String
)

@Entity(tableName = "mcp_servers")
data class McpServerEntity(
    @PrimaryKey val id: String,
    val name: String,
    val transport: String,
    val url: String,
    val command: String,
    val argsJson: String,
    val headersJson: String,
    val enabled: Boolean,
    val toolsJson: String,
    val lastError: String?,
    val lastSyncedAtEpochMs: Long?,
    val createdAtEpochMs: Long
)

@Entity(tableName = "flashcard_decks")
data class FlashcardDeckEntity(
    @PrimaryKey val id: String,
    val title: String,
    val topic: String,
    val conversationId: String?,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long
)

@Entity(
    tableName = "flashcards",
    indices = [Index("deckId")]
)
data class FlashcardEntity(
    @PrimaryKey val id: String,
    val deckId: String,
    val front: String,
    val back: String,
    val hint: String?,
    val tagsJson: String,
    val easeFactor: Double,
    val intervalDays: Int,
    val repetitions: Int,
    val nextReviewAtEpochMs: Long,
    val lastReviewedAtEpochMs: Long?
)

@Entity(tableName = "watchdogs")
data class WatchdogEntity(
    @PrimaryKey val id: String,
    val title: String,
    val targetUrl: String,
    val mode: String,
    val targetThreshold: Double?,
    val intervalMinutes: Int,
    val enabled: Boolean,
    val lastSnapshotHash: String?,
    val lastSnapshotText: String?,
    val lastCheckedAtEpochMs: Long?,
    val lastChangedAtEpochMs: Long?,
    val lastDiffSummary: String?,
    val createdAtEpochMs: Long
)

@Entity(tableName = "captured_notifications")
data class CapturedNotificationEntity(
    @PrimaryKey val id: String,
    val packageName: String,
    val appName: String,
    val title: String,
    val text: String,
    val category: String,
    val postedAtEpochMs: Long
)

@Entity(tableName = "quiz_sessions")
data class QuizSessionEntity(
    @PrimaryKey val id: String,
    val title: String,
    val topic: String,
    val specJson: String,
    val bestScorePercent: Double?,
    val attemptsCount: Int,
    val lastAttemptAtEpochMs: Long?,
    val createdAtEpochMs: Long
)

@Fts4(contentEntity = MessageEntity::class, tokenizer = FtsOptions.TOKENIZER_UNICODE61)
@Entity(tableName = "messages_fts")
data class MessageFtsEntity(
    val content: String
)

@Entity(
    tableName = "compaction_checkpoints",
    indices = [Index("conversationId")]
)
data class CompactionCheckpointEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val startIdx: Int,
    val endIdx: Int,
    val segmentHash: String,
    val stateJson: String,
    val createdAtEpochMs: Long
)

@Entity(
    tableName = "semantic_vectors",
    indices = [Index(value = ["ownerType", "scopeKey"])]
)
data class SemanticVectorEntity(
    @PrimaryKey val id: String,
    val ownerType: String,
    val ownerId: String,
    val scopeKey: String,
    val contentHash: String,
    val vectorBlob: ByteArray,
    val updatedAtEpochMs: Long
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SemanticVectorEntity) return false
        return id == other.id && contentHash == other.contentHash && vectorBlob.contentEquals(other.vectorBlob)
    }

    override fun hashCode(): Int = id.hashCode() * 31 + contentHash.hashCode()
}
