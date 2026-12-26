package tv.plexflix.app.data

import org.json.JSONArray
import org.json.JSONObject

data class PlexStream(
    val id: String,
    val channels: Int,
    val profile: String,
    val streamType: Int, // 1 video, 2 audio, 3 subtitle
    val codec: String,
    val key: String?, // set for sidecar subtitle files
    val languageTag: String,
    val title: String,
    val extendedTitle: String,
    /** The track's own name in the file, e.g. "Director's commentary" ("" if none). */
    val name: String = "",
    val selected: Boolean,
    val frameRate: Float,
    val doviPresent: Boolean,
    val doviProfile: Int,
    /** Dolby Vision base layer: 1 = HDR10, 2 = SDR, 4 = HLG, 0 = none (profile 5). */
    val doviBlCompat: Int,
    val colorTrc: String,
    val bitDepth: Int,
    val width: Int,
    val height: Int,
    /** Subtitle flags from the file: forced (foreign dialogue only), default, SDH. */
    val forced: Boolean = false,
    val isDefault: Boolean = false,
    val hearingImpaired: Boolean = false,
    /** ISO 639-2 code such as "eng", used when languageTag is missing. */
    val languageCode: String = "",
) {
    /** Two-letter language, from languageTag or languageCode ("" when unknown). */
    val language: String get() = normLanguage(languageTag.ifEmpty { languageCode })
}

/** Reduces "en", "en-US", "eng" or "English" to a two-letter code where possible. */
fun normLanguage(tag: String?): String {
    val t = tag?.trim()?.lowercase().orEmpty()
    if (t.isEmpty() || t == "und" || t == "unknown") return ""
    val base = t.substringBefore('-').substringBefore('_')
    if (base.length == 2) return base
    if (base.length == 3) {
        // ISO 639-2/B codes that differ from the /T codes Java knows.
        val b = mapOf("fre" to "fr", "ger" to "de", "dut" to "nl", "chi" to "zh", "cze" to "cs", "gre" to "el",
            "per" to "fa", "rum" to "ro", "slo" to "sk", "ice" to "is", "mac" to "mk", "may" to "ms", "bur" to "my",
            "arm" to "hy", "geo" to "ka", "alb" to "sq", "baq" to "eu", "wel" to "cy", "tib" to "bo")
        b[base]?.let { return it }
        java.util.Locale.getISOLanguages().firstOrNull { runCatching { java.util.Locale(it).isO3Language }.getOrNull() == base }?.let { return it }
    }
    java.util.Locale.getISOLanguages().firstOrNull { java.util.Locale(it).getDisplayLanguage(java.util.Locale.ENGLISH).equals(base, true) }?.let { return it }
    return base
}

/** [file] is the path on the server; empty for online extras (Plex Pass trailers). */
data class PlexPart(val id: String, val key: String, val size: Long, val streams: List<PlexStream>, val file: String = "")

data class PlexMedia(
    val videoResolution: String,
    val bitrateKbps: Int,
    val videoCodec: String,
    /** Display aspect ratio as analysed by Plex (e.g. 1.78), or 0 when unknown. */
    val aspectRatio: Float,
    val parts: List<PlexPart>,
)

/** Intro or credits span detected by the Plex server. */
data class PlexMarker(val type: String, val startMs: Long, val endMs: Long)

data class PlexItem(
    val ratingKey: String,
    val key: String,
    val type: String,
    val title: String,
    /** e.g. "Director's Cut"; empty for a film with a single edition. */
    val editionTitle: String,
    val guid: String,
    val summary: String,
    val thumb: String?,
    val art: String?,
    val year: Int,
    val duration: Long,
    val viewOffset: Long,
    val viewCount: Int,
    val contentRating: String,
    /** Rotten Tomatoes critic and audience scores in percent, or -1 when the server has none. */
    val rtCritic: Int,
    val rtAudience: Int,
    val markers: List<PlexMarker>,
    /** Chapter start times in ms, from the file's own chapters. */
    val chapters: List<Long>,
    /** Chapter names by start time (ms, 0 for the first), where the file names them. */
    val chapterNames: Map<Long, String> = emptyMap(),
    val grandparentTitle: String,
    /** For a season: its show's name. */
    val parentTitle: String,
    val grandparentRatingKey: String,
    val grandparentThumb: String?,
    val grandparentArt: String?,
    val parentRatingKey: String,
    val parentThumb: String?,
    val parentIndex: Int,
    val index: Int,
    val childCount: Int,
    val leafCount: Int,
    val viewedLeafCount: Int,
    val extraType: Int,
    val subtype: String,
    val genres: List<String>,
    val cast: List<String>,
    val media: List<PlexMedia>,
    val extras: List<PlexItem>,
    val onDeck: PlexItem?,
    /** The library it's in, e.g. "4K TV Shows" ("" when the server doesn't say). */
    val library: String = "",
    /** Outside ids, e.g. "imdb://tt0133093", "tmdb://603". */
    val guids: List<String> = emptyList(),
    /** When it was last watched, as the server records it (ms since 1970; 0: never or unknown). */
    val lastViewedAt: Long = 0,
) {
    val isEpisode get() = type == "episode"
    val posterPath get() = when (type) {
        "episode" -> grandparentThumb ?: parentThumb ?: thumb
        "season" -> thumb ?: parentThumb
        else -> thumb
    }
    val backdropPath get() = art ?: grandparentArt
    val displayTitle get() = when {
        isEpisode && grandparentTitle.isNotEmpty() -> grandparentTitle
        // A season (e.g. a whole season added at once) is named by its show.
        type == "season" && parentTitle.isNotEmpty() -> parentTitle
        else -> title
    }
    val episodeLabel get() = if (isEpisode) "S$parentIndex:E$index" else ""
    val watched get() = if (type == "show" || type == "season") leafCount > 0 && viewedLeafCount >= leafCount else viewCount > 0
    val progress get() = if (duration > 0 && viewOffset > 0) (viewOffset.toFloat() / duration).coerceIn(0f, 1f) else 0f
    /** This title's trailer extras, local files and online (Plex Pass) ones alike. */
    val trailers get() = extras.filter { it.extraType == 1 || it.subtype == "trailer" }
    /** The trailer to show for this title alone: a local file first, else an online one. */
    val trailer get() = trailers.firstOrNull { it.isLocalExtra } ?: trailers.firstOrNull()
    /**
     * An extra stored as a file on the server, rather than streamed from Plex online.
     * The server doesn't always list a file path for extras inside a title's metadata, so
     * this also goes by where the video is served from: local files come from the server's
     * own /library/parts/, online trailers from Plex's video service (guid "iva://").
     */
    val isLocalExtra: Boolean
        get() {
            if (guid.startsWith("iva://")) return false
            if (guid.startsWith("local://") || guid.startsWith("file://")) return true
            return media.any { md -> md.parts.any { it.file.isNotEmpty() || it.key.startsWith("/library/parts/") } }
        }

    /** Rotten Tomatoes, both scores labelled: "🍅 Critics 92%   🍿 Audience 85%" (either may be missing). */
    val ratingsLine: String
        get() = listOfNotNull(
            if (rtCritic >= 0) "🍅 Critics $rtCritic%" else null,
            if (rtAudience >= 0) "🍿 Audience $rtAudience%" else null,
        ).joinToString("   ")

    val metaLine: String
        get() = listOf(infoLine, ratingsLine).filter { it.isNotEmpty() }.joinToString("   ·   ")

    /** Year, rating, seasons/runtime and so on, without the scores. */
    val infoLine: String
        get() {
            val bits = ArrayList<String>()
            if (isEpisode) bits.add("$episodeLabel  $title")
            if (type == "season") {
                bits.add(title)
                if (leafCount > 0) bits.add(if (leafCount == 1) "1 episode" else "$leafCount episodes")
            }
            if (editionTitle.isNotEmpty()) bits.add(editionTitle)
            if (year > 0 && !isEpisode) bits.add(year.toString())
            if (contentRating.isNotEmpty()) bits.add(contentRating)
            if (type == "show" && childCount > 0) bits.add(if (childCount == 1) "1 Season" else "$childCount Seasons")
            if (duration > 0 && type != "show") bits.add(formatRuntime(duration))
            return bits.joinToString("   ·   ")
        }
}

data class Hub(
    val id: String,
    val title: String,
    val key: String,
    val more: Boolean,
    val items: List<PlexItem>,
    /** When set, the row starts with a tile that opens this complete A-Z list. */
    val allLabel: String = "",
    val allPath: String = "",
) {
    val isOnDeck get() = id.contains("ondeck", true) || title.contains("on deck", true)
    val isContinue get() = id.contains("continue", true) || isOnDeck
}

data class Section(val id: String, val title: String, val type: String)
data class PlexConnection(val uri: String, val local: Boolean, val relay: Boolean)
data class PlexServer(val name: String, val id: String, val accessToken: String, val connections: List<PlexConnection>)
data class Pin(val id: Long, val code: String)
data class Trailer(val directUrl: String, val hlsUrl: String, val aspect: Float)

/** Who is watching a title right now and who has watched it (server owner only). */
data class Watchers(val now: List<String>, val before: List<String>) {
    val line: String
        get() {
            val bits = ArrayList<String>()
            if (now.isNotEmpty()) bits.add("Watching now: " + names(now))
            if (before.isNotEmpty()) bits.add("Watched by " + names(before))
            return bits.joinToString("   ·   ")
        }

    private fun names(list: List<String>) =
        list.take(3).joinToString(", ") + if (list.size > 3) " +${list.size - 3}" else ""
}

/**
 * A streaming quality step. kbps 0 means the original file. The resolution and encoder
 * quality pairs follow Plex Web's own quality table.
 */
data class Quality(val label: String, val kbps: Int, val resolution: String, val videoQuality: Int)

val QUALITIES = listOf(
    Quality("Original", 0, "", 0),
    Quality("20 Mbps 1080p", 20000, "1920x1080", 100),
    Quality("12 Mbps 1080p", 12000, "1920x1080", 90),
    Quality("8 Mbps 1080p", 8000, "1920x1080", 60),
    Quality("4 Mbps 720p", 4000, "1280x720", 100),
    Quality("2 Mbps 720p", 2000, "1280x720", 60),
    Quality("1.5 Mbps 480p", 1500, "720x480", 60),
)

val SUPPORTED_TYPES = setOf("movie", "show", "season", "episode", "collection")

/**
 * Format badges for a title's details page, like the Plex app shows: resolution,
 * HDR type, video codec, audio format and channel layout.
 */
fun PlexItem.badges(screen: Screen? = null): List<String> {
    val m = media.firstOrNull() ?: return emptyList()
    val streams = m.parts.firstOrNull()?.streams.orEmpty()
    val video = streams.firstOrNull { it.streamType == 1 }
    val audio = streams.firstOrNull { it.streamType == 2 && it.selected } ?: streams.firstOrNull { it.streamType == 2 }
    val out = ArrayList<String>()
    // Plain words people know from other services, rather than the technical names.
    resolutionBadge(m.videoResolution)?.let(out::add)
    // On a known TV: the picture as it will be shown there (see PictureRules), so the page
    // agrees with the player. Otherwise everything the file carries.
    out.addAll(if (screen != null) PictureRules.shownBadges(FilePicture.of(video, m.videoResolution), screen) else hdrBadges(video))
    when ((video?.codec ?: m.videoCodec).lowercase()) {
        // HEVC files are smaller for the same picture, so they cope better with a slow connection.
        "hevc", "h265", "av1" -> out.add("Optimized")
        "h264", "mpeg4", "mpeg2video", "vc1" -> out.add("Unoptimized")
    }
    if (audio != null) {
        val name = when (audio.codec.lowercase()) {
            "truehd" -> "Dolby TrueHD"
            "eac3" -> "Dolby Digital+"
            "ac3" -> "Dolby Digital"
            "dca", "dts" -> if (audio.profile.contains("ma", true)) "DTS-HD MA" else if (audio.profile.contains("hra", true)) "DTS-HD HRA" else "DTS"
            "aac" -> "AAC"
            "flac" -> "FLAC"
            "" -> ""
            else -> audio.codec.uppercase()
        }
        if (name.isNotEmpty()) out.add(name)
        // Atmos is its own badge, next to the Dolby format it travels in.
        if (audio.isAtmos) out.add("Atmos")
        channelBadge(audio.channels)?.let(out::add)
    }
    return out
}

/** Short badges for the corner of the player when playback starts: 4K/HD, HDR, Atmos, channels. */
fun PlexItem.playerBadges(): List<String> {
    val m = media.firstOrNull() ?: return emptyList()
    val streams = m.parts.firstOrNull()?.streams.orEmpty()
    val video = streams.firstOrNull { it.streamType == 1 }
    val audio = streams.firstOrNull { it.streamType == 2 && it.selected } ?: streams.firstOrNull { it.streamType == 2 }
    return listOfNotNull(
        resolutionBadge(m.videoResolution),
        if (audio?.isAtmos == true) "Atmos" else null,
        audio?.channels?.let(::channelBadge)?.takeIf { it != "Stereo" && it != "Mono" },
    )
}

val PlexStream.isAtmos: Boolean
    get() = title.contains("atmos", true) || extendedTitle.contains("atmos", true) || profile.contains("joc", true)

private fun resolutionBadge(resolution: String): String? = when (resolution.lowercase()) {
    "4k", "2160" -> "4K"
    "1080", "720" -> "HD"
    "576", "480", "sd" -> "SD"
    else -> null
}

/**
 * HDR formats in the file. A Dolby Vision file that also carries an HDR10 picture (most
 * 4K releases) gets both badges, because a TV without Dolby Vision shows the HDR10 one.
 */
fun hdrBadges(video: PlexStream?): List<String> {
    if (video == null) return emptyList()
    val out = ArrayList<String>()
    if (video.doviPresent) out.add("Dolby Vision")
    when {
        video.colorTrc == "smpte2084" || video.doviProfile == 7 || video.doviBlCompat == 1 -> out.add("HDR10")
        video.colorTrc == "arib-std-b67" || video.doviBlCompat == 4 -> out.add("HLG")
    }
    return out
}


private fun channelBadge(channels: Int): String? = when (channels) {
    8 -> "7.1"
    6 -> "5.1"
    2 -> "Stereo"
    1 -> "Mono"
    else -> null
}

fun formatRuntime(ms: Long): String {
    val mins = (ms / 60000).toInt()
    // Short extras and clips: seconds rather than "0m".
    if (mins == 0 && ms > 0) return "${(ms / 1000).coerceAtLeast(1)}s"
    return if (mins >= 60) "${mins / 60}h ${mins % 60}m" else "${mins}m"
}

// ---- JSON helpers (Plex is loose about types, so everything goes through these) ----

fun JSONObject.str(k: String): String = if (isNull(k)) "" else optString(k, "")
fun JSONObject.strOrNull(k: String): String? = str(k).ifEmpty { null }
fun JSONObject.bool(k: String): Boolean {
    val v = opt(k)
    return v == true || v == 1 || v == "1" || v == "true"
}

inline fun <T> JSONArray?.mapObjects(f: (JSONObject) -> T): List<T> {
    if (this == null) return emptyList()
    val out = ArrayList<T>(length())
    for (i in 0 until length()) optJSONObject(i)?.let { out.add(f(it)) }
    return out
}

fun parseStream(o: JSONObject) = PlexStream(
    id = o.str("id"),
    channels = o.optInt("channels"),
    profile = o.str("profile"),
    streamType = o.optInt("streamType"),
    codec = o.str("codec"),
    key = o.strOrNull("key"),
    languageTag = o.str("languageTag"),
    title = o.str("displayTitle").ifEmpty { o.str("title") },
    extendedTitle = o.str("extendedDisplayTitle"),
    name = o.str("title").takeIf { o.has("displayTitle") }.orEmpty(),
    selected = o.bool("selected"),
    frameRate = o.optDouble("frameRate", 0.0).toFloat(),
    doviPresent = o.bool("DOVIPresent"),
    doviProfile = o.optInt("DOVIProfile", -1),
    doviBlCompat = o.optInt("DOVIBLCompatID", -1),
    colorTrc = o.str("colorTrc"),
    bitDepth = o.optInt("bitDepth"),
    width = o.optInt("width"),
    height = o.optInt("height"),
    forced = o.bool("forced"),
    isDefault = o.bool("default"),
    hearingImpaired = o.bool("hearingImpaired"),
    languageCode = o.str("languageCode"),
)

/**
 * Rotten Tomatoes score (0-100) from Plex metadata, ignoring IMDb/TMDB ratings.
 * Full metadata lists every source under "Rating"; list views only carry the
 * library's primary rating, identified by its image scheme.
 */
private fun rottenTomatoes(o: JSONObject, type: String, valueKey: String, imageKey: String): Int {
    val all = o.optJSONArray("Rating")
    if (all != null) {
        for (i in 0 until all.length()) {
            val r = all.optJSONObject(i) ?: continue
            if (r.str("image").startsWith("rottentomatoes") && r.str("type") == type) {
                val v = r.optDouble("value", -1.0)
                if (v >= 0) return Math.round(v * 10).toInt()
            }
        }
    }
    if (o.str(imageKey).startsWith("rottentomatoes")) {
        val v = o.optDouble(valueKey, -1.0)
        if (v >= 0) return Math.round(v * 10).toInt()
    }
    return -1
}

fun parseItem(o: JSONObject): PlexItem {
    val deck = o.optJSONObject("OnDeck")?.opt("Metadata")
    val deckObj = when (deck) {
        is JSONArray -> deck.optJSONObject(0)
        is JSONObject -> deck
        else -> null
    }
    return PlexItem(
        ratingKey = o.str("ratingKey"),
        key = o.str("key"),
        type = o.str("type"),
        title = o.str("title"),
        editionTitle = o.str("editionTitle"),
        guid = o.str("guid"),
        summary = o.str("summary"),
        thumb = o.strOrNull("thumb"),
        art = o.strOrNull("art"),
        year = o.optInt("year"),
        duration = o.optLong("duration"),
        viewOffset = o.optLong("viewOffset"),
        viewCount = o.optInt("viewCount"),
        contentRating = o.str("contentRating"),
        rtCritic = rottenTomatoes(o, "critic", "rating", "ratingImage"),
        rtAudience = rottenTomatoes(o, "audience", "audienceRating", "audienceRatingImage"),
        chapters = o.optJSONArray("Chapter").mapObjects { it.optLong("startTimeOffset") }.filter { it > 0 }.sorted(),
        chapterNames = o.optJSONArray("Chapter").mapObjects { it.optLong("startTimeOffset") to it.str("tag") }
            .filter { it.second.isNotBlank() }.toMap(),
        // The server's intro/credits markers (Plex Pass detects them); without them, the file's
        // own chapters where they're named that way ("Intro", "Opening", "End Credits"...).
        markers = o.optJSONArray("Marker").mapObjects {
            PlexMarker(it.str("type"), it.optLong("startTimeOffset"), it.optLong("endTimeOffset"))
        }.filter { it.type == "intro" || it.type == "credits" }.ifEmpty {
            chapterMarkers(
                o.optJSONArray("Chapter").mapObjects { Triple(it.optLong("startTimeOffset"), it.optLong("endTimeOffset"), it.str("tag")) },
                o.optLong("duration"),
            )
        },
        grandparentTitle = o.str("grandparentTitle"),
        parentTitle = o.str("parentTitle"),
        grandparentRatingKey = o.str("grandparentRatingKey"),
        grandparentThumb = o.strOrNull("grandparentThumb"),
        grandparentArt = o.strOrNull("grandparentArt"),
        parentRatingKey = o.str("parentRatingKey"),
        parentThumb = o.strOrNull("parentThumb"),
        parentIndex = o.optInt("parentIndex"),
        index = o.optInt("index"),
        childCount = o.optInt("childCount"),
        leafCount = o.optInt("leafCount"),
        viewedLeafCount = o.optInt("viewedLeafCount"),
        extraType = o.optInt("extraType"),
        subtype = o.str("subtype"),
        genres = o.optJSONArray("Genre").mapObjects { it.str("tag") },
        cast = o.optJSONArray("Role").mapObjects { it.str("tag") }.filter { it.isNotEmpty() },
        media = o.optJSONArray("Media").mapObjects { m ->
            PlexMedia(
                videoResolution = m.str("videoResolution"),
                bitrateKbps = m.optInt("bitrate"),
                videoCodec = m.str("videoCodec"),
                aspectRatio = m.optDouble("aspectRatio", 0.0).toFloat().let { if (it.isNaN()) 0f else it },
                parts = m.optJSONArray("Part").mapObjects { p ->
                    PlexPart(p.str("id"), p.str("key"), p.optLong("size"), p.optJSONArray("Stream").mapObjects(::parseStream), p.str("file"))
                },
            )
        },
        extras = o.optJSONObject("Extras")?.optJSONArray("Metadata").mapObjects(::parseItem),
        onDeck = deckObj?.let(::parseItem),
        library = o.str("librarySectionTitle"),
        guids = o.optJSONArray("Guid").mapObjects { it.str("id") }.filter { it.isNotEmpty() },
        lastViewedAt = o.optLong("lastViewedAt") * 1000,
    )
}

fun parseItems(container: JSONObject): List<PlexItem> =
    container.optJSONArray("Metadata").mapObjects(::parseItem).filter { it.type in SUPPORTED_TYPES }

/**
 * House rules for rows: drop the auto-generated genre and "with <actor>" rows (and
 * "Recently Released" on library tabs), then order what is left as Continue Watching,
 * Recently Added, Popular, Trending, Recommended, and everything else (seasonal and
 * other pinned collections) in the server's own order.
 */
fun arrangeHubs(hubs: List<Hub>, library: Boolean): List<Hub> {
    fun unwanted(h: Hub): Boolean {
        val id = h.id.lowercase()
        val title = h.title.lowercase()
        return ".genre" in id || "by.actor" in id || "by.director" in id ||
            title.startsWith("top movies with") || title.startsWith("more with") || title.startsWith("more by") ||
            (library && ("recentlyreleased" in id || title.startsWith("recently released"))) ||
            // Home screen: no "Popular in your library" row.
            (!library && (title.startsWith("popular in") || "home.popular" in id))
    }
    fun rank(h: Hub): Int {
        val id = h.id.lowercase()
        val title = h.title.lowercase()
        return when {
            "continue" in id -> 0
            h.isOnDeck -> 1
            "recentlyadded" in id || title.startsWith("recently added") -> 2
            "popular" in title -> 3
            "trending" in title -> 4
            "recommend" in title -> 5
            else -> 6
        }
    }
    return hubs.filterNot(::unwanted).sortedBy(::rank) // stable: ties keep the server's order
}

fun parseHubs(container: JSONObject): List<Hub> =
    container.optJSONArray("Hub").mapObjects { h ->
        Hub(
            id = h.str("hubIdentifier").ifEmpty { h.str("title") },
            title = h.str("title"),
            key = h.str("key"),
            more = h.bool("more"),
            items = parseItems(h),
        )
    }.filter { it.items.isNotEmpty() }

/**
 * How a track is listed in the Audio and Subtitles menus: Plex's description, plus the
 * track's own name when that adds something, so a commentary track doesn't look like a
 * second copy of the film's audio. E.g. "English (AC3 Stereo)  ·  Director's commentary".
 */
fun trackLabel(s: PlexStream): String {
    val base = s.title.ifEmpty { s.extendedTitle }.ifEmpty { if (s.streamType == 3) "Subtitle" else "Track" }
    val parts = mutableListOf(base)
    if (s.name.isNotBlank() && !base.contains(s.name, ignoreCase = true)) parts += s.name.trim()
    if (s.streamType == 3) {
        if (s.forced && parts.none { it.contains("forced", true) }) parts += "Forced"
        if (s.hearingImpaired && parts.none { it.contains("SDH", true) || it.contains("hearing", true) }) parts += "SDH"
    }
    return parts.joinToString("  ·  ")
}

/** "Chapter 3", or "Chapter 3  ·  The Heist" when the file names it. */
fun chapterLabel(index: Int, name: String?): String {
    val n = name?.trim().orEmpty()
    val generic = n.isEmpty() || Regex("^(chapter|ch\\.?)\\s*0*${index + 1}$", RegexOption.IGNORE_CASE).matches(n)
    return if (generic) "Chapter ${index + 1}" else "Chapter ${index + 1}  ·  $n"
}


private val INTRO_CHAPTER = Regex("""^(intro|introduction|opening|opening credits|opening titles|title sequence|op|cold open intro|theme)( \d+)?$""", RegexOption.IGNORE_CASE)
private val CREDITS_CHAPTER = Regex("""^(credits|end credits|ending|ending credits|closing credits|outro|ed|end titles)( \d+)?$""", RegexOption.IGNORE_CASE)

/**
 * Intro and credits markers from a file's named chapters (start ms, end ms or 0, name), for
 * servers without Plex Pass, which don't detect them. Only chapters whose name says so count.
 */
fun chapterMarkers(chapters: List<Triple<Long, Long, String>>, durationMs: Long): List<PlexMarker> {
    val sorted = chapters.sortedBy { it.first }
    return sorted.mapIndexedNotNull { i, (start, end, name) ->
        val type = when {
            INTRO_CHAPTER.matches(name.trim()) -> "intro"
            CREDITS_CHAPTER.matches(name.trim()) -> "credits"
            else -> return@mapIndexedNotNull null
        }
        val stop = end.takeIf { it > start } ?: sorted.getOrNull(i + 1)?.first ?: durationMs
        if (stop - start < 5_000) null else PlexMarker(type, start, stop)
    }
}
