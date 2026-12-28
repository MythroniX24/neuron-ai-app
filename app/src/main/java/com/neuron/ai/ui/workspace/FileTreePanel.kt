package com.neuron.ai.ui.workspace

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.DriveFolderUpload
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FileCopy
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.NoteAdd
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.UnfoldLess
import androidx.compose.material.icons.outlined.UnfoldMore
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neuron.ai.core.editor.EditorLanguage
import com.neuron.ai.core.editor.EditorTabKind
import com.neuron.ai.core.editor.ExplorerSortOrder
import com.neuron.ai.core.editor.FileTreeNode
import java.util.Locale

@Composable
fun FileTreePanel(
    workspaceName: String,
    workspacePath: String,
    nodes: List<FileTreeNode>,
    selectedPath: String?,
    searchQuery: String,
    sortOrder: ExplorerSortOrder,
    showHiddenFiles: Boolean,
    pendingTransfer: PendingFileTransfer?,
    palette: EditorColorScheme,
    onSearchQueryChange: (String) -> Unit,
    onSelectNode: (FileTreeNode) -> Unit,
    onCreateNewFile: () -> Unit,
    onCreateNewFolder: () -> Unit,
    onUploadFile: () -> Unit,
    onUploadFolder: () -> Unit,
    onRename: (FileTreeNode) -> Unit,
    onDuplicate: (FileTreeNode) -> Unit,
    onMove: (FileTreeNode) -> Unit,
    onCopy: (FileTreeNode) -> Unit,
    onDelete: (FileTreeNode) -> Unit,
    onFileInfo: (FileTreeNode) -> Unit,
    onPasteToFolder: (String) -> Unit,
    onPasteToCurrentFolder: () -> Unit,
    onCancelTransfer: () -> Unit,
    onExpandAll: () -> Unit,
    onCollapseAll: () -> Unit,
    onSortChange: (ExplorerSortOrder) -> Unit,
    onToggleHidden: () -> Unit,
    onOpenWorkspaceSettings: () -> Unit,
    onOpenIdeSettings: () -> Unit,
    onCloseDrawer: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showCreateMenu by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.surfaceBg)
    ) {
        // Explorer Header Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(9.dp))
                    .background(palette.activeRowBg.copy(alpha = 0.65f))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Folder,
                    contentDescription = null,
                    tint = Color(0xFF1D72E8),
                    modifier = Modifier.size(17.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "Explorer",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // + Create/Upload menu
            Box {
                Row(
                    modifier = Modifier
                        .height(30.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(palette.activeRowBg.copy(alpha = 0.85f))
                        .border(1.dp, palette.border, RoundedCornerShape(8.dp))
                        .clickable { showCreateMenu = true }
                        .padding(horizontal = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "Create or Upload",
                        tint = Color(0xFF1D4ED8),
                        modifier = Modifier.size(16.dp)
                    )
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = null,
                        tint = Color(0xFF1D4ED8),
                        modifier = Modifier.size(13.dp)
                    )
                }

                DropdownMenu(
                    expanded = showCreateMenu,
                    onDismissRequest = { showCreateMenu = false },
                    modifier = Modifier.background(palette.surfaceBg)
                ) {
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Outlined.NoteAdd, null, tint = Color(0xFF1D72E8), modifier = Modifier.size(18.dp)) },
                        text = { Text("New File", fontSize = 13.sp, color = palette.text) },
                        onClick = { showCreateMenu = false; onCreateNewFile() }
                    )
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Outlined.CreateNewFolder, null, tint = Color(0xFF1D72E8), modifier = Modifier.size(18.dp)) },
                        text = { Text("New Folder", fontSize = 13.sp, color = palette.text) },
                        onClick = { showCreateMenu = false; onCreateNewFolder() }
                    )
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Outlined.FileUpload, null, tint = Color(0xFF1D72E8), modifier = Modifier.size(18.dp)) },
                        text = { Text("Upload File", fontSize = 13.sp, color = palette.text) },
                        onClick = { showCreateMenu = false; onUploadFile() }
                    )
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Outlined.DriveFolderUpload, null, tint = Color(0xFF1D72E8), modifier = Modifier.size(18.dp)) },
                        text = { Text("Upload Folder", fontSize = 13.sp, color = palette.text) },
                        onClick = { showCreateMenu = false; onUploadFolder() }
                    )
                }
            }

            if (pendingTransfer != null) {
                ExplorerMiniIcon(
                    icon = Icons.Outlined.ContentPaste,
                    contentDescription = "Paste Here",
                    tint = Color.White,
                    bg = Color(0xFF1D72E8),
                    borderColor = Color(0xFF1D72E8),
                    onClick = onPasteToCurrentFolder
                )
            }

            ExplorerMiniIcon(
                icon = Icons.Rounded.MoreVert,
                contentDescription = "Explorer Options",
                tint = Color(0xFF1D4ED8),
                bg = palette.surfaceBg,
                borderColor = palette.border,
                onClick = { showSortMenu = true }
            )

            Box {
                DropdownMenu(
                    expanded = showSortMenu,
                    onDismissRequest = { showSortMenu = false },
                    modifier = Modifier.background(palette.surfaceBg)
                ) {
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Outlined.UnfoldMore, null, tint = Color(0xFF1D72E8), modifier = Modifier.size(17.dp)) },
                        text = { Text("Expand All Folders", fontSize = 13.sp, color = palette.text) },
                        onClick = { showSortMenu = false; onExpandAll() }
                    )
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Outlined.UnfoldLess, null, tint = Color(0xFF1D72E8), modifier = Modifier.size(17.dp)) },
                        text = { Text("Collapse All Folders", fontSize = 13.sp, color = palette.text) },
                        onClick = { showSortMenu = false; onCollapseAll() }
                    )
                    HorizontalDivider(color = palette.border)
                    ExplorerSortOrder.entries.forEach { order ->
                        DropdownMenuItem(
                            leadingIcon = {
                                if (sortOrder == order) {
                                    Icon(Icons.Outlined.Check, null, tint = Color(0xFF1D72E8), modifier = Modifier.size(17.dp))
                                } else {
                                    Spacer(Modifier.size(17.dp))
                                }
                            },
                            text = { Text("Sort: ${order.label}", fontSize = 13.sp, color = palette.text) },
                            onClick = { showSortMenu = false; onSortChange(order) }
                        )
                    }
                    HorizontalDivider(color = palette.border)
                    DropdownMenuItem(
                        leadingIcon = {
                            if (showHiddenFiles) {
                                Icon(Icons.Outlined.Check, null, tint = Color(0xFF1D72E8), modifier = Modifier.size(17.dp))
                            } else {
                                Spacer(Modifier.size(17.dp))
                            }
                        },
                        text = { Text("Show Hidden (.*)", fontSize = 13.sp, color = palette.text) },
                        onClick = { showSortMenu = false; onToggleHidden() }
                    )
                }
            }

            ExplorerMiniIcon(
                icon = Icons.Rounded.Close,
                contentDescription = "Close Explorer",
                tint = palette.gutterText,
                bg = palette.surfaceBg,
                borderColor = palette.border,
                onClick = onCloseDrawer
            )
        }

        // Inline quick file filter inside Explorer drawer
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp)
                .padding(bottom = 8.dp)
                .height(34.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(palette.outerBg)
                .border(1.dp, palette.border, RoundedCornerShape(9.dp))
                .padding(horizontal = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = palette.gutterText,
                modifier = Modifier.size(15.dp)
            )
            Spacer(Modifier.width(6.dp))
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (searchQuery.isEmpty()) {
                    Text("Filter files in project...", fontSize = 12.sp, color = palette.gutterText)
                }
                BasicTextField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    singleLine = true,
                    textStyle = TextStyle(color = palette.text, fontSize = 12.sp),
                    cursorBrush = SolidColor(Color(0xFF1D72E8)),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (searchQuery.isNotEmpty()) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Clear filter",
                    tint = palette.gutterText,
                    modifier = Modifier
                        .size(14.dp)
                        .clickable { onSearchQueryChange("") }
                )
            }
        }

        // Active Copy / Cut Clipboard Pill
        AnimatedVisibility(
            visible = pendingTransfer != null,
            enter = expandVertically(tween(220)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(180)) + fadeOut(tween(150))
        ) {
            pendingTransfer?.let { transfer ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp)
                        .padding(bottom = 8.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(Color(0xFFDBEAFE))
                        .padding(horizontal = 9.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "${if (transfer.mode == PendingFileTransferMode.COPY) "Copied" else "Cut"} '${transfer.sourceName}'",
                        fontSize = 11.sp,
                        color = Color(0xFF1E3A8A),
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Paste",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFF1D72E8))
                            .clickable(onClick = onPasteToCurrentFolder)
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                    IconButton(onClick = onCancelTransfer, modifier = Modifier.size(20.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = "Clear clipboard", tint = Color(0xFF1E3A8A), modifier = Modifier.size(14.dp))
                    }
                }
            }
        }

        HorizontalDivider(color = palette.border, thickness = 1.dp)

        // Scrollable File Tree
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (nodes.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No matching files.\nUse + above to create or upload.",
                        fontSize = 12.5.sp,
                        color = palette.gutterText
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    items(nodes, key = { it.path }) { node ->
                        FileTreeRow(
                            node = node,
                            isSelected = node.path == selectedPath,
                            pendingTransfer = pendingTransfer,
                            palette = palette,
                            onSelect = { onSelectNode(node) },
                            onRename = { onRename(node) },
                            onDuplicate = { onDuplicate(node) },
                            onMove = { onMove(node) },
                            onCopy = { onCopy(node) },
                            onCopyPath = { clipboard.setText(AnnotatedString(node.path)) },
                            onDelete = { onDelete(node) },
                            onFileInfo = { onFileInfo(node) },
                            onPasteHere = { onPasteToFolder(node.path) },
                            modifier = Modifier.animateItem(
                                fadeInSpec = tween(200),
                                fadeOutSpec = tween(160),
                                placementSpec = spring(dampingRatio = 0.85f, stiffness = 360f)
                            )
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = palette.border, thickness = 1.dp)

        // Bottom Workspace & Settings Footer (Explicitly requested inside File Explorer drawer bottom)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.outerBg.copy(alpha = 0.85f))
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Outlined.FolderOpen,
                    contentDescription = null,
                    tint = Color(0xFF1D72E8),
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(7.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = workspaceName,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = workspacePath,
                        fontSize = 10.sp,
                        color = palette.gutterText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(9.dp))
                        .background(palette.surfaceBg)
                        .border(1.dp, palette.border, RoundedCornerShape(9.dp))
                        .clickable(onClick = onOpenWorkspaceSettings)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(Icons.Outlined.SwapHoriz, null, tint = Color(0xFF1D4ED8), modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Workspace", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF1D4ED8), maxLines = 1)
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(9.dp))
                        .background(Color(0xFF1D72E8))
                        .clickable(onClick = onOpenIdeSettings)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(Icons.Outlined.Settings, null, tint = Color.White, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("IDE Settings", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun ExplorerMiniIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    tint: Color,
    bg: Color,
    borderColor: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .border(1.dp, borderColor, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(16.dp)
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileTreeRow(
    node: FileTreeNode,
    isSelected: Boolean,
    pendingTransfer: PendingFileTransfer?,
    palette: EditorColorScheme,
    onSelect: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onMove: () -> Unit,
    onCopy: () -> Unit,
    onCopyPath: () -> Unit,
    onDelete: () -> Unit,
    onFileInfo: () -> Unit,
    onPasteHere: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showContextMenu by remember { mutableStateOf(false) }
    val rowBg by animateColorAsState(
        targetValue = if (isSelected) palette.activeRowBg else Color.Transparent,
        animationSpec = tween(180),
        label = "treeRowBg"
    )
    val chevronRotation by animateFloatAsState(
        targetValue = if (node.isExpanded) 90f else 0f,
        animationSpec = tween(220, easing = FastOutSlowInEasing),
        label = "chevronRotation"
    )

    Box(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(9.dp))
                .background(rowBg)
                .combinedClickable(
                    onClick = onSelect,
                    onLongClick = { showContextMenu = true }
                )
                .padding(
                    start = (4 + node.depth * 12).dp,
                    end = 4.dp,
                    top = 6.dp,
                    bottom = 6.dp
                ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (node.isDirectory) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowRight,
                    contentDescription = if (node.isExpanded) "Collapse" else "Expand",
                    tint = palette.gutterText,
                    modifier = Modifier
                        .size(16.dp)
                        .graphicsLayer { rotationZ = chevronRotation }
                )
            } else {
                Spacer(Modifier.width(16.dp))
            }

            Spacer(Modifier.width(3.dp))
            FileNodeTypeIcon(node = node, palette = palette)
            Spacer(Modifier.width(7.dp))

            Text(
                text = node.name,
                fontSize = 12.5.sp,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                color = palette.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )

            if (!node.isDirectory) {
                Text(
                    text = formatCompactSize(node.sizeBytes),
                    fontSize = 9.5.sp,
                    color = palette.gutterText,
                    modifier = Modifier.padding(end = 3.dp)
                )
            }

            if (pendingTransfer != null && node.isDirectory && pendingTransfer.sourcePath != node.path) {
                Text(
                    text = "Paste",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF1D4ED8),
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xFFDBEAFE))
                        .clickable(onClick = onPasteHere)
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                )
            } else {
                IconButton(
                    onClick = { showContextMenu = true },
                    modifier = Modifier.size(22.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "File Actions",
                        tint = if (isSelected) Color(0xFF1D4ED8) else palette.gutterText.copy(alpha = 0.7f),
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }

        DropdownMenu(
            expanded = showContextMenu,
            onDismissRequest = { showContextMenu = false },
            modifier = Modifier.background(palette.surfaceBg)
        ) {
            if (pendingTransfer != null && node.isDirectory && pendingTransfer.sourcePath != node.path) {
                DropdownMenuItem(
                    leadingIcon = { Icon(Icons.Outlined.ContentPaste, null, tint = Color(0xFF1D72E8), modifier = Modifier.size(18.dp)) },
                    text = { Text("Paste Here", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF1D72E8)) },
                    onClick = { showContextMenu = false; onPasteHere() }
                )
                HorizontalDivider(color = palette.border)
            }
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Outlined.Edit, null, tint = palette.text, modifier = Modifier.size(18.dp)) },
                text = { Text("Rename", fontSize = 13.sp, color = palette.text) },
                onClick = { showContextMenu = false; onRename() }
            )
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Outlined.FileCopy, null, tint = palette.text, modifier = Modifier.size(18.dp)) },
                text = { Text("Duplicate", fontSize = 13.sp, color = palette.text) },
                onClick = { showContextMenu = false; onDuplicate() }
            )
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Outlined.ContentCopy, null, tint = palette.text, modifier = Modifier.size(18.dp)) },
                text = { Text("Copy", fontSize = 13.sp, color = palette.text) },
                onClick = { showContextMenu = false; onCopy() }
            )
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.AutoMirrored.Outlined.DriveFileMove, null, tint = palette.text, modifier = Modifier.size(18.dp)) },
                text = { Text("Move / Cut", fontSize = 13.sp, color = palette.text) },
                onClick = { showContextMenu = false; onMove() }
            )
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Outlined.Link, null, tint = palette.text, modifier = Modifier.size(18.dp)) },
                text = { Text("Copy Path", fontSize = 13.sp, color = palette.text) },
                onClick = { showContextMenu = false; onCopyPath() }
            )
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Outlined.DeleteOutline, null, tint = Color(0xFFDC2626), modifier = Modifier.size(18.dp)) },
                text = { Text("Delete", fontSize = 13.sp, color = Color(0xFFDC2626)) },
                onClick = { showContextMenu = false; onDelete() }
            )
            HorizontalDivider(color = palette.border)
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Outlined.Info, null, tint = palette.text, modifier = Modifier.size(18.dp)) },
                text = { Text("File Info", fontSize = 13.sp, color = palette.text) },
                onClick = { showContextMenu = false; onFileInfo() }
            )
        }
    }
}

private fun formatCompactSize(bytes: Long): String = when {
    bytes < 1024 -> "${bytes}B"
    bytes < 1024 * 1024 -> String.format(Locale.US, "%.1fK", bytes / 1024.0)
    else -> String.format(Locale.US, "%.1fM", bytes / (1024.0 * 1024.0))
}

@Composable
fun FileNodeTypeIcon(node: FileTreeNode, palette: EditorColorScheme) {
    if (node.isDirectory) {
        Icon(
            imageVector = Icons.Rounded.Folder,
            contentDescription = null,
            tint = Color(0xFF1D72E8),
            modifier = Modifier.size(16.dp)
        )
        return
    }
    LanguageFileBadge(fileName = node.name, palette = palette)
}

@Composable
fun LanguageFileBadge(fileName: String, palette: EditorColorScheme) {
    val tabKind = remember(fileName) { EditorTabKind.fromFileName(fileName) }
    if (tabKind == EditorTabKind.IMAGE) {
        BadgePill("IMG", bgColor = Color(0xFF059669), fg = Color.White, fontSize = 6.5f)
        return
    }
    if (tabKind == EditorTabKind.VIDEO) {
        BadgePill("VID", bgColor = Color(0xFFDC2626), fg = Color.White, fontSize = 6.5f)
        return
    }
    val language = remember(fileName) { EditorLanguage.fromFileName(fileName) }
    when (language) {
        EditorLanguage.KOTLIN -> BadgePill(
            text = "K",
            bgBrush = Brush.linearGradient(listOf(Color(0xFF7F52FF), Color(0xFFE44857), Color(0xFFF88909))),
            fg = Color.White
        )
        EditorLanguage.XML, EditorLanguage.HTML -> Text(
            text = "</>",
            fontSize = 8.5.sp,
            fontWeight = FontWeight.ExtraBold,
            color = Color(0xFFEA580C),
            lineHeight = 10.sp
        )
        EditorLanguage.GRADLE -> BadgePill("G", bgColor = Color(0xFF0284C7), fg = Color.White)
        EditorLanguage.JAVA -> BadgePill("J", bgColor = Color(0xFFB45309), fg = Color.White)
        EditorLanguage.JAVASCRIPT -> BadgePill("JS", bgColor = Color(0xFFFACC15), fg = Color(0xFF0F172A), fontSize = 7f)
        EditorLanguage.TYPESCRIPT -> BadgePill("TS", bgColor = Color(0xFF2563EB), fg = Color.White, fontSize = 7f)
        EditorLanguage.PYTHON -> BadgePill("Py", bgColor = Color(0xFF0369A1), fg = Color(0xFFFDE047), fontSize = 7.5f)
        EditorLanguage.CSS -> BadgePill("#", bgColor = Color(0xFF0EA5E9), fg = Color.White)
        EditorLanguage.JSON, EditorLanguage.YAML, EditorLanguage.TOML -> Text(
            text = "{}",
            fontSize = 9.5.sp,
            fontWeight = FontWeight.ExtraBold,
            color = Color(0xFF7C3AED),
            lineHeight = 10.sp
        )
        EditorLanguage.SQL -> BadgePill("DB", bgColor = Color(0xFF0F766E), fg = Color.White, fontSize = 7f)
        EditorLanguage.SHELL -> BadgePill(">_", bgColor = Color(0xFF1E293B), fg = Color(0xFF4ADE80), fontSize = 7.5f)
        EditorLanguage.RUST -> BadgePill("Rs", bgColor = Color(0xFF9A3412), fg = Color.White, fontSize = 7.5f)
        EditorLanguage.GO -> BadgePill("Go", bgColor = Color(0xFF0891B2), fg = Color.White, fontSize = 7.5f)
        EditorLanguage.C_CPP -> BadgePill("C", bgColor = Color(0xFF1D4ED8), fg = Color.White)
        EditorLanguage.DART -> BadgePill("Da", bgColor = Color(0xFF0284C7), fg = Color(0xFFBAE6FD), fontSize = 7.5f)
        EditorLanguage.PHP -> BadgePill("P", bgColor = Color(0xFF6D28D9), fg = Color.White)
        else -> Icon(
            imageVector = Icons.Outlined.Description,
            contentDescription = null,
            tint = palette.gutterText,
            modifier = Modifier.size(15.dp)
        )
    }
}

@Composable
private fun BadgePill(
    text: String,
    bgColor: Color = Color.Unspecified,
    bgBrush: Brush? = null,
    fg: Color,
    fontSize: Float = 9.5f
) {
    Box(
        modifier = Modifier
            .size(15.dp)
            .clip(RoundedCornerShape(3.dp))
            .let { if (bgBrush != null) it.background(bgBrush) else it.background(bgColor) },
        contentAlignment = Alignment.Center
    ) {
        Text(text, fontSize = fontSize.sp, fontWeight = FontWeight.ExtraBold, color = fg, lineHeight = (fontSize + 1f).sp)
    }
}
