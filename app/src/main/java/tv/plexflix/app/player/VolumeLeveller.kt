package tv.plexflix.app.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.tan

/**
 * Evens out volume between titles: measures loudness the way broadcasters do (ITU BS.1770,
 * K-weighted, with quiet passages left out of the measure) and slowly brings it to [targetLufs].
 * It adjusts over about a minute, so a film's own loud and quiet scenes stay as they are; only
 * the overall level moves. A peak limiter keeps boosted sound from clipping.
 *
 * [startLufs] is where a title (or its show) was measured last time, so it starts at the right level.
 */
class VolumeLeveller(private val targetLufs: Double = TARGET_LUFS) {
    private var startLufs: Double? = null
    @Volatile private var pending = true
    @Volatile private var pendingStart: Double? = null
    /** Current measured loudness (LUFS), once there is one. */
    @Volatile var loudness: Double? = null
        private set
    /** Current gain in dB. */
    @Volatile var gainDb: Double = 0.0
        private set

    private var rate = 48_000
    private var channels = 2
    private val shelf = Biquad()
    private val highPass = Biquad()
    private var z = Array(0) { DoubleArray(4) }
    private var weights = DoubleArray(0)
    private var blockFrames = 4800
    private var blockAt = 0
    private var blockSum = 0.0
    private val recent = DoubleArray(4) // last four 100 ms blocks: a 400 ms window
    private var recentCount = 0
    private var energy = -1.0 // running loudness, as mean square
    private var measuredSeconds = 0.0
    private var gainFrom = 1.0
    private var gainTo = 1.0
    private var limit = 1.0
    private var release = 0.9999

    fun configure(sampleRate: Int, channelCount: Int) {
        rate = sampleRate
        channels = channelCount
        // K-weighting (BS.1770): a high shelf then a high-pass, worked out for this sample rate.
        run {
            val k = tan(Math.PI * 1681.974450955533 / rate)
            val q = 0.7071752369554196
            val vh = 10.0.pow(3.999843853973347 / 20)
            val vb = vh.pow(0.4996667741545416)
            val a0 = 1 + k / q + k * k
            shelf.set((vh + vb * k / q + k * k) / a0, 2 * (k * k - vh) / a0, (vh - vb * k / q + k * k) / a0, 2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0)
        }
        run {
            val k = tan(Math.PI * 38.13547087602444 / rate)
            val q = 0.5003270373238773
            val a0 = 1 + k / q + k * k
            highPass.set(1.0, -2.0, 1.0, 2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0)
        }
        z = Array(channels) { DoubleArray(4) }
        // Channel weights: LFE left out, surrounds count a little more (BS.1770).
        weights = DoubleArray(channels) { c ->
            when {
                channels >= 6 && c == 3 -> 0.0
                channels >= 6 && c >= 4 -> 1.41
                else -> 1.0
            }
        }
        blockFrames = max(1, rate / 10)
        release = 0.5.pow(1.0 / (0.15 * rate)) // limiter lets go over ~150 ms
        resetFilters()
    }

    /** A new title: start from [lufs], its loudness last time, or measure from scratch. */
    fun startTitle(lufs: Double?) {
        pendingStart = lufs
        loudness = lufs
        pending = true
    }

    /** After a seek: the measure so far is kept, only the filters start again. */
    fun resetFilters() {
        z.forEach { it.fill(0.0) }
        blockAt = 0
        blockSum = 0.0
        recentCount = 0
        gainFrom = gainTo
    }

    private fun begin() {
        pending = false
        startLufs = pendingStart
        resetFilters()
        measuredSeconds = 0.0
        limit = 1.0
        val start = startLufs
        energy = if (start != null) 10.0.pow((start + 0.691) / 10) else -1.0
        loudness = start
        gainDb = if (start != null) wantedDb(start) else 0.0
        gainFrom = dbToLinear(gainDb)
        gainTo = gainFrom
    }

    private fun wantedDb(lufs: Double) = (targetLufs - lufs).coerceIn(-MAX_CUT_DB, MAX_BOOST_DB)

    /** Levels [frames] interleaved frames in [data] in place, samples in -1..1. */
    fun process(data: FloatArray, frames: Int) {
        if (pending) begin()
        var i = 0
        for (f in 0 until frames) {
            // Measure.
            var sum = 0.0
            for (c in 0 until channels) {
                val w = weights[c]
                if (w == 0.0) continue
                val zc = z[c]
                val x = data[i + c].toDouble()
                val s = shelf.run(x, zc, 0)
                val y = highPass.run(s, zc, 2)
                sum += w * y * y
            }
            blockSum += sum
            // Apply: the gain glides across each block; the limiter catches peaks at once.
            val t = blockAt.toDouble() / blockFrames
            val g = gainFrom + (gainTo - gainFrom) * t
            var peak = 0.0
            for (c in 0 until channels) peak = max(peak, abs(data[i + c] * g))
            limit = if (peak * limit > CEILING) CEILING / peak else min(1.0, limit / release)
            val total = (g * limit).toFloat()
            for (c in 0 until channels) data[i + c] *= total
            i += channels
            if (++blockAt >= blockFrames) endBlock()
        }
    }

    private fun endBlock() {
        recent[recentCount % 4] = blockSum / blockFrames
        recentCount++
        blockAt = 0
        blockSum = 0.0
        gainFrom = gainTo
        if (recentCount < 4) return
        val window = recent.average()
        val lufs = -0.691 + 10 * log10(window.coerceAtLeast(1e-12))
        // Silence and passages much quieter than the running level don't count.
        val current = if (energy > 0) -0.691 + 10 * log10(energy) else null
        if (lufs > ABSOLUTE_GATE && (current == null || lufs > current - RELATIVE_GATE)) {
            measuredSeconds += 0.1
            // Quick to settle at the start of a title not measured before; slow after that.
            val tau = when {
                startLufs == null && measuredSeconds < 10 -> 2.0
                measuredSeconds < 30 -> 10.0
                else -> 60.0
            }
            energy = if (energy <= 0) window else energy + (window - energy) * (0.1 / tau)
            loudness = -0.691 + 10 * log10(energy)
        }
        val measured = loudness ?: return
        // The gain moves slowly (faster while first settling), so changes aren't heard.
        val step = if (startLufs == null && measuredSeconds < 10) 0.4 else 0.05 // dB per 100 ms
        val wanted = wantedDb(measured)
        gainDb += (wanted - gainDb).coerceIn(-step, step)
        gainTo = dbToLinear(gainDb)
    }

    private class Biquad {
        var b0 = 1.0; var b1 = 0.0; var b2 = 0.0; var a1 = 0.0; var a2 = 0.0
        fun set(b0: Double, b1: Double, b2: Double, a1: Double, a2: Double) {
            this.b0 = b0; this.b1 = b1; this.b2 = b2; this.a1 = a1; this.a2 = a2
        }
        /** Direct form II transposed; state in s[at], s[at + 1]. */
        fun run(x: Double, s: DoubleArray, at: Int): Double {
            val y = b0 * x + s[at]
            s[at] = b1 * x - a1 * y + s[at + 1]
            s[at + 1] = b2 * x - a2 * y
            return y
        }
    }

    companion object {
        /** Level everything is brought to: about where streaming services put films and TV. */
        const val TARGET_LUFS = -24.0
        const val MAX_BOOST_DB = 12.0
        const val MAX_CUT_DB = 15.0
        const val ABSOLUTE_GATE = -70.0
        const val RELATIVE_GATE = 10.0
        const val CEILING = 0.97
        fun dbToLinear(db: Double) = 10.0.pow(db / 20)
    }
}

/** [VolumeLeveller] in Media3's audio chain. Sound sent untouched (passthrough) isn't touched. */
class VolumeLevellerProcessor(val leveller: VolumeLeveller, @Volatile var enabled: Boolean) : BaseAudioProcessor() {
    private var buffer = FloatArray(0)

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (!enabled || inputAudioFormat.channelCount <= 0 ||
            (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT)
        ) return AudioProcessor.AudioFormat.NOT_SET
        leveller.configure(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val float = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        val bytesPerSample = if (float) 4 else 2
        val samples = inputBuffer.remaining() / bytesPerSample
        if (buffer.size < samples) buffer = FloatArray(samples)
        val input = inputBuffer.order(ByteOrder.nativeOrder())
        val start = input.position()
        for (n in 0 until samples) {
            buffer[n] = if (float) input.getFloat(start + n * 4) else input.getShort(start + n * 2) / 32768f
        }
        input.position(start + samples * bytesPerSample)
        leveller.process(buffer, samples / inputAudioFormat.channelCount)
        val out = replaceOutputBuffer(samples * bytesPerSample)
        for (n in 0 until samples) {
            if (float) out.putFloat(buffer[n])
            else out.putShort((buffer[n] * 32768f).coerceIn(-32768f, 32767f).toInt().toShort())
        }
        out.flip()
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        leveller.resetFilters()
    }
}
