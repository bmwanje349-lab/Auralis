#!/usr/bin/env bash
# Installs the APK on Android 8.0 (the oldest supported version), opens it and presses Back.
set -euo pipefail
SDK="${ANDROID_HOME}"
TOOLS="$SDK/cmdline-tools/latest/bin"
IMAGE="system-images;android-26;google_apis;x86"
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
adb logcat -c
adb shell am start -W -n com.auralis.player/com.auralis.MainActivity
sleep 10
adb shell input keyevent KEYCODE_BACK
sleep 5
adb logcat -d > logcat.txt
adb emu kill || true
if grep -A20 "FATAL EXCEPTION\|Fatal signal" logcat.txt | grep -q com.auralis; then
  grep -A30 "FATAL EXCEPTION\|Fatal signal" logcat.txt
  exit 1
fi
echo "Opened on Android 8.0 with no crash"
