#!/bin/bash
# Real-server check of SamFlix's 4K requests (run by hand: "Plex transcode probe"). Stands up
# Plex Media Server in Docker with 4K HEVC test films (10-bit HDR10, and SDR), then sends the
# exact requests the app makes (profiles from the unit test, app/build/picture-profiles.txt)
# and prints the server's decision, its transcoder command line and what it actually sends.
# Caveat: this server is unclaimed, with no Plex Pass and no GPU. Plex encodes HEVC only in
# hardware with Plex Pass, and tone mapping needs Plex Pass, so here it shows how the
# requests are read, not a real HEVC/HDR result.
set -u
P=http://127.0.0.1:32400
PROFILES=app/build/picture-profiles.txt
M=$PWD/plexmedia
mk() {  # file, pixel format, extra x265 params, colour flags
  mkdir -p "$(dirname "$1")"
  ffmpeg -loglevel error -y -f lavfi -i "testsrc2=size=3840x2160:rate=24" -f lavfi -i "sine=frequency=440" -t 10 \
    -c:v libx265 -preset ultrafast -pix_fmt "$2" -x265-params "log-level=error$3" $4 -c:a aac -b:a 128k "$1"
}
mk "$M/movies4k/HDR Test (2020)/HDR Test (2020).mkv" yuv420p10le \
  ":colorprim=bt2020:transfer=smpte2084:colormatrix=bt2020nc:hdr10=1:master-display=G(13250,34500)B(7500,3000)R(34000,16000)WP(15635,16450)L(10000000,1):max-cll=1000,400" \
  "-color_primaries bt2020 -color_trc smpte2084 -colorspace bt2020nc"
mk "$M/movies4k/SDR Test (2020)/SDR Test (2020).mkv" yuv420p "" "-color_primaries bt709 -color_trc bt709 -colorspace bt709"
chmod -R a+rwX "$M"
for f in "$M"/movies4k/*/*.mkv; do
  echo "== source $(basename "$f")"
  ffprobe -v error -select_streams v:0 -show_entries stream=codec_name,width,height,pix_fmt,color_transfer,color_primaries -of compact "$f"
done

docker run -d --name plex --network host -e TZ=UTC -e ALLOWED_NETWORKS="127.0.0.1/32,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16" \
  -v "$M:/data" -v "$PWD/plexconfig:/config" plexinc/pms-docker:latest >/dev/null
for i in $(seq 1 60); do curl -s $P/identity >/dev/null && break; sleep 3; done
echo "== server"; curl -s -H "Accept: application/json" $P/identity; echo
sleep 10
curl -s -X POST "$P/library/sections?name=4K%20Movies&type=movie&agent=tv.plex.agents.none&scanner=Plex%20Movie&language=xn&location=/data/movies4k" \
  -o /dev/null -w "create library: %{http_code}\n"
for i in $(seq 1 40); do
  n=$(curl -s -H "Accept: application/json" "$P/library/sections/1/all" | python3 -c "import json,sys; print(json.load(sys.stdin)['MediaContainer'].get('size',0))" 2>/dev/null)
  [ "${n:-0}" -ge 2 ] && break; sleep 5
done
sleep 20
echo "== transcoder preferences"
curl -s -H "Accept: application/json" $P/:/prefs | python3 -c "
import json,sys
for s in json.load(sys.stdin)['MediaContainer']['Setting']:
    k=s['id']
    if any(w in k.lower() for w in ('hevc','tonemap','hardware','transcoderh','hdr')): print(' ', k, '=', s.get('value'), '|', s.get('label'))"
# Turn on what the user's server has on (HEVC encoding, tone mapping), where it's offered.
for kv in "TranscoderHEVCEncoding=1" "HardwareAcceleratedCodecs=1" "TranscoderToneMapping=1"; do
  curl -s -X PUT "$P/:/prefs?$kv" -o /dev/null -w "set $kv: %{http_code}\n"
done

python3 - "$P" "$PROFILES" <<'PY'
import json, sys, time, urllib.parse, urllib.request, uuid, subprocess
P = sys.argv[1]
profiles = dict(l.strip().split("=", 1) for l in open(sys.argv[2]) if "=" in l)
H264 = "H264 (HD, as before)"
profiles[H264] = ("add-limitation(scope=videoCodec&scopeName=*&type=upperBound&name=video.bitrate&value=8000&replace=true)+"
                  "add-transcode-target(type=videoProfile&context=streaming&protocol=hls&container=mpegts&videoCodec=h264&audioCodec=aac%2Cac3%2Ceac3%2Cmp3)")

def get(path, method="GET"):
    req = urllib.request.Request(P + path, method=method, headers={"Accept": "application/json", "X-Plex-Pms-Api-Version": "1.0.0"})
    with urllib.request.urlopen(req, timeout=60) as r:
        return r.read()

def probe(path):
    return subprocess.run(["ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries",
                           "stream=codec_name,profile,width,height,pix_fmt,color_transfer,color_primaries", "-of", "compact", path],
                          capture_output=True, text=True).stdout.strip() or "(nothing)"

def enc(q):
    return "&".join("%s=%s" % (k, urllib.parse.quote(v, safe="")) for k, v in q.items())

films = {}
for it in json.loads(get("/library/sections/1/all"))["MediaContainer"].get("Metadata", []):
    d = json.loads(get(it["key"]))["MediaContainer"]["Metadata"][0]
    v = [s for s in d["Media"][0]["Part"][0]["Stream"] if s["streamType"] == 1][0]
    print("== %s: rk=%s %sx%s %s bitDepth=%s colorTrc=%s" % (d["title"], d["ratingKey"], v.get("width"), v.get("height"),
                                                             v.get("codec"), v.get("bitDepth"), v.get("colorTrc")))
    films[d["title"]] = d["ratingKey"]

def query(rk, extra, uhd, session):
    q = {"hasMDE": "1", "path": "/library/metadata/%s" % rk, "mediaIndex": "0", "partIndex": "0", "protocol": "hls", "fastSeek": "1",
         "directPlay": "0", "directStream": "0", "directStreamAudio": "1", "subtitleSize": "100", "audioBoost": "100", "location": "lan",
         "addDebugOverlay": "0", "autoAdjustQuality": "0"}
    if uhd: q.update({"videoResolution": "3840x2160", "maxVideoBitrate": "20000", "videoQuality": "100"})
    else: q.update({"videoResolution": "1920x1080", "videoQuality": "100"})
    q.update({"mediaBufferSize": "102400", "session": session, "subtitles": "none", "X-Plex-Session-Identifier": session,
              "X-Plex-Client-Profile-Extra": "add-settings(DirectPlayStreamSelection=true)+" + extra,
              "X-Plex-Incomplete-Segments": "1", "X-Plex-Client-Profile-Name": "Generic", "X-Plex-Product": "SamFlix",
              "X-Plex-Client-Identifier": "samflix-probe", "X-Plex-Platform": "Android"})
    return enc(q)

for title, rk in films.items():
    for name in ("HDR10", "SDR", H264):
        s = str(uuid.uuid4())
        qs = query(rk, profiles[name], name != H264, s)
        print("\n######## %s, %s request" % (title, name))
        try:
            mc = json.loads(get("/video/:/transcode/universal/decision?" + qs))["MediaContainer"]
            print("decision: general=%s %s | direct play=%s %s | transcode=%s %s" % (
                mc.get("generalDecisionCode"), mc.get("generalDecisionText"), mc.get("directPlayDecisionCode"),
                mc.get("directPlayDecisionText"), mc.get("transcodeDecisionCode"), mc.get("transcodeDecisionText")))
            for st in mc["Metadata"][0]["Media"][0]["Part"][0]["Stream"]:
                print("  stream type=%s decision=%s codec=%s %sx%s bitDepth=%s colorTrc=%s colorPrimaries=%s" % (
                    st.get("streamType"), st.get("decision"), st.get("codec"), st.get("width"), st.get("height"),
                    st.get("bitDepth"), st.get("colorTrc"), st.get("colorPrimaries")))
        except Exception as e:
            print("decision failed:", e)
        # Start it and take the first segment, to see what really comes out.
        try:
            top = get("/video/:/transcode/universal/start.m3u8?" + qs).decode()
            sub = [l for l in top.splitlines() if l and not l.startswith("#")][0]
            base = "/video/:/transcode/universal/" + sub
            pl = ""
            for i in range(30):
                pl = get(base).decode()
                if ".ts" in pl: break
                time.sleep(2)
            seg = [l for l in pl.splitlines() if l and not l.startswith("#")][0]
            time.sleep(6)
            open("/tmp/seg.ts", "wb").write(get(base.rsplit("/", 1)[0] + "/" + seg))
            print("  first segment:", probe("/tmp/seg.ts"))
        except Exception as e:
            print("  stream failed:", e)
        try: get("/video/:/transcode/universal/stop?session=" + s)
        except Exception: pass
        time.sleep(2)

# Compressed downloads: the download queue, as the app asks for "4K compressed".
print("\n######## Download queue (4K compressed)")
try:
    qid = json.loads(get("/downloadQueue", "POST"))["MediaContainer"]["DownloadQueue"][0]["id"]
    for title, rk in films.items():
        for name in ("DL_HDR10", "DL_SDR"):
            q = {"keys": "/library/metadata/%s" % rk, "path": "/library/metadata/%s" % rk, "mediaIndex": "0", "partIndex": "0",
                 "protocol": "http", "directPlay": "0", "directStream": "0", "directStreamAudio": "1", "videoResolution": "3840x2160",
                 "videoBitrate": "20000", "peakBitrate": "30000", "videoQuality": "100", "audioBoost": "100", "subtitles": "auto",
                 "subtitleSize": "100", "location": "lan", "hasMDE": "1", "X-Plex-Client-Profile-Extra": profiles[name],
                 "X-Plex-Client-Profile-Name": "generic", "X-Plex-Client-Identifier": "samflix-probe"}
            r = json.loads(get("/downloadQueue/%s/add?%s" % (qid, enc(q)), "POST"))
            item = r["MediaContainer"]["AddedQueueItems"][0]["id"]
            it = {}
            for i in range(60):
                it = json.loads(get("/downloadQueue/%s/items/%s" % (qid, item)))["MediaContainer"]["DownloadQueueItem"][0]
                if it.get("status") in ("available", "error"): break
                time.sleep(3)
            print("%s %s: status=%s error=%s" % (title, name, it.get("status"), it.get("error")))
            print("  item:", json.dumps(it)[:600])
            if it.get("status") == "available":
                open("/tmp/dl.mkv", "wb").write(get("/downloadQueue/%s/item/%s/media" % (qid, item)))
                print("  file:", probe("/tmp/dl.mkv"))
except Exception as e:
    print("download queue failed:", e)
PY
echo; echo "== transcoder command lines (codec, tone mapping, colour)"
LOG="$PWD/plexconfig/Library/Application Support/Plex Media Server/Logs/Plex Media Server.log"
sudo grep -h -i "Plex Transcoder" "$LOG" 2>/dev/null | grep -o -i -E "(-codec:[0-9:]+ [a-z0-9_]+|tonemap[^ ]*|-color_trc[^ ]* [a-z0-9-]+|-color_primaries[^ ]* [a-z0-9-]+|-x26[45]-params [^ ]+|-pix_fmt[^ ]* [a-z0-9]+|scale_[a-z]+=[^ ]+|-profile:[0-9:v]+ [a-z0-9]+)" | sort | uniq -c | head -40
echo "== transcoder messages"
sudo grep -h -i -E "hevc|tone ?map|cannot|unsupported|transcode decision" "$LOG" 2>/dev/null | grep -v -i "scanner\|metadata" | tail -30
