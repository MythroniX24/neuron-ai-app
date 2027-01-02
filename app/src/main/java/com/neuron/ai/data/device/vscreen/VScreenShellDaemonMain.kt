/*
 * Neuron AI — Standalone Privileged Virtual Screen Daemon & Binder Link
 *
 * Reused & adapted from Agent-VScreen RootMain.kt & RootLink.kt
 * (https://github.com/kilolonion/agent-vscreen)
 * Copyright (c) 2026 kilolonion — Licensed under the MIT License.
 */
package com.neuron.ai.data.device.vscreen

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.Process
import androidx.annotation.Keep
import com.neuron.ai.BuildConfig
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Standalone entry point for ADB Wireless (`adb shell`) and Root (`su`) modes:
 *   `CLASSPATH=<apk> app_process /system/bin com.neuron.ai.data.device.vscreen.VScreenShellDaemonMain <pkg> <version> <apk> <user> <requestId>`
 *
 * Runs [VScreenDisplayService] inside the privileged shell/root process, hands its
 * live [IBinder] to Neuron via [NeuronVScreenLinkProvider], and enters [Looper.loop].
 */
@Keep
class VScreenShellDaemonMain {
    companion object {
        const val METHOD_BINDER = "binder"
        const val KEY_BINDER = "binder"
        const val KEY_UID = "uid"
        const val KEY_PROTOCOL = "protocol"
        const val KEY_REQUEST = "request"
        const val KEY_ACCEPTED = "accepted"
        const val PID_FILE = "/data/local/tmp/neuron-vscreen-daemon.pid"

        fun isRootOrShell(uid: Int): Boolean {
            val appId = uid % 100_000
            return appId == 0 || appId == 2000
        }

        @JvmStatic
        fun main(args: Array<String>) {
            val pkg = args.getOrNull(0) ?: BuildConfig.APPLICATION_ID
            val version = args.getOrNull(1) ?: BuildConfig.VERSION_CODE.toString()
            val apk = args.getOrNull(2).orEmpty()
            val user = args.getOrNull(3)?.toIntOrNull() ?: 0
            val request = args.getOrNull(4).orEmpty()

            runCatching {
                if (Looper.getMainLooper() == null) Looper.prepareMainLooper()
            }
            val ctx = runCatching { systemContext() }.getOrNull()
            val service = (if (ctx != null) VScreenDisplayService(ctx) else VScreenDisplayService()).apply {
                targetUserId = user
                ownSourceDirHint = apk.takeIf { it.isNotBlank() }
            }

            runCatching {
                File(PID_FILE).writeText("${Process.myPid()} $version ${Process.myUid()}")
            }

            val delivered = deliverBinder(pkg, user, service, request)
            if (!delivered) {
                System.err.println("neuron-vscreen-daemon: binder delivery failed for pkg=$pkg req=$request")
                exitProcess(1)
            }

            Runtime.getRuntime().addShutdownHook(Thread {
                runCatching { File(PID_FILE).delete() }
            })
            Looper.loop()
        }

        private fun deliverBinder(pkg: String, user: Int, service: IBinder, request: String): Boolean {
            val am = activityManager()
            val authority = "$pkg.vscreen.link"
            val token = Binder()
            val get = am.javaClass.methods.first { it.name == "getContentProviderExternal" }
            val holder = when (get.parameterTypes.size) {
                4 -> get.invoke(am, authority, user, token, "neuron-vscreen")
                else -> get.invoke(am, authority, user, token)
            } ?: return false
            return try {
                val provider = holder.javaClass.getField("provider").get(holder) ?: return false
                val extras = Bundle().apply {
                    putBinder(KEY_BINDER, service)
                    putInt(KEY_UID, Process.myUid())
                    putInt(KEY_PROTOCOL, VScreenDisplayService.PROTOCOL)
                    if (request.isNotBlank()) putString(KEY_REQUEST, request)
                }
                val call = provider.javaClass.methods.filter { it.name == "call" }
                    .firstNotNullOfOrNull { m -> callArgs(m.parameterTypes, authority, extras)?.let { m to it } }
                    ?: return false
                val reply = call.first.invoke(provider, *call.second) as? Bundle
                reply?.getBoolean(KEY_ACCEPTED, false) == true
            } catch (_: Throwable) {
                false
            } finally {
                runCatching {
                    val rm = am.javaClass.methods.firstOrNull { it.name == "removeContentProviderExternalAsUser" }
                    if (rm != null) rm.invoke(am, authority, token, user)
                    else am.javaClass.methods.first { it.name == "removeContentProviderExternal" }.invoke(am, authority, token)
                }
            }
        }

        internal fun callArgs(types: Array<Class<*>>, authority: String, extras: Bundle): Array<Any?>? {
            val uid = Process.myUid()
            val caller = if (uid == 0) "root" else "com.android.shell"
            val s = String::class.java
            val b = Bundle::class.java
            if (types.size >= 5 && types[0].name == "android.content.AttributionSource") {
                val bundleIdx = types.indexOfFirst { it == b }
                if (bundleIdx == 4 && types[1] == s && types[2] == s && types[3] == s) {
                    return Array(types.size) { i ->
                        when (i) {
                            0 -> attribution(if (uid == 0) null else caller)
                            1 -> authority
                            2 -> METHOD_BINDER
                            3 -> null
                            4 -> extras
                            else -> defaultArg(types[i])
                        }
                    }
                }
                if (bundleIdx == 5 && types[1] == s && types[2] == s && types[3] == s && types[4] == s) {
                    return Array(types.size) { i ->
                        when (i) {
                            0 -> attribution(if (uid == 0) null else caller)
                            1 -> null
                            2 -> authority
                            3 -> METHOD_BINDER
                            4 -> null
                            5 -> extras
                            else -> defaultArg(types[i])
                        }
                    }
                }
            }
            return when {
                types.size == 6 && types.take(5).all { it == s } && types[5] == b ->
                    arrayOf(caller, null, authority, METHOD_BINDER, null, extras)
                types.size == 5 && types.take(4).all { it == s } && types[4] == b ->
                    arrayOf(caller, authority, METHOD_BINDER, null, extras)
                else -> null
            }
        }

        private fun defaultArg(t: Class<*>): Any? = when (t) {
            Boolean::class.javaPrimitiveType -> false
            Int::class.javaPrimitiveType -> 0
            Long::class.javaPrimitiveType -> 0L
            else -> null
        }

        private fun attribution(pkg: String?): Any {
            val b = Class.forName("android.content.AttributionSource\$Builder")
                .getConstructor(Int::class.javaPrimitiveType).newInstance(Process.myUid())
            if (pkg != null) {
                b.javaClass.getMethod("setPackageName", String::class.java).invoke(b, pkg)
            }
            return b.javaClass.getMethod("build").invoke(b)!!
        }

        private fun activityManager(): Any {
            val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
                .invoke(null, "activity") as IBinder
            return Class.forName("android.app.IActivityManager\$Stub").getMethod("asInterface", IBinder::class.java)
                .invoke(null, binder)!!
        }

        private fun systemContext(): Context {
            val at = Class.forName("android.app.ActivityThread")
            val current = runCatching { at.getMethod("currentActivityThread").invoke(null) }.getOrNull()
                ?: at.getMethod("systemMain").invoke(null)
            return at.getMethod("getSystemContext").invoke(current) as Context
        }
    }
}

/**
 * Receives privileged [VScreenDisplayService] Binders pushed by ADB (`uid=2000`)
 * or Root (`uid=0`) daemon processes. Strictly validates calling UID before accepting.
 */
@Keep
class NeuronVScreenLinkProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        if (method != VScreenShellDaemonMain.METHOD_BINDER || extras == null) {
            return Bundle().apply { putBoolean(VScreenShellDaemonMain.KEY_ACCEPTED, false) }
        }
        val callingUid = Binder.getCallingUid()
        if (!VScreenShellDaemonMain.isRootOrShell(callingUid)) {
            return Bundle().apply { putBoolean(VScreenShellDaemonMain.KEY_ACCEPTED, false) }
        }
        val binder = extras.getBinder(VScreenShellDaemonMain.KEY_BINDER)
        val uid = extras.getInt(VScreenShellDaemonMain.KEY_UID, -1)
        val protocol = extras.getInt(VScreenShellDaemonMain.KEY_PROTOCOL, -1)
        val request = extras.getString(VScreenShellDaemonMain.KEY_REQUEST).orEmpty()

        val accepted = binder != null &&
            binder.isBinderAlive &&
            protocol == VScreenDisplayService.PROTOCOL &&
            VScreenShellDaemonMain.isRootOrShell(uid) &&
            PendingHandshake.offer(request, binder, uid)

        return Bundle().apply {
            putBoolean(VScreenShellDaemonMain.KEY_ACCEPTED, accepted)
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    internal object PendingHandshake {
        private val lock = Any()
        private var pendingRequest: String = ""
        private var latch: CountDownLatch? = null
        @Volatile
        private var receivedBinder: IBinder? = null
        @Volatile
        private var receivedUid: Int = -1
        @Volatile
        var latestBinder: IBinder? = null
            private set

        fun prepare(requestId: String): CountDownLatch = synchronized(lock) {
            pendingRequest = requestId
            receivedBinder = null
            receivedUid = -1
            CountDownLatch(1).also { latch = it }
        }

        fun offer(requestId: String, binder: IBinder, uid: Int): Boolean = synchronized(lock) {
            latestBinder = binder
            if (pendingRequest.isNotEmpty() && requestId != pendingRequest) {
                return@synchronized false
            }
            receivedBinder = binder
            receivedUid = uid
            latch?.countDown()
            true
        }

        fun await(waitLatch: CountDownLatch, timeoutMs: Long): Pair<IBinder, Int>? {
            val ok = waitLatch.await(timeoutMs, TimeUnit.MILLISECONDS)
            if (!ok) return null
            val b = receivedBinder ?: return null
            return if (b.isBinderAlive) b to receivedUid else null
        }
    }
}
