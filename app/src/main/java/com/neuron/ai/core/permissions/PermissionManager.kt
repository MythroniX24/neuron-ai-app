package com.neuron.ai.core.permissions

import kotlinx.coroutines.flow.Flow

/**
 * Runtime permission requests raised by tools or agents.
 * Android system permissions (storage, camera…) map onto the same mechanism.
 */
enum class Capability {
    FILESYSTEM_READ,
    FILESYSTEM_WRITE,
    FILESYSTEM_DELETE,
    EXECUTE,
    NETWORK,
    BROWSER,
    TERMINAL,
    NOTIFICATIONS,
    /** User-confirmed memory deletion (curated long-term data). */
    MEMORY,
    /**
     * Act on a connected Google account (Drive/Gmail/Sheets/Docs/Slides/Calendar)
     * through the connector backend. Never granted by default; destructive actions
     * still always re-prompt.
     */
    GOOGLE,
    /**
     * Act on a connected GitHub account (repos/issues/PRs/code) via GitHub API.
     */
    GITHUB,
    /**
     * Modify user-owned secrets, provider configs, or system integrations.
     */
    SECRETS
}

/** How a capability may be granted. */
enum class AccessMode { ALLOW, DENY, ASK }

/** Scope of a granted/denied decision. */
enum class DecisionScope { ONCE, SESSION, WORKSPACE, ALWAYS }

/** Global agent permission mode selected from the composer actions sheet. */
enum class PermissionMode(val storageKey: String) {
    ASK_EVERY_TIME("ask_every_time"),
    ASK_WHEN_NEEDED("ask_when_needed"),
    FULLY_AUTOMATED("fully_automated");

    companion object {
        fun fromKey(key: String?): PermissionMode =
            entries.firstOrNull { it.storageKey == key } ?: ASK_WHEN_NEEDED
    }
}

/** A request awaiting a user decision. */
data class PermissionRequest(
    val id: String,
    val capability: Capability,
    val reason: String,
    val requestedBy: String,
    val riskLevel: com.neuron.ai.core.agent.RiskLevel = com.neuron.ai.core.agent.RiskLevel.SAFE,
    /** Optional workspace binding for workspace-scoped decisions. */
    val workspaceId: String? = null
)

/** A durable permission decision the UI can inspect and reset. */
data class PermissionDecision(
    val capability: Capability,
    val workspaceId: String?,
    val mode: AccessMode
)

/**
 * Grants/revokes capabilities and surfaces pending requests to the UI.
 *
 * Semantics:
 * - ALLOW (remembered for the requested scope) → later requests auto-grant.
 * - DENY  (remembered for the requested scope) → later requests auto-deny.
 * - ASK   → the user is prompted now; ONCE means nothing is remembered.
 *
 * DESTRUCTIVE work is never remembered silently: tools carrying the
 * FILESYSTEM_DELETE capability must request it explicitly each time.
 */
interface PermissionManager {
    val pendingRequests: Flow<List<PermissionRequest>>
    val granted: Flow<Set<Capability>>

    /**
     * Suspends until the user decides (or a stored decision answers).
     * Returns true when granted.
     */
    suspend fun request(
        capability: Capability,
        reason: String,
        requestedBy: String
    ): Boolean

    /** Risk-aware variant used by the tool executor. */
    suspend fun request(
        capability: Capability,
        reason: String,
        requestedBy: String,
        riskLevel: com.neuron.ai.core.agent.RiskLevel,
        workspaceId: String? = null
    ): Boolean = request(capability, reason, requestedBy)

    suspend fun grant(requestId: String)
    suspend fun deny(requestId: String)

    /** Applies a scoped decision to a pending request (Allow/Deny once/session/workspace/always). */
    suspend fun decide(requestId: String, granted: Boolean, scope: DecisionScope)

    suspend fun revoke(capability: Capability)
    suspend fun isGranted(capability: Capability): Boolean

    /** User-facing review: every remembered ALLOW/DENY decision. */
    val decisions: Flow<List<PermissionDecision>>
    suspend fun resetDecisions()

    /** Active permission policy chosen by the user. */
    val mode: Flow<PermissionMode>
        get() = kotlinx.coroutines.flow.flowOf(PermissionMode.ASK_WHEN_NEEDED)

    suspend fun setMode(mode: PermissionMode) {}
}
