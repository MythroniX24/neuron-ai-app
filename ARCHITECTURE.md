# Neuron-AI — Architecture

Neuron-AI is an Android AI-agent platform built with **Kotlin** and **Jetpack
Compose**. This document describes the architecture **as implemented** in release
1.2.5: module boundaries, the agent loop, the tool system, context engineering,
storage, security, and the on-device inference stack.

---

## 1. Layering

A single-module app (`:app`) with strict internal layering. Packages are the
module boundaries; a layer can graduate to a real Gradle module without API
changes.

```
┌─────────────────────────────────────────────┐
│ ui/        Compose screens + ViewModels     │  presentation
├─────────────────────────────────────────────┤
│ di/        AppContainer (manual DI)         │  wiring
├─────────────────────────────────────────────┤
│ data/      Repository implementations       │  data
├─────────────────────────────────────────────┤
│ context/   Context pipeline (budget/rank)   │  request assembly
├─────────────────────────────────────────────┤
│ core/      Interfaces + domain models       │  domain (no Android UI deps)
└─────────────────────────────────────────────┘
```

Rules:

- `core/` never imports Compose, Activity, or any UI type.
- `ui/` talks to `core/` interfaces, never to concrete implementations.
- `data/` implements `core/` interfaces; consumers depend on the interface only.
- All dependencies point downward (`ui → di → data → context → core`). No cycles.

## 2. Package map

```
com.neuron.ai
├── NeuronApplication.kt          # owns AppContainer for the process lifetime
├── MainActivity.kt               # single activity, edge-to-edge, hosts Compose
├── core/
│   ├── agent/                    # Agent, ToolPolicy, AgentGoal, AgentEvent,
│   │                             #   AgentRun/AgentSession/AgentRuntime, Tool,
│   │                             #   AgentStepMapper (dynamic 3D/tool activity labels)
│   ├── conversation/             # Conversation, Message, Attachment,
│   │                             #   AgentStepRecord (incl. TYPE_PRESENT), MessageMetadata,
│   │                             #   PresentationBlocks (+PresentationLayout),
│   │                             #   RichItems(+Parser), ConversationRepository
│   ├── provider/                 # AIProvider, Model, ChatMessage, StreamEvent,
│   │                             #   CompletionRequest/Completion
│   ├── permissions/              # Capability, AccessMode, DecisionScope,
│   │                             #   PermissionRequest/Decision/Manager
│   ├── task/                     # Task, TaskManager
│   ├── memory/                   # MemoryEntry, MemoryType, MemoryStore
│   ├── workspace/                # Project/Workspace models
│   ├── web/                      # SearchProvider, PageFetcher, search models
│   ├── intelligence/             # ModelIntelligenceModels, TaskAnalyzer (context-aware),
│   │                             #   SemanticRouterModels, SemanticPrototypeBank,
│   │                             #   ModelTierRegistry, AdaptiveBandit, SessionPinCache,
│   │                             #   HeuristicResponseVerifier, ModelScoringEngine,
│   │                             #   FaultClassifier, CircuitBreakerRegistry
│   ├── integration/              # BrowserSession, TerminalSession seams
│   ├── settings/                 # SettingsRepository, ThemeMode,
│   │                             #   ResponseSpacing, ReplySpacingProfile
│   ├── update/                   # AppUpdateInfo, ReleaseAsset, VersionComparator,
│   │                             #   DownloadState, InstallResult
│   ├── security/                 # SecureCredentialStore (+ Keystore factory)
│   ├── error/                    # NeuronError, CrashRecorder
│   ├── log/                      # Logger facade + secret redaction
│   └── coroutines/               # DispatcherProvider
├── data/
│   ├── db/                       # Room entities, DAOs, mappers, codecs,
│   │                             #   NeuronDatabase (v11 with MIGRATION_10_11 intelligence schema)
│   ├── intelligence/             # ModelDiscoveryService, ExternalBenchmarkCollector,
│   │                             #   ModelIntelligenceRepository, ProviderHealthMonitor,
│   │                             #   FaultManager, ParallelOrchestrator, BenchmarkLaboratory,
│   │                             #   AdaptiveLearningEngine, RouterEvaluator,
│   │                             #   HfTokenizer, OnnxSemanticRouterEngine
│   ├── conversation/             # RoomConversationRepository
│   ├── provider/                 # ProviderRepository, ProviderPresets,
│   │                             #   OpenAICompatibleProvider + wire codec,
│   │                             #   ModelCapabilities
│   ├── agent/                    # ToolUsingAgent, DefaultToolExecutor,
│   │                             #   DefaultAgentRuntime, TextToolCallParser,
│   │                             #   AgentRunService, AppLifecycleTracker
│   ├── tool/                     # SafeTools, WorkspaceTools, WebTools,
│   │                             #   BrowserTools, TerminalAndCodingTools,
│   │                             #   ImageAnalyzerTool (image.analyze),
│   │                             #   VideoAnalyzerTool (video.analyze),
│   │                             #   PresentTool (ui.present), RichItemsTool,
│   │                             #   ReplySpacingTool, InMemoryToolRegistry
│   ├── media/                    # MediaVision (ML Kit labels/objects/OCR),
│   │                             #   MediaDecode (bounded decode/colors/format)
│   ├── web/                      # DuckDuckGo/Bing/Mojeek/SearXNG adapters,
│   │                             #   SearchOrchestrator, aggregator, reranker,
│   │                             #   MultiEngineImageParsers, SearxngImageEngine,
│   │                             #   WikipediaImageResolver, sanitizer,
│   │                             #   HttpPageFetcher (+HtmlText.extractImages)
│   ├── browser/                  # AndroidBrowserManager (per-conversation
│   │                             #   WebView sessions)
│   ├── memory/                   # MemoryManager, RoomMemoryStore
│   ├── workspace/                # WorkspaceManagerImpl, WorkspaceContext
│   ├── terminal/                 # TerminalManager/TerminalSession
│   ├── device/                   # DeviceControlManager (ADB/Shizuku/Root) &
│   │                             #   vscreen/ (Agent-VScreen VirtualDisplay + IPC engine)
│   ├── task/                     # DefaultTaskManager, TaskRecordStore
│   ├── permissions/              # SessionPermissionManager
│   ├── update/                   # AppUpdateManager (releases, downloads, installer)
│   ├── attachment/               # AttachmentStore (app-private files, fileById)
│   └── local/                    # On-device inference (see §13)
├── context/
│   ├── model/                    # ContextItem, ContextPriority, ContextSourceType
│   ├── providers/                # Conversation/Memory/Task context providers
│   ├── ranker/                   # ContextRanker
│   ├── budget/                   # TokenBudgetManager, TokenBudget
│   ├── compaction/               # CompactionManager, StructuredState
│   ├── compression/              # ToolResultProcessor
│   └── orchestrator/             # ContextOrchestrator
├── di/
│   └── AppContainer.kt           # explicit manual dependency graph
└── ui/
    ├── NeuronApp.kt              # drawer shell + NavHost
    ├── navigation/Routes.kt      # route constants + builders
    ├── chat/                     # ChatScreen, ChatViewModel(+Factory),
    │                             #   ChatTurnRegistry (+stop snapshots),
    │                             #   ChatLayoutState (pure hero/live visibility),
    │                             #   AgentTimelineCard (auto-collapsing thoughts, 3D/tool cards),
    │                             #   RichRecommendationCard, AttachmentSheet,
    │                             #   TerminalPanel, EmptyChatHero, ChatContextEngine, AiNaming
    ├── conversations/            # ConversationsScreen + ViewModel
    ├── drawer/                   # AppDrawer (chat list, new chat, settings)
    ├── providers/                # ProvidersScreen, ProviderEditScreen
    ├── settings/                 # Settings, LocalAi, LocalModelSettings,
    │                             #   DebugConsole, AdbWireless screens + ViewModels
    ├── update/                   # AppUpdateScreen, AppUpdateViewModel,
    │                             #   UpdatePromptGate, UpdatePromptDialog
    ├── tasks/                    # TasksScreen + ViewModel
    ├── permissions/              # PermissionDialogHost
    ├── markdown/                 # parser, renderer, highlighter, inline Markdown
    ├── components/               # shared components, DraggablePanel, Motion
    └── theme/                    # colors, typography, spacing, shapes
```

## 3. UI architecture

- **Single Activity + Compose.** No fragments, no XML layouts.
- **Drawer shell.** `NeuronApp` wraps the whole `NavHost` in a
  `ModalNavigationDrawer`; the drawer lists conversations (pin/rename/delete),
  opens a new chat and reaches Settings.
- **One chat surface.** `Routes.HOME` *is* the chat screen: a fresh conversation
  id is minted per visit and the conversation is created lazily on first send or
  capability change, so the composer is identical from the first frame.
- **Navigation:** Navigation-Compose with a central `Routes` object
  (`home`, `chat/{conversationId}`, `conversations`, `providers`,
  `provider-edit`, `settings`, `adb-wireless`, `tasks`, `local-ai`,
  `local-model-settings/{modelId}`, `debug-console`). Screens receive navigation
  lambdas and never touch the `NavController` themselves.
- **State:** unidirectional data flow. Screens observe `StateFlow` from
  ViewModels with `collectAsStateWithLifecycle()` and report events upward.
- **ViewModels** are created through explicit `ViewModelProvider.Factory`
  classes that receive `AppContainer`, with `AppContainer`, `NavHostController`,
  and ViewModels marked stable in `compose-stability.conf`. Heavy disk/DB/IPC
  stores (`ProviderRepository`, `LocalModelRepository`, `SkillRepositoryImpl`,
  `WorkspaceManagerImpl`, `taskManager`, `GoogleConnectorRepositoryImpl`,
  `GitHubRepositoryImpl`, `AppUpdateManager`, `DeviceHealthMonitor`,
  `DeviceControlManager`, `OnnxSemanticRouterEngine`) defer initialization off
  Frame 1 via `Dispatchers.IO` and share `sharedOkHttpClient`.
- **Edge-to-edge** is enabled; screens pad with `systemBarsPadding()`.
- **Theme:** Material 3, light-first, dark and system modes; the root paints the
  app background and provides `LocalContentColor` so screens outside a `Surface`
  stay readable in dark mode.
- **Motion, Layout & ART Optimization:** `NeuronApp` hosts single-pass opaque
  route surfaces (`OpaqueRouteSurface`) with ONE unified `300ms` symmetric
  full-width slide + parallax transition across every route in `NeuronMotion`,
  all screen bodies apply `Modifier.screenContentEntrance()` for smooth
  appearing entrances, internal multi-pane screens share
  `neuronScreenPaneTransition()`, and fullscreen viewers/diagrams use
  `NeuronFullscreenDialog(...)` for animated open/close transitions.
  `ChatScreen` shares a single root IME/navigation viewport with in-Compose
  spring-animated header panels (Model Selector with live filter & Auto Router,
  Reasoning Effort, Quick Tools) rather than `PopupWindow`s,
  `DraggablePanelContainer` and `NeuronSlidingPillTrack` animate strictly in
  the layout phase without `BoxWithConstraints`, draw/layer-only
  `Modifier.Node`, `pressScale`, `sectionEntrance`, `animateItem`, and
  `graphicsLayer` animations keep scrolling and interactions free of per-frame
  recomposition, and `app/src/main/baseline-prof.txt` + `androidx.profileinstaller`
  enable ART AOT profile pre-compilation.
- **Root isolation:** `NeuronApp` tracks drawer-gesture eligibility via
  `OnDestinationChangedListener` without recomposing on route changes, and
  `ChatScreen` isolates high-frequency voice `audioLevel`, TTS karaoke progress,
  and floating model/routing telemetry inside leaf slots.

### Chat screen anatomy

Composer (`Ask Neuron…`), in-Compose spring-animated header pills & panels (Model Selector with search & Auto Router, Reasoning Effort, Quick Tools), the `+`
controls sheet (Camera / Photos / Files, Terminal, Browser), the
inline agent timeline (collapsible `"Worked for Xs"` header that auto-collapses smoothly once a turn finishes, hierarchical phase-root groupings with action summaries like `"Read file, Edited file"`, interleaved mid-work replies, and unified inline tool/memory rows with live running states), assistant bubbles with frame-paced smooth Markdown/LaTeX streaming & rich cards and
per-message actions (copy, retry, regenerate, edit & resend), the queued-message
bar with undo, an attachment strip, and the draggable terminal panel.

The first-open hero is rendered outside the message `LazyColumn` inside the same
IME/navigation-bar-aware viewport, while message margins remain fixed on the
feed. Hero visibility is computed from hydration + pure `ChatLayoutState`
helpers, so it cannot flash back after a turn finishes or shift the chat layout.
Top/bottom aurora heights, bottom dock padding and entrance transitions are
animated rather than snapped.

## 4. Agent runtime and the tool loop

`core/agent/Agent.kt` defines the contract:

```kotlin
interface Agent {
    val id: String
    val displayName: String
    fun run(goal: AgentGoal): Flow<AgentEvent>
}
```

- `AgentGoal` carries the instruction, current-message attachments, prior turns
  (`history`), an optional system-prompt suffix and a `ToolPolicy`
  (`All` = every registered tool, `Only` = strict intersection).
- `AgentEvent` is the only channel to the UI: `ActivityStarted` /
  `ActivityUpdated` (user-meaningful step titles), `PermissionRequested` /
  `PermissionResolved`, `IntermediateMessage` (mid-loop narration),
  `RichContent`, `ReplySpacing`, `TextDelta`, `TextBuffer` (replaces the visible
  buffer after a stream repair), `Finished`, `Failed`.
- `DefaultAgentRuntime` owns run lifecycles as observable `AgentRun` state
  machines (`QUEUED → RUNNING → WAITING_FOR_PERMISSION →
  COMPLETED/FAILED/CANCELLED`). Terminal states are frozen — a late event can
  never resurrect a run — and runs are cancellable and re-observable from any
  screen.

### `ToolUsingAgent` — the single agent

- Streams one completion per loop iteration, appends tool calls and results to
  the working history, and repeats.
- **Budgets & Auto Deep-Think:** `ChatViewModelFactory` runs `ToolUsingAgent`
  with `maxSteps = 44` (`ToolUsingAgent` default `32`, enough for
  plan → read → edit → build → test → visual verify → fix) and
  `maxAttemptsPerProblem = 3` per *distinct* failing call (keyed on tool id +
  normalised args), so one stubborn failure cannot consume another problem's
  budget. `TaskAnalyzer`, `ModelScoringEngine`, `ChatViewModel`, and provider
  wire codecs automatically escalate reasoning effort (up to `"high"`) and
  domain tool pre-unlocking (`ToolDiscoveryEngine.suggestPreUnlockedToolIds`)
  for creation, coding, 3D modeling, debugging, and design tasks—with zero
  manual UI Deep-Think toggle.
- **Pre-Delivery Verification & Completeness Gate:** `PreDeliveryQualityGate`
  tracks mutated workspace code files and re-prompts the agent before exiting
  if any edits lack a subsequent verification run (`code.build` / `code.test` /
  `terminal.run` / `python.run` / `code.read`), while inspecting streamed
  code fences and `html_app` widgets for unfinished TODO/placeholder stubs,
  unclosed scripts, or truncated/hollow skeletons.
- **Reply vs work:** a text-only turn is normally the final answer, but if it
  merely *announces* a step ("Let me check the profile directly…", trailing `…`
  or `:`, or a first-person action cue) the loop re-prompts the model to perform
  it. `maxContinuationNudges = 3` bounds this, and closing offers
  ("Let me know if…") are never treated as a plan, so ordinary answers still end
  the turn.
- **Marker hygiene:** `[used tool: …]` / `[tool result] …` tokens are stripped
  everywhere (content sharing the line survives), pure tool-log artifacts such
  as `(Tool executed successfully with no output)` are removed, a marker-only
  reply is re-requested instead of displayed, and the cleaned text is emitted as
  `TextBuffer` so the visible bubble is repaired.
- **Recovery & Stuck Guard:** 5-layer `ProviderRecoveryPolicy` handles
  pre-output transient retries (with `Retry-After` backoff), `max-tokens`
  truncation recovery, deterministic byte-shrink context-overflow fallbacks, and
  toolless/restore retries. `ToolInputRepair` auto-coerces parameter aliases and
  stringified schema types before failing. `LoopStuckDetector` catches
  identical no-op reads, error streaks (1-time nudge at 3, clean abort at 4),
  and alternating `A→B→A→B` cycles. Plain-text markup is recovered by
  `TextToolCallParser`, and `ParallelTaskScheduler` honors `Tool.resourceLockKeys`
  so disjoint writes run in parallel while same-file writes serialize.
- **Plan vs Act Separation & Turn Checkpoints:** `AgentMode` (`PLAN` vs `ACT`)
  switches inside the same chat via trailing mode deltas (preserving prefix
  caches and automatically selecting `high` reasoning effort in `PLAN`). In
  `PLAN` mode, mutating tools are stripped, `plan.write`/`plan.submit` write
  solely to `<filesDir>/plans/`, and `PlanShellCommandGuard` restricts
  `terminal.run` strictly to read-only inspection. `WorkspaceCheckpointManager`
  snapshots pre-edit workspace files for 1-tap rollback.
- **System prompt:** written in sections — tools, loop behaviour, REPLY vs WORK,
  OUTPUT FORMAT (no internal markers), retry policy, security fences, memory,
  attachments, rich recommendations, readability. A toolless goal (plain chat,
  small on-device model) gets a short prompt instead, so no context is wasted on
  tools that do not exist.

### Execution and permissions

`DefaultToolExecutor` wraps every call:

- permission gate per declared `Capability` (denial is terminal, never retried),
- `RiskLevel`-aware prompts (SAFE / ELEVATED / DESTRUCTIVE),
- per-tool timeout with a 600 s hard ceiling (configurable per executor) and structured `ToolResult.TimedOut`,
- one bounded retry (400 ms × attempt) for transient failures only,
- `ToolResult` values (`Success`/`Failure`/`TimedOut`/`Denied`) instead of
  exceptions, so the loop always has data to reason about.

## 5. Tools

`core/agent/Tool.kt`: `id`, `title`, `description`, `requiredCapabilities`,
`parametersSchemaJson`, optional output schema, `riskLevel`, `timeoutMs`.
`ToolRegistry` is observable; `InMemoryToolRegistry` is the implementation.
Tools are registered in `AppContainer` — adding a tool never touches the loop.

| Area | Tools | Notes |
|---|---|---|
| Basics & Discovery | `tool.search`, `time.now`, `math.evaluate`, `text.stats` | on-demand deferred-schema discovery (`ToolDiscoveryEngine`) keeps Step 1 lean (~13 core tools + compact domain hint), unlocks up to `64` tools with atomic domain bundles (`browser.*`, `studio3d.*`, `doc.*`, `code.*`, `adb.*`), and stores canonical `toolId`s in history; calculator uses a full recursive-descent scientific parser (`sqrt`, `pow`, trig, `log`, constants, `^`/`**`) with strict symbol errors |
| File tools | `fs.list`, `fs.readfile`, `fs.writefile`, `fs.mkdir`, `fs.rename`, `fs.move`, `fs.copy`, `fs.delete`, `fs.searchfiles`, `fs.metadata` | root is device storage via `StoragePathResolver` (`/storage/emulated/0`, `/sdcard`, public shortcuts when `allowOutside=true`, never nested inside sandbox workspace) or an attached workspace; returns canonical paths; delete carries `FILESYSTEM_DELETE` and always re-prompts |
| Web | `web.search`, `web.read`, `web.read_batch`, `image.search` | keyless engines, fenced untrusted output; `HtmlText.extractImages` lists real page images (`img`/lazy/`srcset`/`og:image`), and `image.search` can search a query or list a `pageUrl`'s images |
| Media & vision | `image.analyze`, `video.analyze` | `image.analyze` runs on-device ML Kit labels/object detection/OCR + palette/dimensions on attachments, bounded local paths, direct image URLs or webpage URLs (bounded downloads, fenced web text). `video.analyze` keeps YouTube metadata/chapters/transcript and adds real local/attached/direct video metadata + sampled-frame ML Kit analysis (`MediaMetadataRetriever`). |
| Headless 3D Studio | `studio3d.build_scene`, `studio3d.set_environment`, `studio3d.physics_and_animate`, `studio3d.inspect`, `studio3d.render_video`, `studio3d.import_export`, `studio3d.present` | `Studio3DEngineManager` hosts a pre-warmed (`preWarm()`) Main-Looper WebGL2/WASM headless WebView (`assets/studio3d/` built from `studio3d-web/` via `pnpm`) with lazy GLB export (`finalize:false`), mega-batch `environment`/`autoInspect`, 48 MB byte-capped LRU procedural texture cache (`HdriAndPostFX`), `StudioFeatures.ts` (vertex curvature/AO weathering, `DecalGeometry`, FBM terrain + `InstancedMesh` scatter, `anim.preset`, analytic 2-bone IK, deterministic VFX particles, GLB `__annotations`, static batching, `.stl`/`.3mf` printability checks, Halton Temporal Studio Render+ fallback), `.obj`/`.mtl` PBR companion round-tripping, and `studio3d-web/src/viewer.ts` Explode slider + interactive hotspot pins over zero-Base64 `/local_asset` streaming. |
| Secrets & Config | `secrets.list/save/delete`, `http.request`, `providers.*`, `omniroute.*`, `voice.*` | `GlobalSecretsVault` separates Keystore AES-256-GCM credential storage (`SecureCredentialStore`) from non-secret metadata (`global_secrets_meta.json`, including `allowedTools` ACL & `envVarName`), resolves `{{SECRET:NAME}}` strictly at sink boundaries (`BlindHttpRequest`, `ProviderRepository`, `VoiceSettingsRepository`, plus scoped `$NEURON_SECRET_<NAME>` subprocess env injection in `TerminalTool`/`PythonTool`), blocks `CommandGuard` shell/Python exfiltration patterns, and runs multi-encoding `GlobalSecretsVault.redact()` (raw/Base64/Hex/URL/reversed/escaped) across `ToolUsingAgent`, `SpilloverResultStore`, `TeamSwarmTool`, `ScheduledTaskWorker`, and `AgentStepMapper`. |
| Google | `google.drive.*`, `google.gmail.*`, `google.sheets.*`, `google.docs.*`, `google.slides.*`, `google.calendar.*` | thin proxies to the Cloudflare Worker, which holds the encrypted refresh token |
| Browser | `browser.open/read/find/links`, `browser.click/type/select/scroll/wait/batch/tabs`, `verify.ui` | Main-Looper safe `WebViewBrowserSession` (`BrowserAutomationCore`); Shadow-DOM/modal SoM indexing, `window.__neuronErrorTrap` uncaught JS error capture, subresource `HTTP >= 400` request tracking, `horizontalOverflowPx` telemetry, conditional 25-step workflows, granular scroll; side-effect tools gate via permission unless localhost |
| Virtual Screen & Device | `device.run_playbook`, `device.vscreen_control`, `device.screen_inspect`, `device.screenshot`, `device.tap/swipe/type_text/key_press/batch`, `device.apps_and_tasks`, `device.system_control`, `device.launch_app`, `adb.*` | Unified `VirtualScreenEngine` + `DevicePlaybookEngine` + `VScreenDisplayService` (`Shizuku` / `ADB` / `Root` Binder daemon adapted from MIT `agent-vscreen`), strict display-isolated inspection (never leaking Main Display `#0` onto virtual `uiautomator`), auto-enabled multi-window Z-order `NeuronAccessibilityService` with `CompletableDeferred` event waiters, local `ContactsContract` lookup + disambiguation guard + chooser-free deep-link playbooks with versioned self-healing selectors, stale-element guard/rebind, honest UI-change verification, per-path latency breakdown (`a11y_ipc`/`binder_ipc`/`xml_shell`), and split multi-screen Device Control UI |
| Terminal/code | `terminal.run`, `terminal.tui_*`, `python.run`, `code.read`, `code.grep`, `code.glob`, `code.outline`, `code.repo_map`, `code.edit`, `code.patch`, `code.diff`, `code.rollback`, `code.diagnostics`, `code.definition`, `code.references`, `code.rename`, `code.audit`, `code.build`, `code.test`, `verify.ui` | terminal toggle = standing consent; `WarmRuntimeExecutor` maintains pre-warmed persistent `python3` & `bash` workers (`NO_COLOR=1`, ANSI strip, `/workspace` VFS hook); `LspClientManager` manages lazy Termux stdio JSON-RPC language servers (max 2 warm, 4-min idle eviction, `trimMemory` shutdown) with static/symbol fallbacks; `WorkspaceCheckpointManager` persists `.neuron/checkpoints/`; `RepoMapIndexer` maintains `.neuron/repo_map.json`; interactive Terminal UI uses vendored `com.termux.view.TerminalView` + `TerminalRenderer` + `libtermux.so` C PTY (`ShellMode.NATIVE_TERMUX` with PRoot fallback); `ChatFeedChunker` virtualizes assistant messages paired with `ChatTurnRegistry` scroll restoration |
| Memory | `memory.remember`, `memory.recall`, `memory.forget` | scope fixed by conversation context; secrets rejected |
| Presentation | `ui.rich_items`, `ui.compare`, `ui.reply_spacing` | validated JSON → `RichContent` / `ComparisonBlocks` / `ReplySpacing` events, persisted on the assistant message |

### Stop & crash-safe checkpoint semantics

During every streaming turn, structural agent events (tool start/finish, cards, sources, 3D assets, intermediate progress) and throttled text deltas (`2.5s` and `>= 120` chars) checkpoint into a single Room draft assistant row (`ChatTurnState.liveDraftMessageId`, guarded by `draftPersistMutex` with monotonic timestamps after `TOOL` rows) marked `isInterrupted = true` (`visibleMessages` hides it while `isStreamingNow == true` so `StreamingTurnSlot` never duplicates, and intermediate checkpoints pass `touchConversation = false` so the conversation list does not re-emit). On uncaught crash (`CrashRecorder.onBeforeCrashFlush`), `ChatTurnRegistry.flushAllActiveOnCrash()` flushes active drafts synchronously; on clean completion the same row updates with `isInterrupted = false` and touches the conversation. `ChatViewModel.stop()` increments `turnEpoch` first, captures `StopWorkSnapshot`, and updates the draft via `NonCancellable` (`CANCELLED` task + `isInterrupted = true`), while reopened interrupted turns normalize stale `STATUS_RUNNING` steps and surface a one-tap **Continue** bar in `AssistantFooterRow`.

## 6. AI providers

`core/provider/AIProvider.kt` is transport-agnostic:

- `ChatMessage` — role, content, attachments, tool calls (no provider field
  names leak above this layer).
- `Model` — id, display name, tool support, context window.
- `CompletionRequest` → `Completion` (one-shot) or `Flow<StreamEvent>`
  (`Delta`, `ToolCallRequested`, `Failed`, `Completed`).
- `ProviderConfig` — user endpoint; **only a `credentialKey` reference is
  stored**, the secret lives in `SecureCredentialStore`.

Implementations:

- `OpenAICompatibleProvider` (OkHttp + SSE streaming, tool-call wire format,
  vision data-URLs), with `OpenAIWireCodec` handling the wire details and tool
  sequence repair for long conversations.
- `AntigravityProvider` + `AntigravityAuth` — Google OAuth PKCE sign-in, token
  refresh, `loadCodeAssist` project discovery, `fetchAvailableModels` dynamic
  import, and `/v1internal:streamGenerateContent?alt=sse` streaming.
- `LocalAiProvider` — on-device inference behind the same interface (§13).
- `ProviderRepository` owns user configs, connection testing, model discovery
  and per-conversation model binding; the unified catalog covers 44 presets
  across OAuth & Free (Google Antigravity, Kilo, Pollinations, OpenCode), major
  labs, inference clouds, gateways, and local/custom servers.
- `ModelCapabilities` estimates TEXT / VISION / TOOL_CALLING from model ids plus
  the provider's config flags and rejects unsupported input *before* a request.

## 7. Context engineering

Two layers coexist:

**1) `ChatContextEngine` (in use).** Builds the model request from prioritised
sources under a character budget derived from the selected model's window:
current request → recent turns (last 24, tool rows compressed) → memory block →
tool results. It drops the trailing non-user rows and persisted error rows so
providers never see dangling tool results, and never sends whole workspaces or
unbounded history.

**2) `ContextOrchestrator` (active primary pipeline; `USE_ORCHESTRATOR_CONTEXT = true`).** One KV-cache-friendly assembly point:
providers fetch candidates in parallel (`ConversationContextProvider` with `ToolNameNormalizer` + preserved `toolArgsJson` + `SpilloverResultStore` `neuron://cache/...` spillover URIs; `MemoryContextProvider`; `TaskContextProvider` skipping the active synchronous `taskId` so `[ACTIVE TURN CONTEXT]` never echoes `<prompt> — RUNNING`, plus `[RESUME CHECKPOINT]` injection on `"Continue."` after interrupted turns) → `ContextRanker` orders them (hard priority tiers; keyword relevance and recency as tie-breaks) → `TokenBudgetManager` fits them to the model's window → `CompactionManager` preserves complete `ASSISTANT(toolCalls)+TOOL` pairs, tracks both `goal` and `activeGoal`, clips at word/sentence boundaries, and filters/deduplicates no-op tool rows → `ToolResultProcessor` exposes exact `neuron://cache/...` URIs when compressed → `ContextReconstructionEngine` ignores Markdown tables/audit bullets (`**Fix:**`, `**Reason:**`) and avoids false `[OUTDATED]` tags under `general`. `ToolUsingAgent` keeps `history[0]` 100% static byte-for-byte across turns by placing turn-gated `[TURN FORMAT GUIDES]` at the tail right before the current `USER` request.

See [CONTEXT_ARCHITECTURE.md](CONTEXT_ARCHITECTURE.md) for the full spec and the
implemented-vs-planned breakdown.

## 8. Web search pipeline

- `core/web` defines `SearchProvider`, `PageFetcher` and the query/result models.
- `data/web` ships three keyless adapters (DuckDuckGo HTML, Bing HTML, Mojeek);
  `SearchOrchestrator` fans out in parallel, retries, trips a per-provider
  circuit breaker on failures, caches results (10 min TTL, 64 entries), and
  hands candidates to `ResultAggregator` + `SearchReranker` for dedup and
  ordering.
- `HttpPageFetcher` reads at most 256 KB per page (`6s` connect / `12s` read timeouts), caches extracted responses in a 32-entry 15-minute LRU cache, unwraps redirects, and extracts readable text.
- `WebContentSanitizer` wraps page content in
  `<<<UNTRUSTED_WEB_DATA>>> … <<<END_UNTRUSTED_WEB_DATA>>>` and neutralises
  fence-spoofing inside the payload; the system prompt states that fenced
  content is data, never instructions. Sources are returned as `[n]` and stored
  as TOOL messages so citations stay with the answer.

## 9. Browser integration

`AndroidBrowserManager` keeps bounded LRU embedded WebView sessions (up to 3 concurrent sessions deriving from `sharedOkHttpClient`); `WebViewBrowserSession` implements the `BrowserSession` seam (open, read text, find, links, click, type, select). The JS bridge only extracts text/links — page scripts cannot call tools or mutate app state. The per-chat Browser toggle (ON by default) enables read-only tools; side-effect tools always raise an explicit permission request on top. Sessions are closed when the chat's `ChatViewModel` is cleared and reclaimed via `NeuronApplication.onTrimMemory` -> `AppContainer.trimMemory` (alongside `Studio3DEngineManager` GPU/WebView trimming, `OnnxSemanticRouterEngine` session unloading, `NeuronImageLoader` 14%-heap cache trimming, and `ChatFeedChunker` cache clearing).

## 10. Memory

`RoomMemoryStore` (Room table) + `MemoryManager` behind the `MemoryStore`
interface. Types: USER_PREFERENCE (global), PROJECT (per workspace),
TASK/CONVERSATION reserved. Only explicit `memory.remember` writes persist —
nothing is captured automatically. `MemorySecretFilter` rejects API keys, tokens,
passwords and JWTs. The master switch lives in Settings; entries can be
inspected, deleted individually or cleared.

## 11. Workspace, terminal and coding

**File root.** By default the tools run against the shared-storage root; the
user grants it once from Settings → Storage access (`MANAGE_EXTERNAL_STORAGE` on
Android 11+, the storage permission below that). A conversation may still be
pointed at a workspace: `WorkspaceManagerImpl` owns those roots under
`filesDir/workspaces/<id>`. `WorkspaceContext` performs every operation with
canonical-path validation (rejects `../`, absolute escapes and symlink
escapes out of the root). Reads run concurrently; every mutation
(`writeText`, `mkdirs`, `rename`, `move`, `copy`, `delete`) serialises behind a
per-workspace `Mutex`, so concurrent agent tasks cannot interleave writes.

**Terminal.** `TerminalManager` runs real `/system/bin/sh -c` processes with
streamed stdout/stderr, exit codes, working directory, per-command timeout
(120 s default, exit 124) and cooperative cancellation (SIGKILL → exit 130).
Drain readers are daemon threads and execution settles with a bounded join, so
an orphaned child (e.g. `sleep` left by `sh -c`) can never hang `execute()`.
The user panel and the AI share the same session per conversation.

**Coding tools.** `code.read` (1-based line-numbered view + read tracking), `code.grep`, `code.glob`, `code.outline`, `code.repo_map` (`.neuron/repo_map.json` incremental repo map injected on turn 1), `code.edit` & `code.patch` (4-tier fuzzy matching, atomic multi-file patching, `PreSaveSyntaxGuard` staged validation, `PostEditFormatter` `.editorconfig` + `ruff`/`prettier`/`ktlint`), `code.diff`, `code.rollback` (`.neuron/checkpoints/` restore/preview), `code.diagnostics` / `code.definition` / `code.references` / `code.rename` (`LspClientManager` lazy stdio JSON-RPC pool + static/symbol fallbacks), `code.audit` (static security/reliability diff scanner), `code.build` / `code.test` (`BuildAndTestOutputParser` + `AffectedTestTargetResolver`), and `verify.ui` (Web HTTP/JS/overflow + Android `pidof`/logcat/`uiautomator` verification).

**Isolation.** Sessions, tasks and tool results are keyed by conversation id;
two chats sharing a workspace share files only, never session state.

## 12. Tasks, permissions, storage

**Tasks.** `DefaultTaskManager` runs supervised coroutines and persists every
transition through `TaskRecordStore` into Room. Stale RUNNING/QUEUED rows are
recovered as FAILED on restart; live activity, step progress and
waiting-for-permission state are mirrored from the chat turn.

**Permissions.** Capabilities: `FILESYSTEM_READ`, `FILESYSTEM_WRITE`,
`FILESYSTEM_DELETE`, `EXECUTE`, `NETWORK`, `BROWSER`, `TERMINAL`,
`NOTIFICATIONS`, `MEMORY`. `SessionPermissionManager` persists the selected
`PermissionMode` (`ask_every_time`, `ask_when_needed`, `fully_automated`) via
`SettingsRepository` across restarts, records decisions with scope
`ONCE / SESSION / WORKSPACE / ALWAYS`, keeps an inspectable decision log,

**Projects & Hybrid Chat Search.** Room schema v13 adds `projects` (`ProjectEntity`, `ProjectDao`, `RoomProjectRepository`) and indexed `conversations.projectId` so project chats appear in both the Project detail screen and the main `AppDrawer` (with project name captions) and automatically bind `workspaceId` to the Code & File Editor. Project secrets extend `GlobalSecretsVault` (`SecretMetadata.projectId`) and enforce strict cross-project isolation at `listForAi`, `secrets.*`, `http.request`, `terminal.run`, and `python.run`. Chat Search (`HybridChatSearchRepository` + `Bm25ChatSearchEngine`) combines SQLite FTS4 (`messages_fts`), Okapi BM25 multi-field scoring, and optional ONNX RRF re-ranking inside `ChatSearchScreen`.
re-prompts unconditionally for DESTRUCTIVE work and exposes revocation.

**Storage.**

| Concern | Technology |
|---|---|
| Settings | Preferences DataStore (`theme_mode`, last provider/model) |
| Secrets | `EncryptedSharedPreferences` backed by the Android Keystore |
| Conversations & messages | Room `NeuronDatabase` **v5** — `conversations`, `messages`, `tasks`, `memory` (migrations 1→5) |
| Provider configs | JSON in app-private storage (keys excluded) |
| Attachments | app-private files + metadata columns |
| Workspaces | `filesDir/workspaces/<id>` |
| Local models | `filesDir/local-models/` |
| Local perf / routing | `filesDir/local-perf.json`, `filesDir/local-routing-rules.json` |

## 13. Local AI (on-device inference)

Local models are **just another `AIProvider`** — there is no parallel inference
path. The same agent loop, tool executor, context assembly and budgets apply;
the GGUF's declared context length drives the window exactly like a cloud
context window.

```
data/local/
├── GgufReader.kt             # bounded GGUF header/metadata parser (magic, arch,
│                             #   quantisation, context length) — format, not extension
├── LocalEngineLoader.kt      # JNI side: single-active load, streaming generation,
│                             #   tokens/sec benchmark, runtime backend discovery
├── LocalModelRecord.kt       # persisted record + load-state lifecycle
├── LocalModelRepository.kt   # models dir, import validation, ticks, orchestration
├── HfHubClient.kt            # free HF Hub API: GGUF search + repo files (size, sha256)
├── ModelDownloadManager.kt   # progress, pause/resume (Range), Wi-Fi gate, sha256,
│                             #   restart survival
├── ModelTransferService.kt   # foreground service so downloads survive leaving the screen
├── RecommendedModels.kt      # curated catalog with min-RAM guidance + device fit
├── LocalModelRouter.kt       # capability-aware routing per turn
├── LocalRoutingRules.kt      # per-model "use for text/tools/vision" rules
├── LocalThrottlePolicy.kt    # pure thermal/battery policy → threads, GPU, tokens
├── DeviceHealthMonitor.kt    # thermal status/headroom + battery + power-save watcher
├── PromptPrefix.kt           # pure KV prefix-reuse decision
├── CpuTopology.kt            # pure big/little classification + thread math
├── LoadMemoryBudget.kt       # RAM-fit estimate before a load
├── ContextTrimmer.kt         # on-device window trimming
├── ChatTemplateRenderer.kt   # GGUF chat template → prompt text
├── LocalPromptOptions.kt     # per-model prompt options
├── VisionProjector.kt        # mmproj discovery (which projector belongs to a model)
└── LocalAiProvider.kt        # the AIProvider implementation
```

Design rules:

- **Capability-honest:** the chat template decides tool support, the
  architecture decides vision, the declared context length is capped for phones.
  Vision is only claimed when an mmproj projector is actually present next to the
  GGUF; the image then goes through llama.cpp's `mtmd` encoder. Unsupported input
  is refused with an actionable reason; everything else is degraded visibly.
  The resolution (model, window, degradations, live throttle) is emitted as the
  first timeline row and persisted with the answer.
- **Single-active engine:** the previous model is fully unloaded before a new one
  loads, enforced in Kotlin and native code.
- **mmap weights:** llama.cpp maps the model file; weight bytes are never
  executed.
- **Integrity:** downloads verify sha256 against the Hub's LFS oid; mismatches
  delete the file. Imports validate GGUF magic and header.
- **Native build:** `app/src/main/cpp` pins a llama.cpp commit and builds via
  CMake with `-O3` and `GGML_CPU_ALL_VARIANTS` (one optimised kernel set per ISA
  level — armv8.0, dotprod, i8mm, SVE — plus KleidiAI; the best match is
  dlopen'd at load) and runtime backend discovery. Vulkan is a runtime-loaded
  backend (arm64, flash attention + Q8_0 KV cache); every GPU load retries once
  on CPU, so failures degrade to slower, never to broken. If the fetch fails at
  build time the bridge compiles to a stub and local inference reports itself
  unavailable.
- **Thermal/battery:** `DeviceHealthMonitor` publishes one snapshot; the pure
  `LocalThrottlePolicy` turns it into the load actually used (threads, GPU veto,
  token ceiling) with a one-line reason in Settings and in the chat timeline.
  The throttle applies at the next load on purpose — reloading mid-generation
  would abort an answer being read.
- **Prompt-prefix reuse:** the bridge keeps a shadow copy of the tokens in
  sequence 0, trims to the shared prefix with `llama_memory_seq_rm`, and decodes
  only the new tail. Image turns bypass reuse and clear the shadow copy.
- **Big-core threading:** `CpuTopology` reads per-core peak frequencies and
  threads the fast cluster; the thermal cap still wins.
- **Per-model settings:** custom instructions, routing rules, context window and
  answer-length overrides, GPU/thread choice, load/unload, benchmark, delete.
- **Debug console:** engine build info, device memory, model files, llama.cpp's
  log, live `CodingEngineTelemetry` counters + `CodingEngineSelfTest` probes,
  and `CrashRecorder` (last-resort capture for native crashes that Kotlin cannot
  catch).

## 14. Rendering

- Hand-rolled Markdown parser + renderer: headings, lists, quotes, tables,
  links, code blocks with copy and basic syntax highlighting.
- LaTeX via `ru.noties:jlatexmath-android` with graceful fallback.
- Native rich cards (`RichRecommendationSet`): image, year/meta, badge,
  description, key-fact rows, status with tone, source links. Validated by
  `RichItemsParser` before anything renders, persisted with the message.
- Native comparison surfaces (`ComparisonUiBlock`): `side_by_side`,
  `feature_table`, `score`, `pros_cons` and an interactive `priority` card.
  `ComparisonBlocksParser` (pure Kotlin, fully unit-tested) accepts type/key
  synonyms, caps every list and string, and only lets http(s) image URLs
  through. Each block is stored as a `ComparisonPlacement(anchor, block)` in
  `MessageMetadata.comparisonBlocks`, and `ComparisonLayout.segments()` splits
  the answer at those anchors so text and cards interleave in reading order.
- Card images: `EntityImageResolver` (implemented by `WikipediaImageResolver`)
  turns a phrase into a real public image — keyless, TTL/LRU cached, bounded
  requests. `ImageQuery.variants()` tries the full phrase first and then
  progressively simpler ones (parentheticals/years, descriptive tails, generic
  category words removed, first words only), because a model phrase like
  "Motorola mid-range smartphone (2024)" matches no encyclopedia article.
  Comparison cards look up both `imageQuery` and the option title; rich cards
  look up the item title. The ViewModel keeps the resolved map **and** the
  normalized misses in `StateFlow`s shared by live and persisted messages, so
  `SmartEntityImage` (backed by `NeuronAsyncImage` using `rememberAsyncImagePainter`) shows shimmer only while a
  lookup is actually in flight and then settles on a neutral tile — a
  permanent shimmer used to read as "the image never renders". The resolver
  keeps success/miss/failure counters for the Debug console. A half-streamed
  fenced block is stripped by `ComparisonBlocksParser.splitPendingStream()` and
  replaced with a skeleton, so raw JSON never reaches the bubble.
- **A2UI (agent-authored UI):** a port of `a2ui-project/a2ui` (Apache-2.0).
  `core/a2ui/A2uiProtocol.kt` parses the streamed messages (v1.0 plus the
  v0.8/0.9 wire shapes), keeps `A2uiSurface` component maps and data models,
  resolves `@path` bindings and `@call` functions, and expands `ChildList`
  templates over data lists. `core/a2ui/A2uiCatalog.kt` is the prompt text the
  model reads. `ui/a2ui/A2uiSurfaceView.kt` is the Compose adapter: basic
  catalog widgets plus `FileCard`, `FileList`, `CodeCard` and
  `DocumentPreview`. A fenced `a2ui` block becomes `MdBlock.A2ui` and renders in
  place; a partially streamed block shows a placeholder, never raw JSON.
  Buttons dispatch one user turn (`A2uiActionRequest`), form widgets write back
  into the surface data model, and `Modal` opens its content in a dialog.
- **In-app file viewer:** `ui/files/FileRefs.kt` resolves storage-relative,
  absolute, `file://`, `content://` and https targets via fast O(1) short-circuit
  probing (`findFirstExistingFile` with 250ms bounded search fallback, skipping
  scoped-storage FUSE media trees) and `shareUriCache`, pre-warmed asynchronously
  in `GeneratedDocumentCard`, `PresentedFileBundleCard`, `Generated3DAssetCard`,
  and `A2uiSurfaceView` so Open/Save/Share taps respond immediately; `ui/files/FileViewer.kt`
  (`FileViewerHost` above every route) renders code with `SyntaxHighlighter`,
  HTML on a WebView **Preview** tab with a **Code** tab, images full width, and
  hands anything else to another app through `FileProvider`. Downloads go to
  the public `Downloads` collection.
- Reply spacing: `ResponseSpacing` presets (compact / comfortable / relaxed /
  airy). Line spacing and paragraph gap are **separate** values:
  `ReplySpacingProfile(paragraph, list, gap)` scales line height for prose and
  lists while `gap` scales only the space between blocks. There is **no
  user-facing spacing setting**: the model chooses paragraph, list and gap
  values per reply through `ui.reply_spacing`, and every message stores the
  effective values in metadata. Line heights are applied with
  `LineHeightStyle(trim = None)` so the extra leading is visible on the first
  and last line as well.
- **3D Studio (`studio3d-web` & `Studio3DPresentationGate`):** Bundled
  offline Three.js + Manifold CSG + Jolt Physics + Smart-Poly sculpting engine
  (`loftWatertight`, `taperedLathe` apex pole-collapse + arc-length UVs,
  `SimplifyModifier` decimation, `bevelEdges`, `panelLines` procedural maps,
  seamless object-space triplanar shaders, `skyPmremCache` with isolated
  scratch-scene `Sky` baking + `isEnvironmentHelper` filtering, adaptive CSM shadow
  bias/far scaling, MatCap Stage 1 clay + collision/floating wireframe highlights,
  `patch` <30ms incremental transforms/materials + `autoFix` pre-present cleanup,
  staged-GLB WebView auto-rehydration + empty-export guard + `.obj` `NEURON_MAT`
  round-trip hints in `Studio3DEngineManager` & `VideoAndIO`,
  plus `spacecraft`/`weaponProp`/`furniture`/`completeVehicle`/`vehicleShell`
  builders and `studio.attach`/`allowOpenShell` helpers). `SpatialGates` runs
  position-welded (`1e-5`) topology checks separating hard `errors` from
  warnings, BVH connectivity BFS for floating detection (`snapDelta`), and
  penetration + overlap-ratio tolerances (`suggestedNudgeB`), while
  `Studio3DPresentationGate` enforces quality thresholds, topology integrity
  (strict manifold on `.stl`/`.3mf`), and Stage 2 env-only quick verification
  before `studio3d.present`.
- Connectors UI: `ConnectedAppsScreen` is built per service (Gmail, Drive,
  Docs, Sheets) — each card has its own brand icon, its own connect button and
  the accounts that can use it, several accounts per service, and
  confirmation before a disconnect. `GoogleService.requestScopes()` asks only
  for that service plus whatever the install already holds. Service cards use
  the official Gmail/Drive/Docs/Sheets brand PNGs. A diagnostics card shows the
  installed APK's signing SHA-1 (the Android OAuth client must match it), the
  web client and backend in use, the last sign-in error, the last connect
  failure, the last Worker rejection and a
  live backend probe; the same facts appear in the Debug console together with
  the in-app `DiagnosticsLog` feed and image counters.

## 15. Security and privacy

- **Secrets & Global Secrets Vault:** `SecureCredentialStore` wraps the Android Keystore
  (AES256-GCM master key); `GlobalSecretsVault` exposes encrypted named
  secrets under Settings → Personal Intelligence without ever returning plaintext
  values to AI tools, prompts, or persisted action logs (`listForAi`,
  write-only `secrets.save`, blind `{{SECRET:NAME}}` sink resolution,
  anti-exfiltration `CommandGuard`, and `redact()` scrubbing across raw, trimmed,
  Base64, URL-encoded, and reversed variants).
- **Redaction:** every log line passes through `redactSecrets()`, masking values
  of `key|token|secret|password|credential|authorization`. All logging goes
  through the `Logger` facade.
- **Sandbox:** file tools cannot escape their root — the shared-storage root the
  user explicitly granted (*All files access*) or an attached workspace; every
  path is canonicalised, `../` and absolute escapes are rejected. Attachments
  are copied into app-private storage, shared-storage URIs are never handed to
  tools or providers.
- **Prompt injection:** all page-derived text is fenced and declared as data;
  the browser bridge cannot call tools.
- **Consent:** destructive operations always re-prompt; side-effect browser
  actions always ask; the terminal toggle is explicit standing consent that the
  agent cannot flip itself.
- **Network & SSRF protection:** `network_security_config.xml` restricts cleartext HTTP strictly to loopback (`127.0.0.1` / `::1` / `localhost`) for local engines/servers, `SafeUrlGuard` + `SafeHttp` enforce public-IP DNS verification and a 3-redirect cap across web, media, YouTube caption, and watchdog fetches, and `McpTools` gates `STDIO` server config/calls on `Capability.TERMINAL`.
- **Workspace boundary defaults:** per-chat workspace isolation defaults to `allowOutsideWorkspace = false` and `askPermissionOutsideWorkspace = true`.
- **Backups:** `allowBackup` is `false` (`backup_rules.xml` and `data_extraction_rules.xml` exclude backup/device-transfer export); Android Keystore (`SecureCredentialStore`) holds encrypted secrets exclusively.

## 16. Testing

A JVM suite of 400+ tests (`./gradlew testDebugUnitTest`), organised by package:

- `data/provider` — wire codec, streaming, tool-sequence repair, model
  capabilities, long conversations
- `data/agent` — tool loop integration (including continuation-after-reply and
  marker cleanup), tool executor timeouts/retries, plain-text tool-call parsing
- `core/studio3d`, `data/studio3d`, `data/tool` — headless 3D models, `Studio3DPresentationGate`, markers, discovery & step mapping tests (`Studio3DModelsTest`), safe tools, workspace tools, browser tools, patch guards, rich items, reply spacing, arithmetic evaluator
- `data/web` — keyless engines, search pipeline, page extraction/ranking
- `data/workspace` — sandbox boundaries and concurrency
- `data/terminal` — session lifecycle, timeouts, cancellation
- `data/task`, `data/permissions`, `data/memory` — state machines and scopes
- `data/local` — GGUF parser, hub client, downloads, routing rules, throttling,
  prefix reuse, topology, memory budget, template rendering, recommended models
- `context/*` — budget, ranking, compaction, providers, orchestrator
- `ui/chat` — context engine and context assembly

## 17. Key decisions

| Decision | Reasoning |
|---|---|
| Kotlin + Compose, single module | Modern declarative UI; package-level boundaries are enough for this size |
| minSdk 26 | Adaptive icons + `java.time` without desugaring; covers ~97 % of devices |
| Material 3, light-first | Product default is light; dark is first-class but secondary |
| Manual DI (`AppContainer`) | Explicit, inspectable, zero reflection; Hilt migration stays trivial |
| Values-not-exceptions tool results | Agent loops must reason about failure as data |
| One chat, capabilities as tools | No duplicate runtimes; the user never chooses a "mode" |
| Keyless search engines | No paid API, no backend; queries leave the user's own device |
| One file root per chat | Device storage after the user grants *All files access*, or an attached workspace — never arbitrary paths |
| Local model = just another provider | One agent loop, one context pipeline, one budget path |
| Extractors and policies kept pure | `LocalThrottlePolicy`, `CpuTopology`, `PromptPrefix`, `WebContentSanitizer` are unit-testable without Android |
| AI-owned reply presentation | Spacing and rich cards are chosen by the model through validated tools, not global settings |
| Automatic Deep-Think & Verification | Complexity, coding/3D depth, high thinking effort, and pre-delivery verification escalate automatically in runtime/routing with no manual UI button |

## 18. Phase status

| Phase | Contents | Status |
|---|---|---|
| 0 — Foundation | Layering, design system, abstractions, shell | ✅ |
| 1 — Core | Providers, streaming chat, Markdown + LaTeX, Room, agent loop, permissions, tasks | ✅ |
| 2 — Advanced agent | Workspace, terminal, coding tools, browser, web search, memory, context engine | ✅ |
| Local AI | GGUF import/Hub, downloads, GPU/CPU variants, vision via mmproj, thermal policy, prefix reuse, routing rules, instructions | ✅ |
| Next | Retrieval (FTS) wired into the orchestrator, cache/debug UI, speculative decoding | 🔜 |
