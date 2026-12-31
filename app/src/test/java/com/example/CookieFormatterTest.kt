package com.example

import com.example.data.security.CookieFormatter
import com.example.data.security.CookiePlatform
import com.example.data.security.LogSanitizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CookieFormatterTest {

    private val nowSec = 1_800_000_000L
    private val futureSec = nowSec + 86_400L * 30L
    private val pastSec = nowSec - 86_400L

    @Test
    fun parsesHeaderlessNetscapeAndHttpOnlyPrefix() {
        val raw = """
            .facebook.com	TRUE	/	TRUE	$futureSec	c_user	1000999
            #HttpOnly_.facebook.com	TRUE	/	TRUE	$futureSec	xs	secret_xs_token
        """.trimIndent()

        val (fmt, list) = CookieFormatter.parseInput(raw, nowEpochSec = nowSec)
        assertEquals("Netscape (header added)", fmt)
        assertEquals(2, list.size)

        val formatted = CookieFormatter.formatNetscape(list)
        assertTrue(formatted.startsWith(CookieFormatter.NETSCAPE_HEADER))
        assertTrue(formatted.contains("c_user\t1000999"))
        assertTrue(formatted.contains("xs\tsecret_xs_token"))
    }

    @Test
    fun parsesCookieEditorJsonAndHeaderFormats() {
        val json = """
            [
              {"domain": ".instagram.com", "name": "sessionid", "value": "ig_val_123", "path": "/", "secure": true, "hostOnly": false, "expirationDate": ${futureSec * 1000}}
            ]
        """.trimIndent()
        val (jsonFmt, jsonEntries) = CookieFormatter.parseInput(json, nowEpochSec = nowSec)
        assertEquals("JSON (Cookie-Editor)", jsonFmt)
        assertEquals(1, jsonEntries.size)
        assertEquals(futureSec, jsonEntries.first().expiresEpochSec)
        assertTrue(jsonEntries.first().includeSubdomains)

        val header = "Cookie: sessionid=tt_secret; ttwid=tt_wid_1"
        val (hdrFmt, hdrEntries) = CookieFormatter.parseInput(
            header,
            defaultDomain = CookiePlatform.TIKTOK.primaryDomain,
            nowEpochSec = nowSec
        )
        assertEquals("Cookie header", hdrFmt)
        assertEquals(2, hdrEntries.size)
        assertTrue(hdrEntries.all { it.domain == ".tiktok.com" })
    }

    @Test
    fun mergesMultiplePlatformsWithoutOverwritingOthers() {
        val (_, fb) = CookieFormatter.parseInput(
            "c_user=12345; xs=fb_secret",
            defaultDomain = CookiePlatform.FACEBOOK.primaryDomain,
            nowEpochSec = nowSec
        )
        val (_, ig) = CookieFormatter.parseInput(
            "sessionid=ig_secret",
            defaultDomain = CookiePlatform.INSTAGRAM.primaryDomain,
            nowEpochSec = nowSec
        )

        val fbNetscape = CookieFormatter.formatNetscape(fb)
        val merged = CookieFormatter.mergeNetscape(fbNetscape, ig, replacePlatform = CookiePlatform.INSTAGRAM)
        val report = CookieFormatter.inspectVault(merged, nowEpochSec = nowSec)

        assertEquals(3, report.entryCount)
        assertEquals(3, report.activeEntryCount)
        assertEquals(0, report.expiredCount)
        assertTrue(report.hasAuthReadyPlatform)
        val fbStatus = report.platformStatuses.first { it.platform == CookiePlatform.FACEBOOK }
        val igStatus = report.platformStatuses.first { it.platform == CookiePlatform.INSTAGRAM }
        assertTrue(fbStatus.hasAuthHint)
        assertTrue(igStatus.hasAuthHint)
        assertFalse(report.summary.contains("fb_secret"))
        assertFalse(report.summary.contains("ig_secret"))
    }

    @Test
    fun scopesCookieHeadersStrictlyToHttpsMatchingDomainsAndExcludesExpired() {
        val raw = """
            # Netscape HTTP Cookie File
            .facebook.com	TRUE	/	TRUE	$futureSec	c_user	123
            .facebook.com	TRUE	/	TRUE	$pastSec	xs	expired_val
            .instagram.com	TRUE	/	TRUE	$futureSec	sessionid	ig_only
        """.trimIndent()

        val fbHeader = CookieFormatter.buildCookieHeaderForUrl(raw, "https://m.facebook.com/share/p/123", nowSec)
        assertNotNull(fbHeader)
        assertEquals("c_user=123", fbHeader)

        // Plaintext HTTP must never receive cookies
        assertNull(CookieFormatter.buildCookieHeaderForUrl(raw, "http://m.facebook.com/share/p/123", nowSec))
        // Lookalike host must never receive cookies
        assertNull(CookieFormatter.buildCookieHeaderForUrl(raw, "https://notfacebook.com/", nowSec))
        // Unrelated domain must never receive cookies
        assertNull(CookieFormatter.buildCookieHeaderForUrl(raw, "https://example.com/", nowSec))
    }

    @Test
    fun logSanitizerRedactsJsonAndCookieValues() {
        val rawJson = """[{"name":"xs","value":"super_secret_xs_value"}]"""
        val maskedJson = LogSanitizer.mask(rawJson)
        assertFalse(maskedJson.contains("super_secret_xs_value"))
        assertTrue(maskedJson.contains("***REDACTED***"))

        val rawPair = "c_user=999888; xs=abc123def; sapisid=yt_secret"
        val maskedPair = LogSanitizer.mask(rawPair)
        assertFalse(maskedPair.contains("999888"))
        assertFalse(maskedPair.contains("abc123def"))
        assertFalse(maskedPair.contains("yt_secret"))
    }
}
