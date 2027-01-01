package tv.plexflix.app.player

import android.app.AlertDialog
import kotlinx.coroutines.CancellationException
import android.os.Handler
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.VideoRendererEventListener
import tv.plexflix.app.ui.showTv
import android.content.Context
import tv.plexflix.app.ui.Palette
import androidx.compose.ui.graphics.toArgb
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.StateListDrawable
import tv.plexflix.app.data.playerBadges
import tv.plexflix.app.data.isAtmos
import tv.plexflix.app.data.hdrBadges
import tv.plexflix.app.BuildConfig
import tv.plexflix.app.data.Decode
import tv.plexflix.app.player.dovi.Dovi
import tv.plexflix.app.player.dovi.DoviExtractorsFactory
import tv.plexflix.app.player.dovi.DoviSession
import tv.plexflix.app.player.dovi.NativeRpuConverter
import tv.plexflix.app.data.Delivery
import tv.plexflix.app.data.FilePicture
import tv.plexflix.app.data.Look
import tv.plexflix.app.data.PictureMenu
import tv.plexflix.app.data.PictureOption
import tv.plexflix.app.data.PictureRules
import tv.plexflix.app.data.Plan4k
import tv.plexflix.app.data.Plex
import tv.plexflix.app.ui.DetailActivity
import tv.plexflix.app.ui.DownloadStarter
import androidx.media3.ui.DefaultTimeBar
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.ClipDrawable
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import androidx.media3.ui.TimeBar
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tv.plexflix.app.App
import tv.plexflix.app.R
import tv.plexflix.app.data.Download
import tv.plexflix.app.data.PlexItem
import tv.plexflix.app.data.PlexMarker
import tv.plexflix.app.data.PlexPart
import tv.plexflix.app.data.PlexStream
import tv.plexflix.app.data.normLanguage
import tv.plexflix.app.data.trackLabel
import tv.plexflix.app.data.chapterLabel
import tv.plexflix.app.data.QUALITIES
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Full-screen playback.
 *
 * Picture and sound: the file is played as-is first ("direct play"). The device's own
 * decoders handle H.265/H.264, HDR10 and Dolby Vision, and surround formats (Dolby
 * Digital Plus, Atmos, DTS, DTS-HD, TrueHD) are passed untouched to the TV/receiver
 * when it reports support. Audio the device can neither pass through nor decode is
 * decoded in software by the bundled FFmpeg decoder. If the file still can't be
 * played, the Plex server converts it.
 *
 * Connection: playback buffers well ahead and retries dropped connections. With
 * "Adjust quality automatically" on, repeated stalls make the app ask the server for
 * a lower-bitrate stream that fits the measured bandwidth, and step back up when the
 * connection recovers. Each change shows a short notice in the corner.
 */
@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {

    private lateinit var app: App
    private lateinit var playerView: PlayerView
    private lateinit var titleView: TextView
    private lateinit var streamInfo: TextView
    private lateinit var topBar: LinearLayout
    private var bottomBar: LinearLayout? = null
    private lateinit var audioButton: TextView
    private lateinit var subtitleButton: TextView
    private lateinit var pictureButton: TextView
    private lateinit var chapterButton: TextView
    private var timeBar: DefaultTimeBar? = null
    /** Where the progress bar's scrubber is while scrubbing, or -1 when not scrubbing. */
    private var scrubPos = -1L
    private var lastChapterJump = 0L
    private lateinit var noticeView: TextView
    /** Shown after playback stopped for want of an answer to "Are you still watching?". */
    private lateinit var sleepView: TextView
    /** Subtitles, drawn here rather than by the player view so they can be restyled and moved. */
    private lateinit var subtitles: SubtitleView
    // Holding left/right: a continuous, speeding-up scrub (see [scrubHeld]).
    private lateinit var scrubView: TextView
    private var scrubbing = false
    private var scrubTarget = 0L
    private var scrubWasPlaying = false
    private var scrubLastEvent = 0L
    private var scrubLastPreview = 0L
    private var scrubHideJob: Job? = null
    private lateinit var skipView: TextView

    /** Shared across player restarts so the bandwidth estimate survives a quality change. */
    private val meter by lazy { DefaultBandwidthMeter.Builder(this).build() }

    private var player: ExoPlayer? = null
    private var item: PlexItem? = null
    private var part: PlexPart? = null
    /** The server's conversion (transcode) session; new each time a converted stream restarts. */
    private var session = UUID.randomUUID().toString()
    /** The playback session the server shows (and Tautulli logs): one per title watched. */
    private var playSession = UUID.randomUUID().toString()
    private var loopJob: Job? = null
    private var localFile: File? = null
    private var chosenAudioId: String? = null
    private var chosenSubtitleId: String? = null
    /** The subtitle picked when playback started (forced, foreign audio, file default), or null for off. */
    private var autoSubtitle: PlexStream? = null
    private var subtitleDecided = false
    private var subtitleApplied = false
    private var userChoseAudio = false
    private var compatChecked = false
    private var badgesShown = false
    private lateinit var badgeRow: LinearLayout
    private var badgeJob: Job? = null
    private var skipAnimator: android.animation.ValueAnimator? = null
    /** Intro/credits whose automatic skip the viewer cancelled with Back. */
    private val skipCancelled = HashSet<Long>()
    private var startJob: Job? = null
    private var noticeJob: Job? = null

    // What is being played
    private var sourceKbps = 0
    private var mustConvert = false // direct play is impossible or switched off
    private var is4k = false
    private var slowOffered = false
    /** Why the current stream is converted by the server (shown with the controls). */
    private var convertReason = ""
    private var triedConvert = false
    private var converting = false // the current stream is converted by the server

    // Picture rules for the title playing (see PictureRules).
    private var picture: FilePicture? = null
    private var pictureMenu: PictureMenu? = null
    private var pictureChoice: PictureOption? = null
    private var delivery = Delivery.ORIGINAL
    /** A 4K HEVC conversion: its picture (HDR10 or SDR) and bitrate; null otherwise. */
    private var uhdStream: Plex.UhdStream? = null
    /** The picture of a compressed 4K download being played. */
    private var compressedLook = Look.SDR
    /** Dolby Vision wouldn't start for this title: HDR is used instead. */
    private var dvFailed = false
    /** Set just before loading the HD copy in place of Dolby Vision-only 4K: why. */
    private var hdRedirect: String? = null
    private var hdReason = PictureRules.P5_TO_HD
    private var measuredKbps = 0
    /** The height the server is really sending, when a 4K conversion was scaled down (0 otherwise). */
    private var shownHeight = 0
    private val codecSelector = PictureCodecSelector()
    private val dolbyVisionDecoders by lazy { PictureCodecSelector.dolbyVisionDecoders() }
    /** This playback's Dolby Vision Profile 7 → 8.1 conversion (see [DoviSession]). */
    private var doviSession: DoviSession? = null
    /** Seconds the player has been ready without showing a frame, while converting. */
    private var noPictureSeconds = 0
    private var firstFrameShown = false
    /** The Picture choice made for each title, by rating key. */
    private val pictureChoices by lazy { getSharedPreferences("picture_choice", MODE_PRIVATE) }
    /** Volume levelling: one leveller for the activity, so a title's level carries across restarts. */
    private val leveller = VolumeLeveller()
    /** Each title's (and show's) measured loudness, so it starts at the right level next time. */
    private val loudnessSaved by lazy { getSharedPreferences("loudness", MODE_PRIVATE) }
    private var levelledKey: String? = null

    private fun loudnessKeys(t: PlexItem): List<String> =
        listOfNotNull(t.ratingKey, t.grandparentRatingKey.ifEmpty { null }?.let { "show:$it" })

    /** Gets the leveller ready for [t]: from its own last level, else its show's. */
    private fun levelFor(t: PlexItem) {
        if (levelledKey == t.ratingKey) return
        saveLoudness()
        levelledKey = t.ratingKey
        val start = loudnessKeys(t).firstNotNullOfOrNull { k -> loudnessSaved.getFloat(k, Float.NaN).takeIf { !it.isNaN() } }
        Log.i("SamFlix", "Volume levelling: ${if (start != null) "starting from %.1f LUFS".format(start) else "measuring"} for ${t.title}")
        leveller.startTitle(start?.toDouble())
    }

    private fun saveLoudness() {
        val key = levelledKey ?: return
        val lufs = leveller.loudness ?: return
        Log.i("SamFlix", "Volume levelling: %.1f LUFS measured, %+.1f dB applied".format(lufs, leveller.gainDb))
        val t = item?.takeIf { it.ratingKey == key }
        val edit = loudnessSaved.edit().putFloat(key, lufs.toFloat())
        t?.grandparentRatingKey?.ifEmpty { null }?.let { edit.putFloat("show:$it", lufs.toFloat()) }
        edit.apply()
    }
    /** The copy of each film (4K or HD) played last on this device, with when. */
    private val lastCopies by lazy { getSharedPreferences("last_copy", MODE_PRIVATE) }

    /**
     * Which copy of [title] to resume: the one played last on this device, unless another
     * copy has been watched since (on another device, say, by the server's record).
     */
    private suspend fun lastCopy(title: PlexItem): String? {
        val copies = try {
            app.plex.editions(title).filter { it.editionTitle == title.editionTitle }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        if (copies.size < 2) return null
        val saved = lastCopies.getString("${title.guid}|${title.editionTitle}", null)?.split('|')
        val savedKey = saved?.getOrNull(0)?.takeIf { k -> copies.any { it.ratingKey == k } }
        val savedAt = saved?.getOrNull(1)?.toLongOrNull() ?: 0L
        val newest = copies.filter { it.viewOffset > 0 }.maxByOrNull { it.lastViewedAt }
        Log.i("SamFlix", "Copies: " + copies.joinToString { "${it.ratingKey} ${it.media.firstOrNull()?.videoResolution} at ${it.viewOffset / 1000}s seen ${it.lastViewedAt}" } + "; played here last: $savedKey")
        return when {
            savedKey != null && (newest == null || newest.ratingKey == savedKey || newest.lastViewedAt < savedAt + 5 * 60_000) -> savedKey
            else -> newest?.ratingKey
        }
    }
    private var maxQuality = 0 // best quality allowed by settings (index into QUALITIES)
    private var quality = 0 // quality in use now; a higher index is a lower quality

    // Connection health
    private var everReady = false
    private var startedAt = 0L
    private var bufferingSince = 0L
    /** "Waiting for the Plex server…" is up for the current stall. */
    private var waitingShown = false
    /** When playback last started buffering mid-film, for any reason (0: it isn't). */
    private var waitingSince = 0L
    private var ignoreBufferingUntil = 0L
    private val stalls = ArrayList<Long>()
    private var lastShift = 0L
    private var failedQuality = -1
    private var failedAt = 0L
    private var retries = 0
    private var steadySeconds = 0

    // Intro / credits
    private var activeMarker: PlexMarker? = null
    private val autoSkipped = HashSet<Long>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as App
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val dp = resources.displayMetrics.density

        playerView = (layoutInflater.inflate(R.layout.player_view, null) as PlayerView).apply {
            setBackgroundColor(Color.BLACK)
            setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
            setShowSubtitleButton(true)
            setShowNextButton(false)
            setShowPreviousButton(false)
            controllerShowTimeoutMs = 4000
            controllerHideOnTouch = true
            controllerAutoShow = false
            keepScreenOn = true
        }
        playerView.subtitleView?.visibility = View.GONE
        subtitles = SubtitleView(this)
        styleSubtitles(subtitles)

        titleView = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setShadowLayer(8f, 0f, 1f, Color.BLACK)
            maxLines = 1
        }
        streamInfo = TextView(this).apply {
            setTextColor(Color.argb(200, 255, 255, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setShadowLayer(6f, 0f, 1f, Color.BLACK)
            maxLines = 1
        }
        styleControls(dp)
        audioButton = trackButton(dp, "Audio") { chooseAudio() }
        subtitleButton = trackButton(dp, "Subtitles") { chooseSubtitles() }
        pictureButton = trackButton(dp, "Picture") { choosePicture() }.apply { visibility = View.GONE }
        chapterButton = trackButton(dp, "Chapters") { chooseChapter() }.apply { visibility = View.GONE }
        for (b in listOf(chapterButton, pictureButton, audioButton, subtitleButton)) b.id = View.generateViewId()
        // Title across the top; shown with the controls.
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((48 * dp).toInt(), (26 * dp).toInt(), (48 * dp).toInt(), 0)
            addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
            addView(streamInfo, LinearLayout.LayoutParams(-2, -2))
            visibility = View.GONE
        }
        // Audio and Subtitles buttons sit in the bottom-right corner of the controls, in
        // place of the player's own subtitle and settings icons.
        val controlsRight = playerView.findViewById<ViewGroup>(androidx.media3.ui.R.id.exo_basic_controls)
        if (controlsRight != null) {
            playerView.findViewById<View>(androidx.media3.ui.R.id.exo_subtitle)?.let { controlsRight.removeView(it) }
            playerView.findViewById<View>(androidx.media3.ui.R.id.exo_settings)?.let { controlsRight.removeView(it) }
            setShowSubtitleButtonOff()
            fun params() = LinearLayout.LayoutParams(-2, -2).apply {
                gravity = Gravity.CENTER_VERTICAL
                marginStart = (8 * dp).toInt()
                marginEnd = (4 * dp).toInt()
            }
            controlsRight.addView(chapterButton, params())
            controlsRight.addView(pictureButton, params())
            controlsRight.addView(audioButton, params())
            controlsRight.addView(subtitleButton, params())
        } else {
            // Fallback if the control layout ever changes: a bar of our own, bottom right.
            bottomBar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(chapterButton, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (10 * dp).toInt() })
                addView(pictureButton, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (10 * dp).toInt() })
                addView(audioButton)
                addView(subtitleButton, LinearLayout.LayoutParams(-2, -2).apply { marginStart = (10 * dp).toInt() })
                visibility = View.GONE
            }
        }
        // Previous and next episode, at the left and right of the controls, half-way down.
        // Part of the controls, so they come and go with them (and using them keeps them up);
        // each is hidden when there's no such episode.
        prevButton = episodeButton(dp, forward = false)
        nextButton = episodeButton(dp, forward = true)
        val controller = playerView.findViewById<ViewGroup>(androidx.media3.ui.R.id.exo_controller)
        val side = (40 * dp).toInt()
        controller?.addView(prevButton, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.START).apply { marginStart = side })
        controller?.addView(nextButton, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.END).apply { marginEnd = side })
        noticeView = chip(dp).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f) }
        sleepView = chip(dp).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            gravity = Gravity.CENTER
            text = "Stopped because no one answered.\nPress OK to keep watching."
            visibility = View.GONE
        }
        scrubView = chip(dp).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding((22 * dp).toInt(), (10 * dp).toInt(), (22 * dp).toInt(), (10 * dp).toInt())
            visibility = View.GONE
        }
        skipView = skipPrompt(dp)
        // Format badges (4K, HD, Dolby Vision, Atmos...) shown briefly when playback starts.
        badgeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
        }
        // Scrubbing moves 10 seconds per press, not a twentieth of the film.
        timeBar = playerView.findViewById(androidx.media3.ui.R.id.exo_progress)
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            Log.d("SamFlix", "Player focus: " + when {
                now == null -> "none"
                now is TextView && now.text.isNotEmpty() -> now.text
                now.id != View.NO_ID -> runCatching { resources.getResourceEntryName(now.id) }.getOrDefault(now.javaClass.simpleName)
                else -> now.javaClass.simpleName
            })
        }
        // Down from the play button reaches the progress bar (for scrubbing) before the
        // buttons in the corner; otherwise focus jumped straight past it.
        timeBar?.let { bar ->
            bar.isFocusable = true
            for (id in intArrayOf(
                androidx.media3.ui.R.id.exo_play_pause, androidx.media3.ui.R.id.exo_rew_with_amount, androidx.media3.ui.R.id.exo_ffwd_with_amount,
            )) playerView.findViewById<View>(id)?.nextFocusDownId = bar.id
            bar.nextFocusDownId = audioButton.id
            bar.nextFocusUpId = androidx.media3.ui.R.id.exo_play_pause
            for (b in listOf(chapterButton, pictureButton, audioButton, subtitleButton)) b.nextFocusUpId = bar.id
        }
        timeBar?.addListener(object : TimeBar.OnScrubListener {
            override fun onScrubStart(timeBar: TimeBar, position: Long) { scrubPos = position }
            override fun onScrubMove(timeBar: TimeBar, position: Long) { scrubPos = position }
            override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) { scrubPos = -1L }
        })
        playerView.findViewById<DefaultTimeBar>(androidx.media3.ui.R.id.exo_progress)?.apply {
            setKeyTimeIncrement(10_000)
            setAdMarkerColor(Color.argb(230, 255, 255, 255))
            setPlayedAdMarkerColor(Color.argb(150, 255, 255, 255))
        }
        playerView.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility ->
                topBar.visibility = visibility
                bottomBar?.visibility = visibility
                if (visibility == View.VISIBLE) {
                    badgeRow.visibility = View.GONE
                    // Controls always open on play/pause (down from there is the progress bar).
                    // Some devices (Fire TV) otherwise put focus on the first button in the
                    // corner, from where down goes nowhere.
                    playerView.post {
                        val playPause = playerView.findViewById<View>(androidx.media3.ui.R.id.exo_play_pause)
                        val inControls = currentFocus?.let { it === timeBar || it === playPause || isDescendant(it, playerView) } == true
                        if (!inControls || currentFocus in listOf(chapterButton, pictureButton, audioButton, subtitleButton)) playPause?.requestFocus()
                    }
                }
                placeSubtitles(visibility == View.VISIBLE)
            }
        )

        val margin = (28 * dp).toInt()
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        root.addView(playerView, FrameLayout.LayoutParams(-1, -1))
        root.addView(subtitles, FrameLayout.LayoutParams(-1, -1))
        root.addView(topBar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        root.addView(badgeRow, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
            setMargins((40 * dp).toInt(), (30 * dp).toInt(), margin, margin)
        })
        bottomBar?.let {
            root.addView(it, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                setMargins(margin, margin, (24 * dp).toInt(), (64 * dp).toInt())
            })
        }
        root.addView(scrubView, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = (118 * dp).toInt()
        })
        root.addView(noticeView, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
            setMargins(margin, (76 * dp).toInt(), margin, margin)
        })
        root.addView(skipView, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
            setMargins(margin, margin, (48 * dp).toInt(), (72 * dp).toInt())
        })
        root.addView(sleepView, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        setContentView(root)

        val url = intent.getStringExtra(EXTRA_URL)
        val ratingKey = intent.getStringExtra(EXTRA_KEY)
        when {
            url != null -> {
                titleView.text = intent.getStringExtra(EXTRA_TITLE).orEmpty()
                startPlayer(MediaItem.fromUri(url), 0)
            }
            ratingKey != null -> lifecycleScope.launch { load(ratingKey, intent.getBooleanExtra(EXTRA_RESUME, true), pickCopy = true) }
            else -> finish()
        }
    }

    /** Remote-focusable button in the player's top bar. White when selected. */
    /**
     * Gives the stock controls a cleaner look: a soft shade at the top and bottom instead
     * of a flat grey veil, a progress bar in the app's accent colour, larger time text,
     * and a round highlight (rather than a square box) on the selected button.
     */
    private fun styleControls(dp: Float) {
        playerView.findViewById<View>(androidx.media3.ui.R.id.exo_controls_background)?.background =
            GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.argb(170, 0, 0, 0), Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(225, 0, 0, 0)),
            )
        playerView.findViewById<View>(androidx.media3.ui.R.id.exo_bottom_bar)?.setBackgroundColor(Color.TRANSPARENT)
        val accent = Palette.Accent.toArgb()
        playerView.findViewById<DefaultTimeBar>(androidx.media3.ui.R.id.exo_progress)?.apply {
            setPlayedColor(accent)
            setScrubberColor(accent)
            setBufferedColor(Color.argb(110, 255, 255, 255))
            setUnplayedColor(Color.argb(60, 255, 255, 255))
        }
        for (id in intArrayOf(androidx.media3.ui.R.id.exo_position, androidx.media3.ui.R.id.exo_duration)) {
            playerView.findViewById<TextView>(id)?.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        }
        for (id in intArrayOf(
            androidx.media3.ui.R.id.exo_play_pause, androidx.media3.ui.R.id.exo_rew_with_amount, androidx.media3.ui.R.id.exo_ffwd_with_amount,
        )) {
            playerView.findViewById<View>(id)?.background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.argb(80, 255, 255, 255))
                })
                addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
            }
        }
    }

    /** The player's own subtitle icon is replaced by the Subtitles button. */
    private fun setShowSubtitleButtonOff() = playerView.setShowSubtitleButton(false)

    // ------------------------------------------------------------ previous / next episode

    private lateinit var prevButton: TextView
    private lateinit var nextButton: TextView
    private var prevEpisode: PlexItem? = null
    private var nextEpisode: PlexItem? = null
    /** The show's episodes, kept while its episodes play one after another. */
    private var showEpisodes: Pair<String, List<PlexItem>>? = null

    private fun episodeButton(dp: Float, forward: Boolean) = TextView(this).apply {
        id = View.generateViewId()
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        gravity = if (forward) Gravity.END else Gravity.START
        setPadding((16 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt(), (10 * dp).toInt())
        maxWidth = (260 * dp).toInt()
        isFocusable = true
        isClickable = true
        visibility = View.GONE
        val shape = GradientDrawable().apply { cornerRadius = 10 * dp }
        background = shape
        fun paint(focused: Boolean) {
            shape.setColor(if (focused) Color.WHITE else Color.argb(110, 0, 0, 0))
            shape.setStroke((1 * dp).toInt(), if (focused) Color.WHITE else Color.argb(90, 255, 255, 255))
            setTextColor(if (focused) Color.BLACK else Color.WHITE)
        }
        paint(false)
        setOnFocusChangeListener { _, focused -> paint(focused) }
        setOnClickListener { (if (forward) nextEpisode else prevEpisode)?.let(::switchEpisode) }
    }

    /** Shows each button with the episode it goes to, or hides it when there's none. */
    private fun showEpisodeButtons() {
        if (!::prevButton.isInitialized) return
        for ((button, ep, forward) in listOf(Triple(prevButton, prevEpisode, false), Triple(nextButton, nextEpisode, true))) {
            if (ep == null) {
                if (button.hasFocus()) playerView.findViewById<View>(androidx.media3.ui.R.id.exo_play_pause)?.requestFocus()
                button.visibility = View.GONE
                continue
            }
            val heading = if (forward) "Next episode  ›" else "‹  Previous episode"
            val detail = "${ep.episodeLabel}  ${ep.title}".trim()
            button.text = android.text.SpannableStringBuilder().apply {
                append(heading, android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0)
                append("\n")
                val start = length
                append(detail)
                setSpan(android.text.style.RelativeSizeSpan(0.85f), start, length, 0)
            }
            button.maxLines = 2
            button.ellipsize = android.text.TextUtils.TruncateAt.END
            button.visibility = View.VISIBLE
        }
    }

    /**
     * Finds the episodes either side of [current]: from the server, or, without one, among
     * the downloads. Specials (season 0) only count when watching a special.
     */
    private fun findNeighbours(current: PlexItem) {
        prevEpisode = null
        nextEpisode = null
        showEpisodeButtons()
        if (!current.isEpisode || current.grandparentRatingKey.isEmpty()) return
        lifecycleScope.launch {
            val show = current.grandparentRatingKey
            val all = showEpisodes?.takeIf { it.first == show }?.second
                ?: (if (offline || app.offline) null else try {
                    app.plex.allEpisodes(show).also { showEpisodes = show to it }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                })
                ?: downloadedEpisodes(show)
            if (item?.ratingKey != current.ratingKey) return@launch
            val order = compareBy<PlexItem>({ it.parentIndex }, { it.index })
            val candidates = all.filter { it.ratingKey != current.ratingKey && (current.parentIndex == 0 || it.parentIndex != 0) }
            prevEpisode = candidates.filter { order.compare(it, current) < 0 }.maxWithOrNull(order)
            nextEpisode = candidates.filter { order.compare(it, current) > 0 }.minWithOrNull(order)
            showEpisodeButtons()
        }
    }

    /** The show's downloaded episodes, with their saved details. */
    private suspend fun downloadedEpisodes(show: String): List<PlexItem> {
        val keys = app.downloads.items.filter { it.state == Download.DONE }.map { it.ratingKey }
        return withContext(Dispatchers.IO) {
            keys.mapNotNull { app.plex.offlineMetadata(it) }.filter { it.isEpisode && it.grandparentRatingKey == show }
        }
    }

    /** Previous / Next pressed: report where this one got to and play that one. */
    private fun switchEpisode(to: PlexItem) {
        Log.i("SamFlix", "Episode button: ${to.episodeLabel} ${to.title}")
        report("stopped")
        player?.pause() // the one being left doesn't carry on while the next loads
        lastInteraction = SystemClock.elapsedRealtime()
        playerView.hideController()
        lifecycleScope.launch { load(to.ratingKey, resume = true) }
    }

    private fun trackButton(dp: Float, label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setPadding((12 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
        isFocusable = true
        isClickable = true
        val shape = GradientDrawable().apply { cornerRadius = 6 * dp }
        background = shape
        fun paint(focused: Boolean) {
            shape.setColor(if (focused) Color.WHITE else Color.argb(90, 255, 255, 255))
            setTextColor(if (focused) Color.BLACK else Color.WHITE)
        }
        paint(false)
        setOnFocusChangeListener { _, focused ->
            paint(focused)
            // Keep the controls up while one of these buttons is selected.
        }
        setOnClickListener { onClick() }
    }

    // ------------------------------------------------------------ audio and subtitle tracks

    private class TrackOption(val label: String, val group: Tracks.Group, val index: Int)

    private fun trackOptions(type: Int): List<TrackOption> {
        val groups = player?.currentTracks?.groups?.filter { it.type == type }.orEmpty()
        return groups.flatMap { g ->
            (0 until g.length).filter { g.isTrackSupported(it) }.map { i -> TrackOption(describe(g.getTrackFormat(i)), g, i) }
        }
    }

    /**
     * The Plex stream behind a player track, so the menus can use Plex's names. Sidecar
     * subtitles carry their Plex id; tracks inside the file come in the same order as
     * Plex lists them. Null when they can't be lined up.
     */
    private fun plexStreamFor(type: Int, options: List<TrackOption>, o: TrackOption): PlexStream? {
        val file = part ?: return null
        val streamType = if (type == C.TRACK_TYPE_AUDIO) 2 else 3
        fun id(t: TrackOption) = t.group.getTrackFormat(t.index).id.orEmpty()
        if (id(o).contains(SIDECAR)) return file.streams.firstOrNull { it.streamType == streamType && it.id == id(o).substringAfterLast(SIDECAR) }
        val plexInFile = file.streams.filter { it.streamType == streamType && it.key.isNullOrEmpty() }
        val inFile = options.filter { !id(it).contains(SIDECAR) }
        val format = o.group.getTrackFormat(o.index)
        if (type != C.TRACK_TYPE_AUDIO) {
            if (plexInFile.size != inFile.size) return null
            return plexInFile.getOrNull(inFile.indexOf(o))
        }
        // Audio: the positions only count when the codec agrees too. Otherwise a track the
        // player leaves out (or orders differently) shifts the names, and the menu ticks a
        // TrueHD name against the Dolby Digital track that is really playing.
        val byPosition = if (plexInFile.size == inFile.size) plexInFile.getOrNull(inFile.indexOf(o)) else null
        if (byPosition != null && sameAudio(byPosition, format)) return byPosition
        val matches = plexInFile.filter { sameAudio(it, format) }
        return matches.singleOrNull()
            ?: matches.filter { s -> format.channelCount <= 0 || s.channels == format.channelCount }.singleOrNull()
    }

    /** Whether a Plex audio stream and a player track are the same codec (and language, when both say). */
    private fun sameAudio(s: PlexStream, f: Format): Boolean {
        val codec = when (f.sampleMimeType) {
            MimeTypes.AUDIO_TRUEHD -> setOf("truehd")
            MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> setOf("eac3")
            MimeTypes.AUDIO_AC3 -> setOf("ac3")
            MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_EXPRESS -> setOf("dca", "dts")
            MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_DTS_X -> setOf("dca", "dts", "dca-ma", "dts-hd")
            MimeTypes.AUDIO_AAC -> setOf("aac")
            MimeTypes.AUDIO_FLAC -> setOf("flac")
            MimeTypes.AUDIO_OPUS -> setOf("opus")
            MimeTypes.AUDIO_VORBIS -> setOf("vorbis")
            MimeTypes.AUDIO_MPEG -> setOf("mp3")
            else -> return true
        }
        if (s.codec.lowercase() !in codec) return false
        val lang = f.language?.takeIf { it != "und" }?.substringBefore('-')
        val plexLang = s.languageTag.takeIf { it.isNotEmpty() }?.substringBefore('-')
        if (lang == null || plexLang == null) return true
        fun iso3(t: String) = runCatching { Locale.forLanguageTag(t).isO3Language }.getOrDefault(t)
        return iso3(lang) == iso3(plexLang)
    }

    private fun describe(f: Format): String {
        val language = f.language?.takeIf { it != "und" }?.let { Locale.forLanguageTag(it).displayLanguage }.orEmpty()
        val codec = when (f.sampleMimeType) {
            MimeTypes.AUDIO_TRUEHD -> "Dolby TrueHD"
            MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "Dolby Digital+"
            MimeTypes.AUDIO_AC3 -> "Dolby Digital"
            MimeTypes.AUDIO_DTS -> "DTS"
            MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_DTS_EXPRESS, MimeTypes.AUDIO_DTS_X -> "DTS-HD"
            MimeTypes.AUDIO_AAC -> "AAC"
            MimeTypes.AUDIO_FLAC -> "FLAC"
            else -> ""
        }
        val channels = when (f.channelCount) {
            1 -> "Mono"
            2 -> "Stereo"
            6 -> "5.1"
            8 -> "7.1"
            else -> ""
        }
        val name = f.label?.takeIf { it.isNotBlank() && !it.equals(language, true) }.orEmpty()
        val forced = if (f.selectionFlags and C.SELECTION_FLAG_FORCED != 0) "Forced" else ""
        return listOf(language.ifEmpty { if (name.isEmpty()) "Unknown" else "" }, name, codec, channels, forced)
            .filter { it.isNotEmpty() }.joinToString("  ·  ")
    }

    private fun pick(title: String, labels: List<String>, checked: Int, onPick: (Int) -> Unit) {
        AlertDialog.Builder(this).setTitle(title)
            .setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, which ->
                dialog.dismiss()
                onPick(which)
            }
            .show()
    }

    private fun chooseAudio() {
        val p = player ?: return
        val file = part
        if (converting && file != null) {
            // A converted stream carries one audio track; the server is told which to use.
            val streams = file.streams.filter { it.streamType == 2 }
            if (streams.isEmpty()) return
            val inUse = chosenAudioId ?: streams.firstOrNull { s -> s.selected }?.id ?: streams.first().id
            val current = streams.indexOfFirst { it.id == inUse }
            pick("Audio", streams.map { trackLabel(it) }, current) { which ->
                val chosen = streams[which]
                if (which == current) return@pick
                confirmUnsupportedAudio(codecName(chosen.codec), byServer = true) {
                    chosenAudioId = chosen.id
                    val position = player?.currentPosition ?: p.currentPosition
                    lifecycleScope.launch {
                        app.plex.selectStream(file.id, audioStreamId = chosen.id)
                        restartAt(position)
                    }
                }
            }
            return
        }
        val options = trackOptions(C.TRACK_TYPE_AUDIO)
        if (options.isEmpty()) return
        // Plex's own track names are clearer; use them when they line up one-to-one.
        val labels = options.map { o -> plexStreamFor(C.TRACK_TYPE_AUDIO, options, o)?.let(::trackLabel) ?: o.label }
        Log.i("SamFlix", "Audio choices: ${labels.joinToString(" | ")}")
        pick("Audio", labels, options.indexOfFirst { it.group.isTrackSelected(it.index) }) { which ->
            val o = options[which]
            val format = o.group.getTrackFormat(o.index)
            val output = AudioCapabilities.getCapabilities(this, AudioAttributes.DEFAULT, null)
            val playsAsIs = app.prefs.passthrough && output.isPassthroughPlaybackSupported(format, AudioAttributes.DEFAULT)
            val apply = {
                userChoseAudio = true
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .setOverrideForType(TrackSelectionOverride(o.group.mediaTrackGroup, o.index)).build()
            }
            val name = losslessName(format.sampleMimeType)
            if (name != null && !playsAsIs) confirmUnsupportedAudio(name, byServer = false, apply) else apply()
        }
    }

    /** Plex's codec name for the lossless formats TVs can't play themselves (null for the rest). */
    private fun codecName(codec: String): String? = when (codec.lowercase()) {
        "truehd" -> "Dolby TrueHD"
        "dca", "dts" -> "DTS"
        "dca-ma", "dts-hd" -> "DTS-HD"
        else -> null
    }

    private fun losslessName(mime: String?): String? = when (mime) {
        MimeTypes.AUDIO_TRUEHD -> "Dolby TrueHD"
        MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_EXPRESS -> "DTS"
        MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_DTS_X -> "DTS-HD"
        else -> null
    }

    /**
     * Warns before switching to audio the device can't play as it is ([format] non-null),
     * which then has to be converted: by the server for a converted stream, or by this
     * device otherwise. Runs [then] straight away for any other track.
     */
    private fun confirmUnsupportedAudio(format: String?, byServer: Boolean, then: () -> Unit) {
        if (format == null) return then()
        Log.i("SamFlix", "Warning before switching to unsupported audio: $format (converted by ${if (byServer) "server" else "device"})")
        val where = if (byServer) {
            "the Plex server will convert it to Dolby Digital Plus while you watch. That takes more work on the server, " +
                "and the full lossless sound${if (format == "Dolby TrueHD") " and Atmos" else ""} won't come through."
        } else {
            "it will be converted on this device. The full lossless sound${if (format == "Dolby TrueHD") " and Atmos" else ""} won't come through."
        }
        AlertDialog.Builder(this)
            .setTitle("$format isn't supported here")
            .setMessage("This device can't play $format audio, so $where")
            .setPositiveButton("Use it anyway") { _, _ -> then() }
            .setNegativeButton("Cancel", null)
            .showTv()
    }

    private fun chooseSubtitles() {
        val p = player ?: return
        val file = part
        if (converting && file != null) {
            val streams = file.streams.filter { it.streamType == 3 }
            val selectedId = chosenSubtitleId ?: autoSubtitle?.id ?: "0"
            pick("Subtitles", listOf("Off") + streams.map { trackLabel(it) }, streams.indexOfFirst { it.id == selectedId } + 1) { which ->
                val chosen = if (which == 0) null else streams[which - 1]
                val id = chosen?.id ?: "0"
                chosenSubtitleId = id
                if (!burning && (chosen == null || fromOpenSubtitles(chosen))) {
                    // Nothing burnt into the picture: switch the drawn subtitle, no restart.
                    lifecycleScope.launch { app.plex.selectStream(file.id, subtitleStreamId = id) }
                    if (chosen == null) {
                        stopDrawnSubtitle()
                    } else {
                        drawOpenSubtitles(chosen) {
                            mustBurn += chosen.id
                            player?.let { restartAt(it.currentPosition) }
                        }
                    }
                    Log.i("SamFlix", "Subtitles: switched to ${chosen?.title ?: "off"} without restarting")
                    return@pick
                }
                val position = p.currentPosition
                lifecycleScope.launch {
                    app.plex.selectStream(file.id, subtitleStreamId = id)
                    restartAt(position)
                }
            }
            return
        }
        val options = trackOptions(C.TRACK_TYPE_TEXT)
        val off = p.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
        val current = if (off) 0 else options.indexOfFirst { it.group.isTrackSelected(it.index) } + 1
        val labels = options.map { o -> plexStreamFor(C.TRACK_TYPE_TEXT, options, o)?.let(::trackLabel) ?: o.label }
        Log.i("SamFlix", "Subtitle choices: ${labels.joinToString(" | ")}")
        pick("Subtitles", listOf("Off") + labels, current) { which ->
            subtitleApplied = true
            val params = p.trackSelectionParameters.buildUpon()
            val stream = if (which == 0) null else plexStreamFor(C.TRACK_TYPE_TEXT, options, options[which - 1])
            if (stream != null && isPictureSubtitle(stream) && fromOpenSubtitles(stream)) {
                p.trackSelectionParameters = params.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
                val o = options[which - 1]
                drawOpenSubtitles(stream) {
                    player?.let { pl ->
                        pl.trackSelectionParameters = pl.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                            .setOverrideForType(TrackSelectionOverride(o.group.mediaTrackGroup, o.index)).build()
                    }
                }
                return@pick
            }
            stopDrawnSubtitle()
            if (which == 0) {
                params.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            } else {
                val o = options[which - 1]
                params.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .setOverrideForType(TrackSelectionOverride(o.group.mediaTrackGroup, o.index))
            }
            p.trackSelectionParameters = params.build()
        }
    }

    /**
     * Files with a TrueHD or DTS track usually carry a Dolby Digital or AAC track next to
     * it for equipment that can't take the lossless one. If the TV or receiver doesn't
     * accept the selected lossless format, switch to that compatibility track.
     */
    private fun preferCompatibleAudio(tracks: Tracks) {
        if (compatChecked || converting || userChoseAudio) return
        val groups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        if (groups.isEmpty()) return
        compatChecked = true
        val all = groups.flatMap { g -> (0 until g.length).filter { g.isTrackSupported(it) }.map { g to it } }
        val selected = all.firstOrNull { (g, i) -> g.isTrackSelected(i) } ?: return
        val format = selected.first.getTrackFormat(selected.second)
        val lossless = format.sampleMimeType in setOf(
            MimeTypes.AUDIO_TRUEHD, MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_DTS_EXPRESS, MimeTypes.AUDIO_DTS_X,
        )
        if (!lossless) return
        val output = AudioCapabilities.getCapabilities(this, AudioAttributes.DEFAULT, null)
        if (app.prefs.passthrough && output.isPassthroughPlaybackSupported(format, AudioAttributes.DEFAULT)) return

        fun rank(mime: String?) = when (mime) {
            MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> 0
            MimeTypes.AUDIO_AC3 -> 1
            MimeTypes.AUDIO_OPUS -> 2
            MimeTypes.AUDIO_AAC -> 3
            MimeTypes.AUDIO_FLAC -> 4
            MimeTypes.AUDIO_VORBIS -> 5
            MimeTypes.AUDIO_MPEG -> 6
            else -> -1
        }
        val fallback = all.filter { (g, i) -> rank(g.getTrackFormat(i).sampleMimeType) >= 0 }
            .sortedWith(
                compareBy<Pair<Tracks.Group, Int>>(
                    { (g, i) -> if (g.getTrackFormat(i).language == format.language) 0 else 1 },
                    { (g, i) -> if (isCommentary(g.getTrackFormat(i).label)) 1 else 0 },
                    { (g, i) -> rank(g.getTrackFormat(i).sampleMimeType) },
                    { (g, i) -> -g.getTrackFormat(i).channelCount },
                )
            ).firstOrNull() ?: return
        val chosen = fallback.first.getTrackFormat(fallback.second)
        Log.i("SamFlix", "Audio: output can't take ${format.sampleMimeType}; using ${chosen.sampleMimeType} track instead")
        player?.let { p ->
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                .setOverrideForType(TrackSelectionOverride(fallback.first.mediaTrackGroup, fallback.second)).build()
        }
        // Remember the choice by its position, so a converted stream (if it comes to that) uses the same track.
        val audioIndex = groups.flatMap { g -> (0 until g.length).map { g to it } }.indexOf(fallback)
        val plexAudio = part?.streams?.filter { it.streamType == 2 && it.key.isNullOrEmpty() }.orEmpty()
        chosenAudioId = plexAudio.getOrNull(audioIndex)?.takeIf { sameAudio(it, chosen) }?.id
            ?: plexAudio.filter { sameAudio(it, chosen) }.let { m -> m.singleOrNull() ?: m.firstOrNull { it.channels == chosen.channelCount } }?.id
            ?: chosenAudioId
    }

    /**
     * The intro/credits prompt. When a skip is automatic, the bar behind the text fills
     * up as a countdown (like the Plex app) and the skip happens when it is full.
     */
    private fun skipPrompt(dp: Float) = TextView(this).apply {
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        val base = GradientDrawable().apply { setColor(Color.argb(215, 20, 20, 24)); cornerRadius = 8 * dp }
        val fill = ClipDrawable(
            GradientDrawable().apply { setColor(Color.argb(120, 255, 255, 255)); cornerRadius = 8 * dp },
            Gravity.START, ClipDrawable.HORIZONTAL,
        )
        background = LayerDrawable(arrayOf(base, fill))
        fill.level = 0
        setPadding((16 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt(), (10 * dp).toInt())
        // One width for "Skip intro" and the countdown, so the box doesn't jump in size.
        minWidth = (210 * dp).toInt()
        gravity = Gravity.CENTER
        visibility = View.GONE
    }

    private fun setSkipProgress(fraction: Float) {
        ((skipView.background as? LayerDrawable)?.getDrawable(1) as? ClipDrawable)?.level = (fraction.coerceIn(0f, 1f) * 10_000).toInt()
    }

    /** One small outlined badge, like PM4K's. */
    private fun badge(text: String, dp: Float) = TextView(this).apply {
        this.text = text
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        background = GradientDrawable().apply {
            setColor(Color.argb(140, 0, 0, 0))
            setStroke((1.2f * dp).toInt().coerceAtLeast(1), Color.argb(220, 255, 255, 255))
            cornerRadius = 4 * dp
        }
        setPadding((7 * dp).toInt(), (2 * dp).toInt(), (7 * dp).toInt(), (2 * dp).toInt())
    }

    /** Shows what is actually playing (picture and the audio track in use) for a few seconds. */
    private fun showBadges(tracks: Tracks) {
        if (badgesShown || !app.prefs.playerBadges) return
        val current = item ?: return
        val audio = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
            .firstNotNullOfOrNull { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it) } }
        badgesShown = true
        // The picture as it will really be shown: Dolby Vision only on a Dolby Vision
        // setup, otherwise the HDR10/HLG picture in the file; nothing for a converted stream.
        val videoStream = part?.streams?.firstOrNull { it.streamType == 1 }
        val hdr = when {
            uhdStream != null -> uhdStream?.look?.badge
            delivery == Delivery.COMPRESSED_DOWNLOAD -> compressedLook.badge
            converting || videoStream == null -> null
            // Dolby Vision from Profile 7 only once the converted track is really playing.
            pictureChoice?.decode == Decode.CONVERT_TO_81 && doviSession?.converting != true -> Look.HDR10.badge
            else -> pictureChoice?.look?.badge
        }?.ifEmpty { null }
        // A conversion scaled below 4K is labelled with the size really sent, not the file's.
        val video = current.playerBadges().filter { it != "Atmos" && it != "7.1" && it != "5.1" }
            .map { if (it == "4K" && shownHeight in 1..1599) "${shownHeight}p" else it } + listOfNotNull(hdr)
        val sound = ArrayList<String>()
        // Audio as a codec badge (EAC3, TrueHD+Atmos, AAC...) plus its channel layout.
        val plexAudio = part?.streams?.filter { it.streamType == 2 }
            ?.firstOrNull { it.id == chosenAudioId } ?: part?.streams?.firstOrNull { it.streamType == 2 && it.selected }
        val codec = if (audio != null && !converting) {
            when (audio.sampleMimeType) {
                MimeTypes.AUDIO_TRUEHD -> "TrueHD"
                MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "EAC3"
                MimeTypes.AUDIO_AC3 -> "AC3"
                MimeTypes.AUDIO_DTS -> "DTS"
                MimeTypes.AUDIO_DTS_HD -> "DTS-HD"
                MimeTypes.AUDIO_DTS_X -> "DTS:X"
                MimeTypes.AUDIO_AAC -> "AAC"
                MimeTypes.AUDIO_FLAC -> "FLAC"
                MimeTypes.AUDIO_OPUS -> "Opus"
                else -> plexAudio?.codec?.let(::audioCodecName).orEmpty()
            }
        } else {
            // A converted stream copies the chosen track when it can; name the track.
            plexAudio?.codec?.let(::audioCodecName).orEmpty()
        }
        val atmos = audio?.sampleMimeType == MimeTypes.AUDIO_E_AC3_JOC ||
            (plexAudio?.isAtmos == true && codec in setOf("TrueHD", "EAC3"))
        if (codec.isNotEmpty()) sound.add(if (atmos) "$codec+Atmos" else codec)
        val channels = if (audio != null && !converting) audio.channelCount else plexAudio?.channels ?: 0
        when (channels) { 8 -> sound.add("7.1"); 6 -> sound.add("5.1"); 2 -> sound.add("2.0") }
        val labels = video + sound + listOfNotNull(if (localFile != null) "Downloaded" else null)
        if (labels.isEmpty()) return
        val dp = resources.displayMetrics.density
        badgeRow.removeAllViews()
        labels.forEach { label ->
            badgeRow.addView(badge(label, dp), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (6 * dp).toInt() })
        }
        if (playerView.isControllerFullyVisible) return
        badgeRow.alpha = 0f
        badgeRow.visibility = View.VISIBLE
        badgeRow.animate().alpha(1f).setDuration(250).start()
        badgeJob?.cancel()
        badgeJob = lifecycleScope.launch {
            delay(5000)
            badgeRow.animate().alpha(0f).setDuration(400).withEndAction { badgeRow.visibility = View.GONE }.start()
        }
    }

    private fun audioCodecName(plexCodec: String): String = when (plexCodec.lowercase()) {
        "truehd" -> "TrueHD"
        "eac3" -> "EAC3"
        "ac3" -> "AC3"
        "dca", "dts" -> "DTS"
        "dca-ma" -> "DTS-HD MA"
        "aac" -> "AAC"
        "flac" -> "FLAC"
        "opus" -> "Opus"
        "mp3" -> "MP3"
        "" -> ""
        else -> plexCodec.uppercase()
    }

    /** Small rounded label used for the corner notice. */
    private fun chip(dp: Float) = TextView(this).apply {
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply {
            setColor(Color.argb(215, 20, 20, 24))
            cornerRadius = 8 * dp
        }
        setPadding((14 * dp).toInt(), (9 * dp).toInt(), (14 * dp).toInt(), (9 * dp).toInt())
        visibility = View.GONE
    }

    private fun styleSubtitles(view: SubtitleView?) {
        view ?: return
        val prefs = app.prefs
        val scale = when (prefs.subtitleSize) {
            0 -> 0.75f
            2 -> 1.3f
            3 -> 1.65f
            else -> 1f
        }
        view.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * scale)
        view.setApplyEmbeddedStyles(true)
        // "One colour only" also puts a dark box behind the text, for the clearest contrast.
        val box = prefs.subtitleBackground || prefs.subtitleColourBlind == 3
        view.setStyle(
            CaptionStyleCompat(
                SubtitleStyle.colour(prefs.subtitleColour),
                if (box) Color.argb(190, 0, 0, 0) else Color.TRANSPARENT,
                Color.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                Color.BLACK,
                SubtitleStyle.typeface(this, prefs.subtitleFont),
            )
        )
        placeSubtitles(false)
    }

    /** Keeps subtitles clear of the controls while they're up. */
    private fun placeSubtitles(controlsUp: Boolean) {
        if (!::subtitles.isInitialized) return
        val top = app.prefs.subtitlePosition == 2
        subtitles.setBottomPaddingFraction(
            if (controlsUp && !top) 0.24f else SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION
        )
        val dp = resources.displayMetrics.density
        subtitles.setPadding(0, if (controlsUp && top) (84 * dp).toInt() else (12 * dp).toInt(), 0, 0)
    }

    private fun showCues(cues: List<Cue>) {
        subtitles.setCues(SubtitleStyle.adjust(cues, app.prefs.subtitlePosition, app.prefs.subtitleColourBlind))
    }

    // ------------------------------------------------------------ loading

    private suspend fun load(ratingKey: String, resume: Boolean, startAtMs: Long = -1L, pickCopy: Boolean = false) {
        resumeWanted = resume
        offline = false
        var problem: Exception? = null
        // A download with its details saved on the device doesn't wait long on the server:
        // with no network at all, or the server gone, asking could take many seconds.
        val downloaded = app.downloads.localFileChecked(ratingKey) != null &&
            withContext(Dispatchers.IO) { app.plex.hasOfflineMetadata(ratingKey) }
        val asking = app.scope.async { if (app.offline) null else app.plex.metadata(ratingKey) }
        val fromServer = try {
            if (downloaded) withTimeoutOrNull(SERVER_WAIT_FOR_DOWNLOAD_MS) { asking.await() } else asking.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("SamFlix", "Couldn't load $ratingKey for playback", e)
            problem = e
            null
        }
        val saved = if (fromServer != null || !downloaded) null else withContext(Dispatchers.IO) { app.plex.offlineMetadata(ratingKey) }?.also {
            // Server out of reach, but the title is downloaded: play it with its saved details.
            Log.i("SamFlix", "Playing ${it.title} from the download with its saved details (server not reachable)")
            offline = true
        }
        // Where it got to when played without the server, if that's newer than the server knows.
        val loaded = (fromServer ?: saved)?.let { t ->
            val here = withContext(Dispatchers.IO) { app.offlineProgress.get(ratingKey) }
            if (here != null && here.at > t.lastViewedAt && (offline || !here.synced)) {
                Log.i("SamFlix", "Resume point from this device: ${here.timeMs / 1000} s${if (here.finished) " (finished)" else ""}")
                t.copy(viewOffset = if (here.finished) 0 else here.timeMs, viewCount = if (here.finished) maxOf(1, t.viewCount) else t.viewCount)
            } else t
        }
        val media = loaded?.media?.firstOrNull()
        val p = media?.parts?.firstOrNull()
        if (loaded == null || media == null || p == null) {
            return fail(problem?.let { tv.plexflix.app.data.friendlyError(it, "This title can't be played right now.") } ?: "This title can't be played right now.")
        }
        // Resuming a film with a 4K and an HD copy: carry on in the copy watched last.
        if (pickCopy && resume && startAtMs < 0 && !offline && loaded.type == "movie" && loaded.guid.isNotEmpty()) {
            val other = lastCopy(loaded)
            if (other != null && other != loaded.ratingKey) {
                Log.i("SamFlix", "Resuming in the copy watched last ($other) instead of $ratingKey")
                return load(other, resume = true)
            }
        }
        if (loaded.type == "movie" && loaded.guid.isNotEmpty()) {
            lastCopies.edit().putString("${loaded.guid}|${loaded.editionTitle}", "${loaded.ratingKey}|${System.currentTimeMillis()}").apply()
        }
        item = loaded
        part = p
        findNeighbours(loaded)
        Log.i("SamFlix", "Markers for ${loaded.title}: " +
            loaded.markers.joinToString { "${it.type} ${it.startMs / 1000}-${it.endMs / 1000}s" }.ifEmpty { "none from the server" })
        sourceKbps = media.bitrateKbps
        // A different title: the last one's conversion (if any) is finished with.
        if (converting) session.let { old -> app.scope.launch { app.plex.stopTranscode(old) } }
        session = UUID.randomUUID().toString()
        playSession = UUID.randomUUID().toString()
        autoSkipped.clear()
        chosenAudioId = null
        chosenSubtitleId = null
        autoSubtitle = null
        subtitleDecided = false
        userChoseAudio = false
        badgesShown = false
        slowOffered = false
        skipCancelled.clear()
        retries = 0
        failedQuality = -1
        titleView.text = if (loaded.isEpisode) "${loaded.grandparentTitle}  ·  ${loaded.episodeLabel}  ${loaded.title}" else loaded.title

        val video = p.streams.firstOrNull { it.streamType == 1 }
        // A title in the local cache plays from the drive; nothing is streamed.
        localFile = app.downloads.localFileChecked(ratingKey)
        val download = if (localFile != null) app.downloads.find(ratingKey) else null

        // A download in a smaller version (HD, or compressed) is checked as what it is.
        val localSmaller = localFile != null && download?.fourK == false
        is4k = media.videoResolution.equals("4k", ignoreCase = true) && !localSmaller
        val screen = device.screen
        // Profile 7's FEL/MEL, from an earlier play (Plex doesn't say; the first RPU does).
        val fp = FilePicture.of(video, media.videoResolution).let { f ->
            if (f.dvProfile == 7) f.copy(dvElType = pictureChoices.getString("el:$ratingKey", "").orEmpty()) else f
        }
        picture = fp
        uhdStream = null
        shownHeight = 0
        dvFailed = false
        measuredKbps = 0
        val redirected = hdRedirect
        hdRedirect = null
        delivery = when {
            redirected != null -> Delivery.HD_INSTEAD_OF_DOLBY_VISION
            download != null && download.converted && download.convertLook.isNotEmpty() -> Delivery.COMPRESSED_DOWNLOAD
            else -> Delivery.ORIGINAL
        }
        compressedLook = if (download?.convertLook == "HDR10") Look.HDR10 else Look.SDR
        if (redirected != null) {
            hdReason = redirected
            notice(redirected, always = true, ms = 9000)
        }

        // 4K: played as stored, converted by the server at 4K (HEVC, keeping HDR10 for an
        // HDR TV, made SDR for one without), or the HD copy instead (see PictureRules).
        if (is4k && video != null) {
            val decodes = device.canDecode(video, 2160)
            val hd = if (fp.dolbyVisionOnly || !screen.uhd) findHd(loaded) else null
            val canDirect = app.prefs.directPlay || localFile != null
            var plan = PictureRules.plan4k(fp, screen, fits = canDirect, hasHd = hd != null, decodes = decodes)
            // Streamed as stored only when the connection can carry it.
            if (plan is Plan4k.Direct && localFile == null && sourceKbps > 0) {
                val measured = app.plex.probeKbps(p.key)
                measuredKbps = measured
                Log.i("SamFlix", "4K check: needs ${sourceKbps}kbps, connection measured ${measured}kbps")
                if (measured in 1 until (sourceKbps * 1.15).toInt()) {
                    plan = PictureRules.plan4k(fp, screen, fits = false, hasHd = hd != null, decodes = decodes)
                }
            }
            Log.i("SamFlix", "4K plan: $plan (file DV ${fp.dvProfile}.${fp.dvBlCompat} base ${fp.base}; TV $screen)")
            when (val pl = plan) {
                is Plan4k.Direct -> Unit
                is Plan4k.Transcode -> {
                    // A 4K download this TV can't show as it is: streamed converted instead.
                    localFile = null
                    uhdStream = Plex.UhdStream(pl.look, PictureRules.transcode4kKbps(measuredKbps, sourceKbps))
                }
                is Plan4k.PlayHd -> {
                    // The 4K copy is Dolby Vision only: the HD copy, from the same point, no question.
                    val other = hd ?: return fail(PictureRules.P5_ONLY)
                    hdRedirect = pl.notice
                    val from = if (resumeWanted) maxOf(loaded.viewOffset, other.viewOffset).takeIf { it > 0 } ?: -1L else -1L
                    return load(other.ratingKey, resume = resumeWanted, startAtMs = if (startAtMs >= 0) startAtMs else from)
                }
                is Plan4k.OfferHd -> return offerHd(loaded, "Can't play 4K here", pl.reason)
                is Plan4k.Refuse -> return refuse(pl.message)
            }
        }

        val uhd = uhdStream
        if (localFile != null) {
            mustConvert = false
            triedConvert = true
            maxQuality = 0
        } else if (uhd != null) {
            mustConvert = true
            triedConvert = true
            maxQuality = 0
            convertReason = if (uhd.look == Look.SDR && fp.hdr) "this TV doesn't support HDR" else "4K compressed to suit your connection"
            Log.i("SamFlix", "4K converted by the server: HEVC ${uhd.look} at ${uhd.kbps}kbps ($convertReason)")
            notice(
                if (uhd.look == Look.SDR && fp.hdr) "4K in SDR · this TV doesn't support HDR, so the server converts the picture"
                else "4K at ${uhd.kbps / 1000} Mbps · compressed by the server to suit your connection" + if (uhd.look != Look.SDR) ", HDR kept" else "",
                always = true, ms = 9000,
            )
        } else {
            // Can this device show the file as it is? Checked before anything is streamed,
            // so the reason given is the real one (not the connection).
            val needsDv = video != null && device.needsDolbyVision(video)
            val decodes = video == null || device.canDecode(video, heightOf(media.videoResolution))
            mustConvert = !is4k && (!app.prefs.directPlay || needsDv || !decodes)
            convertReason = when {
                !app.prefs.directPlay -> "Direct Play is off in Settings"
                needsDv -> "this device doesn't support Dolby Vision"
                !decodes -> "this device can't decode ${describeVideo(video, media.videoResolution)}"
                else -> ""
            }
            if (mustConvert) {
                Log.i("SamFlix", "Can't play as-is: $convertReason")
                notice("Converting on the server · $convertReason", always = true)
            } else if (!is4k && fp.hdr && !screen.hdr) {
                notice("This TV doesn't report HDR support, so colours may look flat", always = true)
            }
            triedConvert = mustConvert
            val setting = if (app.prefs.serverLocal) app.prefs.qualityLocal else app.prefs.qualityRemote
            // Quality limits don't apply to 4K (it's converted at 4K when it must be).
            maxQuality = if (is4k) 0 else setting.coerceIn(0, QUALITIES.lastIndex)
        }
        quality = maxQuality

        if (app.prefs.matchFrameRate && video != null && video.frameRate > 0f) {
            val wanted = matchRefreshRate(video.frameRate)
            if (wanted != null) {
                delay(1800) // let the TV finish switching modes before the picture starts
                val now = currentDisplay()?.mode
                if (now != null && now.modeId != wanted.modeId && abs(now.refreshRate - wanted.refreshRate) > 0.01f) {
                    Log.i("SamFlix", "Refresh rate: asked for ${wanted.refreshRate} Hz, still at ${now.refreshRate} Hz")
                    fireFrameRateTip()
                } else {
                    Log.i("SamFlix", "Refresh rate: now ${now?.refreshRate} Hz for ${video.frameRate} fps")
                }
            } else {
                // No better mode on offer: on Fire TV that's usually its setting being off.
                val rate = currentDisplay()?.mode?.refreshRate ?: 0f
                val ratio = rate / video.frameRate
                if (rate > 0f && abs(ratio - ratio.roundToInt()) > 0.01f) fireFrameRateTip()
            }
        } else if (video != null) {
            Log.i("SamFlix", "Refresh rate: not matched (setting ${app.prefs.matchFrameRate}, video ${video.frameRate} fps)")
        }
        // Resuming within the last moments of a title just restarts it.
        val startMs = when {
            startAtMs >= 0 -> startAtMs
            resume && loaded.viewOffset < loaded.duration - 60_000 -> loaded.viewOffset
            else -> 0L
        }
        start(startMs)
    }

    /** Fire TV only changes refresh rate when its own setting allows it (off by default): say how, a few times. */
    private fun fireFrameRateTip() {
        if (!Build.MANUFACTURER.equals("Amazon", true)) return
        val shown = pictureChoices.getInt("fireRateTip", 0)
        if (shown >= 3) return
        pictureChoices.edit().putInt("fireRateTip", shown + 1).apply()
        notice(
            "For smoother panning, turn on Match Original Frame Rate in Fire TV Settings → Display & Sounds → Display (with Video Resolution on Auto)",
            always = true, ms = 12000,
        )
    }

    /** The best non-4K copy of [title] on the server, if any. */
    private suspend fun findHd(title: PlexItem): PlexItem? = try {
        app.plex.editions(title).filter { !it.media.firstOrNull()?.videoResolution.equals("4k", true) }
            .sortedByDescending { heightOf(it.media.firstOrNull()?.videoResolution.orEmpty()) }
            .firstOrNull { it.ratingKey != title.ratingKey }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    // ------------------------------------------------------------ picture (Dolby Vision / HDR)

    /** Works out the Picture button for what is playing, and how Dolby Vision is decoded. */
    private fun updatePicture() {
        val fp = picture ?: return
        val d = if (uhdStream != null) Delivery.TRANSCODE else if (converting && delivery == Delivery.ORIGINAL) null else delivery
        val menu = if (d == null) PictureMenu(emptyList(), null, null) else PictureRules.menu(
            fp, device.screen, d,
            remembered = item?.ratingKey?.let { pictureChoices.getString(it, null) },
            dvFailed = dvFailed,
            transcodeLook = uhdStream?.look ?: compressedLook,
            hdReason = hdReason,
        )
        pictureMenu = menu
        pictureChoice = menu.selected
        // Dolby Vision goes to the HEVC decoder (its HDR10 picture) unless Dolby Vision is picked;
        // Profile 7 always does for now.
        codecSelector.baseLayer = fp.dolbyVision && (menu.selected?.decode == Decode.BASE_LAYER || menu.selected == null ||
            (fp.dvProfile == 7 && menu.selected?.decode != Decode.CONVERT_TO_81))
        pictureButton.text = menu.lock?.label ?: "Picture"
        pictureButton.visibility = if (menu.visible) View.VISIBLE else View.GONE
        Log.i("SamFlix", "Picture: " + (menu.lock?.let { "locked ${it.label}: ${it.message}" }
            ?: "${menu.options.joinToString { it.label }} (using ${menu.selected?.label ?: "none"})") +
            ", Dolby Vision decoded as HEVC: ${codecSelector.baseLayer}, button ${if (menu.visible) "shown" else "hidden"}")
    }

    private fun choosePicture() {
        val menu = pictureMenu ?: return
        val lock = menu.lock
        if (lock != null) {
            val dialog = AlertDialog.Builder(this).setTitle(lock.label.removeSuffix(" 🔒")).setMessage(lock.message).setPositiveButton("OK", null)
            if (lock.offerDownload && app.prefs.cacheEnabled) dialog.setNeutralButton("Download") { _, _ -> downloadOriginal() }
            dialog.showTv()
            return
        }
        val options = menu.options
        pick("Picture", options.map { it.label }, options.indexOf(menu.selected)) { which ->
            val chosen = options[which]
            if (chosen == menu.selected) return@pick
            item?.ratingKey?.let { pictureChoices.edit().putString(it, chosen.id).apply() }
            Log.i("SamFlix", "Picture chosen: ${chosen.label}")
            updatePicture()
            player?.let { restartAt(it.currentPosition) }
        }
    }

    /** Opens the download choices for this title with the full-quality original selected. */
    private fun downloadOriginal() {
        val key = item?.ratingKey ?: return
        DownloadStarter.offerOriginalFor = key
        DetailActivity.details(this, key)
        finish()
    }

    /** The first RPU said FEL or MEL: the Picture choice's name says so from now on (and next time). */
    private fun dolbyVisionLayer(el: String) {
        val fp = picture ?: return
        if (fp.dvProfile != 7 || fp.dvElType == el) return
        picture = fp.copy(dvElType = el)
        item?.ratingKey?.let { pictureChoices.edit().putString("el:$it", el).apply() }
        updatePicture()
    }

    /** Dolby Vision didn't start: carry on in HDR (the next choice), saying so. */
    private fun dolbyVisionFailed(restartFrom: Long?) {
        val fp = picture ?: return
        val (_, message) = PictureRules.afterDolbyVisionFailure(fp, device.screen) ?: return
        dvFailed = true
        updatePicture()
        Log.w("SamFlix", "Dolby Vision failed: $message")
        notice(message, always = true, ms = 9000)
        if (restartFrom != null) restartAt(restartFrom)
    }

    /**
     * Explains why the 4K version can't play and offers the HD version of the same film
     * (and, for a slow connection, a download), instead of quietly converting it.
     */
    private fun offerHd(title: PlexItem, heading: String, reason: String, offerDownload: Boolean = false) {
        lifecycleScope.launch {
            val hd = findHd(title)
            val canDownload = offerDownload && app.prefs.cacheEnabled && app.downloads.shownStorage != null
            val message = reason + when {
                hd != null -> "\n\nThe HD version of this title will play on this device."
                else -> "\n\nThere's no HD version of this title on the server."
            } + if (canDownload) " You can also download the 4K version and watch it when it's ready." else ""
            val dialog = AlertDialog.Builder(this@PlayerActivity)
                .setTitle(heading)
                .setMessage(message)
                .setNegativeButton("Close") { _, _ -> finish() }
                .setOnCancelListener { finish() }
            if (hd != null) {
                dialog.setPositiveButton("Play HD version") { _, _ ->
                    // Carry on from where this title was left: progress is kept per copy, so
                    // the HD copy alone would often start from the beginning.
                    val from = if (resumeWanted) maxOf(title.viewOffset, hd.viewOffset).takeIf { it > 0 } ?: -1L else -1L
                    Log.i("SamFlix", "Playing the HD copy from ${from}ms")
                    lifecycleScope.launch { load(hd.ratingKey, resume = resumeWanted, startAtMs = from) }
                }
            }
            if (canDownload) {
                dialog.setNeutralButton("Download 4K") { _, _ ->
                    val problem = app.downloads.enqueue(title)
                    Toast.makeText(this@PlayerActivity, problem ?: "Added to Downloads", Toast.LENGTH_LONG).show()
                    finish()
                }
            }
            player?.pause()
            dialog.showTv()
        }
    }

    /** Starts playback at [positionMs] using the current [quality]. */
    private fun isDescendant(v: View, parent: View): Boolean {
        var p = v.parent
        while (p != null) {
            if (p === parent) return true
            p = p.parent
        }
        return false
    }

    /** Where playback was asked to start, until it has (see the listener's READY check). */
    private var expectedStartMs = -1L
    /** Whether this title was opened to carry on where it was left (for the HD copy too). */
    private var resumeWanted = true

    private fun start(positionMs: Long) {
        endHandled = false
        expectedStartMs = positionMs
        val current = item ?: return
        val p = part ?: return
        val q = QUALITIES[quality]
        Log.i("SamFlix", "Start ${current.title} at ${positionMs}ms, quality=${q.label}, mustConvert=$mustConvert, source=${sourceKbps}kbps")
        // A file already under the bitrate limit is played untouched.
        val direct = !mustConvert && (q.kbps == 0 || sourceKbps in 1..q.kbps)
        converting = !direct
        updatePicture()
        if (openPictureForTest) {
            openPictureForTest = false
            lifecycleScope.launch {
                delay(5000)
                if (pictureButton.visibility == View.VISIBLE) choosePicture()
            }
        }
        val uhd = uhdStream
        streamInfo.text = when {
            uhd != null -> "Compressed by server · 4K ${if (uhd.look == Look.SDR) "SDR" else "HDR10"} · ${uhd.kbps / 1000} Mbps"
            direct && localFile != null -> "Playing from download"
            direct -> "Direct Play"
            convertReason.isNotEmpty() -> "Converted by server · $convertReason"
            q.kbps > 0 -> "Converted by server · quality set to ${q.label}"
            else -> "Converted by server"
        }
        Log.i("SamFlix", "Stream: ${streamInfo.text}")
        startJob?.cancel()
        if (direct) {
            stopDrawnSubtitle()
            burning = false
            val local = localFile
            if (local != null) Log.i("SamFlix", "Playing from the local cache: ${local.name}")
            val mediaItem = MediaItem.Builder()
                .setUri(if (local != null) Uri.fromFile(local) else Uri.parse(app.plex.partUrl(p.key)))
                .setSubtitleConfigurations(sidecarSubtitles(p))
                .build()
            startPlayer(mediaItem, positionMs)
            applyServerTrackChoices(p)
        } else {
            // Ask the server how it will convert the title, then start the stream.
            val key = "/library/metadata/${current.ratingKey}"
            val streamSession = session
            val viewing = playSession
            startJob = lifecycleScope.launch {
                // Use the compatibility track (Dolby Digital/AAC) rather than having the server
                // convert a TrueHD/DTS one; it is copied as-is, which is quicker and lighter.
                val plexSelected = p.streams.firstOrNull { it.streamType == 2 && it.selected }
                val audioId = chosenAudioId ?: if (userChoseAudio) null else compatibleAudio(p)?.id
                if (audioId != null && audioId != plexSelected?.id) {
                    app.plex.selectStream(p.id, audioStreamId = audioId)
                    chosenAudioId = audioId
                    Log.i("SamFlix", "Converted stream uses audio track $audioId")
                }
                // The server is told which subtitle is wanted. Text subtitles are drawn by the
                // app (fetched alongside, never holding the picture up), so they follow the
                // subtitle settings; only picture subtitles (PGS, DVD), or text the server
                // couldn't hand over, are burnt into the converted picture.
                val plexSub = p.streams.firstOrNull { it.streamType == 3 && it.selected }?.id ?: "0"
                val subId = chosenSubtitleId ?: subtitleFor(p)?.id ?: "0"
                if (subId != plexSub) app.plex.selectStream(p.id, subtitleStreamId = subId)
                val sub = p.streams.firstOrNull { it.streamType == 3 && it.id == subId }
                // With the standard look the server draws the subtitle into the picture. With
                // OpenDyslexic or a colour-blindness option the app draws one from OpenSubtitles.
                val drawn = sub != null && fromOpenSubtitles(sub)
                burning = sub != null && !drawn
                val mode = if (burning) "burn" else "none"
                Log.i("SamFlix", "Converted stream subtitles: " + when {
                    sub == null -> "off"
                    drawn -> "${sub.title} from OpenSubtitles, drawn by the app"
                    else -> "${sub.title} burnt in by the server"
                })
                val decision = app.plex.transcodeDecision(key, streamSession, q, mode, viewing, uhd)
                Log.i("SamFlix", "Server conversion decision: $decision")
                // 4K is never sent as H.264: a server that can't make HEVC (it needs hardware
                // encoding, and HEVC turned on in its Transcoder settings) can't play it this way.
                if (uhd != null && !decision.hevcOk) {
                    Log.w("SamFlix", "Server won't make 4K HEVC (video ${decision.videoDecision} ${decision.videoCodec}): not playing that")
                    app.plex.stopTranscode(streamSession)
                    item?.let { title ->
                        offerHd(
                            title, "Can't convert 4K here",
                            "The Plex server can't make a 4K HEVC version of this film. It needs hardware-accelerated " +
                                "transcoding with \"Enable HEVC video Encoding\" turned on in its Transcoder settings.",
                            offerDownload = uhd.look != Look.SDR,
                        )
                    }
                    return@launch
                }
                // The server may send a 4K conversion smaller than asked (its own limits or the
                // connection). That still plays, keeping chapters and the HDR picture; the badge
                // shows the size really sent.
                if (uhd != null && decision.below4k) {
                    Log.i("SamFlix", "Server is sending ${decision.videoHeight}p for the 4K request (${decision.kbps} kbps)")
                    shownHeight = decision.videoHeight
                    convertReason = "the server is sending ${decision.videoHeight}p to suit your connection"
                }
                val mediaItem = MediaItem.Builder()
                    .setUri(app.plex.transcodeUrl(key, streamSession, q, mode, viewing, uhd))
                    .setMimeType(MimeTypes.APPLICATION_M3U8)
                    .build()
                startPlayer(mediaItem, positionMs)
                applyServerTrackChoices(p)
                if (drawn) {
                    drawOpenSubtitles(sub!!) {
                        // Nothing usable from OpenSubtitles: the server burns the file's own in.
                        mustBurn += sub.id
                        player?.let { restartAt(it.currentPosition) }
                    }
                } else {
                    stopDrawnSubtitle()
                }
            }
        }
    }

    /** For a lossless TrueHD/DTS selection, the Dolby Digital+/Dolby Digital/AAC track beside it, if any. */
    private fun isCommentary(name: String?) = name?.contains("comment", ignoreCase = true) == true

    private fun compatibleAudio(p: PlexPart): PlexStream? {
        val audio = p.streams.filter { it.streamType == 2 }
        val selected = audio.firstOrNull { it.selected } ?: audio.firstOrNull() ?: return null
        if (selected.codec.lowercase() !in setOf("truehd", "dca", "dts", "dca-ma", "dts-hd")) return null
        // Any track the device copes with will do: Dolby first (it can be passed through),
        // then Opus, AAC and the rest. Commentary tracks come last.
        fun rank(c: String) = COMPAT_CODECS.indexOf(c.lowercase())
        return audio.filter { it.id != selected.id && rank(it.codec) >= 0 }
            .sortedWith(compareBy(
                { if (it.languageTag == selected.languageTag) 0 else 1 },
                { if (isCommentary(it.name) || isCommentary(it.title)) 1 else 0 },
                { rank(it.codec) },
                { -it.channels },
            ))
            .firstOrNull()
    }

    /** Follows the audio choice saved on the Plex server and picks subtitles (see [subtitleFor]). */
    private fun applyServerTrackChoices(p: PlexPart) {
        val audio = p.streams.firstOrNull { s -> s.streamType == 2 && s.selected }
        val subtitle = chosenSubtitleId?.let { id -> p.streams.firstOrNull { it.id == id } } ?: subtitleFor(p)
        player?.let { pl ->
            val params = pl.trackSelectionParameters.buildUpon()
            if (audio != null && audio.languageTag.isNotEmpty()) params.setPreferredAudioLanguage(audio.languageTag)
            // Off until a track is picked: otherwise the player switches on whatever it likes.
            // A converted stream's subtitle is drawn by the app (or burnt in by the server).
            if (subtitle == null || converting) {
                params.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            } else {
                params.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                if (subtitle.language.isNotEmpty()) params.setPreferredTextLanguage(subtitle.language)
            }
            pl.trackSelectionParameters = params.build()
        }
    }

    /**
     * The subtitle to show when playback starts, in this order:
     *  1. the one chosen in Plex for this file;
     *  2. a full subtitle in the viewer's language when the audio is in another language;
     *  3. forced subtitles (foreign dialogue only) matching the audio.
     * A track the file merely marks as "default" is not switched on: many files flag their
     * full subtitles that way, and they should stay off unless asked for.
     * The "Show subtitles" setting narrows this (forced only, always on, only when chosen).
     */
    private fun subtitleFor(p: PlexPart): PlexStream? {
        if (subtitleDecided) return autoSubtitle
        val subs = p.streams.filter { it.streamType == 3 }
        if (subs.isEmpty()) return null
        val mode = app.prefs.subtitleMode
        val audioStreams = p.streams.filter { it.streamType == 2 }
        val audio = chosenAudioId?.let { id -> audioStreams.firstOrNull { it.id == id } }
            ?: audioStreams.firstOrNull { it.selected } ?: audioStreams.firstOrNull()
        val audioLang = audio?.language.orEmpty()
        val mine = normLanguage(app.prefs.preferredLanguage)
        val foreignAudio = audioLang.isNotEmpty() && mine.isNotEmpty() && audioLang != mine

        val forced = subs.filter { it.forced }
        val forcedPick = forced.firstOrNull { audioLang.isNotEmpty() && it.language == audioLang }
            ?: forced.firstOrNull { it.language == mine }
            ?: forced.firstOrNull { it.language.isEmpty() }
        val full = subs.filter { !it.forced && it.language == mine }
            .sortedWith(compareBy({ !it.isDefault }, { it.hearingImpaired }))
            .firstOrNull()

        val (pick, reason) = when {
            subs.any { it.selected } -> subs.first { it.selected } to "chosen in Plex"
            mode == 3 -> null to "only when chosen"
            mode == 2 && full != null -> full to "always on"
            mode == 0 && foreignAudio && full != null -> full to "audio is ${audio?.title}"
            forcedPick != null -> forcedPick to "forced"
            else -> null to "none needed"
        }
        Log.i("SamFlix", "Subtitles: ${pick?.let { "${it.title} (id ${it.id})" } ?: "off"} - $reason")
        autoSubtitle = pick
        subtitleDecided = true
        return pick
    }

    /** Selects the exact subtitle track picked by [subtitleFor] once the player lists its tracks. */
    private fun applySubtitleChoice(tracks: Tracks) {
        if (subtitleApplied || converting) return
        val p = part ?: return
        val groups = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
        if (groups.isEmpty()) return
        subtitleApplied = true
        val target = chosenSubtitleId?.let { id -> p.streams.firstOrNull { it.id == id } } ?: subtitleFor(p)
        val pl = player ?: return
        if (target == null) {
            pl.trackSelectionParameters = pl.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            return
        }
        val all = groups.flatMap { g -> (0 until g.length).map { g to it } }
        fun fmt(t: Pair<Tracks.Group, Int>) = t.first.getTrackFormat(t.second)
        // Merged sources get their track ids prefixed ("1:plex-sub-13"), so match on the end.
        fun sidecarId(t: Pair<Tracks.Group, Int>) = fmt(t).id?.substringAfterLast(SIDECAR, "")?.takeIf { fmt(t).id?.contains(SIDECAR) == true }
        val sidecar = all.filter { sidecarId(it) != null }
        val embedded = all - sidecar.toSet()
        val plexEmbedded = p.streams.filter { it.streamType == 3 && it.key.isNullOrEmpty() }
        val match = if (!target.key.isNullOrEmpty()) {
            sidecar.firstOrNull { sidecarId(it) == target.id }
                ?: sidecar.firstOrNull { fmt(it).label == target.title }
                ?: all.firstOrNull { t ->
                    normLanguage(fmt(t).language) == target.language &&
                        ((fmt(t).selectionFlags and C.SELECTION_FLAG_FORCED) != 0) == target.forced
                }
        } else {
            // Embedded tracks come in the same order as Plex lists them.
            embedded.takeIf { it.size == plexEmbedded.size }?.getOrNull(plexEmbedded.indexOf(target))
                ?: embedded.firstOrNull { t ->
                    normLanguage(fmt(t).language) == target.language &&
                        ((fmt(t).selectionFlags and C.SELECTION_FLAG_FORCED) != 0) == target.forced
                }
        }
        if (match == null) {
            Log.w("SamFlix", "Subtitles: couldn't find track for ${target.title}; leaving them off. Tracks: " +
                all.joinToString { t -> "${fmt(t).id}/${fmt(t).label}/${fmt(t).language}/${fmt(t).selectionFlags}" })
            pl.trackSelectionParameters = pl.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            return
        }
        if (isPictureSubtitle(target) && fromOpenSubtitles(target)) {
            // A picture subtitle can't take the subtitle style: draw OpenSubtitles' instead,
            // falling back to the file's own if there are none.
            pl.trackSelectionParameters = pl.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            drawOpenSubtitles(target) {
                subtitleApplied = false
                player?.let { applySubtitleChoice(it.currentTracks) }
            }
            return
        }
        stopDrawnSubtitle()
        Log.i("SamFlix", "Subtitles: showing track ${fmt(match).id}")
        pl.trackSelectionParameters = pl.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setOverrideForType(TrackSelectionOverride(match.first.mediaTrackGroup, match.second))
            .build()
    }

    /** Restarts the stream at [positionMs], e.g. after a quality change or a dropped connection. */
    /**
     * Restarts the stream at [positionMs]. [automatic]: a reconnection or quality change, which
     * can come in pairs; a second within moments of the first is skipped. Restarts for the
     * viewer's choices, or to play the title another way, always go ahead.
     */
    private fun restartAt(positionMs: Long, automatic: Boolean = false) {
        // Once the title is over (or "still watching?" is up) there's nothing to restart.
        // Restarting at the very end, as a quality change could, just ends again and ran
        // the end-of-title steps twice: two "still watching" prompts, one behind the other.
        if (endHandled || asleepResume != null) return
        // A quality change and a reconnection can both ask at once: one restart is enough.
        val now = SystemClock.elapsedRealtime()
        if (automatic && lastRestartAutomatic && now - lastRestart < 1500) {
            Log.i("SamFlix", "Restart at ${positionMs}ms skipped: already restarting")
            return
        }
        lastRestart = now
        lastRestartAutomatic = automatic
        val duration = item?.duration ?: 0L
        if (duration > 0 && positionMs >= duration - END_SLACK_MS) {
            Log.i("SamFlix", "Not restarting ${positionMs}ms into a ${duration}ms title: treating it as finished")
            return playNextOrFinish()
        }
        val old = session.takeIf { converting }
        session = UUID.randomUUID().toString()
        if (old == null) return start(positionMs)
        // The old conversion is stopped before the new one starts (and the player stops
        // asking for its segments first), so the server never runs two at once. The
        // playback session stays the same, so it shows as one session throughout.
        startJob?.cancel()
        releasePlayer()
        startJob = lifecycleScope.launch {
            withTimeoutOrNull(3_000) { app.plex.stopTranscode(old) }
            start(positionMs)
        }
    }

    // ------------------------------------------------------------ subtitles drawn by the app

    /** A converted stream's subtitle, held and drawn by the app (see [SubtitleOverlay]). */
    private val overlay = SubtitleOverlay()
    private var overlayJob: Job? = null
    /** True while the server is burning the subtitle into the converted picture. */
    private var burning = false
    /** Subtitles the server couldn't hand over as text: burnt in instead. */
    private val mustBurn = HashSet<String>()

    /**
     * Whether [s] is to come from OpenSubtitles and be drawn by the app: only when the
     * subtitle style needs it (OpenDyslexic or a colour-blindness option), the server isn't
     * told to burn subtitles in, and OpenSubtitles hasn't already come up empty for it.
     */
    private fun fromOpenSubtitles(s: PlexStream): Boolean =
        app.prefs.styledSubtitles && !app.prefs.burnSubtitles && s.id !in mustBurn && s.id !in osFailed

    /** Picture subtitles (Blu-ray PGS, DVD): the app can't restyle these itself. */
    private fun isPictureSubtitle(s: PlexStream): Boolean =
        s.codec.lowercase() in setOf("pgs", "hdmv_pgs_subtitle", "vobsub", "dvd_subtitle", "dvdsub", "dvb_subtitle", "dvbsub")

    /** Streams OpenSubtitles had nothing for (or couldn't be reached for) this time. */
    private val osFailed = HashSet<String>()

    /**
     * Gets subtitles in [s]'s language (forced or full, as [s] is) from OpenSubtitles and
     * draws them over the picture at the player's position. The picture doesn't wait. If
     * none can be had, says why and runs [onFail].
     */
    private fun drawOpenSubtitles(s: PlexStream, onFail: () -> Unit) {
        val id = "os-${s.id}"
        if (overlay.streamId == id && overlayJob?.isActive == true) return
        stopDrawnSubtitle()
        val current = item ?: return
        val file = part
        overlayJob = lifecycleScope.launch {
            val t0 = SystemClock.elapsedRealtime()
            val language = s.languageTag.ifEmpty { s.languageCode }.ifEmpty { app.prefs.preferredLanguage }
            val result = app.openSubtitles.fetch(current, file, language, s.forced, s.hearingImpaired)
            val text = result.text
            // Parsed off the main thread: a long film's subtitles take a moment.
            val loaded = text != null && withContext(Dispatchers.Default) {
                try {
                    overlay.load(id, text)
                } catch (e: Exception) {
                    false
                }
            }
            if (!loaded) {
                val why = result.problem ?: "The OpenSubtitles file couldn't be read."
                Log.w("SamFlix", "Subtitles: OpenSubtitles failed for ${s.title}: $why")
                osFailed += s.id
                notice("$why Showing the file's own subtitles instead.", always = true)
                onFail()
                return@launch
            }
            Log.i("SamFlix", "Subtitles: drawing ${s.title} from OpenSubtitles (${result.name}, ${SystemClock.elapsedRealtime() - t0} ms)")
            notice("Subtitles from OpenSubtitles", always = true)
            while (isActive) {
                try {
                    player?.let { pl -> overlay.update(pl.currentPosition)?.let { showCues(it) } }
                } catch (e: Exception) {
                    Log.w("SamFlix", "Subtitles: couldn't draw: $e")
                }
                delay(100)
            }
        }
    }

    private fun stopDrawnSubtitle() {
        overlayJob?.cancel()
        overlayJob = null
        if (overlay.active) {
            overlay.clear()
            if (::subtitles.isInitialized) subtitles.setCues(emptyList())
        }
    }

    /** Playing a download with no server: nothing is fetched from it (subtitle files, say). */
    private var offline = false

    private fun sidecarSubtitles(p: PlexPart): List<MediaItem.SubtitleConfiguration> =
        if (offline) emptyList() else
        p.streams.filter { it.streamType == 3 && !it.key.isNullOrEmpty() }.mapNotNull { s ->
            val mime = when (s.codec.lowercase()) {
                "srt", "subrip" -> MimeTypes.APPLICATION_SUBRIP
                "ass", "ssa" -> MimeTypes.TEXT_SSA
                "vtt", "webvtt" -> MimeTypes.TEXT_VTT
                else -> null
            } ?: return@mapNotNull null
            MediaItem.SubtitleConfiguration.Builder(Uri.parse(app.plex.partUrl(s.key.orEmpty())))
                .setMimeType(mime)
                .setLanguage(s.languageTag.ifEmpty { null })
                .setId(SIDECAR + s.id)
                .setLabel(s.title.ifEmpty { null })
                .setSelectionFlags(if (s.forced) C.SELECTION_FLAG_FORCED else 0)
                .build()
        }

    // ------------------------------------------------------------ player

    private fun startPlayer(mediaItem: MediaItem, startMs: Long) {
        releasePlayer()
        everReady = false
        bufferingSince = 0
        waitingShown = false
        waitingSince = 0
        stalls.clear()
        compatChecked = false
        subtitleApplied = false
        startedAt = SystemClock.elapsedRealtime()

        // EXTENSION_RENDERER_MODE_ON: hardware decoders and passthrough first, FFmpeg only
        // for audio the device can't handle. Decoder fallback lets a second decoder take
        // over if the first one fails (e.g. Dolby Vision -> its HDR10 base layer).
        val passthrough = app.prefs.passthrough
        item?.let { levelFor(it) }
        val levelling = VolumeLevellerProcessor(leveller, app.prefs.evenVolume)
        val renderers = object : DefaultRenderersFactory(this) {
            override fun buildVideoRenderers(
                context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector, enableDecoderFallback: Boolean,
                eventHandler: Handler, eventListener: VideoRendererEventListener, allowedVideoJoiningTimeMs: Long, out: ArrayList<Renderer>,
            ) {
                // The standard set, with the first (MediaCodec) renderer swapped for ours.
                val standard = ArrayList<Renderer>()
                super.buildVideoRenderers(
                    context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener,
                    allowedVideoJoiningTimeMs, standard,
                )
                out.add(PictureVideoRenderer.build(context, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs))
                out.addAll(standard.drop(1))
            }

            override fun buildAudioSink(
                context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean,
            ): AudioSink? {
                // Volume levelling works on decoded sound; passthrough sound goes past it untouched.
                if (passthrough) {
                    return DefaultAudioSink.Builder(context)
                        .setEnableFloatOutput(enableFloatOutput)
                        .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                        .setAudioProcessors(arrayOf(levelling))
                        .build()
                }
                // Passthrough off: report a PCM-only output so everything is decoded on the device.
                @Suppress("DEPRECATION")
                return DefaultAudioSink.Builder(context)
                    .setAudioCapabilities(AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setAudioProcessors(arrayOf(levelling))
                    .build()
            }
        }
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
            // Dolby Vision decoded as HEVC when wanted (Profile 7; "HDR" picked on the Picture button).
            .setMediaCodecSelector(codecSelector)

        val http = DefaultHttpDataSource.Factory()
            .setUserAgent("SamFlix")
            .setDefaultRequestProperties(app.plex.mediaHeaders())
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(30_000)
        // Keep trying a failed chunk several times before giving up on it.
        // Dolby Vision Profile 7 → 8.1 on the device, when that's the Picture choice (direct
        // play and original downloads only: a converted stream is plain HEVC).
        val convertDv = !converting && pictureChoice?.decode == Decode.CONVERT_TO_81 && Dovi.available
        val forceFail = (BuildConfig.TEST_TOGGLES || BuildConfig.DEMO_HOOK) && app.prefs.testDvFail
        val session = DoviSession(
            wanted = convertDv,
            newConverter = { NativeRpuConverter() },
            forceFailure = forceFail,
            logTiming = BuildConfig.DEBUG || BuildConfig.TEST_TOGGLES || BuildConfig.DEMO_HOOK,
            onElType = { el -> runOnUiThread { dolbyVisionLayer(el) } },
            onFailure = { why ->
                runOnUiThread {
                    Log.w("SamFlix", "Dolby Vision conversion failing: $why")
                    if (doviSession?.wanted == true && !dvFailed) dolbyVisionFailed(player?.currentPosition ?: 0L)
                }
            },
        )
        doviSession = session
        noPictureSeconds = 0
        firstFrameShown = false
        if (convertDv) Log.i("SamFlix", "Dolby Vision: Profile 7 will be converted to 8.1 on this device${if (forceFail) " (test: made to fail)" else ""}")
        val sources = DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http), DoviExtractorsFactory(session))
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(8))
        // Buffer well ahead so short drops in the connection go unnoticed. A 4K conversion
        // runs close to the connection's limit and the server's conversion speed, so it waits
        // for more before starting (and after a stall) rather than stuttering.
        val heavy = uhdStream != null
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                if (heavy) 40_000 else 30_000,
                if (app.lowRam) 60_000 else 120_000,
                if (heavy) 10_000 else 2_500,
                if (heavy) 20_000 else 5_000,
            )
            .build()

        val p = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(sources)
            .setLoadControl(loadControl)
            .setBandwidthMeter(meter)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
        p.setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
            true,
        )
        p.addListener(listener)
        // The player quietly moves on to the HEVC decoder if the Dolby Vision one won't start.
        p.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                Log.i("SamFlix", "Video decoder: $decoderName")
                if (!converting && !dvFailed && pictureChoice?.look == Look.DOLBY_VISION && dolbyVisionDecoders.isNotEmpty() && decoderName !in dolbyVisionDecoders) {
                    dolbyVisionFailed(restartFrom = null)
                }
            }
        })
        p.setMediaItem(mediaItem, startMs)
        p.playWhenReady = true
        p.prepare()
        playerView.player = p
        player = p
        // Lets "Alexa, pause", Google Assistant and the TV's own remote control playback.
        val controls = voiceControls ?: runCatching { VoiceControls(this) }
            .onFailure { Log.w("SamFlix", "No media session: $it") }.getOrNull()?.also { voiceControls = it }
        controls?.player = p
        item?.let { t ->
            controls?.describe(
                if (t.isEpisode) t.grandparentTitle else t.title,
                if (t.isEpisode) "${t.episodeLabel}  ${t.title}" else "",
                t.duration,
            )
        }
        // Chapter marks from the file, shown as ticks on the progress bar.
        val chapters = item?.chapters.orEmpty()
        playerView.setExtraAdGroupMarkers(chapters.toLongArray(), BooleanArray(chapters.size))
        chapterButton.visibility = if (chapters.isNotEmpty()) View.VISIBLE else View.GONE
        timeBar?.setKeyTimeIncrement(10_000)
        scrubPos = -1L

        loopJob?.cancel()
        loopJob = lifecycleScope.launch {
            var second = 0
            while (isActive) {
                delay(1000)
                second++
                if (second % 10 == 0) report(if (p.playWhenReady) "playing" else "paused")
                if (p.isPlaying) {
                    if (++steadySeconds > 30) retries = 0
                } else steadySeconds = 0
                checkMarkers(p)
                // Stuck for a while mid-film (the server or the connection has gone away):
                // say so, rather than leaving only a spinning circle.
                val waitingFrom = when {
                    waitingSince > 0 -> waitingSince
                    !everReady && p.playWhenReady -> startedAt // starting, or reconnecting
                    else -> 0L
                }
                // A conversion takes a while to get going; a file played as it is doesn't.
                val patience = if (!everReady && converting) 20_000 else 8_000
                // Only once nothing is left to play: buffering with video in hand is the device
                // decoding slowly, not the server.
                if (!waitingShown && waitingFrom > 0 && localFile == null && p.playWhenReady &&
                    SystemClock.elapsedRealtime() - waitingFrom > patience && starved()
                ) {
                    waitingShown = true
                    Log.i("SamFlix", "Stuck for ${(SystemClock.elapsedRealtime() - waitingFrom) / 1000} s: waiting for the server")
                    notice("Waiting for the Plex server…", always = true, ms = 120_000)
                }
                if (item != null && localFile == null && app.prefs.autoQuality) checkQuality(p)
                // Converted Dolby Vision that's ready to play but shows no picture: HDR10 instead.
                if (doviSession?.wanted == true && !firstFrameShown && !dvFailed && p.playbackState == Player.STATE_READY && p.playWhenReady) {
                    if (++noPictureSeconds >= DV_START_TIMEOUT_S) {
                        Log.w("SamFlix", "Dolby Vision: no picture ${noPictureSeconds}s after the player was ready")
                        dolbyVisionFailed(p.currentPosition)
                    }
                }
            }
        }
    }

    private val listener = object : Player.Listener {
        override fun onCues(cueGroup: CueGroup) {
            // A converted stream's subtitle is drawn from the app's own copy instead.
            if (!overlay.active) showCues(cueGroup.cues)
        }

        override fun onRenderedFirstFrame() {
            firstFrameShown = true
        }

        override fun onTracksChanged(tracks: Tracks) {
            preferCompatibleAudio(tracks)
            applySubtitleChoice(tracks)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            // By now any switch to a compatible audio track has happened, so the badges are right.
            if (isPlaying) player?.let { showBadges(it.currentTracks) }
        }

        // Plex (and Tautulli, which adds up paused time) hears about the viewer pausing and
        // carrying on, not every moment of buffering, which isn't a pause.
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            report(if (playWhenReady) "playing" else "paused")
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val now = SystemClock.elapsedRealtime()
            when (playbackState) {
                Player.STATE_READY -> {
                    everReady = true
                    bufferingSince = 0
                    waitingSince = 0
                    if (waitingShown) {
                        waitingShown = false
                        noticeJob?.cancel()
                        noticeView.visibility = View.GONE
                    }
                    // Some streams (a converted one, on some devices) open at the start despite
                    // being asked for a later point: put it where it was meant to be, once.
                    val want = expectedStartMs
                    expectedStartMs = -1L
                    player?.let { pl ->
                        if (want > 10_000 && kotlin.math.abs(pl.currentPosition - want) > 15_000) {
                            Log.w("SamFlix", "Opened at ${pl.currentPosition}ms instead of ${want}ms; seeking")
                            pl.seekTo(want)
                        }
                    }
                }
                // A stall is buffering after playback had started, not caused by a seek, and
                // with nothing left in the buffer. Buffering while data is still buffered
                // means the device is decoding slowly; lower quality wouldn't be the cure.
                Player.STATE_BUFFERING -> {
                    if (everReady && waitingSince == 0L) {
                        waitingSince = now
                        Log.i("SamFlix", "Buffering at ${player?.currentPosition}ms with ${player?.totalBufferedDuration}ms in hand")
                    }
                    if (everReady && now > ignoreBufferingUntil && starved()) {
                        bufferingSince = now
                        stalls.add(now)
                    }
                }
                Player.STATE_ENDED -> playNextOrFinish()
            }
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                val now = SystemClock.elapsedRealtime()
                ignoreBufferingUntil = now + 8000
                bufferingSince = 0
                stalls.removeAll { now - it < 500 }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.w("SamFlix", "Playback error (converting=$converting quality=$quality): ${error.errorCodeName} ${error.cause}", error)
            val position = player?.currentPosition ?: 0L
            if (item == null) return fail("Playback failed (${error.errorCodeName}).")
            if (localFile != null) {
                // This device can't play the downloaded file as it is (or the drive went
                // away). Carry on from the server instead, converting if need be.
                Log.w("SamFlix", "Local cache playback failed; switching to the server")
                localFile = null
                mustConvert = error.errorCode !in 2000..2999
                triedConvert = mustConvert
                convertReason = "this device can't decode the downloaded file"
                notice("Can't play the downloaded file on this device · streaming instead", always = true)
                return restartAt(position)
            }
            val network = error.errorCode in 2000..2999
            val fp = picture
            when {
                // Dolby Vision wouldn't play: carry on in HDR, saying so.
                !network && !converting && !dvFailed && pictureChoice?.look == Look.DOLBY_VISION &&
                    fp != null && PictureRules.afterDolbyVisionFailure(fp, device.screen) != null -> dolbyVisionFailed(position)
                // 4K that won't play as stored here: the server converts it at 4K instead.
                !network && is4k && localFile == null && uhdStream == null && fp != null && !fp.dolbyVisionOnly && device.screen.uhd -> {
                    val plan = PictureRules.plan4k(fp, device.screen, fits = false, hasHd = true, decodes = false)
                    if (plan is Plan4k.Transcode) {
                        uhdStream = Plex.UhdStream(plan.look, PictureRules.transcode4kKbps(measuredKbps, sourceKbps))
                        mustConvert = true
                        triedConvert = true
                        convertReason = "this device couldn't play the 4K file as stored (${error.errorCodeName})"
                        updatePicture()
                        restartAt(position)
                    } else item?.let { title -> offerHd(title, "Can't play 4K here", "This device couldn't play the 4K version (${error.errorCodeName}).") }
                }
                // A dropped connection (Wi-Fi blip, the server restarting): keep reconnecting
                // for a minute and a half, waiting a little longer each time.
                network && retries < NETWORK_RETRIES -> {
                    retries++
                    if (!is4k && retries in 2..3 && app.prefs.autoQuality && quality < QUALITIES.lastIndex) {
                        quality++
                        lastShift = SystemClock.elapsedRealtime()
                        notice("Connection lost · retrying at ${QUALITIES[quality].label}", always = true)
                    } else {
                        notice("Connection lost · reconnecting…", always = true)
                    }
                    lifecycleScope.launch {
                        delay(minOf(1500L * retries, 15_000L))
                        restartAt(position, automatic = true)
                    }
                }
                // Still no connection: converting wouldn't help, so say what's wrong.
                network -> fail("Lost the connection to the Plex server. Check that it's on and this TV is online, then try again.")
                // 4K that won't play here is not converted (it would lose its HDR); offer HD.
                is4k && localFile == null -> {
                    item?.let { title ->
                        offerHd(title, "Can't play 4K here", "This device couldn't play the 4K version (${error.errorCodeName}).")
                    }
                }
                // Direct play failed on this device; let the server convert it instead.
                !converting && !triedConvert -> {
                    mustConvert = true
                    triedConvert = true
                    convertReason = if (error.errorCode in 4000..4999) "this device can't decode the file (${error.errorCodeName})"
                    else "the file couldn't be played directly (${error.errorCodeName})"
                    restartAt(position)
                }
                else -> {
                    val http = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
                    fail(
                        when {
                            http != null -> "The Plex server couldn't send this title (error $http). Try again in a moment."
                            error.errorCode in 4000..4999 -> "This device couldn't play this title, even converted by the server."
                            else -> "This title couldn't be played (${error.errorCodeName.removePrefix("ERROR_CODE_").lowercase().replace('_', ' ')})."
                        }
                    )
                }
            }
        }
    }

    // ------------------------------------------------------------ automatic quality

    /** A 4K title keeps stalling: offer the HD version, or let the viewer keep waiting. */
    private fun offerHdWhilePlaying(title: PlexItem, estimateKbps: Int) {
        lifecycleScope.launch {
            val hd = try {
                app.plex.editions(title).firstOrNull { !it.media.firstOrNull()?.videoResolution.equals("4k", true) && it.ratingKey != title.ratingKey }
            } catch (e: Exception) {
                null
            }
            if (hd == null) {
                notice("Your connection is struggling with 4K", always = true)
                return@launch
            }
            val position = player?.currentPosition ?: 0L
            AlertDialog.Builder(this@PlayerActivity)
                .setTitle("Connection too slow for 4K")
                .setMessage(
                    "This 4K version keeps stopping to buffer" +
                        (if (estimateKbps > 0) " (your connection is about ${estimateKbps / 1000} Mbps)" else "") +
                        ". The HD version needs much less and will play smoothly from the same point."
                )
                .setPositiveButton("Switch to HD version") { _, _ ->
                    lifecycleScope.launch {
                        // Carry on from the same point in the HD version.
                        report("stopped")
                        load(hd.ratingKey, resume = false, startAtMs = position)
                    }
                }
                .setNegativeButton("Keep watching 4K", null)
                .showTv()
        }
    }

    /** Bitrate the connection must carry for quality step [index], in kbps. */
    private fun neededKbps(index: Int): Int {
        val step = QUALITIES[index].kbps
        val source = if (sourceKbps > 0) sourceKbps else 25_000
        return if (step == 0) source else min(step, source)
    }

    /** True when the player has (almost) no downloaded video left to show. */
    private fun starved(): Boolean = (player?.totalBufferedDuration ?: 0L) < 1_500

    private suspend fun checkQuality(p: ExoPlayer) {
        val now = SystemClock.elapsedRealtime()
        stalls.removeAll { now - it > 90_000 }
        val stuck = bufferingSince > 0 && now - bufferingSince > 7_000 && starved()
        // Never got going: still nothing to show long after starting (server conversion
        // gets longer because it needs time to spin up).
        val slowStart = !everReady && p.playWhenReady && starved() && now - startedAt > (if (converting) 30_000 else 15_000)
        val estimateKbps = meter.bitrateEstimate / 1000

        // A stall while the server isn't answering at all is an outage, not a slow connection:
        // lowering the quality (or offering HD) wouldn't help, and would stay lowered after.
        val wouldAct = if (is4k && localFile == null) !slowOffered else quality < QUALITIES.lastIndex
        if ((slowStart || stuck || stalls.size >= 2) && wouldAct && !app.plex.ping()) {
            Log.i("SamFlix", "Stalled, and the server isn't answering: keeping quality as it is")
            // Nor do these stalls count against the connection once the server is back.
            stalls.clear()
            if (bufferingSince > 0) bufferingSince = now
            if (!everReady) startedAt = now
            return
        }

        // 4K is never lowered: if it keeps stalling, offer the HD version instead.
        // 4K is kept 4K: the full file gives way to a 4K conversion (HDR kept on an HDR TV),
        // which steps down in bitrate; only after that is the HD version offered.
        if (is4k && localFile == null) {
            if ((slowStart || stuck || stalls.size >= 2) && !slowOffered) {
                val title = item ?: return
                val fp = picture
                val uhd = uhdStream
                val position = p.currentPosition
                val plan = if (fp != null && uhd == null && !fp.dolbyVisionOnly) PictureRules.plan4k(fp, device.screen, fits = false, hasHd = true) else null
                when {
                    plan is Plan4k.Transcode -> {
                        stalls.clear()
                        uhdStream = Plex.UhdStream(plan.look, PictureRules.transcode4kKbps(estimateKbps.toInt(), sourceKbps))
                        mustConvert = true
                        triedConvert = true
                        convertReason = "4K compressed to suit your connection"
                        updatePicture()
                        Log.i("SamFlix", "4K stalling: switching to a 4K conversion at ${uhdStream?.kbps}kbps")
                        notice(
                            "Buffering · switching to 4K at ${uhdStream!!.kbps / 1000} Mbps, compressed by the server" + if (plan.look != Look.SDR) ", HDR kept" else "",
                            always = true, ms = 9000,
                        )
                        restartAt(position, automatic = true)
                    }
                    uhd != null && PictureRules.lower4kKbps(uhd.kbps) < uhd.kbps -> {
                        stalls.clear()
                        uhdStream = uhd.copy(kbps = PictureRules.lower4kKbps(uhd.kbps))
                        Log.i("SamFlix", "4K conversion stalling: down to ${uhdStream?.kbps}kbps")
                        notice("Connection struggling · 4K now at ${uhdStream!!.kbps / 1000} Mbps", always = true)
                        restartAt(position, automatic = true)
                    }
                    else -> {
                        slowOffered = true
                        offerHdWhilePlaying(title, estimateKbps.toInt())
                    }
                }
            }
            return
        }

        // Lower: a slow start, one long stall, or two stalls within 90 seconds.
        if ((slowStart || stuck || stalls.size >= 2) && quality < QUALITIES.lastIndex) {
            val currentNeed = neededKbps(quality)
            var target = quality + 1
            while (target < QUALITIES.lastIndex &&
                (QUALITIES[target].kbps >= currentNeed || (estimateKbps > 0 && QUALITIES[target].kbps > estimateKbps * 0.75))
            ) target++
            failedQuality = quality
            failedAt = now
            quality = target
            convertReason = "slow connection"
            lastShift = now
            notice("Slow connection · quality lowered to ${QUALITIES[target].label}")
            restartAt(p.currentPosition, automatic = true)
            return
        }

        // Raise: two calm minutes, a healthy buffer and clear headroom for the next step up.
        if (quality > maxQuality && p.isPlaying && stalls.isEmpty() &&
            now - lastShift > 120_000 && p.totalBufferedDuration > 15_000
        ) {
            val up = quality - 1
            if (up == failedQuality && now - failedAt < 600_000) return // it failed recently; wait
            if (estimateKbps > neededKbps(up) * 1.6) {
                quality = up
                lastShift = now
                notice("Connection improved · quality raised to ${QUALITIES[up].label}")
                restartAt(p.currentPosition, automatic = true)
            }
        }
    }

    /** Short message in the top-right corner. Quality notices can be turned off in Settings. */
    private fun notice(text: String, always: Boolean = false, ms: Long = 6000) {
        if (!always && !app.prefs.qualityPopup) return
        noticeView.text = text
        noticeView.visibility = View.VISIBLE
        noticeJob?.cancel()
        noticeJob = lifecycleScope.launch {
            delay(ms)
            noticeView.visibility = View.GONE
        }
    }

    // ------------------------------------------------------------ intro / credits

    private fun skipMode(m: PlexMarker) = when (m.type) {
        "intro" -> app.prefs.skipIntro
        "credits" -> app.prefs.skipCredits
        else -> 0
    }

    private fun checkMarkers(p: ExoPlayer) {
        val position = p.currentPosition
        val m = item?.markers?.firstOrNull { position >= it.startMs && position < it.endMs - 1000 && skipMode(it) != 0 }
        if (m == activeMarker) return
        activeMarker = m
        skipAnimator?.cancel()
        setSkipProgress(0f)
        if (m == null) {
            hideSkip()
            return
        }
        val what = if (m.type == "intro") "Intro" else "Credits"
        if (skipMode(m) != 2 || m.startMs in skipCancelled || m.startMs in autoSkipped) {
            skipView.text = "Skip $what   ·   OK"
            showSkip()
            return
        }
        // Automatic skip: the bar fills smoothly (every frame, not in steps) over five
        // seconds and the number counts down; Back stops it.
        skipView.text = "Skipping ${what.lowercase()} in 5"
        showSkip()
        var shownSecond = 5
        skipAnimator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = SKIP_COUNTDOWN_MS
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { a ->
                val f = a.animatedValue as Float
                setSkipProgress(f)
                val second = ((1f - f) * SKIP_COUNTDOWN_MS / 1000f).toInt() + 1
                if (second != shownSecond && second in 1..5) {
                    shownSecond = second
                    skipView.text = "Skipping ${what.lowercase()} in $second"
                }
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (cancelled || activeMarker != m) return
                    autoSkipped.add(m.startMs)
                    skip(m)
                }
            })
            start()
        }
    }

    /** Slides the skip prompt in from the right and fades it up. */
    private fun showSkip() {
        if (skipView.visibility == View.VISIBLE && skipView.alpha > 0.99f) return
        val dp = resources.displayMetrics.density
        skipView.animate().cancel()
        if (skipView.visibility != View.VISIBLE) {
            skipView.alpha = 0f
            skipView.translationX = 28 * dp
            skipView.visibility = View.VISIBLE
        }
        skipView.animate().alpha(1f).translationX(0f).setDuration(260)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f)).setListener(null).start()
    }

    private fun hideSkip() {
        if (skipView.visibility != View.VISIBLE) return
        val dp = resources.displayMetrics.density
        skipView.animate().cancel()
        skipView.animate().alpha(0f).translationX(16 * dp).setDuration(200)
            .setInterpolator(android.view.animation.AccelerateInterpolator())
            .withEndAction { skipView.visibility = View.GONE; setSkipProgress(0f) }.start()
    }

    /** Back during an automatic-skip countdown: stay, and leave a plain Skip button. */
    private fun cancelAutoSkip(): Boolean {
        val m = activeMarker ?: return false
        if (skipAnimator?.isRunning != true) return false
        skipAnimator?.cancel()
        skipCancelled.add(m.startMs)
        setSkipProgress(0f)
        skipView.text = "Skip ${if (m.type == "intro") "Intro" else "Credits"}   ·   OK"
        return true
    }

    private fun skip(m: PlexMarker) {
        skipAnimator?.cancel()
        ignoreBufferingUntil = SystemClock.elapsedRealtime() + 8000
        player?.seekTo(m.endMs)
        activeMarker = null
        hideSkip()
    }

    // ------------------------------------------------------------ end of title

    /** When the stream was last restarted (see [restartAt]). */
    private var lastRestart = 0L
    private var lastRestartAutomatic = false

    /** The end-of-title steps have run for what's playing; reset by [start]. */
    private var endHandled = false

    private fun playNextOrFinish() {
        if (endHandled) return
        endHandled = true
        val current = item
        if (current == null || !current.isEpisode || current.grandparentRatingKey.isEmpty() || !app.prefs.autoPlayNext) {
            return finish()
        }
        report("stopped")
        // Episodes have been playing one after another with no one touching the remote.
        val limit = intent.getLongExtra(EXTRA_STILL_WATCHING_MS, app.prefs.stillWatchingHours * 3_600_000L)
        val idle = SystemClock.elapsedRealtime() - lastInteraction
        if (idle >= limit) {
            Log.i("SamFlix", "Still watching? No remote press for ${idle / 60_000} min (limit ${limit / 60_000} min)")
            return askStillWatching { playNext(current) }
        }
        playNext(current)
    }

    private fun playNext(current: PlexItem) {
        lifecycleScope.launch {
            val fromServer = if (offline || app.offline) Result.failure(IllegalStateException("no server"))
            else try {
                val all = app.plex.allEpisodes(current.grandparentRatingKey)
                val index = all.indexOfFirst { it.ratingKey == current.ratingKey }
                Result.success(if (index >= 0) all.getOrNull(index + 1) else null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            // No server: the next episode among the downloads, if there is one.
            val next = fromServer.getOrElse { nextDownloadedEpisode(current) }
            if (next == null) finish() else load(next.ratingKey, resume = false)
        }
    }

    /** The downloaded episode of the same show that comes after [current], if any. */
    private suspend fun nextDownloadedEpisode(current: PlexItem): PlexItem? {
        if (!current.isEpisode) return null
        val keys = app.downloads.items.filter { it.state == Download.DONE && it.ratingKey != current.ratingKey }.map { it.ratingKey }
        return withContext(Dispatchers.IO) {
            keys.mapNotNull { app.plex.offlineMetadata(it) }
                .filter { it.isEpisode && it.grandparentRatingKey == current.grandparentRatingKey }
                .filter { it.parentIndex > current.parentIndex || (it.parentIndex == current.parentIndex && it.index > current.index) }
                .minWithOrNull(compareBy({ it.parentIndex }, { it.index }))
        }?.also { Log.i("SamFlix", "Next episode from the downloads: ${it.episodeLabel} ${it.title}") }
    }

    // ------------------------------------------------------------ are you still watching?

    /** Elapsed-realtime of the last remote press: binge-watching counts from here. */
    private var lastInteraction = SystemClock.elapsedRealtime()
    private var stillWatchingDialog: AlertDialog? = null
    private var stillWatchingJob: Job? = null
    /** Stopped for want of an answer: the stream's gone and the TV may sleep; OK carries on. */
    private var asleepResume: (() -> Unit)? = null

    /**
     * Asks "Are you still watching?" before [next]. Without an answer in 5 minutes the
     * stream is stopped and the screen allowed to sleep (see [sleepUntilPressed]).
     */
    private fun askStillWatching(next: () -> Unit) {
        val show = item?.grandparentTitle?.takeIf { it.isNotEmpty() }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Are you still watching${show?.let { " $it" } ?: ""}?")
            .setMessage(stillWatchingMessage(STILL_WATCHING_ANSWER_MS))
            .setPositiveButton("I'm still watching") { _, _ ->
                stillWatchingJob?.cancel()
                lastInteraction = SystemClock.elapsedRealtime()
                Log.i("SamFlix", "Still watching: yes")
                next()
            }
            .setNegativeButton("Stop") { _, _ -> stillWatchingJob?.cancel(); finish() }
            .setOnCancelListener { stillWatchingJob?.cancel(); finish() }
            .create()
        stillWatchingDialog = dialog
        dialog.showTv()
        stillWatchingJob = lifecycleScope.launch {
            val until = SystemClock.elapsedRealtime() + intent.getLongExtra(EXTRA_STILL_WATCHING_ANSWER_MS, STILL_WATCHING_ANSWER_MS)
            while (true) {
                val left = until - SystemClock.elapsedRealtime()
                if (left <= 0) break
                dialog.setMessage(stillWatchingMessage(left))
                delay(minOf(1_000L, left))
            }
            Log.i("SamFlix", "Still watching: no answer; stopping so the TV can sleep")
            dialog.setOnCancelListener(null)
            dialog.dismiss()
            sleepUntilPressed(next)
        }
    }

    private fun stillWatchingMessage(leftMs: Long): String {
        val s = (leftMs + 999) / 1000
        return "Playback will stop in ${s / 60}:${"%02d".format(s % 60)} unless you say you're still watching."
    }

    /** Ends the stream and lets the screen turn off; OK picks up again with [next]. */
    private fun sleepUntilPressed(next: () -> Unit) {
        startJob?.cancel()
        if (converting) session.let { old -> app.scope.launch { app.plex.stopTranscode(old) } }
        releasePlayer()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        playerView.keepScreenOn = false
        playerView.hideController()
        sleepView.visibility = View.VISIBLE
        asleepResume = next
    }

    /** OK after [sleepUntilPressed]: keep the screen on again and carry on. */
    private fun wake() {
        val next = asleepResume ?: return
        asleepResume = null
        sleepView.visibility = View.GONE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        playerView.keepScreenOn = true
        lastInteraction = SystemClock.elapsedRealtime()
        next()
    }

    /**
     * Tells the server where playback is (Plex, Tautulli, Continue Watching). For a download
     * the position is also kept on the device: if the server can't be reached it's sent on
     * later, and used to resume meanwhile (see [OfflineProgress]).
     */
    private fun report(state: String) {
        val current = item ?: return
        saveLoudness()
        val position = player?.currentPosition ?: return
        val s = playSession
        // Once a title's been reported stopped, nothing more is said about it: a late
        // "playing" would bring its session back in Plex beside the next one.
        synchronized(endedSessions) {
            if (s in endedSessions) return
            if (state == "stopped") {
                endedSessions.add(s)
                if (endedSessions.size > 50) endedSessions.remove(endedSessions.first())
            }
        }
        val local = localFile != null
        // Reports are still tried after a slow start from saved details (the server may well
        // be there); only when the viewer chose "Watch downloads" is it known to be away.
        val noServer = app.offline
        app.scope.launch {
            // One at a time, in order, across players: a report still on its way can't land
            // after a later "stopped".
            val told = !noServer && reportLock.withLock {
                withTimeoutOrNull(10_000) { app.plex.timeline(current.ratingKey, state, position, current.duration, s, local) } ?: false
            }
            if (!local) return@launch
            app.offlineProgress.record(current.ratingKey, position, current.duration, synced = told)
            if (!told) Log.i("SamFlix", "Progress kept on this device for later: ${current.title} at ${position / 1000} s ($state)")
            // The server's answering: catch up anything played while it wasn't.
            else if (app.offlineProgress.pending().isNotEmpty()) app.syncOfflineProgress()
        }
    }

    /** Voice and system playback controls; follows the current player (see [startPlayer]). */
    private var voiceControls: VoiceControls? = null

    private fun releasePlayer() {
        skipAnimator?.cancel()
        loopJob?.cancel()
        loopJob = null
        player?.let {
            it.removeListener(listener)
            it.release()
        }
        player = null
        playerView.player = null
        voiceControls?.player = null
        if (::subtitles.isInitialized) subtitles.setCues(emptyList())
        overlay.invalidate()
    }

    /** Can't be played on this TV at all: says why, and closes when it's read. */
    private fun refuse(message: String) {
        Log.w("SamFlix", "Not playable here: $message")
        AlertDialog.Builder(this).setTitle("Can't play this here").setMessage(message)
            .setPositiveButton("OK") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .showTv()
    }

    private fun fail(message: String) {
        Log.w("SamFlix", "Player closing: $message")
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }

    // ------------------------------------------------------------ display

    private fun currentDisplay(): Display? =
        if (Build.VERSION.SDK_INT >= 30) display else @Suppress("DEPRECATION") windowManager.defaultDisplay


    private val device by lazy { DeviceVideo(this) }

    private fun heightOf(resolution: String): Int = when (resolution.lowercase()) {
        "4k" -> 2160
        "1080" -> 1080
        "720" -> 720
        "576" -> 576
        "480", "sd" -> 480
        else -> 0
    }

    private fun describeVideo(video: PlexStream?, resolution: String): String {
        if (video == null) return "this video"
        val res = if (resolution.equals("4k", true)) "4K" else if (resolution.isNotEmpty()) "${resolution}p" else ""
        val codec = when (video.codec.lowercase()) { "hevc", "h265" -> "HEVC"; "h264" -> "H.264"; else -> video.codec.uppercase() }
        val depth = if (video.bitDepth >= 10) "10-bit" else ""
        return listOf(res, codec, depth).filter { it.isNotEmpty() }.joinToString(" ")
    }

    /**
     * Switches the TV to the refresh rate that best fits the video's frame rate (e.g.
     * 23.976 Hz for films), keeping the current resolution. Returns the mode asked for, if any.
     */
    private fun matchRefreshRate(fps: Float): Display.Mode? {
        val display = currentDisplay() ?: return null
        val current = display.mode
        fun mismatch(rate: Float): Float {
            val ratio = rate / fps
            val multiple = ratio.roundToInt().coerceAtLeast(1)
            return abs(ratio - multiple) / multiple
        }
        val best = display.supportedModes
            .filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
            .minWithOrNull(compareBy<Display.Mode>({ mismatch(it.refreshRate) }, { it.refreshRate }))
            ?: return null
        Log.i("SamFlix", "Refresh rate: video ${fps} fps, TV at ${current.refreshRate} Hz, offers " +
            display.supportedModes.filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
                .joinToString { "%.3f".format(it.refreshRate) })
        if (best.modeId == current.modeId || mismatch(best.refreshRate) > mismatch(current.refreshRate) - 0.0005f) return null
        window.attributes = window.attributes.apply { preferredDisplayModeId = best.modeId }
        return best
    }

    // ------------------------------------------------------------ chapters

    /** Chapter starts, with the start of the film counting as the first. */
    private fun chapterStarts(): List<Long> {
        val c = item?.chapters.orEmpty()
        return if (c.isEmpty()) c else (listOf(0L) + c).distinct()
    }

    /**
     * Scrubbing with chapters, as on Netflix: a press moves 10 seconds but stops on a
     * chapter mark it would pass, and holding the button jumps chapter to chapter. Works
     * by setting how far the progress bar's own next step goes, so it still shows the
     * scrubber and seeks when you let go. Returns true when the press is used up here.
     */
    /**
     * Left/right for seeking:
     *  - a press moves 10 seconds, stopping on a chapter mark it would pass;
     *  - holding scrubs continuously, faster the longer it's held, with the time (and
     *    chapter) shown large; on a file played directly the picture follows;
     *  - after [FAST_SCRUB_MS] of holding it snaps from chapter to chapter;
     *  - letting go jumps there once and carries on as before.
     */
    private fun scrubKey(event: KeyEvent) {
        val p = player ?: return
        val forward = event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || event.keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
        when {
            event.action == KeyEvent.ACTION_UP -> if (scrubbing) endScrub(p)
            event.repeatCount == 0 -> {
                if (scrubbing) endScrub(p)
                val target = stepTarget(p.currentPosition, forward, 0L) ?: return
                p.seekTo(target)
                showScrubLabel(target, forward, hideAfter = 900)
            }
            else -> scrubHeld(p, forward, event)
        }
    }

    private fun scrubHeld(p: ExoPlayer, forward: Boolean, event: KeyEvent) {
        val held = event.eventTime - event.downTime
        if (!scrubbing) {
            scrubbing = true
            scrubWasPlaying = p.playWhenReady
            p.playWhenReady = false
            scrubTarget = p.currentPosition
            scrubLastEvent = event.eventTime
            scrubLastPreview = 0L
            lastChapterJump = 0L
            if (!converting) p.setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC)
            playerView.showController()
        }
        val dt = (event.eventTime - scrubLastEvent).coerceIn(0L, 250L)
        scrubLastEvent = event.eventTime
        val duration = p.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        val starts = chapterStarts()
        if (held >= FAST_SCRUB_MS && starts.isNotEmpty()) {
            // Chapter to chapter, one at a time so you can see where you are.
            if (event.eventTime - lastChapterJump >= CHAPTER_REPEAT) {
                val next = if (forward) starts.firstOrNull { it > scrubTarget + 1_000 } else starts.lastOrNull { it < scrubTarget - 1_000 }
                if (next != null) {
                    scrubTarget = next
                    lastChapterJump = event.eventTime
                }
            }
        } else {
            // Speeds up from 15x to 60x over the first 2.5 s (and to 120x for titles
            // without chapters, if held on).
            val ramp = (held.toFloat() / FAST_SCRUB_MS).coerceIn(0f, 1f)
            var speed = 15f + 45f * ramp
            if (starts.isEmpty() && held > FAST_SCRUB_MS) speed = (60f + 60f * ((held - FAST_SCRUB_MS) / 2500f)).coerceAtMost(120f)
            scrubTarget += ((if (forward) 1 else -1) * speed * dt).toLong()
        }
        scrubTarget = scrubTarget.coerceIn(0L, (duration - 3_000).coerceAtLeast(0L))
        // Let the picture follow on direct play (quick keyframe seeks, a few a second).
        // A converted stream would restart on the server each time, so it waits for the end.
        if (!converting && event.eventTime - scrubLastPreview >= 300) {
            scrubLastPreview = event.eventTime
            p.seekTo(scrubTarget)
        }
        showScrubLabel(scrubTarget, forward, hideAfter = -1)
        playerView.showController()
    }

    private fun endScrub(p: ExoPlayer) {
        scrubbing = false
        p.setSeekParameters(androidx.media3.exoplayer.SeekParameters.DEFAULT)
        Log.i("SamFlix", "Scrubbed to ${scrubTarget}ms")
        p.seekTo(scrubTarget)
        p.playWhenReady = scrubWasPlaying
        showScrubLabel(scrubTarget, true, hideAfter = 1000, arrow = false)
    }

    /** The big time label above the progress bar while seeking: "▶▶  1:02:13  ·  Chapter 4". */
    private fun showScrubLabel(position: Long, forward: Boolean, hideAfter: Long, arrow: Boolean = true) {
        val starts = chapterStarts()
        val index = starts.indexOfLast { it <= position + 500 }
        val chapter = if (starts.isNotEmpty() && index >= 0) "  ·  " + chapterLabel(index, chapterName(starts[index])) else ""
        val sign = if (!arrow) "" else if (forward) "▶▶  " else "◀◀  "
        scrubView.text = "$sign${clock(position)}$chapter"
        scrubView.visibility = View.VISIBLE
        scrubHideJob?.cancel()
        if (hideAfter >= 0) scrubHideJob = lifecycleScope.launch {
            delay(hideAfter)
            if (!scrubbing) scrubView.visibility = View.GONE
        }
    }

    /** Where a press goes: 10 seconds, but stopping on a chapter mark it would pass. */
    private fun stepTarget(pos: Long, forward: Boolean, @Suppress("UNUSED_PARAMETER") heldMs: Long): Long? {
        val p = player ?: return null
        val starts = chapterStarts()
        val duration = p.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        val step = 10_000L
        val next = if (forward) starts.firstOrNull { it > pos + 1_000 } else starts.lastOrNull { it < pos - 1_000 }
        val target = when {
            forward && next != null && next <= pos + step -> next
            !forward && next != null && next >= pos - step -> next
            forward -> minOf(pos + step, duration)
            else -> maxOf(pos - step, 0L)
        }
        val index = starts.indexOf(target)
        Log.i("SamFlix", "Scrub ${if (forward) "forward" else "back"} from ${pos}ms to ${target}ms" + if (index >= 0) " (chapter ${index + 1})" else "")
        return target
    }

    private fun chooseChapter() {
        val p = player ?: return
        val starts = chapterStarts()
        if (starts.isEmpty()) return
        val current = starts.indexOfLast { it <= p.currentPosition + 500 }.coerceAtLeast(0)
        pick("Chapters", starts.mapIndexed { i, t -> "${chapterLabel(i, chapterName(t))}    ${clock(t)}" }, current) { which ->
            p.seekTo(starts[which])
        }
    }

    private fun chapterName(start: Long): String? = item?.chapterNames?.get(start)

    private fun clock(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    // ------------------------------------------------------------ remote

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val controlsVisible = playerView.isControllerFullyVisible
        val down = event.action == KeyEvent.ACTION_DOWN
        if (down) lastInteraction = SystemClock.elapsedRealtime()
        if (asleepResume != null && event.keyCode != KeyEvent.KEYCODE_BACK) {
            if (!down && event.keyCode in setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)) wake()
            return true
        }
        // Moving around the controls keeps them up; they hide 4 s after the last press.
        if (controlsVisible && down && event.keyCode != KeyEvent.KEYCODE_BACK) playerView.showController()
        when (event.keyCode) {
            KeyEvent.KEYCODE_BACK -> {
                if (!controlsVisible && skipAnimator?.isRunning == true) {
                    if (!down) cancelAutoSkip()
                    return true
                }
                if (controlsVisible) {
                    if (!down) playerView.hideController()
                    return true
                }
            }
            // Left/right on the progress bar, or with the controls hidden: a press steps
            // 10 seconds (stopping on a chapter mark), holding scrubs (see [scrubKey]).
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT ->
                if ((!controlsVisible || timeBar?.hasFocus() == true || scrubbing) && player != null && intent.getStringExtra(EXTRA_URL) == null) {
                    scrubKey(event)
                    return true
                }
            // The rewind and fast-forward buttons on Fire TV and other remotes work like
            // left/right with the controls hidden, whatever has focus.
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD ->
                if (player != null && intent.getStringExtra(EXTRA_URL) == null) {
                    scrubKey(event)
                    return true
                }
        }
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> if (!controlsVisible) {
                if (!down) {
                    val marker = activeMarker
                    if (marker != null) skip(marker) else playerView.showController()
                }
                return true
            }
        }
        return playerView.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)
    }

    override fun onStop() {
        super.onStop()
        stopDrawnSubtitle()
        stillWatchingJob?.cancel()
        stillWatchingDialog?.dismiss()
        startJob?.cancel()
        report("stopped")
        if (converting) {
            val s = session
            app.scope.launch { app.plex.stopTranscode(s) }
        }
        releasePlayer()
        voiceControls?.release()
        voiceControls = null
        if (!isFinishing) finish()
    }

    companion object {
        /** Progress reports go to Plex one at a time, in the order they were made. */
        private val reportLock = Mutex()
        /** Playback sessions already reported stopped. */
        private val endedSessions = LinkedHashSet<String>()
        private const val SIDECAR = "plex-sub-"
        private const val SKIP_COUNTDOWN_MS = 5000L
        /** Audio this device plays without trouble, best first (Dolby can be passed through). */
        private val COMPAT_CODECS = listOf("eac3", "ac3", "opus", "aac", "flac", "vorbis", "mp3")
        /** Holding left/right scrubs faster and faster for this long, then goes chapter to chapter. */
        private const val FAST_SCRUB_MS = 2500L
        /** How long a downloaded title waits for the server's details before using the saved ones. */
        private const val SERVER_WAIT_FOR_DOWNLOAD_MS = 3_000L
        /** Reconnection attempts after a dropped connection (about a minute and a half in all). */
        private const val NETWORK_RETRIES = 10
        /** A restart asked for this close to the end counts as the end. */
        private const val END_SLACK_MS = 3000L
        /** One chapter per this long while snapping. */
        private const val CHAPTER_REPEAT = 900L
        private const val EXTRA_KEY = "ratingKey"
        private const val EXTRA_RESUME = "resume"
        private const val EXTRA_URL = "url"
        private const val EXTRA_TITLE = "title"
        /** Testing: override the still-watching limit and the time to answer. */
        private const val EXTRA_STILL_WATCHING_MS = "stillWatchingMs"
        private const val EXTRA_STILL_WATCHING_ANSWER_MS = "stillWatchingAnswerMs"
        /** How long "Are you still watching?" waits for an answer. */
        private const val STILL_WATCHING_ANSWER_MS = 5 * 60_000L
        /** Converted Dolby Vision showing no picture this long after the player is ready: HDR10 instead. */
        private const val DV_START_TIMEOUT_S = 12

        /** Automated tests only: plays [ratingKey] with shorter still-watching times (0 keeps the normal ones). */
        /** Automated tests only: open the Picture button's choices a few seconds into playback. */
        @Volatile var openPictureForTest = false

        fun playForTest(ctx: Context, ratingKey: String, stillWatchingMs: Long, answerMs: Long, openPicture: Boolean = false) {
            openPictureForTest = openPicture
            val i = Intent(ctx, PlayerActivity::class.java).putExtra(EXTRA_KEY, ratingKey).putExtra(EXTRA_RESUME, false)
            if (stillWatchingMs > 0) i.putExtra(EXTRA_STILL_WATCHING_MS, stillWatchingMs)
            if (answerMs > 0) i.putExtra(EXTRA_STILL_WATCHING_ANSWER_MS, answerMs)
            ctx.startActivity(i)
        }

        fun play(ctx: Context, ratingKey: String, resume: Boolean) {
            ctx.startActivity(
                Intent(ctx, PlayerActivity::class.java).putExtra(EXTRA_KEY, ratingKey).putExtra(EXTRA_RESUME, resume)
            )
        }

        /** Plays a plain URL (a trailer) with no progress tracking. */
        fun playUrl(ctx: Context, url: String, title: String) {
            ctx.startActivity(Intent(ctx, PlayerActivity::class.java).putExtra(EXTRA_URL, url).putExtra(EXTRA_TITLE, title))
        }
    }
}
