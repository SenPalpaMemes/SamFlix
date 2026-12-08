package tv.plexflix.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.graphics.toArgb
import tv.plexflix.app.App
import tv.plexflix.app.R
import java.io.File
import java.util.WeakHashMap
import tv.plexflix.app.BuildConfig
import tv.plexflix.app.data.Updater

/**
 * The app's side of updating from GitHub: offers a newer build, downloads it with a
 * progress bar, and hands it to Android's installer. Android asks "Do you want to update
 * this app?" and then replaces the app.
 */
object UpdateFlow {
    /** A downloaded update waiting for the "install unknown apps" permission. */
    private var waiting: Pair<Updater.Release, File>? = null
    private var job: Job? = null

    /**
     * "Not now" on the permission prompt: no more automatic update prompts until SamFlix is
     * next launched (MainActivity created afresh), whatever build is on offer by then.
     */
    private var snoozed = false

    /** Automated tests only: pretend the device lacks settings screens (1: the per-app one,
     *  2: both), or is a Fire TV. */
    var demoNoSettings = 0
    var demoFireTv = false

    private val settingsLaunchers = WeakHashMap<Activity, ActivityResultLauncher<Intent>>()

    /**
     * Called from MainActivity.onCreate: registers the return from the settings screen.
     * Settings always answers RESULT_CANCELED, so the permission itself is checked again.
     */
    fun register(activity: ComponentActivity, freshLaunch: Boolean) {
        if (freshLaunch) snoozed = false
        settingsLaunchers[activity] = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            backFromSettings(activity)
        }
    }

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
                !manual && snoozed -> Log.i("SamFlix", "Updates: prompt snoozed until next launch")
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
                Log.i("SamFlix", "Updates: downloaded and checked build ${r.build}")
                if (app.updater.mayInstall()) {
                    activity.runOnUiThread { label.text = "Installing… SamFlix closes to update itself; open it again afterwards." }
                    install(activity, apk)
                } else {
                    // The download is kept; explain the one-off permission before sending
                    // anyone to Settings.
                    progressDialog?.dismiss()
                    waiting = r to apk
                    Log.i("SamFlix", "Updates: install permission is off; asking")
                    showUpdateReady(activity)
                }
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
     * Hands the checked APK to Android's installer (a PackageInstaller session). On Android
     * 12 and later it asks to install without a confirmation screen; where the device
     * doesn't honour that, Android's own confirmation is shown instead.
     */
    private suspend fun install(activity: Activity, apk: File) {
        val app = activity.application as App
        Log.i("SamFlix", "Updates: installing ${apk.name}")
        withContext(Dispatchers.IO) {
            app.updater.install(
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
            )
        }
    }

    /** The downloaded update, once the permission is on: installs it with a progress note. */
    private fun installWaiting(activity: Activity) {
        val (r, apk) = waiting ?: return
        waiting = null
        if (!apk.exists()) return start(activity, r)
        val app = activity.application as App
        val label = TextView(activity).apply { text = "Installing… SamFlix closes to update itself; open it again afterwards." }
        val pad = (24 * activity.resources.displayMetrics.density).toInt()
        label.setPadding(pad, pad / 2, pad, 0)
        progressDialog = AlertDialog.Builder(activity).setTitle("Updating SamFlix").setView(label).setCancelable(false).showTv()
        app.scope.launch(Dispatchers.Main) {
            try {
                install(activity, apk)
            } catch (e: Exception) {
                progressDialog?.dismiss()
                say(activity, "Update failed", Updater.describe(e))
            }
        }
    }

    private fun notNow() {
        waiting = null
        snoozed = true
        Log.i("SamFlix", "Updates: not now (until next launch)")
    }

    private val isFireTv get() = demoFireTv || Build.MANUFACTURER.equals("Amazon", ignoreCase = true)

    /** "A SamFlix update is ready": why the permission is needed, then Continue to Settings. */
    private fun showUpdateReady(activity: Activity) {
        updateDialog(
            activity, R.string.update_ready_title,
            body = activity.getString(R.string.update_ready_steps),
            secondary = activity.getString(R.string.update_ready_why),
            primary = R.string.update_continue, onPrimary = { openSettings(activity) },
        )
    }

    /** Back from Settings with the switch still off. */
    private fun showCantInstall(activity: Activity) {
        updateDialog(
            activity, R.string.cant_install_title,
            body = activity.getString(R.string.cant_install_body),
            primary = R.string.update_try_again, onPrimary = { openSettings(activity) },
        )
    }

    /** No settings screen could be opened: the steps to do it by hand. */
    private fun showManualSteps(activity: Activity) {
        val fire = isFireTv
        updateDialog(
            activity, R.string.manual_steps_title,
            body = activity.getString(if (fire) R.string.manual_steps_body_fire else R.string.manual_steps_body_tv),
            primary = R.string.update_try_again,
            onPrimary = { if (mayInstall(activity)) installWaiting(activity) else showManualSteps(activity) },
            // A screenshot of the setting goes here once added as
            // res/drawable/unknown_sources_firetv.png or unknown_sources_androidtv.png.
            picture = if (fire) "unknown_sources_firetv" else "unknown_sources_androidtv",
        )
    }

    private fun mayInstall(activity: Activity) = (activity.application as App).updater.mayInstall()

    /**
     * Opens the "install unknown apps" switch for SamFlix; failing that, the security
     * settings; failing that, the steps to do it by hand.
     */
    private fun openSettings(activity: Activity) {
        val launcher = settingsLaunchers[activity]
        val tries = listOfNotNull(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")).takeIf { demoNoSettings < 1 },
            Intent(Settings.ACTION_SECURITY_SETTINGS).takeIf { demoNoSettings < 2 },
        )
        for (intent in tries) {
            try {
                if (launcher != null) launcher.launch(intent) else activity.startActivity(intent)
                Log.i("SamFlix", "Updates: opened ${intent.action}")
                return
            } catch (e: ActivityNotFoundException) {
                Log.w("SamFlix", "Updates: no ${intent.action} on this device")
            } catch (e: SecurityException) {
                Log.w("SamFlix", "Updates: ${intent.action} refused: $e")
            }
        }
        showManualSteps(activity)
    }

    private fun backFromSettings(activity: Activity) {
        if (waiting == null) return
        if (mayInstall(activity)) {
            Log.i("SamFlix", "Updates: install permission now on")
            installWaiting(activity)
        } else {
            Log.i("SamFlix", "Updates: install permission still off")
            showCantInstall(activity)
        }
    }

    /**
     * A SamFlix-styled dialog for the TV: the theme's colours (Dark or Indie's Theme),
     * large text, the main button selected, and BACK doing what "Not now" does.
     */
    private fun updateDialog(
        activity: Activity,
        title: Int,
        body: String,
        primary: Int,
        onPrimary: () -> Unit,
        secondary: String? = null,
        picture: String? = null,
    ) {
        if (activity.isFinishing) return
        val d = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val ink = Palette.Ink.toArgb()
        val dim = Palette.Dim.toArgb()
        val dialog = Dialog(activity)
        fun text(s: CharSequence, sp: Float, color: Int, bold: Boolean = false) = TextView(activity).apply {
            text = s
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            setLineSpacing(0f, 1.2f)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        fun button(label: Int, onClick: () -> Unit) = TextView(activity).apply {
            text = activity.getString(label)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            minWidth = dp(150)
            setPadding(dp(28), dp(12), dp(28), dp(12))
            isFocusable = true
            isClickable = true
            fun pill(color: Int) = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(color) }
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), pill(Palette.Focus.toArgb()))
                addState(intArrayOf(), pill(Palette.Chip.toArgb()))
            }
            setTextColor(
                android.content.res.ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
                    intArrayOf(Palette.OnFocus.toArgb(), ink),
                )
            )
            setOnClickListener { dialog.setOnCancelListener(null); dialog.dismiss(); onClick() }
        }

        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(40), dp(32), dp(40), dp(28))
            addView(text(activity.getString(title), 28f, ink, bold = true))
            addView(text(body, 19f, ink).apply { setPadding(0, dp(16), 0, 0) })
            if (picture != null) {
                // Placeholder for a screenshot of the setting: shown once the picture is added.
                val id = activity.resources.getIdentifier(picture, "drawable", activity.packageName)
                addView(ImageView(activity).apply {
                    contentDescription = activity.getString(R.string.manual_steps_picture)
                    adjustViewBounds = true
                    scaleType = ImageView.ScaleType.FIT_START
                    if (id != 0) setImageResource(id) else visibility = View.GONE
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(200)).apply { topMargin = dp(16) })
            }
            if (secondary != null) addView(text(secondary, 15f, dim).apply { setPadding(0, dp(16), 0, 0) })
            val primaryButton = button(primary, onPrimary)
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(24), 0, 0)
                addView(primaryButton)
                addView(button(R.string.update_not_now) { notNow() }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { leftMargin = dp(16) })
            })
            dialog.setOnShowListener { primaryButton.requestFocus() }
        }
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.setContentView(ScrollView(activity).apply { addView(content); isFillViewport = true })
        dialog.window?.apply {
            setBackgroundDrawable(GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(Palette.Surface.toArgb()) })
            setLayout((activity.resources.displayMetrics.widthPixels * 0.62f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            setDimAmount(0.6f)
        }
        // BACK closes it the same as "Not now".
        dialog.setCancelable(true)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnCancelListener { notNow() }
        dialog.show()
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

    private fun say(activity: Activity, title: String, message: String) = activity.runOnUiThread {
        if (!activity.isFinishing) AlertDialog.Builder(activity).setTitle(title).setMessage(message).setPositiveButton("OK", null).showTv()
    }
}
