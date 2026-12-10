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
IMAGE="system-images;android-34;google_apis;x86_64"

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

# First run, before any permission.
adb shell am start -W -n "$ACTIVITY" >/dev/null
shot 01-welcome 6

adb shell pm grant "$PKG" android.permission.READ_MEDIA_AUDIO
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS
adb shell "run-as $PKG mkdir -p shared_prefs"
prefs() {
  adb shell am force-stop "$PKG"
  printf '%s\n' "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>" "<map>" \
    "<boolean name=\"welcomed\" value=\"true\" />" "<int name=\"theme\" value=\"$1\" />" \
    "<int name=\"accent\" value=\"$2\" />" "</map>" |
    adb shell "run-as $PKG sh -c 'cat > shared_prefs/auralis.prefs.xml'"
}
prefs 0 0

open "play:0";      shot 02-now-playing 9
adb shell dumpsys media_session | grep -A12 -i "auralis" > "$OUT/media-session.txt" || true
adb shell input keyevent KEYCODE_MEDIA_NEXT
shot 03-now-playing-next 5
open "play:0"; sleep 7
# The lyrics button sits at the left of the bottom row.
adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || true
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
tap "Lyrics";       shot 04-lyrics 6
open "mini:1";      shot 05-home 7
adb shell input swipe 540 1800 540 700 300; shot 06-home-scrolled 3
open "library:0";   shot 07-songs 6
open "library:1";   shot 08-albums 6
open "library:2";   shot 09-artists 6
open "library:3";   shot 10-playlists 6
open "album:0";     shot 11-album 6
open "discover";    shot 12-discover 14
open "librarysearch"; shot 12b-library-search 6
adb shell input text "n"; shot 13-search-results 4
open "sound:0";     shot 14-equalizer 6
tap "Bass lover";   shot 15-equalizer-preset 3
open "sound:1";     shot 16-effects 6
adb shell input swipe 540 1700 540 500 300; shot 17-effects-more 3
open "queue:0";     shot 18-queue 9
open "menu:2";      shot 19-song-menu 6
open "settings";    shot 20-settings 5
# The online Music page, with real charts from the internet.
open "music";               shot 26-music 14
adb shell input swipe 540 1800 540 500 300; shot 27-music-chart 5
open "music";  sleep 12;    tap "Preview"; shot 28-music-preview 6
open "artist:Rema";         shot 29-artist 16
adb shell input swipe 540 1800 540 500 300; shot 30-artist-songs 5
open "musicfind:Azawi";     shot 31-music-search 14
# Another country must give other charts.
adb shell am force-stop "$PKG"
adb shell "run-as $PKG sed -i 's#</map>#<string name=\"chart_country\">ug</string></map>#' shared_prefs/auralis.prefs.xml"
open "music";               shot 32-music-uganda 14
tap "African";              shot 34-music-african 25
tap "International";        shot 35-music-international 25

prefs 1 1
open "music";               shot 33-dark-music 14
open "mini:3";      shot 21-dark-home 7
open "play:6";      shot 22-dark-now-playing 9
open "sound:0";     shot 23-dark-equalizer 6

# Playback must really be moving, and nothing may have crashed.
open "play:0"; sleep 8
adb shell dumpsys media_session | grep -E "state=PlaybackState" > "$OUT/state-a.txt" || true
sleep 6
adb shell dumpsys media_session | grep -E "state=PlaybackState" > "$OUT/state-b.txt" || true
adb shell input keyevent KEYCODE_HOME
shot 24-after-home 2
adb shell cmd statusbar expand-notifications; shot 25-notification 3
adb shell cmd statusbar collapse

adb logcat -d > /tmp/logcat.txt
grep -E "FATAL EXCEPTION|Fatal signal|ANR in $PKG" -A30 /tmp/logcat.txt > "$OUT/crashes.txt" || true
grep -E "auralis|Auralis" /tmp/logcat.txt | tail -300 > "$OUT/app-log.txt" || true
adb emu kill || true
if grep -q "$PKG" "$OUT/crashes.txt"; then
  echo "The app crashed:"; cat "$OUT/crashes.txt"; exit 1
fi
