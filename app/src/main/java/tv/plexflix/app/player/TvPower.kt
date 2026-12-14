package tv.plexflix.app.player

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.AlertDialog
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent

/**
 * Lets SamFlix put the TV box to sleep, which turns the TV off over HDMI-CEC (where the TV and
 * box have it on). Used after "Are you still watching?" gets no answer. Android lets an app do
 * this in one of two ways, each allowed once by the viewer on Android's own screen:
 *  - as a device administrator limited to "force lock" (boxes with that screen), or
 *  - with an accessibility service whose only action is "lock screen" (Android 9 and later;
 *    this is the way on most Android TV / Google TV boxes, which lack the first).
 * SamFlix offers whichever this box has.
 */
class TvPowerAdmin : DeviceAdminReceiver()

/**
 * The accessibility service: it listens to nothing and reads nothing (no events, no window
 * content, no keys); its only use is [GLOBAL_ACTION_LOCK_SCREEN], which puts the box to sleep.
 */
class TvPowerService : AccessibilityService() {
    override fun onServiceConnected() {
        instance = this
        Log.i("SamFlix", "TV power: accessibility service on")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    companion object {
        @Volatile var instance: TvPowerService? = null
    }
}

object TvPower {
    private fun admin(ctx: Context) = ComponentName(ctx, TvPowerAdmin::class.java)
    private fun service(ctx: Context) = ComponentName(ctx, TvPowerService::class.java)
    private fun dpm(ctx: Context) = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager

    private fun adminIntent(ctx: Context) = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
        .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin(ctx))
        .putExtra(
            DevicePolicyManager.EXTRA_ADD_EXPLANATION,
            "This lets SamFlix turn the TV off when no one answers \"Are you still watching?\". It's the only thing it's used for.",
        )

    /**
     * Where to switch the service on, best first: the Accessibility list (as the box advertises
     * it, then Android's and Android TV's own screens, which some boxes don't advertise), and
     * last the main Settings, for the viewer to find Accessibility in.
     */
    private fun accessibilityIntents(ctx: Context): List<Intent> = listOfNotNull(
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).takeIf { opens(ctx, it) },
        Intent().setClassName("com.android.settings", "com.android.settings.Settings\$AccessibilitySettingsActivity"),
        Intent().setClassName("com.android.tv.settings", "com.android.tv.settings.accessibility.AccessibilityActivity"),
        Intent(Settings.ACTION_SETTINGS),
    ).map { it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }

    /** There's really an activity for [intent] (Intent.resolveActivity trusts an explicit component blindly). */
    private fun opens(ctx: Context, intent: Intent): Boolean = try {
        ctx.packageManager.queryIntentActivities(intent, 0).isNotEmpty()
    } catch (e: Exception) {
        false
    }

    private fun adminScreen(ctx: Context): Boolean =
        ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_DEVICE_ADMIN) && opens(ctx, adminIntent(ctx))

    private fun accessibilityScreen(ctx: Context): Boolean = Build.VERSION.SDK_INT >= 28

    /** This box has a screen where the viewer can allow it. */
    fun canAsk(ctx: Context): Boolean = adminScreen(ctx) || accessibilityScreen(ctx)

    private fun adminActive(ctx: Context): Boolean = try {
        dpm(ctx)?.isAdminActive(admin(ctx)) == true
    } catch (e: Exception) {
        false
    }

    private fun serviceOn(ctx: Context): Boolean = Build.VERSION.SDK_INT >= 28 && (
        TvPowerService.instance != null ||
            Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
                .split(':').any { ComponentName.unflattenFromString(it) == service(ctx) }
        )

    /** SamFlix has been allowed to put the box to sleep. */
    fun allowed(ctx: Context): Boolean = adminActive(ctx) || serviceOn(ctx)

    /** Shows Android's screen for allowing it (explaining first where that's a list to find SamFlix in). */
    fun askToAllow(activity: Activity) {
        // Android 9 and later: the Accessibility route, which every TV box has. (The device admin
        // screen is often a stub on TV boxes that opens nothing, so it's only for older ones.)
        if (Build.VERSION.SDK_INT < 28 && adminScreen(activity)) {
            try {
                activity.startActivity(adminIntent(activity))
                return
            } catch (e: Exception) {
                Log.w("SamFlix", "Device admin screen wouldn't open: $e")
            }
        }
        if (Build.VERSION.SDK_INT < 28) {
            AlertDialog.Builder(activity).setTitle("Not available on this TV box")
                .setMessage("This TV box doesn't let apps turn it off. SamFlix will still stop playing, and the box sleeps on its own timer.")
                .setPositiveButton("OK", null).show()
            return
        }
        AlertDialog.Builder(activity).setTitle("Let SamFlix turn the TV off")
            .setMessage(
                "Android's settings open next. In Accessibility (on some TVs under Device Preferences), choose SamFlix, " +
                    "turn it on and say OK.\n\n" +
                    "Android warns that this gives SamFlix control of the device. SamFlix only uses it to put the box to " +
                    "sleep when no one answers \"Are you still watching?\". It doesn't read the screen or what you press.",
            )
            .setPositiveButton("Open settings") { _, _ ->
                for (intent in accessibilityIntents(activity)) {
                    try {
                        activity.startActivity(intent)
                        Log.i("SamFlix", "TV power: asking to allow it in ${intent.component?.flattenToShortString() ?: intent.action}")
                        return@setPositiveButton
                    } catch (e: Exception) {
                        Log.i("SamFlix", "TV power: ${intent.component?.flattenToShortString() ?: intent.action} isn't here ($e)")
                    }
                }
            }
            .setNegativeButton("Not now", null)
            .show()
            // Start on "Open settings", not "Not now".
            .getButton(android.content.DialogInterface.BUTTON_POSITIVE)?.requestFocus()
    }

    /** Gives the device admin permission back (the setting turned off), so SamFlix uninstalls like any app. */
    fun giveBack(ctx: Context) {
        try {
            if (adminActive(ctx)) dpm(ctx)?.removeActiveAdmin(admin(ctx))
        } catch (e: Exception) {
            Log.w("SamFlix", "Couldn't give back the TV power permission: $e")
        }
    }

    /** Puts the box to sleep (the TV follows over HDMI-CEC). False if not allowed or it failed. */
    fun sleepNow(ctx: Context): Boolean {
        try {
            if (adminActive(ctx)) {
                dpm(ctx)?.lockNow()
                return true
            }
            val s = TvPowerService.instance
            if (Build.VERSION.SDK_INT >= 28 && s != null) {
                val done = s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
                Log.i("SamFlix", "TV power: lock screen through the accessibility service: $done")
                return done
            }
            Log.i("SamFlix", "TV power: no permission (device admin ${adminActive(ctx)}, accessibility setting ${serviceOn(ctx)}, service running ${s != null})")
        } catch (e: Exception) {
            Log.w("SamFlix", "Couldn't put the device to sleep: $e")
        }
        return false
    }
}
