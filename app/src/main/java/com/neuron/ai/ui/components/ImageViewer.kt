package com.neuron.ai.ui.components

import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.request.CachePolicy

/**
 * An image the user tapped, opened full-screen above the whole app.
 *
 * [url] is the resolved picture (markdown image or an entity thumbnail),
 * [description] is what the image is (used as the content description), and
 * [fileName] is only set when a caller already knows a good download name.
 */
data class FullScreenImage(
    val url: String,
    val description: String? = null,
    val fileName: String? = null,
    val gallery: List<FullScreenImage> = emptyList(),
    val initialIndex: Int = 0
)

/**
 * Opens images full-screen from anywhere below [ImageViewerHost] (markdown
 * replies, comparison cards, recommendation thumbnails, collages, carousels)
 * without threading a callback through every card composable.
 */
val LocalImageOpener = compositionLocalOf<(FullScreenImage) -> Unit> { {} }

/**
 * Hosts the full-screen viewer once, above the app shell, and exposes
 * [LocalImageOpener] to its content. Closing is a single tap on the cross.
 */
@Composable
fun ImageViewerHost(content: @Composable () -> Unit) {
    var image by remember { mutableStateOf<FullScreenImage?>(null) }

    CompositionLocalProvider(
        LocalImageOpener provides { requested -> image = requested }
    ) {
        content()
    }

    image?.let { current ->
        FullScreenImageViewer(image = current, onClose = { image = null })
    }
}

/**
 * Black canvas + swipeable gallery pager when multiple images exist.
 * Close sits top-left, counter top-center, download top-right.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FullScreenImageViewer(image: FullScreenImage, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val items = remember(image) {
        if (image.gallery.size > 1) image.gallery else listOf(image)
    }
    val startPage = image.initialIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))
    val pagerState = rememberPagerState(initialPage = startPage) { items.size }
    val activeImage = items.getOrElse(pagerState.currentPage) { image }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black)
                .systemBarsPadding()
        ) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize()
            ) { page ->
                val pageImage = items[page]
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(pageImage.url)
                        .crossfade(100)
                        .memoryCachePolicy(CachePolicy.ENABLED)
                        .diskCachePolicy(CachePolicy.ENABLED)
                        .build(),
                    contentDescription = pageImage.description,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(vertical = 72.dp)
                )
            }

            // Close — top left.
            ScrimIconButton(
                onClick = onClose,
                modifier = Modifier.align(Alignment.TopStart)
            ) {
                Icon(
                    Icons.Outlined.Close,
                    contentDescription = "Close image",
                    tint = Color.White
                )
            }

            // Page counter pill for multi-image collages & carousels
            if (items.size > 1) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = Color.Black.copy(alpha = 0.55f),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 18.dp)
                ) {
                    Text(
                        text = "${pagerState.currentPage + 1} / ${items.size}",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                    )
                }
            }

            // Download — top right.
            ScrimIconButton(
                onClick = { scope.launch { downloadImage(context, activeImage) } },
                modifier = Modifier.align(Alignment.TopEnd)
            ) {
                Icon(
                    Icons.Outlined.Download,
                    contentDescription = "Download image",
                    tint = Color.White
                )
            }

            // Bottom caption scrim when available
            activeImage.description?.takeIf { it.isNotBlank() && !it.equals("Image", ignoreCase = true) }?.let { caption ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color.Black.copy(alpha = 0.55f),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 18.dp)
                ) {
                    Text(
                        text = caption,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ScrimIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    IconButton(
        onClick = onClick,
        modifier = modifier
            .padding(12.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.45f))
    ) {
        content()
    }
}

/**
 * Saves through DownloadManager, so the transfer survives the app being
 * backgrounded and lands in the public Downloads folder where the user can
 * find it from any file manager.
 */
private suspend fun downloadImage(context: Context, image: FullScreenImage) {
    val name = image.fileName?.takeIf { it.isNotBlank() } ?: run {
        val segment = runCatching { Uri.parse(image.url).lastPathSegment }
            .getOrNull()
            ?.substringAfterLast('/')
            ?.take(60)
            ?.replace(Regex("[^A-Za-z0-9._-]"), "_")
            ?.takeIf { it.isNotBlank() }
            ?: "neuron-ai-image"
        if (segment.contains('.')) segment else "$segment-${System.currentTimeMillis()}.jpg"
    }

    val message = withContext(Dispatchers.IO) {
        runCatching {
            val url = image.url.trim()
            if (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) {
                val request = DownloadManager.Request(Uri.parse(url))
                    .setTitle(name)
                    .setNotificationVisibility(
                        DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                    )
                    .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
                val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                manager.enqueue(request)
                "Saving to Downloads/$name"
            } else if (url.startsWith("data:", ignoreCase = true) && url.contains(";base64,", ignoreCase = true)) {
                val commaIdx = url.indexOf(',')
                val bytes = android.util.Base64.decode(url.substring(commaIdx + 1), android.util.Base64.DEFAULT)
                saveBytesToDownloads(context, name, bytes)
                "Saved to Downloads/$name"
            } else {
                val localPath = if (url.startsWith("file://", ignoreCase = true)) url.substring(7) else url
                val srcFile = java.io.File(localPath)
                if (srcFile.exists()) {
                    saveBytesToDownloads(context, name, srcFile.readBytes())
                    "Saved to Downloads/$name"
                } else {
                    "Image file not found"
                }
            }
        }.getOrElse {
            "Could not save this image: ${it.localizedMessage}"
        }
    }
    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}

private fun saveBytesToDownloads(context: Context, name: String, bytes: ByteArray) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }
        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("Could not create Downloads entry")
        context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            ?: error("Could not open Downloads stream")
    } else {
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        dir.mkdirs()
        java.io.File(dir, name).writeBytes(bytes)
    }
}
