package tv.plexflix.app.ui

import tv.plexflix.app.data.friendlyError

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.layout.size
import android.util.Log
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import tv.plexflix.app.data.Hub
import tv.plexflix.app.data.PlexItem
import tv.plexflix.app.player.PlayerActivity

/**
 * The main browsing layout: the selected title's artwork, details and trailer sit under
 * the tab bar, and the rows scroll underneath with the current row pinned in place.
 */
@Composable
fun BrowseScreen(
    tabKey: String,
    autoFocus: Boolean,
    emptyText: String = "Nothing here yet.",
    load: suspend () -> List<Hub>,
) {
    val app = app()
    val ctx = LocalContext.current

    var hubs by remember { mutableStateOf(app.hubCache[tabKey]) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var resumed by remember { mutableStateOf(true) }

    // Refresh quietly whenever we come back (e.g. after watching something).
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumed = true; reload++ }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { resumed = false }

    LaunchedEffect(reload) {
        try {
            val fresh = load()
            error = null
            if (fresh != hubs) {
                hubs = fresh
                app.hubCache[tabKey] = fresh
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (hubs == null) error = friendlyError(e, "Couldn't load this page.")
        }
    }

    var trailerPlaying by remember { mutableStateOf(false) }
    var focusedItem by remember { mutableStateOf<PlexItem?>(null) }
    // Continue Watching is for picking up where you left off: no trailers there.
    var inContinue by remember { mutableStateOf(false) }
    var shownItem by remember { mutableStateOf<PlexItem?>(null) }
    // Don't reload artwork for every title while the user is scrolling quickly. When a
    // trailer is on screen there is no wait: moving the selection ends it at once.
    LaunchedEffect(focusedItem) {
        if (shownItem != null && !trailerPlaying) delay(220)
        shownItem = focusedItem
    }

    // No On Deck: drop the On Deck rows, and inside Continue Watching keep only what has
    // actually been started (Plex mixes not-yet-started next episodes into it).
    var onAllTile by remember { mutableStateOf(false) }
    val rows = hubs?.let { all ->
        all.filterNot { it.isOnDeck }.mapNotNull { h ->
            if (!h.isContinue) h
            // One entry per film: a 4K and a 1080p copy of the same film share a guid. The
            // copy kept is the one watched last, so resuming carries on in that version.
            else h.copy(items = h.items.filter { it.viewOffset > 0 }
                .groupBy { it.guid.ifEmpty { it.ratingKey } }.values
                .map { copies -> copies.maxByOrNull { it.lastViewedAt } ?: copies.first() })
                .takeIf { it.items.isNotEmpty() || h.allPath.isNotEmpty() }
        }
    }
    LaunchedEffect(hubs) {
        hubs?.let { all -> Log.i("SamFlix", "Rows on $tabKey: " + all.joinToString(" | ") { "${it.id}=${it.title}" }) }
    }
    if (shownItem == null && rows != null) {
        shownItem = rows.firstOrNull()?.items?.firstOrNull()
        inContinue = rows.firstOrNull()?.isContinue == true
    }

    val firstFocus = remember { FocusRequester() }
    var firstAttached by remember { mutableStateOf(false) }
    var didFocus by remember { mutableStateOf(false) }
    LaunchedEffect(rows != null) {
        if (autoFocus && !didFocus && !rows.isNullOrEmpty()) {
            repeat(3) { withFrameNanos { } }
            didFocus = runCatching { firstFocus.requestFocus() }.isSuccess
        }
    }

    // While a trailer is playing it takes over most of the screen below the tab bar and
    // the rows shrink to a strip. Moving the selection brings the normal layout back.
    val expand by animateFloatAsState(if (trailerPlaying) 1f else 0f, tween(if (app.lowRam) 0 else if (trailerPlaying) 500 else 220), label = "expand")
    DisposableEffect(Unit) { onDispose { trailerPlaying = false } }
    val textAlpha = trailerTextAlpha(trailerPlaying)

    // The selected row is always pinned directly under the banner.
    val pinPx = with(LocalDensity.current) { (RowTitleHeight + RowPadding).toPx() }
    val rowPin = remember(pinPx) { PinSpec(pinPx) }
    val light = Palette.Light

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Artwork and trailers always start below the tab bar and clock, never behind them.
        val smallArt = maxHeight * 0.5f - NavHeight
        val fullArt = maxHeight - NavHeight
        val artHeight = smallArt + (fullArt - smallArt) * expand
        val artStart = (1f - (smallArt * (16f / 9f)) / maxWidth).coerceIn(0.2f, 0.9f) // where the small artwork begins, 0..1
        // The small artwork is 16:9 at the top right; a playing trailer grows to the full width.
        val smallWidth = minOf(smallArt * (16f / 9f), maxWidth)
        val artWidth = smallWidth + (maxWidth - smallWidth) * expand

        Backdrop(
            shownItem,
            app.prefs.trailerAutoplay && resumed && !onAllTile && !inContinue,
            Modifier.align(Alignment.TopEnd).padding(top = NavHeight).size(artWidth, artHeight),
            onPlaying = { trailerPlaying = it },
        )

        // Edges of the small artwork blend into the background. The dark theme lets the
        // picture fade out under the text; the light theme keeps a short, clean edge.
        Box(
            Modifier.padding(top = NavHeight).fillMaxWidth().height(smallArt).alpha(1f - expand).background(
                if (light) Brush.horizontalGradient(0f to Palette.Bg, artStart to Palette.Bg, artStart + 0.05f to Color.Transparent)
                else Brush.horizontalGradient(0f to Palette.Bg, artStart to Palette.Bg, (artStart + 0.24f).coerceAtMost(1f) to Color.Transparent)
            )
        )
        // Full-screen trailer: darken the side the text sits on, only while the text is there.
        // Once the description fades, the shade fades with it so the picture is evenly lit.
        // Over moving video this is a dark shade in both themes; a pale wash would grey it.
        val shade = if (light) Color.Black else Palette.Bg
        Box(
            Modifier.matchParentSize().alpha(expand * textAlpha).background(
                Brush.horizontalGradient(
                    0f to shade.copy(alpha = 0.9f),
                    0.32f to shade.copy(alpha = 0.72f),
                    0.5f to shade.copy(alpha = 0.35f),
                    0.7f to Color.Transparent,
                )
            )
        )
        Box(
            Modifier.padding(top = NavHeight).fillMaxWidth().height(artHeight).background(
                Brush.verticalGradient(
                    (if (light) 0.86f else 0.7f - 0.2f * expand) to Color.Transparent, 1f to Palette.Bg,
                )
            )
        )

        // The tab bar fades into the picture itself (see NavFade in MainActivity).

        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(0.5f + 0.28f * expand).fillMaxWidth()) {
                shownItem?.let { item ->
                    Column(
                        Modifier.align(Alignment.BottomStart)
                            .alpha(textAlpha)
                            .padding(start = Gutter - 10.dp, bottom = 6.dp)
                            .fillMaxWidth(0.48f)
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        // Over a playing trailer the text turns white in both themes.
                        val ink = lerp(Palette.Ink, Color.White, if (light) expand else 0f)
                        val dim = lerp(Palette.Dim, Color(0xFFE6E6E6), if (light) expand else 0f)
                        val shadow = if (expand > 0.05f) TextShadow else null
                        // A long title shrinks to fit on one line (down to 20sp) rather than being cut off.
                        var titleSize by remember(item.displayTitle) { mutableStateOf(28f) }
                        T(
                            item.displayTitle, size = titleSize.sp, color = ink, weight = FontWeight.Bold, maxLines = 1,
                            lineHeight = 32.sp, shadow = shadow,
                            onTextLayout = { if (it.hasVisualOverflow && titleSize > 20f) titleSize -= 1f },
                        )
                        Spacer(Modifier.height(6.dp))
                        T(item.metaLine, size = 13.sp, color = dim, maxLines = 1, shadow = shadow)
                        Spacer(Modifier.height(8.dp))
                        T(item.summary, size = 13.sp, color = ink.copy(alpha = 0.86f + 0.14f * expand), maxLines = 2, lineHeight = 18.sp, shadow = shadow)
                        if (trailerPlaying) {
                            Spacer(Modifier.height(10.dp))
                            T(
                                if (item.type == "movie") "▶  Press OK to play" else "Press OK for episodes",
                                size = 13.sp, color = ink, weight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }

            Box(Modifier.weight(0.5f - 0.28f * expand).fillMaxWidth()) {
                when {
                    rows == null && error != null -> Column(Modifier.padding(start = Gutter, top = 12.dp)) {
                        T(error.orEmpty(), color = Palette.Dim)
                        Spacer(Modifier.height(12.dp))
                        Pill("Try again") { reload++ }
                    }
                    rows == null -> SkeletonRows(cardWidth = 100.dp, modifier = Modifier.padding(top = 2.dp))
                    rows.isEmpty() -> T(emptyText, Modifier.padding(start = Gutter, top = 12.dp), color = Palette.Dim)
                    else -> CompositionLocalProvider(LocalBringIntoViewSpec provides rowPin) {
                        // Coming down from the tab bar always lands on the first title of the first row.
                        LazyColumn(
                            Modifier.focusProperties {
                                @Suppress("DEPRECATION")
                                enter = { if (firstAttached) firstFocus else FocusRequester.Default }
                            },
                            contentPadding = PaddingValues(bottom = 130.dp),
                        ) {
                            itemsIndexed(rows, key = { _, h -> h.id }) { i, hub ->
                                HubRow(
                                    hub = hub,
                                    cardWidth = 100.dp,
                                    firstFocus = if (i == 0) firstFocus else null,
                                    onFirstAttached = { if (i == 0) firstAttached = it },
                                    titleColor = if (light && expand > 0.5f) Color.White else Palette.Ink,
                                    titleShadow = if (expand > 0.5f) TextShadow else null,
                                    onAllFocus = {
                                        // The "All" tile isn't a title: stop any trailer.
                                        onAllTile = true
                                        trailerPlaying = false
                                    },
                                    onFocus = { item ->
                                        onAllTile = false
                                        inContinue = hub.isContinue
                                        if (hub.isContinue) trailerPlaying = false
                                        // Moving the selection ends a playing trailer at once.
                                        if (trailerPlaying && item.ratingKey != shownItem?.ratingKey) {
                                            trailerPlaying = false
                                            shownItem = item
                                        }
                                        focusedItem = item
                                    },
                                    onClick = { item ->
                                        // OK during a film's trailer starts the film. Shows always
                                        // open their page, where the episodes are.
                                        if (trailerPlaying && item.type == "movie") {
                                            PlayerActivity.play(ctx, item.ratingKey, resume = true)
                                        } else {
                                            openItem(ctx, item, hub.isContinue)
                                        }
                                    },
                                    onSeeAll = { DetailActivity.grid(ctx, hub.key, hub.title) },
                                    onAll = { DetailActivity.grid(ctx, hub.allPath, hub.allLabel) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
