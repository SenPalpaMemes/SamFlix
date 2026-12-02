package tv.plexflix.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import tv.plexflix.app.App
import tv.plexflix.app.BuildConfig
import tv.plexflix.app.data.Updater

/**
 * The app's side of updating from GitHub: offers a newer build, downloads it with a
 * progress bar, and hands it to Android's installer. Android asks "Do you want to update
 * this app?" and then replaces the app.
 */
object UpdateFlow {
    /** A release waiting for the "install unknown apps" permission to be turned on. */
    private var waiting: Updater.Release? = null
    private var job: Job? = null

    /** Checks GitHub. [manual]: from Settings, so say "up to date" or what went wrong. */
    fun check(activity: Activity, manual: Boolean) {
        val app = activity.application as App
        if (!app.updater.enabled || job?.isActive == true) return
        if (manual) Toast.makeText(activity, "Checking for updates…", Toast.LENGTH_SHORT).show()
        job = app.scope.launch(Dispatchers.Main) {
            val release = try {
                app.updater.check()
            } catch (e: Exception) {
                Log.w("SamFlix", "Updates: check failed: $e")
                if (manual) say(activity, "Couldn't check for updates", Updater.describe(e))
                return@launch
            }
            when {
                release == null -> if (manual) Toast.makeText(activity, "SamFlix is up to date (${BuildConfig.VERSION_NAME}).", Toast.LENGTH_LONG).show()
                !manual && release.build == app.prefs.skippedUpdate -> Unit
                activity.isFinishing -> Unit
                else -> offer(activity, release)
            }
        }
    }

    private fun offer(activity: Activity, r: Updater.Release) {
        val app = activity.application as App
        val notes = r.notes.lines().filter { it.isNotBlank() }.take(12).joinToString("\n").take(700)
        AlertDialog.Builder(activity)
            .setTitle("Update available: ${r.name}")
            .setMessage(
                "You have ${BuildConfig.VERSION_NAME}." +
                    (if (r.size > 0) " The update is ${"%.0f".format(r.size / 1_048_576.0)} MB." else "") +
                    (if (notes.isNotEmpty()) "\n\nWhat's new:\n$notes" else "")
            )
            .setPositiveButton("Update now") { _, _ -> start(activity, r) }
            .setNegativeButton("Later", null)
            .setNeutralButton("Skip this one") { _, _ -> app.prefs.skippedUpdate = r.build }
            .showTv()
    }

    /** Downloads and installs [r], first asking for the install permission if needed. */
    private fun start(activity: Activity, r: Updater.Release) {
        val app = activity.application as App
        if (!app.updater.mayInstall()) return askPermission(activity, r)
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val label = TextView(activity).apply { text = "Starting…" }
        val pad = (24 * activity.resources.displayMetrics.density).toInt()
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(bar)
            addView(label)
        }
        val download = app.scope.launch(Dispatchers.Main) {
            try {
                val apk = app.updater.download(r) { pct ->
                    activity.runOnUiThread {
                        bar.progress = pct
                        label.text = "Downloading ${r.name}: $pct%"
                    }
                }
                activity.runOnUiThread { label.text = "Installing… SamFlix closes to update itself; open it again afterwards." }
                Log.i("SamFlix", "Updates: downloaded and checked build ${r.build}; installing")
                withContext(Dispatchers.IO) { app.updater.install(
                    apk,
                    onConfirm = { confirm ->
                        try {
                            activity.startActivity(confirm)
                        } catch (e: ActivityNotFoundException) {
                            say(activity, "Couldn't install the update", "This device has no installer screen.")
                        }
                    },
                    onResult = { problem ->
                        progressDialog?.dismiss()
                        if (problem != null) say(activity, "Update not installed", problem)
                    },
                ) }
            } catch (e: Exception) {
                progressDialog?.dismiss()
                Log.w("SamFlix", "Updates: $e")
                say(activity, "Update failed", Updater.describe(e))
            }
        }
        progressDialog = AlertDialog.Builder(activity)
            .setTitle("Updating SamFlix")
            .setView(box)
            .setNegativeButton("Cancel") { _, _ -> download.cancel() }
            .setCancelable(false)
            .showTv()
    }

    private var progressDialog: AlertDialog? = null

    /**
     * Android only lets an app install updates once "Install unknown apps" is on for it.
     * Opens that setting where the device has it, and carries on when the user comes back.
     */
    private fun askPermission(activity: Activity, r: Updater.Release) {
        waiting = r
        AlertDialog.Builder(activity)
            .setTitle("Allow SamFlix to install updates")
            .setMessage(
                "Turn on \"Install unknown apps\" for SamFlix, then come back and the update will carry on.\n\n" +
                    "Fire TV: Settings > My Fire TV > Developer options > Install unknown apps > SamFlix.\n" +
                    "Google TV: Settings > Apps > Security & restrictions > Unknown sources > SamFlix."
            )
            .setPositiveButton("Open settings") { _, _ ->
                try {
                    activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
                } catch (e: Exception) {
                    try {
                        activity.startActivity(Intent(Settings.ACTION_SETTINGS))
                    } catch (e2: Exception) {
                        Toast.makeText(activity, "Open the device's Settings to turn it on.", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("Not now") { _, _ -> waiting = null }
            .showTv()
    }

    /** First start of a new build: say so (once). */
    fun announce(activity: Activity) {
        val prefs = (activity.application as App).prefs
        val last = prefs.lastRunBuild
        if (last != BuildConfig.VERSION_CODE) {
            prefs.lastRunBuild = BuildConfig.VERSION_CODE
            if (last in 1 until BuildConfig.VERSION_CODE) {
                Toast.makeText(activity, "SamFlix updated to ${BuildConfig.VERSION_NAME}", Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Back in the app: carry on with an update that was waiting for the permission. */
    fun resume(activity: Activity) {
        val r = waiting ?: return
        val app = activity.application as App
        if (app.updater.mayInstall()) {
            waiting = null
            start(activity, r)
        }
    }

    private fun say(activity: Activity, title: String, message: String) = activity.runOnUiThread {
        if (!activity.isFinishing) AlertDialog.Builder(activity).setTitle(title).setMessage(message).setPositiveButton("OK", null).showTv()
    }
}
