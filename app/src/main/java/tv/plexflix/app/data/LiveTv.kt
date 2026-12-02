package tv.plexflix.app.data

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Live TV from the server's tuner (e.g. an HDHomeRun), through Plex's Live TV & DVR.
 *
 * - Access: the server lists an EPG provider (protocol "livetv", with a "grid" feature)
 *   in /media/providers and a DVR in /livetv/dvrs for this user. Plex hides both from
 *   users who aren't allowed to use the tuner, so their absence means no Live TV tab.
 * - Channels: /{provider}/lineups/dvr/channels, limited to the DVR's enabled channels.
 * - Guide: the provider's grid, filtered by time.
 * - Watching: POST /livetv/dvrs/{dvr}/channels/{channel}/tune starts a tuner session;
 *   the session is then streamed through the universal transcoder as HLS (copying the
 *   broadcast video and audio where this device can play them). A "stopped" timeline
 *   for the session frees the tuner.
 * - Recordings: /media/subscriptions/scheduled.
 */
data class LiveTvSource(
    val dvrKey: String,
    val provider: String,
    val gridKey: String,
    /** Channel keys turned on in the DVR's settings; null = all. */
    val enabled: Set<String>?,
    /** Tuners across the DVR's devices (an HDHomeRun Duo has 2); null if the server doesn't say. */
    val tuners: Int? = null,
)

data class Channel(
    /** Used to tune: /livetv/dvrs/{dvr}/channels/{key}/tune */
    val key: String,
    /** Every id the guide may use for this channel. */
    val ids: Set<String>,
    val number: String,
    val name: String,
    val thumb: String?,
    val hd: Boolean,
)

data class Program(
    val channelId: String,
    /** Show or film name. */
    val title: String,
    /** Episode name and number, e.g. "S2 E5 · The Long Night" ("" for a film). */
    val episode: String,
    val summary: String,
    val startMs: Long,
    val endMs: Long,
    val thumb: String?,
    val ratingKey: String,
    val guid: String,
    val year: Int,
    val isNew: Boolean,
    /** There's a recording rule for this show (it may or may not cover this airing). */
    val hasRule: Boolean,
) {
    fun airingAt(t: Long) = t in startMs until endMs
}

/** Scheduled recordings, matched to guide entries. */
data class Recordings(
    val keys: Set<String>,
    val recordingNow: Set<String>,
    /** Channels being recorded right now: each holds a tuner (which watching that channel shares). */
    val channelsRecording: Set<String> = emptySet(),
) {
    fun scheduled(p: Program) = keysOf(p).any { it in keys }
    fun recording(p: Program) = keysOf(p).any { it in recordingNow }
    fun recording(c: Channel) = c.ids.any { it in channelsRecording }

    companion object {
        val NONE = Recordings(emptySet(), emptySet())
        fun keysOf(p: Program): List<String> = listOfNotNull(
            p.guid.takeIf { it.isNotEmpty() }?.let { "guid:$it@${p.startMs / 1000}" },
            p.ratingKey.takeIf { it.isNotEmpty() }?.let { "rk:$it" },
            "slot:${p.channelId}@${p.startMs / 1000}",
        )
    }
}

/**
 * What the server has captured from the tuner, in epoch seconds: from [startedAt] +
 * [minOffset] to [startedAt] + [maxOffset]. While a show records, it reaches back to
 * the start of the recording, so playback can be rewound that far.
 */
data class Capture(val startedAt: Double, val minOffset: Double, val maxOffset: Double) {
    val seekableStartMs: Long get() = ((startedAt + minOffset) * 1000).toLong()
    val seekableEndMs: Long get() = ((startedAt + maxOffset) * 1000).toLong()
}

/** A tuned channel: the server's live session for it. */
data class Tuned(
    val channel: Channel,
    val sessionPath: String,
    val sessionId: String,
    val ratingKey: String,
    val capture: Capture? = null,
    /** Length of the programme on air when tuned (0 if unknown); reported back in the timeline. */
    val durationMs: Long = 0,
    /** Transcoder session for this tune; reused when rewinding, so the server keeps its capture. */
    val transcodeSession: String = UUID.randomUUID().toString(),
)

class LiveTv(private val plex: Plex, private val prefs: Prefs) {

    /** What the last [discover] found for the current server and user. */
    @Volatile var source: LiveTvSource? = null
        private set

    /** Guide data kept between visits to the tab, so it opens instantly. */
    @Volatile var cachedChannels: List<Channel> = emptyList()
    @Volatile var cachedGuide: Map<String, List<Program>> = emptyMap()
    @Volatile var cachedAt = 0L

    fun reset() {
        source = null
        cachedChannels = emptyList()
        cachedGuide = emptyMap()
        cachedAt = 0L
    }

    /** Finds the server's Live TV, or null if there is none or this user can't use it. */
    suspend fun discover(): LiveTvSource? = try {
        coroutineScope {
            val providers = async { plex.container("/media/providers") }
            val dvrs = async { runCatching { plex.container("/livetv/dvrs") }.getOrNull() }
            val epg = providers.await().optJSONArray("MediaProvider").objects().firstNotNullOfOrNull { p ->
                if (!p.str("protocols").contains("livetv")) return@firstNotNullOfOrNull null
                val grid = p.optJSONArray("Feature").objects().firstOrNull { it.str("type") == "grid" }?.str("key")
                if (grid.isNullOrEmpty()) null else p.str("identifier") to grid
            }
            val dvrContainer = dvrs.await()
            val dvr = dvrContainer?.optJSONArray("Dvr").objects().firstOrNull()
            if (epg == null || dvr == null) {
                Log.i(TAG, "No Live TV for this user (guide ${epg != null}, DVR ${dvr != null})")
                source = null
                return@coroutineScope null
            }
            // Enabled channels: the DVR's channel mapping sits under each of its devices
            // (older servers put it on the DVR or the container).
            val mappings = dvr.optJSONArray("Device").objects().flatMap { it.optJSONArray("ChannelMapping").objects() } +
                dvr.optJSONArray("ChannelMapping").objects() + dvrContainer?.optJSONArray("ChannelMapping").objects()
            val enabled = if (mappings.isEmpty()) null
            else mappings.filter { it.flag("enabled") }.mapNotNull { it.str("channelKey").ifEmpty { null } }.toSet()
            val tuners = dvr.optJSONArray("Device").objects().sumOf { it.optInt("tuners", 0) }.takeIf { it > 0 }
            LiveTvSource(dvr.str("key"), epg.first, epg.second, enabled, tuners).also {
                Log.i(TAG, "Live TV: DVR ${it.dvrKey}, guide ${it.provider}, ${enabled?.size ?: "all"} channels enabled, ${tuners ?: "?"} tuners")
                source = it
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Live TV discovery failed: ${e.message}")
        null
    }

    suspend fun channels(src: LiveTvSource): List<Channel> {
        val mc = plex.container("/${src.provider}/lineups/dvr/channels")
        val list = mc.optJSONArray("Channel").objects().ifEmpty { mc.optJSONArray("Metadata").objects() }
        return list.mapNotNull { o ->
            val key = o.str("key").ifEmpty { o.str("ratingKey") }.ifEmpty { o.str("identifier") }.ifEmpty { o.str("id") }
            if (key.isEmpty()) return@mapNotNull null
            val ids = setOf(key, o.str("identifier"), o.str("id"), o.str("channelIdentifier")).filter { it.isNotEmpty() }.toSet()
            if (src.enabled != null && ids.none { it in src.enabled }) return@mapNotNull null
            Channel(
                key = key,
                ids = ids,
                number = o.str("channelVcn").ifEmpty { o.str("vcn") }.ifEmpty { o.str("number") }.ifEmpty { o.str("channelNumber") },
                name = o.str("title").ifEmpty { o.str("callSign") }.ifEmpty { "Channel" },
                thumb = o.str("thumb").ifEmpty { null },
                hd = o.flag("hd"),
            )
        }.sortedWith(compareBy({ it.number.toDoubleOrNull() ?: Double.MAX_VALUE }, { it.number }, { it.name }))
    }

    /** Programmes airing between [fromMs] and [toMs], by channel id, in time order. */
    suspend fun guide(src: LiveTvSource, fromMs: Long, toMs: Long): Map<String, List<Program>> {
        val sep = if ('?' in src.gridKey) '&' else '?'
        val mc = plex.container("${src.gridKey}${sep}endsAt%3E=${fromMs / 1000}&beginsAt%3C=${toMs / 1000}")
        val items = mc.optJSONArray("Metadata").objects() +
            mc.optJSONArray("Hub").objects().flatMap { it.optJSONArray("Metadata").objects() }
        val programs = ArrayList<Program>()
        for (o in items) {
            val type = o.str("type")
            val episode = o.str("type") == "episode"
            val title = if (episode) o.str("grandparentTitle").ifEmpty { o.str("title") } else o.str("title")
            val number = listOfNotNull(
                o.optInt("parentIndex", 0).takeIf { episode && it > 0 }?.let { "S$it" },
                o.optInt("index", 0).takeIf { episode && it > 0 }?.let { "E$it" },
            ).joinToString(" ")
            val epName = if (episode) o.str("title").takeIf { it != title }.orEmpty() else ""
            val thumb = o.optJSONArray("Image").objects().firstOrNull { it.str("type") == "coverPoster" }?.str("url")
                ?: o.str("grandparentThumb").ifEmpty { o.str("thumb") }.ifEmpty { null }
            val airings = o.optJSONArray("Media").objects().ifEmpty { listOf(o) }
            for (m in airings) {
                val start = m.optLong("beginsAt", o.optLong("beginsAt")) * 1000
                val end = m.optLong("endsAt", o.optLong("endsAt")) * 1000
                val channel = m.str("channelIdentifier").ifEmpty { o.str("channelIdentifier") }
                if (start <= 0 || end <= start || channel.isEmpty()) continue
                programs += Program(
                    channelId = channel,
                    title = title.ifEmpty { "Untitled" },
                    episode = listOf(number, epName).filter { it.isNotEmpty() }.joinToString("  ·  "),
                    summary = o.str("summary"),
                    startMs = start, endMs = end,
                    thumb = thumb,
                    ratingKey = o.str("ratingKey"),
                    guid = o.str("guid"),
                    year = if (type == "movie") o.optInt("year") else 0,
                    isNew = m.flag("premiere") || o.flag("premiere"),
                    hasRule = o.str("grandparentSubscriptionID").isNotEmpty() || o.str("subscriptionID").isNotEmpty(),
                )
            }
        }
        // One list per channel id, sorted, without overlapping duplicates.
        return programs.groupBy { it.channelId }.mapValues { (_, list) ->
            val sorted = list.sortedBy { it.startMs }
            val out = ArrayList<Program>(sorted.size)
            for (p in sorted) if (out.isEmpty() || p.startMs >= out.last().endMs) out += p
            out
        }
    }

    /** Programmes of [channel] from [guide], whichever id the guide used for it. */
    fun programsFor(channel: Channel, guide: Map<String, List<Program>>): List<Program> =
        channel.ids.firstNotNullOfOrNull { guide[it] } ?: emptyList()

    suspend fun recordings(): Recordings = try {
        val ops = plex.container("/media/subscriptions/scheduled").optJSONArray("MediaGrabOperation").objects()
        val keys = HashSet<String>()
        val now = HashSet<String>()
        val channels = HashSet<String>()
        for (op in ops) {
            val status = op.str("status")
            if (status == "error" || status == "cancelled") continue
            val meta = op.optJSONObject("Metadata") ?: op.optJSONArray("Metadata").objects().firstOrNull()
                ?: op.optJSONObject("Video") ?: op.optJSONArray("Video").objects().firstOrNull() ?: continue
            for (m in meta.optJSONArray("Media").objects().ifEmpty { listOf(meta) }) {
                val start = m.optLong("beginsAt", meta.optLong("beginsAt"))
                val channel = m.str("channelIdentifier")
                val k = mutableListOf<String>()
                meta.str("guid").takeIf { it.isNotEmpty() }?.let { k += "guid:$it@$start" }
                meta.str("ratingKey").takeIf { it.isNotEmpty() }?.let { k += "rk:$it" }
                if (channel.isNotEmpty()) k += "slot:$channel@$start"
                keys += k
                if (status == "inprogress" || status == "recording") {
                    now += k
                    if (channel.isNotEmpty()) channels += channel
                }
            }
        }
        Recordings(keys, now, channels)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Scheduled recordings unavailable: ${e.message}")
        Recordings.NONE
    }

    /** Starts a tuner session for [channel]. Throws with Plex's message if it can't. */
    suspend fun tune(src: LiveTvSource, channel: Channel): Tuned {
        val sessionId = UUID.randomUUID().toString()
        val url = "${plex.baseUrl}/livetv/dvrs/${src.dvrKey}/channels/${plex.enc(channel.key)}/tune" +
            "?X-Plex-Session-Identifier=${plex.enc(sessionId)}"
        val req = plex.request(url, plex.token).header("X-Plex-Session-Identifier", sessionId)
            .post(ByteArray(0).toRequestBody("text/plain".toMediaType())).build()
        val mc = JSONObject(plex.fetch(req)).optJSONObject("MediaContainer") ?: JSONObject()
        val status = mc.optInt("status", 0)
        if (status != 0 && status != 200) throw PlexException(mc.str("message").ifEmpty { "Couldn't tune this channel." })
        // MediaSubscription[0].MediaGrabOperation[0].Metadata; each may be a list or an object.
        val meta = mc.anyObjects("MediaSubscription").firstOrNull()
            ?.anyObjects("MediaGrabOperation")?.firstOrNull()
            ?.let { it.anyObjects("Metadata").firstOrNull() ?: it.anyObjects("Video").firstOrNull() }
            ?: mc.anyObjects("Metadata").firstOrNull()
            ?: run {
                Log.w(TAG, "Live TV: tune answered without a session: status=${mc.opt("status")} message=${mc.str("message")} keys=${mc.keys().asSequence().toList()}")
                throw PlexException(mc.str("message").ifEmpty { "The tuner didn't start a session." })
            }
        val path = meta.str("key").ifEmpty { throw PlexException("The tuner didn't start a session.") }
        // The capture buffer may be on the container or inside the metadata.
        val capture = (mc.anyObjects("TranscodeSession").firstOrNull() ?: meta.anyObjects("TranscodeSession").firstOrNull())?.let(::captureOf)
        return Tuned(channel, path, sessionId, meta.str("ratingKey"), capture, durationMs = meta.optLong("duration"))
    }

    private fun captureOf(ts: JSONObject): Capture? {
        if (!ts.has("timeStamp") || !ts.has("maxOffsetAvailable")) return null
        return Capture(ts.optDouble("timeStamp"), ts.optDouble("minOffsetAvailable", 0.0), ts.optDouble("maxOffsetAvailable"))
    }

    /**
     * HLS address for a tuned session. Video and audio are copied where this device can
     * play them. [offsetSeconds] starts that far into the capture (for rewinding).
     */
    fun streamUrl(t: Tuned, mpeg2: Boolean, hevc: Boolean, offsetSeconds: Long? = null): String =
        "${plex.baseUrl}/video/:/transcode/universal/start.m3u8?" + streamQuery(t, mpeg2, hevc) +
            (offsetSeconds?.let { "&offset=$it" } ?: "")

    /** Plex clients ask for a decision before starting a stream; returns a line for the log. */
    suspend fun decision(t: Tuned, mpeg2: Boolean, hevc: Boolean): String = try {
        val url = "${plex.baseUrl}/video/:/transcode/universal/decision?" + streamQuery(t, mpeg2, hevc)
        val mc = JSONObject(plex.fetch(plex.request(url, plex.token).build())).optJSONObject("MediaContainer") ?: JSONObject()
        "general=${mc.optInt("generalDecisionCode")} ${mc.str("generalDecisionText")}; " +
            "transcode=${mc.optInt("transcodeDecisionCode")} ${mc.str("transcodeDecisionText")}"
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        "decision request failed: ${e.message}"
    }

    private fun streamQuery(t: Tuned, mpeg2: Boolean, hevc: Boolean): String {
        val video = listOfNotNull("h264", "hevc".takeIf { hevc }, "mpeg2video".takeIf { mpeg2 }).joinToString("%2C")
        val profile = listOf(
            "add-settings(DirectPlayStreamSelection=true)",
            "add-transcode-target(type=videoProfile&context=streaming&protocol=hls&container=mpegts" +
                "&videoCodec=$video&audioCodec=aac%2Cac3%2Ceac3%2Cmp3)",
        ).joinToString("+")
        val q = LinkedHashMap<String, String>()
        q["hasMDE"] = "1"
        q["path"] = t.sessionPath
        q["mediaIndex"] = "0"
        q["partIndex"] = "0"
        q["protocol"] = "hls"
        q["fastSeek"] = "1"
        // A tuner session is only reachable through the transcoder: "direct stream" here
        // means copying the broadcast into HLS segments without re-encoding.
        q["directPlay"] = "0"
        q["directStream"] = "1"
        q["directStreamAudio"] = "1"
        q["subtitleSize"] = "100"
        q["audioBoost"] = "100"
        q["location"] = if (prefs.serverLocal) "lan" else "wan"
        q["addDebugOverlay"] = "0"
        q["autoAdjustQuality"] = "0"
        q["mediaBufferSize"] = "102400"
        q["session"] = t.transcodeSession
        // Broadcast captions travel inside the video; don't let the server burn them in.
        q["subtitles"] = "none"
        q["copyts"] = "0"
        q["Accept-Language"] = "en"
        q["X-Plex-Session-Identifier"] = t.sessionId
        q["X-Plex-Client-Profile-Extra"] = profile
        q["X-Plex-Incomplete-Segments"] = "1"
        q["X-Plex-Client-Profile-Name"] = "Generic"
        q["X-Plex-Product"] = "SamFlix"
        q["X-Plex-Client-Identifier"] = prefs.clientId
        q["X-Plex-Platform"] = "Android"
        q["X-Plex-Token"] = plex.token
        // Encoded the same way as library streams (the commas in the profile end up
        // double-encoded, which is what Plex expects of the profile string).
        return q.entries.joinToString("&") { (k, v) -> "$k=${plex.encStrict(v)}" }
    }

    /**
     * Keeps the tuner session alive; returns the capture so far. Sent every 10 s while
     * watching, with [elapsedMs] the wall-clock time since the stream started (a live
     * player's own position isn't meaningful to the server).
     */
    suspend fun keepAlive(t: Tuned, elapsedMs: Long): Capture? = timeline(t, "playing", elapsedMs)

    /** Frees the tuner. Best effort. */
    suspend fun stop(t: Tuned) = coroutineScope {
        // Both at once: the transcoder stop and the "stopped" timeline each let the
        // server close the tuner session.
        val transcoder = async {
            try {
                plex.fetch(plex.request("${plex.baseUrl}/video/:/transcode/universal/stop?session=${plex.enc(t.transcodeSession)}", plex.token).build())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // best effort
            }
        }
        timeline(t, "stopped", 0)
        transcoder.await()
        Unit
    }

    /**
     * Stops live sessions this device still holds on the server but no longer knows about
     * (a stop lost on the way, or the app closed mid-tune): each holds a tuner until the
     * server gives up on it, minutes later. [keep] are the sessions in use. Returns how
     * many were stopped. Best effort: listing sessions needs the server owner's account.
     */
    suspend fun reclaimOrphans(keep: Set<String>): Int {
        val body = try {
            plex.fetch(plex.request("${plex.baseUrl}/status/sessions", plex.token).build())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return 0
        }
        val mc = runCatching { JSONObject(body).optJSONObject("MediaContainer") }.getOrNull() ?: return 0
        var n = 0
        for (m in mc.anyObjects("Metadata")) {
            val key = m.str("key")
            if (!key.startsWith("/livetv/sessions/") || key in keep) continue
            val player = m.anyObjects("Player").firstOrNull()
            if (player?.str("machineIdentifier") != prefs.clientId) continue
            val sessionId = m.anyObjects("Session").firstOrNull()?.str("id").orEmpty()
            Log.w(TAG, "Live TV: stopping a session left behind: $key")
            // Never DELETE the session itself: a channel that's recording shares it with the
            // recording, which would stop too. A "stopped" timeline only ends this viewer.
            val transcode = m.anyObjects("TranscodeSession").firstOrNull()?.str("key")?.substringAfterLast('/').orEmpty()
            val orphan = Tuned(
                Channel("", emptySet(), "", "", null, false), key, sessionId, m.str("ratingKey"), null,
                transcodeSession = transcode.ifEmpty { UUID.randomUUID().toString() },
            )
            stop(orphan)
            n++
        }
        return n
    }

    private suspend fun timeline(t: Tuned, state: String, positionMs: Long): Capture? {
        // The server ends a session whose time reaches its duration, so the duration is the
        // programme's and, once watching runs past that, kept well ahead of the time.
        val duration = if (t.durationMs > positionMs) t.durationMs else positionMs + 30 * 60_000L
        return try {
            val url = "${plex.baseUrl}/:/timeline?ratingKey=${plex.enc(t.ratingKey.ifEmpty { t.channel.key })}" +
                "&key=${plex.enc(t.sessionPath)}&state=$state&hasMDE=1&time=$positionMs&duration=$duration" +
                "&playbackTime=$positionMs&X-Plex-Session-Identifier=${plex.enc(t.sessionId)}"
            val body = plex.fetch(plex.request(url, plex.token).header("X-Plex-Session-Identifier", t.sessionId).build())
            // The capture is under CaptureBuffer (with the playback session at the top
            // level), or is the lone top-level TranscodeSession.
            val mc = runCatching { JSONObject(body).optJSONObject("MediaContainer") }.getOrNull() ?: return null
            val wrapped = mc.anyObjects("CaptureBuffer").firstOrNull()?.anyObjects("TranscodeSession")?.firstOrNull()
            (wrapped ?: mc.anyObjects("TranscodeSession").firstOrNull())?.let(::captureOf)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Live timeline ($state) failed: ${e.message}")
            null
        }
    }

    companion object {
        const val TAG = "SamFlix"
    }
}

private fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

/** A field that may be a list of objects or a single object. */
private fun JSONObject.anyObjects(name: String): List<JSONObject> =
    optJSONArray(name).objects().ifEmpty { listOfNotNull(optJSONObject(name)) }

/** Plex sends flags as true/false, 1/0 or "1"/"0". */
private fun JSONObject.flag(name: String): Boolean = when (val v = opt(name)) {
    is Boolean -> v
    is Number -> v.toInt() != 0
    is String -> v == "1" || v.equals("true", true)
    else -> false
}
