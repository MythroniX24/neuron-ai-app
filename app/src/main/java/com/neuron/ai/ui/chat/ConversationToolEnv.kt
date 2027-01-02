package com.neuron.ai.ui.chat

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.permissions.PermissionManager
import com.neuron.ai.core.workspace.Workspace
import com.neuron.ai.data.conversation.RoomConversationRepository
import com.neuron.ai.data.tool.WorkspaceToolEnv
import com.neuron.ai.data.workspace.WorkspaceContext
import com.neuron.ai.data.workspace.WorkspaceManagerImpl
import java.io.File

/**
 * Conversation-scoped [WorkspaceToolEnv]: resolves the conversation's active
 * workspace (No Workspace / App Workspace / Selected Folder) and enforces
 * outside-workspace read/edit access & permission prompts.
 */
class ConversationToolEnv(
    private val conversationId: String,
    private val conversations: RoomConversationRepository,
    private val workspaces: WorkspaceManagerImpl,
    private val dispatchers: DispatcherProvider,
    private val deviceRoot: () -> File? = { null },
    private val permissions: PermissionManager? = null,
    private val runtimeSyntaxChecker: (suspend (File, File?) -> String?)? = null,
    override val spilloverStore: com.neuron.ai.context.compression.SpilloverResultStore? = null,
    override val checkpointManager: com.neuron.ai.data.workspace.WorkspaceCheckpointManager? = null,
    private val activeTurnIdProvider: () -> String? = { null },
    private val agentModeProvider: () -> com.neuron.ai.core.agent.AgentMode = { com.neuron.ai.core.agent.AgentMode.ACT },
    override val globalSecretsVault: com.neuron.ai.core.security.GlobalSecretsVault? = null,
    override val appContext: android.content.Context? = null
) : WorkspaceToolEnv {

    private val readPaths = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    override fun recordFileRead(path: String) {
        val norm = path.trim()
        if (norm.isNotEmpty()) readPaths += norm
    }

    override fun wasFileRead(path: String): Boolean = path.trim() in readPaths

    override suspend fun activeProjectId(): String? = conversations.getConversation(conversationId)?.projectId

    override suspend fun activeWorkspace(): WorkspaceContext? {
        val wsId = conversations.getConversation(conversationId)?.workspaceId
        if (wsId != null) {
            if (wsId == WorkspaceManagerImpl.APP_WORKSPACE_ID) {
                return WorkspaceContext(workspaces.ensureAppWorkspace(), dispatchers)
            }
            workspaces.get(wsId)?.let { return WorkspaceContext(it, dispatchers) }
        }
        val root = deviceRoot() ?: workspaces.appWorkspaceDir.apply { mkdirs() }
        return WorkspaceContext(
            Workspace(
                id = DEVICE_WORKSPACE_ID,
                name = if (deviceRoot() != null) "Device storage" else "App storage",
                rootPath = root.canonicalPath,
                createdAtEpochMs = 0L,
                lastOpenedAtEpochMs = 0L
            ),
            dispatchers
        )
    }

    override suspend fun resolveWorkspaceForPath(
        targetPath: String?,
        isWrite: Boolean
    ): Pair<WorkspaceContext?, String?> {
        val conv = conversations.getConversation(conversationId)
        val primary = activeWorkspace()
            ?: return null to "No workspace or storage root available."
        val extRoot = deviceRoot()?.canonicalFile
        val raw = targetPath?.trim().orEmpty()
        val wsId = conv?.workspaceId
        val allowOutside = conv?.allowOutsideWorkspace ?: true

        if (raw.isBlank() || raw == "." || raw == "/workspace" || raw == "/workspace/") {
            return primary to null
        }

        // Handle explicit `/workspace/...` always against active primary workspace
        if (raw.startsWith("/workspace/")) {
            return if (primary.resolve(raw) != null) primary to null
            else null to "Path '$targetPath' escapes workspace '${primary.workspace.name}'."
        }

        // Fast-path public Android folder shortcuts (`Download`, `Downloads`, `Documents`, `Pictures`, `DCIM`, etc.)
        if (!raw.startsWith("/") && !raw.startsWith("~/") &&
            com.neuron.ai.data.workspace.StoragePathResolver.isPublicShortcut(raw)
        ) {
            val wsExisting = primary.resolve(raw)?.takeIf { it.exists() }
            if (wsExisting != null) return primary to null
            if (!allowOutside) {
                return null to "Access blocked: '$raw' targets external storage outside workspace '${primary.workspace.name}'."
            }
            if (extRoot != null) {
                val mappedRel = com.neuron.ai.data.workspace.StoragePathResolver.normalizePublicShortcut(raw)
                val extContext = WorkspaceContext(
                    Workspace(
                        id = DEVICE_WORKSPACE_ID,
                        name = "External storage",
                        rootPath = extRoot.canonicalPath,
                        createdAtEpochMs = 0L,
                        lastOpenedAtEpochMs = 0L
                    ),
                    dispatchers
                )
                if (mappedRel != raw) {
                    // Rewrite symlink alias e.g. `Downloads` -> `Download` inside caller if exact path resolves
                    return extContext to null
                }
                return extContext to null
            }
        }

        // In "No Workspace" mode (wsId == null), primary is already extRoot or app storage.
        // Still normalize `/sdcard/...` and `~/...` cleanly against extRoot when present.
        if (wsId == null) {
            val normAbs = com.neuron.ai.data.workspace.StoragePathResolver.normalizeAbsoluteAlias(raw, extRoot)
            if (normAbs != null && primary.resolve(normAbs) != null) {
                return primary to null
            }
            if (primary.resolve(raw) != null) {
                return primary to null
            }
            // Also allow app-internal files/workspace paths even when extRoot is the primary device storage root
            val targetFile = normAbs?.let { File(it).canonicalFile }
            if (targetFile != null) {
                val appRoot = workspaces.appWorkspaceDir.parentFile?.canonicalFile
                if (appRoot != null &&
                    com.neuron.ai.data.workspace.StoragePathResolver.isInsideDirectory(targetFile, appRoot)
                ) {
                    val appCtx = WorkspaceContext(
                        Workspace(
                            id = WorkspaceManagerImpl.APP_WORKSPACE_ID,
                            name = "App storage",
                            rootPath = appRoot.canonicalPath,
                            createdAtEpochMs = 0L,
                            lastOpenedAtEpochMs = 0L
                        ),
                        dispatchers
                    )
                    return appCtx to null
                }
            }
            return if (raw.startsWith("/")) {
                null to "Access denied: '$targetPath' is outside granted storage."
            } else {
                primary to null
            }
        }

        // Inside the selected workspace? Always allowed cleanly.
        if (primary.resolve(raw) != null) {
            return primary to null
        }

        // Path is outside the selected workspace root!
        val isAbsolute = raw.startsWith(File.separator) || raw.startsWith("~/")
        if (!isAbsolute) {
            return null to "Path '$targetPath' escapes workspace '${primary.workspace.name}'."
        }

        if (!allowOutside) {
            return null to "Access blocked: '$targetPath' is outside workspace '${primary.workspace.name}'. Enable 'Allow AI outside workspace' in Chat Menu → Workspace if needed."
        }

        if (conv?.askPermissionOutsideWorkspace == true && permissions != null) {
            val granted = permissions.request(
                capability = if (isWrite) Capability.FILESYSTEM_WRITE else Capability.FILESYSTEM_READ,
                reason = "Allow AI to ${if (isWrite) "edit" else "access"} '$targetPath' outside workspace '${primary.workspace.name}'?",
                requestedBy = if (isWrite) "External file write" else "External file read",
                riskLevel = if (isWrite) RiskLevel.ELEVATED else RiskLevel.SAFE
            )
            if (!granted) {
                return null to "User denied access to external path '$targetPath'."
            }
        }

        val resolvedExt = extRoot
            ?: return null to "Access denied: '$targetPath' is outside workspace '${primary.workspace.name}', and shared storage access is not granted in Settings → Storage access."
        val normAbs = com.neuron.ai.data.workspace.StoragePathResolver.normalizeAbsoluteAlias(raw, resolvedExt) ?: raw
        val extContext = WorkspaceContext(
            Workspace(
                id = DEVICE_WORKSPACE_ID,
                name = "External storage",
                rootPath = resolvedExt.canonicalPath,
                createdAtEpochMs = 0L,
                lastOpenedAtEpochMs = 0L
            ),
            dispatchers
        )
        return if (extContext.resolve(normAbs) != null) {
            extContext to null
        } else {
            null to "Access denied: '$targetPath' is outside granted storage and active workspace."
        }
    }

    override suspend fun isOutsideWorkspaceAllowed(): Boolean {
        val conv = conversations.getConversation(conversationId) ?: return true
        if (conv.workspaceId == null) return true
        return conv.allowOutsideWorkspace
    }

    override suspend fun boundWorkspaceRoot(): File? {
        val conv = conversations.getConversation(conversationId) ?: return null
        if (conv.workspaceId == null) return null
        return activeWorkspace()?.root
    }

    override suspend fun terminalEnabled(): Boolean =
        conversations.getConversation(conversationId)?.terminalEnabled ?: false

    override suspend fun browserEnabled(): Boolean =
        conversations.getConversation(conversationId)?.browserEnabled ?: true

    override suspend fun terminalSessionKey(): String = conversationId

    override suspend fun runRuntimeSyntaxCheck(hostFile: File, workingDir: File?): String? =
        runtimeSyntaxChecker?.invoke(hostFile, workingDir)

    override suspend fun activeCheckpointContext(): Pair<String, String>? =
        conversationId to (activeTurnIdProvider()?.takeIf { it.isNotBlank() } ?: "turn-latest")

    override fun activeAgentMode(): com.neuron.ai.core.agent.AgentMode =
        agentModeProvider()

    companion object {
        const val DEVICE_WORKSPACE_ID = "device"
    }
}
