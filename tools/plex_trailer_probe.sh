#!/bin/bash
# Stands up a real Plex Media Server (Docker) with TV shows and films that have local
# trailers (in the layouts Plex documents and Trailarr uses), in an HD and a 4K library,
# then prints exactly what the server answers for the requests SamFlix makes.
set -u
P=http://127.0.0.1:32400
H=(-s -H "Accept: application/json")
media() { mkdir -p "$(dirname "$1")"; ffmpeg -loglevel error -y -f lavfi -i "testsrc2=size=640x360:rate=24" -f lavfi -i sine -t "${2:-8}" -c:v libx264 -preset ultrafast -c:a aac "$1"; }
M=$PWD/plexmedia
# TV shows: show-level "Trailers" folder (Plex's documented way; what Trailarr writes).
for lib in tv tv4k; do
  media "$M/$lib/Yellowjackets (2021)/Season 01/Yellowjackets (2021) - S01E01.mkv" 20
  media "$M/$lib/Yellowjackets (2021)/Season 01/Yellowjackets (2021) - S01E02.mkv" 20
  media "$M/$lib/Breaking Bad (2008)/Season 01/Breaking Bad (2008) - S01E01.mkv" 20
done
media "$M/tv/Yellowjackets (2021)/Trailers/Yellowjackets Trailer.mkv"
media "$M/tv/Breaking Bad (2008)/Breaking Bad-trailer.mkv"   # inline "-trailer" at show level
# The Simpsons: a trailer in a folder named "trailer" (lower case, singular), as on Sam's
# server; Futurama the same file name in a "Trailers" folder; Family Guy the file loose in
# the show's folder.
for show in "The Simpsons (1989)" "Futurama (1999)" "Family Guy (1999)"; do
  media "$M/tv/$show/Season 01/$show - S01E01.mkv" 20
done
media "$M/tv/The Simpsons (1989)/Trailers/The Simpsons (1989).mkv"   # exactly as on Sam's server now
media "$M/tv/Futurama (1999)/Trailers/futurama-trailer.mp4"
media "$M/tv/Family Guy (1999)/familyguy-trailer.mp4"
# Films: inline "-trailer" next to the film, and a Trailers folder.
for lib in movies movies4k; do media "$M/$lib/Inception (2010)/Inception (2010).mkv" 20; done
media "$M/movies/Inception (2010)/Inception (2010)-trailer.mkv"
media "$M/movies4k/Inception (2010)/Trailers/Inception Trailer.mkv"
chmod -R a+rwX "$M"

docker run -d --name plex --network host -e TZ=UTC -e ALLOWED_NETWORKS="127.0.0.1/32,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16" \
  -v "$M:/data" -v "$PWD/plexconfig:/config" plexinc/pms-docker:latest >/dev/null
for i in $(seq 1 60); do curl -s $P/identity >/dev/null && break; sleep 3; done
echo "== identity"; curl "${H[@]}" $P/identity; echo
sleep 10
mk() { curl "${H[@]}" -X POST "$P/library/sections?name=$1&type=$2&agent=$3&scanner=$4&language=en-US&location=$5" -o /dev/null -w "create $1: %{http_code}\n"; }
mk "TV%20Shows" show tv.plex.agents.series "Plex%20TV%20Series" /data/tv
mk "4K%20TV%20Shows" show tv.plex.agents.series "Plex%20TV%20Series" /data/tv4k
mk "Movies" movie tv.plex.agents.movie "Plex%20Movie" /data/movies
mk "4K%20Movies" movie tv.plex.agents.movie "Plex%20Movie" /data/movies4k
mk "Personal%20TV" show tv.plex.agents.none "Plex%20TV%20Series" /data/tv
echo "== sections"; curl "${H[@]}" $P/library/sections | python3 -c "import json,sys; [print(d['key'], d['title'], d['type'], d['agent']) for d in json.load(sys.stdin)['MediaContainer'].get('Directory',[])]"
# Let the scan and matching finish.
for i in $(seq 1 40); do
  n=$(for s in 1 2 3 4; do curl "${H[@]}" "$P/library/sections/$s/all" | python3 -c "import json,sys; print(json.load(sys.stdin)['MediaContainer'].get('size',0))"; done | paste -sd+ | bc)
  [ "${n:-0}" -ge 5 ] && break; sleep 6
done
sleep 60   # matching and local extras
for s in 1 2 3 4 5; do curl -s -X PUT "$P/library/sections/$s/refresh?force=1" >/dev/null; done; sleep 90

cat > /tmp/summ.py <<'PY'
import json, sys
d = json.load(sys.stdin)["MediaContainer"]
def ex(x):
    parts = [p for m in x.get("Media", []) for p in m.get("Part", [])]
    return "  - extra rk=%s type=%s/%s guid=%s parts=%s" % (x.get("ratingKey"), x.get("extraType"), x.get("subtype"), x.get("guid"),
        [(p.get("key"), p.get("file", "<no file>")) for p in parts])
for m in d.get("Metadata", []):
    print("%s rk=%s [%s] %s guid=%s primaryExtraKey=%s" % (m.get("type"), m.get("ratingKey"), m.get("librarySectionTitle"), m.get("title"), m.get("guid"), m.get("primaryExtraKey")))
    if m.get("type") == "clip": print(ex(m))
    e = m.get("Extras")
    print("  Extras: %s" % ("absent" if e is None else "size=%s" % e.get("size")))
    for x in (e or {}).get("Metadata", []): print(ex(x))
PY
q() { echo "===== $1"; curl "${H[@]}" "$P$1" | python3 /tmp/summ.py; }
keys=$(for s in 1 2 3 4 5; do curl "${H[@]}" "$P/library/sections/$s/all" | python3 -c "import json,sys; [print(m['ratingKey']) for m in json.load(sys.stdin)['MediaContainer'].get('Metadata',[])]"; done)
for k in $keys; do
  q "/library/metadata/$k?includeExtras=1&includeOnDeck=1&includeMarkers=1&includeChapters=1&includeGuids=1"
  q "/library/metadata/$k/extras"
  pk=$(curl "${H[@]}" "$P/library/metadata/$k" | python3 -c "import json,sys; print(json.load(sys.stdin)['MediaContainer']['Metadata'][0].get('primaryExtraKey',''))")
  [ -n "$pk" ] && q "$pk"
done
# An episode and a season of the show (SamFlix asks about their show).
ep=$(curl "${H[@]}" "$P/library/sections/1/all?type=4" | python3 -c "import json,sys; print(json.load(sys.stdin)['MediaContainer']['Metadata'][0]['ratingKey'])")
q "/library/metadata/$ep?includeExtras=1"
for g in $(for s in 1 2 3 4; do curl "${H[@]}" "$P/library/sections/$s/all" | python3 -c "import json,sys; [print(m.get('guid','')) for m in json.load(sys.stdin)['MediaContainer'].get('Metadata',[])]"; done | sort -u); do
  t=$([[ $g == *show* ]] && echo 2 || echo 1)
  q "/library/all?type=$t&includeEditions=1&guid=$(python3 -c "import urllib.parse,sys;print(urllib.parse.quote(sys.argv[1],safe=''))" "$g")"
done
echo; echo "===== server log (extras)"; grep -i -h "extra\|trailer" plexconfig/Library/Application\ Support/Plex\ Media\ Server/Logs/*.log 2>/dev/null | tail -60
