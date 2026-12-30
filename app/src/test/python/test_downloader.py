import importlib.util
import pathlib
import sys
import unittest

MODULE_PATH = pathlib.Path(__file__).resolve().parents[2] / "main" / "python" / "downloader.py"
SPEC = importlib.util.spec_from_file_location("downloader", MODULE_PATH)
downloader = importlib.util.module_from_spec(SPEC)
assert SPEC and SPEC.loader
SPEC.loader.exec_module(downloader)


class DownloaderBridgeTests(unittest.TestCase):
    def test_sanitize_filename_removes_traversal_and_symbols(self):
        self.assertNotIn("..", downloader.sanitize_filename("../../evil/video:1*.mp4"))
        self.assertNotIn("/", downloader.sanitize_filename("a/b\\c"))
        self.assertEqual("fluxfetch_media", downloader.sanitize_filename("...///   "))

    def test_mask_sensitive_redacts_cookies_tokens_and_query_params(self):
        netscape = ".example.com\tTRUE\t/\tTRUE\t1893456000\tsessionid\tsecretvalue123"
        self.assertNotIn("secretvalue123", downloader.mask_sensitive(netscape))
        self.assertIn("***REDACTED***", downloader.mask_sensitive(netscape))

        bearer = "Authorization: Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9"
        masked_bearer = downloader.mask_sensitive(bearer)
        self.assertNotIn("eyJhbGciOi", masked_bearer)
        self.assertNotIn("Bearer =***REDACTED***", masked_bearer)

        url = "https://cdn.example.com/v.mp4?token=abc123&sig=xyz789"
        masked_url = downloader.mask_sensitive(url)
        self.assertNotIn("abc123", masked_url)
        self.assertNotIn("xyz789", masked_url)

    def test_validate_public_url_blocks_private_and_non_http(self):
        for bad in [
            "file:///etc/passwd",
            "javascript:alert(1)",
            "http://localhost/video.mp4",
            "http://127.0.0.1/video.mp4",
            "http://0.0.0.0/video.mp4",
            "http://169.254.169.254/latest/meta-data",
            "http://192.168.1.10/private.mp4",
            "http://10.0.0.5/internal.mp4",
        ]:
            with self.subTest(url=bad):
                with self.assertRaises(ValueError):
                    downloader.validate_public_url(bad)

    def test_error_taxonomy_mapping_and_word_boundaries(self):
        self.assertEqual("DRM_PROTECTED", downloader.map_error_code("Widevine DRM protected stream")["errorCode"])
        self.assertFalse(downloader.map_error_code("Widevine DRM protected stream")["retryable"])
        self.assertEqual("AUTH_REQUIRED", downloader.map_error_code("HTTP Error 403: Sign in required")["errorCode"])
        self.assertEqual("GEO_BLOCKED", downloader.map_error_code("Not available in your country")["errorCode"])
        self.assertEqual("RATE_LIMITED", downloader.map_error_code("HTTP Error 429: Too Many Requests")["errorCode"])
        self.assertTrue(downloader.map_error_code("HTTP Error 429: Too Many Requests")["retryable"])
        self.assertEqual("STORAGE_FULL", downloader.map_error_code("No space left on device (ENOSPC)")["errorCode"])
        self.assertEqual("FORMAT_UNAVAILABLE", downloader.map_error_code("Requested format is not available")["errorCode"])
        self.assertEqual("ENGINE_OUTDATED", downloader.map_error_code("Unable to extract nsig")["errorCode"])
        self.assertEqual("NETWORK_DROP", downloader.map_error_code("Read timed out")["errorCode"])

        # Regression: harmless words must not false-positive as DRM or GEO_BLOCKED
        self.assertNotEqual("DRM_PROTECTED", downloader.map_error_code("bedroom tour failed to load")["errorCode"])
        self.assertNotEqual("GEO_BLOCKED", downloader.map_error_code("geometry lesson connection reset")["errorCode"])

    def test_format_selector_pairs_audio_when_requires_merge(self):
        self.assertEqual("137+bestaudio[ext=m4a]/137+bestaudio/137", downloader.resolve_format_selector("137", requires_merge=True))
        self.assertEqual("22", downloader.resolve_format_selector("22", requires_merge=False))
        self.assertEqual("bestvideo+bestaudio/best", downloader.resolve_format_selector(""))


if __name__ == "__main__":
    unittest.main()
