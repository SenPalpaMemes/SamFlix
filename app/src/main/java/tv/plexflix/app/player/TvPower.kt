package tv.plexflix.app.player

import android.app.Activity
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Lets SamFlix put the TV box to sleep, which turns the TV off over HDMI-CEC (where the TV and
 * box have it on: Fire TV "HDMI CEC Device Control", Google TV "Turn off TV with device").
 * Android only lets an app do this as a device administrator with the "force lock" power and
 * nothing else; the viewer agrees to that once. Used after "Are you still watching?" gets no
 * answer.
 */
class TvPowerAdmin : DeviceAdminReceiver()

object TvPower {
    private fun admin(ctx: Context) = ComponentName(ctx, TvPowerAdmin::class.java)
    private fun dpm(ctx: Context) = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager

    /** This device lets apps put it to sleep at all (some TV boxes don't). */
    fun supported(ctx: Context): Boolean =
        ctx.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_DEVICE_ADMIN)

    /** Android has a screen for allowing it here (some TV boxes need a one-off command from a computer instead). */
    fun canAsk(ctx: Context): Boolean = supported(ctx) &&
        Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).resolveActivity(ctx.packageManager) != null

    /** SamFlix has been allowed to put the device to sleep. */
    fun allowed(ctx: Context): Boolean = try {
        dpm(ctx)?.isAdminActive(admin(ctx)) == true
    } catch (e: Exception) {
        false
    }

    /** Opens Android's own screen asking to allow it. False when this device has no such screen. */
    fun askToAllow(activity: Activity): Boolean {
        val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
            .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin(activity))
            .putExtra(
                DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                "This lets SamFlix turn the TV off when no one answers \"Are you still watching?\". It's the only thing it's used for.",
            )
        return try {
            activity.startActivity(intent)
            true
        } catch (e: Exception) {
            Log.w("SamFlix", "No screen to allow turning the TV off: $e")
            false
        }
    }

    /** Gives the permission back (the setting turned off), so SamFlix uninstalls like any app. */
    fun giveBack(ctx: Context) {
        try {
            if (allowed(ctx)) dpm(ctx)?.removeActiveAdmin(admin(ctx))
        } catch (e: Exception) {
            Log.w("SamFlix", "Couldn't give back the TV power permission: $e")
        }
    }

    /** Puts the device to sleep (the TV follows over HDMI-CEC). False if not allowed or it failed. */
    fun sleepNow(ctx: Context): Boolean {
        if (!allowed(ctx)) return false
        return try {
            dpm(ctx)?.lockNow()
            true
        } catch (e: Exception) {
            Log.w("SamFlix", "Couldn't put the device to sleep: $e")
            false
        }
    }
}
