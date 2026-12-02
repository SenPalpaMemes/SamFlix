package tv.plexflix.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

/** Formats sparse image files and checks them with the standard tools (fsck.exfat, sfdisk). */
class ExFatTest {

    private class FileDevice(val file: File, override val blockSize: Int, override val blockCount: Long) : BlockDevice {
        val raf = RandomAccessFile(file, "rw").also { it.setLength(blockSize * blockCount) }
        override fun write(lba: Long, data: ByteArray, offset: Int, length: Int) {
            require(length % blockSize == 0) { "partial block" }
            require(lba >= 0 && lba + length / blockSize <= blockCount) { "write past the end" }
            raf.seek(lba * blockSize)
            raf.write(data, offset, length)
        }
    }

    private fun tool(name: String) = listOf("/usr/sbin/$name", "/sbin/$name", "/usr/bin/$name").firstOrNull { File(it).canExecute() }

    private fun run(vararg cmd: String): Pair<Int, String> {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        return p.waitFor() to out
    }

    /** Formats just a volume (no partition table) and runs fsck.exfat on it. */
    private fun checkVolume(bytes: Long, blockSize: Int) {
        val fsck = tool("fsck.exfat")
        assumeTrue("fsck.exfat not installed", fsck != null)
        val f = File.createTempFile("exfat", ".img").apply { deleteOnExit() }
        val dev = FileDevice(f, blockSize, bytes / blockSize)
        val v = ExFat.layout(dev.blockCount, blockSize)
        ExFat.write(ProgressWriter(dev) {}, 0, v, "SAMFLIX")
        dev.raf.close()
        val (code, out) = run(fsck!!, "-n", f.path)
        assertEquals("fsck.exfat ($bytes bytes, $blockSize-byte blocks):\n$out", 0, code)
        assertTrue(out, out.contains("clean"))
        f.delete()
    }

    @Test fun smallVolume() = checkVolume(200L shl 20, 512)
    @Test fun midVolume() = checkVolume(8L shl 30, 512)
    @Test fun volumeWith4kSectors() = checkVolume(8L shl 30, 4096)
    @Test fun hugeVolume() = checkVolume(3L shl 40, 512)

    @Test fun clusterSizes() {
        assertEquals(4096, ExFat.layout((200L shl 20) / 512, 512).clusterBytes)
        assertEquals(32768, ExFat.layout((16L shl 30) / 512, 512).clusterBytes)
        assertEquals(131072, ExFat.layout((1L shl 40) / 512, 512).clusterBytes)
    }

    @Test fun mbrDrive() {
        val f = File.createTempFile("disk", ".img").apply { deleteOnExit() }
        val dev = FileDevice(f, 512, (4L shl 30) / 512)
        val r = DiskFormatter.format(dev)
        dev.raf.close()
        assertTrue(!r.gpt)
        assertEquals(2048L, r.partitionStart)
        val mbr = ByteBuffer.wrap(f.readBytes(512)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x07, mbr.get(446 + 4).toInt())
        assertEquals(2048, mbr.getInt(446 + 8))
        assertEquals(0xAA55.toShort(), mbr.getShort(510))
        tool("sfdisk")?.let { sfdisk ->
            val (code, out) = run(sfdisk, "-d", f.path)
            assertEquals(out, 0, code)
            assertTrue(out, out.contains("start=        2048") && out.contains("type=7"))
        }
        f.delete()
    }

    @Test fun gptDrive() {
        val f = File.createTempFile("disk", ".img").apply { deleteOnExit() }
        val dev = FileDevice(f, 512, (3L shl 40) / 512)
        val r = DiskFormatter.format(dev)
        dev.raf.close()
        assertTrue(r.gpt)
        val head = f.readBytes(1024 + 16384)
        assertEquals("EFI PART", String(head, 512, 8))
        // Header CRC as written.
        val h = head.copyOfRange(512, 512 + 92)
        val stored = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN).getInt(16)
        ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN).putInt(16, 0)
        assertEquals(stored, CRC32().apply { update(h) }.value.toInt())
        tool("sgdisk")?.let { sgdisk ->
            val (code, out) = run(sgdisk, "-v", f.path)
            assertEquals(out, 0, code)
            assertTrue(out, out.contains("No problems found"))
        }
        f.delete()
    }

    @Test fun upcaseTableMapsAscii() {
        val t = ExFat.upcaseTable()
        // First entries: 0..0x60 are their own upper case (run), then 'a' -> 'A'.
        val b = ByteBuffer.wrap(t).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0xFFFF, b.getShort(0).toInt() and 0xFFFF)
        assertEquals(0x61, b.getShort(2).toInt())
        assertEquals('A'.code, b.getShort(4).toInt())
    }

    private fun File.readBytes(n: Int): ByteArray = RandomAccessFile(this, "r").use { r -> ByteArray(n).also { r.readFully(it) } }
}
