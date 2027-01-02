/*
 * Neuron AI — Virtual Screen & Fast Phone Automation Models
 *
 * Adapted in part from Agent-VScreen (https://github.com/kilolonion/agent-vscreen)
 * Copyright (c) 2026 kilolonion — Licensed under the MIT License.
 */
package com.neuron.ai.data.device.vscreen

import android.os.Parcel
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs

enum class VirtualScreenOrientation(val id: String, val label: String) {
    PORTRAIT("portrait", "Portrait"),
    LANDSCAPE("landscape", "Landscape"),
    AUTO_ROTATE("auto", "Auto-Rotate");

    companion object {
        fun fromId(raw: String?): VirtualScreenOrientation =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: PORTRAIT
    }
}

/**
 * Pure event-driven settle budget profiles (eliminates hardcoded 1-2s sleeps).
 * Instead of sleeping fixed durations, waits complete immediately when Accessibility
 * events or ImageReader frames report UI change, bounded by these safety ceilings.
 */
enum class AutomationSpeedProfile(
    val id: String,
    val label: String,
    val tapHoldMs: Int,
    val swipeDurationMs: Int,
    val settleMaxMs: Long,
    val postLaunchWaitMs: Long,
    val pollIntervalMs: Long,
    val cacheTtlMs: Long
) {
    ULTRA_FAST(
        id = "ultra_fast",
        label = "Ultra Fast",
        tapHoldMs = 36,
        swipeDurationMs = 190,
        settleMaxMs = 260L,
        postLaunchWaitMs = 900L,
        pollIntervalMs = 20L,
        cacheTtlMs = 700L
    ),
    BALANCED(
        id = "balanced",
        label = "Balanced",
        tapHoldMs = 48,
        swipeDurationMs = 260,
        settleMaxMs = 480L,
        postLaunchWaitMs = 1_300L,
        pollIntervalMs = 30L,
        cacheTtlMs = 1_100L
    ),
    CONSERVATIVE(
        id = "conservative",
        label = "Conservative",
        tapHoldMs = 64,
        swipeDurationMs = 340,
        settleMaxMs = 800L,
        postLaunchWaitMs = 1_800L,
        pollIntervalMs = 40L,
        cacheTtlMs = 1_400L
    );

    companion object {
        fun fromId(raw: String?): AutomationSpeedProfile =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: ULTRA_FAST
    }
}

enum class VirtualScreenLifecycleState(val label: String) {
    STOPPED("Stopped"),
    STARTING("Starting"),
    ACTIVE("Live"),
    PAUSED("Paused"),
    PARKED("Parked"),
    RECOVERING("Recovering"),
    ERROR("Error")
}

data class VirtualScreenResolutionPreset(
    val id: String,
    val label: String,
    val width: Int,
    val height: Int,
    val dpi: Int
)

data class VirtualScreenConfig(
    val width: Int = 720,
    val height: Int = 1600,
    val dpi: Int = 320,
    val orientation: VirtualScreenOrientation = VirtualScreenOrientation.PORTRAIT,
    val targetFps: Int = 30,
    val speedProfile: AutomationSpeedProfile = AutomationSpeedProfile.ULTRA_FAST,
    val hideSoftKeyboard: Boolean = true,
    val muteAudio: Boolean = false,
    val keepMainFocus: Boolean = true
) {
    fun effectiveDimensions(): Pair<Int, Int> {
        val w = width.coerceIn(360, 1440)
        val h = height.coerceIn(480, 3200)
        return when (orientation) {
            VirtualScreenOrientation.LANDSCAPE -> if (w < h) h to w else w to h
            VirtualScreenOrientation.PORTRAIT, VirtualScreenOrientation.AUTO_ROTATE ->
                if (w > h) h to w else w to h
        }
    }

    fun minFrameIntervalMs(): Long = (1000L / targetFps.coerceIn(5, 60)).coerceAtLeast(16L)

    companion object {
        val PRESETS = listOf(
            VirtualScreenResolutionPreset("fast", "540x1200", 540, 1200, 240),
            VirtualScreenResolutionPreset("hd", "720x1600", 720, 1600, 320),
            VirtualScreenResolutionPreset("fhd", "1080x2400", 1080, 2400, 420)
        )
        val FPS_OPTIONS = listOf(5, 15, 30, 60)
        val DPI_OPTIONS = listOf(240, 320, 420, 480)
    }
}

data class VScreenDisplayTask(
    val taskId: Int,
    val component: String?,
    val visible: Boolean,
    val activityType: Int,
    val rootTop: String?,
    val windowingMode: Int = VScreenTaskWindows.UNDEFINED,
    val userId: Int = -1
) {
    val pkg: String? get() = (rootTop ?: component)?.substringBefore('/')
    val isAppTask: Boolean get() = activityType !in setOf(2, 3, 4, 5)
}

// ============================================================================
// Adapted from Agent-VScreen InputReport.kt (MIT License, Copyright 2026 kilolonion)
// ============================================================================

enum class VScreenDelivery {
    NOT_SENT,
    SENT,
    UNKNOWN
}

data class VScreenInputReport(
    val delivery: VScreenDelivery,
    val sent: Int = 0,
    val of: Int = 0,
    val slowMs: Long = 0L,
    val dropped: Boolean = false,
    val error: Throwable? = null
) {
    fun write(p: Parcel) {
        p.writeInt(delivery.ordinal)
        p.writeInt(sent)
        p.writeInt(of)
        p.writeLong(slowMs)
        p.writeInt(if (dropped) 1 else 0)
    }

    companion object {
        fun counted(sent: Int, of: Int, slowMs: Long, dropped: Boolean = false) = VScreenInputReport(
            delivery = when {
                sent == 0 -> VScreenDelivery.NOT_SENT
                sent < of || dropped -> VScreenDelivery.UNKNOWN
                else -> VScreenDelivery.SENT
            },
            sent = sent,
            of = of,
            slowMs = slowMs,
            dropped = dropped
        )

        fun read(p: Parcel): VScreenInputReport = VScreenInputReport(
            delivery = VScreenDelivery.entries.getOrElse(p.readInt()) { VScreenDelivery.UNKNOWN },
            sent = p.readInt(),
            of = p.readInt(),
            slowMs = p.readLong(),
            dropped = p.readInt() != 0
        )

        fun failed(e: Throwable): VScreenInputReport = VScreenInputReport(
            delivery = if ((e as? VScreenServiceFault)?.sent == false) VScreenDelivery.NOT_SENT else VScreenDelivery.UNKNOWN,
            error = e
        )
    }
}

class VScreenKeyRun<E>(
    private val now: () -> Long,
    private val until: Long,
    private val admits: () -> Boolean,
    private val send: (E, Boolean) -> Boolean,
    private val cancel: (E) -> Unit
) {
    class Key<E>(val code: Int, val down: Boolean, val event: () -> E, val waitMs: Long = 0L)

    fun run(keys: List<Key<E>>, confirmLast: Boolean): VScreenInputReport {
        val held = LinkedHashMap<Int, E>()
        var sent = 0
        var slow = 0L
        var dropped = false
        try {
            for ((i, k) in keys.withIndex()) {
                if (k.waitMs > 0) Thread.sleep(k.waitMs)
                val fresh = k.down && k.code !in held
                if (!admits() || fresh && (slow >= STALL_MS || now() >= until)) break
                val e = k.event()
                val last = i == keys.lastIndex
                val t0 = now()
                val taken = try {
                    send(e, confirmLast && last)
                } catch (_: Exception) {
                    dropped = true
                    sent++
                    if (k.down) held[k.code] = e
                    break
                }
                slow = maxOf(slow, now() - t0)
                if (!taken) {
                    if (last && confirmLast) {
                        dropped = true
                        sent++
                        if (!k.down) held.remove(k.code)
                    }
                    break
                }
                sent++
                if (k.down) held[k.code] = e else held.remove(k.code)
            }
        } finally {
            held.values.reversed().forEach(cancel)
        }
        return VScreenInputReport.counted(sent, keys.size, slow, dropped)
    }

    companion object {
        const val STALL_MS = 1_000L
    }
}

// ============================================================================
// Adapted from Agent-VScreen InputFence.kt (MIT License, Copyright 2026 kilolonion)
// ============================================================================

class VScreenInputFence {
    companion object {
        const val USER = -1L
        const val UNSET = Long.MIN_VALUE
        const val USER_FINGER = 9

        fun admits(fenceEpoch: Long, agentAllowed: Boolean, epoch: Long): Boolean = when {
            epoch == USER -> true
            fenceEpoch == UNSET -> true
            else -> agentAllowed && epoch >= fenceEpoch
        }

        fun cancels(epoch: Long, pointerId: Int): Boolean =
            (pointerId == USER_FINGER) == (epoch == USER)
    }

    private class Rule(val epoch: Long, val agentAllowed: Boolean)
    private class Gate {
        @Volatile
        var rule = Rule(UNSET, true)
        val lock = Any()
    }

    private val gates = HashMap<Int, Gate>()

    private fun gate(displayId: Int): Gate = synchronized(gates) { gates.getOrPut(displayId) { Gate() } }

    fun admits(displayId: Int, epoch: Long): Boolean =
        gate(displayId).rule.let { admits(it.epoch, it.agentAllowed, epoch) }

    fun lock(displayId: Int): Any = gate(displayId).lock

    fun set(displayId: Int, epoch: Long, agentAllowed: Boolean): Long {
        val g = gate(displayId)
        synchronized(g) {
            if (g.rule.epoch == UNSET || epoch >= g.rule.epoch) g.rule = Rule(epoch, agentAllowed)
            return g.rule.epoch
        }
    }

    fun forget(displayId: Int) {
        synchronized(gates) { gates.remove(displayId) }
    }
}

// ============================================================================
// Adapted from Agent-VScreen TaskWindows.kt (MIT License, Copyright 2026 kilolonion)
// ============================================================================

object VScreenTaskWindows {
    const val UNDEFINED = 0
    const val FULLSCREEN = 1
    const val PINNED = 2
    const val SPLIT_PRIMARY = 3
    const val SPLIT_SECONDARY = 4
    const val FREEFORM = 5
    const val MULTI_WINDOW = 6

    fun isFullscreen(mode: Int): Boolean = mode == UNDEFINED || mode == FULLSCREEN

    fun name(mode: Int): String = when (mode) {
        UNDEFINED -> "undefined"
        FULLSCREEN -> "fullscreen"
        PINNED -> "pinned"
        SPLIT_PRIMARY -> "split-primary"
        SPLIT_SECONDARY -> "split-secondary"
        FREEFORM -> "freeform"
        MULTI_WINDOW -> "multi-window"
        else -> "mode $mode"
    }

    data class RootView(val rootId: Int, val mode: Int, val type: Int, val children: List<Int>)
    data class Fix(val taskId: Int, val fromMode: Int, val detach: Boolean, val toBack: Boolean)

    private fun isApp(type: Int): Boolean = type == 0 || type == 1

    private fun multiChild(r: RootView): Boolean =
        r.children.size > 1 || (r.children.size == 1 && r.children[0] != r.rootId && r.mode == MULTI_WINDOW)

    fun fixes(roots: List<RootView>, givenUp: Set<Pair<Int, Int>> = emptySet()): List<Fix> = roots
        .filter { isApp(it.type) && !isFullscreen(it.mode) }
        .flatMap { r ->
            val tasks = if (multiChild(r)) {
                r.children.filter { it != r.rootId }
            } else {
                listOf(r.children.singleOrNull() ?: r.rootId)
            }
            tasks.map { Fix(it, r.mode, detach = multiChild(r), toBack = r.mode == PINNED) }
        }
        .filter { (it.taskId to it.fromMode) !in givenUp }

    fun detachBeforeMove(root: RootView?, taskId: Int): Boolean =
        root != null && root.rootId != taskId && !isFullscreen(root.mode) && multiChild(root)

    fun moveIds(root: RootView?, taskId: Int): List<Int> = when {
        root == null -> listOf(taskId)
        root.rootId == taskId -> listOf(taskId)
        root.children.size <= 1 -> listOf(root.rootId, taskId)
        else -> listOf(taskId)
    }
}

// ============================================================================
// Adapted from Agent-VScreen VScreenMotion.kt (MIT License, Copyright 2026 kilolonion)
// ============================================================================

class VScreenMotionTrack(val cols: Int = 12, val rows: Int = 20) {
    companion object {
        const val MIN_SPAN_MS = 2_500L
        const val WINDOW_MS = 3_000L
        const val LONG_WINDOW_MS = 10_000L
        const val MIN_BURSTS = 2
        const val BURST_GAP_MS = 800L
        const val ACTION_MS = 1_500L
        const val RATE = 0.55
        const val RATE_TOUCHED = 0.15
        const val MIN_LOOKS = 10
        const val MIN_CELLS = 3
    }

    private val looks = ArrayDeque<Pair<Long, BooleanArray>>()
    private val actions = ArrayDeque<Pair<Long, Long>>()

    @Synchronized
    fun feed(atMs: Long, cells: BooleanArray) {
        if (cells.size != cols * rows) return
        looks.addLast(atMs to cells)
        while (looks.isNotEmpty() && atMs - looks.first().first > LONG_WINDOW_MS) looks.removeFirst()
    }

    @Synchronized
    fun action(startMs: Long, endMs: Long = startMs) {
        actions.addLast(startMs to endMs)
        while (actions.isNotEmpty() && endMs - actions.first().second > LONG_WINDOW_MS + ACTION_MS) actions.removeFirst()
    }

    @Synchronized
    fun clear() {
        looks.clear()
        actions.clear()
    }

    private fun ours(t: Long) = actions.any { (a, b) -> t >= a - 100L && t <= b + ACTION_MS }

    private fun excludedAfter(t: Long, now: Long): Long = actions.sumOf { (a, b) ->
        maxOf(0L, minOf(now, b + ACTION_MS) - maxOf(t, a - 100L))
    }

    @Synchronized
    fun moving(nowMs: Long, minSpanMs: Long = MIN_SPAN_MS, sinceMs: Long = 0L): BooleanArray? {
        val own = looks.filter { it.first >= sinceMs && nowMs - it.first <= LONG_WINDOW_MS && !ours(it.first) }
        val fresh = own.filter { nowMs - it.first - excludedAfter(it.first, nowMs) <= WINDOW_MS }
        val n = cols * rows
        val counts = IntArray(n)
        for ((_, c) in fresh) for (i in c.indices) if (c[i]) counts[i]++
        val shortOk = fresh.size >= (if (minSpanMs >= MIN_SPAN_MS) MIN_LOOKS else 6) &&
            fresh.last().first - fresh.first().first >= minSpanMs - 500L
        val bursts = IntArray(n)
        val lastAt = LongArray(n)
        val longCounts = IntArray(n)
        for ((t, c) in own) for (i in c.indices) if (c[i]) {
            longCounts[i]++
            if (lastAt[i] == 0L || t - lastAt[i] > BURST_GAP_MS) bursts[i]++
            lastAt[i] = t
        }
        val longOk = own.size >= MIN_LOOKS && own.last().first - own.first().first >= 5_000L
        val core = BooleanArray(n) { (shortOk && counts[it] >= fresh.size * RATE) || (longOk && bursts[it] >= MIN_BURSTS) }
        val touched = BooleanArray(n) {
            core[it] || (shortOk && counts[it] >= 2 && counts[it] >= fresh.size * RATE_TOUCHED) ||
                (longOk && longCounts[it] >= 2 && bursts[it] >= MIN_BURSTS)
        }
        val keep = BooleanArray(n)
        val seen = BooleanArray(n)
        for (s in touched.indices) {
            if (!touched[s] || seen[s]) continue
            val group = ArrayList<Int>()
            val st = ArrayDeque<Int>()
            st.addLast(s)
            seen[s] = true
            while (st.isNotEmpty()) {
                val i = st.removeLast()
                group += i
                val cx = i % cols
                val cy = i / cols
                for (dy in -2..2) for (dx in -2..2) {
                    if (dx == 0 && dy == 0) continue
                    val nx = cx + dx
                    val ny = cy + dy
                    if (nx !in 0 until cols || ny !in 0 until rows) continue
                    val j = ny * cols + nx
                    if (touched[j] && !seen[j]) {
                        seen[j] = true
                        st.addLast(j)
                    }
                }
            }
            if (group.count { core[it] } < MIN_CELLS) continue
            val x0 = group.minOf { it % cols }
            val x1 = group.maxOf { it % cols }
            val y0 = group.minOf { it / cols }
            val y1 = group.maxOf { it / cols }
            for (y in y0..y1) for (x in x0..x1) keep[y * cols + x] = true
        }
        return keep.takeIf { k -> k.any { it } }
    }
}

// ============================================================================
// Pure-JVM UI Element Snapshot, Matching & Diff (Accessibility + uiautomator XML)
// ============================================================================

data class VScreenUiBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val isEmpty: Boolean get() = width <= 0 || height <= 0
}

data class VScreenUiElement(
    val id: Int,
    val text: String,
    val contentDesc: String,
    val resourceId: String,
    val className: String,
    val packageName: String,
    val bounds: VScreenUiBounds,
    val clickable: Boolean,
    val longClickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val checkable: Boolean,
    val checked: Boolean,
    val focused: Boolean,
    val enabled: Boolean,
    val password: Boolean,
    val windowId: Int = -1,
    val windowLayer: Int = -1,
    val windowType: String = ""
) {
    val primaryLabel: String
        get() = text.ifBlank { contentDesc }.ifBlank { resourceId.substringAfterLast('/') }

    fun toCompactLine(): String = buildString {
        append("[$id] ")
        if (windowType.isNotBlank() && windowType != "app") {
            append("{$windowType} ")
        }
        val shortCls = className.substringAfterLast('.').ifBlank { "View" }
        append("<$shortCls>")
        if (text.isNotBlank()) append(" \"${text.replace('\n', ' ').take(90)}\"")
        if (contentDesc.isNotBlank() && contentDesc != text) {
            append(" desc=\"${contentDesc.replace('\n', ' ').take(60)}\"")
        }
        if (resourceId.isNotBlank()) {
            append(" id=${resourceId.substringAfterLast('/')}")
        }
        val flags = buildList {
            if (clickable) add("clickable")
            if (editable) add("editable")
            if (scrollable) add("scrollable")
            if (checkable) add(if (checked) "checked" else "unchecked")
            if (focused) add("focused")
            if (!enabled) add("disabled")
            if (password) add("password")
        }
        if (flags.isNotEmpty()) append(" (${flags.joinToString(",")})")
        append(" @(${bounds.centerX},${bounds.centerY}) [${bounds.left},${bounds.top},${bounds.right},${bounds.bottom}]")
    }
}

data class VScreenUiSnapshot(
    val displayId: Int,
    val width: Int,
    val height: Int,
    val foregroundPackage: String?,
    val foregroundActivity: String?,
    val elements: List<VScreenUiElement>,
    val source: String,
    val capturedAtMs: Long,
    val frameVersion: Long,
    val toasts: List<String> = emptyList(),
    val fromCache: Boolean = false,
    val windowCount: Int = 1,
    val activeTaskCount: Int = -1
) {
    fun signature(): String = buildString {
        append(foregroundPackage.orEmpty()).append('|')
        append(foregroundActivity.orEmpty()).append('|')
        elements.take(60).forEach { el ->
            append(el.text.take(24)).append(':').append(el.contentDesc.take(18)).append(':')
                .append(el.bounds.centerX).append(',').append(el.bounds.centerY).append(';')
        }
    }

    fun diffFrom(previous: VScreenUiSnapshot?): List<String> {
        if (previous == null) return emptyList()
        if (previous.displayId != displayId) return emptyList()
        if (previous.elements.isEmpty() || elements.isEmpty()) return emptyList()
        if (previous.source.endsWith("_metadata") || source.endsWith("_metadata")) return emptyList()
        if (previous.source == "empty_display" || source == "empty_display") return emptyList()
        val prevLabels = previous.elements.mapNotNull { it.primaryLabel.takeIf { s -> s.isNotBlank() } }.toSet()
        val curLabels = elements.mapNotNull { it.primaryLabel.takeIf { s -> s.isNotBlank() } }.toSet()
        val added = (curLabels - prevLabels).take(10).map { "+ $it" }
        val removed = (prevLabels - curLabels).take(8).map { "- $it" }
        return added + removed
    }

    fun renderForAi(maxElements: Int = 65, previous: VScreenUiSnapshot? = null): String = buildString {
        append("Display: ").append(if (displayId == 0) "main:0" else "virtual:$displayId")
        append(" (${width}x${height})")
        append(" | Source: ").append(source)
        if (windowCount > 1) append(" | Windows: $windowCount")
        if (fromCache) append(" [cached]")
        appendLine()
        append("Foreground: ").append(foregroundActivity ?: foregroundPackage ?: "(none)")
        appendLine()
        if (toasts.isNotEmpty()) {
            appendLine("Recent Toasts: ${toasts.joinToString(" | ")}")
        }
        val diff = diffFrom(previous)
        if (diff.isNotEmpty()) {
            appendLine("Changes since last inspect:")
            diff.forEach { appendLine("  $it") }
        }
        if (elements.isEmpty()) {
            if (source == "empty_display" || activeTaskCount == 0) {
                appendLine("UI Elements (0): Display has 0 active app tasks (idle/blank). Launch an app with device.launch_app first.")
            } else {
                appendLine("Interactive/Visible UI Elements (0): App '${foregroundPackage ?: "unknown"}' has no Accessibility/XML nodes (game, WebGL, Flutter, or media canvas). Capture a screenshot (device.screenshot) or use visual coordinates.")
            }
        } else {
            val shown = elements.take(maxElements)
            appendLine("UI Elements (${shown.size}/${elements.size}):")
            shown.forEach { appendLine(it.toCompactLine()) }
            if (elements.size > shown.size) {
                appendLine("... (${elements.size - shown.size} more elements omitted)")
            }
        }
    }.trim()
}

object VScreenUiHierarchyParser {
    private val BOUNDS_REGEX = Regex("""\[(-?\d+),(-?\d+)]\[(-?\d+),(-?\d+)]""")

    fun parseBounds(raw: String?): VScreenUiBounds? {
        if (raw.isNullOrBlank()) return null
        val m = BOUNDS_REGEX.find(raw) ?: return null
        val l = m.groupValues[1].toIntOrNull() ?: return null
        val t = m.groupValues[2].toIntOrNull() ?: return null
        val r = m.groupValues[3].toIntOrNull() ?: return null
        val b = m.groupValues[4].toIntOrNull() ?: return null
        return VScreenUiBounds(l, t, r, b)
    }

    fun parseXml(
        xml: String,
        displayId: Int,
        width: Int,
        height: Int,
        foregroundPackage: String?,
        foregroundActivity: String?,
        capturedAtMs: Long,
        frameVersion: Long
    ): VScreenUiSnapshot {
        if (xml.isBlank() || !xml.contains("<node")) {
            return VScreenUiSnapshot(
                displayId = displayId,
                width = width,
                height = height,
                foregroundPackage = foregroundPackage,
                foregroundActivity = foregroundActivity,
                elements = emptyList(),
                source = "uiautomator_xml",
                capturedAtMs = capturedAtMs,
                frameVersion = frameVersion
            )
        }
        val elements = ArrayList<VScreenUiElement>(64)
        var nextId = 1
        var topPkg = foregroundPackage
        runCatching {
            val dbf = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            }
            val doc = dbf.newDocumentBuilder().parse(InputSource(StringReader(xml)))
            val nodeList = doc.getElementsByTagName("node")
            for (i in 0 until nodeList.length) {
                val el = nodeList.item(i) as? Element ?: continue
                val text = el.getAttribute("text").trim()
                val desc = el.getAttribute("content-desc").trim()
                val resId = el.getAttribute("resource-id").trim()
                val cls = el.getAttribute("class").trim()
                val pkg = el.getAttribute("package").trim()
                if (topPkg.isNullOrBlank() && pkg.isNotBlank() && pkg != "com.android.systemui") {
                    topPkg = pkg
                }
                val clickable = el.getAttribute("clickable") == "true"
                val longClickable = el.getAttribute("long-clickable") == "true"
                val scrollable = el.getAttribute("scrollable") == "true"
                val checkable = el.getAttribute("checkable") == "true"
                val checked = el.getAttribute("checked") == "true"
                val focused = el.getAttribute("focused") == "true"
                val enabled = el.getAttribute("enabled") != "false"
                val password = el.getAttribute("password") == "true"
                val editable = cls.contains("EditText", ignoreCase = true) ||
                    el.getAttribute("editable") == "true"
                val bounds = parseBounds(el.getAttribute("bounds"))
                val interesting = text.isNotEmpty() || desc.isNotEmpty() || clickable ||
                    editable || scrollable || checkable || focused
                if (interesting && bounds != null && !bounds.isEmpty) {
                    elements += VScreenUiElement(
                        id = nextId++,
                        text = text,
                        contentDesc = desc,
                        resourceId = resId,
                        className = cls,
                        packageName = pkg,
                        bounds = bounds,
                        clickable = clickable,
                        longClickable = longClickable,
                        editable = editable,
                        scrollable = scrollable,
                        checkable = checkable,
                        checked = checked,
                        focused = focused,
                        enabled = enabled,
                        password = password
                    )
                }
            }
        }
        return VScreenUiSnapshot(
            displayId = displayId,
            width = width,
            height = height,
            foregroundPackage = topPkg,
            foregroundActivity = foregroundActivity,
            elements = elements,
            source = "uiautomator_xml",
            capturedAtMs = capturedAtMs,
            frameVersion = frameVersion
        )
    }

    fun matchElement(
        snapshot: VScreenUiSnapshot,
        elementId: Int? = null,
        query: String? = null,
        resourceId: String? = null,
        editableOnly: Boolean = false
    ): VScreenUiElement? {
        val pool = if (editableOnly) snapshot.elements.filter { it.editable } else snapshot.elements
        if (elementId != null) {
            pool.firstOrNull { it.id == elementId }?.let { return it }
            if (editableOnly) snapshot.elements.firstOrNull { it.id == elementId }?.let { return it }
        }
        val rid = resourceId?.trim()?.takeIf { it.isNotEmpty() }
        if (rid != null) {
            pool.firstOrNull {
                it.resourceId.equals(rid, ignoreCase = true) ||
                    it.resourceId.substringAfterLast('/').equals(rid, ignoreCase = true)
            }?.let { return it }
        }
        val q = query?.trim()?.takeIf { it.isNotEmpty() } ?: return if (editableOnly) {
            pool.firstOrNull { it.focused } ?: pool.firstOrNull()
        } else null
        return pool.sortedWith(
            compareByDescending<VScreenUiElement> { el ->
                var score = 0
                if (el.text.equals(q, ignoreCase = true)) score += 100
                else if (el.contentDesc.equals(q, ignoreCase = true)) score += 90
                else if (el.text.contains(q, ignoreCase = true)) score += 60
                else if (el.contentDesc.contains(q, ignoreCase = true)) score += 50
                else if (el.resourceId.contains(q, ignoreCase = true)) score += 35
                if (score > 0 && el.clickable) score += 15
                if (score > 0 && el.enabled) score += 5
                score
            }.thenBy { el ->
                el.bounds.width.toLong() * el.bounds.height.toLong()
            }
        ).firstOrNull { el ->
            el.text.contains(q, ignoreCase = true) ||
                el.contentDesc.contains(q, ignoreCase = true) ||
                el.resourceId.contains(q, ignoreCase = true)
        }
    }
}

// ============================================================================
// Live Automation & Latency Telemetry
// ============================================================================

data class AutomationActionMetric(
    val timestampMs: Long,
    val action: String,
    val target: String,
    val durationMs: Long,
    val success: Boolean,
    val path: String,
    val detail: String = ""
)

data class VirtualScreenRuntimeSnapshot(
    val lifecycle: VirtualScreenLifecycleState = VirtualScreenLifecycleState.STOPPED,
    val displayId: Int? = null,
    val width: Int = 720,
    val height: Int = 1600,
    val dpi: Int = 320,
    val shellOwned: Boolean = false,
    val trusted: Boolean = false,
    val daemonPath: String = "disconnected",
    val daemonUid: Int? = null,
    val measuredFps: Float = 0f,
    val previewVersion: Long = 0L,
    val activePackage: String? = null,
    val activeActivity: String? = null,
    val activeTaskLabel: String = "Idle",
    val currentAiAction: String? = null,
    val agentPaused: Boolean = false,
    val userTakeover: Boolean = false,
    val accessibilityConnected: Boolean = false,
    val completedActions: Int = 0,
    val failedActions: Int = 0,
    val lastActionLatencyMs: Long = 0L,
    val avgActionLatencyMs: Long = 0L,
    val p95ActionLatencyMs: Long = 0L,
    val a11yAvgMs: Long = 0L,
    val a11yP95Ms: Long = 0L,
    val binderAvgMs: Long = 0L,
    val binderP95Ms: Long = 0L,
    val xmlAvgMs: Long = 0L,
    val xmlP95Ms: Long = 0L,
    val lastError: String? = null,
    val recentActions: List<AutomationActionMetric> = emptyList(),
    val config: VirtualScreenConfig = VirtualScreenConfig()
)

class VScreenServiceFault(userMessage: String, val techMessage: String) : IllegalStateException(userMessage) {
    var sent: Boolean = true
        private set

    fun unsent(): VScreenServiceFault = apply { sent = false }
}

internal fun Throwable.vscreenTechMessage(): String =
    (this as? VScreenServiceFault)?.techMessage ?: message ?: javaClass.simpleName

fun computePercentileMs(samples: List<Long>, percentile: Int): Long {
    if (samples.isEmpty()) return 0L
    val sorted = samples.sorted()
    val idx = (kotlin.math.ceil((percentile.coerceIn(1, 100) / 100.0) * sorted.size).toInt() - 1)
        .coerceIn(0, sorted.lastIndex)
    return abs(sorted[idx])
}
