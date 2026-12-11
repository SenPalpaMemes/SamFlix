package tv.plexflix.app.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import tv.plexflix.app.App
import tv.plexflix.app.player.DeviceVideo

/**
 * One way of downloading a title (or a whole season): the file as stored, another copy
 * on the server (say from an HD library), or a smaller version the server converts.
 * [blocked] says why it can't be chosen on this device; whether it fits is checked
 * against the drive when it's offered.
 */
data class DownloadChoice(
    val title: String,
    val detail: String,
    val bytes: Long,
    /** True when [bytes] is an estimate (the server makes the file). */
    val estimated: Boolean,
    val blocked: String?,
    val plans: List<DownloadPlan>,
)

object DownloadChoices {
    /** Compressed versions: video bitrate (kbps) and picture size. */
    private const val HD_KBPS = 8_000
    private const val UHD_KBPS = 20_000
    private const val AUDIO_KBPS = 640

    /** The ways [item] can be downloaded, best first. */
    suspend fun forItem(app: App, item: PlexItem, device: DeviceVideo): List<DownloadChoice> =
        variants(app, item, device).map { v -> DownloadChoice(v.title, v.detail, v.plan.bytes, v.estimated, v.blocked, listOf(v.plan)) }

    /**
     * The ways a set of episodes can be downloaded, totalled: a way is offered when every
     * episode has it, and blocked if it's blocked for any.
     */
    suspend fun forEpisodes(app: App, episodes: List<PlexItem>, device: DeviceVideo): List<DownloadChoice> = coroutineScope {
        val gate = Semaphore(6)
        val all = episodes.map { ep -> async { gate.withPermit { variants(app, ep, device) } } }.awaitAll()
        if (all.isEmpty() || all.any { it.isEmpty() }) return@coroutineScope emptyList()
        val order = all.first().map { it.title }
        order.mapNotNull { title ->
            val each = all.map { list -> list.firstOrNull { it.title == title } ?: return@mapNotNull null }
            val n = each.size
            DownloadChoice(
                title = title,
                detail = (listOf(if (n == 1) "1 episode" else "$n episodes") + each.first().detail.split(" · ").filter { !it.endsWith("Mbps") })
                    .filter { it.isNotEmpty() }.joinToString(" · "),
                bytes = each.sumOf { it.plan.bytes },
                estimated = each.any { it.estimated },
                blocked = each.firstNotNullOfOrNull { it.blocked },
                plans = each.map { it.plan },
            )
        }
    }

    private class Variant(
        val title: String, val detail: String, val plan: DownloadPlan, val estimated: Boolean, val blocked: String?,
        val video: PlexStream? = null,
    )

    private suspend fun variants(app: App, pressed: PlexItem, device: DeviceVideo): List<Variant> {
        val item = if (pressed.media.any { m -> m.parts.any { it.size > 0 } }) pressed else app.plex.metadata(pressed.ratingKey) ?: return emptyList()
        val out = ArrayList<Variant>()

        // The file(s) as stored.
        item.media.forEachIndexed { i, m ->
            val title = when {
                i == 0 -> "${resolutionName(m)} original"
                else -> "${resolutionName(m)} copy"
            }
            original(item, m, i, item, title, device)?.let { v -> if (out.none { it.title == v.title }) out += v }
        }

        // The same title in another library (a 4K library and an HD one, say).
        val copies = app.plex.editions(item).filter { it.ratingKey != item.ratingKey && it.editionTitle == item.editionTitle }
        for (c in copies) {
            val full = if (c.media.any { m -> m.parts.any { it.size > 0 } }) c else app.plex.metadata(c.ratingKey) ?: continue
            val m = full.media.firstOrNull() ?: continue
            if (m.videoResolution.equals("4k", true) && out.any { it.plan.fourK }) continue
            val title = if (m.videoResolution.equals("4k", true)) "4K version" else "HD version"
            original(item, m, 0, full, title, device)?.let { v -> if (out.none { it.title == v.title }) out += v }
        }

        // Smaller versions the server converts. The lightest source is converted: an HD
        // copy rather than the 4K file, when there is one.
        val seconds = item.duration / 1000
        if (seconds > 0) {
            val sources = out.filter { it.blocked == null || it.plan.fourK }
            val fourKSource = out.firstOrNull { it.plan.fourK && it.plan.sourceKey.isNotEmpty() }
            val hdSource = out.filter { !it.plan.fourK }.minByOrNull { it.plan.bytes } ?: sources.firstOrNull()
            val sourceKbps = item.media.maxOfOrNull { it.bitrateKbps } ?: 0
            if (fourKSource != null && sourceKbps > UHD_KBPS * 1.3) {
                // HEVC at 4K: HDR10 kept for an HDR TV, made SDR by the server for one
                // without. Dolby Vision only (Profile 5) can't be compressed correctly: the HD
                // version is the smaller choice for it.
                val picture = FilePicture.of(fourKSource.video, "4k")
                val look = PictureRules.compressedLook(picture, device.screen)
                if (look != null) {
                    val blocked = if (!device.uhd) "This device can't play 4K video." else null
                    out += converted(item, fourKSource.plan, "4K compressed", "3840x2160", UHD_KBPS, seconds, blocked, look)
                }
            }
            // Offered for 4K, or when it would at least halve the size of the smallest copy.
            // Never made from Dolby Vision-only 4K: the server can't convert its picture correctly.
            val dvOnlySource = hdSource?.plan?.fourK == true && FilePicture.of(hdSource?.video, "4k").dolbyVisionOnly
            if (hdSource != null && !dvOnlySource && (hdSource.plan.fourK || (hdSource.plan.bytes > estimate(HD_KBPS, seconds) * 2))) {
                out += converted(item, hdSource.plan, "HD compressed", "1920x1080", HD_KBPS, seconds, null, look = null)
            }
        }
        return out
    }

    /** The file of [source]'s version [index] as it is, downloaded for [item]. */
    private fun original(item: PlexItem, m: PlexMedia, index: Int, source: PlexItem, title: String, device: DeviceVideo): Variant? {
        val part = m.parts.firstOrNull() ?: return null
        val video = part.streams.firstOrNull { it.streamType == 1 }
        val is4k = m.videoResolution.equals("4k", true)
        val bytes = m.parts.sumOf { it.size }
        val blocked = when {
            m.parts.size > 1 -> "This version is split over ${m.parts.size} files, which can't be downloaded yet."
            is4k -> fourKProblem(video, device)
            video != null && !device.canDecode(video, 1080) -> "This device can't play this file's ${video.codec.uppercase()} video."
            else -> null
        }
        val detail = listOfNotNull(
            video?.codec?.uppercase()?.replace("HEVC", "HEVC (H.265)")?.takeIf { it.isNotEmpty() },
            PictureRules.originalPicture(FilePicture.of(video, m.videoResolution)).ifEmpty { null },
            m.bitrateKbps.takeIf { it > 0 }?.let { "%.0f Mbps".format(it / 1000f) },
        ).joinToString(" · ")
        val plan = DownloadPlan(
            item, title, part.key, bytes, sourceKey = "/library/metadata/${source.ratingKey}", mediaIndex = index, fourK = is4k,
        )
        return Variant(title, detail, plan, estimated = false, blocked = blocked, video = video)
    }

    private fun converted(
        item: PlexItem, from: DownloadPlan, title: String, resolution: String, kbps: Int, seconds: Long, blocked: String?, look: Look?,
    ): Variant {
        val plan = DownloadPlan(
            item, title, "", estimate(kbps, seconds), sourceKey = from.sourceKey, mediaIndex = from.mediaIndex,
            convertResolution = resolution, convertKbps = kbps,
            convertLook = when (look) { null -> ""; Look.SDR -> "SDR"; else -> "HDR10" },
        )
        val what = if (look != null) PictureRules.compressedLabel(look, kbps) else "H.264 · 1080p · ${kbps / 1000} Mbps"
        return Variant(title, "$what · made by the server first", plan, estimated = true, blocked = blocked)
    }

    private fun estimate(kbps: Int, seconds: Long): Long = (kbps + AUDIO_KBPS).toLong() * 125L * seconds * 103 / 100

    private fun resolutionName(m: PlexMedia): String = when (m.videoResolution.lowercase()) {
        "4k" -> "4K"
        "1080" -> "1080p"
        "720" -> "720p"
        "sd", "480", "576" -> "SD"
        "" -> "Full quality"
        else -> m.videoResolution
    }

    /**
     * Why a 4K picture can't be shown here (null if it can): Dolby Vision or HDR the TV
     * doesn't support, or a device that can't decode 4K at all.
     */
    private fun fourKProblem(video: PlexStream?, device: DeviceVideo): String? {
        video ?: return null
        val picture = FilePicture.of(video, "4k")
        return when {
            picture.dolbyVisionOnly && !device.dolbyVision -> "4K here is Dolby Vision only, which this TV doesn't support."
            // HDR on a TV without it: the original would look washed out. "4K compressed" is
            // made in SDR by the server for this TV instead.
            picture.hdr && !device.screen.hdr -> "This 4K file is HDR, which this TV doesn't support. Choose 4K compressed for a version made for this TV."
            !device.canDecode(video, 2160) -> "This device can't play 4K video."
            else -> null
        }
    }
}
