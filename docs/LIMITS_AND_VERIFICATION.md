# FluxFetch (TK Fetch Pro) — Architecture, Limits & Verification

**Tagline:** One link. Every format. Zero clutter.  
**Brand / Creator:** TK OFFICIAL / Mr TK  
**Support:** `tkofficial68@gmail.com` · Telegram `@tkParsonalChatBot`

> Only download media you own or have explicit permission to download.

---

## Real-World Limits & Chaquopy Compatibility
- **DRM & Paid Streaming:** Protected/encrypted streams (Widevine, FairPlay, PlayReady, subscription portals) cannot be downloaded and map immediately to `DRM_PROTECTED` without retrying.
- **AGP 9.x vs. Chaquopy:** This repository targets **AGP 9.1.1 / Kotlin 2.4.21 / compileSdk 37** with built-in Kotlin support. Chaquopy 16.0.0 is kept in `gradle/chaquopy.gradle.kts.template` (rather than enabled unconditionally in `app/build.gradle.kts`) so Gradle builds and unit tests stay green until running on a Chaquopy-compatible AGP toolchain or a newer Chaquopy release supporting AGP 9.x.
- **Extractor Drift:** Social platforms regularly alter player scripts. Older `yt-dlp` wheels may stop working until rebuilt via GitHub Actions with an updated wheel version.
- **Rate Limits:** Heavy or high-concurrency requests against the same host can trigger temporary HTTP `429` or IP rate-limits. Keep concurrency conservative (1–2).
- **FFmpeg vs. Native MediaMuxer:** When `ffmpeg_location` or system `ffmpeg` is present on a Chaquopy build, `downloader.py` remuxes directly to `.mp4`. When absent and separate video+audio tracks are returned, `DownloadRepository` hands them to Android's native `MediaMuxerProcessor`.

---

## Remaining Manual / External Checks
- **GitHub Secrets (for signed `assembleRelease` APK):** Add `KEYSTORE_BASE64`, `STORE_PASSWORD`, and `KEY_PASSWORD` in *Settings → Secrets and variables → Actions*. (Without them, `.github/workflows/android-build.yml` still runs Python tests, JVM/Robolectric tests, Lint, and builds/uploads `FluxFetch-debug-apk`.)
- **Real-Device Smoke Tests (with Chaquopy CI build):**
  - [ ] Public YouTube muxed stream downloads, exports to `Movies/FluxFetch`, plays, and shares.
  - [ ] Public YouTube separate video+audio stream triggers `MERGING` and exports a synced `.mp4`.
  - [ ] Public TikTok, Facebook, and Instagram smoke tests.
  - [ ] 1 DRM or private URL negative test maps cleanly to `DRM_PROTECTED` / `AUTH_REQUIRED` with no infinite retry.
- **Lifecycle & Recovery Tests:**
  - [ ] Switch Wi-Fi ↔ cellular with **Wi-Fi Only** enabled (queue holds and resumes cleanly).
  - [ ] Force-stop during an active download, relaunch, verify task transitions to `PAUSED` and orphaned `.part` / `.flag` files are cleaned.
  - [ ] Confirm Cookie Vault stays OFF by default, encrypted in `noBackupFilesDir`, and redacted in exported diagnostic logs.
