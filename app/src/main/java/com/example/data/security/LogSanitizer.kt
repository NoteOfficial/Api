package com.example.data.security

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import com.example.data.model.DiagnosticLogEntry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object LogSanitizer {
    private const val MAX_ENTRIES = 120

    private val netscapeCookiePattern = Regex(
        "(?m)^([^\\s#]+\\t(?:TRUE|FALSE)\\t[^\\t]+\\t(?:TRUE|FALSE)\\t\\d+\\t[^\\t]+\\t)[^\\r\\n]+"
    )
    private val keyValuePattern = Regex(
        "(?i)\\b(cookie|set-cookie|authorization|x-auth-token|x-api-key|sessionid|sessionid_ss|csrftoken|access_token|password|secret|apikey|api_key|sid|sapisid|xs|c_user|ttwid)\\s*([:=])\\s*[^\\s;&\"']+"
    )
    private val jsonValuePattern = Regex(
        "(?i)(\"value\"\\s*:\\s*\")[^\"]+(\")"
    )
    private val bearerPattern = Regex(
        "(?i)\\b(bearer\\s+)[A-Za-z0-9\\-._~+/]+=*"
    )
    private val querySecretPattern = Regex(
        "(?i)([?&](?:token|key|sig|signature|auth|expires|policy|credential|access_token|x-amz-signature)=)[^&\\s]+"
    )

    private val _entries = MutableStateFlow<List<DiagnosticLogEntry>>(emptyList())
    val entries: StateFlow<List<DiagnosticLogEntry>> = _entries.asStateFlow()

    fun mask(raw: String): String {
        var result = raw
        result = netscapeCookiePattern.replace(result) { "${it.groupValues[1]}***REDACTED***" }
        result = jsonValuePattern.replace(result) { "${it.groupValues[1]}***REDACTED***${it.groupValues[2]}" }
        result = bearerPattern.replace(result) { "${it.groupValues[1]}***REDACTED***" }
        result = keyValuePattern.replace(result) { "${it.groupValues[1]}${it.groupValues[2]}***REDACTED***" }
        result = querySecretPattern.replace(result) { "${it.groupValues[1]}***REDACTED***" }
        return result.take(500)
    }

    fun maskCookiePreview(cookieText: String): String {
        val lines = cookieText.lines().filter { it.isNotBlank() && !it.trimStart().startsWith("#") }
        if (lines.isEmpty()) return "Empty"
        val domains = lines.mapNotNull { line ->
            val parts = line.split("\t")
            when {
                parts.size >= 7 -> parts[0].trimStart('.')
                line.contains("=") -> "cookie_entry"
                else -> null
            }
        }.distinct().take(3)
        return "${lines.size} entr${if (lines.size == 1) "y" else "ies"} (${domains.joinToString(", ")}) ••••"
    }

    fun record(level: String, tag: String, message: String) {
        val entry = DiagnosticLogEntry(
            timestampMs = System.currentTimeMillis(),
            level = level,
            tag = tag,
            message = mask(message)
        )
        synchronized(this) {
            val updated = (listOf(entry) + _entries.value).take(MAX_ENTRIES)
            _entries.value = updated
        }
    }

    fun clear() {
        synchronized(this) {
            _entries.value = emptyList()
        }
    }

    fun buildExportText(engineLabel: String, ytDlpVersion: String): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US)
        val header = buildString {
            appendLine("FluxFetch (TK Fetch Pro) — Sanitized Diagnostic Log")
            appendLine("Generated: ${fmt.format(Date())}")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (API ${Build.VERSION.SDK_INT})")
            appendLine("Engine: $engineLabel | yt-dlp: $ytDlpVersion")
            appendLine("Note: Cookies, auth headers, and signed tokens are redacted.")
            appendLine("------------------------------------------------------------")
        }
        val body = _entries.value.joinToString("\n") { entry ->
            "[${fmt.format(Date(entry.timestampMs))}] ${entry.level}/${entry.tag}: ${mask(entry.message)}"
        }
        return header + body.ifBlank { "(No diagnostic events recorded in this session.)" }
    }

    fun createShareIntent(context: Context, engineLabel: String, ytDlpVersion: String): Intent {
        val logsDir = File(context.cacheDir, "logs").apply { mkdirs() }
        val logFile = File(logsDir, "fluxfetch_sanitized_log.txt")
        logFile.writeText(buildExportText(engineLabel, ytDlpVersion))
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            logFile
        )
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "FluxFetch Sanitized Diagnostic Log")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
