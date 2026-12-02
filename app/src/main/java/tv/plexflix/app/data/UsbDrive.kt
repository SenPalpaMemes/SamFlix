package tv.plexflix.app.data

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A USB drive opened directly (USB mass storage, bulk-only transport, SCSI commands),
 * for formatting. Opening it takes the drive from Android (it is unmounted); closing
 * gives it back, and Android mounts whatever is on it.
 */
class UsbDrive private constructor(
    private val conn: UsbDeviceConnection,
    private val iface: UsbInterface,
    private val bulkIn: UsbEndpoint,
    private val bulkOut: UsbEndpoint,
) : BlockDevice, Closeable {

    override var blockSize = 512
        private set
    override var blockCount = 0L
        private set
    var name = "USB drive"
        private set

    private var tag = 1

    val sizeBytes get() = blockSize.toLong() * blockCount

    private fun init() {
        // A drive may need a moment after being taken over: retry "test unit ready".
        var ready = false
        for (attempt in 1..8) {
            if (command(cdb(0x00, 6), null, 0) == 0) { ready = true; break }
            requestSense()
            Thread.sleep(250)
        }
        if (!ready) throw IOException("The drive isn't responding.")
        inquiry()
        readCapacity()
    }

    private fun inquiry() {
        val data = ByteArray(36)
        val c = cdb(0x12, 6).also { it[4] = 36 }
        if (command(c, null, 0, data) == 0) {
            val vendor = String(data, 8, 8, Charsets.US_ASCII).trim()
            val product = String(data, 16, 16, Charsets.US_ASCII).trim()
            name = listOf(vendor, product).filter { it.isNotEmpty() }.joinToString(" ").ifEmpty { "USB drive" }
        }
    }

    private fun readCapacity() {
        val data = ByteArray(8)
        if (command(cdb(0x25, 10), null, 0, data) != 0) throw IOException("Couldn't read the drive's size.")
        val b = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
        var last = b.getInt(0).toLong() and 0xFFFF_FFFFL
        blockSize = b.getInt(4)
        if (last == 0xFFFF_FFFFL) {
            // Over 2 TB: READ CAPACITY (16).
            val big = ByteArray(32)
            val c = cdb(0x9E, 16).also { it[1] = 0x10; it[13] = 32 }
            if (command(c, null, 0, big) != 0) throw IOException("Couldn't read the drive's size.")
            val bb = ByteBuffer.wrap(big).order(ByteOrder.BIG_ENDIAN)
            last = bb.getLong(0)
            blockSize = bb.getInt(8)
        }
        blockCount = last + 1
        if (blockSize !in listOf(512, 1024, 2048, 4096)) throw IOException("Unsupported block size $blockSize.")
    }

    override fun write(lba: Long, data: ByteArray, offset: Int, length: Int) {
        val blocks = length / blockSize
        val c = if (lba + blocks > 0xFFFF_FFFFL || blocks > 0xFFFF) {
            cdb(0x8A, 16).also { cb ->
                ByteBuffer.wrap(cb).order(ByteOrder.BIG_ENDIAN).putLong(2, lba).putInt(10, blocks)
            }
        } else {
            cdb(0x2A, 10).also { cb ->
                ByteBuffer.wrap(cb).order(ByteOrder.BIG_ENDIAN).putInt(2, lba.toInt()).putShort(7, blocks.toShort())
            }
        }
        val status = command(c, data, offset, null, length)
        if (status != 0) {
            val sense = requestSense()
            throw IOException("The drive refused a write (sense $sense). It may be write-protected or failing.")
        }
    }

    override fun flush() {
        command(cdb(0x35, 10), null, 0)
    }

    /** Sense key / ASC as text, for errors. */
    private fun requestSense(): String {
        val data = ByteArray(18)
        val c = cdb(0x03, 6).also { it[4] = 18 }
        return if (command(c, null, 0, data) == 0) "%X/%02X".format(data[2].toInt() and 0x0F, data[12].toInt() and 0xFF) else "?"
    }

    private fun cdb(op: Int, length: Int) = ByteArray(length).also { it[0] = op.toByte() }

    /**
     * One SCSI command: command block wrapper out, data in or out, status wrapper in.
     * Returns the command status (0 = good).
     */
    private fun command(cb: ByteArray, out: ByteArray?, outOffset: Int, input: ByteArray? = null, outLength: Int = out?.size ?: 0): Int {
        val dataLength = if (out != null) outLength else input?.size ?: 0
        val cbw = ByteBuffer.allocate(31).order(ByteOrder.LITTLE_ENDIAN)
        val myTag = tag++
        cbw.putInt(0x43425355).putInt(myTag).putInt(dataLength)
        cbw.put(if (input != null) 0x80.toByte() else 0).put(0).put(cb.size.toByte()).put(cb)
        if (conn.bulkTransfer(bulkOut, cbw.array(), 31, TIMEOUT) != 31) throw IOException("Lost contact with the drive.")
        if (out != null) transfer(bulkOut, out, outOffset, outLength)
        if (input != null) transfer(bulkIn, input, 0, input.size, allowShort = true)
        val csw = ByteArray(13)
        var n = conn.bulkTransfer(bulkIn, csw, 13, TIMEOUT)
        if (n != 13) n = conn.bulkTransfer(bulkIn, csw, 13, TIMEOUT) // one retry, after a stall
        if (n != 13) throw IOException("Lost contact with the drive.")
        val b = ByteBuffer.wrap(csw).order(ByteOrder.LITTLE_ENDIAN)
        if (b.getInt(0) != 0x53425355 || b.getInt(4) != myTag) throw IOException("The drive answered out of turn.")
        return csw[12].toInt()
    }

    private fun transfer(ep: UsbEndpoint, buf: ByteArray, offset: Int, length: Int, allowShort: Boolean = false) {
        var done = 0
        while (done < length) {
            val n = conn.bulkTransfer(ep, buf, offset + done, minOf(MAX_TRANSFER, length - done), TIMEOUT)
            if (n < 0) throw IOException("Lost contact with the drive.")
            done += n
            if (n == 0 || (allowShort && n < MAX_TRANSFER)) break
        }
    }

    override fun close() {
        // Releasing the interface lets Android's own driver take the drive back and mount it.
        runCatching { conn.releaseInterface(iface) }
        runCatching { conn.close() }
    }

    companion object {
        private const val TIMEOUT = 10_000
        private const val MAX_TRANSFER = 16 * 1024

        /** USB mass storage (bulk-only, SCSI) interface of [d], if it has one. */
        fun storageInterface(d: UsbDevice): UsbInterface? = (0 until d.interfaceCount).map { d.getInterface(it) }.firstOrNull {
            it.interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE && it.interfaceSubclass == 6 && it.interfaceProtocol == 0x50
        }

        fun drives(manager: UsbManager): List<UsbDevice> = manager.deviceList.values.filter { storageInterface(it) != null }

        /** Takes the drive over (Android unmounts it). Needs USB permission for [device]. */
        fun open(manager: UsbManager, device: UsbDevice): UsbDrive {
            val iface = storageInterface(device) ?: throw IOException("That isn't a USB storage drive.")
            val endpoints = (0 until iface.endpointCount).map { iface.getEndpoint(it) }.filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
            val inEp = endpoints.firstOrNull { it.direction == UsbConstants.USB_DIR_IN } ?: throw IOException("Unsupported drive.")
            val outEp = endpoints.firstOrNull { it.direction == UsbConstants.USB_DIR_OUT } ?: throw IOException("Unsupported drive.")
            val conn = manager.openDevice(device) ?: throw IOException("Android didn't allow access to the drive.")
            if (!conn.claimInterface(iface, true)) {
                conn.close()
                throw IOException("The drive is busy.")
            }
            val drive = UsbDrive(conn, iface, inEp, outEp)
            try {
                drive.init()
            } catch (e: Exception) {
                drive.close()
                throw e
            }
            return drive
        }

        /** Whether this TV can read exFAT drives (Android 11+ with exFAT in the kernel). */
        fun exfatSupported(): Boolean = try {
            File("/proc/filesystems").readText().lines().any { line ->
                line.trim().split(Regex("\\s+")).lastOrNull() in setOf("exfat", "texfat", "sdfat")
            }
        } catch (e: Exception) {
            false
        }
    }
}
