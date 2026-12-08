#!/bin/bash
# Screenshots for the install guide in README.md, from a stock Android TV emulator: the
# developer-mode and "unknown sources" settings, Android's installer, and SamFlix's
# first screen. Run by the "Guide screenshots" workflow (by hand). Each picture is printed
# to the log as ::GUIDE::name::<base64 JPEG>, and the box to highlight as ::BOX::name::l,t,r,b.
APK="$1"; mkdir -p guide
key() { for k in "$@"; do adb shell input keyevent "KEYCODE_$k"; sleep 0.8; done; }
dump() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml > /tmp/ui.xml; }
shot() {
  adb exec-out screencap -p > guide/$1.png
  python3 -c "
from PIL import Image; im = Image.open('guide/$1.png').convert('RGB')
im.resize((1280, int(im.height * 1280 / im.width))).save('guide/$1.jpg', quality=88)"
  echo "::GUIDE::$1::$(base64 -w0 guide/$1.jpg)"
  [ -n "$2" ] && echo "::BOX::$1::$2"
  echo "shot $1 done"
}
# Moves down (or [direction]) until the selected item shows [text]; prints its box.
focus() {
  for i in $(seq 1 25); do
    dump; b=$(python3 tools/ui_focus.py "$1" /tmp/ui.xml) && { echo "$b"; return 0; }
    key "${2:-DPAD_DOWN}"
  done
  echo "couldn't select '$1'" >&2; return 1
}
find_box() { dump; python3 tools/ui_focus.py "$1" /tmp/ui.xml --find; }
tap() { b=$(find_box "$1") || return 1; set -- ${b//,/ }; adb shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 )); }

adb shell settings put system screen_off_timeout 1800000
key HOME; sleep 3

# --- Developer mode: About > Build, pressed 7 times
adb shell am start -a android.settings.DEVICE_INFO_SETTINGS; sleep 4
b=$(focus "Build"); shot g01-about-build "$b"
for i in 1 2 3 4 5 6 7; do adb shell input keyevent KEYCODE_DPAD_CENTER; sleep 0.35; done
sleep 0.3; shot g02-now-a-developer "$b"

# --- Android's installer, as Downloader opens it
adb push "$APK" /data/local/tmp/SamFlix.apk >/dev/null; adb shell chmod 644 /data/local/tmp/SamFlix.apk
adb shell am start -a android.intent.action.VIEW -d file:///data/local/tmp/SamFlix.apk -t application/vnd.android.package-archive; sleep 6
b=$(find_box "Install"); shot g03-install-prompt "$b"
tap "Install"; sleep 20
b=$(find_box "Open"); shot g04-installed "$b"
adb shell pm list packages | grep -q tv.plexflix.app || adb install -r "$APK"

# --- Apps > Security & restrictions > Unknown sources > (app) > Allowed
adb shell am start -a android.settings.APPLICATION_SETTINGS; sleep 4
b=$(focus "Security"); shot g05-apps-security "$b"
key DPAD_CENTER; sleep 3
b=$(focus "Unknown sources"); shot g06-unknown-sources "$b"
key DPAD_CENTER; sleep 3
b=$(focus "SamFlix"); shot g07-unknown-sources-list "$b"
key DPAD_CENTER; sleep 3; dump; shot g08-app-switch-off
key DPAD_CENTER; sleep 2; shot g09-app-switch-on

# --- SamFlix's first screen
key HOME; sleep 2
adb shell monkey -p tv.plexflix.app -c android.intent.category.LEANBACK_LAUNCHER 1 >/dev/null 2>&1; sleep 14
shot g10-samflix-sign-in
adb logcat -d | grep -i "SamFlix" | tail -20
