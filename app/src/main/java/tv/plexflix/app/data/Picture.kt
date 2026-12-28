package tv.plexflix.app.data

/*
 * Picture rules: how a title's picture (Dolby Vision, HDR10, HLG, SDR) is played, converted
 * and downloaded on this TV, and what the Picture button offers. Pure functions with no
 * Android in them, so every case is unit-tested (PictureTest).
 *
 * Facts these rules rest on:
 *  - Plex never carries Dolby Vision through a conversion, and can't convert Dolby Vision
 *    Profile 5 correctly at all (it has no ordinary picture underneath).
 *  - A conversion keeps HDR10 only as 10-bit HEVC for a client that says it shows HDR;
 *    otherwise the server converts the picture to SDR (tone mapping).
 *  - Profile 7 (UHD Blu-ray) is converted on the device to Profile 8.1 for a Dolby Vision TV
 *    that can take it ([Screen.p7ToDolbyVision], [Decode.CONVERT_TO_81]); otherwise it's played
 *    from its HDR10 base layer by an ordinary HEVC decoder.
 */

/** What the screen and device can show. */
data class Screen(
    val dolbyVision: Boolean,
    val hdr10: Boolean,
    val hlg: Boolean = hdr10,
    /** The TV takes a 3840x2160 picture and the device decodes 4K 10-bit HEVC. */
    val uhd: Boolean,
    /**
     * Profile 7 can be shown in Dolby Vision here: converted on the device to Profile 8.1 (the
     * setting is on, the converter loaded and the Dolby Vision decoder takes Profile 8).
     */
    val p7ToDolbyVision: Boolean = false,
) {
    val hdr: Boolean get() = hdr10 || dolbyVision
}

/** A picture format, as named on screen. */
enum class Look(val label: String, val badge: String) {
    DOLBY_VISION("Dolby Vision", "Dolby Vision"),
    HDR10("HDR (HDR10)", "HDR10"),
    HDR10_PLUS("HDR (HDR10+)", "HDR10+"),
    HLG("HDR (HLG)", "HLG"),
    SDR("SDR", ""),
}

/** A file's picture, from what the server reports about its video stream. */
data class FilePicture(
    /** Dolby Vision profile (5, 7, 8...), or -1 for none. */
    val dvProfile: Int,
    /** Dolby Vision base layer: 1 HDR10, 2 SDR, 4 HLG, 0 none, -1 unknown. */
    val dvBlCompat: Int = -1,
    /** Colour transfer: "smpte2084" (HDR10), "arib-std-b67" (HLG), anything else SDR. */
    val transfer: String = "",
    val hdr10Plus: Boolean = false,
    val uhd: Boolean,
    /** Profile 7's enhancement layer, "FEL" or "MEL", once read from the first RPU ("" until then). */
    val dvElType: String = "",
) {
    val dolbyVision: Boolean get() = dvProfile >= 0

    /** Dolby Vision with nothing else to show without it (Profile 5, or 8 with no base). */
    val dolbyVisionOnly: Boolean get() = dvProfile == 5 || (dvProfile == 8 && dvBlCompat == 0)

    /** The picture without Dolby Vision: the base layer, or the file's own HDR/SDR. */
    val base: Look
        get() = when {
            dolbyVisionOnly -> Look.DOLBY_VISION
            dvProfile == 7 -> Look.HDR10
            dolbyVision && dvBlCompat == 1 -> if (hdr10Plus) Look.HDR10_PLUS else Look.HDR10
            dolbyVision && dvBlCompat == 4 -> Look.HLG
            dolbyVision && dvBlCompat == 2 -> Look.SDR
            transfer == "smpte2084" -> if (hdr10Plus) Look.HDR10_PLUS else Look.HDR10
            transfer == "arib-std-b67" -> Look.HLG
            else -> Look.SDR
        }

    /** HDR of any kind (SDR screens need it converted). */
    val hdr: Boolean get() = dolbyVisionOnly || base != Look.SDR

    /** "Dolby Vision (Profile 8.1)", "Dolby Vision (Profile 5)"... */
    val dolbyVisionLabel: String
        get() = when {
            dvProfile == 7 -> if (dvElType.isEmpty()) "Dolby Vision (Profile 7 → 8.1)" else "Dolby Vision ($dvElType → Profile 8.1)"
            dvProfile == 8 && dvBlCompat in setOf(1, 2, 4) -> "Dolby Vision (Profile 8.$dvBlCompat)"
            dvProfile >= 0 -> "Dolby Vision (Profile $dvProfile)"
            else -> "Dolby Vision"
        }

    companion object {
        fun of(video: PlexStream?, resolution: String): FilePicture = FilePicture(
            dvProfile = if (video?.doviPresent == true) video.doviProfile.coerceAtLeast(0) else -1,
            dvBlCompat = video?.doviBlCompat ?: -1,
            transfer = video?.colorTrc.orEmpty(),
            uhd = resolution.equals("4k", true) || (video?.height ?: 0) > 1100,
        )
    }
}

/** How the decoder is fed: as Dolby Vision, as plain HEVC (base layer), or converted. */
enum class Decode {
    /** The file's own format (Dolby Vision decoder for Dolby Vision). */
    NATIVE,
    /** Dolby Vision played by the HEVC decoder: its HDR10/HLG/SDR base layer only. */
    BASE_LAYER,
    /** Profile 7 converted to 8.1 on the device (libdovi), for the Dolby Vision decoder. */
    CONVERT_TO_81,
}

/** One choice on the Picture button. [id] is remembered per title. */
data class PictureOption(val id: String, val label: String, val look: Look, val decode: Decode)

/** The Picture button's lock: the format shown, and why it can't be changed. */
data class PictureLock(val label: String, val message: String, val offerDownload: Boolean)

/** What the Picture button shows: nothing ([visible] false), choices, or a lock. */
data class PictureMenu(val options: List<PictureOption>, val selected: PictureOption?, val lock: PictureLock?) {
    val visible: Boolean get() = lock != null || options.size > 1
}

/** Where the picture being played comes from. */
enum class Delivery { ORIGINAL, TRANSCODE, COMPRESSED_DOWNLOAD, HD_INSTEAD_OF_DOLBY_VISION }

/** How a 4K file is played. */
sealed class Plan4k {
    /** As stored. */
    data class Direct(val look: Look) : Plan4k()
    /** Converted by the server at 4K, keeping HDR10 or made SDR. */
    data class Transcode(val look: Look) : Plan4k()
    /** The HD copy instead, with a short notice and no question. */
    data class PlayHd(val notice: String) : Plan4k()
    /** The existing "Can't play 4K here / Play HD version" choice. */
    data class OfferHd(val reason: String) : Plan4k()
    /** Nothing can be played. */
    data class Refuse(val message: String) : Plan4k()
}

object PictureRules {
    const val P5_TO_HD = "Playing the HD version: the 4K copy is Dolby Vision only, which this TV doesn't support."
    const val P5_ONLY = "This title is only available in Dolby Vision, which this TV can't show."
    const val P5_SLOW = "Playing the HD version: the connection is too slow for the 4K Dolby Vision copy, which can't be compressed."
    const val SDR_LOCK = "SDR picture. This TV doesn't support HDR, so the server converts the picture to suit it."

    /**
     * How a 4K title plays here. [fits]: the connection carries the file as stored.
     * [hasHd]: there's an HD copy. [decodes]: the device can decode the file as stored.
     */
    fun plan4k(file: FilePicture, screen: Screen, fits: Boolean, hasHd: Boolean, decodes: Boolean = true): Plan4k {
        if (file.dolbyVisionOnly) {
            // Profile 5 is never converted (the server can't do it correctly).
            return when {
                !screen.dolbyVision -> if (hasHd) Plan4k.PlayHd(P5_TO_HD) else Plan4k.Refuse(P5_ONLY)
                !screen.uhd || !decodes -> if (hasHd) Plan4k.PlayHd(P5_TO_HD) else Plan4k.Refuse(P5_ONLY)
                fits || !hasHd -> Plan4k.Direct(Look.DOLBY_VISION)
                else -> Plan4k.PlayHd(P5_SLOW)
            }
        }
        if (!screen.uhd) return Plan4k.OfferHd("This TV or device can't show 4K.")
        return when {
            // HDR on a screen without it looks washed out: always converted to SDR.
            file.hdr && !screen.hdr -> Plan4k.Transcode(Look.SDR)
            // HLG on a screen that only takes HDR10 / Dolby Vision: converted to HDR10.
            file.base == Look.HLG && !file.dolbyVision && !screen.hlg -> Plan4k.Transcode(Look.HDR10)
            !fits || !decodes -> Plan4k.Transcode(if (file.hdr) Look.HDR10 else Look.SDR)
            else -> Plan4k.Direct(defaultOption(options(file, screen), screen)?.look ?: file.base)
        }
    }

    /** The picture choices for a file played as stored on this screen, best first. */
    fun options(file: FilePicture, screen: Screen): List<PictureOption> {
        val out = ArrayList<PictureOption>()
        if (file.dolbyVisionOnly) {
            if (screen.dolbyVision) out += PictureOption("dv", file.dolbyVisionLabel, Look.DOLBY_VISION, Decode.NATIVE)
            return out
        }
        // Profile 7: converted to 8.1 on the device where that works; otherwise HDR10 only.
        if (file.dvProfile == 7 && screen.dolbyVision && screen.p7ToDolbyVision) {
            out += PictureOption("dv", file.dolbyVisionLabel, Look.DOLBY_VISION, Decode.CONVERT_TO_81)
        }
        if (file.dolbyVision && file.dvProfile != 7 && screen.dolbyVision) {
            out += PictureOption("dv", file.dolbyVisionLabel, Look.DOLBY_VISION, Decode.NATIVE)
        }
        val base = file.base
        val decode = if (file.dolbyVision) Decode.BASE_LAYER else Decode.NATIVE
        val shown = when {
            base == Look.SDR -> Look.SDR
            base == Look.HLG && !screen.hlg -> return out // converted instead
            screen.hdr -> base
            else -> return out // an SDR screen gets a conversion, not a choice
        }
        out += PictureOption(if (shown == Look.SDR) "sdr" else "hdr", shown.label, shown, decode)
        return out
    }

    /**
     * Whether Profile 7 can be converted to Dolby Vision Profile 8.1 on this device: a Dolby
     * Vision TV, a Dolby Vision decoder that takes Profile 8, the converter loaded, and the
     * "Dolby Vision for UHD Blu-ray remuxes" setting on (the kill switch).
     */
    fun p7ToDolbyVision(dolbyVisionTv: Boolean, decoderTakesProfile8: Boolean, converterLoaded: Boolean, settingOn: Boolean): Boolean =
        dolbyVisionTv && decoderTakesProfile8 && converterLoaded && settingOn

    /** The original, played here as stored, would be in Dolby Vision (not Dolby Vision-only files). */
    fun originalHasDolbyVision(file: FilePicture, screen: Screen): Boolean =
        file.dolbyVision && screen.dolbyVision && !file.dolbyVisionOnly && (file.dvProfile != 7 || screen.p7ToDolbyVision)

    /** The default: Dolby Vision where the TV has it, otherwise the best HDR. */
    fun defaultOption(options: List<PictureOption>, screen: Screen): PictureOption? =
        options.firstOrNull { it.look == Look.DOLBY_VISION && screen.dolbyVision } ?: options.firstOrNull()

    /**
     * The Picture button for what is playing. [remembered]: the option id saved for this
     * title. [dvFailed]: Dolby Vision wouldn't start, so it isn't offered again this time.
     * [transcodeLook]: the look of a conversion or compressed download (HDR10 or SDR).
     */
    fun menu(
        file: FilePicture, screen: Screen, delivery: Delivery,
        remembered: String? = null, dvFailed: Boolean = false, transcodeLook: Look = Look.SDR,
        hdReason: String = P5_TO_HD,
    ): PictureMenu {
        val dvTail = " Download it to watch in full Dolby Vision."
        val none = PictureMenu(emptyList(), null, null)
        return when (delivery) {
            Delivery.TRANSCODE -> if (transcodeLook == Look.SDR) {
                // Only an HDR file has its picture converted for the screen.
                if (file.hdr && !screen.hdr) PictureMenu(emptyList(), null, PictureLock("SDR 🔒", SDR_LOCK, offerDownload = false)) else none
            } else {
                val dv = originalHasDolbyVision(file, screen)
                PictureMenu(
                    emptyList(), null,
                    PictureLock(
                        "HDR (HDR10) 🔒",
                        "Locked to HDR10. This film is being compressed by the server to fit your connection" +
                            if (dv) ", which removes Dolby Vision.$dvTail" else ".",
                        offerDownload = true,
                    ),
                )
            }
            Delivery.COMPRESSED_DOWNLOAD -> if (transcodeLook == Look.SDR) {
                if (file.hdr && !screen.hdr) PictureMenu(emptyList(), null, PictureLock("SDR 🔒", SDR_LOCK, offerDownload = false)) else none
            } else {
                val dv = originalHasDolbyVision(file, screen)
                PictureMenu(
                    emptyList(), null,
                    PictureLock(
                        "HDR (HDR10) 🔒",
                        if (dv) "This is a compressed download, which removes Dolby Vision. Download the original to watch in full Dolby Vision."
                        else "This is a compressed download.",
                        offerDownload = true,
                    ),
                )
            }
            Delivery.HD_INSTEAD_OF_DOLBY_VISION ->
                PictureMenu(emptyList(), null, PictureLock("HD version", hdReason.removePrefix("Playing the HD version: ").replaceFirstChar { it.uppercase() }, offerDownload = false))
            Delivery.ORIGINAL -> {
                val all = options(file, screen).filter { !(dvFailed && it.look == Look.DOLBY_VISION) }
                val chosen = all.firstOrNull { it.id == remembered } ?: defaultOption(all, screen)
                PictureMenu(all, chosen, null)
            }
        }
    }

    /**
     * The picture a compressed 4K download is made in for this screen, or null when the
     * file can't be compressed correctly (Dolby Vision only).
     */
    fun compressedLook(file: FilePicture, screen: Screen): Look? = when {
        file.dolbyVisionOnly -> null
        !file.hdr -> Look.SDR
        screen.hdr -> Look.HDR10
        else -> Look.SDR
    }

    /** The description of a compressed 4K download: "HEVC · 4K HDR10 · 20 Mbps". */
    fun compressedLabel(look: Look, kbps: Int): String =
        "HEVC · 4K ${if (look == Look.SDR) "SDR" else "HDR10"} · ${kbps / 1000} Mbps"

    /** The picture part of an original's description: "Dolby Vision · HDR10", "HDR10", "". */
    fun originalPicture(file: FilePicture): String = listOfNotNull(
        if (file.dolbyVision) "Dolby Vision" else null,
        file.base.badge.ifEmpty { null }.takeIf { !file.dolbyVisionOnly },
    ).joinToString(" · ")

    /** Badges for how this file's picture is shown on this screen, played as stored. */
    fun shownBadges(file: FilePicture, screen: Screen): List<String> {
        val opts = options(file, screen)
        if (opts.isEmpty()) {
            // Converted here (or not playable): what the conversion gives.
            return if (file.dolbyVisionOnly) emptyList() else listOfNotNull((if (screen.hdr && file.hdr) Look.HDR10 else null)?.badge)
        }
        return opts.map { it.look.badge }.filter { it.isNotEmpty() }.distinct()
    }

    /** What happens when Dolby Vision fails to start: the next option, with a notice. */
    fun afterDolbyVisionFailure(file: FilePicture, screen: Screen): Pair<PictureOption, String>? {
        val next = options(file, screen).firstOrNull { it.look != Look.DOLBY_VISION } ?: return null
        return next to "Dolby Vision didn't start on this TV, so it's playing in ${next.look.label.removePrefix("HDR (").removeSuffix(")")}."
    }

    /** The colour transfers the server may send: HDR10 (PQ) kept only for an HDR target. */
    private const val SDR_TRC = "bt709|bt470m|bt470bg|smpte170m|smpte240m|iec61966-2-1"

    /**
     * The client-profile clauses asking Plex for 4K HEVC: 10-bit with the HDR10 picture
     * kept (no tone mapping) for [Look.HDR10], or converted to SDR (tone mapped) for
     * [Look.SDR]. HEVC is the only target offered, so the server never falls back to H.264.
     * [context] is "streaming" (HLS) or "static" (a download made by the server).
     */
    fun hevc4kProfile(look: Look, kbps: Int, context: String = "streaming", protocol: String = "hls", container: String = "mpegts"): List<String> {
        val hdr = look != Look.SDR
        val target = "scope=videoTranscodeTarget&scopeName=hevc&scopeType=videoCodec&context=$context&protocol=$protocol"
        val trc = if (hdr) "$SDR_TRC|bt2020-10|bt2020-12|smpte2084" else SDR_TRC
        val space = if (hdr) "bt709|bt470bg|smpte170m|bt2020nc|bt2020c" else "bt709|bt470bg|smpte170m"
        val primaries = if (hdr) "bt709|bt470m|bt470bg|smpte170m|smpte240m|bt2020" else "bt709|bt470m|bt470bg|smpte170m|smpte240m"
        return listOf(
            "add-transcode-target(type=videoProfile&context=$context&protocol=$protocol&container=$container" +
                "&videoCodec=hevc&audioCodec=aac,ac3,eac3)",
            "add-limitation(scope=videoCodec&scopeName=*&type=upperBound&name=video.bitrate&value=$kbps&replace=true)",
            "add-limitation(scope=videoCodec&scopeName=hevc&type=upperBound&name=video.width&value=3840&replace=true)",
            "add-limitation(scope=videoCodec&scopeName=hevc&type=upperBound&name=video.height&value=2160&replace=true)",
            "add-limitation(scope=videoCodec&scopeName=hevc&type=upperBound&name=video.bitDepth&value=${if (hdr) 10 else 8}&replace=true)",
            "add-limitation($target&type=match&name=video.colorTrc&list=$trc&isRequired=false)",
            "add-limitation($target&type=match&name=video.colorSpace&list=$space&isRequired=false)",
            "add-limitation($target&type=match&name=video.colorPrimaries&list=$primaries&isRequired=false)",
            "add-limitation($target&type=upperBound&name=video.bitDepth&value=${if (hdr) 10 else 8})",
        )
    }

    /** The next lower 4K conversion bitrate after [kbps] (the same when there's none lower). */
    fun lower4kKbps(kbps: Int): Int = intArrayOf(30_000, MIN_4K_KBPS).firstOrNull { it < kbps } ?: kbps

    /**
     * The least a 4K conversion is asked for. Below about 20 Mbps Plex scales the picture down
     * to 1080p, so asking for less gives HD, not 4K: then the HD copy is the better choice.
     */
    const val MIN_4K_KBPS = 20_000

    /** The 4K conversion bitrate for a connection measured at [measuredKbps] (0 = unknown); never below [MIN_4K_KBPS]. */
    fun transcode4kKbps(measuredKbps: Int, sourceKbps: Int): Int {
        val steps = intArrayOf(40_000, 30_000, MIN_4K_KBPS)
        val room = if (measuredKbps > 0) measuredKbps * 7 / 10 else 20_000
        val cap = if (sourceKbps > 0) sourceKbps else Int.MAX_VALUE
        return steps.firstOrNull { it <= room && it < cap } ?: steps.last()
    }
}
