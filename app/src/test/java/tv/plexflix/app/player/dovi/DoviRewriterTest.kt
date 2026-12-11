package tv.plexflix.app.player.dovi

import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.TrackOutput
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/** NAL splitting and rebuilding, and the sample-size bookkeeping, with a stand-in for libdovi. */
class DoviRewriterTest {

    /** Turns an RPU into 7C 01 AA <its length>, or fails when told to. */
    private class FakeConverter(var fail: Boolean = false) : RpuConverter {
        override val output = ByteArray(16)
        override val lastElType = "FEL"
        override val lastProfile = 7
        var calls = 0
        override fun convert(src: ByteArray, off: Int, len: Int): Int {
            calls++
            if (fail) return -1
            check(src[off] == 0x7C.toByte() && src[off + 1] == 0x01.toByte()) { "not an RPU NAL" }
            output[0] = 0x7C; output[1] = 0x01; output[2] = 0xAA.toByte(); output[3] = len.toByte()
            return 4
        }
    }

    private fun nal(type: Int, vararg body: Int) = byteArrayOf((type shl 1).toByte(), 0x01) + body.map { it.toByte() }.toByteArray()
    private val sc4 = byteArrayOf(0, 0, 0, 1)
    private val sc3 = byteArrayOf(0, 0, 1)
    private val aud = nal(35, 0x50)
    private val slice = nal(1, 0x11, 0x22, 0x00, 0x00, 0x03, 0x01, 0x33) // with an emulation prevention byte
    private val el = nal(63, 0x44, 0x55)
    private val rpu = byteArrayOf(0x7C, 0x01, 0x19, 0x08, 0x09, 0x00, 0x00, 0x03, 0x01, 0x77, 0x80.toByte())

    private fun rewrite(sample: ByteArray, conv: RpuConverter = FakeConverter()): Pair<ByteArray, DoviSampleRewriter> {
        val r = DoviSampleRewriter(conv)
        val out = ByteBuf(8)
        r.rewrite(sample, 0, sample.size, out)
        return out.data.copyOf(out.size) to r
    }

    @Test fun annexB_dropsEnhancementLayer_convertsRpu_copiesTheRest() {
        val sample = sc4 + aud + sc4 + slice + sc3 + el + sc3 + el + sc4 + rpu + sc3 + slice
        val (out, r) = rewrite(sample)
        val converted = byteArrayOf(0x7C, 0x01, 0xAA.toByte(), rpu.size.toByte())
        assertArrayEquals(sc4 + aud + sc4 + slice + sc4 + converted + sc3 + slice, out)
        assertEquals(1L, r.rpus)
        assertEquals(2L, r.droppedEl)
        assertEquals("FEL", r.elType)
    }

    @Test fun annexB_trailingZerosAfterRpuAreNotPartOfIt() {
        val sample = sc4 + slice + sc4 + rpu + byteArrayOf(0, 0) + sc4 + slice
        val (out, _) = rewrite(sample)
        assertArrayEquals(sc4 + slice + sc4 + byteArrayOf(0x7C, 0x01, 0xAA.toByte(), rpu.size.toByte()) + sc4 + slice, out)
    }

    @Test fun annexB_noDolbyVisionNals_unchanged() {
        val sample = sc4 + aud + sc4 + slice + sc3 + slice
        assertArrayEquals(sample, rewrite(sample).first)
    }

    @Test fun lengthPrefixed_handledToo() {
        fun lp(n: ByteArray) = byteArrayOf(0, 0, 0, n.size.toByte()) + n
        val sample = lp(aud) + lp(slice) + lp(el) + lp(rpu) + lp(slice)
        val (out, r) = rewrite(sample)
        assertArrayEquals(lp(aud) + lp(slice) + lp(byteArrayOf(0x7C, 0x01, 0xAA.toByte(), rpu.size.toByte())) + lp(slice), out)
        assertEquals(1L, r.droppedEl)
    }

    @Test fun failedRpu_isDropped_andCounted_untilFailing() {
        val conv = FakeConverter(fail = true)
        val r = DoviSampleRewriter(conv)
        val sample = sc4 + slice + sc4 + rpu
        val out = ByteBuf(8)
        r.rewrite(sample, 0, sample.size, out)
        assertArrayEquals(sc4 + slice, out.data.copyOf(out.size))
        assertEquals(1L, r.failedRpus)
        assertFalse(r.failing)
        repeat(9) { out.size = 0; r.rewrite(sample, 0, sample.size, out) }
        assertTrue(r.failing)
    }

    @Test fun codecs() {
        assertEquals("dvhe.08.06", DoviSession.profile81Codecs("dvhe.07.06"))
        assertEquals("dvh1.08.09", DoviSession.profile81Codecs("dvh1.07.09"))
        assertTrue(DoviSession.isProfile7(Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs("dvhe.07.06").build()))
        assertFalse(DoviSession.isProfile7(Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs("dvhe.08.06").build()))
        assertFalse(DoviSession.isProfile7(Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).setCodecs("hvc1.2.4.L153").build()))
    }

    // ---- The track output: pieces in, whole rewritten samples out, sizes and offsets right

    private class Capture : TrackOutput {
        var format: Format? = null
        val bytes = ByteArrayOutputStream()
        val samples = ArrayList<Pair<Long, Int>>() // time, size
        override fun format(format: Format) { this.format = format }
        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
            val b = ByteArray(length); val n = input.read(b, 0, length); bytes.write(b, 0, n); return n
        }
        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
            val b = ByteArray(length); data.readBytes(b, 0, length); bytes.write(b)
        }
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            assertEquals("the output is always whole samples", 0, offset)
            samples += timeUs to size
        }
    }

    private fun p7Format() = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs("dvhe.07.06")
        .setInitializationData(listOf(byteArrayOf(1, 2, 3))).setWidth(3840).setHeight(2160).build()

    /** Feeds [b] the way Matroska does: a start code, then the NAL unit, in separate calls. */
    private fun feedInPieces(t: TrackOutput, b: ByteArray) {
        var i = 0
        while (i < b.size) {
            val n = minOf(5, b.size - i)
            t.sampleData(ParsableByteArray(b.copyOfRange(i, i + n)), n)
            i += n
        }
    }

    @Test fun trackOutput_rewritesWholeSamples_withNewSizes() {
        val cap = Capture()
        val t = DoviTrackOutput(cap, DoviSession(wanted = true, newConverter = { FakeConverter() }))
        t.format(p7Format())
        assertEquals("dvhe.08.06", cap.format?.codecs)
        assertEquals(MimeTypes.VIDEO_DOLBY_VISION, cap.format?.sampleMimeType)
        assertArrayEquals(byteArrayOf(1, 2, 3), cap.format?.initializationData?.get(0))
        assertEquals(3840, cap.format?.width)
        val a = sc4 + slice + sc4 + el + sc4 + rpu
        val b = sc4 + slice + sc4 + rpu
        feedInPieces(t, a)
        t.sampleMetadata(0, 1, a.size, 0, null)
        // The next sample arrives partly before the current one is committed (offset).
        feedInPieces(t, b)
        t.sampleMetadata(40_000, 0, b.size, 0, null)
        val conv = byteArrayOf(0x7C, 0x01, 0xAA.toByte(), rpu.size.toByte())
        val wantA = sc4 + slice + sc4 + conv
        val wantB = sc4 + slice + sc4 + conv
        assertArrayEquals(wantA + wantB, cap.bytes.toByteArray())
        assertEquals(listOf(0L to wantA.size, 40_000L to wantB.size), cap.samples)
    }

    @Test fun trackOutput_offset_keepsTheNextSamplesBytes() {
        val cap = Capture()
        val t = DoviTrackOutput(cap, DoviSession(wanted = true, newConverter = { FakeConverter() }))
        t.format(p7Format())
        val a = sc4 + slice + sc4 + rpu
        val b = sc4 + slice + sc4 + el + sc4 + rpu
        val early = 6 // bytes of b written before a's metadata
        t.sampleData(ParsableByteArray(a + b.copyOfRange(0, early)), a.size + early)
        t.sampleMetadata(0, 1, a.size, early, null)
        t.sampleData(ParsableByteArray(b.copyOfRange(early, b.size)), b.size - early)
        t.sampleMetadata(1, 0, b.size, 0, null)
        val conv = byteArrayOf(0x7C, 0x01, 0xAA.toByte(), rpu.size.toByte())
        assertArrayEquals(sc4 + slice + sc4 + conv + sc4 + slice + sc4 + conv, cap.bytes.toByteArray())
        assertEquals(2, cap.samples.size)
    }

    @Test fun trackOutput_dataReaderPath_andSeekReset() {
        val cap = Capture()
        val t = DoviTrackOutput(cap, DoviSession(wanted = true, newConverter = { FakeConverter() }))
        t.format(p7Format())
        val a = sc4 + slice + sc4 + rpu
        val reader = object : DataReader {
            var pos = 0
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                val n = minOf(length, 3, a.size - pos); System.arraycopy(a, pos, buffer, offset, n); pos += n; return n
            }
        }
        // A part-read sample, then a seek: it's thrown away.
        t.sampleData(reader, 3, false, TrackOutput.SAMPLE_DATA_PART_MAIN)
        t.reset()
        reader.pos = 0
        var got = 0
        while (got < a.size) got += t.sampleData(reader, a.size - got, false, TrackOutput.SAMPLE_DATA_PART_MAIN)
        t.sampleMetadata(0, 1, a.size, 0, null)
        assertArrayEquals(sc4 + slice + sc4 + byteArrayOf(0x7C, 0x01, 0xAA.toByte(), rpu.size.toByte()), cap.bytes.toByteArray())
    }

    @Test fun trackOutput_notWantedOrNotProfile7_passesStraightThrough() {
        for ((wanted, codecs) in listOf(false to "dvhe.07.06", true to "dvhe.08.06")) {
            val cap = Capture()
            val t = DoviTrackOutput(cap, DoviSession(wanted = wanted, newConverter = { FakeConverter() }))
            t.format(p7Format().buildUpon().setCodecs(codecs).build())
            assertEquals(codecs, cap.format?.codecs)
            val a = sc4 + slice + sc4 + el + sc4 + rpu
            t.sampleData(ParsableByteArray(a), a.size)
            t.sampleMetadata(0, 1, a.size, 0, null)
            assertArrayEquals(a, cap.bytes.toByteArray())
        }
    }

    @Test fun session_failureReportedOnce() {
        var failures = 0
        val cap = Capture()
        val session = DoviSession(wanted = true, newConverter = { FakeConverter() }, forceFailure = true, onFailure = { failures++ })
        val t = DoviTrackOutput(cap, session)
        t.format(p7Format())
        val a = sc4 + slice + sc4 + rpu
        repeat(30) {
            t.sampleData(ParsableByteArray(a), a.size)
            t.sampleMetadata(it.toLong(), 0, a.size, 0, null)
        }
        assertEquals(1, failures)
    }

    @Test fun trackOutput_matroskaBlockAdditions_sizeVideoExtra() {
        val cap = Capture()
        val t = DoviTrackOutput(cap, DoviSession(wanted = true, newConverter = { FakeConverter() }))
        t.format(p7Format())
        val video = sc4 + slice + sc4 + el + sc4 + rpu
        val extra = byteArrayOf(9, 8, 7)
        val sample = byteArrayOf(0, 0, 0, video.size.toByte()) + video + extra
        feedInPieces(t, sample)
        t.sampleMetadata(0, androidx.media3.common.C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA or 1, sample.size, 0, null)
        val newVideo = sc4 + slice + sc4 + byteArrayOf(0x7C, 0x01, 0xAA.toByte(), rpu.size.toByte())
        val want = byteArrayOf(0, 0, 0, newVideo.size.toByte()) + newVideo + extra
        assertArrayEquals(want, cap.bytes.toByteArray())
        assertEquals(listOf(0L to want.size), cap.samples)
    }
}
