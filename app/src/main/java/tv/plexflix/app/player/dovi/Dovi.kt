package tv.plexflix.app.player.dovi

import android.util.Log

/**
 * libdovi (quietvoid's `dolby_vision`, MIT licence), through SamFlix's small JNI bridge
 * (native/dovi). Loaded the first time it's needed; on a device where it won't load, the
 * conversion is simply not offered and Profile 7 plays as HDR10.
 */
object Dovi {
    /** Result codes of [nativeConvert] (also in native/dovi/src/lib.rs). */
    const val FAILED = -1
    const val OUT_TOO_SMALL = -2

    /** True once the library has loaded (tried once). */
    val available: Boolean by lazy {
        try {
            System.loadLibrary("samflix_dovi")
            nativeVersion() > 0
        } catch (e: Throwable) {
            Log.w("SamFlix", "Dolby Vision converter not available on this device: $e")
            false
        }
    }

    /** Converts the RPU NAL unit at src[off, off+len) to Profile 8.1 into out; see lib.rs. */
    @JvmStatic external fun nativeConvert(src: ByteArray, off: Int, len: Int, out: ByteArray, info: IntArray): Int

    @JvmStatic external fun nativeVersion(): Int
}

/** [RpuConverter] backed by libdovi. One per track (it keeps its own buffers). */
class NativeRpuConverter : RpuConverter {
    override var output = ByteArray(8192)
        private set
    override var lastElType = ""
        private set
    override var lastProfile = 0
        private set
    private val info = IntArray(3)

    override fun convert(src: ByteArray, off: Int, len: Int): Int {
        var n = Dovi.nativeConvert(src, off, len, output, info)
        if (n == Dovi.OUT_TOO_SMALL) {
            output = ByteArray(info[2] * 2)
            n = Dovi.nativeConvert(src, off, len, output, info)
        }
        if (n > 0) {
            lastProfile = info[0]
            lastElType = when (info[1]) { 2 -> "FEL"; 1 -> "MEL"; else -> "" }
        }
        return n
    }
}
