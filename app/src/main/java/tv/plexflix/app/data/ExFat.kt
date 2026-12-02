package tv.plexflix.app.data

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.UUID
import java.util.zip.CRC32

/** A raw drive: fixed-size blocks, written by block address. */
interface BlockDevice {
    val blockSize: Int
    val blockCount: Long
    /** Writes [length] bytes (a whole number of blocks) of [data] from [offset], starting at block [lba]. */
    fun write(lba: Long, data: ByteArray, offset: Int = 0, length: Int = data.size)
    fun flush() {}
}

/**
 * Erases a drive and gives it one exFAT partition, the way a PC formats a USB drive:
 * an MBR partition table (GPT when the drive is too big for MBR), the partition
 * starting at 1 MiB, and exFAT inside with the usual cluster sizes. Follows Microsoft's
 * exFAT specification; checked with fsck.exfat in the unit tests.
 */
object DiskFormatter {

    data class Result(val partitionStart: Long, val partitionBlocks: Long, val gpt: Boolean, val clusterBytes: Int, val clusterCount: Long)

    private const val MIB = 1024L * 1024

    fun format(dev: BlockDevice, label: String = "SAMFLIX", progress: (Float) -> Unit = {}): Result {
        val bs = dev.blockSize
        require(bs in listOf(512, 1024, 2048, 4096)) { "Unsupported block size $bs" }
        val align = MIB / bs
        require(dev.blockCount > align * 8) { "The drive is too small." }
        val start = align
        val gpt = dev.blockCount - start > 0xFFFF_FFFFL
        val end = if (gpt) {
            val entryBlocks = GPT_ENTRIES_BYTES / bs
            val lastUsable = dev.blockCount - 2 - entryBlocks
            (lastUsable + 1) / align * align // aligned end (exclusive)
        } else {
            minOf(dev.blockCount, start + 0xFFFF_FFFFL) / align * align
        }
        val blocks = end - start
        val w = ProgressWriter(dev, progress)

        // Old signatures at both ends go first, so nothing of the previous layout
        // (e.g. a backup GPT at the end of the drive) survives to confuse Android.
        w.zero(0, align)
        w.zero((dev.blockCount - align).coerceAtLeast(align), dev.blockCount - (dev.blockCount - align).coerceAtLeast(align))
        val volume = ExFat.layout(blocks, bs)
        w.total = w.done + volume.bytesToWrite() + 3 * MIB
        ExFat.write(w, start, volume, label)
        if (gpt) writeGpt(w, start, end - 1) else writeMbr(w, start, blocks)
        dev.flush()
        progress(1f)
        return Result(start, blocks, gpt, volume.clusterBytes, volume.clusterCount)
    }

    private fun writeMbr(w: ProgressWriter, start: Long, blocks: Long) {
        val mbr = ByteBuffer.allocate(w.dev.blockSize).order(ByteOrder.LITTLE_ENDIAN)
        partitionEntry(mbr, 446, 0x07, start, blocks) // 0x07: exFAT/NTFS
        mbr.put(510, 0x55).put(511, 0xAA.toByte())
        w.write(0, mbr.array())
    }

    /** One MBR partition entry; CHS fields set to "use LBA". */
    private fun partitionEntry(b: ByteBuffer, at: Int, type: Int, start: Long, blocks: Long) {
        b.put(at, 0)
        b.put(at + 1, 0xFE.toByte()).put(at + 2, 0xFF.toByte()).put(at + 3, 0xFF.toByte())
        b.put(at + 4, type.toByte())
        b.put(at + 5, 0xFE.toByte()).put(at + 6, 0xFF.toByte()).put(at + 7, 0xFF.toByte())
        b.putInt(at + 8, start.toInt())
        b.putInt(at + 12, minOf(blocks, 0xFFFF_FFFFL).toInt())
    }

    private const val GPT_ENTRIES = 128
    private const val GPT_ENTRY_SIZE = 128
    private const val GPT_ENTRIES_BYTES = GPT_ENTRIES * GPT_ENTRY_SIZE

    /** Microsoft basic data partition, as stored on disk (mixed-endian GUID). */
    private val BASIC_DATA = guidBytes("EBD0A0A2-B9E5-4433-87C0-68B6B72699C7")

    private fun writeGpt(w: ProgressWriter, firstLba: Long, lastLba: Long) {
        val bs = w.dev.blockSize
        val count = w.dev.blockCount
        val entryBlocks = (GPT_ENTRIES_BYTES / bs).toLong()

        val entries = ByteBuffer.allocate(GPT_ENTRIES_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        entries.putBytes(0, BASIC_DATA)
        entries.putBytes(16, guidBytes(UUID.randomUUID().toString()))
        entries.putLong(32, firstLba).putLong(40, lastLba).putLong(48, 0)
        "SamFlix".forEachIndexed { i, c -> entries.putChar(56 + 2 * i, c) }
        val entriesCrc = crc(entries.array())

        val diskGuid = guidBytes(UUID.randomUUID().toString())
        fun header(myLba: Long, altLba: Long, entriesLba: Long): ByteArray {
            val h = ByteBuffer.allocate(bs).order(ByteOrder.LITTLE_ENDIAN)
            h.putBytes(0, "EFI PART".toByteArray(Charsets.US_ASCII))
            h.putInt(8, 0x0001_0000).putInt(12, 92).putInt(16, 0).putInt(20, 0)
            h.putLong(24, myLba).putLong(32, altLba)
            h.putLong(40, 2 + entryBlocks).putLong(48, count - 2 - entryBlocks)
            h.putBytes(56, diskGuid)
            h.putLong(72, entriesLba).putInt(80, GPT_ENTRIES).putInt(84, GPT_ENTRY_SIZE).putInt(88, entriesCrc)
            h.putInt(16, crc(h.array().copyOfRange(0, 92)))
            return h.array()
        }
        // Protective MBR, then primary and backup tables.
        val pmbr = ByteBuffer.allocate(bs).order(ByteOrder.LITTLE_ENDIAN)
        partitionEntry(pmbr, 446, 0xEE, 1, count - 1)
        pmbr.put(510, 0x55).put(511, 0xAA.toByte())
        w.write(0, pmbr.array())
        w.write(1, header(1, count - 1, 2))
        w.write(2, entries.array())
        w.write(count - 1 - entryBlocks, entries.array())
        w.write(count - 1, header(count - 1, 1, count - 1 - entryBlocks))
    }

    private fun crc(b: ByteArray): Int = CRC32().apply { update(b) }.value.toInt()

    private fun guidBytes(s: String): ByteArray {
        val hex = s.replace("-", "")
        val raw = ByteArray(16) { hex.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
        // First three fields little-endian, the rest as written.
        return byteArrayOf(raw[3], raw[2], raw[1], raw[0], raw[5], raw[4], raw[7], raw[6]) + raw.copyOfRange(8, 16)
    }
}

/** Writes through to the drive in large chunks and reports progress. */
internal class ProgressWriter(val dev: BlockDevice, private val progress: (Float) -> Unit) {
    var done = 0L
    var total = 1L
    private val chunk = (1024 * 1024 / dev.blockSize) * dev.blockSize
    private val zeros = ByteArray(chunk)
    private var lastReport = -1

    fun write(lba: Long, data: ByteArray) {
        val bs = dev.blockSize
        val padded = if (data.size % bs == 0) data else data.copyOf((data.size + bs - 1) / bs * bs)
        var off = 0
        while (off < padded.size) {
            val n = minOf(chunk, padded.size - off)
            dev.write(lba + off / bs, padded, off, n)
            off += n
            advance(n.toLong())
        }
    }

    fun zero(lba: Long, blocks: Long) {
        val bs = dev.blockSize
        var b = 0L
        while (b < blocks) {
            val n = minOf((chunk / bs).toLong(), blocks - b).toInt()
            dev.write(lba + b, zeros, 0, n * bs)
            b += n
            advance(n.toLong() * bs)
        }
    }

    private fun advance(bytes: Long) {
        done += bytes
        val pct = (done * 100 / total.coerceAtLeast(1)).toInt().coerceIn(0, 99)
        if (pct != lastReport) {
            lastReport = pct
            progress(pct / 100f)
        }
    }
}

/** exFAT layout and on-disk structures (Microsoft exFAT specification). */
object ExFat {

    class Volume(
        val sectors: Long,
        val bytesPerSector: Int,
        val sectorsPerCluster: Int,
        val fatOffset: Long,
        val fatLength: Long,
        val heapOffset: Long,
        val clusterCount: Long,
    ) {
        val clusterBytes get() = sectorsPerCluster * bytesPerSector
        fun bytesToWrite(): Long = (fatLength + 24) * bytesPerSector + (clusterCount + 7) / 8 + 3L * clusterBytes
    }

    /** Microsoft's default cluster sizes: 4 KiB up to 256 MiB, 32 KiB up to 32 GiB, 128 KiB above. */
    fun layout(sectors: Long, bytesPerSector: Int): Volume {
        val bytes = sectors * bytesPerSector
        val clusterBytes = when {
            bytes <= 256L * 1024 * 1024 -> 4 * 1024
            bytes <= 32L * 1024 * 1024 * 1024 -> 32 * 1024
            else -> 128 * 1024
        }.coerceAtLeast(bytesPerSector)
        val spc = clusterBytes / bytesPerSector
        val align = (1024L * 1024 / bytesPerSector).coerceAtLeast(spc.toLong())
        val fatOffset = maxOf(24L, align)
        // Sized for the most clusters there could be; a little spare FAT is allowed.
        val maxClusters = (sectors - fatOffset) / spc
        val fatLength = roundUp(ceilDiv((maxClusters + 2) * 4, bytesPerSector.toLong()), align)
        val heapOffset = fatOffset + fatLength
        val clusterCount = minOf((sectors - heapOffset) / spc, 0xFFFF_FFF5L)
        require(clusterCount > 16) { "The drive is too small." }
        return Volume(sectors, bytesPerSector, spc, fatOffset, fatLength, heapOffset, clusterCount)
    }

    internal fun write(w: ProgressWriter, start: Long, v: Volume, label: String) {
        val bps = v.bytesPerSector
        val cb = v.clusterBytes
        val upcase = upcaseTable()
        val upcaseSum = checksum(upcase, skip = intArrayOf())
        val bitmapBytes = ((v.clusterCount + 7) / 8).toInt()

        // Clusters: allocation bitmap, up-case table, root directory (numbered from 2).
        val bitmapClusters = ceilDiv(bitmapBytes.toLong(), cb.toLong())
        val upcaseClusters = ceilDiv(upcase.size.toLong(), cb.toLong())
        val bitmapFirst = 2L
        val upcaseFirst = bitmapFirst + bitmapClusters
        val rootFirst = upcaseFirst + upcaseClusters
        val used = bitmapClusters + upcaseClusters + 1
        fun clusterLba(c: Long) = start + v.heapOffset + (c - 2) * v.sectorsPerCluster

        // Boot region (and its backup).
        val boot = bootRegion(v, start, rootFirst, used)
        w.write(start, boot)
        w.write(start + 12, boot)
        // Sectors between the boot regions and the FAT.
        if (v.fatOffset > 24) w.zero(start + 24, v.fatOffset - 24)

        // FAT: the media entries, then a chain for each of the three system areas.
        // The rest is cleared, so nothing from the drive's old contents remains.
        val firstFatBytes = ((rootFirst + 1) * 4).toInt()
        val fat = ByteBuffer.allocate(roundUp(firstFatBytes.toLong(), bps.toLong()).toInt()).order(ByteOrder.LITTLE_ENDIAN)
        fat.putInt(0, 0xFFFFFFF8.toInt()).putInt(4, -1)
        fun chain(first: Long, count: Long) {
            for (c in first until first + count) fat.putInt((c * 4).toInt(), if (c == first + count - 1) -1 else (c + 1).toInt())
        }
        chain(bitmapFirst, bitmapClusters)
        chain(upcaseFirst, upcaseClusters)
        chain(rootFirst, 1)
        w.write(start + v.fatOffset, fat.array())
        val fatWritten = (fat.capacity() / bps).toLong()
        w.zero(start + v.fatOffset + fatWritten, v.fatLength - fatWritten)

        // Allocation bitmap: the system clusters are in use.
        val bitmap = ByteArray((bitmapClusters * cb).toInt())
        for (i in 0 until used.toInt()) bitmap[i / 8] = (bitmap[i / 8].toInt() or (1 shl (i % 8))).toByte()
        w.write(clusterLba(bitmapFirst), bitmap)

        // Up-case table.
        w.write(clusterLba(upcaseFirst), upcase.copyOf((upcaseClusters * cb).toInt()))

        // Root directory: volume label, allocation bitmap and up-case table entries.
        val root = ByteBuffer.allocate(cb).order(ByteOrder.LITTLE_ENDIAN)
        val name = label.take(11)
        root.put(0, 0x83.toByte()).put(1, name.length.toByte())
        name.forEachIndexed { i, c -> root.putChar(2 + 2 * i, c) }
        root.put(32, 0x81.toByte()).put(33, 0)
        root.putInt(32 + 20, bitmapFirst.toInt()).putLong(32 + 24, bitmapBytes.toLong())
        root.put(64, 0x82.toByte())
        root.putInt(64 + 4, upcaseSum).putInt(64 + 20, upcaseFirst.toInt()).putLong(64 + 24, upcase.size.toLong())
        w.write(clusterLba(rootFirst), root.array())
    }

    /** The 12 sectors of the main boot region: boot sector, 8 extended, OEM, reserved, checksum. */
    private fun bootRegion(v: Volume, partitionStart: Long, rootCluster: Long, usedClusters: Long): ByteArray {
        val bps = v.bytesPerSector
        val region = ByteBuffer.allocate(12 * bps).order(ByteOrder.LITTLE_ENDIAN)
        region.put(0, 0xEB.toByte()).put(1, 0x76).put(2, 0x90.toByte())
        region.putBytes(3, "EXFAT   ".toByteArray(Charsets.US_ASCII))
        region.putLong(64, partitionStart)
        region.putLong(72, v.sectors)
        region.putInt(80, v.fatOffset.toInt())
        region.putInt(84, v.fatLength.toInt())
        region.putInt(88, v.heapOffset.toInt())
        region.putInt(92, v.clusterCount.toInt())
        region.putInt(96, rootCluster.toInt())
        region.putInt(100, SecureRandom().nextInt())
        region.putShort(104, 0x0100)
        region.putShort(106, 0)
        region.put(108, Integer.numberOfTrailingZeros(bps).toByte())
        region.put(109, Integer.numberOfTrailingZeros(v.sectorsPerCluster).toByte())
        region.put(110, 1)
        region.put(111, 0x80.toByte())
        region.put(112, (usedClusters * 100 / v.clusterCount).toInt().coerceIn(0, 100).toByte())
        for (i in 120 until 510) region.put(i, 0xF4.toByte()) // boot code: halt
        region.put(510, 0x55).put(511, 0xAA.toByte())
        // Extended boot sectors end with their signature.
        for (s in 1..8) region.putInt(s * bps + bps - 4, 0xAA550000.toInt())
        // Checksum over sectors 0-10, leaving out VolumeFlags and PercentInUse.
        val sum = checksum(region.array().copyOf(11 * bps), skip = intArrayOf(106, 107, 112))
        for (i in 0 until bps / 4) region.putInt(11 * bps + 4 * i, sum)
        return region.array()
    }

    /** exFAT's rotating checksum (boot region and up-case table). */
    fun checksum(data: ByteArray, skip: IntArray): Int {
        var sum = 0
        for (i in data.indices) {
            if (i in skip) continue
            sum = ((if (sum and 1 != 0) 0x80000000.toInt() else 0) + (sum ushr 1) + (data[i].toInt() and 0xFF))
        }
        return sum
    }

    /**
     * Up-case table for all of UTF-16, compressed as the specification allows: a run of
     * characters that are their own upper case is written as 0xFFFF and the run length.
     */
    fun upcaseTable(): ByteArray {
        val out = ByteBuffer.allocate(0x20000 + 16).order(ByteOrder.LITTLE_ENDIAN)
        var run = 0
        fun flush() {
            when {
                run == 0 -> Unit
                run < 3 -> Unit // written out below as plain entries
                else -> { out.putShort(0xFFFF.toShort()); out.putShort(run.toShort()) }
            }
            run = 0
        }
        var i = 0
        while (i <= 0xFFFF) {
            val upper = Character.toUpperCase(i.toChar()).code
            if (upper == i) {
                // Count the identity run first.
                var j = i
                while (j <= 0xFFFF && Character.toUpperCase(j.toChar()).code == j && j - i < 0xFFFE) j++
                val length = j - i
                if (length >= 3) {
                    run = length
                    flush()
                } else {
                    for (k in i until j) out.putShort(k.toShort())
                }
                i = j
            } else {
                out.putShort(upper.toShort())
                i++
            }
        }
        return out.array().copyOf(out.position())
    }

    private fun ceilDiv(a: Long, b: Long) = (a + b - 1) / b
    private fun roundUp(a: Long, b: Long) = ceilDiv(a, b) * b
}

/**
 * Writes [src] at [index] without moving the position. (ByteBuffer's own put(index, array)
 * only exists from Android 15, and would crash on older TVs such as Fire OS 7.)
 */
internal fun ByteBuffer.putBytes(index: Int, src: ByteArray): ByteBuffer {
    val d = duplicate()
    d.position(index)
    d.put(src)
    return this
}
