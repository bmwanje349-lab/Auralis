#!/usr/bin/env bash
# Installs the APK on Android 8.0 (the oldest supported version), opens it and presses Back.
set -euo pipefail
SDK="${ANDROID_HOME}"
TOOLS="$SDK/cmdline-tools/latest/bin"
IMAGE="system-images;android-26;google_apis;x86"
PKG="com.auralis.player"
set +o pipefail
yes | "$TOOLS/sdkmanager" --licenses >/dev/null
set -o pipefail
"$TOOLS/sdkmanager" "$IMAGE" emulator platform-tools >/dev/null
export ANDROID_AVD_HOME="$HOME/.android/avd"
mkdir -p "$ANDROID_AVD_HOME"
echo no | "$TOOLS/avdmanager" create avd --force -n oldest -k "$IMAGE" -d pixel
export PATH="$SDK/platform-tools:$PATH"
"$SDK/emulator/emulator" -avd oldest -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect > emulator.log 2>&1 &
timeout 180 adb wait-for-device
for _ in $(seq 1 180); do
  [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = "1" ] && break
  sleep 3
done
sleep 20
adb install -r "$1"
# The Android 8 emulator sometimes refuses this ("failed to clear the 'main' log").
# Old lines do no harm: the app was not installed before now, so it cannot have crashed earlier.
adb logcat -c || echo "Could not clear the old log, continuing"
adb shell am start -W -n "$PKG/com.auralis.MainActivity" | tr -d '\r' | tee start.txt
sleep 10
pid="$(adb shell pidof "$PKG" | tr -d '\r')" || pid=""
adb shell input keyevent KEYCODE_BACK
sleep 5
adb logcat -d > logcat.txt
adb emu kill || true
crash="$(grep -A30 "FATAL EXCEPTION\|Fatal signal" logcat.txt || true)"
if grep -q "com\.auralis" <<<"$crash"; then
  echo "$crash"
  exit 1
fi
if grep -q "^Error" start.txt || [ -z "$pid" ]; then
  echo "The app did not stay open on Android 8.0"
  tail -n 100 logcat.txt
  exit 1
fi
echo "Opened on Android 8.0 with no crash"
