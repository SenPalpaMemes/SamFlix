#!/bin/bash
# Drives the app on an Android TV emulator against mock_plex.py: presses remote keys,
# takes screenshots and prints the app's log. Run by the "Emulator test" workflow.
APK="$1"; OUT=shots; mkdir -p $OUT
MAIN="plexflix.app/.ui.MainActivity"
key() { for k in "$@"; do adb shell input keyevent "KEYCODE_$k"; sleep 1; done; }
top() { adb shell dumpsys activity activities | grep -m1 -E "topResumedActivity|mResumedActivity"; }
# Press BACK until the named screen is in front (at most 4 times).
back_until() { for i in 1 2 3 4; do t=$(top); echo "$t" | grep -q "$1" && return; echo "$t" | grep -q tv.plexflix || return; key BACK; sleep 1; done; }
shot() {
  adb exec-out screencap -p > "$OUT/$1.png"
  ffmpeg -loglevel error -y -i "$OUT/$1.png" -vf scale=640:-1 -q:v 7 "$OUT/$1.jpg" && echo "::SHOT::$1::$(base64 -w0 "$OUT/$1.jpg")"
  echo "TOP[$1]: $(top)"
}
# Each log section also keeps any crash, "not responding" or StrictMode report (slow work
# on the main thread, leaks) for the summary at the end.
logs() {
  echo "===== LOG $1"
  adb logcat -d > /tmp/section.log
  grep "Trailer framing" /tmp/section.log >> /tmp/framing.log || true
  grep -E " SamFlix|AndroidRuntime|FATAL" /tmp/section.log | tail -n ${2:-40}
  # Only this app's crashes (the system TV app on some images crashes on its own).
  grep -E "FATAL EXCEPTION|ANR in tv.plexflix" -A14 /tmp/section.log | grep -B2 -A12 "Process: tv.plexflix\|ANR in tv.plexflix" | sed "s/^/[$1] /" >> /tmp/crashes.log
  grep -E " StrictMode: " /tmp/section.log | sed -E 's/^.* StrictMode: //' >> /tmp/strict-raw.log
  # The test build's watchdog: where the main thread was when it stalled for over 2 s.
  grep -A30 "Watchdog: main thread" /tmp/section.log | grep " SamFlix" | sed "s/^/[$1] STALL /" >> /tmp/crashes.log
  adb logcat -c
}
: > /tmp/crashes.log; : > /tmp/strict-raw.log
# The token "no-livetv" is a user without tuner access: no Live TV tab (the tab order
# the steps below rely on). The Live TV steps at the end use a user with access.
launch() { adb shell am start -n tv.plexflix.app/.ui.MainActivity --es demoServer http://10.0.2.2:8099 --es demoToken no-livetv --ez demoCache true "$@"; }
# Starts the app afresh. Google TV's launcher can put a promotion up over everything:
# if it has, dismiss it and start again.
fresh() {
  adb shell am force-stop tv.plexflix.app; launch "$@"; sleep 12
  if top | grep -q -E "tvlauncher|leanbacklauncher"; then key BACK; sleep 2; adb shell am force-stop tv.plexflix.app; launch "$@"; sleep 12; fi
}

# ------------------------------------------------------------------ picture
# Dolby Vision / HDR rules, on pretend TVs (the emulator can't show HDR): what each title
# plays as, what the Picture button offers or why it's locked, and the download choices.
# Mock titles: 9 4K P8.1 too big for any connection (HD copy), 10 4K SDR, 11 4K P8.1 (HD copy),
# 12 4K P7, 13 4K P5 (HD copy), 14 4K P5 with no HD copy.
pcheck() {  # name, then the text the app's log must (or with !, must not) contain
  local want="$2" neg=""; [ "${want:0:2}" = "! " ] && { neg=1; want="${want:2}"; }
  if adb logcat -d | grep -F -q -- "$want"; then found=1; else found=""; fi
  if [ "$found" != "$neg" ]; then echo "PICTURE OK: $1"
  else echo "PICTURE FAIL: $1 (looked for: $2)"; echo "PICTURE FAIL: $1" >> /tmp/crashes.log; fi
}
play_on() {  # TV kind, title, any extra arguments
  local tv=$1 rk=$2; shift 2
  adb logcat -c; fresh --es demoScreen $tv --es demoPlay $rk "$@"; sleep 8
}
picture_tests() {
  play_on dv 11 --ez demoPicture true; shot 50-p81-dv-picture-choices
  pcheck "P8.1 on a Dolby Vision TV: both choices, Dolby Vision first" "Picture: Dolby Vision (Profile 8.1), HDR (HDR10) (using Dolby Vision (Profile 8.1)), Dolby Vision decoded as HEVC: false, button shown"
  # Pick HDR: playback restarts, and the choice is kept for next time
  key DPAD_DOWN DPAD_CENTER; sleep 6; shot 50b-p81-dv-hdr-picked
  pcheck "picking HDR plays the HDR10 picture" "Dolby Vision decoded as HEVC: true"
  pcheck "...and is remembered" "Picture chosen: HDR (HDR10)"
  logs picture-p81-dv 30
  play_on dv 11
  pcheck "the HDR choice is used again for this title" "(using HDR (HDR10)), Dolby Vision decoded as HEVC: true"
  logs picture-remembered 20

  play_on hdr 11; shot 51-p81-hdr-tv
  pcheck "P8.1 on an HDR10 TV: HDR only, no button" "Picture: HDR (HDR10) (using HDR (HDR10)), Dolby Vision decoded as HEVC: true, button hidden"
  logs picture-p81-hdr 20

  play_on sdr4k 11 --ez demoPicture true; shot 52-p81-sdr-tv-locked
  pcheck "HDR 4K on a 4K SDR TV: converted to 4K SDR" "4K converted by the server: HEVC SDR"
  pcheck "...Picture locked to SDR" "Picture: locked SDR"
  logs picture-sdr-tv 30

  play_on dv 12; shot 53-p7-dv-tv
  pcheck "P7 on a Dolby Vision TV that can't convert it: HDR10 base layer through HEVC" "Picture: HDR (HDR10) (using HDR (HDR10)), Dolby Vision decoded as HEVC: true, button hidden"
  logs picture-p7 20

  # Profile 7 converted to 8.1 on the device (a pretend Dolby Vision TV whose decoder takes
  # Profile 8; the emulator's HEVC decoder then shows the base layer of the converted stream).
  # Titles 12 and 15 are real Profile 7 FEL and MEL files (tools/make_p7_clips.sh).
  play_on dvp7 12 --ez demoPicture true; sleep 4; shot 53a-p7-fel-converted-choices
  pcheck "converter loaded on this device" "! Dolby Vision converter not available"
  pcheck "P7 FEL: converted on the device" "Dolby Vision: converting dvhe.07."
  pcheck "...the first RPU says FEL" "Dolby Vision: the first RPU says FEL"
  pcheck "...the choice is named FEL → 8.1, with HDR10 beside it" "Picture: Dolby Vision (FEL → Profile 8.1), HDR (HDR10) (using Dolby Vision (FEL → Profile 8.1))"
  pcheck "...frames converted, with the time taken" "Dolby Vision conversion: 24 frames"
  pcheck "...no RPU failed" "! RPUs wouldn't convert"
  logs picture-p7-fel 40
  play_on dvp7 15; sleep 4; shot 53b-p7-mel-converted
  pcheck "P7 MEL: the first RPU says MEL" "Dolby Vision: the first RPU says MEL"
  pcheck "...named MEL → 8.1" "Dolby Vision (MEL → Profile 8.1)"
  logs picture-p7-mel 30
  play_on dvp7 12 --ez demoDvP7 false
  pcheck "kill switch off: P7 plays as HDR10, no choice" "Picture: HDR (HDR10) (using HDR (HDR10)), Dolby Vision decoded as HEVC: true, button hidden"
  pcheck "...and nothing is converted" "! Dolby Vision: converting dvhe.07"
  logs picture-p7-off 20
  play_on dvp7 12 --ez demoDvP7 true --ez demoDvFail true; sleep 6; shot 53c-p7-forced-failure
  pcheck "forced failure: falls back to HDR10" "Dolby Vision conversion failing"
  pcheck "...with the notice" "Dolby Vision failed: Dolby Vision didn't start on this TV, so it's playing in HDR10."
  pcheck "...and plays on in HDR10" "(using HDR (HDR10)), Dolby Vision decoded as HEVC: true"
  logs picture-p7-fail 30
  play_on hdr 12 --ez demoDvFail false
  pcheck "P7 on an HDR10 TV: HDR10, no converted choice" "Picture: HDR (HDR10) (using HDR (HDR10)), Dolby Vision decoded as HEVC: true, button hidden"
  logs picture-p7-hdr 20
  # An original download of the Profile 7 title plays converted too.
  adb logcat -c; fresh --es demoScreen dvp7 --es demoDownload 12; sleep 15
  play_on dvp7 12
  pcheck "P7 original download: played from the drive" "Playing from the local cache"
  pcheck "...and converted" "Dolby Vision: converting dvhe.07."
  logs picture-p7-download 30

  play_on dv 13; shot 54-p5-dv-tv
  pcheck "P5 on a Dolby Vision TV: plays as Dolby Vision" "Picture: Dolby Vision (Profile 5) (using Dolby Vision (Profile 5)), Dolby Vision decoded as HEVC: false, button hidden"
  logs picture-p5-dv 20

  play_on hdr 13 --ez demoPicture true; shot 55-p5-hdr-tv-hd-version
  pcheck "P5 on an HDR10 TV: the HD copy instead" "4K plan: PlayHd"
  pcheck "...locked as the HD version" "Picture: locked HD version"
  logs picture-p5-redirect 30

  play_on hdr 14; shot 56-p5-no-hd-copy
  pcheck "P5 with no HD copy on an HDR10 TV: not played" "4K plan: Refuse"
  logs picture-p5-refuse 20

  play_on dv 9 --ez demoPicture true; shot 57-slow-4k-dv-tv-locked
  pcheck "4K too big for the connection on a DV TV: 4K HEVC HDR10 conversion" "4K converted by the server: HEVC HDR10"
  pcheck "...locked to HDR10, with the Dolby Vision explanation" "Picture: locked HDR (HDR10) 🔒: Locked to HDR10. This film is being compressed by the server to fit your connection, which removes Dolby Vision."
  logs picture-slow-4k 30

  adb logcat -c; adb shell am force-stop tv.plexflix.app
  launch --es demoScreen dv --es demoOpen 14 --ei demoTheme 0; sleep 8
  key DPAD_RIGHT DPAD_RIGHT DPAD_CENTER; sleep 5; shot 59a-download-choices-p5
  pcheck "P5: no compressed version made from the Dolby Vision-only file" "! compressed ["
  logs picture-downloads-p5 10

  play_on hd 11; shot 58-4k-on-hd-tv
  pcheck "4K on an HD TV: the HD version is offered" "4K plan: OfferHd"
  logs picture-hd-tv 20

  # Download choices: 4K compressed is HEVC, HDR10 or SDR to suit the TV; none for P5
  for tv in hdr sdr4k; do
    adb logcat -c; adb shell am force-stop tv.plexflix.app
    launch --es demoScreen $tv --es demoOpen 9 --ei demoTheme 0; sleep 8
    key DPAD_RIGHT DPAD_RIGHT DPAD_CENTER; sleep 5; shot 59-download-choices-$tv
    look=HDR10; [ $tv = sdr4k ] && look=SDR
    pcheck "$tv TV: 4K compressed is HEVC $look" "4K compressed [HEVC · 4K $look · 20 Mbps"
    pcheck "$tv TV: ...never H.264 at 4K" "! H.264 · 4K"
    logs picture-downloads-$tv 10
  done
}
summary() {
  echo "===== CRASHES AND FREEZES"
  if [ -s /tmp/crashes.log ]; then cat /tmp/crashes.log; else echo "none"; fi
  echo "(StrictMode reports are summarised by the workflow, with names restored)"
  grep -q "FATAL EXCEPTION\|ANR in\|TRAILER FAIL\|UPDATE FAIL\|COLOURBLIND FAIL\|ROWS FAIL\|PICTURE FAIL\|SLEEP FAIL" /tmp/crashes.log && exit 1
  exit 0
}

adb install -r "$APK"
adb logcat -c
# Only one part, when asked (the workflow's "section" input).
if [ "$2" = picture ]; then picture_tests; summary; fi
launch --ei demoSubtitleFont 1   # subtitles in OpenDyslexic from here on
sleep 14; shot 01-home
sleep 5;  shot 02-home-trailer
# OK while the trailer is playing starts the title itself
key DPAD_CENTER; sleep 5; shot 03-show-page-from-continue-watching
key DPAD_DOWN; sleep 1; shot 03b-episode-download-buttons
key DPAD_UP DPAD_UP; sleep 1; key DPAD_RIGHT; sleep 3; shot 03c-season-2-on-highlight
back_until $MAIN; sleep 1
# details (film with an edition), download it, then direct play
key DPAD_DOWN DPAD_CENTER; sleep 4; shot 04-details
key DPAD_RIGHT DPAD_RIGHT DPAD_CENTER; sleep 4; shot 05-download-started
key DPAD_LEFT DPAD_LEFT DPAD_CENTER; sleep 12; shot 06-player
# Checked first, while the short (30 s) test video still has time to run:
# up brings the controls (play selected); down reaches the progress bar, down again the
# track buttons
key DPAD_UP; sleep 1; key DPAD_DOWN; sleep 0.5; key DPAD_DOWN; sleep 1; shot 06b-track-buttons
key DPAD_CENTER; sleep 2; shot 06c-audio-choices
key BACK; sleep 1; key BACK; sleep 1
# left/right with the controls hidden stop on chapter marks
key DPAD_LEFT; sleep 0.5; key DPAD_RIGHT; sleep 1; shot 06a-chapter-skip
# scrubbing on the progress bar stops on chapters
key DPAD_UP; sleep 0.5; key DPAD_DOWN; sleep 0.5; key DPAD_RIGHT; sleep 0.5; shot 06d-chapter-scrub
# the remote's rewind and fast-forward buttons scrub too, whatever has focus
key MEDIA_REWIND; sleep 1; key MEDIA_FAST_FORWARD; sleep 0.3; shot 06f-fast-forward-button
# holding right scrubs (and commits on release)
adb shell input keyevent --longpress KEYCODE_DPAD_RIGHT; sleep 0.3; shot 06e-held-scrub
sleep 2
key BACK; sleep 1
logs play
# Start again from the home screen, wherever the short test video left the player.
fresh
key DPAD_DOWN; sleep 1
# a film that has two editions
key DPAD_RIGHT DPAD_CENTER; sleep 4; shot 07a-editions
back_until $MAIN; sleep 2
# a title whose file fails: retries, then server conversion
key DPAD_RIGHT DPAD_RIGHT DPAD_RIGHT DPAD_RIGHT DPAD_RIGHT DPAD_CENTER; sleep 4; key DPAD_CENTER; sleep 28; shot 07b-converted-player
logs conversion 60
back_until $MAIN; sleep 2
# a 4K title the connection can't carry
key DPAD_RIGHT DPAD_RIGHT DPAD_CENTER; sleep 4; key DPAD_CENTER; sleep 7; shot 08-4k-needs-hdr
logs 4k
key DPAD_CENTER; sleep 10; shot 08b-switched-to-hd
logs hd-switch
launch; sleep 6
back_until $MAIN; sleep 2
# tabs, downloads and settings
key DPAD_UP DPAD_UP DPAD_UP; sleep 1; shot 09-nav
key DPAD_RIGHT; sleep 3; key DPAD_DOWN; sleep 1; shot 10-movies-tab-all-button
key DPAD_LEFT; sleep 1; key DPAD_CENTER; sleep 2; shot 11-all-movies
sleep 2; shot 11a0-preview-opening
sleep 6; shot 11a-preview-trailer
sleep 8; shot 11a1-text-faded
key DPAD_RIGHT; sleep 7; shot 11a2-preview-next-poster
key DPAD_DOWN; sleep 7; shot 11a3-down-reopens-above-next-row
# Row one: title 5 has only an online trailer, title 6 none (artwork only).
key DPAD_UP; sleep 1; key DPAD_RIGHT DPAD_RIGHT DPAD_RIGHT; sleep 7; shot 11c-online-only-trailer
key DPAD_RIGHT; sleep 7; shot 11d-no-trailer-artwork-only
key DPAD_RIGHT DPAD_RIGHT DPAD_RIGHT DPAD_RIGHT DPAD_RIGHT DPAD_RIGHT DPAD_RIGHT DPAD_DOWN DPAD_CENTER; sleep 3; shot 11b-letter-jump
back_until $MAIN; sleep 1
# All TV Shows: the show's own copy has no trailer, so it borrows its other copy's local one.
key DPAD_UP DPAD_RIGHT; sleep 3; key DPAD_DOWN; sleep 1; key DPAD_LEFT; sleep 1; key DPAD_CENTER; sleep 10; shot 11e-show-borrows-trailer
back_until $MAIN; sleep 1
key DPAD_UP DPAD_RIGHT; sleep 4; shot 12-kids-tab
key DPAD_RIGHT; sleep 2; key DPAD_DOWN; sleep 1; shot 13-downloads
key DPAD_CENTER; sleep 8; shot 14-play-from-cache
logs cache
back_until $MAIN; sleep 1
key DPAD_UP DPAD_UP DPAD_RIGHT DPAD_RIGHT; sleep 2; key DPAD_DOWN; sleep 1; shot 15-settings
key DPAD_CENTER; sleep 1; shot 16-settings-changed
key DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN; sleep 1; shot 16b-settings-subtitles
key DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN; sleep 1; shot 16c-settings-playback
logs end
# pink theme
adb shell am force-stop tv.plexflix.app
launch --ei demoTheme 1
sleep 12; shot 17-pink-home
key DPAD_DOWN DPAD_CENTER; sleep 4; shot 18-pink-details
back_until $MAIN; key DPAD_UP DPAD_UP DPAD_UP DPAD_RIGHT DPAD_RIGHT DPAD_RIGHT DPAD_RIGHT DPAD_RIGHT DPAD_RIGHT; sleep 2; shot 19-pink-settings
# a part-watched show: Resume, Watch from beginning, and From start under the part-watched episode
fresh --es demoOpen 100; shot 19b-pink-show-watch-from-beginning
key DPAD_DOWN DPAD_DOWN DPAD_DOWN; sleep 1; key DPAD_RIGHT; sleep 1; key DPAD_DOWN; sleep 1; shot 19c-pink-episode-from-start
# Downloads keep going after leaving the app, even when Android reclaims the app's memory.
adb shell am force-stop tv.plexflix.app
launch; sleep 12
key DPAD_DOWN DPAD_CENTER; sleep 4
key DPAD_RIGHT DPAD_RIGHT DPAD_CENTER; sleep 2   # remove the earlier download of this title
key DPAD_CENTER; sleep 4                          # and download it again
F=$(adb shell ls /sdcard/Android/data/tv.plexflix.app/files/cache/ 2>/dev/null | tr -d '\r' | grep -m1 '^1\.')
adb shell input keyevent KEYCODE_HOME; sleep 2
adb shell am kill tv.plexflix.app                 # what a TV does when another app needs memory
s1=$(adb shell stat -c %s /sdcard/Android/data/tv.plexflix.app/files/cache/$F 2>/dev/null | tr -d '\r'); sleep 12
s2=$(adb shell stat -c %s /sdcard/Android/data/tv.plexflix.app/files/cache/$F 2>/dev/null | tr -d '\r')
echo "BACKGROUND DOWNLOAD: file=$F after_leaving=$s1 twelve_seconds_later=$s2"
adb shell ps -A | grep plexflix
adb shell dumpsys activity services tv.plexflix.app | grep -E "ServiceRecord|isForeground" | head -4
logs background-download

# A 4K film too big for the drive: Download offers the choices, with sizes and why some
# can't be picked; the compressed one is made by the server, then downloaded.
adb shell am force-stop tv.plexflix.app
launch --es demoOpen 10 --ei demoTheme 0; sleep 8; shot 30-4k-details
key DPAD_RIGHT DPAD_RIGHT DPAD_CENTER; sleep 4; shot 30b-download-choices
key DPAD_CENTER; sleep 3; shot 30c-server-preparing
sleep 12; shot 30d-compressed-downloaded
logs download-choices 40

# The server out of reach: the connect screen offers the downloads, which play without it.
adb shell am force-stop tv.plexflix.app
launch --es demoServer http://10.0.2.2:9; sleep 20; shot 34-offline-connect-error
key DPAD_RIGHT DPAD_CENTER; sleep 3; shot 34b-offline-downloads
key DPAD_CENTER; sleep 8; shot 34c-offline-playing
logs offline 30

# Live TV, as a user with tuner access: the guide, the preview as the highlight moves,
# full screen after sitting on a channel for 20 seconds, channel up, and back.
adb shell am force-stop tv.plexflix.app; adb logcat -c
launch --es demoToken demo --es demoTab livetv
sleep 12; shot 22-livetv-guide
key DPAD_DOWN; sleep 1   # nothing has focus yet: the first press lands on the tab bar
key DPAD_DOWN; sleep 4; shot 23-livetv-preview
key DPAD_DOWN; sleep 1; key DPAD_DOWN; sleep 4; shot 24-livetv-recording-now
key DPAD_UP; sleep 1; key DPAD_RIGHT; sleep 2; shot 25-livetv-scheduled-next
key DPAD_LEFT; sleep 23; shot 26-livetv-fullscreen-after-20s
# with the banner gone, the first up only brings it back; the second changes channel
sleep 7; key DPAD_UP; sleep 1; shot 26b-livetv-first-press-banner-only
key DPAD_UP; shot 27a-livetv-tuning-card
sleep 4; shot 27-livetv-channel-up
# channel 9 is recording: left rewinds into the server's capture, back towards the start of the show
key DPAD_LEFT; sleep 4; shot 27b-livetv-rewound
# flipping faster than the tuners can follow (each tune takes the mock a second), then
# a picture must still arrive
for i in 1 2 3 4 5 6; do adb shell input keyevent KEYCODE_DPAD_UP; sleep 0.8; done
sleep 10; shot 27c-livetv-after-fast-flipping
logs livetv-flip 120
key BACK; sleep 2; shot 28-livetv-back-to-guide
logs livetv 80

# The remote's fast-forward and rewind buttons, on an episode played from the start.
adb shell am force-stop tv.plexflix.app
launch --es demoPlay 1011; sleep 14
key MEDIA_FAST_FORWARD; sleep 0.3; shot 28f-fast-forward-button
sleep 2; key MEDIA_REWIND; sleep 0.3; shot 28g-rewind-button
# "Alexa, pause" / Google Assistant: a pause sent to the app's media session
adb shell dumpsys media_session | grep -m3 -E "SamFlix|tv.plexflix" | sed 's/^ */SESSION: /'
adb shell dumpsys media_session | grep -A14 "tv.plexflix.app/SamFlix" | grep -m1 "state=" | cut -c1-90 | sed 's/^ */SESSION BEFORE PAUSE: /'
if [ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" -ge 30 ]; then adb shell cmd media_session dispatch pause; else adb shell media dispatch pause; fi; sleep 3
adb shell dumpsys media_session | grep -A14 "tv.plexflix.app/SamFlix" | grep -m1 "state=" | cut -c1-90 | sed 's/^ */SESSION AFTER PAUSE: /'
shot 28h-paused-by-voice-command
logs media-keys 20
# Previous / next episode buttons, half-way down the left and right sides with the controls
# up; each only when there is such an episode
fresh --es demoPlay 1012; sleep 6   # a loaded emulator can take a while to start playing
key DPAD_UP; sleep 1; shot 28i-episode-buttons
# left from play/pause: the replay button, then Previous episode
key DPAD_LEFT; key DPAD_LEFT; shot 28j-previous-selected
key DPAD_CENTER; sleep 10; key DPAD_UP; sleep 1; shot 28k-first-episode-no-previous
logs episode-buttons 30
# Episodes playing on with no remote press: "Are you still watching?" (limits shortened
# for the test), then the stream stops so the TV can sleep, and OK carries on.
# "Turn the TV off if no one answers": SamFlix asks for permission on Android's own screen
# (here the Accessibility list, as on most TV boxes). The test then switches SamFlix on in
# that list the way the viewer would, and checks that no answer puts the box to sleep.
adb shell am force-stop tv.plexflix.app
adb logcat -c
launch --ez demoAskTvPower true; sleep 7; shot 28x-tv-off-explained
key DPAD_CENTER; sleep 4; shot 28y-tv-off-accessibility-list
if top | grep -qiE "settings"; then echo "SLEEP OK: asking opened Android's settings ($(top))"
else echo "SLEEP FAIL: asking didn't open Android's settings ($(top))"; echo "SLEEP FAIL: prompt" >> /tmp/crashes.log; fi
adb logcat -d | grep "TV power:" | tail -4
echo "TV power: screens for accessibility here: $(adb shell pm query-activities --brief -a android.settings.ACCESSIBILITY_SETTINGS | tr '\n' ' ')"
key BACK; sleep 1; key BACK
adb shell am force-stop tv.plexflix.app
launch --es demoPlay 1011 --el demoStillWatchingMs 10000 --el demoStillWatchingAnswerMs 15000
# (Switched on after the app has started: stopping an app by force switches its service off.)
sleep 3
adb shell settings put secure enabled_accessibility_services tv.plexflix.app/tv.plexflix.app.player.TvPowerService
adb shell settings put secure accessibility_enabled 1
sleep 37; shot 29-still-watching
sleep 16
asleep=$(adb shell dumpsys power | grep -m1 -o "mWakefulness=[A-Za-z]*")
echo "TV power: after no answer, $asleep"
if adb logcat -d | grep -q "Still watching: turning the TV off" && [ "$asleep" = "mWakefulness=Asleep" ]; then echo "SLEEP OK: no answer turned the TV off"
else echo "SLEEP FAIL: no answer didn't turn the TV off ($asleep)"; echo "SLEEP FAIL: TV off" >> /tmp/crashes.log; fi
adb shell input keyevent KEYCODE_WAKEUP; sleep 3; shot 29b-stopped-woken-up
key DPAD_CENTER; sleep 8; shot 29c-carried-on-next-episode
adb shell settings delete secure enabled_accessibility_services
logs still-watching 40
# The server failing to answer: a plain-words message and Try again, which then works.
flaky() { adb shell am force-stop tv.plexflix.app; launch --es demoToken "$1"; sleep 12; }
flaky flaky1
# Google TV's launcher can put a promotion up over everything: dismiss it and start again.
if top | grep -q -E "tvlauncher|leanbacklauncher"; then key BACK; sleep 2; flaky flaky2; fi
shot 33-load-error
sleep 12; key DPAD_DOWN; sleep 1; key DPAD_DOWN; sleep 1; key DPAD_CENTER; sleep 5; shot 33b-after-try-again
logs load-error 20
# ------------------------------------------------------------------ colour blindness
# OpenDyslexic with each colour-blindness mode: the subtitle file's red/green/blue words are
# recoloured, for the file's own subtitle (direct play, title 4; title 1 plays from its download) and for one drawn from
# OpenSubtitles (converted stream, title 7). Mode 0 shows the file's colours as they are.
cb_check() {
  python3 - "$OUT/$1.png" "$2" "$1" <<'PY' >> /tmp/cb.log
import sys
from PIL import Image
im = Image.open(sys.argv[1]).convert("RGB"); w, h = im.size
px = im.crop((0, int(h * 0.55), w, h)).resize((w // 2, int(h * 0.45) // 2)).getdata()
def n(c): return sum(1 for p in px if sum((a - b) ** 2 for a, b in zip(p, c)) < 45 ** 2)
want = {"0": {"red": (255, 32, 32), "green": (32, 224, 32)},
        "1": {"orange": (255, 166, 64), "sky blue": (86, 180, 233), "lavender": (201, 182, 255)},
        "2": {"coral": (255, 90, 90), "cyan": (92, 225, 255), "coral (blue)": (255, 138, 122)},
        "3": {}}[sys.argv[2]]
gone = {"0": {}, "1": {"red": (255, 32, 32), "green": (32, 224, 32)},
        "2": {"green": (32, 224, 32), "blue": (32, 96, 255)},
        "3": {"red": (255, 32, 32), "green": (32, 224, 32), "blue": (32, 96, 255)}}[sys.argv[2]]
bad = [k for k, c in want.items() if n(c) < 12] + ["still " + k for k, c in gone.items() if n(c) >= 12]
print(("COLOURBLIND FAIL: %s %s" % (sys.argv[3], ", ".join(bad))) if bad else "COLOURBLIND OK: " + sys.argv[3])
PY
}
: > /tmp/cb.log
for mode in 0 1 2 3; do
  for rk in 4 7; do
    fresh --es demoToken plainvideo --ei demoSubtitleFont 1 --ei demoColourBlind $mode --es demoPlay $rk; sleep 6
    shot 36-colourblind-$mode-title$rk; cb_check 36-colourblind-$mode-title$rk $mode
    key BACK; sleep 1; key BACK; sleep 1
  done
done
cat /tmp/cb.log; grep "COLOURBLIND FAIL" /tmp/cb.log >> /tmp/crashes.log
launch --ei demoColourBlind 0 --es demoToken no-livetv; sleep 3
logs colour-blindness 30

# ------------------------------------------------------------------ install permission
# The "install unknown apps" switch off for SamFlix: the update downloads, then "A SamFlix
# update is ready" explains the one-off permission before anything opens Settings.
upd_ok() { if grep -q "$2" /tmp/section.log; then echo "UPDATE OK: $1"; else echo "UPDATE FAIL: $1"; echo "UPDATE FAIL: $1" >> /tmp/crashes.log; fi; }
offer_and_download() { fresh --ez demoUpdateCheck true "$@"; shot "$OFFER_SHOT"; key DPAD_CENTER; sleep 16; }
adb shell appops set tv.plexflix.app REQUEST_INSTALL_PACKAGES deny
OFFER_SHOT=34-update-offered-no-permission offer_and_download
shot 34a-update-ready
# BACK (same as Not now) closes it; nothing is remembered against this build.
key BACK; sleep 2; shot 34b-not-now-closed
OFFER_SHOT=34c-offered-again-next-launch offer_and_download
shot 34d-update-ready-again
# Continue: SamFlix's own switch in Settings. Back with it still off: "Can't install yet".
key DPAD_CENTER; sleep 5; shot 34e-settings-switch
key BACK; sleep 3; shot 34f-cant-install-yet
# Try again, turn it on, come back: the update installs.
key DPAD_CENTER; sleep 5
adb shell appops set tv.plexflix.app REQUEST_INSTALL_PACKAGES allow
key BACK; sleep 20; shot 34g-installed-after-permission
adb logcat -d > /tmp/section.log
upd_ok "update ready prompt before Settings" "install permission is off; asking"
upd_ok "not now" "not now (until next launch)"
upd_ok "settings opened (per-app switch, or security settings where there is none)" "opened android.settings.\\(MANAGE_UNKNOWN_APP_SOURCES\\|SECURITY_SETTINGS\\)"
upd_ok "still off after Settings" "install permission still off"
upd_ok "on after Settings, then installing" "install permission now on"
logs install-permission 40
# Fallbacks: no per-app screen opens the security settings; no settings screens at all
# shows the steps (Android TV wording, in Indie's Theme; then Fire TV wording).
adb shell appops set tv.plexflix.app REQUEST_INSTALL_PACKAGES deny
OFFER_SHOT=35-offered offer_and_download --ei demoNoSettings 1
key DPAD_CENTER; sleep 5; shot 35a-security-settings
key BACK; sleep 3; key BACK; sleep 2
OFFER_SHOT=35b-offered offer_and_download --ei demoNoSettings 2 --ei demoTheme 1
key DPAD_CENTER; sleep 3; shot 35c-manual-steps-androidtv-indie
key BACK; sleep 2
OFFER_SHOT=35d-offered offer_and_download --ei demoNoSettings 2 --ez demoFireTv true --ei demoTheme 0
key DPAD_CENTER; sleep 3; shot 35e-manual-steps-firetv
# Turned on by hand, then Try again: installs.
adb shell appops set tv.plexflix.app REQUEST_INSTALL_PACKAGES allow
key DPAD_CENTER; sleep 20; shot 35f-installed-after-manual-steps
adb logcat -d > /tmp/section.log
upd_ok "security settings fallback" "opened android.settings.SECURITY_SETTINGS"
logs install-fallbacks 40

# Updating from GitHub (the mock stands in for it, offering a newer build): offered on
# start, downloaded, checked and handed to Android's installer, which asks to confirm.
adb shell appops set tv.plexflix.app REQUEST_INSTALL_PACKAGES allow
adb shell am force-stop tv.plexflix.app
launch --ez demoUpdateCheck true; sleep 10
# Google TV's launcher can put a promotion up over everything: dismiss it and start again.
if top | grep -q -E "tvlauncher|leanbacklauncher"; then
  key BACK; sleep 2; adb shell am force-stop tv.plexflix.app
  launch --ez demoUpdateCheck true; sleep 10
fi
shot 31-update-offered
key DPAD_CENTER; sleep 6; shot 31b-update-downloading
sleep 8; shot 31c-update-confirm
# Where Android asks to confirm (before Android 12), confirm: the app should open again
# by itself once it has been replaced.
if [ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" -lt 31 ]; then
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null; adb pull /sdcard/ui.xml /tmp/ui.xml > /dev/null
  XY=$(python3 -c '
import re
s = open("/tmp/ui.xml").read()
m = re.search(r"text=\"(?:INSTALL|Install|UPDATE|Update)\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", s)
print("%d %d" % ((int(m[1]) + int(m[3])) // 2, (int(m[2]) + int(m[4])) // 2) if m else "")')
  echo "INSTALL BUTTON: ${XY:-not found}"
  [ -n "$XY" ] && adb shell input tap $XY
  sleep 20; shot 31d-reopened-after-update
fi
logs updates 30
key BACK; sleep 2

# ------------------------------------------------------------------ robustness
mock_down() { pkill -f tools/mock_plex.py; sleep 1; echo "MOCK SERVER: down"; }
# Started apart from this script, with nothing left attached to its output (or the emulator
# step waits for it to finish).
mock_up() { setsid python3 tools/mock_plex.py < /dev/null > /dev/null 2>> mock.log & sleep 3; echo "MOCK SERVER: up"; }

# Search: type on the on-screen keyboard, open a result, come back, and the search is still there
fresh
key DPAD_UP DPAD_UP DPAD_UP; for i in 1 2 3 4 5; do adb shell input keyevent KEYCODE_DPAD_RIGHT; sleep 0.6; done; sleep 2
key DPAD_DOWN DPAD_CENTER DPAD_RIGHT DPAD_CENTER; sleep 3; shot 35-search-typed
for i in 1 2 3 4 5 6 7; do adb shell input keyevent KEYCODE_DPAD_RIGHT; sleep 0.3; done; sleep 1; shot 35b-search-result-selected
key DPAD_CENTER; sleep 4; shot 35c-search-result-opened
key BACK; sleep 2; shot 35d-back-to-search
logs search 20

# Larger text (an accessibility setting): pages still fit
adb shell settings put system font_scale 1.3
fresh; shot 36-large-text-home
key DPAD_DOWN DPAD_CENTER; sleep 4; shot 36b-large-text-details
back_until $MAIN; key DPAD_UP DPAD_UP DPAD_UP; for i in 1 2 3 4 5 6; do adb shell input keyevent KEYCODE_DPAD_RIGHT; sleep 0.6; done; sleep 2
key DPAD_DOWN; sleep 1; shot 36c-large-text-settings
adb shell settings put system font_scale 1.0
logs large-text 20

# The TV switching resolution (as it can when a video starts or ends): the page adjusts in place
fresh --es demoOpen 1; shot 37-details-1080p
adb shell wm size 1280x720; adb shell wm density 213; sleep 4; shot 37b-details-switched-to-720p; echo "TOP after switch: $(top)"
adb shell wm size reset; adb shell wm density reset; sleep 4; shot 37c-details-back-to-1080p
logs display-change 20

# Memory: Android asks for memory back, then closes the app in the background; coming back
# from the launcher puts the viewer back where they were
fresh
adb shell am send-trim-memory tv.plexflix.app RUNNING_CRITICAL; sleep 2
key DPAD_DOWN DPAD_RIGHT DPAD_RIGHT; sleep 2; shot 38-after-memory-pressure
# Opened from the launcher, as a viewer would (the server settings are already in place)
adb shell am force-stop tv.plexflix.app
adb shell monkey -p tv.plexflix.app -c android.intent.category.LEANBACK_LAUNCHER 1 > /dev/null 2>&1; sleep 12
key DPAD_DOWN DPAD_CENTER; sleep 4; shot 38a-title-page-before-leaving
adb shell input keyevent KEYCODE_HOME; sleep 2; adb shell am kill tv.plexflix.app; sleep 2
echo "PROCESS AFTER KILL: $(adb shell pidof tv.plexflix.app | tr -d '\r')"
adb shell monkey -p tv.plexflix.app -c android.intent.category.LEANBACK_LAUNCHER 1 > /dev/null 2>&1; sleep 10
shot 38b-restored-after-process-death
logs process-death 30

# The server going away and coming back: pages say so and Try again works; playback copes
fresh
key DPAD_DOWN; mock_down
key DPAD_CENTER; sleep 12; shot 39-details-server-down
mock_up
key DPAD_CENTER; sleep 6; shot 39b-details-after-server-back
# Mid-film, the video arriving at about real time: the server goes away for 25 seconds
fresh --es demoToken slowstream --es demoPlay 1011
sleep 2; mock_down; sleep 22; shot 39c-playing-server-gone
sleep 3; mock_up; sleep 12; shot 39d-playing-server-back
logs outage 60

# ------------------------------------------------------------------ offline playback
sdk() { adb shell getprop ro.build.version.sdk | tr -d '\r'; }
net_off() {
  if [ "$(sdk)" -ge 30 ]; then adb shell cmd connectivity airplane-mode enable; else adb shell svc wifi disable; adb shell svc data disable; fi
  sleep 3
  echo "NETWORK OFF: server $(adb shell 'ping -c1 -W2 10.0.2.2 > /dev/null 2>&1 && echo reachable || echo unreachable' | tr -d '\r'), internet $(adb shell 'ping -c1 -W2 8.8.8.8 > /dev/null 2>&1 && echo reachable || echo unreachable' | tr -d '\r')"
}
net_on() {
  if [ "$(sdk)" -ge 30 ]; then adb shell cmd connectivity airplane-mode disable; else adb shell svc wifi enable; adb shell svc data enable; fi
  sleep 5; echo "NETWORK ON"
}
reports() { grep "MOCK REPORT" mock.log | grep -E "$1" | tail -${2:-4} | sed 's/^/REPORT: /'; }

# Two episodes downloaded as they are, for playing one after the other offline
fresh --es demoDownload 1011,1012; sleep 40; shot 40-episodes-downloaded

# 1. Server there: a download plays from the device and is reported as the Local Cache
#    player, which is how it shows in Plex and Tautulli
fresh --es demoPlay 1011; sleep 15; key BACK; sleep 4
reports "rk=1011 " 4
logs offline-reported 30

# 2. No network at all, no server: the downloads still play, one episode after the next,
#    and where they got to is kept on the device
mock_down; net_off
adb shell am force-stop tv.plexflix.app
launch; sleep 20; shot 41-offline-connect-error
key DPAD_RIGHT DPAD_CENTER; sleep 3; shot 41b-offline-downloads
key BACK; sleep 1
fresh --es demoPlay 1011; sleep 6; shot 41c-offline-episode-1
# Episode 1 runs to its end (a 30 s file), and episode 2 follows from the downloads
sleep 35; shot 41d-offline-episode-2-follows
sleep 4; key BACK; sleep 4
logs offline-play 60

# 3. Back online: the server is told where the downloads got to (episode 1 watched,
#    episode 2 part-way), and Continue Watching catches up
net_on; mock_up
fresh; sleep 8; shot 42-back-online
reports "rk=101[12] " 6
logs offline-synced 30

# ------------------------------------------------------------------ responsiveness
# Cold start time (three runs), then frame times while moving around the home screen.
adb shell am force-stop tv.plexflix.app
for i in 1 2 3; do
  adb shell am force-stop tv.plexflix.app; sleep 2
  adb shell am start -W -n tv.plexflix.app/.ui.MainActivity --es demoServer http://10.0.2.2:8099 --es demoToken no-livetv | grep -E "TotalTime|WaitTime" | tr '\n' ' '; echo " (cold start $i)"
done
sleep 8
adb shell dumpsys gfxinfo tv.plexflix.app reset > /dev/null
for i in $(seq 1 6); do adb shell input keyevent KEYCODE_DPAD_RIGHT; sleep 0.25; done
for i in $(seq 1 6); do adb shell input keyevent KEYCODE_DPAD_DOWN; sleep 0.25; done
for i in $(seq 1 6); do adb shell input keyevent KEYCODE_DPAD_UP; sleep 0.25; done
sleep 2
echo "===== FRAMES (home screen, rows and posters)"
adb shell dumpsys gfxinfo tv.plexflix.app | grep -E "Total frames|Janky frames|percentile|Slow UI|Slow bitmap|Slow issue|Frame deadline missed"
adb shell dumpsys meminfo tv.plexflix.app | grep -E "TOTAL PSS|TOTAL:|Java Heap|Native Heap" | head -4
logs responsiveness 10

# ------------------------------------------------------------------ stress
# Thousands of random remote presses (no touch, no app switching) across every screen the
# app can reach, looking for crashes and freezes. Other apps' crashes (a random key can open
# the system's own TV app, which crashes on Android 9) don't stop it; this app's own crashes
# and freezes are picked up from the log.
adb shell am force-stop tv.plexflix.app
launch; sleep 10
adb shell monkey -p tv.plexflix.app -s 4242 --throttle 120 --ignore-crashes --ignore-timeouts --pct-touch 0 --pct-motion 0 --pct-trackball 0 \
  --pct-pinchzoom 0 --pct-rotation 0 --pct-flip 0 --pct-appswitch 0 --pct-anyevent 0 \
  --pct-nav 65 --pct-majornav 33 --pct-syskeys 2 -v 2500 2>&1 | grep -E "Events injected|CRASH|NOT RESPONDING|Monkey finished|aborted" | head -20
shot 32-after-stress
logs stress 60

# ------------------------------------------------------------------ trailers
# Which trailer files the app fetched: local trailers win over online ones across copies.
echo "===== TRAILERS"
fetched() { grep -q "GET /\(library/parts\|services/iva/assets\)/$1/" mock.log; }
check() { if eval "$2"; then echo "TRAILER OK: $1"; else echo "TRAILER FAIL: $1"; echo "TRAILER FAIL: $1" >> /tmp/crashes.log; fi; }
check "show with only Plex's trailer plays its other copy's local trailer" "fetched 9200"
check "...not its own online one" "! fetched 9100"
check "4K film plays the HD copy's local trailer" "fetched 9003"
check "4K film's own online trailer is not used" "! fetched 9909"
check "title with only an online trailer plays it" "fetched 9005"
if adb logcat -d | grep "Rows on Home" | grep -q -i "popular in your library"; then echo "ROWS FAIL: Popular in your library on Home" >> /tmp/crashes.log; echo "ROWS FAIL: popular row shown"; else echo "ROWS OK: no Popular in your library on Home"; fi
check "local trailer chosen over the title's own online one listed first" "fetched 9002"
# Trailers are framed before they show, and never reframed on screen (that looked like a zoom).
# Title 1's trailer opens on 5 s of black, so its framing comes from further in.
adb logcat -d | grep "Trailer framing" >> /tmp/framing.log || true
check "trailer opening on black is framed before it shows" "grep -q 'Trailer framing for The Long Quiet: [2-9] frames measured before it showed$\|Trailer framing for The Long Quiet: framed while held back' /tmp/framing.log"
check "...every trailer framed (none shown unjudged)" "! grep -q \"couldn't judge\" /tmp/framing.log"
check "...and that online one isn't used" "! fetched 9802"

picture_tests

# ------------------------------------------------------------------ summary
summary
