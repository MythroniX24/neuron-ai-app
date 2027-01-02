/*
 * Neuron AI — Virtual Display Surface Pump, Rotation & Preview Manager
 *
 * Reused & adapted from Agent-VScreen VScreenDisplay.kt
 * (https://github.com/kilolonion/agent-vscreen)
 * Copyright (c) 2026 kilolonion — Licensed under the MIT License.
 */
package com.neuron.ai.data.device.vscreen

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Display
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

internal class VScreenCaptureThrottle {
    private val askedAt = AtomicLong(NONE)
    private var lastStartMs: Long? = null

    fun request(now: Long = 0L) {
        askedAt.accumulateAndGet(now) { a, b -> maxOf(a, b) }
    }

    fun isUrgent(): Boolean = askedAt.get() != NONE

    fun delayMs(now: Long, intervalMs: Long): Long = when {
        isUrgent() -> 0L
        else -> lastStartMs?.let { (intervalMs - (now - it)).coerceAtLeast(0L) } ?: 0L
    }

    fun onConvert(now: Long, capturedAt: Long = now) {
        lastStartMs = now
        while (true) {
            val a = askedAt.get()
            if (a == NONE || capturedAt < a || askedAt.compareAndSet(a, NONE)) return
        }
    }

    private companion object {
        const val NONE = -1L
    }
}

/**
 * Owns one active Android Virtual Display + permanent [ImageReader] frame pump.
 * Keeps draining SurfaceFlinger buffers on a dedicated [HandlerThread] so WMS never
 * pauses/sleeps the display or drops input, computes upright rotation matrices,
 * feeds zero-allocation scaled bitmaps to Compose UI preview, and serves fresh bitmaps
 * and event-driven frame notifications to the AI automation engine.
 */
class VScreenDisplay internal constructor(
    val displayId: Int,
    val physWidth: Int,
    val physHeight: Int,
    val dpi: Int,
    val generation: Long,
    val isPublic: Boolean,
    private val virtualDisplay: VirtualDisplay?,
    @Volatile private var reader: ImageReader,
    @Volatile private var thread: HandlerThread,
    val shellOwned: Boolean = false,
    val trusted: Boolean = false,
    val flags: Int = 0
) {
    @Volatile
    var rotation: Int = 0
        private set

    @Volatile
    var turnOverride: Int? = null

    @Volatile
    var onGeometryChanged: (() -> Unit)? = null

    val bufferTurn: Int
        get() {
            turnOverride?.let { return ((it % 360) + 360) % 360 }
            return when (rotation) {
                1 -> 270
                2 -> 180
                3 -> 90
                else -> 0
            }
        }

    val width: Int get() = if (bufferTurn % 180 != 0) physHeight else physWidth
    val height: Int get() = if (bufferTurn % 180 != 0) physWidth else physHeight

    @Volatile
    var inputWidth: Int = 0
        private set

    @Volatile
    var inputHeight: Int = 0
        private set

    fun setRotation(r: Int, lw: Int = 0, lh: Int = 0) {
        val n = ((r % 4) + 4) % 4
        val nw = if (lw > 0) lw else if (n % 2 == 1) physHeight else physWidth
        val nh = if (lh > 0) lh else if (n % 2 == 1) physWidth else physHeight
        if (n == rotation && nw == inputWidth && nh == inputHeight) return
        val oldW = width
        val oldR = rotation
        rotation = n
        inputWidth = nw
        inputHeight = nh
        if (n != oldR) requestFreshFrame()
        if (width != oldW || n != oldR) onGeometryChanged?.invoke()
    }

    fun toInput(x: Float, y: Float): Pair<Float, Float> {
        val iw = inputWidth.takeIf { it > 0 } ?: width
        val ih = inputHeight.takeIf { it > 0 } ?: height
        val fw = width
        val fh = height
        if (iw == fw && ih == fh) return x to y
        val s = minOf(fw.toFloat() / iw, fh.toFloat() / ih)
        val ox = (fw - iw * s) / 2f
        val oy = (fh - ih * s) / 2f
        return ((x - ox) / s).coerceIn(0f, iw - 1f) to ((y - oy) / s).coerceIn(0f, ih - 1f)
    }

    fun toFrame(r: Rect): Rect {
        val iw = inputWidth.takeIf { it > 0 } ?: width
        val ih = inputHeight.takeIf { it > 0 } ?: height
        val fw = width
        val fh = height
        if (iw == fw && ih == fh) return r
        val s = minOf(fw.toFloat() / iw, fh.toFloat() / ih)
        val ox = (fw - iw * s) / 2f
        val oy = (fh - ih * s) / 2f
        return Rect(
            (r.left * s + ox).toInt(),
            (r.top * s + oy).toInt(),
            (r.right * s + ox).toInt(),
            (r.bottom * s + oy).toInt()
        )
    }

    private var listener: DisplayManager.DisplayListener? = null
    private var watchContext: Context? = null

    fun watchRotation(context: Context): Boolean {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return false
        val disp = runCatching { dm.getDisplay(displayId) }.getOrNull() ?: return false
        applyDisplay(disp)
        if (listener == null) {
            val l = object : DisplayManager.DisplayListener {
                override fun onDisplayAdded(id: Int) {}
                override fun onDisplayRemoved(id: Int) {}
                override fun onDisplayChanged(id: Int) {
                    if (id == displayId) runCatching { dm.getDisplay(id) }.getOrNull()?.let { applyDisplay(it) }
                }
            }
            listener = l
            runCatching { dm.registerDisplayListener(l, pumpHandler ?: Handler(thread.looper)) }
            watchContext = context.applicationContext
        }
        return true
    }

    private fun applyDisplay(disp: Display) {
        val pt = Point()
        @Suppress("DEPRECATION")
        runCatching { disp.getRealSize(pt) }
        setRotation(disp.rotation, pt.x, pt.y)
    }

    private data class FrameRecord(
        val bitmap: Bitmap,
        val version: Long,
        val capturedAtMs: Long,
        val turn: Int
    )

    @Volatile
    private var latestRecord: FrameRecord? = null

    private val latestRaw: Bitmap? get() = latestRecord?.bitmap

    private val latest: Bitmap?
        get() {
            val rec = latestRecord ?: return null
            val want = bufferTurn
            if (want == rec.turn) return rec.bitmap
            synchronized(frameLock) {
                if (released) return null
                val cur = latestRecord ?: return null
                if (want == cur.turn) return cur.bitmap
                val m = Matrix().apply { postRotate(((want - cur.turn + 360) % 360).toFloat()) }
                val t = runCatching {
                    Bitmap.createBitmap(cur.bitmap, 0, 0, cur.bitmap.width, cur.bitmap.height, m, false)
                }.getOrNull() ?: return cur.bitmap
                val nextVer = _frameVersion.value + 1
                latestRecord = cur.copy(bitmap = t, version = nextVer, turn = want)
                _frameVersion.value = nextVer
                return t
            }
        }

    private val throttle = VScreenCaptureThrottle()

    val latestCaptureAtMs: Long get() = latestRecord?.capturedAtMs ?: -1L

    @Volatile
    var released = false
        private set

    private val _frameVersion = MutableStateFlow(0L)
    val frameVersion: StateFlow<Long> = _frameVersion.asStateFlow()

    @Volatile
    var minFrameIntervalMs: Long = DEFAULT_FRAME_INTERVAL_MS

    @Volatile
    var boostUntilMs: Long = 0L

    fun boost(ms: Long) {
        boostUntilMs = maxOf(boostUntilMs, SystemClock.elapsedRealtime() + ms)
    }

    private val frameInterval: Long
        get() = if (SystemClock.elapsedRealtime() < boostUntilMs) BOOST_FRAME_INTERVAL_MS else minFrameIntervalMs

    @Volatile
    var lastFrameAtMs: Long = 0L
        private set

    fun drewSince(monoMs: Long): Boolean = lastFrameAtMs > monoMs

    // FPS tracking window
    private val frameTimestamps = ArrayDeque<Long>()

    @Volatile
    var measuredFps: Float = 0f
        private set

    private fun recordFpsSample(now: Long) {
        synchronized(frameTimestamps) {
            frameTimestamps.addLast(now)
            while (frameTimestamps.isNotEmpty() && now - frameTimestamps.first() > 1_200L) {
                frameTimestamps.removeFirst()
            }
            if (frameTimestamps.size >= 2) {
                val span = (frameTimestamps.last() - frameTimestamps.first()).coerceAtLeast(1L)
                measuredFps = ((frameTimestamps.size - 1) * 1000f) / span
            } else {
                measuredFps = 0f
            }
        }
    }

    private var pending: Image? = null
    private var pendingGen: Long = -1L
    @Volatile
    private var pumpHandler: Handler? = null
    private val pumpLock = Any()
    @Volatile
    private var heldAtMs = -1L
    private var pendingWasPreviewed = false

    @Volatile
    private var activeReaderGen: Long = 1L
    @Volatile
    private var swapCandidateGen: Long = -1L
    private var nextReaderGen: Long = 1L
    private val swapInFlight = AtomicBoolean(false)

    @Volatile
    var latestAllZero: Boolean = false
        private set
    @Volatile
    private var suppressedSinceVersion: Long = -1L

    private val frameLock = Any()
    private val frameSignal = Object()

    // Preview ring buffers
    @Volatile
    var previewIntervalMs: Long = 33L
        private set
    @Volatile
    private var previewLongSide = 720
    private val previewRing = arrayOfNulls<Bitmap>(3)
    private var previewAt = 0
    @Volatile
    private var previewBitmap: Bitmap? = null
    @Volatile
    private var lastPreviewMs = 0L
    private var scratch: Bitmap? = null
    private val previewPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val _previewVersion = MutableStateFlow(0L)
    val previewVersion: StateFlow<Long> = _previewVersion.asStateFlow()
    private val viewers = mutableMapOf<Any, Pair<Long, Int>>()

    private val flushPending = Runnable {
        val p = pending ?: return@Runnable
        val pGen = pendingGen
        val at = heldAtMs
        pending = null
        pendingGen = -1L
        var handed = false
        try {
            if (pGen != activeReaderGen && pGen != swapCandidateGen) {
                runCatching { p.close() }
                handed = true
                return@Runnable
            }
            val copiedScratch = if (previewIntervalMs != Long.MAX_VALUE && !pendingWasPreviewed) drawPreview(p) else null
            pendingWasPreviewed = false
            handed = true
            convert(p, at, preCopied = copiedScratch)
        } catch (_: Throwable) {
            if (!handed) runCatching { p.close() }
        } finally {
            heldAtMs = -1L
            synchronized(frameSignal) { frameSignal.notifyAll() }
        }
    }

    private fun startPump() {
        synchronized(pumpLock) {
            attachPumpListenerLocked()
        }
    }

    fun ensurePumpAlive(): Boolean {
        if (released) return false
        if (thread.isAlive && thread.looper != null) return true
        return synchronized(pumpLock) {
            if (released) return@synchronized false
            if (thread.isAlive && thread.looper != null) return@synchronized true
            runCatching {
                val next = HandlerThread("neuron-vscreen-frames").apply { start() }
                thread = next
                attachPumpListenerLocked()
                listener?.let { l ->
                    val dm = watchContext?.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
                    if (dm != null) {
                        runCatching { dm.unregisterDisplayListener(l) }
                        runCatching { dm.registerDisplayListener(l, pumpHandler) }
                    }
                }
                true
            }.getOrDefault(false)
        }
    }

    private fun hold(img: Image, at: Long, previewed: Boolean, gen: Long) {
        pending?.let { old -> runCatching { old.close() } }
        pending = img
        pendingGen = gen
        pendingWasPreviewed = previewed
        heldAtMs = at
    }

    private fun dropHeld(onlyGen: Long? = null) {
        if (onlyGen != null && pendingGen != onlyGen) return
        pending?.let { old -> runCatching { old.close() } }
        pending = null
        pendingGen = -1L
        pendingWasPreviewed = false
        heldAtMs = -1L
    }

    private fun attachPumpListenerLocked(
        target: ImageReader = reader,
        gen: Long = activeReaderGen,
        reuseHandler: Boolean = false
    ) {
        val h = (if (reuseHandler) pumpHandler else null) ?: Handler(thread.looper).also { pumpHandler = it }
        target.setOnImageAvailableListener({ r ->
            try {
                val img = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                if (released || (gen != activeReaderGen && gen != swapCandidateGen)) {
                    img.close()
                    return@setOnImageAvailableListener
                }
                val now = SystemClock.elapsedRealtime()
                lastFrameAtMs = now
                recordFpsSample(now)

                val plane0 = img.planes[0]
                val rawAllZero = runCatching {
                    isAllZeroRgba(plane0.buffer, img.width, img.height, plane0.rowStride, plane0.pixelStride)
                }.getOrDefault(false)
                if (rawAllZero) {
                    val curVer = _frameVersion.value
                    synchronized(frameLock) {
                        latestAllZero = true
                        suppressedSinceVersion = curVer
                    }
                    h.removeCallbacks(flushPending)
                    dropHeld()
                    runCatching { img.close() }
                    synchronized(frameSignal) { frameSignal.notifyAll() }
                    return@setOnImageAvailableListener
                }

                val previewBefore = _previewVersion.value
                val copiedScratch = if (now - lastPreviewMs >= previewIntervalMs) drawPreview(img) else null
                val previewed = _previewVersion.value != previewBefore
                val wait = throttle.delayMs(now, frameInterval)
                if (wait > 0 && latestRaw != null && !latestAllZero) {
                    hold(img, now, previewed, gen)
                    h.removeCallbacks(flushPending)
                    h.postDelayed(flushPending, if (throttle.isUrgent()) 0L else wait)
                    return@setOnImageAvailableListener
                }
                h.removeCallbacks(flushPending)
                dropHeld()
                convert(img, now, preCopied = copiedScratch)
            } catch (_: Throwable) {
                // Keep listener resilient against transient buffer lifecycle errors
            }
        }, h)
    }

    private fun copyToScratch(img: Image): Bitmap {
        val plane = img.planes[0]
        val rowPx = plane.rowStride / plane.pixelStride
        var sc = scratch
        if (sc == null || sc.width < rowPx || sc.height < img.height) {
            sc?.recycle()
            sc = Bitmap.createBitmap(rowPx, img.height, Bitmap.Config.ARGB_8888)
            scratch = sc
        }
        val buf = plane.buffer
        buf.rewind()
        sc!!.copyPixelsFromBuffer(buf)
        return sc
    }

    private fun convert(img: Image, capturedAt: Long, preCopied: Bitmap? = null) {
        try {
            if (released) return
            throttle.onConvert(SystemClock.elapsedRealtime(), capturedAt)
            val plane = img.planes[0]
            val allZero = runCatching {
                isAllZeroRgba(plane.buffer, img.width, img.height, plane.rowStride, plane.pixelStride)
            }.getOrDefault(false)
            val rowPx = plane.rowStride / plane.pixelStride
            val turn = bufferTurn
            val usedPreCopied = preCopied != null && !preCopied.isRecycled
            val exact: Bitmap = if (rowPx == img.width && turn == 0 && !usedPreCopied) {
                Bitmap.createBitmap(img.width, img.height, Bitmap.Config.ARGB_8888).also {
                    val buf = plane.buffer
                    buf.rewind()
                    it.copyPixelsFromBuffer(buf)
                }
            } else {
                val src = if (usedPreCopied) preCopied!! else copyToScratch(img)
                if (turn == 0) {
                    Bitmap.createBitmap(src, 0, 0, img.width, img.height)
                } else {
                    val m = Matrix().apply { postRotate(turn.toFloat()) }
                    Bitmap.createBitmap(src, 0, 0, img.width, img.height, m, false)
                }
            }
            synchronized(frameLock) {
                if (released) return
                val newVer = _frameVersion.value + 1
                latestRecord = FrameRecord(exact, newVer, capturedAt, turn)
                latestAllZero = allZero
                if (allZero) suppressedSinceVersion = newVer
                _frameVersion.value = newVer
            }
            synchronized(frameSignal) { frameSignal.notifyAll() }
        } finally {
            runCatching { img.close() }
        }
    }

    private fun drawPreview(img: Image): Bitmap? {
        return try {
            if (released) return null
            val sc = copyToScratch(img)
            paintPreview(sc, img.width, img.height, bufferTurn)
            sc
        } catch (_: Throwable) {
            null
        }
    }

    private fun paintPreview(src: Bitmap, sw: Int, sh: Int, turn: Int) {
        val want = previewLongSide
        if (want <= 0 || sw <= 0 || sh <= 0 || src.isRecycled) return
        val k = minOf(1f, want.toFloat() / maxOf(sw, sh))
        val turned = turn % 180 != 0
        val ow = ((if (turned) sh else sw) * k).toInt().coerceAtLeast(2)
        val oh = ((if (turned) sw else sh) * k).toInt().coerceAtLeast(2)
        previewAt = (previewAt + 1) % previewRing.size
        var b = previewRing[previewAt]
        if (b == null || b.width != ow || b.height != oh) {
            b = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888).also { it.setHasAlpha(false) }
            previewRing[previewAt] = b
        }
        val m = Matrix().apply {
            setScale(ow.toFloat() / (if (turned) sh else sw), oh.toFloat() / (if (turned) sw else sh))
        }
        if (turn != 0) {
            m.setScale(k, k)
            m.postRotate(turn.toFloat())
            val r = RectF(0f, 0f, sw.toFloat(), sh.toFloat())
            m.mapRect(r)
            m.postTranslate(-r.left, -r.top)
        }
        val c = Canvas(b!!)
        c.drawColor(Color.WHITE)
        c.concat(m)
        val box = Rect(0, 0, sw, sh)
        c.drawBitmap(src, box, box, previewPaint)
        previewBitmap = b
        lastPreviewMs = SystemClock.elapsedRealtime()
        _previewVersion.value = _previewVersion.value + 1
    }

    @Synchronized
    fun setPreview(viewer: Any, intervalMs: Long, longSidePx: Int) {
        if (released) return
        val req = intervalMs to longSidePx
        if (viewers.put(viewer, req) != req) updatePreview()
    }

    @Synchronized
    fun clearPreview(viewer: Any) {
        if (viewers.remove(viewer) != null) updatePreview()
    }

    private fun updatePreview() {
        val longSidePx = viewers.values.maxOfOrNull { it.second } ?: 720
        val intervalMs = viewers.values.minOfOrNull { it.first } ?: 100L
        previewLongSide = longSidePx
        previewIntervalMs = intervalMs.coerceAtLeast(16L)
        pumpHandler?.post {
            if (!released && previewLongSide > 0) {
                latest?.let { paintPreview(it, it.width, it.height, 0) }
            }
        }
    }

    fun previewFrame(): Bitmap? = previewBitmap

    fun requestFreshFrame() {
        ensurePumpAlive()
        throttle.request(SystemClock.elapsedRealtime())
        pumpHandler?.post(flushPending)
    }

    val version: Long get() = _frameVersion.value

    fun latestFrame(): Bitmap? = latest

    fun latestWithVersion(): Pair<Bitmap, Long>? {
        val b = latest ?: return null
        return synchronized(frameLock) {
            val rec = latestRecord ?: return@synchronized (b to _frameVersion.value)
            rec.bitmap to rec.version
        }
    }

    fun awaitNewFrame(afterVersion: Long, timeoutMs: Long, urgent: Boolean = true): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs.coerceAtLeast(1L)
        if (urgent && _frameVersion.value <= afterVersion) requestFreshFrame()
        synchronized(frameSignal) {
            while (!released && _frameVersion.value <= afterVersion) {
                val left = deadline - SystemClock.elapsedRealtime()
                if (left <= 0L) return false
                frameSignal.wait(left)
            }
        }
        return !released
    }

    fun awaitUsableFrame(timeoutMs: Long = 600L): Bitmap? {
        if (released) return null
        if (!latestAllZero && latestRecord != null) return latest
        requestFreshFrame()
        val deadline = SystemClock.elapsedRealtime() + timeoutMs.coerceAtLeast(1L)
        synchronized(frameSignal) {
            while (!released && (latestAllZero || latestRecord == null)) {
                val left = deadline - SystemClock.elapsedRealtime()
                if (left <= 0L) break
                frameSignal.wait(minOf(left, 25L))
            }
        }
        return if (!latestAllZero) latest else null
    }

    @Volatile
    var parked: Boolean = false
        private set

    private val surfaceLock = Any()

    fun park(remotePark: ((Int) -> Boolean)? = null): Boolean = synchronized(surfaceLock) {
        if (released || parked) return parked
        val ok = if (shellOwned) {
            remotePark?.invoke(displayId) == true
        } else {
            runCatching { virtualDisplay?.surface = null; virtualDisplay != null }.getOrDefault(false)
        }
        if (ok) parked = true
        ok
    }

    fun unpark(remoteSetSurface: ((Int, android.view.Surface) -> Boolean)? = null): Boolean = synchronized(surfaceLock) {
        if (released || !parked) {
            parked = false
            return true
        }
        val ok = if (shellOwned) {
            remoteSetSurface?.invoke(displayId, reader.surface) == true
        } else {
            runCatching { virtualDisplay?.surface = reader.surface; virtualDisplay != null }.getOrDefault(false)
        }
        if (ok) {
            parked = false
            boost(2_500L)
            requestFreshFrame()
        }
        ok
    }

    fun swapReaderSurface(remoteSetSurface: ((Int, android.view.Surface) -> Boolean)? = null): Boolean =
        synchronized(surfaceLock) {
            if (released || parked) return false
            if (!ensurePumpAlive()) return false
            val fresh = runCatching {
                ImageReader.newInstance(physWidth, physHeight, PixelFormat.RGBA_8888, 3)
            }.getOrNull() ?: return false
            val candGen: Long
            synchronized(pumpLock) {
                if (released) {
                    runCatching { fresh.close() }
                    return false
                }
                candGen = ++nextReaderGen
                swapCandidateGen = candGen
                attachPumpListenerLocked(fresh, gen = candGen, reuseHandler = true)
            }
            val ok = if (shellOwned) {
                remoteSetSurface?.invoke(displayId, fresh.surface) == true
            } else {
                runCatching {
                    val vd = virtualDisplay ?: return false
                    vd.surface = fresh.surface
                    true
                }.getOrDefault(false)
            }
            if (!ok) {
                swapCandidateGen = -1L
                runCatching { fresh.close() }
                return false
            }
            val old = reader
            val oldGen = activeReaderGen
            reader = fresh
            activeReaderGen = candGen
            swapCandidateGen = -1L
            runCatching { old.setOnImageAvailableListener(null, null) }
            pumpHandler?.post {
                dropHeld(onlyGen = oldGen)
                runCatching { old.close() }
            } ?: runCatching { old.close() }
            boost(2_500L)
            requestFreshFrame()
            true
        }

    fun release(remoteRelease: ((Int) -> Unit)? = null) {
        if (released) return
        released = true
        listener?.let { l ->
            val dm = watchContext?.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            runCatching { dm?.unregisterDisplayListener(l) }
        }
        listener = null
        synchronized(frameSignal) { frameSignal.notifyAll() }
        runCatching { reader.setOnImageAvailableListener(null, null) }
        pumpHandler?.post {
            dropHeld()
            runCatching { scratch?.recycle() }
            scratch = null
        }
        if (shellOwned) {
            thread(isDaemon = true, name = "neuron-vscreen-rel") {
                runCatching { remoteRelease?.invoke(displayId) }
            }
        } else {
            runCatching { virtualDisplay?.release() }
        }
        runCatching { reader.close() }
        runCatching { thread.quitSafely() }
    }

    companion object {
        const val DEFAULT_FRAME_INTERVAL_MS = 100L
        const val BOOST_FRAME_INTERVAL_MS = 32L
        private val genCounter = AtomicLong(0L)

        fun isAllZeroRgba(
            buf: ByteBuffer,
            width: Int,
            height: Int,
            rowStride: Int,
            pixelStride: Int
        ): Boolean {
            if (width <= 0 || height <= 0 || pixelStride < 4) return false
            val stepX = (width / 6).coerceAtLeast(1)
            val stepY = (height / 5).coerceAtLeast(1)
            var y = stepY / 2
            while (y < height) {
                val base = y * rowStride
                var x = stepX / 2
                while (x < width) {
                    val off = base + x * pixelStride
                    if (off + 3 < buf.limit()) {
                        if ((buf.get(off).toInt() or buf.get(off + 1).toInt() or
                                buf.get(off + 2).toInt() or buf.get(off + 3).toInt()) != 0
                        ) {
                            return false
                        }
                    }
                    x += stepX
                }
                y += stepY
            }
            return true
        }

        fun createWithShell(
            context: Context,
            width: Int,
            height: Int,
            dpi: Int,
            remoteCreate: (name: String, w: Int, h: Int, dpi: Int, surface: android.view.Surface) -> Result<Triple<Int, Int, List<String>>>
        ): Result<VScreenDisplay> {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
                ?: return Result.failure(IllegalStateException("DisplayManager unavailable"))
            val reader = runCatching { ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3) }
                .getOrElse { return Result.failure(IllegalStateException("ImageReader ${width}x$height failed: ${it.message}", it)) }
            val thread = HandlerThread("neuron-vscreen-frames").apply { start() }

            val remote = remoteCreate("neuron-vscreen", width, height, dpi, reader.surface)
            remote.onSuccess { (displayId, flags, _) ->
                val gen = genCounter.incrementAndGet()
                val d = VScreenDisplay(
                    displayId = displayId,
                    physWidth = width,
                    physHeight = height,
                    dpi = dpi,
                    generation = gen,
                    isPublic = true,
                    virtualDisplay = null,
                    reader = reader,
                    thread = thread,
                    shellOwned = true,
                    trusted = VScreenDisplayService.isTrusted(flags),
                    flags = flags
                )
                d.startPump()
                d.watchRotation(context)
                return Result.success(d)
            }

            // Fallback: app-owned display (useful on permissive ROMs or preview-only tests)
            val publicFlags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
            var isPublic = true
            val vd = runCatching {
                dm.createVirtualDisplay("neuron-vscreen", width, height, dpi, reader.surface, publicFlags, null, Handler(thread.looper))
            }.getOrNull() ?: runCatching {
                isPublic = false
                dm.createVirtualDisplay(
                    "neuron-vscreen",
                    width,
                    height,
                    dpi,
                    reader.surface,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
                    null,
                    Handler(thread.looper)
                )
            }.getOrNull()

            if (vd == null) {
                runCatching { reader.close() }
                runCatching { thread.quitSafely() }
                val remoteErr = remote.exceptionOrNull()?.message ?: "privileged service unavailable"
                return Result.failure(IllegalStateException("Virtual display creation failed ($remoteErr)"))
            }
            val gen = genCounter.incrementAndGet()
            val d = VScreenDisplay(
                displayId = vd.display.displayId,
                physWidth = width,
                physHeight = height,
                dpi = dpi,
                generation = gen,
                isPublic = isPublic,
                virtualDisplay = vd,
                reader = reader,
                thread = thread,
                shellOwned = false,
                trusted = false,
                flags = 0
            )
            d.startPump()
            d.watchRotation(context)
            return Result.success(d)
        }
    }
}
