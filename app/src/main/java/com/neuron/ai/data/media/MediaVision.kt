package com.neuron.ai.data.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import com.neuron.ai.data.rag.OcrTextExtractor
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.util.Locale
import kotlin.coroutines.resume

/** One on-device ML Kit image label with a 0..100 confidence. */
data class LabelHit(
    val label: String,
    val confidencePercent: Int
)

/** One detected object with its top label and normalized bounding box (percentages). */
data class ObjectHit(
    val label: String,
    val confidencePercent: Int,
    val leftPercent: Int,
    val topPercent: Int,
    val widthPercent: Int,
    val heightPercent: Int
)

/** A quantized dominant color and its share of sampled pixels. */
data class ColorSwatch(
    val hex: String,
    val percent: Int
)

/** Real, on-device analysis of one decoded image/frame. */
data class VisionAnalysis(
    val width: Int,
    val height: Int,
    val labels: List<LabelHit> = emptyList(),
    val objects: List<ObjectHit> = emptyList(),
    val ocrText: String = "",
    val colors: List<ColorSwatch> = emptyList(),
    val brightnessPercent: Int? = null
)

/** Pure formatting shared by image.analyze and sampled video frames (unit tested). */
fun formatVisionLines(
    analysis: VisionAnalysis,
    includeOcr: Boolean = true,
    maxOcrChars: Int = 4_000
): List<String> = buildList {
    add("Dimensions: ${analysis.width}x${analysis.height}")
    if (analysis.colors.isNotEmpty()) {
        add(
            "Dominant colors: " + analysis.colors.joinToString(", ") {
                "${it.hex} (${it.percent}%)"
            }
        )
    }
    analysis.brightnessPercent?.let { add("Brightness: $it%") }
    if (analysis.labels.isEmpty()) {
        add("AI labels (ML Kit): none detected")
    } else {
        add(
            "AI labels (ML Kit): " + analysis.labels.take(12).joinToString(", ") {
                "${it.label} ${it.confidencePercent}%"
            }
        )
    }
    if (analysis.objects.isEmpty()) {
        add("Objects (ML Kit): none detected")
    } else {
        add("Objects (ML Kit): ${analysis.objects.size} detected")
        analysis.objects.take(12).forEach { obj ->
            add(
                "  - ${obj.label} ${obj.confidencePercent}% " +
                    "[x=${obj.leftPercent}% y=${obj.topPercent}% " +
                    "w=${obj.widthPercent}% h=${obj.heightPercent}%]"
            )
        }
    }
    if (includeOcr) {
        val text = analysis.ocrText.trim()
        if (text.isEmpty()) {
            add("Visible text (OCR): none detected")
        } else {
            val clipped = if (text.length > maxOcrChars) {
                text.take(maxOcrChars) + " …[OCR truncated]"
            } else {
                text
            }
            add("Visible text (OCR):\n$clipped")
        }
    }
}

/**
 * Resolves a local media path against the granted shared-storage root or the
 * app files directory. Relative paths may never escape their root; absolute
 * paths resolve directly (callers already hold FILESYSTEM_READ). Pure.
 */
fun resolveLocalMediaFile(
    raw: String,
    deviceRoot: File?,
    appFilesDir: File?
): File? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val withoutScheme = when {
        trimmed.startsWith("file://", ignoreCase = true) -> trimmed.substring(7)
        else -> trimmed
    }
    val roots = listOfNotNull(deviceRoot, appFilesDir)
        .mapNotNull { runCatching { it.canonicalFile }.getOrNull() }
    if (roots.isEmpty()) return null
    val direct = File(withoutScheme)
    val candidate = runCatching {
        if (direct.isAbsolute) {
            direct.canonicalFile
        } else {
            // Try relative paths under each allowed root in order.
            roots.asSequence()
                .mapNotNull { root -> runCatching { File(root, withoutScheme).canonicalFile }.getOrNull() }
                .firstOrNull { isInsideRoot(it, roots) && it.isFile }
        }
    }.getOrNull() ?: return null
    if (!isInsideRoot(candidate, roots)) return null
    return candidate.takeIf { it.isFile }
}

private fun isInsideRoot(candidate: File, roots: List<File>): Boolean =
    roots.any { root ->
        candidate.path == root.path ||
            candidate.path.startsWith(root.path + File.separator)
    }

/** Decoding helpers with strict bounds so huge images never OOM the process. */
object MediaDecode {
    data class Bounds(val width: Int, val height: Int, val mimeType: String?)

    fun bounds(bytes: ByteArray): Bounds? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) }
        val w = opts.outWidth
        val h = opts.outHeight
        if (w <= 0 || h <= 0) return null
        return Bounds(w, h, opts.outMimeType)
    }

    fun bounds(file: File): Bounds? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeFile(file.absolutePath, opts) }
        val w = opts.outWidth
        val h = opts.outHeight
        if (w <= 0 || h <= 0) return null
        return Bounds(w, h, opts.outMimeType)
    }

    private fun sampleSizeFor(width: Int, height: Int, maxDimension: Int): Int {
        var sample = 1
        while (width / sample > maxDimension || height / sample > maxDimension) {
            sample *= 2
        }
        return sample
    }

    fun decodeBounded(bytes: ByteArray, maxDimension: Int = 1_600): Bitmap? {
        val b = bounds(bytes) ?: return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSizeFor(b.width, b.height, maxDimension)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) }.getOrNull()
    }

    fun decodeBounded(file: File, maxDimension: Int = 1_600): Bitmap? {
        val b = bounds(file) ?: return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSizeFor(b.width, b.height, maxDimension)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return runCatching { BitmapFactory.decodeFile(file.absolutePath, opts) }.getOrNull()
    }

    /** Returns [bitmap] itself when already <= [maxDimension], else a scaled copy. */
    fun scaleForVision(bitmap: Bitmap, maxDimension: Int = 1_280): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= maxDimension) return bitmap
        val ratio = maxDimension.toFloat() / longest.toFloat()
        val w = (bitmap.width * ratio).toInt().coerceAtLeast(1)
        val h = (bitmap.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, w, h, true)
    }

    /** Top color swatches + average luminance from a coarse pixel grid. */
    fun sampleColors(bitmap: Bitmap, maxSwatches: Int = 5): Pair<List<ColorSwatch>, Int?> {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return emptyList<ColorSwatch>() to null
        val grid = 48
        data class Accum(val count: Int, val r: Long, val g: Long, val b: Long)
        val buckets = HashMap<Int, Accum>()
        var samples = 0
        var luminanceSum = 0L
        for (gy in 0 until grid) {
            val py = (((gy + 0.5) * h) / grid).toInt().coerceIn(0, h - 1)
            for (gx in 0 until grid) {
                val px = (((gx + 0.5) * w) / grid).toInt().coerceIn(0, w - 1)
                val color = runCatching { bitmap.getPixel(px, py) }.getOrDefault(0)
                val alpha = (color ushr 24) and 0xFF
                if (alpha < 32) continue
                val r = (color shr 16) and 0xFF
                val g = (color shr 8) and 0xFF
                val b = color and 0xFF
                samples++
                luminanceSum += (r * 299 + g * 587 + b * 114) / 1000
                val key = ((r shr 4) shl 8) or ((g shr 4) shl 4) or (b shr 4)
                val prev = buckets[key]
                buckets[key] = if (prev == null) {
                    Accum(1, r.toLong(), g.toLong(), b.toLong())
                } else {
                    Accum(prev.count + 1, prev.r + r, prev.g + g, prev.b + b)
                }
            }
        }
        if (samples == 0) return emptyList<ColorSwatch>() to null
        val swatches = buckets.values
            .sortedByDescending { it.count }
            .take(maxSwatches.coerceIn(1, 10))
            .map { acc ->
                val r = (acc.r / acc.count).toInt().coerceIn(0, 255)
                val g = (acc.g / acc.count).toInt().coerceIn(0, 255)
                val b = (acc.b / acc.count).toInt().coerceIn(0, 255)
                val rgb = (r shl 16) or (g shl 8) or b
                ColorSwatch(
                    hex = String.format(Locale.US, "#%06X", rgb and 0xFFFFFF),
                    percent = ((acc.count * 100.0) / samples).toInt().coerceIn(1, 100)
                )
            }
        val brightness = ((luminanceSum * 100.0) / samples).toInt().coerceIn(0, 100)
        return swatches to brightness
    }
}

/**
 * Shared on-device ML Kit vision engine (labels + objects + offline OCR +
 * palette). Used by image.analyze and by sampled frames in video.analyze.
 */
class MediaVision {
    private val labeler by lazy {
        ImageLabeling.getClient(ImageLabelerOptions.DEFAULT_OPTIONS)
    }
    private val objectDetector by lazy {
        ObjectDetection.getClient(
            ObjectDetectorOptions.Builder()
                .setDetectorMode(ObjectDetectorOptions.SINGLE_IMAGE_MODE)
                .enableMultipleObjects()
                .build()
        )
    }

    suspend fun analyzeBitmap(
        bitmap: Bitmap,
        includeOcr: Boolean = true,
        includeObjects: Boolean = true
    ): VisionAnalysis {
        val labels = runCatching { detectLabels(bitmap) }.getOrDefault(emptyList())
        val objects = if (includeObjects) {
            runCatching { detectObjects(bitmap) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val ocr = if (includeOcr) {
            runCatching { OcrTextExtractor.recognizeBitmap(bitmap).trim() }.getOrDefault("")
        } else {
            ""
        }
        val (colors, brightness) = runCatching { MediaDecode.sampleColors(bitmap) }
            .getOrDefault(emptyList<ColorSwatch>() to null)
        return VisionAnalysis(
            width = bitmap.width,
            height = bitmap.height,
            labels = labels,
            objects = objects,
            ocrText = ocr,
            colors = colors,
            brightnessPercent = brightness
        )
    }

    private suspend fun detectLabels(bitmap: Bitmap): List<LabelHit> =
        suspendCancellableCoroutine { cont ->
            val image = InputImage.fromBitmap(bitmap, 0)
            labeler.process(image)
                .addOnSuccessListener { labels ->
                    if (cont.isActive) {
                        cont.resume(
                            labels.map {
                                LabelHit(
                                    label = it.text,
                                    confidencePercent = (it.confidence * 100f).toInt().coerceIn(0, 100)
                                )
                            }.sortedByDescending { it.confidencePercent }
                        )
                    }
                }
                .addOnFailureListener {
                    if (cont.isActive) cont.resume(emptyList())
                }
        }

    private suspend fun detectObjects(bitmap: Bitmap): List<ObjectHit> =
        suspendCancellableCoroutine { cont ->
            val image = InputImage.fromBitmap(bitmap, 0)
            objectDetector.process(image)
                .addOnSuccessListener { detected ->
                    if (cont.isActive) {
                        val w = bitmap.width.coerceAtLeast(1)
                        val h = bitmap.height.coerceAtLeast(1)
                        cont.resume(
                            detected.mapNotNull { obj ->
                                val label = obj.labels.maxByOrNull { it.confidence }
                                    ?: return@mapNotNull null
                                val box: Rect = obj.boundingBox
                                ObjectHit(
                                    label = label.text,
                                    confidencePercent = (label.confidence * 100f).toInt().coerceIn(0, 100),
                                    leftPercent = ((box.left * 100f) / w).toInt().coerceIn(0, 100),
                                    topPercent = ((box.top * 100f) / h).toInt().coerceIn(0, 100),
                                    widthPercent = ((box.width() * 100f) / w).toInt().coerceIn(0, 100),
                                    heightPercent = ((box.height() * 100f) / h).toInt().coerceIn(0, 100)
                                )
                            }.sortedByDescending { it.confidencePercent }
                        )
                    }
                }
                .addOnFailureListener {
                    if (cont.isActive) cont.resume(emptyList())
                }
        }
}
