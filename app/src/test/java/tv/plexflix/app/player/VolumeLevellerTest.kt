package tv.plexflix.app.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

class VolumeLevellerTest {
    private val rate = 48_000

    /** Plays [seconds] of a 1 kHz stereo tone at [dbfs] through the leveller; returns the output's RMS (dBFS) over the last second and its peak. */
    private fun run(l: VolumeLeveller, dbfs: Double, seconds: Int): Pair<Double, Double> {
        val amp = Math.pow(10.0, dbfs / 20) * sqrt(2.0) // RMS of dbfs
        val chunk = 4800
        val buf = FloatArray(chunk * 2)
        var n = 0L
        var sumSq = 0.0
        var count = 0
        var peak = 0.0
        repeat(seconds * 10) { block ->
            for (f in 0 until chunk) {
                val v = (amp * sin(2 * PI * 1000 * n / rate)).toFloat()
                buf[2 * f] = v; buf[2 * f + 1] = v
                n++
            }
            l.process(buf, chunk)
            for (v in buf) peak = max(peak, abs(v.toDouble()))
            if (block >= seconds * 10 - 10) for (v in buf) { sumSq += v * v; count++ }
        }
        return 20 * log10(sqrt(sumSq / count)) to peak
    }

    private fun leveller(start: Double? = null) = VolumeLeveller().apply { configure(rate, 2); startTitle(start) }

    // A 1 kHz tone on one channel reads as its RMS level (BS.1770); two channels add 3 dB,
    // so -24 LUFS is about -27 dBFS RMS per channel.
    private val targetRms = VolumeLeveller.TARGET_LUFS - 3.0

    @Test fun quietTitleIsBroughtUp() {
        val (rms, _) = run(leveller(), -36.0, 90)
        assertEquals(targetRms, rms, 1.0)
    }

    @Test fun loudTitleIsBroughtDown() {
        val (rms, _) = run(leveller(), -14.0, 90)
        assertEquals(targetRms, rms, 1.0)
    }

    @Test fun boostIsLimited() {
        val l = leveller()
        val (rms, _) = run(l, -60.0, 60)
        assertEquals(-60.0 + VolumeLeveller.MAX_BOOST_DB, rms, 1.0)
    }

    @Test fun neverClips() {
        val l = leveller(start = -40.0) // remembered as quiet: starts boosted by 12 dB
        val (_, peak) = run(l, -3.0, 5)
        assertTrue("peak $peak", peak <= 1.0)
    }

    @Test fun silenceDoesNotRaiseTheGain() {
        val l = leveller()
        run(l, -24.0, 30)
        val before = l.gainDb
        run(l, -200.0, 30)
        assertEquals(before, l.gainDb, 0.5)
    }

    @Test fun rememberedLevelIsUsedAtOnce() {
        val l = leveller(start = -30.0)
        l.process(FloatArray(2), 1)
        assertEquals(6.0, l.gainDb, 0.01)
    }
}
