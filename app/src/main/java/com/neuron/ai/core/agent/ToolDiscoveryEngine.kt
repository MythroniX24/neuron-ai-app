package com.neuron.ai.core.agent

import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.ToolSpec
import kotlin.math.min

/**
 * Pure, unit-tested On-Demand Tool Discovery Engine (`tool.search` + deferred tool loading).
 *
 * Instead of flooding every LLM request with 70–90+ bloated tool JSON schemas (~8k–12k tokens),
 * only [CORE_ALWAYS_LOADED_IDS] + tools unlocked via [TOOL_SEARCH_ID] (or already used in the
 * conversation) are sent upfront. The LLM receives a compact domain directory in the system
 * prompt (~180 tokens) and calls `tool.search` whenever it needs specialized tools.
 */
object ToolDiscoveryEngine {

    const val TOOL_SEARCH_ID = "tool.search"
    const val DEFER_THRESHOLD = 16
    const val MAX_UNLOCKED_TOOLS = 64
    const val UNLOCKED_MARKER_PREFIX = "UNLOCKED_TOOLS:"

    /**
     * Compact everyday tools always available on Step 1 without needing discovery.
     * Specialized domains (Browser, Google Workspace, GitHub, ADB/Device, Doc Studio,
     * Study/Quiz, Schedules, Watchdogs, Memory/History, RAG, MCP, Team Swarm, Media, UI)
     * load dynamically via `tool.search`.
     */
    val CORE_ALWAYS_LOADED_IDS: Set<String> = setOf(
        TOOL_SEARCH_ID,
        "web.search",
        "web.read",
        "fs.list",
        "fs.readfile",
        "fs.writefile",
        "code.read",
        "code.grep",
        "code.glob",
        "code.edit",
        "terminal.run",
        "python.run",
        "plan.write",
        "plan.read",
        "plan.submit",
        "ui.ask_question",
        "ui.present"
    )

    private val COHERENT_DOMAIN_BUNDLES: List<List<String>> = listOf(
        listOf("browser.open", "browser.read", "browser.click", "browser.type", "browser.scroll", "browser.batch", "verify.ui"),
        listOf("studio3d.build_scene", "studio3d.set_environment", "studio3d.inspect", "studio3d.physics_and_animate", "studio3d.render_video", "studio3d.import_export", "studio3d.present"),
        listOf("doc.create", "ui.present"),
        listOf("code.outline", "code.patch", "code.diff", "code.rollback", "code.repo_map", "code.audit", "code.diagnostics", "code.definition", "code.references", "code.rename", "code.build", "code.test"),
        listOf("adb.devices", "adb.connect", "adb.logcat", "adb.shell", "verify.ui"),
        listOf("device.run_playbook", "device.vscreen_control", "device.launch_app", "device.screen_inspect", "device.screenshot", "device.tap", "device.swipe", "device.type_text", "device.key_press", "device.batch", "device.apps_and_tasks", "device.system_control", "android.contacts_search"),
        listOf("secrets.list", "secrets.save", "secrets.delete", "http.request"),
        listOf("providers.list", "providers.configure", "providers.toggle", "omniroute.status", "omniroute.manage"),
        listOf("voice.status", "voice.configure", "voice.download_model")
    )

    /** Returns coherent companion tool IDs so partial unlocks never strand an interactive workflow. */
    fun atomicBundleFor(toolId: String): List<String> =
        COHERENT_DOMAIN_BUNDLES.firstOrNull { toolId in it } ?: listOf(toolId)

    private val DOMAIN_CATEGORIES: List<Pair<String, (String) -> Boolean>> = listOf(
        "browser" to { id -> id.startsWith("browser.") || id.startsWith("web.serve") || id == "web.servers" || id == "web.stop_server" || id == "verify.ui" },
        "web" to { id -> id.startsWith("web.") || id == "image.search" },
        "files" to { id -> id.startsWith("fs.") },
        "code" to { id -> id.startsWith("code.") || id == "verify.ui" },
        "terminal" to { id -> id == "terminal.run" || id == "python.run" || id.startsWith("terminal.tui_") },
        "google" to { id -> id.startsWith("google.") },
        "github" to { id -> id.startsWith("github.") },
        "adb" to { id -> id.startsWith("adb.") },
        "device" to { id -> id.startsWith("device.") || id.startsWith("android.") },
        "docs" to { id -> id.startsWith("doc.") },
        "study" to { id -> id.startsWith("study.") || id.startsWith("quiz.") },
        "memory" to { id -> id.startsWith("memory.") || id == "search_memory" },
        "history" to { id -> id == "chat.search" || id == "search_conversations" || id == "search_messages" || id == "get_conversation" || id == "get_message_context" },
        "schedule" to { id -> id.startsWith("schedule.") },
        "watchdog" to { id -> id.startsWith("watchdog.") },
        "media" to { id -> id == "image.analyze" || id == "video.analyze" || id == "image.search" },
        "studio3d" to { id -> id.startsWith("studio3d.") },
        "ui" to { id -> id.startsWith("ui.") },
        "team" to { id -> id.startsWith("team.") || id == "parallel_execute" },
        "rag" to { id -> id.startsWith("rag.") },
        "skills" to { id -> id.startsWith("skill.") },
        "secrets" to { id -> id.startsWith("secrets.") || id == "http.request" },
        "providers" to { id -> id.startsWith("providers.") || id.startsWith("omniroute.") },
        "voice" to { id -> id.startsWith("voice.") },
        "mcp" to { id -> id.startsWith("mcp.") },
        "plan" to { id -> id.startsWith("plan.") },
        "basics" to { id -> id in setOf("time.now", "math.evaluate", "text.stats") }
    )

    private val CATEGORY_DISPLAY_NAMES = mapOf(
        "browser" to "Browser & Local Server",
        "web" to "Web Search & Images",
        "files" to "Workspace Files",
        "code" to "Code Editing & Build",
        "terminal" to "Terminal & Python",
        "google" to "Google (Gmail/Drive/Docs/Sheets/Slides/Calendar)",
        "github" to "GitHub",
        "adb" to "ADB Debugging",
        "device" to "Device, Virtual Screen, Phone Automation & Android",
        "docs" to "Document Studio (PDF/DOCX/XLSX/CSV)",
        "study" to "Flashcards & Quizzes",
        "memory" to "Long-Term Memory",
        "history" to "Past Chat & Message Search",
        "schedule" to "Schedules & Self-Workers",
        "watchdog" to "Watchdog Monitors",
        "media" to "Image OCR & Video Analysis",
        "studio3d" to "3D Studio (Models, Physics, Water, Path-Tracing & Video)",
        "ui" to "Rich Cards, Comparisons & Galleries",
        "team" to "Sub-Agent Teams & Parallel DAG",
        "rag" to "Knowledge Base (RAG)",
        "skills" to "Personal Skills",
        "secrets" to "Global Secrets Vault & Blind HTTP",
        "providers" to "AI Providers & OmniRoute Gateway",
        "voice" to "Voice & Speech (STT/TTS + Model Downloads)",
        "mcp" to "External MCP Servers",
        "plan" to "Plan Mode",
        "basics" to "Time, Math & Text Stats"
    )

    /**
     * Bidirectional intent & synonym map (English + Hinglish) so natural user/agent queries
     * accurately surface the right tool IDs even when wording differs from technical IDs.
     */
    private val SYNONYM_EXPANSIONS: Map<String, List<String>> = mapOf(
        "email" to listOf("google.gmail", "mail", "send", "read", "draft", "thread"),
        "mail" to listOf("google.gmail", "email", "send", "read", "draft"),
        "gmail" to listOf("google.gmail.send", "google.gmail.read", "google.gmail.search", "google.gmail.draft"),
        "drive" to listOf("google.drive", "google.drive.list", "google.drive.read", "google.drive.search"),
        "spreadsheet" to listOf("google.sheets", "doc.create", "xlsx", "csv", "excel"),
        "excel" to listOf("doc.create", "google.sheets", "xlsx", "csv"),
        "xlsx" to listOf("doc.create", "google.sheets"),
        "csv" to listOf("doc.create", "google.sheets"),
        "pdf" to listOf("doc.create", "rag.index_file", "rag.search"),
        "word" to listOf("doc.create", "docx", "google.docs"),
        "docx" to listOf("doc.create", "google.docs"),
        "document" to listOf("doc.create", "google.docs", "rag."),
        "report" to listOf("doc.create"),
        "slides" to listOf("google.slides"),
        "ppt" to listOf("google.slides"),
        "presentation" to listOf("google.slides"),
        "calendar" to listOf("google.calendar", "event", "meeting", "schedule"),
        "meeting" to listOf("google.calendar"),
        "event" to listOf("google.calendar"),
        "browser" to listOf("browser.open", "browser.read", "browser.click", "browser.type", "browser.scroll", "browser.batch", "browser.wait"),
        "website" to listOf("browser.open", "browser.read", "web.serve", "web.read", "web.search"),
        "webpage" to listOf("browser.open", "browser.read", "web.read"),
        "click" to listOf("browser.click", "browser.batch", "browser.read"),
        "form" to listOf("browser.type", "browser.select", "browser.batch"),
        "login" to listOf("browser.open", "browser.type", "browser.click", "browser.batch"),
        "scroll" to listOf("browser.scroll"),
        "download" to listOf("browser.download", "browser.downloads"),
        "server" to listOf("web.serve", "web.servers", "web.stop_server", "mcp."),
        "localhost" to listOf("web.serve", "web.servers", "web.stop_server", "browser.open"),
        "host" to listOf("web.serve"),
        "adb" to listOf("adb.devices", "adb.connect", "adb.logcat", "adb.app_inspect", "adb.shell"),
        "logcat" to listOf("adb.logcat", "adb.devices"),
        "phone" to listOf("device.run_playbook", "device.vscreen_control", "device.screen_inspect", "device.tap", "device.swipe", "device.type_text", "device.batch", "device.launch_app", "device.", "adb.", "android."),
        "android" to listOf("device.run_playbook", "device.vscreen_control", "device.screen_inspect", "device.tap", "device.swipe", "device.batch", "device.", "adb.", "android."),
        "device" to listOf("device.run_playbook", "device.", "adb.", "android."),
        "vscreen" to listOf("device.run_playbook", "device.vscreen_control", "device.screen_inspect", "device.screenshot", "device.tap", "device.swipe", "device.type_text", "device.batch", "device.apps_and_tasks"),
        "virtual" to listOf("device.run_playbook", "device.vscreen_control", "device.launch_app", "device.screen_inspect", "device.screenshot", "device.batch"),
        "whatsapp" to listOf("device.run_playbook", "android.contacts_search", "device.vscreen_control", "device.launch_app", "device.batch"),
        "telegram" to listOf("device.run_playbook", "android.contacts_search", "device.launch_app", "device.batch"),
        "sms" to listOf("device.run_playbook", "android.contacts_search", "device.batch"),
        "call" to listOf("device.run_playbook", "android.contacts_search"),
        "dial" to listOf("device.run_playbook", "android.contacts_search"),
        "contact" to listOf("android.contacts_search", "device.run_playbook"),
        "contacts" to listOf("android.contacts_search", "device.run_playbook"),
        "maps" to listOf("device.run_playbook", "device.launch_app"),
        "youtube" to listOf("device.run_playbook", "device.launch_app"),
        "playbook" to listOf("device.run_playbook", "device.batch"),
        "send" to listOf("device.run_playbook", "google.gmail.send", "device.tap"),
        "screen" to listOf("device.screen_inspect", "device.screenshot", "device.vscreen_control", "device.tap", "device.swipe"),
        "screenshot" to listOf("device.screenshot", "device.screen_inspect"),
        "tap" to listOf("device.tap", "device.batch", "device.screen_inspect"),
        "swipe" to listOf("device.swipe", "device.batch", "device.screen_inspect"),
        "automate" to listOf("device.vscreen_control", "device.batch", "device.screen_inspect", "device.tap", "browser.batch"),
        "volume" to listOf("device.system_control"),
        "brightness" to listOf("device.system_control"),
        "alarm" to listOf("device.set_alarm"),
        "timer" to listOf("device.set_timer", "schedule."),
        "clipboard" to listOf("device.clipboard_read", "device.clipboard_write"),
        "copy" to listOf("fs.copy", "device.clipboard_write"),
        "paste" to listOf("device.clipboard_read"),
        "qr" to listOf("device.qr_generate"),
        "app" to listOf("device.launch_app", "device.apps_and_tasks", "device.screen_inspect", "adb.app_inspect"),
        "battery" to listOf("device.status", "android."),
        "notification" to listOf("android."),
        "schedule" to listOf("schedule.create", "schedule.send_self", "schedule.list", "schedule.run_now", "schedule.update", "schedule.delete", "google.calendar"),
        "cron" to listOf("schedule.create", "schedule.list", "schedule.send_self"),
        "remind" to listOf("schedule.create", "device.set_alarm", "device.set_timer"),
        "reminder" to listOf("schedule.create", "device.set_alarm"),
        "monitor" to listOf("watchdog.", "adb.logcat"),
        "watchdog" to listOf("watchdog."),
        "flashcard" to listOf("study.create_deck", "study.list_decks", "study.due_cards"),
        "study" to listOf("study.create_deck", "study.list_decks", "study.due_cards", "quiz.create"),
        "quiz" to listOf("quiz.create", "quiz.history"),
        "mcq" to listOf("quiz.create"),
        "exam" to listOf("quiz.create", "study."),
        "memory" to listOf("memory.remember", "memory.recall", "memory.forget", "search_memory"),
        "remember" to listOf("memory.remember", "memory.recall"),
        "forget" to listOf("memory.forget"),
        "history" to listOf("search_conversations", "search_messages", "get_conversation", "get_message_context", "chat.search"),
        "conversation" to listOf("search_conversations", "get_conversation", "chat.search"),
        "chat" to listOf("search_conversations", "search_messages", "get_conversation", "chat.search"),
        "message" to listOf("search_messages", "get_message_context", "google.gmail.send"),
        "recall" to listOf("memory.recall", "search_memory", "search_conversations", "search_messages"),
        "image" to listOf("image.search", "image.analyze", "ui.show_images", "rag.ocr_image"),
        "photo" to listOf("image.search", "image.analyze", "ui.show_images"),
        "picture" to listOf("image.search", "image.analyze", "ui.show_images"),
        "ocr" to listOf("image.analyze", "rag.ocr_image"),
        "video" to listOf("video.analyze"),
        "youtube" to listOf("video.analyze"),
        "patch" to listOf("code.patch", "code.edit"),
        "diff" to listOf("code.diff", "code.audit"),
        "symbol" to listOf("code.outline", "code.definition", "code.references", "code.rename"),
        "outline" to listOf("code.outline", "code.repo_map"),
        "diagnostics" to listOf("code.diagnostics", "code.audit"),
        "lsp" to listOf("code.diagnostics", "code.definition", "code.references", "code.rename"),
        "definition" to listOf("code.definition"),
        "references" to listOf("code.references"),
        "audit" to listOf("code.audit"),
        "security" to listOf("code.audit"),
        "verify" to listOf("verify.ui", "code.test"),
        "rollback" to listOf("code.rollback"),
        "repo" to listOf("github.repo.search", "github.repo.get", "github.repo.readme", "code.repo_map"),
        "build" to listOf("code.build", "terminal.run"),
        "tui" to listOf("terminal.tui_start", "terminal.tui_send", "terminal.tui_read", "terminal.tui_resize", "terminal.tui_list", "terminal.tui_close"),
        "interactive" to listOf("terminal.tui_start", "terminal.tui_send", "terminal.tui_read"),
        "pty" to listOf("terminal.tui_start", "terminal.tui_send", "terminal.tui_read", "terminal.tui_close"),
        "vim" to listOf("terminal.tui_start", "terminal.tui_send", "terminal.tui_read"),
        "nano" to listOf("terminal.tui_start", "terminal.tui_send", "terminal.tui_read"),
        "htop" to listOf("terminal.tui_start", "terminal.tui_read", "terminal.tui_close"),
        "test" to listOf("code.test", "quiz.create"),
        "delete" to listOf("fs.delete", "google.drive.delete", "google.calendar.delete", "schedule.delete", "memory.forget", "mcp.delete_server"),
        "rename" to listOf("fs.rename"),
        "move" to listOf("fs.move", "google.drive.move"),
        "mkdir" to listOf("fs.mkdir"),
        "folder" to listOf("fs.list", "fs.mkdir", "fs.searchfiles"),
        "parallel" to listOf("parallel_execute", "team.run"),
        "team" to listOf("team.run", "parallel_execute"),
        "subagent" to listOf("team.run"),
        "swarm" to listOf("team.run"),
        "dag" to listOf("parallel_execute"),
        "rag" to listOf("rag.search", "rag.index_file", "rag.list_docs", "rag.ocr_image"),
        "knowledge" to listOf("rag.search", "rag.list_docs", "rag.index_file"),
        "skill" to listOf("skill.use", "skill.list", "skill.create", "skill.edit"),
        "mcp" to listOf("mcp.list_servers", "mcp.add_server", "mcp.call_tool", "mcp."),
        "compare" to listOf("ui.compare"),
        "comparison" to listOf("ui.compare"),
        "card" to listOf("ui.rich_items", "ui.compare", "ui.show_images", "ui.ask_question", "study.create_deck"),
        "gallery" to listOf("ui.show_images", "image.search"),
        "question" to listOf("ui.ask_question"),
        "github" to listOf("github.repo.search", "github.repo.get", "github.repo.readme", "github.issues.list", "github.issues.create", "github.pulls.list", "github.file.get", "github.user.get"),
        "repo" to listOf("github.repo.search", "github.repo.get", "github.repo.readme"),
        "issue" to listOf("github.issues.list", "github.issues.create"),
        "pull" to listOf("github.pulls.list"),
        "pr" to listOf("github.pulls.list"),
        "time" to listOf("time.now"),
        "date" to listOf("time.now"),
        "math" to listOf("math.evaluate"),
        "calculate" to listOf("math.evaluate"),
        "stats" to listOf("text.stats"),
        "3d" to listOf("studio3d.build_scene", "studio3d.set_environment", "studio3d.physics_and_animate", "studio3d.inspect", "studio3d.render_video", "studio3d.import_export", "studio3d.present"),
        "studio3d" to listOf("studio3d.build_scene", "studio3d.set_environment", "studio3d.physics_and_animate", "studio3d.inspect", "studio3d.render_video", "studio3d.import_export", "studio3d.present"),
        "model" to listOf("studio3d.build_scene", "studio3d.import_export", "studio3d.inspect"),
        "mesh" to listOf("studio3d.build_scene", "studio3d.import_export"),
        "sculpt" to listOf("studio3d.build_scene", "studio3d.inspect"),
        "car" to listOf("studio3d.build_scene", "studio3d.set_environment", "studio3d.inspect", "studio3d.present"),
        "vehicle" to listOf("studio3d.build_scene", "studio3d.set_environment", "studio3d.inspect", "studio3d.present"),
        "nurbs" to listOf("studio3d.build_scene"),
        "loft" to listOf("studio3d.build_scene"),
        "blender" to listOf("studio3d.build_scene", "studio3d.inspect", "studio3d.set_environment", "studio3d.present"),
        "csg" to listOf("studio3d.build_scene"),
        "render" to listOf("studio3d.inspect", "studio3d.render_video", "studio3d.set_environment"),
        "raytrace" to listOf("studio3d.inspect", "studio3d.set_environment"),
        "pathtrace" to listOf("studio3d.inspect"),
        "water" to listOf("studio3d.set_environment", "studio3d.physics_and_animate"),
        "ocean" to listOf("studio3d.set_environment", "studio3d.physics_and_animate"),
        "waves" to listOf("studio3d.set_environment", "studio3d.physics_and_animate"),
        "physics" to listOf("studio3d.physics_and_animate"),
        "buoyancy" to listOf("studio3d.physics_and_animate", "studio3d.set_environment"),
        "animate" to listOf("studio3d.physics_and_animate", "studio3d.render_video"),
        "animation" to listOf("studio3d.physics_and_animate", "studio3d.render_video", "studio3d.inspect"),
        "hdri" to listOf("studio3d.set_environment"),
        "glb" to listOf("studio3d.import_export", "studio3d.build_scene"),
        "gltf" to listOf("studio3d.import_export"),
        "obj" to listOf("studio3d.import_export"),
        "stl" to listOf("studio3d.import_export"),
        "fbx" to listOf("studio3d.import_export"),
        "usdz" to listOf("studio3d.import_export"),
        "dae" to listOf("studio3d.import_export"),
        "3mf" to listOf("studio3d.import_export"),
        "ply" to listOf("studio3d.import_export"),
        "mp4" to listOf("studio3d.render_video"),
        "camera" to listOf("studio3d.physics_and_animate", "studio3d.set_environment"),
        "present" to listOf("studio3d.present"),
        "secret" to listOf("secrets.list", "secrets.save", "secrets.delete", "http.request"),
        "password" to listOf("secrets.list", "secrets.save", "secrets.delete"),
        "token" to listOf("secrets.list", "secrets.save", "http.request", "providers.configure"),
        "api" to listOf("secrets.list", "http.request", "providers.configure", "voice.configure"),
        "provider" to listOf("providers.list", "providers.configure", "providers.toggle", "omniroute.status", "omniroute.manage"),
        "omniroute" to listOf("omniroute.status", "omniroute.manage", "providers.list", "providers.configure"),
        "voice" to listOf("voice.status", "voice.configure", "voice.download_model"),
        "speech" to listOf("voice.status", "voice.configure", "voice.download_model"),
        "tts" to listOf("voice.status", "voice.configure", "voice.download_model"),
        "stt" to listOf("voice.status", "voice.configure", "voice.download_model"),
        "kokoro" to listOf("voice.download_model", "voice.configure"),
        "whisper" to listOf("voice.download_model", "voice.configure"),
        "http" to listOf("http.request", "secrets.list")
    )

    data class ToolMatch(
        val tool: Tool,
        val category: String,
        val score: Double,
        val paramNames: List<String>,
        val requiredParams: Set<String>
    )

    data class SearchResult(
        val matches: List<ToolMatch>,
        val totalCatalogSize: Int,
        val categoryCounts: Map<String, Int>,
        val isCatalogOverview: Boolean = false
    )

    fun categoryOf(toolId: String): String {
        for ((cat, pred) in DOMAIN_CATEGORIES) {
            if (pred(toolId)) return cat
        }
        return toolId.substringBefore('.', "general").lowercase()
    }

    fun shouldDeferTools(eligibleTools: List<Tool>): Boolean =
        eligibleTools.size > DEFER_THRESHOLD && eligibleTools.any { it.id == TOOL_SEARCH_ID }

    fun selectActiveTools(eligibleTools: List<Tool>, unlockedIds: Set<String>): List<Tool> {
        if (!shouldDeferTools(eligibleTools)) {
            return eligibleTools.sortedBy { it.id }
        }
        return eligibleTools
            .filter { it.id in CORE_ALWAYS_LOADED_IDS || it.id in unlockedIds }
            .sortedWith(compareBy<Tool> { if (it.id == TOOL_SEARCH_ID) 0 else 1 }.thenBy { it.id })
    }

    /**
     * Pre-unlocks high-affinity specialized tools straight on Step 1 when the user's request
     * unmistakably targets a specialized domain (3D Studio, Coding/Build/Test, or Web/Browser),
     * saving round-trips and ensuring the AI sees full engineering/studio schemas immediately.
     */
    fun suggestPreUnlockedToolIds(prompt: String, eligibleTools: List<Tool>): Set<String> {
        if (prompt.isBlank() || eligibleTools.isEmpty()) return emptySet()
        val lower = prompt.lowercase()
        val eligibleIds = eligibleTools.mapTo(HashSet()) { it.id }
        val suggested = LinkedHashSet<String>()

        if (Regex("""\b(3d|studio3d|car|supercar|hypercar|vehicle|sculpt|glb|gltf|stl|obj|usdz|fbx|blender|pathtrace|raytrace|ocean waves)\b""")
                .containsMatchIn(lower)
        ) {
            listOf(
                "studio3d.build_scene",
                "studio3d.set_environment",
                "studio3d.inspect",
                "studio3d.physics_and_animate",
                "studio3d.render_video",
                "studio3d.import_export",
                "studio3d.present"
            ).filterTo(suggested) { it in eligibleIds }
        }
        if (Regex("""\b(code|bug|crash|debug|refactor|implement|test|build|compile|gradle|kotlin|python|script|app|website|webpage|workspace|repo)\b""")
                .containsMatchIn(lower)
        ) {
            listOf(
                "code.outline",
                "code.patch",
                "code.diff",
                "code.build",
                "code.test"
            ).filterTo(suggested) { it in eligibleIds }
        }
        if (Regex("""\b(localhost|host server|serve|browser|webpage|website|html|preview|click|scroll)\b""")
                .containsMatchIn(lower)
        ) {
            listOf(
                "web.serve",
                "web.servers",
                "browser.open",
                "browser.read"
            ).filterTo(suggested) { it in eligibleIds }
        }
        if (Regex("""\b(secret|secrets|password|token|api key|apikey|provider|providers|omniroute|voice|speech|tts|stt|whisper|kokoro)\b""")
                .containsMatchIn(lower)
        ) {
            listOf(
                "secrets.list", "secrets.save", "http.request",
                "providers.list", "providers.configure", "providers.toggle",
                "omniroute.status", "omniroute.manage",
                "voice.status", "voice.configure", "voice.download_model"
            ).filterTo(suggested) { it in eligibleIds }
        }
        return suggested
    }

    fun selectActiveSpecs(specs: List<ToolSpec>, unlockedIds: Set<String>): List<ToolSpec> {
        if (specs.size <= DEFER_THRESHOLD || specs.none { it.id == TOOL_SEARCH_ID }) {
            return specs.sortedBy { it.id }
        }
        return specs
            .filter { it.id in CORE_ALWAYS_LOADED_IDS || it.id in unlockedIds }
            .sortedWith(compareBy<ToolSpec> { if (it.id == TOOL_SEARCH_ID) 0 else 1 }.thenBy { it.id })
    }

    fun extractPreviouslyCalledToolIds(messages: List<ChatMessage>): Set<String> {
        val ids = LinkedHashSet<String>()
        for (msg in messages) {
            msg.toolCalls.forEach { call ->
                if (call.toolId.isNotBlank() && call.toolId != TOOL_SEARCH_ID) {
                    ids += call.toolId
                }
            }
        }
        return ids
    }

    fun extractUnlockedToolIdsFromOutput(output: String): List<String> {
        val markerLine = output.lineSequence()
            .firstOrNull { it.startsWith(UNLOCKED_MARKER_PREFIX) }
            ?: return emptyList()
        return markerLine.removePrefix(UNLOCKED_MARKER_PREFIX)
            .split(',')
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
    }

    fun stripInternalMarkersForUi(output: String): String =
        output.lineSequence()
            .filterNot { it.startsWith(UNLOCKED_MARKER_PREFIX) }
            .joinToString("\n")
            .trim()

    /**
     * Compact catalog directory (~150–250 tokens) telling the AI what deferred domains/tools
     * can be unlocked via `tool.search` without sending all 70+ full JSON schemas upfront.
     */
    fun buildDeferredCatalogHint(
        eligibleTools: List<Tool>,
        currentlyLoadedIds: Set<String>
    ): String {
        if (!shouldDeferTools(eligibleTools)) return ""
        val deferred = eligibleTools.filter { it.id !in currentlyLoadedIds && it.id != TOOL_SEARCH_ID }
        if (deferred.isEmpty()) return ""

        val grouped = LinkedHashMap<String, MutableList<String>>()
        deferred.sortedBy { it.id }.forEach { tool ->
            val cat = categoryOf(tool.id)
            grouped.getOrPut(cat) { mutableListOf() }.add(tool.id)
        }

        return buildString {
            append("[ON-DEMAND TOOL DISCOVERY — `tool.search`]\n")
            append("Only core tools (${currentlyLoadedIds.size}) + `tool.search` are loaded right now so tool choice stays fast and accurate (${deferred.size} specialized tools stay deferred until needed).\n")
            append("Available deferred tool domains (call `tool.search` with `query`, `category`, or `names` to unlock their full schemas immediately for the next step):\n")
            grouped.forEach { (cat, ids) ->
                val displayCat = CATEGORY_DISPLAY_NAMES[cat] ?: cat.replaceFirstChar { it.uppercase() }
                val preview = if (ids.size <= 5) {
                    ids.joinToString(", ")
                } else {
                    ids.take(4).joinToString(", ") + ", … (+${ids.size - 4} more)"
                }
                append("- $cat ($displayCat): $preview\n")
            }
            append("Rule: NEVER guess parameters or claim a capability doesn't exist if it belongs to a domain above — call `tool.search` first!")
        }.trim()
    }

    fun search(
        query: String,
        category: String? = null,
        explicitNames: List<String> = emptyList(),
        tools: List<Tool>,
        limit: Int = 8
    ): SearchResult {
        val boundedLimit = limit.coerceIn(1, 16)
        val normalizedCat = category?.trim()?.lowercase()?.takeIf { it.isNotBlank() && it != "all" }
        val candidates = tools.filter { it.id != TOOL_SEARCH_ID }
        val categoryCounts = LinkedHashMap<String, Int>()
        candidates.forEach { t ->
            val cat = categoryOf(t.id)
            categoryCounts[cat] = (categoryCounts[cat] ?: 0) + 1
        }

        val cleanExplicit = explicitNames
            .flatMap { raw ->
                val clean = raw.trim().lowercase()
                listOf(clean, clean.replace('_', '.'), clean.replace('.', '_'))
            }
            .filter { it.isNotBlank() }
            .toSet()
        val queryLower = query.trim().lowercase()
        val queryUnderscoreNormalized = queryLower.replace('_', '.')
        val isBrowseAll = cleanExplicit.isEmpty() && normalizedCat == null && (
            category?.trim()?.equals("all", ignoreCase = true) == true ||
                queryLower in setOf("all", "list", "list tools", "list all", "list all tools", "what tools", "available tools", "show tools", "help")
            )
        if (isBrowseAll) {
            // Return one representative deferred tool per domain category cleanly without flooding Core tools.
            val deferredByCat = LinkedHashMap<String, MutableList<Tool>>()
            candidates.filter { it.id !in CORE_ALWAYS_LOADED_IDS }.sortedBy { it.id }.forEach { t ->
                deferredByCat.getOrPut(categoryOf(t.id)) { mutableListOf() }.add(t)
            }
            val overviewMatches = deferredByCat.entries
                .flatMap { (cat, list) ->
                    list.take(1).map { t ->
                        val (paramNames, requiredParams) = extractSchemaParams(t.parametersSchemaJson)
                        ToolMatch(t, cat, score = 10.0, paramNames = paramNames, requiredParams = requiredParams)
                    }
                }
                .take(boundedLimit)
            return SearchResult(
                matches = overviewMatches,
                totalCatalogSize = candidates.size,
                categoryCounts = categoryCounts,
                isCatalogOverview = true
            )
        }

        val rawTokens = tokenize(query)
        val expandedTokens = LinkedHashSet<String>(rawTokens)
        rawTokens.forEach { tok ->
            SYNONYM_EXPANSIONS[tok]?.forEach { syn ->
                expandedTokens += syn.lowercase()
                tokenize(syn).forEach { expandedTokens += it }
            }
        }

        val deferActive = shouldDeferTools(tools)
        fun scoreCandidates(pool: List<Tool>): List<ToolMatch> = pool.mapNotNull { tool ->
            val toolCat = categoryOf(tool.id)
            if (normalizedCat != null && toolCat != normalizedCat && !tool.id.lowercase().contains(normalizedCat)) {
                return@mapNotNull null
            }

            val idLower = tool.id.lowercase()
            val titleLower = tool.title.lowercase()
            val descLower = tool.description.lowercase()
            val (paramNames, requiredParams) = extractSchemaParams(tool.parametersSchemaJson)
            val paramText = paramNames.joinToString(" ").lowercase()

            var score = 0.0

            // 1. Explicit exact / prefix name request gets maximum priority.
            if (idLower in cleanExplicit || cleanExplicit.any { idLower.startsWith(it.removeSuffix("*")) }) {
                score += 120.0
            }

            // 2. Category match when query is blank or purely browsing a category.
            if (normalizedCat != null && (toolCat == normalizedCat || idLower.startsWith("$normalizedCat."))) {
                score += 20.0
            }
            if (queryLower.isBlank() && normalizedCat != null) {
                score += 10.0
            }

            // 3. Direct substring match on tool id (e.g., user typed `google.gmail` or `code.patch`).
            if (queryLower.isNotBlank()) {
                if (idLower == queryLower || idLower == queryUnderscoreNormalized) score += 110.0
                else if (idLower.contains(queryLower) || idLower.contains(queryUnderscoreNormalized)) score += 45.0
                else if (descLower.contains(queryLower)) score += 18.0
            }

            // 4. Token-level BM25-like field weighting + synonym boosts.
            rawTokens.forEach { tok ->
                if (tok == toolCat) score += 16.0
                if (idLower == tok) score += 50.0
                else if (idLower.split('.', '_').any { seg -> seg == tok }) score += 26.0
                else if (idLower.contains(tok)) score += 14.0

                if (titleLower.contains(tok)) score += 12.0
                if (descLower.contains(tok)) score += 8.0
                if (paramText.contains(tok)) score += 6.0

                if (tok.length >= 4) {
                    val idParts = idLower.split('.', '_')
                    if (idParts.any { part -> part.startsWith(tok.take(4)) && levenshteinDistance(part, tok) <= 2 }) {
                        score += 7.0
                    }
                }
            }

            expandedTokens.filter { it !in rawTokens }.forEach { syn ->
                val cleanPrefix = syn.trimEnd('.')
                when {
                    idLower == syn -> score += 28.0
                    idLower.startsWith(cleanPrefix) -> score += 18.0
                    idLower.contains(cleanPrefix) -> score += 12.0
                    toolCat == cleanPrefix -> score += 10.0
                    descLower.contains(cleanPrefix) -> score += 5.0
                    titleLower.contains(cleanPrefix) -> score += 5.0
                }
            }

            if (score > 0.0) {
                ToolMatch(
                    tool = tool,
                    category = toolCat,
                    score = score,
                    paramNames = paramNames,
                    requiredParams = requiredParams
                )
            } else {
                null
            }
        }
            .sortedWith(compareByDescending<ToolMatch> { it.score }.thenBy { it.tool.id })
            .take(boundedLimit)

        // Deferred-first search: don't let already-loaded Core tools crowd out deferred tools
        // unless explicitly requested in `names` or exact query, or zero deferred tools match.
        val scored = if (deferActive && cleanExplicit.isEmpty()) {
            val deferredPool = candidates.filter { it.id !in CORE_ALWAYS_LOADED_IDS || it.id.equals(queryLower, ignoreCase = true) }
            val deferredMatches = scoreCandidates(deferredPool)
            if (deferredMatches.isNotEmpty()) deferredMatches else scoreCandidates(candidates)
        } else {
            scoreCandidates(candidates)
        }

        return SearchResult(
            matches = scored,
            totalCatalogSize = candidates.size,
            categoryCounts = categoryCounts
        )
    }

    /**
     * Compact tool reference for text-based tool-calling models (`!model.supportsTools`)
     * so on-device GGUF / text-only models see exact active + unlocked parameter names.
     */
    fun formatTextToolCatalog(activeTools: List<Tool>): String {
        if (activeTools.isEmpty()) return ""
        return buildString {
            append("[ACTIVE TOOLS — `<tool_call>{\"name\":\"...\",\"arguments\":{...}}</tool_call>`]\n")
            activeTools.forEach { t ->
                val (params, required) = extractSchemaParams(t.parametersSchemaJson)
                val sig = if (params.isEmpty()) "" else params.joinToString(",") { p ->
                    if (p in required) "$p*" else p
                }
                append("- ${t.id}($sig): ${t.description.take(100)}\n")
            }
        }.trim()
    }

    private fun tokenize(input: String): List<String> =
        input.lowercase()
            .split(Regex("""[^a-z0-9_.*]+"""))
            .flatMap { raw ->
                val trimmed = raw.trim('*', '.', '_')
                if (trimmed.isBlank()) emptyList()
                else if ('.' in trimmed || '_' in trimmed) {
                    listOf(trimmed) + trimmed.split('.', '_').filter { it.length >= 2 }
                } else {
                    listOf(trimmed)
                }
            }
            .filter { it.length >= 2 && it !in STOP_WORDS }
            .distinct()

    private fun extractSchemaParams(schemaJson: String): Pair<List<String>, Set<String>> {
        val names = mutableListOf<String>()
        val required = mutableSetOf<String>()
        val reqMatch = Regex(""""required"\s*:\s*\[([^\]]*)]""").find(schemaJson)
        if (reqMatch != null) {
            Regex(""""([^"]+)"""").findAll(reqMatch.groupValues[1]).forEach { m ->
                required += m.groupValues[1]
            }
        }
        val propsIdx = schemaJson.indexOf("\"properties\"")
        if (propsIdx >= 0) {
            val sub = schemaJson.substring(propsIdx)
            val braceStart = sub.indexOf('{')
            if (braceStart >= 0) {
                var depth = 0
                var i = braceStart
                while (i < sub.length) {
                    val ch = sub[i]
                    if (ch == '{') {
                        depth++
                    } else if (ch == '}') {
                        depth--
                        if (depth <= 0) break
                    } else if (depth == 1 && ch == '"') {
                        val endQuote = sub.indexOf('"', i + 1)
                        if (endQuote > i + 1) {
                            val key = sub.substring(i + 1, endQuote)
                            val after = sub.substring(endQuote + 1).trimStart()
                            if (after.startsWith(":")) {
                                names += key
                            }
                            i = endQuote
                        }
                    }
                    i++
                }
            }
        }
        return names.distinct() to required
    }

    private fun levenshteinDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val prev = IntArray(b.length + 1) { it }
        val curr = IntArray(b.length + 1)
        for (i in a.indices) {
            curr[0] = i + 1
            for (j in b.indices) {
                val cost = if (a[i] == b[j]) 0 else 1
                curr[j + 1] = min(min(curr[j] + 1, prev[j + 1] + 1), prev[j] + cost)
            }
            curr.copyInto(prev)
        }
        return prev[b.length]
    }

    private val STOP_WORDS = setOf(
        "the", "and", "for", "with", "that", "this", "from", "into", "your", "have",
        "use", "tool", "tools", "need", "want", "find", "search", "get", "how", "can",
        "karo", "karna", "hai", "chahiye", "wala", "wali", "liye"
    )
}
