package tv.plexflix.app.player

import android.content.Context
import android.media.MediaFormat
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener

/**
 * Chooses the decoder for Dolby Vision video. With [baseLayer] set, Dolby Vision goes to the
 * ordinary HEVC decoder, which shows the HDR10 (or HLG/SDR) picture underneath and ignores
 * the Dolby Vision layers. Used for Profile 7 on every TV (the player's own fallback only
 * covers Profiles 8 and 9), and when "HDR" is picked on the Picture button of a Dolby Vision
 * TV. A converted Profile 7 → 8.1 picture would plug in here too ([tv.plexflix.app.data.Decode.CONVERT_TO_81]).
 */
@OptIn(UnstableApi::class)
class PictureCodecSelector : MediaCodecSelector {
    @Volatile var baseLayer = false

    override fun getDecoderInfos(mimeType: String, requiresSecureDecoder: Boolean, requiresTunnelingDecoder: Boolean): List<MediaCodecInfo> {
        val mime = if (baseLayer && mimeType == MimeTypes.VIDEO_DOLBY_VISION) MimeTypes.VIDEO_H265 else mimeType
        return MediaCodecUtil.getDecoderInfos(mime, requiresSecureDecoder, requiresTunnelingDecoder)
    }

    companion object {
        /** The names of this device's Dolby Vision decoders (to tell whether one is in use). */
        fun dolbyVisionDecoders(): Set<String> = try {
            MediaCodecUtil.getDecoderInfos(MimeTypes.VIDEO_DOLBY_VISION, false, false).map { it.name }.toSet()
        } catch (e: Exception) {
            emptySet()
        }
    }
}

/**
 * The player's video renderer, except that Dolby Vision handed to an HEVC decoder is set up
 * as plain HEVC: the player would otherwise pass the Dolby Vision profile number to the HEVC
 * decoder, which some decoders refuse.
 */
@OptIn(UnstableApi::class)
class PictureVideoRenderer(builder: MediaCodecVideoRenderer.Builder) : MediaCodecVideoRenderer(builder) {
    override fun getMediaFormat(
        format: Format,
        codecMimeType: String,
        codecMaxValues: MediaCodecVideoRenderer.CodecMaxValues,
        codecOperatingRate: Float,
        deviceNeedsNoPostProcessWorkaround: Boolean,
        tunnelingAudioSessionId: Int,
    ): MediaFormat {
        val plain = if (format.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION && codecMimeType == MimeTypes.VIDEO_H265) {
            format.buildUpon().setSampleMimeType(MimeTypes.VIDEO_H265).setCodecs(null).build()
        } else format
        return super.getMediaFormat(plain, codecMimeType, codecMaxValues, codecOperatingRate, deviceNeedsNoPostProcessWorkaround, tunnelingAudioSessionId)
    }

    companion object {
        /** Builds the renderer the way the default factory does, for [out] slot 0. */
        fun build(
            context: Context, selector: MediaCodecSelector, enableDecoderFallback: Boolean, handler: Handler,
            listener: VideoRendererEventListener, allowedJoiningTimeMs: Long,
        ): Renderer = PictureVideoRenderer(
            MediaCodecVideoRenderer.Builder(context)
                .setMediaCodecSelector(selector)
                .setAllowedJoiningTimeMs(allowedJoiningTimeMs)
                .setEnableDecoderFallback(enableDecoderFallback)
                .setEventHandler(handler)
                .setEventListener(listener)
                .setMaxDroppedFramesToNotify(50),
        )
    }
}
