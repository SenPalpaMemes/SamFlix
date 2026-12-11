package tv.plexflix.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.window.Dialog
import tv.plexflix.app.data.DownloadChoice
import tv.plexflix.app.data.DownloadChoices
import tv.plexflix.app.player.DeviceVideo
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tv.plexflix.app.data.Download
import tv.plexflix.app.data.PlexItem
import tv.plexflix.app.data.formatSize
import tv.plexflix.app.player.PlayerActivity

/** The local cache tab: everything downloaded or downloading, with play and remove. */
@Composable
fun DownloadsScreen(firstFocus: FocusRequester? = null) {
    val app = app()
    val ctx = LocalContext.current
    val items = app.downloads.items
    val storage = app.downloads.shownStorage
    LaunchedEffect(Unit) { app.downloads.pollVolumes(force = true) }

    // Starts below the tab bar so "down" from the tabs can reach it (see Settings).
    LazyColumn(
        Modifier.padding(top = NavHeight + 4.dp).fillMaxSize(),
        contentPadding = PaddingValues(start = Gutter, end = Gutter, top = 6.dp, bottom = 40.dp),
    ) {
        item {
            T("Downloads", Modifier.padding(start = 14.dp), size = 24.sp, weight = FontWeight.Bold)
            T(
                if (storage == null) "No storage device found. Plug in a USB drive, or pick a device in Settings."
                else "${storage.label}  ·  ${formatSize(storage.freeBytes)} free",
                Modifier.padding(start = 14.dp, top = 4.dp, bottom = 12.dp), size = 13.sp, color = Palette.Dim,
            )
        }
        if (items.isEmpty()) {
            item {
                T("Nothing downloaded yet. Open a film or a season and choose Download.",
                    Modifier.padding(start = 14.dp), color = Palette.Dim)
            }
        }
        itemsIndexed(items, key = { _, d -> d.ratingKey }) { i, d ->
            DownloadRow(
                d,
                if (i == 0) firstFocus else null,
                onOpen = {
                    when (d.state) {
                        Download.DONE -> PlayerActivity.play(ctx, d.ratingKey, resume = true)
                        Download.FAILED -> app.downloads.retry(d.ratingKey)
                    }
                },
                onRemove = { app.downloads.remove(d.ratingKey) },
            )
        }
        if (items.size > 1) {
            item {
                Spacer(Modifier.height(14.dp))
                Pill("Remove all downloads", Modifier.padding(start = 14.dp)) { app.downloads.removeAll() }
            }
        }
    }
}

@Composable
private fun DownloadRow(d: Download, focus: FocusRequester?, onOpen: () -> Unit, onRemove: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val ink = if (focused) Palette.OnFocus else Palette.Ink
    val dim = if (focused) Palette.OnFocus.copy(alpha = 0.7f) else Palette.Dim
    val status = when (d.state) {
        Download.DONE -> "Downloaded  ·  ${formatSize(d.totalBytes)}  ·  press OK to play"
        Download.DOWNLOADING -> "Downloading ${d.percent}%  ·  ${formatSize(d.doneBytes)} of ${formatSize(d.totalBytes)}"
        Download.PREPARING -> "The server is making the smaller version: ${d.preparePercent}%"
        Download.FAILED -> if (d.failedForSpace) "Failed: ${d.error}" else "Failed: ${d.error}  ·  press OK to try again"
        else -> "Waiting to download"
    }
    Row(Modifier.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(
            Modifier
                .width(640.dp)
                .then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
                .onFocusChanged { focused = it.isFocused }
                .clip(RoundedCornerShape(6.dp))
                .background(if (focused) Palette.Focus else Color.Transparent)
                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onOpen)
                .padding(horizontal = 14.dp, vertical = 7.dp),
        ) {
            val name = listOf(d.title, d.subtitle, d.label).filter { it.isNotEmpty() }.joinToString("   ")
            T(name, size = 15.sp, color = ink, weight = FontWeight.Medium, maxLines = 1)
            T(status, size = 12.sp, color = if (d.state == Download.FAILED && !focused) Color(0xFFE5484D) else dim, maxLines = 2)
        }
        Spacer(Modifier.width(12.dp))
        Pill("Remove", onClick = onRemove)
    }
}

/** A download chooser being offered: what for, and the choices. */
internal class Offer(val heading: String, val choices: List<DownloadChoice>, val preferred: Int = -1, val replace: Boolean = false)

/**
 * Works out how a title (or a season) can be downloaded and either starts straight away
 * (one obvious choice that fits) or offers the choices, each with its size and, where it
 * can't be picked, why: not enough space, or a 4K picture this TV can't show.
 */
@Stable
class DownloadStarter(private val app: tv.plexflix.app.App, private val ctx: android.content.Context) {
    var checking by mutableStateOf(false)
        private set
    internal var offer by mutableStateOf<Offer?>(null)

    /**
     * [originalFirst]: the full-quality original is selected first (from the player's Picture
     * button), and picking replaces a compressed download already on the drive.
     */
    suspend fun start(items: List<PlexItem>, heading: String, alwaysAsk: Boolean = false, originalFirst: Boolean = false) {
        if (checking || items.isEmpty()) return
        checking = true
        val choices = try {
            val device = DeviceVideo(ctx)
            if (items.size == 1) DownloadChoices.forItem(app, items[0], device) else DownloadChoices.forEpisodes(app, items, device)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        } finally {
            checking = false
        }
        android.util.Log.i("SamFlix", "Download choices: " + choices.joinToString { c ->
            "${c.title} [${c.detail}]" + (c.blocked?.let { " (can't: $it)" } ?: "")
        })
        if (choices.isEmpty()) {
            toast("Couldn't find a file to download for this title.")
            return
        }
        app.downloads.pollVolumes(force = true)
        val space = app.downloads.shownSpaceForNew()
        val usable = choices.filter { it.blocked == null && it.bytes <= space }
        // One version, nothing smaller to offer, and it fits: no need to ask.
        if (!alwaysAsk && !originalFirst && choices.size == 1 && usable.size == 1) return pick(usable[0])
        val preferred = if (!originalFirst) -1 else choices.indexOfFirst { c -> c.plans.all { it.fourK && it.convertResolution.isEmpty() } }
        offer = Offer(heading, choices, preferred, replace = originalFirst)
    }

    fun pick(choice: DownloadChoice) {
        val replacing = offer?.replace == true
        offer = null
        if (replacing) for (plan in choice.plans) {
            // Swapping a compressed download for the original.
            val had = app.downloads.find(plan.item.ratingKey)
            if (had != null && had.converted) app.downloads.remove(plan.item.ratingKey)
        }
        var problem: String? = null
        for (plan in choice.plans) problem = app.downloads.enqueue(plan) ?: problem
        problem?.let(::toast)
    }

    private fun toast(text: String) = Toast.makeText(ctx, text, Toast.LENGTH_LONG).show()

    companion object {
        /** A title whose details page should open its download choices, original first. */
        @Volatile var offerOriginalFor: String? = null
    }
}

@Composable
fun rememberDownloadStarter(): DownloadStarter {
    val app = app()
    val ctx = LocalContext.current
    val starter = remember { DownloadStarter(app, ctx) }
    starter.offer?.let { o -> DownloadChooser(o, onPick = starter::pick, onDismiss = { starter.offer = null }) }
    return starter
}

/** The versions on offer, each with its size and whether it fits on the drive. */
@Composable
private fun DownloadChooser(offer: Offer, onPick: (DownloadChoice) -> Unit, onDismiss: () -> Unit) {
    val app = app()
    val storage = app.downloads.shownStorage
    val space = app.downloads.shownSpaceForNew()
    val first = remember { FocusRequester() }
    // The page behind may be over a trailer (light text); the chooser has its own background.
    Dialog(onDismissRequest = onDismiss) { CompositionLocalProvider(LocalTextOverVideo provides false) {
        Column(
            Modifier.width(720.dp).clip(RoundedCornerShape(12.dp)).background(Palette.Surface).padding(22.dp),
        ) {
            T(offer.heading, size = 20.sp, weight = FontWeight.Bold, maxLines = 2)
            T(
                "${formatSize(space)} free for downloads on ${storage?.label ?: "the drive"}",
                Modifier.padding(top = 4.dp, bottom = 12.dp), size = 13.sp, color = Palette.Dim,
            )
            val firstUsable = offer.preferred.takeIf { i -> offer.choices.getOrNull(i)?.let { it.blocked == null && it.bytes <= space } == true }
                ?: offer.choices.indexOfFirst { it.blocked == null && it.bytes <= space }.coerceAtLeast(0)
            offer.choices.forEachIndexed { i, c ->
                val problem = c.blocked ?: if (c.bytes > space) {
                    "Not enough space: needs ${formatSize(c.bytes)}${if (c.estimated) " or so" else ""}, " +
                        "${formatSize(space)} free. Remove some downloads or use a bigger drive."
                } else null
                ChoiceRow(c, problem, if (i == firstUsable) Modifier.focusRequester(first) else Modifier) { if (problem == null) onPick(c) }
            }
            Spacer(Modifier.height(10.dp))
            Pill("Cancel", onClick = onDismiss)
        }
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    } }
}

@Composable
private fun ChoiceRow(c: DownloadChoice, problem: String?, modifier: Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val ok = problem == null
    val ink = when {
        focused -> Palette.OnFocus
        ok -> Palette.Ink
        else -> Palette.Ink.copy(alpha = 0.55f)
    }
    val dim = if (focused) Palette.OnFocus.copy(alpha = 0.75f) else Palette.Dim
    Row(
        modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(8.dp))
            .background(if (focused) (if (ok) Palette.Focus else Palette.Chip) else Color.Transparent)
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            T(c.title, size = 16.sp, color = ink, weight = FontWeight.SemiBold, maxLines = 1)
            if (c.detail.isNotEmpty()) T(c.detail, size = 12.sp, color = dim, maxLines = 1)
            if (problem != null) {
                T(problem, size = 12.sp, color = if (focused && ok) dim else Color(0xFFE5484D), weight = FontWeight.Medium, maxLines = 2)
            }
        }
        Spacer(Modifier.width(16.dp))
        T((if (c.estimated) "about " else "") + formatSize(c.bytes), size = 15.sp, color = ink, weight = FontWeight.SemiBold, maxLines = 1)
    }
}

/**
 * Download button for a details page. Shows where the title is in the queue; pressing
 * it again cancels or removes the download. [compact] is the button under an episode.
 */
@Composable
fun DownloadPill(item: PlexItem, compact: Boolean = false, modifier: Modifier = Modifier) {
    val app = app()
    val ctx = LocalContext.current
    val d = app.downloads.items.firstOrNull { it.ratingKey == item.ratingKey }
    val scope = rememberCoroutineScope()
    val starter = rememberDownloadStarter()
    val heading = if (item.isEpisode) "Download ${item.episodeLabel}  ${item.title}" else "Download ${item.title}"
    // Opened from the player's Picture button: offer the full-quality original straight away.
    LaunchedEffect(item.ratingKey) {
        if (!compact && DownloadStarter.offerOriginalFor == item.ratingKey) {
            DownloadStarter.offerOriginalFor = null
            starter.start(listOf(item), heading, alwaysAsk = true, originalFirst = true)
        }
    }
    val onClick: () -> Unit = {
        when {
            d == null -> scope.launch { starter.start(listOf(item), heading) }
            // Out of space: choose again (a smaller version, or after making room).
            d.failedForSpace -> {
                app.downloads.remove(item.ratingKey)
                scope.launch { starter.start(listOf(item), heading, alwaysAsk = true) }
            }
            d.state == Download.FAILED -> app.downloads.retry(item.ratingKey)
            else -> app.downloads.remove(item.ratingKey)
        }
    }
    // A failed download says why as soon as it is selected.
    val onFocus = { if (d?.state == Download.FAILED && d.error.isNotEmpty()) Toast.makeText(ctx, d.error, Toast.LENGTH_LONG).show() }
    if (compact) {
        EpisodeDownloadButton(d, starter.checking, modifier, onFocus, onClick)
        return
    }
    val version = d?.label?.takeIf { it.isNotEmpty() }?.let { " · $it" }.orEmpty()
    val label = when {
        starter.checking -> "Checking…"
        d == null -> "Download"
        d.state == Download.DONE -> "Downloaded$version ✓  (remove)"
        d.state == Download.DOWNLOADING -> "Downloading ${d.percent}%  (cancel)"
        d.state == Download.PREPARING -> "Server preparing ${d.preparePercent}%  (cancel)"
        d.failedForSpace -> "Not enough space  (choose again)"
        d.state == Download.FAILED -> "Download failed  (retry)"
        else -> "Queued  (cancel)"
    }
    Pill(label, modifier, onFocus = onFocus, onClick = onClick)
}

/**
 * The button under an episode: as wide as the picture, its label centred. While
 * downloading, it fills up from the left.
 */
@Composable
private fun EpisodeDownloadButton(d: Download?, checking: Boolean, modifier: Modifier, onFocus: () -> Unit, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val label = when {
        checking -> "Checking…"
        d == null -> "↓  Download"
        d.state == Download.DONE -> "✓  Downloaded"
        d.state == Download.DOWNLOADING -> "↓  ${d.percent}%"
        d.state == Download.PREPARING -> "Preparing ${d.preparePercent}%"
        d.failedForSpace -> "!  Not enough space"
        d.state == Download.FAILED -> "!  Failed · retry"
        else -> "Queued"
    }
    val fill = when (d?.state) {
        Download.DOWNLOADING -> (d?.percent ?: 0) / 100f
        Download.PREPARING -> (d?.preparePercent ?: 0) / 100f
        else -> 0f
    }
    val failed = d?.state == Download.FAILED
    val fg = when {
        focused -> Palette.OnFocus
        failed -> Color(0xFFE5484D)
        d?.state == Download.DONE -> Palette.Ink
        else -> Palette.Dim
    }
    Box(
        modifier
            .fillMaxWidth()
            .height(30.dp)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocus()
            }
            .clip(RoundedCornerShape(6.dp))
            .background(if (focused) Palette.Focus else chipColor().let { it.copy(alpha = it.alpha * 0.7f) })
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (fill > 0f) {
            Box(
                Modifier.align(Alignment.CenterStart).fillMaxWidth(fill).fillMaxHeight()
                    .background(Palette.Accent.copy(alpha = if (focused) 0.35f else 0.45f))
            )
        }
        T(label, size = 12.sp, color = fg, weight = if (focused || failed) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1)
    }
}

/** "Download season": every episode not already downloaded, in the version chosen. */
@Composable
fun SeasonDownloadPill(episodes: List<PlexItem>, seasonName: String) {
    val app = app()
    val scope = rememberCoroutineScope()
    val starter = rememberDownloadStarter()
    val have = episodes.count { ep -> app.downloads.items.any { dl -> dl.ratingKey == ep.ratingKey } }
    val label = when {
        starter.checking -> "Checking…"
        have == 0 -> "Download season"
        have == episodes.size -> "Season downloaded ✓"
        else -> "Download season  ($have of ${episodes.size})"
    }
    Pill(label) {
        val missing = episodes.filter { ep -> app.downloads.items.none { it.ratingKey == ep.ratingKey } }
        if (missing.isNotEmpty()) {
            val what = if (missing.size == 1) "1 episode" else "${missing.size} episodes"
            scope.launch { starter.start(missing, "Download $seasonName ($what)", alwaysAsk = true) }
        }
    }
}
