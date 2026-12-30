package tv.plexflix.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.unit.Dp
import tv.plexflix.app.data.friendlyError

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.draw.alpha
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.animation.core.tween
import androidx.compose.animation.Crossfade
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import kotlinx.coroutines.delay
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.focus.focusProperties
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import tv.plexflix.app.data.Hub
import tv.plexflix.app.data.PlexItem
import tv.plexflix.app.data.Trailer
import tv.plexflix.app.data.Watchers
import tv.plexflix.app.data.badges
import tv.plexflix.app.data.formatRuntime
import tv.plexflix.app.player.PlayerActivity

/** Title details page, or a poster grid (collection, "See all", whole library). */
class DetailActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ratingKey = intent.getStringExtra(EXTRA_KEY)
        val season = intent.getStringExtra(EXTRA_SEASON)
        val episode = intent.getStringExtra(EXTRA_EPISODE)
        val path = intent.getStringExtra(EXTRA_PATH)
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        setContent {
            // A show in two libraries (4K and HD): the page can switch to the other copy.
            var shown by remember { mutableStateOf(ratingKey) }
            Box(Modifier.fillMaxSize().background(Palette.Bg)) {
                when {
                    path != null -> GridScreen(path, title)
                    shown != null -> key(shown) {
                        val first = shown == ratingKey
                        DetailsScreen(shown!!, if (first) season else null, if (first) episode else null) { shown = it }
                    }
                }
            }
        }
    }

    companion object {
        private const val EXTRA_KEY = "ratingKey"
        private const val EXTRA_SEASON = "season"
        private const val EXTRA_EPISODE = "episode"
        private const val EXTRA_PATH = "path"
        private const val EXTRA_TITLE = "title"

        /**
         * Opens a film or show. For a show, [seasonKey] chooses which season is open first
         * and [episodeKey] which episode is selected.
         */
        fun details(ctx: Context, ratingKey: String, seasonKey: String? = null, episodeKey: String? = null) {
            ctx.startActivity(
                Intent(ctx, DetailActivity::class.java).putExtra(EXTRA_KEY, ratingKey).putExtra(EXTRA_SEASON, seasonKey)
                    .putExtra(EXTRA_EPISODE, episodeKey)
            )
        }

        fun grid(ctx: Context, path: String, title: String) {
            ctx.startActivity(
                Intent(ctx, DetailActivity::class.java).putExtra(EXTRA_PATH, path).putExtra(EXTRA_TITLE, title)
            )
            // A quick fade instead of the system's slower slide.
            @Suppress("DEPRECATION")
            (ctx as? android.app.Activity)?.overridePendingTransition(android.R.anim.fade_in, 0)
        }
    }
}

@Composable
private fun DetailsScreen(ratingKey: String, initialSeason: String?, initialEpisode: String?, onSwitchCopy: (String) -> Unit = {}) {
    val app = app()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var item by remember { mutableStateOf<PlexItem?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var seasons by remember { mutableStateOf<List<PlexItem>>(emptyList()) }
    var seasonKey by remember { mutableStateOf(initialSeason?.ifEmpty { null }) }
    var episodes by remember { mutableStateOf<List<PlexItem>>(emptyList()) }
    var reload by remember { mutableIntStateOf(0) }
    var resumed by remember { mutableStateOf(true) }

    // Reload on return from the player so progress and "Resume" are up to date.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumed = true; reload++ }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { resumed = false }

    LaunchedEffect(reload) {
        try {
            val loaded = app.plex.metadata(ratingKey)
            if (loaded == null) {
                error = "This title is no longer on the server."
                return@LaunchedEffect
            }
            item = loaded
            if (loaded.type == "show") {
                seasons = app.plex.children(ratingKey)
                if (seasonKey == null) {
                    seasonKey = loaded.onDeck?.parentRatingKey?.ifEmpty { null } ?: seasons.firstOrNull()?.ratingKey
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (item == null) error = friendlyError(e, "Couldn't load this title.")
        }
    }

    // Who is watching / has watched (server owner only), other editions, similar titles.
    var watchers by remember { mutableStateOf<Watchers?>(null) }
    var editions by remember { mutableStateOf<List<PlexItem>>(emptyList()) }
    var related by remember { mutableStateOf<Hub?>(null) }
    LaunchedEffect(item?.ratingKey, reload) {
        val current = item ?: return@LaunchedEffect
        watchers = app.plex.watchers(current)
    }
    LaunchedEffect(item?.ratingKey) {
        val current = item ?: return@LaunchedEffect
        editions = app.plex.editions(current)
        if (current.type == "movie") related = app.plex.related(current.ratingKey)
    }

    LaunchedEffect(seasonKey, reload) {
        val key = seasonKey ?: return@LaunchedEffect
        try {
            episodes = app.plex.children(key)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // keep whatever is showing
        }
    }

    val d = item
    if (d == null) {
        val problem = error
        if (problem != null) {
            // Something to press, so the remote isn't left with nothing to do.
            val retry = remember { FocusRequester() }
            Column(Modifier.padding(Gutter)) {
                T(problem, color = Palette.Dim)
                Spacer(Modifier.height(12.dp))
                Pill("Try again", Modifier.focusRequester(retry)) { error = null; reload++ }
            }
            LaunchedEffect(Unit) { runCatching { retry.requestFocus() } }
        } else {
            // Most titles open in a moment; only say "Loading" when it's taking a while.
            var slow by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) { delay(500); slow = true }
            if (slow) T("Loading…", Modifier.padding(Gutter), color = Palette.Dim)
        }
        return
    }

    val playFocus = remember { FocusRequester() }
    // The episode last highlighted in the list; the page's text describes it.
    var highlighted by remember { mutableStateOf<PlexItem?>(null) }
    // While the episode list has focus the page describes the highlighted episode, so the
    // Resume button (which names a different one) is hidden.
    var browsingEpisodes by remember { mutableStateOf(false) }
    LaunchedEffect(seasonKey) { if (highlighted?.parentRatingKey != seasonKey) highlighted = null }
    LaunchedEffect(episodes) { highlighted = highlighted?.let { h -> episodes.firstOrNull { it.ratingKey == h.ratingKey } ?: h } }
    val episodeFocus = remember { FocusRequester() }
    val episodeList = rememberLazyListState()
    // The episode to select: the one picked in Continue Watching, else the show's next one.
    val wantedEpisode = initialEpisode?.ifEmpty { null } ?: d.onDeck?.ratingKey
    var focusedEpisode by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        repeat(3) { withFrameNanos { } }
        if (wantedEpisode == null) runCatching { playFocus.requestFocus() }
    }
    LaunchedEffect(episodes) {
        if (focusedEpisode || wantedEpisode == null || episodes.isEmpty()) return@LaunchedEffect
        val index = episodes.indexOfFirst { it.ratingKey == wantedEpisode }
        if (index < 0) {
            focusedEpisode = true
            runCatching { playFocus.requestFocus() }
            return@LaunchedEffect
        }
        episodeList.scrollToItem(index)
        repeat(3) { withFrameNanos { } }
        focusedEpisode = runCatching { episodeFocus.requestFocus() }.isSuccess
        if (!focusedEpisode) runCatching { playFocus.requestFocus() }
    }

    val isShow = d.type == "show"
    // The edition being looked at. Highlighting another edition swaps in its details
    // (badges, runtime, progress, Play) without leaving the page or stopping the trailer.
    var editionView by remember { mutableStateOf<PlexItem?>(null) }
    val editionCache = remember { HashMap<String, PlexItem>() }
    val v = if (isShow) d else editionView?.takeIf { it.guid == d.guid } ?: d
    // For a show, "Play" means the next episode to watch.
    val target = if (isShow) d.onDeck ?: episodes.firstOrNull() else v

    // While the trailer plays it grows from the top-right picture to the whole screen,
    // as on the home screen; the page's text stays readable on a dark shade.
    var trailerPlaying by remember { mutableStateOf(false) }
    val expand by animateFloatAsState(
        if (trailerPlaying) 1f else 0f, tween(if (app.lowRam) 0 else if (trailerPlaying) 600 else 250), label = "expand",
    )
    val light = Palette.Light

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // The whole picture is shown, top right, with only a short fade on its left edge.
        val smallWidth = maxWidth * 0.56f
        val artWidth = smallWidth + (maxWidth - smallWidth) * expand
        Box(Modifier.align(Alignment.TopEnd).width(artWidth).aspectRatio(16f / 9f)) {
            // Trailers play on film pages only; a show page is for picking an episode.
            Backdrop(
                d, app.prefs.trailerAutoplay && resumed && d.type != "show", Modifier.fillMaxSize(),
                onPlaying = { trailerPlaying = it },
            )
            // Show pages swap in the highlighted episode's picture, as Netflix does; the
            // show's own picture stays when an episode has none.
            if (isShow) {
                val ep = highlighted ?: target
                EpisodeStill(ep?.thumb?.takeIf { it.isNotEmpty() && ep.type == "episode" }, episodes, Modifier.fillMaxSize())
            }
            Box(
                Modifier.matchParentSize().alpha(1f - expand)
                    .background(Brush.horizontalGradient(0f to Palette.Bg, 0.16f to Color.Transparent))
            )
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(0.7f to Color.Transparent, 1f to Palette.Bg)))
        }
        val shade = if (light) Color.Black else Palette.Bg
        Box(
            Modifier.matchParentSize().alpha(expand).background(
                Brush.horizontalGradient(
                    0f to shade.copy(alpha = 0.9f), 0.32f to shade.copy(alpha = 0.72f),
                    0.5f to shade.copy(alpha = 0.35f), 0.7f to Color.Transparent,
                )
            )
        )

        val textAlpha = trailerTextAlpha(trailerPlaying)
        CompositionLocalProvider(LocalTextOverVideo provides (light && expand > 0.5f)) {
        Column(Modifier.fillMaxSize().padding(top = 30.dp, bottom = 16.dp)) {
            Column(Modifier.padding(horizontal = Gutter).fillMaxWidth(0.46f).alpha(textAlpha)) {
                T(d.title, size = 30.sp, weight = FontWeight.Bold, maxLines = 2, lineHeight = 34.sp)
                // Show pages describe the highlighted episode, as Netflix does.
                val ep = if (isShow) highlighted ?: target else null
                if (ep != null) {
                    T("${ep.episodeLabel}  ·  ${ep.title}", Modifier.padding(top = 2.dp), size = 15.sp, color = Palette.Accent, weight = FontWeight.SemiBold, maxLines = 1)
                }
                if (v.editionTitle.isNotEmpty()) {
                    T(v.editionTitle, Modifier.padding(top = 2.dp), size = 14.sp, color = Palette.Accent, weight = FontWeight.SemiBold, maxLines = 1)
                }
                Spacer(Modifier.height(6.dp))
                val ratingLine = buildString {
                    // The edition has its own line under the title; don't repeat it here.
                    if (ep != null) {
                        append(listOfNotNull(
                            ep.year.takeIf { it > 0 }?.toString(),
                            ep.contentRating.ifEmpty { null },
                            if (ep.duration > 0) formatRuntime(ep.duration) else null,
                            when {
                                ep.viewOffset > 0 -> "${formatRuntime(ep.duration - ep.viewOffset)} left"
                                ep.watched -> "✓ Watched"
                                else -> null
                            },
                        ).joinToString("   ·   "))
                    } else {
                        append(v.infoLine.removePrefix("${v.editionTitle}   ·   "))
                    }
                    // Both Rotten Tomatoes scores, from the full details (list entries can lack one).
                    (d.ratingsLine.ifEmpty { v.ratingsLine }).takeIf { it.isNotEmpty() }?.let { r ->
                        if (isNotEmpty()) append("   ·   ")
                        append(r)
                    }
                    watchers?.line?.takeIf { w -> w.isNotEmpty() }?.let { w -> append("   ·   ").append(w) }
                }
                T(ratingLine, size = 13.sp, color = Palette.Dim, maxLines = 2, lineHeight = 18.sp)

                // Format badges, as in the Plex app: resolution, HDR, codecs, channels.
                val screen = remember { tv.plexflix.app.player.DeviceVideo(ctx).screen }
                val badges = (if (isShow) ep?.takeIf { it.media.isNotEmpty() } ?: target else v)?.badges(screen).orEmpty()
                if (badges.isNotEmpty()) {
                    Row(Modifier.padding(top = 7.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        badges.take(7).forEach { Badge(it) }
                    }
                }
                Spacer(Modifier.height(8.dp))
                // Up to four lines, made to fit (no sentence cut off part-way).
                FittedSummary((ep?.summary?.ifEmpty { null }) ?: d.summary, maxLines = if (isShow) 3 else 4)
                val credits = listOfNotNull(
                    d.genres.take(3).joinToString(", ").ifEmpty { null },
                    d.cast.take(3).joinToString(", ").ifEmpty { null }?.let { "With $it" },
                ).joinToString("   ·   ")
                if (credits.isNotEmpty()) {
                    T(credits, Modifier.padding(top = 6.dp), size = 12.sp, color = Palette.Dim, maxLines = 1)
                }
            }
            Spacer(Modifier.height(12.dp))

            Row(Modifier.padding(horizontal = Gutter), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val resumable = target != null && target.viewOffset > 0
                val label = buildString {
                    append(if (resumable) "▶  Resume" else "▶  Play")
                    if (isShow && target != null) append("  ${target.episodeLabel}")
                }
                AnimatedVisibility(
                    visible = !(isShow && browsingEpisodes),
                    enter = fadeIn(tween(150)) + expandHorizontally(tween(150)),
                    exit = fadeOut(tween(120)) + shrinkHorizontally(tween(120)),
                ) {
                    Pill(label, Modifier.focusRequester(playFocus)) {
                        if (target != null) PlayerActivity.play(ctx, target.ratingKey, resume = true)
                    }
                }
                // Part-watched: start it again from the top instead of resuming (for a show,
                // the episode Resume would play).
                AnimatedVisibility(
                    visible = resumable && !(isShow && browsingEpisodes),
                    enter = fadeIn(tween(150)) + expandHorizontally(tween(150)),
                    exit = fadeOut(tween(120)) + shrinkHorizontally(tween(120)),
                ) {
                    Pill("↺  Watch from beginning") {
                        if (target != null) PlayerActivity.play(ctx, target.ratingKey, resume = false)
                    }
                }
                // The same trailer the page plays behind it: a local one first, from any copy
                // of the title (a 4K TV show often has only Plex's online trailer of its own).
                var trailer by remember(d.ratingKey) { mutableStateOf<Trailer?>(null) }
                LaunchedEffect(d.ratingKey) { trailer = runCatching { app.plex.trailerFor(d) }.getOrNull() }
                trailer?.let { t ->
                    Pill("Trailer") { PlayerActivity.playUrl(ctx, t.directUrl, "${d.title} — Trailer") }
                }
                if (app.prefs.cacheEnabled) {
                    if (!isShow) {
                        DownloadPill(v)
                    } else if (episodes.isNotEmpty()) {
                        SeasonDownloadPill(episodes, episodes.first().let { if (it.parentIndex > 0) "Season ${it.parentIndex}" else "this season" })
                    }
                }
                // On a show page this acts on the episode the page describes (the one last
                // highlighted, or the next one up), not the whole show.
                val watchItem = if (isShow) highlighted ?: target else v
                if (watchItem != null) {
                    // Part-way through (even a rewatch) counts as not finished: offer "Mark watched".
                    val finished = watchItem.watched && watchItem.viewOffset == 0L
                    Pill(if (finished) "Mark unwatched" else "Mark watched") {
                        scope.launch {
                            runCatching { app.plex.setWatched(watchItem.ratingKey, !finished) }
                            editionCache.remove(v.ratingKey)
                            editionView = null
                            reload++
                        }
                    }
                }
            }

            if (isShow && editions.size > 1) {
                // The same show in other libraries (a 4K one and an HD one, say): pick which
                // copy's seasons and episodes to show.
                val labels = remember { mutableStateMapOf<String, String>() }
                LaunchedEffect(editions) {
                    editions.forEach { e -> if (e.ratingKey !in labels) labels[e.ratingKey] = app.plex.showQuality(e) }
                }
                Row(
                    Modifier.padding(start = Gutter, top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    T("Versions", size = 13.sp, color = Palette.Dim)
                    editions.forEach { e ->
                        val label = labels[e.ratingKey] ?: e.library.ifEmpty { "…" }
                        Pill(label, selected = e.ratingKey == d.ratingKey, quiet = true) {
                            if (e.ratingKey != d.ratingKey) onSwitchCopy(e.ratingKey)
                        }
                    }
                }
            } else if (editions.size > 1) {
                // Other copies of this film on the server. The picture quality is added
                // when two copies share an edition name (e.g. a 4K and a 1080p library).
                Row(
                    Modifier.padding(start = Gutter, top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    T("Editions", size = 13.sp, color = Palette.Dim)
                    fun name(e: PlexItem) = e.editionTitle.ifEmpty { "Theatrical" }
                    editions.forEach { e ->
                        val shared = editions.count { other -> name(other) == name(e) } > 1
                        val quality = e.media.firstOrNull()?.videoResolution.orEmpty().let { r ->
                            when {
                                r.equals("4k", true) -> "4K"
                                r.toIntOrNull()?.let { it >= 720 } == true || r.equals("hd", true) -> "HD"
                                r.isNotEmpty() -> "SD"
                                else -> ""
                            }
                        }
                        Pill(
                            if (shared && quality.isNotEmpty()) "${name(e)} · $quality" else name(e),
                            selected = e.ratingKey == v.ratingKey, quiet = true,
                            onFocus = {
                                if (e.ratingKey == d.ratingKey) editionView = null
                                else scope.launch {
                                    val full = editionCache[e.ratingKey]
                                        ?: runCatching { app.plex.metadata(e.ratingKey) }.getOrNull()?.also { editionCache[e.ratingKey] = it }
                                    if (full != null) editionView = full
                                }
                            },
                        ) {
                            // OK on an edition plays it.
                            PlayerActivity.play(ctx, e.ratingKey, resume = true)
                        }
                    }
                }
            }

            Spacer(Modifier.weight(1f))

            if (isShow) {
                // Season tabs: highlighting one opens it (no OK needed), and the open season is
                // scrolled into view and underlined.
                val seasonList = rememberLazyListState()
                LaunchedEffect(seasons) {
                    val index = seasons.indexOfFirst { it.ratingKey == seasonKey }
                    if (index > 0) seasonList.scrollToItem((index - 2).coerceAtLeast(0))
                }
                // Moving up into the tabs lands on the open season, not whichever is above.
                val openSeason = remember { FocusRequester() }
                var openSeasonShown by remember { mutableStateOf(false) }
                LazyRow(
                    Modifier.focusProperties {
                        @Suppress("DEPRECATION")
                        enter = { if (openSeasonShown) openSeason else FocusRequester.Default }
                    },
                    state = seasonList,
                    contentPadding = PaddingValues(horizontal = Gutter),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(seasons, key = { s -> s.ratingKey }) { s ->
                        val open = s.ratingKey == seasonKey
                        if (open) {
                            DisposableEffect(Unit) {
                                openSeasonShown = true
                                onDispose { openSeasonShown = false }
                            }
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Pill(
                                s.title, if (open) Modifier.focusRequester(openSeason) else Modifier,
                                selected = open, quiet = true, onFocus = { seasonKey = s.ratingKey },
                            ) { seasonKey = s.ratingKey }
                            Box(
                                Modifier.padding(top = 2.dp).width(28.dp).height(3.dp).clip(RoundedCornerShape(2.dp))
                                    .background(if (open) Palette.Accent else Color.Transparent)
                            )
                        }
                    }
                }
                LazyRow(
                    Modifier.onFocusChanged { browsingEpisodes = it.hasFocus },
                    state = episodeList,
                    contentPadding = PaddingValues(horizontal = Gutter, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(episodes, key = { e -> e.ratingKey }) { ep ->
                        EpisodeCard(
                            ep, app.prefs.cacheEnabled,
                            if (ep.ratingKey == wantedEpisode) Modifier.focusRequester(episodeFocus) else Modifier,
                            onFocus = { highlighted = ep },
                            onStartOver = { PlayerActivity.play(ctx, ep.ratingKey, resume = false) },
                        ) { PlayerActivity.play(ctx, ep.ratingKey, resume = true) }
                    }
                }
            } else {
                // Films: a row of similar titles fills the lower part of the page.
                val more = related
                if (more != null && more.items.isNotEmpty()) {
                    T(more.title.ifEmpty { "More Like This" }, Modifier.padding(start = Gutter), size = 15.sp, weight = FontWeight.SemiBold, maxLines = 1)
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = Gutter, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(more.items, key = { m -> m.ratingKey }) { m ->
                            PosterCard(m, Modifier.width(86.dp)) { openItem(ctx, m, false) }
                        }
                    }
                }
            }
        }
        }
    }
}

/** Small outlined label such as "4K" or "Dolby Vision". */
@Composable
private fun Badge(text: String) {
    Box(
        Modifier.border(1.dp, Palette.Dim.copy(alpha = 0.7f), RoundedCornerShape(3.dp)).padding(horizontal = 5.dp, vertical = 1.dp)
    ) { T(text, size = 10.sp, color = Palette.Dim, weight = FontWeight.SemiBold, maxLines = 1) }
}

@Composable
private fun EpisodeCard(
    ep: PlexItem,
    showDownload: Boolean,
    cardModifier: Modifier = Modifier,
    onFocus: () -> Unit = {},
    onStartOver: () -> Unit = {},
    onClick: () -> Unit,
) {
    val app = app()
    Column(Modifier.width(196.dp)) {
        ArtCard(
            imageUrl = app.plex.image(ep.thumb, if (app.lowRam) 300 else 420, if (app.lowRam) 169 else 236),
            fallbackTitle = ep.title,
            aspect = 16f / 9f,
            modifier = Modifier.fillMaxWidth().then(cardModifier),
            progress = ep.progress,
            watched = ep.watched && ep.viewOffset == 0L,
            onFocus = onFocus,
            onClick = onClick,
        )
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            T("${ep.index}. ${ep.title}", Modifier.weight(1f, fill = false), size = 13.sp, weight = FontWeight.Medium, maxLines = 1)
            if (ep.duration > 0) T("  ${formatRuntime(ep.duration)}", size = 11.sp, color = Palette.Dim, maxLines = 1)
        }
        // Under the picture (press down): a part-watched episode can start again from the
        // top, and each episode can be downloaded on its own. Watched status is the tick on
        // the picture; the Mark watched button above acts on this episode.
        val startOver = ep.viewOffset > 0
        if (showDownload || startOver) {
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (startOver) CardButton("↺  From start", Modifier.weight(1f), onStartOver)
                if (showDownload) DownloadPill(ep, compact = true, modifier = Modifier.weight(1f))
            }
        }
    }
}

/** A small button under an episode's picture, styled like its download button. */
@Composable
private fun CardButton(label: String, modifier: Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier
            .fillMaxWidth()
            .height(30.dp)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(6.dp))
            .background(if (focused) Palette.Focus else chipColor().let { it.copy(alpha = it.alpha * 0.7f) })
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        T(label, size = 12.sp, color = if (focused) Palette.OnFocus else Palette.Dim,
            weight = if (focused) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1)
    }
}

/**
 * The highlighted episode's picture over the show's artwork. Pictures of the episodes
 * either side are fetched ahead so moving along the row swaps them without a gap, and a
 * quick run along the row only loads where it stops.
 */
@Composable
private fun EpisodeStill(thumb: String?, episodes: List<PlexItem>, modifier: Modifier) {
    val app = app()
    val ctx = LocalContext.current
    val w = if (app.lowRam) 640 else 960
    val h = w * 9 / 16
    fun url(t: String) = app.plex.image(t, w, h)
    var shown by remember { mutableStateOf(thumb?.let(::url)) }
    LaunchedEffect(thumb) {
        if (shown != null) delay(110)
        shown = thumb?.let(::url)
        val i = episodes.indexOfFirst { it.thumb == thumb }
        if (i >= 0) {
            episodes.subList((i - 2).coerceAtLeast(0), (i + 3).coerceAtMost(episodes.size))
                .mapNotNull { it.thumb?.ifEmpty { null } }
                .forEach { ctx.imageLoader.enqueue(ImageRequest.Builder(ctx).data(url(it)).size(w, h).build()) }
        }
    }
    Crossfade(shown, modifier, animationSpec = tween(if (app.lowRam) 0 else 280), label = "still") { u ->
        if (u != null) {
            AsyncImage(
                model = ImageRequest.Builder(ctx).data(u).size(w, h).build(),
                contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

private const val PAGE = 70
private const val COLUMNS = 7
private const val POSTER_W = 260
private const val POSTER_H = 390

/**
 * Poster grid for a whole list. Only the pages on screen are fetched, so a big library
 * opens instantly and the A-Z strip on the right can jump anywhere in it.
 */
@Composable
private fun GridScreen(path: String, title: String) {
    val app = app()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    val pages = remember { mutableStateMapOf<Int, List<PlexItem>>() }
    val requested = remember { HashSet<Int>() }
    var total by remember { mutableIntStateOf(-1) }
    var error by remember { mutableStateOf<String?>(null) }
    var letters by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }

    fun loadPage(n: Int) {
        if (n < 0 || !requested.add(n)) return
        scope.launch {
            try {
                val (items, size) = app.plex.page(path, n * PAGE, PAGE)
                pages[n] = items
                if (total < 0) total = size
                // Fetch this page's posters straight away (to the disk cache), so they're
                // there by the time the rows scroll into view.
                if (!app.lowRam) items.forEach { item ->
                    app.plex.image(item.posterPath, POSTER_W, POSTER_H)?.let { url ->
                        ctx.imageLoader.enqueue(
                            ImageRequest.Builder(ctx).data(url).memoryCachePolicy(coil.request.CachePolicy.DISABLED).build()
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                requested.remove(n)
                if (pages.isEmpty()) error = friendlyError(e, "Couldn't load this list.")
            }
        }
    }
    LaunchedEffect(Unit) {
        loadPage(0)
        letters = app.plex.letters(path)
    }

    // Rows scroll by exactly one row when the selection changes row, and not at all when
    // it moves sideways, so the grid never shuffles while moving left and right.
    val rowLead = with(LocalDensity.current) { 10.dp.toPx() }
    val rowGap = with(LocalDensity.current) { 14.dp.toPx() }
    // With the preview open above the selected row, the row sits under the panel instead.
    var panelPx by remember { mutableFloatStateOf(0f) }
    val steady = remember(rowLead) { PinSpec { if (panelPx > 0f) panelPx + rowGap + rowLead else rowLead } }
    val gridState = rememberLazyGridState()
    val focusManager = LocalFocusManager.current

    // Preview: resting on a poster opens a panel above its row, between the rows, with the
    // title's artwork and then its trailer. Left and right along the row swap what the panel
    // shows; up and down close it and carry on through the grid; BACK closes it.
    var resumed by remember { mutableStateOf(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumed = true }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { resumed = false }
    // Kept by position: the selected poster's title may arrive after the selection does.
    var focusedIndex by remember { mutableIntStateOf(-1) }
    val focusedItem = if (focusedIndex < 0) null else pages[focusedIndex / PAGE]?.getOrNull(focusedIndex % PAGE)
    var shownItem by remember { mutableStateOf<PlexItem?>(null) }
    LaunchedEffect(focusedItem?.ratingKey) {
        delay(220)
        shownItem = focusedItem
    }
    val previews = app.prefs.trailerAutoplay && resumed
    var panelRow by remember { mutableIntStateOf(-1) }
    var panelOpen by remember { mutableStateOf(false) }
    val panelAnim = remember { Animatable(0f) }
    LaunchedEffect(panelOpen) {
        panelAnim.animateTo(if (panelOpen) 1f else 0f, tween(if (app.lowRam) 0 else if (panelOpen) 480 else 200, easing = FastOutSlowInEasing))
    }
    val showPanel = panelRow >= 0 && (panelOpen || panelAnim.value > 0f)
    var fullPanelPx by remember { mutableFloatStateOf(0f) }
    panelPx = if (showPanel) fullPanelPx * panelAnim.value else 0f
    // Grid positions: the page title is the first entry, the panel sits just before its row.
    fun lazyIndex(i: Int): Int = 1 + i + if (showPanel && i >= panelRow * COLUMNS) 1 else 0
    LaunchedEffect(focusedIndex, previews) {
        if (focusedIndex < 0 || !previews) { panelOpen = false; return@LaunchedEffect }
        val row = focusedIndex / COLUMNS
        if (panelOpen && panelRow == row) return@LaunchedEffect
        panelOpen = false
        delay(PREVIEW_DELAY_MS)
        snapshotFlow { panelAnim.value }.first { it == 0f }
        if (pages[focusedIndex / PAGE]?.getOrNull(focusedIndex % PAGE)?.type !in setOf("movie", "show")) return@LaunchedEffect
        // Bring the row to the top first, then open the panel in its place: it grows down
        // from the top of the screen and pushes the row down beneath it.
        gridState.animateScrollToItem(1 + row * COLUMNS, -rowLead.toInt())
        panelRow = row
        withFrameNanos { }
        // The grid keeps its first row where it is when the (still flat) panel is added
        // above it, so move to the panel itself.
        gridState.scrollToItem(1 + row * COLUMNS, -rowLead.toInt())
        panelOpen = true
        snapshotFlow { panelAnim.value }.first { it == 1f }
        if (gridState.firstVisibleItemIndex != 1 + row * COLUMNS) gridState.animateScrollToItem(1 + row * COLUMNS, -rowLead.toInt())
    }
    BackHandler(enabled = panelOpen) { panelOpen = false }

    // Which poster should take the selection: the first one, or the target of a letter jump.
    val target = remember { FocusRequester() }
    var targetIndex by remember { mutableIntStateOf(0) }
    var jump by remember { mutableIntStateOf(0) }
    val targetLoaded = pages[targetIndex / PAGE] != null
    LaunchedEffect(jump, targetLoaded) {
        if (!targetLoaded) {
            loadPage(targetIndex / PAGE)
            return@LaunchedEffect
        }
        if (jump > 0) {
            panelOpen = false
            panelAnim.snapTo(0f)
        }
        gridState.scrollToItem(if (targetIndex == 0) 0 else lazyIndex(targetIndex))
        repeat(3) { withFrameNanos { } }
        runCatching { target.requestFocus() }
    }

    val pageTitle: @Composable (Modifier) -> Unit = { m ->
        T(title, m.padding(start = Gutter, top = 26.dp, bottom = 6.dp), size = 24.sp, weight = FontWeight.Bold, maxLines = 1)
    }
    // Until the size of the list is known, empty poster tiles hold the space, so the
    // page appears at once instead of after a "Loading…" pause.
    val count = if (total < 0) COLUMNS * 3 else total
    when {
        total < 0 && error != null -> Column(Modifier.fillMaxSize()) {
            pageTitle(Modifier)
            val retry = remember { FocusRequester() }
            Column(Modifier.padding(start = Gutter)) {
                T(error.orEmpty(), color = Palette.Dim)
                Spacer(Modifier.height(12.dp))
                Pill("Try again", Modifier.focusRequester(retry)) { error = null; loadPage(0) }
            }
            LaunchedEffect(Unit) { runCatching { retry.requestFocus() } }
        }
        total == 0 -> Column(Modifier.fillMaxSize()) {
            pageTitle(Modifier)
            T("Nothing here yet.", Modifier.padding(start = Gutter), color = Palette.Dim)
        }
        else -> BoxWithConstraints(Modifier.fillMaxSize()) {
            // The panel takes what's left of the screen above one row of posters (with room for
            // the selected poster's grow): about two thirds of it on a 16:9 TV.
            val gridWidth = maxWidth - (if (letters.size > 1) 34.dp else 0.dp) - Gutter - 12.dp
            val rowHeight = (gridWidth - 12.dp * (COLUMNS - 1)) / COLUMNS * 1.5f
            val panelHeight = (maxHeight - rowHeight * 1.04f - 14.dp - 10.dp * 2).coerceIn(maxHeight * 0.45f, maxHeight * 0.75f)
            fullPanelPx = with(LocalDensity.current) { panelHeight.toPx() }

            val poster: @Composable (Int) -> Unit = { i ->
                val item = pages[i / PAGE]?.getOrNull(i % PAGE)
                // Fetch this poster's page, and the one a few rows ahead.
                LaunchedEffect(i / PAGE) {
                    loadPage(i / PAGE)
                    // The next page is fetched as soon as this one is on screen.
                    if (total > 0 && (i / PAGE + 1) * PAGE < total) loadPage(i / PAGE + 1)
                }
                // One card whether or not its title has arrived yet, so the
                // selection isn't lost when a page of posters loads under it.
                ArtCard(
                    imageUrl = item?.let { app.plex.image(it.posterPath, if (app.lowRam) 180 else POSTER_W, if (app.lowRam) 270 else POSTER_H) },
                    fallbackTitle = item?.displayTitle.orEmpty(),
                    aspect = 2f / 3f,
                    modifier = Modifier.fillMaxWidth().then(if (i == targetIndex) Modifier.focusRequester(target) else Modifier),
                    progress = item?.progress ?: 0f,
                    badge = item?.editionTitle?.ifEmpty { null },
                    watched = item != null && item.watched && item.viewOffset == 0L,
                    onFocus = { focusedIndex = i },
                    onClick = {
                        // OK with the preview open on a film starts the film; shows open their page.
                        if (item != null && panelOpen && item.type == "movie") {
                            PlayerActivity.play(ctx, item.ratingKey, resume = true)
                        } else if (item != null) openItem(ctx, item, false)
                    },
                )
            }

            Row(Modifier.fillMaxSize()) {
                CompositionLocalProvider(LocalBringIntoViewSpec provides steady) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(COLUMNS),
                    state = gridState,
                    modifier = Modifier.weight(1f).onPreviewKeyEvent { e ->
                        if (e.type != KeyEventType.KeyDown || !showPanel) return@onPreviewKeyEvent false
                        when (e.key) {
                            // Up or down from the row under the panel: close it at once, then
                            // move, so the selection lands on the neighbouring row.
                            Key.DirectionDown, Key.DirectionUp -> if (focusedIndex / COLUMNS == panelRow) {
                                val dir = if (e.key == Key.DirectionUp) FocusDirection.Up else FocusDirection.Down
                                panelOpen = false
                                scope.launch {
                                    panelAnim.snapTo(0f)
                                    withFrameNanos { }
                                    focusManager.moveFocus(dir)
                                }
                                true
                            } else { panelOpen = false; false }
                            else -> false
                        }
                    },
                    contentPadding = PaddingValues(start = Gutter, end = 12.dp, bottom = 40.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    // One list of entries (the page title, the posters and the preview panel),
                    // drawn by a single item block. Moving a poster between blocks would
                    // rebuild it and drop the selection when the panel opens above its row.
                    val panelAt = if (showPanel) 1 + minOf(panelRow * COLUMNS, count) else -1
                    val entries = 1 + count + if (showPanel) 1 else 0
                    fun posterOf(e: Int) = e - 1 - if (panelAt in 0 until e) 1 else 0
                    items(
                        count = entries,
                        key = { e -> when { e == 0 -> "title"; e == panelAt -> "preview"; else -> posterOf(e) } },
                        span = { e -> if (e == 0 || e == panelAt) GridItemSpan(maxLineSpan) else GridItemSpan(1) },
                    ) { e ->
                        when (e) {
                            0 -> T(title, Modifier.padding(top = 26.dp), size = 24.sp, weight = FontWeight.Bold, maxLines = 1)
                            panelAt -> PreviewPanel(shownItem, previews && panelOpen, panelHeight, panelAnim.value)
                            else -> poster(posterOf(e))
                        }
                    }
                }
                }
                if (letters.size > 1) {
                    // A-Z shortcuts: press right from the posters, pick a letter, press OK.
                    Column(
                        Modifier.fillMaxHeight().width(34.dp).padding(end = 10.dp, top = 6.dp, bottom = 10.dp)
                            .onFocusChanged { if (it.hasFocus) focusedIndex = -1 },
                        verticalArrangement = Arrangement.SpaceEvenly, horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        letters.take(28).forEach { (letter, start) ->
                            LetterKey(letter) {
                                targetIndex = start.coerceIn(0, (total - 1).coerceAtLeast(0))
                                jump++
                            }
                        }
                    }
                }
            }
        }
    }
}

/** How long the selection rests on a poster before its preview opens. */
private const val PREVIEW_DELAY_MS = 1200L
/** The expanded panel's trailer waits this much longer than elsewhere, so it doesn't start too soon while browsing. */
private const val PANEL_TRAILER_EXTRA_MS = 2000L

/**
 * The preview that opens between the rows of a grid: details on the left, the artwork and
 * then the trailer on the right. [open] runs from 0 (closed) to 1; the contents keep their
 * full size and are revealed from the top as it opens.
 */
@Composable
private fun PreviewPanel(item: PlexItem?, trailerActive: Boolean, height: Dp, open: Float) {
    var playing by remember { mutableStateOf(false) }
    val textAlpha = trailerTextAlpha(playing)
    Box(
        Modifier.fillMaxWidth().height(height * open).clipToBounds()
    ) {
        Box(
            Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true).height(height)
                .clip(RoundedCornerShape(8.dp)).background(Palette.Surface)
        ) {
            Backdrop(
                item, trailerActive && item?.type in setOf("movie", "show"),
                Modifier.align(Alignment.CenterEnd).fillMaxHeight().aspectRatio(16f / 9f, matchHeightConstraintsFirst = true),
                extraDelayMs = PANEL_TRAILER_EXTRA_MS,
                onPlaying = { playing = it },
            )
            // The picture fades into the panel on its left, where the details sit.
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val artStart = (1f - (maxHeight * (16f / 9f)) / maxWidth).coerceIn(0f, 0.8f)
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.horizontalGradient(0f to Palette.Surface, artStart to Palette.Surface, (artStart + 0.18f).coerceAtMost(1f) to Color.Transparent)
                    )
                )
            }
            item?.let {
                Column(Modifier.align(Alignment.CenterStart).padding(horizontal = 24.dp).fillMaxWidth(0.4f).alpha(textAlpha)) {
                    T(it.displayTitle, size = 26.sp, color = Palette.Ink, weight = FontWeight.Bold, maxLines = 2, lineHeight = 30.sp)
                    Spacer(Modifier.height(6.dp))
                    T(it.metaLine, size = 13.sp, color = Palette.Dim, maxLines = 1)
                    Spacer(Modifier.height(10.dp))
                    T(it.summary, size = 13.sp, color = Palette.Ink, maxLines = 5, lineHeight = 18.sp)
                    Spacer(Modifier.height(12.dp))
                    T(
                        if (it.type == "movie") "▶  Press OK to play" else "Press OK for episodes",
                        size = 13.sp, color = Palette.Accent, weight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun LetterKey(letter: String, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier
            .width(22.dp)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(3.dp))
            .background(if (focused) Palette.Focus else Color.Transparent)
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        T(letter.take(1), size = 10.sp, color = if (focused) Palette.OnFocus else Palette.Dim, weight = FontWeight.SemiBold, maxLines = 1, align = TextAlign.Center)
    }
}
