package com.example.ui.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Queue
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.data.db.DownloadTaskEntity
import com.example.data.model.AppSettings
import com.example.data.model.DeviceGuardStatus
import com.example.data.model.DownloadStatus
import com.example.data.model.MediaCategory
import com.example.data.model.formatBytes
import com.example.data.model.formatEta
import com.example.data.model.formatSpeed
import com.example.ui.components.GlassCard
import com.example.ui.components.PillTone
import com.example.ui.components.StatusPill
import com.example.ui.theme.AmberHold
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.FrostHairline
import com.example.ui.theme.LocalFluxVisualPrefs
import com.example.ui.theme.MintSignal
import com.example.ui.theme.NeonIris
import com.example.ui.theme.ObsidianDeep
import com.example.ui.theme.SlateElevated
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TextTertiary

@Composable
fun QueueScreen(
    tasks: List<DownloadTaskEntity>,
    settings: AppSettings,
    guardStatus: DeviceGuardStatus,
    onWifiOnlyChange: (Boolean) -> Unit,
    onPause: (Long) -> Unit,
    onResume: (Long) -> Unit,
    onCancel: (Long) -> Unit,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
    onRetryFailed: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeCount = tasks.count { it.statusEnum.isActive }
    val failedCount = tasks.count { it.statusEnum == DownloadStatus.FAILED }
    val pausedOrFailedCount = tasks.count {
        it.statusEnum == DownloadStatus.PAUSED || it.statusEnum == DownloadStatus.FAILED
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text(
                text = "Download Queue",
                style = MaterialTheme.typography.headlineSmall,
                color = TextPrimary
            )
            Text(
                text = "StateFlow live telemetry with crash recovery & foreground sync",
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary
            )
        }

        // Concurrency & Guard Header Card
        item {
            GlassCard(accentGlow = activeCount > 0) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Active Slots",
                            style = MaterialTheme.typography.labelLarge,
                            color = TextSecondary
                        )
                        Text(
                            text = "$activeCount / ${guardStatus.effectiveMaxConcurrency} running",
                            style = MaterialTheme.typography.titleLarge,
                            color = TextPrimary
                        )
                    }
                    val tone = when {
                        guardStatus.pauseReason != null -> PillTone.AMBER
                        guardStatus.thermalThrottled -> PillTone.CRIMSON
                        activeCount > 0 -> PillTone.CYAN
                        else -> PillTone.MINT
                    }
                    StatusPill(
                        text = when {
                            guardStatus.pauseReason != null -> "GUARD HOLD"
                            guardStatus.thermalThrottled -> "THERMAL 1X"
                            activeCount > 0 -> "SYNCING"
                            else -> "READY"
                        },
                        tone = tone
                    )
                }

                if (guardStatus.pauseReason != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(AmberHold.copy(alpha = 0.14f))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = if (guardStatus.thermalThrottled) Icons.Rounded.Thermostat else Icons.Rounded.BatteryAlert,
                            contentDescription = null,
                            tint = AmberHold,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = guardStatus.pauseReason,
                            style = MaterialTheme.typography.bodyMedium,
                            color = AmberHold
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Wi-Fi Only quick toggle
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Wifi,
                            contentDescription = null,
                            tint = if (settings.wifiOnly) ElectricCyan else TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Wi-Fi Only Transfers",
                            style = MaterialTheme.typography.bodyLarge,
                            color = TextPrimary
                        )
                    }
                    Switch(
                        checked = settings.wifiOnly,
                        onCheckedChange = onWifiOnlyChange,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = ObsidianDeep,
                            checkedTrackColor = ElectricCyan,
                            uncheckedTrackColor = SlateElevated
                        ),
                        modifier = Modifier.testTag("queue_wifi_only_switch")
                    )
                }

                if (tasks.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = onPauseAll,
                            enabled = activeCount > 0,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("pause_all_button"),
                            border = BorderStroke(1.dp, FrostHairline),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimary)
                        ) {
                            Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Pause All")
                        }
                        OutlinedButton(
                            onClick = onResumeAll,
                            enabled = pausedOrFailedCount > 0,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("resume_all_button"),
                            border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.45f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = ElectricCyan)
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Resume All")
                        }
                    }
                    if (failedCount > 0) {
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = onRetryFailed,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("retry_failed_button"),
                            border = BorderStroke(1.dp, AmberHold.copy(alpha = 0.55f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = AmberHold)
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Retry Failed ($failedCount)")
                        }
                    }
                }
            }
        }

        if (tasks.isEmpty()) {
            item {
                GlassCard(padding = 28.dp) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(60.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(SlateElevated),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Queue,
                                contentDescription = null,
                                tint = ElectricCyan,
                                modifier = Modifier.size(30.dp)
                            )
                        }
                        Text(
                            text = "Queue is clear",
                            style = MaterialTheme.typography.titleLarge,
                            color = TextPrimary
                        )
                        Text(
                            text = "Inspect a link on Home or share one from another app to start downloading.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary
                        )
                    }
                }
            }
        } else {
            items(tasks, key = { it.id }) { task ->
                QueueTaskCard(
                    task = task,
                    onPause = { onPause(task.id) },
                    onResume = { onResume(task.id) },
                    onCancel = { onCancel(task.id) }
                )
            }
        }
    }
}

@Composable
private fun QueueTaskCard(
    task: DownloadTaskEntity,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit
) {
    val visualPrefs = LocalFluxVisualPrefs.current
    val status = task.statusEnum
    val rawTarget = if (status == DownloadStatus.FAILED && task.downloadedBytes == 0L) 0f else task.progress.coerceIn(0f, 1f)
    val smoothedProgress by animateFloatAsState(
        targetValue = rawTarget,
        label = "task_progress_${task.id}"
    )

    val (pillTone, barColor) = when (status) {
        DownloadStatus.DOWNLOADING -> PillTone.CYAN to ElectricCyan
        DownloadStatus.MERGING, DownloadStatus.EXPORTING -> PillTone.IRIS to NeonIris
        DownloadStatus.INSPECTING -> PillTone.CYAN to ElectricCyan
        DownloadStatus.PAUSED -> PillTone.AMBER to AmberHold
        DownloadStatus.FAILED -> PillTone.CRIMSON to CrimsonAlert
        DownloadStatus.COMPLETED -> PillTone.MINT to MintSignal
        else -> PillTone.NEUTRAL to TextTertiary
    }

    GlassCard(accentGlow = status.isActive && !visualPrefs.reducedMotion) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            StatusPill(text = status.label.uppercase(), tone = pillTone)
            Text(
                text = task.formatLabel,
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (status == DownloadStatus.DOWNLOADING || status == DownloadStatus.MERGING) {
                Text(
                    text = "${(smoothedProgress * 100).toInt()}%",
                    style = MaterialTheme.typography.labelMedium,
                    color = barColor
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(SlateElevated),
                contentAlignment = Alignment.Center
            ) {
                val cat = task.categoryEnum
                Icon(
                    imageVector = when (cat) {
                        MediaCategory.IMAGE -> Icons.Rounded.Image
                        MediaCategory.VIDEO -> Icons.Rounded.VideoFile
                        MediaCategory.AUDIO -> Icons.Rounded.AudioFile
                    },
                    contentDescription = null,
                    tint = when (cat) {
                        MediaCategory.IMAGE -> MintSignal
                        MediaCategory.VIDEO -> ElectricCyan
                        MediaCategory.AUDIO -> NeonIris
                    },
                    modifier = Modifier.size(22.dp)
                )
                if (task.thumbnailUrl.isNotBlank()) {
                    AsyncImage(
                        model = task.thumbnailUrl.replace("&amp;", "&"),
                        contentDescription = task.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = task.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = task.sourceName,
                    style = MaterialTheme.typography.labelSmall,
                    color = TextTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (status == DownloadStatus.INSPECTING) {
            LinearProgressIndicator(
                color = barColor,
                trackColor = Color(0x1AFFFFFF),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(999.dp))
            )
        } else {
            LinearProgressIndicator(
                progress = { smoothedProgress },
                color = barColor,
                trackColor = Color(0x1AFFFFFF),
                strokeCap = StrokeCap.Round,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(999.dp))
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            val metrics = buildString {
                append(formatBytes(task.downloadedBytes))
                if (task.totalBytes > 0L) append(" / ${formatBytes(task.totalBytes)}")
                if (task.speedBytesPerSec > 1.0) append(" · ${formatSpeed(task.speedBytesPerSec)}")
                if (task.etaSeconds >= 0 && status == DownloadStatus.DOWNLOADING) {
                    append(" · ${formatEta(task.etaSeconds)}")
                }
            }
            Text(
                text = metrics,
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                when (status) {
                    DownloadStatus.DOWNLOADING, DownloadStatus.INSPECTING, DownloadStatus.QUEUED -> {
                        IconButton(
                            onClick = onPause,
                            modifier = Modifier.testTag("pause_task_${task.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Pause,
                                contentDescription = "Pause download",
                                tint = AmberHold
                            )
                        }
                    }
                    DownloadStatus.PAUSED -> {
                        IconButton(
                            onClick = onResume,
                            modifier = Modifier.testTag("resume_task_${task.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = "Resume download",
                                tint = ElectricCyan
                            )
                        }
                    }
                    DownloadStatus.FAILED -> {
                        IconButton(
                            onClick = onResume,
                            modifier = Modifier.testTag("retry_task_${task.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Retry download",
                                tint = ElectricCyan
                            )
                        }
                    }
                    else -> Unit
                }
                IconButton(
                    onClick = onCancel,
                    modifier = Modifier.testTag("cancel_task_${task.id}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Cancel,
                        contentDescription = "Cancel download",
                        tint = CrimsonAlert
                    )
                }
            }
        }

        if (!task.errorMessage.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = buildString {
                    if (!task.errorCode.isNullOrBlank()) append("${task.errorCode}: ")
                    append(task.errorMessage)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (status == DownloadStatus.FAILED) CrimsonAlert else AmberHold
            )
        }
    }
}
