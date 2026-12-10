#!/bin/bash
# Runs SamFlix (test build) against the real Plex server from plex_trailer_probe.sh and
# logs which trailer it picks for every show, film, season and episode.
P=http://127.0.0.1:32400
H=(-s -H "Accept: application/json")
adb install -r "$1" >/dev/null && echo "installed"
keys=$(for s in 1 2 3 4; do curl "${H[@]}" "$P/library/sections/$s/all" | python3 -c "import json,sys; [print(m['ratingKey']) for m in json.load(sys.stdin)['MediaContainer'].get('Metadata',[])]"; done)
eps=$(for s in 1 2; do curl "${H[@]}" "$P/library/sections/$s/all?type=4" | python3 -c "import json,sys; [print(m['ratingKey']) for m in json.load(sys.stdin)['MediaContainer'].get('Metadata',[])]"; done)
seasons=$(for s in 1 2; do curl "${H[@]}" "$P/library/sections/$s/all?type=3" | python3 -c "import json,sys; [print(m['ratingKey']) for m in json.load(sys.stdin)['MediaContainer'].get('Metadata',[])]"; done)
all=$(echo $keys $seasons $eps | tr ' ' ',')
echo "checking: $all"
adb logcat -c
adb shell am start -n tv.plexflix.app/.ui.MainActivity --es demoServer http://10.0.2.2:32400 --es demoToken probe --es demoTrailers "$all" >/dev/null
sleep 60
adb logcat -d | grep -E "SamFlix *: (Trailer|Trailer check)" | sed 's/^.*SamFlix *: //'
echo "---- all SamFlix lines mentioning errors"
adb logcat -d | grep -E "SamFlix" | grep -i -E "error|fail|exception" | tail -20
