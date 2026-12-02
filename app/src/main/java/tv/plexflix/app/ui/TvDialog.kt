package tv.plexflix.app.ui

import android.app.AlertDialog
import android.content.DialogInterface

/**
 * Shows the dialog with the remote's selection on [focus]: the main action unless said
 * otherwise, and the safe choice for anything that erases. Google TV does this itself;
 * Android 9, and Fire OS 7 built on it, select the first button in the row instead, which
 * in these dialogs was "Skip this one" or "Stop", so pressing OK did the opposite of what
 * most people want. Falls back to whichever button the dialog has.
 */
fun AlertDialog.Builder.showTv(focus: Int = DialogInterface.BUTTON_POSITIVE): AlertDialog = create().showTv(focus)

fun AlertDialog.showTv(focus: Int = DialogInterface.BUTTON_POSITIVE): AlertDialog {
    setOnShowListener {
        val order = listOf(focus, DialogInterface.BUTTON_POSITIVE, DialogInterface.BUTTON_NEGATIVE, DialogInterface.BUTTON_NEUTRAL)
        order.asSequence().mapNotNull { getButton(it) }.firstOrNull { it.visibility == android.view.View.VISIBLE }?.let { b ->
            b.isFocusable = true
            b.requestFocus()
        }
    }
    show()
    return this
}
