package tv.plexflix.app.ui

import tv.plexflix.app.data.friendlyError

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.ui.draw.alpha
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import tv.plexflix.app.App
import tv.plexflix.app.BuildConfig
import android.app.Activity
import android.view.WindowManager
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import tv.plexflix.app.data.Download
import tv.plexflix.app.data.PlexItem
import tv.plexflix.app.data.PlexServer
import tv.plexflix.app.data.Section

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UpdateFlow.register(this, freshLaunch = savedInstanceState == null)
        if (BuildConfig.DEMO_HOOK) {
            // Automated tests only: updater paths a test device can't otherwise show.
            UpdateFlow.demoNoSettings = intent.getIntExtra("demoNoSettings", 0)
            UpdateFlow.demoFireTv = intent.getBooleanExtra("demoFireTv", false)
            // Pretend to be a kind of TV (the emulator can't show HDR or Dolby Vision).
            tv.plexflix.app.player.DeviceVideo.simulated = when (intent.getStringExtra("demoScreen")) {
                "dv" -> tv.plexflix.app.data.Screen(dolbyVision = true, hdr10 = true, uhd = true)
                // A Dolby Vision TV whose decoder takes Profile 8: Profile 7 is converted (if the converter loads).
                "dvp7" -> tv.plexflix.app.data.Screen(dolbyVision = true, hdr10 = true, uhd = true,
                    p7ToDolbyVision = tv.plexflix.app.player.dovi.Dovi.available &&
                        intent.getBooleanExtra("demoDvP7", (application as App).prefs.dvP7))
                "hdr" -> tv.plexflix.app.data.Screen(dolbyVision = false, hdr10 = true, uhd = true)
                "sdr4k" -> tv.plexflix.app.data.Screen(dolbyVision = false, hdr10 = false, uhd = true)
                "hd" -> tv.plexflix.app.data.Screen(dolbyVision = false, hdr10 = false, uhd = false)
                else -> tv.plexflix.app.player.DeviceVideo.simulated
            }
            // Automated tests only: connect straight to a fake server.
            intent.getStringExtra("demoServer")?.let { server ->
                val prefs = (application as App).prefs
                prefs.accountToken = "demo"
                prefs.serverUri = server
                prefs.serverToken = intent.getStringExtra("demoToken") ?: "demo"
                prefs.serverName = "Demo server"
                prefs.serverLocal = true
                if (intent.hasExtra("demoCache")) prefs.cacheEnabled = intent.getBooleanExtra("demoCache", false)
                demoTab = intent.getStringExtra("demoTab")
                if (intent.hasExtra("demoTheme")) {
                    prefs.theme = intent.getIntExtra("demoTheme", 0)
                    Palette.apply(prefs.theme)
                }
                if (intent.hasExtra("demoDvP7")) prefs.dvP7 = intent.getBooleanExtra("demoDvP7", true)
                if (intent.hasExtra("demoDvFail")) prefs.testDvFail = intent.getBooleanExtra("demoDvFail", false)
                // As if "Turn the TV off if no one answers" were selected in Settings.
                if (intent.getBooleanExtra("demoAskTvPower", false)) {
                    window.decorView.postDelayed({ tv.plexflix.app.player.TvPower.askToAllow(this) }, 4000)
                }
                if (intent.hasExtra("demoSubtitleFont")) prefs.subtitleFont = intent.getIntExtra("demoSubtitleFont", 0)
                if (intent.hasExtra("demoColourBlind")) prefs.subtitleColourBlind = intent.getIntExtra("demoColourBlind", 0)
                intent.getStringExtra("demoOpen")?.let { rk -> DetailActivity.details(this, rk) }
                // Work out the trailer for these titles (comma-separated rating keys) and log
                // the choice, as browsing would: for checking against a real server.
                intent.getStringExtra("demoTrailers")?.split(',')?.let { keys ->
                    val app = application as App
                    app.scope.launch {
                        for (k in keys) {
                            val it = runCatching { app.plex.metadata(k.trim()) }.getOrNull()
                            if (it == null) { android.util.Log.i("SamFlix", "Trailer check $k: no such title"); continue }
                            val t = runCatching { app.plex.trailerFor(it) }.getOrNull()
                            android.util.Log.i("SamFlix", "Trailer check $k ${it.type} \"${it.title}\": ${t?.directUrl?.substringBefore("?") ?: "none"}")
                        }
                    }
                }
                // Download these titles as they are (comma-separated rating keys).
                intent.getStringExtra("demoDownload")?.split(',')?.let { keys ->
                    val app = application as App
                    app.scope.launch {
                        for (k in keys) {
                            val t = runCatching { app.plex.metadata(k.trim()) }.getOrNull() ?: continue
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                android.util.Log.i("SamFlix", "Test download of ${t.title}: ${app.downloads.enqueue(t) ?: "queued"}")
                            }
                        }
                    }
                }
                intent.getStringExtra("demoPlay")?.let { rk ->
                    tv.plexflix.app.player.PlayerActivity.playForTest(
                        this, rk, intent.getLongExtra("demoStillWatchingMs", 0), intent.getLongExtra("demoStillWatchingAnswerMs", 0),
                        openPicture = intent.getBooleanExtra("demoPicture", false),
                    )
                }
            }
        }
        setContent { Root() }
        UpdateFlow.announce(this)
        askTvPowerWhenReady()
        // A newer build on GitHub? (Checked at most every 6 hours; tests ask for it.)
        val testCheck = BuildConfig.DEMO_HOOK && intent.getBooleanExtra("demoUpdateCheck", false)
        val testAuto = BuildConfig.DEMO_HOOK && intent.getBooleanExtra("demoUpdateAuto", false)
        if (testCheck || (!BuildConfig.DEMO_HOOK && (application as App).updater.checkDue)) UpdateFlow.check(this, manual = testCheck && !testAuto)
    }

    /**
     * "Turn the TV off if no one answers" is on by default but needs the viewer's OK: asked once
     * after install (as soon as a server is chosen, while SamFlix is on screen), and again after
     * it was needed and missing. Not in automated tests unless they ask (demoAskTvPower).
     */
    private fun askTvPowerWhenReady() {
        if (BuildConfig.DEMO_HOOK) return
        val prefs = (application as App).prefs
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                while (true) {
                    if (prefs.tvPowerAsked || !prefs.tvOffWhenNoAnswer || tv.plexflix.app.player.TvPower.allowed(this@MainActivity)) return@repeatOnLifecycle
                    if (prefs.serverUri != null && tv.plexflix.app.player.TvPower.canAsk(this@MainActivity)) {
                        kotlinx.coroutines.delay(3000) // let the home screen settle first
                        prefs.tvPowerAsked = true
                        tv.plexflix.app.player.TvPower.askToAllow(this@MainActivity)
                        return@repeatOnLifecycle
                    }
                    kotlinx.coroutines.delay(2000)
                }
            }
        }
    }

    companion object {
        /** Automated tests only: the tab to open first. */
        var demoTab: String? = null
    }
}

private enum class Stage { Login, Connecting, Main, Offline }

@Composable
private fun Root() {
    val app = app()
    var stage by remember { mutableStateOf(if (app.prefs.accountToken == null) Stage.Login else Stage.Connecting) }
    // Keep the TV awake while a download is running (if that setting is on).
    val activity = LocalContext.current as? Activity
    val downloading = app.prefs.cacheKeepAwake &&
        app.downloads.items.any { it.state == Download.QUEUED || it.state == Download.DOWNLOADING }
    DisposableEffect(downloading) {
        if (downloading) activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { }
    }

    Box(Modifier.fillMaxSize().background(Palette.Bg)) {
        when (stage) {
            Stage.Login -> LoginScreen(onDone = { stage = Stage.Connecting })
            Stage.Connecting -> ConnectScreen(
                onReady = { stage = Stage.Main },
                onSignOut = { app.signOut(); stage = Stage.Login },
                onOffline = { app.offline = true; stage = Stage.Offline },
            )
            Stage.Offline -> OfflineScreen(onRetry = { app.offline = false; stage = Stage.Connecting })
            Stage.Main -> MainScreen(
                onSignOut = { app.signOut(); stage = Stage.Login },
                onSwitchServer = {
                    app.prefs.serverUri = null
                    app.prefs.serverId = null
                    app.hubCache.clear()
                    app.sections = emptyList()
                    app.plex.resetCaches()
                    app.liveTv.reset()
                    stage = Stage.Connecting
                },
            )
        }
    }
}

/** Requests focus once the composable holding [requester] is on screen. */
@Composable
private fun FocusOnStart(requester: FocusRequester, key: Any? = Unit) {
    LaunchedEffect(key) {
        repeat(3) { withFrameNanos { } }
        runCatching { requester.requestFocus() }
    }
}

// ------------------------------------------------------------------ sign-in

/** Sign in by entering a short code at plex.tv/link on a phone or computer. */
@Composable
private fun LoginScreen(onDone: () -> Unit) {
    val app = app()
    var code by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        while (true) {
            try {
                val pin = app.plex.createPin()
                code = pin.code
                error = null
                // Codes expire after about 15 minutes; fetch a new one before that.
                repeat(400) {
                    delay(2000)
                    val token = app.plex.checkPin(pin.id)
                    if (token != null) {
                        app.prefs.accountToken = token
                        onDone()
                        return@LaunchedEffect
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Can't reach plex.tv. Check the network connection."
                delay(5000)
            }
        }
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        T("SAMFLIX", size = 22.sp, color = Palette.Accent, weight = FontWeight.Black)
        Spacer(Modifier.height(28.dp))
        T("Sign in with your Plex account", size = 22.sp, weight = FontWeight.SemiBold)
        Spacer(Modifier.height(10.dp))
        T("On your phone or computer, go to  plex.tv/link  and enter this code:", size = 15.sp, color = Palette.Dim)
        Spacer(Modifier.height(26.dp))
        T(if (code.isEmpty()) "· · · ·" else code.toList().joinToString("  "), size = 56.sp, weight = FontWeight.Bold)
        Spacer(Modifier.height(26.dp))
        T(error ?: "Waiting for you to enter the code…", size = 13.sp, color = Palette.Dim)
    }
}

/** Finds the server and the fastest address for it (local network first). */
@Composable
private fun ConnectScreen(onReady: () -> Unit, onSignOut: () -> Unit, onOffline: () -> Unit) {
    val app = app()
    var servers by remember { mutableStateOf<List<PlexServer>?>(null) }
    var chosen by remember { mutableStateOf<PlexServer?>(null) }
    var status by remember { mutableStateOf("Connecting…") }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    // The usual server didn't answer: while plex.tv is asked (slow with no internet), the
    // downloads are already on offer.
    var usualServerAway by remember { mutableStateOf(false) }

    LaunchedEffect(attempt, chosen) {
        error = null
        try {
            val pick = chosen
            if (pick == null && app.prefs.serverUri != null) {
                if (app.plex.ping()) {
                    onReady()
                    return@LaunchedEffect
                }
                usualServerAway = true
            }
            val list = app.plex.servers()
            val target = pick ?: list.firstOrNull { it.id == app.prefs.serverId } ?: list.singleOrNull()
            if (target == null) {
                if (list.isEmpty()) error = "This account has no Plex servers." else servers = list
                return@LaunchedEffect
            }
            status = "Connecting to ${target.name}…"
            if (app.plex.connect(target)) onReady() else error = "Couldn't reach ${target.name}."
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = friendlyError(e, "Couldn't connect to Plex.")
        }
    }

    val first = remember { FocusRequester() }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        val list = servers
        val err = error
        when {
            err != null -> {
                T(err, size = 16.sp)
                Spacer(Modifier.height(18.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Pill("Try again", Modifier.focusRequester(first)) { chosen = null; attempt++ }
                    // Downloads play without the server.
                    if (app.downloads.items.any { it.state == Download.DONE }) Pill("Watch downloads", onClick = onOffline)
                    Pill("Sign out", onClick = onSignOut)
                }
                FocusOnStart(first, err)
            }
            list != null && chosen == null -> {
                T("Choose a server", size = 22.sp, weight = FontWeight.SemiBold)
                Spacer(Modifier.height(18.dp))
                list.forEachIndexed { i, s ->
                    Pill(s.name, Modifier.padding(vertical = 4.dp).width(280.dp).then(if (i == 0) Modifier.focusRequester(first) else Modifier)) {
                        chosen = s
                    }
                }
                FocusOnStart(first)
            }
            else -> {
                T(status, size = 16.sp, color = Palette.Dim)
                if (usualServerAway && app.downloads.items.any { it.state == Download.DONE }) {
                    Spacer(Modifier.height(18.dp))
                    Pill("Watch downloads", Modifier.focusRequester(first), onClick = onOffline)
                    FocusOnStart(first)
                }
            }
        }
    }
}

/** The server can't be reached: the downloads, which play without it. */
@Composable
private fun OfflineScreen(onRetry: () -> Unit) {
    val first = remember { FocusRequester() }
    Box(Modifier.fillMaxSize()) {
        DownloadsScreen(first)
        FocusOnStart(first)
        Row(
            Modifier.align(Alignment.TopStart).padding(start = Gutter, top = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            T("SAMFLIX", size = 18.sp, weight = FontWeight.Black, color = Palette.Accent)
            T("Offline: the Plex server can't be reached", size = 13.sp, color = Palette.Dim)
            Pill("Connect again", quiet = true, onClick = onRetry)
        }
    }
}

// ------------------------------------------------------------------ main shell

private data class TabDef(val key: String, val label: String, val section: Section? = null)

@Composable
private fun MainScreen(onSignOut: () -> Unit, onSwitchServer: () -> Unit) {
    val app = app()
    var sections by remember { mutableStateOf(app.sections) }
    LaunchedEffect(Unit) {
        runCatching { app.plex.sections() }.onSuccess { sections = it; app.sections = it }
        // Downloads played while the server couldn't be reached: tell it where they got to.
        app.scope.launch { app.syncOfflineProgress() }
        // Downloads made before their details were kept on the device: fetch them now, so
        // they play without the server too.
        val missing = app.downloads.items.map { it.ratingKey }
        val toFetch = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { missing.filterNot(app.plex::hasOfflineMetadata) }
        for (key in toFetch) runCatching { app.plex.metadata(key) }
    }
    // Followed as they change, so the Downloads and Live TV tabs slide in and out of the
    // bar instead of appearing all at once later.
    val cacheOn by app.prefs.cacheEnabledState
    val showClock by app.prefs.showClockState
    var liveTvOn by remember { mutableStateOf(app.liveTv.source != null) }
    LaunchedEffect(Unit) { liveTvOn = app.liveTv.discover() != null }
    val allTabs = remember(sections) {
        listOf(TabDef("home", "Home")) +
            sections.map { TabDef("lib-${it.id}", it.title, it) } +
            TabDef("livetv", "Live TV") +
            TabDef("kids", "Kids") +
            TabDef("downloads", "Downloads") +
            TabDef("search", "Search") + TabDef("settings", "Settings")
    }
    fun shown(t: TabDef) = when (t.key) {
        "downloads" -> cacheOn
        "livetv" -> liveTvOn
        else -> true
    }
    val tabs = allTabs.filter(::shown)
    val firstTab = MainActivity.demoTab ?: "home"
    var current by remember { mutableStateOf(firstTab) }
    // Live TV full screen covers the tab bar too.
    var fullscreen by remember { mutableStateOf(false) }
    // Tabs open as soon as they are highlighted (after a short pause, so passing over
    // one on the way to another doesn't load it).
    var highlighted by remember { mutableStateOf(firstTab) }
    LaunchedEffect(highlighted) {
        if (highlighted != current) {
            delay(280)
            current = highlighted
        }
    }
    // Coming up from the page, the remote lands on whichever tab is above the selected
    // poster. Send it to the open tab instead, so the page doesn't change by accident;
    // moving along the tab bar after that opens tabs as usual.
    val tabFocus = remember(allTabs) { allTabs.associate { it.key to FocusRequester() } }
    var navFocused by remember { mutableStateOf(false) }

    // Back, as on Netflix: from the page up to the tab bar, then to Home, then out of the
    // app. A stray press deep in a row no longer closes SamFlix.
    BackHandler(enabled = !fullscreen && (!navFocused || current != "home")) {
        if (!navFocused && runCatching { tabFocus[current]?.requestFocus() }.isSuccess) return@BackHandler
        current = "home"; highlighted = "home"
        runCatching { tabFocus["home"]?.requestFocus() }
    }
    var focusedTab by remember { mutableStateOf("home") }
    val wasNavFocused = remember { booleanArrayOf(false) }
    LaunchedEffect(navFocused, focusedTab) {
        val entered = navFocused && !wasNavFocused[0]
        wasNavFocused[0] = navFocused
        if (!navFocused) return@LaunchedEffect
        if (entered && focusedTab != current) {
            runCatching { tabFocus[current]?.requestFocus() }
        } else {
            highlighted = focusedTab
        }
    }

    Box(Modifier.fillMaxSize()) {
        val tab = tabs.firstOrNull { it.key == current } ?: tabs.first()
        if (tab.key != "livetv") fullscreen = false
        key(tab.key) {
            when {
                tab.key == "home" -> BrowseScreen("home", autoFocus = true) { app.plex.homeHubs() }
                tab.key == "livetv" -> LiveTvScreen(onFullscreen = { fullscreen = it })
                tab.section != null -> BrowseScreen(tab.key, autoFocus = false) { app.plex.sectionHubs(tab.section) }
                tab.key == "downloads" -> DownloadsScreen()
                tab.key == "kids" -> BrowseScreen(
                    "kids", autoFocus = false, emptyText = "Nothing is labelled “Kids” on this server yet.",
                ) {
                    app.plex.kidsHubs()
                }
                tab.key == "search" -> SearchScreen()
                else -> SettingsScreen(onSignOut, onSwitchServer)
            }
        }
        // The tab bar is a solid strip of fixed height: pages start below it and nothing
        // shows through it. Tabs scroll sideways if there are too many to fit, and the
        // clock keeps its own space on the right.
        AnimatedVisibility(!fullscreen, enter = fadeIn(tween(200)), exit = fadeOut(tween(150))) {
        Box(Modifier.fillMaxWidth()) {
        // The bar's colour runs a little way past its bottom edge and fades out, so it melts
        // into the artwork and page below instead of ending on a hard line.
        // Only over artwork (home, libraries, Kids): list pages start right under the bar.
        val fade = if (tab.key in setOf("home", "kids") || tab.section != null) NavFade else 0.dp
        Box(
            Modifier.fillMaxWidth().height(NavHeight + fade).background(
                Brush.verticalGradient(
                    0f to Palette.NavBg,
                    (NavHeight * 0.85f) / (NavHeight + fade) to Palette.NavBg,
                    NavHeight / (NavHeight + fade) to Palette.NavBg.copy(alpha = if (fade > 0.dp) 0.6f else 1f),
                    1f to Palette.NavBg.copy(alpha = 0f),
                )
            )
        )
        // Indie's Theme: a cherry-blossom branch reaching in over the right of the tab bar.
        if (Palette.Light) BlossomBranch(Modifier.align(Alignment.TopEnd).width(400.dp).height(NavHeight))
        Row(
            Modifier.fillMaxWidth().height(NavHeight).padding(horizontal = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            T("SAMFLIX", Modifier.padding(end = 14.dp), size = 17.sp, color = Palette.Accent, weight = FontWeight.Black, maxLines = 1)
            Row(
                Modifier.weight(1f).onFocusChanged { navFocused = it.hasFocus }.horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                allTabs.forEach { t ->
                    AnimatedVisibility(
                        shown(t),
                        enter = fadeIn(tween(220)) + expandHorizontally(tween(260)),
                        exit = fadeOut(tween(160)) + shrinkHorizontally(tween(240)),
                    ) {
                        Pill(
                            t.label, tabFocus[t.key]?.let { Modifier.focusRequester(it) } ?: Modifier,
                            selected = t.key == tab.key, quiet = true,
                            pad = PaddingValues(horizontal = 11.dp, vertical = 4.dp),
                            // Thin grey-pink text is hard to read on pink; give it more weight there.
                            quietWeight = if (Palette.Light) FontWeight.Medium else FontWeight.Normal,
                            onFocus = { focusedTab = t.key },
                        ) { current = t.key; highlighted = t.key }
                    }
                }
            }
            AnimatedVisibility(showClock, enter = fadeIn(tween(200)), exit = fadeOut(tween(150))) { Clock() }
        }
        }
        }
    }
}

@Composable
private fun Clock() {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(15_000)
            now = System.currentTimeMillis()
        }
    }
    val text = remember(now / 60_000) {
        java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault()).format(java.util.Date(now))
    }
    // On Indie's Theme it sits over the blossom branch: a soft backing keeps it readable.
    val backing = if (Palette.Light) Modifier.clip(RoundedCornerShape(10.dp)).background(Palette.Bg.copy(alpha = 0.85f)).padding(horizontal = 8.dp, vertical = 2.dp) else Modifier
    T(text, Modifier.padding(start = 14.dp).then(backing), size = 14.sp, color = if (Palette.Light) Palette.Ink else Palette.Dim, maxLines = 1)
}

// ------------------------------------------------------------------ search

private const val KEYS = "abcdefghijklmnopqrstuvwxyz0123456789"

/** Search with an on-screen letter grid, so it works with any remote. */
@Composable
private fun SearchScreen() {
    val app = app()
    val ctx = LocalContext.current
    // Kept while switching tabs, so coming back to Search finds the same search.
    var query by remember { mutableStateOf(app.searchQuery) }
    var results by remember { mutableStateOf<List<PlexItem>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(query) {
        app.searchQuery = query
        problem = null
        if (query.isBlank()) {
            results = emptyList()
            searching = false
            return@LaunchedEffect
        }
        searching = true
        delay(400)
        try {
            results = app.plex.search(query.trim())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            results = emptyList()
            problem = friendlyError(e, "Couldn't search right now. Try again in a moment.")
        }
        searching = false
    }

    Row(Modifier.fillMaxSize().padding(top = NavHeight + 14.dp, start = Gutter, end = Gutter)) {
        Column(Modifier.width(250.dp)) {
            T(if (query.isEmpty()) "Search" else query, size = 20.sp, weight = FontWeight.SemiBold,
                color = if (query.isEmpty()) Palette.Dim else Palette.Ink, maxLines = 1)
            Spacer(Modifier.height(14.dp))
            KEYS.chunked(6).forEach { line ->
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    line.forEach { ch ->
                        Pill(ch.uppercase(), Modifier.padding(vertical = 2.dp).size(38.dp, 34.dp), quiet = true, pad = PaddingValues(0.dp)) { query += ch }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Pill("Space") { if (query.isNotEmpty()) query += " " }
                Pill("Delete") { query = query.dropLast(1) }
                Pill("Clear") { query = "" }
            }
        }
        Spacer(Modifier.width(28.dp))
        Box(Modifier.fillMaxSize()) {
            when {
                results.isNotEmpty() -> LazyVerticalGrid(
                    columns = GridCells.Fixed(5),
                    contentPadding = PaddingValues(top = 8.dp, bottom = 40.dp, start = 8.dp, end = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(results, key = { it.ratingKey }) { item ->
                        PosterCard(item, Modifier.fillMaxWidth()) { openItem(ctx, item, false) }
                    }
                }
                query.isBlank() -> T("Type a title to search your library.", color = Palette.Dim)
                problem != null && !searching -> T(problem.orEmpty(), color = Palette.Dim)
                !searching -> T("No matches for “$query”.", color = Palette.Dim)
            }
        }
    }
}
