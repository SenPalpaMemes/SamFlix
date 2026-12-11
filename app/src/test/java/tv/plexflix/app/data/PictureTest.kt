package tv.plexflix.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every row of the picture table, the locked states, the Profile 5 redirect and the Dolby Vision fallback. */
class PictureTest {
    // Screens
    private val dvTv = Screen(dolbyVision = true, hdr10 = true, uhd = true)
    private val hdrTv = Screen(dolbyVision = false, hdr10 = true, uhd = true)
    private val sdr4kTv = Screen(dolbyVision = false, hdr10 = false, uhd = true)
    private val hdTv = Screen(dolbyVision = false, hdr10 = false, uhd = false)

    // Files
    private val p81 = FilePicture(dvProfile = 8, dvBlCompat = 1, transfer = "smpte2084", uhd = true)
    private val p81Plus = p81.copy(hdr10Plus = true)
    private val p7 = FilePicture(dvProfile = 7, dvBlCompat = 6, transfer = "smpte2084", uhd = true)
    private val p5 = FilePicture(dvProfile = 5, dvBlCompat = 0, transfer = "", uhd = true)
    private val hdr10 = FilePicture(dvProfile = -1, transfer = "smpte2084", uhd = true)
    private val hlg = FilePicture(dvProfile = -1, transfer = "arib-std-b67", uhd = true)
    private val sdr4k = FilePicture(dvProfile = -1, transfer = "bt709", uhd = true)

    private fun labels(f: FilePicture, s: Screen) = PictureRules.options(f, s).map { it.label }

    // ---- The table: options for a file played as stored

    @Test fun p81_dvTv() = assertEquals(listOf("Dolby Vision (Profile 8.1)", "HDR (HDR10)"), labels(p81, dvTv))
    @Test fun p81_hdrTv() = assertEquals(listOf("HDR (HDR10)"), labels(p81, hdrTv))
    @Test fun p81_sdrTv_isConvertedToSdr() {
        assertEquals(emptyList<String>(), labels(p81, sdr4kTv))
        assertEquals(Plan4k.Transcode(Look.SDR), PictureRules.plan4k(p81, sdr4kTv, fits = true, hasHd = true))
        val m = PictureRules.menu(p81, sdr4kTv, Delivery.TRANSCODE, transcodeLook = Look.SDR)
        assertEquals("SDR 🔒", m.lock?.label)
        assertEquals(PictureRules.SDR_LOCK, m.lock?.message)
        assertFalse(m.lock!!.offerDownload)
    }

    @Test fun p81Plus_dvTv() = assertEquals(listOf("Dolby Vision (Profile 8.1)", "HDR (HDR10+)"), labels(p81Plus, dvTv))
    @Test fun p81Plus_hdrTv() = assertEquals(listOf("HDR (HDR10+)"), labels(p81Plus, hdrTv))
    @Test fun p81Plus_sdrTv() = assertEquals(Plan4k.Transcode(Look.SDR), PictureRules.plan4k(p81Plus, sdr4kTv, fits = true, hasHd = true))

    @Test fun p7_isHdr10OnEveryTv() {
        assertEquals(listOf("HDR (HDR10)"), labels(p7, dvTv))
        assertEquals(listOf("HDR (HDR10)"), labels(p7, hdrTv))
        assertEquals(Decode.BASE_LAYER, PictureRules.options(p7, dvTv).single().decode)
        assertEquals(Plan4k.Transcode(Look.SDR), PictureRules.plan4k(p7, sdr4kTv, fits = true, hasHd = true))
    }

    @Test fun p5_dvTv() {
        assertEquals(listOf("Dolby Vision (Profile 5)"), labels(p5, dvTv))
        assertEquals(Plan4k.Direct(Look.DOLBY_VISION), PictureRules.plan4k(p5, dvTv, fits = true, hasHd = true))
        // One option and nothing to explain: no button.
        assertFalse(PictureRules.menu(p5, dvTv, Delivery.ORIGINAL).visible)
    }

    @Test fun p5_hdrTv_goesToHd() =
        assertEquals(Plan4k.PlayHd(PictureRules.P5_TO_HD), PictureRules.plan4k(p5, hdrTv, fits = true, hasHd = true))

    @Test fun p5_sdrTv_goesToHd() =
        assertEquals(Plan4k.PlayHd(PictureRules.P5_TO_HD), PictureRules.plan4k(p5, sdr4kTv, fits = true, hasHd = true))

    @Test fun p5_noHdCopy_refuses() {
        assertEquals(Plan4k.Refuse(PictureRules.P5_ONLY), PictureRules.plan4k(p5, hdrTv, fits = true, hasHd = false))
        assertEquals(Plan4k.Refuse(PictureRules.P5_ONLY), PictureRules.plan4k(p5, sdr4kTv, fits = false, hasHd = false))
    }

    @Test fun p5_neverConverted() {
        for (s in listOf(dvTv, hdrTv, sdr4kTv, hdTv)) for (fits in listOf(true, false)) for (hd in listOf(true, false)) {
            assertFalse(PictureRules.plan4k(p5, s, fits, hd) is Plan4k.Transcode)
        }
        assertNull(PictureRules.compressedLook(p5, dvTv))
        assertNull(PictureRules.compressedLook(p5, sdr4kTv))
    }

    @Test fun p5_hdRedirect_lock() {
        val m = PictureRules.menu(p5, hdrTv, Delivery.HD_INSTEAD_OF_DOLBY_VISION)
        assertEquals("HD version", m.lock?.label)
        assertEquals("The 4K copy is Dolby Vision only, which this TV doesn't support.", m.lock?.message)
    }

    @Test fun hdr10_and_hlg() {
        assertEquals(listOf("HDR (HDR10)"), labels(hdr10, dvTv))
        assertEquals(listOf("HDR (HDR10)"), labels(hdr10, hdrTv))
        assertEquals(listOf("HDR (HLG)"), labels(hlg, dvTv))
        assertEquals(listOf("HDR (HLG)"), labels(hlg, hdrTv))
        assertEquals(Plan4k.Transcode(Look.SDR), PictureRules.plan4k(hdr10, sdr4kTv, fits = true, hasHd = true))
        assertEquals(Plan4k.Transcode(Look.SDR), PictureRules.plan4k(hlg, sdr4kTv, fits = true, hasHd = true))
        assertFalse(PictureRules.menu(hdr10, hdrTv, Delivery.ORIGINAL).visible)
    }

    @Test fun sdr4k_playsAsIs_everywhere4k() {
        assertEquals(Plan4k.Direct(Look.SDR), PictureRules.plan4k(sdr4k, sdr4kTv, fits = true, hasHd = true))
        assertEquals(Plan4k.Direct(Look.SDR), PictureRules.plan4k(sdr4k, hdrTv, fits = true, hasHd = true))
        assertFalse(PictureRules.menu(sdr4k, sdr4kTv, Delivery.ORIGINAL).visible)
    }

    @Test fun not4kTv_offersHd() =
        assertTrue(PictureRules.plan4k(p81, hdTv, fits = true, hasHd = true) is Plan4k.OfferHd)

    // ---- Defaults, memory, the button

    @Test fun default_isDolbyVisionOnDvTv() {
        val m = PictureRules.menu(p81, dvTv, Delivery.ORIGINAL)
        assertTrue(m.visible)
        assertEquals("dv", m.selected?.id)
        assertEquals(Plan4k.Direct(Look.DOLBY_VISION), PictureRules.plan4k(p81, dvTv, fits = true, hasHd = true))
    }

    @Test fun default_isHdrOnHdrTv() {
        assertEquals("hdr", PictureRules.menu(p81, hdrTv, Delivery.ORIGINAL).selected?.id)
        assertEquals(Plan4k.Direct(Look.HDR10), PictureRules.plan4k(p81, hdrTv, fits = true, hasHd = true))
    }

    @Test fun rememberedChoice() {
        val m = PictureRules.menu(p81, dvTv, Delivery.ORIGINAL, remembered = "hdr")
        assertEquals("hdr", m.selected?.id)
        assertEquals(Decode.BASE_LAYER, m.selected?.decode)
    }

    @Test fun dolbyVisionFailure_fallsBackToHdr() {
        val (next, notice) = PictureRules.afterDolbyVisionFailure(p81, dvTv)!!
        assertEquals("hdr", next.id)
        assertTrue(notice.contains("HDR10"))
        val m = PictureRules.menu(p81, dvTv, Delivery.ORIGINAL, remembered = "dv", dvFailed = true)
        assertEquals(listOf("HDR (HDR10)"), m.options.map { it.label })
        assertEquals("hdr", m.selected?.id)
        // Profile 5 has nothing to fall back to.
        assertNull(PictureRules.afterDolbyVisionFailure(p5, dvTv))
    }

    // ---- Streaming conversions

    @Test fun slowConnection_hdrTv_getsHdr10Conversion() {
        assertEquals(Plan4k.Transcode(Look.HDR10), PictureRules.plan4k(p81, dvTv, fits = false, hasHd = true))
        assertEquals(Plan4k.Transcode(Look.HDR10), PictureRules.plan4k(p7, hdrTv, fits = false, hasHd = true))
        assertEquals(Plan4k.Transcode(Look.HDR10), PictureRules.plan4k(hdr10, hdrTv, fits = false, hasHd = false))
    }

    @Test fun slowConnection_sdrFile_staysSdr4k() =
        assertEquals(Plan4k.Transcode(Look.SDR), PictureRules.plan4k(sdr4k, hdrTv, fits = false, hasHd = true))

    @Test fun p5_slow_onDvTv_playsHd() =
        assertEquals(Plan4k.PlayHd(PictureRules.P5_SLOW), PictureRules.plan4k(p5, dvTv, fits = false, hasHd = true))

    @Test fun transcodeLock_dvTv() {
        val m = PictureRules.menu(p81, dvTv, Delivery.TRANSCODE, transcodeLook = Look.HDR10)
        assertEquals("HDR (HDR10) 🔒", m.lock?.label)
        assertEquals(
            "Locked to HDR10. This film is being compressed by the server to fit your connection, which removes Dolby Vision. " +
                "Download it to watch in full Dolby Vision.",
            m.lock?.message,
        )
        assertTrue(m.lock!!.offerDownload)
    }

    @Test fun transcodeLock_hdrTv_dropsDolbyVision() {
        val m = PictureRules.menu(p81, hdrTv, Delivery.TRANSCODE, transcodeLook = Look.HDR10)
        assertEquals("Locked to HDR10. This film is being compressed by the server to fit your connection.", m.lock?.message)
        assertFalse(m.lock!!.message.contains("Dolby"))
    }

    @Test fun sdrFileConverted_hasNoLock() =
        assertFalse(PictureRules.menu(sdr4k, sdr4kTv, Delivery.TRANSCODE, transcodeLook = Look.SDR).visible)

    // ---- Compressed downloads

    @Test fun compressedLooks() {
        assertEquals(Look.HDR10, PictureRules.compressedLook(p81, dvTv))
        assertEquals(Look.HDR10, PictureRules.compressedLook(p7, hdrTv))
        assertEquals(Look.SDR, PictureRules.compressedLook(p81, sdr4kTv))
        assertEquals(Look.SDR, PictureRules.compressedLook(sdr4k, hdrTv))
        assertEquals("HEVC · 4K HDR10 · 20 Mbps", PictureRules.compressedLabel(Look.HDR10, 20_000))
        assertEquals("HEVC · 4K SDR · 20 Mbps", PictureRules.compressedLabel(Look.SDR, 20_000))
    }

    @Test fun compressedDownloadLock() {
        val dv = PictureRules.menu(p81, dvTv, Delivery.COMPRESSED_DOWNLOAD, transcodeLook = Look.HDR10)
        assertEquals("HDR (HDR10) 🔒", dv.lock?.label)
        assertEquals(
            "This is a compressed download, which removes Dolby Vision. Download the original to watch in full Dolby Vision.",
            dv.lock?.message,
        )
        val plain = PictureRules.menu(p81, hdrTv, Delivery.COMPRESSED_DOWNLOAD, transcodeLook = Look.HDR10)
        assertFalse(plain.lock!!.message.contains("Dolby"))
        val sdr = PictureRules.menu(p81, sdr4kTv, Delivery.COMPRESSED_DOWNLOAD, transcodeLook = Look.SDR)
        assertEquals("SDR 🔒", sdr.lock?.label)
    }

    @Test fun originalLabels() {
        assertEquals("Dolby Vision · HDR10", PictureRules.originalPicture(p81))
        assertEquals("Dolby Vision · HDR10", PictureRules.originalPicture(p7))
        assertEquals("Dolby Vision", PictureRules.originalPicture(p5))
        assertEquals("HDR10", PictureRules.originalPicture(hdr10))
        assertEquals("", PictureRules.originalPicture(sdr4k))
    }

    @Test fun badges_matchWhatIsShown() {
        assertEquals(listOf("Dolby Vision", "HDR10"), PictureRules.shownBadges(p81, dvTv))
        assertEquals(listOf("HDR10"), PictureRules.shownBadges(p81, hdrTv))
        assertEquals(listOf("HDR10"), PictureRules.shownBadges(p7, dvTv))
        assertEquals(listOf("Dolby Vision"), PictureRules.shownBadges(p5, dvTv))
        assertEquals(emptyList<String>(), PictureRules.shownBadges(p81, sdr4kTv))
        assertEquals(emptyList<String>(), PictureRules.shownBadges(p5, hdrTv))
    }

    @Test fun fromPlexStream() {
        val s = PlexStream(
            id = "1", channels = 0, profile = "main 10", streamType = 1, codec = "hevc", key = null, languageTag = "", title = "",
            extendedTitle = "", selected = true, frameRate = 24f, doviPresent = true, doviProfile = 8, doviBlCompat = 1,
            colorTrc = "smpte2084", bitDepth = 10, width = 3840, height = 2160,
        )
        val f = FilePicture.of(s, "4k")
        assertEquals(8, f.dvProfile)
        assertTrue(f.uhd)
        assertNotNull(PictureRules.compressedLook(f, hdrTv))
        assertEquals(-1, FilePicture.of(s.copy(doviPresent = false), "4k").dvProfile)
    }

    // ---- What the server is asked for

    @Test fun hdrProfile_keepsHdr10_hevcOnly() {
        val c = PictureRules.hevc4kProfile(Look.HDR10, 20_000).joinToString("+")
        assertTrue(c.contains("videoCodec=hevc"))
        assertFalse(c.contains("h264"))
        assertTrue(c.contains("smpte2084"))
        assertTrue(c.contains("name=video.bitDepth&value=10"))
        assertTrue(c.contains("name=video.width&value=3840"))
    }

    @Test fun sdrProfile_dropsPq_soServerToneMaps() {
        val c = PictureRules.hevc4kProfile(Look.SDR, 20_000).joinToString("+")
        assertTrue(c.contains("videoCodec=hevc"))
        assertFalse(c.contains("h264"))
        assertFalse(c.contains("smpte2084"))
        assertFalse(c.contains("bt2020"))
        assertTrue(c.contains("name=video.height&value=2160"))
    }

    @Test fun downloadProfile_isStatic() {
        val c = PictureRules.hevc4kProfile(Look.HDR10, 20_000, context = "static", protocol = "http", container = "mkv").joinToString("+")
        assertTrue(c.contains("context=static&protocol=http&container=mkv&videoCodec=hevc"))
    }

    @Test fun transcodeBitrate() {
        assertEquals(20_000, PictureRules.transcode4kKbps(30_000, 60_000))
        assertEquals(40_000, PictureRules.transcode4kKbps(80_000, 60_000))
        assertEquals(10_000, PictureRules.transcode4kKbps(5_000, 60_000))
        assertEquals(20_000, PictureRules.transcode4kKbps(0, 60_000))
        assertEquals(10_000, PictureRules.transcode4kKbps(80_000, 12_000))
        assertEquals(15_000, PictureRules.lower4kKbps(20_000))
        assertEquals(10_000, PictureRules.lower4kKbps(10_000))
    }

    /** Writes the exact requests for the real-server probe (tools/plex_transcode_probe.sh). */
    @Test fun writeProfilesForProbe() {
        val out = java.io.File("build/picture-profiles.txt")
        out.parentFile?.mkdirs()
        out.writeText(
            "HDR10=" + PictureRules.hevc4kProfile(Look.HDR10, 20_000).joinToString("+") + "\n" +
                "SDR=" + PictureRules.hevc4kProfile(Look.SDR, 20_000).joinToString("+") + "\n" +
                "DL_HDR10=" + PictureRules.hevc4kProfile(Look.HDR10, 20_000, "static", "http", "mkv").joinToString("+") + "\n" +
                "DL_SDR=" + PictureRules.hevc4kProfile(Look.SDR, 20_000, "static", "http", "mkv").joinToString("+") + "\n",
        )
        assertTrue(out.length() > 0)
    }

    // ---- Profile 7 converted to 8.1 on the device

    private val dvP7Tv = dvTv.copy(p7ToDolbyVision = true)

    @Test fun p7_dvTvThatConverts_offersConvertedDolbyVisionFirst() {
        val opts = PictureRules.options(p7, dvP7Tv)
        assertEquals(listOf("Dolby Vision (Profile 7 → 8.1)", "HDR (HDR10)"), opts.map { it.label })
        assertEquals(Decode.CONVERT_TO_81, opts[0].decode)
        assertEquals(Decode.BASE_LAYER, opts[1].decode)
        assertEquals("dv", PictureRules.menu(p7, dvP7Tv, Delivery.ORIGINAL).selected?.id)
        assertEquals(Plan4k.Direct(Look.DOLBY_VISION), PictureRules.plan4k(p7, dvP7Tv, fits = true, hasHd = true))
    }

    @Test fun p7_felMelLabels() {
        assertEquals("Dolby Vision (FEL → Profile 8.1)", PictureRules.options(p7.copy(dvElType = "FEL"), dvP7Tv)[0].label)
        assertEquals("Dolby Vision (MEL → Profile 8.1)", PictureRules.options(p7.copy(dvElType = "MEL"), dvP7Tv)[0].label)
    }

    @Test fun p7_rememberedHdrWins() =
        assertEquals("hdr", PictureRules.menu(p7, dvP7Tv, Delivery.ORIGINAL, remembered = "hdr").selected?.id)

    @Test fun p7_killSwitchAndEligibility() {
        assertTrue(PictureRules.p7ToDolbyVision(dolbyVisionTv = true, decoderTakesProfile8 = true, converterLoaded = true, settingOn = true))
        assertFalse(PictureRules.p7ToDolbyVision(true, true, true, settingOn = false))
        assertFalse(PictureRules.p7ToDolbyVision(true, decoderTakesProfile8 = false, converterLoaded = true, settingOn = true))
        assertFalse(PictureRules.p7ToDolbyVision(true, true, converterLoaded = false, settingOn = true))
        assertFalse(PictureRules.p7ToDolbyVision(dolbyVisionTv = false, decoderTakesProfile8 = true, converterLoaded = true, settingOn = true))
        // Off: Profile 7 plays as HDR10, as before.
        assertEquals(listOf("HDR (HDR10)"), labels(p7, dvP7Tv.copy(p7ToDolbyVision = false)))
    }

    @Test fun p7_hdr10Tv_neverOffersConversion() {
        assertEquals(listOf("HDR (HDR10)"), labels(p7, hdrTv.copy(p7ToDolbyVision = true)))
        assertFalse(PictureRules.menu(p7, hdrTv, Delivery.ORIGINAL).visible)
    }

    @Test fun p7_conversionFailure_fallsBackToHdr10() {
        val (next, notice) = PictureRules.afterDolbyVisionFailure(p7, dvP7Tv)!!
        assertEquals("hdr", next.id)
        assertEquals("Dolby Vision didn't start on this TV, so it's playing in HDR10.", notice)
        val m = PictureRules.menu(p7, dvP7Tv, Delivery.ORIGINAL, remembered = "dv", dvFailed = true)
        assertEquals(listOf("HDR (HDR10)"), m.options.map { it.label })
        assertEquals(Decode.BASE_LAYER, m.selected?.decode)
    }

    @Test fun p7_neverConvertedInTranscodesOrCompressedDownloads() {
        assertEquals("HDR (HDR10) 🔒", PictureRules.menu(p7, dvP7Tv, Delivery.TRANSCODE, transcodeLook = Look.HDR10).lock?.label)
        assertEquals("HDR (HDR10) 🔒", PictureRules.menu(p7, dvP7Tv, Delivery.COMPRESSED_DOWNLOAD, transcodeLook = Look.HDR10).lock?.label)
        assertTrue(PictureRules.menu(p7, dvP7Tv, Delivery.TRANSCODE, transcodeLook = Look.HDR10).lock!!.message.contains("Dolby Vision"))
        // Where the original wouldn't be Dolby Vision either, the lock doesn't promise it.
        assertFalse(PictureRules.menu(p7, dvTv, Delivery.TRANSCODE, transcodeLook = Look.HDR10).lock!!.message.contains("Dolby Vision"))
    }

    @Test fun p7_badges() {
        assertEquals(listOf("Dolby Vision", "HDR10"), PictureRules.shownBadges(p7, dvP7Tv))
        assertEquals(listOf("HDR10"), PictureRules.shownBadges(p7, dvTv))
    }
}
