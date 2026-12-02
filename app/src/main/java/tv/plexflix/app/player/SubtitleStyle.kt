package tv.plexflix.app.player

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import androidx.core.content.res.ResourcesCompat
import androidx.media3.common.text.Cue
import tv.plexflix.app.R

/**
 * How subtitles look and where they sit, from the settings: text colour, font, position
 * (top, bottom, or automatic) and colour-blindness adjustments to the colours a subtitle
 * file uses (e.g. one colour per speaker).
 */
object SubtitleStyle {
    val COLOURS = listOf(
        "White" to 0xFFFFFFFF.toInt(),
        "Yellow" to 0xFFFFE14D.toInt(),
        "Cyan" to 0xFF5CE1FF.toInt(),
        "Green" to 0xFF7CF29A.toInt(),
        "Pink" to 0xFFFF9ECF.toInt(),
        "Light grey" to 0xFFCFCFCF.toInt(),
    )
    val FONTS = listOf("Standard", "OpenDyslexic")
    val POSITIONS = listOf("Automatic", "Bottom", "Top")
    val COLOUR_BLIND = listOf("Off", "Red-green", "Blue-yellow", "One colour only")
    val COLOUR_BLIND_HELP = listOf(
        "Colours used by the subtitle file (for different speakers, say) are shown as they are.",
        "For protanopia and deuteranopia: reds and greens in the subtitle file become orange and blue.",
        "For tritanopia: blues and greens in the subtitle file become coral and cyan, yellows white.",
        "Ignores the subtitle file's colours: everything in the subtitle colour, on a dark box.",
    )
    val POSITION_HELP = listOf(
        "Where the subtitle file puts them, moving up out of the way of the controls.",
        "Always along the bottom of the picture.",
        "Always along the top of the picture.",
    )

    fun colour(index: Int): Int = COLOURS[index.coerceIn(0, COLOURS.lastIndex)].second

    fun typeface(ctx: Context, font: Int): Typeface? = when (font) {
        1 -> try {
            ResourcesCompat.getFont(ctx, R.font.opendyslexic)
        } catch (e: Exception) {
            null
        }
        else -> null
    }

    /** [cues] as they should be shown: colours adjusted and moved to the chosen [position]. */
    fun adjust(cues: List<Cue>, position: Int, colourBlind: Int): List<Cue> {
        if (cues.isEmpty()) return cues
        val coloured = if (colourBlind == 0) cues else cues.map { recolour(it, colourBlind) }
        return place(coloured, position)
    }

    private fun recolour(cue: Cue, mode: Int): Cue {
        val text = cue.text as? Spanned ?: return cue
        val fg = text.getSpans(0, text.length, ForegroundColorSpan::class.java)
        val bg = if (mode == 3) text.getSpans(0, text.length, BackgroundColorSpan::class.java) else emptyArray()
        if (fg.isEmpty() && bg.isEmpty()) return cue
        val out = SpannableStringBuilder(text)
        for (span in fg) {
            val start = out.getSpanStart(span)
            val end = out.getSpanEnd(span)
            val flags = out.getSpanFlags(span)
            out.removeSpan(span)
            if (mode != 3) out.setSpan(ForegroundColorSpan(adapt(span.foregroundColor, mode)), start, end, flags)
        }
        for (span in bg) out.removeSpan(span)
        return cue.buildUpon().setText(out).build()
    }

    /** A colour from a subtitle file, moved to one that's told apart easily with [mode]. */
    fun adapt(colour: Int, mode: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(colour, hsv)
        val (hue, sat, value) = Triple(hsv[0], hsv[1], hsv[2])
        if (sat < 0.25f || value < 0.2f) return colour // white, greys, black
        val alpha = Color.alpha(colour)
        val mapped = when (mode) {
            // Red-green: reds/oranges to orange, yellows to a clean yellow, greens to sky
            // blue, blues to lavender (so they stay apart from the greens).
            1 -> when {
                hue < 40f || hue >= 330f -> 0xFFFFA640
                hue < 75f -> 0xFFF0E442
                hue < 170f -> 0xFF56B4E9
                hue < 260f -> 0xFFC9B6FF
                else -> 0xFFFF8FD0
            }
            // Blue-yellow: blues to coral, greens to cyan, yellows to white, violets to magenta.
            2 -> when {
                hue < 40f || hue >= 330f -> 0xFFFF5A5A
                hue < 90f -> 0xFFFFFFFF
                hue < 190f -> 0xFF5CE1FF
                hue < 270f -> 0xFFFF8A7A
                else -> 0xFFFF4FD8
            }
            else -> return colour
        }.toInt()
        return (mapped and 0x00FFFFFF) or (alpha shl 24)
    }

    /**
     * Moves cues to the top or bottom, stacking several so they don't overlap. Automatic
     * leaves them where the file put them.
     */
    private fun place(cues: List<Cue>, position: Int): List<Cue> {
        if (position == 0) return cues
        val top = position == 2
        val out = ArrayList<Cue>(cues.size)
        var lines = 0
        val order = if (top) cues else cues.asReversed()
        for (cue in order) {
            val b = cue.buildUpon()
            if (cue.bitmap != null) {
                b.setLine(if (top) 0.04f else 0.96f, Cue.LINE_TYPE_FRACTION)
                    .setLineAnchor(if (top) Cue.ANCHOR_TYPE_START else Cue.ANCHOR_TYPE_END)
            } else {
                val count = (cue.text?.count { it == '\n' } ?: 0) + 1
                // Line numbers count from the top (0, 1, …) or from the bottom (-1, -2, …).
                b.setLine(if (top) lines.toFloat() else -(lines + 1).toFloat(), Cue.LINE_TYPE_NUMBER)
                    .setLineAnchor(Cue.ANCHOR_TYPE_START)
                lines += count
            }
            out += b.build()
        }
        return if (top) out else out.asReversed()
    }
}
