# Neuron-AI — Context Management Architecture

How Neuron-AI decides **what the model actually sees** on every turn.

Three concepts stay strictly separate:

- **Conversation history** — the complete raw chat log in Room, never deleted.
- **Memory** — intentionally retained, scope-isolated facts (preferences,
  project notes, conversation decisions).
- **Active context** — the dynamic subset assembled for *this* request only.

---

## 1. End-to-End Pipeline

```
ChatViewModel.buildHistory(reservedSystemSuffixChars)
 ├── ContextOrchestrator (active)      ✅ KV-prefix-stable assembly, @Fts4 + cached ONNX E5 RRF recall, rolling checkpoints, Workspace/RAG/Memory providers, ContextCacheManager
 └── ChatContextEngine (fallback)      ✅ safe minimal fallback
        ↓
   AgentGoal.history  →  ToolUsingAgent (InLoopContextGuard + ParallelTaskScheduler)  →  provider request
```

- `AgentGoal.history` is the single carrier into `ToolUsingAgent`.
- **KV / Prompt Cache Prefix Stability:** `ToolUsingAgent` keeps `history[0]` (`systemMessage` = static instructions + personalization + tools) immutable across turns, places sealed rolling `Compaction` checkpoints immediately after, followed by chronological `TurnBlock`s, and isolates per-turn dynamic context (`[ACTIVE TURN CONTEXT]` = Workspace, Memory, RAG, Cross-Chat Recall, Live Task) right before the current prompt so provider prefix caches (`cachedTokens`) stay warm across consecutive turns and 24-step agent loops.

## 2. Packages & Storage

```
com.neuron.ai.context/
├── model/          ContextItem (turnGroupId, toolName), ContextPriority, ContextProfile, ContextDebugSnapshot ✅
├── providers/      Conversation (atomic TurnBlocks, bounded P2), Memory (query-aware), Workspace, RAG, Task    ✅
├── ranker/         ContextRanker                                                                            ✅
├── budget/         TokenBudgetManager (reservedSystemOverhead), ContextTokenEstimator (+ usage calibration) ✅
├── cache/          ContextCacheManager (content-addressed key invalidation)                                 ✅
├── compaction/     CompactionManager v2 (rolling 20-msg Room checkpoints + §14.4 validation)                  ✅
├── compression/    ToolResultProcessor                                                                      ✅
├── retrieval/      ContextReconstructionEngine (+ RRF fusion + implicit recall trigger)                     ✅
└── orchestrator/   ContextOrchestrator                                                                      ✅

com.neuron.ai.data.context/
└── HybridContextBridge.kt (RoomCompactionCheckpointStore, SemanticVectorIndex, ContextCoordinatorBridge)   ✅

com.neuron.ai.data.agent/
└── InLoopContextGuard.kt (spillover store + Stage 1/2/3 progressive loop relief)                            ✅
```

## 3. Room v12 Persistence (`NeuronDatabase`)

- **`messages_fts` (`@Fts4` over `MessageEntity`, `tokenizer=unicode61`):** Full-DB tokenized lexical search across all Android API 26–35 devices without scanning raw tables.
- **`compaction_checkpoints` (`CompactionCheckpointEntity`):** Sealed immutable 20-message `StructuredState` blocks capturing goals, constraints, touched files/symbols, decisions, tool outcomes, and ongoing tasks across arbitrarily long conversations.
- **`semantic_vectors` (`SemanticVectorEntity`):** Compact cached 384-dim `multilingual-e5-small` embeddings keyed by `(ownerType, ownerId, contentHash)` for fast sub-5ms cosine similarity via `SemanticVectorIndex`.

## 4. In-Loop Agent Guard (Steps 1–24)

Inside `ToolUsingAgent.execute()`, `InLoopContextGuard` prevents multi-step overflows without losing instructions or active goals:

1. **Tool Spillover:** Oversized single tool outputs (`> 12K` chars) keep head + tail previews cleanly in context while spilling full payloads to the session spillover buffer.
2. **Stage 1 (`>= 72%` window):** Sliding-window `ToolResultProcessor` compression on tool results older than the newest 2 steps.
3. **Stage 2 (`>= 84%` window):** Folds older completed act-observe sub-loops into a deterministic `[In-Run Working Progress Ledger]`.
4. **Stage 3 (`>= 94%` or HTTP 400):** Clean turn-aligned trimming preserving the immutable system prefix, progress ledger, and newest turns.
5. **Live API Usage Calibration:** `StreamEvent.Usage.inputTokens` updates an exponential moving average calibration ratio per `(providerId, modelId)` in `ContextTokenEstimator`.

## 5. Observability & Diagnostics

- `ContextDebugSnapshot` records exact profile (`LOCAL_COMPACT` / `CLOUD_MEDIUM` / `CLOUD_LARGE`), reserved system/tool tokens, per-source token splits, compaction checkpoints, cache hits, recall latency, and API calibration factor inside **Settings → Diagnostics / Debug Console** (`DebugConsoleViewModel`), keeping the main chat UI clutter-free.
