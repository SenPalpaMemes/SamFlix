package tv.plexflix.app.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.os.storage.StorageManager
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import tv.plexflix.app.App
import java.io.File
import javax.net.SocketFactory
import java.net.Socket
import java.net.InetAddress
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

/** One title in the local cache (finished or still downloading). */
data class Download(
    val ratingKey: String,
    val title: String,
    val subtitle: String,
    val thumb: String?,
    val partKey: String,
    val file: String,
    val totalBytes: Long,
    val doneBytes: Long,
    val state: String,
    val error: String = "",
    /** Which version: e.g. "4K original", "HD version", "HD compressed". */
    val label: String = "",
    /** For a version the server converts: the title it converts ("/library/metadata/…"). */
    val sourceKey: String = "",
    val mediaIndex: Int = 0,
    /** Conversion target, e.g. "1920x1080"; empty for the file as stored. */
    val convertResolution: String = "",
    val convertKbps: Int = 0,
    /** The server's download queue and item, once the conversion has been asked for. */
    val queueId: Int = 0,
    val queueItemId: Int = 0,
    /** How far the server has got converting (0–100), while [PREPARING]. */
    val preparePercent: Int = 0,
    /** True when the file is a full 4K original (needs the 4K checks to play). */
    val fourK: Boolean = false,
    /** A 4K version the server compresses as HEVC: "HDR10" or "SDR" ("" for H.264 / HD). */
    val convertLook: String = "",
) {
    val percent: Int get() = if (totalBytes > 0) (doneBytes * 100 / totalBytes).toInt().coerceIn(0, 100) else 0
    val converted: Boolean get() = convertResolution.isNotEmpty()
    /** Bytes still to come. */
    val remainingBytes: Long get() = (totalBytes - doneBytes).coerceAtLeast(0)
    /** A failure that needs a different choice (space), rather than just another go. */
    val failedForSpace: Boolean get() = state == FAILED && error.contains("space", ignoreCase = true)

    companion object {
        const val QUEUED = "queued"
        const val PREPARING = "preparing"
        const val DOWNLOADING = "downloading"
        const val DONE = "done"
        const val FAILED = "failed"
    }
}

/** What to download for a title: which file (or conversion), and how big it is (or about). */
data class DownloadPlan(
    val item: PlexItem,
    val label: String,
    val partKey: String,
    val bytes: Long,
    val sourceKey: String = "",
    val mediaIndex: Int = 0,
    val convertResolution: String = "",
    val convertKbps: Int = 0,
    val fourK: Boolean = false,
    /** For a 4K version compressed as HEVC: "HDR10" or "SDR". */
    val convertLook: String = "",
)

/** A place downloads can be stored: internal storage or a plugged-in USB drive. */
class StorageOption(val path: String, val label: String, val freeBytes: Long)

fun formatSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> String.format(java.util.Locale.US, "%.1f GB", bytes / (1L shl 30).toDouble())
    else -> "${bytes / (1L shl 20)} MB"
}

/**
 * The list of cached titles. It is kept in the app's own storage, so it survives the
 * drive being unplugged; the video files themselves live on the chosen drive in this
 * app's folder (Android/data/tv.plexflix.app/files/cache), which needs no permission.
 *
 * Downloads run in their own small process (see [DownloadService]), so the list file
 * is the shared record: every change re-reads it, edits it and writes it back under a
 * file lock, and the app's screens pick up the download process's progress by checking
 * the file for changes once a second ([refresh]).
 */
class DownloadStore(private val ctx: Context, private val prefs: Prefs) {

    val items = mutableStateListOf<Download>()
    private val index = File(ctx.filesDir, "downloads.json")
    private val lockFile = File(ctx.filesDir, "downloads.lock")
    private val jvmLock = Any()
    @Volatile private var seen = -1L

    // The list is first read by [poll], off the main thread, as the app starts.

    // ------------------------------------------------------------ shared file

    private fun stamp() = index.lastModified() * 31 + index.length()

    private fun <T> locked(block: () -> T): T = synchronized(jvmLock) {
        RandomAccessFile(lockFile, "rw").use { raf -> raf.channel.lock().use { block() } }
    }

    private fun readFile(): MutableList<Download> {
        if (!index.exists()) return ArrayList()
        return try {
            JSONArray(index.readText()).mapObjects { o ->
                Download(
                    o.str("ratingKey"), o.str("title"), o.str("subtitle"), o.strOrNull("thumb"), o.str("partKey"),
                    o.str("file"), o.optLong("totalBytes"), o.optLong("doneBytes"), o.str("state"), o.str("error"),
                    label = o.str("label"), sourceKey = o.str("sourceKey"), mediaIndex = o.optInt("mediaIndex"),
                    convertResolution = o.str("convertResolution"), convertKbps = o.optInt("convertKbps"),
                    queueId = o.optInt("queueId"), queueItemId = o.optInt("queueItemId"),
                    preparePercent = o.optInt("preparePercent"), fourK = o.optBoolean("fourK"),
                    convertLook = o.str("convertLook"),
                )
            }.toMutableList()
        } catch (e: Exception) {
            Log.w("SamFlix", "Couldn't read the downloads list", e)
            ArrayList()
        }
    }

    private fun writeFile(list: List<Download>) {
        val arr = JSONArray()
        for (d in list) {
            arr.put(
                JSONObject().put("ratingKey", d.ratingKey).put("title", d.title).put("subtitle", d.subtitle)
                    .put("thumb", d.thumb ?: JSONObject.NULL).put("partKey", d.partKey).put("file", d.file)
                    .put("totalBytes", d.totalBytes).put("doneBytes", d.doneBytes).put("state", d.state).put("error", d.error)
                    .put("label", d.label).put("sourceKey", d.sourceKey).put("mediaIndex", d.mediaIndex)
                    .put("convertResolution", d.convertResolution).put("convertKbps", d.convertKbps)
                    .put("queueId", d.queueId).put("queueItemId", d.queueItemId)
                    .put("preparePercent", d.preparePercent).put("fourK", d.fourK)
                    .put("convertLook", d.convertLook)
            )
        }
        val tmp = File(index.parentFile, "downloads.json.tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(index)
    }

    private fun show(list: List<Download>, stamp: Long = stamp()) {
        seen = stamp
        if (items.toList() != list) {
            items.clear()
            items.addAll(list)
        }
    }

    /** Re-reads the list. [resetActive]: anything marked downloading goes back in the queue. */
    fun reload(resetActive: Boolean) {
        val list = try {
            locked {
                val l = readFile()
                val active = setOf(Download.DOWNLOADING, Download.PREPARING)
                if (resetActive && l.any { it.state in active }) {
                    for (i in l.indices) if (l[i].state in active) l[i] = l[i].copy(state = Download.QUEUED)
                    writeFile(l)
                }
                l
            }
        } catch (e: Exception) {
            Log.w("SamFlix", "Couldn't read the downloads list", e)
            return
        }
        show(list)
    }

    /**
     * Picks up changes made by the other process, reading the file on a background thread so
     * the screen never waits on storage. Call from the main thread.
     */
    suspend fun poll() {
        val read = withContext(Dispatchers.IO) {
            val s = stamp()
            if (s == seen) null
            else try { s to locked { readFile() } } catch (e: Exception) {
                Log.w("SamFlix", "Couldn't read the downloads list", e); null
            }
        } ?: return
        show(read.second, read.first)
    }

    /** Picks up changes made by the other process. Cheap when nothing changed. */
    fun refresh() {
        if (stamp() != seen) reload(resetActive = false)
    }

    private fun edit(change: (MutableList<Download>) -> Unit) {
        val list = try {
            locked {
                val l = readFile()
                change(l)
                writeFile(l)
                l
            }
        } catch (e: Exception) {
            Log.w("SamFlix", "Couldn't save the downloads list", e)
            return
        }
        show(list)
    }

    // ------------------------------------------------------------ storage

    fun storageOptions(): List<StorageOption> =
        ctx.getExternalFilesDirs(null).filterNotNull().mapNotNull { dir ->
            try {
                if (Environment.getExternalStorageState(dir) != Environment.MEDIA_MOUNTED) return@mapNotNull null
                val removable = Environment.isExternalStorageRemovable(dir)
                val name = if (Build.VERSION.SDK_INT >= 24) {
                    (ctx.getSystemService(Context.STORAGE_SERVICE) as StorageManager).getStorageVolume(dir)?.getDescription(ctx)
                } else null
                StorageOption(dir.absolutePath, name ?: if (removable) "USB drive" else "Internal storage", dir.usableSpace)
            } catch (e: Exception) {
                null
            }
        }

    /**
     * Storage devices as last checked off the main thread (see [pollVolumes]), for screens:
     * asking Android about drives can take a few hundred milliseconds on a slow TV, too long
     * to do while drawing. Null until the first check.
     */
    var volumes by mutableStateOf<List<StorageOption>?>(null)
        private set
    private var volumesAt = 0L
    private val VOLUME_CHECK_MS = 5_000L

    /** Re-checks the storage devices, at most every few seconds unless [force]. Call from the main thread. */
    suspend fun pollVolumes(force: Boolean = false) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (!force && volumes != null && now - volumesAt < VOLUME_CHECK_MS) return
        volumesAt = now
        volumes = withContext(Dispatchers.IO) { storageOptions() }
    }

    /** [storage] as of the last check, for screens. */
    val shownStorage: StorageOption?
        get() {
            val all = volumes ?: return storage()
            return all.firstOrNull { it.path == prefs.cacheVolume } ?: all.firstOrNull()
        }

    /** [spaceForNew] as of the last check, for screens. */
    fun shownSpaceForNew(): Long {
        val st = shownStorage ?: return 0
        return (st.freeBytes - pendingBytes() - reserveBytes(st)).coerceAtLeast(0)
    }

    /** The chosen device, or the first available one if nothing was chosen or it is unplugged. */
    fun storage(): StorageOption? {
        val all = storageOptions()
        return all.firstOrNull { it.path == prefs.cacheVolume } ?: all.firstOrNull()
    }

    private fun folder(): File? {
        val dir = File(storage()?.path ?: return null, "cache")
        return if (dir.exists() || dir.mkdirs()) dir else null
    }

    // ------------------------------------------------------------ queue

    fun find(ratingKey: String): Download? = items.firstOrNull { it.ratingKey == ratingKey }

    /**
     * [localFile] without touching storage on the main thread: the list is re-read in the
     * background (the shared file's lock can be held by the download process for a moment)
     * and the file checked there too. Call from the main thread.
     */
    suspend fun localFileChecked(ratingKey: String): File? {
        poll()
        val d = find(ratingKey)?.takeIf { it.state == Download.DONE } ?: return null
        return withContext(Dispatchers.IO) { File(d.file).takeIf { it.exists() } }
    }

    /** The finished local file for a title, if it is downloaded and its drive is plugged in. */
    fun localFile(ratingKey: String): File? {
        refresh()
        return find(ratingKey)?.takeIf { it.state == Download.DONE }?.let { File(it.file) }?.takeIf { it.exists() }
    }

    fun hasWork(): Boolean = items.any { it.state == Download.QUEUED || it.state == Download.DOWNLOADING || it.state == Download.PREPARING }

    /**
     * Space kept free on the drive besides the downloads: a little on a USB drive, a bit
     * more on internal storage, which the TV itself needs to keep working.
     */
    fun reserveBytes(storage: StorageOption?): Long =
        if (storage?.path?.contains("/emulated/") == false) 16L shl 20 else 64L shl 20

    /** Bytes still to come for everything already waiting or downloading. */
    fun pendingBytes(): Long = items.filter { it.state != Download.DONE && it.state != Download.FAILED }.sumOf { it.remainingBytes }

    /** Space there is for new downloads: free space, less what's queued and the reserve. */
    fun spaceForNew(): Long {
        val st = storage() ?: return 0
        return (st.freeBytes - pendingBytes() - reserveBytes(st)).coerceAtLeast(0)
    }

    /** The next title waiting to download, straight from the shared list. */
    fun nextQueued(): Download? {
        reload(resetActive = false)
        return items.firstOrNull { it.state == Download.QUEUED }
    }

    /** False once the title has been removed (by either process). */
    fun stillListed(ratingKey: String): Boolean {
        refresh()
        return find(ratingKey) != null
    }

    /** Adds a title to the queue as stored (its first version). Returns a message if it can't be, else null. */
    fun enqueue(item: PlexItem): String? {
        val part = item.media.firstOrNull()?.parts?.firstOrNull() ?: return "This title has no file to download."
        return enqueue(DownloadPlan(item, "", part.key, part.size, fourK = item.media.first().videoResolution.equals("4k", true)))
    }

    /** Adds a title to the queue as [plan] says. Returns a message if it can't be, else null. */
    fun enqueue(plan: DownloadPlan): String? {
        refresh()
        val item = plan.item
        if (find(item.ratingKey) != null) return null
        val dir = folder() ?: return "No storage device is available for downloads."
        val st = storage()
        if (plan.bytes > 0 && plan.bytes > spaceForNew()) {
            return "Not enough space on ${st?.label ?: "the drive"}: this needs ${formatSize(plan.bytes)}, " +
                "and ${formatSize(spaceForNew())} is free for downloads."
        }
        val ext = if (plan.convertResolution.isNotEmpty()) "mkv"
            else plan.partKey.substringAfterLast('.', "mkv").takeIf { it.length in 2..5 && it.all(Char::isLetterOrDigit) } ?: "mkv"
        val subtitle = when {
            item.isEpisode -> "${item.grandparentTitle}  ·  ${item.episodeLabel}"
            else -> listOfNotNull(item.year.takeIf { it > 0 }?.toString(), item.editionTitle.ifEmpty { null }).joinToString("  ·  ")
        }
        val entry = Download(
            item.ratingKey, item.title, subtitle, item.posterPath, plan.partKey,
            File(dir, "${item.ratingKey}.$ext").absolutePath, plan.bytes, 0, Download.QUEUED,
            label = plan.label, sourceKey = plan.sourceKey, mediaIndex = plan.mediaIndex,
            convertResolution = plan.convertResolution, convertKbps = plan.convertKbps, fourK = plan.fourK,
            convertLook = plan.convertLook,
        )
        edit { list -> if (list.none { it.ratingKey == entry.ratingKey }) list.add(entry) }
        startService()
        // Keep the title's details too, so the download plays without the server.
        val app = ctx.applicationContext as App
        app.scope.launch { runCatching { app.plex.metadata(entry.ratingKey) } }
        return null
    }

    fun retry(ratingKey: String) {
        edit { list ->
            val i = list.indexOfFirst { it.ratingKey == ratingKey }
            if (i >= 0) list[i] = list[i].copy(state = Download.QUEUED, error = "")
        }
        startService()
    }

    fun remove(ratingKey: String) {
        var file: String? = null
        edit { list ->
            file = list.firstOrNull { it.ratingKey == ratingKey }?.file
            list.removeAll { it.ratingKey == ratingKey }
        }
        file?.let { runCatching { File(it).delete() } }
        (ctx.applicationContext as App).plex.forgetOffline(ratingKey)
    }

    fun removeAll() = items.toList().forEach { remove(it.ratingKey) }

    /** Records a download's progress or result, unless it was removed in the meantime. */
    fun update(d: Download) {
        edit { list ->
            val i = list.indexOfFirst { it.ratingKey == d.ratingKey }
            if (i >= 0) list[i] = d
        }
    }

    fun startService() {
        try {
            ContextCompat.startForegroundService(ctx, Intent(ctx, DownloadService::class.java))
        } catch (e: Exception) {
            Log.w("SamFlix", "Couldn't start the download service", e)
        }
    }
}

private class RemovedException : IOException("removed")

/**
 * Downloads queued titles one at a time. It runs as a foreground service in its own
 * small process (":downloads") holding a wake lock. Opening another app often makes a
 * TV reclaim the memory of the app that was in front; the download process is tiny and
 * marked as doing work for the user, so it keeps going. If Android does stop it, it is
 * restarted and carries on from where the file got to.
 */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private val app get() = application as App

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Log.i("SamFlix", "Download service started")
        // A fresh download process: anything left mid-download goes back in the queue.
        app.downloads.reload(resetActive = true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = notification("Preparing downloads…")
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            // Android can refuse when it restarts us in the background; the work still runs
            // for now and the app picks it up again when next opened.
            Log.w("SamFlix", "Download service couldn't go to the foreground", e)
        }
        if (job?.isActive != true) job = scope.launch { run() }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        Log.i("SamFlix", "App closed; downloads carry on")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        scope.cancel()
        releaseLocks()
        super.onDestroy()
    }

    private suspend fun run() {
        acquireLocks()
        try {
            while (true) {
                val next = app.downloads.nextQueued() ?: break
                downloadOne(next)
            }
        } finally {
            releaseLocks()
            withContext(NonCancellable + Dispatchers.Main) {
                Log.i("SamFlix", "Download service finished")
                @Suppress("DEPRECATION")
                stopForeground(true)
                stopSelf()
            }
        }
    }

    private fun post(d: Download) = app.downloads.update(d)

    /** The speed-limit setting, read across processes (it is changed in the app's own process). */
    private fun bandwidthSetting(): Int {
        @Suppress("DEPRECATION")
        return getSharedPreferences("plexflix", Context.MODE_MULTI_PROCESS).getInt("cacheBandwidth", 50)
    }

    private suspend fun downloadOne(first: Download) {
        var current = first.copy(state = Download.DOWNLOADING, error = "")
        post(current)
        Log.i("SamFlix", "Download started: ${current.title}")
        var attempt = 0
        while (true) {
            try {
                // A compressed version is made by the server first, then fetched.
                if (current.converted) {
                    current = prepare(current)
                    current = current.copy(state = Download.DOWNLOADING)
                    post(current)
                }
                transfer(current) { done, total ->
                    current = current.copy(doneBytes = done, totalBytes = total)
                    post(current)
                    notify("Downloading ${current.title} · ${current.percent}%")
                }
                current = current.copy(state = Download.DONE, doneBytes = File(current.file).length())
                if (current.totalBytes <= 0) current = current.copy(totalBytes = current.doneBytes)
                post(current)
                Log.i("SamFlix", "Download finished: ${current.title}")
                // The server's converted copy isn't needed any more.
                if (current.converted && current.queueItemId > 0) app.plex.removeFromDownloadQueue(current.queueId, current.queueItemId)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: RemovedException) {
                runCatching { File(current.file).delete() }
                return
            } catch (e: Exception) {
                attempt++
                val problem = explain(e, current)
                Log.w("SamFlix", "Download attempt $attempt failed for ${current.title}: $e -> ${problem.message}")
                // Problems that won't fix themselves (no space, refused, missing) fail straight away.
                if (problem.permanent || attempt > 5) {
                    post(current.copy(state = Download.FAILED, error = problem.message))
                    notify("Download failed: ${current.title} · ${problem.message}")
                    return
                }
                delay(3000L * attempt) // then resume from where the file got to
            }
        }
    }

    private class Problem(val message: String, val permanent: Boolean)

    private class ConversionFailed(message: String) : IOException(message)

    /**
     * Has the server make the compressed version (if it hasn't already) and waits for it,
     * showing how far it has got. Returns the download with its queue item, ready to fetch.
     */
    private suspend fun prepare(start: Download): Download {
        var d = start
        var adds = 0
        while (true) {
            coroutineContext.ensureActive()
            if (d.queueId == 0 || d.queueItemId == 0) {
                if (++adds > 2) throw ConversionFailed("The server keeps dropping the conversion.")
                val queue = app.plex.downloadQueueId()
                val id = app.plex.addToDownloadQueue(queue, d.sourceKey, d.mediaIndex, d.convertResolution, d.convertKbps, d.convertLook)
                Log.i("SamFlix", "Download: server converting ${d.title} (${d.label}) as queue item $id")
                d = d.copy(queueId = queue, queueItemId = id, state = Download.PREPARING, preparePercent = 0)
                post(d)
            }
            if (!app.downloads.stillListed(d.ratingKey)) {
                app.plex.removeFromDownloadQueue(d.queueId, d.queueItemId)
                throw RemovedException()
            }
            val q = app.plex.downloadQueueItem(d.queueId, d.queueItemId)
            when (q.status) {
                "available" -> return d
                "error" -> throw ConversionFailed(q.error.ifEmpty { "The server couldn't convert this title." })
                "expired", "" -> d = d.copy(queueItemId = 0) // gone from the server: ask again
                else -> {
                    val pct = q.percent.coerceIn(0, 100)
                    if (d.state != Download.PREPARING || d.preparePercent != pct) {
                        d = d.copy(state = Download.PREPARING, preparePercent = pct)
                        post(d)
                        notify("Preparing ${d.title} on the server · $pct%")
                    }
                    delay(3_000)
                }
            }
        }
    }

    private class HttpProblem(val code: Int) : IOException("HTTP $code")

    /** Turns a failure into a sentence a viewer can act on. */
    private fun explain(e: Exception, d: Download): Problem {
        val text = (e.message.orEmpty() + " " + (e.cause?.message ?: "")).lowercase()
        val drive = app.downloads.storage()?.label ?: "the drive"
        return when {
            e is NotEnoughSpace -> Problem(e.message ?: "Not enough space on $drive.", true)
            e is ConversionFailed -> Problem("The server couldn't make the compressed version: ${e.message}", true)
            e is PlexException && "download queue" in text ->
                Problem("This Plex server can't make compressed downloads. Updating Plex Media Server adds it.", true)
            "enospc" in text || "no space left" in text ->
                Problem("Out of space on $drive. Remove some downloads or choose another drive in Settings.", true)
            "efbig" in text || "file too large" in text ->
                Problem("$drive can't hold files over 4 GB (it is formatted FAT32). Reformat it as exFAT.", true)
            "erofs" in text || "read-only" in text ->
                Problem("$drive is read-only. Check it isn't write-protected.", true)
            e is java.io.FileNotFoundException || "enoent" in text || "eacces" in text ->
                Problem("The storage drive isn't available. Is the USB drive still plugged in?", true)
            e is HttpProblem && (e.code == 401 || e.code == 403) ->
                Problem("The server refused the download. Downloads may be turned off for your Plex account.", true)
            e is HttpProblem && e.code == 404 -> Problem("This file is no longer on the server.", true)
            e is HttpProblem -> Problem("The server had a problem (error ${e.code}). Try again later.", false)
            e is java.net.UnknownHostException || e is java.net.ConnectException || e is java.net.NoRouteToHostException ->
                Problem("Couldn't reach the server. Check the internet connection.", false)
            e is java.net.SocketTimeoutException -> Problem("The connection to the server timed out.", false)
            else -> Problem("Download failed (${e.javaClass.simpleName}${e.message?.let { ": $it" } ?: ""}).", false)
        }
    }

    private class NotEnoughSpace(message: String) : IOException(message)

    /**
     * Download connections use a small receive buffer, so pausing the reader really does
     * slow the transfer down (with a large buffer the network keeps filling it anyway).
     */
    private val downloadClient by lazy {
        val plain = SocketFactory.getDefault()
        app.plex.http.newBuilder().socketFactory(object : SocketFactory() {
            private fun tune(socket: Socket): Socket = socket.apply { receiveBufferSize = 256 * 1024 }
            override fun createSocket(): Socket = tune(plain.createSocket())
            override fun createSocket(host: String?, port: Int): Socket = tune(plain.createSocket(host, port))
            override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
                tune(plain.createSocket(host, port, localHost, localPort))
            override fun createSocket(host: InetAddress?, port: Int): Socket = tune(plain.createSocket(host, port))
            override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
                tune(plain.createSocket(address, port, localAddress, localPort))
        }).build()
    }

    /** Copies the file from the server, resuming a partial file and respecting the speed limit. */
    private suspend fun transfer(d: Download, progress: suspend (Long, Long) -> Unit) {
        val file = File(d.file)
        file.parentFile?.mkdirs()
        if (file.parentFile?.exists() != true) throw java.io.FileNotFoundException(file.parent)
        val have = if (file.exists()) file.length() else 0L
        if (!d.converted && d.totalBytes > 0 && have >= d.totalBytes) return
        val storage = app.downloads.storage()
        val reserve = app.downloads.reserveBytes(storage)
        val drive = storage?.label ?: "the drive"
        fun checkSpace(total: Long) {
            val free = file.parentFile?.usableSpace ?: 0L
            val needed = total - have
            if (total > 0 && free - reserve < needed) {
                throw NotEnoughSpace(
                    "Not enough space on $drive: needs ${formatSize(needed)} more, and ${formatSize((free - reserve).coerceAtLeast(0))} " +
                        "is free for downloads. Remove some downloads, choose a smaller version, or use another drive."
                )
            }
        }
        if (!d.converted) checkSpace(d.totalBytes)

        val url = if (d.converted) app.plex.downloadQueueMediaUrl(d.queueId, d.queueItemId) else app.plex.partUrl(d.partKey)
        val request = Request.Builder().url(url).header("Range", "bytes=$have-")
            .apply { app.plex.mediaHeaders().forEach { (k, v) -> header(k, v) } }.build()
        downloadClient.newCall(request).execute().use { res ->
            if (res.code == 416) return // nothing left to fetch
            if (!res.isSuccessful) throw HttpProblem(res.code)
            val body = res.body ?: throw IOException("Empty answer from the server")
            val resumed = res.code == 206
            var done = if (resumed) have else 0L
            val total = if (body.contentLength() > 0) done + body.contentLength() else d.totalBytes
            if (d.converted) checkSpace(total) // now the real size is known

            RandomAccessFile(file, "rw").use { out ->
                if (resumed) out.seek(have) else out.setLength(0)
                val input = body.byteStream()
                val buffer = ByteArray(64 * 1024)
                var lastProgress = 0L
                val limiter = SpeedLimiter()
                var percent = bandwidthSetting()
                while (true) {
                    coroutineContext.ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    done += n
                    limiter.after(n, percent)

                    val now = System.currentTimeMillis()
                    if (now - lastProgress > 1000) {
                        lastProgress = now
                        // Once a second: follow a changed speed limit, and stop if the title
                        // was removed from Downloads.
                        percent = bandwidthSetting()
                        if (!app.downloads.stillListed(d.ratingKey)) throw RemovedException()
                        progress(done, total)
                    }
                }
            }
            if (total > 0 && done < total) throw IOException("The connection dropped")
        }
    }

    /**
     * Keeps a download to a share of the connection. The connection's full speed is
     * measured in short unthrottled bursts (at the start and then once a minute); in
     * between, reading is paced so the average stays at the chosen share of that speed.
     */
    private class SpeedLimiter {
        private var capacityBps = 0.0 // bytes per second at full speed, 0 until measured
        private var probeStart = System.nanoTime()
        private var probeBytes = 0L
        private var probing = true
        private var lastProbe = System.nanoTime()
        private var windowStart = System.nanoTime()
        private var windowBytes = 0L
        private var lastPercent = -1

        suspend fun after(bytes: Int, percentSetting: Int) {
            val percent = percentSetting.coerceIn(10, 100)
            val now = System.nanoTime()
            if (percent != lastPercent) { // setting changed: start a fresh pacing window
                lastPercent = percent
                windowStart = now
                windowBytes = 0
            }
            if (percent >= 100) return
            if (probing) {
                probeBytes += bytes
                val seconds = (now - probeStart) / 1e9
                if (seconds >= 2.0) {
                    val measured = probeBytes / seconds
                    capacityBps = if (capacityBps <= 0) measured else maxOf(measured, capacityBps * 0.7 + measured * 0.3)
                    probing = false
                    lastProbe = now
                    windowStart = now
                    windowBytes = 0
                }
                return
            }
            if ((now - lastProbe) / 1e9 > 60) { // re-measure once a minute
                probing = true
                probeStart = now
                probeBytes = 0
                return
            }
            windowBytes += bytes
            val allowedBps = capacityBps * percent / 100.0
            val shouldTake = windowBytes / allowedBps // seconds this much data should take
            val took = (now - windowStart) / 1e9
            if (shouldTake > took) delay(((shouldTake - took) * 1000).toLong().coerceAtMost(2000))
            if (took > 10) { // keep the window short so speed changes on the line are followed
                windowStart = System.nanoTime()
                windowBytes = 0
            }
        }
    }

    // ------------------------------------------------------------ plumbing

    private fun acquireLocks() {
        try {
            val power = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "plexflix:downloads").apply {
                setReferenceCounted(false)
                acquire(24 * 60 * 60 * 1000L)
            }
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "plexflix:downloads").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: Exception) {
            Log.w("SamFlix", "Couldn't take a wake lock", e)
        }
    }

    private fun releaseLocks() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
        wifiLock = null
    }

    private fun notification(text: String): Notification {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder.setContentTitle("SamFlix").setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download).setOngoing(true).build()
    }

    private fun notify(text: String) {
        runCatching {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION_ID, notification(text))
        }
    }

    private companion object {
        const val CHANNEL = "downloads"
        const val NOTIFICATION_ID = 41
    }
}
