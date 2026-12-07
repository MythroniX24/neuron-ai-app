package com.neuron.ai.data.rag

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.log.Logger
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume

/**
 * 100% offline on-device OCR using Google ML Kit Text Recognition.
 * Handles both camera/gallery images and scanned image-only PDFs via Android's [PdfRenderer].
 */
object OcrTextExtractor {

    private val recognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    suspend fun recognizeBitmap(bitmap: Bitmap): String = suspendCancellableCoroutine { cont ->
        val image = InputImage.fromBitmap(bitmap, 0)
        recognizer.process(image)
            .addOnSuccessListener { result ->
                if (cont.isActive) cont.resume(result.text.orEmpty())
            }
            .addOnFailureListener {
                if (cont.isActive) cont.resume("")
            }
    }

    suspend fun recognizeImageFile(
        file: File,
        dispatchers: DispatcherProvider,
        logger: Logger? = null
    ): String = withContext(dispatchers.io) {
        if (!file.exists() || !file.isFile) return@withContext ""
        runCatching {
            val bitmap = decodeBoundedBitmap(file, maxDimension = 2048) ?: return@runCatching ""
            try {
                recognizeBitmap(bitmap).trim()
            } finally {
                bitmap.recycle()
            }
        }.onFailure { err ->
            logger?.w("OCR", "Failed scanning image ${file.name}", err)
        }.getOrDefault("")
    }

    suspend fun recognizePdfBitmaps(
        file: File,
        dispatchers: DispatcherProvider,
        logger: Logger? = null,
        maxPages: Int = 12
    ): String = withContext(dispatchers.io) {
        if (!file.exists() || !file.isFile) return@withContext ""
        runCatching {
            val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            fd.use { parcel ->
                PdfRenderer(parcel).use { renderer ->
                    val pageCount = minOf(renderer.pageCount, maxPages)
                    val sb = StringBuilder()
                    for (idx in 0 until pageCount) {
                        renderer.openPage(idx).use { page ->
                            val scale = minOf(1600f / maxOf(page.width, 1), 2.5f).coerceAtLeast(1f)
                            val w = (page.width * scale).toInt().coerceAtLeast(100)
                            val h = (page.height * scale).toInt().coerceAtLeast(100)
                            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                            try {
                                val canvas = Canvas(bmp)
                                canvas.drawColor(Color.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                val pageText = recognizeBitmap(bmp).trim()
                                if (pageText.isNotBlank()) {
                                    if (sb.isNotEmpty()) sb.append("\n\n")
                                    sb.append("--- Page ${idx + 1} ---\n").append(pageText)
                                }
                            } finally {
                                bmp.recycle()
                            }
                        }
                    }
                    sb.toString().trim()
                }
            }
        }.onFailure { err ->
            logger?.w("OCR", "Scanned PDF OCR failed for ${file.name}", err)
        }.getOrDefault("")
    }

    private fun decodeBoundedBitmap(file: File, maxDimension: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        val rawW = opts.outWidth
        val rawH = opts.outHeight
        if (rawW <= 0 || rawH <= 0) return null

        var sample = 1
        while (rawW / sample > maxDimension || rawH / sample > maxDimension) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
    }
}
