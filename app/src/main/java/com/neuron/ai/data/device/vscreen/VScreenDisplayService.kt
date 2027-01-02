/*
 * Neuron AI — Privileged Virtual Display & Input Injection Daemon
 *
 * Reused & adapted from Agent-VScreen VScreenDisplayService.kt
 * (https://github.com/kilolonion/agent-vscreen)
 * Copyright (c) 2026 kilolonion — Licensed under the MIT License.
 */
package com.neuron.ai.data.device.vscreen

import android.content.AttributionSource
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Binder
import android.os.Build
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.PersistableBundle
import android.os.Process
import android.os.SystemClock
import android.os.WorkSource
import android.view.Display
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import androidx.annotation.Keep
import com.neuron.ai.BuildConfig
import java.io.ByteArrayOutputStream
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * Privileged Binder daemon running inside Shizuku (UID 2000 / 0) via `bindUserService`
 * or inside ADB Wireless / Root `app_process` ([VScreenShellDaemonMain]).
 *
 * Creates shell-owned (`TRUSTED | PUBLIC | OWN_CONTENT_ONLY | ...`) VirtualDisplays,
 * injects touch/drag/swipe/multi-touch/key/combo/text events with target `displayId`
 * directly into `InputManager` (sub-5ms IPC, bypassing slow `input` shell spawns),
 * manages per-display tasks via `ActivityTaskManager`, hides IME on the virtual display,
 * preserves/restores display-0 focus & clipboard, and streams shell commands over pipes.
 */
@Keep
class VScreenDisplayService : Binder {

    private val base: Context?
    private val displays = HashMap<Int, VirtualDisplay>()
    private val meta = HashMap<Int, IntArray>()
    private val touched = HashMap<Int, Long>()
    private val mutedPackages = HashSet<String>()
    private val fence = VScreenInputFence()
    private val injectable = HashMap<Int, Boolean>()
    private val fingers = HashMap<Int, Gesture>()
    private val windowGivenUp = HashSet<Pair<Int, Int>>()

    @Volatile
    internal var targetUserId: Int = 0

    @Volatile
    internal var ownSourceDirHint: String? = null

    @Volatile
    internal var callingUidFn: () -> Int = { getCallingUid() }

    @Volatile
    internal var ownAppUidFn: (() -> Int?)? = null

    @Volatile
    private var cachedAppUid: Int = -1

    @Volatile
    private var lastFlags = 0

    @Volatile
    private var lastRejected = ""

    @Volatile
    private var reaperRunning = false

    @Volatile
    private var fingerWatchRunning = false

    @Suppress("unused")
    constructor() : super() {
        base = null
    }

    @Suppress("unused")
    constructor(context: Context) : super() {
        base = context
    }

    private fun startReaper() {
        if (reaperRunning) return
        reaperRunning = true
        thread(isDaemon = true, name = "neuron-vscreen-reaper") {
            while (reaperRunning) {
                try {
                    Thread.sleep(60_000L)
                } catch (_: InterruptedException) {
                    break
                }
                val now = SystemClock.elapsedRealtime()
                val stale = synchronized(displays) {
                    touched.filter { now - it.value > ORPHAN_MS }.keys.toList()
                }
                for (id in stale) {
                    synchronized(displays) {
                        if (now - (touched[id] ?: now) > ORPHAN_MS) {
                            runCatching { releaseLocked(id) }
                        }
                    }
                }
            }
        }
    }

    private fun releaseLocked(id: Int) {
        meta.remove(id)
        touched.remove(id)
        fence.forget(id)
        synchronized(injectable) { injectable.remove(id) }
        synchronized(fingers) { cancelAllLocked(id) }
        displays.remove(id)?.release()
        val hasMore = synchronized(displays) { displays.isNotEmpty() }
        if (!hasMore) unmuteAllAudio()
    }

    private fun endService() {
        runCatching { cancelAgentFingersOnAllDisplays() }
        synchronized(displays) {
            displays.values.forEach { runCatching { it.release() } }
            displays.clear()
            meta.clear()
            touched.clear()
        }
        unmuteAllAudio()
        exitProcess(0)
    }

    private fun resolveOwnAppUid(): Int? {
        ownAppUidFn?.let { return it() }
        val pkg = BuildConfig.APPLICATION_ID
        val user = targetUserId.coerceAtLeast(0)
        if (user == 0) {
            runCatching { base?.packageManager?.getPackageUid(pkg, 0) }
                .getOrNull()?.takeIf { it >= 0 }?.let { return it }
        }
        runCatching {
            val sm = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
                .invoke(null, "package") as? android.os.IBinder ?: return@runCatching null
            val ipm = Class.forName("android.content.pm.IPackageManager\$Stub")
                .getMethod("asInterface", android.os.IBinder::class.java).invoke(null, sm) ?: return@runCatching null
            val mLong = runCatching {
                ipm.javaClass.getMethod("getPackageUid", String::class.java, Long::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            }.getOrNull()
            val uid = if (mLong != null) {
                (mLong.invoke(ipm, pkg, 0L, user) as? Number)?.toInt()
            } else {
                val mInt = ipm.javaClass.getMethod("getPackageUid", String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                (mInt.invoke(ipm, pkg, 0, user) as? Number)?.toInt()
            }
            uid?.takeIf { it >= 0 }
        }.getOrNull()?.let { return it }
        val out = runCatching {
            runDirectProcess(arrayOf("cmd", "package", "list", "packages", "--user", user.toString(), "-U", pkg), 3_000L)
        }.getOrNull().orEmpty()
        val match = Regex("""package:${Regex.escape(pkg)}\s+uid:(\d+)""").find(out)
        return match?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    private fun checkOwnAppUid(caller: Int): Boolean {
        val cached = cachedAppUid
        if (cached >= 0 && caller == cached) return true
        val fresh = resolveOwnAppUid()
        if (fresh != null && fresh >= 0) cachedAppUid = fresh
        return fresh != null && fresh >= 0 && caller == fresh
    }

    private fun isDestroyAuthorized(caller: Int): Boolean {
        val myUid = Process.myUid()
        if (caller == myUid || caller == 2000 || caller == 0) return true
        return checkOwnAppUid(caller)
    }

    private fun runDirectProcess(cmd: Array<String>, timeoutMs: Long = 4_000L): String {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val buf = ByteArrayOutputStream()
        val reader = thread(isDaemon = true, name = "neuron-vscreen-proc") {
            runCatching {
                p.inputStream.use { it.copyTo(buf) }
            }
        }
        if (!p.waitFor(timeoutMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)) {
            p.destroyForcibly()
            return ""
        }
        reader.join(800L)
        return buf.toString(Charsets.UTF_8.name())
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == DESTROY_CODE) {
            val caller = callingUidFn()
            if (!isDestroyAuthorized(caller)) {
                throw SecurityException("unauthorized uid=$caller")
            }
            endService()
            return true
        }
        if (code !in CREATE..LAST_CALL) return super.onTransact(code, data, reply, flags)
        data.enforceInterface(DESCRIPTOR)
        val caller = callingUidFn()
        if (!checkOwnAppUid(caller)) {
            throw SecurityException("unauthorized uid=$caller")
        }
        val out = reply ?: return true
        try {
            when (code) {
                CREATE -> {
                    val name = data.readString() ?: "neuron-vscreen"
                    val w = data.readInt()
                    val h = data.readInt()
                    val dpi = data.readInt()
                    val requested = data.readInt()
                    val surface = Surface.CREATOR.createFromParcel(data)
                    val vd = createDisplayInternal(name, w, h, dpi, requested, surface)
                    val id = vd.display.displayId
                    val given = grantedFlags(lastFlags, powerGroupOf(vd.display))
                    if (given != lastFlags) {
                        lastRejected = (listOf(lastRejected).filter { it.isNotEmpty() } +
                            "OWN_DISPLAY_GROUP -> put into main power group").joinToString("\n")
                    }
                    lastFlags = given
                    synchronized(displays) {
                        displays[id] = vd
                        meta[id] = intArrayOf(w, h, dpi, lastFlags)
                        touched[id] = SystemClock.elapsedRealtime()
                    }
                    startReaper()
                    out.writeInt(0)
                    out.writeInt(id)
                    out.writeInt(lastFlags)
                    out.writeString(lastRejected)
                }

                RELEASE -> {
                    val id = data.readInt()
                    synchronized(displays) { releaseLocked(id) }
                    out.writeInt(0)
                }

                PING -> {
                    out.writeInt(0)
                    out.writeInt(Process.myUid())
                    out.writeInt(PROTOCOL)
                }

                INJECT_KEY -> {
                    val id = data.readInt()
                    val key = data.readInt()
                    val longPress = data.readInt() != 0
                    val epoch = epochOf(data)
                    val until = data.readLong()
                    val r = injectKey(id, key, longPress, epoch, until)
                    out.writeInt(0)
                    r.write(out)
                }

                INJECT_COMBO -> {
                    val id = data.readInt()
                    val key = data.readInt()
                    val n = data.readInt()
                    val mods = IntArray(n) { data.readInt() }
                    val epoch = epochOf(data)
                    val until = data.readLong()
                    val r = injectCombo(id, key, mods, epoch, until)
                    out.writeInt(0)
                    r.write(out)
                }

                INJECT_TEXT -> {
                    val id = data.readInt()
                    val text = data.readString().orEmpty()
                    val epoch = epochOf(data)
                    val until = data.readLong()
                    val r = injectText(id, text, epoch, until)
                    out.writeInt(0)
                    r.write(out)
                }

                INJECT_DRAG -> {
                    val id = data.readInt()
                    val x1 = data.readInt()
                    val y1 = data.readInt()
                    val x2 = data.readInt()
                    val y2 = data.readInt()
                    val dur = data.readInt()
                    val hold = data.readInt()
                    val epoch = epochOf(data)
                    val until = data.readLong()
                    val r = injectDrag(id, x1, y1, x2, y2, dur, hold, epoch, until)
                    out.writeInt(0)
                    r.write(out)
                }

                FENCE -> {
                    val id = data.readInt()
                    val epoch = data.readLong()
                    val allowed = data.readInt() != 0
                    val inForce = fence.set(id, epoch, allowed)
                    val cancelled = synchronized(fence.lock(id)) {
                        synchronized(fingers) { cancelFingersLocked(id, epoch.coerceAtLeast(0L)) }
                    }
                    out.writeInt(0)
                    out.writeInt(cancelled)
                    out.writeLong(inForce)
                }

                LIST -> {
                    val snap = synchronized(displays) { meta.map { it.key to it.value.copyOf() } }
                    out.writeInt(0)
                    out.writeInt(snap.size)
                    for ((id, m) in snap) {
                        out.writeInt(id)
                        m.forEach { out.writeInt(it) }
                    }
                }

                SET_SURFACE -> {
                    val id = data.readInt()
                    val surface = Surface.CREATOR.createFromParcel(data)
                    val vd = synchronized(displays) {
                        touched[id] = SystemClock.elapsedRealtime()
                        displays[id]
                    } ?: throw IllegalStateException("display $id not found")
                    vd.surface = surface
                    out.writeInt(0)
                }

                TOUCH -> {
                    val id = data.readInt()
                    synchronized(displays) {
                        if (displays.containsKey(id)) touched[id] = SystemClock.elapsedRealtime()
                    }
                    out.writeInt(0)
                }

                PARK -> {
                    val id = data.readInt()
                    val vd = synchronized(displays) {
                        touched[id] = SystemClock.elapsedRealtime()
                        displays[id]
                    } ?: throw IllegalStateException("display $id not found")
                    vd.surface = null
                    out.writeInt(0)
                }

                ROTATION -> {
                    val id = data.readInt()
                    val disp = displayManager().getDisplay(id)
                        ?: throw IllegalStateException("display $id not found")
                    val pt = android.graphics.Point()
                    @Suppress("DEPRECATION")
                    disp.getRealSize(pt)
                    out.writeInt(0)
                    out.writeInt(disp.rotation)
                    out.writeInt(pt.x)
                    out.writeInt(pt.y)
                }

                POINTER -> {
                    val id = data.readInt()
                    val op = data.readInt()
                    val pid = data.readInt()
                    val x = data.readFloat()
                    val y = data.readFloat()
                    val epoch = epochOf(data)
                    synchronized(displays) {
                        if (displays.containsKey(id)) touched[id] = SystemClock.elapsedRealtime()
                    }
                    val okp = pointer(id, op, pid, x, y, epoch)
                    out.writeInt(0)
                    out.writeInt(if (okp) 1 else 0)
                    out.writeInt(synchronized(fingers) { fingers[id]?.list?.size ?: 0 })
                }

                REMOVE_TASK -> {
                    val taskId = data.readInt()
                    val expected = data.readInt()
                    val on = runCatching {
                        rootTasks().firstOrNull { taskId in it.children.map { c -> c.first } }?.displayId
                    }.getOrNull()
                    val okRemove = expected > Display.DEFAULT_DISPLAY &&
                        on != null && on > Display.DEFAULT_DISPLAY &&
                        on == expected && removeTask(taskId)
                    out.writeInt(0)
                    out.writeInt(if (okRemove) 1 else 0)
                }

                LIST_TASKS -> {
                    val id = data.readInt()
                    val all = rootTasks()
                    val roots = all.filter { it.displayId == id }
                    val rows = roots.flatMap { r ->
                        r.children.asReversed().mapIndexed { i, c ->
                            listOf(
                                c.first,
                                c.second,
                                if (i == 0 && r.visible) 1 else 0,
                                r.type,
                                if (i == 0) r.top else null,
                                r.mode,
                                r.users[c.first] ?: -1
                            )
                        }
                    }
                    out.writeInt(0)
                    out.writeInt(rows.size)
                    rows.forEach { row ->
                        out.writeInt(row[0] as Int)
                        out.writeString(row[1] as String?)
                        out.writeInt(row[2] as Int)
                        out.writeInt(row[3] as Int)
                        out.writeString(row[4] as String?)
                        out.writeInt(row[5] as Int)
                        out.writeInt(row[6] as Int)
                    }
                }

                FOCUSED -> {
                    val f = runCatching { focusedRoot() }.getOrNull()
                    out.writeInt(0)
                    out.writeInt(f?.first ?: -1)
                    out.writeInt(f?.second ?: -1)
                }

                FOCUS_TASK -> {
                    val taskId = data.readInt()
                    val expected = if (data.dataAvail() >= 4) data.readInt() else null
                    val ok = if (expected == null || expected <= Display.DEFAULT_DISPLAY) {
                        false
                    } else runCatching {
                        check(rootTasks().any { rt -> rt.displayId == expected && rt.children.any { it.first == taskId } })
                        val a = atmService()
                        a.javaClass.getMethod("setFocusedTask", Int::class.javaPrimitiveType).invoke(a, taskId)
                        true
                    }.getOrDefault(false)
                    out.writeInt(0)
                    out.writeInt(if (ok) 1 else 0)
                }

                MOVE_TASK -> {
                    val taskId = data.readInt()
                    val target = data.readInt()
                    val r = runCatching {
                        val allRoots = rootTasks()
                        val matching = allRoots.filter { rt -> rt.children.any { it.first == taskId } }
                        val pkgs = buildList {
                            matching.forEach { rt ->
                                rt.top?.substringBefore('/')?.let { add(it) }
                                rt.children.forEach { c -> c.second?.substringBefore('/')?.let { add(it) } }
                            }
                        }
                        if (shouldRefuseMoveTask(target, pkgs, BuildConfig.APPLICATION_ID)) {
                            throw SecurityException("PROTECTED_APP: own package cannot move to display $target")
                        }
                        moveTask(taskId, target)
                    }
                    val e = r.exceptionOrNull()?.let { (it as? InvocationTargetException)?.targetException ?: it }
                    out.writeInt(0)
                    out.writeInt(if (r.isSuccess) 1 else 0)
                    out.writeString(e?.let { "${it.javaClass.simpleName}: ${it.message}" } ?: "")
                }

                EXEC -> {
                    val argv = data.createStringArray() ?: error("missing argv")
                    val env = data.createStringArray()
                    val cwd = data.readString()
                    val timeoutMs = data.readLong()
                    val stdout = ParcelFileDescriptor.CREATOR.createFromParcel(data)
                    val stderr = ParcelFileDescriptor.CREATOR.createFromParcel(data)
                    val rc = exec(argv, env, cwd, timeoutMs, stdout, stderr)
                    out.writeInt(0)
                    out.writeInt(rc)
                }

                HIDE_IME -> {
                    val id = data.readInt()
                    val ok = if (mayInject(id)) hideIme(id) else false
                    out.writeInt(0)
                    out.writeInt(if (ok) 1 else 0)
                }

                RESTORE_MAIN_FOCUS -> {
                    val fromDisplay = data.readInt()
                    val mainTaskId = data.readInt()
                    val ok = restoreMainFocus(fromDisplay, mainTaskId)
                    out.writeInt(0)
                    out.writeInt(if (ok) 1 else 0)
                }

                IS_DISPLAY_INTERACTIVE -> {
                    val id = data.readInt()
                    val res = isDisplayInteractive(id)
                    out.writeInt(0)
                    out.writeInt(res)
                }

                WAKE_DISPLAY -> {
                    val why = wakeDisplay(data.readInt())
                    out.writeInt(0)
                    out.writeString(why)
                }

                KEEP_DISPLAY_AWAKE -> {
                    val why = keepDisplayAwake(data.readInt())
                    out.writeInt(0)
                    out.writeString(why)
                }

                SLEEP -> {
                    var count = 0
                    synchronized(displays) {
                        count = displays.size
                        displays.keys.toList().forEach { releaseLocked(it) }
                    }
                    out.writeInt(0)
                    out.writeInt(count)
                }

                NORMALIZE_WINDOWS -> {
                    val id = data.readInt()
                    val (done, failed) = normalizeWindows(id)
                    out.writeInt(0)
                    out.writeInt(done.size)
                    done.forEach(out::writeString)
                    out.writeInt(failed.size)
                    failed.forEach { (t, c, why) ->
                        out.writeInt(t)
                        out.writeString(c)
                        out.writeString(why)
                    }
                }

                CLIP -> when (data.readInt()) {
                    0 -> {
                        val text = data.readString().orEmpty()
                        val label = data.readString() ?: "neuron-vscreen"
                        val prev = shellClip.put(text, label)
                        out.writeInt(0)
                        out.writeInt(if (prev) 1 else 0)
                    }
                    else -> {
                        val how = shellClip.restore()
                        out.writeInt(0)
                        out.writeString(how)
                    }
                }

                SOUND -> when (data.readInt()) {
                    0 -> {
                        val pkg = data.readString().orEmpty()
                        val rc = mutePackageAudio(pkg)
                        out.writeInt(0)
                        out.writeInt(rc)
                    }
                    1 -> {
                        val pkg = data.readString().orEmpty()
                        unmutePackageAudio(pkg)
                        out.writeInt(0)
                    }
                    else -> {
                        unmuteAllAudio()
                        out.writeInt(0)
                    }
                }
            }
        } catch (t: Throwable) {
            val cause = (t as? InvocationTargetException)?.targetException ?: t
            out.writeInt(1)
            out.writeString("${cause.javaClass.simpleName}: ${cause.message}")
        }
        return true
    }

    // ── Audio Mute on Virtual Display ───────────────────────────────────────

    private fun mutePackageAudio(pkg: String): Int {
        if (!SAFE_PKG_REGEX.matches(pkg)) return 0
        synchronized(mutedPackages) {
            if (pkg in mutedPackages) return 2
            val res = runCatching {
                runDirectProcess(arrayOf("cmd", "appops", "set", "--user", targetUserId.coerceAtLeast(0).toString(), pkg, "PLAY_AUDIO", "ignore"), 3_000L)
                mutedPackages.add(pkg)
                1
            }.getOrDefault(0)
            return res
        }
    }

    private fun unmutePackageAudio(pkg: String) {
        if (!SAFE_PKG_REGEX.matches(pkg)) return
        synchronized(mutedPackages) {
            mutedPackages.remove(pkg)
            runCatching {
                runDirectProcess(arrayOf("cmd", "appops", "set", "--user", targetUserId.coerceAtLeast(0).toString(), pkg, "PLAY_AUDIO", "allow"), 3_000L)
            }
        }
    }

    private fun unmuteAllAudio() {
        val list = synchronized(mutedPackages) {
            mutedPackages.toList().also { mutedPackages.clear() }
        }
        list.forEach { pkg ->
            runCatching {
                runDirectProcess(arrayOf("cmd", "appops", "set", "--user", targetUserId.coerceAtLeast(0).toString(), pkg, "PLAY_AUDIO", "allow"), 3_000L)
            }
        }
    }

    // ── Clipboard via IClipboard ────────────────────────────────────────────

    private val shellClip = ShellClip { targetUserId.coerceAtLeast(0) }

    private class ShellClip(private val userId: () -> Int) {
        private var saved: ClipData? = null
        private var savedRead = false
        private var ours: String? = null

        private fun service(): Any {
            val b = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
                .invoke(null, "clipboard") as? android.os.IBinder
                ?: throw IllegalStateException("clipboard service not found")
            return Class.forName("android.content.IClipboard\$Stub")
                .getMethod("asInterface", android.os.IBinder::class.java)
                .invoke(null, b) ?: throw IllegalStateException("clipboard interface unavailable")
        }

        private fun call(name: String, clip: ClipData? = null): Any? {
            val svc = service()
            val methods = svc.javaClass.methods.filter { it.name == name }.sortedByDescending { it.parameterTypes.size }
            if (methods.isEmpty()) throw IllegalStateException("IClipboard.$name not found")
            var last: Throwable? = null
            for (pkg in listOf(SHELL_PKG, "root")) {
                for (m in methods) {
                    var strings = 0
                    var ints = 0
                    val args = m.parameterTypes.map { t ->
                        when (t) {
                            ClipData::class.java -> clip
                            String::class.java -> if (strings++ == 0) pkg else null
                            Int::class.javaPrimitiveType -> if (ints++ == 0) userId() else 0
                            Boolean::class.javaPrimitiveType -> false
                            else -> null
                        }
                    }.toTypedArray()
                    try {
                        return m.invoke(svc, *args)
                    } catch (t: Throwable) {
                        last = (t as? InvocationTargetException)?.targetException ?: t
                    }
                }
            }
            throw last ?: IllegalStateException("IClipboard.$name failed")
        }

        private fun text(c: ClipData?): String? =
            c?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()

        @Synchronized
        fun put(text: String, label: String): Boolean {
            val prev = runCatching { call("getPrimaryClip") as ClipData? }
            if (ours == null || text(prev.getOrNull()) != ours) {
                saved = prev.getOrNull()
                savedRead = prev.isSuccess
            }
            val clip = ClipData.newPlainText(label, text).apply {
                description.extras = PersistableBundle().apply {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                    putBoolean("com.android.systemui.SUPPRESS_CLIPBOARD_OVERLAY", true)
                }
            }
            call("setPrimaryClip", clip)
            ours = text
            return savedRead
        }

        @Synchronized
        fun restore(): String {
            val mine = ours ?: return "kept"
            val now = runCatching { text(call("getPrimaryClip") as ClipData?) }
            if (now.isSuccess && now.getOrNull() != mine) {
                ours = null
                saved = null
                return "kept"
            }
            val prev = saved
            val how = if (savedRead && prev != null) {
                call("setPrimaryClip", prev)
                "restored"
            } else {
                runCatching { call("clearPrimaryClip") }.getOrElse {
                    call("setPrimaryClip", ClipData.newPlainText("", ""))
                }
                "cleared"
            }
            ours = null
            saved = null
            savedRead = false
            return how
        }
    }

    // ── Display & Power Control ─────────────────────────────────────────────

    private fun hideIme(displayId: Int): Boolean {
        if (Build.VERSION.SDK_INT < 31) return false
        val sm = Class.forName("android.os.ServiceManager")
        val binder = sm.getMethod("getService", String::class.java).invoke(null, "window")
            ?: throw IllegalStateException("window service not found")
        val wm = Class.forName("android.view.IWindowManager\$Stub")
            .getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)
            ?: throw IllegalStateException("window interface unavailable")
        wm.javaClass.getMethod("setDisplayImePolicy", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .invoke(wm, displayId, DISPLAY_IME_POLICY_HIDE)
        return true
    }

    private fun isDisplayInteractive(displayId: Int): Int {
        if (displayId <= Display.DEFAULT_DISPLAY) return -1
        runCatching {
            val pm = (base ?: systemContext()).getSystemService(Context.POWER_SERVICE)
            if (pm != null) {
                val m = pm.javaClass.getMethod("isInteractive", Int::class.javaPrimitiveType)
                val v = m.invoke(pm, displayId) as? Boolean
                if (v != null) return if (v) 1 else 0
            }
        }
        return -1
    }

    private fun powerGroupOf(display: Display): Int? = runCatching {
        val type = Class.forName("android.view.DisplayInfo")
        val info = type.getDeclaredConstructor().newInstance()
        if (Display::class.java.getMethod("getDisplayInfo", type).invoke(display, info) != true) null
        else type.getField("displayGroupId").getInt(info)
    }.getOrNull()

    private fun reason(t: Throwable): String =
        (if (t is InvocationTargetException) t.cause ?: t else t)
            .let { "${it.javaClass.simpleName}: ${it.message.orEmpty()}".take(400) }

    private fun withOwnedGroupDisplay(displayId: Int, block: () -> Unit): String? = synchronized(displays) {
        if (displayId <= Display.DEFAULT_DISPLAY) return@synchronized "invalid display"
        val display = displays[displayId]?.display?.takeIf { it.isValid }
            ?: return@synchronized "no such live screen"
        val identity = clearCallingIdentity()
        try {
            runCatching {
                val ownGroupFlag = Display::class.java.getField("FLAG_OWN_DISPLAY_GROUP").getInt(null)
                val group = powerGroupOf(display)
                if (display.flags and ownGroupFlag == 0 || group == null || group <= 0) {
                    "no own power group (flags=${display.flags}, group=$group)"
                } else {
                    block()
                    null
                }
            }.getOrElse(::reason)
        } finally {
            restoreCallingIdentity(identity)
        }
    }

    private fun wakeDisplay(displayId: Int): String? = withOwnedGroupDisplay(displayId) {
        val power = powerService()
        val time = SystemClock.uptimeMillis()
        val first = runCatching {
            Class.forName("android.os.IPowerManager").getMethod(
                "wakeUpWithDisplayId",
                Long::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                String::class.java,
                String::class.java,
                Int::class.javaPrimitiveType
            ).invoke(power, time, WAKE_REASON_APPLICATION, "neuron:vscreen-wake", attributionPackageForUid(Process.myUid()), displayId)
        }.exceptionOrNull()
        if (first != null) {
            val pm = ShellContext(base ?: systemContext()).getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
            displayWakeLock(pm, displayId, "neuron:vscreen-wake").run {
                acquire(500L)
                release()
            }
        }
    }

    private fun keepDisplayAwake(displayId: Int): String? = withOwnedGroupDisplay(displayId) {
        val intType = Int::class.javaPrimitiveType!!
        val longType = Long::class.javaPrimitiveType!!
        Class.forName("android.os.IPowerManager")
            .getMethod("userActivity", intType, longType, intType, intType)
            .invoke(powerService(), displayId, SystemClock.uptimeMillis(), USER_ACTIVITY_EVENT_OTHER, 0)
    }

    private fun powerService(): Any = Class.forName("android.os.IPowerManager\$Stub")
        .getMethod("asInterface", android.os.IBinder::class.java)
        .invoke(
            null,
            Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
                .invoke(null, Context.POWER_SERVICE)
        ) ?: error("no power service")

    private fun restoreMainFocus(fromDisplay: Int, mainTaskId: Int): Boolean {
        if (fromDisplay <= Display.DEFAULT_DISPLAY || mainTaskId < 0) return false
        val ours = synchronized(displays) { displays.containsKey(fromDisplay) }
        if (!ours) return false
        return runCatching {
            val cur = focusedRoot() ?: return@runCatching false
            if (cur.first != fromDisplay) return@runCatching false
            val topMain = rootTasks().firstOrNull {
                it.displayId == Display.DEFAULT_DISPLAY && it.visible && it.type == 1
            } ?: return@runCatching false
            if (topMain.children.none { it.first == mainTaskId }) return@runCatching false
            val a = atmService()
            a.javaClass.getMethod("setFocusedTask", Int::class.javaPrimitiveType).invoke(a, mainTaskId)
            true
        }.getOrDefault(false)
    }

    // ── Pipe Shell Execution ────────────────────────────────────────────────

    private fun exec(
        argv: Array<String>,
        env: Array<String>?,
        cwd: String?,
        timeoutMs: Long,
        stdout: ParcelFileDescriptor,
        stderr: ParcelFileDescriptor
    ): Int {
        val o = ParcelFileDescriptor.AutoCloseOutputStream(stdout)
        val e = ParcelFileDescriptor.AutoCloseOutputStream(stderr)
        val p = try {
            val pb = ProcessBuilder(*argv)
            if (cwd != null) pb.directory(java.io.File(cwd))
            if (env != null) {
                pb.environment().apply {
                    clear()
                    env.forEach { kv ->
                        val i = kv.indexOf('=')
                        if (i > 0) put(kv.substring(0, i), kv.substring(i + 1))
                    }
                }
            }
            pb.start()
        } catch (t: Throwable) {
            runCatching { e.write("${t.javaClass.simpleName}: ${t.message}\n".toByteArray()) }
            runCatching { o.close() }
            runCatching { e.close() }
            return 127
        }
        fun pump(from: java.io.InputStream, to: java.io.OutputStream, name: String) =
            thread(isDaemon = true, name = name) {
                runCatching { from.use { i -> to.use { i.copyTo(it) } } }
            }
        val t1 = pump(p.inputStream, o, "neuron-exec-out")
        val t2 = pump(p.errorStream, e, "neuron-exec-err")
        runCatching { p.outputStream.close() }
        val done = runCatching { p.waitFor(timeoutMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!done) runCatching { p.destroyForcibly() }
        t1.join(2_000L)
        t2.join(2_000L)
        runCatching { o.close() }
        runCatching { e.close() }
        return if (done) p.exitValue() else 124
    }

    // ── Direct Input Injection (InputManager + displayId) ───────────────────

    private val injector: Pair<Any, java.lang.reflect.Method> by lazy {
        val im = runCatching {
            Class.forName("android.hardware.input.InputManagerGlobal").getMethod("getInstance").invoke(null)
        }.getOrNull() ?: Class.forName("android.hardware.input.InputManager").getMethod("getInstance").invoke(null)
        val m = im!!.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
        im to m
    }

    private val setDisplayId: java.lang.reflect.Method by lazy {
        InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
    }

    private fun epochOf(data: Parcel): Long =
        if (data.dataAvail() >= 8) data.readLong() else VScreenInputFence.UNSET

    private fun sendKeys(
        displayId: Int,
        epoch: Long,
        until: Long,
        confirmLast: Boolean,
        keys: List<VScreenKeyRun.Key<KeyEvent>>
    ): VScreenInputReport = synchronized(fence.lock(displayId)) {
        VScreenKeyRun<KeyEvent>(
            now = SystemClock::elapsedRealtime,
            until = until,
            admits = { fence.admits(displayId, epoch) },
            send = { e, confirm -> inject(e, displayId, if (confirm) 1 else 0) },
            cancel = { d ->
                runCatching {
                    inject(
                        KeyEvent(
                            d.downTime,
                            SystemClock.uptimeMillis(),
                            KeyEvent.ACTION_UP,
                            d.keyCode,
                            0,
                            d.metaState,
                            KeyCharacterMap.VIRTUAL_KEYBOARD,
                            d.scanCode,
                            d.flags or KeyEvent.FLAG_CANCELED,
                            InputDevice.SOURCE_KEYBOARD
                        ),
                        displayId
                    )
                }
            }
        ).run(keys, confirmLast)
    }

    private fun mayInject(displayId: Int): Boolean {
        synchronized(injectable) { injectable[displayId]?.let { return it } }
        val created = synchronized(displays) { displays.containsKey(displayId) }
        val owner = if (created || displayId == Display.DEFAULT_DISPLAY) null else runCatching {
            displayManager().getDisplay(displayId)?.let { d ->
                Display::class.java.getMethod("getOwnerPackageName").invoke(d) as String?
            }
        }.getOrNull()
        val ok = injectableDisplay(displayId, created, owner, BuildConfig.APPLICATION_ID)
        if (ok || owner != null || displayId == Display.DEFAULT_DISPLAY) {
            synchronized(injectable) { injectable[displayId] = ok }
        }
        return ok
    }

    private fun inject(event: InputEvent, displayId: Int, mode: Int = 0): Boolean {
        if (!mayInject(displayId)) return false
        setDisplayId.invoke(event, displayId)
        return injector.second.invoke(injector.first, event, mode) as Boolean
    }

    private fun injectKey(displayId: Int, code: Int, longPress: Boolean, epoch: Long, until: Long): VScreenInputReport {
        val flags = keyFlags(code)
        val downAt = SystemClock.uptimeMillis()
        fun key(action: Int, repeat: Int = 0, more: Int = 0, waitMs: Long = 0L) =
            VScreenKeyRun.Key(code, action == KeyEvent.ACTION_DOWN, {
                KeyEvent(
                    downAt,
                    SystemClock.uptimeMillis(),
                    action,
                    code,
                    repeat,
                    0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD,
                    0,
                    flags or more,
                    InputDevice.SOURCE_KEYBOARD
                )
            }, waitMs)
        return sendKeys(
            displayId,
            epoch,
            until,
            confirmLast = false,
            listOfNotNull(
                key(KeyEvent.ACTION_DOWN),
                if (longPress) key(KeyEvent.ACTION_DOWN, repeat = 1, more = KeyEvent.FLAG_LONG_PRESS, waitMs = 600L) else null,
                key(KeyEvent.ACTION_UP)
            )
        )
    }

    private fun injectCombo(
        displayId: Int,
        code: Int,
        mods: IntArray,
        epoch: Long,
        until: Long
    ): VScreenInputReport {
        fun metaOf(m: Int) = when (m) {
            KeyEvent.KEYCODE_CTRL_LEFT -> KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
            KeyEvent.KEYCODE_SHIFT_LEFT -> KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
            KeyEvent.KEYCODE_ALT_LEFT -> KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
            else -> 0
        }
        val downAt = SystemClock.uptimeMillis()
        fun key(action: Int, k: Int, meta: Int) = VScreenKeyRun.Key(k, action == KeyEvent.ACTION_DOWN, {
            KeyEvent(
                downAt,
                SystemClock.uptimeMillis(),
                action,
                k,
                0,
                meta,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                0,
                0,
                InputDevice.SOURCE_KEYBOARD
            )
        })
        var meta = 0
        return sendKeys(
            displayId,
            epoch,
            until,
            confirmLast = true,
            buildList {
                for (m in mods) {
                    meta = meta or metaOf(m)
                    add(key(KeyEvent.ACTION_DOWN, m, meta))
                }
                add(key(KeyEvent.ACTION_DOWN, code, meta))
                add(key(KeyEvent.ACTION_UP, code, meta))
                for (m in mods.reversed()) {
                    meta = meta and metaOf(m).inv()
                    add(key(KeyEvent.ACTION_UP, m, meta))
                }
            }
        )
    }

    private fun injectText(displayId: Int, text: String, epoch: Long, until: Long): VScreenInputReport {
        if (text.isEmpty()) return VScreenInputReport(VScreenDelivery.SENT)
        val events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray())
            ?: return VScreenInputReport(VScreenDelivery.NOT_SENT)
        return sendKeys(
            displayId,
            epoch,
            until,
            confirmLast = true,
            events.map { e ->
                VScreenKeyRun.Key(e.keyCode, e.action == KeyEvent.ACTION_DOWN, {
                    KeyEvent(
                        e.downTime,
                        SystemClock.uptimeMillis(),
                        e.action,
                        e.keyCode,
                        e.repeatCount,
                        e.metaState,
                        KeyCharacterMap.VIRTUAL_KEYBOARD,
                        e.scanCode,
                        e.flags,
                        InputDevice.SOURCE_KEYBOARD
                    )
                })
            }
        )
    }

    private fun motion(downTime: Long, action: Int, x: Float, y: Float, flags: Int = 0): MotionEvent {
        val props = arrayOf(MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_FINGER
        })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
            pressure = 1f
            size = 1f
        })
        return MotionEvent.obtain(
            downTime,
            SystemClock.uptimeMillis(),
            action,
            1,
            props,
            coords,
            0,
            0,
            1f,
            1f,
            0,
            0,
            InputDevice.SOURCE_TOUCHSCREEN,
            flags
        )
    }

    private fun injectDrag(
        displayId: Int,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Int,
        holdMs: Int,
        epoch: Long,
        until: Long
    ): VScreenInputReport = synchronized(fence.lock(displayId)) {
        if (!fence.admits(displayId, epoch) || !mayInject(displayId) || SystemClock.elapsedRealtime() >= until) {
            return@synchronized VScreenInputReport(VScreenDelivery.NOT_SENT)
        }
        var dropped = false
        val downTime = SystemClock.uptimeMillis()
        var sent = 0
        var of = 0
        var slow = 0L
        fun counted(send: () -> Boolean): Boolean {
            val t0 = SystemClock.elapsedRealtime()
            of++
            return send().also {
                if (it) sent++
                slow = maxOf(slow, SystemClock.elapsedRealtime() - t0)
            }
        }
        var fenced = false
        fun live(): Boolean {
            if (!fenced && !fence.admits(displayId, epoch)) fenced = true
            return !fenced
        }
        fun send(action: Int, x: Float, y: Float): Boolean {
            val e = motion(downTime, action, x, y)
            return try {
                counted { inject(e, displayId) }
            } finally {
                e.recycle()
            }
        }
        if (!send(MotionEvent.ACTION_DOWN, x1.toFloat(), y1.toFloat())) {
            return@synchronized VScreenInputReport(VScreenDelivery.NOT_SENT)
        }
        var lastX = x1.toFloat()
        var lastY = y1.toFloat()
        try {
            if (x1 != x2 || y1 != y2) {
                val steps = (durationMs / 10).coerceIn(4, 400)
                for (i in 1..steps) {
                    Thread.sleep((durationMs / steps).toLong().coerceAtLeast(1L))
                    if (!live()) break
                    val t = i.toFloat() / steps
                    val ease = if (holdMs < 0) t else if (t < 0.5f) 2 * t * t else 1 - (-2 * t + 2) * (-2 * t + 2) / 2
                    lastX = x1 + (x2 - x1) * ease
                    lastY = y1 + (y2 - y1) * ease
                    send(MotionEvent.ACTION_MOVE, lastX, lastY)
                }
            }
            var held = 0
            while (held < holdMs && live()) {
                val step = minOf(16, holdMs - held)
                Thread.sleep(step.toLong())
                held += step
                if (!live()) break
                if (x1 != x2 || y1 != y2) send(MotionEvent.ACTION_MOVE, x2.toFloat(), y2.toFloat())
            }
            if (!fenced) {
                lastX = x2.toFloat()
                lastY = y2.toFloat()
            }
        } catch (t: Throwable) {
            fenced = true
            throw t
        } finally {
            if (!fenced) live()
            val end = motion(
                downTime,
                if (fenced) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP,
                lastX,
                lastY,
                if (fenced) MOTION_FLAG_CANCELED else 0
            )
            val ended = runCatching { inject(end, displayId, if (fenced) 0 else 1) }.getOrDefault(false)
            counted { ended }
            if (!ended && !fenced) {
                dropped = true
                val cancel = motion(downTime, MotionEvent.ACTION_CANCEL, lastX, lastY, MOTION_FLAG_CANCELED)
                runCatching { inject(cancel, displayId, 0) }
                cancel.recycle()
            }
            end.recycle()
        }
        if (fenced) VScreenInputReport(VScreenDelivery.UNKNOWN, sent, of, slow)
        else VScreenInputReport.counted(sent, of, slow, dropped)
    }

    // ── Multi-touch pointer tracking ────────────────────────────────────────

    private class Finger(val id: Int, var x: Float, var y: Float)
    private class Gesture(val downTime: Long) {
        val list = ArrayList<Finger>()
        var lastMs = SystemClock.uptimeMillis()
    }

    private fun multi(g: Gesture, action: Int, flags: Int = 0): MotionEvent {
        val n = g.list.size
        val props = Array(n) { i ->
            MotionEvent.PointerProperties().apply {
                id = g.list[i].id
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        }
        val coords = Array(n) { i ->
            MotionEvent.PointerCoords().apply {
                x = g.list[i].x
                y = g.list[i].y
                pressure = 1f
                size = 1f
            }
        }
        return MotionEvent.obtain(
            g.downTime,
            SystemClock.uptimeMillis(),
            action,
            n,
            props,
            coords,
            0,
            0,
            1f,
            1f,
            0,
            0,
            InputDevice.SOURCE_TOUCHSCREEN,
            flags
        )
    }

    private fun pointer(displayId: Int, op: Int, pid: Int, x: Float, y: Float, epoch: Long): Boolean =
        synchronized(fence.lock(displayId)) {
            if (op in 0..2 && !fence.admits(displayId, epoch)) return@synchronized false
            synchronized(fingers) {
                fun send(g: Gesture, action: Int, mode: Int = 0): Boolean {
                    val e = multi(g, action)
                    g.lastMs = SystemClock.uptimeMillis()
                    return try {
                        inject(e, displayId, mode)
                    } finally {
                        e.recycle()
                    }
                }
                when (op) {
                    0 -> {
                        val g = fingers[displayId]
                        if (g == null) {
                            val ng = Gesture(SystemClock.uptimeMillis()).also { it.list += Finger(pid, x, y) }
                            fingers[displayId] = ng
                            startFingerWatch()
                            send(ng, MotionEvent.ACTION_DOWN)
                        } else {
                            g.list.firstOrNull { it.id == pid }?.let {
                                it.x = x
                                it.y = y
                                return@synchronized send(g, MotionEvent.ACTION_MOVE)
                            }
                            g.list += Finger(pid, x, y)
                            val idx = g.list.size - 1
                            send(g, MotionEvent.ACTION_POINTER_DOWN or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT))
                        }
                    }

                    1 -> {
                        val g = fingers[displayId] ?: return@synchronized false
                        val f = g.list.firstOrNull { it.id == pid } ?: return@synchronized false
                        f.x = x
                        f.y = y
                        send(g, MotionEvent.ACTION_MOVE)
                    }

                    2 -> {
                        val g = fingers[displayId] ?: return@synchronized false
                        val idx = g.list.indexOfFirst { it.id == pid }
                        if (idx < 0) return@synchronized false
                        if (x >= 0 && y >= 0) {
                            g.list[idx].x = x
                            g.list[idx].y = y
                        }
                        if (g.list.size == 1) {
                            send(g, MotionEvent.ACTION_UP, 1).also { fingers.remove(displayId) }
                        } else {
                            send(g, MotionEvent.ACTION_POINTER_UP or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT))
                                .also { g.list.removeAt(idx) }
                        }
                    }

                    else -> {
                        cancelFingersLocked(displayId, epoch)
                        true
                    }
                }
            }
        }

    private fun cancelFingersLocked(displayId: Int, epoch: Long): Int {
        val g = fingers[displayId] ?: return 0
        val gone = g.list.filter { VScreenInputFence.cancels(epoch, it.id) }
        if (gone.isEmpty()) return 0
        if (gone.size == g.list.size) {
            val e = multi(g, MotionEvent.ACTION_CANCEL, MOTION_FLAG_CANCELED)
            runCatching { inject(e, displayId, 1) }
            e.recycle()
            fingers.remove(displayId)
            return gone.size
        }
        for (f in gone) {
            val idx = g.list.indexOf(f)
            val e = multi(
                g,
                MotionEvent.ACTION_POINTER_UP or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                MOTION_FLAG_CANCELED
            )
            runCatching { inject(e, displayId) }
            e.recycle()
            g.list.removeAt(idx)
        }
        g.lastMs = SystemClock.uptimeMillis()
        return gone.size
    }

    private fun cancelAllLocked(displayId: Int) {
        val g = fingers.remove(displayId) ?: return
        if (g.list.isEmpty()) return
        val e = multi(g, MotionEvent.ACTION_CANCEL, MOTION_FLAG_CANCELED)
        runCatching { inject(e, displayId, 1) }
        e.recycle()
    }

    private fun cancelAgentFingersOnAllDisplays(): Int {
        val ids = synchronized(displays) { displays.keys.toList() }
        var total = 0
        for (id in ids) {
            total += synchronized(fence.lock(id)) {
                synchronized(fingers) { cancelFingersLocked(id, 0L) }
            }
        }
        return total
    }

    private fun startFingerWatch() {
        if (fingerWatchRunning) return
        fingerWatchRunning = true
        thread(isDaemon = true, name = "neuron-vscreen-fingers") {
            while (fingerWatchRunning) {
                try {
                    Thread.sleep(1_000L)
                } catch (_: InterruptedException) {
                    break
                }
                synchronized(fingers) {
                    val now = SystemClock.uptimeMillis()
                    fingers.entries
                        .filter { now - it.value.lastMs > FINGER_MAX_IDLE_MS }
                        .map { it.key }
                        .forEach { cancelAllLocked(it) }
                }
            }
        }
    }

    // ── ActivityTaskManager Window & Task Helpers ───────────────────────────

    private fun atmService(): Any = runCatching {
        Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)
    }.getOrNull() ?: Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)!!

    private class Root(
        val displayId: Int,
        val children: List<Pair<Int, String?>>,
        val visible: Boolean,
        val type: Int,
        val top: String?,
        val rootId: Int = -1,
        val mode: Int = VScreenTaskWindows.UNDEFINED,
        val raw: Any? = null,
        val users: Map<Int, Int> = emptyMap()
    ) {
        fun view() = VScreenTaskWindows.RootView(rootId, mode, type, children.map { it.first })
    }

    private fun pub(o: Any, name: String): Any? = runCatching { o.javaClass.getField(name).get(o) }.getOrNull()

    private fun rootOf(o: Any): Root {
        val disp = (pub(o, "displayId") as? Int) ?: -1
        val ids = (pub(o, "childTaskIds") ?: pub(o, "taskIds")) as? IntArray ?: IntArray(0)
        @Suppress("UNCHECKED_CAST")
        val names = (pub(o, "childTaskNames") ?: pub(o, "taskNames")) as? Array<String?> ?: emptyArray()
        val ownId = pub(o, "taskId") as? Int
        val kids = if (ids.isNotEmpty()) {
            ids.mapIndexed { i, t -> t to names.getOrNull(i) }
        } else {
            listOfNotNull(ownId?.let { it to (pub(o, "baseActivity") as? ComponentName)?.flattenToShortString() })
        }
        val type = runCatching { o.javaClass.getMethod("getActivityType").invoke(o) as Int }.getOrElse {
            runCatching {
                val cfg = pub(o, "configuration") as Configuration
                val wc = cfg.javaClass.getField("windowConfiguration").get(cfg)
                wc.javaClass.getMethod("getActivityType").invoke(wc) as Int
            }.getOrDefault(0)
        }
        val top = (pub(o, "topActivity") as? ComponentName)?.flattenToShortString()
        val rootId = (ownId ?: pub(o, "stackId") as? Int) ?: -1
        val userIds = (pub(o, "childTaskUserIds") ?: pub(o, "taskUserIds")) as? IntArray
        val user = pub(o, "userId") as? Int
        val users = kids.mapIndexedNotNull { i, (task, _) -> (userIds?.getOrNull(i) ?: user)?.let { task to it } }.toMap()
        return Root(disp, kids, (pub(o, "visible") as? Boolean) ?: false, type, top, rootId, modeOf(o), o, users)
    }

    private fun modeOf(o: Any): Int = runCatching {
        o.javaClass.getMethod("getWindowingMode").invoke(o) as Int
    }.getOrElse {
        runCatching {
            val cfg = pub(o, "configuration") as Configuration
            val wc = cfg.javaClass.getField("windowConfiguration").get(cfg)
            wc.javaClass.getMethod("getWindowingMode").invoke(wc) as Int
        }.getOrDefault(VScreenTaskWindows.UNDEFINED)
    }

    private fun runningTasks(): List<Any> {
        val a = atmService()
        for (m in a.javaClass.methods.filter { it.name == "getTasks" }.sortedByDescending { it.parameterTypes.size }) {
            val p = m.parameterTypes
            val args: Array<Any?> = when {
                p.size == 4 && p[3] == Int::class.javaPrimitiveType -> arrayOf(200, false, false, -1)
                p.size == 3 -> arrayOf(200, false, false)
                p.size == 1 -> arrayOf(200)
                else -> continue
            }
            val r = runCatching { m.invoke(a, *args) as? List<*> }.getOrNull() ?: continue
            return r.filterNotNull()
        }
        return emptyList()
    }

    private fun tokenOf(taskId: Int, roots: List<Root>): Any? {
        roots.firstOrNull { it.rootId == taskId }?.raw?.let { o -> pub(o, "token")?.let { return it } }
        return runningTasks().firstOrNull { pub(it, "taskId") == taskId }?.let { pub(it, "token") }
    }

    private fun applyWct(build: (wct: Any, tokenClass: Class<*>) -> Unit) {
        val wctClass = Class.forName("android.window.WindowContainerTransaction")
        val tokenClass = Class.forName("android.window.WindowContainerToken")
        val wct = wctClass.getConstructor().newInstance()
        build(wct, tokenClass)
        val a = atmService()
        val org = a.javaClass.getMethod("getWindowOrganizerController").invoke(a)!!
        org.javaClass.getMethod("applyTransaction", wctClass).invoke(org, wct)
    }

    private fun makeFullscreen(fix: VScreenTaskWindows.Fix): String {
        val notes = ArrayList<String>()
        val wct = runCatching {
            val roots = rootTasks()
            val token = tokenOf(fix.taskId, roots) ?: error("no window token for task ${fix.taskId}")
            if (fix.detach) applyWct { w, tc ->
                w.javaClass.getMethod("reparent", tc, tc, Boolean::class.javaPrimitiveType)
                    .invoke(w, token, null, true)
            }
            applyWct { w, tc ->
                w.javaClass.getMethod("setWindowingMode", tc, Int::class.javaPrimitiveType)
                    .invoke(w, token, VScreenTaskWindows.FULLSCREEN)
                if (fix.toBack) {
                    w.javaClass.getMethod("reorder", tc, Boolean::class.javaPrimitiveType)
                        .invoke(w, token, false)
                }
            }
        }
        if (wct.isSuccess && settled(fix.taskId)) return "transaction"
        wct.exceptionOrNull()?.let { notes += "transaction: ${causeText(it)}" }
        val legacy = runCatching {
            val a = atmService()
            a.javaClass.getMethod(
                "setTaskWindowingMode",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType
            ).invoke(a, fix.taskId, VScreenTaskWindows.FULLSCREEN, !fix.toBack)
        }
        if (legacy.isSuccess && settled(fix.taskId)) return "setTaskWindowingMode"
        legacy.exceptionOrNull()?.let { notes += "setTaskWindowingMode: ${causeText(it)}" }
        error(notes.ifEmpty { listOf("still ${VScreenTaskWindows.name(fix.fromMode)}") }.joinToString("; "))
    }

    private fun causeText(t: Throwable): String {
        val e = (t as? InvocationTargetException)?.targetException ?: t
        return "${e.javaClass.simpleName}: ${e.message}".take(160)
    }

    private fun settled(taskId: Int): Boolean {
        repeat(3) { i ->
            if (i > 0) Thread.sleep(60L)
            val r = runCatching {
                rootTasks().firstOrNull { rt -> rt.children.any { it.first == taskId } || rt.rootId == taskId }
            }.getOrNull()
            if (r != null && VScreenTaskWindows.isFullscreen(r.mode)) return true
        }
        return false
    }

    private fun normalizeWindows(displayId: Int): Pair<List<String>, List<Triple<Int, String?, String>>> {
        if (displayId <= Display.DEFAULT_DISPLAY || !mayInject(displayId)) return emptyList<String>() to emptyList()
        val roots = rootTasks().filter { it.displayId == displayId }
        val fixes = synchronized(windowGivenUp) {
            VScreenTaskWindows.fixes(roots.map { it.view() }, windowGivenUp)
        }
        val done = ArrayList<String>()
        val failed = ArrayList<Triple<Int, String?, String>>()
        for (f in fixes) {
            val comp = roots.firstNotNullOfOrNull { r -> r.children.firstOrNull { it.first == f.taskId }?.second }
            runCatching { makeFullscreen(f) }
                .onSuccess { done += "task ${f.taskId} ${VScreenTaskWindows.name(f.fromMode)} -> fullscreen ($it)" }
                .onFailure {
                    synchronized(windowGivenUp) { windowGivenUp += f.taskId to f.fromMode }
                    failed += Triple(f.taskId, comp, it.message ?: it.javaClass.simpleName)
                }
        }
        return done to failed
    }

    private fun rootTasks(): List<Root> {
        val a = atmService()
        val list = runCatching { a.javaClass.getMethod("getAllRootTaskInfos").invoke(a) }
            .getOrElse { a.javaClass.getMethod("getAllStackInfos").invoke(a) } as List<*>
        return list.filterNotNull().map { rootOf(it) }
    }

    private fun focusedRoot(): Pair<Int, Int>? {
        val a = atmService()
        val o = runCatching { a.javaClass.getMethod("getFocusedRootTaskInfo").invoke(a) }
            .getOrElse { a.javaClass.getMethod("getFocusedStackInfo").invoke(a) } ?: return null
        val r = rootOf(o)
        return r.displayId to (r.children.lastOrNull()?.first ?: -1)
    }

    private fun removeTask(taskId: Int): Boolean {
        val atm = atmService()
        val m = atm.javaClass.getMethod("removeTask", Int::class.javaPrimitiveType)
        return m.invoke(atm, taskId) as Boolean
    }

    private fun moveTask(taskId: Int, displayId: Int) {
        val atm = atmService()
        val ip = Int::class.javaPrimitiveType
        val m = runCatching { atm.javaClass.getMethod("moveRootTaskToDisplay", ip, ip) }.getOrNull()
            ?: atm.javaClass.getMethod("moveStackToDisplay", ip, ip)
        val findRoot = {
            runCatching {
                rootTasks().firstOrNull { r -> r.rootId == taskId || r.children.any { it.first == taskId } }
            }.getOrNull()
        }
        var root = findRoot()
        if (VScreenTaskWindows.detachBeforeMove(root?.view(), taskId)) {
            makeFullscreen(VScreenTaskWindows.Fix(taskId, root!!.mode, detach = true, toBack = false))
            root = findRoot()
        }
        val ids = VScreenTaskWindows.moveIds(root?.view(), taskId)
        var last: Throwable? = null
        for (id in ids) {
            try {
                m.invoke(atm, id, displayId)
                return
            } catch (t: Throwable) {
                last = t
            }
        }
        val e = (last as? InvocationTargetException)?.targetException ?: last
        throw IllegalStateException("tried root ${ids.joinToString("/")}: ${e?.javaClass?.simpleName}: ${e?.message}")
    }

    // ── VirtualDisplay Creation & ShellContext ──────────────────────────────

    private fun createDisplayInternal(
        name: String,
        w: Int,
        h: Int,
        dpi: Int,
        requested: Int,
        surface: Surface?
    ): VirtualDisplay {
        val dm = displayManager()
        val candidates = if (requested != 0) listOf(requested) else defaultFlagLadder()
        var last: Throwable? = null
        val rejected = ArrayList<String>()
        for (f in candidates) {
            try {
                val vd = dm.createVirtualDisplay(name, w, h, dpi, surface, f)
                    ?: throw IllegalStateException("createVirtualDisplay returned null")
                lastFlags = f
                lastRejected = rejected.joinToString("\n")
                return vd
            } catch (t: Throwable) {
                last = t
                rejected += flagNames(f).joinToString("|") + " -> " +
                    "${t.javaClass.simpleName}: ${t.message.orEmpty()}".take(200)
            }
        }
        lastRejected = rejected.joinToString("\n")
        throw last ?: IllegalStateException("no flags tried")
    }

    private fun displayManager(): DisplayManager {
        val ctx = ShellContext(base ?: systemContext())
        val ctor = DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
        ctor.isAccessible = true
        return ctor.newInstance(ctx)
    }

    private fun systemContext(): Context {
        if (Looper.getMainLooper() == null) runCatching { Looper.prepareMainLooper() }
        val at = Class.forName("android.app.ActivityThread")
        val current = runCatching { at.getMethod("currentActivityThread").invoke(null) }.getOrNull()
            ?: at.getMethod("systemMain").invoke(null)
        return at.getMethod("getSystemContext").invoke(current) as Context
    }

    private class ShellContext(base: Context) : ContextWrapper(base) {
        override fun getPackageName(): String = SHELL_PKG
        override fun getOpPackageName(): String = SHELL_PKG
        override fun getApplicationContext(): Context = this
        override fun getAttributionSource(): AttributionSource =
            if (Build.VERSION.SDK_INT >= 31) {
                val uid = Process.myUid()
                val builder = AttributionSource.Builder(uid)
                attributionPackageForUid(uid)?.let { builder.setPackageName(it) }
                builder.build()
            } else {
                super.getAttributionSource()
            }
    }

    companion object {
        private val SAFE_PKG_REGEX = Regex("""^[A-Za-z0-9._-]+$""")

        internal fun displayWakeLock(
            pm: android.os.PowerManager,
            displayId: Int,
            tag: String
        ): android.os.PowerManager.WakeLock {
            val int = Int::class.javaPrimitiveType!!
            @Suppress("DEPRECATION")
            val flags = android.os.PowerManager.SCREEN_DIM_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP
            val lock = android.os.PowerManager::class.java.getMethod("newWakeLock", int, String::class.java, int)
                .invoke(pm, flags, tag, displayId) as android.os.PowerManager.WakeLock
            lock.setWorkSource(WorkSource::class.java.getConstructor(int, String::class.java).newInstance(2000, SHELL_PKG))
            return lock
        }

        internal fun attributionPackageForUid(uid: Int): String? = if (uid == 0) null else SHELL_PKG

        const val DESCRIPTOR = "com.neuron.ai.data.device.vscreen.VScreenDisplayService"
        const val CREATE = FIRST_CALL_TRANSACTION
        const val RELEASE = FIRST_CALL_TRANSACTION + 1
        const val PING = FIRST_CALL_TRANSACTION + 2
        const val INJECT_KEY = FIRST_CALL_TRANSACTION + 3
        const val INJECT_DRAG = FIRST_CALL_TRANSACTION + 4
        const val REMOVE_TASK = FIRST_CALL_TRANSACTION + 5
        const val LIST = FIRST_CALL_TRANSACTION + 6
        const val SET_SURFACE = FIRST_CALL_TRANSACTION + 7
        const val TOUCH = FIRST_CALL_TRANSACTION + 8
        const val ROTATION = FIRST_CALL_TRANSACTION + 9
        const val POINTER = FIRST_CALL_TRANSACTION + 10
        const val MOVE_TASK = FIRST_CALL_TRANSACTION + 11
        const val LIST_TASKS = FIRST_CALL_TRANSACTION + 12
        const val FOCUSED = FIRST_CALL_TRANSACTION + 13
        const val FOCUS_TASK = FIRST_CALL_TRANSACTION + 14
        const val INJECT_TEXT = FIRST_CALL_TRANSACTION + 15
        const val SOUND = FIRST_CALL_TRANSACTION + 16
        const val INJECT_COMBO = FIRST_CALL_TRANSACTION + 17
        const val EXEC = FIRST_CALL_TRANSACTION + 18
        const val FENCE = FIRST_CALL_TRANSACTION + 19
        const val HIDE_IME = FIRST_CALL_TRANSACTION + 20
        const val RESTORE_MAIN_FOCUS = FIRST_CALL_TRANSACTION + 21
        const val IS_DISPLAY_INTERACTIVE = FIRST_CALL_TRANSACTION + 22
        const val NORMALIZE_WINDOWS = FIRST_CALL_TRANSACTION + 23
        const val CLIP = FIRST_CALL_TRANSACTION + 24
        const val WAKE_DISPLAY = FIRST_CALL_TRANSACTION + 25
        const val KEEP_DISPLAY_AWAKE = FIRST_CALL_TRANSACTION + 26
        const val SLEEP = FIRST_CALL_TRANSACTION + 27
        const val PARK = FIRST_CALL_TRANSACTION + 28
        const val LAST_CALL = PARK

        private const val WAKE_REASON_APPLICATION = 2
        private const val USER_ACTIVITY_EVENT_OTHER = 0
        private const val MOTION_FLAG_CANCELED = 0x20
        private const val DISPLAY_IME_POLICY_HIDE = 2
        const val FINGER_MAX_IDLE_MS = 30_000L
        const val ORPHAN_MS = 20 * 60_000L
        const val PROTOCOL = 36
        const val DESTROY_CODE = 16777114
        private const val SHELL_PKG = "com.android.shell"

        private val SYSTEM_NAV_KEYS = setOf(KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE)

        internal fun keyFlags(code: Int): Int =
            if (code in SYSTEM_NAV_KEYS) KeyEvent.FLAG_FROM_SYSTEM or KeyEvent.FLAG_VIRTUAL_HARD_KEY else 0

        internal fun injectableDisplay(
            displayId: Int,
            created: Boolean,
            owner: String?,
            appPkg: String
        ): Boolean = when {
            displayId == Display.DEFAULT_DISPLAY -> false
            created -> true
            else -> owner == appPkg
        }

        internal fun shouldRefuseMoveTask(
            targetDisplayId: Int,
            taskPackages: Collection<String>,
            ownPkg: String
        ): Boolean =
            targetDisplayId != Display.DEFAULT_DISPLAY &&
                ownPkg.isNotBlank() &&
                taskPackages.any { it == ownPkg }

        private const val PUBLIC = 1 shl 0
        private const val OWN_CONTENT_ONLY = 1 shl 3
        private const val SUPPORTS_TOUCH = 1 shl 6
        private const val ROTATES_WITH_CONTENT = 1 shl 7
        private const val DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
        private const val TRUSTED = 1 shl 10
        private const val OWN_DISPLAY_GROUP = 1 shl 11
        private const val ALWAYS_UNLOCKED = 1 shl 12
        private const val TOUCH_FEEDBACK_DISABLED = 1 shl 13
        private const val OWN_FOCUS = 1 shl 14
        private const val DEVICE_DISPLAY_GROUP = 1 shl 15
        private const val STEAL_TOP_FOCUS_DISABLED = 1 shl 16

        fun defaultFlagLadder(): List<Int> {
            val basic = PUBLIC or OWN_CONTENT_ONLY or SUPPORTS_TOUCH or ROTATES_WITH_CONTENT or DESTROY_CONTENT_ON_REMOVAL
            val out = ArrayList<Int>()
            if (Build.VERSION.SDK_INT >= 34) {
                out += basic or TRUSTED or OWN_DISPLAY_GROUP or ALWAYS_UNLOCKED or
                    TOUCH_FEEDBACK_DISABLED or OWN_FOCUS or DEVICE_DISPLAY_GROUP or STEAL_TOP_FOCUS_DISABLED
                out += basic or TRUSTED or OWN_DISPLAY_GROUP or ALWAYS_UNLOCKED or
                    TOUCH_FEEDBACK_DISABLED or OWN_FOCUS or DEVICE_DISPLAY_GROUP
            }
            if (Build.VERSION.SDK_INT >= 33) {
                out += basic or TRUSTED or OWN_DISPLAY_GROUP or ALWAYS_UNLOCKED or TOUCH_FEEDBACK_DISABLED
                out += basic or TRUSTED or OWN_DISPLAY_GROUP or TOUCH_FEEDBACK_DISABLED
                out += basic or TRUSTED or OWN_DISPLAY_GROUP
                out += basic or TRUSTED
            }
            out += basic
            out += PUBLIC or OWN_CONTENT_ONLY
            return out
        }

        internal fun grantedFlags(asked: Int, group: Int?): Int =
            if (group == 0) asked and OWN_DISPLAY_GROUP.inv() else asked

        fun isTrusted(flags: Int): Boolean = flags and TRUSTED != 0
        fun keepsMainFocus(flags: Int): Boolean = flags and STEAL_TOP_FOCUS_DISABLED != 0

        fun flagNames(flags: Int): List<String> = listOf(
            PUBLIC to "PUBLIC",
            OWN_CONTENT_ONLY to "OWN_CONTENT_ONLY",
            SUPPORTS_TOUCH to "SUPPORTS_TOUCH",
            ROTATES_WITH_CONTENT to "ROTATES_WITH_CONTENT",
            DESTROY_CONTENT_ON_REMOVAL to "DESTROY_CONTENT_ON_REMOVAL",
            TRUSTED to "TRUSTED",
            OWN_DISPLAY_GROUP to "OWN_DISPLAY_GROUP",
            ALWAYS_UNLOCKED to "ALWAYS_UNLOCKED",
            TOUCH_FEEDBACK_DISABLED to "TOUCH_FEEDBACK_DISABLED",
            OWN_FOCUS to "OWN_FOCUS",
            DEVICE_DISPLAY_GROUP to "DEVICE_DISPLAY_GROUP",
            STEAL_TOP_FOCUS_DISABLED to "STEAL_TOP_FOCUS_DISABLED"
        ).filter { flags and it.first != 0 }.map { it.second }
    }
}
