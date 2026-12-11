#!/usr/bin/env python3
"""Tiny fake Plex Media Server for automated UI tests. Serves canned JSON, generated
artwork and one test video. Not a real server; only what the app asks for."""
import glob, json, os, re, sys, hashlib, time
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler
from urllib.parse import urlparse, parse_qs

ROOT = os.path.dirname(os.path.abspath(__file__))
VIDEO = os.path.join(ROOT, "media", "file.mp4")
ART = os.path.join(ROOT, "media")
TITLES = ["The Long Quiet", "Harbor Lights", "Ninth Orbit", "Paper Crowns", "Salt & Iron", "Northbound",
          "Glasshouse", "The Low Road", "Summer of Kites", "Echo Valley", "Midnight Atlas", "Red Meridian",
          "Small Hours", "Wildfire Season"]

def movie(i, full=False, offset=0):
    m = {"ratingKey": str(i), "key": f"/library/metadata/{i}", "type": "movie", "title": TITLES[(i - 1) % len(TITLES)],
         "summary": "A test title served by the mock server. " * 3, "thumb": f"/library/metadata/{i}/thumb/1",
         "art": f"/library/metadata/{i}/art/1", "year": 2015 + i % 10, "duration": 30000, "contentRating": "M",
         "rating": 6.0 + (i % 4), "ratingImage": "rottentomatoes://image.rating.ripe",
         "audienceRating": 7.5, "audienceRatingImage": "rottentomatoes://image.rating.upright"}
    if offset: m["viewOffset"] = offset
    if i == 10: m["duration"] = 180000  # a 4K film with no HD copy: offered compressed
    if i in (4, 6, 8): m["viewCount"] = 1
    m["guid"] = f"plex://movie/{i}"
    if i == 2: m["editionTitle"] = "Director's Cut"
    if full and i == 1:
        m["Marker"] = [{"id": 1, "type": "intro", "startTimeOffset": 3000, "endTimeOffset": 22000},
                       {"id": 2, "type": "credits", "startTimeOffset": 26000, "endTimeOffset": 30000}]
    if full:
        m["Chapter"] = [{"startTimeOffset": t, "endTimeOffset": t + 8000, "tag": f"Chapter {n}"} for n, t in enumerate((0, 8000, 16000, 24000), 1)]
        m["Genre"] = [{"tag": "Drama"}, {"tag": "Mystery"}]
        m["Role"] = [{"tag": "Ada Reyes"}, {"tag": "Tom Okafor"}, {"tag": "Mina Park"}]
        m["Media"] = [media(i)]
        # Trailers: local files (with a Part file path) for most titles. Title 5 only has an
        # online (Plex Pass) one, title 6 none at all, and the 4K title 9 an online one while
        # its HD copy (title 3) has a local file, which must win.
        if i == 5: m["Extras"] = trailer_extras(9005, local=False)
        elif i == 9: m["Extras"] = trailer_extras(9909, local=False)
        # Title 2 has Plex's online trailer listed first and a local one after it.
        elif i == 2: m["Extras"] = merge_extras(trailer_extras(9802, local=False), trailer_extras(9002, local=True))
        elif i != 6: m["Extras"] = trailer_extras(9000 + i, local=True)
    return m

COLOURED = '<font color="#ff2020">RED RED RED</font> <font color="#20e020">GREEN GREEN</font> <font color="#2060ff">BLUE BLUE</font>'

def trailer_extras(rk, local, with_file=False):
    """As the server lists them inside a title's metadata: local trailers are served from
    /library/parts/ (the file path only in the full extras list, with_file); Plex's online
    ones from its video service, with an iva:// guid."""
    if local:
        part = {"key": f"/library/parts/{rk}/1/trailer.mp4"}
        if with_file: part["file"] = f"/media/trailers/{rk}-trailer.mp4"
        guid = f"local://{rk}"
    else:
        part = {"key": f"/services/iva/assets/{rk}/video.mp4"}
        guid = f"iva://api.internetvideoarchive.com/2.0/DataService/VideoAssets({rk})"
    return {"size": 1, "Metadata": [{"ratingKey": str(rk), "key": f"/library/metadata/{rk}", "type": "clip", "guid": guid,
            "title": "Trailer", "extraType": 1, "subtype": "trailer", "Media": [{"Part": [part]}]}]}

def merge_extras(*lists):
    items = [m for l in lists for m in l["Metadata"]]
    return {"size": len(items), "Metadata": items}

BIG = 400 * 1024 * 1024  # title 9's file: large and slow, to test background downloads

# Picture tests: 4K titles with Dolby Vision. 11 Profile 8.1 (HD copy: title 5), 12 Profile 7
# (UHD Blu-ray), 13 Profile 5 (HD copy: title 4), 14 Profile 5 with no HD copy.
DOVI = {11: (8, 1, "smpte2084"), 12: (7, 6, "smpte2084"), 13: (5, 0, ""), 14: (5, 0, ""), 15: (7, 6, "smpte2084")}
# Real Profile 7 files (tools/make_p7_clips.sh) for titles 12 (FEL) and 15 (MEL), when made.
P7_FILES = {12: os.path.join(ART, "p7_fel.mkv"), 15: os.path.join(ART, "p7_mel.mkv")}
HD_COPY = {9: 3, 11: 5, 13: 4}

def media(i):
    # Title 9 claims to be a 4K file far bigger than any connection, to test the "too slow" prompt.
    # Title 10 is a 4K SDR film far too big for the drive, with no HD copy.
    res, rate = ("4k", 9000000) if i == 9 else ("4k", 60000) if i == 10 else ("4k", 40000) if i == 14 else ("4k", 15000) if i in DOVI else ("720", 6000)
    uhd = i in (9, 10) or i in DOVI
    dv = DOVI.get(i, (8, 1, "smpte2084") if i == 9 else None)
    size = BIG if i == 9 else 60 * 1024 ** 3 if i == 10 else os.path.getsize(os.path.join(ART, "big.mp4")) if i == 1 else os.path.getsize(VIDEO)
    return {"videoResolution": res, "bitrate": rate, "videoCodec": "h264", "aspectRatio": 1.78,
            "Part": [{"id": i, "key": f"/library/parts/{i}/1/file.{'mkv' if i in P7_FILES else 'mp4'}",
                      "size": os.path.getsize(P7_FILES[i]) if i in P7_FILES and os.path.exists(P7_FILES[i]) else size, "Stream": [
        {"id": i * 10 + 1, "streamType": 1, "codec": "hevc" if uhd else "h264", "frameRate": 24.0,
         "height": 2160 if uhd else 720, "width": 3840 if uhd else 1280, "bitDepth": 10 if dv else 8,
         **({"colorTrc": dv[2], "DOVIPresent": True, "DOVIProfile": dv[0], "DOVIBLCompatID": dv[1]} if dv else {})},
        # Title 3 has French audio, so English subtitles should come on by themselves;
        # the others only have forced English subtitles to show.
        {"id": i * 10 + 2, "streamType": 2, "codec": "aac", "channels": 2, "selected": True,
         **({"languageTag": "fr", "languageCode": "fre", "displayTitle": "French (AAC Stereo)"} if i == 3 else
            {"languageTag": "en", "languageCode": "eng", "displayTitle": "English (AAC Stereo)"})},
        {"id": i * 10 + 3, "streamType": 3, "codec": "srt", "key": f"/library/streams/{i * 10 + 3}", "languageTag": "en",
         "languageCode": "eng", "forced": True, "displayTitle": "English Forced (SRT External)"},
        {"id": i * 10 + 4, "streamType": 3, "codec": "srt", "key": f"/library/streams/{i * 10 + 4}", "languageTag": "en",
         "languageCode": "eng", "displayTitle": "English (SRT External)"}]}]}

SHOW = {"ratingKey": "100", "key": "/library/metadata/100/children", "type": "show", "title": "Lantern House",
        "guid": "plex://show/100", "librarySectionTitle": "TV Shows",
        "summary": "Three estranged siblings run the family guesthouse for one last summer.", "thumb": "/library/metadata/100/thumb/1",
        "art": "/library/metadata/100/art/1", "year": 2022, "childCount": 2, "leafCount": 6, "viewedLeafCount": 1,
        "contentRating": "M", "rating": 8.8, "ratingImage": "rottentomatoes://image.rating.ripe"}

def episode(season, n, full=False, offset=0):
    rk = 1000 + season * 10 + n
    e = {"ratingKey": str(rk), "key": f"/library/metadata/{rk}", "type": "episode", "title": f"Episode {n}",
         "summary": "Episode summary.", "thumb": f"/library/metadata/{rk}/thumb/1", "duration": 30000, "index": n,
         "parentIndex": season, "parentRatingKey": str(100 + season), "grandparentRatingKey": "100",
         "grandparentTitle": "Lantern House", "grandparentThumb": "/library/metadata/100/thumb/1",
         "grandparentArt": "/library/metadata/100/art/1"}
    if offset: e["viewOffset"] = offset
    if full: e["Media"] = [media(rk)]
    return e

def hubs():
    return [
        {"hubIdentifier": "home.continue", "title": "Continue Watching", "key": "/hubs/continueWatching/items", "more": False,
         "Metadata": [episode(1, 2, offset=12000), movie(3, offset=9000)]},
        {"hubIdentifier": "custom.collection.1.55", "title": "Coastal Noir", "key": "/library/collections/55/children", "more": True,
         "Metadata": [movie(i) for i in (2, 7, 8, 13, 5, 6, 9, 10, 11)]},
        {"hubIdentifier": "movie.genre.9", "title": "Travel", "key": "", "more": False, "Metadata": [movie(4)]},
        {"hubIdentifier": "movie.by.actor.or.director.3", "title": "Top Movies with Someone", "key": "", "more": False, "Metadata": [movie(4)]},
        {"hubIdentifier": "home.movies.recent", "title": "Recently Added Movies", "key": "/library/sections/1/all?type=1", "more": True,
         "Metadata": [movie(i) for i in range(1, 13)]},
        {"hubIdentifier": "home.television.recent", "title": "Recently Added TV", "key": "/library/sections/2/all?type=2", "more": False,
         "Metadata": [SHOW]},
    ]

# ---------------------------------------------------------------- Live TV
# A DVR with six channels (one turned off), a guide that starts an hour ago, one airing
# scheduled to record and one recording now. The token "no-livetv" stands for a Plex
# Home user without tuner access: no guide provider and no DVR.
EPG = "tv.plex.providers.epg.cloud:1"
CHANNELS = [("ch-2", "2", "Harbour TV", True), ("ch-7", "7", "City Seven", True), ("ch-9", "9", "Metro Nine", True),
            ("ch-10", "10", "Ten Plus", False), ("ch-31", "31", "Coastal", False), ("ch-72", "72", "Kids Channel", True)]
SHOWS = ["Morning Market", "The Long Field", "Night Shift", "Harbour Patrol", "Garden Rescue", "Quiz Masters",
         "World News", "Mystery Road Trip", "Cooking Together", "Classic Film"]

def guide_programs(frm, to):
    base = int(time.time()) // 1800 * 1800 - 3600
    out = []
    for ci, (key, num, name, hd) in enumerate(CHANNELS):
        t, n = base, ci
        while t < base + 14 * 3600:
            mins = [30, 60, 30, 90, 60][n % 5]
            end = t + mins * 60
            if end > frm and t < to:
                title = SHOWS[(n + ci) % len(SHOWS)]
                film = title == "Classic Film"
                out.append({
                    "type": "movie" if film else "episode",
                    "ratingKey": f"p-{key}-{t}", "guid": f"plex://episode/{key}-{t}",
                    "title": "The Silent Harbour" if film else f"Episode {n % 9 + 1}",
                    "grandparentTitle": "" if film else title, "parentIndex": 2, "index": n % 9 + 1,
                    "year": 1987 if film else 0,
                    "summary": f"{title}: an episode made up for testing the guide on channel {num}.",
                    "thumb": f"/library/metadata/{(n % 12) + 1}/thumb/1",
                    "grandparentSubscriptionID": "7" if key == "ch-7" and title == "Harbour Patrol" else None,
                    "Media": [{"beginsAt": t, "endsAt": end, "channelIdentifier": key, "channelCallSign": name.upper()[:5],
                               "channelVcn": num, "premiere": n % 4 == 1}],
                })
            t, n = end, n + 1
    return out

import threading
TUNER_LOCK = threading.Lock()
TUNED = {}  # session path -> (channel, released at)
QUEUE = {}  # download queue item id -> what was asked for
FLAKY = {}  # tokens starting "flaky": the home rows fail for 20 seconds from the first ask, then work

def live_access(handler, q):
    tok = handler.headers.get("X-Plex-Token") or q.get("X-Plex-Token", [""])[0]
    return tok != "no-livetv"

class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(self, fmt, *args): sys.stderr.write("MOCK %s\n" % (fmt % args))

    def js(self, container, code=200):
        body = json.dumps({"MediaContainer": container}).encode()
        self.send_response(code); self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body))); self.end_headers(); self.wfile.write(body)

    def raw(self, obj, code=200):  # plain JSON (not a Plex MediaContainer)
        body = json.dumps(obj).encode()
        self.send_response(code); self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body))); self.end_headers(); self.wfile.write(body)

    def file(self, path, ctype, rate=0):
        size = os.path.getsize(path); start, end = 0, size - 1
        rng = re.match(r"bytes=(\d+)-(\d*)", self.headers.get("Range", ""))
        if rng:
            start = int(rng.group(1)); end = int(rng.group(2)) if rng.group(2) else end
            self.send_response(206); self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        else:
            self.send_response(200)
        self.send_header("Content-Type", ctype); self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(end - start + 1)); self.end_headers()
        with open(path, "rb") as f:
            f.seek(start); left = end - start + 1
            while left > 0:
                chunk = f.read(min(65536, left))
                if not chunk: break
                try: self.wfile.write(chunk)
                except Exception: return
                left -= len(chunk)
                if rate: time.sleep(len(chunk) / rate)

    def do_PUT(self):
        self.js({})

    def do_DELETE(self):
        p = urlparse(self.path).path
        m = re.match(r"/downloadQueue/5/items/(\d+)$", p)
        if m: QUEUE.pop(int(m.group(1)), None); sys.stderr.write("MOCK QUEUE ITEM %s REMOVED\n" % m.group(1))
        self.js({})

    def do_POST(self):
        # Read any body, or it's taken for the next request on a kept-alive connection.
        n = int(self.headers.get("Content-Length") or 0)
        if n: self.rfile.read(n)
        u = urlparse(self.path); p = u.path; q = parse_qs(u.query)
        # Server-converted downloads: one queue; an item takes ~6 s to "convert".
        if p == "/downloadQueue": return self.js({"DownloadQueue": [{"id": 5, "itemCount": len(QUEUE), "status": "deciding"}]})
        if p == "/downloadQueue/5/add":
            item = max(QUEUE.keys(), default=0) + 1
            QUEUE[item] = {"added": time.time(), "key": q.get("keys", [""])[0], "res": q.get("videoResolution", [""])[0]}
            sys.stderr.write("MOCK QUEUE ADD %s %s\n" % (item, QUEUE[item]))
            return self.js({"AddedQueueItems": [{"id": item, "key": QUEUE[item]["key"]}]})
        m = re.match(r"/livetv/dvrs/1/channels/([^/]+)/tune", p)
        if m:
            time.sleep(1.0)  # tuning takes a moment
            import uuid
            now = time.time()
            # Two tuners, one busy recording channel 9. Watching 9 shares that tuner; any
            # other channel needs the one free tuner, released half a second after "stopped".
            with TUNER_LOCK:
                held = [k for k, (ch, until) in TUNED.items() if ch != "ch-9" and (until is None or until > now)]
                if m.group(1) != "ch-9" and held:
                    sys.stderr.write("MOCK TUNER BUSY for %s (held by %s)\n" % (m.group(1), held))
                    return self.js({"size": 0})  # as a real server answers: no session started
            path = f"/livetv/sessions/{uuid.uuid4()}"
            with TUNER_LOCK:
                TUNED[path] = (m.group(1), None)
            # Channel 9 is recording: its capture reaches back to the start of the show.
            started = (int(now) // 1800 * 1800) if m.group(1) == "ch-9" else now
            capture = {"timeStamp": started, "minOffsetAvailable": 0, "maxOffsetAvailable": now - started}
            return self.js({"MediaSubscription": [{"MediaGrabOperation": [{"Metadata": {
                "key": path, "ratingKey": "9001", "type": "episode", "title": "Live"}}]}],
                "TranscodeSession": [capture]})
        sys.stderr.write("MOCK UNHANDLED POST %s\n" % self.path); return self.js({}, 404)

    def slow_zeros(self, size):
        """A big file of zeros, sent at about 4 MB/s, with resume support."""
        import time
        start = 0
        rng = re.match(r"bytes=(\d+)-", self.headers.get("Range", ""))
        if rng:
            start = int(rng.group(1)); self.send_response(206); self.send_header("Content-Range", f"bytes {start}-{size-1}/{size}")
        else:
            self.send_response(200)
        self.send_header("Content-Type", "video/mp4"); self.send_header("Content-Length", str(size - start)); self.end_headers()
        chunk = bytes(256 * 1024); left = size - start
        while left > 0:
            n = min(len(chunk), left)
            try: self.wfile.write(chunk[:n])
            except Exception: return
            left -= n; time.sleep(0.06)

    def do_GET(self):
        u = urlparse(self.path); p = u.path; q = parse_qs(u.query)
        if p == "/identity": return self.js({"machineIdentifier": "mock"})
        if p == "/media/providers":
            providers = [{"identifier": "com.plexapp.plugins.library", "protocols": "stream,download"}]
            if live_access(self, q):
                providers.append({"identifier": EPG, "id": "5", "protocols": "livetv", "title": "Live TV & DVR",
                                  "Feature": [{"type": "grid", "key": f"/{EPG}/grid"}, {"type": "content", "key": f"/{EPG}/sections"}]})
            return self.js({"MediaProvider": providers})
        if p == "/livetv/dvrs":
            if not live_access(self, q): return self.js({}, 403)
            return self.js({"Dvr": [{"key": "1", "lineup": f"lineup://{EPG}/mock", "Device": [{"key": "3", "make": "Silicondust", "tuners": "2", "ChannelMapping": [
                {"channelKey": k, "deviceIdentifier": n, "enabled": "0" if k == "ch-31" else "1"} for k, n, _, _ in CHANNELS]}]}]})
        if p == f"/{EPG}/lineups/dvr/channels":
            return self.js({"Channel": [{"key": k, "identifier": k, "title": name, "callSign": name.upper()[:5], "channelVcn": n,
                                         "hd": "1" if hd else "0", **({"thumb": f"/library/metadata/{i + 1}/art/1"} if i % 2 == 0 else {})}
                                        for i, (k, n, name, hd) in enumerate(CHANNELS)]})
        if p == f"/{EPG}/grid":
            frm = int(q.get("endsAt>", ["0"])[0]); to = int(q.get("beginsAt<", [str(2**31)])[0])
            return self.js({"Metadata": guide_programs(frm, to)})
        if p == "/media/subscriptions/scheduled":
            now = int(time.time()); progs = guide_programs(now, now + 6 * 3600)
            nxt = [x for x in progs if x["Media"][0]["channelIdentifier"] == "ch-7" and x["Media"][0]["beginsAt"] > now][0]
            cur = [x for x in progs if x["Media"][0]["channelIdentifier"] == "ch-9" and x["Media"][0]["beginsAt"] <= now][0]
            return self.js({"MediaGrabOperation": [{"status": "scheduled", "Metadata": nxt}, {"status": "inprogress", "Metadata": cur}]})
        if p == "/library/sections":
            return self.js({"Directory": [{"key": "1", "title": "Movies", "type": "movie"}, {"key": "2", "title": "TV Shows", "type": "show"}]})
        if p == "/hubs/promoted" or p == "/hubs":
            tok = self.headers.get("X-Plex-Token") or q.get("X-Plex-Token", [""])[0]
            if tok.startswith("flaky") and time.time() - FLAKY.setdefault(tok, time.time()) < 20:
                return self.js({}, 503)
            # Plex's "Popular in your library" row: SamFlix leaves it off the home screen.
            popular = {"hubIdentifier": "home.popular", "title": "Popular in your library", "key": "/hubs/home/popular", "more": False,
                       "Metadata": [movie(i) for i in (4, 5, 6)]}
            return self.js({"Hub": hubs() + [popular]})
        if p.startswith("/hubs/sections/"): return self.js({"Hub": hubs()[1:3] if p.endswith("/1") else hubs()[3:]})
        if p == "/hubs/search":
            return self.js({"Hub": [{"hubIdentifier": "movie", "title": "Movies", "Metadata": [movie(i) for i in (2, 11, 13)]}]})
        if re.match(r"/library/sections/\d+/firstCharacter", p):
            return self.js({"Directory": [{"title": "E", "size": 3}, {"title": "H", "size": 4}, {"title": "N", "size": 7}]})
        if re.match(r"/library/metadata/\d+/related", p):
            return self.js({"Hub": [{"hubIdentifier": "similar", "title": "More Like This", "Metadata": [movie(i) for i in (4, 5, 6, 8, 10, 11, 12)]}]})
        if re.match(r"/library/sections/\d+/label", p): return self.js({"Directory": [{"key": "7", "title": "Kids"}]})
        m = re.match(r"/library/sections/(\d+)/all", p)
        if m:
            items = [SHOW] if m.group(1) == "2" else [movie(i) for i in range(1, 15)]
            if m.group(1) == "2" and "title" in q:  # looking the show up by title finds its 4K copy too
                uhd = dict(SHOW); uhd["ratingKey"] = "200"; uhd["librarySectionTitle"] = "4K TV Shows"
                items = [SHOW, uhd]
            if "label" in q: items = items[:5]
            start = int(q.get("X-Plex-Container-Start", ["0"])[0]); size = int(q.get("X-Plex-Container-Size", ["50"])[0])
            return self.js({"totalSize": len(items), "Metadata": items[start:start + size]})
        if p == "/library/all":
            alt = movie(2); alt["ratingKey"] = "1"; alt["editionTitle"] = ""
            g = q.get("guid", [""])[0]
            if g == "plex://show/100":  # like some real servers: only the show's own library
                return self.js({"Metadata": [SHOW]})
            k = int(g.rsplit("/", 1)[-1]) if g.startswith("plex://movie/") else 0
            if k in HD_COPY:  # a 4K film with an HD copy (another title stands in for it)
                hd = movie(HD_COPY[k]); hd["guid"] = g
                return self.js({"Metadata": [movie(k), hd]})
            return self.js({"Metadata": [alt, movie(2)] if g.endswith("/2") else []})
        if p == "/library/collections/55/children": return self.js({"totalSize": 9, "Metadata": hubs()[1]["Metadata"]})
        m = re.match(r"/library/metadata/(\d+)/extras$", p)
        if m:  # the full extras list: local trailers with their file paths
            rk = int(m.group(1))
            if rk == 100: return self.js({"size": 0})  # like a real server: nothing here
            src = trailer_extras(9200, local=True) if rk == 200 else (movie(rk, True).get("Extras") or {"Metadata": []})
            for x in src["Metadata"]:
                for part in x["Media"][0]["Part"]:
                    if part["key"].startswith("/library/parts/"): part["file"] = "/media/trailers/%s-trailer.mp4" % x["ratingKey"]
            return self.js({"size": len(src["Metadata"]), "Metadata": src["Metadata"]})
        if p.startswith("/services/iva/assets/"):  # Plex's online trailers
            return self.file(os.path.join(ART, "file.mp4"), "video/mp4")
        m = re.match(r"/library/metadata/(\d+)(/children|/allLeaves)?$", p)
        if m:
            rk = int(m.group(1)); sub = m.group(2)
            if sub == "/allLeaves": return self.js({"Metadata": [episode(s, n) for s in (1, 2) for n in (1, 2, 3)]})
            if sub == "/children":
                if rk == 100:
                    return self.js({"Metadata": [{"ratingKey": str(100 + s), "type": "season", "title": f"Season {s}", "index": s,
                                                  "parentRatingKey": "100", "thumb": "/library/metadata/100/thumb/1"} for s in (1, 2)]})
                return self.js({"Metadata": [episode(rk - 100, n, offset=12000 if n == 2 else 0) for n in (1, 2, 3)]})
            # The show's own copy has only Plex's online trailer (like a 4K TV library); its
            # other copy (200) has a local one, which the show and its episodes must use.
            if rk == 100:
                full = dict(SHOW); full["OnDeck"] = {"Metadata": episode(1, 2, offset=12000)}
                full["Extras"] = trailer_extras(9100, local=False)  # only Plex's online trailer
                return self.js({"Metadata": [full]})
            if rk == 200:
                other = dict(SHOW); other["ratingKey"] = "200"; other["librarySectionTitle"] = "4K TV Shows"
                other["Extras"] = trailer_extras(9200, local=True); return self.js({"Metadata": [other]})
            if rk >= 1000: return self.js({"Metadata": [episode((rk - 1000) // 10, rk % 10, full=True, offset=12000 if rk % 10 == 2 else 0)]})
            return self.js({"Metadata": [movie(rk, True, 9000 if rk == 3 else 0)]})
        if p == "/photo/:/transcode":
            src = q.get("url", [""])[0]; n = int(hashlib.md5(re.sub(r"/(thumb|art)/.*", "", src).encode()).hexdigest(), 16) % 6
            return self.file(os.path.join(ART, ("art" if "/art/" in src else "poster") + f"{n}.jpg"), "image/jpeg")
        if p.startswith("/library/parts/7/"):  # this title can't be played directly: forces the conversion path
            return self.js({}, 500)
        if p.startswith("/library/streams/"):
            sid = p.rstrip("/").split("/")[-1]
            text = "FORCED SUBTITLE" if sid.endswith("3") else "FULL SUBTITLE"
            # Coloured words, as subtitle files use for speakers: checked by the colour-blindness test.
            body = "".join(f"{n+1}\n00:00:{n*2:02d},000 --> 00:00:{n*2+2:02d},000\n{COLOURED}\n{text} {n+1}\n\n" for n in range(25)).encode()
            self.send_response(200); self.send_header("Content-Type", "application/x-subrip")
            self.send_header("Content-Length", str(len(body))); self.end_headers(); self.wfile.write(body); return
        if p.startswith("/library/parts/9/"): return self.slow_zeros(BIG)
        if p.startswith("/library/parts/9001/"):  # title 1's trailer: uneven, noisy letterbox bars
            return self.file(os.path.join(ART, "letterbox.mp4"), "video/mp4")
        # The token "plainvideo": a plain grey picture (the colour-blindness test reads the
        # subtitle colours off the screen, so the picture mustn't have any of its own).
        tok = self.headers.get("X-Plex-Token") or q.get("X-Plex-Token", [""])[0]
        if tok == "plainvideo" and p.startswith("/library/parts/"):
            return self.file(os.path.join(ART, "plain.mp4"), "video/mp4")
        m = re.match(r"/library/parts/(\d+)/", p)
        if m and int(m.group(1)) in P7_FILES and os.path.exists(P7_FILES[int(m.group(1))]):
            return self.file(P7_FILES[int(m.group(1))], "video/x-matroska")
        if p.startswith("/library/parts/1/"):  # a bigger file served slowly, so a download takes a while
            return self.file(os.path.join(ART, "big.mp4"), "video/mp4", rate=2_500_000)
        if p.startswith("/library/parts/"):
            # The token "slowstream": the video comes at a little over real time, as from a
            # server across the internet, so the player only has a few seconds in hand.
            tok = self.headers.get("X-Plex-Token") or q.get("X-Plex-Token", [""])[0]
            rate = os.path.getsize(VIDEO) / 30 * 1.3 if tok == "slowstream" else 0
            return self.file(VIDEO, "video/mp4", rate=rate)
        if p.startswith("/video/:/transcode/universal/"):
            if "X-Plex-Token" not in self.headers and "X-Plex-Token" not in q:
                sys.stderr.write("MOCK NO TOKEN %s\n" % p); return self.js({}, 401)
            if p.endswith("/start.m3u8"):
                body = b"#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000\nsession/abc/base/index.m3u8\n"
                self.send_response(200); self.send_header("Content-Type", "application/vnd.apple.mpegurl")
                self.send_header("Content-Length", str(len(body))); self.end_headers(); self.wfile.write(body); return
            if "/session/abc/base/" in p:
                name = os.path.basename(p)
                return self.file(os.path.join(ART, "hls-plain" if tok == "plainvideo" else "hls", name), "application/vnd.apple.mpegurl" if name.endswith(".m3u8") else "video/mp2t")
            return self.js({})
        # GitHub releases stand-in: a newer build, whose APK is the one under test.
        if p == "/gh/latest":
            apk = (glob.glob(os.path.join(ROOT, "..", "app", "build", "outputs", "apk", "release", "*.apk")) or [""])[0]
            return self.raw({"tag_name": "build-99999", "name": "SamFlix 0.1.99999", "body": "Test release\n- Updates from GitHub",
                             "assets": [{"name": "SamFlix.apk", "size": os.path.getsize(apk) if apk else 0,
                                         "browser_download_url": "http://10.0.2.2:8099/gh/SamFlix.apk"}]})
        if p == "/gh/SamFlix.apk":
            apk = glob.glob(os.path.join(ROOT, "..", "app", "build", "outputs", "apk", "release", "*.apk"))
            if not apk: return self.js({}, 404)
            return self.file(apk[0], "application/vnd.android.package-archive")
        # OpenSubtitles.org stand-in: a search page listing one subtitle, and its ZIP.
        if p.startswith("/os/en/search/"):
            sys.stderr.write("MOCK OPENSUBTITLES SEARCH %s ua=%s\n" % (p, self.headers.get("User-Agent")))
            html = ('<html><body><table id="search_results"><tr id="name77" class="change even expandable">'
                    '<td><strong>Mock.Release.1080p</strong></td><td><a title="English">en</a></td><td>1</td><td>25fps</td>'
                    '<td><a href="/en/subtitleserve/sub/77">1234x</a></td></tr>'
                    '<tr id="name78" class="change odd expandable"><td><strong>Mock.Release.1080p.Forced</strong>'
                    '<img src="/gfx/icons/foreign_parts.gif" title="Foreign parts only"></td><td><a title="English">en</a></td>'
                    '<td>1</td><td>25fps</td><td><a href="/en/subtitleserve/sub/78">56x</a></td></tr></table></body></html>').encode()
            self.send_response(200); self.send_header("Content-Type", "text/html"); self.send_header("Content-Length", str(len(html))); self.end_headers()
            self.wfile.write(html); return
        if p in ("/osdl/en/download/sub/77", "/osdl/en/download/sub/78"):
            import io, zipfile
            def t(sec): return "00:%02d:%02d,000" % (sec // 60, sec % 60)
            srt = "".join("%d\n%s --> %s\n%s\nOPENSUBTITLES %s %d\n\n" % (n + 1, t(n * 2), t(n * 2 + 2), COLOURED, "FORCED" if p.endswith("78") else "LINE", n) for n in range(300))
            buf = io.BytesIO()
            with zipfile.ZipFile(buf, "w") as z:
                z.writestr("Mock.Release.1080p.srt", srt.encode("cp1252"))
                z.writestr("Mock.nfo", "info")
            data = buf.getvalue()
            self.send_response(200); self.send_header("Content-Type", "application/zip"); self.send_header("Content-Length", str(len(data))); self.end_headers()
            self.wfile.write(data); return
        m = re.match(r"/downloadQueue/5/items/(\d+)$", p)
        if m:
            it = QUEUE.get(int(m.group(1)))
            if not it: return self.js({"DownloadQueueItem": [{"id": int(m.group(1)), "status": "expired"}]})
            age = time.time() - it["added"]
            st = "available" if age > 6 else "processing" if age > 1 else "deciding"
            return self.js({"DownloadQueueItem": [{"id": int(m.group(1)), "queueId": 5, "status": st,
                            "TranscodeSession": {"progress": min(100.0, age / 6 * 100), "complete": st == "available"}}]})
        m = re.match(r"/downloadQueue/5/item/(\d+)/media$", p)
        if m:
            if int(m.group(1)) not in QUEUE: return self.js({}, 404)
            return self.file(VIDEO, "video/x-matroska")
        if p in ("/status/sessions", "/accounts") or p.startswith("/status/sessions/history"): return self.js({}, 403)
        if p == "/:/timeline" and q.get("state", [""])[0] == "stopped" and q.get("key", [""])[0] in TUNED:
            with TUNER_LOCK:
                ch, _ = TUNED[q["key"][0]]
                TUNED[q["key"][0]] = (ch, time.time() + 2.5)  # the tuner frees up a couple of seconds after
        if p in ("/:/timeline", "/:/progress", "/:/scrobble"):
            # What Plex (and Tautulli through it) is told about playback, and by which player.
            rk = q.get("ratingKey", q.get("key", [""]))[0]
            sys.stderr.write("MOCK REPORT %s rk=%s state=%s time=%s product=%s\n" % (
                p, rk, q.get("state", [""])[0], q.get("time", [""])[0], self.headers.get("X-Plex-Product")))
        if p.startswith("/:/"): return self.js({})
        sys.stderr.write("MOCK UNHANDLED %s\n" % self.path); return self.js({}, 404)

if __name__ == "__main__":
    ThreadingHTTPServer(("0.0.0.0", 8099), H).serve_forever()
