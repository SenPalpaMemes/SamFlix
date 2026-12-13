package tv.plexflix.app.ui

import tv.plexflix.app.player.SubtitleStyle
import tv.plexflix.app.player.TvPower
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tv.plexflix.app.BuildConfig
import tv.plexflix.app.data.QUALITIES
import tv.plexflix.app.data.formatSize

/** One line on the settings page. A null [onClick] makes it a section heading. */
private class SettingLine(val title: String, val hint: String = "", val value: String = "", val onClick: (() -> Unit)? = null)

private fun onOff(on: Boolean) = if (on) "On" else "Off"

/**
 * Settings, grouped like the standard Plex TV app. Pressing OK on a line switches it
 * on/off or moves to its next choice. Every setting here changes real behaviour.
 */
@Composable
fun SettingsScreen(onSignOut: () -> Unit, onSwitchServer: () -> Unit) {
    val app = app()
    val prefs = app.prefs
    var version by remember { mutableIntStateOf(0) } // bumped after each change to redraw
    val ctx = androidx.compose.ui.platform.LocalContext.current
    fun change(block: () -> Unit): () -> Unit = { block(); version++ }
    // Back from Android's own screens (allowing SamFlix to turn the TV off): show what changed.
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { version++ }

    val skipChoices = listOf("Off", "Show Skip button", "Skip automatically")
    val sizes = listOf("Small", "Normal", "Large", "Extra large")
    val subtitleModes = listOf("Automatic", "Forced only", "Always on", "Only when chosen")
    val subtitleModeHelp = listOf(
        "Forced subtitles, plus subtitles in your language when the audio is in another language.",
        "Only forced subtitles, which translate foreign dialogue in an otherwise understandable film.",
        "Subtitles in your language whenever there are some, plus forced subtitles.",
        "Off unless subtitles are chosen in the player or in Plex.",
    )
    val quality = { i: Int -> QUALITIES[i.coerceIn(0, QUALITIES.lastIndex)].label }

    version.hashCode() // read so the list is rebuilt after a change
    val storages = app.downloads.volumes.orEmpty()
    val storage = app.downloads.shownStorage
    LaunchedEffect(Unit) { app.downloads.pollVolumes(force = true) }
    val lines = listOf(
        SettingLine("Video quality"),
        SettingLine("Home streaming quality", "Used when the server is on the same network.", quality(prefs.qualityLocal),
            change { prefs.qualityLocal = (prefs.qualityLocal + 1) % QUALITIES.size }),
        SettingLine("Remote streaming quality", "Used when watching away from the server's network.", quality(prefs.qualityRemote),
            change { prefs.qualityRemote = (prefs.qualityRemote + 1) % QUALITIES.size }),
        SettingLine("Adjust quality automatically", "Lowers quality when the connection can't keep up, and raises it again when it recovers.",
            onOff(prefs.autoQuality), change { prefs.autoQuality = !prefs.autoQuality }),
        SettingLine("Show quality notices", "A small notice in the corner of the picture when quality changes.",
            onOff(prefs.qualityPopup), change { prefs.qualityPopup = !prefs.qualityPopup }),

        SettingLine("Video"),
        SettingLine("Allow Direct Play", "Play files exactly as stored. Turn off only for troubleshooting.",
            onOff(prefs.directPlay), change { prefs.directPlay = !prefs.directPlay }),
        SettingLine("Allow Direct Stream", "When converting, let the server copy compatible video instead of re-encoding it.",
            onOff(prefs.directStream), change { prefs.directStream = !prefs.directStream }),
        SettingLine("Match TV refresh rate to the video", "Removes judder on 24p films. The screen may go black briefly when playback starts.",
            onOff(prefs.matchFrameRate), change { prefs.matchFrameRate = !prefs.matchFrameRate }),

        SettingLine("Audio"),
        SettingLine("Audio passthrough", "Send Dolby and DTS sound untouched to the TV or receiver. Off decodes it on this device.",
            onOff(prefs.passthrough), change { prefs.passthrough = !prefs.passthrough }),

        SettingLine("Subtitles"),
        SettingLine("Show subtitles", subtitleModeHelp[prefs.subtitleMode.coerceIn(0, 3)],
            subtitleModes[prefs.subtitleMode.coerceIn(0, 3)], change { prefs.subtitleMode = (prefs.subtitleMode + 1) % 4 }),
        SettingLine("Subtitle language", "Used for foreign-audio and always-on subtitles.",
            languageName(prefs.subtitleLanguage), change {
                val i = SUBTITLE_LANGUAGES.indexOf(prefs.subtitleLanguage)
                prefs.subtitleLanguage = SUBTITLE_LANGUAGES[(i + 1) % SUBTITLE_LANGUAGES.size]
            }),
        SettingLine("Subtitle size", "", sizes[prefs.subtitleSize.coerceIn(0, 3)], change { prefs.subtitleSize = (prefs.subtitleSize + 1) % 4 }),
        SettingLine("Subtitle colour", "The colour of subtitle text.",
            SubtitleStyle.COLOURS[prefs.subtitleColour.coerceIn(0, SubtitleStyle.COLOURS.lastIndex)].first,
            change { prefs.subtitleColour = (prefs.subtitleColour + 1) % SubtitleStyle.COLOURS.size }),
        SettingLine("Subtitle position", SubtitleStyle.POSITION_HELP[prefs.subtitlePosition.coerceIn(0, 2)],
            SubtitleStyle.POSITIONS[prefs.subtitlePosition.coerceIn(0, 2)],
            change { prefs.subtitlePosition = (prefs.subtitlePosition + 1) % SubtitleStyle.POSITIONS.size }),
        SettingLine("Subtitle font",
            if (prefs.subtitleFont == 1) "Subtitles come from OpenSubtitles and are drawn by the app, so OpenDyslexic applies whether or not the server converts the video."
            else "Standard leaves subtitles to the Plex server. OpenDyslexic has heavier letter bottoms that help some readers with dyslexia.",
            if (prefs.subtitleFont == 1) "OpenDyslexic" else "Standard",
            change { prefs.subtitleFont = if (prefs.subtitleFont == 1) 0 else 1 }),
        SettingLine("Colour blindness",
            SubtitleStyle.COLOUR_BLIND_HELP[prefs.subtitleColourBlind.coerceIn(0, 3)] +
                if (prefs.subtitleColourBlind != 0) " Subtitles come from OpenSubtitles and are drawn by the app." else "",
            SubtitleStyle.COLOUR_BLIND[prefs.subtitleColourBlind.coerceIn(0, 3)],
            change { prefs.subtitleColourBlind = (prefs.subtitleColourBlind + 1) % SubtitleStyle.COLOUR_BLIND.size }),
        SettingLine("Subtitle background", "A dark box behind subtitle text.",
            onOff(prefs.subtitleBackground), change { prefs.subtitleBackground = !prefs.subtitleBackground }),
        SettingLine("Burn subtitles into converted video", "Automatic burns in only the formats that need it.",
            if (prefs.burnSubtitles) "Always" else "Automatic", change { prefs.burnSubtitles = !prefs.burnSubtitles }),

        SettingLine("Playback"),
        SettingLine("Show format badges", "4K, HD, Dolby Vision, Atmos and so on, in the top-left corner for a few seconds when playback starts.",
            onOff(prefs.playerBadges), change { prefs.playerBadges = !prefs.playerBadges }),
        SettingLine("Dolby Vision for UHD Blu-ray remuxes",
            "Converts the Dolby Vision in UHD Blu-ray copies on this device, so a Dolby Vision TV shows it. Off plays them in HDR10.",
            onOff(prefs.dvP7), change { prefs.dvP7 = !prefs.dvP7 }),
        *(if (BuildConfig.TEST_TOGGLES) arrayOf(
            SettingLine("Test: make Dolby Vision conversion fail", "Test builds only. Checks that playback falls back to HDR10.",
                onOff(prefs.testDvFail), change { prefs.testDvFail = !prefs.testDvFail }),
        ) else emptyArray()),
        SettingLine("Play next episode automatically", "", onOff(prefs.autoPlayNext), change { prefs.autoPlayNext = !prefs.autoPlayNext }),
        SettingLine("Ask if I'm still watching after",
            "Episodes playing one after another with no remote press. With no answer in 5 minutes, playback stops and the TV can sleep.",
            if (prefs.stillWatchingHours == 1) "1 hour" else "${prefs.stillWatchingHours} hours",
            change { prefs.stillWatchingHours = prefs.stillWatchingHours % 4 + 1 }),
        SettingLine("Turn the TV off if no one answers",
            when {
                !prefs.tvOffWhenNoAnswer -> "Off: playback stops and the TV sleeps on its own timer."
                TvPower.allowed(ctx) -> "After 5 minutes without an answer this box goes to sleep, and the TV turns off with it if HDMI-CEC is on."
                !TvPower.supported(ctx) -> "This TV box doesn't let apps turn it off. Playback stops and it sleeps on its own timer."
                TvPower.canAsk(ctx) -> "Needs your OK first: select this to allow it. Until then playback only stops."
                else -> "This box needs a one-off setup from a computer first (see the SamFlix guide). Until then playback only stops."
            },
            when {
                !prefs.tvOffWhenNoAnswer -> "Off"
                TvPower.allowed(ctx) -> "On"
                !TvPower.supported(ctx) -> "Not available"
                TvPower.canAsk(ctx) -> "Allow"
                else -> "Needs setup"
            },
            change {
                when {
                    prefs.tvOffWhenNoAnswer && !TvPower.allowed(ctx) -> (ctx as? android.app.Activity)?.let { TvPower.askToAllow(it) }
                    prefs.tvOffWhenNoAnswer -> { prefs.tvOffWhenNoAnswer = false; TvPower.giveBack(ctx) }
                    else -> {
                        prefs.tvOffWhenNoAnswer = true
                        if (!TvPower.allowed(ctx)) (ctx as? android.app.Activity)?.let { TvPower.askToAllow(it) }
                    }
                }
            }),
        SettingLine("Intros", "Uses the intro markers detected by the Plex server.",
            skipChoices[prefs.skipIntro.coerceIn(0, 2)], change { prefs.skipIntro = (prefs.skipIntro + 1) % 3 }),
        SettingLine("Credits", "Uses the credits markers detected by the Plex server.",
            skipChoices[prefs.skipCredits.coerceIn(0, 2)], change { prefs.skipCredits = (prefs.skipCredits + 1) % 3 }),

        SettingLine("Browsing"),
        SettingLine("Play trailers while browsing", "Starts after a title has been selected for 5 seconds.",
            onOff(prefs.trailerAutoplay), change { prefs.trailerAutoplay = !prefs.trailerAutoplay }),
        SettingLine("Trailer sound", "Off plays trailers silently.", onOff(prefs.trailerSound), change { prefs.trailerSound = !prefs.trailerSound }),
        SettingLine("Reduce motion", "Turns off animations and uses smaller artwork. Helps on slow devices.",
            onOff(prefs.reduceMotion), change { prefs.reduceMotion = !prefs.reduceMotion }),
        SettingLine("Show clock", "", onOff(prefs.showClock), change { prefs.showClock = !prefs.showClock }),

        SettingLine("Local cache"),
        SettingLine("Download to a local cache", "Adds a Download button to titles and a Downloads tab. Downloaded titles play from the drive.",
            onOff(prefs.cacheEnabled), change { prefs.cacheEnabled = !prefs.cacheEnabled }),
        SettingLine("Storage device", "Plug in a USB drive and choose it here. Files go in this app's own folder on the drive.",
            storage?.let { "${it.label} · ${formatSize(it.freeBytes)} free" } ?: "None found",
            change {
                if (storages.isNotEmpty()) {
                    val next = (storages.indexOfFirst { it.path == storage?.path } + 1) % storages.size
                    prefs.cacheVolume = storages[next].path
                }
            }),
        SettingLine("Format a USB drive", "Erases a USB drive and sets it up as exFAT for downloads, in one step.", "",
            { (ctx as? android.app.Activity)?.let { FormatDrive.start(it, app) { version++ } } }),
        SettingLine("Download speed limit", "Share of the connection downloads may use, so others can keep watching.",
            if (prefs.cacheBandwidth >= 100) "No limit" else "${prefs.cacheBandwidth}%",
            change { prefs.cacheBandwidth = when (prefs.cacheBandwidth) { 25 -> 50; 50 -> 75; 75 -> 100; else -> 25 } }),
        SettingLine("Keep the TV awake while downloading", "Stops the TV sleeping while this app is open and a download is running.",
            onOff(prefs.cacheKeepAwake), change { prefs.cacheKeepAwake = !prefs.cacheKeepAwake }),
        SettingLine("Remove all downloads", "${app.downloads.items.size} title(s) in the cache.", "", change { app.downloads.removeAll() }),

        SettingLine("Appearance"),
        SettingLine("Theme", "Changes the colours used throughout the app.", Palette.themeNames[prefs.theme.coerceIn(0, 1)],
            change { prefs.theme = (prefs.theme + 1) % 2; Palette.apply(prefs.theme) }),

        SettingLine("Account"),
        SettingLine("Server", if (prefs.serverLocal) "Connected on the local network." else "Connected remotely.",
            prefs.serverName ?: "—", onSwitchServer),
        SettingLine("Sign out", "", "", onSignOut),
        SettingLine("SamFlix version ${BuildConfig.VERSION_NAME} (${BuildConfig.COMMIT})"),
        SettingLine("Open-source software",
            "Uses libdovi by quietvoid (MIT licence) for Dolby Vision, AndroidX Media3 (Apache 2.0) for playback and " +
                "Jellyfin's FFmpeg audio decoder (GPLv3).", "", {}),
        SettingLine("Check for updates",
            if (prefs.lastUpdateCheck > 0) "Last checked ${android.text.format.DateUtils.getRelativeTimeSpanString(prefs.lastUpdateCheck)}. Updates come from GitHub."
            else "Updates come from GitHub.",
            "Check now", { (ctx as? android.app.Activity)?.let { UpdateFlow.check(it, manual = true) } }),
        SettingLine("Check for updates automatically", "When the app starts, at most every 6 hours.",
            onOff(prefs.autoUpdateCheck), change { prefs.autoUpdateCheck = !prefs.autoUpdateCheck }),
    )

    // The list starts below the tab bar rather than underneath it. A scrolling list is one
    // block for remote navigation, and "down" from a tab only enters a block that begins
    // below that tab; a full-screen list would never receive focus.
    LazyColumn(
        Modifier.padding(top = NavHeight + 4.dp).fillMaxSize(),
        contentPadding = PaddingValues(start = Gutter, end = Gutter, top = 6.dp, bottom = 40.dp),
    ) {
        itemsIndexed(lines) { _, line ->
            val click = line.onClick
            if (click == null) {
                T(line.title, Modifier.padding(top = 18.dp, bottom = 6.dp, start = 14.dp), size = 13.sp, color = Palette.Accent, weight = FontWeight.Bold)
            } else {
                SettingRow(line, click)
            }
        }
    }
}

@Composable
private fun SettingRow(line: SettingLine, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val ink = if (focused) Palette.OnFocus else Palette.Ink
    val dim = if (focused) Palette.OnFocus.copy(alpha = 0.7f) else Palette.Dim
    Row(
        Modifier
            .width(720.dp)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(6.dp))
            .background(if (focused) Palette.Focus else Color.Transparent)
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            T(line.title, size = 15.sp, color = ink, weight = FontWeight.Medium, maxLines = 1)
            if (line.hint.isNotEmpty()) T(line.hint, size = 12.sp, color = dim, maxLines = 2)
        }
        Spacer(Modifier.width(16.dp))
        T(line.value, size = 14.sp, color = ink, weight = FontWeight.SemiBold, maxLines = 1, align = TextAlign.End)
    }
}

/** "" follows the device language. */
val SUBTITLE_LANGUAGES = listOf("", "en", "es", "fr", "de", "it", "pt", "nl", "sv", "da", "no", "fi", "pl", "ru", "ja", "ko", "zh", "hi", "ar", "el", "he", "tr")

fun languageName(code: String): String =
    if (code.isEmpty()) "This device's language (${java.util.Locale.getDefault().displayLanguage})"
    else java.util.Locale(code).getDisplayLanguage(java.util.Locale.ENGLISH)
