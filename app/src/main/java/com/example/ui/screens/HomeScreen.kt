package com.example.ui.screens

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Collections
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DynamicFeed
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Merge
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import com.example.R
import com.example.data.model.AppSettings
import com.example.data.model.MediaFormatOption
import com.example.data.model.MediaGalleryItem
import com.example.data.model.StoragePreflightResult
import com.example.data.model.formatBytes
import com.example.data.model.formatDuration
import com.example.ui.FluxFetchViewModel
import com.example.ui.InspectionUiState
import com.example.ui.components.FluxErrorCard
import com.example.ui.components.GalleryMultiSelectCard
import com.example.ui.components.GlassCard
import com.example.ui.components.PillTone
import com.example.ui.components.StatusPill
import com.example.ui.theme.SlateGlass
import com.example.ui.theme.AmberHold
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanDim
import com.example.ui.theme.FrostHairline
import com.example.ui.theme.LocalFluxVisualPrefs
import com.example.ui.theme.MintSignal
import com.example.ui.theme.NeonIris
import com.example.ui.theme.ObsidianDeep
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.SlateElevated
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TextTertiary

@Composable
fun HomeScreen(
    urlInput: String,
    inspectionState: InspectionUiState,
    settings: AppSettings,
    engineName: String,
    isChaquopyBundled: Boolean,
    onUrlChanged: (String) -> Unit,
    onInspect: () -> Unit,
    onSelectFormat: (MediaFormatOption) -> Unit,
    onToggleGalleryItem: (String) -> Unit,
    onSelectAllGallery: () -> Unit,
    onClearGallerySelection: () -> Unit,
    onDownloadSelectedGallery: () -> Unit,
    onDownloadAllGallery: () -> Unit,
    onDownloadSingleGalleryItem: (MediaGalleryItem) -> Unit,
    onBatchInspectLinks: (String) -> Unit,
    onDownloadClick: () -> Unit,
    onNotify: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val visualPrefs = LocalFluxVisualPrefs.current
    val scrollState = rememberScrollState()
    var clipboardHintUrl by remember { mutableStateOf<String?>(null) }
    var showBatchDialog by remember { mutableStateOf(false) }
    var batchText by remember { mutableStateOf("") }

    DisposableEffect(lifecycleOwner, settings.autoClipboardCheck, urlInput) {
        if (!settings.autoClipboardCheck) {
            clipboardHintUrl = null
            return@DisposableEffect onDispose { }
        }
        val checkClip = {
            val candidate = readClipboardUrl(context)
            clipboardHintUrl = candidate?.takeIf { it != urlInput.trim() }
        }
        checkClip()
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) checkClip()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Hero Header Card
        HeroBannerCard(
            engineName = engineName,
            isChaquopyBundled = isChaquopyBundled
        )

        // Unified URL Intake Card
        GlassCard(accentGlow = true) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Link,
                    contentDescription = null,
                    tint = ElectricCyan,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = "Unified Link Intake",
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary
                )
                Spacer(modifier = Modifier.weight(1f))
                StatusPill(
                    text = if (isChaquopyBundled) "YT-DLP" else "DIRECT",
                    tone = if (isChaquopyBundled) PillTone.MINT else PillTone.CYAN
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            OutlinedTextField(
                value = urlInput,
                onValueChange = onUrlChanged,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("url_input_field"),
                placeholder = {
                    Text(
                        text = "YouTube, TikTok, IG, FB photo/video or direct link…",
                        color = TextTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = TextPrimary),
                trailingIcon = {
                    if (urlInput.isNotEmpty()) {
                        IconButton(
                            onClick = { onUrlChanged("") },
                            modifier = Modifier.testTag("clear_url_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Clear link",
                                tint = TextSecondary
                            )
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Go
                ),
                keyboardActions = KeyboardActions(onGo = { onInspect() }),
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = ElectricCyan,
                    unfocusedBorderColor = FrostHairline,
                    focusedContainerColor = ObsidianDeep.copy(alpha = 0.65f),
                    unfocusedContainerColor = ObsidianDeep.copy(alpha = 0.45f),
                    cursorColor = ElectricCyan
                )
            )

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = SlateElevated,
                    border = BorderStroke(1.dp, FrostHairline),
                    modifier = Modifier
                        .height(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable {
                            val clip = readClipboardUrl(context)
                            if (clip != null) {
                                onUrlChanged(clip)
                                onNotify("Link pasted from clipboard.")
                            } else {
                                onNotify("No http/https URL found in clipboard.")
                            }
                        }
                        .testTag("paste_clipboard_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentPaste,
                            contentDescription = "Check clipboard",
                            tint = ElectricCyan,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Paste",
                            style = MaterialTheme.typography.labelLarge,
                            color = TextPrimary
                        )
                    }
                }

                Button(
                    onClick = onInspect,
                    enabled = inspectionState !is InspectionUiState.Loading,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("inspect_link_button"),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ElectricCyan,
                        contentColor = ObsidianDeep
                    )
                ) {
                    if (inspectionState is InspectionUiState.Loading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = ObsidianDeep
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Inspecting…", fontWeight = FontWeight.SemiBold)
                    } else {
                        Text(
                            text = stringResource(R.string.action_inspect),
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Supported platforms + Batch Links button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = { showBatchDialog = true },
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("open_batch_links_button"),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, NeonIris.copy(alpha = 0.55f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = NeonIris)
                ) {
                    Icon(Icons.Rounded.DynamicFeed, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Batch Links", style = MaterialTheme.typography.labelLarge)
                }
                StatusPill(text = "YouTube", tone = PillTone.CYAN)
                StatusPill(text = "TikTok + Slides", tone = PillTone.MINT)
                StatusPill(text = "IG Photos", tone = PillTone.IRIS)
                StatusPill(text = "FB Public", tone = PillTone.CYAN)
            }

            if (settings.autoClipboardCheck && clipboardHintUrl != null) {
                val hintUrl = clipboardHintUrl!!
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = ElectricCyanDim,
                    border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            onUrlChanged(hintUrl)
                            clipboardHintUrl = null
                            onNotify("Filled link from clipboard.")
                        }
                        .testTag("clipboard_hint_chip")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentPaste,
                            contentDescription = "Use clipboard link",
                            tint = ElectricCyan,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Tap to use: $hintUrl",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        // Dynamic Inspection State
        AnimatedVisibility(
            visible = inspectionState is InspectionUiState.Error,
            enter = if (visualPrefs.reducedMotion) fadeIn() else fadeIn() + slideInVertically(
                animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow)
            ) { it / 6 }
        ) {
            val err = inspectionState as? InspectionUiState.Error
            if (err != null) {
                FluxErrorCard(
                    code = err.code,
                    message = err.message,
                    onRetry = if (err.code.retryable) onInspect else null
                )
            }
        }

        AnimatedVisibility(
            visible = inspectionState is InspectionUiState.Success,
            enter = if (visualPrefs.reducedMotion) fadeIn() else fadeIn() + slideInVertically(
                animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow)
            ) { it / 6 }
        ) {
            val success = inspectionState as? InspectionUiState.Success
            if (success != null) {
                PreviewAndFormatCard(
                    state = success,
                    onSelectFormat = onSelectFormat,
                    onToggleGalleryItem = onToggleGalleryItem,
                    onSelectAllGallery = onSelectAllGallery,
                    onClearGallerySelection = onClearGallerySelection,
                    onDownloadSelectedGallery = onDownloadSelectedGallery,
                    onDownloadAllGallery = onDownloadAllGallery,
                    onDownloadSingleGalleryItem = onDownloadSingleGalleryItem,
                    onDownloadClick = onDownloadClick
                )
            }
        }

        // Ownership & Runtime Guard Notice Card
        GlassCard(padding = 14.dp, containerColor = SlateElevated.copy(alpha = 0.55f)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top
            ) {
                Icon(
                    imageVector = Icons.Rounded.Security,
                    contentDescription = null,
                    tint = MintSignal,
                    modifier = Modifier.size(18.dp).padding(top = 2.dp)
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.ownership_notice),
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextPrimary
                    )
                    Text(
                        text = "DRM/paid/private streams are unsupported without permission. Media exports cleanly via MediaStore (Movies, Music, Pictures).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                }
            }
        }

        // Compact Architecture Snapshot
        GlassCard(padding = 14.dp) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Info,
                    contentDescription = null,
                    tint = NeonIris,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "Engine & Limits",
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StatusPill(text = "Scoped Storage", tone = PillTone.MINT)
                StatusPill(text = "1.5x Preflight", tone = PillTone.CYAN)
                StatusPill(text = "Keystore Vault", tone = PillTone.IRIS)
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = if (isChaquopyBundled) {
                    "Chaquopy + yt-dlp is bundled in this build for YouTube, TikTok, and supported public links. Transfers stay in private storage and export cleanly via MediaStore (Movies/Music)."
                } else {
                    "Direct HTTP streaming + Android MediaStore export active. Build with Chaquopy enabled to extract social-platform links."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary
            )
        }

        Spacer(modifier = Modifier.height(12.dp))
    }

    if (showBatchDialog) {
        AlertDialog(
            onDismissRequest = { showBatchDialog = false },
            containerColor = SlateGlass,
            title = { Text("Batch Links Queue", color = TextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Paste up to 15 public video or photo links (one per line). FluxFetch will inspect each link and queue your default quality or all carousel photos.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                    OutlinedTextField(
                        value = batchText,
                        onValueChange = { batchText = it },
                        placeholder = { Text("https://...\nhttps://...", color = TextTertiary) },
                        minLines = 4,
                        maxLines = 8,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("batch_links_input"),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = ElectricCyan,
                            unfocusedBorderColor = FrostHairline,
                            focusedContainerColor = ObsidianDeep,
                            unfocusedContainerColor = ObsidianDeep,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onBatchInspectLinks(batchText)
                        showBatchDialog = false
                        batchText = ""
                    },
                    enabled = batchText.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = ElectricCyan, contentColor = ObsidianDeep),
                    modifier = Modifier.testTag("batch_links_submit_button")
                ) {
                    Text("Inspect & Queue", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showBatchDialog = false }) {
                    Text("Cancel", color = TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun HeroBannerCard(
    engineName: String,
    isChaquopyBundled: Boolean
) {
    val previewPainter = if (LocalInspectionMode.current) {
        painterResource(R.drawable.img_flux_hero)
    } else {
        null
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(16f / 7.8f)
            .clip(RoundedCornerShape(24.dp))
            .background(ObsidianDeep)
    ) {
        AsyncImage(
            model = R.drawable.img_flux_hero,
            contentDescription = "FluxFetch hero backdrop",
            placeholder = previewPainter,
            error = previewPainter,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            ObsidianVoid.copy(alpha = 0.28f),
                            ObsidianVoid.copy(alpha = 0.86f)
                        )
                    )
                )
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(18.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = ElectricCyanDim,
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.4f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Bolt,
                            contentDescription = null,
                            tint = ElectricCyan,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = stringResource(R.string.edition_label),
                            style = MaterialTheme.typography.labelMedium,
                            color = ElectricCyan
                        )
                    }
                }
                StatusPill(
                    text = if (isChaquopyBundled) "Chaquopy Ready" else "Direct Engine",
                    tone = if (isChaquopyBundled) PillTone.MINT else PillTone.IRIS
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.displaySmall,
                    color = TextPrimary
                )
                Text(
                    text = stringResource(R.string.app_tagline),
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "$engineName • By ${stringResource(R.string.brand_creator)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = ElectricCyan.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun PreviewAndFormatCard(
    state: InspectionUiState.Success,
    onSelectFormat: (MediaFormatOption) -> Unit,
    onToggleGalleryItem: (String) -> Unit,
    onSelectAllGallery: () -> Unit,
    onClearGallerySelection: () -> Unit,
    onDownloadSelectedGallery: () -> Unit,
    onDownloadAllGallery: () -> Unit,
    onDownloadSingleGalleryItem: (MediaGalleryItem) -> Unit,
    onDownloadClick: () -> Unit
) {
    val info = state.result
    val selected = state.selectedFormat
    val preflight = state.preflight
    val hasFormats = info.formats.isNotEmpty() && selected != null
    val hasGallery = info.galleryItems.isNotEmpty()
    var showGalleryTab by remember(info.normalizedUrl, hasFormats) {
        mutableStateOf(!hasFormats && hasGallery)
    }

    GlassCard(accentGlow = true) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        when {
                            !hasFormats && hasGallery -> MintSignal.copy(alpha = 0.16f)
                            selected?.hasVideo == true -> ElectricCyanDim
                            else -> NeonIris.copy(alpha = 0.2f)
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (info.thumbnailUrl.isNotBlank()) {
                    AsyncImage(
                        model = info.thumbnailUrl,
                        contentDescription = info.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = when {
                            !hasFormats && hasGallery -> Icons.Rounded.Image
                            selected?.hasVideo == true -> Icons.Rounded.VideoFile
                            else -> Icons.Rounded.AudioFile
                        },
                        contentDescription = null,
                        tint = when {
                            !hasFormats && hasGallery -> MintSignal
                            selected?.hasVideo == true -> ElectricCyan
                            else -> NeonIris
                        },
                        modifier = Modifier.size(28.dp)
                    )
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = info.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${info.sourceName} • ${if (info.durationSec > 0) formatDuration(info.durationSec) else info.mediaKind.replaceFirstChar { it.uppercase() }}",
                        style = MaterialTheme.typography.labelMedium,
                        color = TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (hasGallery) {
                        StatusPill(
                            text = "${info.galleryItems.size} ${if (info.galleryItems.size == 1) "photo" else "photos"}",
                            tone = PillTone.MINT
                        )
                    }
                }
            }
        }

        if (hasFormats && hasGallery) {
            Spacer(modifier = Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !showGalleryTab,
                    onClick = { showGalleryTab = false },
                    label = { Text("Formats (${info.formats.size})") },
                    leadingIcon = { Icon(Icons.Rounded.VideoFile, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = ElectricCyanDim,
                        selectedLabelColor = ElectricCyan,
                        selectedLeadingIconColor = ElectricCyan,
                        containerColor = SlateElevated,
                        labelColor = TextSecondary
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = !showGalleryTab,
                        borderColor = FrostHairline,
                        selectedBorderColor = ElectricCyan.copy(alpha = 0.55f)
                    ),
                    modifier = Modifier.height(48.dp).testTag("preview_tab_formats")
                )
                FilterChip(
                    selected = showGalleryTab,
                    onClick = { showGalleryTab = true },
                    label = { Text("Photos (${info.galleryItems.size})") },
                    leadingIcon = { Icon(Icons.Rounded.Collections, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MintSignal.copy(alpha = 0.18f),
                        selectedLabelColor = MintSignal,
                        selectedLeadingIconColor = MintSignal,
                        containerColor = SlateElevated,
                        labelColor = TextSecondary
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = showGalleryTab,
                        borderColor = FrostHairline,
                        selectedBorderColor = MintSignal.copy(alpha = 0.55f)
                    ),
                    modifier = Modifier.height(48.dp).testTag("preview_tab_photos")
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        if (showGalleryTab && hasGallery) {
            GalleryMultiSelectCard(
                items = info.galleryItems,
                selectedIds = state.selectedGalleryIds,
                onToggleItem = onToggleGalleryItem,
                onSelectAll = onSelectAllGallery,
                onClearSelection = onClearGallerySelection,
                onDownloadSelected = onDownloadSelectedGallery,
                onDownloadAll = onDownloadAllGallery,
                onDownloadSingle = onDownloadSingleGalleryItem
            )
        } else if (hasFormats && selected != null) {
            Text(
                text = "Format & Stream Mode",
                style = MaterialTheme.typography.labelLarge,
                color = TextSecondary
            )
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                info.formats.forEach { fmt ->
                    val isSelected = fmt.formatId == selected.formatId
                    FilterChip(
                        selected = isSelected,
                        onClick = { onSelectFormat(fmt) },
                        label = {
                            Text(
                                text = if (fmt.requiresMerge) "${fmt.label} · Merge" else fmt.label,
                                style = MaterialTheme.typography.labelMedium
                            )
                        },
                        leadingIcon = if (fmt.requiresMerge) {
                            {
                                Icon(
                                    imageVector = Icons.Rounded.Merge,
                                    contentDescription = "Requires merge",
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        } else null,
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ElectricCyanDim,
                            selectedLabelColor = ElectricCyan,
                            selectedLeadingIconColor = AmberHold,
                            containerColor = SlateElevated,
                            labelColor = TextSecondary
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = isSelected,
                            borderColor = FrostHairline,
                            selectedBorderColor = ElectricCyan.copy(alpha = 0.55f)
                        ),
                        modifier = Modifier.height(48.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            StoragePreflightBar(preflight = preflight)
            Spacer(modifier = Modifier.height(14.dp))

            Button(
                onClick = onDownloadClick,
                enabled = preflight.hasEnoughSpace,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("start_download_button"),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MintSignal,
                    contentColor = ObsidianDeep,
                    disabledContainerColor = SlateElevated,
                    disabledContentColor = TextTertiary
                )
            ) {
                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (preflight.hasEnoughSpace) "Queue Download" else "Insufficient Storage",
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun StoragePreflightBar(preflight: StoragePreflightResult) {
    val ratio = if (preflight.freeBytes > 0L) {
        (preflight.requiredBytes.toFloat() / preflight.freeBytes.toFloat()).coerceIn(0.05f, 1f)
    } else 1f
    val animatedRatio by animateFloatAsState(targetValue = ratio, label = "preflight_bar")
    val barColor = if (preflight.hasEnoughSpace) MintSignal else CrimsonAlert

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Storage,
                    contentDescription = null,
                    tint = barColor,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "1.5x Storage Preflight",
                    style = MaterialTheme.typography.labelLarge,
                    color = TextPrimary
                )
            }
            Text(
                text = "${formatBytes(preflight.freeBytes)} free",
                style = MaterialTheme.typography.labelMedium,
                color = barColor
            )
        }

        LinearProgressIndicator(
            progress = { animatedRatio },
            color = barColor,
            trackColor = Color(0x1FFFFFFF),
            strokeCap = StrokeCap.Round,
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(999.dp))
        )

        val detail = if (preflight.estimatedBytes > 0L) {
            "Est. ${formatBytes(preflight.estimatedBytes)} · Requires ${formatBytes(preflight.requiredBytes)} headroom"
        } else {
            "Size unknown · Baseline ${formatBytes(preflight.requiredBytes)} free required"
        }
        Text(
            text = detail,
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary
        )
    }
}

private fun readClipboardUrl(context: Context): String? {
    return runCatching {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return null
        val clip = cm.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        val text = clip.getItemAt(0).coerceToText(context)?.toString()
        FluxFetchViewModel.extractFirstUrl(text)
    }.getOrNull()
}
