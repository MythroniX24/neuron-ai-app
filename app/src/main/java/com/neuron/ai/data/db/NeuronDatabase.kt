package com.neuron.ai.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ConversationEntity::class,
        MessageEntity::class,
        TaskEntity::class,
        MemoryEntryEntity::class,
        ScheduledTaskEntity::class,
        RagDocumentEntity::class,
        RagChunkEntity::class,
        McpServerEntity::class,
        FlashcardDeckEntity::class,
        FlashcardEntity::class,
        WatchdogEntity::class,
        CapturedNotificationEntity::class,
        QuizSessionEntity::class
    ],
    version = 10,
    exportSchema = false
)
abstract class NeuronDatabase : RoomDatabase() {

    abstract fun conversationDao(): ConversationDao
    abstract fun taskDao(): TaskDao
    abstract fun memoryDao(): MemoryDao
    abstract fun scheduledTaskDao(): ScheduledTaskDao
    abstract fun ragDao(): RagDao
    abstract fun mcpDao(): McpDao
    abstract fun flashcardDao(): FlashcardDao
    abstract fun watchdogDao(): WatchdogDao
    abstract fun notificationLogDao(): NotificationLogDao
    abstract fun quizDao(): QuizDao

    companion object {
        @Volatile
        private var instance: NeuronDatabase? = null

        /** v1 → v2: pinned flag on conversations + new tasks table. */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE conversations ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS tasks (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "title TEXT NOT NULL, " +
                        "status TEXT NOT NULL, " +
                        "conversationId TEXT, " +
                        "activity TEXT, " +
                        "completedSteps INTEGER, " +
                        "totalSteps INTEGER, " +
                        "error TEXT, " +
                        "createdAtEpochMs INTEGER NOT NULL, " +
                        "updatedAtEpochMs INTEGER NOT NULL)"
                )
            }
        }

        /** v2 → v3: workspace binding + terminal capability on conversations. */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE conversations ADD COLUMN workspaceId TEXT DEFAULT NULL"
                )
                db.execSQL(
                    "ALTER TABLE conversations ADD COLUMN terminalEnabled INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        /**
         * v4 → v5: browser access becomes the default. Existing chats are
         * upgraded too — a chat persisted under the old OFF default showed the
         * composer toggle as OFF even though browsing was meant to be enabled.
         * Users can still switch it off per chat afterwards.
         */
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("UPDATE conversations SET browserEnabled = 1")
            }
        }

        /** v3 → v4: browser capability + memory table (Milestone 3). */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE conversations ADD COLUMN browserEnabled INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS memory (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "type TEXT NOT NULL, " +
                        "scopeId TEXT NOT NULL, " +
                        "key TEXT NOT NULL, " +
                        "value TEXT NOT NULL, " +
                        "createdAtEpochMs INTEGER NOT NULL, " +
                        "updatedAtEpochMs INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_memory_type_scopeId ON memory (type, scopeId)"
                )
            }
        }

        /** v5 → v6: scheduled tasks, RAG knowledge documents/chunks, and MCP servers. */
        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS scheduled_tasks (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "title TEXT NOT NULL, " +
                        "prompt TEXT NOT NULL, " +
                        "scheduleKind TEXT NOT NULL, " +
                        "intervalMinutes INTEGER NOT NULL, " +
                        "nextRunAtEpochMs INTEGER, " +
                        "lastRunAtEpochMs INTEGER, " +
                        "lastRunStatus TEXT NOT NULL, " +
                        "lastRunSummary TEXT, " +
                        "conversationId TEXT, " +
                        "providerId TEXT, " +
                        "modelId TEXT, " +
                        "enabled INTEGER NOT NULL, " +
                        "createdAtEpochMs INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS rag_documents (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "title TEXT NOT NULL, " +
                        "sourcePath TEXT NOT NULL, " +
                        "sourceType TEXT NOT NULL, " +
                        "mimeType TEXT NOT NULL, " +
                        "chunkCount INTEGER NOT NULL, " +
                        "charCount INTEGER NOT NULL, " +
                        "createdAtEpochMs INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS rag_chunks (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "documentId TEXT NOT NULL, " +
                        "chunkIndex INTEGER NOT NULL, " +
                        "title TEXT NOT NULL, " +
                        "content TEXT NOT NULL)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_rag_chunks_documentId ON rag_chunks (documentId)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS mcp_servers (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "name TEXT NOT NULL, " +
                        "transport TEXT NOT NULL, " +
                        "url TEXT NOT NULL, " +
                        "command TEXT NOT NULL, " +
                        "argsJson TEXT NOT NULL, " +
                        "headersJson TEXT NOT NULL, " +
                        "enabled INTEGER NOT NULL, " +
                        "toolsJson TEXT NOT NULL, " +
                        "lastError TEXT, " +
                        "lastSyncedAtEpochMs INTEGER, " +
                        "createdAtEpochMs INTEGER NOT NULL)"
                )
            }
        }

        /** v6 -> v7: flashcard decks/cards, live watchdogs, captured notification digest buffer. */
        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS flashcard_decks (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "title TEXT NOT NULL, " +
                        "topic TEXT NOT NULL, " +
                        "conversationId TEXT, " +
                        "createdAtEpochMs INTEGER NOT NULL, " +
                        "updatedAtEpochMs INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS flashcards (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "deckId TEXT NOT NULL, " +
                        "front TEXT NOT NULL, " +
                        "back TEXT NOT NULL, " +
                        "hint TEXT, " +
                        "tagsJson TEXT NOT NULL, " +
                        "easeFactor REAL NOT NULL, " +
                        "intervalDays INTEGER NOT NULL, " +
                        "repetitions INTEGER NOT NULL, " +
                        "nextReviewAtEpochMs INTEGER NOT NULL, " +
                        "lastReviewedAtEpochMs INTEGER)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_flashcards_deckId ON flashcards (deckId)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS watchdogs (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "title TEXT NOT NULL, " +
                        "targetUrl TEXT NOT NULL, " +
                        "mode TEXT NOT NULL, " +
                        "targetThreshold REAL, " +
                        "intervalMinutes INTEGER NOT NULL, " +
                        "enabled INTEGER NOT NULL, " +
                        "lastSnapshotHash TEXT, " +
                        "lastSnapshotText TEXT, " +
                        "lastCheckedAtEpochMs INTEGER, " +
                        "lastChangedAtEpochMs INTEGER, " +
                        "lastDiffSummary TEXT, " +
                        "createdAtEpochMs INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS captured_notifications (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "packageName TEXT NOT NULL, " +
                        "appName TEXT NOT NULL, " +
                        "title TEXT NOT NULL, " +
                        "text TEXT NOT NULL, " +
                        "category TEXT NOT NULL, " +
                        "postedAtEpochMs INTEGER NOT NULL)"
                )
            }
        }

        /** v7 -> v8: interactive quiz & mock test arena sessions (#14). */
        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS quiz_sessions (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "title TEXT NOT NULL, " +
                        "topic TEXT NOT NULL, " +
                        "specJson TEXT NOT NULL, " +
                        "bestScorePercent REAL, " +
                        "attemptsCount INTEGER NOT NULL, " +
                        "lastAttemptAtEpochMs INTEGER, " +
                        "createdAtEpochMs INTEGER NOT NULL)"
                )
            }
        }

        /** v8 -> v9: per-conversation outside-workspace access & permission policy. */
        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE conversations ADD COLUMN allowOutsideWorkspace INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE conversations ADD COLUMN askPermissionOutsideWorkspace INTEGER NOT NULL DEFAULT 1"
                )
            }
        }

        /** v9 -> v10: advanced AI scheduled worker cadence, constraints, run counts & logs. */
        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE scheduled_tasks ADD COLUMN dailyTimeHhMm TEXT")
                db.execSQL("ALTER TABLE scheduled_tasks ADD COLUMN delaySeconds INTEGER")
                db.execSQL("ALTER TABLE scheduled_tasks ADD COLUMN runCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE scheduled_tasks ADD COLUMN maxRuns INTEGER")
                db.execSQL("ALTER TABLE scheduled_tasks ADD COLUMN notifyOnComplete INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE scheduled_tasks ADD COLUMN requireNetwork INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE scheduled_tasks ADD COLUMN requireCharging INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE scheduled_tasks ADD COLUMN lastDurationMs INTEGER")
                db.execSQL("ALTER TABLE scheduled_tasks ADD COLUMN lastToolsUsedJson TEXT")
                db.execSQL("ALTER TABLE scheduled_tasks ADD COLUMN recentLogsJson TEXT")
            }
        }

        fun get(context: Context): NeuronDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    NeuronDatabase::class.java,
                    "neuron.db"
                )
                    .addMigrations(
                        MIGRATION_1_2,
                        MIGRATION_2_3,
                        MIGRATION_3_4,
                        MIGRATION_4_5,
                        MIGRATION_5_6,
                        MIGRATION_6_7,
                        MIGRATION_7_8,
                        MIGRATION_8_9,
                        MIGRATION_9_10
                    )
                    .build()
                    .also { instance = it }
            }
    }
}
