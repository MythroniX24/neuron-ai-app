/*
 * Neuron AI — Unified Privileged Display Binder Client
 *
 * Adapted from Agent-VScreen VScreenRemoteDisplay.kt
 * (https://github.com/kilolonion/agent-vscreen)
 * Copyright (c) 2026 kilolonion — Licensed under the MIT License.
 */
package com.neuron.ai.data.device.vscreen

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.view.Surface
import com.neuron.ai.BuildConfig
import com.neuron.ai.data.device.DeviceControlMode
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import rikka.shizuku.Shizuku
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Single unified RPC client for [VScreenDisplayService].
 * Automatically binds/launches the daemon using whichever Neuron Device Control
 * backend is active:
 *   1. Shizuku (`Shizuku.bindUserService` in UID 2000 / 0)
 *   2. Root (`su -c app_process ... VScreenShellDaemonMain`)
 *   3. ADB Wireless (`adb shell app_process ... VScreenShellDaemonMain`)
 */
internal class VScreenRemoteClient(
    private val context: Context,
    private val activeModeProvider: () -> DeviceControlMode,
    private val shellRunner: suspend (DeviceControlMode, String, Long) -> Pair<Int, String>
) {
    private val calls = VScreenServiceCalls()
    private val bindMutex = Mutex()
    private val epochCounter = AtomicLong(SystemClock.elapsedRealtime())

    @Volatile
    var liveBinder: IBinder? = null
        private set

    @Volatile
    var daemonUid: Int? = null
        private set

    @Volatile
    var daemonPath: String = "disconnected"
        private set

    @Volatile
    var onConnectionLost: (() -> Unit)? = null

    private var shizukuConn: ServiceConnection? = null

    private val shizukuUserArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(context.packageName, VScreenDisplayService::class.java.name)
        )
            .daemon(true)
            .processNameSuffix("neuron_vscreen")
            .debuggable(false)
            .version(BuildConfig.VERSION_CODE)
    }

    fun isConnected(): Boolean = liveBinder?.isBinderAlive == true

    fun currentEpoch(): Long = epochCounter.get()

    fun bumpEpoch(): Long = epochCounter.incrementAndGet()

    fun resetForModeSwitch() {
        liveBinder = null
        daemonUid = null
        daemonPath = "disconnected"
        bumpEpoch()
        shizukuConn?.let { prev ->
            runCatching { Shizuku.unbindUserService(shizukuUserArgs, prev, false) }
        }
        shizukuConn = null
    }

    suspend fun ensureConnected(): Result<IBinder> {
        liveBinder?.takeIf { it.isBinderAlive }?.let { b ->
            return Result.success(b)
        }
        return bindMutex.withLock {
            liveBinder?.takeIf { it.isBinderAlive }?.let { b ->
                return@withLock Result.success(b)
            }

            val mode = activeModeProvider()
            // Reuse a handed-off binder only if alive & valid
            NeuronVScreenLinkProvider.PendingHandshake.latestBinder
                ?.takeIf { it.isBinderAlive }
                ?.let { cached ->
                    val ping = runCatching { pingBinder(cached) }.getOrNull()
                    if (ping != null) {
                        liveBinder = cached
                        daemonUid = ping.first
                        daemonPath = "${mode.id}_daemon"
                        return@withLock Result.success(cached)
                    }
                }

            when (mode) {
                DeviceControlMode.SHIZUKU -> {
                    val primary = bindViaShizuku()
                    if (primary.isSuccess) {
                        primary
                    } else {
                        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
                        val permOk = binderAlive && runCatching {
                            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
                        }.getOrDefault(false)
                        if (permOk) {
                            startDaemonViaShell(DeviceControlMode.SHIZUKU)
                        } else {
                            primary
                        }
                    }
                }
                DeviceControlMode.ROOT -> startDaemonViaShell(DeviceControlMode.ROOT)
                DeviceControlMode.ADB -> startDaemonViaShell(DeviceControlMode.ADB)
            }
        }
    }

    private fun bindViaShizuku(): Result<IBinder> {
        if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
            return Result.failure(VScreenServiceFault("Shizuku is not running.", "shizuku binder dead"))
        }
        if (runCatching { Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED }.getOrDefault(true)) {
            return Result.failure(VScreenServiceFault("Shizuku permission not granted.", "shizuku permission denied"))
        }
        val latch = CountDownLatch(1)
        var bound: IBinder? = null
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                bound = service
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                if (liveBinder === bound) {
                    liveBinder = null
                    daemonPath = "disconnected"
                    onConnectionLost?.invoke()
                }
            }
        }
        shizukuConn?.let { prev ->
            runCatching { Shizuku.unbindUserService(shizukuUserArgs, prev, false) }
        }
        shizukuConn = conn
        runCatching {
            Shizuku.bindUserService(shizukuUserArgs, conn)
        }.onFailure { err ->
            return Result.failure(
                VScreenServiceFault("Failed to bind Shizuku Virtual Screen service.", err.message ?: "bindUserService error")
            )
        }
        val arrived = latch.await(4_000L, TimeUnit.MILLISECONDS)
        val b = bound
        if (!arrived || b == null || !b.isBinderAlive) {
            return Result.failure(
                VScreenServiceFault("Timed out waiting for Shizuku Virtual Screen daemon.", "bindUserService timeout")
            )
        }
        val (uid, proto) = runCatching { pingBinder(b) }.getOrElse { err ->
            return Result.failure(err)
        }
        if (proto != VScreenDisplayService.PROTOCOL) {
            runCatching { Shizuku.unbindUserService(shizukuUserArgs, conn, true) }
            return Result.failure(
                VScreenServiceFault("Stale Shizuku Virtual Screen daemon version.", "proto=$proto")
            )
        }
        runCatching {
            b.linkToDeath({
                if (liveBinder === b) {
                    liveBinder = null
                    daemonPath = "disconnected"
                    onConnectionLost?.invoke()
                }
            }, 0)
        }
        liveBinder = b
        daemonUid = uid
        daemonPath = "shizuku_ipc"
        return Result.success(b)
    }

    private suspend fun startDaemonViaShell(mode: DeviceControlMode): Result<IBinder> {
        val requestId = UUID.randomUUID().toString()
        val latch = NeuronVScreenLinkProvider.PendingHandshake.prepare(requestId)
        val apkPath = context.applicationInfo.sourceDir
        val pkg = context.packageName
        val userId = Process.myUid() / 100_000
        val cmd = buildString {
            append("(CLASSPATH=").append(shellQuote(apkPath)).append(' ')
            append("/system/bin/app_process /system/bin ")
            append(VScreenShellDaemonMain::class.java.name).append(' ')
            append(shellQuote(pkg)).append(' ')
            append(BuildConfig.VERSION_CODE).append(' ')
            append(shellQuote(apkPath)).append(' ')
            append(userId).append(' ')
            append(shellQuote(requestId))
            append(" </dev/null >/dev/null 2>&1 &)")
        }
        val (code, out) = shellRunner(mode, cmd, 12_000L)
        if (code != 0) {
            return Result.failure(
                VScreenServiceFault(
                    formatShellLaunchError(mode, code, out),
                    "exit=$code $out"
                )
            )
        }
        val arrived = NeuronVScreenLinkProvider.PendingHandshake.await(latch, 8_000L)
            ?: return Result.failure(
                VScreenServiceFault(
                    "Timed out waiting for ${mode.label} Virtual Screen binder handoff.",
                    "handshake timeout (${mode.id})"
                )
            )
        val (binder, uid) = arrived
        val ping = runCatching { pingBinder(binder) }.getOrElse { return Result.failure(it) }
        runCatching {
            binder.linkToDeath({
                if (liveBinder === binder) {
                    liveBinder = null
                    daemonPath = "disconnected"
                    onConnectionLost?.invoke()
                }
            }, 0)
        }
        liveBinder = binder
        daemonUid = ping.first.takeIf { it >= 0 } ?: uid
        daemonPath = "${mode.id}_daemon"
        return Result.success(binder)
    }

    private fun pingBinder(b: IBinder): Pair<Int, Int> {
        val d = Parcel.obtain()
        val r = Parcel.obtain()
        try {
            d.writeInterfaceToken(VScreenDisplayService.DESCRIPTOR)
            if (!b.transact(VScreenDisplayService.PING, d, r, 0) || r.dataAvail() < 4) {
                throw VScreenServiceFault("Virtual Screen service failed PING.", "no reply")
            }
            if (r.readInt() != 0) {
                throw VScreenServiceFault("Virtual Screen service rejected PING.", r.readString().orEmpty())
            }
            val uid = r.readInt()
            val protocol = r.readInt()
            return uid to protocol
        } finally {
            d.recycle()
            r.recycle()
        }
    }

    private inline fun <T> call(
        code: Int,
        crossinline write: (Parcel) -> Unit,
        extraMs: Long = 0L,
        controlMs: Long? = null,
        lane: VScreenServiceCalls.Lane = VScreenServiceCalls.Lane.CONTROL,
        crossinline read: (Parcel) -> T
    ): Result<T> = callBy(code, { p, _ -> write(p) }, extraMs, controlMs, lane, read)

    private inline fun <T> callBy(
        code: Int,
        crossinline write: (Parcel, Long) -> Unit,
        extraMs: Long = 0L,
        controlMs: Long? = null,
        lane: VScreenServiceCalls.Lane = VScreenServiceCalls.Lane.CONTROL,
        crossinline read: (Parcel) -> T
    ): Result<T> = runCatching {
        val b = liveBinder?.takeIf { it.isBinderAlive }
            ?: throw VScreenServiceFault("Virtual Screen service is disconnected.", "no binder").unsent()
        val limit = controlMs ?: (10_000L + extraMs)
        calls.run("vscreen-$code", limit, lane, b) { deadline ->
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(VScreenDisplayService.DESCRIPTOR)
                write(data, deadline)
                if (!b.transact(code, data, reply, 0)) {
                    throw VScreenServiceFault("Binder transaction $code failed.", "transact=false").unsent()
                }
                if (reply.dataAvail() < 4) {
                    throw VScreenServiceFault("Empty reply from Virtual Screen service.", "empty reply $code")
                }
                if (reply.readInt() != 0) {
                    error(reply.readString() ?: "unknown service error")
                }
                read(reply)
            } finally {
                data.recycle()
                reply.recycle()
            }
        }
    }

    fun createDisplay(
        name: String,
        width: Int,
        height: Int,
        dpi: Int,
        surface: Surface
    ): Result<Triple<Int, Int, List<String>>> = call(
        code = VScreenDisplayService.CREATE,
        write = {
            it.writeString(name)
            it.writeInt(width)
            it.writeInt(height)
            it.writeInt(dpi)
            it.writeInt(0)
            surface.writeToParcel(it, 0)
        }
    ) { r ->
        val id = r.readInt()
        val flags = r.readInt()
        val rejected = if (r.dataAvail() > 0) r.readString().orEmpty().lines().filter { l -> l.isNotBlank() } else emptyList()
        Triple(id, flags, rejected)
    }

    fun releaseDisplay(displayId: Int) {
        call(VScreenDisplayService.RELEASE, { it.writeInt(displayId) }) {}
    }

    fun setSurface(displayId: Int, surface: Surface): Boolean =
        call(VScreenDisplayService.SET_SURFACE, {
            it.writeInt(displayId)
            surface.writeToParcel(it, 0)
        }) { true }.getOrDefault(false)

    fun parkDisplay(displayId: Int): Boolean =
        call(VScreenDisplayService.PARK, { it.writeInt(displayId) }) { true }.getOrDefault(false)

    fun listDisplays(): Result<List<IntArray>> =
        call(VScreenDisplayService.LIST, {}) { r ->
            val n = r.readInt()
            List(n) { IntArray(5) { r.readInt() } }
        }

    fun touchKeepAlive(displayId: Int) {
        if (isConnected()) call(VScreenDisplayService.TOUCH, { it.writeInt(displayId) }) {}
    }

    fun rotation(displayId: Int): Result<Triple<Int, Int, Int>> =
        call(VScreenDisplayService.ROTATION, { it.writeInt(displayId) }) {
            Triple(it.readInt(), it.readInt(), it.readInt())
        }

    fun injectDrag(
        displayId: Int,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Int,
        holdMs: Int,
        epoch: Long = currentEpoch()
    ): VScreenInputReport {
        val span = (durationMs.coerceAtLeast(0) + holdMs.coerceAtLeast(0)).toLong()
        return callBy(
            code = VScreenDisplayService.INJECT_DRAG,
            extraMs = span + 2_000L,
            lane = VScreenServiceCalls.Lane.WORK,
            write = { p, deadline ->
                p.writeInt(displayId)
                p.writeInt(x1)
                p.writeInt(y1)
                p.writeInt(x2)
                p.writeInt(y2)
                p.writeInt(durationMs)
                p.writeInt(holdMs)
                p.writeLong(epoch)
                p.writeLong(deadline - 2_000L)
            }
        ) { VScreenInputReport.read(it) }.getOrElse(VScreenInputReport::failed)
    }

    fun injectKey(
        displayId: Int,
        keyCode: Int,
        longPress: Boolean = false,
        epoch: Long = currentEpoch()
    ): VScreenInputReport = callBy(
        code = VScreenDisplayService.INJECT_KEY,
        extraMs = 3_000L,
        lane = VScreenServiceCalls.Lane.WORK,
        write = { p, deadline ->
            p.writeInt(displayId)
            p.writeInt(keyCode)
            p.writeInt(if (longPress) 1 else 0)
            p.writeLong(epoch)
            p.writeLong(deadline - 1_500L)
        }
    ) { VScreenInputReport.read(it) }.getOrElse(VScreenInputReport::failed)

    fun injectCombo(
        displayId: Int,
        keyCode: Int,
        mods: List<Int>,
        epoch: Long = currentEpoch()
    ): VScreenInputReport = callBy(
        code = VScreenDisplayService.INJECT_COMBO,
        extraMs = 3_000L,
        lane = VScreenServiceCalls.Lane.WORK,
        write = { p, deadline ->
            p.writeInt(displayId)
            p.writeInt(keyCode)
            p.writeInt(mods.size)
            mods.forEach { p.writeInt(it) }
            p.writeLong(epoch)
            p.writeLong(deadline - 1_500L)
        }
    ) { VScreenInputReport.read(it) }.getOrElse(VScreenInputReport::failed)

    fun injectText(
        displayId: Int,
        text: String,
        epoch: Long = currentEpoch()
    ): VScreenInputReport = callBy(
        code = VScreenDisplayService.INJECT_TEXT,
        extraMs = 5_000L,
        lane = VScreenServiceCalls.Lane.WORK,
        write = { p, deadline ->
            p.writeInt(displayId)
            p.writeString(text)
            p.writeLong(epoch)
            p.writeLong(deadline - 1_500L)
        }
    ) { VScreenInputReport.read(it) }.getOrElse(VScreenInputReport::failed)

    fun fence(displayId: Int, epoch: Long, agentAllowed: Boolean): Result<Pair<Int, Long>> =
        call(
            code = VScreenDisplayService.FENCE,
            controlMs = 2_000L,
            lane = VScreenServiceCalls.Lane.FENCE,
            write = {
                it.writeInt(displayId)
                it.writeLong(epoch)
                it.writeInt(if (agentAllowed) 1 else 0)
            }
        ) { it.readInt() to it.readLong() }

    fun listTasks(displayId: Int): Result<List<VScreenDisplayTask>> =
        call(VScreenDisplayService.LIST_TASKS, { it.writeInt(displayId) }) { r ->
            val n = r.readInt()
            List(n) {
                VScreenDisplayTask(
                    taskId = r.readInt(),
                    component = r.readString(),
                    visible = r.readInt() != 0,
                    activityType = r.readInt(),
                    rootTop = r.readString(),
                    windowingMode = r.readInt(),
                    userId = r.readInt()
                )
            }
        }

    fun focusTask(taskId: Int, expectedDisplayId: Int): Result<Boolean> =
        call(VScreenDisplayService.FOCUS_TASK, {
            it.writeInt(taskId)
            it.writeInt(expectedDisplayId)
        }) { it.readInt() != 0 }

    fun removeTask(taskId: Int, expectedDisplayId: Int): Result<Boolean> =
        call(VScreenDisplayService.REMOVE_TASK, {
            it.writeInt(taskId)
            it.writeInt(expectedDisplayId)
        }) { it.readInt() != 0 }

    fun moveTask(taskId: Int, targetDisplayId: Int): Result<Pair<Boolean, String>> =
        call(VScreenDisplayService.MOVE_TASK, {
            it.writeInt(taskId)
            it.writeInt(targetDisplayId)
        }) { (it.readInt() != 0) to (it.readString() ?: "") }

    fun normalizeWindows(displayId: Int): Result<Pair<List<String>, List<String>>> =
        call(VScreenDisplayService.NORMALIZE_WINDOWS, { it.writeInt(displayId) }) { r ->
            val done = List(r.readInt()) { r.readString().orEmpty() }
            val failed = List(r.readInt()) {
                val id = r.readInt()
                val comp = r.readString().orEmpty()
                val why = r.readString().orEmpty()
                "task $id ($comp): $why"
            }
            done to failed
        }

    fun hideIme(displayId: Int): Result<Boolean> =
        call(VScreenDisplayService.HIDE_IME, { it.writeInt(displayId) }) { it.readInt() != 0 }

    fun restoreMainFocus(fromDisplayId: Int, mainTaskId: Int): Result<Boolean> =
        call(VScreenDisplayService.RESTORE_MAIN_FOCUS, {
            it.writeInt(fromDisplayId)
            it.writeInt(mainTaskId)
        }) { it.readInt() != 0 }

    fun wakeDisplay(displayId: Int): Boolean =
        call(VScreenDisplayService.WAKE_DISPLAY, { it.writeInt(displayId) }) { it.readString() == null }.getOrDefault(false)

    fun keepDisplayAwake(displayId: Int): Boolean =
        call(VScreenDisplayService.KEEP_DISPLAY_AWAKE, { it.writeInt(displayId) }) { it.readString() == null }.getOrDefault(false)

    fun clipPut(text: String): Result<Boolean> =
        call(VScreenDisplayService.CLIP, {
            it.writeInt(0)
            it.writeString(text)
            it.writeString("neuron-vscreen")
        }) { it.readInt() != 0 }

    fun clipRestore(): Result<String> =
        call(VScreenDisplayService.CLIP, { it.writeInt(1) }) { it.readString().orEmpty() }

    fun muteAudio(pkg: String): Result<Int> =
        call(VScreenDisplayService.SOUND, {
            it.writeInt(0)
            it.writeString(pkg)
        }) { it.readInt() }

    fun unmuteAudio(pkg: String): Result<Unit> =
        call(VScreenDisplayService.SOUND, {
            it.writeInt(1)
            it.writeString(pkg)
        }) { Unit }

    fun unmuteAllAudio() {
        if (isConnected()) call(VScreenDisplayService.SOUND, { it.writeInt(3) }) {}
    }

    fun exec(argv: Array<String>, timeoutMs: Long = 10_000L): Triple<Int, String, String> {
        val b = liveBinder?.takeIf { it.isBinderAlive }
            ?: return Triple(126, "", "Virtual Screen service not connected")
        val outPipe = ParcelFileDescriptor.createPipe()
        val errPipe = ParcelFileDescriptor.createPipe()
        val outReader = VScreenPipeText(ParcelFileDescriptor.AutoCloseInputStream(outPipe[0]), "neuron-pipe-out")
        val errReader = VScreenPipeText(ParcelFileDescriptor.AutoCloseInputStream(errPipe[0]), "neuron-pipe-err")
        var errMsg = ""
        val code = try {
            calls.run("exec-${argv.firstOrNull()}", timeoutMs + 2_000L, VScreenServiceCalls.Lane.WORK, null) {
                val data = Parcel.obtain()
                val reply = Parcel.obtain()
                try {
                    data.writeInterfaceToken(VScreenDisplayService.DESCRIPTOR)
                    data.writeStringArray(argv)
                    data.writeStringArray(null)
                    data.writeString(null)
                    data.writeLong(timeoutMs)
                    outPipe[1].writeToParcel(data, 0)
                    errPipe[1].writeToParcel(data, 0)
                    if (!b.transact(VScreenDisplayService.EXEC, data, reply, 0)) {
                        return@run 1
                    }
                    if (reply.readInt() != 0) {
                        errMsg = reply.readString().orEmpty()
                        return@run 1
                    }
                    reply.readInt()
                } finally {
                    data.recycle()
                    reply.recycle()
                }
            }
        } catch (t: Throwable) {
            errMsg = t.message.orEmpty()
            1
        } finally {
            runCatching { outPipe[1].close() }
            runCatching { errPipe[1].close() }
        }
        val (outText, _) = outReader.text(2_500L)
        val (errText, _) = errReader.text(2_500L)
        return Triple(code, outText, listOf(errText, errMsg).filter { it.isNotBlank() }.joinToString("\n"))
    }

    fun shutdown() {
        val b = liveBinder
        liveBinder = null
        daemonUid = null
        daemonPath = "disconnected"
        if (b != null && b.isBinderAlive) {
            runCatching {
                val d = Parcel.obtain()
                val r = Parcel.obtain()
                try {
                    b.transact(VScreenDisplayService.DESTROY_CODE, d, r, 0)
                } finally {
                    d.recycle()
                    r.recycle()
                }
            }
        }
        shizukuConn?.let { prev ->
            runCatching { Shizuku.unbindUserService(shizukuUserArgs, prev, true) }
        }
        shizukuConn = null
    }

    companion object {
        internal fun formatShellLaunchError(mode: DeviceControlMode, exitCode: Int, output: String): String {
            return when {
                mode == DeviceControlMode.ADB && output.contains("__ADB_MISSING__") ->
                    "ADB binary is not installed in Termux. Install ADB in Setup, or switch to Shizuku / Root."
                else -> "Could not launch ${mode.label} Virtual Screen daemon (exit=$exitCode)."
            }
        }

        private fun shellQuote(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"
    }
}
