package tv.plexflix.app.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import tv.plexflix.app.BuildConfig
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/**
 * Updates the app from the public GitHub releases repo: every main build is published
 * there as release "build-N" with SamFlix.apk. A release with a higher build number than
 * this one is offered; the APK is downloaded, checked (same app, signed with the same
 * key) and handed to Android's installer, which asks the user to confirm.
 */
class Updater(private val ctx: Context, private val prefs: Prefs) {
    data class Release(val build: Int, val name: String, val notes: String, val apkUrl: String, val size: Long)

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    val enabled: Boolean get() = BuildConfig.UPDATES_URL.isNotEmpty()

    /** The newest release if it's newer than this build, else null. Throws if it can't be checked. */
    suspend fun check(): Release? = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(BuildConfig.UPDATES_URL)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "SamFlix/${BuildConfig.VERSION_NAME}")
            .build()
        val body = http.newCall(req).execute().use { res ->
            if (res.code == 404) throw UpdateProblem("No releases have been published yet.")
            if (!res.isSuccessful) throw UpdateProblem("GitHub answered ${res.code}.")
            res.body?.string().orEmpty()
        }
        prefs.lastUpdateCheck = System.currentTimeMillis()
        val o = JSONObject(body)
        val build = o.optString("tag_name").substringAfterLast('-').toIntOrNull()
            ?: throw UpdateProblem("The latest release has no build number.")
        val assets = o.optJSONArray("assets")
        val apk = (0 until (assets?.length() ?: 0)).mapNotNull { assets?.optJSONObject(it) }
            .firstOrNull { it.optString("name").endsWith(".apk", ignoreCase = true) }
            ?: throw UpdateProblem("The latest release has no APK.")
        val release = Release(
            build, o.optString("name").ifEmpty { "Build $build" }, o.optString("body").trim(),
            apk.optString("browser_download_url"), apk.optLong("size"),
        )
        Log.i("SamFlix", "Updates: latest is build $build, this is ${BuildConfig.VERSION_CODE}")
        release.takeIf { it.build > BuildConfig.VERSION_CODE }
    }

    /** Whether a check is due (automatic checks run at most every 6 hours). */
    val checkDue: Boolean
        get() = enabled && prefs.autoUpdateCheck && System.currentTimeMillis() - prefs.lastUpdateCheck > 6 * 3_600_000L

    /** Downloads [r]'s APK, reporting progress (0–100). Returns the checked file. */
    suspend fun download(r: Release, progress: (Int) -> Unit): File = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() } // older downloads
        val file = File(dir, "SamFlix-${r.build}.apk")
        val req = Request.Builder().url(r.apkUrl).header("User-Agent", "SamFlix/${BuildConfig.VERSION_NAME}").build()
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw UpdateProblem("The download failed (${res.code}).")
            val body = res.body ?: throw UpdateProblem("The download came back empty.")
            val total = body.contentLength().takeIf { it > 0 } ?: r.size
            body.byteStream().use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var last = -1
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val pct = if (total > 0) (done * 100 / total).toInt() else 0
                        if (pct != last) { last = pct; progress(pct) }
                    }
                }
            }
        }
        verify(file)
        file
    }

    /**
     * The APK must be this app, signed with the same key (Android would refuse it anyway,
     * but this says why up front). Some Android versions (e.g. Fire OS 7, Android 9) don't
     * report a downloaded APK's signer the new way, so the older way is tried too; if
     * neither works, Android's installer does the check.
     */
    private fun verify(apk: File) {
        val pm = ctx.packageManager
        @Suppress("DEPRECATION")
        val theirs = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNATURES)
            ?: throw UpdateProblem("The download isn't a valid app.")
        if (theirs.packageName != ctx.packageName) throw UpdateProblem("The download is a different app (${theirs.packageName}).")
        val theirSigners = archiveSigners(apk)
        val ourSigners = installedSigners()
        Log.i("SamFlix", "Updates: download signed by ${theirSigners.map { it.take(12) }}, this app by ${ourSigners.map { it.take(12) }}")
        if (theirSigners.isNotEmpty() && ourSigners.isNotEmpty() && theirSigners.intersect(ourSigners).isEmpty()) {
            throw UpdateProblem("The download isn't signed like this app, so it can't replace it.")
        }
    }

    private fun archiveSigners(apk: File): Set<String> {
        val pm = ctx.packageManager
        if (Build.VERSION.SDK_INT >= 28) {
            val info = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES)
            digests(info?.signingInfo?.let { if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory })
                .takeIf { it.isNotEmpty() }?.let { return it }
        }
        @Suppress("DEPRECATION")
        return digests(pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNATURES)?.signatures)
    }

    private fun installedSigners(): Set<String> {
        val pm = ctx.packageManager
        if (Build.VERSION.SDK_INT >= 28) {
            val info = pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            digests(info.signingInfo?.let { if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory })
                .takeIf { it.isNotEmpty() }?.let { return it }
        }
        @Suppress("DEPRECATION")
        return digests(pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNATURES).signatures)
    }

    private fun digests(sigs: Array<android.content.pm.Signature>?): Set<String> =
        sigs.orEmpty().map { s ->
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()

    /** True if Android lets this app install updates (the "install unknown apps" switch). */
    fun mayInstall(): Boolean = Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()

    /**
     * Hands [apk] to Android's installer. Android shows its own confirmation ([onConfirm]
     * gets the screen to start), then replaces the app. [onResult] gets an error message,
     * or null once installed (by then this version of the app is usually gone).
     */
    fun install(apk: File, onConfirm: (Intent) -> Unit, onResult: (String?) -> Unit) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        prefs.updateInstallStartedAt = System.currentTimeMillis()
        installer.openSession(id).use { session ->
            apk.inputStream().use { input ->
                session.openWrite("SamFlix.apk", 0, apk.length()).use { out ->
                    input.copyTo(out)
                    session.fsync(out)
                }
            }
            val action = "${ctx.packageName}.UPDATE_STATUS"
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) {
                    when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                        PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                            @Suppress("DEPRECATION")
                            val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                            if (confirm != null) onConfirm(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                        PackageInstaller.STATUS_SUCCESS -> { runCatching { ctx.unregisterReceiver(this) }; onResult(null) }
                        else -> {
                            runCatching { ctx.unregisterReceiver(this) }
                            val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                            Log.w("SamFlix", "Updates: install failed ($status): $msg")
                            onResult(if (status == PackageInstaller.STATUS_FAILURE_ABORTED) "The update was cancelled." else "The update couldn't be installed${msg?.let { ": $it" } ?: "."}")
                        }
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(receiver, IntentFilter(action), Context.RECEIVER_NOT_EXPORTED)
            else @Suppress("UnspecifiedRegisterReceiverFlag") ctx.registerReceiver(receiver, IntentFilter(action))
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pending = PendingIntent.getBroadcast(ctx, id, Intent(action).setPackage(ctx.packageName), flags)
            session.commit(pending.intentSender)
        }
    }

    /** A problem worth showing as it is. */
    class UpdateProblem(message: String) : IOException(message)

    companion object {
        fun describe(e: Throwable): String = when (e) {
            is CancellationException -> "Cancelled."
            is UpdateProblem -> e.message.orEmpty()
            is IOException -> "Couldn't reach GitHub. Check the internet connection and try again."
            else -> e.message ?: e.toString()
        }
    }
}

/**
 * The app has just been replaced by a newer build. If SamFlix installed it itself (in the
 * last few minutes), open it again, so the update doesn't leave the viewer on the TV's home
 * screen. Android 10 and later don't let a background app open a screen, so there this
 * quietly does nothing; Fire OS 7 (Android 9) allows it.
 */
class UpdatedReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val prefs = (context.applicationContext as tv.plexflix.app.App).prefs
        val started = prefs.updateInstallStartedAt
        if (started == 0L || System.currentTimeMillis() - started > 15 * 60_000L) return
        prefs.updateInstallStartedAt = 0
        Log.i("SamFlix", "Updates: installed; opening SamFlix again")
        runCatching {
            context.startActivity(
                Intent(context, tv.plexflix.app.ui.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
