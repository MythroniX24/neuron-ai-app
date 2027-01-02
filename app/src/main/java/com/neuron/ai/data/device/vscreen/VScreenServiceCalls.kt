/*
 * Neuron AI — Virtual Screen Binder Call Lanes & Pipe Reader
 *
 * Adapted from Agent-VScreen ServiceCalls.kt (https://github.com/kilolonion/agent-vscreen)
 * Copyright (c) 2026 kilolonion — Licensed under the MIT License.
 */
package com.neuron.ai.data.device.vscreen

import android.os.SystemClock
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Isolated deadline-guarded Binder IPC executor.
 * Prevents a slow/stalled IPC call on [Lane.WORK] from starving urgent control calls
 * like emergency pause/stop ([Lane.FENCE]), surface switches ([Lane.CONTROL]), or heartbeats ([Lane.BEAT]).
 */
internal class VScreenServiceCalls(
    private val now: () -> Long = { SystemClock.elapsedRealtime() }
) {
    enum class Lane(val threads: Int) {
        WORK(16),
        CONTROL(6),
        BEAT(1),
        FENCE(4)
    }

    class Busy(val forMs: Long) : Exception("busy (${forMs}ms)")
    class Late(what: String, val ms: Long) : TimeoutException("$what: no answer in ${ms}ms")

    private class Open(val target: Any, val began: Long, val deadline: Long)

    private val open = ConcurrentHashMap.newKeySet<Open>()
    private val places = Lane.entries.associateWith { Semaphore(it.threads) }
    private val pools = Lane.entries.associateWith { lane ->
        ThreadPoolExecutor(0, Int.MAX_VALUE, 30L, TimeUnit.SECONDS, SynchronousQueue()) { r ->
            Executors.defaultThreadFactory().newThread(r).apply {
                isDaemon = true
                name = "neuron-vscreen-${lane.name.lowercase()}"
            }
        }
    }

    fun hangs(target: Any): Long? {
        val t = now()
        return open.filter { it.target === target && t >= it.deadline }
            .minOfOrNull { it.began }
            ?.let { t - it }
    }

    fun <T> run(what: String, ms: Long, lane: Lane, target: Any?, block: (Long) -> T): T {
        if (ms <= 0L) throw Busy(0L)
        val t0 = now()
        if (lane == Lane.WORK && target != null) hangs(target)?.let { throw Busy(it) }
        val place = places.getValue(lane)
        if (!place.tryAcquire()) throw Busy(0L)
        val mine = target?.let { Open(it, t0, t0 + ms) }
        if (mine != null && lane == Lane.WORK) open += mine
        val f = try {
            pools.getValue(lane).submit<T> {
                try {
                    block(t0 + ms)
                } finally {
                    mine?.let(open::remove)
                    place.release()
                }
            }
        } catch (e: Throwable) {
            mine?.let(open::remove)
            place.release()
            throw e
        }
        return try {
            f.get(ms, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            throw Late(what, ms)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }
}

internal class VScreenPipeText(from: InputStream, name: String) {
    private val got = StringBuffer()

    @Volatile
    private var whole = false

    private val thread = Thread({
        runCatching {
            from.bufferedReader().use { r ->
                val buf = CharArray(8_192)
                while (true) {
                    val n = r.read(buf)
                    if (n < 0) break
                    got.append(buf, 0, n)
                }
            }
            whole = true
        }
    }, name).apply {
        isDaemon = true
        start()
    }

    fun text(ms: Long): Pair<String, Boolean> {
        thread.join(ms)
        return got.toString().trimEnd('\n') to whole
    }
}
