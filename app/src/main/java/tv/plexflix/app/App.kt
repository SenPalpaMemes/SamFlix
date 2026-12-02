package tv.plexflix.app

import android.app.ActivityManager
import android.app.Application
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import android.os.Build
import android.content.Context
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.util.Log
import kotlinx.coroutines.SupervisorJob
import tv.plexflix.app.data.OpenSubtitles
import tv.plexflix.app.data.Updater
import tv.plexflix.app.data.DownloadStore
import tv.plexflix.app.data.LiveTv
import tv.plexflix.app.data.Hub
import tv.plexflix.app.ui.Palette
import tv.plexflix.app.data.Plex
import tv.plexflix.app.data.Prefs
import tv.plexflix.app.data.Section

class App : Application(), ImageLoaderFactory {

    lateinit var prefs: Prefs
        private set
    lateinit var plex: Plex
        private set
    lateinit var downloads: DownloadStore
        private set
    lateinit var liveTv: LiveTv
        private set
    /** Updates from the GitHub releases repo (see [Updater]). */
    val updater by lazy { Updater(this, prefs) }
    /** Subtitles from OpenSubtitles.org (see [OpenSubtitles]). */
    val openSubtitles by lazy { OpenSubtitles(plex, java.io.File(filesDir, "subtitles")) }

    /** Outlives screens; used for progress reports sent while a screen is closing. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Rows per tab, kept so switching tabs and coming back from playback is instant. */
    val hubCache = HashMap<String, List<Hub>>()
    var sections: List<Section> = emptyList()
    /** Where viewers got to in downloads, kept on the device until the server has been told. */
    val offlineProgress by lazy { tv.plexflix.app.data.OfflineProgress(java.io.File(filesDir, "offline/progress.json")) }
    private val syncing = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Tells the server about downloads played while it couldn't be reached, so Continue
     * Watching and watched marks catch up. Skips anything watched more recently elsewhere
     * (the server's record is newer). Stops at the first failure; tried again later.
     */
    suspend fun syncOfflineProgress() = withContext(Dispatchers.IO) {
        if (offline || !syncing.compareAndSet(false, true)) return@withContext
        try {
            for (e in offlineProgress.pending()) {
                val onServer = try {
                    plex.metadata(e.ratingKey)
                } catch (x: kotlinx.coroutines.CancellationException) {
                    throw x
                } catch (x: Exception) {
                    Log.i("SamFlix", "Offline progress: server still out of reach (${x.javaClass.simpleName})")
                    return@withContext
                }
                when {
                    onServer == null -> Log.i("SamFlix", "Offline progress: ${e.ratingKey} is no longer on the server")
                    onServer.lastViewedAt > e.at -> Log.i("SamFlix", "Offline progress: ${onServer.title} was watched more recently elsewhere; leaving it")
                    e.finished -> {
                        plex.setWatched(e.ratingKey, true)
                        Log.i("SamFlix", "Offline progress: ${onServer.title} marked watched (finished offline)")
                    }
                    else -> {
                        plex.setProgress(e.ratingKey, e.timeMs)
                        Log.i("SamFlix", "Offline progress: ${onServer.title} at ${e.timeMs / 1000} s sent to the server")
                    }
                }
                offlineProgress.markSynced(e.ratingKey, e.at)
            }
        } catch (x: kotlinx.coroutines.CancellationException) {
            throw x
        } catch (x: Exception) {
            Log.w("SamFlix", "Offline progress: couldn't send it all; will try again", x)
        } finally {
            syncing.set(false)
        }
    }

    /** Showing downloads only, the server being out of reach: playback doesn't wait on it. */
    @Volatile var offline = false
    /** SamFlix screens currently started (on screen or about to be). */
    private var visibleScreens = 0
    /** What was last typed on the Search tab. */
    var searchQuery = ""

    /** True on low-memory devices: smaller images, fewer animations. */
    private val weakDevice: Boolean by lazy {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        am.isLowRamDevice || am.memoryClass <= 128
    }

    /** True on low-memory devices or with "Reduce motion" on: smaller images, no animations. */
    val lowRam: Boolean get() = weakDevice || prefs.reduceMotion

    override fun onCreate() {
        super.onCreate()
        // Test builds report slow work on the main thread (disk, network) and leaks to the
        // log, where the emulator test counts them.
        if (BuildConfig.DEMO_HOOK) {
            android.os.StrictMode.setThreadPolicy(
                android.os.StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().detectNetwork()
                    .detectCustomSlowCalls().penaltyLog().build()
            )
            android.os.StrictMode.setVmPolicy(
                android.os.StrictMode.VmPolicy.Builder().detectLeakedClosableObjects().detectActivityLeaks()
                    .detectLeakedRegistrationObjects().penaltyLog().build()
            )
        }
        if (BuildConfig.DEMO_HOOK) startWatchdog()
        prefs = Prefs(this)
        plex = Plex(prefs, BuildConfig.VERSION_NAME)
        downloads = DownloadStore(this, prefs)
        liveTv = LiveTv(plex, prefs)
        // Downloads keep their titles' details on the device, to play without the server.
        plex.offlineDir = java.io.File(filesDir, "offline")
        plex.keepOffline = { key -> downloads.find(key) != null }
        Palette.apply(prefs.theme)
        if (isDownloadProcess()) return
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: android.app.Activity) { visibleScreens++ }
            override fun onActivityStopped(activity: android.app.Activity) { visibleScreens = (visibleScreens - 1).coerceAtLeast(0) }
            override fun onActivityCreated(activity: android.app.Activity, state: android.os.Bundle?) {}
            override fun onActivityResumed(activity: android.app.Activity) {}
            override fun onActivityPaused(activity: android.app.Activity) {}
            override fun onActivitySaveInstanceState(activity: android.app.Activity, state: android.os.Bundle) {}
            override fun onActivityDestroyed(activity: android.app.Activity) {}
        })
        // Downloads run in their own process; show their progress as it changes. The list is
        // read off the main thread so start-up never waits on storage.
        scope.launch(Dispatchers.Main) {
            downloads.poll()
            downloads.pollVolumes(force = true)
            // Carry on with anything that was still downloading when the app last closed.
            if (prefs.cacheEnabled && downloads.hasWork()) downloads.startService()
            while (true) {
                delay(1000)
                // Only while a SamFlix screen is showing; nothing to update otherwise.
                if (visibleScreens == 0) continue
                downloads.poll()
                downloads.pollVolumes()
            }
        }
    }

    /**
     * Test builds: whenever the main thread is busy for over 2 seconds (the remote would feel
     * stuck; at 5 Android reports "not responding"), logs where it is, for the emulator test.
     */
    private fun startWatchdog() {
        val main = android.os.Handler(mainLooper)
        Thread({
            while (true) {
                val answered = java.util.concurrent.atomic.AtomicBoolean(false)
                main.post { answered.set(true) }
                Thread.sleep(2000)
                if (answered.get()) continue
                val stack = mainLooper.thread.stackTrace
                android.util.Log.w("SamFlix", "Watchdog: main thread busy for over 2 s at:\n" + stack.joinToString("\n") { "\tat $it" })
                while (!answered.get()) Thread.sleep(100)
            }
        }, "watchdog").apply { isDaemon = true }.start()
    }

    /** True in the separate ":downloads" process, which only runs the download service. */
    private fun isDownloadProcess(): Boolean {
        val name = if (Build.VERSION.SDK_INT >= 28) Application.getProcessName()
        else runCatching { java.io.File("/proc/self/cmdline").readText().trim('\u0000', ' ') }.getOrDefault("")
        return name.endsWith(":downloads")
    }

    fun signOut() {
        prefs.clearSession()
        plex.resetCaches()
        liveTv.reset()
        hubCache.clear()
        sections = emptyList()
        searchQuery = ""
    }

    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .okHttpClient(plex.images)
            // A quick fade: long enough not to flash, short enough not to look slow.
            .crossfade(if (lowRam) 0 else 90)
            .allowRgb565(true)
            .respectCacheHeaders(false)
            .memoryCache { MemoryCache.Builder(this).maxSizePercent(if (lowRam) 0.12 else 0.22).build() }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("images"))
                    .maxSizeBytes(150L * 1024 * 1024)
                    .build()
            }
            .build()
}
