package tv.plexflix.app.ui

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.util.Log
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.max
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import tv.plexflix.app.data.PlexItem

/** How long a title must stay selected before its trailer starts. */
private const val TRAILER_DELAY_MS = 3000L

/** The trailer starts loading this long before it is due, so it can appear on time. */
private const val TRAILER_PREBUFFER_MS = 1800L

/** If no picture has appeared this long after a trailer was due, try the server's converted stream. */
private const val FIRST_FRAME_TIMEOUT_MS = 3500L

/** What the shared trailer player is doing right now; read by its one listener. */
private class TrailerSession {
    var id = 0
    var hlsUrl: String? = null
    var triedHls = false
    var firstFrame = false
    var knownAspect = false
}

/**
 * Backdrop artwork for [item] that turns into its trailer after the title has been
 * selected for three seconds. The trailer comes from the Plex server's own extras.
 *
 * The trailer always fills the whole area, centred, like Netflix: it is cropped to the
 * area's shape, and black bars burned into the video itself (a widescreen trailer
 * inside a 16:9 frame) are detected from its pictures and cropped away as well.
 *
 * One player is kept for as long as this is on screen and simply stopped when the
 * selection moves. Stopping is instant, where tearing a player down blocks the remote
 * for a noticeable moment. The player is released when [trailerActive] goes false
 * (screen paused, setting off) or this leaves the screen, so the single hardware
 * decoder on cheap devices is free for the real player.
 */
@OptIn(UnstableApi::class)
@Composable
fun Backdrop(
    item: PlexItem?,
    trailerActive: Boolean,
    modifier: Modifier = Modifier,
    onPlaying: (Boolean) -> Unit = {},
) {
    val app = app()
    val ctx = LocalContext.current
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var showing by remember { mutableStateOf(false) }
    var aspect by remember { mutableFloatStateOf(16f / 9f) }
    // Share of the video's width and height that is picture rather than burned-in bars.
    var activeX by remember { mutableFloatStateOf(1f) }
    var activeY by remember { mutableFloatStateOf(1f) }
    var sessionId by remember { mutableIntStateOf(0) }
    var textureView by remember { mutableStateOf<TextureView?>(null) }
    val session = remember { TrailerSession() }

    fun release() {
        player.let { old -> player = null; old?.release() }
        textureView = null
    }

    LaunchedEffect(item?.ratingKey, trailerActive) {
        showing = false
        player?.stop()
        player?.clearMediaItems()
        if (item == null || !trailerActive) {
            release()
            return@LaunchedEffect
        }

        delay(TRAILER_DELAY_MS - TRAILER_PREBUFFER_MS)
        val trailer = app.plex.trailerFor(item)
        Log.i("SamFlix", "Trailer for ${item.title}: ${if (trailer == null) "none found" else "found"}")
        if (trailer == null) return@LaunchedEffect

        val p = player ?: run {
            val http = DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true)
                .setDefaultRequestProperties(app.plex.mediaHeaders())
            val created = ExoPlayer.Builder(ctx)
                .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(ctx, http)))
                .build()
            created.addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    session.firstFrame = true
                    if (created.playWhenReady) showing = true
                }

                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    // The picture's real shape, as decoded; Plex's figure is only a first guess.
                    if (videoSize.width > 0 && videoSize.height > 0) {
                        aspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                        session.knownAspect = true
                    }
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED) showing = false
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (player !== created) return
                    Log.w("SamFlix", "Trailer failed (hls=${session.triedHls}): ${error.errorCodeName} ${error.cause}")
                    showing = false
                    switchToHls(created, session)
                }
            })
            player = created
            created
        }

        session.id++
        sessionId = session.id
        session.hlsUrl = trailer.hlsUrl
        session.triedHls = false
        session.firstFrame = false
        session.knownAspect = false
        aspect = if (trailer.aspect > 0.5f) trailer.aspect else 16f / 9f
        activeX = 1f
        activeY = 1f
        p.volume = if (app.prefs.trailerSound) 1f else 0f
        p.setMediaItem(MediaItem.fromUri(trailer.directUrl))
        p.playWhenReady = false
        p.prepare()

        delay(TRAILER_PREBUFFER_MS)
        p.playWhenReady = true
        if (session.firstFrame) showing = true

        // Some files never produce a picture on some devices without raising an error.
        delay(FIRST_FRAME_TIMEOUT_MS)
        if (!session.firstFrame) {
            Log.w("SamFlix", "Trailer for ${item.title} showed no picture; trying the converted stream")
            switchToHls(p, session)
        }
    }

    // Measure burned-in black bars from a few frames once the trailer is on screen.
    LaunchedEffect(sessionId, showing) {
        if (!showing) return@LaunchedEffect
        var bestX = -1f
        var bestY = -1f
        for (wait in longArrayOf(700, 1300, 2000, 3000)) {
            delay(wait)
            val frame = textureView?.takeIf { it.isAvailable }?.getBitmap(64, 36) ?: continue
            val bars = measureBars(frame) ?: continue
            // Dark scenes can look like bars, so keep the smallest bars seen across frames.
            bestX = maxOf(bestX, bars.first)
            bestY = maxOf(bestY, bars.second)
            activeX = bestX
            activeY = bestY
        }
    }

    LaunchedEffect(showing) { onPlaying(showing) }

    DisposableEffect(Unit) {
        onDispose {
            onPlaying(false)
            release()
        }
    }

    val quick = app.lowRam
    val imageAlpha by animateFloatAsState(if (showing) 0f else 1f, tween(if (quick) 0 else if (showing) 600 else 250), label = "backdrop")
    val cropX by animateFloatAsState(activeX, tween(if (quick) 0 else 400), label = "cropX")
    val cropY by animateFloatAsState(activeY, tween(if (quick) 0 else 400), label = "cropY")
    val url = if (app.lowRam) app.plex.image(item?.backdropPath, 960, 540) else app.plex.image(item?.backdropPath, 1280, 720)

    BoxWithConstraints(modifier.clipToBounds().background(if (showing) Color.Black else Palette.Bg), contentAlignment = Alignment.Center) {
        val p = player
        if (p != null) {
            // Cover the whole area: the visible part of the picture (without any burned-in
            // bars) is scaled up until it fills both width and height, then centred. What
            // sticks out is clipped.
            val viewWidth = max(maxWidth / cropX, maxHeight / cropY * aspect)
            val viewHeight = viewWidth / aspect
            key(p) {
                AndroidView(
                    factory = { c -> TextureView(c).also { tv -> p.setVideoTextureView(tv); textureView = tv } },
                    // Hidden until it has a picture, so a stopped trailer never shows through.
                    modifier = Modifier.requiredSize(viewWidth, viewHeight).alpha(if (showing) 1f else 0f),
                )
            }
        }
        if (imageAlpha > 0f) {
            if (app.lowRam) {
                if (url != null) BackdropImage(url, Modifier.fillMaxSize().alpha(imageAlpha))
            } else {
                Crossfade(url, Modifier.fillMaxSize().alpha(imageAlpha), tween(350), label = "art") { u ->
                    if (u != null) BackdropImage(u, Modifier.fillMaxSize())
                }
            }
        }
    }
}

/** Falls back to the server's converted 720p stream once per trailer. */
@OptIn(UnstableApi::class)
private fun switchToHls(p: ExoPlayer, session: TrailerSession) {
    val hls = session.hlsUrl ?: return
    if (session.triedHls) return
    session.triedHls = true
    session.firstFrame = false
    p.setMediaItem(MediaItem.fromUri(hls))
    p.playWhenReady = true
    p.prepare()
}

/**
 * Finds black bars burned into a (small) frame. Returns the share of the width and of
 * the height that is picture, or null when the frame is too dark to judge.
 */
private fun measureBars(frame: Bitmap): Pair<Float, Float>? {
    val w = frame.width
    val h = frame.height
    val pixels = IntArray(w * h)
    frame.getPixels(pixels, 0, w, 0, 0, w, h)
    fun luma(c: Int) = (AndroidColor.red(c) * 3 + AndroidColor.green(c) * 6 + AndroidColor.blue(c)) / 10
    fun darkRow(y: Int) = (0 until w).all { x -> luma(pixels[y * w + x]) < 30 }
    fun darkColumn(x: Int) = (0 until h).all { y -> luma(pixels[y * w + x]) < 30 }

    var top = 0
    while (top < h && darkRow(top)) top++
    var bottom = 0
    while (bottom < h - top && darkRow(h - 1 - bottom)) bottom++
    if (top + bottom >= h * 0.8f) return null // (nearly) black frame
    var left = 0
    while (left < w && darkColumn(left)) left++
    var right = 0
    while (right < w - left && darkColumn(w - 1 - right)) right++
    if (left + right >= w * 0.8f) return null

    // Bars are symmetric; the smaller side is the safe measure. Never crop more than 30%.
    val barY = minOf(top, bottom).toFloat() / h
    val barX = minOf(left, right).toFloat() / w
    return (1f - 2 * barX).coerceIn(0.7f, 1f) to (1f - 2 * barY).coerceIn(0.7f, 1f)
}

@Composable
private fun BackdropImage(url: String, modifier: Modifier) {
    AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier)
}
