# Neuron-AI

An on-device **AI agent platform for Android**, built with **Kotlin** and
**Jetpack Compose**.

Neuron-AI is not a chat wrapper: it is one chat surface where a real agent can
search the web, read pages in an embedded browser, use a sandboxed workspace,
run shell commands, edit code, build and test projects, remember durable facts,
and — with Local AI — run a GGUF model entirely on the phone with no API key and
no network at inference time.

Current release: **2.0.0** (`versionCode` 15, `minSdk` 26, `compileSdk` 34, `targetSdk` 28).

---

## What ships today

### One chat, every capability

There is exactly **one** chat screen. Coding, terminal, browsing, searching and
memory are *tools of the same agent* inside a normal conversation — no separate
"coding chat", "browser chat" or "search chat", and no second runtime.

- Streaming answers over any OpenAI-compatible endpoint, or from an on-device
  GGUF model, through the same provider interface.
- Agent activity timeline rendered inline in the conversation: ✓ / ✗ / ⟳ step
  rows with the query, command or path each step used, plus short narration —
  never chain-of-thought.
- **A reply does not end the turn.** If the model answers with a promise
  ("Let me check that profile…") instead of doing the work, the loop sends the
  reply back so the announced tool actually runs. Only the model decides when to
  stop, and the nudge budget is bounded so a model that only ever promises still
  finishes.
- **No internal tool-log junk in the bubble.** Markers such as
  `[used tool: …]` / `[tool result] …` are stripped wherever they appear, the
  visible buffer is replaced with the cleaned text, and a reply made only of
  those artifacts is re-requested instead of shown.
- Message actions: copy, retry, regenerate, edit & resend; a message typed while
  the agent is working is queued and shown as `⏳ Queued: …` with undo.
- **Lossless Stop & Crash-Safe Checkpoints:** pressing Stop (or hitting an unexpected error / crash / background process kill) freezes the turn at the point it reached — live steps, streamed text, rich cards, images, documents, and 3D assets checkpoint continuously to Room SQLite (`liveDraftMessageId` + `CrashRecorder` flush) and reopen cleanly with a one-tap **Continue** bar (in-flight steps marked failed, mirrored task marked `CANCELLED`).
- AI-generated chat titles (2–3 words) with an offline heuristic fallback, pin,
  rename, search and delete in the drawer / conversations screen.
- Per-conversation model selection from the top bar, including on-device models
  with a live loading state.

### Chat controls (the `+` sheet)

| Control | What it does |
|---|---|
| **Camera / Photos / Files** | Attach images or documents. Text-like files and PDFs are flattened into the prompt; attached images/videos are exposed to the agent by `attachmentId` so `image.analyze` / `video.analyze` can inspect them even with non-vision models. |
| **Terminal** | Per-chat AI shell access, **OFF** by default. ON is standing consent for the agent's commands (a catastrophic-command guard still applies). With it OFF, shell/coding tools raise a real permission dialog. |
| **Browser** | Per-chat browsing tools, **ON** by default. Read-only tools need the toggle; clicking, typing and selecting always ask for explicit permission. |
| **File access** | Nothing to attach: the agent's files, terminal and coding tools work on the whole device storage (Downloads, Documents, DCIM, project folders) once Settings → Storage access has **All files access**. |

Switching a capability creates the conversation lazily, so a brand-new chat
starts with the same composer from the first frame.

### Agent tools

Every tool is registered in one registry and exposed to the model with a JSON
schema; no tool logic lives in the UI.

| Domain | Tools |
|---|---|
| Basics & Discovery | `tool.search` (on-demand BM25+synonym tool finder loading deferred specialized schemas dynamically + `Found tools` timeline cards), `time.now`, `math.evaluate`, `text.stats` |
| Files (workspace / sandbox) | `fs.read`, `fs.search` (workspace-aware in chat, sandbox root otherwise) |
| Workspace | `fs.list`, `fs.readfile`, `fs.writefile`, `fs.mkdir`, `fs.rename`, `fs.move`, `fs.copy`, `fs.delete`, `fs.searchfiles`, `fs.metadata` |
| Web (Engine A — Fast Extraction) | `web.search` (keyless multi-engine), `web.read` (table-aware + JS shell detector + extracted page image list), `web.read_batch` (parallel multi-URL reader), `image.search` (web image search with `query`/`queries`, or `pageUrl` to list a page's real images) |
| Images & Video | `image.analyze` (on-device ML Kit object detection, labels, OCR, dominant colors, dimensions/format; accepts `attachmentId`, `path`, direct image `url`, or webpage `url`), `video.analyze` (YouTube metadata/chapters/transcript; local/attached/direct video metadata + sampled-frame ML Kit detection/OCR) |
| Google | `google.drive.*`, `google.gmail.*`, `google.sheets.*`, `google.docs.*`, `google.slides.*`, `google.calendar.*` — thin proxies; every Google call runs on the connector Worker (`backend/`). Settings → Connected Apps links each service separately (Gmail, Drive, Docs, Sheets, Slides, Calendar), supports multiple Google accounts, and shows backend health diagnostics |
| GitHub | `github.user.get`, `github.repo.search`, `github.repo.get`, `github.repo.readme`, `github.issues.list`, `github.issues.create`, `github.pulls.list`, `github.file.get` — on-device GitHub REST API connector with secure Keystore PAT storage |
| Live Browser & Localhost Server | `browser.open`, `browser.read` (Main-Looper thread-safe Chromium WebView Set-of-Marks `[1]`..`[n]` + Shadow DOM + modal-first DOM index + scroll metrics + JS console error capture), `browser.find`, `browser.links`, `browser.click` (numeric `id`, CSS `selector`, label `description`, double-click `count`, or multi-target `targets`), `browser.type`, `browser.select`, `browser.scroll` (AI-controlled exact `pixels`, `percent`, `pages`, `toId`/`toSelector`/`toText`, `containerSelector`, scroll-settle), `browser.wait` (`url`, `text`, `textGone`, `selector`, `idle`, `waitMs`), `browser.tabs`, `browser.batch` (up to 25 chained steps per turn with `delayBeforeMs`/`delayAfterMs`, conditional `whenUrl`/`whenText`/`whenSelector`, `multi_click`, `fill_form`, `optional`), `browser.download`, `browser.downloads`, plus `web.serve` / `web.servers` / `web.stop_server` (embedded HTTP/1.1 localhost static & SPA server so the AI can deploy and test websites live in the Chromium browser) |
| Terminal, Python & Device Control | `terminal.run`, `python.run` (`WarmRuntimeExecutor` pre-warmed persistent Python 3 JSON-RPC & bash workers with in-process `/workspace` VFS path mapping, `NO_COLOR=1`/ANSI stripping, and live CLI binary caching; per-secret tool scopes & `$NEURON_SECRET_<NAME>` env-var injection + `CommandGuard` exfiltration blocking + `SpilloverResultStore` redaction), `code.read`, `code.grep`, `code.glob`, `code.outline`, `code.repo_map` (persistent incremental `.neuron/repo_map.json` workspace map injected on turn 1), `code.edit`, `code.patch` (`PreSaveSyntaxGuard` staged syntax validation & `.editorconfig`/`ruff`/`prettier`/`ktlint` `PostEditFormatter`), `code.diff`, `code.rollback` (durable `.neuron/checkpoints/` restore & dry-run preview), `code.diagnostics`, `code.definition`, `code.references`, `code.rename` (`LspClientManager` lazy Termux stdio LSP pool with 4-min idle shutdown & graceful static/symbol fallback), `code.audit` (static security/diff scanner for hardcoded secrets, SQLi, CMDi, path traversal, deserialization, empty catches & resource leaks), `code.build`, `code.test` (`BuildAndTestOutputParser` structured failure summaries + `affected` test targeting), `verify.ui` (post-edit web health & Android logcat/`uiautomator` verification), `device.run_playbook` (3.5-5.5s single-call WhatsApp/SMS/Telegram/Dial/Maps/YouTube state machine via local `ContactsContract` + chooser-free deep links + `CompletableDeferred` Accessibility events + self-healing selectors), `device.vscreen_control`, `device.screen_inspect`, `device.screenshot`, `device.tap`, `device.swipe`, `device.type_text`, `device.key_press`, `device.batch`, `device.apps_and_tasks`, `device.system_control`, `adb.devices`, `adb.connect`, `adb.logcat`, `adb.app_inspect`, `adb.shell` — powered by **Settings → Device Control & Virtual Screen** (`ADB / Shizuku / Root` + Agent-VScreen engine) |
| Memory | `memory.remember`, `memory.recall`, `memory.forget` |
| Presentation & Artifacts | `ui.present` (AI-controlled universal card/file presenter with `placement`: `"top"`, `"inline"`, `"bottom"`, or `[[present:<slotId>]]` prose markers + `Presenting …` / `Presented …` timeline tracking), `ui.rich_items`, `ui.show_images`, `ui.compare`, `ui.reply_spacing`, `ui.ask_question`, clean ```` ```html_app ```` (edge-to-edge full-screen Viewer with unified status-bar fit, **3-dot menu** for Preview/Code/Console/Versions, Reload, Export & deduplicated File cards), **instant pre-warmed `FileRef` resolution/URIs** (`findFirstExistingFile` fast O(1) path lookup + bounded 250ms fallback + `shareUriCache` + Compose `LaunchedEffect`/`produceState` pre-warming on Open/Save/Share buttons), streaming `/local_asset` 3D file viewer, **unlimited native in-chat diagrams** (theme-adaptive ```` ```svg ```` vector engine + offline ```` ```mermaid ```` flowchart & sequence renderer), AI-controlled ```` ```mindmap ````, ```` ```geometry ```` / ```` ```3d ```` (smooth 32-segment curved & composite solids: `ellipsoid`, `capsule`, `hollow_cylinder`, `revolve`, `parts`, zero vertex-dot clutter, plus un-fenced/escaped JSON recovery), ```` ```chart ````, ```` ```timeline ````, native **Chemistry Visual Suite** (**Electron Dot / Lewis** ```` ```electron_dot ```` / `$$\lewis{...}$$`, **Organic Structures & Reactions** ```` ```chem_structure ```` / ```` ```molecule ```` / `$$\chemfig{...}$$`, **Bohr Atom Shells** ```` ```atom ```` / `$$\atom{...}$$`), full KaTeX + `mhchem` inline/display LaTeX with Compose `BaselineShift` sub/superscripts (`120^\circ`, `p_z`, `\AA`, `\ce{...}`, `\pu{...}`, `\sqrt[n]{x}`, `\binom`, `\[...\]`, `aligned`), crash-safe hold-to-select across AI replies (`SelectionContainer` + `DisableSelection` isolation), equal-weighted A2UI Row metrics/cards |
| Document Studio | `doc.create` — generates real PDF, Word (`.docx`), Excel (`.xlsx`), and `.csv` reports (preserving leading underscores in filenames, supporting `tableHeaders`/`headers` aliases, validating non-empty CSVs) quietly on disk until the AI presents them via `ui.present` (or `present=true`) + one-tap message-to-PDF export |
| Headless 3D Studio | `studio3d.build_scene` (plus <30ms incremental `patch` transforms/materials/`*_L`/`*_R` mirror sync + `autoFix` pre-present cleanup & decimation, mega-batch `environment` + `autoInspect`, optional `finalize:false` lazy GLB serialization, `referenceImagePath` aspect guide), `studio3d.set_environment` (`skyPmremCache` with scratch-scene `Sky` baking, adaptive CSM shadow bias/far scaling, `shadowQuality: 'soft'|'crisp'`, conditional water state & ground/stage-disc suppression over waves), `studio3d.physics_and_animate` (typed Jolt/keyframe schemas, `studio.anim.preset`, `studio.ik.solve`, `studio.vfx`), `studio3d.inspect` (fast 512×512 Stage 1 clay geometry preview + collision/floating wireframes + Halton 6-frame Temporal Studio Render+ fallback & adaptive vision rubric), `studio3d.render_video` (hardware-accelerated WebCodecs AV1/H.264 MP4 + particle stepping), `studio3d.import_export` (companion `.mtl` PBR round-trip on `.obj` & 3D-print `printCheck` overhang/volume/filament audit on `.stl`/`.3mf`), `studio3d.present` — bundled pre-warmed Vite/WASM Three.js PBR/CSM/Reflector/SSR/N8AO engine (`StudioFeatures.ts`: `studio.mat.weathering`, `DecalGeometry` `studio.decal`, FBM `studio.terrain` + `studio.instancedScatter`, `studio.annotate` GLB hotspot pins, static draw-call batching, 48MB LRU procedural texture cache), streaming `/local_asset` viewer with Explode Assembly slider & clickable hotspot pins, and `Studio3DPresentationGate` |
| Encrypted Secrets & Config Tools | `secrets.list`, `secrets.save`, `secrets.delete`, `http.request` (`GlobalSecretsVault`: write-only/blind `{{SECRET:NAME}}` & `secretRefs` injection + anti-exfiltration `CommandGuard` & multi-encoding redactor across raw/trimmed/Base64/URL/reversed forms), `providers.list/configure/toggle`, `omniroute.status/manage`, `voice.status/configure/download_model` — letting the AI manage providers, OmniRoute, Voice/Speech engines, Sherpa-ONNX downloads, and authenticated REST calls blindly without ever seeing secret values, with dedicated timeline cards (`Secrets`, `AI Providers`, `OmniRoute`, `Voice & Speech`, `API Request`) |
| Study & Quiz Arena | `study.create_deck`, `study.list_decks`, `study.due_cards` (SM-2 flashcards), `quiz.create`, `quiz.history` (timed MCQ & Mock Test Arena with negative marking) |
| Linux & Termux Runtime | Dedicated 2-screen **Environment Setup** (**Screen 1: Permissions** for Storage/Mic/Notifications with channel-ready system/Settings permission flow; **Screen 2: Packages** focused on Termux `~32 MB archive · ~160 MB unpacked` bootstrap, fast download speed, automatic Python/Git/`curl`/`jq` essentials, second-stage dpkg configuration, **Copy Logs** button, and background **RuntimeInstallService** live progress-bar notifications), **authentic `termux/termux-app` interactive Terminal** (`com.termux.view.TerminalView` + geometric pixel-aligned `TerminalRenderer` for crisp Box Drawing / Block Elements / Braille TUIs + debounced IME resizes + `TerminalEmulator` + `TerminalSession` + `libtermux.so` C PTY launching native `login` -> `bash -l`, full VT100/xterm-256color, alternate screen `nano`/`vim`/`htop`, selection handles, pinch-to-zoom, sticky extra keys + `FN` F1–F10 keys, and multi-session drawer including AI TUI sessions), **AI interactive PTY TUI tools** (`terminal.tui_start`, `terminal.tui_send`, `terminal.tui_read`, `terminal.tui_resize`, `terminal.tui_list`, `terminal.tui_close` via `TuiAutomationCodec`), **native `com.neuron.ai` Termux runtime (`ShellMode.NATIVE_TERMUX`, zero PRoot)** backed by `libneuron_pty.so`, `libtermux-exec-ld-preload.so`, and custom APT repo (`MythroniX24/neuron-termux-repo`), with automatic PRoot Termux fallback, CA injection, and pinned rootless APT defaults |
| Security & Vault Backup | Dedicated **Encrypted Chat Backup** screen (`.neuron` **NRV2** dual-layer AES-256-GCM + 310k PBKDF2-SHA512 + random length obfuscation) |
| OmniRoute Local Router | Dedicated **OmniRoute** screen in AI Providers (background foreground-service installer with live notification progress bar, native Android HTTPS `.tgz` download & JVM extraction stripping `devDependencies`/`optionalDependencies` & desktop/native addons when prebuilt `dist/server.js` exists with `--omit=dev --omit=optional`, Termux `XDG_CACHE_HOME` & `process.platform` runtime shims, **direct standalone `dist/server.js`/`server-ws.mjs` fast-boot** with web dashboard enabled on `127.0.0.1` + automatic non-headless health verification for **Open Website** + `CookieManager` & load-error banner in `LiveBrowserScreen`, fast parallel mirror & **user-collapsible** Debug Check console with Copy Logs, **searchable selective model checklist** fetching `/v1/models` and saving only user-selected models, auto-start on launch, and Dashboard launch), plus **Multi-Key** & **Multi-Account Antigravity OAuth** automatic failover across providers |
| Per-Chat Workspace & Coding IDE | Chat top-right **Workspace IDE** with strict per-chat `allowOutsideWorkspace` / PRoot storage isolation enforcement, **Back to Chat** button, clean uncluttered full-width **Code Editor** + inline **pinch-zoom Image Viewer (including `.svg`) & Video Player** tabs (`EditorTabKind.IMAGE`/`VIDEO`) + smooth **85% slide-over File Explorer drawer**, organized IDE Tools menu (**Quick Open File**, **Code Snippets**, **Document Statistics**, Go-To-Line, Symbol Outline, Diagnostics, Formatter, Undo/Redo, Copy Path, Bottom Terminal Drawer), Copy/Cut/Paste/Duplicate, and SAF file+folder upload |
| Agent Team | `team.run` — spawns 2–4 parallel specialist sub-agents concurrently with live Team Progress cards |
| Auto Model Intelligence | Virtual **`Auto`** router in chat restricted strictly to models active in the user's chat model selection list + redesigned **Settings → Model Intelligence** (`core/intelligence/` + `data/intelligence/`): NadirClaw + LiteLLM hybrid orchestration (`ModelTierRegistry` with 2025–2026 frontier/flagship/coder tiers + speed/effort priors, dynamic **Auto Effort/Thinking Control** choosing `off`/`minimal`/`low` for simple chat and `high`/`max` for complex tasks, **Effort-Variant Collapsing** unifying split gateway IDs like `-low`/`-high` into one model with an effort selector, per-`(provider, model, effort)` output-only `tok/s` measurement including answer + thinking + tool-call tokens and excluding input/cached tokens, `AdaptiveBandit` Beta(α,β) Thompson Sampling + Hinglish/English `TurnSignalDetector` + mid-task stalled tool loop escalation, `SessionPinCache`, `HeuristicResponseVerifier`), 24-way parallel discovery, background **LiveBench** + **OpenRouter** + **Hugging Face** enrichment, 6 routing modes, hedged parallel fallback (`1.1s` hedge + `6.5s` first-token watchdog), and adaptive telemetry |
| Automations & Context | `watchdog.*` monitors, advanced AI worker scheduling (`schedule.create` supporting `interval`, `daily` `atTime`, `once` `delaySeconds`, `maxRuns`, constraints; `schedule.send_self` autonomous self-requests with full app tools; `schedule.run_now`, `schedule.history`, `schedule.list/update/delete`), `chat.search`, `android.*` context tools |

The tool loop alternates freely between reasoning, tool calls and short progress
notes, with a 24-step budget, concurrent execution for batches of safe read-only
tools, per-turn caching and stale-cache invalidation on writes, failed-call
signature blocking + repeat-tool pivot guards, and a system prompt that
answers directly when tools are unnecessary and forbids repeating an identical
failed call or claiming success it did not observe.

### Comparison surfaces (any topic)

When you ask "which one is better", the answer is not a Markdown table. The
model calls `ui.compare` with typed blocks and they render natively, in order,
interleaved with its prose — for phones, apps, AI models, plans, tools, places,
anything:

| Block | Renders |
|---|---|
| `side_by_side` | two equal cards: image, title, pill label, key facts |
| `feature_table` | borderless Feature / Option A / Option B table |
| `score` | two score cards, higher score highlighted, `Winner` pill |
| `pros_cons` | green Pros card beside a red/crimson Cons card |
| `priority` | interactive radio choices; picking one shows the tailored recommendation |

Images never come from the model's imagination: each option carries either a
verified `imageUrl` or an `imageQuery` phrase, which the app resolves to a real
public image (keyless, cached) in the ViewModel. While an image is loading the
card shows a shimmer, and a miss leaves a neutral placeholder — the two cards
stay symmetrical. A half-streamed block is hidden behind a compact skeleton, so
raw JSON brackets never appear in the chat. Blocks are persisted with the
message, so history renders identically after a restart.

### Web search — Perplexica multi-mode engine (keyless, on your own connection)

- **Hybrid Image Search & Rich Visual Gallery Engine**:
  - **Keyless multi-engine image resolution** (`WikipediaImageResolver`, `MultiEngineImageParsers`, and `SearxngImageEngine`): races **Bing Images Async**, **Yandex Images** (`data-state` JSON + `avatars.mds.yandex.net`), **SearXNG `categories=images`** (auto-racing dynamically refreshed public `searx.space` instances), **Wikidata Knowledge-Graph `P18`** canonical portraits, **Wikipedia REST/Search** (`pithumbsize=960`), **Flickr**, **Pexels**, **Openverse**, and **Wikimedia Commons** (`iiurlwidth=960`).
  - **Exact-Match Consensus Reranking, Canonical Deduplication & Liveness Verification**: preserves top engine visual rank, boosts multi-engine consensus and full token coverage, gates canonical entity portraits so modifier-heavy visual queries keep exact scene/variant photos, collapses resized/cropped duplicates via `ImageQuery.canonicalUrlKey`, and runs a parallel `HEAD` check (`0.9s` timeout) to promote fast CDN thumbnails or drop dead URLs.
  - **Rich Media Gallery** (`MediaGalleryCard`): interactive **Collage**, **Slide** (horizontal carousel), and **Masonry** (staggered 2-column grid) view modes, cross-tile deduplication so duplicate photos never appear in collages/sliders, bounded 1080p HD hardware-backed decoding + jitter-free loading placeholders in `NeuronAsyncImage`, and full-screen zoomable inspection.
- **Webpage image extraction + analysis**: `web.read` / `browser` snapshots / `image.search` with `pageUrl` list real image URLs from the page markup or live DOM (`img src`, lazy `data-src`/`data-original`, `srcset`, `og:image`/`twitter:image`); any listed image or attachment can then be inspected on-device with `image.analyze` (ML Kit labels, object detection with bounding boxes, offline OCR, palette, dimensions/MIME).
- Powered by the open-source search architecture of **[Perplexica](https://github.com/ItzCrazyKns/Perplexica)**:
  - **Fast Search mode** (`mode: "fast"`): instant 1-2s lookup, parallel engine queries, top deduped snippets.
  - **Deep Research mode** (`mode: "deep"`): autonomous multi-query decomposition (3–5 targeted queries), parallel fan-out across engines, deep Readability page scraping, and high-density factual extraction.
  - The AI autonomously selects whether a request needs a fast fact check or a deep multi-angle investigation.
- **Keyless multi-engine fan-out**: queries run concurrently across **SearXNG** JSON endpoints, **DuckDuckGo** HTML, **Bing** HTML, and **Mojeek** without needing any paid search API keys.
- **Interactive Sources Viewer**:
  - Whenever the agent conducts a web search, an interactive **"Sources · N"** pill appears at the bottom-right of the reply.
  - Tapping it opens the **Sources Sheet** showing all visited links, domain names, site favicons, and content excerpts.
  - Tapping any source card opens it directly in Google Chrome / default Android browser.
- Per-provider circuit breakers, a 10-minute TTL cache, and cross-corroboration reranking.
- Pages are fetched with a 512 KB cap, extracted to readable text, and fenced as
  `<<<UNTRUSTED_WEB_DATA>>>` so page content is treated as data — never as
  instructions (prompt-injection defense).
- Sources come back as `[n]` indices and are persisted with message metadata, so
  citations stay permanently attached to the answer that used them.

### Memory & Notifications

- Curated & transparent: the model saves durable, non-secret user preferences,
  choices, and project details via `memory.remember`, rendered in chat as an
  expandable `Updating memory…` / `Updated memory` card showing the saved entry.
- Scopes: USER_PREFERENCE (global), PROJECT (per workspace), TASK/CONVERSATION
  reserved. The scope is fixed by the conversation context — the model cannot
  choose or read another scope.
- `MemorySecretFilter` rejects API keys, tokens, passwords and JWTs outright.
- Settings → Personal Intelligence → Memory lets you inspect, add, edit, delete
  entries, clear everything, or toggle memory on/off.
- Settings → Personal Intelligence → **Global Secrets** lets you store encrypted API keys/tokens (or inspect/edit keys saved blindly by AI) backed by `GlobalSecretsVault` and Keystore AES-256-GCM with per-secret tool scope ACLs (`http.request`, `providers.configure`, `voice.configure`, optional `terminal.run` / `python.run`). AI sees only secret names; `terminal.run`/`python.run` inject scoped `$NEURON_SECRET_<NAME>` env vars blindly without raw interpolation, `CommandGuard` blocks exfiltration vectors, and `GlobalSecretsVault` + `SpilloverResultStore` redact raw, Base64, URL-safe Base64, Hex, URL-encoded, reversed, and escaped variants.
- Settings → Notifications controls when AI notifications fire (minimized vs
  always, on completion/error) and lets you customize the AI's notification style
  and rules. `AgentNotificationSummary` generates AI-authored notification
  headlines/bodies (with `ParallelOrchestrator.pickFastSummaryModel` backup fallback,
  `<think>` stripping, and Neuron 5-node "N" synapse silhouette `ic_stat_neuron` notification icon), `AppUpdateManager` defers NotificationChannel creation until onboarding completes (`POST_NOTIFICATIONS` permission stays manual on Setup), while
  `AiNaming` generates concise 2–3 word AI chat titles without copying prompt openings verbatim.
- **Projects, Hybrid Search & Permission Persistence:**
  - Dedicated **Projects** screen (`AppDrawer` → **Projects**) lets you create projects with custom **Name**, **Project Knowledge** (instructions + attached reference documents), strictly isolated **Project Secrets** (accessible only inside that project's chats), and a bound **Project Workspace** synced automatically into the Code & File Editor and project chats. Project chats appear in the normal side panel with their Project Name shown underneath alongside standalone non-project chats.
  - Top-right side-panel **Search** button opens a fast **AI-optimized Search Screen** (`Bm25ChatSearchEngine` Okapi BM25 + SQLite `messages_fts` FTS4 + optional `multilingual-e5-small` RRF ranking) searching chat titles and inside message bodies with highlighted snippets and project filters.
  - Bottom side-panel bar places an icon-only **Settings** trigger alongside a blue rounded **New chat** button. Tool **Permission Mode** (`Strict / Smart / Auto`) persists across app restarts in DataStore/boot preferences.

### Files, terminal and coding

- The file tools' root is the shared-storage root (`/storage/emulated/0`) once
  the user grants **All files access** in Settings → Storage access; an
  explicitly attached workspace (`filesDir/workspaces/<id>`) takes precedence
  when one exists. Every path is canonicalised and checked, so `../` and
  absolute escapes are rejected (covered by tests).
- The `+` sheet no longer asks for a workspace: the agent reads and edits any
  file the user owns, like a computer assistant would.
- Reads run concurrently; every mutation serialises behind a per-workspace
  `Mutex`, so two agent tasks can never interleave writes on one project.
- `code.read` reads line-numbered slices with read-before-overwrite tracking (`fs.writefile` refuses blind overwrites of unread large files); `code.grep` / `code.glob` / `code.outline` / `code.repo_map` index workspaces cleanly into `.neuron/repo_map.json`; `code.edit` & `code.patch` combine 4-tier fuzzy matching, multi-file atomic patching, `PreSaveSyntaxGuard` (staged validation before disk writes), and `PostEditFormatter` (`.editorconfig` + optional `ruff`/`prettier`/`ktlint`); `code.rollback` restores durable `.neuron/checkpoints/` snapshots; `code.diagnostics` / `code.definition` / `code.references` / `code.rename` run via `LspClientManager` (with automatic static/symbol fallback when Termux LSP servers are absent); `code.audit` scans diffs for security & reliability hazards; `code.build` / `code.test` structure compiler/test errors via `BuildAndTestOutputParser` (`affected` or `full` scope); `verify.ui` verifies live Chromium pages (`HTTP >=400`, JS errors, layout overflow) or Android app launches (`pidof`, logcat crash/ANR, `uiautomator`).
- The terminal panel is a draggable bottom sheet over the chat: real
  `/system/bin/sh` sessions with streamed stdout/stderr, exit codes, history,
  copy, and stop. The user panel and the agent share the same session per
  conversation.
- **Settings → ADB Wireless** is a dedicated screen for real on-device ADB
  setup: one-tap `android-tools` install (via available `pkg`/`apk`/`apt-get`),
  live `adb version`/`adb devices -l` status, a short interactive guide that
  opens Android's Wireless Debugging settings, two-port pair + connect form
  (pairing port/code vs. connect port), disconnect-all, and live copyable
  command/device logs. The `adb.*` agent tools stay available once the runtime
  is ready and the device is paired/connected.

### Local AI — no key, no cloud

Run GGUF models on the phone through a bundled llama.cpp bridge.

- Import a `.gguf` file or search the **Hugging Face Hub** (free API, no key)
  with a variant/quantisation picker, download progress, **pause/resume**,
  Wi-Fi-only gate, sha256 verification and restart survival (foreground service
  keeps downloads alive off-screen).
- Curated recommended list with RAM-fit guidance; single-active model with mmap
  loading and per-model benchmark (tokens/sec).
- **Capability-honest routing:** the GGUF's own chat template decides tool
  support, its architecture decides vision, its declared context length is
  capped for phones. Vision is only claimed when a real **mmproj projector**
  sits next to the model — then images go through llama.cpp's `mtmd` encoder.
  The routing resolution (model, window, degradations, throttle) is the first
  row of the live timeline.
- **Per-model settings:** custom instructions appended to the system prompt,
  "use this model for" routing rules (text / tools / vision), context window and
  answer-length overrides, GPU (Vulkan) and CPU-thread choice, load/unload,
  benchmark, delete.
- **Performance:** per-ISA CPU kernel variants (KleidiAI, dotprod/i8mm/SVE —
  best match dlopen'd at load), Vulkan GPU offload with flash attention and Q8_0
  KV cache plus automatic CPU fallback, big-core threading, KV prompt-prefix
  reuse so only the new part of a conversation is re-processed.
- **Thermal/battery aware:** thermal status/headroom, battery and power-save are
  read and the *next* answer is throttled (fewer threads, GPU off, shorter
  answers) instead of melting down mid-sentence.
- **Debug console:** engine build info, device memory, model files,
  llama.cpp's own log, live **Coding Engine** telemetry (context dedup/spillover/precompute,
  stuck detection, argument repairs, turn checkpoints, Plan/Act shell guard) with
  a one-tap `Test Coding Engine` self-test suite, plus last-resort crash reports
  (native crashes included).
- **Plan vs Act & Turn Checkpoints:** one-tap `Plan` / `Act` mode pill in the
  composer keeps planning strictly read-only (`plan.write` / `plan.submit` +
  `PlanShellCommandGuard` for read-only inspection) with automatic `high`
  effort bump, while `WorkspaceCheckpointManager` enables one-tap turn undo on
  AI file edits.

### Providers

- **Unified 44-provider catalog:** Browse and configure providers from a single
  clean catalog grouped by OAuth & Free (`Google Antigravity` OAuth PKCE,
  Kilo, Pollinations, OpenCode), Major Labs (OpenAI, Anthropic Claude, Google
  Gemini, DeepSeek, xAI, Mistral, Cohere, Qwen, Kimi, GLM, Yi), Gateways &
  Cloud (OpenRouter, Groq, Together, Fireworks, Cerebras, SambaNova, DeepInfra,
  SiliconFlow, Chutes, Venice, Requesty, AIML, Featherless, Baseten, Kluster,
  Scaleway, Azure AI Foundry, Cloudflare Workers AI, Replicate, Perplexity,
  NVIDIA NIM, Hugging Face, GitHub Models, Hyperbolic, Novita), and Local &
  Custom (Ollama, LM Studio, vLLM, Custom OpenAI-compatible).
- Add / edit / test / delete providers, fetch or enter model IDs manually,
  custom headers, per-provider tool-calling and vision flags.
- API keys live in the **Android Keystore** (`SecureCredentialStore`); if the
  keystore cannot initialise, the store degrades to in-memory and never falls
  back to plain text.
- Input validation happens before the request: an image attached to a non-vision
  model is refused with a model-selection hint.

### Tasks and permissions

- Tasks screen: live status, activity, progress, waiting-for-permission state,
  retry for failures, stop for running work. Transitions are persisted to Room
  and stale RUNNING rows are recovered as FAILED after a restart.
- Risks are graded SAFE / ELEVATED / DESTRUCTIVE. DESTRUCTIVE work (and anything
  carrying `FILESYSTEM_DELETE`) always re-prompts; grants can be remembered for
  once / session / workspace / always and are revocable.

### In-App Updates

- **Direct GitHub release updates:** Queries the latest release from the repository,
  compares versions via semantic versioning, and notifies when an update is available.
- **Dedicated Update screen (`Settings → Check for Updates`):** Current vs latest
  version comparison, release date, asset download size, and full Markdown changelog
  notes.
- **Direct in-app installation:** Streams `.apk` downloads into cache with live
  byte and percentage progress, then prompts the Android Package Installer via `FileProvider`.
- **One-time launch popup:** Alert prompt on app launch offering "Update Now" and
  "Later" options, appearing strictly once per release tag.
- **System notifications:** Alerts the user when a new release is published and
  tracks background download progress.

### Rendering

Hand-rolled Markdown (headings, lists, quotes, tables, links, code blocks with
syntax highlighting and copy), LaTeX via `jlatexmath-android`, native rich
recommendation cards with images/badges/key facts/links, and AI-chosen reply
spacing applied separately to paragraphs and lists.

**Stable chat layout.** The first-open hero lives in its own inset-aware
viewport instead of a `LazyColumn` item, chat side margins are constant across
hero/live/persisted states, and list bottom padding accounts for navigation-bar
and IME insets so opening the keyboard or finishing a turn never shifts the
conversation or brings the hero back over messages.

**A2UI — agent-authored UI.** The reply can carry a fenced `a2ui` block: JSON
that describes UI, which the app renders with native Compose widgets instead of
text. That is how the agent composes arbitrary cards — file cards, file lists,
code cards, document previews, image galleries, forms, dashboards, buttons —
inside the conversation. The protocol is a port of
[a2ui-project/a2ui](https://github.com/a2ui-project/a2ui) (Apache-2.0); see
[A2UI.md](A2UI.md).

**Files in chat.** A file card shows the type tile, name and size/type line with
a status chip. Tapping it opens the file in-app: code and text with syntax
highlighting and copy, HTML on a real **Preview** tab (with the source beside
it), images full-screen. Anything the app cannot display opens in another app,
and every card downloads to `Downloads`. Close is top-left, download top-right.

---

## Building

Requirements: **JDK 17**, Android SDK 34, **NDK + CMake 3.22** (for the bundled
llama.cpp bridge; install via SDK Manager → SDK Tools). If the llama.cpp sources
cannot be fetched at build time the bridge compiles to a stub, the app reports
local inference as unavailable, and all cloud features keep working.

```bash
./gradlew assembleDebug        # debug APK → app/build/outputs/apk/debug/
./gradlew testDebugUnitTest    # JVM unit tests (400+ tests)
./gradlew assembleRelease      # release APK (signed only when the env vars below exist)
```

Or open the project in Android Studio and press Run. Local builds pick up
signing from `NEURON_KEYSTORE_PATH`, `NEURON_KEYSTORE_PASSWORD`,
`NEURON_KEY_ALIAS` and `NEURON_KEY_PASSWORD`; without them the release build is
simply unsigned.

## CI and releases

`.github/workflows/android-ci.yml` runs on every push/PR to `main`, on `v*` tags
and on manual dispatch:

| Job | Output |
|---|---|
| `build-debug` | runs `testDebugUnitTest`, builds the debug APK, uploads **`neuron-ai-debug-apk`** |
| `build-release` | builds `assembleRelease` (signed when the four keystore secrets exist, otherwise unsigned) and uploads **`neuron-ai-release-apk`** |
| `attach-to-release` (tags only) | attaches the release APK to the GitHub Release for the tag |

Artifacts are under **Actions → android-ci**. Install the release APK rather
than the debug one: same app, properly signed, far fewer Play Protect warnings.
"Install unknown apps" is still required for any APK installed outside the Play
Store — that is an OS rule.

Signed release APKs are also attached to
[GitHub Releases](https://github.com/MythroniX24/neuron-ai-app/releases), and
because they share one signing key each release installs straight over the last
one. See [SIGNING.md](SIGNING.md) for the one-time keystore setup.

## Project layout

```
app/src/main/
├── java/com/neuron/ai
│   ├── core/      domain contracts & models (no Android UI deps)
│   │              └── a2ui/  A2UI protocol core + catalog prompt
│   ├── data/      implementations: providers, agent, tools, db, web, local AI…
│   ├── context/   context orchestration pipeline (budget, rank, compaction)
│   ├── di/        AppContainer — explicit manual dependency graph
│   └── ui/        Compose screens, ViewModels, design system, Markdown
│                  ├── a2ui/  A2UI → Compose adapter (cards, forms, files)
│                  └── files/ in-app file viewer (code, HTML preview)
├── cpp/           llama.cpp bridge (CMake, pinned upstream)
└── res/           resources, adaptive icons
```

Detailed design: [ARCHITECTURE.md](ARCHITECTURE.md) · context pipeline:
[CONTEXT_ARCHITECTURE.md](CONTEXT_ARCHITECTURE.md) · release signing:
[SIGNING.md](SIGNING.md) · agent UI protocol: [A2UI.md](A2UI.md) ·
agent/CI rules: [AGENTS.md](AGENTS.md).

## Testing

A JVM suite of 400+ tests covers the provider wire protocol and streaming,
tool-call parsing (including plain-text/Qwen markup recovery), the agent tool
loop (continuation-after-reply and marker cleanup included), tool executor
timeouts and retries, permissions, tasks, the workspace sandbox and concurrency,
terminal sessions, web search/generation, memory, the context pipeline, the GGUF
parser and the whole local-model stack (routing, throttling, prefix reuse,
downloads, recommended models). `./gradlew testDebugUnitTest` runs them all.

## Roadmap

| Phase | Focus | Status |
|---|---|---|
| **0 — Foundation** | Architecture, design system, abstractions, shell | ✅ |
| **1 — Core Neuron-AI** | Real providers, streaming chat, Markdown + LaTeX, Room, agent tools, permissions, tasks | ✅ |
| **2 — Advanced Agent** | Workspace, terminal, coding tools, browser, web search, memory, context engine | ✅ |
| **Local AI** | GGUF import/Hub, downloads, GPU/CPU kernels, vision via mmproj, thermal policy, prefix reuse, per-model routing rules, custom instructions | ✅ |
| **Next** | Speculative decoding, per-model context experiments, voice live-call mode | 🔜 |

### Automations, Knowledge Base (RAG), MCP & Artifact Studio

- **Scheduled AI Workers & Watchdogs** (`WorkManager` + Room `scheduled_tasks`): Schedule one-shot or recurring background AI prompts via `schedule.create` / `schedule.update` / `schedule.delete` (bounded child chain depth `MAX_CHAIN_DEPTH`, non-transient failure short-circuit, SSRF-guarded URL checks in `watchdog.*`). Each worker runs with full agent tools, saves results to chat, notifies via AI Notifications, and renders a human-readable timeline card inside chat.
- **Offline Knowledge Base & Chat History RAG** (`PdfTextExtractor` + `RagRepository` + `RagScorer`): Extract text from PDFs (`pdfbox-android`), Markdown, and code files cleanly in **Personal Intelligence → Knowledge Base**, or query all indexed docs and past conversations via `rag.search` / `rag.index_file` (plus automatic indexing for attached PDFs).
- **MCP Client** (`McpClient` + `McpServerManager` + `McpTools`): Connect remote Streamable HTTP/SSE or local Stdio MCP servers in **Personal Intelligence → MCP Servers**, or let the AI add/edit/delete/use MCP tools (`mcp.add_server`, `mcp.update_server`, `mcp.call_tool` as `ELEVATED`, `STDIO` servers gated on `Capability.TERMINAL`, `mcp.delete_server`, and synced `mcp.<server>.<tool>`) with clean human-readable expandable timeline cards.
- **Artifact Studio** (`ArtifactStudioDialog` + `StudioBundleBuilder`): Open any code block or `html_app` (including multi-file ````html_app:index.html` / ````css:style.css` / ````js:app.js` projects) in full-screen **Preview / Code / Console** studio with live JS console output, inline editing, and 1-tap `.zip` export & share.
- **Interactive Charts, Mind-Maps & Vector Shapes** (`InteractiveChartCard`, `InteractiveMindMapCard`, `InteractiveDiagramCard`): Native touch-interactive Bar / Line / Pie / Donut charts with value callouts, pan/zoom collapsible Mind-Maps (````mindmap`), and AI-controlled Vector Shapes & Geometry canvases (````geometry` with `crescent`/`moon`, `star`, `heart`, `ring`, `ellipse`, `regular_polygon` N-gons, SVG `paths`, `circles`, `arcs`, `vectors`, viewport auto-fit, collision-free label halos, and `options` visibility toggles).
- **Live Chat Activity Drawer**: Conversation drawer highlights chats where an AI agent task is currently running with an inline pulsing indicator alongside clean long-press chat actions.
- **Share-to-Neuron, Offline OCR & Home Widget**: Receive shared links/text/images/PDFs via the Android Share Sheet (`MainActivity`), scan image-only PDFs and screenshots 100% offline with ML Kit Text Recognition (`OcrTextExtractor`, `rag.ocr_image`), and launch quick Ask / Voice / Schedules from the Android Home Screen widget (`NeuronQuickWidgetProvider`).
- **Virtual Screen & Full Phone Automation** (`VirtualScreenEngine` + `VScreenDisplayService` adapted under MIT License from [Agent-VScreen](https://github.com/kilolonion/agent-vscreen)): Hosts a shell-owned privileged Virtual Display across **Shizuku**, **ADB Wireless**, or **Root** while keeping your main screen free; launches real installed apps using your existing accounts/data (`device.launch_app`), injects low-latency Binder touch/swipe/key/text events (`device.tap`, `device.swipe`, `device.type_text`, `device.key_press`, 25-step `device.batch`), inspects UI hierarchies via optional read-only `NeuronAccessibilityService` or `uiautomator` (`device.screen_inspect`), captures live PNG frames directly to vision (`device.screenshot`), manages tasks/apps/system volume & brightness (`device.apps_and_tasks`, `device.system_control`), and cleanly separates **Device Control Setup** (`ADB / Shizuku / Root`) from dedicated **Virtual Screen**, **Telemetry & Logs**, and **Virtual Screen Settings** sub-screens.
- **Smart Android Device Tools** (`DeviceTools`): Live battery/RAM/storage/thermal/network check (`device.status`), clipboard (`device.clipboard_read`, `device.clipboard_write`), Android Alarm & Timer intents (`device.set_alarm`, `device.set_timer`), installed app launcher (`device.launch_app`), and offline PNG QR generation (`device.qr_generate`).

## License

TBD — all rights reserved until a license is chosen.
