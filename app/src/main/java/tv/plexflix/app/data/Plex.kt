package tv.plexflix.app.data

import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("plexflix", Context.MODE_PRIVATE)

    val clientId: String
        get() = sp.getString("clientId", null)
            ?: UUID.randomUUID().toString().also { sp.edit().putString("clientId", it).apply() }

    var accountToken: String?
        get() = sp.getString("accountToken", null)
        set(v) = sp.edit().putString("accountToken", v).apply()
    var serverUri: String?
        get() = sp.getString("serverUri", null)
        set(v) = sp.edit().putString("serverUri", v).apply()
    var serverToken: String?
        get() = sp.getString("serverToken", null)
        set(v) = sp.edit().putString("serverToken", v).apply()
    var serverId: String?
        get() = sp.getString("serverId", null)
        set(v) = sp.edit().putString("serverId", v).apply()
    var serverName: String?
        get() = sp.getString("serverName", null)
        set(v) = sp.edit().putString("serverName", v).apply()

    // Local cache
    var cacheEnabled: Boolean get() = flag("cacheEnabled", false); set(v) { put("cacheEnabled", v); cacheEnabledState.value = v }
    /** Observed by the tab bar, so the Downloads tab comes and goes as the setting changes. */
    val cacheEnabledState = androidx.compose.runtime.mutableStateOf(flag("cacheEnabled", false))
    var cacheVolume: String?
        get() = sp.getString("cacheVolume", null)
        set(v) = sp.edit().putString("cacheVolume", v).apply()
    /** Share of the connection downloads may use, in percent (100 = no limit). */
    var cacheBandwidth: Int get() = number("cacheBandwidth", 50); set(v) = put("cacheBandwidth", v)
    var cacheKeepAwake: Boolean get() = flag("cacheKeepAwake", true); set(v) = put("cacheKeepAwake", v)

    /** 0 dark, 1 Indie's Theme (pink) */
    var theme: Int get() = number("theme", 0); set(v) = put("theme", v)

    /** Updates: check GitHub on start (at most every 6 hours); when it last did; a build the user skipped. */
    var autoUpdateCheck: Boolean get() = flag("autoUpdateCheck", true); set(v) = put("autoUpdateCheck", v)
    var lastUpdateCheck: Long get() = sp.getLong("lastUpdateCheck", 0); set(v) { sp.edit().putLong("lastUpdateCheck", v).apply() }
    var skippedUpdate: Int get() = number("skippedUpdate", 0); set(v) = put("skippedUpdate", v)
    /** When this app last handed an update to Android's installer (to reopen afterwards). Committed at once: the app is replaced moments later. */
    var updateInstallStartedAt: Long get() = sp.getLong("updateInstallStartedAt", 0); set(v) { sp.edit().putLong("updateInstallStartedAt", v).commit() }
    var lastRunBuild: Int get() = number("lastRunBuild", 0); set(v) = put("lastRunBuild", v)

    private fun flag(key: String, default: Boolean) = sp.getBoolean(key, default)
    private fun number(key: String, default: Int) = sp.getInt(key, default)
    private fun put(key: String, v: Boolean) = sp.edit().putBoolean(key, v).apply()
    private fun put(key: String, v: Int) = sp.edit().putInt(key, v).apply()

    /** True when the chosen server address is on the local network. */
    var serverLocal: Boolean get() = flag("serverLocal", true); set(v) = put("serverLocal", v)

    // Browsing
    var trailerAutoplay: Boolean get() = flag("trailerAutoplay", true); set(v) = put("trailerAutoplay", v)
    var trailerSound: Boolean get() = flag("trailerSound", false); set(v) = put("trailerSound", v)
    var reduceMotion: Boolean get() = flag("reduceMotion", false); set(v) = put("reduceMotion", v)
    var showClock: Boolean get() = flag("showClock", false); set(v) { put("showClock", v); showClockState.value = v }
    val showClockState = androidx.compose.runtime.mutableStateOf(flag("showClock", false))
    var playerBadges: Boolean get() = flag("playerBadges", true); set(v) = put("playerBadges", v)

    // Video quality: index into QUALITIES (0 = Original)
    var qualityLocal: Int get() = number("qualityLocal", 0); set(v) = put("qualityLocal", v)
    var qualityRemote: Int get() = number("qualityRemote", 0); set(v) = put("qualityRemote", v)
    var autoQuality: Boolean get() = flag("autoQuality", true); set(v) = put("autoQuality", v)
    var qualityPopup: Boolean get() = flag("qualityPopup", true); set(v) = put("qualityPopup", v)
    var directPlay: Boolean get() = flag("directPlay", true); set(v) = put("directPlay", v)
    var directStream: Boolean get() = flag("directStream", true); set(v) = put("directStream", v)
    var matchFrameRate: Boolean get() = flag("matchFrameRate", true); set(v) = put("matchFrameRate", v)
    /** UHD Blu-ray remuxes (Dolby Vision Profile 7) converted to Profile 8.1 on the device for a Dolby Vision TV. */
    var dvP7: Boolean get() = flag("dvP7", true); set(v) = put("dvP7", v)
    /** Test builds only: make the Dolby Vision conversion fail, to check the fallback to HDR10. */
    var testDvFail: Boolean get() = flag("testDvFail", false); set(v) = put("testDvFail", v)

    // Audio and subtitles
    var passthrough: Boolean get() = flag("passthrough", true); set(v) = put("passthrough", v)
    /** Brings every title to the same overall loudness (sound decoded on this device). */
    var evenVolume: Boolean get() = flag("evenVolume", true); set(v) = put("evenVolume", v)
    /** 0 small, 1 normal, 2 large, 3 extra large */
    var subtitleSize: Int get() = number("subtitleSize", 1); set(v) = put("subtitleSize", v)
    var subtitleBackground: Boolean get() = flag("subtitleBackground", false); set(v) = put("subtitleBackground", v)
    /** 0 automatic (forced, foreign audio, file defaults), 1 forced only, 2 always on, 3 off unless chosen */
    var subtitleMode: Int get() = number("subtitleMode", 0); set(v) = put("subtitleMode", v)
    /** Two-letter language code; "" follows this device's language. */
    var subtitleLanguage: String get() = sp.getString("subtitleLanguage", "") ?: ""; set(v) { sp.edit().putString("subtitleLanguage", v).apply() }
    val preferredLanguage: String get() = subtitleLanguage.ifEmpty { java.util.Locale.getDefault().language.ifEmpty { "en" } }
    var burnSubtitles: Boolean get() = flag("burnSubtitles", false); set(v) = put("burnSubtitles", v)
    /** Index into SUBTITLE_COLOURS (0 white). */
    var subtitleColour: Int get() = number("subtitleColour", 0); set(v) = put("subtitleColour", v)
    /** 0 automatic (where the file puts them, clear of the controls), 1 bottom, 2 top */
    var subtitlePosition: Int get() = number("subtitlePosition", 0); set(v) = put("subtitlePosition", v)
    /** Index into SUBTITLE_FONTS (0 the standard font). */
    var subtitleFont: Int get() = number("subtitleFont", 0); set(v) = put("subtitleFont", v)
    /** 0 off, 1 red-green, 2 blue-yellow, 3 single colour (no colours from the file) */
    var subtitleColourBlind: Int get() = number("subtitleColourBlind", 0); set(v) = put("subtitleColourBlind", v)
    /**
     * OpenDyslexic or a colour-blindness option: subtitles then come from OpenSubtitles and
     * are drawn by the app (the server can't style them). Otherwise the server handles them.
     */
    val styledSubtitles: Boolean get() = subtitleFont == 1 || subtitleColourBlind != 0

    // Playback
    var autoPlayNext: Boolean get() = flag("autoPlayNext", true); set(v) = put("autoPlayNext", v)
    /** Hours of episodes playing one after another, untouched, before asking "Are you still watching?" (1–4). */
    var stillWatchingHours: Int get() = number("stillWatchingHours", 2).coerceIn(1, 4); set(v) = put("stillWatchingHours", v.coerceIn(1, 4))
    /** 0 off, 1 show a Skip button, 2 skip automatically */
    var skipIntro: Int get() = number("skipIntro", 1); set(v) = put("skipIntro", v)
    var skipCredits: Int get() = number("skipCredits", 1); set(v) = put("skipCredits", v)

    fun clearSession() {
        sp.edit().remove("accountToken").remove("serverUri").remove("serverToken")
            .remove("serverId").remove("serverName").remove("serverLocal").apply()
    }
}

class PlexException(message: String) : IOException(message)

/** A sentence for the screen about why something couldn't load, rather than the raw error. */
fun friendlyError(e: Throwable, fallback: String): String = when {
    e is PlexException && e.message?.startsWith("Plex returned HTTP 401") == true ->
        "Plex didn't accept this sign-in. Sign out and in again in Settings."
    e is PlexException && e.message?.startsWith("Plex returned HTTP 5") == true ->
        "The Plex server had a problem. Try again in a moment."
    e is PlexException -> e.message ?: fallback
    e is java.net.UnknownHostException || e is java.net.ConnectException || e is java.net.NoRouteToHostException ->
        "Couldn't reach the Plex server. Check that it's on and this TV is online."
    e is java.net.SocketTimeoutException || e is java.io.InterruptedIOException ->
        "The Plex server is taking too long to answer. Try again in a moment."
    e is javax.net.ssl.SSLException -> "Couldn't make a secure connection to the Plex server."
    e is org.json.JSONException -> "The Plex server sent something unexpected. Try again in a moment."
    else -> fallback
}

class Plex(private val prefs: Prefs, private val appVersion: String) {

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    /**
     * Posters and backdrops. OkHttp allows 5 requests per host by default, shared with
     * every API call; a grid of 7 posters a row, each resized by the server, queued
     * behind that. Images get their own client with more requests in flight.
     */
    val images: OkHttpClient = http.newBuilder()
        .dispatcher(okhttp3.Dispatcher().apply { maxRequests = 32; maxRequestsPerHost = 12 })
        .build()

    private val probe: OkHttpClient = http.newBuilder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .callTimeout(4, TimeUnit.SECONDS)
        .build()

    val baseUrl: String get() = prefs.serverUri.orEmpty()
    internal val token: String get() = prefs.serverToken.orEmpty()

    private var sectionCache: List<Section>? = null
    /** Trailer choices by title, with when they were made: kept for [TRAILER_CACHE_MS], so a
     *  trailer added or renamed on the server shows up without restarting SamFlix. */
    private val trailerCache = HashMap<String, Pair<Long, Trailer?>>()

    /** A title's full list of extras (trailers, featurettes…), or empty if it can't be read. */
    private suspend fun extrasOf(ratingKey: String): List<PlexItem> = try {
        parseItems(container("/library/metadata/$ratingKey/extras"))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        emptyList()
    }
    private var accountNames: Map<Int, String>? = null

    fun resetCaches() {
        sectionCache = null
        accountNames = null
        trailerCache.clear()
    }

    internal fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    internal fun request(url: String, token: String?): Request.Builder {
        val b = Request.Builder().url(url)
            .header("Accept", "application/json")
            .header("X-Plex-Client-Identifier", prefs.clientId)
            .header("X-Plex-Product", "SamFlix")
            .header("X-Plex-Version", appVersion)
            .header("X-Plex-Platform", "Android")
            .header("X-Plex-Platform-Version", Build.VERSION.RELEASE ?: "")
            .header("X-Plex-Device", Build.MODEL ?: "Android TV")
            .header("X-Plex-Device-Name", Build.MODEL ?: "Android TV")
        if (!token.isNullOrEmpty()) b.header("X-Plex-Token", token)
        return b
    }

    internal suspend fun fetch(req: Request, client: OkHttpClient = http): String = withContext(Dispatchers.IO) {
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw PlexException("Plex returned HTTP ${res.code}")
            res.body?.string().orEmpty()
        }
    }

    internal suspend fun container(path: String): JSONObject {
        val text = fetch(request(baseUrl + path, token).build())
        return JSONObject(text).optJSONObject("MediaContainer") ?: JSONObject()
    }

    // ---------------------------------------------------------------- account

    suspend fun createPin(): Pin {
        val req = request("https://plex.tv/api/v2/pins?strong=false", null)
            .post(ByteArray(0).toRequestBody(null)).build()
        val o = JSONObject(fetch(req))
        return Pin(o.optLong("id"), o.str("code"))
    }

    /** Returns the account token once the code has been entered at plex.tv/link, else null. */
    suspend fun checkPin(id: Long): String? {
        val o = JSONObject(fetch(request("https://plex.tv/api/v2/pins/$id", null).build()))
        return o.strOrNull("authToken")
    }

    suspend fun servers(): List<PlexServer> {
        val text = fetch(
            request("https://plex.tv/api/v2/resources?includeHttps=1&includeRelay=1", prefs.accountToken).build()
        )
        return JSONArray(text).mapObjects { r ->
            if (!r.str("provides").contains("server")) return@mapObjects null
            val conns = ArrayList<PlexConnection>()
            r.optJSONArray("connections").mapObjects { c ->
                val local = c.bool("local")
                val relay = c.bool("relay")
                conns.add(PlexConnection(c.str("uri"), local, relay))
                // Plain-HTTP LAN address as a second option (works when the server allows it).
                val address = c.str("address")
                if (local && address.isNotEmpty()) {
                    conns.add(PlexConnection("http://$address:${c.optInt("port", 32400)}", true, false))
                }
            }
            PlexServer(r.str("name"), r.str("clientIdentifier"), r.str("accessToken"), conns)
        }.filterNotNull()
    }

    /** Tries every address of the server at once and keeps the best one that answers. */
    suspend fun connect(server: PlexServer): Boolean = coroutineScope {
        val results = server.connections.filter { it.uri.isNotEmpty() }.map { c ->
            async {
                val ok = try {
                    fetch(request("${c.uri}/identity", server.accessToken).build(), probe)
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    false
                }
                c to ok
            }
        }.awaitAll()
        val best = results.filter { it.second }.map { it.first }
            .minByOrNull { if (it.relay) 2 else if (it.local) 0 else 1 }
            ?: return@coroutineScope false
        prefs.serverUri = best.uri.trimEnd('/')
        prefs.serverToken = server.accessToken
        prefs.serverId = server.id
        prefs.serverName = server.name
        prefs.serverLocal = best.local && !best.relay
        resetCaches()
        true
    }

    suspend fun ping(): Boolean = try {
        fetch(request("$baseUrl/identity", token).build(), probe)
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    // ---------------------------------------------------------------- browse

    suspend fun sections(): List<Section> {
        sectionCache?.let { return it }
        val list = container("/library/sections").optJSONArray("Directory").mapObjects {
            Section(it.str("key"), it.str("title"), it.str("type"))
        }.filter { it.type == "movie" || it.type == "show" }
        sectionCache = list
        return list
    }

    /**
     * Home rows: the server's promoted hubs, which is where collections pinned to Home
     * live, in the order set on the server. Falls back to the plain global hubs.
     */
    suspend fun homeHubs(): List<Hub> {
        val ids = sections().joinToString(",") { it.id }
        var hubs = try {
            parseHubs(container("/hubs/promoted?count=24&contentDirectoryID=$ids&pinnedContentDirectoryID=$ids"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        if (hubs.isEmpty()) hubs = parseHubs(container("/hubs?count=24"))
        if (hubs.none { it.id.contains("continue", true) }) {
            val cw = try {
                parseItems(container("/hubs/continueWatching/items?count=24"))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            if (cw.isNotEmpty()) hubs = listOf(Hub("home.continue", "Continue Watching", "", false, cw)) + hubs
        }
        return arrangeHubs(hubs, library = false).also { logRows("Home", it) }
    }

    suspend fun sectionHubs(section: Section): List<Hub> {
        val hubs = arrangeHubs(parseHubs(container("/hubs/sections/${section.id}?count=24")), library = true)
        logRows(section.title, hubs)
        val label = "All ${section.title}"
        if (hubs.isEmpty()) {
            val (first, total) = page(allPath(section), 0, 24)
            return if (first.isEmpty()) hubs else listOf(Hub("all.${section.id}", label, allPath(section), total > first.size, first))
        }
        // The first row starts with a tile that opens the whole library.
        return listOf(hubs.first().copy(allLabel = label, allPath = allPath(section))) + hubs.drop(1)
    }

    /** Writes the row names to the log, so a row that should not be there can be identified. */
    private fun logRows(where: String, hubs: List<Hub>) {
        Log.i("SamFlix", "Rows on $where: " + hubs.joinToString("; ") { "${it.title} [${it.id}]" })
    }

    /** "More like this" for a title: the first related row the server offers, or null. */
    suspend fun related(ratingKey: String): Hub? {
        for (path in listOf("/library/metadata/$ratingKey/related?count=14", "/hubs/metadata/$ratingKey/related?count=14")) {
            try {
                parseHubs(container(path)).firstOrNull()?.let { return it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // try the next form
            }
        }
        return null
    }

    /**
     * Letters for the A-Z shortcut strip of a full-library list, each with the position
     * of its first title. Only available for lists sorted by title.
     */
    suspend fun letters(listPath: String): List<Pair<String, Int>> {
        val m = Regex("^/library/sections/(\\d+)/all\\?(.*)$").find(listPath) ?: return emptyList()
        if ("sort=titleSort" !in listPath) return emptyList()
        return try {
            var start = 0
            container("/library/sections/${m.groupValues[1]}/firstCharacter?${m.groupValues[2]}")
                .optJSONArray("Directory").mapObjects { d ->
                    val entry = d.str("title").ifEmpty { d.str("key") } to start
                    start += d.optInt("size")
                    entry
                }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * Saves the audio or subtitle choice for a file on the server (subtitle id "0" means
     * off). Plex remembers it for next time, and a converted stream uses it.
     */
    suspend fun selectStream(partId: String, audioStreamId: String? = null, subtitleStreamId: String? = null) {
        if (partId.isEmpty()) return
        try {
            val what = (if (audioStreamId != null) "audioStreamID=$audioStreamId&" else "") +
                (if (subtitleStreamId != null) "subtitleStreamID=$subtitleStreamId&" else "")
            fetch(request("$baseUrl/library/parts/$partId?${what}allParts=1", token).put(ByteArray(0).toRequestBody(null)).build())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("SamFlix", "Couldn't save the track choice: $e")
        }
    }

    /** Path of a library's complete A-Z list. */
    fun allPath(section: Section): String =
        "/library/sections/${section.id}/all?type=${if (section.type == "show") 2 else 1}&sort=titleSort"

    /** Every edition of a film on the server (Theatrical, Director's Cut...), this one included. */
    suspend fun editions(item: PlexItem): List<PlexItem> {
        // Films (type 1) and episodes (type 4): a 4K TV library holds the same episodes,
        // with the same guid, as the HD one.
        val type = when (item.type) { "movie" -> 1; "show" -> 2; "episode" -> 4; else -> return emptyList() }
        if (item.guid.isEmpty()) return emptyList()
        val found = try {
            parseItems(container("/library/all?type=$type&includeEditions=1&guid=${enc(item.guid)}")).filter { it.type == item.type }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        if (found.any { it.ratingKey != item.ratingKey } || type == 4) return found
        // Some servers only match a guid inside the library the title is in (seen with TV
        // shows in a separate 4K library), so also look the title up in every library of
        // that kind and keep the entries with the same guid.
        val more = try {
            val kind = if (type == 1) "movie" else "show"
            sections().filter { it.type == kind }.flatMap { section ->
                parseItems(container("/library/sections/${section.id}/all?type=$type&title=${enc(item.title)}"))
                    .filter { it.type == item.type && it.guid == item.guid }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        return (found + more).distinctBy { it.ratingKey }
    }

    // ---------------------------------------------------------------- server-converted downloads

    /**
     * A download the server converts first (smaller file), through its download queue:
     * the item is added with the conversion settings, the server converts it in the
     * background, then the finished file is fetched like any other.
     */
    data class QueueItem(val status: String, val percent: Int, val error: String)

    /** This device's download queue on the server (created if needed). */
    suspend fun downloadQueueId(): Int {
        val req = request("$baseUrl/downloadQueue", token).header("X-Plex-Pms-Api-Version", "1.0.0")
            .post(ByteArray(0).toRequestBody(null)).build()
        val mc = JSONObject(fetch(req)).optJSONObject("MediaContainer") ?: JSONObject()
        val q = mc.optJSONArray("DownloadQueue")?.optJSONObject(0) ?: mc.optJSONObject("DownloadQueue")
        return q?.optInt("id", 0)?.takeIf { it > 0 } ?: throw PlexException("The server has no download queue (it may need updating).")
    }

    /**
     * Adds [metadataKey] (version [mediaIndex]) to the queue, converted to [resolution]
     * at [kbps]. Returns the queue item's id.
     */
    suspend fun addToDownloadQueue(queueId: Int, metadataKey: String, mediaIndex: Int, resolution: String, kbps: Int, look: String = ""): Int {
        val q = LinkedHashMap<String, String>()
        q["keys"] = metadataKey
        q["path"] = metadataKey
        q["mediaIndex"] = mediaIndex.toString()
        q["partIndex"] = "0"
        q["protocol"] = "http"
        q["directPlay"] = "0"
        q["directStream"] = "0"
        q["directStreamAudio"] = "1"
        q["videoResolution"] = resolution
        q["videoBitrate"] = kbps.toString()
        q["peakBitrate"] = (kbps * 3 / 2).toString()
        q["videoQuality"] = "100"
        q["audioBoost"] = "100"
        q["subtitles"] = "auto"
        q["subtitleSize"] = "100"
        q["location"] = if (prefs.serverLocal) "lan" else "wan"
        q["hasMDE"] = "1"
        // 4K compressed: HEVC only (10-bit HDR10 kept, or SDR made by the server), never H.264.
        val hevc = when (look) {
            "HDR10" -> Look.HDR10
            "SDR" -> Look.SDR
            else -> null
        }
        if (hevc != null) {
            q["X-Plex-Client-Profile-Extra"] = PictureRules.hevc4kProfile(hevc, kbps, context = "static", protocol = "http", container = "mkv").joinToString("+")
            Log.i("SamFlix", "Download: asking for 4K HEVC ${hevc.badge.ifEmpty { "SDR" }} at $kbps kbps")
        }
        val url = "$baseUrl/downloadQueue/$queueId/add?" + q.entries.joinToString("&") { "${it.key}=${encStrict(it.value)}" }
        val req = request(url, token)
            .header("X-Plex-Pms-Api-Version", "1.0.0")
            .header("X-Plex-Client-Profile-Name", "generic")
            .post(ByteArray(0).toRequestBody(null)).build()
        val mc = JSONObject(fetch(req)).optJSONObject("MediaContainer") ?: JSONObject()
        val added = mc.optJSONArray("AddedQueueItems")?.optJSONObject(0) ?: mc.optJSONObject("AddedQueueItems")
        return added?.optInt("id", 0)?.takeIf { it > 0 } ?: throw PlexException("The server didn't accept the download.")
    }

    /** Where the server has got to with a queued conversion. */
    suspend fun downloadQueueItem(queueId: Int, itemId: Int): QueueItem {
        val req = request("$baseUrl/downloadQueue/$queueId/items/$itemId", token).header("X-Plex-Pms-Api-Version", "1.0.0").build()
        val mc = JSONObject(fetch(req)).optJSONObject("MediaContainer") ?: JSONObject()
        val o = mc.optJSONArray("DownloadQueueItem")?.optJSONObject(0) ?: mc.optJSONObject("DownloadQueueItem") ?: JSONObject()
        val ts = o.optJSONObject("TranscodeSession")
        return QueueItem(o.str("status"), ts?.optDouble("progress", -1.0)?.toInt() ?: -1, o.str("error"))
    }

    /** The finished file of a queued conversion. */
    fun downloadQueueMediaUrl(queueId: Int, itemId: Int): String =
        "$baseUrl/downloadQueue/$queueId/item/$itemId/media?X-Plex-Token=$token"

    /** Takes a conversion off the server (its file is no longer needed). Best effort. */
    suspend fun removeFromDownloadQueue(queueId: Int, itemId: Int) {
        try {
            fetch(request("$baseUrl/downloadQueue/$queueId/items/$itemId", token).header("X-Plex-Pms-Api-Version", "1.0.0").delete().build())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // best effort
        }
    }

    /**
     * "4K", "HD" or "SD" for a copy of a show: from its library's name when that says
     * (e.g. "4K TV Shows"), else from the picture of its first episode.
     */
    suspend fun showQuality(show: PlexItem): String {
        val lib = show.library
        if (Regex("\\b(4k|uhd|2160p?)\\b", RegexOption.IGNORE_CASE).containsMatchIn(lib)) return "4K"
        val res = try {
            parseItems(container("/library/metadata/${show.ratingKey}/allLeaves?X-Plex-Container-Start=0&X-Plex-Container-Size=1"))
                .firstOrNull()?.media?.firstOrNull()?.videoResolution.orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ""
        }
        return when {
            res.equals("4k", true) -> "4K"
            res.toIntOrNull()?.let { it >= 720 } == true || res.equals("hd", true) -> "HD"
            res.isNotEmpty() -> "SD"
            else -> "HD" // a library not named as 4K
        }
    }

    /**
     * Measures how fast this device can pull a file from the server, in kbps, by
     * reading the start of it for up to three seconds. Returns 0 if it couldn't tell.
     */
    suspend fun probeKbps(partKey: String): Int = withContext(Dispatchers.IO) {
        // Timed from the first second of data on, not from the request: on high-latency links
        // (satellite, e.g. Starlink) the connection set-up and TCP's slow start would otherwise
        // make a fast connection look slow. Four connections at once, as players do, so one
        // TCP stream's limit on a long link isn't taken for the connection's.
        val warmupNs = 1_000_000_000L
        val windowNs = 3_000_000_000L
        val parts = (0 until 4).map { i ->
            async {
                try {
                    val req = request(partUrl(partKey), token).header("Range", "bytes=${i * 64L * 1024 * 1024}-").build()
                    http.newCall(req).execute().use { res ->
                        val input = res.body?.byteStream()
                        if (!res.isSuccessful || input == null) return@use 0L
                        val buffer = ByteArray(64 * 1024)
                        var first = 0L
                        var counted = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            val now = System.nanoTime()
                            if (first == 0L) first = now
                            if (now - first >= warmupNs) counted += n
                            if (now - first >= warmupNs + windowNs) break
                        }
                        counted
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    0L
                }
            }
        }
        val bytes = parts.awaitAll().sum()
        (bytes * 8 / 1000 / (windowNs / 1e9)).toInt()
    }

    /**
     * Kids tab: only titles carrying the "Kids" label in Plex, per library.
     * Labels are filtered by id, so the id is looked up from the label's name first.
     */
    suspend fun kidsHubs(): List<Hub> {
        val hubs = ArrayList<Hub>()
        for (section in sections()) {
            val labelId = container("/library/sections/${section.id}/label")
                .optJSONArray("Directory")
                .mapObjects { it.str("title") to it.str("key") }
                .firstOrNull { it.first.equals("kids", ignoreCase = true) }?.second ?: continue
            val base = "/library/sections/${section.id}/all?type=${if (section.type == "show") 2 else 1}&label=${enc(labelId)}"
            var first = true
            for ((id, title, sort) in listOf(
                Triple("new", "New in Kids ${section.title}", "addedAt:desc"),
                Triple("picks", "Kids ${section.title} Picks", "random"),
            )) {
                val (items, total) = page("$base&sort=$sort", 0, 24)
                if (items.isEmpty()) continue
                // The first row of each library starts with a tile that opens all of its Kids titles.
                hubs.add(
                    Hub(
                        "kids.$id.${section.id}", title, "$base&sort=$sort", total > items.size, items,
                        allLabel = if (first) "All Kids ${section.title}" else "",
                        allPath = if (first) "$base&sort=titleSort" else "",
                    )
                )
                first = false
            }
        }
        return hubs
    }

    /**
     * Who is watching this title now and who has watched it. Plex only lets the server
     * owner read this; for shared users the calls are refused and this returns null.
     */
    suspend fun watchers(item: PlexItem): Watchers? = try {
        val key = item.ratingKey
        val names = accountNames ?: accountDisplayNames().also { accountNames = it }
        val now = container("/status/sessions").optJSONArray("Metadata").mapObjects { m ->
            val match = m.str("ratingKey") == key || m.str("parentRatingKey") == key || m.str("grandparentRatingKey") == key
            if (match) m.optJSONObject("User")?.let { u -> names[u.optInt("id")] ?: u.str("title") } else null
        }.filterNotNull().filter { it.isNotEmpty() }.distinct()

        val before = container("/status/sessions/history/all?metadataItemID=$key&sort=viewedAt:desc&X-Plex-Container-Start=0&X-Plex-Container-Size=300")
            .optJSONArray("Metadata")
            .mapObjects { names[it.optInt("accountID")].orEmpty() }
            .filter { it.isNotEmpty() }.distinct().filter { it !in now }
        if (now.isEmpty() && before.isEmpty()) null else Watchers(now, before)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /**
     * The names people chose for themselves on Plex (their display name / nickname),
     * by server account id. The server only knows account usernames; the display
     * names come from plex.tv. The server owner's own account is id 1 on the server.
     */
    private suspend fun accountDisplayNames(): Map<Int, String> {
        val names = HashMap<Int, String>()
        container("/accounts").optJSONArray("Account").mapObjects { names[it.optInt("id")] = it.str("name") }
        fun display(o: JSONObject) = o.str("friendlyName").ifEmpty { o.str("title") }.ifEmpty { o.str("username") }
        try {
            val friends = JSONArray(fetch(request("https://plex.tv/api/v2/friends", prefs.accountToken).build()))
            friends.mapObjects { f -> display(f).takeIf { it.isNotEmpty() }?.let { names[f.optInt("id")] = it } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // keep the usernames
        }
        try {
            val me = JSONObject(fetch(request("https://plex.tv/api/v2/user", prefs.accountToken).build()))
            display(me).takeIf { it.isNotEmpty() }?.let { names[1] = it; names[me.optInt("id")] = it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // keep the username
        }
        return names
    }

    suspend fun search(query: String): List<PlexItem> =
        parseHubs(container("/hubs/search?query=${enc(query)}&limit=30"))
            .flatMap { it.items }
            .filter { it.type == "movie" || it.type == "show" }
            .distinctBy { it.ratingKey }
            // The same film or show in two libraries (4K and HD, say) is one result; the
            // details page offers the other copy. Kept: the first (best match), marked
            // watched if either copy is.
            .groupBy { if (it.guid.isEmpty()) "rk:${it.ratingKey}" else "${it.type}|${it.guid}|${it.editionTitle}" }
            .values.map { copies ->
                val first = copies.first()
                if (copies.size == 1) first
                else first.copy(
                    viewCount = copies.maxOf { it.viewCount },
                    viewedLeafCount = copies.maxOf { it.viewedLeafCount },
                    viewOffset = copies.first().viewOffset.takeIf { it > 0 } ?: copies.maxOf { it.viewOffset },
                )
            }

    suspend fun metadata(ratingKey: String): PlexItem? {
        val o = container("/library/metadata/$ratingKey?includeExtras=1&includeOnDeck=1&includeMarkers=1&includeChapters=1&includeGuids=1")
            .optJSONArray("Metadata")?.optJSONObject(0) ?: return null
        if (keepOffline(ratingKey)) {
            withContext(Dispatchers.IO) {
                runCatching {
                    val dir = offlineDir ?: return@runCatching
                    dir.mkdirs()
                    val tmp = java.io.File(dir, "$ratingKey.json.tmp")
                    tmp.writeText(o.toString())
                    tmp.renameTo(java.io.File(dir, "$ratingKey.json"))
                }
            }
        }
        return parseItem(o)
    }

    /**
     * Where the details of downloaded titles are kept, so a download plays even when the
     * server can't be reached (see [offlineMetadata]). Which titles: [keepOffline].
     */
    var offlineDir: java.io.File? = null
    var keepOffline: (String) -> Boolean = { false }

    /** A downloaded title's details as last fetched from the server, or null. */
    fun offlineMetadata(ratingKey: String): PlexItem? = runCatching {
        val f = java.io.File(offlineDir ?: return null, "$ratingKey.json")
        if (f.exists()) parseItem(JSONObject(f.readText())) else null
    }.getOrNull()

    fun hasOfflineMetadata(ratingKey: String): Boolean =
        offlineDir?.let { java.io.File(it, "$ratingKey.json").exists() } == true

    fun forgetOffline(ratingKey: String) {
        offlineDir?.let { runCatching { java.io.File(it, "$ratingKey.json").delete() } }
    }

    suspend fun children(ratingKey: String): List<PlexItem> =
        parseItems(container("/library/metadata/$ratingKey/children"))

    suspend fun allEpisodes(showKey: String): List<PlexItem> =
        parseItems(container("/library/metadata/$showKey/allLeaves"))

    /** One page of any list path. Returns the items and the total size of the list. */
    suspend fun page(path: String, start: Int, size: Int): Pair<List<PlexItem>, Int> {
        val sep = if ('?' in path) '&' else '?'
        val mc = container("$path${sep}X-Plex-Container-Start=$start&X-Plex-Container-Size=$size")
        val raw = mc.optJSONArray("Metadata")?.length() ?: 0
        return parseItems(mc) to mc.optInt("totalSize", start + raw)
    }

    suspend fun setWatched(ratingKey: String, watched: Boolean) {
        val action = if (watched) "scrobble" else "unscrobble"
        fetch(request("$baseUrl/:/$action?identifier=com.plexapp.plugins.library&key=$ratingKey", token).build())
    }

    // ---------------------------------------------------------------- media urls

    fun image(path: String?, width: Int, height: Int): String? {
        if (path.isNullOrEmpty() || baseUrl.isEmpty()) return null
        return "$baseUrl/photo/:/transcode?width=$width&height=$height&minSize=1&upscale=1" +
            "&url=${enc(path)}&X-Plex-Token=$token"
    }

    /** Direct URL for a media part, sidecar subtitle or extra. */
    fun partUrl(key: String): String {
        val abs = if (key.startsWith("http")) key else baseUrl + key
        return abs + (if ('?' in abs) "&" else "?") + "X-Plex-Token=" + token
    }

    /**
     * Headers for the video player's own requests. The token has to travel as a header:
     * the playlists and segments of a converted stream are relative links, so a token
     * in the first URL's query string would be lost on every request after it.
     */
    fun mediaHeaders(): Map<String, String> = mapOf(
        "X-Plex-Token" to token,
        "X-Plex-Client-Identifier" to prefs.clientId,
        "X-Plex-Product" to "SamFlix",
        "X-Plex-Platform" to "Android",
    )

    /**
     * Query string for a server-converted stream (HLS, H.264 video). The parameter set
     * and the client profile mirror what Plex's own apps and other working clients
     * send: without the "add-transcode-target" clause the server has no format it is
     * allowed to convert to for a generic client, and refuses the request.
     */
    private fun transcodeQuery(
        metadataKey: String, session: String, quality: Quality, subtitles: String, playSession: String, uhd: UhdStream? = null,
    ): String {
        val original = quality.kbps == 0 && uhd == null
        val clauses = ArrayList<String>()
        clauses.add("add-settings(DirectPlayStreamSelection=true)")
        if (uhd != null) {
            // 4K HEVC only: HDR10 kept, or made SDR by the server (see PictureRules).
            clauses.addAll(PictureRules.hevc4kProfile(uhd.look, uhd.kbps))
        } else if (!original) {
            clauses.add(
                "add-limitation(scope=videoCodec&scopeName=*&type=upperBound" +
                    "&name=video.bitrate&value=${quality.kbps}&replace=true)"
            )
        }
        if (uhd == null) clauses.add(
            "add-transcode-target(type=videoProfile&context=streaming&protocol=hls" +
                "&container=mpegts&videoCodec=h264&audioCodec=aac%2Cac3%2Ceac3%2Cmp3)"
        )
        val q = LinkedHashMap<String, String>()
        q["hasMDE"] = "1"
        q["path"] = metadataKey
        q["mediaIndex"] = "0"
        q["partIndex"] = "0"
        q["protocol"] = "hls"
        q["fastSeek"] = "1"
        q["directPlay"] = "0"
        // At Original the server may copy compatible video; a lower quality is always re-encoded.
        q["directStream"] = if (original && prefs.directStream) "1" else "0"
        q["directStreamAudio"] = "1"
        q["subtitleSize"] = "100"
        q["audioBoost"] = "100"
        q["location"] = if (prefs.serverLocal) "lan" else "wan"
        q["addDebugOverlay"] = "0"
        q["autoAdjustQuality"] = "0"
        if (uhd != null) {
            q["videoResolution"] = "3840x2160"
            q["maxVideoBitrate"] = uhd.kbps.toString()
            q["videoQuality"] = "100"
        } else if (!original) {
            q["videoResolution"] = quality.resolution
            q["videoQuality"] = quality.videoQuality.toString()
        }
        q["mediaBufferSize"] = "102400"
        q["session"] = session
        // "none" when the app draws the subtitle itself (text subtitles, so they follow the
        // subtitle settings); "burn" for those it can't (pictures such as PGS).
        q["subtitles"] = subtitles
        q["Accept-Language"] = "en"
        // The playback session: one per title watched, however many times the stream is
        // restarted (a new [session] each time), so the server shows a single session.
        q["X-Plex-Session-Identifier"] = playSession
        q["X-Plex-Client-Profile-Extra"] = clauses.joinToString("+")
        q["X-Plex-Incomplete-Segments"] = "1"
        q["X-Plex-Language"] = "en"
        q["X-Plex-Client-Profile-Name"] = "Generic"
        q["X-Plex-Product"] = "SamFlix"
        q["X-Plex-Version"] = appVersion
        q["X-Plex-Client-Identifier"] = prefs.clientId
        q["X-Plex-Platform"] = "Android"
        q["X-Plex-Device"] = Build.MODEL ?: "Android TV"
        q["X-Plex-Token"] = token
        return q.entries.joinToString("&") { "${it.key}=${encStrict(it.value)}" }
    }

    /**
     * The server's answer to a conversion request: a line for the log, the video codec it will
     * send and what it does with the video ("transcode", "copy", or "ignore": no picture at
     * all, which is how a server that can't encode HEVC answers a request for HEVC only).
     */
    data class Decision(
        val summary: String, val videoCodec: String, val videoDecision: String,
        /** The height of the picture the server will send (0 if not said). */
        val videoHeight: Int = 0,
        /** The bitrate it will send, kbps (0 if not said). */
        val kbps: Int = 0,
    ) {
        override fun toString() = summary
        /** The server is sending less than 4K (e.g. its remote streaming limit made it scale down). */
        val below4k: Boolean get() = videoHeight in 1..1599
        /** The server will send a real 4K HEVC picture (or hasn't said otherwise). */
        val hevcOk: Boolean get() = videoDecision != "ignore" && (videoCodec.isEmpty() || videoCodec == "hevc")
    }

    /** A 4K HEVC stream: its picture (HDR10 or SDR) and video bitrate. */
    data class UhdStream(val look: Look, val kbps: Int)

    /** Percent-encoding the way Plex expects it (no "+" for spaces, "*" escaped). */
    internal fun encStrict(s: String): String = enc(s).replace("+", "%20").replace("*", "%2A")

    /** URL of a server-converted stream. Call [transcodeDecision] with the same arguments first. */
    fun transcodeUrl(
        metadataKey: String, session: String, quality: Quality, subtitles: String = "burn", playSession: String = session, uhd: UhdStream? = null,
    ): String = "$baseUrl/video/:/transcode/universal/start.m3u8?" + transcodeQuery(metadataKey, session, quality, subtitles, playSession, uhd)

    /**
     * Asks the server whether and how it will convert the title. Plex clients make
     * this call before starting the stream. Returns a one-line description of the
     * server's answer for the log; it never throws.
     */
    suspend fun transcodeDecision(
        metadataKey: String, session: String, quality: Quality, subtitles: String = "burn", playSession: String = session, uhd: UhdStream? = null,
    ): Decision = try {
        val url = "$baseUrl/video/:/transcode/universal/decision?" + transcodeQuery(metadataKey, session, quality, subtitles, playSession, uhd)
        val mc = JSONObject(fetch(request(url, token).build())).optJSONObject("MediaContainer") ?: JSONObject()
        // The video the server will send (codec, size, bit depth, colour), to check 4K requests.
        val stream = mc.optJSONArray("Metadata")?.optJSONObject(0)?.optJSONArray("Media")?.optJSONObject(0)
            ?.optJSONArray("Part")?.optJSONObject(0)?.optJSONArray("Stream")?.let { arr ->
                (0 until arr.length()).map { arr.getJSONObject(it) }.firstOrNull { it.optInt("streamType") == 1 }
            }
        Decision(
            "general=${mc.optInt("generalDecisionCode")} ${mc.str("generalDecisionText")}; " +
                "transcode=${mc.optInt("transcodeDecisionCode")} ${mc.str("transcodeDecisionText")}" +
                (stream?.let { v ->
                    "; video=${v.str("decision")} ${v.str("codec")} ${v.optInt("width")}x${v.optInt("height")} " +
                        "bitDepth=${v.optInt("bitDepth")} colorTrc=${v.str("colorTrc")}"
                } ?: ""),
            stream?.str("codec").orEmpty().lowercase(),
            stream?.str("decision").orEmpty().lowercase(),
            stream?.optInt("height") ?: 0,
            mc.optJSONArray("Metadata")?.optJSONObject(0)?.optJSONArray("Media")?.optJSONObject(0)?.optInt("bitrate") ?: 0,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Decision("decision request failed: ${e.message}", "", "")
    }

    suspend fun stopTranscode(session: String) {
        try {
            fetch(request("$baseUrl/video/:/transcode/universal/stop?session=${enc(session)}", token).build())
        } catch (e: Exception) {
            // best effort
        }
    }

    /**
     * Playback progress report; this is what drives Continue Watching and watched state.
     * True when the server got it.
     */
    suspend fun timeline(
        ratingKey: String, state: String, timeMs: Long, durationMs: Long, session: String, localCache: Boolean = false,
    ): Boolean {
        return try {
            val url = "$baseUrl/:/timeline?ratingKey=$ratingKey&key=${enc("/library/metadata/$ratingKey")}" +
                "&state=$state&time=$timeMs&duration=$durationMs&X-Plex-Session-Identifier=${enc(session)}"
            val req = request(url, token).header("X-Plex-Session-Identifier", session)
            if (localCache) {
                // Played from the local cache: still reported, so it shows in Plex and
                // Tautulli, and labelled so it can be told apart from a stream.
                req.header("X-Plex-Device-Name", "${Build.MODEL ?: "Android TV"} (Local Cache)")
                req.header("X-Plex-Product", "SamFlix (Local Cache)")
            }
            fetch(req.build())
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    /** Sets where a title got to (as for one watched elsewhere, e.g. a download played offline). */
    suspend fun setProgress(ratingKey: String, timeMs: Long) {
        fetch(request("$baseUrl/:/progress?key=$ratingKey&identifier=com.plexapp.plugins.library&time=$timeMs&state=stopped", token).build())
    }

    /**
     * Trailer for a title from the server's own extras (Plex Pass trailers or local
     * "-trailer" files). Episodes and seasons use their show's trailer.
     *
     * Local trailers win over online ones, across all copies of the title (a 4K copy in
     * its own library usually has none of its own), in this order: a local trailer on the
     * title, a local one on another copy, an online one on the title, an online one on
     * another copy. Other copies are only looked up when the title has no local trailer.
     */
    suspend fun trailerFor(item: PlexItem): Trailer? {
        val key = when (item.type) {
            "episode" -> item.grandparentRatingKey
            "season" -> item.parentRatingKey
            "movie", "show" -> item.ratingKey
            else -> ""
        }
        if (key.isEmpty()) return null
        trailerCache[key]?.let { (at, t) -> if (System.currentTimeMillis() - at < TRAILER_CACHE_MS) return t }
        val found = try {
            // For episodes and seasons [key] is the show, so look at the show's own metadata.
            val own = if (item.ratingKey == key && item.extras.isNotEmpty()) item else metadata(key)
            var ownTrailers = own?.trailers.orEmpty()
            // The title's metadata can carry a short list of extras; the full list says for
            // sure whether one of its trailers is a local file.
            if (ownTrailers.none { it.isLocalExtra }) {
                val all = extrasOf(key).filter { it.extraType == 1 || it.subtype == "trailer" }
                if (all.isNotEmpty()) ownTrailers = all
            }
            var extra = ownTrailers.firstOrNull { it.isLocalExtra }
            if (extra == null) {
                val full = if (item.ratingKey == key && item.guid.isNotEmpty()) item else own?.takeIf { it.guid.isNotEmpty() } ?: metadata(key)
                val otherTrailers = full?.let { editions(it) }.orEmpty()
                    .filter { it.ratingKey != key }
                    .flatMap { other ->
                        metadata(other.ratingKey)?.trailers.orEmpty().takeIf { t -> t.any { it.isLocalExtra } }
                            ?: extrasOf(other.ratingKey).filter { it.extraType == 1 || it.subtype == "trailer" }
                    }
                extra = otherTrailers.firstOrNull { it.isLocalExtra }
                    ?: ownTrailers.firstOrNull()
                    ?: otherTrailers.firstOrNull()
            }
            val part = extra?.media?.firstOrNull()?.parts?.firstOrNull()?.key
            Log.i("SamFlix", "Trailer for ${item.title}: " + (extra?.let { "${if (it.isLocalExtra) "local" else "online"} \"${it.title}\" (${it.ratingKey}${if (it in ownTrailers) "" else ", from another copy"})" } ?: "none"))
            if (extra == null || part.isNullOrEmpty()) null
            else Trailer(
                directUrl = partUrl(part),
                hlsUrl = transcodeUrl(
                    extra.key.ifEmpty { "/library/metadata/${extra.ratingKey}" },
                    "trailer-" + prefs.clientId, QUALITIES[4], subtitles = "none",
                ),
                aspect = extra.media.firstOrNull()?.aspectRatio ?: 0f,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null // don't cache failures
        }
        if (trailerCache.size > 300) trailerCache.clear()
        trailerCache[key] = System.currentTimeMillis() to found
        return found
    }
}

/** How long a trailer choice is reused before the server is asked again. */
private const val TRAILER_CACHE_MS = 10 * 60 * 1000L
