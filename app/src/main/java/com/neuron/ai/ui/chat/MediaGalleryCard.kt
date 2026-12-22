package com.neuron.ai.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.ViewCarousel
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.neuron.ai.core.conversation.MediaGalleryItem
import com.neuron.ai.core.conversation.MediaGallerySet
import com.neuron.ai.core.conversation.MediaLayout
import com.neuron.ai.core.web.ImageQuery
import com.neuron.ai.ui.components.FullScreenImage
import com.neuron.ai.ui.components.LocalComparisonImages
import com.neuron.ai.ui.components.LocalEntityImageResolver
import com.neuron.ai.ui.components.LocalImageOpener
import com.neuron.ai.ui.components.LocalOnImagesNeeded
import com.neuron.ai.ui.components.NeuronAsyncImage
import com.neuron.ai.ui.theme.Spacing
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

internal fun contextualImageQuery(galleryTitle: String, item: MediaGalleryItem): String {
    val gTitle = galleryTitle.trim()
    val raw = item.effectiveQuery.trim()
    if (gTitle.isBlank()) return raw
    if (raw.isBlank()) return gTitle
    val lowerRaw = raw.lowercase()
    val galleryWords = gTitle.lowercase()
        .split(Regex("[^a-z0-9]+"))
        .filter { it.length >= 3 }
    if (galleryWords.isNotEmpty() && galleryWords.all { lowerRaw.contains(it) }) {
        return raw
    }
    return "$gTitle $raw"
}

/**
 * Unified visual media surface supporting:
 * - Bento Photo Collages (1, 2, 3, 4, 5+ rounded grid tiles)
 * - Horizontal Swipeable Image Carousels (with crisp titles & captions)
 * - 2-column Media Grids
 * - Full-width Hero Images
 * Every tile pre-resolves missing image queries in parallel and opens in the
 * full-screen swipeable lightbox on tap.
 */
@Composable
fun MediaGallerySection(
    galleries: List<MediaGallerySet>,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.md)
    ) {
        galleries.forEach { gallery ->
            MediaGalleryCard(gallery = gallery)
        }
    }
}

@Composable
fun MediaGalleryCard(
    gallery: MediaGallerySet,
    modifier: Modifier = Modifier
) {
    if (gallery.items.isEmpty()) return
    val comparisonImages = LocalComparisonImages.current
    val onImagesNeeded = LocalOnImagesNeeded.current
    val imageResolver = LocalEntityImageResolver.current
    val opener = LocalImageOpener.current

    var activeLayout by remember(gallery) { mutableStateOf(gallery.layout) }
    val localResolved = remember(gallery) { mutableStateMapOf<Int, String>() }
    val localResolvedThumbs = remember(gallery) { mutableStateMapOf<Int, String>() }

    // Pre-fetch missing query-based images concurrently (giving distinct hits per tile!)
    LaunchedEffect(gallery) {
        val groupedByQuery = linkedMapOf<String, MutableList<Int>>()
        gallery.items.forEachIndexed { idx, item ->
            if (item.imageUrl.isNullOrBlank()) {
                val q = contextualImageQuery(gallery.title, item)
                if (q.isNotBlank()) {
                    groupedByQuery.getOrPut(q) { mutableListOf() }.add(idx)
                }
            }
        }
        if (groupedByQuery.isEmpty()) return@LaunchedEffect

        if (imageResolver != null) {
            val usedKeys = HashSet<String>()
            gallery.items.forEach { item ->
                val explicit = item.imageUrl?.takeIf { it.isNotBlank() } ?: return@forEach
                val key = ImageQuery.canonicalUrlKey(explicit)
                if (key.isNotBlank()) usedKeys.add(key)
            }
            val batches = runCatching {
                coroutineScope {
                    groupedByQuery.entries.map { (q, indices) ->
                        async {
                            val fetchCount = maxOf(indices.size + 4, 6).coerceAtMost(12)
                            val hits = imageResolver.resolveMany(q, count = fetchCount)
                            indices to hits
                        }
                    }.awaitAll()
                }
            }.getOrNull().orEmpty()

            // First pass: assign globally distinct canonical URLs across all tiles so zero duplicates appear.
            val deferredTiles = ArrayList<Pair<Int, List<com.neuron.ai.core.web.ImageSearchHit>>>()
            for ((indices, hits) in batches) {
                if (hits.isEmpty()) continue
                for (tileIdx in indices) {
                    val fresh = hits.firstOrNull { h ->
                        val k = ImageQuery.canonicalUrlKey(h.url)
                        k.isNotBlank() && usedKeys.add(k)
                    }
                    if (fresh != null) {
                        localResolved[tileIdx] = fresh.url
                        fresh.thumbnailUrl?.let { localResolvedThumbs[tileIdx] = it }
                    } else {
                        deferredTiles += tileIdx to hits
                    }
                }
            }
            // Only if every distinct hit across all engines was exhausted, fill remaining tiles cleanly
            for ((idxInRemaining, pair) in deferredTiles.withIndex()) {
                val (tileIdx, hits) = pair
                val fallback = hits[idxInRemaining % hits.size]
                localResolved[tileIdx] = fallback.url
                fallback.thumbnailUrl?.let { localResolvedThumbs[tileIdx] = it }
            }
        } else {
            onImagesNeeded(groupedByQuery.keys.toList())
        }
    }

    fun queryHintFor(item: MediaGalleryItem): String =
        contextualImageQuery(gallery.title, item)

    fun thumbFor(index: Int, item: MediaGalleryItem): String? =
        localResolvedThumbs[index] ?: item.thumbnailUrl

    fun resolvedModelFor(index: Int, item: MediaGalleryItem): Any? {
        val hint = queryHintFor(item)
        return localResolved[index]
            ?: item.imageUrl?.takeIf { it.isNotBlank() }
            ?: comparisonImages[hint]
            ?: comparisonImages[item.effectiveQuery]
            ?: hint.takeIf { it.isNotBlank() }?.let { "image://$it" }
    }

    val fullGallery = remember(gallery, comparisonImages, localResolved.size) {
        gallery.items.mapIndexed { idx, item ->
            val url = (localResolved[idx]
                ?: item.imageUrl
                ?: comparisonImages[item.effectiveQuery]
                ?: item.thumbnailUrl
                ?: "").trim()
            val desc = listOf(item.title, item.caption)
                .filter { it.isNotBlank() }
                .joinToString(" — ")
                .ifBlank { item.effectiveQuery }
            FullScreenImage(url = url, description = desc)
        }
    }

    fun openAt(index: Int) {
        val validItems = fullGallery.filter { it.url.startsWith("http") || it.url.startsWith("content") || it.url.startsWith("file") || it.url.startsWith("data:") }
        val target = fullGallery.getOrNull(index) ?: return
        if (target.url.isBlank()) return
        val adjustedIdx = validItems.indexOfFirst { it.url == target.url }.coerceAtLeast(0)
        opener(
            FullScreenImage(
                url = target.url,
                description = target.description,
                gallery = validItems,
                initialIndex = adjustedIdx
            )
        )
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        if (gallery.title.isNotBlank() || gallery.items.size >= 2) {
            if (gallery.title.isNotBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = gallery.title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (gallery.items.size >= 2) {
                        LayoutSwitchPill(
                            layout = activeLayout,
                            onToggle = {
                                activeLayout = when (activeLayout) {
                                    MediaLayout.COLLAGE -> MediaLayout.CAROUSEL
                                    MediaLayout.CAROUSEL -> MediaLayout.MASONRY
                                    else -> MediaLayout.COLLAGE
                                }
                            }
                        )
                    }
                }
            }
        }

        when (activeLayout) {
            MediaLayout.HERO -> {
                val first = gallery.items.first()
                HeroTile(
                    item = first,
                    model = resolvedModelFor(0, first),
                    fallbackUrl = thumbFor(0, first),
                    searchQueryHint = queryHintFor(first),
                    onResolved = { localResolved[0] = it },
                    onClick = { openAt(0) }
                )
            }

            MediaLayout.CAROUSEL -> {
                CarouselRow(
                    items = gallery.items,
                    modelFor = ::resolvedModelFor,
                    fallbackFor = ::thumbFor,
                    queryHintFor = ::queryHintFor,
                    onResolved = { idx, url -> localResolved[idx] = url },
                    onItemClick = ::openAt
                )
            }

            MediaLayout.GRID -> {
                MediaGridLayout(
                    items = gallery.items,
                    modelFor = ::resolvedModelFor,
                    fallbackFor = ::thumbFor,
                    queryHintFor = ::queryHintFor,
                    onResolved = { idx, url -> localResolved[idx] = url },
                    onItemClick = ::openAt
                )
            }

            MediaLayout.MASONRY -> {
                MasonryLayout(
                    items = gallery.items,
                    modelFor = ::resolvedModelFor,
                    fallbackFor = ::thumbFor,
                    queryHintFor = ::queryHintFor,
                    onResolved = { idx, url -> localResolved[idx] = url },
                    onItemClick = ::openAt
                )
            }

            MediaLayout.COLLAGE -> {
                PhotoBentoCollage(
                    items = gallery.items,
                    modelFor = ::resolvedModelFor,
                    fallbackFor = ::thumbFor,
                    queryHintFor = ::queryHintFor,
                    onResolved = { idx, url -> localResolved[idx] = url },
                    onItemClick = ::openAt
                )
            }
        }
    }
}

@Composable
private fun LayoutSwitchPill(
    layout: MediaLayout,
    onToggle: () -> Unit
) {
    val (nextIcon, nextLabel) = when (layout) {
        MediaLayout.COLLAGE -> Icons.Outlined.ViewCarousel to "Slide"
        MediaLayout.CAROUSEL -> Icons.Outlined.GridView to "Masonry"
        else -> Icons.Outlined.GridView to "Collage"
    }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onToggle)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Icon(
                imageVector = nextIcon,
                contentDescription = "Switch gallery view",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = nextLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun HeroTile(
    item: MediaGalleryItem,
    model: Any?,
    fallbackUrl: String?,
    searchQueryHint: String,
    onResolved: (String) -> Unit,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp)
                .clip(RoundedCornerShape(18.dp))
        ) {
            NeuronAsyncImage(
                model = model,
                fallbackUrl = fallbackUrl,
                searchQueryHint = searchQueryHint,
                contentDescription = item.title.ifBlank { item.effectiveQuery },
                contentScale = ContentScale.Crop,
                minHeight = 220.dp,
                onResolvedUrl = onResolved,
                onClick = onClick,
                modifier = Modifier.fillMaxSize()
            )
        }
        if (item.title.isNotBlank() || item.caption.isNotBlank()) {
            if (item.title.isNotBlank()) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            if (item.caption.isNotBlank()) {
                Text(
                    text = item.caption,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * Multi-photo Bento Collage matching modern AI chat collages:
 * - 2 images: equal 50/50 split
 * - 3 images: tall left 50% + 2 stacked right 50%
 * - 4 images: clean 2x2 rounded grid
 * - 5+ images: 2 top + 3 bottom with "+N" overlay on overflow
 */
@Composable
private fun PhotoBentoCollage(
    items: List<MediaGalleryItem>,
    modelFor: (Int, MediaGalleryItem) -> Any?,
    fallbackFor: (Int, MediaGalleryItem) -> String?,
    queryHintFor: (MediaGalleryItem) -> String,
    onResolved: (Int, String) -> Unit,
    onItemClick: (Int) -> Unit
) {
    val outerShape = RoundedCornerShape(18.dp)
    val gutter = 2.5.dp

    when (items.size) {
        1 -> HeroTile(
            item = items[0],
            model = modelFor(0, items[0]),
            fallbackUrl = fallbackFor(0, items[0]),
            searchQueryHint = queryHintFor(items[0]),
            onResolved = { onResolved(0, it) },
            onClick = { onItemClick(0) }
        )

        2 -> Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(206.dp)
                .clip(outerShape),
            horizontalArrangement = Arrangement.spacedBy(gutter)
        ) {
            items.forEachIndexed { idx, item ->
                CollageTile(
                    item = item,
                    model = modelFor(idx, item),
                    fallbackUrl = fallbackFor(idx, item),
                    searchQueryHint = queryHintFor(item),
                    onResolved = { onResolved(idx, it) },
                    onClick = { onItemClick(idx) },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
            }
        }

        3 -> Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(242.dp)
                .clip(outerShape),
            horizontalArrangement = Arrangement.spacedBy(gutter)
        ) {
            CollageTile(
                item = items[0],
                model = modelFor(0, items[0]),
                fallbackUrl = fallbackFor(0, items[0]),
                searchQueryHint = queryHintFor(items[0]),
                onResolved = { onResolved(0, it) },
                onClick = { onItemClick(0) },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(gutter)
            ) {
                CollageTile(
                    item = items[1],
                    model = modelFor(1, items[1]),
                    fallbackUrl = fallbackFor(1, items[1]),
                    searchQueryHint = queryHintFor(items[1]),
                    onResolved = { onResolved(1, it) },
                    onClick = { onItemClick(1) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                )
                CollageTile(
                    item = items[2],
                    model = modelFor(2, items[2]),
                    fallbackUrl = fallbackFor(2, items[2]),
                    searchQueryHint = queryHintFor(items[2]),
                    onResolved = { onResolved(2, it) },
                    onClick = { onItemClick(2) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                )
            }
        }

        4 -> Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(252.dp)
                .clip(outerShape),
            verticalArrangement = Arrangement.spacedBy(gutter)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                horizontalArrangement = Arrangement.spacedBy(gutter)
            ) {
                CollageTile(
                    item = items[0],
                    model = modelFor(0, items[0]),
                    fallbackUrl = fallbackFor(0, items[0]),
                    searchQueryHint = queryHintFor(items[0]),
                    onResolved = { onResolved(0, it) },
                    onClick = { onItemClick(0) },
                    modifier = Modifier.weight(1f).fillMaxHeight()
                )
                CollageTile(
                    item = items[1],
                    model = modelFor(1, items[1]),
                    fallbackUrl = fallbackFor(1, items[1]),
                    searchQueryHint = queryHintFor(items[1]),
                    onResolved = { onResolved(1, it) },
                    onClick = { onItemClick(1) },
                    modifier = Modifier.weight(1f).fillMaxHeight()
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                horizontalArrangement = Arrangement.spacedBy(gutter)
            ) {
                CollageTile(
                    item = items[2],
                    model = modelFor(2, items[2]),
                    fallbackUrl = fallbackFor(2, items[2]),
                    searchQueryHint = queryHintFor(items[2]),
                    onResolved = { onResolved(2, it) },
                    onClick = { onItemClick(2) },
                    modifier = Modifier.weight(1f).fillMaxHeight()
                )
                CollageTile(
                    item = items[3],
                    model = modelFor(3, items[3]),
                    fallbackUrl = fallbackFor(3, items[3]),
                    searchQueryHint = queryHintFor(items[3]),
                    onResolved = { onResolved(3, it) },
                    onClick = { onItemClick(3) },
                    modifier = Modifier.weight(1f).fillMaxHeight()
                )
            }
        }

        else -> {
            val extraCount = (items.size - 5).coerceAtLeast(0)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(264.dp)
                    .clip(outerShape),
                verticalArrangement = Arrangement.spacedBy(gutter)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1.15f),
                    horizontalArrangement = Arrangement.spacedBy(gutter)
                ) {
                    CollageTile(
                        item = items[0],
                        model = modelFor(0, items[0]),
                        fallbackUrl = fallbackFor(0, items[0]),
                        searchQueryHint = queryHintFor(items[0]),
                        onResolved = { onResolved(0, it) },
                        onClick = { onItemClick(0) },
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    )
                    CollageTile(
                        item = items[1],
                        model = modelFor(1, items[1]),
                        fallbackUrl = fallbackFor(1, items[1]),
                        searchQueryHint = queryHintFor(items[1]),
                        onResolved = { onResolved(1, it) },
                        onClick = { onItemClick(1) },
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(0.95f),
                    horizontalArrangement = Arrangement.spacedBy(gutter)
                ) {
                    for (idx in 2..4) {
                        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                            CollageTile(
                                item = items[idx],
                                model = modelFor(idx, items[idx]),
                                fallbackUrl = fallbackFor(idx, items[idx]),
                                searchQueryHint = queryHintFor(items[idx]),
                                onResolved = { onResolved(idx, it) },
                                onClick = { onItemClick(idx) },
                                modifier = Modifier.fillMaxSize()
                            )
                            if (idx == 4 && extraCount > 0) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(Color.Black.copy(alpha = 0.45f))
                                        .clickable { onItemClick(4) }
                                ) {
                                    Text(
                                        text = "+$extraCount",
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                        color = Color.White
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CollageTile(
    item: MediaGalleryItem,
    model: Any?,
    fallbackUrl: String?,
    searchQueryHint: String,
    onResolved: (String) -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    NeuronAsyncImage(
        model = model,
        fallbackUrl = fallbackUrl,
        searchQueryHint = searchQueryHint,
        contentDescription = item.title.ifBlank { item.effectiveQuery }.ifBlank { "Photo" },
        contentScale = ContentScale.Crop,
        minHeight = 96.dp,
        onResolvedUrl = onResolved,
        onClick = onClick,
        modifier = modifier
    )
}

/**
 * Horizontal swipeable image slider/carousel with big rounded photo + bold title below.
 */
@Composable
private fun CarouselRow(
    items: List<MediaGalleryItem>,
    modelFor: (Int, MediaGalleryItem) -> Any?,
    fallbackFor: (Int, MediaGalleryItem) -> String?,
    queryHintFor: (MediaGalleryItem) -> String,
    onResolved: (Int, String) -> Unit,
    onItemClick: (Int) -> Unit
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(end = Spacing.md),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        itemsIndexed(
            items = items,
            key = { index, item -> item.imageUrl ?: item.effectiveQuery.ifBlank { "slide_$index" } }
        ) { index, item ->
            Column(
                modifier = Modifier
                    .width(236.dp)
                    .clickable { onItemClick(index) },
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(156.dp)
                        .clip(RoundedCornerShape(16.dp))
                ) {
                    NeuronAsyncImage(
                        model = modelFor(index, item),
                        fallbackUrl = fallbackFor(index, item),
                        searchQueryHint = queryHintFor(item),
                        contentDescription = item.title.ifBlank { item.effectiveQuery }.ifBlank { "Slide" },
                        contentScale = ContentScale.Crop,
                        minHeight = 156.dp,
                        onResolvedUrl = { onResolved(index, it) },
                        onClick = { onItemClick(index) },
                        modifier = Modifier.fillMaxSize()
                    )
                    item.badge?.takeIf { it.isNotBlank() }?.let { badge ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color.Black.copy(alpha = 0.60f),
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(8.dp)
                        ) {
                            Text(
                                text = badge,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
                if (item.title.isNotBlank()) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (item.caption.isNotBlank()) {
                    Text(
                        text = item.caption,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun MediaGridLayout(
    items: List<MediaGalleryItem>,
    modelFor: (Int, MediaGalleryItem) -> Any?,
    fallbackFor: (Int, MediaGalleryItem) -> String?,
    queryHintFor: (MediaGalleryItem) -> String,
    onResolved: (Int, String) -> Unit,
    onItemClick: (Int) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        val pairs = items.chunked(2)
        pairs.forEachIndexed { rowIdx, rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                rowItems.forEachIndexed { colIdx, item ->
                    val globalIdx = rowIdx * 2 + colIdx
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clickable { onItemClick(globalIdx) },
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(136.dp)
                                .clip(RoundedCornerShape(14.dp))
                        ) {
                            NeuronAsyncImage(
                                model = modelFor(globalIdx, item),
                                fallbackUrl = fallbackFor(globalIdx, item),
                                searchQueryHint = queryHintFor(item),
                                contentDescription = item.title.ifBlank { item.effectiveQuery },
                                contentScale = ContentScale.Crop,
                                minHeight = 136.dp,
                                onResolvedUrl = { onResolved(globalIdx, it) },
                                onClick = { onItemClick(globalIdx) },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        if (item.title.isNotBlank()) {
                            Text(
                                text = item.title,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                if (rowItems.size == 1) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

/**
 * Staggered 2-column Pinterest-style Masonry layout for rich photo exploration.
 */
@Composable
private fun MasonryLayout(
    items: List<MediaGalleryItem>,
    modelFor: (Int, MediaGalleryItem) -> Any?,
    fallbackFor: (Int, MediaGalleryItem) -> String?,
    queryHintFor: (MediaGalleryItem) -> String,
    onResolved: (Int, String) -> Unit,
    onItemClick: (Int) -> Unit
) {
    val leftItems = items.mapIndexedNotNull { idx, item -> if (idx % 2 == 0) idx to item else null }
    val rightItems = items.mapIndexedNotNull { idx, item -> if (idx % 2 == 1) idx to item else null }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            leftItems.forEachIndexed { pos, (idx, item) ->
                MasonryTile(
                    item = item,
                    model = modelFor(idx, item),
                    fallbackUrl = fallbackFor(idx, item),
                    searchQueryHint = queryHintFor(item),
                    tileHeight = if (pos % 2 == 0) 196.dp else 140.dp,
                    onResolved = { onResolved(idx, it) },
                    onClick = { onItemClick(idx) }
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            rightItems.forEachIndexed { pos, (idx, item) ->
                MasonryTile(
                    item = item,
                    model = modelFor(idx, item),
                    fallbackUrl = fallbackFor(idx, item),
                    searchQueryHint = queryHintFor(item),
                    tileHeight = if (pos % 2 == 0) 142.dp else 198.dp,
                    onResolved = { onResolved(idx, it) },
                    onClick = { onItemClick(idx) }
                )
            }
        }
    }
}

@Composable
private fun MasonryTile(
    item: MediaGalleryItem,
    model: Any?,
    fallbackUrl: String?,
    searchQueryHint: String,
    tileHeight: androidx.compose.ui.unit.Dp,
    onResolved: (String) -> Unit,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(tileHeight)
                .clip(RoundedCornerShape(16.dp))
        ) {
            NeuronAsyncImage(
                model = model,
                fallbackUrl = fallbackUrl,
                searchQueryHint = searchQueryHint,
                contentDescription = item.title.ifBlank { item.effectiveQuery },
                contentScale = ContentScale.Crop,
                minHeight = tileHeight,
                onResolvedUrl = onResolved,
                onClick = onClick,
                modifier = Modifier.fillMaxSize()
            )
            item.badge?.takeIf { it.isNotBlank() }?.let { badge ->
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color.Black.copy(alpha = 0.58f),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                ) {
                    Text(
                        text = badge,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
        }
        if (item.title.isNotBlank()) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
