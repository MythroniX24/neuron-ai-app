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
        QuizSessionEntity::class,
        ModelEntity::class,
        ModelEndpointEntity::class,
        ModelCapabilityEntity::class,
        CapabilityEvidenceEntity::class,
        ExternalBenchmarkEntity::class,
        BenchmarkRunEntity::class,
        BenchmarkResultEntity::class,
        ProviderHealthEntity::class,
        ModelHealthEntity::class,
        PerformanceMetricEntity::class,
        RoutingDecisionEntity::class,
        RoutingFeedbackEntity::class,
        RoutingPolicyEntity::class,
        RequestExecutionStateEntity::class,
        RecoveryEventEntity::class,
        MessageFtsEntity::class,
        CompactionCheckpointEntity::class,
        SemanticVectorEntity::class,
        ProjectEntity::class
    ],
    version = 13,
    exportSchema = false
)
abstract class NeuronDatabase : RoomDatabase() {

    abstract fun conversationDao(): ConversationDao
    abstract fun projectDao(): ProjectDao
    abstract fun taskDao(): TaskDao
    abstract fun memoryDao(): MemoryDao
    abstract fun scheduledTaskDao(): ScheduledTaskDao
    abstract fun ragDao(): RagDao
    abstract fun mcpDao(): McpDao
    abstract fun flashcardDao(): FlashcardDao
    abstract fun watchdogDao(): WatchdogDao
    abstract fun notificationLogDao(): NotificationLogDao
    abstract fun quizDao(): QuizDao
    abstract fun intelligenceDao(): IntelligenceDao
    abstract fun contextStorageDao(): ContextStorageDao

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

        /** v10 -> v11: Model Intelligence, Benchmark Lab, Health, Routing & Fault Recovery tables. */
        internal val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS models (" +
                        "canonicalId TEXT NOT NULL PRIMARY KEY, " +
                        "displayName TEXT NOT NULL, " +
                        "family TEXT NOT NULL, " +
                        "version TEXT, " +
                        "aliasesJson TEXT NOT NULL, " +
                        "isLocal INTEGER NOT NULL, " +
                        "isDeprecated INTEGER NOT NULL, " +
                        "discoveredAtEpochMs INTEGER NOT NULL, " +
                        "updatedAtEpochMs INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS model_endpoints (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "canonicalModelId TEXT NOT NULL, " +
                        "providerId TEXT NOT NULL, " +
                        "providerName TEXT NOT NULL, " +
                        "providerKind TEXT NOT NULL, " +
                        "baseUrl TEXT NOT NULL, " +
                        "remoteModelId TEXT NOT NULL, " +
                        "enabled INTEGER NOT NULL, " +
                        "isManual INTEGER NOT NULL, " +
                        "isAvailable INTEGER NOT NULL, " +
                        "privacyTier TEXT NOT NULL, " +
                        "pricingInputPer1M REAL, " +
                        "pricingOutputPer1M REAL, " +
                        "technicalJson TEXT NOT NULL, " +
                        "lastSyncedAtEpochMs INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_model_endpoints_canonicalModelId ON model_endpoints (canonicalModelId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_model_endpoints_providerId ON model_endpoints (providerId)")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS model_capabilities (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "canonicalModelId TEXT NOT NULL, " +
                        "category TEXT NOT NULL, " +
                        "score REAL, " +
                        "confidence REAL NOT NULL, " +
                        "evidenceSource TEXT NOT NULL, " +
                        "benchmarkName TEXT, " +
                        "benchmarkVersion TEXT, " +
                        "evaluationDateEpochMs INTEGER, " +
                        "sampleCount INTEGER NOT NULL, " +
                        "isEvaluatorEstimated INTEGER NOT NULL, " +
                        "updatedAtEpochMs INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_model_capabilities_canonicalModelId ON model_capabilities (canonicalModelId)")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS capability_evidence (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "canonicalModelId TEXT NOT NULL, " +
                        "category TEXT NOT NULL, " +
                        "evidenceSource TEXT NOT NULL, " +
                        "benchmarkName TEXT NOT NULL, " +
                        "rawScore REAL NOT NULL, " +
                        "normalizedScore REAL NOT NULL, " +
                        "confidence REAL NOT NULL, " +
                        "benchmarkVersion TEXT NOT NULL, " +
                        "isEvaluatorEstimated INTEGER NOT NULL, " +
                        "sampleCount INTEGER NOT NULL, " +
                        "recordedAtEpochMs INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_capability_evidence_canonicalModelId ON capability_evidence (canonicalModelId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_capability_evidence_category ON capability_evidence (category)")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS external_benchmarks (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "canonicalModelId TEXT NOT NULL, " +
                        "externalModelRef TEXT NOT NULL, " +
                        "sourceName TEXT NOT NULL, " +
                        "benchmarkName TEXT NOT NULL, " +
                        "category TEXT NOT NULL, " +
                        "rawScore REAL NOT NULL, " +
                        "rawScale TEXT NOT NULL, " +
                        "normalizedScore REAL NOT NULL, " +
                        "benchmarkVersion TEXT NOT NULL, " +
                        "fetchedAtEpochMs INTEGER NOT NULL, " +
                        "publishedAtEpochMs INTEGER, " +
                        "isStale INTEGER NOT NULL, " +
                        "hasConflict INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_external_benchmarks_canonicalModelId ON external_benchmarks (canonicalModelId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_external_benchmarks_sourceName ON external_benchmarks (sourceName)")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS benchmark_runs (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "title TEXT NOT NULL, " +
                        "categoriesJson TEXT NOT NULL, " +
                        "status TEXT NOT NULL, " +
                        "totalCases INTEGER NOT NULL, " +
                        "completedCases INTEGER NOT NULL, " +
                        "passedCases INTEGER NOT NULL, " +
                        "totalCostUsd REAL NOT NULL, " +
                        "budgetLimitUsd REAL, " +
                        "concurrencyLimit INTEGER NOT NULL, " +
                        "startedAtEpochMs INTEGER NOT NULL, " +
                        "finishedAtEpochMs INTEGER, " +
                        "errorSummary TEXT)"
                )

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS benchmark_results (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "runId TEXT NOT NULL, " +
                        "canonicalModelId TEXT NOT NULL, " +
                        "providerId TEXT NOT NULL, " +
                        "remoteModelId TEXT NOT NULL, " +
                        "category TEXT NOT NULL, " +
                        "testCaseId TEXT NOT NULL, " +
                        "evaluationMethod TEXT NOT NULL, " +
                        "isEvaluatorJudged INTEGER NOT NULL, " +
                        "passed INTEGER NOT NULL, " +
                        "normalizedScore REAL NOT NULL, " +
                        "latencyMs INTEGER NOT NULL, " +
                        "inputTokens INTEGER, " +
                        "outputTokens INTEGER, " +
                        "estimatedCostUsd REAL, " +
                        "details TEXT, " +
                        "timestampEpochMs INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_benchmark_results_runId ON benchmark_results (runId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_benchmark_results_canonicalModelId ON benchmark_results (canonicalModelId)")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS provider_health (" +
                        "providerId TEXT NOT NULL PRIMARY KEY, " +
                        "state TEXT NOT NULL, " +
                        "circuitState TEXT NOT NULL, " +
                        "avgLatencyMs REAL, " +
                        "avgTtftMs REAL, " +
                        "avgTokensPerSecond REAL, " +
                        "successRate REAL, " +
                        "errorRate REAL, " +
                        "timeoutRate REAL, " +
                        "consecutiveFailures INTEGER NOT NULL, " +
                        "rateLimitedUntilEpochMs INTEGER, " +
                        "cooldownUntilEpochMs INTEGER, " +
                        "lastSuccessEpochMs INTEGER, " +
                        "lastFailureEpochMs INTEGER, " +
                        "lastErrorSummary TEXT, " +
                        "authValid INTEGER NOT NULL, " +
                        "updatedAtEpochMs INTEGER NOT NULL)"
                )

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS model_health (" +
                        "targetKey TEXT NOT NULL PRIMARY KEY, " +
                        "providerId TEXT NOT NULL, " +
                        "modelId TEXT NOT NULL, " +
                        "state TEXT NOT NULL, " +
                        "circuitState TEXT NOT NULL, " +
                        "avgLatencyMs REAL, " +
                        "avgTtftMs REAL, " +
                        "avgTokensPerSecond REAL, " +
                        "successRate REAL, " +
                        "errorRate REAL, " +
                        "timeoutRate REAL, " +
                        "consecutiveFailures INTEGER NOT NULL, " +
                        "rateLimitedUntilEpochMs INTEGER, " +
                        "cooldownUntilEpochMs INTEGER, " +
                        "lastSuccessEpochMs INTEGER, " +
                        "lastFailureEpochMs INTEGER, " +
                        "lastErrorSummary TEXT, " +
                        "updatedAtEpochMs INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_model_health_providerId ON model_health (providerId)")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS performance_metrics (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "requestId TEXT NOT NULL, " +
                        "providerId TEXT NOT NULL, " +
                        "modelId TEXT NOT NULL, " +
                        "canonicalModelId TEXT NOT NULL, " +
                        "taskCategory TEXT NOT NULL, " +
                        "latencyMs INTEGER NOT NULL, " +
                        "ttftMs INTEGER, " +
                        "tokensPerSecond REAL, " +
                        "inputTokens INTEGER, " +
                        "outputTokens INTEGER, " +
                        "estimatedCostUsd REAL, " +
                        "succeeded INTEGER NOT NULL, " +
                        "timedOut INTEGER NOT NULL, " +
                        "fallbackUsed INTEGER NOT NULL, " +
                        "errorCategory TEXT, " +
                        "timestampEpochMs INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_performance_metrics_canonicalModelId ON performance_metrics (canonicalModelId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_performance_metrics_timestampEpochMs ON performance_metrics (timestampEpochMs)")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS routing_decisions (" +
                        "decisionId TEXT NOT NULL PRIMARY KEY, " +
                        "conversationId TEXT NOT NULL, " +
                        "routingMode TEXT NOT NULL, " +
                        "taskCategory TEXT NOT NULL, " +
                        "complexityLevel INTEGER NOT NULL, " +
                        "selectedProviderId TEXT, " +
                        "selectedModelId TEXT, " +
                        "topScore REAL, " +
                        "summaryReason TEXT NOT NULL, " +
                        "decisionJson TEXT NOT NULL, " +
                        "orchestrationLatencyMs INTEGER NOT NULL, " +
                        "timestampEpochMs INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_routing_decisions_conversationId ON routing_decisions (conversationId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_routing_decisions_timestampEpochMs ON routing_decisions (timestampEpochMs)")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS routing_feedback (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "decisionId TEXT NOT NULL, " +
                        "canonicalModelId TEXT NOT NULL, " +
                        "providerId TEXT NOT NULL, " +
                        "taskCategory TEXT NOT NULL, " +
                        "rating INTEGER NOT NULL, " +
                        "note TEXT, " +
                        "createdAtEpochMs INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_routing_feedback_decisionId ON routing_feedback (decisionId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_routing_feedback_canonicalModelId ON routing_feedback (canonicalModelId)")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS routing_policies (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "name TEXT NOT NULL, " +
                        "mode TEXT NOT NULL, " +
                        "configJson TEXT NOT NULL, " +
                        "isActive INTEGER NOT NULL, " +
                        "updatedAtEpochMs INTEGER NOT NULL)"
                )

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS request_execution_states (" +
                        "requestId TEXT NOT NULL PRIMARY KEY, " +
                        "conversationId TEXT NOT NULL, " +
                        "currentProviderId TEXT, " +
                        "currentModelId TEXT, " +
                        "executionState TEXT NOT NULL, " +
                        "retryCount INTEGER NOT NULL, " +
                        "fallbackCount INTEGER NOT NULL, " +
                        "partialResponseChars INTEGER NOT NULL, " +
                        "providerMayHaveProcessed INTEGER NOT NULL, " +
                        "fallbackHistoryJson TEXT NOT NULL, " +
                        "startedAtEpochMs INTEGER NOT NULL, " +
                        "updatedAtEpochMs INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_request_execution_states_conversationId ON request_execution_states (conversationId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_request_execution_states_startedAtEpochMs ON request_execution_states (startedAtEpochMs)")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS recovery_events (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "requestId TEXT NOT NULL, " +
                        "fromProviderId TEXT NOT NULL, " +
                        "fromModelId TEXT NOT NULL, " +
                        "toProviderId TEXT, " +
                        "toModelId TEXT, " +
                        "errorCategory TEXT NOT NULL, " +
                        "httpCode INTEGER, " +
                        "actionTaken TEXT NOT NULL, " +
                        "recoveryDurationMs INTEGER NOT NULL, " +
                        "succeeded INTEGER NOT NULL, " +
                        "detail TEXT NOT NULL, " +
                        "timestampEpochMs INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_recovery_events_requestId ON recovery_events (requestId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_recovery_events_timestampEpochMs ON recovery_events (timestampEpochMs)")
            }
        }

        /** v11 -> v12: FTS4 message index, persisted compaction checkpoints, cached semantic vectors. */
        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE VIRTUAL TABLE IF NOT EXISTS `messages_fts` USING FTS4(" +
                        "`content` TEXT NOT NULL, tokenize=unicode61, content=`messages`)"
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_messages_fts_BEFORE_UPDATE` " +
                        "BEFORE UPDATE ON `messages` BEGIN DELETE FROM `messages_fts` WHERE `docid`=OLD.`rowid`; END"
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_messages_fts_BEFORE_DELETE` " +
                        "BEFORE DELETE ON `messages` BEGIN DELETE FROM `messages_fts` WHERE `docid`=OLD.`rowid`; END"
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_messages_fts_AFTER_UPDATE` " +
                        "AFTER UPDATE ON `messages` BEGIN INSERT INTO `messages_fts`(`docid`, `content`) VALUES (NEW.`rowid`, NEW.`content`); END"
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_messages_fts_AFTER_INSERT` " +
                        "AFTER INSERT ON `messages` BEGIN INSERT INTO `messages_fts`(`docid`, `content`) VALUES (NEW.`rowid`, NEW.`content`); END"
                )
                db.execSQL("INSERT INTO `messages_fts`(`messages_fts`) VALUES('rebuild')")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `compaction_checkpoints` (" +
                        "`id` TEXT NOT NULL PRIMARY KEY, " +
                        "`conversationId` TEXT NOT NULL, " +
                        "`startIdx` INTEGER NOT NULL, " +
                        "`endIdx` INTEGER NOT NULL, " +
                        "`segmentHash` TEXT NOT NULL, " +
                        "`stateJson` TEXT NOT NULL, " +
                        "`createdAtEpochMs` INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_compaction_checkpoints_conversationId` ON `compaction_checkpoints` (`conversationId`)"
                )

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `semantic_vectors` (" +
                        "`id` TEXT NOT NULL PRIMARY KEY, " +
                        "`ownerType` TEXT NOT NULL, " +
                        "`ownerId` TEXT NOT NULL, " +
                        "`scopeKey` TEXT NOT NULL, " +
                        "`contentHash` TEXT NOT NULL, " +
                        "`vectorBlob` BLOB NOT NULL, " +
                        "`updatedAtEpochMs` INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_semantic_vectors_ownerType_scopeKey` ON `semantic_vectors` (`ownerType`, `scopeKey`)"
                )
            }
        }

        /** v12 -> v13: Projects table & conversation projectId link. */
        private val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `conversations` ADD COLUMN `projectId` TEXT DEFAULT NULL")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_conversations_projectId` ON `conversations` (`projectId`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `projects` (" +
                        "`id` TEXT NOT NULL PRIMARY KEY, " +
                        "`name` TEXT NOT NULL, " +
                        "`description` TEXT NOT NULL DEFAULT '', " +
                        "`knowledgePrompt` TEXT NOT NULL DEFAULT '', " +
                        "`knowledgeFilesJson` TEXT NOT NULL DEFAULT '[]', " +
                        "`workspaceId` TEXT DEFAULT NULL, " +
                        "`colorHex` INTEGER NOT NULL DEFAULT 4280640491, " +
                        "`createdAtEpochMs` INTEGER NOT NULL, " +
                        "`updatedAtEpochMs` INTEGER NOT NULL)"
                )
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
                        MIGRATION_9_10,
                        MIGRATION_10_11,
                        MIGRATION_11_12,
                        MIGRATION_12_13
                    )
                    .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                    .addCallback(object : Callback() {
                        override fun onOpen(db: SupportSQLiteDatabase) {
                            super.onOpen(db)
                            runCatching {
                                db.query("PRAGMA synchronous = NORMAL").close()
                                db.query("PRAGMA temp_store = MEMORY").close()
                                db.query("PRAGMA mmap_size = 67108864").close()
                                db.query("PRAGMA cache_size = -16000").close()
                            }
                        }
                    })
                    .build()
                    .also { instance = it }
            }
    }
}
