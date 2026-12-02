package tv.plexflix.app.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.text.ssa.SsaParser
import androidx.media3.extractor.text.subrip.SubripParser
import androidx.media3.extractor.text.webvtt.WebvttParser

/**
 * A whole subtitle file, held by the app and drawn over the picture at the player's
 * position. Independent of the stream: it can be loaded, swapped or turned off while
 * playing without restarting anything, and it's drawn with the app's subtitle style.
 */
@OptIn(UnstableApi::class)
class SubtitleOverlay {
    @Volatile private var events: List<CuesWithTiming> = emptyList()
    private var shown: List<Cue>? = null

    /** The subtitle stream loaded (its Plex id), or null. */
    @Volatile var streamId: String? = null
        private set

    val active: Boolean get() = streamId != null

    /** Parses SRT, WebVTT or SSA/ASS [text]. Returns false if nothing could be read. */
    fun load(id: String, text: String): Boolean {
        val t = text.trimStart('\uFEFF', ' ', '\r', '\n', '\t')
        val parser: SubtitleParser = when {
            t.startsWith("WEBVTT") -> WebvttParser()
            t.startsWith("[Script Info]", ignoreCase = true) || t.contains("\n[Events]") -> SsaParser()
            else -> SubripParser()
        }
        val out = ArrayList<CuesWithTiming>()
        try {
            parser.parse(text.toByteArray(Charsets.UTF_8), SubtitleParser.OutputOptions.allCues()) { out.add(it) }
        } catch (e: Exception) {
            return false
        }
        if (out.none { it.cues.isNotEmpty() }) return false
        events = out.filter { it.cues.isNotEmpty() }.sortedBy { it.startTimeUs }
        streamId = id
        shown = null
        return true
    }

    /** Redraw at the next [update] (the view was cleared). */
    fun invalidate() {
        shown = null
    }

    fun clear() {
        events = emptyList()
        streamId = null
        shown = null
    }

    /**
     * The cues for [positionMs], or null when they're the same as last time (nothing to
     * redraw).
     */
    fun update(positionMs: Long): List<Cue>? {
        val us = positionMs * 1000
        val now = ArrayList<Cue>()
        for (e in events) {
            if (e.startTimeUs > us) break
            val end = if (e.durationUs == C.TIME_UNSET) Long.MAX_VALUE else e.startTimeUs + e.durationUs
            if (us < end) now.addAll(e.cues)
        }
        if (now == shown) return null
        shown = now
        return now
    }
}
