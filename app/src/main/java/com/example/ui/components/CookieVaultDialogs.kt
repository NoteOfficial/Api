package com.example.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.security.CookieFormatter
import com.example.data.security.CookiePlatform
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanDim
import com.example.ui.theme.FrostHairline
import com.example.ui.theme.ObsidianDeep
import com.example.ui.theme.SlateElevated
import com.example.ui.theme.SlateGlass
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TextTertiary

@Composable
fun CookieImportDialog(
    profileName: String,
    hasExistingCookies: Boolean,
    onSave: (rawCookies: String, defaultDomain: String?, merge: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var cookieDraft by remember { mutableStateOf("") }
    var selectedPlatform by remember { mutableStateOf<CookiePlatform?>(CookiePlatform.FACEBOOK) }
    var mergeWithExisting by remember { mutableStateOf(hasExistingCookies) }

    val previewCheck = remember(cookieDraft, selectedPlatform) {
        if (cookieDraft.isBlank()) null
        else CookieFormatter.parseInput(cookieDraft, selectedPlatform?.primaryDomain)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SlateGlass,
        title = { Text("Import Cookies ($profileName)", color = TextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Supports Netscape cookies.txt, Cookie-Editor JSON, or raw Cookie header text for your own authorized accounts.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
                Text("Header-format domain (optional):", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CookiePlatform.entries.forEach { platform ->
                        val selected = selectedPlatform == platform
                        FilterChip(
                            selected = selected,
                            onClick = { selectedPlatform = platform },
                            label = { Text(platform.displayName, style = MaterialTheme.typography.labelSmall) },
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
                            modifier = Modifier.height(48.dp)
                        )
                    }
                }
                OutlinedTextField(
                    value = cookieDraft,
                    onValueChange = { cookieDraft = it },
                    placeholder = { Text("Paste Netscape, JSON, or c_user=...; xs=...", color = TextTertiary) },
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("cookie_import_input")
                )
                if (previewCheck != null) {
                    val (fmt, list) = previewCheck
                    val toneColor = if (list.isNotEmpty()) ElectricCyan else TextTertiary
                    Text(
                        text = if (list.isNotEmpty()) "Detected: $fmt · ${list.size} valid entr${if (list.size == 1) "y" else "ies"} (values hidden)"
                        else "Unrecognized format — try Netscape cookies.txt, Cookie-Editor JSON, or name=value pairs.",
                        style = MaterialTheme.typography.labelSmall,
                        color = toneColor
                    )
                }
                if (hasExistingCookies) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Merge with existing Vault", style = MaterialTheme.typography.labelMedium, color = TextPrimary)
                        Switch(
                            checked = mergeWithExisting,
                            onCheckedChange = { mergeWithExisting = it },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = ObsidianDeep,
                                checkedTrackColor = ElectricCyan,
                                uncheckedTrackColor = SlateElevated
                            )
                        )
                    }
                }
            }
        },
        confirmButton = {
            val canSave = (previewCheck?.second?.isNotEmpty() == true)
            TextButton(
                enabled = canSave,
                onClick = {
                    onSave(cookieDraft, selectedPlatform?.primaryDomain, mergeWithExisting)
                    onDismiss()
                },
                modifier = Modifier.testTag("cookie_import_save_button")
            ) {
                Text("Encrypt & Save", color = if (canSave) ElectricCyan else TextTertiary)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = TextSecondary)
            }
        }
    )
}

@Composable
fun VaultProfileEditDialog(
    currentName: String,
    onSaveName: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var draft by remember { mutableStateOf(currentName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SlateGlass,
        title = { Text("Vault Profile Name", color = TextPrimary) },
        text = {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it.take(40) },
                label = { Text("Profile label") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("vault_profile_name_input")
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSaveName(draft)
                    onDismiss()
                },
                modifier = Modifier.testTag("vault_profile_name_save")
            ) {
                Text("Save", color = ElectricCyan)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = TextSecondary)
            }
        }
    )
}
