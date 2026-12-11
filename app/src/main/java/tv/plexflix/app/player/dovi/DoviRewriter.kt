package tv.plexflix.app.player.dovi

/**
 * Converts one RPU (an HEVC NAL unit of type 62, from its 0x7C01 header, emulation
 * prevention bytes included) to Dolby Vision Profile 8.1. The seam between the rewriting
 * logic (pure Kotlin, unit-tested) and libdovi ([NativeRpuConverter]).
 */
interface RpuConverter {
    /** Converts src[off, off+len); returns the new NAL unit's length (in [output] from 0), or < 0 on failure. */
    fun convert(src: ByteArray, off: Int, len: Int): Int
    /** Where [convert] writes. May be replaced by a bigger array; read it after each call. */
    val output: ByteArray
    /** After a successful [convert]: the source's enhancement layer, "FEL" or "MEL" ("" if neither). */
    val lastElType: String
    /** After a successful [convert]: the source RPU's Dolby Vision profile. */
    val lastProfile: Int
}

/** A growable byte buffer, reused from sample to sample (no allocation once it's big enough). */
class ByteBuf(initial: Int = 1 shl 16) {
    var data = ByteArray(initial)
        private set
    var size = 0

    fun ensure(extra: Int) {
        if (size + extra > data.size) data = data.copyOf(maxOf(data.size * 2, size + extra))
    }

    fun append(src: ByteArray, off: Int, len: Int) {
        if (len <= 0) return
        ensure(len)
        System.arraycopy(src, off, data, size, len)
        size += len
    }

    fun appendInt(v: Int) {
        ensure(4)
        size += 4
        putInt(size - 4, v)
    }

    fun putInt(at: Int, v: Int) {
        data[at] = (v ushr 24).toByte(); data[at + 1] = (v ushr 16).toByte()
        data[at + 2] = (v ushr 8).toByte(); data[at + 3] = v.toByte()
    }

    fun getInt(at: Int): Int =
        ((data[at].toInt() and 0xFF) shl 24) or ((data[at + 1].toInt() and 0xFF) shl 16) or
            ((data[at + 2].toInt() and 0xFF) shl 8) or (data[at + 3].toInt() and 0xFF)

    /** Drops the first [n] bytes, keeping the rest at the start. */
    fun dropFirst(n: Int) {
        if (n <= 0) return
        System.arraycopy(data, n, data, 0, size - n)
        size -= n
    }
}

/**
 * Rewrites the HEVC samples of a Dolby Vision Profile 7 track as Profile 8.1: the enhancement
 * layer (NAL type 63) is dropped, each RPU (NAL type 62) is converted, and every other byte is
 * copied unchanged. Handles Annex-B samples (start codes, as Media3's Matroska and MP4
 * extractors write them) and 4-byte length-prefixed ones. An RPU that won't convert is
 * dropped from its frame, and counted.
 */
class DoviSampleRewriter(private val converter: RpuConverter) {
    var samples = 0L; private set
    var rpus = 0L; private set
    var failedRpus = 0L; private set
    var droppedEl = 0L; private set
    /** "FEL" or "MEL" from the first converted RPU ("" until then). */
    var elType = ""; private set
    /** Samples in neither form (passed through untouched). */
    var unknownSamples = 0L; private set

    /** Rewrites src[off, off+len) onto the end of [dst]. */
    fun rewrite(src: ByteArray, off: Int, len: Int, dst: ByteBuf) {
        samples++
        val end = off + len
        when {
            startCodeAt(src, off, end) -> rewriteAnnexB(src, off, end, dst)
            lengthPrefixed(src, off, end) -> rewriteLengthPrefixed(src, off, end, dst)
            else -> {
                unknownSamples++
                dst.append(src, off, len)
            }
        }
    }

    private fun startCodeAt(b: ByteArray, i: Int, end: Int): Boolean =
        (i + 3 <= end && b[i].toInt() == 0 && b[i + 1].toInt() == 0 && b[i + 2].toInt() == 1) ||
            (i + 4 <= end && b[i].toInt() == 0 && b[i + 1].toInt() == 0 && b[i + 2].toInt() == 0 && b[i + 3].toInt() == 1)

    /** Lengths that add up exactly to the sample, each NAL with a valid header. */
    private fun lengthPrefixed(b: ByteArray, off: Int, end: Int): Boolean {
        var i = off
        while (i + 4 <= end) {
            val n = readInt(b, i)
            if (n < 2 || i + 4 + n > end || (b[i + 4].toInt() and 0x80) != 0) return false
            i += 4 + n
        }
        return i == end && end > off
    }

    private fun readInt(b: ByteArray, i: Int): Int =
        ((b[i].toInt() and 0xFF) shl 24) or ((b[i + 1].toInt() and 0xFF) shl 16) or ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)

    private fun nalType(b: ByteArray, i: Int): Int = (b[i].toInt() ushr 1) and 0x3F

    /** Index of the next 00 00 01 at or after [from], or -1. */
    private fun findStartCode(b: ByteArray, from: Int, end: Int): Int {
        var i = from
        while (i + 2 < end) {
            val c = b[i + 2].toInt()
            when {
                c > 1 || c < 0 -> i += 3 // can't be part of a start code ending here
                c == 0 -> i++
                b[i].toInt() == 0 && b[i + 1].toInt() == 0 -> return i // c == 1
                else -> i += 3
            }
        }
        return -1
    }

    private fun rewriteAnnexB(src: ByteArray, off: Int, end: Int, dst: ByteBuf) {
        // Each NAL unit's region runs from its start code (3 or 4 bytes) to the next one.
        var code = findStartCode(src, off, end)
        if (code > off) dst.append(src, off, (if (src[code - 1].toInt() == 0) code - 1 else code) - off) // bytes before the first (none, normally)
        while (code >= 0) {
            val begin = if (code > off && src[code - 1].toInt() == 0) code - 1 else code
            val payload = code + 3
            val next = findStartCode(src, payload, end)
            val regionEnd = if (next < 0) end else if (src[next - 1].toInt() == 0 && next - 1 >= payload) next - 1 else next
            if (payload < regionEnd) {
                when (nalType(src, payload)) {
                    63 -> droppedEl++
                    62 -> {
                        var n = regionEnd
                        while (n > payload && src[n - 1].toInt() == 0) n-- // trailing zero bytes aren't part of the RPU
                        val out = convertRpu(src, payload, n - payload)
                        if (out > 0) {
                            dst.append(src, begin, payload - begin)
                            dst.append(converter.output, 0, out)
                        }
                    }
                    else -> dst.append(src, begin, regionEnd - begin)
                }
            } else {
                dst.append(src, begin, regionEnd - begin)
            }
            code = next
        }
    }

    private fun rewriteLengthPrefixed(src: ByteArray, off: Int, end: Int, dst: ByteBuf) {
        var i = off
        while (i + 4 <= end) {
            val n = readInt(src, i)
            val p = i + 4
            when (nalType(src, p)) {
                63 -> droppedEl++
                62 -> {
                    val out = convertRpu(src, p, n)
                    if (out > 0) {
                        dst.appendInt(out)
                        dst.append(converter.output, 0, out)
                    }
                }
                else -> dst.append(src, i, 4 + n)
            }
            i = p + n
        }
    }

    private fun convertRpu(src: ByteArray, off: Int, len: Int): Int {
        rpus++
        val n = try {
            converter.convert(src, off, len)
        } catch (e: Throwable) {
            -1
        }
        if (n <= 0) {
            failedRpus++
            return -1
        }
        if (elType.isEmpty()) elType = converter.lastElType
        return n
    }

    /** True once enough RPUs have failed that the picture can't be trusted. */
    val failing: Boolean
        get() = failedRpus >= 10 || (rpus >= 24 && failedRpus * 20 > rpus)
}
