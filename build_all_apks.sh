#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

MODE="debug"
if [[ "${1:-}" == "--release" ]]; then
  MODE="release"
fi

if [[ -z "${JAVA_HOME:-}" ]]; then
  if command -v /usr/libexec/java_home >/dev/null 2>&1; then
    JAVA_HOME="$(/usr/libexec/java_home -v 17 2>/dev/null || true)"
    export JAVA_HOME
  fi
fi

GRADLE_CMD="./gradlew"
if [[ ! -x "$GRADLE_CMD" ]]; then
  GRADLE_CMD="gradle"
fi

if [[ "$MODE" == "release" ]]; then
  echo "==> Building Release APKs for Xiaomi 10 (mi10) and Universal Android (universal)..."
  "$GRADLE_CMD" assembleMi10Release assembleUniversalRelease --no-daemon
  MI10_SRC="app/build/outputs/apk/mi10/release/app-mi10-release.apk"
  UNI_SRC="app/build/outputs/apk/universal/release/app-universal-release.apk"
  if [[ ! -f "$MI10_SRC" ]]; then
    MI10_SRC="app/build/outputs/apk/mi10/release/app-mi10-release-unsigned.apk"
    UNI_SRC="app/build/outputs/apk/universal/release/app-universal-release-unsigned.apk"
  fi
else
  echo "==> Building Debug APKs for Xiaomi 10 (mi10) and Universal Android (universal)..."
  "$GRADLE_CMD" assembleMi10Debug assembleUniversalDebug --no-daemon
  MI10_SRC="app/build/outputs/apk/mi10/debug/app-mi10-debug.apk"
  UNI_SRC="app/build/outputs/apk/universal/debug/app-universal-debug.apk"
fi

MI10_OUT="$SCRIPT_DIR/xbAPP-umi-hyperos1.0.apk"
UNI_OUT="$SCRIPT_DIR/xbAPP-universal-android.apk"

cp -f "$MI10_SRC" "$MI10_OUT"
cp -f "$UNI_SRC" "$UNI_OUT"

ANDROID_SDK_DIR="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -n "$ANDROID_SDK_DIR" && -d "$ANDROID_SDK_DIR/build-tools" ]]; then
  BUILD_TOOLS_DIR="$(find "$ANDROID_SDK_DIR/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n 1 || true)"
  if [[ -n "$BUILD_TOOLS_DIR" && -x "$BUILD_TOOLS_DIR/apksigner" ]]; then
    echo "==> Verifying APK signatures..."
    "$BUILD_TOOLS_DIR/apksigner" verify --verbose "$MI10_OUT" || true
    "$BUILD_TOOLS_DIR/apksigner" verify --verbose "$UNI_OUT" || true
  fi
  if [[ -n "$BUILD_TOOLS_DIR" && -x "$BUILD_TOOLS_DIR/aapt2" ]]; then
    echo "--- mi10 badging ---"
    "$BUILD_TOOLS_DIR/aapt2" dump badging "$MI10_OUT" | head -n 3
    echo "--- universal badging ---"
    "$BUILD_TOOLS_DIR/aapt2" dump badging "$UNI_OUT" | head -n 3
  fi
fi

echo "==> Build summary:"
ls -lh "$MI10_OUT" "$UNI_OUT"
