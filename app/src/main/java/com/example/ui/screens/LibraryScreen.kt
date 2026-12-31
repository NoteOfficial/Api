package com.example.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.data.db.DownloadTaskEntity
import com.example.data.model.LibraryFilter
import com.example.data.model.MediaCategory
import com.example.data.model.formatBytes
import com.example.ui.components.GlassCard
import com.example.ui.components.PillTone
import com.example.ui.components.StatusPill
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanDim
import com.example.ui.theme.FrostHairline
import com.example.ui.theme.MintSignal
import com.example.ui.theme.NeonIris
import com.example.ui.theme.NeonIrisDim
import com.example.ui.theme.SlateElevated
import com.example.ui.theme.SlateGlass
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TextTertiary

@Composable
fun LibraryScreen(
    items: List<DownloadTaskEntity>,
    activeFilter: LibraryFilter,
    onSelectFilter: (LibraryFilter) -> Unit,
    onDelete: (DownloadTaskEntity) -> Unit,
    onNotify: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var pendingDelete by remember { mutableStateOf<DownloadTaskEntity?>(null) }

    val filteredItems = remember(items, activeFilter) {
        when (activeFilter) {
            LibraryFilter.ALL -> items
            LibraryFilter.VIDEOS -> items.filter { it.categoryEnum == MediaCategory.VIDEO }
            LibraryFilter.AUDIO -> items.filter { it.categoryEnum == MediaCategory.AUDIO }
            LibraryFilter.PHOTOS -> items.filter { it.categoryEnum == MediaCategory.IMAGE }
            LibraryFilter.SOURCE -> items.sortedBy { it.sourceName.lowercase() }
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text(
                text = "Media Library",
                style = MaterialTheme.typography.headlineSmall,
                color = TextPrimary
            )
            Text(
                text = "${items.size} exported file${if (items.size == 1) "" else "s"} in Scoped Storage",
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary
            )
        }

        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LibraryFilter.entries.forEach { filter ->
                    val selected = filter == activeFilter
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectFilter(filter) },
                        label = { Text(filter.label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ElectricCyanDim,
                            selectedLabelColor = ElectricCyan,
                            containerColor = SlateElevated,
                            labelColor = TextSecondary
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = selected,
                            borderColor = FrostHairline,
                            selectedBorderColor = ElectricCyan.copy(alpha = 0.55f)
                        ),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("library_filter_${filter.name.lowercase()}")
                    )
                }
            }
        }

        if (filteredItems.isEmpty()) {
            item {
                val previewPainter = if (LocalInspectionMode.current) {
                    painterResource(R.drawable.img_empty_media)
                } else null
                GlassCard(padding = 18.dp) {
                    AsyncImage(
                        model = R.drawable.img_empty_media,
                        contentDescription = "Empty media library illustration",
                        placeholder = previewPainter,
                        error = previewPainter,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(14.dp))
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = if (items.isEmpty()) "No saved media yet" else "No items match this filter",
                        style = MaterialTheme.typography.titleLarge,
                        color = TextPrimary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Completed downloads are saved via MediaStore to Movies/FluxFetch, Music/FluxFetch, or Pictures/FluxFetch.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                }
            }
        } else {
            items(filteredItems, key = { it.id }) { item ->
                LibraryItemCard(
                    item = item,
                    onPlay = { launchMediaAction(context, item, Intent.ACTION_VIEW, onNotify) },
                    onShare = { launchMediaAction(context, item, Intent.ACTION_SEND, onNotify) },
                    onReveal = {
                        onNotify("Saved at: ${item.exportedRelativePath ?: "App-private storage"}")
                    },
                    onDelete = { pendingDelete = item }
                )
            }
        }
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = SlateGlass,
            title = { Text("Delete media?", color = TextPrimary) },
            text = {
                Text(
                    "Remove \"${target.title}\" from your library and MediaStore?",
                    color = TextSecondary
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDelete(target)
                        pendingDelete = null
                    }
                ) {
                    Text("Delete", color = CrimsonAlert)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("Cancel", color = TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun LibraryItemCard(
    item: DownloadTaskEntity,
    onPlay: () -> Unit,
    onShare: () -> Unit,
    onReveal: () -> Unit,
    onDelete: () -> Unit
) {
    val isVideo = item.categoryEnum == MediaCategory.VIDEO
    val isImage = item.categoryEnum == MediaCategory.IMAGE
    GlassCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        when {
                            isImage -> MintSignal.copy(alpha = 0.16f)
                            isVideo -> ElectricCyanDim
                            else -> NeonIrisDim
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = when {
                        isImage -> Icons.Rounded.Image
                        isVideo -> Icons.Rounded.VideoFile
                        else -> Icons.Rounded.AudioFile
                    },
                    contentDescription = null,
                    tint = when {
                        isImage -> MintSignal
                        isVideo -> ElectricCyan
                        else -> NeonIris
                    },
                    modifier = Modifier.size(26.dp)
                )
                val previewModel: Any? = when {
                    isImage && !item.exportedUri.isNullOrBlank() -> Uri.parse(item.exportedUri)
                    item.thumbnailUrl.isNotBlank() -> item.thumbnailUrl.replace("&amp;", "&")
                    else -> null
                }
                if (previewModel != null) {
                    AsyncImage(
                        model = previewModel,
                        contentDescription = item.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StatusPill(
                        text = item.ext.uppercase(),
                        tone = when {
                            isImage -> PillTone.MINT
                            isVideo -> PillTone.CYAN
                            else -> PillTone.IRIS
                        }
                    )
                    StatusPill(text = formatBytes(item.downloadedBytes), tone = PillTone.MINT)
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = "${item.sourceName} · ${item.exportedRelativePath ?: "Exported"}",
            style = MaterialTheme.typography.labelSmall,
            color = TextTertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        Spacer(modifier = Modifier.height(4.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onPlay,
                modifier = Modifier.testTag("library_play_${item.id}")
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = "Play media", tint = MintSignal)
            }
            IconButton(
                onClick = onShare,
                modifier = Modifier.testTag("library_share_${item.id}")
            ) {
                Icon(Icons.Rounded.Share, contentDescription = "Share media", tint = ElectricCyan)
            }
            IconButton(
                onClick = onReveal,
                modifier = Modifier.testTag("library_reveal_${item.id}")
            ) {
                Icon(Icons.Rounded.FolderOpen, contentDescription = "Reveal file location", tint = TextSecondary)
            }
            IconButton(
                onClick = onDelete,
                modifier = Modifier.testTag("library_delete_${item.id}")
            ) {
                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete media", tint = CrimsonAlert)
            }
        }
    }
}

private fun launchMediaAction(
    context: Context,
    item: DownloadTaskEntity,
    action: String,
    onNotify: (String) -> Unit
) {
    val uriString = item.exportedUri
    if (uriString.isNullOrBlank()) {
        onNotify("No MediaStore URI available for this item.")
        return
    }
    val uri = Uri.parse(uriString)
    val intent = if (action == Intent.ACTION_SEND) {
        Intent(Intent.ACTION_SEND).apply {
            type = item.mimeType.ifBlank { "video/*" }
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    } else {
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, item.mimeType.ifBlank { "video/*" })
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, if (action == Intent.ACTION_SEND) "Share media" else "Open with"))
    }.onFailure {
        onNotify("No compatible app found to handle this media file.")
    }
}
