package com.example

import com.example.data.engine.FluxEngineException
import com.example.data.engine.HybridExtractionEngine
import com.example.data.model.FluxErrorCode
import com.example.data.security.LogSanitizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FluxFetchCoreTest {

    @Test
    fun `mask redacts cookies bearer tokens and signed query parameters`() {
        val raw = "Authorization: Bearer secretToken123 https://cdn.example.com/v.mp4?token=abc&sig=def"
        val masked = LogSanitizer.mask(raw)
        assertFalse(masked.contains("secretToken123"))
        assertFalse(masked.contains("abc"))
        assertFalse(masked.contains("def"))
        assertTrue(masked.contains("***REDACTED***"))
    }

    @Test
    fun `maskCookiePreview never exposes cookie values`() {
        val cookies = ".example.com\tTRUE\t/\tTRUE\t1893456000\tsessionid\tMY_SECRET_VALUE"
        val preview = LogSanitizer.maskCookiePreview(cookies)
        assertFalse(preview.contains("MY_SECRET_VALUE"))
        assertTrue(preview.contains("example.com"))
    }

    @Test
    fun `normalizeUrlForDedupe canonicalizes scheme host trailing slash and fragment`() {
        val a = HybridExtractionEngine.normalizeUrlForDedupe("HTTPS://Example.COM/media/demo.mp4/#t=12")
        val b = HybridExtractionEngine.normalizeUrlForDedupe("https://example.com/media/demo.mp4")
        assertEquals(a, b)
    }

    @Test
    fun `validatePublicUrl blocks loopback private and non-http schemes`() {
        val badUrls = listOf(
            "file:///sdcard/secret.mp4",
            "javascript:alert(1)",
            "http://localhost/test.mp4",
            "http://127.0.0.1/test.mp4",
            "http://0.0.0.0/test.mp4",
            "http://169.254.169.254/latest/meta-data",
            "http://10.0.0.1/internal.mp4",
            "http://192.168.1.50/lan.mp4"
        )
        badUrls.forEach { url ->
            var threw = false
            try {
                HybridExtractionEngine.validatePublicUrl(url)
            } catch (e: FluxEngineException) {
                threw = e.code == FluxErrorCode.INVALID_URL
            }
            assertTrue("Expected INVALID_URL for $url", threw)
        }
    }
}
