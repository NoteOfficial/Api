package com.example.data.security

import com.squareup.moshi.JsonReader
import okio.Buffer
import java.net.URI
import java.util.Locale

enum class CookiePlatform(
    val id: String,
    val displayName: String,
    val primaryDomain: String,
    val loginUrl: String,
    val captureUrls: List<String>,
    val hostSuffixes: List<String>,
    val authCookieHints: Set<String>
) {
    FACEBOOK(
        id = "facebook",
        displayName = "Facebook",
        primaryDomain = ".facebook.com",
        loginUrl = "https://m.facebook.com/login/",
        captureUrls = listOf("https://m.facebook.com/", "https://www.facebook.com/", "https://facebook.com/"),
        hostSuffixes = listOf("facebook.com", "fb.watch", "fb.com"),
        authCookieHints = setOf("c_user", "xs")
    ),
    INSTAGRAM(
        id = "instagram",
        displayName = "Instagram",
        primaryDomain = ".instagram.com",
        loginUrl = "https://www.instagram.com/accounts/login/",
        captureUrls = listOf("https://www.instagram.com/", "https://i.instagram.com/"),
        hostSuffixes = listOf("instagram.com"),
        authCookieHints = setOf("sessionid", "ds_user_id")
    ),
    TIKTOK(
        id = "tiktok",
        displayName = "TikTok",
        primaryDomain = ".tiktok.com",
        loginUrl = "https://www.tiktok.com/login",
        captureUrls = listOf("https://www.tiktok.com/", "https://m.tiktok.com/"),
        hostSuffixes = listOf("tiktok.com"),
        authCookieHints = setOf("sessionid", "sessionid_ss", "sid_tt", "ttwid")
    ),
    YOUTUBE(
        id = "youtube",
        displayName = "YouTube",
        primaryDomain = ".youtube.com",
        loginUrl = "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fm.youtube.com%2F",
        captureUrls = listOf("https://www.youtube.com/", "https://m.youtube.com/", "https://accounts.google.com/"),
        hostSuffixes = listOf("youtube.com", "google.com"),
        authCookieHints = setOf("SID", "SAPISID", "__Secure-3PSID", "LOGIN_INFO")
    );

    fun matchesDomain(domain: String): Boolean {
        val clean = domain.trim().lowercase(Locale.US).trimStart('.')
        return hostSuffixes.any { suffix -> clean == suffix || clean.endsWith(".$suffix") }
    }

    fun isTrustedNavigationHost(host: String): Boolean {
        val clean = host.trim().lowercase(Locale.US)
        val trusted = when (this) {
            FACEBOOK -> listOf("facebook.com", "m.facebook.com", "www.facebook.com", "fb.com", "meta.com", "messenger.com")
            INSTAGRAM -> listOf("instagram.com", "www.instagram.com", "i.instagram.com", "facebook.com", "m.facebook.com", "accountscenter.instagram.com", "meta.com")
            TIKTOK -> listOf("tiktok.com", "www.tiktok.com", "m.tiktok.com", "accounts.google.com", "tiktokv.com", "tiktokcdn.com")
            YOUTUBE -> listOf("youtube.com", "m.youtube.com", "www.youtube.com", "accounts.google.com", "google.com", "accounts.youtube.com", "myaccount.google.com")
        }
        return trusted.any { clean == it || clean.endsWith(".$it") }
    }
}

data class NormalizedCookie(
    val domain: String,
    val includeSubdomains: Boolean,
    val path: String,
    val secure: Boolean,
    val expiresEpochSec: Long,
    val name: String,
    val value: String
) {
    fun uniqueKey(): String = "${domain.lowercase(Locale.US)}|$path|$name"

    fun isExpired(nowEpochSec: Long): Boolean = expiresEpochSec in 1L..nowEpochSec

    fun toNetscapeLine(): String {
        val inc = if (includeSubdomains) "TRUE" else "FALSE"
        val sec = if (secure) "TRUE" else "FALSE"
        return listOf(domain, inc, path, sec, expiresEpochSec.coerceAtLeast(0L).toString(), name, value)
            .joinToString("\t")
    }
}

data class PlatformCookieStatus(
    val platform: CookiePlatform,
    val cookieCount: Int,
    val hasAuthHint: Boolean,
    val expiredCount: Int
)

data class VaultHealthReport(
    val entryCount: Int = 0,
    val activeEntryCount: Int = 0,
    val expiredCount: Int = 0,
    val domains: List<String> = emptyList(),
    val platformStatuses: List<PlatformCookieStatus> = CookiePlatform.entries.map {
        PlatformCookieStatus(it, cookieCount = 0, hasAuthHint = false, expiredCount = 0)
    },
    val detectedFormat: String = "Empty",
    val summary: String = "Empty"
) {
    val hasAuthReadyPlatform: Boolean
        get() = platformStatuses.any { it.hasAuthHint && it.cookieCount > 0 }
}

/**
 * Normalizes, merges, validates, and domain-scopes cookies into strict Netscape cookies.txt format
 * compatible with both yt-dlp and Python MozillaCookieJar. Never logs raw cookie values.
 */
object CookieFormatter {
    const val NETSCAPE_HEADER = "# Netscape HTTP Cookie File"
    private const val ONE_YEAR_SEC = 365L * 24L * 3600L

    private fun sanitizeToken(raw: String): String =
        raw.replace("\r", "").replace("\n", "").replace("\t", "").trim()

    private fun normalizeDomain(rawDomain: String): String {
        val cleaned = sanitizeToken(rawDomain).lowercase(Locale.US)
            .removePrefix("https://")
            .removePrefix("http://")
            .substringBefore('/')
            .substringBefore(':')
        return cleaned
    }

    fun isValidCookieEntry(entry: NormalizedCookie): Boolean {
        val domain = entry.domain.trimStart('.')
        if (domain.isBlank() || !domain.contains('.') || domain.contains(' ')) return false
        if (entry.name.isBlank() || entry.name.contains(' ') || entry.name.contains('=')) return false
        if (entry.path.isBlank() || !entry.path.startsWith('/')) return false
        return true
    }

    /**
     * Parses Netscape cookies.txt (with or without header), Cookie-Editor JSON array,
     * or raw `Cookie: a=b; c=d` header text using [defaultDomain] for header-only inputs.
     */
    fun parseInput(
        rawInput: String,
        defaultDomain: String? = null,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L
    ): Pair<String, List<NormalizedCookie>> {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return "Empty" to emptyList()

        if (trimmed.startsWith("[")) {
            val fromJson = parseCookieEditorJson(trimmed, nowEpochSec)
            if (fromJson.isNotEmpty()) return "JSON (Cookie-Editor)" to dedupe(fromJson)
        }

        val netscape = parseNetscapeLines(trimmed)
        if (netscape.isNotEmpty()) {
            val formatLabel = if (trimmed.contains("Netscape HTTP Cookie File", ignoreCase = true)) {
                "Netscape cookies.txt"
            } else {
                "Netscape (header added)"
            }
            return formatLabel to dedupe(netscape)
        }

        if (!defaultDomain.isNullOrBlank()) {
            val headerEntries = parseHeaderCookieString(trimmed, defaultDomain, nowEpochSec)
            if (headerEntries.isNotEmpty()) {
                return "Cookie header" to dedupe(headerEntries)
            }
        }

        return "Unrecognized" to emptyList()
    }

    fun parseNetscapeLines(rawInput: String): List<NormalizedCookie> {
        val result = mutableListOf<NormalizedCookie>()
        rawInput.lineSequence().forEach { originalLine ->
            var line = originalLine.trimEnd('\r', '\n')
            val isHttpOnlyPrefix = line.startsWith("#HttpOnly_", ignoreCase = true)
            if (isHttpOnlyPrefix) {
                line = line.removePrefix("#HttpOnly_").removePrefix("#httponly_")
            } else if (line.isBlank() || line.trimStart().startsWith("#")) {
                return@forEach
            }

            val parts = if (line.contains('\t')) {
                line.split('\t')
            } else {
                line.trim().split(Regex("\\s+"), limit = 7)
            }
            if (parts.size < 7) return@forEach

            val domain = normalizeDomain(parts[0])
            val includeSub = parts[1].equals("TRUE", ignoreCase = true) || domain.startsWith(".")
            val path = sanitizeToken(parts[2]).ifBlank { "/" }.let { if (it.startsWith("/")) it else "/$it" }
            val secure = parts[3].equals("TRUE", ignoreCase = true)
            val expires = parts[4].trim().toDoubleOrNull()?.toLong() ?: 0L
            val name = sanitizeToken(parts[5])
            val value = sanitizeToken(parts[6])
            val entry = NormalizedCookie(domain, includeSub, path, secure, expires, name, value)
            if (isValidCookieEntry(entry)) result.add(entry)
        }
        return result
    }

    fun parseCookieEditorJson(
        jsonText: String,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L
    ): List<NormalizedCookie> {
        val result = mutableListOf<NormalizedCookie>()
        runCatching {
            val reader = JsonReader.of(Buffer().writeUtf8(jsonText))
            reader.isLenient = true
            if (reader.peek() != JsonReader.Token.BEGIN_ARRAY) return emptyList()
            reader.beginArray()
            while (reader.hasNext()) {
                if (reader.peek() != JsonReader.Token.BEGIN_OBJECT) {
                    reader.skipValue()
                    continue
                }
                var domain = ""
                var name = ""
                var value = ""
                var path = "/"
                var secure = true
                var hostOnly = false
                var hasHostOnly = false
                var expires = nowEpochSec + ONE_YEAR_SEC

                reader.beginObject()
                while (reader.hasNext()) {
                    when (reader.nextName()) {
                        "domain" -> domain = reader.nextStringSafe()
                        "name" -> name = reader.nextStringSafe()
                        "value" -> value = reader.nextStringSafe()
                        "path" -> path = reader.nextStringSafe().ifBlank { "/" }
                        "secure" -> secure = reader.nextBooleanSafe(true)
                        "hostOnly" -> {
                            hasHostOnly = true
                            hostOnly = reader.nextBooleanSafe(false)
                        }
                        "expirationDate", "expires" -> {
                            val parsed = reader.nextLongSafe(0L)
                            expires = if (parsed > 9_999_999_999L) parsed / 1000L else parsed
                        }
                        else -> reader.skipValue()
                    }
                }
                reader.endObject()

                val cleanDomain = normalizeDomain(domain)
                val cleanPath = sanitizeToken(path).ifBlank { "/" }.let { if (it.startsWith("/")) it else "/$it" }
                val includeSub = if (hasHostOnly) !hostOnly else cleanDomain.startsWith(".")
                val entry = NormalizedCookie(
                    domain = cleanDomain,
                    includeSubdomains = includeSub,
                    path = cleanPath,
                    secure = secure,
                    expiresEpochSec = expires.coerceAtLeast(0L),
                    name = sanitizeToken(name),
                    value = sanitizeToken(value)
                )
                if (isValidCookieEntry(entry)) result.add(entry)
            }
            reader.endArray()
        }
        return result
    }

    fun parseHeaderCookieString(
        rawHeader: String,
        targetDomain: String,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L
    ): List<NormalizedCookie> {
        val cleanDomain = normalizeDomain(targetDomain).let { if (it.startsWith(".")) it else ".$it" }
        val stripped = rawHeader.trim()
            .replaceFirst(Regex("(?i)^cookie\\s*:\\s*"), "")
            .replace("\r", ";")
            .replace("\n", ";")
        val result = mutableListOf<NormalizedCookie>()
        stripped.split(';').forEach { pair ->
            val trimmedPair = pair.trim()
            val eqIdx = trimmedPair.indexOf('=')
            if (eqIdx <= 0) return@forEach
            val name = sanitizeToken(trimmedPair.substring(0, eqIdx))
            val value = sanitizeToken(trimmedPair.substring(eqIdx + 1))
            val entry = NormalizedCookie(
                domain = cleanDomain,
                includeSubdomains = true,
                path = "/",
                secure = true,
                expiresEpochSec = nowEpochSec + ONE_YEAR_SEC,
                name = name,
                value = value
            )
            if (isValidCookieEntry(entry)) result.add(entry)
        }
        return result
    }

    fun formatNetscape(entries: List<NormalizedCookie>): String {
        val cleaned = dedupe(entries)
        if (cleaned.isEmpty()) return ""
        return buildString {
            appendLine(NETSCAPE_HEADER)
            appendLine("# Saved locally inside FluxFetch encrypted Cookie Vault")
            cleaned.forEach { appendLine(it.toNetscapeLine()) }
        }.trimEnd()
    }

    fun mergeNetscape(
        existingNetscape: String,
        incomingEntries: List<NormalizedCookie>,
        replacePlatform: CookiePlatform? = null
    ): String {
        val existing = parseNetscapeLines(existingNetscape).filter { entry ->
            replacePlatform == null || !replacePlatform.matchesDomain(entry.domain)
        }
        return formatNetscape(existing + incomingEntries)
    }

    fun inspectVault(
        rawNetscape: String?,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L
    ): VaultHealthReport {
        if (rawNetscape.isNullOrBlank()) return VaultHealthReport()
        val (format, entries) = parseInput(rawNetscape, nowEpochSec = nowEpochSec)
        if (entries.isEmpty()) return VaultHealthReport(detectedFormat = format, summary = "Empty")

        val expired = entries.count { it.isExpired(nowEpochSec) }
        val active = entries.size - expired
        val domains = entries.map { it.domain.trimStart('.') }.distinct().take(4)
        val statuses = CookiePlatform.entries.map { platform ->
            val pEntries = entries.filter { platform.matchesDomain(it.domain) }
            val pExpired = pEntries.count { it.isExpired(nowEpochSec) }
            val pActiveNames = pEntries.filterNot { it.isExpired(nowEpochSec) }.map { it.name }.toSet()
            val hasHint = pActiveNames.any { name ->
                platform.authCookieHints.any { hint -> hint.equals(name, ignoreCase = true) }
            }
            PlatformCookieStatus(
                platform = platform,
                cookieCount = pEntries.size,
                hasAuthHint = hasHint,
                expiredCount = pExpired
            )
        }

        val summary = buildString {
            append("$active active")
            if (expired > 0) append(" ($expired expired)")
            if (domains.isNotEmpty()) append(" · ${domains.joinToString(", ")}")
            append(" ••••")
        }

        return VaultHealthReport(
            entryCount = entries.size,
            activeEntryCount = active,
            expiredCount = expired,
            domains = domains,
            platformStatuses = statuses,
            detectedFormat = format,
            summary = summary
        )
    }

    /**
     * Builds a safe RFC-6265 Cookie header ONLY for HTTPS URLs whose host matches each cookie domain.
     * Prevents cross-domain or plaintext-HTTP cookie leakage.
     */
    fun buildCookieHeaderForUrl(
        rawNetscape: String?,
        url: String,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L
    ): String? {
        if (rawNetscape.isNullOrBlank()) return null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        if (!"https".equals(uri.scheme, ignoreCase = true)) return null
        val host = uri.host?.lowercase(Locale.US)?.takeIf { it.isNotBlank() } ?: return null
        val reqPath = uri.rawPath?.takeIf { it.isNotBlank() } ?: "/"

        val matching = parseNetscapeLines(rawNetscape).filter { entry ->
            if (entry.isExpired(nowEpochSec)) return@filter false
            val cookieDomain = entry.domain.trimStart('.').lowercase(Locale.US)
            val hostMatch = if (entry.includeSubdomains || entry.domain.startsWith(".")) {
                host == cookieDomain || host.endsWith(".$cookieDomain")
            } else {
                host == cookieDomain
            }
            hostMatch && reqPath.startsWith(entry.path)
        }
        if (matching.isEmpty()) return null
        return matching.joinToString("; ") { "${it.name}=${it.value}" }
    }

    private fun dedupe(entries: List<NormalizedCookie>): List<NormalizedCookie> {
        val map = LinkedHashMap<String, NormalizedCookie>()
        entries.forEach { entry ->
            if (isValidCookieEntry(entry)) {
                map[entry.uniqueKey()] = entry
            }
        }
        return map.values.toList()
    }

    private fun JsonReader.nextStringSafe(): String = when (peek()) {
        JsonReader.Token.STRING -> nextString()
        JsonReader.Token.NULL -> {
            nextNull<Unit>()
            ""
        }
        else -> {
            skipValue()
            ""
        }
    }

    private fun JsonReader.nextBooleanSafe(default: Boolean): Boolean = when (peek()) {
        JsonReader.Token.BOOLEAN -> nextBoolean()
        JsonReader.Token.STRING -> nextString().equals("true", ignoreCase = true)
        JsonReader.Token.NULL -> {
            nextNull<Unit>()
            default
        }
        else -> {
            skipValue()
            default
        }
    }

    private fun JsonReader.nextLongSafe(default: Long): Long = when (peek()) {
        JsonReader.Token.NUMBER -> nextDouble().toLong()
        JsonReader.Token.STRING -> nextString().toDoubleOrNull()?.toLong() ?: default
        JsonReader.Token.NULL -> {
            nextNull<Unit>()
            default
        }
        else -> {
            skipValue()
            default
        }
    }
}
