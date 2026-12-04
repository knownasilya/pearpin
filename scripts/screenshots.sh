#!/bin/sh
# Takes the app's screenshots on your machine: installs the APK on a running
# emulator (or a phone, over adb), pairs it with two fake friends
# (test/fake-friend.js, over the public HyperDHT), drives the UI with
# uiautomator, and saves the screens to screenshots/.
#
#   npm run screenshots                       uses the release APK from android:build
#   npm run screenshots -- path/to/app.apk
#
# Needs adb and python3, and an emulator that is booted (an Android 14
# Pixel image works). It reinstalls pearpin, so use an emulator rather than
# your own phone.
set -eu
APK="${1:-android/app/build/outputs/apk/release/app-release.apk}"
[ -f "$APK" ] || { echo "No APK at $APK: run npm run android:build first, or pass one" >&2; exit 1; }
adb get-state > /dev/null 2>&1 || { echo "No device: start an emulator first" >&2; exit 1; }
OUT=screenshots
UI="python3 scripts/ui.py"
mkdir -p "$OUT"
# The emulator is gone after this script, so keep its log now.
# Artifacts are not always reachable, so a failed run prints what matters.
finish() {
  code=$?
  adb logcat -d > "$OUT/logcat.txt" 2>/dev/null || true
  if [ "$code" != 0 ]; then
    echo "::group::logcat (app)"
    grep -E "AndroidRuntime|FATAL|pearpin|bare|Worklet|osmdroid" "$OUT/logcat.txt" | tail -150
    echo "::endgroup::"
    echo "::group::screen"
    adb shell uiautomator dump /sdcard/ui.xml; adb exec-out cat /sdcard/ui.xml | head -c 6000; echo
    adb shell dumpsys activity activities | grep -E "mResumedActivity|topResumedActivity" || true
    echo "::endgroup::"
    for f in .ci-friends/*/log; do echo "== $f"; tail -20 "$f"; done
  fi
}
trap finish EXIT

shot() {
  sleep "${2:-2}"
  adb exec-out screencap -p > "$OUT/$1.png"
  echo "saved $OUT/$1.png"
}

# Let a cold-booted emulator settle before driving it.
sleep 20
adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS > /dev/null || true
adb install -r "$APK"
for p in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION ACCESS_BACKGROUND_LOCATION POST_NOTIFICATIONS; do
  adb shell pm grant dev.pearpin android.permission.$p || true
done
adb shell dumpsys deviceidle whitelist +dev.pearpin || true
# The emulator console is sometimes slow to come up; the fix is a nicety.
for _ in 1 2 3 4 5; do adb emu geo fix 13.4050 52.5200 && break; sleep 3; done || true

# A fake friend whose key is as high as it gets, so the emulator (behind the
# emulator's NAT) is always the side that dials.
start_friend() {
  dir=".ci-friends/$1"
  mkdir -p "$dir"
  node -e '
    const DHT = require("hyperdht"); const crypto = require("crypto")
    for (;;) {
      const seed = crypto.randomBytes(32)
      if (DHT.keyPair(seed).publicKey[0] === 0xff) {
        require("fs").writeFileSync(process.argv[1], JSON.stringify({ seed: seed.toString("hex") }))
        break
      }
    }' "$dir/state.json"
  node test/fake-friend.js --dir "$dir" --name "$1" --at "$2" --ping-back "$3" > "$dir/log" 2>&1 &
  for _ in $(seq 60); do
    code=$(sed -n 's/^INVITE //p' "$dir/log")
    [ -n "$code" ] && break
    sleep 1
  done
  echo "$code"
}

add_friend() {
  $UI tap "~Add a friend" 30
  $UI wait "Paste their code instead" 30
  if [ -n "${3:-}" ]; then shot "$3" 4; fi
  $UI tap "Paste their code instead"
  $UI tap-class android.widget.EditText
  adb shell input text "$1"
  adb shell input keyevent 111 # escape: hide the keyboard
  $UI tap "Add"
  if $UI wait "Show the map" 120; then
    if [ -n "$2" ]; then shot "$2" 1; fi
    $UI tap "Show the map"
  else
    shot "failed-pairing" 0
    adb shell input keyevent 4
  fi
}

ANA=$(start_friend Ana 52.5262,13.4170 15)
BEN=$(start_friend Ben 52.5140,13.3890 3)
echo "Ana: $ANA"
echo "Ben: $BEN"

adb shell am start -n dev.pearpin/.MainActivity
$UI wait "Continue" 60
shot 01-onboarding
$UI tap-class android.widget.EditText
adb shell input text "Sam"
adb shell input keyevent 111
shot 01-onboarding-name 2
$UI tap "Continue"

$UI wait "No friends yet" 60
shot 02-no-friends 8

add_friend "$ANA" 04-paired 03-add-friend
add_friend "$BEN" ""

# Wait for both locations, then for the map tiles.
$UI wait "~battery" 120 || true
shot 05-map 15
$UI tap "Ben"
shot 06-friend 3

# Ping Ben; he pings back within seconds, while the app is open: a banner,
# not a notification.
$UI tap "Ping"
$UI wait "Ben pinged you" 60 && shot 08-ping-banner 0 || shot 08-no-ping-banner 0

# Away from the app, the notification area stays clear...
adb shell input keyevent 3
sleep 3
adb shell cmd statusbar expand-notifications
shot 09-shade-quiet 3
adb shell cmd statusbar collapse

# ...until a friend pings: Ana answers a ping 15 s later.
adb shell am start -n dev.pearpin/.MainActivity
$UI tap "Ana" 30
$UI tap "Ping" 30
adb shell input keyevent 3
sleep 25
shot 10-status-bar-ping 0
adb shell cmd statusbar expand-notifications
shot 11-ping-notification 3
adb shell cmd statusbar collapse

adb shell am start -n dev.pearpin/.MainActivity
adb shell cmd uimode night yes
shot 07-map-dark 8
