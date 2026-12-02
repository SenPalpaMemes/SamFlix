package tv.plexflix.app.data

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import tv.plexflix.app.BuildConfig
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * Subtitles from OpenSubtitles.org, read straight off its website the way
 * bipuldey19/Opensubtitles-Unofficial-API does (no account or API key), for the app to
 * draw itself when the subtitle style needs it (OpenDyslexic or a colour-blindness
 * option). Searched by the file's OpenSubtitles hash first (exactly in time with this
 * copy), then the title's IMDb id, then its name. Downloads are kept on the device.
 */
class OpenSubtitles(private val plex: Plex, private val cacheDir: File) {
    /** The subtitle's text, or why there isn't one. */
    data class Result(val text: String?, val problem: String? = null, val name: String = "")

    private class Problem(message: String) : IOException(message)

    private class Row(val id: String, val release: String, val downloads: Int, val hearingImpaired: Boolean, val foreignOnly: Boolean, val byHash: Boolean)

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    /**
     * Subtitles for [item] in [language] (a Plex language code or tag): forced ones
     * (foreign dialogue only) if [forced], else full ones; [sdh] prefers ones for the hard
     * of hearing.
     */
    suspend fun fetch(item: PlexItem, part: PlexPart?, language: String, forced: Boolean, sdh: Boolean): Result =
        withContext(Dispatchers.IO) {
            val lang = siteLanguage(language)
            val kind = if (forced) "forced" else if (sdh) "sdh" else "full"
            val cached = File(cacheDir, "${item.ratingKey}-$lang-$kind.srt")
            if (cached.length() > 0) return@withContext Result(cached.readText(), name = "saved copy")
            try {
                val rows = search(item, part, lang)
                val wanted = rows.filter { it.foreignOnly == forced }
                if (wanted.isEmpty()) {
                    return@withContext Result(null, "OpenSubtitles has no ${if (forced) "forced " else ""}${languageName(lang)} subtitles for this.")
                }
                val best = wanted.sortedWith(
                    compareByDescending<Row> { it.byHash }
                        .thenBy { if (it.hearingImpaired == sdh) 0 else 1 }
                        .thenByDescending { it.downloads }
                ).first()
                Log.i("SamFlix", "OpenSubtitles: ${wanted.size} found; using \"${best.release}\"" + (if (best.byHash) " (matches this file exactly)" else ""))
                val text = download(best.id)
                cacheDir.mkdirs()
                cached.writeText(text)
                Result(text, name = best.release)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Problem) {
                Result(null, e.message)
            } catch (e: Exception) {
                Log.w("SamFlix", "OpenSubtitles: $e")
                Result(null, "Couldn't reach OpenSubtitles.")
            }
        }

    /** Every subtitle found, trying the file's hash, then the IMDb id, then the name. */
    private suspend fun search(item: PlexItem, part: PlexPart?, lang: String): List<Row> {
        val base = "${BuildConfig.OPENSUBTITLES_BASE}/en/search/sublanguageid-$lang"
        part?.let { p ->
            hash(p)?.let { h ->
                val found = rows("$base/moviebytesize-${p.size}/moviehash-$h", byHash = true)
                if (found.isNotEmpty()) return found
            }
        }
        fun imdb(guids: List<String>) = guids.firstOrNull { it.startsWith("imdb://") }?.substringAfter("tt")?.trimStart('0')
        imdb(item.guids)?.let { id ->
            val found = rows("$base/imdbid-$id", byHash = false)
            if (found.isNotEmpty()) return found
        }
        return if (item.isEpisode) {
            val show = plex.metadata(item.grandparentRatingKey)
            val season = "season-${item.parentIndex}/episode-${item.index}"
            imdb(show?.guids.orEmpty())?.let { id ->
                rows("$base/imdbid-$id/$season", byHash = false).takeIf { it.isNotEmpty() }
            } ?: rows("$base/searchonlytvseries-on/moviename-${enc(item.grandparentTitle)}/$season", byHash = false)
        } else {
            rows("$base/searchonlymovies-on/moviename-${enc(item.title + if (item.year > 0) " ${item.year}" else "")}", byHash = false)
        }
    }

    /**
     * The subtitles listed at [url]. A page that lists titles rather than subtitles (a name
     * search, or an id shared by several) is followed to its first title.
     */
    private fun rows(url: String, byHash: Boolean, depth: Int = 0): List<Row> {
        val doc = page(url)
        val out = doc.select("tr[id^=name]").mapNotNull { tr ->
            val link = tr.selectFirst("a[href*='/subtitleserve/sub/'], a[href*='/download/sub/']") ?: return@mapNotNull null
            val id = Regex("/sub/(\\d+)").find(link.attr("href"))?.groupValues?.get(1) ?: return@mapNotNull null
            val html = tr.html().lowercase()
            Row(
                id = id,
                release = tr.selectFirst("td")?.text()?.replace(Regex("\\s+"), " ")?.trim().orEmpty(),
                downloads = Regex("(\\d+)x").find(link.text())?.groupValues?.get(1)?.toIntOrNull() ?: 0,
                hearingImpaired = "hearing impaired" in html || "hearing_impaired" in html,
                foreignOnly = "foreign parts" in html || "foreign_parts" in html || "foreignonly" in html,
                byHash = byHash,
            )
        }
        if (out.isNotEmpty() || depth > 0) return out
        // A list of titles: take the first (closest match) and list its subtitles.
        val title = doc.selectFirst("tr[id^=name] a[href*='/idmovie-'], a.bnone[href*='/idmovie-']")?.absUrl("href")
            ?.takeIf { it.isNotEmpty() } ?: return emptyList()
        return rows(title, byHash, depth + 1)
    }

    private fun page(url: String): Document {
        val req = Request.Builder().url(url).header("User-Agent", BROWSER).header("Accept-Language", "en").build()
        http.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (res.code == 429) throw Problem("OpenSubtitles is busy. Try again in a little while.")
            if (!res.isSuccessful && res.code != 404) throw IOException("OpenSubtitles ${res.code}")
            if ("captcha" in body.lowercase() && "subtitleserve" !in body) {
                throw Problem("OpenSubtitles wants to check this isn't a robot. Try again later.")
            }
            return Jsoup.parse(body, res.request.url.toString())
        }
    }

    /** Downloads subtitle [id]: a ZIP holding the subtitle file. */
    private fun download(id: String): String {
        val req = Request.Builder().url("${BuildConfig.OPENSUBTITLES_DOWNLOAD}/en/download/sub/$id")
            .header("User-Agent", BROWSER)
            .header("Referer", "${BuildConfig.OPENSUBTITLES_BASE}/")
            .build()
        val bytes = http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IOException("download ${res.code}")
            res.body?.bytes() ?: throw IOException("empty download")
        }
        if (bytes.size < 4 || bytes[0] != 'P'.code.toByte() || bytes[1] != 'K'.code.toByte()) {
            val text = String(bytes, Charsets.UTF_8).lowercase()
            throw Problem(
                if ("captcha" in text || "limit" in text) "OpenSubtitles' download limit for today has been reached. Try again tomorrow."
                else "OpenSubtitles didn't send a subtitle file."
            )
        }
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var best: ByteArray? = null
            while (true) {
                val e = zip.nextEntry ?: break
                val name = e.name.lowercase()
                if (name.endsWith(".srt") || name.endsWith(".vtt") || name.endsWith(".ass") || name.endsWith(".ssa")) {
                    val data = zip.readBytes()
                    if (best == null || name.endsWith(".srt")) best = data
                }
            }
            return decode(best ?: throw Problem("The OpenSubtitles download had no subtitle file in it."))
        }
    }

    /** Subtitle files come in many encodings: UTF-8 if it is valid, else Windows-1252. */
    private fun decode(bytes: ByteArray): String = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
    } catch (e: CharacterCodingException) {
        String(bytes, Charset.forName("windows-1252"))
    }

    /**
     * The OpenSubtitles hash of a file on the server: its size plus the 64-bit little-endian
     * sums of its first and last 64 KB (fetched as two small ranges, not the whole file).
     */
    private fun hash(part: PlexPart): String? {
        val size = part.size
        if (size < CHUNK * 2 || part.key.isEmpty()) return null
        return try {
            var sum = size
            for (start in listOf(0L, size - CHUNK)) {
                val req = Request.Builder().url(plex.partUrl(part.key)).header("Range", "bytes=$start-${start + CHUNK - 1}").build()
                val bytes = plex.http.newCall(req).execute().use { res ->
                    if (res.code != 206) return null
                    res.body?.bytes() ?: return null
                }
                if (bytes.size != CHUNK.toInt()) return null
                val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                while (buf.hasRemaining()) sum += buf.long
            }
            "%016x".format(sum)
        } catch (e: Exception) {
            null
        }
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    companion object {
        private const val CHUNK = 65_536L
        private const val BROWSER =
            "Mozilla/5.0 (Linux; Android 11; SamFlix) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"

        /** The site's language codes: three-letter (ISO 639-2/B), e.g. eng, fre, ger; pob for Brazilian Portuguese. */
        fun siteLanguage(tag: String): String {
            val t = tag.lowercase()
            if (t == "pt-br" || t == "pob") return "pob"
            val two = normLanguage(t).ifEmpty { "en" }
            val three = try {
                java.util.Locale(two).isO3Language
            } catch (e: Exception) {
                "eng"
            }
            return B_CODES[three] ?: three.ifEmpty { "eng" }
        }

        /** Where ISO 639-2 has a separate "bibliographic" code, the site uses it. */
        private val B_CODES = mapOf(
            "fra" to "fre", "deu" to "ger", "zho" to "chi", "ces" to "cze", "nld" to "dut", "ell" to "gre",
            "fas" to "per", "hye" to "arm", "kat" to "geo", "isl" to "ice", "mkd" to "mac", "msa" to "may",
            "mya" to "bur", "ron" to "rum", "slk" to "slo", "sqi" to "alb", "eus" to "baq", "cym" to "wel", "bod" to "tib",
        )

        private fun languageName(code: String): String =
            java.util.Locale.forLanguageTag(code).getDisplayLanguage(java.util.Locale.ENGLISH).ifEmpty { code }
    }
}
