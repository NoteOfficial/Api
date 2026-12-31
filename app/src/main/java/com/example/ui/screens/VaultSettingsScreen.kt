package com.example.ui.screens

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Login
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.AppSettings
import com.example.data.model.CompatibilityStatus
import com.example.data.model.DiagnosticLogEntry
import com.example.data.model.formatBytes
import com.example.data.security.CookiePlatform
import com.example.data.security.NormalizedCookie
import com.example.data.security.VaultHealthReport
import com.example.ui.components.CookieCaptureDialog
import com.example.ui.components.CookieImportDialog
import com.example.ui.components.GlassCard
import com.example.ui.components.PillTone
import com.example.ui.components.StatusPill
import com.example.ui.components.VaultProfileEditDialog
import com.example.ui.theme.AmberHold
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanDim
import com.example.ui.theme.FrostHairline
import com.example.ui.theme.LocalFluxVisualPrefs
import com.example.ui.theme.MintSignal
import com.example.ui.theme.NeonIris
import com.example.ui.theme.ObsidianDeep
import com.example.ui.theme.SlateElevated
import com.example.ui.theme.SlateGlass
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TextTertiary

@Composable
fun VaultSettingsScreen(
    settings: AppSettings,
    vaultSummary: String,
    vaultHealth: VaultHealthReport,
    tempUsageBytes: Long,
    compatibilityStatus: CompatibilityStatus,
    isCheckingManifest: Boolean,
    logs: List<DiagnosticLogEntry>,
    onToggleCookieVault: (Boolean) -> Unit,
    onSaveCookies: (String, String?, Boolean) -> Unit,
    onMergeCapturedCookies: (CookiePlatform, List<NormalizedCookie>) -> Unit,
    onVerifyVault: () -> Unit,
    onUpdateProfileName: (String) -> Unit,
    onClearCookies: () -> Unit,
    onConcurrencyChange: (Int) -> Unit,
    onSpeedCapChange: (Int) -> Unit,
    onSignatureRgbChange: (Boolean) -> Unit,
    onAutoClipboardChange: (Boolean) -> Unit,
    onWifiOnlyChange: (Boolean) -> Unit,
    onDefaultQualityChange: (com.example.data.model.DefaultQualityPreference) -> Unit,
    onManifestUrlChange: (String) -> Unit,
    onCheckManifest: () -> Unit,
    onCleanTemp: () -> Unit,
    onBuildLogIntent: () -> Intent,
    onNotify: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val visualPrefs = LocalFluxVisualPrefs.current
    var showCookieDialog by remember { mutableStateOf(false) }
    var showProfileDialog by remember { mutableStateOf(false) }
    var capturePlatform by remember { mutableStateOf<CookiePlatform?>(null) }
    var showChecklist by remember { mutableStateOf(false) }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                val content = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (content.isBlank()) {
                    onNotify("Selected cookie file is empty.")
                } else {
                    onSaveCookies(content, null, vaultHealth.entryCount > 0)
                }
            }.onFailure {
                onNotify("Could not read selected cookie file.")
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Column {
            Text(
                text = "Vault & Settings",
                style = MaterialTheme.typography.headlineSmall,
                color = TextPrimary
            )
            Text(
                text = "Encrypted Cookie Vault, engine guards & maintenance",
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary
            )
        }

        // Encrypted Cookie Vault Card
        GlassCard(accentGlow = settings.cookieVaultEnabled) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.Lock, contentDescription = null, tint = NeonIris, modifier = Modifier.size(20.dp))
                Text(
                    text = "Encrypted Cookie Vault",
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary,
                    modifier = Modifier.weight(1f)
                )
                StatusPill(
                    text = if (settings.cookieVaultEnabled) "ACTIVE" else "OFF",
                    tone = if (settings.cookieVaultEnabled) PillTone.IRIS else PillTone.NEUTRAL
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    StatusPill(text = "Profile: ${settings.vaultProfileName}", tone = PillTone.CYAN)
                    if (vaultHealth.expiredCount > 0) {
                        StatusPill(text = "${vaultHealth.expiredCount} expired", tone = PillTone.AMBER)
                    }
                }
                IconButton(
                    onClick = { showProfileDialog = true },
                    modifier = Modifier.testTag("vault_edit_profile_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = "Edit vault profile name",
                        tint = ElectricCyan,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Text(
                text = "AES-256-GCM encrypted with Android Keystore inside noBackupFilesDir. Sign in once per platform or import Netscape/JSON cookies for accounts you own.",
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary
            )

            Spacer(modifier = Modifier.height(8.dp))
            Text("Platform Sessions", style = MaterialTheme.typography.labelLarge, color = TextSecondary)
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                vaultHealth.platformStatuses.forEach { st ->
                    val tone = when {
                        st.cookieCount > 0 && st.expiredCount == st.cookieCount -> PillTone.AMBER
                        st.hasAuthHint -> PillTone.MINT
                        st.cookieCount > 0 -> PillTone.CYAN
                        else -> PillTone.NEUTRAL
                    }
                    val label = when {
                        st.cookieCount > 0 && st.expiredCount == st.cookieCount -> "${st.platform.displayName}: EXP"
                        st.hasAuthHint -> "${st.platform.displayName}: READY"
                        st.cookieCount > 0 -> "${st.platform.displayName}: ${st.cookieCount}"
                        else -> "${st.platform.displayName}: —"
                    }
                    StatusPill(text = label, tone = tone)
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            Text("Sign In & Capture (Your Own Account)", style = MaterialTheme.typography.labelLarge, color = TextSecondary)
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CookiePlatform.entries.forEach { platform ->
                    OutlinedButton(
                        onClick = { capturePlatform = platform },
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("vault_signin_${platform.id}"),
                        border = BorderStroke(1.dp, NeonIris.copy(alpha = 0.5f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimary)
                    ) {
                        Icon(Icons.Rounded.Login, contentDescription = null, tint = NeonIris, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(platform.displayName, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            SettingsSwitchRow(
                title = "Enable Cookie Vault",
                subtitle = "Stored: $vaultSummary",
                checked = settings.cookieVaultEnabled,
                onCheckedChange = onToggleCookieVault,
                testTag = "vault_enable_switch"
            )

            Spacer(modifier = Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { showCookieDialog = true },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("vault_import_button"),
                    border = BorderStroke(1.dp, NeonIris.copy(alpha = 0.55f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimary)
                ) {
                    Text("Paste Cookies", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }
                OutlinedButton(
                    onClick = {
                        filePicker.launch(arrayOf("text/plain", "application/json", "text/*", "*/*"))
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("vault_file_import_button"),
                    border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.45f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = ElectricCyan)
                ) {
                    Icon(Icons.Rounded.FileOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Import File", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onVerifyVault,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("vault_verify_button"),
                    border = BorderStroke(1.dp, MintSignal.copy(alpha = 0.45f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MintSignal)
                ) {
                    Icon(Icons.Rounded.VerifiedUser, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Verify Vault", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }
                OutlinedButton(
                    onClick = onClearCookies,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("vault_clear_button"),
                    border = BorderStroke(1.dp, CrimsonAlert.copy(alpha = 0.4f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = CrimsonAlert)
                ) {
                    Icon(Icons.Rounded.DeleteForever, contentDescription = "Clear cookies", modifier = Modifier.size(18.dp))
                }
            }
        }

        // Performance & Visuals Card
        GlassCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.Speed, contentDescription = null, tint = ElectricCyan, modifier = Modifier.size(20.dp))
                Text("Performance & Display", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
            }

            Spacer(modifier = Modifier.height(12.dp))
            Text("Max Concurrency (1–4)", style = MaterialTheme.typography.labelLarge, color = TextSecondary)
            Spacer(modifier = Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (1..4).forEach { count ->
                    val selected = settings.maxConcurrency == count
                    FilterChip(
                        selected = selected,
                        onClick = { onConcurrencyChange(count) },
                        label = { Text("${count}x") },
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
                            .testTag("concurrency_${count}")
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            Text("Speed Cap", style = MaterialTheme.typography.labelLarge, color = TextSecondary)
            Spacer(modifier = Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val options = listOf(0 to "Max", 1024 to "1M/s", 3072 to "3M/s", 5120 to "5M/s")
                options.forEach { (kbps, label) ->
                    val selected = settings.speedCapKbps == kbps
                    FilterChip(
                        selected = selected,
                        onClick = { onSpeedCapChange(kbps) },
                        label = { Text(label, style = MaterialTheme.typography.labelMedium) },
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
                            .testTag("speed_cap_$kbps")
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            Text("Default Quality", style = MaterialTheme.typography.labelLarge, color = TextSecondary)
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                com.example.data.model.DefaultQualityPreference.entries.forEach { pref ->
                    val selected = settings.defaultQuality == pref.name
                    FilterChip(
                        selected = selected,
                        onClick = { onDefaultQualityChange(pref) },
                        label = {
                            Text(
                                text = pref.label,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1
                            )
                        },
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
                            .testTag("default_quality_${pref.name.lowercase()}")
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = FrostHairline)
            Spacer(modifier = Modifier.height(10.dp))

            SettingsSwitchRow(
                title = "Signature RGB Glass",
                subtitle = if (visualPrefs.reducedMotion) {
                    "Paused because system Reduced Motion is on"
                } else {
                    "Subtle 60fps rim glow on primary cards (off by default)"
                },
                checked = settings.signatureRgbGlass,
                onCheckedChange = onSignatureRgbChange,
                testTag = "rgb_glass_switch"
            )
            Spacer(modifier = Modifier.height(8.dp))
            SettingsSwitchRow(
                title = "Wi-Fi Only Downloads",
                subtitle = "Hold transfers on metered cellular connections",
                checked = settings.wifiOnly,
                onCheckedChange = onWifiOnlyChange,
                testTag = "settings_wifi_only_switch"
            )
            Spacer(modifier = Modifier.height(8.dp))
            SettingsSwitchRow(
                title = "Optional Clipboard Check",
                subtitle = "Offer pasted link hint when returning to Home",
                checked = settings.autoClipboardCheck,
                onCheckedChange = onAutoClipboardChange,
                testTag = "clipboard_check_switch"
            )
        }

        // Engine & Maintenance Card
        GlassCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.Build, contentDescription = null, tint = MintSignal, modifier = Modifier.size(20.dp))
                Text("Engine & Maintenance", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
            }

            Spacer(modifier = Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusPill(text = compatibilityStatus.bundledEngine, tone = PillTone.CYAN)
                StatusPill(text = "yt-dlp: ${compatibilityStatus.ytDlpVersion}", tone = PillTone.IRIS)
            }
            Spacer(modifier = Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusPill(text = "Photos & Carousels", tone = PillTone.MINT)
                StatusPill(text = "Multi-Select Batch", tone = PillTone.CYAN)
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = compatibilityStatus.summary,
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary
            )

            Spacer(modifier = Modifier.height(10.dp))
            OutlinedTextField(
                value = settings.manifestUrl,
                onValueChange = onManifestUrlChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("manifest_url_field"),
                label = { Text("Remote Compatibility Manifest URL (optional)") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = ElectricCyan,
                    unfocusedBorderColor = FrostHairline,
                    focusedContainerColor = ObsidianDeep.copy(alpha = 0.6f),
                    unfocusedContainerColor = ObsidianDeep.copy(alpha = 0.4f)
                )
            )

            Spacer(modifier = Modifier.height(10.dp))
            Button(
                onClick = onCheckManifest,
                enabled = !isCheckingManifest,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("check_manifest_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = SlateElevated,
                    contentColor = ElectricCyan
                ),
                border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.35f))
            ) {
                if (isCheckingManifest) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = ElectricCyan)
                } else {
                    Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.action_check_manifest))
            }

            Spacer(modifier = Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = onCleanTemp,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("clean_temp_button"),
                    border = BorderStroke(1.dp, FrostHairline),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimary)
                ) {
                    Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Temp (${formatBytes(tempUsageBytes)})", maxLines = 1)
                }
                OutlinedButton(
                    onClick = {
                        runCatching {
                            val share = onBuildLogIntent()
                            context.startActivity(Intent.createChooser(share, "Export Sanitized Log"))
                        }.onFailure {
                            onNotify("Could not export diagnostic log.")
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("export_log_button"),
                    border = BorderStroke(1.dp, FrostHairline),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MintSignal)
                ) {
                    Icon(Icons.Rounded.Description, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Log (${logs.size})", maxLines = 1)
                }
            }
        }

        // Real-World Limits & Verification Checklist Card
        GlassCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = AmberHold, modifier = Modifier.size(20.dp))
                Text("Real-World Limits", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "• DRM or paid streaming platforms cannot be downloaded.\n" +
                    "• Site layout changes can break older yt-dlp builds until rebuilt/updated.\n" +
                    "• Heavy concurrent downloads can trigger temporary IP rate-limits.\n" +
                    "• Only download media you own or have permission to save.",
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary
            )

            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .clickable { showChecklist = !showChecklist },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Rounded.CheckCircleOutline, contentDescription = null, tint = ElectricCyan, modifier = Modifier.size(18.dp))
                    Text("QA Verification Checklist", style = MaterialTheme.typography.labelLarge, color = ElectricCyan)
                }
                Icon(
                    imageVector = if (showChecklist) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = "Toggle checklist",
                    tint = TextSecondary
                )
            }
            if (showChecklist) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val checks = listOf(
                        "CI build passes (arm64-v8a & armeabi-v7a) with Chaquopy + yt-dlp",
                        "Public YouTube smoke tests (muxed stream + separate merge)",
                        "Public TikTok, Facebook, and Instagram smoke tests",
                        "Negative test: 1 DRM/private URL maps cleanly to error card",
                        "Lifecycle, Wi-Fi/cellular switch, and force-stop recovery tests"
                    )
                    checks.forEach {
                        Text("□  $it", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                    }
                }
            }
        }

        // Brand & Support Card
        GlassCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = ElectricCyan, modifier = Modifier.size(20.dp))
                Text(
                    text = "${stringResource(R.string.app_name)} · ${stringResource(R.string.edition_label)}",
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.app_tagline),
                style = MaterialTheme.typography.bodyMedium,
                color = ElectricCyan
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Creator: ${stringResource(R.string.brand_creator)}",
                style = MaterialTheme.typography.bodyMedium,
                color = TextPrimary,
                fontWeight = FontWeight.Medium
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(top = 4.dp)
            ) {
                Icon(Icons.Rounded.Email, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(15.dp))
                Text(
                    text = "${stringResource(R.string.support_email)} · Telegram: ${stringResource(R.string.support_telegram)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
    }

    if (showCookieDialog) {
        CookieImportDialog(
            profileName = settings.vaultProfileName,
            hasExistingCookies = vaultHealth.entryCount > 0,
            onSave = onSaveCookies,
            onDismiss = { showCookieDialog = false }
        )
    }

    if (showProfileDialog) {
        VaultProfileEditDialog(
            currentName = settings.vaultProfileName,
            onSaveName = onUpdateProfileName,
            onDismiss = { showProfileDialog = false }
        )
    }

    val activeCapture = capturePlatform
    if (activeCapture != null) {
        CookieCaptureDialog(
            platform = activeCapture,
            profileName = settings.vaultProfileName,
            onCaptured = { captured ->
                capturePlatform = null
                onMergeCapturedCookies(activeCapture, captured)
            },
            onDismiss = { capturePlatform = null },
            onError = onNotify
        )
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge, color = TextPrimary)
            Text(text = subtitle, style = MaterialTheme.typography.labelSmall, color = TextSecondary, maxLines = 1)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = ObsidianDeep,
                checkedTrackColor = ElectricCyan,
                uncheckedTrackColor = SlateElevated
            ),
            modifier = Modifier.testTag(testTag)
        )
    }
}
