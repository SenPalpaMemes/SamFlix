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
import androidx.compose.foundation.layout.offset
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
private const val TRAILER_PREBUFFER_MS = 2400L

/** If no picture has appeared this long after a trailer was due, try the server's converted stream. */
private const val FIRST_FRAME_TIMEOUT_MS = 3500L

/** How far past the prebuffer the framing check may run (the trailer starts that much later). */
private const val FRAMING_EXTRA_MS = 1200L

/** A trailer still unframed then plays hidden and silent this long at most, to be framed. */
private const val HOLD_FOR_FRAMING_MS = 2000L

/** What the shared trailer player is doing right now; read by its one listener. */
private class TrailerSession {
    var id = 0
    var hlsUrl: String? = null
    var triedHls = false
    var firstFrame = false
    var knownAspect = false
    /** The bar crop was decided before the trailer was shown. */
    var framed = false
    /** Playing under the artwork while its framing is worked out: not shown yet. */
    var holding = false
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
    /** Extra wait before the trailer starts (the expanded panels in grids). */
    extraDelayMs: Long = 0L,
    onPlaying: (Boolean) -> Unit = {},
) {
    val app = app()
    val ctx = LocalContext.current
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var showing by remember { mutableStateOf(false) }
    val revealed = showing
    // While the trailer is loading (paused, under the artwork), a few of its frames are
    // looked at to work out the bar crop, so it appears already framed.
    var measuring by remember { mutableStateOf(false) }
    var aspect by remember { mutableFloatStateOf(16f / 9f) }
    // Share of the video's width and height that is picture rather than burned-in bars.
    var activeX by remember { mutableFloatStateOf(1f) }
    var activeY by remember { mutableFloatStateOf(1f) }
    // Where the picture's centre sits off the frame's centre, as a share of the frame
    // (bars that are thicker on one side, common in trailers re-encoded from YouTube).
    var activeShiftX by remember { mutableFloatStateOf(0f) }
    var activeShiftY by remember { mutableFloatStateOf(0f) }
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

        delay(TRAILER_DELAY_MS - TRAILER_PREBUFFER_MS + extraDelayMs)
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
                    if (created.playWhenReady && !session.holding) showing = true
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
        session.framed = false
        session.holding = false
        aspect = if (trailer.aspect > 0.5f) trailer.aspect else 16f / 9f
        activeX = 1f
        activeY = 1f
        activeShiftX = 0f
        activeShiftY = 0f
        p.volume = if (app.prefs.trailerSound) 1f else 0f
        p.setMediaItem(MediaItem.fromUri(trailer.directUrl))
        p.playWhenReady = false
        p.prepare()

        // Frame it before it shows: while paused, step through a few moments near the start
        // (already buffered, so this is quick), measure the bars on each, then go back to
        // the beginning. Whatever time is left of the prebuffer is waited out as before.
        val due = System.currentTimeMillis() + TRAILER_PREBUFFER_MS
        fun left() = due - System.currentTimeMillis()
        suspend fun ready(): Boolean {
            while (p.playbackState != Player.STATE_READY && left() > 150 - FRAMING_EXTRA_MS) delay(40)
            return p.playbackState == Player.STATE_READY
        }
        measuring = true
        try {
            if (ready()) {
                val samples = ArrayList<Bars>()
                val length = p.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
                // Near the start first; further in for trailers that open on black or on a
                // logo (those frames can't be judged). A little past the prebuffer is allowed
                // for that: the trailer then starts slightly later, but already framed.
                for (at in longArrayOf(0, 1200, 2400, 3800, 7000, 12000, 20000, 30000)) {
                    if (samples.size >= 3) break
                    if (at > length - 500 || left() < 300 - FRAMING_EXTRA_MS) break
                    if (at > 0) p.seekTo(at)
                    delay(60)
                    if (!ready()) break
                    delay(140) // the frame at the new position reaches the screen
                    val frame = textureView?.takeIf { it.isAvailable }?.getBitmap(BAR_SAMPLE_W, BAR_SAMPLE_H) ?: continue
                    samples += measureBars(frame) ?: continue
                }
                if (samples.size >= 2) {
                    val b = Bars(samples.minOf { it.top }, samples.minOf { it.bottom }, samples.minOf { it.left }, samples.minOf { it.right })
                    activeX = 1f - b.left - b.right
                    activeY = 1f - b.top - b.bottom
                    activeShiftX = (b.left - b.right) / 2f
                    activeShiftY = (b.top - b.bottom) / 2f
                    session.framed = true
                }
                Log.i("SamFlix", "Trailer framing for ${item.title}: ${samples.size} frames measured before it showed${if (session.framed) "" else " (not yet framed)"}")
                if (p.currentPosition > 0) p.seekTo(0)
            }
            delay(left().coerceAtLeast(0))
            if (!session.framed && p.playbackState == Player.STATE_READY) {
                // Still not framed (dark all through): it plays, silent and under the artwork,
                // until its first frames can be judged. It's shown once framed, and the framing
                // never changes after that: changing it on screen looked like a zoom.
                session.holding = true
                p.volume = 0f
                p.playWhenReady = true
                val samples = ArrayList<Bars>()
                val until = System.currentTimeMillis() + HOLD_FOR_FRAMING_MS
                while (System.currentTimeMillis() < until && samples.size < 2) {
                    delay(250)
                    val frame = textureView?.takeIf { it.isAvailable }?.getBitmap(BAR_SAMPLE_W, BAR_SAMPLE_H) ?: continue
                    samples += measureBars(frame) ?: continue
                }
                if (samples.size >= 2) {
                    val b = Bars(samples.minOf { it.top }, samples.minOf { it.bottom }, samples.minOf { it.left }, samples.minOf { it.right })
                    activeX = 1f - b.left - b.right
                    activeY = 1f - b.top - b.bottom
                    activeShiftX = (b.left - b.right) / 2f
                    activeShiftY = (b.top - b.bottom) / 2f
                    session.framed = true
                }
                Log.i("SamFlix", "Trailer framing for ${item.title}: ${if (session.framed) "framed while held back" else "couldn't judge; shown as it is"}")
                session.holding = false
                p.volume = if (app.prefs.trailerSound) 1f else 0f
            }
        } finally {
            measuring = false
            session.holding = false
        }
        p.playWhenReady = true
        if (session.firstFrame) showing = true

        // Some files never produce a picture on some devices without raising an error.
        delay(FIRST_FRAME_TIMEOUT_MS)
        if (!session.firstFrame) {
            Log.w("SamFlix", "Trailer for ${item.title} showed no picture; trying the converted stream")
            switchToHls(p, session)
        }
    }

    LaunchedEffect(revealed) { onPlaying(revealed) }

    DisposableEffect(Unit) {
        onDispose {
            onPlaying(false)
            release()
        }
    }

    val quick = app.lowRam
    val imageAlpha by animateFloatAsState(if (revealed) 0f else 1f, tween(if (quick) 0 else if (revealed) 600 else 250), label = "backdrop")
    // The framing is settled before the trailer shows and never animates.
    val cropX = activeX
    val cropY = activeY
    val shiftX = activeShiftX
    val shiftY = activeShiftY
    val url = if (app.lowRam) app.plex.image(item?.backdropPath, 960, 540) else app.plex.image(item?.backdropPath, 1280, 720)

    BoxWithConstraints(modifier.clipToBounds().background(if (revealed) Color.Black else Palette.Bg), contentAlignment = Alignment.Center) {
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
                    modifier = Modifier.requiredSize(viewWidth, viewHeight)
                        // Centre the picture itself, not the frame, when its bars are uneven.
                        .offset(-viewWidth * shiftX, -viewHeight * shiftY)
                        // Also drawn (under the artwork) while its frames are measured.
                        .alpha(if (showing || measuring) 1f else 0f),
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

/** Burned-in black bars, each side as a share of the frame's width or height. */
private class Bars(val top: Float, val bottom: Float, val left: Float, val right: Float)

/** Size the frames are sampled at: fine enough that a bar is measured to about 1%. */
private const val BAR_SAMPLE_W = 160
private const val BAR_SAMPLE_H = 90


/**
 * Finds black bars burned into a (small) frame, side by side, or null when the frame is
 * too dark to judge. A row or column counts as bar when nearly all of it is near-black:
 * re-encoded trailers (YouTube) have noisy, not quite black bars, sometimes with a small
 * logo in them, and their bars are often thicker on one side than the other.
 */
private fun measureBars(frame: Bitmap): Bars? {
    val w = frame.width
    val h = frame.height
    val pixels = IntArray(w * h)
    frame.getPixels(pixels, 0, w, 0, 0, w, h)
    fun luma(c: Int) = (AndroidColor.red(c) * 3 + AndroidColor.green(c) * 6 + AndroidColor.blue(c)) / 10
    fun dark(count: Int, at: (Int) -> Int): Boolean {
        var bright = 0
        var sum = 0
        for (i in 0 until count) {
            val l = luma(at(i))
            sum += l
            if (l >= 40) bright++
        }
        return bright <= count / 16 && sum < count * 30
    }
    fun darkRow(y: Int) = dark(w) { x -> pixels[y * w + x] }
    fun darkColumn(x: Int) = dark(h) { y -> pixels[y * w + x] }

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

    // One more line on each side with a bar covers the soft edge between bar and picture.
    // No side crops more than 20%, and no more than 30% in all along either axis.
    fun side(n: Int, of: Int) = if (n == 0) 0f else ((n + 1).toFloat() / of).coerceAtMost(0.2f)
    var t = side(top, h); var b = side(bottom, h)
    var l = side(left, w); var r = side(right, w)
    if (t + b > 0.3f) { val k = 0.3f / (t + b); t *= k; b *= k }
    if (l + r > 0.3f) { val k = 0.3f / (l + r); l *= k; r *= k }
    return Bars(t, b, l, r)
}

@Composable
private fun BackdropImage(url: String, modifier: Modifier) {
    AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier)
}
