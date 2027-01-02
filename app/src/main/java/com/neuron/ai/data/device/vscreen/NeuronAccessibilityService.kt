/*
 * Neuron AI — Read-Only Multi-Display Accessibility Bridge
 *
 * Adapted from Agent-VScreen VScreenAccessibilityService.kt & A11yTree.kt
 * (https://github.com/kilolonion/agent-vscreen)
 * Copyright (c) 2026 kilolonion — Licensed under the MIT License.
 */
package com.neuron.ai.data.device.vscreen

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.Keep
import com.neuron.ai.BuildConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Optional read-only AccessibilityService (`canPerformGestures="false"`) that coexists
 * cleanly with other accessibility services while unlocking sub-15ms UI tree extraction,
 * Unicode `ACTION_SET_TEXT` typing, instant `ACTION_CLICK` / `ACTION_SCROLL`, and
 * event-driven per-display UI change timestamps ([stateChangedAt], [contentChangedAt]).
 */
@Keep
class NeuronAccessibilityService : AccessibilityService() {

    data class ToastEvent(
        val epochMs: Long,
        val monoMs: Long,
        val packageName: String,
        val text: String
    )

    data class DisplayWindowRoot(
        val root: AccessibilityNodeInfo,
        val windowId: Int,
        val layer: Int,
        val typeLabel: String
    )

    override fun onServiceConnected() {
        instance = this
        _connected.value = true
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        _connected.value = false
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        _connected.value = false
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        val rawId = runCatching { displayOfMethod?.invoke(e) as? Int }.getOrNull()
        val id = when {
            rawId != null && rawId >= 0 -> rawId
            e.windowId >= 0 -> windowDisplayMap[e.windowId] ?: -1
            else -> -1
        }
        val now = SystemClock.elapsedRealtime()
        when (e.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                stateAt[id] = now
                if (id < 0) stateAt[-1] = now
                notifyEventWaiters(id)
            }
            AccessibilityEvent.TYPE_WINDOWS_CHANGED, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                contentAt[id] = now
                if (id < 0) contentAt[-1] = now
                notifyEventWaiters(id)
            }
            AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED -> {
                val cls = e.className?.toString().orEmpty()
                if (cls == "android.widget.Toast") {
                    val pkg = e.packageName?.toString().orEmpty()
                    val joined = e.text.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
                        .joinToString(" ")
                        .take(200)
                    if (pkg.isNotEmpty() && joined.isNotEmpty()) {
                        recordToast(pkg, joined, System.currentTimeMillis(), now)
                        notifyEventWaiters(id)
                    }
                }
            }
        }
    }

    override fun onInterrupt() {}

    fun windowRootsForDisplay(displayId: Int): List<DisplayWindowRoot> {
        val own = runCatching { applicationContext.packageName }.getOrDefault(BuildConfig.APPLICATION_ID)
        val out = ArrayList<DisplayWindowRoot>()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val windows = windowsOnAllDisplays.get(displayId)
                if (windows != null) {
                    // Sort topmost windows (higher layer) first so dialogs/bottom sheets appear before base activity
                    val sorted = windows.sortedByDescending { runCatching { it.layer }.getOrDefault(0) }
                    for (w in sorted) {
                        val wid = runCatching { w.id }.getOrDefault(-1)
                        if (wid >= 0) windowDisplayMap[wid] = displayId
                        if (w.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
                        val wd = runCatching { w.displayId }.getOrDefault(displayId)
                        if (wd != displayId) continue
                        val root = w.root ?: continue
                        if (displayId != Display.DEFAULT_DISPLAY && root.packageName?.toString() == own) continue
                        val typeLabel = when (w.type) {
                            AccessibilityWindowInfo.TYPE_APPLICATION -> {
                                if (out.isNotEmpty()) "popup" else "app"
                            }
                            AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "ime"
                            AccessibilityWindowInfo.TYPE_SYSTEM -> "dialog"
                            AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> "divider"
                            else -> "window"
                        }
                        out.add(
                            DisplayWindowRoot(
                                root = root,
                                windowId = wid,
                                layer = runCatching { w.layer }.getOrDefault(0),
                                typeLabel = typeLabel
                            )
                        )
                    }
                }
            }
            if (out.isEmpty() && displayId == Display.DEFAULT_DISPLAY) {
                rootInActiveWindow?.let { root ->
                    val wid = root.windowId
                    if (wid >= 0) windowDisplayMap[wid] = displayId
                    out.add(DisplayWindowRoot(root = root, windowId = wid, layer = 0, typeLabel = "app"))
                }
            }
        } catch (_: Throwable) {
        }
        return out
    }

    fun rootNodesForDisplay(displayId: Int): List<AccessibilityNodeInfo> =
        windowRootsForDisplay(displayId).map { it.root }

    fun hasWindowForPackage(displayId: Int, pkg: String): Boolean {
        val roots = windowRootsForDisplay(displayId)
        if (roots.isEmpty()) return false
        return roots.any { wr ->
            val rootPkg = wr.root.packageName?.toString()
            (rootPkg == pkg || pkg.isBlank()) && wr.root.childCount > 0
        }
    }

    fun snapshotForDisplay(
        displayId: Int,
        width: Int,
        height: Int,
        foregroundPackage: String?,
        foregroundActivity: String?,
        frameVersion: Long,
        activeTaskCount: Int = -1,
        toFrame: (Rect) -> Rect = { it }
    ): VScreenUiSnapshot? {
        val windows = windowRootsForDisplay(displayId)
        if (windows.isEmpty()) return null
        val elements = ArrayList<VScreenUiElement>(64)
        var seen = 0
        var nextId = 1
        var topPkg = foregroundPackage

        fun walk(node: AccessibilityNodeInfo?, depth: Int, win: DisplayWindowRoot) {
            if (node == null || depth > 48 || seen++ > 2_500) return
            if (node.isVisibleToUser) {
                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val resId = node.viewIdResourceName?.trim().orEmpty()
                val cls = node.className?.toString()?.trim().orEmpty()
                val pkg = node.packageName?.toString()?.trim().orEmpty()
                if (topPkg.isNullOrBlank() && pkg.isNotBlank() && pkg != "com.android.systemui") {
                    topPkg = pkg
                }
                val rawRect = Rect().also { node.getBoundsInScreen(it) }
                val rect = toFrame(rawRect)
                val interesting = text.isNotEmpty() || desc.isNotEmpty() || node.isClickable ||
                    node.isEditable || node.isScrollable || node.isCheckable || node.isFocused
                if (interesting && !rect.isEmpty) {
                    elements += VScreenUiElement(
                        id = nextId++,
                        text = text,
                        contentDesc = desc,
                        resourceId = resId,
                        className = cls,
                        packageName = pkg,
                        bounds = VScreenUiBounds(rect.left, rect.top, rect.right, rect.bottom),
                        clickable = node.isClickable,
                        longClickable = node.isLongClickable,
                        editable = node.isEditable,
                        scrollable = node.isScrollable,
                        checkable = node.isCheckable,
                        checked = node.isChecked,
                        focused = node.isFocused,
                        enabled = node.isEnabled,
                        password = node.isPassword,
                        windowId = win.windowId,
                        windowLayer = win.layer,
                        windowType = win.typeLabel
                    )
                }
            }
            for (i in 0 until node.childCount) {
                walk(runCatching { node.getChild(i) }.getOrNull(), depth + 1, win)
            }
        }

        windows.forEach { win -> walk(win.root, 0, win) }
        val toasts = recentToastsSince(System.currentTimeMillis() - 4_000L).map { "${it.packageName}: ${it.text}" }
        return VScreenUiSnapshot(
            displayId = displayId,
            width = width,
            height = height,
            foregroundPackage = topPkg,
            foregroundActivity = foregroundActivity,
            elements = elements,
            source = "a11y_ipc",
            capturedAtMs = SystemClock.elapsedRealtime(),
            frameVersion = frameVersion,
            toasts = toasts,
            windowCount = windows.size,
            activeTaskCount = activeTaskCount
        )
    }

    fun performTapOnDisplay(displayId: Int, element: VScreenUiElement): Boolean {
        val node = findNode(displayId, element) ?: return false
        val clickableTarget = generateSequence(node) { it.parent }.firstOrNull {
            it.isClickable || it.isEditable || it.isCheckable
        } ?: node
        return runCatching { clickableTarget.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
    }

    fun performSetTextOnDisplay(
        displayId: Int,
        element: VScreenUiElement?,
        text: String
    ): Boolean {
        val node = if (element != null) {
            findNode(displayId, element)
        } else {
            findFocusedEditable(displayId)
        } ?: return false
        val editableTarget = if (node.isEditable) node else findFocusedEditable(displayId) ?: node
        runCatching { editableTarget.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return runCatching {
            editableTarget.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }.getOrDefault(false)
    }

    fun performScrollOnDisplay(displayId: Int, direction: String): Boolean {
        val roots = rootNodesForDisplay(displayId)
        val scrollables = ArrayList<AccessibilityNodeInfo>()
        fun collect(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 40) return
            if (n.isVisibleToUser && n.isScrollable) scrollables += n
            for (i in 0 until n.childCount) collect(runCatching { n.getChild(i) }.getOrNull(), depth + 1)
        }
        roots.forEach { collect(it, 0) }
        val best = scrollables.maxByOrNull { n ->
            Rect().also { n.getBoundsInScreen(it) }.let { it.width().toLong() * it.height().toLong() }
        } ?: return false
        val forward = direction.lowercase() in setOf("down", "right", "forward")
        val actionId = if (forward) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        return runCatching { best.performAction(actionId) }.getOrDefault(false)
    }

    private fun findFocusedEditable(displayId: Int): AccessibilityNodeInfo? {
        val roots = rootNodesForDisplay(displayId)
        var fallbackEditable: AccessibilityNodeInfo? = null
        fun walk(n: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
            if (n == null || depth > 40) return null
            if (n.isVisibleToUser && n.isEditable) {
                if (n.isFocused) return n
                if (fallbackEditable == null) fallbackEditable = n
            }
            for (i in 0 until n.childCount) {
                walk(runCatching { n.getChild(i) }.getOrNull(), depth + 1)?.let { return it }
            }
            return null
        }
        roots.forEach { walk(it, 0)?.let { hit -> return hit } }
        return fallbackEditable
    }

    private fun findNode(displayId: Int, target: VScreenUiElement): AccessibilityNodeInfo? {
        val windows = windowRootsForDisplay(displayId)
        val targetRect = Rect(target.bounds.left, target.bounds.top, target.bounds.right, target.bounds.bottom)
        var best: AccessibilityNodeInfo? = null
        var bestScore = -1
        fun walk(n: AccessibilityNodeInfo?, depth: Int, sameWin: Boolean) {
            if (n == null || depth > 48) return
            if (n.isVisibleToUser) {
                val r = Rect().also { n.getBoundsInScreen(it) }
                val textMatch = target.text.isNotBlank() && n.text?.toString()?.trim() == target.text
                val descMatch = target.contentDesc.isNotBlank() && n.contentDescription?.toString()?.trim() == target.contentDesc
                val idMatch = target.resourceId.isNotBlank() && n.viewIdResourceName == target.resourceId
                val containsCenter = r.contains(targetRect.centerX(), targetRect.centerY())
                val exactBounds = r == targetRect
                val score = (if (exactBounds) 50 else if (containsCenter) 20 else 0) +
                    (if (textMatch) 40 else 0) +
                    (if (descMatch) 30 else 0) +
                    (if (idMatch) 30 else 0) +
                    (if (sameWin) 15 else 0)
                if (score > bestScore && score >= 40) {
                    bestScore = score
                    best = n
                }
            }
            for (i in 0 until n.childCount) {
                walk(runCatching { n.getChild(i) }.getOrNull(), depth + 1, sameWin)
            }
        }
        windows.forEach { win ->
            val sameWin = target.windowId < 0 || win.windowId == target.windowId
            walk(win.root, 0, sameWin)
        }
        return best
    }

    data class NodeMatch(
        val node: AccessibilityNodeInfo,
        val element: VScreenUiElement
    )

    fun findFirstMatchOnDisplay(
        displayId: Int,
        resourceIds: List<String> = emptyList(),
        textQueries: List<String> = emptyList(),
        editableOnly: Boolean = false,
        clickableOnly: Boolean = false,
        toFrame: (Rect) -> Rect = { it }
    ): NodeMatch? {
        val windows = windowRootsForDisplay(displayId)
        if (windows.isEmpty()) return null
        val normalizedIds = resourceIds.map { it.trim() }.filter { it.isNotEmpty() }
        val normalizedText = textQueries.map { it.trim() }.filter { it.isNotEmpty() }
        var seen = 0

        fun matches(n: AccessibilityNodeInfo): Boolean {
            if (!n.isVisibleToUser) return false
            if (editableOnly && !n.isEditable) return false
            if (clickableOnly && !n.isClickable && generateSequence(n.parent) { it.parent }.none { it.isClickable }) return false
            val rid = n.viewIdResourceName?.trim().orEmpty()
            val shortRid = rid.substringAfterLast('/')
            if (normalizedIds.isNotEmpty()) {
                val idHit = normalizedIds.any { q ->
                    rid.equals(q, ignoreCase = true) || shortRid.equals(q.substringAfterLast('/'), ignoreCase = true)
                }
                if (idHit) return true
                if (normalizedText.isEmpty()) return false
            }
            if (normalizedText.isNotEmpty()) {
                val txt = n.text?.toString()?.trim().orEmpty()
                val desc = n.contentDescription?.toString()?.trim().orEmpty()
                return normalizedText.any { q ->
                    txt.contains(q, ignoreCase = true) || desc.contains(q, ignoreCase = true)
                }
            }
            return false
        }

        fun walk(n: AccessibilityNodeInfo?, depth: Int, win: DisplayWindowRoot): NodeMatch? {
            if (n == null || depth > 48 || seen++ > 2_500) return null
            if (matches(n)) {
                val rawRect = Rect().also { n.getBoundsInScreen(it) }
                val rect = toFrame(rawRect)
                if (!rect.isEmpty) {
                    val el = VScreenUiElement(
                        id = 1,
                        text = n.text?.toString()?.trim().orEmpty(),
                        contentDesc = n.contentDescription?.toString()?.trim().orEmpty(),
                        resourceId = n.viewIdResourceName?.trim().orEmpty(),
                        className = n.className?.toString()?.trim().orEmpty(),
                        packageName = n.packageName?.toString()?.trim().orEmpty(),
                        bounds = VScreenUiBounds(rect.left, rect.top, rect.right, rect.bottom),
                        clickable = n.isClickable,
                        longClickable = n.isLongClickable,
                        editable = n.isEditable,
                        scrollable = n.isScrollable,
                        checkable = n.isCheckable,
                        checked = n.isChecked,
                        focused = n.isFocused,
                        enabled = n.isEnabled,
                        password = n.isPassword,
                        windowId = win.windowId,
                        windowLayer = win.layer,
                        windowType = win.typeLabel
                    )
                    return NodeMatch(n, el)
                }
            }
            for (i in 0 until n.childCount) {
                walk(runCatching { n.getChild(i) }.getOrNull(), depth + 1, win)?.let { return it }
            }
            return null
        }

        for (win in windows) {
            walk(win.root, 0, win)?.let { return it }
        }
        return null
    }

    fun clickNode(node: AccessibilityNodeInfo): Boolean {
        val clickableTarget = generateSequence(node) { it.parent }.firstOrNull {
            it.isClickable || it.isEditable || it.isCheckable
        } ?: node
        return runCatching { clickableTarget.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
    }

    suspend fun awaitConditionOnDisplay(
        displayId: Int,
        timeoutMs: Long,
        predicate: () -> Boolean
    ): Boolean {
        if (predicate()) return true
        val deadline = SystemClock.elapsedRealtime() + timeoutMs.coerceAtLeast(40L)
        while (true) {
            if (predicate()) return true
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0L) return false
            val signal = registerEventWaiter(displayId)
            try {
                if (predicate()) return true
                withTimeoutOrNull(remaining.coerceAtMost(90L)) { signal.await() }
            } finally {
                unregisterEventWaiter(signal)
            }
        }
    }

    suspend fun awaitNodeOnDisplay(
        displayId: Int,
        resourceIds: List<String> = emptyList(),
        textQueries: List<String> = emptyList(),
        expectGone: Boolean = false,
        editableOnly: Boolean = false,
        clickableOnly: Boolean = false,
        timeoutMs: Long = 2_500L,
        toFrame: (Rect) -> Rect = { it }
    ): NodeMatch? {
        var lastMatch: NodeMatch? = null
        val matched = awaitConditionOnDisplay(displayId, timeoutMs) {
            val found = findFirstMatchOnDisplay(
                displayId = displayId,
                resourceIds = resourceIds,
                textQueries = textQueries,
                editableOnly = editableOnly,
                clickableOnly = clickableOnly,
                toFrame = toFrame
            )
            if (found != null) lastMatch = found
            if (expectGone) found == null else found != null
        }
        return if (expectGone) {
            if (matched) null else lastMatch
        } else {
            if (matched) lastMatch else null
        }
    }

    companion object {
        private val _connected = MutableStateFlow(false)
        val connected: StateFlow<Boolean> = _connected.asStateFlow()

        @Volatile
        private var instance: NeuronAccessibilityService? = null

        fun getInstance(): NeuronAccessibilityService? = instance

        private val stateAt = ConcurrentHashMap<Int, Long>()
        private val contentAt = ConcurrentHashMap<Int, Long>()
        private val windowDisplayMap = ConcurrentHashMap<Int, Int>()
        private val waiterSeq = AtomicLong(0L)
        private val eventWaiters = ConcurrentHashMap<Long, Pair<Int, CompletableDeferred<Unit>>>()
        private val displayOfMethod = runCatching { AccessibilityEvent::class.java.getMethod("getDisplayId") }.getOrNull()

        private fun registerEventWaiter(displayId: Int): CompletableDeferred<Unit> {
            val id = waiterSeq.incrementAndGet()
            val d = CompletableDeferred<Unit>()
            eventWaiters[id] = displayId to d
            return d
        }

        private fun unregisterEventWaiter(deferred: CompletableDeferred<Unit>) {
            eventWaiters.entries.removeIf { it.value.second === deferred }
        }

        private fun notifyEventWaiters(displayId: Int) {
            eventWaiters.entries.forEach { (_, pair) ->
                val (targetDid, deferred) = pair
                if (displayId < 0 || targetDid < 0 || targetDid == displayId) {
                    deferred.complete(Unit)
                }
            }
        }

        fun stateChangedAt(displayId: Int): Long =
            maxOf(stateAt[displayId] ?: 0L, stateAt[-1] ?: 0L)

        fun contentChangedAt(displayId: Int): Long =
            maxOf(contentAt[displayId] ?: 0L, stateChangedAt(displayId), contentAt[-1] ?: 0L)

        private const val MAX_TOAST_EVENTS = 25
        private val toastLock = Any()
        private val toastRing = ArrayDeque<ToastEvent>(MAX_TOAST_EVENTS)

        private fun recordToast(pkg: String, text: String, epochMs: Long, monoMs: Long) {
            synchronized(toastLock) {
                if (toastRing.size >= MAX_TOAST_EVENTS) toastRing.removeFirst()
                toastRing.addLast(ToastEvent(epochMs, monoMs, pkg, text))
            }
        }

        fun recentToastsSince(minEpochMs: Long): List<ToastEvent> = synchronized(toastLock) {
            toastRing.filter { it.epochMs >= minEpochMs }
        }
    }
}
