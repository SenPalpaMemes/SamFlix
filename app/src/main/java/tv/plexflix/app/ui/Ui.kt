package tv.plexflix.app.ui

import android.content.Context
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.graphics.Shadow
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.abs
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil.compose.AsyncImage
import tv.plexflix.app.App
import tv.plexflix.app.data.Hub
import tv.plexflix.app.data.PlexItem
import tv.plexflix.app.player.PlayerActivity

/** App colours. They are observable, so switching theme repaints every screen at once. */
object Palette {
    var Bg by mutableStateOf(Color(0xFF0A0A0D))
    var Surface by mutableStateOf(Color(0xFF1C1C22))
    var Ink by mutableStateOf(Color(0xFFF3F3F3))
    var Dim by mutableStateOf(Color(0xFFA9A9B2))
    var Accent by mutableStateOf(Color(0xFFFF5A3C))
    /** Background and text of whatever the remote has selected. */
    var Focus by mutableStateOf(Color.White)
    var OnFocus by mutableStateOf(Color.Black)
    /** Resting background of buttons. */
    var Chip by mutableStateOf(Color(0x2EFFFFFF))
    /** True for light themes, where artwork is kept clear of text instead of faded behind it. */
    var Light by mutableStateOf(false)
    /** The band behind the tab bar. */
    var NavBg by mutableStateOf(Color(0xFF0A0A0D))

    val themeNames = listOf("Dark", "Indie's Theme")

    fun apply(theme: Int) {
        Light = theme == 1
        if (theme == 1) {
            // Indie's Theme, after a cherry-blossom keyboard: white keys (the page), a pastel
            // pink frame and keys (tab bar, cards, buttons), hot-pink legends (highlights) and
            // a blossom branch (see BlossomBranch). The page is a soft blush rather than white,
            // which glares on a TV; text is the branch's dark cocoa, to read easily from the sofa.
            Bg = Color(0xFFF6E3E8); Surface = Color(0xFFF2CBD5); Ink = Color(0xFF4A2C31); Dim = Color(0xFF9A5A70)
            Accent = Color(0xFFE2457E); Focus = Color(0xFFE2457E); OnFocus = Color.White; Chip = Color(0xFFF0C3CF)
            NavBg = Color(0xFFF0C0CD)
        } else {
            Bg = Color(0xFF0A0A0D); Surface = Color(0xFF1C1C22); Ink = Color(0xFFF3F3F3); Dim = Color(0xFFA9A9B2)
            Accent = Color(0xFFFF5A3C); Focus = Color.White; OnFocus = Color.Black; Chip = Color(0x2EFFFFFF)
            NavBg = Bg
        }
    }
}

/** Soft shadow that keeps text readable over moving video. */
val TextShadow = Shadow(Color(0xCC000000), Offset(0f, 1.5f), 6f)

/** Height reserved for the tab bar at the top of the main screens. */
val NavHeight = 38.dp
/** How far the tab bar's colour fades out below it. */
val NavFade = 14.dp

/** Horizontal screen margin (TV overscan-safe). */
val Gutter = 48.dp

@Composable
fun app(): App = LocalContext.current.applicationContext as App

@Composable
fun T(
    text: String,
    modifier: Modifier = Modifier,
    size: TextUnit = 14.sp,
    color: Color = Palette.Ink,
    weight: FontWeight = FontWeight.Normal,
    maxLines: Int = Int.MAX_VALUE,
    lineHeight: TextUnit = TextUnit.Unspecified,
    align: TextAlign = TextAlign.Start,
    shadow: Shadow? = null,
    overflow: TextOverflow = TextOverflow.Ellipsis,
    onTextLayout: ((androidx.compose.ui.text.TextLayoutResult) -> Unit)? = null,
) {
    // Over a full-screen trailer (light theme) the page's dark text turns white.
    val over = LocalTextOverVideo.current
    // Matched ignoring transparency, so faded page text (e.g. a summary) turns white too.
    val solid = color.copy(alpha = 1f)
    val shown = when {
        !over -> color
        solid == Palette.Ink -> Color.White.copy(alpha = maxOf(color.alpha, 0.92f))
        solid == Palette.Dim -> Color(0xFFE2E2E2)
        else -> color
    }
    BasicText(
        text = text,
        modifier = modifier,
        style = TextStyle(
            color = shown, fontSize = size, fontWeight = weight, lineHeight = lineHeight, textAlign = align,
            shadow = shadow ?: if (over) TextShadow else null,
        ),
        maxLines = maxLines,
        overflow = overflow,
        onTextLayout = onTextLayout,
    )
}

/**
 * A summary that fits its space: the type steps down a little first, and if it still
 * doesn't fit, it ends at the last whole sentence that does, instead of mid-word.
 */
@Composable
fun FittedSummary(text: String, maxLines: Int, modifier: Modifier = Modifier, color: Color = Palette.Ink.copy(alpha = 0.88f)) {
    var size by remember(text) { mutableStateOf(13f) }
    var shown by remember(text) { mutableStateOf(text) }
    T(
        shown, modifier, size = size.sp, color = color, maxLines = maxLines, lineHeight = (size + 5f).sp,
        overflow = TextOverflow.Clip,
        onTextLayout = { r ->
            if (!r.hasVisualOverflow) return@T
            if (size > 11.5f) {
                size -= 0.5f
            } else {
                val end = r.getLineEnd(maxLines - 1, visibleEnd = true).coerceAtMost(shown.length)
                val cut = shown.substring(0, end)
                val sentence = maxOf(cut.lastIndexOf(". "), cut.lastIndexOf("! "), cut.lastIndexOf("? "))
                shown = if (sentence > cut.length / 3) cut.substring(0, sentence + 1)
                else cut.substringBeforeLast(' ').trimEnd(',', ';', ':', ' ') + "…"
            }
        },
    )
}

/** True inside an area whose text sits on a playing trailer (white text with a shadow). */
val LocalTextOverVideo = compositionLocalOf { false }

/**
 * Resting background of buttons. Over a full-screen trailer on a light theme (where their
 * text turns white) a soft dark tint, so the pale pink of Indie's Theme doesn't wash it out.
 */
@Composable
fun chipColor(): Color = if (Palette.Light && LocalTextOverVideo.current) Color(0x66000000) else Palette.Chip

/** Remote-focusable button. White when focused, like the rest of the focus language. */
@Composable
fun Pill(
    label: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    quiet: Boolean = false,
    pad: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    onFocus: () -> Unit = {},
    textSize: TextUnit = 14.sp,
    /** Weight for an unselected quiet pill (the tab bar uses a heavier one on light backgrounds). */
    quietWeight: FontWeight = FontWeight.Normal,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> Palette.Focus
        quiet -> Color.Transparent
        else -> chipColor()
    }
    val fg = when {
        focused -> Palette.OnFocus
        quiet && !selected -> Palette.Dim
        else -> Palette.Ink
    }
    Box(
        modifier
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocus()
            }
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(pad),
        contentAlignment = Alignment.Center,
    ) {
        T(label, size = textSize, color = fg, weight = if (selected || focused || !quiet) FontWeight.SemiBold else quietWeight, maxLines = 1)
    }
}

/** Focusable artwork tile: grows slightly and gets a white outline when focused. */
@Composable
fun ArtCard(
    imageUrl: String?,
    fallbackTitle: String,
    aspect: Float,
    modifier: Modifier = Modifier,
    progress: Float = 0f,
    badge: String? = null,
    onFocus: () -> Unit = {},
    watched: Boolean = false,
    onClick: () -> Unit,
) {
    val lowRam = app().lowRam
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.07f else 1f, tween(if (lowRam) 0 else 130), label = "card")
    val shape = RoundedCornerShape(5.dp)
    Box(
        modifier
            .aspectRatio(aspect)
            .zIndex(if (focused) 1f else 0f)
            // Focus sits on the card's resting size, before the grow-on-focus scaling. With
            // the scaling first, lists saw a slightly bigger card each time and nudged
            // themselves up and down to fit it.
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocus()
            }
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(Palette.Surface)
            .then(if (focused) Modifier.border(2.dp, Palette.Focus, shape) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (imageUrl != null) {
            AsyncImage(
                model = imageUrl,
                contentDescription = fallbackTitle,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            T(fallbackTitle, Modifier.padding(8.dp), size = 12.sp, color = Palette.Dim, maxLines = 3, align = TextAlign.Center)
        }
        if (watched) {
            // Watched: a small tick in the top-left corner, as in the Plex app.
            Box(
                Modifier.align(Alignment.TopStart).padding(4.dp).size(16.dp).clip(CircleShape).background(Color(0xE6000000)),
                contentAlignment = Alignment.Center,
            ) { T("✓", size = 10.sp, color = Color.White, weight = FontWeight.Bold) }
        }
        if (!badge.isNullOrEmpty()) {
            // Edition label, e.g. "Director's Cut", so two copies of a film can be told apart.
            Box(
                Modifier.align(Alignment.BottomStart).padding(3.dp).clip(RoundedCornerShape(2.dp))
                    .background(Color(0x8C000000)).padding(horizontal = 4.dp, vertical = 1.dp)
            ) { T(badge, size = 8.sp, color = Color(0xE6FFFFFF), maxLines = 1) }
        }
        if (progress > 0f) {
            // Watched so far: a rounded bar set in from the edges (clear of the focus border),
            // thick enough to read from the sofa.
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 8.dp, vertical = 7.dp)
                    .height(5.dp).clip(RoundedCornerShape(3.dp)).background(Color(0xB3000000))
            ) {
                Box(Modifier.fillMaxWidth(progress.coerceIn(0.03f, 1f)).fillMaxHeight().clip(RoundedCornerShape(3.dp)).background(Palette.Accent))
            }
        }
    }
}

@Composable
fun PosterCard(item: PlexItem, modifier: Modifier = Modifier, onFocus: () -> Unit = {}, onClick: () -> Unit) {
    val app = app()
    val url = if (app.lowRam) app.plex.image(item.posterPath, 180, 270) else app.plex.image(item.posterPath, 260, 390)
    ArtCard(
        url, item.displayTitle, 2f / 3f, modifier, item.progress, item.editionTitle.ifEmpty { null }, onFocus,
        watched = item.watched && item.viewOffset == 0L, onClick = onClick,
    )
}

/** One titled, horizontally scrolling row of posters. */
@Composable
fun HubRow(
    hub: Hub,
    cardWidth: Dp,
    firstFocus: FocusRequester?,
    onFocus: (PlexItem) -> Unit,
    onClick: (PlexItem) -> Unit,
    onSeeAll: () -> Unit,
    onAll: () -> Unit = {},
    onAllFocus: () -> Unit = {},
    titleColor: Color = Palette.Ink,
    titleShadow: Shadow? = null,
    onFirstAttached: (Boolean) -> Unit = {},
) {
    val hasAllTile = hub.allPath.isNotEmpty()
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.height(RowTitleHeight).padding(start = Gutter), contentAlignment = Alignment.CenterStart) {
            T(hub.title, size = 15.sp, color = titleColor, weight = FontWeight.SemiBold, maxLines = 1, shadow = titleShadow)
        }
        // Netflix-style: the selected poster stays at the left edge and the row moves under it.
        val gutterPx = with(LocalDensity.current) { Gutter.toPx() }
        CompositionLocalProvider(LocalBringIntoViewSpec provides remember(gutterPx) { PinSpec(gutterPx) }) {
        // A fresh position every time the row is shown: it always starts at the beginning.
        LazyRow(
            state = remember { LazyListState() },
            contentPadding = PaddingValues(horizontal = Gutter, vertical = RowPadding),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (hasAllTile) {
                item(key = "all-tile") {
                    AllTile(hub.allLabel, Modifier.width(cardWidth), onFocus = onAllFocus, onClick = onAll)
                }
            }
            itemsIndexed(hub.items, key = { i, x -> "$i-${x.ratingKey}" }) { i, item ->
                PosterCard(
                    item,
                    // Entering the rows selects the first title, not the "All" tile before it.
                    Modifier.width(cardWidth).then(
                        if (i == 0 && firstFocus != null) {
                            Modifier.focusRequester(firstFocus).onFirstAttach(onFirstAttached)
                        } else Modifier
                    ),
                    onFocus = { onFocus(item) },
                    onClick = { onClick(item) },
                )
            }
            if (hub.more && hub.key.isNotEmpty()) {
                item(key = "see-all") {
                    ArtCard(null, "See all", 2f / 3f, Modifier.width(cardWidth), onClick = onSeeAll)
                }
            }
        }
        }
    }
}

/** Reports whether this element is currently on screen (attached), so focus can be sent to it safely. */
@Composable
private fun Modifier.onFirstAttach(report: (Boolean) -> Unit): Modifier {
    DisposableEffect(Unit) {
        report(true)
        onDispose { report(false) }
    }
    return this
}

/** Poster-sized tile at the start of a row that opens a complete A-Z list ("All Movies"). */
@Composable
fun AllTile(label: String, modifier: Modifier = Modifier, onFocus: () -> Unit = {}, onClick: () -> Unit) {
    val lowRam = app().lowRam
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.07f else 1f, tween(if (lowRam) 0 else 130), label = "tile")
    val shape = RoundedCornerShape(5.dp)
    Column(
        modifier
            .aspectRatio(2f / 3f)
            .zIndex(if (focused) 1f else 0f)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocus()
            }
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(if (focused) Palette.Focus else chipColor())
            .border(1.dp, if (focused) Palette.Focus else Palette.Dim.copy(alpha = 0.5f), shape)
            .padding(8.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val ink = if (focused) Palette.OnFocus else Palette.Ink
        T(label, size = 14.sp, color = ink, weight = FontWeight.Bold, maxLines = 3, lineHeight = 18.sp, align = TextAlign.Center)
        T("A – Z   ›", Modifier.padding(top = 8.dp), size = 11.sp, color = ink.copy(alpha = 0.7f), maxLines = 1)
    }
}

/** Height of a row's title line, and the padding above and below its posters. */
val RowTitleHeight = 22.dp
val RowPadding = 10.dp

/**
 * Scroll rule for remote navigation: put the newly selected item [lead] pixels from the
 * start of the list, instead of the default "scroll just enough to make it visible".
 */
class PinSpec(private val lead: () -> Float) : BringIntoViewSpec {
    constructor(lead: Float) : this({ lead })

    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val distance = offset - lead()
        return if (abs(distance) < 1f) 0f else distance
    }
}

/**
 * What OK does on a title. Continue Watching resumes straight away; everything else
 * opens its details page (episodes and seasons open their show).
 */
fun openItem(ctx: Context, item: PlexItem, resumeDirectly: Boolean) {
    when {
        item.type == "collection" ->
            DetailActivity.grid(ctx, "/library/collections/${item.ratingKey}/children", item.title)
        // A part-watched film in Continue Watching resumes straight away.
        resumeDirectly && item.type == "movie" && item.viewOffset > 0 ->
            PlayerActivity.play(ctx, item.ratingKey, resume = true)
        // Anything from a show opens the show's page on the right season, never the player.
        item.isEpisode && item.grandparentRatingKey.isNotEmpty() ->
            DetailActivity.details(ctx, item.grandparentRatingKey, item.parentRatingKey, item.ratingKey)
        item.type == "season" && item.parentRatingKey.isNotEmpty() ->
            DetailActivity.details(ctx, item.parentRatingKey, item.ratingKey)
        else -> DetailActivity.details(ctx, item.ratingKey)
    }
}

/**
 * Placeholder rows shown while a page's rows load: the same shape as the real rows, gently
 * pulsing, so the page looks ready at once and the posters drop into place. Still on
 * low-memory devices and with "Reduce motion" on.
 */
@Composable
fun SkeletonRows(cardWidth: Dp, rows: Int = 2, modifier: Modifier = Modifier) {
    val still = app().lowRam
    val pulse = if (still) 0.55f else {
        val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "skeleton")
        val a by t.animateFloat(
            0.35f, 0.7f,
            androidx.compose.animation.core.infiniteRepeatable<Float>(tween(800), androidx.compose.animation.core.RepeatMode.Reverse),
            label = "pulse",
        )
        a
    }
    val shape = RoundedCornerShape(5.dp)
    Column(modifier.fillMaxWidth().graphicsLayer { alpha = pulse }) {
        repeat(rows) {
            Box(Modifier.height(RowTitleHeight).padding(start = Gutter), contentAlignment = Alignment.CenterStart) {
                Box(Modifier.width(140.dp).height(12.dp).clip(RoundedCornerShape(3.dp)).background(Palette.Surface))
            }
            Row(
                Modifier.padding(horizontal = Gutter, vertical = RowPadding),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                repeat(9) { Box(Modifier.width(cardWidth).aspectRatio(2f / 3f).clip(shape).background(Palette.Surface)) }
            }
        }
    }
}


/**
 * A cherry-blossom branch for Indie's Theme: a dark branch coming in from the right with
 * pink five-petal blossoms, buds, a couple of leaves and two petals falling. Drawn, not an
 * image, so it's sharp on any TV. It may draw below its own bounds (blossoms hang down).
 */
@Composable
fun BlossomBranch(modifier: Modifier = Modifier) {
    androidx.compose.foundation.Canvas(modifier) {
        val w = size.width
        val d = density
        fun pt(fx: Float, y: Float) = Offset(w * fx, y * d)
        val branch = Color(0xFF5B3F37)
        val petal = Color(0xFFF6A5BE)
        val petalLight = Color(0xFFFCD6E1)
        val heart = Color(0xFFD93C74)
        val bud = Color(0xFFEB6F98)
        val leaf = Color(0xFF86A95F)

        fun stroke(width: Float, p: List<Offset>) {
            val path = androidx.compose.ui.graphics.Path().apply {
                moveTo(p[0].x, p[0].y)
                if (p.size == 4) cubicTo(p[1].x, p[1].y, p[2].x, p[2].y, p[3].x, p[3].y)
                else quadraticTo(p[1].x, p[1].y, p[2].x, p[2].y)
            }
            drawPath(path, branch, style = androidx.compose.ui.graphics.drawscope.Stroke(width * d, cap = androidx.compose.ui.graphics.StrokeCap.Round))
        }
        // The branch, thicker where it comes in, and its twigs.
        stroke(4.2f, listOf(pt(1.02f, 4f), pt(0.86f, 8f), pt(0.74f, 13f), pt(0.62f, 19f)))
        stroke(2.6f, listOf(pt(0.62f, 19f), pt(0.45f, 28f), pt(0.30f, 44f), pt(0.06f, 60f)))
        stroke(1.6f, listOf(pt(0.66f, 17f), pt(0.62f, 32f), pt(0.56f, 44f)))
        stroke(1.4f, listOf(pt(0.38f, 37f), pt(0.34f, 26f), pt(0.29f, 21f)))
        stroke(1.3f, listOf(pt(0.84f, 9f), pt(0.82f, 22f), pt(0.79f, 31f)))
        stroke(1.2f, listOf(pt(0.20f, 52f), pt(0.17f, 64f), pt(0.13f, 70f)))

        fun leafAt(c: Offset, deg: Float) = rotate(deg, c) {
            drawOval(leaf, Offset(c.x - 6f * d, c.y - 2.4f * d), androidx.compose.ui.geometry.Size(12f * d, 4.8f * d))
        }
        leafAt(pt(0.70f, 20f), -25f)
        leafAt(pt(0.27f, 49f), 35f)
        leafAt(pt(0.88f, 13f), 20f)

        fun blossom(c: Offset, r: Float, turn: Float) {
            val rr = r * d
            for (i in 0 until 5) {
                val a = Math.toRadians((turn + i * 72f).toDouble())
                val pc = Offset(c.x + (kotlin.math.cos(a) * rr * 0.55f).toFloat(), c.y + (kotlin.math.sin(a) * rr * 0.55f).toFloat())
                drawCircle(petal, rr * 0.52f, pc)
                drawCircle(petalLight, rr * 0.30f, Offset((pc.x + c.x) / 2, (pc.y + c.y) / 2))
            }
            drawCircle(heart, rr * 0.22f, c)
            for (i in 0 until 5) {
                val a = Math.toRadians((turn + 36f + i * 72f).toDouble())
                drawCircle(heart, rr * 0.07f, Offset(c.x + (kotlin.math.cos(a) * rr * 0.36f).toFloat(), c.y + (kotlin.math.sin(a) * rr * 0.36f).toFloat()))
            }
        }
        blossom(pt(0.93f, 6f), 7f, 10f)
        blossom(pt(0.76f, 15f), 9.5f, 40f)
        blossom(pt(0.79f, 33f), 6.5f, 0f)
        blossom(pt(0.60f, 34f), 7.5f, 25f)
        blossom(pt(0.52f, 22f), 8f, 60f)
        blossom(pt(0.44f, 33f), 6f, 15f)
        blossom(pt(0.29f, 20f), 7f, 50f)
        blossom(pt(0.22f, 53f), 9f, 30f)
        blossom(pt(0.12f, 71f), 6f, 5f)
        for ((fx, y, r) in listOf(Triple(0.97f, 15f, 2.8f), Triple(0.57f, 46f, 2.6f), Triple(0.35f, 54f, 2.8f), Triple(0.05f, 62f, 2.4f), Triple(0.68f, 26f, 2.3f))) {
            drawCircle(bud, r * d, pt(fx, y))
        }
        // Two petals on their way down.
        fun falling(c: Offset, deg: Float, r: Float) = rotate(deg, c) {
            drawOval(petal, Offset(c.x - r * d, c.y - r * 0.62f * d), androidx.compose.ui.geometry.Size(2 * r * d, 1.24f * r * d))
        }
        falling(pt(0.47f, 80f), 30f, 4.5f)
        falling(pt(0.33f, 90f), -20f, 3.8f)
    }
}


/**
 * How visible the text over a trailer is: full at first, then, a few seconds into the
 * trailer, eased down so the picture takes over. Back to full as soon as it stops.
 */
@Composable
fun trailerTextAlpha(playing: Boolean): Float {
    var dimmed by remember { mutableStateOf(false) }
    LaunchedEffect(playing) {
        dimmed = false
        if (playing) {
            kotlinx.coroutines.delay(TRAILER_TEXT_FADE_AFTER_MS)
            dimmed = true
        }
    }
    val alpha by animateFloatAsState(
        if (dimmed) TRAILER_TEXT_DIM else 1f,
        tween(if (dimmed) 1500 else 250),
        label = "trailerText",
    )
    return alpha
}

/** When, into a playing trailer, the text over it fades, and how far. */
const val TRAILER_TEXT_FADE_AFTER_MS = 6000L
const val TRAILER_TEXT_DIM = 0.35f
