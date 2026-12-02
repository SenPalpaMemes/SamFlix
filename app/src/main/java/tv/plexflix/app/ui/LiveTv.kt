package tv.plexflix.app.ui

import android.content.Context
import android.media.MediaCodecList
import android.util.Log
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import tv.plexflix.app.App
import tv.plexflix.app.data.PlexException
import tv.plexflix.app.data.Capture
import tv.plexflix.app.data.Channel
import tv.plexflix.app.data.LiveTvSource
import tv.plexflix.app.data.Program
import tv.plexflix.app.data.Recordings
import tv.plexflix.app.data.Tuned
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

private const val MIN = 60_000L
private const val HALF_HOUR = 30 * MIN
/** Width of the guide: two hours. */
private const val WINDOW = 4 * HALF_HOUR
/** Guide data is fetched this far ahead at a time. */
private const val FETCH_SPAN = 8 * 60 * MIN
/** Pause before the preview tunes the highlighted channel, so scrolling past doesn't tune each one. */
private const val TUNE_DELAY = 700L
/** Sitting on a channel this long goes full screen. */
private const val HOVER_FULLSCREEN = 20_000L

private val ChannelColumn = 150.dp
private val RowHeight = 48.dp
private val PreviewWidth = 352.dp
private val RecordRed = Color(0xFFE5303A)

private fun floorHalfHour(t: Long): Long = t - Math.floorMod(t, HALF_HOUR)

/**
 * Live TV: a preview of the highlighted channel at the top left with what's on beside it,
 * and the guide below. The remote moves through the guide; the preview tunes a channel
 * once you settle on it, and goes full screen after [HOVER_FULLSCREEN] or on OK. Full
 * screen, up and down change channel and Back returns to the guide.
 */
@Composable
fun LiveTvScreen(onFullscreen: (Boolean) -> Unit) {
    val app = app()
    val ctx = LocalContext.current
    val live = app.liveTv
    val scope = rememberCoroutineScope()

    var source by remember { mutableStateOf(live.source) }
    var channels by remember { mutableStateOf(live.cachedChannels) }
    var guide by remember { mutableStateOf(live.cachedGuide) }
    var recordings by remember { mutableStateOf(Recordings.NONE) }
    var loadedUntil by remember { mutableLongStateOf(if (live.cachedGuide.isEmpty()) 0L else live.cachedAt + FETCH_SPAN) }
    var error by remember { mutableStateOf<String?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }

    // Guide position: the highlighted channel, the time the highlight is anchored to,
    // and the first half hour on screen.
    var row by remember { mutableIntStateOf(0) }
    var focusTime by remember { mutableLongStateOf(now) }
    var windowStart by remember { mutableLongStateOf(floorHalfHour(now)) }
    var guideFocused by remember { mutableStateOf(false) }
    var fullscreen by remember { mutableStateOf(false) }
    var banner by remember { mutableIntStateOf(0) } // bumped to show the channel banner

    val player = remember { LivePlayer(ctx, app, scope) }
    LaunchedEffect(recordings) { player.recordings = recordings }
    DisposableEffect(Unit) {
        onDispose {
            player.release()
            onFullscreen(false)
        }
    }
    LaunchedEffect(fullscreen) { onFullscreen(fullscreen) }

    suspend fun fetchGuide(src: LiveTvSource, from: Long, to: Long) {
        val more = live.guide(src, from, to)
        guide = (guide.keys + more.keys).associateWith { id ->
            ((guide[id] ?: emptyList()) + (more[id] ?: emptyList()))
                .distinctBy { it.startMs }.sortedBy { it.startMs }
        }
        loadedUntil = maxOf(loadedUntil, to)
        live.cachedGuide = guide
    }

    // Load (or refresh) everything; the guide from last time shows meanwhile.
    var reloadGuide by remember { mutableIntStateOf(0) }
    LaunchedEffect(reloadGuide) {
        try {
            val src = live.source ?: live.discover()
            if (src == null) {
                error = "Live TV isn't available on this server for your account."
                return@LaunchedEffect
            }
            source = src
            val start = System.currentTimeMillis()
            coroutineScope {
                val ch = async { live.channels(src) }
                val g = async { live.guide(src, start - HALF_HOUR, start + FETCH_SPAN) }
                val r = async { live.recordings() }
                channels = ch.await()
                guide = g.await()
                recordings = r.await()
            }
            loadedUntil = start + FETCH_SPAN
            live.cachedChannels = channels
            live.cachedGuide = guide
            live.cachedAt = start
            Log.i("SamFlix", "Live TV guide: ${channels.size} channels, ${guide.values.sumOf { it.size }} programmes")
            if (channels.isEmpty()) error = "No channels are turned on for Live TV on this server."
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("SamFlix", "Live TV guide failed: ${e.message}")
            if (channels.isEmpty()) error = tv.plexflix.app.data.friendlyError(e, "Couldn't load the TV guide.")
        }
        // Keep the clock, the recordings and the guide current.
        var minutes = 0
        while (true) {
            delay(MIN)
            now = System.currentTimeMillis()
            if (windowStart < floorHalfHour(now)) windowStart = floorHalfHour(now)
            if (focusTime < now) focusTime = now
            minutes++
            runCatching { recordings = live.recordings() } // recordings starting and ending change what tuners are free
            if (minutes % 30 == 0) source?.let { src -> runCatching { fetchGuide(src, now - HALF_HOUR, now + FETCH_SPAN) } }
        }
    }

    // Fetch more of the guide before scrolling reaches the end of what's loaded.
    LaunchedEffect(windowStart, loadedUntil) {
        val src = source ?: return@LaunchedEffect
        if (loadedUntil in 1 until windowStart + WINDOW + 2 * HALF_HOUR) {
            runCatching { fetchGuide(src, loadedUntil, loadedUntil + FETCH_SPAN) }
        }
    }

    val channel = channels.getOrNull(row.coerceIn(0, (channels.size - 1).coerceAtLeast(0)))
    fun programsOf(c: Channel) = live.programsFor(c, guide)
    fun selected(c: Channel?): Program? {
        if (c == null) return null
        val anchor = maxOf(focusTime, now)
        val list = programsOf(c)
        return list.firstOrNull { it.startMs <= anchor && it.endMs > anchor } ?: list.firstOrNull { it.startMs >= anchor }
    }
    val sel = selected(channel)

    /** Keeps the highlighted programme on screen, never showing the past. */
    fun follow(anchor: Long) {
        val earliest = floorHalfHour(now)
        val a = maxOf(anchor, now)
        if (a >= windowStart + WINDOW - HALF_HOUR) windowStart = maxOf(earliest, floorHalfHour(a) - HALF_HOUR)
        else if (a < windowStart) windowStart = maxOf(earliest, floorHalfHour(a))
    }

    fun tuneNow(c: Channel?) {
        val src = source ?: return
        if (c != null) player.tune(src, c)
    }

    // Preview: tune the highlighted channel once the highlight settles on it.
    LaunchedEffect(channel?.key, guideFocused, source) {
        if (!guideFocused || fullscreen || channel == null) return@LaunchedEffect
        delay(TUNE_DELAY)
        tuneNow(channel)
    }
    // Sitting on a channel goes full screen.
    LaunchedEffect(row, focusTime, guideFocused, fullscreen) {
        if (!guideFocused || fullscreen || channel == null) return@LaunchedEffect
        delay(HOVER_FULLSCREEN)
        if (player.tunedKey == channel.key) {
            Log.i("SamFlix", "Live TV: full screen after sitting on ${channel.number} ${channel.name}")
            fullscreen = true
            banner++
        }
    }
    // Full screen: changing channel tunes after a shorter pause (flipping past a channel
    // doesn't tune it).
    LaunchedEffect(channel?.key, fullscreen) {
        if (!fullscreen || channel == null) return@LaunchedEffect
        delay(600)
        tuneNow(channel)
    }

    val guideFocus = remember { FocusRequester() }
    val fullFocus = remember { FocusRequester() }
    var wasFullscreen by remember { mutableStateOf(false) }
    LaunchedEffect(fullscreen) {
        // Back from full screen lands on the guide; opening the tab leaves focus on the tab bar.
        runCatching { if (fullscreen) fullFocus.requestFocus() else if (wasFullscreen) guideFocus.requestFocus() }
        wasFullscreen = fullscreen
    }
    BackHandler(enabled = fullscreen) { fullscreen = false }

    val listState = rememberLazyListState()
    LaunchedEffect(row) {
        // Keep the highlighted channel second from the top, so the next one is in view.
        if (channels.isNotEmpty()) listState.scrollToItem((row - 1).coerceAtLeast(0))
    }

    val lowRam = app.lowRam
    BoxWithConstraints(Modifier.fillMaxSize().background(Palette.Bg)) {
        val previewHeight = PreviewWidth * 9f / 16f
        val top = NavHeight + 6.dp
        val guideTop = top + previewHeight + 14.dp

        // ---- what's on (beside the preview)
        Column(
            Modifier.padding(start = Gutter + PreviewWidth + 22.dp, top = top, end = Gutter).height(previewHeight),
        ) {
            ProgramInfo(channel, sel, now, recordings)
        }

        // ---- the guide
        when {
            channels.isEmpty() && error != null -> Column(Modifier.padding(start = Gutter, top = guideTop + 20.dp)) {
                T(error.orEmpty(), color = Palette.Dim)
                Spacer(Modifier.height(12.dp))
                Pill("Try again") { error = null; reloadGuide++ }
            }
            channels.isEmpty() -> T(
                "Loading the TV guide…", Modifier.padding(start = Gutter, top = guideTop + 20.dp), color = Palette.Dim,
            )
            else -> Column(
                Modifier.padding(top = guideTop).fillMaxSize()
                    .focusRequester(guideFocus)
                    .onFocusChanged { guideFocused = it.isFocused }
                    .onKeyEvent { e ->
                        if (e.type != KeyEventType.KeyDown || fullscreen) return@onKeyEvent false
                        val list = channel?.let { programsOf(it) }.orEmpty()
                        // Holding a key moves at a readable pace, not at the remote's repeat rate.
                        if (throttled(e)) return@onKeyEvent true
                        when (e.key) {
                            Key.DirectionDown -> { if (row < channels.size - 1) row++; true }
                            Key.DirectionUp -> if (row > 0) { row--; true } else false // up to the tab bar
                            Key.PageDown, Key.ChannelDown -> { row = (row + 6).coerceAtMost(channels.size - 1); true }
                            Key.PageUp, Key.ChannelUp -> { row = (row - 6).coerceAtLeast(0); true }
                            Key.DirectionRight -> {
                                val next = sel?.let { s -> list.firstOrNull { it.startMs >= s.endMs } }
                                focusTime = next?.startMs ?: (maxOf(focusTime, now) + HALF_HOUR)
                                follow(focusTime)
                                true
                            }
                            Key.DirectionLeft -> {
                                val prev = sel?.let { s -> list.lastOrNull { it.endMs <= s.startMs && it.endMs > now } }
                                focusTime = when {
                                    prev != null -> maxOf(prev.startMs, now)
                                    sel != null && sel.startMs <= now -> now
                                    else -> maxOf(now, focusTime - HALF_HOUR)
                                }
                                follow(focusTime)
                                true
                            }
                            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                                tuneNow(channel)
                                fullscreen = true
                                banner++
                                true
                            }
                            else -> false
                        }
                    }
                    .focusable(),
            ) {
                BoxWithConstraints(Modifier.fillMaxWidth().padding(start = Gutter, end = Gutter)) {
                    val gridWidth = maxWidth - ChannelColumn
                    val perMs = gridWidth.value / WINDOW
                    fun x(t: Long): Dp = ((t - windowStart).coerceIn(0, WINDOW) * perMs).dp
                    Column {
                        TimeHeader(windowStart, now, gridWidth, ::x)
                        Box {
                            LazyColumn(state = listState, userScrollEnabled = false) {
                                items(channels.size, key = { "$it:${channels[it].key}" }) { i ->
                                    val c = channels[i]
                                    GuideRow(
                                        c, programsOf(c), windowStart, now, gridWidth, ::x,
                                        selected = if (i == row) sel else null,
                                        rowSelected = i == row,
                                        focused = guideFocused,
                                        tuned = player.tunedKey == c.key,
                                        recordings = recordings,
                                    )
                                }
                            }
                            // "Now": the past part of the current programmes is shaded.
                            if (now > windowStart) {
                                Box(
                                    Modifier.padding(start = ChannelColumn).width(x(now)).fillMaxHeight()
                                        .background(Palette.Bg.copy(alpha = 0.35f))
                                )
                                Box(Modifier.padding(start = ChannelColumn + x(now)).width(2.dp).fillMaxHeight().background(Palette.Accent))
                            }
                        }
                    }
                }
            }
        }

        // ---- the picture: preview at the top left, growing to full screen
        val f by animateFloatAsState(if (fullscreen) 1f else 0f, tween(if (lowRam) 0 else 280), label = "live")
        Box(
            Modifier
                .offset(lerp(Gutter, 0.dp, f), lerp(top, 0.dp, f))
                .size(lerp(PreviewWidth, maxWidth, f), lerp(previewHeight, maxHeight, f))
                .clip(RoundedCornerShape(lerp(6.dp, 0.dp, f)))
                .background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            // A bare SurfaceView, sized to the picture: unlike PlayerView it can never take
            // the remote's focus (which swallowed a key press each time a channel started).
            AndroidView(
                factory = { c ->
                    SurfaceView(c).apply {
                        isFocusable = false
                        isFocusableInTouchMode = false
                        keepScreenOn = true
                        player.exo.setVideoSurfaceView(this)
                    }
                },
                modifier = Modifier.aspectRatio(player.aspect).focusProperties { canFocus = false },
            )
            val status = player.status
            when {
                status != null -> StatusCard(player.statusChannel, status, working = player.working, big = f > 0.5f)
                player.tunedKey == null && !guideFocused ->
                    T("Press down to browse channels", Modifier.padding(16.dp), size = 13.sp, color = Color(0xFF9A9AA2))
            }
        }

        // ---- full screen: banner with a scrubber and what's next, and the remote
        if (fullscreen) {
            var showBanner by remember { mutableStateOf(true) }
            // Holding left/right: where the scrub has got to (committed on release).
            var scrubTarget by remember { mutableStateOf<Long?>(null) }
            var scrubLast by remember { mutableLongStateOf(0L) }
            var tick by remember { mutableIntStateOf(0) }
            LaunchedEffect(banner, row) {
                showBanner = true
                delay(6_000)
                showBanner = false
            }
            LaunchedEffect(Unit) { while (true) { delay(500); tick++ } }
            Box(
                Modifier.fillMaxSize()
                    .focusRequester(fullFocus)
                    .onKeyEvent { e ->
                        val native = e.nativeKeyEvent
                        val isLeftRight = e.key == Key.DirectionLeft || e.key == Key.DirectionRight
                        if (e.type == KeyEventType.KeyUp) {
                            if (isLeftRight && scrubTarget != null) {
                                player.seekTo(scrubTarget!!)
                                scrubTarget = null
                                banner++
                                return@onKeyEvent true
                            }
                            return@onKeyEvent isLeftRight
                        }
                        if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                        if (!isLeftRight && throttled(e)) return@onKeyEvent true
                        when (e.key) {
                            // Up/down: the first press brings the banner up; with it up, they change
                            // channel (up is the next channel in the list). The remote's own
                            // channel buttons always change channel.
                            Key.DirectionUp, Key.DirectionDown, Key.ChannelUp, Key.ChannelDown -> {
                                val dedicated = e.key == Key.ChannelUp || e.key == Key.ChannelDown
                                if ((showBanner || dedicated) && channels.isNotEmpty()) {
                                    val step = if (e.key == Key.DirectionUp || e.key == Key.ChannelUp) 1 else -1
                                    row = (row + step + channels.size) % channels.size
                                    focusTime = now
                                }
                                banner++
                                true
                            }
                            Key.DirectionLeft, Key.DirectionRight -> {
                                val forward = e.key == Key.DirectionRight
                                if (native.repeatCount == 0) {
                                    // A press: 10 seconds (forward stops at live).
                                    player.seekTo(player.positionMs() + if (forward) 10_000 else -10_000)
                                } else {
                                    // Held: scrub, faster the longer it's held.
                                    val held = native.eventTime - native.downTime
                                    val dt = (native.eventTime - scrubLast).coerceIn(0L, 250L)
                                    val speed = 15f + 45f * (held / 2_500f).coerceIn(0f, 1f)
                                    val from = scrubTarget ?: player.positionMs()
                                    scrubTarget = (from + (if (forward) 1 else -1) * (speed * dt).toLong())
                                        .coerceIn(player.earliestMs(), System.currentTimeMillis())
                                }
                                scrubLast = native.eventTime
                                banner++
                                true
                            }
                            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                                when {
                                    player.status != null && player.tunedKey == channel?.key -> source?.let { src -> channel?.let { player.retune(src, it) } }
                                    showBanner && player.behindMs() > 0 -> player.goLive() // OK on the banner: back to live
                                }
                                banner++
                                true
                            }
                            else -> false
                        }
                    }
                    .focusable(),
            ) {
                if ((showBanner || scrubTarget != null) && channel != null) {
                    val refresh = tick // re-read the position twice a second
                    if (refresh < 0) return@Box
                    val position = scrubTarget ?: player.positionMs()
                    val list = programsOf(channel)
                    val showing = list.firstOrNull { it.airingAt(position) } ?: selected(channel)
                    val next = list.filter { it.startMs >= (showing?.endMs ?: now) }.take(2)
                    Box(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                            .background(Color(0xD9000000)).padding(horizontal = Gutter, vertical = 20.dp)
                    ) {
                        CompositionLocalOverVideo {
                            Column {
                                ProgramInfo(channel, showing, now, recordings, compact = true)
                                LiveScrubber(
                                    showing, position, player.earliestMs(), System.currentTimeMillis(), scrubbing = scrubTarget != null,
                                    behindMs = (player.liveEdgeMs() - position - LivePlayer.LIVE_SLACK).coerceAtLeast(0L),
                                )
                                if (next.isNotEmpty()) {
                                    T(
                                        "Next   " + next.joinToString("     ") { "${timeOf(it.startMs)}  ${it.title}" },
                                        Modifier.padding(top = 8.dp), size = 13.sp, color = Palette.Dim, maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * The programme's timeline in the full-screen banner: what has aired, what can be
 * rewound to (shaded), where the picture is, and how far behind live.
 */
@Composable
private fun LiveScrubber(p: Program?, positionMs: Long, earliestMs: Long, now: Long, scrubbing: Boolean, behindMs: Long) {
    val start = p?.startMs ?: (now - HALF_HOUR)
    val end = p?.endMs?.coerceAtLeast(now) ?: (now + HALF_HOUR)
    fun f(t: Long) = ((t - start).toFloat() / (end - start)).coerceIn(0f, 1f)
    val behind = behindMs
    Column(Modifier.padding(top = 10.dp).fillMaxWidth()) {
        BoxWithConstraints(Modifier.fillMaxWidth().height(14.dp)) {
            val w = maxWidth
            val track = Modifier.align(Alignment.CenterStart).height(5.dp).clip(RoundedCornerShape(3.dp))
            Box(track.fillMaxWidth().background(Color.White.copy(alpha = 0.18f)))
            // Aired so far, and the part of it that can be rewound to.
            Box(track.width(w * f(now)).background(Color.White.copy(alpha = 0.22f)))
            val from = maxOf(earliestMs, start)
            if (from < now) {
                Box(track.offset(x = w * f(from)).width(w * (f(now) - f(from))).background(Color.White.copy(alpha = 0.45f)))
            }
            Box(track.offset(x = w * f(from).coerceAtMost(f(positionMs))).width(w * (f(positionMs) - f(from)).coerceAtLeast(0f)).background(Palette.Accent))
            // Where the picture is.
            Box(
                Modifier.align(Alignment.CenterStart).offset(x = w * f(positionMs) - 7.dp)
                    .size(if (scrubbing) 16.dp else 14.dp).clip(CircleShape).background(Color.White)
            )
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            T(timeOf(start), size = 12.sp, color = Palette.Dim)
            Spacer(Modifier.weight(1f))
            if (behind > 0) {
                val s = behind / 1000
                T((if (s >= 3600) "−%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "−%d:%02d".format(s / 60, s % 60)) +
                    if (!scrubbing) "   ·   OK: back to live" else "", size = 13.sp, weight = FontWeight.SemiBold)
            } else {
                Box(Modifier.padding(end = 6.dp).size(8.dp).clip(CircleShape).background(RecordRed))
                T("LIVE", size = 13.sp, weight = FontWeight.Bold)
            }
            Spacer(Modifier.weight(1f))
            T(timeOf(end), size = 12.sp, color = Palette.Dim)
        }
    }
}

/** Last time a held key was let through (see [throttled]). */
private var lastRepeatMs = 0L

/**
 * True for a key repeat (the key held down) that comes sooner than [HOLD_STEP_MS] after
 * the last one let through: holding up or down then steps through channels at a pace
 * that can be read, rather than at the remote's repeat rate.
 */
private fun throttled(e: androidx.compose.ui.input.key.KeyEvent): Boolean {
    val native = e.nativeKeyEvent
    if (native.repeatCount == 0) {
        lastRepeatMs = native.eventTime
        return false
    }
    if (native.eventTime - lastRepeatMs < HOLD_STEP_MS) return true
    lastRepeatMs = native.eventTime
    return false
}

private const val HOLD_STEP_MS = 320L

/**
 * What's happening with the picture, over it: the channel's logo and name with a spinner
 * while it tunes, or the problem if it couldn't.
 */
@Composable
private fun StatusCard(channel: Channel?, text: String, working: Boolean, big: Boolean) {
    val app = app()
    val spin = rememberInfiniteTransition(label = "tuning")
    val angle by spin.animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "angle")
    val scale = if (big) 1f else 0.72f
    Row(
        Modifier
            .clip(RoundedCornerShape(14.dp * scale))
            .background(Color(0xE6121216))
            .padding(horizontal = 22.dp * scale, vertical = 16.dp * scale),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val ring = 44.dp * scale
        if (working) {
            Canvas(Modifier.size(ring)) {
                val stroke = 5.dp.toPx() * scale
                drawArc(Color(0x33FFFFFF), 0f, 360f, false, style = Stroke(stroke))
                drawArc(Color.White, angle, 100f, false, style = Stroke(stroke, cap = StrokeCap.Round))
            }
        } else {
            Box(Modifier.size(ring).clip(CircleShape).background(Color(0xFFE5484D)), contentAlignment = Alignment.Center) {
                T("!", size = 24.sp * scale, color = Color.White, weight = FontWeight.Black)
            }
        }
        Spacer(Modifier.width(16.dp * scale))
        if (channel?.thumb != null) {
            AsyncImage(
                model = app.plex.image(channel.thumb, 160, 80),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(72.dp * scale, 40.dp * scale),
            )
            Spacer(Modifier.width(14.dp * scale))
        }
        Column {
            if (channel != null) {
                T(channel.name, size = 24.sp * scale, color = Color.White, weight = FontWeight.Bold, maxLines = 1)
            }
            T(text, size = 16.sp * scale, color = Color(0xFFEDEDED), weight = FontWeight.SemiBold, maxLines = 2)
        }
    }
}

/** Text in the full-screen banner is always light, whatever the theme. */
@Composable
private fun CompositionLocalOverVideo(content: @Composable () -> Unit) {
    androidx.compose.runtime.CompositionLocalProvider(LocalTextOverVideo provides true) { content() }
}

@Composable
private fun TimeHeader(windowStart: Long, now: Long, gridWidth: Dp, x: (Long) -> Dp) {
    val fmt = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    Box(Modifier.fillMaxWidth().height(24.dp)) {
        T(dayLabel(windowStart, now), Modifier.width(ChannelColumn), size = 12.sp, color = Palette.Dim, weight = FontWeight.SemiBold, maxLines = 1)
        var t = windowStart
        while (t < windowStart + WINDOW) {
            T(fmt.format(Date(t)), Modifier.padding(start = ChannelColumn + x(t) + 6.dp), size = 12.sp, color = Palette.Dim, maxLines = 1)
            t += HALF_HOUR
        }
    }
}

private fun dayLabel(t: Long, now: Long): String {
    val a = Calendar.getInstance().apply { timeInMillis = t }
    val b = Calendar.getInstance().apply { timeInMillis = now }
    val days = ((a.get(Calendar.YEAR) - b.get(Calendar.YEAR)) * 366) + a.get(Calendar.DAY_OF_YEAR) - b.get(Calendar.DAY_OF_YEAR)
    return when (days) {
        0 -> "Today"
        1 -> "Tomorrow"
        else -> java.text.SimpleDateFormat("EEE d MMM", java.util.Locale.getDefault()).format(Date(t))
    }
}

@Composable
private fun GuideRow(
    channel: Channel,
    programs: List<Program>,
    windowStart: Long,
    now: Long,
    gridWidth: Dp,
    x: (Long) -> Dp,
    selected: Program?,
    rowSelected: Boolean,
    focused: Boolean,
    tuned: Boolean,
    recordings: Recordings,
) {
    val app = app()
    val windowEnd = windowStart + WINDOW
    Row(Modifier.fillMaxWidth().height(RowHeight).padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        // Channel: number and logo (or name).
        Row(
            Modifier.width(ChannelColumn).fillMaxHeight().padding(end = 6.dp).clip(RoundedCornerShape(4.dp))
                .background(if (rowSelected) Palette.Chip else Color.Transparent).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (tuned) Box(Modifier.padding(end = 5.dp).size(6.dp).clip(CircleShape).background(Palette.Accent))
            T(channel.number, Modifier.width(38.dp), size = 13.sp, weight = FontWeight.SemiBold, maxLines = 1)
            if (channel.thumb != null) {
                AsyncImage(
                    model = app.plex.image(channel.thumb, 120, 60),
                    contentDescription = channel.name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(64.dp, 30.dp),
                )
            } else {
                T(channel.name, size = 12.sp, color = Palette.Dim, maxLines = 1)
            }
        }
        Box(Modifier.width(gridWidth).fillMaxHeight().clip(RoundedCornerShape(0.dp))) {
            val visible = programs.filter { it.endMs > windowStart && it.startMs < windowEnd }
            if (visible.isEmpty()) {
                Cell(
                    Modifier.fillMaxSize(), "No guide information", "", highlight = rowSelected && selected == null,
                    focused = focused, scheduled = false, recording = false, isNew = false, live = false,
                )
            }
            for (p in visible) {
                val start = x(maxOf(p.startMs, windowStart))
                val width = x(minOf(p.endMs, windowEnd)) - start
                Cell(
                    Modifier.offset(x = start).width(width).fillMaxHeight(),
                    p.title,
                    if (p.startMs <= now) p.episode else listOf(timeOf(p.startMs), p.episode).filter { it.isNotEmpty() }.joinToString("  ·  "),
                    highlight = p == selected, focused = focused,
                    scheduled = recordings.scheduled(p), recording = recordings.recording(p) && p.airingAt(now),
                    isNew = p.isNew, live = p.airingAt(now),
                )
            }
        }
    }
}

private fun timeOf(t: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(t))

@Composable
private fun Cell(
    modifier: Modifier,
    title: String,
    sub: String,
    highlight: Boolean,
    focused: Boolean,
    scheduled: Boolean,
    recording: Boolean,
    isNew: Boolean,
    live: Boolean,
) {
    val bg = when {
        highlight && focused -> Palette.Focus
        highlight -> Palette.Chip.copy(alpha = 0.5f)
        else -> Palette.Surface.copy(alpha = if (live) 1f else 0.75f)
    }
    val ink = if (highlight && focused) Palette.OnFocus else Palette.Ink
    Box(modifier.padding(end = 2.dp).clip(RoundedCornerShape(4.dp)).background(bg).padding(horizontal = 8.dp), contentAlignment = Alignment.CenterStart) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (recording) RecBadge("REC") else if (scheduled) RecDot()
                if (isNew) T("NEW ", size = 9.sp, color = if (highlight && focused) Palette.OnFocus else Palette.Accent, weight = FontWeight.Bold, maxLines = 1)
                T(title, size = 13.sp, color = ink, weight = FontWeight.SemiBold, maxLines = 1)
            }
            if (sub.isNotEmpty()) T(sub, size = 11.sp, color = if (highlight && focused) Palette.OnFocus.copy(alpha = 0.75f) else Palette.Dim, maxLines = 1)
        }
    }
}

@Composable
private fun RecDot() {
    Box(Modifier.padding(end = 5.dp).size(8.dp).clip(CircleShape).background(RecordRed))
}

@Composable
private fun RecBadge(text: String) {
    Box(Modifier.padding(end = 5.dp).clip(RoundedCornerShape(3.dp)).background(RecordRed).padding(horizontal = 4.dp, vertical = 1.dp)) {
        T(text, size = 9.sp, color = Color.White, weight = FontWeight.Bold, maxLines = 1)
    }
}

/** Channel, programme, time and recording state, beside the preview or in the full-screen banner. */
@Composable
private fun ProgramInfo(channel: Channel?, p: Program?, now: Long, recordings: Recordings, compact: Boolean = false) {
    if (channel == null) return
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            T("${channel.number}  ${channel.name}", size = 13.sp, color = Palette.Dim, weight = FontWeight.SemiBold, maxLines = 1)
            if (channel.hd) T("  HD", size = 11.sp, color = Palette.Dim, weight = FontWeight.Bold)
        }
        Spacer(Modifier.height(4.dp))
        if (p == null) {
            T("No guide information", size = 20.sp, weight = FontWeight.Bold, maxLines = 1)
            return@Column
        }
        T(p.title, size = if (compact) 24.sp else 22.sp, weight = FontWeight.Bold, maxLines = 1)
        if (p.episode.isNotEmpty() || p.year > 0) {
            T(listOf(p.episode, if (p.year > 0) p.year.toString() else "").filter { it.isNotEmpty() }.joinToString("  ·  "),
                size = 14.sp, maxLines = 1)
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            val airing = p.airingAt(now)
            val time = "${timeOf(p.startMs)} – ${timeOf(p.endMs)}"
            val extra = if (airing) "${((p.endMs - now) / MIN).coerceAtLeast(1)} min left" else dayLabel(p.startMs, now)
            T("$time  ·  $extra", size = 13.sp, color = Palette.Dim, maxLines = 1)
            if (recordings.recording(p) && airing) {
                Spacer(Modifier.width(10.dp)); RecBadge("REC"); T("Recording", size = 12.sp, color = RecordRed, weight = FontWeight.SemiBold)
            } else if (recordings.scheduled(p)) {
                Spacer(Modifier.width(10.dp)); RecDot(); T("Recording scheduled", size = 12.sp, color = RecordRed, weight = FontWeight.SemiBold)
            } else if (p.hasRule) {
                Spacer(Modifier.width(10.dp)); T("Series recording", size = 12.sp, color = Palette.Dim)
            }
            if (p.isNew) { Spacer(Modifier.width(10.dp)); T("NEW", size = 11.sp, color = Palette.Accent, weight = FontWeight.Bold) }
        }
        if (p.airingAt(now)) {
            Box(Modifier.padding(top = 6.dp).width(220.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(Palette.Chip)) {
                val done = ((now - p.startMs).toFloat() / (p.endMs - p.startMs)).coerceIn(0f, 1f)
                Box(Modifier.fillMaxWidth(done).fillMaxHeight().background(Palette.Accent))
            }
        }
        if (p.summary.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            T(p.summary, size = 13.sp, color = Palette.Dim, maxLines = if (compact) 2 else 3, lineHeight = 18.sp)
        }
    }
}

/**
 * The one player behind the preview and full screen.
 *
 * Changing channel tunes the new one while the old keeps playing, switches over, and
 * only then frees the old tuner (as Plex's own apps do), so nothing waits on the
 * release. If the server has no tuner free, the old one is released first and the tune
 * tried again. A watchdog gets a stalled stream moving again. Within the server's
 * capture buffer the picture can be rewound (to the start of a show that's recording).
 */
@Stable
private class LivePlayer(ctx: Context, private val app: App, private val scope: CoroutineScope) {
    val exo: ExoPlayer = ExoPlayer.Builder(
        ctx,
        DefaultRenderersFactory(ctx).setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON).setEnableDecoderFallback(true),
    ).setLoadControl(
        // Start as soon as a second of picture is in; after a stall, wait for a bit more
        // so it doesn't stutter straight back into one.
        DefaultLoadControl.Builder().setBufferDurationsMs(15_000, 40_000, 1_000, 3_000).build()
    ).build()

    var status by mutableStateOf<String?>(null)
        private set
    /** The channel [status] is about (shown with its logo and name). */
    var statusChannel by mutableStateOf<Channel?>(null)
        private set
    /** True while something's in hand (tuning, going back): a spinner rather than a warning. */
    var working by mutableStateOf(false)
        private set
    var tunedKey by mutableStateOf<String?>(null)
        private set
    /** Width / height of the picture, for sizing the video surface. */
    var aspect by mutableStateOf(16f / 9f)
        private set
    /** What can be rewound to (null: only since tuning). */
    var capture by mutableStateOf<Capture?>(null)
        private set
    /** Wall-clock time of position 0 of the current stream. */
    var streamStartMs by mutableLongStateOf(0L)
        private set
    /** When this channel was tuned (the start of what can be rewound without a capture). */
    var tunedAtMs by mutableLongStateOf(0L)
        private set

    /** Recordings in progress (they hold tuners); kept current by the screen. */
    var recordings: Recordings = Recordings.NONE
    /** Set once the server has refused a second tuner: from then on, release before tuning. */
    private var oneTunerFree = false

    /** The session on screen (or about to be). */
    private var tuned: Tuned? = null
    private var source: LiveTvSource? = null
    /** Every session tuned and not yet stopped: each holds a tuner until it is. */
    private val open = mutableListOf<Tuned>()
    /** Stops in flight; the next tune waits for them so their tuners are free. */
    private val stopping = mutableListOf<Job>()
    /** The channel asked for most recently, and a count of asks (a newer ask supersedes). */
    private var wanted: Pair<LiveTvSource, Channel>? = null
    private var wantVersion = 0
    /** Works through channel changes one at a time; never cancelled half-way through a tune. */
    private var worker: Job? = null
    private var heartbeat: Job? = null
    private var watchdog: Job? = null
    private var tuneStartedMs = 0L
    private var firstFrameLogged = false
    private var lastAutoRetuneMs = 0L
    /** Set once the screen has gone: a tune that finishes after that is stopped at once. */
    private var closed = false
    private val mpeg2 = hasDecoder("video/mpeg2")
    private val hevc = hasDecoder("video/hevc")

    init {
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) {
                    status = null
                    working = false
                    if (!firstFrameLogged && tuned != null) {
                        firstFrameLogged = true
                        Log.i("SamFlix", "Live TV: ${tuned?.channel?.number} playing ${System.currentTimeMillis() - tuneStartedMs} ms after the switch")
                    }
                }
            }

            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.width > 0 && size.height > 0) aspect = size.width * size.pixelWidthHeightRatio / size.height
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.w("SamFlix", "Live TV playback error: ${error.errorCodeName} ${error.message}")
                if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                    exo.seekToDefaultPosition()
                    exo.prepare()
                    return
                }
                // Re-tune on its own, unless that's just been tried and failed again.
                val src = source
                val ch = tuned?.channel
                val now = System.currentTimeMillis()
                if (src != null && ch != null && now - lastAutoRetuneMs > AUTO_RETUNE_GAP) {
                    lastAutoRetuneMs = now
                    retune(src, ch)
                } else {
                    working = false
                    status = "Lost the picture. Press OK to try again."
                }
            }
        })
    }

    fun tune(src: LiveTvSource, channel: Channel) {
        if (tunedKey == channel.key && status == null) return
        start(src, channel)
    }

    /** Tunes [channel] again from scratch (OK on an error, or a stream that won't recover). */
    fun retune(src: LiveTvSource, channel: Channel) {
        // The broken session is let go first; its tuner is needed for the new one.
        tuned?.let {
            tuned = null
            exo.stop()
            stopAsync(it)
        }
        start(src, channel)
    }

    private fun start(src: LiveTvSource, channel: Channel) {
        source = src
        tunedKey = channel.key
        status = "Tuning…"
        statusChannel = channel
        working = true
        tuneStartedMs = System.currentTimeMillis()
        wanted = src to channel
        wantVersion++
        if (worker?.isActive != true) worker = scope.launch { switchLoop() }
    }

    /**
     * Tunes whatever channel is wanted, one change at a time, until it's the one playing.
     * Flipping faster than the tuner can follow just skips the channels flipped past.
     */
    private suspend fun switchLoop() {
        while (true) {
            val (src, channel) = wanted ?: return
            val version = wantVersion
            heartbeat?.cancel()
            watchdog?.cancel()
            val old = tuned
            val t0 = System.currentTimeMillis()
            val t = try {
                // Not cancelled half-way: a session that started must be stopped again. It's
                // recorded as open the moment it exists, so leaving the screen mid-tune
                // still frees it (see [release]).
                withContext(NonCancellable) {
                    settleStops()
                    tuneWithTunerCount(src, channel, old, version).also { tunedNew ->
                        open += tunedNew
                        if (closed) stopAsync(tunedNew)
                    }
                }
            } catch (e: Superseded) {
                continue
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("SamFlix", "Live TV: couldn't tune ${channel.number} ${channel.name}: ${e.message}")
                if (version != wantVersion) continue
                working = false
                status = busyMessage(src, e)
                wanted = null
                return
            }
            Log.i("SamFlix", "Live TV: tuned ${channel.number} ${channel.name} in ${System.currentTimeMillis() - t0} ms" +
                (t.capture?.let { c -> ", capture ${((c.maxOffset - c.minOffset) / 60).toInt()} min" } ?: ""))
            tuned = t
            // Everything else is let go: the old channel, and anything left from earlier.
            open.filter { it !== t }.forEach { stopAsync(it) }
            if (version != wantVersion) continue // flipped on already: don't start this one
            wanted = null
            capture = t.capture
            tunedAtMs = System.currentTimeMillis()
            // Plex clients ask for a decision first; don't hold the picture up for long on it.
            val decision = withTimeoutOrNull(1_200) { app.liveTv.decision(t, mpeg2, hevc) }
            Log.i("SamFlix", "Live TV decision: ${decision ?: "no answer within 1.2 s, starting anyway"}")
            if (version != wantVersion) continue
            play(t, offsetSeconds = null)
            runHeartbeat(t)
            runWatchdog(t)
            return
        }
    }

    /** Thrown when a newer channel was asked for while this one was still being tuned. */
    private class Superseded : Exception()

    /** Frees [t]'s tuner in the background; the next tune waits for it. */
    private fun stopAsync(t: Tuned) {
        if (t !in open) return
        open.remove(t)
        // Never cut short: a stop abandoned half-way leaves the tuner held on the server
        // for minutes, and every tune after that finds none free.
        val job = app.scope.launch(start = CoroutineStart.LAZY) {
            withTimeoutOrNull(20_000) { app.liveTv.stop(t) } ?: Log.w("SamFlix", "Live TV: stopping ${t.channel.name} took over 20 s")
        }
        stopping += job
        job.invokeOnCompletion { scope.launch { stopping.remove(job) } }
        job.start()
    }

    /** Waits (a while) for stops in flight, so their tuners are free for the next tune. */
    private suspend fun settleStops() {
        if (stopping.isEmpty()) return
        withTimeoutOrNull(6_000) { stopping.toList().joinAll() }
    }

    /**
     * Tunes [channel] with the tuners there are. A channel that's recording shares the
     * recording's tuner, so it never needs another. Otherwise, with a tuner to spare the
     * new channel is tuned while the old one keeps playing (quickest); with none to
     * spare (e.g. two tuners, one recording) ours is released first and the tune retried
     * while the server frees it.
     */
    private suspend fun tuneWithTunerCount(src: LiveTvSource, channel: Channel, old: Tuned?, version: Int): Tuned {
        if (old == null || old !in open) return tuneRetrying(src, channel, version)
        val shares = recordings.recording(channel)
        val busy = recordings.channelsRecording.size
        val oldHoldsOwn = !recordings.recording(old.channel)
        val spare = src.tuners?.let { it - busy - (if (oldHoldsOwn) 1 else 0) }
        val releaseFirst = !shares && oldHoldsOwn && (oneTunerFree || (spare != null && spare <= 0))
        if (!releaseFirst) {
            try {
                return app.liveTv.tune(src, channel)
            } catch (e: Exception) {
                if (shares) throw e
                Log.w("SamFlix", "Live TV: no second tuner (${e.message}); releasing ours first from now on")
                oneTunerFree = true
            }
        } else {
            Log.i("SamFlix", "Live TV: no spare tuner (${src.tuners ?: "?"} tuners, $busy recording); releasing ours first")
        }
        if (version != wantVersion) throw Superseded()
        releaseNow(old)
        return tuneRetrying(src, channel, version)
    }

    private suspend fun releaseNow(old: Tuned) {
        if (tuned === old) tuned = null
        exo.stop()
        stopAsync(old)
        settleStops()
    }

    /**
     * The server can take a few seconds to free a tuner after a stop: try again for up to
     * about 5 s, waiting a little longer each time, unless another channel's wanted by then.
     */
    private suspend fun tuneRetrying(src: LiveTvSource, channel: Channel, version: Int): Tuned {
        var reclaimed = false
        for ((i, wait) in RETRY_WAITS.withIndex()) {
            try {
                return app.liveTv.tune(src, channel)
            } catch (e: Exception) {
                Log.w("SamFlix", "Live TV: tune attempt ${i + 1} failed (${e.message}); trying again in $wait ms")
            }
            // Half-way through: free any live session of this device's that the server still
            // has and this screen doesn't know about (from a crash, or a stop that got lost).
            if (!reclaimed && i >= 2) {
                reclaimed = true
                val n = app.liveTv.reclaimOrphans(open.map { it.sessionPath }.toSet())
                if (n > 0) Log.w("SamFlix", "Live TV: freed $n tuner session(s) left behind on the server")
            }
            delay(wait)
            if (version != wantVersion) throw Superseded()
        }
        return app.liveTv.tune(src, channel)
    }

    /**
     * Tells the server the session's still being watched: every 10 s, the first after 3,
     * with the wall-clock time since it started. Picks up the capture as it grows.
     */
    private fun runHeartbeat(t: Tuned) {
        heartbeat?.cancel()
        val started = System.currentTimeMillis()
        heartbeat = scope.launch {
            delay(3_000)
            while (isActive && tuned === t) {
                app.liveTv.keepAlive(t, System.currentTimeMillis() - started)?.let { if (tuned === t) capture = it }
                delay(10_000)
            }
        }
    }

    private fun busyMessage(src: LiveTvSource, e: Exception): String {
        val busy = recordings.channelsRecording.size
        val tuners = src.tuners
        return when {
            tuners != null && busy >= tuners -> "All $tuners tuners are recording. Channels being recorded can still be watched."
            e.message.orEmpty().contains("tuner", true) || e is PlexException ->
                "No tuner came free in time. Press OK to try again."
            else -> "Couldn't tune this channel. Press OK to try again."
        }
    }

    /** (Re)starts the stream of [t]; with [offsetSeconds], that far into the capture. */
    private fun play(t: Tuned, offsetSeconds: Long?) {
        firstFrameLogged = false
        if (offsetSeconds != null) tuneStartedMs = System.currentTimeMillis() // timed from the rewind
        val c = capture
        streamStartMs = if (offsetSeconds != null && c != null) ((c.startedAt + offsetSeconds) * 1000).toLong() else System.currentTimeMillis()
        val http = DefaultHttpDataSource.Factory()
            .setDefaultRequestProperties(app.plex.mediaHeaders())
            .setAllowCrossProtocolRedirects(true)
        val media = HlsMediaSource.Factory(http).setAllowChunklessPreparation(true)
            .createMediaSource(MediaItem.fromUri(app.liveTv.streamUrl(t, mpeg2, hevc, offsetSeconds)))
        exo.setMediaSource(media)
        exo.prepare()
        exo.playWhenReady = true
    }

    /** Wall-clock time of what's on screen. */
    fun positionMs(): Long = streamStartMs + exo.currentPosition

    /** Earliest time that can be rewound to. */
    fun earliestMs(): Long = capture?.seekableStartMs?.coerceAtMost(tunedAtMs) ?: tunedAtMs

    /** The newest picture available: the end of the stream so far. */
    fun liveEdgeMs(): Long {
        val d = exo.duration
        return if (d != C.TIME_UNSET && d > 0) streamStartMs + d else System.currentTimeMillis()
    }

    /**
     * How far behind live the picture is (0 when live). A live stream normally plays a
     * few segments back from its newest one; that much still counts as live.
     */
    fun behindMs(): Long = (liveEdgeMs() - positionMs() - LIVE_SLACK).coerceAtLeast(0L)

    /** Plays from wall-clock time [targetMs]: within the current stream if it can, else from the capture. */
    fun seekTo(targetMs: Long) {
        val t = tuned ?: return
        val edge = liveEdgeMs()
        val target = targetMs.coerceIn(earliestMs(), edge)
        if (edge - target < 2_000) {
            goLive()
            return
        }
        val inStream = target - streamStartMs
        val c = capture
        if (inStream >= 0 && (exo.duration == C.TIME_UNSET || inStream <= exo.duration)) {
            exo.seekTo(inStream)
        } else if (c != null) {
            val offset = ((target / 1000.0) - c.startedAt).toLong().coerceIn(c.minOffset.toLong(), c.maxOffset.toLong())
            Log.i("SamFlix", "Live TV: rewinding into the capture, offset ${offset}s")
            status = "Going back…"
            working = true
            play(t, offset)
        } else {
            exo.seekTo(0)
        }
    }

    fun goLive() {
        val t = tuned ?: return
        if (exo.currentTimeline.isEmpty || streamStartMs < tunedAtMs - 1_000) {
            // Rewound into the capture: back to a live stream.
            play(t, offsetSeconds = null)
        } else {
            exo.seekToDefaultPosition()
        }
    }

    /**
     * Gets a stalled stream moving again: first by catching up with live, then by re-tuning.
     * Stalled means waiting on data, the clock not moving, or the clock moving while no
     * new frames reach the screen (a frozen picture).
     */
    private fun runWatchdog(t: Tuned) {
        watchdog?.cancel()
        watchdog = scope.launch {
            var stuck = 0L
            var lastPos = -1L
            var lastFrames = -1
            var recoveries = 0
            while (isActive && tuned === t) {
                delay(2_000)
                val frames = exo.videoDecoderCounters?.let { it.ensureUpdated(); it.renderedOutputBufferCount } ?: -1
                val ready = exo.playbackState == Player.STATE_READY
                val frozen = ready && frames >= 0 && frames == lastFrames && exo.videoFormat != null
                val waiting = exo.playWhenReady && (
                    exo.playbackState == Player.STATE_BUFFERING || (ready && exo.currentPosition == lastPos) || frozen)
                lastPos = exo.currentPosition
                lastFrames = frames
                stuck = if (waiting && status == null) stuck + 2_000 else 0
                if (stuck == 0L && recoveries > 0 && ready) recoveries = 0 // it came back
                if (stuck < STALL_MS) continue
                stuck = 0
                recoveries++
                if (recoveries <= 2) {
                    Log.w("SamFlix", "Live TV: picture stalled${if (frozen) " (frozen frame)" else ""}; catching up (attempt $recoveries)")
                    if (behindMs() < 30_000) exo.seekToDefaultPosition()
                    exo.prepare()
                    lastFrames = -1
                } else {
                    Log.w("SamFlix", "Live TV: still stalled; tuning again")
                    source?.let { retune(it, t.channel) }
                    return@launch
                }
            }
        }
    }

    fun release() {
        closed = true
        wanted = null
        worker?.cancel()
        heartbeat?.cancel()
        watchdog?.cancel()
        exo.release()
        tuned = null
        tunedKey = null
        // Every session still open is let go, including one tuned mid-flip.
        val left = open.toList()
        open.clear()
        app.scope.launch { left.forEach { launch { withTimeoutOrNull(20_000) { app.liveTv.stop(it) } } } }
    }

    private fun hasDecoder(mime: String): Boolean = try {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
            !info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
        }
    } catch (e: Exception) {
        false
    }

    companion object {
        /** A live stream runs a few seconds behind the broadcast; this counts as "live". */
        const val LIVE_SLACK = 15_000L
        const val STALL_MS = 8_000L
        /** An automatic re-tune after an error, at most this often. */
        const val AUTO_RETUNE_GAP = 60_000L
        /** Waits between tune attempts while the server frees a tuner (about 11 s in all). */
        val RETRY_WAITS = longArrayOf(400, 700, 1_000, 1_500, 2_000, 2_500, 3_000)
    }
}
