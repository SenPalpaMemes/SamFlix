package tv.plexflix.app.player

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import android.os.Build
import android.view.Display
import tv.plexflix.app.data.FilePicture
import tv.plexflix.app.data.PictureRules
import tv.plexflix.app.data.PlexStream
import tv.plexflix.app.data.Screen
import tv.plexflix.app.player.dovi.Dovi

/**
 * What this device and the screen attached to it can show. Used to decide, before
 * anything is streamed, whether a file can play as-is and, if not, to say why in plain
 * words (rather than blaming the connection).
 */
class DeviceVideo(context: Context) {

    private val decoders = try {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder }
    } catch (e: Exception) {
        emptyList()
    }

    private val display: Display? = try {
        (context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).getDisplay(Display.DEFAULT_DISPLAY)
    } catch (e: Exception) {
        null
    }

    /**
     * HDR types the TV takes, from every place Android reports them: the display's HDR
     * capabilities and (Android 14+) each display mode. Some TVs report them in one place only,
     * e.g. only on the 4K modes while the menus run at 1080p.
     */
    private val hdrTypes: IntArray = run {
        val all = HashSet<Int>()
        try {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT >= 24) display?.hdrCapabilities?.supportedHdrTypes?.forEach { all += it }
        } catch (e: Exception) {
        }
        try {
            if (Build.VERSION.SDK_INT >= 34) display?.supportedModes?.forEach { m -> m.supportedHdrTypes.forEach { all += it } }
        } catch (e: Exception) {
        }
        all.toIntArray()
    }

    private val modeSizes: List<Int> = try {
        if (Build.VERSION.SDK_INT >= 23) display?.supportedModes?.map { maxOf(it.physicalWidth, it.physicalHeight) }.orEmpty() else emptyList()
    } catch (e: Exception) {
        emptyList()
    }

    private fun hasDecoder(mime: String) = decoders.any { info -> info.supportedTypes.any { it.equals(mime, true) } }

    /** Dolby Vision needs both a Dolby Vision decoder and a screen that reports it. */
    val dolbyVision: Boolean = simulated?.dolbyVision
        ?: (Build.VERSION.SDK_INT >= 24 && hdrTypes.contains(Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION) && hasDecoder("video/dolby-vision"))

    val hdr10: Boolean = simulated?.hdr10 ?: (Build.VERSION.SDK_INT >= 24 && hdrTypes.contains(Display.HdrCapabilities.HDR_TYPE_HDR10))

    private val hlg: Boolean = simulated?.hlg ?: (Build.VERSION.SDK_INT >= 24 && hdrTypes.contains(Display.HdrCapabilities.HDR_TYPE_HLG))

    /**
     * A 4K screen and a decoder for 4K 10-bit HEVC. Many TVs with a built-in panel list only
     * their 1080p menu mode, so the screen counts as 4K unless it's clearly not: every mode
     * listed is below 4K and it reports no HDR at all (HDR TVs are 4K).
     */
    val uhd: Boolean = simulated?.uhd ?: run {
        val screen4k = modeSizes.isEmpty() || modeSizes.any { it >= 3840 } || hdrTypes.isNotEmpty()
        val probe = PlexStream("", 0, "main 10", 1, "hevc", null, "", "", "", selected = true, frameRate = 24f,
            doviPresent = false, doviProfile = -1, doviBlCompat = -1, colorTrc = "", bitDepth = 10, width = 3840, height = 2160)
        screen4k && canDecode(probe, 2160)
    }

    init {
        if (simulated == null) android.util.Log.i(
            "SamFlix",
            "TV: modes ${modeSizes.distinct()}, HDR types ${hdrTypes.sorted()}, 4K $uhd, HDR10 $hdr10, HLG $hlg, " +
                "Dolby Vision $dolbyVision (decoder ${hasDecoder("video/dolby-vision")})",
        )
    }

    /** A Dolby Vision decoder that takes Profile 8 (what Profile 7 is converted to). */
    val dolbyVisionProfile8: Boolean = decoders.any { info ->
        val type = info.supportedTypes.firstOrNull { it.equals("video/dolby-vision", true) } ?: return@any false
        val caps = try { info.getCapabilitiesForType(type) } catch (e: Exception) { return@any false }
        caps.profileLevels.any { it.profile == CodecProfileLevel.DolbyVisionProfileDvheSt }
    }

    /** Profile 7 can be converted to 8.1 and shown in Dolby Vision here (see [PictureRules.p7ToDolbyVision]). */
    val p7ToDolbyVision: Boolean = simulated?.p7ToDolbyVision ?: run {
        val setting = (context.applicationContext as? tv.plexflix.app.App)?.prefs?.dvP7 ?: true
        // The converter is only loaded when everything else is in place.
        PictureRules.p7ToDolbyVision(dolbyVision, dolbyVisionProfile8, dolbyVision && dolbyVisionProfile8 && setting && Dovi.available, setting)
    }

    /**
     * What this screen shows. A TV that reports only HLG (no HDR10) is treated as SDR here,
     * so HDR10 films are converted for it rather than shown with flat colours.
     */
    val screen: Screen get() = Screen(dolbyVision = dolbyVision, hdr10 = hdr10 || dolbyVision, hlg = hlg, uhd = uhd, p7ToDolbyVision = p7ToDolbyVision)

    /** How [video] (in a [resolution] version) is shown here: rules in [PictureRules]. */
    fun picture(video: PlexStream?, resolution: String): FilePicture = FilePicture.of(video, resolution)

    companion object {
        /** Automated tests only: pretend to be this kind of TV (the emulator can't show HDR). */
        @Volatile var simulated: Screen? = null
    }

    /** Whether the device can decode this video stream as stored: codec, picture size and 10-bit. */
    fun canDecode(video: PlexStream, fallbackHeight: Int): Boolean {
        if (simulated?.uhd == true) return true // tests: a 4K device decodes everything
        val mime = when (video.codec.lowercase()) {
            "hevc", "h265" -> "video/hevc"
            "h264", "avc" -> "video/avc"
            "av1" -> "video/av01"
            "vp9" -> "video/x-vnd.on2.vp9"
            "mpeg2video" -> "video/mpeg2"
            else -> return true // unusual codec: let the player try and fall back if it can't
        }
        val height = if (video.height > 0) video.height else fallbackHeight
        val width = if (video.width > 0) video.width else height * 16 / 9
        val tenBit = video.bitDepth >= 10
        return decoders.any { info ->
            val type = info.supportedTypes.firstOrNull { it.equals(mime, true) } ?: return@any false
            val caps = try { info.getCapabilitiesForType(type) } catch (e: Exception) { return@any false }
            val sizeOk = width <= 0 || height <= 0 || caps.videoCapabilities?.isSizeSupported(width, height) != false
            val depthOk = !tenBit || when (mime) {
                "video/hevc" -> caps.profileLevels.any {
                    it.profile == CodecProfileLevel.HEVCProfileMain10 ||
                        it.profile == CodecProfileLevel.HEVCProfileMain10HDR10 ||
                        it.profile == CodecProfileLevel.HEVCProfileMain10HDR10Plus
                }
                else -> true
            }
            sizeOk && depthOk
        }
    }

    /** How this device will show a stream's picture: "Dolby Vision", "HDR10", "HLG" or null. */
    fun shownHdr(video: PlexStream): String? {
        val f = FilePicture.of(video, if (video.height > 1100) "4k" else "")
        return PictureRules.options(f, screen.copy(uhd = true)).firstOrNull()?.look?.badge?.ifEmpty { null }
    }

    /**
     * Dolby Vision profile 5 has no ordinary HDR picture underneath; without Dolby Vision
     * support it can't be shown correctly at all. Profiles 7 and 8 carry an HDR10 (or
     * HLG/SDR) picture that plays on any screen.
     */
    fun needsDolbyVision(video: PlexStream): Boolean =
        video.doviPresent && !dolbyVision && (video.doviProfile == 5 || (video.doviProfile == 8 && video.doviBlCompat == 0))
}
