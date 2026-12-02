package tv.plexflix.app.player

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import android.os.Build
import android.view.Display
import tv.plexflix.app.data.PlexStream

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

    private val hdrTypes: IntArray = try {
        val display = (context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).getDisplay(Display.DEFAULT_DISPLAY)
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT >= 24) display?.hdrCapabilities?.supportedHdrTypes ?: IntArray(0) else IntArray(0)
    } catch (e: Exception) {
        IntArray(0)
    }

    private fun hasDecoder(mime: String) = decoders.any { info -> info.supportedTypes.any { it.equals(mime, true) } }

    /** Dolby Vision needs both a Dolby Vision decoder and a screen that reports it. */
    val dolbyVision: Boolean =
        Build.VERSION.SDK_INT >= 24 && hdrTypes.contains(Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION) && hasDecoder("video/dolby-vision")

    val hdr10: Boolean = Build.VERSION.SDK_INT >= 24 && hdrTypes.contains(Display.HdrCapabilities.HDR_TYPE_HDR10)

    /** Whether the device can decode this video stream as stored: codec, picture size and 10-bit. */
    fun canDecode(video: PlexStream, fallbackHeight: Int): Boolean {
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
    fun shownHdr(video: PlexStream): String? = when {
        video.doviPresent && dolbyVision -> "Dolby Vision"
        video.colorTrc == "smpte2084" -> "HDR10"
        video.colorTrc == "arib-std-b67" -> "HLG"
        else -> null
    }

    /**
     * Dolby Vision profile 5 has no ordinary HDR picture underneath; without Dolby Vision
     * support it can't be shown correctly at all. Profiles 7 and 8 carry an HDR10 (or
     * HLG/SDR) picture that plays on any screen.
     */
    fun needsDolbyVision(video: PlexStream): Boolean =
        video.doviPresent && !dolbyVision && (video.doviProfile == 5 || (video.doviProfile == 8 && video.doviBlCompat == 0))
}
