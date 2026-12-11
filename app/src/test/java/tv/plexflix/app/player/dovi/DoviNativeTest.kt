package tv.plexflix.app.player.dovi

import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.TrackOutput
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * The real converter (libdovi through SamFlix's JNI bridge, built for this computer) on real
 * Profile 7 FEL and MEL streams, checked against dovi_tool. Run by the "Dolby Vision
 * conversion check" job, which sets:
 *   SAMFLIX_DOVI_LIB   the host build of native/dovi (libsamflix_dovi.so)
 *   SAMFLIX_P7_CLIPS   a folder with p7_fel.hevc and p7_mel.hevc (tools/make_p7_clips.sh)
 *   DOVI_TOOL          dovi_tool, the same libdovi version
 * Skipped when they're not set (ordinary builds).
 */
class DoviNativeTest {
    private val lib = System.getenv("SAMFLIX_DOVI_LIB")
    private val clips = System.getenv("SAMFLIX_P7_CLIPS")
    private val doviTool = System.getenv("DOVI_TOOL")

    /** FEL in the layout Matroska gives files with block additions (as mkvmerge writes Dolby Vision): size, video, extra. */
    @Test fun fel() = check("fel", "FEL", blockAdditions = true)

    @Test fun mel() = check("mel", "MEL", blockAdditions = false)

    /** Access units: each starts at an access unit delimiter (NAL type 35). */
    private fun accessUnits(b: ByteArray): List<ByteArray> {
        val starts = ArrayList<Int>()
        var i = 0
        while (i + 4 < b.size) {
            if (b[i].toInt() == 0 && b[i + 1].toInt() == 0 && b[i + 2].toInt() == 1) {
                val begin = if (i > 0 && b[i - 1].toInt() == 0) i - 1 else i
                if ((b[i + 3].toInt() ushr 1) and 0x3F == 35) starts += begin
                i += 3
            } else i++
        }
        return starts.mapIndexed { n, s -> b.copyOfRange(s, if (n + 1 < starts.size) starts[n + 1] else b.size) }
    }

    private fun nalTypes(b: ByteArray): List<Int> {
        val out = ArrayList<Int>()
        var i = 0
        while (i + 3 < b.size) {
            if (b[i].toInt() == 0 && b[i + 1].toInt() == 0 && b[i + 2].toInt() == 1) { out += (b[i + 3].toInt() ushr 1) and 0x3F; i += 3 } else i++
        }
        return out
    }

    private fun check(kind: String, elType: String, blockAdditions: Boolean) {
        assumeTrue("native library and clips not provided", lib != null && clips != null)
        System.load(File(lib!!).absolutePath)
        val src = File(clips, "p7_$kind.hevc")
        val units = accessUnits(src.readBytes())
        assertTrue("clip has frames", units.size > 10)

        var seenEl = ""
        val out = ByteArrayOutputStream()
        var samples = 0
        val capture = object : TrackOutput {
            var format: Format? = null
            override fun format(format: Format) { this.format = format }
            override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int = error("unused")
            override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
                val b = ByteArray(length); data.readBytes(b, 0, length)
                if (!blockAdditions) out.write(b) else {
                    // Size (4 bytes) + video + extra: keep the video, check the size.
                    val n = ((b[0].toInt() and 0xFF) shl 24) or ((b[1].toInt() and 0xFF) shl 16) or ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
                    assertEquals("size field matches the rewritten video", length - 4, n)
                    out.write(b, 4, n)
                }
            }
            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) { samples++ }
        }
        val session = DoviSession(wanted = true, newConverter = { NativeRpuConverter() }, onElType = { seenEl = it })
        val t = DoviTrackOutput(capture, session)
        t.format(Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs("dvhe.07.06").build())
        assertEquals("dvhe.08.06", capture.format?.codecs)

        val started = System.nanoTime()
        units.forEachIndexed { n, frame ->
            val au = if (!blockAdditions) frame else byteArrayOf(
                (frame.size ushr 24).toByte(), (frame.size ushr 16).toByte(), (frame.size ushr 8).toByte(), frame.size.toByte(),
            ) + frame
            // In pieces, as the Matroska extractor hands them over.
            var i = 0
            while (i < au.size) {
                val len = minOf(4096, au.size - i)
                t.sampleData(ParsableByteArray(au.copyOfRange(i, i + len)), len)
                i += len
            }
            t.sampleMetadata(n * 41_666L, if (blockAdditions) androidx.media3.common.C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA else 0, au.size, 0, null)
        }
        val micros = (System.nanoTime() - started) / 1000 / units.size
        println("DOVI $kind: ${units.size} frames, $micros µs a frame (host)")

        val converted = out.toByteArray()
        val types = nalTypes(converted)
        assertEquals("frame count unchanged", units.size, samples)
        assertEquals("one access unit delimiter a frame", units.size, types.count { it == 35 })
        assertEquals("no enhancement layer left", 0, types.count { it == 63 })
        assertEquals("one RPU a frame", units.size, types.count { it == 62 })
        assertEquals(elType, seenEl)

        if (doviTool != null) {
            val dir = File(System.getProperty("java.io.tmpdir"), "dovi-$kind").apply { mkdirs() }
            val outFile = File(dir, "converted.hevc").apply { writeBytes(converted) }
            fun run(vararg args: String) {
                val p = ProcessBuilder(doviTool, *args).redirectErrorStream(true).start()
                val text = p.inputStream.bufferedReader().readText()
                assertEquals("dovi_tool ${args.joinToString(" ")}: $text", 0, p.waitFor())
            }
            run("-m", "2", "extract-rpu", src.absolutePath, "-o", File(dir, "reference.bin").absolutePath)
            run("extract-rpu", outFile.absolutePath, "-o", File(dir, "ours.bin").absolutePath)
            val ref = File(dir, "reference.bin").readBytes()
            val ours = File(dir, "ours.bin").readBytes()
            assertArrayEquals("every converted RPU matches dovi_tool -m 2, byte for byte", ref, ours)
            println("DOVI $kind: ${ref.size} bytes of RPUs identical to dovi_tool -m 2")
        }
    }
}
