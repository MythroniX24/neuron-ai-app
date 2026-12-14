package com.neuron.ai.ui.chat

import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PanTool
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.neuron.ai.core.integration.BrowserSession
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing
import kotlinx.coroutines.launch

/**
 * Watchable Live Autonomous Browser Sheet: displays the EXACT shared [WebView]
 * controlled by [BrowserSession], shows tab switching, URL bar, Desktop UA toggle,
 * and allows instant "Take Control" / "Resume AI" human handoff for logins or 2FA.
 */
@Composable
fun LiveBrowserPanel(
    session: BrowserSession,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val page by session.page.collectAsStateWithLifecycle(initialValue = null)
    val humanControl by session.humanControlActive.collectAsStateWithLifecycle(initialValue = false)

    var urlDraft by remember(page?.url) { mutableStateOf(page?.url.orEmpty()) }
    var desktopMode by remember { mutableStateOf(false) }

    LaunchedEffect(session) {
        val current = session.activeUrl()
        if (current.isNullOrBlank() || current == "about:blank") {
            session.navigateUser("https://duckduckgo.com")
        }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(540.dp),
        shape = RoundedCornerShape(topStart = Radius.lg, topEnd = Radius.lg),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 6.dp,
        shadowElevation = 16.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(Modifier.fillMaxSize()) {
            // Top bar: address input + close + AI/Manual control toggle
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.sm, vertical = 6.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.weight(1f)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Lock,
                            contentDescription = null,
                            tint = Color(0xFF10B981),
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        BasicTextField(
                            value = urlDraft,
                            onValueChange = { urlDraft = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(
                                color = MaterialTheme.colorScheme.onSurface
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(
                                onGo = {
                                    val target = urlDraft.trim().let {
                                        when {
                                            it.startsWith("http://", true) || it.startsWith("https://", true) -> it
                                            Regex("(?i)^(localhost|127\\.0\\.0\\.1|0\\.0\\.0\\.0)(:\\d+)?(/.*)?$").matches(it) -> "http://$it"
                                            else -> "https://$it"
                                        }
                                    }
                                    scope.launch { session.navigateUser(target) }
                                }
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                // Pause AI / Take Control toggle
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (humanControl) Color(0xFF10B981).copy(alpha = 0.16f)
                    else MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .clickable { session.setHumanControl(!humanControl) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = if (humanControl) Icons.Outlined.PlayArrow else Icons.Outlined.PanTool,
                            contentDescription = null,
                            tint = if (humanControl) Color(0xFF10B981) else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = if (humanControl) "Resume AI" else "Take Control",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = if (humanControl) Color(0xFF10B981) else MaterialTheme.colorScheme.primary
                        )
                    }
                }

                IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Outlined.Close, contentDescription = "Close browser", modifier = Modifier.size(18.dp))
                }
            }

            // Navigation & multi-tab strip
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.sm, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                IconButton(onClick = { scope.launch { session.goBack() } }, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", modifier = Modifier.size(16.dp))
                }
                IconButton(onClick = { scope.launch { session.goForward() } }, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowForward, contentDescription = "Forward", modifier = Modifier.size(16.dp))
                }
                IconButton(onClick = { scope.launch { session.reload() } }, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "Reload", modifier = Modifier.size(16.dp))
                }
                IconButton(
                    onClick = {
                        desktopMode = !desktopMode
                        scope.launch { session.setDesktopMode(desktopMode) }
                    },
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(
                        Icons.Outlined.DesktopWindows,
                        contentDescription = "Toggle Desktop mode",
                        tint = if (desktopMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val tabTitles = page?.tabTitles ?: listOf("Tab 1")
                    val activeTab = page?.activeTabIndex ?: 0
                    tabTitles.forEachIndexed { idx, tabTitle ->
                        val isSelected = idx == activeTab
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isSelected) MaterialTheme.colorScheme.secondaryContainer
                            else MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                            ),
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    scope.launch { session.manageTabs("switch", index = idx) }
                                }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(start = 9.dp, end = 3.dp, top = 4.dp, bottom = 4.dp)
                            ) {
                                Text(
                                    text = tabTitle.take(14),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.width(3.dp))
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clip(CircleShape)
                                        .clickable {
                                            scope.launch { session.manageTabs("close", index = idx) }
                                        }
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Close,
                                        contentDescription = "Close tab",
                                        modifier = Modifier.size(12.dp)
                                    )
                                }
                            }
                        }
                    }
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .clickable {
                                scope.launch {
                                    session.manageTabs("new", url = null)
                                    session.navigateUser("https://duckduckgo.com")
                                }
                            }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Outlined.Add, contentDescription = "New tab", modifier = Modifier.size(15.dp))
                        }
                    }
                }
            }

            HorizontalDivider()

            // Live WebView viewport container
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color.White)
            ) {
                val activeWv = session.activeNativeView() as? WebView
                if (activeWv != null) {
                    androidx.compose.runtime.key(page?.activeTabIndex ?: 0, activeWv) {
                        AndroidView(
                            factory = { containerCtx ->
                                android.widget.FrameLayout(containerCtx).apply {
                                    (activeWv.parent as? ViewGroup)?.removeView(activeWv)
                                    addView(
                                        activeWv,
                                        ViewGroup.LayoutParams(
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                            ViewGroup.LayoutParams.MATCH_PARENT
                                        )
                                    )
                                    activeWv.onResume()
                                }
                            },
                            update = { frame ->
                                if (frame.getChildAt(0) !== activeWv) {
                                    frame.removeAllViews()
                                    (activeWv.parent as? ViewGroup)?.removeView(activeWv)
                                    frame.addView(
                                        activeWv,
                                        ViewGroup.LayoutParams(
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                            ViewGroup.LayoutParams.MATCH_PARENT
                                        )
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                } else {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = "Initializing Chromium Live Browser…",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.DarkGray
                        )
                    }
                }
            }
        }
    }
}
