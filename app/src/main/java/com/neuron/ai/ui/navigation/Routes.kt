package com.neuron.ai.ui.navigation

import android.net.Uri

/**
 * Central navigation contract. Future destinations (Projects, Files, Agent)
 * plug in here without restructuring the shell.
 */
object Routes {
    const val HOME = "home"
    const val CHAT = "chat/{conversationId}"
    const val SETTINGS = "settings"
    const val CONVERSATIONS = "conversations"
    const val PROVIDERS = "providers"
    const val PROVIDER_EDIT = "provider-edit?providerId={providerId}"
    const val TASKS = "tasks"
    const val LOCAL_AI = "local-ai"
    const val LOCAL_MODEL_SETTINGS = "local-model-settings/{modelId}"
    const val DEBUG_CONSOLE = "debug-console?failedModel={failedModel}&reason={reason}"
    const val CONNECTED_APPS = "connected-apps"
    const val APP_UPDATE = "app-update"
    const val VOICE_SETTINGS = "voice-settings"
    const val ONBOARDING = "onboarding"
    const val TERMINAL = "terminal"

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

    fun localModelSettings(modelId: String) = "local-model-settings/${Uri.encode(modelId)}"

    fun providerEdit(providerId: String?) =
        if (providerId == null) "provider-edit" else "provider-edit?providerId=${Uri.encode(providerId)}"
}
