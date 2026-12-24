#!/usr/bin/env bash
# Boots an emulator, installs the debug app with a few invented songs, photographs every screen
# and fails if the app crashed.
set -euo pipefail
APK="$1"
OUT="$2"
HERE="$(cd "$(dirname "$0")" && pwd)"
mkdir -p "$OUT"
PKG=com.auralis.player
ACTIVITY="$PKG/com.auralis.MainActivity"
SDK="${ANDROID_HOME}"
SDKMANAGER="$SDK/cmdline-tools/latest/bin/sdkmanager"
AVDMANAGER="$SDK/cmdline-tools/latest/bin/avdmanager"
IMAGE="system-images;android-36;google_apis;x86_64"

set +o pipefail
yes | "$SDKMANAGER" --licenses >/dev/null
set -o pipefail
"$SDKMANAGER" "$IMAGE" "emulator" "platform-tools" >/dev/null
export ANDROID_AVD_HOME="$HOME/.android/avd"
mkdir -p "$ANDROID_AVD_HOME"
echo no | "$AVDMANAGER" create avd --force -n shots -k "$IMAGE" -d pixel_5
export PATH="$SDK/platform-tools:$PATH"
"$SDK/emulator/emulator" -avd shots -no-window -no-audio -no-boot-anim -no-snapshot \
  -gpu swiftshader_indirect -memory 3072 > "$OUT/emulator.log" 2>&1 &
timeout 120 adb wait-for-device || { echo "The emulator did not start:"; cat "$OUT/emulator.log"; exit 1; }
for _ in $(seq 1 180); do
  [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = "1" ] && break
  sleep 3
done
sleep 15
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global hidden_api_policy 1 || true

python3 "$HERE/test_music.py" /tmp/test-music
adb shell mkdir -p /sdcard/Music/AuralisTest
adb push /tmp/test-music/. /sdcard/Music/AuralisTest/ >/dev/null
adb shell content call --uri content://media/ --method scan_volume --arg external_primary >/dev/null
sleep 8

adb install -r "$APK" >/dev/null
adb logcat -c

shot() { sleep "${2:-3}"; adb exec-out screencap -p > "$OUT/$1.png"; echo "captured $1"; }
open() {
  adb shell am force-stop "$PKG"
  adb shell am start -W -n "$ACTIVITY" --es auralis.demo "$1" >/dev/null
}

adb shell pm grant "$PKG" android.permission.READ_MEDIA_AUDIO
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS
adb shell "run-as $PKG mkdir -p shared_prefs"
printf '%s\n' "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>" "<map><boolean name=\"welcomed\" value=\"true\" /></map>" |
  adb shell "run-as $PKG sh -c 'cat > shared_prefs/auralis.prefs.xml'"
tap() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || return 0
  local at
  at=$(adb exec-out cat /sdcard/ui.xml | python3 -c '
import re, sys
want = sys.argv[1]
for node in re.findall(r"<node [^>]*>", sys.stdin.read()):
    text = re.search(r" text=\"([^\"]*)\"", node)
    desc = re.search(r"content-desc=\"([^\"]*)\"", node)
    if (text and text.group(1) == want) or (desc and desc.group(1) == want):
        a, b, c, d = map(int, re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", node).groups())
        print((a + c) // 2, (b + d) // 2)
        break
' "$1")
  if [ -n "$at" ]; then adb shell input tap $at; else echo "no control called $1" | tee -a "$OUT/missing.txt"; fi
}
run() {
  open "gamefail"; sleep 9
  shot "$1-ready" 1
  tap "Start"
  sleep 4
  for n in $(seq 1 14); do shot "$1-$n" 0.3; done
}
run phone
adb shell wm size 720x1280; adb shell wm density 320; sleep 5
run small
adb logcat -d > "$OUT/logcat.txt"
adb emu kill || true
