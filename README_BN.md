# FluxFetch (TK Fetch Pro) — বাংলা গাইড

> **One link. Every format. Zero clutter.**  
> **মালিক / নির্মাতা:** Mr TK (TK OFFICIAL)  
> **সাপোর্ট:** `tkofficial68@gmail.com` · টেলিগ্রাম `@tkParsonalChatBot`

> **গুরুত্বপূর্ণ নোট:** শুধুমাত্র আপনার নিজের বা যেসব মিডিয়া ডাউনলোড করার অনুমতি আছে, সেগুলোই ডাউনলোড করুন। DRM-প্রোটেক্টেড বা পেইড স্ট্রিমিং সাপোর্টেড নয়।

---

## প্রোজেক্ট কনফিগারেশন (যাচাইকৃত)
| বিষয় | মান |
|---|---|
| **অ্যাপ মডিউল** | `:app` (GitHub Actions-এ অটো-ডিটেক্টেড) |
| **Application ID** | `com.aistudio.fluxfetch.tkpro` |
| **Namespace** | `com.example` |
| **ভার্সন** | `1.0.0` (`versionCode = 1`) |
| **AGP / Kotlin** | `9.1.1` / `2.4.21` |
| **Gradle Wrapper** | `9.3.1` |
| **JDK** | `21` (Temurin) |
| **SDK** | `minSdk 24` · `compileSdk 37` · `targetSdk 37` |
| **ABI Filters** | `arm64-v8a`, `armeabi-v7a` |

---

## GitHub-এ আপলোড ও অটো APK বিল্ড নিয়ম
১. প্রোজেক্টটি GitHub রিপোজিটরিতে পুশ করুন:
```bash
chmod +x gradlew scripts/sign-apk-mrtk.sh
git init   # আগে থেকে না থাকলে
git add .
git status # কোনো .jks, .keystore, বা .env ফাইল নেই তা নিশ্চিত করুন
git commit -m "FluxFetch (TK Fetch Pro) GitHub auto build setup"
git branch -M main
git remote add origin https://github.com/<YOUR_USER>/<YOUR_REPO>.git
git push -u origin main
```
২. `main` বা `master` ব্রাঞ্চে পুশ করলেই `.github/workflows/android-build.yml` স্বয়ংক্রিয়ভাবে চলবে।  
৩. **Actions** ট্যাবে গিয়ে সর্বশেষ সবুজ রান ওপেন করে **Artifacts** থেকে APK ডাউনলোড করুন:
- `FluxFetch-debug-v1.0.0-b1`
- `FluxFetch-release-temporary-mr-tk-auto-build-v1.0.0-b1` (পার্সোনাল সিক্রেট না দিলে অস্থায়ী কি দিয়ে V1/V2/V3 সাইন করা)

---

## সাইনিং গাইড (অস্থায়ী বনাম পার্সোনাল রিলিজ কি)
- **অস্থায়ী CI সাইনিং (`mr-tk-auto-build`, `CN=Mr TK`):** GitHub Secrets সেট না থাকলে CI নিজেই একটি অস্থায়ী কি তৈরি করে **V1 + V2 + V3** স্কিমে APK সাইন করে এবং কাজ শেষে কি-টি ডিলিট করে দেয়। কোনো প্রাইভেট কি রিপোজিটরিতে থাকে না।
- **সতর্কতা:** অস্থায়ী কি দিয়ে সাইন করা APK আপনার স্থায়ী রিলিজ আইডেন্টিটি নয়। পরে নিজের পার্সোনাল রিলিজ কি দিয়ে আপডেট করতে চাইলে আগের অস্থায়ী APK-টি আনইনস্টল করে নতুনটি ইনস্টল করতে হবে।
- **পার্সোনাল রিলিজ কি যুক্ত করতে:** GitHub Repo → **Settings → Secrets and variables → Actions**-এ এই ৩টি সিক্রেট যোগ করুন (keystore alias `upload` রাখুন):
  - `KEYSTORE_BASE64`
  - `STORE_PASSWORD`
  - `KEY_PASSWORD`
- **লোকালে V1/V2/V3 সাইন করতে:**
```bash
./scripts/sign-apk-mrtk.sh input.apk output-signed.apk /path/to/your-key.jks upload
```

---

## সমস্যা সমাধান (Troubleshooting)
- **`gradlew` পারমিশন এরর:** `chmod +x gradlew` চালান (CI-তেও এটি স্বয়ংক্রিয়ভাবে করা হয়)।
- **Chaquopy ও AGP 9.x:** এই প্রোজেক্ট AGP `9.1.1` ব্যবহার করে। তাই বিল্ড সবুজ রাখতে Chaquopy কনফিগারেশন `gradle/chaquopy.gradle.kts.template` ফাইলে রাখা হয়েছে।
- **DRM / প্রাইভেট লিংক কাজ না করা:** এটি স্বাভাবিক। এসব লিংকে অ্যাপ `DRM_PROTECTED` বা `AUTH_REQUIRED` মেসেজ দেখায় এবং অসীম রিট্রাই করে না।

ইংরেজি গাইড: [`README.md`](README.md) · সীমাবদ্ধতা ও টেস্ট চেকলিস্ট: [`docs/LIMITS_AND_VERIFICATION.md`](docs/LIMITS_AND_VERIFICATION.md)।
