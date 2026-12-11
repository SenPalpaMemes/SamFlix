package tv.plexflix.app.player.dovi

import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.SubtitleParser
import java.io.EOFException

/**
 * One playback's Dolby Vision Profile 7 → 8.1 conversion. [wanted]: convert this time (Profile 7
 * file, Dolby Vision TV, the converted option picked). Callbacks come on the loading thread.
 */
@OptIn(UnstableApi::class)
class DoviSession(
    val wanted: Boolean,
    private val newConverter: () -> RpuConverter,
    /** Testing: every RPU fails, to show the fallback to HDR10. */
    val forceFailure: Boolean = false,
    /** Log how long conversion takes per frame. */
    val logTiming: Boolean = false,
    val onElType: (String) -> Unit = {},
    val onFailure: (String) -> Unit = {},
) {
    /** A Profile 7 track has been seen and is being converted. */
    @Volatile var converting = false
        internal set
    @Volatile private var failed = false

    internal fun converter(): RpuConverter = if (!forceFailure) newConverter() else object : RpuConverter {
        override fun convert(src: ByteArray, off: Int, len: Int) = -1
        override val output = ByteArray(0)
        override val lastElType = ""
        override val lastProfile = 0
    }

    internal fun reportFailure(why: String) {
        if (failed) return
        failed = true
        onFailure(why)
    }

    companion object {
        /** A Dolby Vision Profile 7 track ("dvhe.07.06", "dvh1.07.06"). */
        fun isProfile7(f: Format): Boolean =
            f.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION && f.codecs?.let { it.startsWith("dvhe.07") || it.startsWith("dvh1.07") } == true

        /** "dvhe.07.06" → "dvhe.08.06": the same level, now Profile 8. */
        fun profile81Codecs(codecs: String): String {
            val parts = codecs.split('.')
            return if (parts.size >= 3) "${parts[0]}.08.${parts[2]}" else "dvhe.08.06"
        }
    }
}

/**
 * The video track's output while converting: collects each sample (Matroska hands it over in
 * several pieces), rewrites it ([DoviSampleRewriter]) and passes it on with its new size.
 * Anything that isn't a Profile 7 track goes straight through.
 */
@OptIn(UnstableApi::class)
class DoviTrackOutput(private val delegate: TrackOutput, private val session: DoviSession) : TrackOutput {
    private var converting = false
    private val pending = ByteBuf()
    private val out = ByteBuf()
    private val scratch = ParsableByteArray()
    private val rewriter = DoviSampleRewriter(session.converter())
    private var nanos = 0L
    private var reportedEl = false

    override fun format(format: Format) {
        converting = session.wanted && DoviSession.isProfile7(format)
        if (!converting) return delegate.format(format)
        session.converting = true
        val codecs = DoviSession.profile81Codecs(format.codecs.orEmpty())
        Log.i("SamFlix", "Dolby Vision: converting ${format.codecs} to $codecs on the device")
        delegate.format(format.buildUpon().setCodecs(codecs).build())
    }

    override fun durationUs(durationUs: Long) = delegate.durationUs(durationUs)

    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
        if (!converting) return delegate.sampleData(input, length, allowEndOfInput, sampleDataPart)
        pending.ensure(length)
        val n = input.read(pending.data, pending.size, length)
        if (n == C.RESULT_END_OF_INPUT) {
            if (allowEndOfInput) return C.RESULT_END_OF_INPUT
            throw EOFException()
        }
        pending.size += n
        return n
    }

    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
        if (!converting) return delegate.sampleData(data, length, sampleDataPart)
        pending.ensure(length)
        data.readBytes(pending.data, pending.size, length)
        pending.size += length
    }

    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
        if (!converting) return delegate.sampleMetadata(timeUs, flags, size, offset, cryptoData)
        // This sample is the [size] bytes before the last [offset] (which belong to the next one).
        val start = pending.size - offset - size
        if (start < 0) { // shouldn't happen: pass on what there is
            pending.size = 0
            return
        }
        out.size = 0
        val t = if (session.logTiming) System.nanoTime() else 0L
        val mainSize = if (size >= 4) pending.getInt(start) else -1
        when {
            cryptoData != null -> out.append(pending.data, start, size) // encrypted: untouched
            // Matroska with block additions (as mkvmerge writes Dolby Vision files): the sample
            // is its size (4 bytes), the video, then any extra data. The video is rewritten.
            (flags and C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA) != 0 ->
                if (mainSize < 0 || 4 + mainSize > size) {
                    out.append(pending.data, start, size)
                } else {
                    out.appendInt(0)
                    rewriter.rewrite(pending.data, start + 4, mainSize, out)
                    out.putInt(0, out.size - 4)
                    out.append(pending.data, start + 4 + mainSize, size - 4 - mainSize)
                }
            else -> rewriter.rewrite(pending.data, start, size, out)
        }
        scratch.reset(out.data, out.size)
        delegate.sampleData(scratch, out.size, TrackOutput.SAMPLE_DATA_PART_MAIN)
        delegate.sampleMetadata(timeUs, flags, out.size, 0, cryptoData)
        pending.dropFirst(start + size)
        if (session.logTiming) {
            nanos += System.nanoTime() - t
            if (rewriter.samples > 0 && (rewriter.samples == 24L || rewriter.samples % 240 == 0L)) {
                Log.i("SamFlix", "Dolby Vision conversion: ${rewriter.samples} frames, ${nanos / 1000 / rewriter.samples} µs a frame on average, " +
                    "${rewriter.rpus} RPUs (${rewriter.failedRpus} failed), ${rewriter.droppedEl} enhancement-layer NAL units dropped")
            }
        }
        if (!reportedEl && rewriter.elType.isNotEmpty()) {
            reportedEl = true
            Log.i("SamFlix", "Dolby Vision: the first RPU says ${rewriter.elType}; converting to Profile 8.1")
            session.onElType(rewriter.elType)
        }
        if (rewriter.failing) session.reportFailure("${rewriter.failedRpus} of ${rewriter.rpus} RPUs wouldn't convert")
    }

    /** After a seek: a part-read sample is thrown away. */
    fun reset() {
        pending.size = 0
    }
}

/** Wraps the extractor's output so the Dolby Vision video track goes through [DoviTrackOutput]. */
@OptIn(UnstableApi::class)
private class DoviExtractorOutput(private val delegate: ExtractorOutput, private val session: DoviSession) : ExtractorOutput {
    val outputs = ArrayList<DoviTrackOutput>()
    private val videoIds = LinkedHashSet<Int>()

    override fun track(id: Int, type: Int): TrackOutput {
        if (type != C.TRACK_TYPE_VIDEO || !session.wanted) return delegate.track(id, type)
        videoIds += id
        // A remux with the enhancement layer as a second video track: that track is left out
        // (registering it would leave the player waiting for a format that never matters).
        if (videoIds.indexOf(id) > 0) {
            Log.i("SamFlix", "Dolby Vision: ignoring extra video track $id (enhancement layer)")
            return DiscardingTrackOutput()
        }
        return outputs.firstOrNull() ?: DoviTrackOutput(delegate.track(id, type), session).also { outputs += it }
    }

    override fun endTracks() = delegate.endTracks()
    override fun seekMap(seekMap: SeekMap) = delegate.seekMap(seekMap)
}

@OptIn(UnstableApi::class)
private class DoviExtractor(private val inner: Extractor, private val session: DoviSession) : Extractor by inner {
    private var output: DoviExtractorOutput? = null

    override fun init(output: ExtractorOutput) {
        val wrapped = DoviExtractorOutput(output, session)
        this.output = wrapped
        inner.init(wrapped)
    }

    override fun seek(position: Long, timeUs: Long) {
        output?.outputs?.forEach { it.reset() }
        inner.seek(position, timeUs)
    }
}

/**
 * Media3's usual extractors, with Matroska's wrapped for the Dolby Vision Profile 7
 * conversion when [session] wants it (otherwise exactly the standard ones).
 */
@OptIn(UnstableApi::class)
class DoviExtractorsFactory(private val session: DoviSession) : ExtractorsFactory {
    private var inner: ExtractorsFactory = DefaultExtractorsFactory()

    override fun createExtractors(): Array<Extractor> = wrap(inner.createExtractors())

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        wrap(inner.createExtractors(uri, responseHeaders))

    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): ExtractorsFactory {
        inner = inner.setSubtitleParserFactory(subtitleParserFactory)
        return this
    }

    @Deprecated("Deprecated in Media3")
    @Suppress("DEPRECATION")
    override fun experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled: Boolean): ExtractorsFactory {
        inner = inner.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled)
        return this
    }

    override fun experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies: Int): ExtractorsFactory {
        inner = inner.experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies)
        return this
    }

    private fun wrap(extractors: Array<Extractor>): Array<Extractor> =
        if (!session.wanted) extractors
        else Array(extractors.size) { i ->
            val e = extractors[i]
            if (e.underlyingImplementation is MatroskaExtractor) DoviExtractor(e, session) else e
        }
}
