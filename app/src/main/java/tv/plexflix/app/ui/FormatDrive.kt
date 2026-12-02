package tv.plexflix.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.DialogInterface
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tv.plexflix.app.App
import tv.plexflix.app.data.DiskFormatter
import tv.plexflix.app.data.UsbDrive
import tv.plexflix.app.data.formatSize
import java.io.File

/**
 * One-click set-up of a USB drive for the cache: erase it, make one exFAT partition,
 * and select it once Android has mounted it again.
 *
 * Android has no format call for ordinary apps, so the drive is formatted directly over
 * USB: the app takes the drive from Android (with the user's USB permission), writes a
 * new partition table and exFAT file system (DiskFormatter), and hands it back.
 */
object FormatDrive {
    private const val ACTION_PERMISSION = "tv.plexflix.app.USB_PERMISSION"

    fun start(activity: Activity, app: App, onDone: () -> Unit) {
        val usb = activity.getSystemService(Context.USB_SERVICE) as UsbManager
        val drives = UsbDrive.drives(usb)
        when {
            drives.isEmpty() -> message(activity, "No USB drive found", "Plug a USB drive into the TV, then try again.")
            drives.size == 1 -> checkExfat(activity, app, usb, drives[0], onDone)
            else -> AlertDialog.Builder(activity)
                .setTitle("Which drive?")
                .setItems(drives.map { label(it) }.toTypedArray()) { _, which -> checkExfat(activity, app, usb, drives[which], onDone) }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun label(d: UsbDevice): String =
        listOfNotNull(d.manufacturerName?.trim(), d.productName?.trim()).filter { it.isNotEmpty() }.distinct()
            .joinToString(" ").ifEmpty { "USB drive" }

    private fun checkExfat(activity: Activity, app: App, usb: UsbManager, d: UsbDevice, onDone: () -> Unit) {
        if (UsbDrive.exfatSupported()) return confirm(activity, app, usb, d, onDone)
        AlertDialog.Builder(activity)
            .setTitle("This TV may not read exFAT")
            .setMessage("This TV doesn't list exFAT among the drive formats it can read. If it can't, the drive won't show up " +
                "after formatting (it will still work on a computer).")
            .setPositiveButton("Format anyway") { _, _ -> confirm(activity, app, usb, d, onDone) }
            .setNegativeButton("Cancel", null)
            .showTv(DialogInterface.BUTTON_NEGATIVE)
    }

    private fun confirm(activity: Activity, app: App, usb: UsbManager, d: UsbDevice, onDone: () -> Unit) {
        AlertDialog.Builder(activity)
            .setTitle("Erase ${label(d)}?")
            .setMessage("Everything on this drive will be deleted. It will be set up as exFAT, named SAMFLIX, and used for downloads.")
            .setPositiveButton("Erase and format") { _, _ -> withPermission(activity, usb, d) { format(activity, app, usb, d, onDone) } }
            .setNegativeButton("Cancel", null)
            .showTv(DialogInterface.BUTTON_NEGATIVE)
    }

    private fun withPermission(activity: Activity, usb: UsbManager, d: UsbDevice, then: () -> Unit) {
        if (usb.hasPermission(d)) return then()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                runCatching { activity.unregisterReceiver(this) }
                if (i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) then()
                else message(activity, "Not formatted", "Access to the drive wasn't allowed.")
            }
        }
        val filter = IntentFilter(ACTION_PERMISSION)
        if (Build.VERSION.SDK_INT >= 33) activity.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else activity.registerReceiver(receiver, filter)
        // The system adds the result to this intent, so it must be mutable (Android 12+).
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(activity, 0, Intent(ACTION_PERMISSION).setPackage(activity.packageName), flags)
        usb.requestPermission(d, pi)
    }

    private fun format(activity: Activity, app: App, usb: UsbManager, d: UsbDevice, onDone: () -> Unit) {
        val progress = AlertDialog.Builder(activity)
            .setTitle("Formatting ${label(d)}")
            .setMessage("Taking over the drive…")
            .setCancelable(false)
            .show()
        val before = app.downloads.storageOptions().map { it.path }.toSet()
        app.scope.launch(Dispatchers.Main) {
            val result = withContext(Dispatchers.IO) {
                try {
                    UsbDrive.open(usb, d).use { drive ->
                        val size = formatSize(drive.sizeBytes)
                        Log.i("SamFlix", "Formatting ${drive.name}: ${drive.blockCount} blocks of ${drive.blockSize} bytes")
                        val r = DiskFormatter.format(drive, "SAMFLIX") { f ->
                            activity.runOnUiThread { progress.setMessage("${drive.name} · $size\n\nWriting exFAT… ${(f * 100).toInt()}%") }
                        }
                        Log.i("SamFlix", "Formatted: $r")
                        Result.success("${drive.name} · $size")
                    }
                } catch (e: Exception) {
                    Log.w("SamFlix", "Format failed", e)
                    Result.failure(e)
                }
            }
            result.onFailure {
                progress.dismiss()
                message(activity, "Format failed", it.message ?: "Something went wrong talking to the drive.")
                return@launch
            }
            // Android mounts the drive again by itself; wait for it, then use it for the cache.
            progress.setMessage("Formatted. Waiting for the TV to open the drive…")
            var found: String? = null
            for (i in 0 until 40) {
                delay(500)
                val now = app.downloads.storageOptions()
                found = now.firstOrNull { it.path !in before && File(it.path).canWrite() }?.path
                    ?: now.firstOrNull { it.label.contains("SAMFLIX", ignoreCase = true) }?.path
                if (found != null) break
            }
            progress.dismiss()
            if (found != null) {
                app.prefs.cacheVolume = found
                app.prefs.cacheEnabled = true
                File(found, "cache").mkdirs()
                val option = app.downloads.storageOptions().firstOrNull { it.path == found }
                message(activity, "Drive ready", "${result.getOrNull()} is formatted as exFAT and set as the download drive" +
                    (option?.let { " (${formatSize(it.freeBytes)} free)." } ?: "."))
            } else {
                message(activity, "Formatted", "The drive is formatted as exFAT, but the TV hasn't opened it yet. " +
                    "Unplug it and plug it back in, then choose it under Storage device.")
            }
            onDone()
        }
    }

    private fun message(activity: Activity, title: String, text: String) {
        AlertDialog.Builder(activity).setTitle(title).setMessage(text).setPositiveButton("OK", null).showTv()
    }
}
