package com.notdxbi.dxbi.tv

import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * The native player: plays the stream Stremio picked (MKV, HEVC, HDR and surround sound included,
 * as far as the TV's hardware can), with the addons' subtitles. Reports its position back so the
 * watch progress is kept.
 */
@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    private lateinit var playerView: PlayerView
    private lateinit var controls: Controls
    private var extras: PlayerHooks? = null
    /** A download being played (Downloads.kt): its id. It plays from the device, and keeps its own place */
    private var offlineId: String? = null
    // the subtitles' size (Stremio's setting), put back after the phone app's small window's bigger one
    private var subtitleSize = SubtitleView.DEFAULT_TEXT_SIZE_FRACTION
    private lateinit var zoom: PictureZoom
    private var party = false
    private val partyTick = object : Runnable {
        override fun run() {
            val exo = player ?: return
            val duration = durationOf(exo)
            PlaybackBus.listener?.onPartyTick(exo.currentPosition, duration, !exo.playWhenReady, exo.playbackState == Player.STATE_BUFFERING, exo.playbackParameters.speed)
            handler.postDelayed(this, 500)
        }
    }
    private val hideToast = Runnable { seekFlash.visibility = View.GONE }

    /** The page's watch party: plays, pauses and seeks with everyone, and says what's happening */
    fun control(json: String) {
        val exo = player ?: return
        val c = JSONObject(json)
        when (c.optString("cmd")) {
            "play" -> exo.play()
            "pause" -> exo.pause()
            "seek" -> exo.seekTo(c.optLong("ms"))
            // (a phone working this TV's player: TvReceiver)
            "toggle" -> if (exo.playWhenReady) exo.pause() else exo.play()
            "seekBy" -> {
                val duration = durationOf(exo)
                var to = maxOf(0L, exo.currentPosition + c.optLong("ms"))
                if (duration > 0) to = minOf(to, maxOf(0L, duration - SKIP_END_MS))
                exo.seekTo(to)
            }
            "rate" -> exo.setPlaybackSpeed(c.optDouble("rate", 1.0).toFloat())
            "close" -> finishWith()
            "party" -> {
                val on = c.optBoolean("on")
                if (on != party) {
                    party = on
                    handler.removeCallbacks(partyTick)
                    if (on) handler.post(partyTick)
                }
                controls.party(on, c.optString("code"), c.optJSONArray("people")?.let { list -> (0 until list.length()).map { list.optString(it) } } ?: emptyList())
            }
            "toast" -> {
                seekFlash.text = c.optString("text")
                seekFlash.visibility = View.VISIBLE
                handler.removeCallbacks(hideToast)
                handler.postDelayed(hideToast, 3500)
            }
        }
    }

    /** What's playing and where it is, for a phone working this TV (TvReceiver) */
    fun status(): JSONObject {
        val exo = player ?: return JSONObject().put("open", false).put("screen", "home")
        val state = exo.playbackState
        return JSONObject().put("open", true).put("screen", "player")
            .put("title", findViewById<TextView>(R.id.title).text.toString())
            .put("subtitle", findViewById<TextView>(R.id.subtitle).text.toString())
            .put("positionMs", exo.currentPosition)
            .put("durationMs", durationOf(exo))
            .put("paused", !exo.playWhenReady || state == Player.STATE_ENDED || state == Player.STATE_IDLE)
            .put("buffering", state == Player.STATE_BUFFERING)
    }

    /** The settings a phone working this TV can show and change (TvReceiver, PlayerOptions) */
    fun options(): JSONObject {
        val exo = player ?: return JSONObject().put("open", false)
        return PlayerOptions.read(exo, playerView, sound, zoom, subtitleDelayMs).put("open", true)
    }

    fun setOption(name: String, value: String): Boolean {
        val exo = player ?: return false
        return PlayerOptions.set(exo, playerView, sound, zoom, ::shiftSubtitles, name, value)
    }

    private val sound = SoundMode()
    @Volatile private var subtitleDelayMs = 0L
    private val refreshSubtitles = Runnable { player?.let { it.seekTo(it.currentPosition) } }
    // Up next: what's after this episode, how long the card counts down (0: never), the card's state
    private var nextTitle = ""
    private var nextArt = ""
    private var upNextSeconds = 0
    private var upNextLeft = 0
    private var upNextDismissed = false
    private lateinit var upNextCard: View
    private val upNextCount = object : Runnable {
        override fun run() {
            val exo = player ?: return
            if (upNextCard.visibility != View.VISIBLE) return
            if (exo.isPlaying) upNextLeft--
            findViewById<TextView>(R.id.up_next_count).text = upNextLeft.coerceAtLeast(0).toString()
            if (upNextLeft <= 0) finishWith(next = true) else handler.postDelayed(this, 1000)
        }
    }

    private inner class Renderers : DefaultRenderersFactory(this) {
        override fun buildTextRenderers(context: android.content.Context, output: TextOutput, outputLooper: Looper, extensionRendererMode: Int, out: ArrayList<Renderer>) {
            val own = ArrayList<Renderer>()
            super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, own)
            own.mapTo(out) { DelayedText(it) { subtitleDelayMs * 1000 } }
        }

        override fun buildAudioSink(context: android.content.Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
            DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(false) // (Dialogue boost works on 16-bit sound)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(sound))
                .build()
    }

    private val phone get() = (getSystemService(UI_MODE_SERVICE) as android.app.UiModeManager).currentModeType != Configuration.UI_MODE_TYPE_TELEVISION &&
        !packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    private lateinit var clock: TextView
    private var showClock = true
    private lateinit var seekFlash: TextView
    private var player: ExoPlayer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var closed = false
    private var lastError: String? = null
    private var lastText: List<String?> = emptyList()
    // Thai subtitles (ThaiSubtitles): the title's lookup; the stream as it was set up; whether its Thai
    // files are still to be added when they come (there was no Thai to start with), once a play; and,
    // while the stream is set up again with them, the audio track the viewer had picked
    private var thai: ThaiSubtitles.Job? = null
    private var mediaItem: MediaItem? = null
    private var thaiLate = false
    // (StreamFlix settings → Start with Thai subtitles: a Thai one comes on by itself. Off: Thai is only listed)
    private var thaiStart = false
    private var thaiResetting = false
    private var pickedAudio: String? = null
    private val thaiChanged: (ThaiSubtitles.Job) -> Unit = { handler.post { thaiArrived() } }
    // The video's length, kept for the moment the player doesn't know it while the stream is set up again
    private var knownDuration = 0L

    private val reportProgress = object : Runnable {
        override fun run() {
            report()
            handler.postDelayed(this, PROGRESS_INTERVAL_MS)
        }
    }
    private val hideFlash = Runnable { seekFlash.visibility = View.GONE }

    // Skip intro / recap / credits: the episode's times (seconds; end -1 = to the end), whether StreamFlix
    // skips by itself ("intro": intros and recaps, "all": credits too), and which were skipped already
    private class Segment(val type: String, val start: Double, val end: Double)
    private var segments: List<Segment> = emptyList()
    private var autoSkip = "off"
    private val autoSkipped = mutableSetOf<Segment>()
    private var showing: Segment? = null
    private lateinit var skipButton: TextView
    // A torrent played on the TV itself: how it's going, while the picture waits for it
    private var torrent = false
    private val torrentStatus = object : Runnable {
        override fun run() {
            val exo = player
            val waiting = exo == null || exo.playbackState == Player.STATE_BUFFERING || exo.playbackState == Player.STATE_IDLE
            val text = if (torrent && waiting) TorrentEngine.status() else null
            if (text != null) {
                seekFlash.text = text
                seekFlash.visibility = View.VISIBLE
            } else if (seekFlash.text.contains("peer") || seekFlash.text.startsWith("Finding")) {
                seekFlash.visibility = View.GONE
            }
            handler.postDelayed(this, 700)
        }
    }
    private val updateClock = object : Runnable {
        override fun run() {
            val exo = player
            if (exo != null) {
                val format = android.text.format.DateFormat.getTimeFormat(this@PlayerActivity)
                val duration = durationOf(exo)
                val left = if (duration > 0) ((duration - exo.currentPosition) / exo.playbackParameters.speed).toLong() else 0L
                val now = System.currentTimeMillis()
                clock.text = format.format(now) + if (left > 0) " · Ends at ${format.format(now + left)}" else ""
            }
            handler.postDelayed(this, 1000)
        }
    }
    private val checkSkip = object : Runnable {
        override fun run() {
            updateSkip()
            updateUpNext()
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Diary.start(this)
        // Phones play full screen sideways, like Netflix (either way round), unless the viewer chose
        // StreamFlix settings → Player → Turn with my phone; TVs stay landscape
        if (phone) requestedOrientation =
            if (getSharedPreferences("phone-cache", MODE_PRIVATE).getBoolean("playerTurns", false)) ActivityInfo.SCREEN_ORIENTATION_FULL_USER
            else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        setContentView(R.layout.activity_player)
        playerView = findViewById(R.id.player_view)
        clock = findViewById(R.id.clock)
        seekFlash = findViewById(R.id.seek_flash)
        skipButton = findViewById(R.id.skip_button)
        skipButton.setOnClickListener { doSkip() }

        val stream = JSONObject(intent.getStringExtra(EXTRA_STREAM) ?: "{}")
        Diary.note("player opened: ${stream.optString("url").take(200)} from ${stream.optLong("startMs", 0L) / 1000} s${if (savedInstanceState != null) " (made again by Android)" else ""}")
        // StreamFlix for phones: its controls, gestures, small window and downloads (none in StreamFlix TV)
        offlineId = stream.optString("offline").takeIf { it.isNotEmpty() }
        extras = Phone.player(host, stream)
        segments = stream.optJSONArray("skips")?.let { list ->
            (0 until list.length()).mapNotNull { i ->
                val o = list.optJSONObject(i) ?: return@mapNotNull null
                val type = o.optString("type")
                if (type !in setOf("intro", "recap", "credits")) return@mapNotNull null
                Segment(type, o.optDouble("start", 0.0), if (o.isNull("end")) -1.0 else o.optDouble("end", -1.0))
            }
        } ?: emptyList()
        autoSkip = stream.optString("autoSkip", "off")
        showClock = stream.optBoolean("clock", true)
        torrent = stream.optBoolean("torrent", false)
        findViewById<TextView>(R.id.title).text = stream.optString("title")
        findViewById<TextView>(R.id.subtitle).apply {
            text = stream.optString("subtitle")
            visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
        }

        stream.optJSONObject("subtitleStyle")?.let { styleSubtitles(it) }

        val url = stream.optString("url")
        if (url.isEmpty()) {
            finishWith(error = "no stream address")
            return
        }

        // Addons can ask for headers on their links (Stremio's proxyHeaders)
        val headers = mutableMapOf<String, String>()
        stream.optJSONObject("headers")?.let { h -> h.keys().forEach { k -> headers[k] = h.optString(k) } }
        val http = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            // a torrent's first bytes wait for its details and first pieces to come from peers
            .readTimeout(if (torrent) 150L else 30L, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
        // (an addon's own User-Agent replaces ours: Media3 would send both)
        val ownAgent = headers.keys.any { it.equals("User-Agent", ignoreCase = true) }
        val online = OkHttpDataSource.Factory(http)
            .setUserAgent(if (ownAgent) null else "dxbi-tv/${BuildConfigVersion.name(this)}")
            .setDefaultRequestProperties(headers)
        // (a link that leads on to the file is followed once a play, not at every seek: StickyRedirects)
        val followed = StickyRedirects(online)
        // (a download plays from the TV itself: the phone app's extras do the same on a phone)
        val dataSource = extras?.dataSource(followed) ?: if (offlineId != null) Downloads.playback(this) else followed

        // The TV's own decoders first, falling back to software ones when a format isn't supported
        val renderers = Renderers()
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)

        val exo = ExoPlayer.Builder(this, renderers)
            // (files on the TV too: the Thai subtitles it keeps. Everything from the network still goes through OkHttp)
            // (a subtitle line the player can't read is skipped, not the end of the video: SafeSubtitles;
            // an MKV whose subtitles are kept compressed plays too: MkvExtractors)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(this, dataSource), MkvExtractors()).setSubtitleParserFactory(SafeSubtitles()))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(SEEK_STEP_MS)
            .setSeekForwardIncrementMs(SEEK_STEP_MS)
            .build()
        player = exo
        playerView.player = exo
        val accent = try { Color.parseColor(stream.optString("accent")) } catch (_: Exception) { Color.parseColor("#E50914") }
        zoom = PictureZoom(playerView)
        subtitlesOnScreen()
        val next = stream.optJSONObject("next")
        nextTitle = next?.optString("title").orEmpty()
        nextArt = next?.optString("thumbnail").orEmpty()
        upNextSeconds = if (next == null) 0 else stream.optString("upNext", "10").toIntOrNull() ?: 0
        upNextCard = findViewById(R.id.up_next)
        controls = extras?.controls(exo, sound, zoom, accent, next != null, showClock)
            ?: PlayerControls(this, playerView, exo, sound, zoom, ::shiftSubtitles, accent, clock.takeIf { showClock }, next != null, ::seek, { PlaybackBus.listener?.onPartyLeave() }) { go -> finishWith(next = go) }
        PlaybackBus.player = this
        extras?.started(exo, controls)
        fitControls()
        findViewById<View>(R.id.up_next_play).setOnClickListener { finishWith(next = true) }
        findViewById<View>(R.id.up_next_cancel).setOnClickListener {
            upNextDismissed = true
            hideUpNext()
        }

        // Subtitles start in Stremio's subtitle language (Settings → Player) when StreamFlix's "Subtitles when
        // a video starts" is on: the page sends that language, and marks the subtitle file to start
        // with. Off (StreamFlix's default, like Netflix): pick one from the subtitles button.
        // With StreamFlix's Thai subtitles on (StreamFlix settings, on by default), the Thai ones are listed first
        // under the subtitles button; with "Start with Thai subtitles" too (off by default), a Thai one
        // starts on whenever the film or episode has one, before any other language.
        // With neither a start language nor Thai to start with, nothing shows by itself: a release's
        // own track marked "default" stays off as well (its "forced" one, the lines spoken in another
        // language, still shows).
        // Files with several audio tracks (dual-audio releases) start in Stremio's audio language
        // (Settings → Player), when they have it
        val thaiOn = stream.optBoolean("thaiSubtitles", false)
        thaiStart = thaiOn && stream.optBoolean("thaiStart", false)
        // (the subtitles menu: Thai, then English, then the file's other languages)
        if (thaiOn) (controls as? PlayerControls)?.subtitlesFirst = listOf(THAI_CODES, setOf("en", "eng", "english"))
        val audioLanguage = stream.optString("audioLanguage").ifEmpty { null }
        val subtitleLanguage = stream.optString("subtitleLanguage").ifEmpty { null }
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .apply {
                if (thaiStart) setPreferredTextLanguages(*listOfNotNull("th", subtitleLanguage).toTypedArray())
                else setPreferredTextLanguage(subtitleLanguage)
                if (!thaiStart && subtitleLanguage == null) setIgnoredTextSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            }
            .setSelectUndeterminedTextLanguage(false)
            .apply { if (audioLanguage != null) setPreferredAudioLanguage(audioLanguage) }
            .build()

        val subtitles = mutableListOf<MediaItem.SubtitleConfiguration>()
        var addonThai = 0
        stream.optJSONArray("subtitles")?.let { list ->
            for (i in 0 until list.length()) {
                val s = list.optJSONObject(i) ?: continue
                val subUrl = s.optString("url").takeIf { it.isNotEmpty() } ?: continue
                val lang = s.optString("lang")
                // (the page lists Thai first; the first one starts on)
                val isThai = thaiOn && lang.lowercase() in THAI_CODES
                if (isThai) addonThai++
                subtitles += MediaItem.SubtitleConfiguration.Builder(Uri.parse(subUrl))
                    .setId(extras?.subtitleId(s.optString("source", "addon"), i))
                    .setMimeType(subtitleMime(subUrl))
                    .setLanguage(lang.ifEmpty { null })
                    .setLabel(s.optString("label").ifEmpty { lang })
                    .setSelectionFlags(if ((thaiStart && isThai && addonThai == 1) || s.optBoolean("start")) C.SELECTION_FLAG_DEFAULT else 0)
                    .build()
            }
        }
        // The Thai files the app downloads, after any the addons offer: the ones it has go in now (the page
        // asked for them when the title's streams came up, so they're usually here). With no Thai to start
        // with and the lookup still going, the video starts anyway and thaiArrived adds them when they come
        if (thaiOn) thai = ThaiSubtitles.request(applicationContext, stream.optJSONObject("thaiLookup"))
        thai?.let { job ->
            job.listen(thaiChanged)
            val done = job.done
            val ready = job.ready
            subtitles.addAll(addonThai, thaiTracks(job, addonThai, ready))
            thaiLate = addonThai == 0 && ready == 0 && !done
        }

        val item = MediaItem.Builder()
            .setUri(Uri.parse(url))
            .setSubtitleConfigurations(subtitles)
            .build()
        mediaItem = item
        exo.setMediaItem(item, stream.optLong("startMs", 0L).coerceAtLeast(0L))
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) finishWith(ended = true, next = upNextSeconds > 0 && !upNextDismissed)
            }

            // A subtitle switched on mid-line only shows from its next line: a seek to where we are
            // brings the current one up straight away
            override fun onTracksChanged(tracks: Tracks) {
                val text = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }.flatMap { g -> (0 until g.length).filter { g.isTrackSelected(it) }.map { i -> g.getTrackFormat(i).id } }
                if (thaiResetting) {
                    // (the stream set up again with the Thai files, thaiArrived: its tracks come back with
                    // Thai on from where it stands, so no seek, which would start its loading over once more)
                    lastText = text
                    if (tracks.groups.isNotEmpty()) {
                        thaiResetting = false
                        pickAudioAgain()
                    }
                    return
                }
                if (text.isNotEmpty() && text != lastText) exo.seekTo(exo.currentPosition)
                lastText = text
            }

            override fun onPlayerError(error: PlaybackException) {
                Diary.note("player error at ${exo.currentPosition / 1000} s: ${error.errorCodeName}, ${error.cause?.javaClass?.simpleName}: ${error.cause?.message?.take(300)}, memory ${Diary.memory()}")
                if (again(exo, error)) return
                // (StreamFlix 2.38.5) A file host that still drops the connection in the end credits (pixeldrain
                // did, 50 s before the end), once again() has given up: that's the end of the episode, not
                // an error, and Up Next carries on
                if (!torrent && dropped(error)) {
                    val length = durationOf(exo)
                    if (length > 600_000 && exo.currentPosition >= length - 90_000) {
                        finishWith(ended = true, next = upNextSeconds > 0 && !upNextDismissed, positionMs = length, durationMs = length)
                        return
                    }
                }
                lastError = (if (torrent) TorrentEngine.failed() else null) ?: describe(error)
                // A phone: a format this player can't handle may play in another app. Handed on, it
                // closes without an error (the page would otherwise move on to another stream)
                if (!torrent && cantHandle(error) && Phone.offerOtherApp(this@PlayerActivity, stream, lastError ?: "") { elsewhere ->
                        finishWith(error = if (elsewhere) null else lastError)
                    }) return
                finishWith(error = lastError)
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) { extras?.changed() }
            override fun onIsPlayingChanged(isPlaying: Boolean) { extras?.changed() }
        })
        exo.prepare()
        exo.playWhenReady = true
        handler.postDelayed(reportProgress, PROGRESS_INTERVAL_MS)
        if (showClock) handler.post(updateClock)
        handler.postDelayed(checkSkip, 500)
        if (torrent) handler.post(torrentStatus)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            // Back leaves the player straight away, like Netflix (the position is kept)
            override fun handleOnBackPressed() {
                if (!controls.closePanel()) finishWith()
            }
        })
    }

    /**
     * With the controls hidden, the remote works like Netflix's: left/right skip 10 seconds, OK
     * pauses or plays. With the controls showing, the arrows move between them as usual.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val exo = player ?: return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN) {
            // (a button held down, repeating: see seek)
            keyHeld = event.repeatCount > 0
            heldFor = if (keyHeld) event.eventTime - event.downTime else 0L
            when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> { exo.playWhenReady = !exo.playWhenReady; controls.show(); return true }
                KeyEvent.KEYCODE_MEDIA_PLAY -> { exo.play(); return true }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> { exo.pause(); controls.show(); return true }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seek(+1); return true }
                KeyEvent.KEYCODE_MEDIA_REWIND -> { seek(-1); return true }
            }
            // OK presses Skip while it's up (and the controls aren't)
            if (showing != null && !controls.visible && (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER)) {
                doSkip()
                return true
            }
            if (controls.panelKey(event.keyCode)) return true
            if (controls.visible) controls.poke()
            // The up next card's buttons take the remote
            if (upNextCard.visibility == View.VISIBLE) return super.dispatchKeyEvent(event)
            if (!controls.visible) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> { seek(-1); return true }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> { seek(+1); return true }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        exo.playWhenReady = !exo.playWhenReady
                        controls.show()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> { controls.show(); return true }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun segmentEnd(s: Segment, durationMs: Long): Long =
        if (s.end < 0) durationMs else (s.end * 1000).toLong()

    private fun updateSkip() {
        val exo = player ?: return
        val duration = exo.duration.takeIf { it != C.TIME_UNSET } ?: return
        val now = exo.currentPosition
        // (not the last second of a part: pressing then would skip nothing)
        // (the up next card takes over from Skip credits)
        val seg = segments.firstOrNull { now >= (it.start * 1000).toLong() && now < segmentEnd(it, duration) - 1000 && !(it.type == "credits" && upNextSeconds > 0) }
        val auto = seg != null && (autoSkip == "all" || (autoSkip == "intro" && seg.type != "credits"))
        if (seg != null && auto && seg !in autoSkipped) {
            autoSkipped += seg
            doSkip(seg)
            return
        }
        if (seg == showing) return
        showing = seg
        if (seg == null) {
            skipButton.visibility = View.GONE
            return
        }
        skipButton.text = when (seg.type) {
            "intro" -> "Skip intro"
            "recap" -> "Skip recap"
            else -> "Skip credits"
        }
        skipButton.visibility = View.VISIBLE
        if (!controls.visible) skipButton.requestFocus()
    }

    private fun updateUpNext() {
        val exo = player ?: return
        if (upNextSeconds <= 0 || exo.duration == C.TIME_UNSET || exo.duration < 120_000) return
        val duration = exo.duration
        val credits = segments.firstOrNull { it.type == "credits" }?.let { (it.start * 1000).toLong() }?.takeIf { it > duration / 2 && it < duration }
        val at = credits ?: (duration - 30_000)
        if (exo.currentPosition < at - 2000) {
            upNextDismissed = false
            hideUpNext()
        } else if (exo.currentPosition >= at && !upNextDismissed && upNextCard.visibility != View.VISIBLE) {
            showUpNext()
        }
    }

    private fun showUpNext() {
        if (controls.visible) controls.hide()
        upNextLeft = upNextSeconds
        findViewById<TextView>(R.id.up_next_title).text = nextTitle
        findViewById<TextView>(R.id.up_next_count).text = upNextLeft.toString()
        upNextCard.visibility = View.VISIBLE
        findViewById<View>(R.id.up_next_play).requestFocus()
        handler.postDelayed(upNextCount, 1000)
        if (nextArt.startsWith("https://")) kotlin.concurrent.thread(name = "dxbi-up-next-art") {
            val art = try { java.net.URL(nextArt).openStream().use { BitmapFactory.decodeStream(it) } } catch (_: Exception) { null }
            if (art != null) runOnUiThread { findViewById<ImageView>(R.id.up_next_art).setImageBitmap(art) }
        }
    }

    private fun hideUpNext() {
        if (upNextCard.visibility != View.VISIBLE) return
        upNextCard.visibility = View.GONE
        handler.removeCallbacks(upNextCount)
        playerView.requestFocus()
    }

    /** The first [count] Thai files of [job] as subtitle tracks, numbered on from the [before] the addons offer */
    private fun thaiTracks(job: ThaiSubtitles.Job, before: Int, count: Int): List<MediaItem.SubtitleConfiguration> =
        (1..count).map { slot ->
            val n = before + slot
            MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(job.file(slot)))
                .setMimeType(MimeTypes.APPLICATION_SUBRIP)
                .setLanguage("th")
                .setLabel(if (n > 1) "Thai $n" else "Thai")
                .setSelectionFlags(if (thaiStart && n == 1) C.SELECTION_FLAG_DEFAULT else 0)
                .build()
        }

    /**
     * The lookup was still going when the video started, with no Thai to show: the first file to come
     * goes in, with any other there by then, once a play. Media3 can't give a playing video another
     * subtitle file, so the stream is set up again with them, where it stands: next to nothing while it
     * is still starting, a short wait for the picture after that. Not when the viewer has picked
     * subtitles or Off in the meantime, or the video is at its end.
     */
    private fun thaiArrived() {
        val exo = player ?: return
        val job = thai ?: return
        val item = mediaItem ?: return
        if (!thaiLate || closed) return
        val ready = job.ready
        if (ready == 0) {
            if (job.done) thaiLate = false
            return
        }
        val params = exo.trackSelectionParameters
        if (C.TRACK_TYPE_TEXT in params.disabledTrackTypes || params.overrides.keys.any { it.type == C.TRACK_TYPE_TEXT }) {
            thaiLate = false
            return
        }
        // (the video's own Thai track is on already: nothing to add, and no reason to stop the picture. A
        // release's own track is timed to it; a downloaded one may not be)
        val ownThai = exo.currentTracks.groups.any { g ->
            g.type == C.TRACK_TYPE_TEXT && (0 until g.length).any { g.isTrackSelected(it) && g.getTrackFormat(it).language?.lowercase() in THAI_CODES }
        }
        if (ownThai) {
            thaiLate = false
            return
        }
        // (a menu that's open lists the tracks as they are now: it waits until the menu is closed, and
        // a pick made there stands)
        if (controls.panelOpen) {
            handler.postDelayed({ thaiArrived() }, 1000)
            return
        }
        thaiLate = false
        val state = exo.playbackState
        if (state == Player.STATE_IDLE || state == Player.STATE_ENDED || upNextCard.visibility == View.VISIBLE) return
        // (Thai that doesn't start on by itself is only for the subtitles menu: worth setting the stream
        // up again while it is still starting, not a wait for the picture once the film is under way)
        if (!thaiStart && state == Player.STATE_READY && exo.currentPosition > LATE_THAI_MS) {
            Log.i("dxbi", "Thai subtitles came ${exo.currentPosition} ms in: not added to this play (they aren't set to start on)")
            return
        }
        val local = item.localConfiguration ?: return
        if (exo.currentMediaItem?.localConfiguration?.uri != local.uri) return
        val withThai = item.buildUpon()
            .setSubtitleConfigurations(thaiTracks(job, 0, ready) + local.subtitleConfigurations)
            .build()
        // The playing position, play or pause, speed and the subtitle timing stay as they are. A picked
        // audio track is found again once the tracks are back (pickAudioAgain); the length is kept for
        // the reports to the page while the player doesn't know it (durationOf)
        pickedAudio = params.overrides.values.firstOrNull { it.type == C.TRACK_TYPE_AUDIO }
            ?.let { o -> o.trackIndices.firstOrNull()?.let { o.mediaTrackGroup.getFormat(it).id } }
        durationOf(exo)
        thaiResetting = true
        // (the last picture stays up while it buffers, rather than a black screen)
        playerView.setKeepContentOnPlayerReset(true)
        mediaItem = withThai
        Log.i("dxbi", "Thai subtitles came after the start: $ready added at ${exo.currentPosition} ms (${if (state == Player.STATE_READY) "playing" else "starting"})")
        exo.setMediaItem(withThai, /* resetPosition = */ false)
    }

    /**
     * The audio track the viewer had picked, found again after the stream was set up again with the
     * Thai files: the tracks are new ones (and their ids gain "0:" when the stream had no subtitles
     * before), so it goes by the track's own id in the file
     */
    private fun pickAudioAgain() {
        val exo = player ?: return
        val id = pickedAudio?.substringAfterLast(':') ?: return
        pickedAudio = null
        for (g in exo.currentTracks.groups) {
            if (g.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until g.length) {
                if (g.getTrackFormat(i).id?.substringAfterLast(':') != id) continue
                if (!g.isTrackSelected(i)) {
                    exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                        .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i))
                        .build()
                }
                return
            }
        }
    }

    /** The video's length; while the stream is set up again (thaiArrived), the one it had. 0 before it's known */
    private fun durationOf(exo: ExoPlayer): Long {
        val duration = exo.duration
        if (duration != C.TIME_UNSET && duration > 0) knownDuration = duration
        return knownDuration
    }

    /** Moves the subtitles by [byMs] and returns where they are now */
    private fun shiftSubtitles(byMs: Long): Long {
        if (byMs != 0L) {
            subtitleDelayMs += byMs
            // lines already passed only come back from a seek; once, after the last press
            handler.removeCallbacks(refreshSubtitles)
            handler.postDelayed(refreshSubtitles, 600)
        }
        return subtitleDelayMs
    }

    fun refit() = fitControls()

    private fun fitControls() {
        val config = resources.configuration
        controls.fit(config.screenWidthDp, config.orientation == Configuration.ORIENTATION_PORTRAIT)
    }

    // (Every change of the screen is taken here, and none makes Android build the player again: see
    // the manifest. A TV coming on, or its HDR mode changing, is such a change, and a player built
    // again was a player closed.)
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Diary.note("player: the screen changed (hdr ${newConfig.isScreenHdr}, wide colour ${newConfig.isScreenWideColorGamut}, ${newConfig.screenWidthDp}x${newConfig.screenHeightDp} dp)")
        if (::controls.isInitialized) fitControls()
    }

    private fun doSkip(seg: Segment? = showing) {
        val exo = player ?: return
        val s = seg ?: return
        val duration = exo.duration.takeIf { it != C.TIME_UNSET } ?: return
        exo.seekTo(segmentEnd(s, duration).coerceAtMost(duration))
        showing = null
        skipButton.visibility = View.GONE
        playerView.requestFocus()
    }

    // Skips with the remote. The first press goes at once; presses that follow quickly add up
    // ("+40 s") and go as one skip when they stop. Every skip outside what is loaded opens the
    // stream again, so a button pressed a few times, or held (a remote repeats twenty times a
    // second), was a burst of openings, each dropping the one before: more than the TV's decoder
    // and the stream's server would take, and the play ended.
    private var skipFrom = C.TIME_UNSET // where the run of presses began
    private var skipTo = C.TIME_UNSET // where a run has got to, while it waits to go
    private var skipAt = 0L // when the last press was
    private var keyHeld = false // the press being handled is a held button's repeat
    private var heldFor = 0L // and how long that button has been down, in ms

    // A held button goes faster the longer it is held: ten seconds a count at first, then thirty,
    // then a minute, then two. Twenty minutes is about six seconds of holding and half an hour
    // about eight, and the label shows where it has got to all the while. It still goes as one skip
    // when the button is let go: the stream is opened once, wherever the hold ends.
    private fun step(): Long = SEEK_STEP_MS * when {
        !keyHeld || heldFor < 1500 -> 1
        heldFor < 4000 -> 3
        heldFor < 8000 -> 6
        else -> 12
    }

    private fun span(seconds: Long): String = when {
        seconds < 60 -> "$seconds s"
        seconds % 60 == 0L -> "${seconds / 60} min"
        else -> "${seconds / 60} min ${seconds % 60} s"
    }
    private val commitSkip = Runnable {
        val exo = player
        val to = skipTo
        skipTo = C.TIME_UNSET
        if (exo != null && to != C.TIME_UNSET && !closed) {
            Diary.note("skip to ${to / 1000} s (a run of presses, from ${skipFrom / 1000} s)")
            exo.seekTo(to)
        }
    }

    private fun seek(direction: Int) {
        val exo = player ?: return
        val now = SystemClock.elapsedRealtime()
        val since = now - skipAt
        // (a held button's repeats: a few a second count, not all twenty. Presses of their own all
        // count, however quick)
        if (keyHeld && since in 0 until SKIP_REPEAT_MS) return
        skipAt = now
        val run = skipTo != C.TIME_UNSET || since < SKIP_RUN_MS
        val here = exo.currentPosition
        if (!run || skipFrom == C.TIME_UNSET) skipFrom = here
        val duration = exo.duration.takeIf { it != C.TIME_UNSET && it > 0 }
        var to = maxOf(0L, (if (skipTo != C.TIME_UNSET) skipTo else here) + direction * step())
        // (never onto the very end, which is where a held button runs to: a skip that lands there
        // ends the play, marks it watched and starts the next episode, or sits there loading)
        if (duration != null) to = minOf(to, maxOf(here, duration - SKIP_END_MS))
        handler.removeCallbacks(commitSkip)
        if (run) {
            skipTo = to
            handler.postDelayed(commitSkip, SKIP_SETTLE_MS)
        } else if (to != here) {
            Diary.note("skip to ${to / 1000} s (from ${here / 1000} s)")
            exo.seekTo(to)
        }
        val by = (to - skipFrom) / 1000
        seekFlash.text = "${if (by < 0) "−" else "+"}${span(kotlin.math.abs(by))}   ${clock(to)}"
        seekFlash.visibility = View.VISIBLE
        handler.removeCallbacks(hideFlash)
        handler.postDelayed(hideFlash, 900)
    }

    // A play that fails once it is under way (a skip the server answered badly, a decoder that
    // wouldn't start again after one) is taken up again from where it stood, twice at most in a
    // minute, before it is given up. A stream that never started is a bad stream: no second try.
    private var againCount = 0
    private var againAt = 0L
    private fun again(exo: ExoPlayer, error: PlaybackException): Boolean {
        if (closed || torrent || durationOf(exo) <= 0) return false
        val now = SystemClock.elapsedRealtime()
        if (now - againAt > AGAIN_WINDOW_MS) againCount = 0
        // (a server that answers "too many requests" or "busy" is given a moment before each try,
        // and a third one: asked again at once it answers the same)
        val code = (error.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode
        val busy = code == 429 || code == 503
        // Data the player can't make sense of (a file a debrid service hasn't all got yet reads as
        // gaps: "no valid varint length mask"): once more, then the page moves on to another stream
        // of the title, rather than three tries over twenty seconds on this one
        // (the player wraps what went wrong in its loader: the cause's cause)
        val garbled = generateSequence(error.cause) { it.cause }.take(3).any { it is IllegalStateException || it is androidx.media3.common.ParserException }
        if (againCount >= (if (busy) 3 else if (garbled) 1 else 2)) return false
        againCount++
        againAt = now
        Log.w("dxbi", "the player stopped at ${exo.currentPosition} ms (${error.errorCodeName}: ${error.cause?.javaClass?.simpleName}): starting again from there, try $againCount")
        handler.removeCallbacks(commitSkip)
        skipTo = C.TIME_UNSET
        Diary.note("starting again from ${exo.currentPosition / 1000} s, try $againCount${if (busy) ", after a wait: the server answered $code" else ""}")
        if (busy) {
            val wait = AGAIN_BUSY_MS * againCount
            seekFlash.text = "The stream's server is busy: trying again"
            seekFlash.visibility = View.VISIBLE
            handler.removeCallbacks(hideFlash)
            handler.postDelayed(hideFlash, wait + 1500)
            handler.postDelayed({ if (!closed && player === exo) exo.prepare() }, wait)
        } else {
            exo.prepare()
        }
        return true
    }

    private fun report() {
        val exo = player ?: return
        val duration = durationOf(exo)
        // A pause and a wait for data go to the page apart: the Simkl scrobbler there must not take a
        // stall at the moment of a report for the viewer pausing (Stremio's progress treats both as not playing)
        val state = exo.playbackState
        val paused = !exo.playWhenReady || state == Player.STATE_ENDED || state == Player.STATE_IDLE
        if (!keep(exo.currentPosition, duration, ended = false)) PlaybackBus.listener?.onProgress(exo.currentPosition, duration, paused, state == Player.STATE_BUFFERING)
    }

    /**
     * Where the video got to, kept by the phone app's extras or by a download itself: true when the
     * page isn't to be told (it didn't start this one)
     */
    private fun keep(positionMs: Long, durationMs: Long, ended: Boolean): Boolean {
        extras?.let { return it.keep(positionMs, durationMs, ended) }
        val id = offlineId ?: return false
        Downloads.leftAt(id, positionMs, durationMs, ended)
        return true
    }

    /** Closes the player and says how it went ([positionMs]/[durationMs]: where another app left it, instead of this one) */
    private fun finishWith(ended: Boolean = false, error: String? = null, next: Boolean = false, positionMs: Long? = null, durationMs: Long? = null) {
        if (closed) return
        closed = true
        Diary.note("player closed${if (ended) " at the end" else ""}${if (next) ", on to the next" else ""}${if (error != null) ", with an error: $error" else ""}, at ${(positionMs ?: player?.currentPosition ?: 0L) / 1000} s, memory ${Diary.memory()}")
        handler.removeCallbacksAndMessages(null)
        if (::controls.isInitialized) controls.release()
        val exo = player
        val duration = durationMs?.takeIf { it > 0 } ?: exo?.let { durationOf(it) } ?: 0L
        val position = if (ended) duration else positionMs ?: exo?.currentPosition ?: 0L
        if (!keep(position, duration, ended)) PlaybackBus.closed(position, duration, ended, error, next)
        if (torrent) TorrentEngine.close()
        finish()
    }

    override fun onPause() {
        super.onPause()
        // Leaving the app (Home button) pauses, unless it carries on in the phone app's small window;
        // the progress so far is kept
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N || !isInPictureInPictureMode) player?.pause()
        report()
    }

    // StreamFlix left with the player open (Home, the TV asleep): MainActivity stopped when the player opened
    // and doesn't see it, so when it began is kept, and whether that was long enough to leave the page
    // stale (MainActivity.onStart) is worked out once StreamFlix is back on screen: here, or in MainActivity
    // when the home screen's start closes the player instead (or it closed while StreamFlix was away)
    override fun onStart() {
        super.onStart()
        PlaybackBus.backOnScreen()
    }

    override fun onStop() {
        super.onStop()
        if (!isFinishing) PlaybackBus.playerLeftAt = SystemClock.elapsedRealtime()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        extras?.leaving()
    }

    /** The phone app's small window (StreamFlix TV never opens one): just the picture in it, a little bigger subtitles */
    override fun onPictureInPictureModeChanged(inPip: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(inPip, newConfig)
        if (inPip) {
            if (::controls.isInitialized) controls.hide()
            skipButton.visibility = View.GONE
            seekFlash.visibility = View.GONE
            if (::upNextCard.isInitialized) upNextCard.visibility = View.GONE
            playerView.subtitleView?.setFractionalTextSize(subtitleSize * 1.6f)
        } else {
            playerView.subtitleView?.setFractionalTextSize(subtitleSize)
            // The small window was closed (not opened back up): the video's over
            if (lifecycle.currentState == Lifecycle.State.CREATED) finishWith()
        }
    }

    /** What the phone app's part of the player can ask of it */
    private val host = object : PlayerHost {
        override val activity get() = this@PlayerActivity
        override val playerView get() = this@PlayerActivity.playerView
        override val seekFlash get() = this@PlayerActivity.seekFlash
        override fun seek(direction: Int) = this@PlayerActivity.seek(direction)
        override fun shiftSubtitles(byMs: Long) = this@PlayerActivity.shiftSubtitles(byMs)
        override fun leaveParty() { PlaybackBus.listener?.onPartyLeave() }
        override fun finishWith(ended: Boolean, next: Boolean, positionMs: Long?, durationMs: Long?) =
            this@PlayerActivity.finishWith(ended = ended, next = next, positionMs = positionMs, durationMs = durationMs)

        override fun flash(text: String, forMs: Long) {
            handler.removeCallbacks(hideFlash)
            if (text.isEmpty()) {
                seekFlash.visibility = View.GONE
                return
            }
            seekFlash.text = text
            seekFlash.visibility = View.VISIBLE
            handler.postDelayed(hideFlash, forMs)
        }
    }

    /**
     * Media3 draws subtitles inside the picture's frame, so zooming in (or Fill, or removing black
     * bars) scaled them with the picture and pushed them off the screen. They're drawn over the
     * player instead, over the part of the picture that's on screen: under the video as before,
     * and never past the screen's edges whatever the zoom. Re-measured only when the frame moves.
     */
    private fun subtitlesOnScreen() {
        val subs = playerView.subtitleView ?: return
        val overlay = playerView.overlayFrameLayout ?: return
        val frame = playerView.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame) ?: return
        if (subs.parent !== overlay) {
            (subs.parent as? android.view.ViewGroup)?.removeView(subs)
            overlay.addView(subs, android.widget.FrameLayout.LayoutParams(0, 0))
        }
        var last = android.graphics.Rect()
        playerView.viewTreeObserver.addOnPreDrawListener {
            // the frame as drawn (scaled about its centre, then moved), within the player
            val cx = frame.left + frame.width / 2f + frame.translationX
            val cy = frame.top + frame.height / 2f + frame.translationY
            val hw = frame.width * frame.scaleX / 2f
            val hh = frame.height * frame.scaleY / 2f
            val shown = android.graphics.Rect(
                maxOf(0, (cx - hw).toInt()), maxOf(0, (cy - hh).toInt()),
                minOf(playerView.width, (cx + hw).toInt()), minOf(playerView.height, (cy + hh).toInt()),
            )
            if (shown.width() <= 0 || shown.height() <= 0 || shown == last) return@addOnPreDrawListener true
            last = shown
            subs.layoutParams = (subs.layoutParams as android.widget.FrameLayout.LayoutParams).apply {
                width = shown.width()
                height = shown.height()
                leftMargin = shown.left
                topMargin = shown.top
            }
            false // drawn on the next frame, at the new size
        }
    }

    override fun onDestroy() {
        if (!closed) Diary.note("player destroyed by Android while it played (finishing $isFinishing, for a screen change $isChangingConfigurations)")
        if (!closed) finishWith()
        handler.removeCallbacksAndMessages(null)
        if (PlaybackBus.player === this) PlaybackBus.player = null
        thai?.unlisten(thaiChanged)
        if (::controls.isInitialized) controls.release()
        if (::zoom.isInitialized) zoom.release()
        extras?.release()
        player?.release()
        player = null
        super.onDestroy()
    }

    /**
     * Stremio's subtitle settings (size, colours, outline, position) instead of the player's white
     * text on black boxes. Colours come as #RRGGBB or #RRGGBBAA.
     */
    private fun styleSubtitles(style: JSONObject) {
        val view = playerView.subtitleView ?: return
        fun color(key: String, fallback: Int): Int {
            val hex = style.optString(key).removePrefix("#")
            val v = hex.toLongOrNull(16) ?: return fallback
            return when (hex.length) {
                6 -> (0xFF000000 or v).toInt()
                8 -> ((v and 0xFF) shl 24 or (v ushr 8)).toInt()
                else -> fallback
            }
        }
        val opacity = (style.optDouble("opacity", 100.0) / 100).coerceIn(0.0, 1.0)
        val text = color("text", Color.WHITE).let { Color.argb((Color.alpha(it) * opacity).toInt(), Color.red(it), Color.green(it), Color.blue(it)) }
        val outline = color("outline", Color.BLACK)
        val typeface = if (style.optBoolean("bold")) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        view.setStyle(CaptionStyleCompat(
            text,
            color("background", Color.TRANSPARENT),
            Color.TRANSPARENT,
            if (Color.alpha(outline) > 0) CaptionStyleCompat.EDGE_TYPE_OUTLINE else CaptionStyleCompat.EDGE_TYPE_NONE,
            outline,
            typeface,
        ))
        // the file's own colours and sizes would win over these otherwise
        view.setApplyEmbeddedStyles(false)
        view.setApplyEmbeddedFontSizes(false)
        val size = style.optDouble("size", 100.0).coerceIn(50.0, 300.0) / 100
        subtitleSize = (SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * size).toFloat()
        view.setFractionalTextSize(subtitleSize)
        // Stremio's offset is how far up from the bottom of the picture the lines sit
        val offset = style.optDouble("offset", 5.0).coerceIn(0.0, 40.0) / 100
        view.setBottomPaddingFraction(0f)
        view.addOnLayoutChangeListener { v, _, top, _, bottom, _, _, _, _ ->
            val pad = ((bottom - top) * offset).toInt()
            if (v.paddingBottom != pad) v.post { v.setPadding(0, 0, 0, pad) }
        }
    }

    private fun subtitleMime(url: String): String {
        val path = Uri.parse(url).lastPathSegment?.lowercase() ?: ""
        return when {
            path.endsWith(".vtt") -> MimeTypes.TEXT_VTT
            path.endsWith(".ass") || path.endsWith(".ssa") -> MimeTypes.TEXT_SSA
            path.endsWith(".ttml") || path.endsWith(".dfxp") -> MimeTypes.APPLICATION_TTML
            else -> MimeTypes.APPLICATION_SUBRIP
        }
    }

    /** The connection broke or the server went quiet: the same stream may well carry on */
    private fun dropped(error: PlaybackException): Boolean = error.errorCode in setOf(
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
        PlaybackException.ERROR_CODE_TIMEOUT,
    )

    /** Errors about the file itself (its format or codecs), not the connection: another player may manage */
    private fun cantHandle(error: PlaybackException): Boolean = error.errorCode in setOf(
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
    )

    private fun describe(error: PlaybackException): String = when (error.errorCode) {
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "the server refused it"
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "the connection failed"
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ->
            // No software decoders are bundled: DTS and TrueHD audio (common in BluRay rips) only play
            // on TVs that decode them
            "this ${if (extras != null) "phone" else "TV"} can't decode its video or audio format (DTS and TrueHD audio often can't play: pick a release with AAC, AC3 or DD+ audio)"
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> "its file format isn't supported"
        else -> error.errorCodeName.removePrefix("ERROR_CODE_").lowercase().replace('_', ' ')
    }

    private fun clock(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    companion object {
        const val EXTRA_STREAM = "stream"
        // How addons write Thai
        private val THAI_CODES = setOf("th", "tha", "thai")
        private const val PROGRESS_INTERVAL_MS = 5000L
        private const val SEEK_STEP_MS = 10_000L
        private const val LATE_THAI_MS = 15_000L
        private const val SKIP_REPEAT_MS = 180L
        private const val SKIP_RUN_MS = 700L
        private const val SKIP_SETTLE_MS = 450L
        private const val SKIP_END_MS = 10_000L
        private const val AGAIN_WINDOW_MS = 60_000L
        private const val AGAIN_BUSY_MS = 3000L
    }
}
