#!/usr/bin/env bash
set -euo pipefail

# FluxFetch (TK Fetch Pro) — Local APK Signing Helper (Owner: Mr TK)
# Signs an APK with V1 + V2 + V3 schemes using zipalign + apksigner.
# Never hardcodes passwords or commits keystores into the repository.

if [ "$#" -lt 3 ]; then
  echo "Usage: $0 <input.apk> <output-signed.apk> <keystore.jks> [alias]"
  echo "Environment variables (optional, otherwise prompted): KEYSTORE_PASS, KEY_PASS"
  exit 1
fi

INPUT_APK="$1"
OUTPUT_APK="$2"
KEYSTORE="$3"
KEY_ALIAS="${4:-upload}"

if [ ! -f "$INPUT_APK" ]; then
  echo "ERROR: Input APK not found: $INPUT_APK" >&2
  exit 1
fi
if [ ! -f "$KEYSTORE" ]; then
  echo "ERROR: Keystore not found: $KEYSTORE" >&2
  exit 1
fi

ANDROID_SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
if [ -z "$ANDROID_SDK" ] || [ ! -d "$ANDROID_SDK/build-tools" ]; then
  echo "ERROR: Set ANDROID_SDK_ROOT or ANDROID_HOME to locate zipalign and apksigner." >&2
  exit 1
fi

BUILD_TOOLS="$(find "$ANDROID_SDK/build-tools" -maxdepth 1 -mindepth 1 -type d | sort -V | tail -n 1)"
ZIPALIGN="${BUILD_TOOLS}/zipalign"
APKSIGNER="${BUILD_TOOLS}/apksigner"

if [ -z "${KEYSTORE_PASS:-}" ]; then
  read -r -s -p "Keystore password: " KEYSTORE_PASS
  echo ""
fi
if [ -z "${KEY_PASS:-}" ]; then
  KEY_PASS="$KEYSTORE_PASS"
fi

TMP_ALIGNED="$(mktemp --suffix=.apk)"
trap 'rm -f "$TMP_ALIGNED"' EXIT

export KEYSTORE_PASS
export KEY_PASS

"$ZIPALIGN" -f -p 4 "$INPUT_APK" "$TMP_ALIGNED"
"$APKSIGNER" sign \
  --ks "$KEYSTORE" \
  --ks-key-alias "$KEY_ALIAS" \
  --ks-pass "env:KEYSTORE_PASS" \
  --key-pass "env:KEY_PASS" \
  --v1-signing-enabled true \
  --v2-signing-enabled true \
  --v3-signing-enabled true \
  --out "$OUTPUT_APK" \
  "$TMP_ALIGNED"

echo "Signed APK verified:"
"$APKSIGNER" verify --verbose --print-certs "$OUTPUT_APK"
