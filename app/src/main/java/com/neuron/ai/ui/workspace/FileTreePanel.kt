package com.neuron.ai.ui.workspace

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.DriveFolderUpload
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FileCopy
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.NoteAdd
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.MoreVert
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neuron.ai.core.editor.EditorLanguage
import com.neuron.ai.core.editor.FileTreeNode

@Composable
fun FileTreePanel(
    nodes: List<FileTreeNode>,
    selectedPath: String?,
    pendingTransfer: PendingFileTransfer?,
    palette: EditorColorScheme,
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
    onCancelTransfer: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showCreateMenu by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.surfaceBg)
    ) {
        // Explorer Header matching reference screenshot
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(palette.activeRowBg.copy(alpha = 0.55f))
                    .padding(horizontal = 7.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Folder,
                    contentDescription = null,
                    tint = Color(0xFF1D72E8),
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = "File Explorer",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // + dropdown button
            Box {
                Row(
                    modifier = Modifier
                        .height(28.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(palette.activeRowBg.copy(alpha = 0.7f))
                        .border(1.dp, palette.border, RoundedCornerShape(8.dp))
                        .clickable { showCreateMenu = true }
                        .padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "Create or Upload",
                        tint = Color(0xFF1D4ED8),
                        modifier = Modifier.size(15.dp)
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
                        leadingIcon = {
                            Icon(Icons.Outlined.NoteAdd, contentDescription = null, tint = Color(0xFF1D72E8), modifier = Modifier.size(18.dp))
                        },
                        text = { Text("New File", fontSize = 13.sp, color = palette.text) },
                        onClick = {
                            showCreateMenu = false
                            onCreateNewFile()
                        }
                    )
                    DropdownMenuItem(
                        leadingIcon = {
                            Icon(Icons.Outlined.Folder, contentDescription = null, tint = Color(0xFF1D72E8), modifier = Modifier.size(18.dp))
                        },
                        text = { Text("New Folder", fontSize = 13.sp, color = palette.text) },
                        onClick = {
                            showCreateMenu = false
                            onCreateNewFolder()
                        }
                    )
                    DropdownMenuItem(
                        leadingIcon = {
                            Icon(Icons.Outlined.FileUpload, contentDescription = null, tint = Color(0xFF1D72E8), modifier = Modifier.size(18.dp))
                        },
                        text = { Text("Upload File", fontSize = 13.sp, color = palette.text) },
                        onClick = {
                            showCreateMenu = false
                            onUploadFile()
                        }
                    )
                    DropdownMenuItem(
                        leadingIcon = {
                            Icon(Icons.Outlined.DriveFolderUpload, contentDescription = null, tint = Color(0xFF1D72E8), modifier = Modifier.size(18.dp))
                        },
                        text = { Text("Upload Folder", fontSize = 13.sp, color = palette.text) },
                        onClick = {
                            showCreateMenu = false
                            onUploadFolder()
                        }
                    )
                }
            }

            // Direct New Folder quick button
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(palette.surfaceBg)
                    .border(1.dp, palette.border, RoundedCornerShape(8.dp))
                    .clickable(onClick = onCreateNewFolder),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.CreateNewFolder,
                    contentDescription = "New Folder",
                    tint = Color(0xFF1D4ED8),
                    modifier = Modifier.size(15.dp)
                )
            }

            // Direct Upload File quick button
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(palette.surfaceBg)
                    .border(1.dp, palette.border, RoundedCornerShape(8.dp))
                    .clickable(onClick = onUploadFile),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.FileUpload,
                    contentDescription = "Upload File",
                    tint = Color(0xFF1D4ED8),
                    modifier = Modifier.size(15.dp)
                )
            }
        }

        AnimatedVisibility(
            visible = pendingTransfer != null,
            enter = expandVertically(tween(220)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(180)) + fadeOut(tween(150))
        ) {
            pendingTransfer?.let { transfer ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFFDBEAFE))
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${if (transfer.mode == PendingFileTransferMode.COPY) "Copy" else "Move"} '${transfer.sourceName}': tap Paste on target folder",
                        fontSize = 10.5.sp,
                        color = Color(0xFF1E3A8A),
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    IconButton(onClick = onCancelTransfer, modifier = Modifier.size(20.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = "Cancel", tint = Color(0xFF1E3A8A), modifier = Modifier.size(14.dp))
                    }
                }
            }
        }

        HorizontalDivider(color = palette.border, thickness = 1.dp)

        if (nodes.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "No matching files.\nUse + to create or upload.",
                    fontSize = 12.sp,
                    color = palette.gutterText
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .animateContentSize(spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium)),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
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
                .clip(RoundedCornerShape(8.dp))
                .background(rowBg)
                .combinedClickable(
                    onClick = onSelect,
                    onLongClick = { showContextMenu = true }
                )
                .padding(
                    start = (4 + node.depth * 11).dp,
                    end = 4.dp,
                    top = 5.dp,
                    bottom = 5.dp
                ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (node.isDirectory) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowRight,
                    contentDescription = if (node.isExpanded) "Collapse" else "Expand",
                    tint = palette.gutterText,
                    modifier = Modifier
                        .size(15.dp)
                        .graphicsLayer { rotationZ = chevronRotation }
                )
            } else {
                Spacer(Modifier.width(15.dp))
            }

            Spacer(Modifier.width(2.dp))
            FileNodeTypeIcon(node = node, palette = palette)
            Spacer(Modifier.width(6.dp))

            Text(
                text = node.name,
                fontSize = 12.sp,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                color = palette.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )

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
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            } else if (isSelected) {
                IconButton(
                    onClick = { showContextMenu = true },
                    modifier = Modifier.size(20.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "File Actions",
                        tint = Color(0xFF1D4ED8),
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
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Outlined.Edit, contentDescription = null, tint = palette.text, modifier = Modifier.size(18.dp)) },
                text = { Text("Rename", fontSize = 13.sp, color = palette.text) },
                onClick = {
                    showContextMenu = false
                    onRename()
                }
            )
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Outlined.FileCopy, contentDescription = null, tint = palette.text, modifier = Modifier.size(18.dp)) },
                text = { Text("Duplicate", fontSize = 13.sp, color = palette.text) },
                onClick = {
                    showContextMenu = false
                    onDuplicate()
                }
            )
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.AutoMirrored.Outlined.DriveFileMove, contentDescription = null, tint = palette.text, modifier = Modifier.size(18.dp)) },
                text = { Text("Move", fontSize = 13.sp, color = palette.text) },
                onClick = {
                    showContextMenu = false
                    onMove()
                }
            )
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Outlined.ContentCopy, contentDescription = null, tint = palette.text, modifier = Modifier.size(18.dp)) },
                text = { Text("Copy", fontSize = 13.sp, color = palette.text) },
                onClick = {
                    showContextMenu = false
                    onCopy()
                }
            )
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Outlined.DeleteOutline, contentDescription = null, tint = Color(0xFFDC2626), modifier = Modifier.size(18.dp)) },
                text = { Text("Delete", fontSize = 13.sp, color = Color(0xFFDC2626)) },
                onClick = {
                    showContextMenu = false
                    onDelete()
                }
            )
            HorizontalDivider(color = palette.border)
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Outlined.Info, contentDescription = null, tint = palette.text, modifier = Modifier.size(18.dp)) },
                text = { Text("File Info", fontSize = 13.sp, color = palette.text) },
                onClick = {
                    showContextMenu = false
                    onFileInfo()
                }
            )
        }
    }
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
    val language = remember(fileName) { EditorLanguage.fromFileName(fileName) }
    when (language) {
        EditorLanguage.KOTLIN -> {
            Box(
                modifier = Modifier
                    .size(15.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(
                        Brush.linearGradient(
                            colors = listOf(Color(0xFF7F52FF), Color(0xFFE44857), Color(0xFFF88909))
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text("K", fontSize = 9.5.sp, fontWeight = FontWeight.ExtraBold, color = Color.White, lineHeight = 10.sp)
            }
        }
        EditorLanguage.XML, EditorLanguage.HTML -> {
            Text(
                text = "</>",
                fontSize = 8.5.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color(0xFFEA580C),
                lineHeight = 10.sp
            )
        }
        EditorLanguage.GRADLE -> {
            Box(
                modifier = Modifier
                    .size(15.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(Color(0xFF0284C7)),
                contentAlignment = Alignment.Center
            ) {
                Text("G", fontSize = 9.5.sp, fontWeight = FontWeight.ExtraBold, color = Color.White, lineHeight = 10.sp)
            }
        }
        EditorLanguage.JAVA -> {
            Box(
                modifier = Modifier
                    .size(15.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(Color(0xFFB45309)),
                contentAlignment = Alignment.Center
            ) {
                Text("J", fontSize = 9.5.sp, fontWeight = FontWeight.Bold, color = Color.White, lineHeight = 10.sp)
            }
        }
        EditorLanguage.JAVASCRIPT -> {
            Box(
                modifier = Modifier
                    .size(15.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(Color(0xFFFACC15)),
                contentAlignment = Alignment.Center
            ) {
                Text("JS", fontSize = 7.sp, fontWeight = FontWeight.ExtraBold, color = Color(0xFF0F172A), lineHeight = 8.sp)
            }
        }
        EditorLanguage.TYPESCRIPT -> {
            Box(
                modifier = Modifier
                    .size(15.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(Color(0xFF2563EB)),
                contentAlignment = Alignment.Center
            ) {
                Text("TS", fontSize = 7.sp, fontWeight = FontWeight.ExtraBold, color = Color.White, lineHeight = 8.sp)
            }
        }
        EditorLanguage.PYTHON -> {
            Box(
                modifier = Modifier
                    .size(15.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(Color(0xFF0369A1)),
                contentAlignment = Alignment.Center
            ) {
                Text("Py", fontSize = 7.5.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFDE047), lineHeight = 8.sp)
            }
        }
        EditorLanguage.CSS -> {
            Box(
                modifier = Modifier
                    .size(15.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(Color(0xFF0EA5E9)),
                contentAlignment = Alignment.Center
            ) {
                Text("#", fontSize = 9.5.sp, fontWeight = FontWeight.ExtraBold, color = Color.White, lineHeight = 10.sp)
            }
        }
        EditorLanguage.JSON, EditorLanguage.YAML -> {
            Text(
                text = "{}",
                fontSize = 9.5.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color(0xFF7C3AED),
                lineHeight = 10.sp
            )
        }
        else -> {
            Icon(
                imageVector = Icons.Outlined.Description,
                contentDescription = null,
                tint = palette.gutterText,
                modifier = Modifier.size(15.dp)
            )
        }
    }
}
