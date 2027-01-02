package com.neuron.ai.ui.navigation

import android.net.Uri

/**
 * Central navigation contract. Future destinations (Projects, Files, Agent)
 * plug in here without restructuring the shell.
 */
object Routes {
    const val HOME = "home"
    const val CHAT = "chat/{conversationId}"
    const val CHAT_NEW_PROMPT = "chat-new?prompt={prompt}"
    const val SETTINGS = "settings"
    const val NOTIFICATIONS = "notifications"
    const val PERSONAL_INTELLIGENCE = "personal-intelligence"
    const val CUSTOM_INSTRUCTIONS = "custom-instructions"
    const val MEMORY = "memory"
    const val MCP = "mcp"
    const val KNOWLEDGE = "knowledge"
    const val GLOBAL_SECRETS = "global-secrets"
    const val STUDY_DECKS = "study-decks"
    const val QUIZ_ARENA = "quiz-arena"
    const val SCHEDULES = "schedules"
    const val SKILLS = "skills"
    const val SKILLS_DISCOVER = "skills-discover"
    const val SKILL_EDITOR = "skill-editor?skillId={skillId}"
    const val CONVERSATIONS = "conversations"
    const val PROVIDERS = "providers"
    const val PROVIDER_EDIT = "provider-edit?providerId={providerId}&presetId={presetId}"
    const val TASKS = "tasks"
    const val LOCAL_AI = "local-ai"
    const val LOCAL_MODEL_SETTINGS = "local-model-settings/{modelId}"
    const val DEBUG_CONSOLE = "debug-console?failedModel={failedModel}&reason={reason}"
    const val CONNECTED_APPS = "connected-apps"
    const val APP_UPDATE = "app-update"
    const val VOICE_SETTINGS = "voice-settings"
    const val VOICE_STT_MODELS = "voice-stt-models"
    const val VOICE_TTS_VOICES = "voice-tts-voices"
    const val VOICE_CLOUD_APIS = "voice-cloud-apis"
    const val VOICE_TUNING = "voice-tuning"
    const val ONBOARDING = "onboarding"
    const val TERMINAL = "terminal"
    const val LIVE_BROWSER = "live-browser?conversationId={conversationId}&url={url}"
    const val OMNIROUTE = "omniroute"
    const val ADB_WIRELESS = "adb-wireless"
    const val DEVICE_VIRTUAL_SCREEN = "device-virtual-screen"
    const val DEVICE_TELEMETRY = "device-telemetry"
    const val DEVICE_VSCREEN_SETTINGS = "device-vscreen-settings"
    const val VAULT_BACKUP = "vault-backup"
    const val WORKSPACE = "workspace?conversationId={conversationId}&workspaceId={workspaceId}"
    const val CHAT_SEARCH = "chat-search"
    const val PROJECTS = "projects"
    const val PROJECT_DETAIL = "project/{projectId}"
    const val PROJECT_SETTINGS = "project/{projectId}/settings"
    const val PROJECT_KNOWLEDGE = "project/{projectId}/knowledge"
    const val PROJECT_SECRETS = "project/{projectId}/secrets"
    const val MODEL_INTELLIGENCE = "model-intelligence"
    const val AUTO_ROUTING = "auto-routing"

    /**
     * Builds the debug console route with optional query arguments for the
     * failed model id and failure reason.
     */
    fun debugConsole(failedModelId: String? = null, reason: String? = null): String {
        val params = buildList {
            if (!failedModelId.isNullOrBlank()) {
                add("failedModel=${Uri.encode(failedModelId)}")
            }
            if (!reason.isNullOrBlank()) {
                add("reason=${Uri.encode(reason)}")
            }
        }
        return if (params.isEmpty()) {
            "debug-console"
        } else {
            "debug-console?${params.joinToString("&")}"
        }
    }

    fun chat(conversationId: String) = "chat/${Uri.encode(conversationId)}"

    fun chatNewPrompt(prompt: String) = "chat-new?prompt=${Uri.encode(prompt)}"

    fun liveBrowser(conversationId: String? = null, initialUrl: String? = null): String {
        val base = "live-browser?conversationId=${Uri.encode(conversationId ?: "default")}"
        return if (!initialUrl.isNullOrBlank()) "$base&url=${Uri.encode(initialUrl)}" else base
    }

    fun workspace(conversationId: String? = null, workspaceId: String? = null): String {
        val base = "workspace?conversationId=${Uri.encode(conversationId ?: "default")}"
        return if (!workspaceId.isNullOrBlank()) "$base&workspaceId=${Uri.encode(workspaceId)}" else base
    }

    fun projectDetail(projectId: String) = "project/${Uri.encode(projectId)}"
    fun projectSettings(projectId: String) = "project/${Uri.encode(projectId)}/settings"
    fun projectKnowledge(projectId: String) = "project/${Uri.encode(projectId)}/knowledge"
    fun projectSecrets(projectId: String) = "project/${Uri.encode(projectId)}/secrets"

    fun skillEditor(skillId: String? = null) =
        if (skillId.isNullOrBlank()) "skill-editor" else "skill-editor?skillId=${Uri.encode(skillId)}"

    fun localModelSettings(modelId: String) = "local-model-settings/${Uri.encode(modelId)}"

    fun providerEdit(providerId: String?, presetId: String? = null): String {
        val params = buildList {
            if (!providerId.isNullOrBlank()) add("providerId=${Uri.encode(providerId)}")
            if (!presetId.isNullOrBlank()) add("presetId=${Uri.encode(presetId)}")
        }
        return if (params.isEmpty()) "provider-edit" else "provider-edit?${params.joinToString("&")}"
    }
}
