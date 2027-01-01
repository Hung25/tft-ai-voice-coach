#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SKIP_TESTS=false
EXTRA_GRADLE_ARGS=()

for arg in "$@"; do
  if [[ "$arg" == "--skip-tests" ]]; then
    SKIP_TESTS=true
  else
    EXTRA_GRADLE_ARGS+=("$arg")
  fi
done

if [[ ! -f "$ROOT_DIR/keystore.properties" ]]; then
  echo "ERROR: Missing $ROOT_DIR/keystore.properties"
  echo "Run: ./scripts/setup-local-keystore.sh"
  exit 1
fi

TASKS=(assembleRelease)
if [[ "$SKIP_TESTS" == "false" ]]; then
  TASKS=(testDebugUnitTest assembleRelease)
fi

"$ROOT_DIR/gradlew" -p "$ROOT_DIR" "${EXTRA_GRADLE_ARGS[@]}" "${TASKS[@]}" --stacktrace

APK_SRC="$ROOT_DIR/app/build/outputs/apk/release/app-release.apk"
if [[ ! -f "$APK_SRC" ]]; then
  echo "ERROR: Release APK not found at $APK_SRC"
  exit 1
fi

VERSION_NAME="$(grep -m1 'versionName' "$ROOT_DIR/app/build.gradle.kts" | sed -E 's/.*"([^"]+)".*/\1/')"
mkdir -p "$ROOT_DIR/dist"
APK_OUT="$ROOT_DIR/dist/tft-ai-voice-coach-v${VERSION_NAME}-arm64.apk"
cp "$APK_SRC" "$APK_OUT"

SIZE_BYTES="$(stat -c%s "$APK_OUT" 2>/dev/null || stat -f%z "$APK_OUT")"
MAX_BYTES=$((25 * 1024 * 1024))
SIZE_MB="$(awk "BEGIN {printf \"%.2f\", $SIZE_BYTES / (1024 * 1024)}")"

if [[ "$SIZE_BYTES" -gt "$MAX_BYTES" ]]; then
  echo "ERROR: APK size ${SIZE_MB} MB exceeds 25 MB limit!"
  exit 1
fi

BUILD_TOOLS="$(ls -d "${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/opt/android-sdk}}"/build-tools/* 2>/dev/null | sort -V | tail -n 1 || true)"
if [[ -n "$BUILD_TOOLS" && -x "$BUILD_TOOLS/apksigner" ]]; then
  echo "=== APK Signature Verification ==="
  "$BUILD_TOOLS/apksigner" verify --verbose --print-certs "$APK_OUT" | grep -E "Verifies|Verified using|Signer #1 certificate DN|Signer #1 certificate SHA-256"
fi
if [[ -n "$BUILD_TOOLS" && -x "$BUILD_TOOLS/aapt2" ]]; then
  ACCESS_COUNT="$("$BUILD_TOOLS/aapt2" dump xmltree "$APK_OUT" --file AndroidManifest.xml | grep -ic "AccessibilityService" || true)"
  echo "AccessibilityService declarations: $ACCESS_COUNT"
  if [[ "$ACCESS_COUNT" -ne 0 ]]; then
    echo "ERROR: Found AccessibilityService declaration — violates Anti-Cheat Safe rule!"
    exit 1
  fi
fi

echo ""
echo "Local Release APK ready:"
echo "  File : $APK_OUT (${SIZE_MB} MB / 25.00 MB max)"
echo "  ADB  : adb install -r \"$APK_OUT\""
