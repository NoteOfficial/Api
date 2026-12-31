# FluxFetch (TK Fetch Pro)

> **One link. Every format. Zero clutter.**  
> **Owner / Creator:** Mr TK (TK OFFICIAL)  
> **Support:** `tkofficial68@gmail.com` · Telegram `@tkParsonalChatBot`

> Only download media you own or have explicit permission to download. DRM-protected and paid streaming services are not supported.

---

## Detected Project Configuration
| Item | Value |
|---|---|
| **Application Module** | `:app` (auto-detected in CI) |
| **Application ID** | `com.aistudio.fluxfetch.tkpro` |
| **Namespace** | `com.example` |
| **Version** | `1.0.0` (`versionCode = 1`) |
| **AGP** | `9.1.1` |
| **Kotlin / Compose** | `2.4.21` / Compose BOM `2026.06.01` |
| **Gradle Wrapper** | `9.3.1` |
| **JDK** | `21` (Temurin in CI; matches tested local runtime) |
| **SDK** | `minSdk 24` · `compileSdk 37` · `targetSdk 37` |
| **ABI Filters** | `arm64-v8a`, `armeabi-v7a` |
| **Python Bridge** | Chaquopy `17.2.0` + Python `3.11` + `yt-dlp` + `certifi` enabled directly in `app/build.gradle.kts` (`app/src/main/python/downloader.py`) |

---

## Automatic GitHub Actions Build
The workflow at `.github/workflows/android-build.yml` runs automatically on every push or pull request to `main` or `master` (and manually via **Actions → Run workflow**).

It automatically:
1. Detects every Android application module and reads `versionName` / `versionCode`.
2. Verifies `gradlew` permissions, sets up **JDK 21**, **Python 3.11**, **Android SDK**, **Gradle cache**, and **pip/Chaquopy cache**.
3. Logs the exact `yt-dlp` version and runs `app/src/test/python/test_downloader.py`.
4. Runs `:app:testDebugUnitTest` and `:app:lintDebug` (report uploaded as artifact).
5. Builds **Debug** and **Release** APKs and uploads them as GitHub Actions Artifacts.
6. Verifies **V1, V2, and V3** signature schemes using `apksigner verify --verbose`.

---

## GitHub Upload Guide
```bash
chmod +x gradlew scripts/sign-apk-mrtk.sh
git init   # skip if already initialized
git add .
git status # confirm no .jks, .keystore, or .env files appear
git commit -m "FluxFetch (TK Fetch Pro) with GitHub Actions auto build"
git branch -M main
git remote add origin https://github.com/<YOUR_USER>/<YOUR_REPO>.git
git push -u origin main
```

### Download APK Artifacts
1. Open your repository on GitHub → **Actions**.
2. Click the latest green **Android Auto Build (Mr TK / FluxFetch)** run.
3. Scroll to **Artifacts** and download:
   - `FluxFetch-debug-v1.0.0-b1`
   - `FluxFetch-release-temporary-mr-tk-auto-build-v1.0.0-b1` (or `FluxFetch-release-personal-release-secret-...` when personal secrets are configured).

---

## Signing: Temporary CI Key vs. Personal Release Key
- **Temporary CI Signing (`mr-tk-auto-build`, `CN=Mr TK`):** When GitHub Secrets are not set, CI generates an ephemeral random-password keystore inside `$RUNNER_TEMP`, signs the Release APK with **V1 + V2 + V3**, verifies it, and deletes the temporary key immediately after the job. Nothing private is ever committed or logged.
- **Important Compatibility Warning:** An APK signed with a temporary CI key is **NOT** your permanent release identity. Android will block installing an update signed with a different key over it—you must uninstall the temp-signed APK first before switching to your personal release key.
- **Personal Release Signing (Permanent):** Add these three secrets under *GitHub Repo → Settings → Secrets and variables → Actions* (keep your keystore alias as `upload` to match `app/build.gradle.kts`):
  - `KEYSTORE_BASE64` (`base64 -w 0 my-upload-key.jks`)
  - `STORE_PASSWORD`
  - `KEY_PASSWORD`
- **Local Re-Signing / Manual Signing:** Use the included helper script:
  ```bash
  ./scripts/sign-apk-mrtk.sh input.apk output-signed.apk /path/to/your-key.jks upload
  ```
- **Unsigned APK Option:** Because `app/build.gradle.kts` binds `release` to `signingConfigs.release`, CI uses an ephemeral keystore to satisfy Gradle without modifying the project's signing configuration. For manual local signing with your own key, re-sign using `scripts/sign-apk-mrtk.sh` (which runs `zipalign` + `apksigner` with V1/V2/V3 enabled).

---

## Troubleshooting
- **Gradle wrapper not executable:** Run `chmod +x gradlew` (CI also enforces this automatically).
- **Chaquopy & AGP 9.x:** This project uses AGP `9.1.1` / Kotlin `2.4.21`. The Chaquopy snippet stays in `gradle/chaquopy.gradle.kts.template` so builds remain green until using a Chaquopy-compatible AGP toolchain or a newer Chaquopy release supporting AGP 9.x.
- **Keystore error on `assembleRelease`:** Double-check that your personal keystore alias is `upload` and that `STORE_PASSWORD` / `KEY_PASSWORD` match in GitHub Secrets.
- **DRM / private links fail:** Expected behavior. FluxFetch maps protected streams to `DRM_PROTECTED` or `AUTH_REQUIRED` without infinite retries.

See `docs/LIMITS_AND_VERIFICATION.md` for full real-world limits and the real-device QA checklist.  
Bengali guide: see [`README_BN.md`](README_BN.md).
