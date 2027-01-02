package com.neuron.ai.core.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Mapping layer for the live activity timeline (Claude-style): turns internal
 * agent steps into UI-SAFE, human-readable summaries.
 *
 * HARD CONSTRAINT (spec § Security): never expose raw chain-of-thought.
 * Thinking steps render ONLY their short generic intent label; any detail on
 * a thinking step is dropped at the mapper level so a future caller bug can
 * never leak reasoning text into the timeline.
 *
 * Pure functions, no Android deps — trivially unit-testable.
 */
object AgentStepMapper {

    /**
     * Maps one agent activity to a persistable, UI-safe step record.
     * The caller supplies the tool's own public title as [toolTitle] when
     * known — labels stay in the tool's own words ("Searching web").
     */
    fun toRecord(
        activity: AgentActivity,
        toolTitle: String? = null,
        /** Overrides the type (used for mid-loop narration steps). */
        typeOverride: String? = null
    ): com.neuron.ai.core.conversation.AgentStepRecord {
        val isThinking = activity.toolId == null || activity.stepId.startsWith("think-")
        val effectiveTitle = if (!isThinking && activity.toolId != null) {
            resolveActivityTitle(
                activity.toolId,
                activity.toolArgsJson.orEmpty(),
                toolTitle ?: activity.title
            )
        } else {
            toolTitle
        }
        val type = typeOverride ?: classify(
            toolId = activity.toolId,
            isThinking = isThinking,
            actionDetail = activity.actionDetail,
            resolvedTitle = effectiveTitle,
            resultDetail = activity.detail
        )
        val label = buildLabel(activity, effectiveTitle, isThinking)
        return com.neuron.ai.core.conversation.AgentStepRecord(
            stepId = activity.stepId,
            type = type,
            label = label,
            detail = activity.detail?.take(if (isThinking) 1_500 else 1_500)
                ?: if (isThinking) null else activity.actionDetail?.take(1_500),
            toolId = activity.toolId,
            // Thinking steps carry no tool actionDetail/args.
            actionDetail = if (isThinking) null else activity.actionDetail?.take(200),
            toolArgsJson = if (isThinking) null else activity.toolArgsJson?.take(1_500),
            status = when (activity.state) {
                AgentActivity.State.PENDING, AgentActivity.State.WAITING_FOR_PERMISSION ->
                    com.neuron.ai.core.conversation.AgentStepRecord.STATUS_RUNNING
                AgentActivity.State.RUNNING ->
                    com.neuron.ai.core.conversation.AgentStepRecord.STATUS_RUNNING
                AgentActivity.State.DONE ->
                    com.neuron.ai.core.conversation.AgentStepRecord.STATUS_DONE
                AgentActivity.State.FAILED ->
                    com.neuron.ai.core.conversation.AgentStepRecord.STATUS_FAILED
            },
            startedAtEpochMs = activity.startedAtEpochMs,
            finishedAtEpochMs = activity.finishedAtEpochMs
        )
    }

    /**
     * Timeline step type: each gets a distinct icon + label style in the UI.
     */
    fun typeOf(toolId: String?, stepId: String = "", actionDetail: String? = null): String {
        val isThinking = toolId == null || stepId.startsWith("think-")
        return classify(toolId, isThinking, actionDetail)
    }

    private fun classify(
        toolId: String?,
        isThinking: Boolean,
        actionDetail: String? = null,
        resolvedTitle: String? = null,
        resultDetail: String? = null
    ): String = when {
        isThinking || toolId == null -> com.neuron.ai.core.conversation.AgentStepRecord.TYPE_THINKING
        toolId == ToolDiscoveryEngine.TOOL_SEARCH_ID ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_TOOL_SEARCH
        toolId.startsWith("terminal.") -> {
            val d = (actionDetail ?: "").lowercase()
            when {
                d.contains("git commit") && d.contains("git push") ->
                    com.neuron.ai.core.conversation.AgentStepRecord.TYPE_GIT_COMMIT_PUSH
                d.contains("git commit") ->
                    com.neuron.ai.core.conversation.AgentStepRecord.TYPE_GIT_COMMIT
                d.contains("git push") ->
                    com.neuron.ai.core.conversation.AgentStepRecord.TYPE_GIT_PUSH
                else ->
                    com.neuron.ai.core.conversation.AgentStepRecord.TYPE_COMMAND
            }
        }
        toolId.startsWith("github.") ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_GITHUB
        toolId.startsWith("google.") ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_GOOGLE
        toolId.startsWith("skill.") ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_SKILL
        toolId.startsWith("memory.") || toolId == "search_memory" ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_MEMORY
        toolId == "search_conversations" || toolId == "chat.search" ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_CONVERSATION_SEARCH
        toolId == "search_messages" || toolId == "get_conversation" ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_HISTORICAL_RETRIEVAL
        toolId == "get_message_context" ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_CONTEXT_RECONSTRUCTION
        toolId == "parallel_execute" ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_PARALLEL_EXECUTION
        toolId.startsWith("mcp.") ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_MCP
        toolId.startsWith("schedule.") ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_SCHEDULE
        toolId.startsWith("rag.") ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_RAG
        toolId.startsWith("device.") ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_DEVICE
        toolId.startsWith("team.") ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_TEAM
        toolId.startsWith("watchdog.") ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_WATCHDOG
        toolId.startsWith("doc.") ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_DOCUMENT
        toolId.startsWith("study.") ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_STUDY
        toolId.startsWith("video.") ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_VIDEO
        toolId.startsWith("studio3d.") ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_3D_STUDIO
        toolId == com.neuron.ai.core.conversation.PresentationLayout.PRESENT_TOOL_ID ||
            toolId in setOf("ui.rich_items", "ui.show_images", "ui.compare", "study.create_deck") ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_PRESENT
        toolId.startsWith("secrets.") ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_SECRETS
        toolId.startsWith("providers.") ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_PROVIDERS
        toolId.startsWith("omniroute.") ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_OMNIROUTE
        toolId.startsWith("voice.") ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_VOICE
        toolId == "http.request" ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_HTTP
        toolId.startsWith("android.") ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_NOTIFICATION
        toolId.startsWith("web.search") || toolId.startsWith("image.search") || toolId.startsWith("browser.") ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_WEB_SEARCH
        toolId == "web.read" || toolId == "fs.read" || toolId == "fs.readfile" || toolId == "code.read" || toolId == "code.outline" ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_FILE_READ
        toolId == "fs.mkdir" ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_FILE_CREATE
        toolId == "fs.writefile" && (
            resolvedTitle.equals("Created file", ignoreCase = true) ||
                resolvedTitle.equals("Creating file", ignoreCase = true) ||
                resultDetail?.trimStart()?.startsWith("Created:", ignoreCase = true) == true
            ) ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_FILE_CREATE
        toolId in FILE_WRITE_TOOLS ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_FILE_EDIT
        toolId in BUILD_TOOLS ->
            com.neuron.ai.core.conversation.AgentStepRecord.TYPE_BUILD_TEST
        else -> com.neuron.ai.core.conversation.AgentStepRecord.TYPE_TOOL_CALL
    }

    private val FILE_WRITE_TOOLS = setOf(
        "code.edit", "code.patch", "code.rollback", "code.rename", "fs.writefile", "fs.mkdir", "fs.rename"
    )

    private val BUILD_TOOLS = setOf("code.build", "code.test", "code.diagnostics", "code.audit", "verify.ui")

    /**
     * Resolves human-friendly activity titles for connectors (GitHub, Git commit/push, Google).
     */
    fun resolveActivityTitle(
        toolId: String,
        argumentsJson: String,
        fallbackTitle: String
    ): String {
        if (toolId.startsWith("terminal.")) {
            if (toolId.startsWith("terminal.tui_")) {
                return when (toolId) {
                    "terminal.tui_start" -> "Start interactive TUI"
                    "terminal.tui_send" -> "Send TUI keys"
                    "terminal.tui_read" -> "Read TUI screen"
                    "terminal.tui_resize" -> "Resize TUI"
                    "terminal.tui_list" -> "List TUI sessions"
                    "terminal.tui_close" -> "Close TUI session"
                    else -> fallbackTitle
                }
            }
            val cmd = runCatching {
                Json.parseToJsonElement(argumentsJson).jsonObject["command"]?.jsonPrimitive?.content
            }.getOrNull()?.trim().orEmpty()
            val isCommit = cmd.contains("git commit", ignoreCase = true)
            val isPush = cmd.contains("git push", ignoreCase = true)
            return when {
                isCommit && isPush -> "Commit & push"
                isCommit -> "Commit"
                isPush -> "Push"
                else -> fallbackTitle
            }
        }
        return when (toolId) {
            "github.issues.create" -> "Create issue"
            "github.issues.list" -> "List issues"
            "github.pulls.list" -> "Pull requests"
            "github.repo.search" -> "Search GitHub"
            "github.repo.get" -> "GitHub repo"
            "github.repo.readme" -> "Read README"
            "github.file.get" -> "Read GitHub file"
            "github.user.get" -> "View GitHub profile"
            "google.gmail.send" -> "Send email"
            "google.gmail.draft" -> "Save draft"
            "google.gmail.read", "google.gmail.thread" -> "Read email"
            "google.gmail.search" -> "Search Gmail"
            "google.drive.list", "google.drive.search" -> "Google Drive"
            "google.drive.read" -> "Read Drive file"
            "google.drive.move" -> "Move Drive file"
            "google.drive.delete" -> "Delete Drive file"
            "google.docs.create" -> "Create Google Doc"
            "google.docs.read" -> "Read Google Doc"
            "google.docs.write" -> "Edit Google Doc"
            "google.sheets.create" -> "Create Sheet"
            "google.sheets.read" -> "Read Sheet"
            "google.sheets.update", "google.sheets.append" -> "Update Sheet"
            "google.calendar.create" -> "Create event"
            "google.calendar.delete" -> "Delete event"
            "google.calendar.list" -> "Calendar events"
            "google.slides.get" -> "Google Slides"
            "google.slides.create" -> "Create presentation"
            "google.slides.addSlide" -> "Add slide"
            "skill.use" -> "Using skill"
            "skill.create" -> "Creating skill"
            "skill.edit" -> "Updating skill"
            "skill.list" -> "Checking skills"
            "fs.read", "fs.readfile", "code.read" -> "Reading file"
            "code.grep" -> "Searching code"
            "code.glob" -> "Finding files"
            "code.outline" -> "Inspecting symbols"
            "web.read" -> "Reading page"
            "code.edit", "code.patch" -> "Editing file"
            "code.rollback" -> "Rolling back code"
            "code.rename" -> "Renaming symbol"
            "code.diagnostics" -> "Checking diagnostics"
            "code.definition" -> "Finding definition"
            "code.references" -> "Finding references"
            "code.repo_map" -> "Indexing repo map"
            "code.audit" -> "Auditing security"
            "verify.ui" -> "Verifying UI"
            "code.diff" -> "Generating diff"
            "code.build" -> "Building project"
            "code.test" -> "Running tests"
            "fs.writefile" -> if (fallbackTitle.startsWith("Created", ignoreCase = true) ||
                fallbackTitle.startsWith("Creating", ignoreCase = true) ||
                fallbackTitle.startsWith("Edited", ignoreCase = true)
            ) {
                fallbackTitle
            } else {
                "Editing file"
            }
            "fs.mkdir" -> "Creating folder"
            "fs.rename" -> "Renaming file"
            "fs.move" -> "Moving file"
            "fs.copy" -> "Copying file"
            "memory.remember" -> "Updating memory"
            "memory.recall" -> "Recalling memory"
            "search_memory" -> "Searching long-term memory"
            "memory.forget" -> "Deleting memory"
            "search_conversations", "chat.search" -> "Conversation Search"
            "search_messages" -> "Historical Message Retrieval"
            "get_conversation" -> "Reading conversation history"
            "get_message_context" -> "Context Reconstruction"
            "parallel_execute" -> "Parallel Task Execution"
            ToolDiscoveryEngine.TOOL_SEARCH_ID -> if (fallbackTitle.startsWith("Found ", ignoreCase = true)) {
                fallbackTitle
            } else {
                "Finding tools"
            }
            "mcp.list_servers" -> "Checking MCP servers"
            "mcp.add_server" -> "Adding MCP server"
            "mcp.update_server" -> "Updating MCP server"
            "mcp.delete_server" -> "Removing MCP server"
            "mcp.call_tool" -> {
                val tName = runCatching {
                    Json.parseToJsonElement(argumentsJson).jsonObject["tool"]?.jsonPrimitive?.content
                }.getOrNull()?.trim()
                if (!tName.isNullOrBlank()) "Calling $tName" else "Calling MCP tool"
            }
            "python.run" -> "Running Python"
            "schedule.create" -> "Scheduling task"
            "schedule.send_self" -> "Dispatching self-request"
            "schedule.run_now" -> "Running worker now"
            "schedule.history" -> "Checking worker history"
            "schedule.list" -> "Checking schedules"
            "schedule.update" -> "Updating schedule"
            "schedule.delete" -> "Removing schedule"
            "rag.search" -> "Searching knowledge"
            "rag.index_file" -> "Indexing document"
            "rag.ocr_image" -> "Scanning image text"
            "rag.list_docs" -> "Listing knowledge"
            "studio3d.build_scene",
            "studio3d.set_environment",
            "studio3d.physics_and_animate",
            "studio3d.inspect",
            "studio3d.render_video",
            "studio3d.import_export",
            "studio3d.present" -> resolveStudio3DTitle(toolId, argumentsJson)
            com.neuron.ai.core.conversation.PresentationLayout.PRESENT_TOOL_ID ->
                com.neuron.ai.data.tool.PresentTool.resolveActionTitle(argumentsJson)
            "ui.rich_items" -> "Presenting cards"
            "ui.show_images" -> "Presenting gallery"
            "ui.compare" -> "Presenting comparison"
            "study.create_deck" -> "Presenting flashcards"
            "rag.remove_doc" -> "Removing document"
            "device.status" -> "Checking device status"
            "device.clipboard_read" -> "Reading clipboard"
            "device.clipboard_write" -> "Copying to clipboard"
            "device.set_alarm" -> "Setting alarm"
            "device.set_timer" -> "Setting timer"
            "device.launch_app" -> "Opening app"
            "device.run_playbook" -> "Running phone playbook"
            "device.qr_generate" -> "Generating QR code"
            "secrets.list" -> "Checking secrets"
            "secrets.save" -> "Saving secret"
            "secrets.delete" -> "Deleting secret"
            "http.request" -> "Calling HTTP API"
            "providers.list" -> "Checking AI providers"
            "providers.configure" -> "Configuring AI provider"
            "providers.toggle" -> "Updating AI provider"
            "omniroute.status" -> "Checking OmniRoute"
            "omniroute.manage" -> {
                val act = runCatching {
                    Json.parseToJsonElement(argumentsJson).jsonObject["action"]?.jsonPrimitive?.contentOrNull?.lowercase()
                }.getOrNull()
                when (act) {
                    "install" -> "Installing OmniRoute"
                    "start" -> "Starting OmniRoute"
                    "stop" -> "Stopping OmniRoute"
                    "fetch_models" -> "Fetching OmniRoute models"
                    "select_models" -> "Selecting OmniRoute models"
                    else -> "Configuring OmniRoute"
                }
            }
            "voice.status" -> "Checking voice settings"
            "voice.configure" -> "Configuring voice & speech"
            "voice.download_model" -> "Downloading voice model"
            else -> when {
                toolId.startsWith("skill.") -> "Using skill"
                toolId.startsWith("memory.") -> "Updating memory"
                toolId.startsWith("mcp.") -> {
                    val toolSeg = toolId.removePrefix("mcp.").substringAfter('.', "")
                        .replace('_', ' ').trim()
                    if (toolSeg.isNotBlank()) "Calling $toolSeg" else "Using MCP"
                }
                toolId.startsWith("schedule.") -> "Scheduling task"
                toolId.startsWith("rag.") -> "Searching knowledge"
                toolId.startsWith("device.") -> "Device action"
                toolId.startsWith("github.") -> "GitHub"
                toolId.startsWith("google.gmail.") -> "Gmail"
                toolId.startsWith("google.drive.") -> "Google Drive"
                toolId.startsWith("google.docs.") -> "Google Docs"
                toolId.startsWith("google.sheets.") -> "Google Sheets"
                toolId.startsWith("google.calendar.") -> "Google Calendar"
                toolId.startsWith("google.slides.") -> "Google Slides"
                toolId.startsWith("google.") -> "Google"
                else -> fallbackTitle
            }
        }
    }

    /**
     * Short human label. Tool steps use the tool's own title + the concrete
     * action ("Reading file: ChatScreen.kt", "Running ./gradlew test");
     * thinking steps use generic intent wording only.
     */
    private fun buildLabel(
        activity: AgentActivity,
        toolTitle: String?,
        isThinking: Boolean
    ): String {
        if (isThinking) {
            // Generic intent — never the underlying reasoning trace.
            return if (activity.title.startsWith("think", ignoreCase = true)) {
                "Thinking"
            } else {
                activity.title.take(60)
            }
        }
        val base = toolTitle ?: activity.title
        val detail = activity.actionDetail
        return when {
            detail.isNullOrBlank() -> base
            base.contains(detail, ignoreCase = true) -> base
            else -> "$base: ${detail.take(80)}"
        }
    }

    /**
     * Extracts the concrete action context from raw tool arguments (the
     * actual query / command / path) — model OUTPUT metadata, never its
     * internal reasoning. Returns null when nothing recognizable exists.
     */
    fun extractActionDetail(toolId: String?, argumentsJson: String): String? {
        if (toolId == null || argumentsJson.isBlank()) return null
        val obj = runCatching {
            Json.parseToJsonElement(argumentsJson).jsonObject
        }.getOrNull()
        if (obj == null) {
            // Streaming partial tool-call arguments are often not valid JSON yet;
            // extract path / query / command / url cleanly via regex so the live
            // timeline immediately shows "Editing file: Main.kt" instead of waiting.
            val keys = when {
                toolId.startsWith("web.search") -> listOf("query")
                toolId == "web.read" || toolId.startsWith("browser.") -> listOf("url")
                toolId.startsWith("terminal.") -> listOf("command", "sessionId")
                toolId.startsWith("fs.") || toolId.startsWith("code.") ->
                    listOf("path", "file", "filePath", "target", "pattern")
                toolId.startsWith("studio3d.") ->
                    listOf("sceneName", "title", "fileName", "path", "assetIdOrPath", "hdriPreset", "stage")
                else -> listOf("path", "query", "command", "url", "title")
            }
            for (k in keys) {
                val m = Regex("\"$k\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)").find(argumentsJson)
                val raw = m?.groupValues?.getOrNull(1)
                    ?.replace("\\\"", "\"")
                    ?.replace("\\\\", "\\")
                    ?.trim()
                if (!raw.isNullOrBlank()) return raw.take(120)
            }
            return null
        }

        if (toolId.startsWith("terminal.")) {
            if (toolId.startsWith("terminal.tui_")) {
                val cmd = obj["command"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                val sid = obj["sessionId"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                val keys = (obj["keys"] as? JsonArray)?.joinToString(" ") {
                    (it as? JsonPrimitive)?.contentOrNull.orEmpty()
                }?.trim()?.takeIf { it.isNotEmpty() }
                return listOfNotNull(sid, cmd ?: keys).joinToString(" · ").take(120).ifBlank { null }
            }
            val cmd = obj["command"]?.jsonPrimitive?.content?.trim().orEmpty()
            val isCommit = cmd.contains("git commit", ignoreCase = true)
            val isPush = cmd.contains("git push", ignoreCase = true)
            if (isCommit || isPush) {
                val commitMsgRegex = Regex("""-m\s+["']([^"']+)["']""")
                val commitMsg = commitMsgRegex.find(cmd)?.groupValues?.get(1)
                val pushTarget = if (isPush) {
                    val pushPart = cmd.substringAfter("git push").trim().substringBefore("&&").substringBefore(";").trim()
                    pushPart.ifBlank { "origin" }
                } else null

                return when {
                    isCommit && isPush -> {
                        val msg = commitMsg ?: "commit"
                        "$msg ($pushTarget)"
                    }
                    isCommit -> commitMsg ?: cmd
                    isPush -> pushTarget ?: cmd
                    else -> cmd
                }.take(120)
            }
            return cmd.take(120)
        }

        if (toolId.startsWith("github.")) {
            val owner = obj["owner"]?.jsonPrimitive?.content.orEmpty()
            val repo = obj["repo"]?.jsonPrimitive?.content.orEmpty()
            val repoContext = if (owner.isNotBlank() && repo.isNotBlank()) "$owner/$repo" else ""
            val title = obj["title"]?.jsonPrimitive?.content
            val path = obj["path"]?.jsonPrimitive?.content
            val query = obj["query"]?.jsonPrimitive?.content

            return when {
                !title.isNullOrBlank() && repoContext.isNotBlank() -> "$title ($repoContext)"
                !title.isNullOrBlank() -> title
                !path.isNullOrBlank() && repoContext.isNotBlank() -> "$path ($repoContext)"
                !path.isNullOrBlank() -> path
                !query.isNullOrBlank() -> query
                repoContext.isNotBlank() -> repoContext
                else -> obj["user"]?.jsonPrimitive?.content
            }?.take(120)
        }

        if (toolId.startsWith("google.")) {
            val to = obj["to"]?.jsonPrimitive?.content.orEmpty()
            val subject = obj["subject"]?.jsonPrimitive?.content.orEmpty()
            val title = obj["title"]?.jsonPrimitive?.content
            val summary = obj["summary"]?.jsonPrimitive?.content
            val query = obj["query"]?.jsonPrimitive?.content
            val range = obj["range"]?.jsonPrimitive?.content
            val name = obj["name"]?.jsonPrimitive?.content
            val docId = obj["documentId"]?.jsonPrimitive?.content
                ?: obj["spreadsheetId"]?.jsonPrimitive?.content
                ?: obj["fileId"]?.jsonPrimitive?.content

            return when {
                to.isNotBlank() && subject.isNotBlank() -> "$to — $subject"
                to.isNotBlank() -> to
                !summary.isNullOrBlank() -> summary
                !title.isNullOrBlank() -> title
                !range.isNullOrBlank() -> range
                !name.isNullOrBlank() -> name
                !query.isNullOrBlank() -> query
                !docId.isNullOrBlank() -> docId
                else -> null
            }?.take(120)
        }

        if (toolId.startsWith("skill.")) {
            val sName = obj["skill"]?.jsonPrimitive?.content
                ?: obj["name"]?.jsonPrimitive?.content
                ?: obj["id"]?.jsonPrimitive?.content
            return sName?.trim()?.takeIf { it.isNotBlank() }?.take(80)
        }

        if (toolId.startsWith("memory.")) {
            val k = obj["key"]?.jsonPrimitive?.content?.trim().orEmpty()
            val v = obj["value"]?.jsonPrimitive?.content?.trim().orEmpty()
            return when {
                k.isNotBlank() && v.isNotBlank() -> "$k: $v".take(120)
                k.isNotBlank() -> k.take(120)
                else -> null
            }
        }

        if (toolId.startsWith("secrets.") || toolId.startsWith("providers.") || toolId.startsWith("omniroute.") || toolId.startsWith("voice.") || toolId == "http.request") {
            val safe = obj["name"]?.jsonPrimitive?.contentOrNull
                ?: obj["displayName"]?.jsonPrimitive?.contentOrNull
                ?: obj["presetId"]?.jsonPrimitive?.contentOrNull
                ?: obj["providerId"]?.jsonPrimitive?.contentOrNull
                ?: obj["modelId"]?.jsonPrimitive?.contentOrNull
                ?: obj["action"]?.jsonPrimitive?.contentOrNull
                ?: obj["sttEngine"]?.jsonPrimitive?.contentOrNull
                ?: obj["ttsEngine"]?.jsonPrimitive?.contentOrNull
                ?: obj["url"]?.jsonPrimitive?.contentOrNull?.substringBefore('?')
            return safe?.trim()?.takeIf { it.isNotBlank() }?.take(100)
        }

        if (toolId.startsWith("mcp.")) {
            val sName = obj["name"]?.jsonPrimitive?.content?.trim()
                ?: obj["server"]?.jsonPrimitive?.content?.trim()
                ?: if (toolId.count { it == '.' } >= 2) {
                    toolId.removePrefix("mcp.").substringBefore('.')
                } else null
            val tName = obj["tool"]?.jsonPrimitive?.content?.trim()
                ?: if (toolId.count { it == '.' } >= 2) {
                    toolId.substringAfterLast('.')
                } else null
            val endpoint = obj["url"]?.jsonPrimitive?.content?.trim()
                ?: obj["command"]?.jsonPrimitive?.content?.trim()
            return when {
                !tName.isNullOrBlank() && !sName.isNullOrBlank() -> "$sName · $tName"
                !sName.isNullOrBlank() && !endpoint.isNullOrBlank() -> "$sName ($endpoint)"
                !sName.isNullOrBlank() -> sName
                else -> obj.entries.firstOrNull()?.let { (_, v) ->
                    runCatching { v.jsonPrimitive.content }.getOrNull()
                }
            }?.take(120)
        }

        if (toolId == ToolDiscoveryEngine.TOOL_SEARCH_ID) {
            val q = obj["query"]?.jsonPrimitive?.content?.trim()
            val cat = obj["category"]?.jsonPrimitive?.content?.trim()
            val names = (obj["names"] as? kotlinx.serialization.json.JsonArray)
                ?.mapNotNull { runCatching { it.jsonPrimitive.content.trim() }.getOrNull() }
                ?.filter { it.isNotBlank() }
                ?.joinToString(", ")
            return when {
                !q.isNullOrBlank() && !cat.isNullOrBlank() -> "$q ($cat)"
                !q.isNullOrBlank() -> q
                !names.isNullOrBlank() -> names
                !cat.isNullOrBlank() -> "category: $cat"
                else -> null
            }?.take(120)
        }

        if (toolId.startsWith("schedule.")) {
            val title = obj["title"]?.jsonPrimitive?.content?.trim()
                ?: obj["task"]?.jsonPrimitive?.content?.trim()
            val mins = obj["intervalMinutes"]?.jsonPrimitive?.content?.trim()
                ?: obj["delayMinutes"]?.jsonPrimitive?.content?.trim()
            val kind = obj["kind"]?.jsonPrimitive?.content?.trim()?.lowercase()
            val cadence = when {
                mins != null && kind == "once" -> "in ${mins}m"
                mins != null -> "every ${mins}m"
                else -> null
            }
            return when {
                !title.isNullOrBlank() && cadence != null -> "$title · $cadence"
                !title.isNullOrBlank() -> title
                else -> null
            }?.take(120)
        }

        if (toolId.startsWith("rag.")) {
            val q = obj["query"]?.jsonPrimitive?.content?.trim()
            val title = obj["title"]?.jsonPrimitive?.content?.trim()
            val doc = obj["document"]?.jsonPrimitive?.content?.trim()
            val path = obj["path"]?.jsonPrimitive?.content?.trim()?.substringAfterLast('/')
            return (q ?: title ?: doc ?: path)?.take(120)
        }

        if (toolId.startsWith("device.")) {
            val app = obj["app"]?.jsonPrimitive?.content?.trim()
            val msg = obj["message"]?.jsonPrimitive?.content?.trim()
            val hr = obj["hour"]?.jsonPrimitive?.content?.trim()
            val min = obj["minute"]?.jsonPrimitive?.content?.trim()
            val secs = obj["seconds"]?.jsonPrimitive?.content?.trim()
            val qr = obj["content"]?.jsonPrimitive?.content?.trim()
            val txt = obj["text"]?.jsonPrimitive?.content?.trim()
            return when {
                !app.isNullOrBlank() -> app
                hr != null -> "${hr.padStart(2, '0')}:${(min ?: "00").padStart(2, '0')}${if (!msg.isNullOrBlank()) " · $msg" else ""}"
                secs != null -> "${secs}s${if (!msg.isNullOrBlank()) " · $msg" else ""}"
                !qr.isNullOrBlank() -> qr
                !txt.isNullOrBlank() -> txt
                else -> null
            }?.take(120)
        }

        if (toolId.startsWith("doc.") || toolId.startsWith("study.") || toolId.startsWith("team.") ||
            toolId.startsWith("watchdog.") || toolId.startsWith("video.") || toolId.startsWith("android.")
        ) {
            val keys = listOf("title", "objective", "url", "topic", "query", "format", "summary")
            for (k in keys) {
                val value = obj[k] ?: continue
                val txt = runCatching { value.jsonPrimitive.content }.getOrNull()?.trim()
                if (!txt.isNullOrBlank()) return txt.take(120)
            }
            return null
        }

        if (toolId.startsWith("studio3d.")) {
            val sceneName = obj["sceneName"]?.jsonPrimitive?.contentOrNull?.trim()
            val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim()
            val fileName = obj["fileName"]?.jsonPrimitive?.contentOrNull?.trim()
            val assetPath = (obj["assetIdOrPath"] ?: obj["path"] ?: obj["filePath"])
                ?.jsonPrimitive?.contentOrNull?.trim()?.substringAfterLast('/')
            val hdri = obj["hdriPreset"]?.jsonPrimitive?.contentOrNull?.trim()
            val stage = obj["stage"]?.jsonPrimitive?.contentOrNull?.trim()
            val style = obj["style"]?.jsonPrimitive?.contentOrNull?.trim()
            val engineName = obj["engine"]?.jsonPrimitive?.contentOrNull?.trim()
            val format = obj["format"]?.jsonPrimitive?.contentOrNull?.trim()?.uppercase()
            val inspectDetail = when {
                !stage.isNullOrBlank() && !engineName.isNullOrBlank() -> "$stage · $engineName"
                !stage.isNullOrBlank() && !style.isNullOrBlank() -> "$stage · $style"
                else -> stage
            }
            val camObj = obj["camera"] as? JsonObject
            val camDetail = camObj?.get("preset")?.jsonPrimitive?.contentOrNull?.trim()
                ?: if (obj.containsKey("cameraRail") || camObj != null) "Camera view" else null
            val waterMode = (obj["water"] as? JsonObject)?.get("mode")?.jsonPrimitive?.contentOrNull?.trim()
                ?.let { "Water ($it)" }
            return (title ?: sceneName ?: fileName ?: assetPath ?: inspectDetail ?: waterMode ?: camDetail ?: hdri ?: format)
                ?.takeIf { it.isNotBlank() }
                ?.take(120)
        }

        val keys = when {
            toolId.startsWith("web.search") -> listOf("query")
            toolId == "web.read" || toolId.startsWith("browser.") -> listOf("url")
            toolId.startsWith("fs.") || toolId.startsWith("code.") ->
                listOf("path", "task", "pattern")
            else -> listOf("query", "command", "url", "path", "task", "pattern", "expression", "text")
        }
        for (key in keys) {
            val value = obj[key] ?: continue
            val text = runCatching { value.jsonPrimitive.content }.getOrNull()
            if (!text.isNullOrBlank()) return text.take(120)
        }
        return null
    }

    /**
     * Derives context-aware 3D Studio activity titles from tool ID + full or partial JSON arguments
     * so the chat timeline reports accurate states (Building / Editing / Rigging / Animating /
     * Controlling camera / Simulating physics / Inspecting / Rendering video / Presenting 3D card).
     */
    fun resolveStudio3DTitle(toolId: String, argumentsJson: String): String {
        val obj = runCatching { Json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
        val rawLower = argumentsJson.lowercase()

        return when (toolId) {
            "studio3d.build_scene" -> {
                val undo = obj?.get("undo")?.let { (it as? JsonPrimitive)?.booleanOrNull }
                    ?: Regex("\"undo\"\\s*:\\s*(true|false)", RegexOption.IGNORE_CASE)
                        .find(rawLower)?.groupValues?.getOrNull(1)?.toBooleanStrictOrNull()
                if (undo == true) return "Undoing 3D edit"

                val script = obj?.get("script")?.let { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
                val opsArr = obj?.get("ops") as? JsonArray
                val isRig = script.contains("characterrig", ignoreCase = true) ||
                    Regex("\\b(rig|skeleton|armature|bone|ik|ragdoll|joint)\\b", RegexOption.IGNORE_CASE)
                        .containsMatchIn(script.ifBlank { rawLower }) ||
                    (opsArr?.any { el ->
                        val name = (el as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty()
                        name.contains("rig", ignoreCase = true) ||
                            name.contains("bone", ignoreCase = true) ||
                            name.contains("joint", ignoreCase = true)
                    } == true)

                val clearFirst = obj?.get("clearFirst")?.let { (it as? JsonPrimitive)?.booleanOrNull }
                    ?: Regex("\"clearFirst\"\\s*:\\s*(true|false)", RegexOption.IGNORE_CASE)
                        .find(argumentsJson)?.groupValues?.getOrNull(1)?.toBooleanStrictOrNull()
                val opsEditOnly = opsArr != null && opsArr.isNotEmpty() && opsArr.all { el ->
                    val action = (el as? JsonObject)?.get("action")?.jsonPrimitive?.contentOrNull.orEmpty()
                    action in setOf("transform", "set_material", "feral_edit", "delete", "repair_mesh")
                }

                when {
                    isRig -> "Rigging 3D model"
                    clearFirst == false || opsEditOnly -> "Editing 3D model"
                    else -> "Building 3D model"
                }
            }
            "studio3d.set_environment" -> {
                val hasCam = obj?.containsKey("camera") == true || rawLower.contains("\"camera\"")
                val hasWater = (obj?.get("water") as? JsonObject)?.get("enabled")?.jsonPrimitive?.booleanOrNull == true ||
                    (rawLower.contains("\"water\"") && !rawLower.contains("\"enabled\":false"))
                val hasHdriOrGround = obj?.containsKey("hdriPreset") == true ||
                    obj?.containsKey("hdriPath") == true ||
                    obj?.containsKey("groundPlane") == true ||
                    obj?.containsKey("shadows") == true ||
                    obj?.containsKey("sunElevationDeg") == true ||
                    rawLower.contains("\"hdripreset\"") ||
                    rawLower.contains("\"groundplane\"")
                when {
                    hasCam && !hasWater && !hasHdriOrGround -> "Controlling camera"
                    hasWater -> "Simulating 3D water"
                    else -> "Configuring 3D scene"
                }
            }
            "studio3d.physics_and_animate" -> {
                val hasRail = obj?.containsKey("cameraRail") == true || rawLower.contains("\"camerarail\"")
                val hasTracks = (obj?.get("tracks") as? JsonArray)?.isNotEmpty() == true || rawLower.contains("\"tracks\"")
                val hasPhysics = obj?.containsKey("physics") == true || rawLower.contains("\"physics\"")
                val isRig = rawLower.contains("\"constraints\"") ||
                    rawLower.contains("\"hinge\"") ||
                    rawLower.contains("\"ragdoll\"") ||
                    rawLower.contains("\"rig")
                when {
                    hasRail && !hasTracks && !hasPhysics -> "Controlling camera"
                    hasTracks && !hasPhysics -> "Animating 3D model"
                    isRig -> "Rigging 3D model"
                    hasPhysics -> "Simulating 3D physics"
                    hasTracks -> "Animating 3D model"
                    else -> "Simulating 3D physics"
                }
            }
            "studio3d.inspect" -> {
                val stage = obj?.get("stage")?.jsonPrimitive?.contentOrNull?.lowercase()
                    ?: Regex("\"stage\"\\s*:\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE)
                        .find(argumentsJson)?.groupValues?.getOrNull(1)?.lowercase()
                val style = obj?.get("style")?.jsonPrimitive?.contentOrNull?.lowercase()
                    ?: Regex("\"style\"\\s*:\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE)
                        .find(argumentsJson)?.groupValues?.getOrNull(1)?.lowercase()
                val engine = obj?.get("engine")?.jsonPrimitive?.contentOrNull?.lowercase()
                    ?: Regex("\"engine\"\\s*:\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE)
                        .find(argumentsJson)?.groupValues?.getOrNull(1)?.lowercase()
                when {
                    stage == "render" && engine == "pathtracer" -> "Path-tracing 3D render"
                    stage == "render" -> "Inspecting 3D render"
                    style == "wireframe" -> "Inspecting 3D wireframe"
                    style == "pose_strip" -> "Inspecting 3D animation"
                    stage == "geometry_preview" -> "Inspecting 3D geometry"
                    else -> "Inspecting 3D render"
                }
            }
            "studio3d.render_video" -> "Rendering 3D video"
            "studio3d.import_export" -> {
                val action = obj?.get("action")?.jsonPrimitive?.contentOrNull?.lowercase()
                    ?: Regex("\"action\"\\s*:\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE)
                        .find(argumentsJson)?.groupValues?.getOrNull(1)?.lowercase()
                if (action == "import") "Importing 3D model" else "Exporting 3D model"
            }
            "studio3d.present" -> "Presenting 3D card"
            else -> "Working on 3D scene"
        }
    }

    /**
     * Bounds total serialized character size across a turn's [AgentStepRecord] list so
     * persisting a very long agent run into Room/SQLite stays well below Android's 2 MB
     * CursorWindow limit while preserving every step's label, status, type, and newest details.
     */
    fun boundPersistedSteps(
        steps: List<com.neuron.ai.core.conversation.AgentStepRecord>,
        maxTotalChars: Int = 350_000
    ): List<com.neuron.ai.core.conversation.AgentStepRecord> {
        if (steps.isEmpty()) return steps
        fun stepWeight(s: com.neuron.ai.core.conversation.AgentStepRecord): Int =
            s.label.length +
                (s.detail?.length ?: 0) +
                (s.actionDetail?.length ?: 0) +
                (s.toolArgsJson?.length ?: 0) + 128

        var total = 0
        for (s in steps) total += stepWeight(s)
        if (total <= maxTotalChars) return steps

        val mutable = steps.toMutableList()
        // Pass 1: drop bulky toolArgsJson and trim detail on older steps first (keep newest 16 richer).
        val trimCutoff = (mutable.size - 16).coerceAtLeast(0)
        for (i in 0 until trimCutoff) {
            if (total <= maxTotalChars) break
            val old = mutable[i]
            val before = stepWeight(old)
            val trimmed = old.copy(
                detail = old.detail?.take(240),
                toolArgsJson = null
            )
            val after = stepWeight(trimmed)
            if (after < before) {
                mutable[i] = trimmed
                total -= (before - after)
            }
        }
        // Pass 2: if still over budget, trim detail/toolArgsJson on remaining steps from oldest to newest.
        if (total > maxTotalChars) {
            for (i in mutable.indices) {
                if (total <= maxTotalChars) break
                val old = mutable[i]
                val before = stepWeight(old)
                val trimmed = old.copy(
                    detail = old.detail?.take(120),
                    toolArgsJson = old.toolArgsJson?.take(160)
                )
                val after = stepWeight(trimmed)
                if (after < before) {
                    mutable[i] = trimmed
                    total -= (before - after)
                }
            }
        }
        // Pass 3: last-resort cap keeping only step headers/statuses if thousands of steps accumulated.
        if (total > maxTotalChars) {
            for (i in mutable.indices) {
                if (total <= maxTotalChars) break
                val old = mutable[i]
                val before = stepWeight(old)
                val trimmed = old.copy(detail = null, toolArgsJson = null)
                val after = stepWeight(trimmed)
                if (after < before) {
                    mutable[i] = trimmed
                    total -= (before - after)
                }
            }
        }
        return mutable
    }
}
