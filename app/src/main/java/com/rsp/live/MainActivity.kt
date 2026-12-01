package com.rsp.live

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.R
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.PlayerConstants
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.YouTubePlayer
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.listeners.AbstractYouTubePlayerListener
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.options.IFramePlayerOptions
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.views.YouTubePlayerView
import com.rsp.live.ui.EqCurveView
import com.rsp.live.ui.RotaryKnobView
import com.rsp.live.ui.VerticalFaderView
import com.rsp.live.ui.VuMeterView
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private data class StripViews(
        val root: View,
        val tvName: TextView,
        val ivYoutubeBadge: ImageView,
        val btnDenoise: TextView,
        val btnEq: TextView,
        val btnComp: TextView,
        val btnPresence: TextView,
        val fader: VerticalFaderView,
        val vuMeter: VuMeterView,
        val btnMute: TextView,
        val btnSolo: TextView
    )

    private lateinit var audioManager: AudioManager
    private lateinit var internalCapturer: InternalAudioCapturer
    private val projectState: MixerProjectState
        get() = PresetManager.sharedState

    private var audioFocusRequest: AudioFocusRequest? = null
    private val searchExecutor = Executors.newSingleThreadExecutor()

    // Header Views
    private lateinit var tvUsbInputStatus: TextView
    private lateinit var tvOutputRouteStatus: TextView
    private lateinit var tvLatencyBadge: TextView
    private lateinit var btnCaptureBgm: TextView
    private lateinit var btnFloatMode: TextView
    private lateinit var spinnerPreset: Spinner
    private lateinit var btnSaveProject: TextView

    // YouTube + Transport Views
    private lateinit var youtubePlayerView: YouTubePlayerView
    private lateinit var webViewYoutubeFallback: WebView
    private lateinit var tvYoutubeStatus: TextView
    private lateinit var btnYoutubeMode: TextView
    private lateinit var btnReloadYoutube: TextView
    private lateinit var etYoutubeSearch: EditText
    private lateinit var btnPlayYoutube: TextView
    private lateinit var btnYtShuffle: TextView
    private lateinit var btnYtPrev: TextView
    private lateinit var btnYtPlayPause: TextView
    private lateinit var btnYtNext: TextView
    private lateinit var btnYtRepeat: TextView
    private lateinit var badgeYtCaptureStatus: TextView
    private lateinit var tvCurrentTrackTitle: TextView

    // TC Vocal FX Views
    private lateinit var btnFxKeyScale: TextView
    private lateinit var btnFxAutoTune: TextView
    private lateinit var btnFxHarmony: TextView
    private lateinit var btnFxDoubler: TextView
    private lateinit var btnFxOctave: TextView
    private lateinit var btnFxMegaphone: TextView
    private lateinit var btnFxNatural: TextView

    // Bottom 5 Mixer Card Views
    private lateinit var stripViewsList: List<StripViews>
    private lateinit var faderMaster: VerticalFaderView
    private lateinit var vuMasterLeft: VuMeterView
    private lateinit var vuMasterRight: VuMeterView
    private lateinit var tvMasterDb: TextView
    private lateinit var btnSoftLimiter: TextView
    private lateinit var btnStudioGlue: TextView
    private lateinit var knobAuxReverb: RotaryKnobView
    private lateinit var tvAuxRevVal: TextView

    // Playback & YouTube state
    private var activeYouTubePlayer: YouTubePlayer? = null
    private var youtubePlayerInitialized = false
    private var useWebViewFallback = false
    private var isYoutubePlaying = false
    private var isShuffleEnabled = false
    private var isRepeatEnabled = false

    private val karaokePlaylist = mutableListOf(
        KaraokeTrackItem("Acoustic Karaoke Backing Track", "Starter Track", "M7lc1UVf-VE", "YT"),
        KaraokeTrackItem("Pop Ballad Karaoke Instrumental", "Karaoke Mix", "5qap5aO4i9A", "YT"),
        KaraokeTrackItem("Live Band Backing Track C Major", "Studio Backing", "jfKfPfyJRdk", "YT")
    )
    private var currentPlaylistIdx = 0

    private var ignorePresetCallback = true
    private var isSyncingUi = false
    private var pendingStartFloatAfterOverlayGrant = false
    private var lastAutoKeyPollMs = 0L

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> Unit
            AudioManager.AUDIOFOCUS_LOSS -> {
                audioManager.mode = AudioManager.MODE_NORMAL
            }
        }
    }

    private val sharedStateListener: () -> Unit = {
        runOnUiThread {
            if (!isFinishing && !isDestroyed && ::stripViewsList.isInitialized) {
                syncUiFromState()
            }
        }
    }

    // 60fps VU Meter & Auto-Key Sync polling
    private val vuHandler = Handler(Looper.getMainLooper())
    private val vuBuffer = FloatArray(6)
    private val vuPollRunnable = object : Runnable {
        override fun run() {
            if (PresetManager.engineStarted && ::stripViewsList.isInitialized) {
                AudioEngineBridge.nativeGetVuLevels(vuBuffer)
                for (i in 0 until 4) {
                    stripViewsList[i].vuMeter.level = vuBuffer[i]
                }
                vuMasterLeft.level = vuBuffer[4]
                vuMasterRight.level = vuBuffer[5]

                val now = System.currentTimeMillis()
                if (now - lastAutoKeyPollMs >= 240L) {
                    lastAutoKeyPollMs = now
                    val guardTripped = AudioEngineBridge.nativeIsFeedbackGuardTriggered()
                    if (guardTripped) {
                        tvOutputRouteStatus.text = "GUARD: DUCK"
                        tvOutputRouteStatus.setTextColor(0xFFD97706.toInt())
                    } else {
                        updateMonitorBadge()
                    }
                    if (projectState.fxAutoKey) {
                        val detKey = AudioEngineBridge.nativeGetDetectedKey()
                        btnFxKeyScale.text = "KEY: AUTO (${PresetManager.formatDetectedKeyLabel(detKey)})"
                    }
                }
            }
            vuHandler.postDelayed(this, 16L)
        }
    }

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refreshHardwareAudioRouting(restartStreams = true)
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refreshHardwareAudioRouting(restartStreams = true)
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val recordGranted = grants[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!recordGranted) {
            Toast.makeText(
                this,
                "Izin mikrofon diperlukan untuk input Channel 1 & Channel 2",
                Toast.LENGTH_LONG
            ).show()
        }
        startAudioEngine()
    }

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (Settings.canDrawOverlays(this)) {
            if (pendingStartFloatAfterOverlayGrant) {
                pendingStartFloatAfterOverlayGrant = false
                launchFloatingOverlay()
            }
        } else {
            pendingStartFloatAfterOverlayGrant = false
            Toast.makeText(
                this,
                "Izin Jendela Mengambang belum diaktifkan",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                val projection = mgr.getMediaProjection(result.resultCode, result.data!!)
                val sr = AudioEngineBridge.nativeGetSampleRate().takeIf { it > 0 } ?: 48000
                val started = if (projection != null) {
                    internalCapturer.startCapture(projection, sr)
                } else {
                    false
                }
                if (!started) {
                    MediaProjectionService.stop(this)
                    updateCaptureButtonUi(false)
                }
            }
        } else {
            MediaProjectionService.stop(this)
            updateCaptureButtonUi(false)
            Toast.makeText(this, "Penangkapan audio latar dibatalkan", Toast.LENGTH_SHORT).show()
        }
    }

    private val saveJsonLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            val ok = PresetManager.exportProjectToUri(this, uri, projectState)
            Toast.makeText(
                this,
                if (ok) "Proyek JSON berhasil diekspor" else "Gagal mengekspor proyek JSON",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        PresetManager.isMainActivityAlive = true

        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.mode = AudioManager.MODE_NORMAL
        requestCoexistenceAudioFocus()

        val existingCapturer = PresetManager.internalCapturer
        internalCapturer = existingCapturer ?: InternalAudioCapturer(applicationContext).also {
            PresetManager.internalCapturer = it
        }
        internalCapturer.onCaptureStateChanged = { active, err ->
            runOnUiThread {
                if (::btnCaptureBgm.isInitialized) {
                    updateCaptureButtonUi(active)
                }
                if (!err.isNullOrBlank()) {
                    Toast.makeText(this@MainActivity, err, Toast.LENGTH_SHORT).show()
                }
            }
        }

        if (!PresetManager.engineStarted) {
            PresetManager.loadLatestProject(this)?.let { loaded ->
                PresetManager.sharedState = loaded
            }
        }

        inflateAndBindLayout()
        PresetManager.addStateListener(sharedStateListener)

        refreshHardwareAudioRouting(restartStreams = false)
        requestAudioPermissionsAndStart()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        releaseYouTubeViews()
        inflateAndBindLayout()
        refreshHardwareAudioRouting(restartStreams = false)
        updateMicPresetBadge()
        updateLatencyBadge()
        updateCaptureButtonUi(internalCapturer.isRunning())
    }

    private fun inflateAndBindLayout() {
        setContentView(R.layout.activity_main)
        val root = findViewById<View>(R.id.rootContainer)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val sysBars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(sysBars.left, sysBars.top, sysBars.right, sysBars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)

        bindViews()
        setupYouTubeAndTransport()
        setupChannelStrips()
        setupMasterBus()
        setupVocalFxPads()
        setupPresetAndSaveControls()
        syncUiFromState()
    }

    override fun onStart() {
        super.onStart()
        audioManager.registerAudioDeviceCallback(audioDeviceCallback, Handler(Looper.getMainLooper()))
        refreshHardwareAudioRouting(restartStreams = PresetManager.engineStarted)
    }

    override fun onResume() {
        super.onResume()
        audioManager.mode = AudioManager.MODE_NORMAL
        requestCoexistenceAudioFocus()
        if (::webViewYoutubeFallback.isInitialized) {
            webViewYoutubeFallback.onResume()
        }
        syncUiFromState()
        updateCaptureButtonUi(internalCapturer.isRunning())
        vuHandler.removeCallbacks(vuPollRunnable)
        vuHandler.post(vuPollRunnable)
    }

    override fun onPause() {
        super.onPause()
        vuHandler.removeCallbacks(vuPollRunnable)
        if (::webViewYoutubeFallback.isInitialized) {
            webViewYoutubeFallback.onPause()
        }
    }

    override fun onStop() {
        super.onStop()
        audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)
    }

    override fun onDestroy() {
        PresetManager.isMainActivityAlive = false
        vuHandler.removeCallbacks(vuPollRunnable)
        PresetManager.removeStateListener(sharedStateListener)
        releaseYouTubeViews()
        searchExecutor.shutdownNow()
        abandonCoexistenceAudioFocus()
        if (!FloatingMixerService.isRunning) {
            internalCapturer.stopCapture()
            AudioEngineBridge.nativeStop()
            PresetManager.engineStarted = false
        }
        super.onDestroy()
    }

    private fun releaseYouTubeViews() {
        activeYouTubePlayer = null
        youtubePlayerInitialized = false
        if (::youtubePlayerView.isInitialized) {
            try {
                lifecycle.removeObserver(youtubePlayerView)
                youtubePlayerView.release()
            } catch (_: Throwable) {
            }
        }
        if (::webViewYoutubeFallback.isInitialized) {
            try {
                webViewYoutubeFallback.stopLoading()
                webViewYoutubeFallback.destroy()
            } catch (_: Throwable) {
            }
        }
    }

    private fun requestCoexistenceAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attrs)
                .setWillPauseWhenDucked(false)
                .setAcceptsDelayedFocusGain(true)
                .setOnAudioFocusChangeListener(audioFocusListener)
                .build()
            audioFocusRequest = req
            audioManager.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                audioFocusListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            )
        }
    }

    private fun abandonCoexistenceAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(audioFocusListener)
        }
    }

    private fun bindViews() {
        tvUsbInputStatus = findViewById(R.id.tvUsbInputStatus)
        tvOutputRouteStatus = findViewById(R.id.tvOutputRouteStatus)
        tvLatencyBadge = findViewById(R.id.tvLatencyBadge)
        btnCaptureBgm = findViewById(R.id.btnCaptureBgm)
        btnFloatMode = findViewById(R.id.btnFloatMode)
        spinnerPreset = findViewById(R.id.spinnerPreset)
        btnSaveProject = findViewById(R.id.btnSaveProject)

        youtubePlayerView = findViewById(R.id.youtubePlayerView)
        webViewYoutubeFallback = findViewById(R.id.webViewYoutubeFallback)
        tvYoutubeStatus = findViewById(R.id.tvYoutubeStatus)
        btnYoutubeMode = findViewById(R.id.btnYoutubeMode)
        btnReloadYoutube = findViewById(R.id.btnReloadYoutube)
        etYoutubeSearch = findViewById(R.id.etYoutubeSearch)
        btnPlayYoutube = findViewById(R.id.btnPlayYoutube)
        btnYtShuffle = findViewById(R.id.btnYtShuffle)
        btnYtPrev = findViewById(R.id.btnYtPrev)
        btnYtPlayPause = findViewById(R.id.btnYtPlayPause)
        btnYtNext = findViewById(R.id.btnYtNext)
        btnYtRepeat = findViewById(R.id.btnYtRepeat)
        badgeYtCaptureStatus = findViewById(R.id.badgeYtCaptureStatus)
        tvCurrentTrackTitle = findViewById(R.id.tvCurrentTrackTitle)

        btnFxKeyScale = findViewById(R.id.btnFxKeyScale)
        btnFxAutoTune = findViewById(R.id.btnFxAutoTune)
        btnFxHarmony = findViewById(R.id.btnFxHarmony)
        btnFxDoubler = findViewById(R.id.btnFxDoubler)
        btnFxOctave = findViewById(R.id.btnFxOctave)
        btnFxMegaphone = findViewById(R.id.btnFxMegaphone)
        btnFxNatural = findViewById(R.id.btnFxNatural)

        faderMaster = findViewById(R.id.faderMaster)
        vuMasterLeft = findViewById(R.id.vuMasterLeft)
        vuMasterRight = findViewById(R.id.vuMasterRight)
        tvMasterDb = findViewById(R.id.tvMasterDb)
        btnSoftLimiter = findViewById(R.id.btnSoftLimiter)
        btnStudioGlue = findViewById(R.id.btnStudioGlue)
        knobAuxReverb = findViewById(R.id.knobAuxReverb)
        tvAuxRevVal = findViewById(R.id.tvAuxRevVal)

        val stripIds = listOf(R.id.stripC1, R.id.stripC2, R.id.stripC3, R.id.stripC4)
        stripViewsList = stripIds.map { id ->
            val root = findViewById<View>(id)
            StripViews(
                root = root,
                tvName = root.findViewById(R.id.tvChannelName),
                ivYoutubeBadge = root.findViewById(R.id.ivYoutubeBadge),
                btnDenoise = root.findViewById(R.id.btnInsertDenoise),
                btnEq = root.findViewById(R.id.btnInsertEq),
                btnComp = root.findViewById(R.id.btnInsertComp),
                btnPresence = root.findViewById(R.id.btnInsertPresence),
                fader = root.findViewById(R.id.faderChannel),
                vuMeter = root.findViewById(R.id.vuMeterChannel),
                btnMute = root.findViewById(R.id.btnMute),
                btnSolo = root.findViewById(R.id.btnSolo)
            )
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupYouTubeAndTransport() {
        val cookieMgr = CookieManager.getInstance()
        cookieMgr.setAcceptCookie(true)
        cookieMgr.setAcceptThirdPartyCookies(webViewYoutubeFallback, true)

        webViewYoutubeFallback.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            userAgentString =
                "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
        }
        webViewYoutubeFallback.webChromeClient = WebChromeClient()
        webViewYoutubeFallback.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                return !(url.startsWith("http://") || url.startsWith("https://"))
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (useWebViewFallback) {
                    tvYoutubeStatus.text = "WEB YT"
                    view?.evaluateJavascript(
                        "setTimeout(function(){var v=document.querySelector('video');if(v){v.muted=false;v.play();}},600);",
                        null
                    )
                }
            }
        }

        lifecycle.addObserver(youtubePlayerView)
        val iframeOptions = IFramePlayerOptions.Builder(applicationContext)
            .controls(1)
            .rel(0)
            .ivLoadPolicy(3)
            .build()

        if (!youtubePlayerInitialized) {
            youtubePlayerInitialized = true
            youtubePlayerView.initialize(object : AbstractYouTubePlayerListener() {
                override fun onReady(youTubePlayer: YouTubePlayer) {
                    activeYouTubePlayer = youTubePlayer
                    tvYoutubeStatus.text = "EMBED OK"
                    if (!useWebViewFallback) {
                        youTubePlayer.cueVideo(projectState.currentVideoId, 0f)
                    }
                }

                override fun onStateChange(
                    youTubePlayer: YouTubePlayer,
                    state: PlayerConstants.PlayerState
                ) {
                    when (state) {
                        PlayerConstants.PlayerState.PLAYING -> {
                            isYoutubePlaying = true
                            btnYtPlayPause.text = "⏸"
                            tvYoutubeStatus.text = "PLAYING"
                        }
                        PlayerConstants.PlayerState.PAUSED -> {
                            isYoutubePlaying = false
                            btnYtPlayPause.text = "▶"
                            tvYoutubeStatus.text = "PAUSED"
                        }
                        PlayerConstants.PlayerState.ENDED -> {
                            isYoutubePlaying = false
                            btnYtPlayPause.text = "▶"
                            if (isRepeatEnabled) {
                                loadAndPlayVideo(projectState.currentVideoId, tvCurrentTrackTitle.text.toString())
                            } else {
                                playNextTrack()
                            }
                        }
                        else -> Unit
                    }
                }

                override fun onError(
                    youTubePlayer: YouTubePlayer,
                    error: PlayerConstants.PlayerError
                ) {
                    // Auto-fallback to mobile YouTube WebView on embed restriction (152-4 / 153 / etc.)
                    switchToWebFallback(projectState.currentVideoId)
                }
            }, iframeOptions)
        }

        btnYoutubeMode.setOnClickListener {
            useWebViewFallback = !useWebViewFallback
            if (useWebViewFallback) {
                switchToWebFallback(projectState.currentVideoId)
            } else {
                youtubePlayerView.visibility = View.VISIBLE
                webViewYoutubeFallback.visibility = View.GONE
                webViewYoutubeFallback.loadUrl("about:blank")
                btnYoutubeMode.text = "WEB"
                tvYoutubeStatus.text = "EMBED"
                activeYouTubePlayer?.loadVideo(projectState.currentVideoId, 0f)
            }
        }

        btnReloadYoutube.setOnClickListener {
            loadAndPlayVideo(projectState.currentVideoId, tvCurrentTrackTitle.text.toString())
        }

        btnPlayYoutube.setOnClickListener { handleYoutubeSearchOrUrl() }
        etYoutubeSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                handleYoutubeSearchOrUrl()
                true
            } else {
                false
            }
        }

        btnYtShuffle.setOnClickListener {
            isShuffleEnabled = !isShuffleEnabled
            updateTransportButtonsUi()
        }

        btnYtRepeat.setOnClickListener {
            isRepeatEnabled = !isRepeatEnabled
            updateTransportButtonsUi()
        }

        btnYtPlayPause.setOnClickListener {
            togglePlayPauseYoutube()
        }

        btnYtPrev.setOnClickListener {
            playPreviousTrack()
        }

        btnYtNext.setOnClickListener {
            playNextTrack()
        }

        badgeYtCaptureStatus.setOnClickListener {
            if (!internalCapturer.isRunning()) {
                requestBgmInternalCapture()
            } else {
                Toast.makeText(this, "YouTube audio terhubung aktif ke C3 BGM APP", Toast.LENGTH_SHORT).show()
            }
        }

        updateTransportButtonsUi()
    }

    private fun switchToWebFallback(videoId: String) {
        useWebViewFallback = true
        youtubePlayerView.visibility = View.GONE
        webViewYoutubeFallback.visibility = View.VISIBLE
        btnYoutubeMode.text = "EMBED"
        tvYoutubeStatus.text = "WEB YT"
        activeYouTubePlayer?.pause()
        webViewYoutubeFallback.loadUrl("https://m.youtube.com/watch?v=$videoId")
        isYoutubePlaying = true
        btnYtPlayPause.text = "⏸"
    }

    private fun loadAndPlayVideo(videoId: String, title: String) {
        projectState.currentVideoId = videoId
        tvCurrentTrackTitle.text = title
        isYoutubePlaying = true
        btnYtPlayPause.text = "⏸"

        if (useWebViewFallback) {
            webViewYoutubeFallback.loadUrl("https://m.youtube.com/watch?v=$videoId")
        } else {
            val player = activeYouTubePlayer
            if (player != null) {
                player.loadVideo(videoId, 0f)
            } else {
                switchToWebFallback(videoId)
            }
        }
    }

    private fun togglePlayPauseYoutube() {
        if (useWebViewFallback) {
            isYoutubePlaying = !isYoutubePlaying
            val js = if (isYoutubePlaying) {
                "var v=document.querySelector('video');if(v){v.play();}"
            } else {
                "var v=document.querySelector('video');if(v){v.pause();}"
            }
            webViewYoutubeFallback.evaluateJavascript(js, null)
            btnYtPlayPause.text = if (isYoutubePlaying) "⏸" else "▶"
        } else {
            val player = activeYouTubePlayer
            if (player != null) {
                if (isYoutubePlaying) {
                    player.pause()
                } else {
                    player.play()
                }
            } else {
                loadAndPlayVideo(projectState.currentVideoId, tvCurrentTrackTitle.text.toString())
            }
        }
    }

    private fun playNextTrack() {
        if (karaokePlaylist.isEmpty()) return
        currentPlaylistIdx = if (isShuffleEnabled && karaokePlaylist.size > 1) {
            ((currentPlaylistIdx + 1 + (System.nanoTime() % (karaokePlaylist.size - 1)).toInt()) % karaokePlaylist.size)
        } else {
            (currentPlaylistIdx + 1) % karaokePlaylist.size
        }
        val item = karaokePlaylist[currentPlaylistIdx]
        loadAndPlayVideo(item.videoId, item.title)
    }

    private fun playPreviousTrack() {
        if (karaokePlaylist.isEmpty()) return
        currentPlaylistIdx = if (currentPlaylistIdx - 1 < 0) karaokePlaylist.size - 1 else currentPlaylistIdx - 1
        val item = karaokePlaylist[currentPlaylistIdx]
        loadAndPlayVideo(item.videoId, item.title)
    }

    private fun updateTransportButtonsUi() {
        btnYtShuffle.isSelected = isShuffleEnabled
        btnYtShuffle.setTextColor(if (isShuffleEnabled) 0xFF2563EB.toInt() else 0xFF475569.toInt())
        btnYtRepeat.isSelected = isRepeatEnabled
        btnYtRepeat.setTextColor(if (isRepeatEnabled) 0xFF2563EB.toInt() else 0xFF475569.toInt())
        btnYtPlayPause.isSelected = true
        btnYtPlayPause.setTextColor(0xFFFFFFFF.toInt())
    }

    private fun handleYoutubeSearchOrUrl() {
        val raw = etYoutubeSearch.text?.toString()?.trim().orEmpty()
        hideKeyboard()
        if (raw.isEmpty()) {
            showPlaylistDialog()
            return
        }

        val extractedId = extractYoutubeId(raw)
        if (extractedId != null) {
            val item = KaraokeTrackItem("YouTube ($extractedId)", "Direct URL/ID", extractedId, "YT")
            addTrackAndPlay(item)
            return
        }

        Toast.makeText(this, "Mencari karaoke \"$raw\"...", Toast.LENGTH_SHORT).show()
        searchExecutor.execute {
            val results = YouTubeSearchHelper.searchTracks("$raw karaoke", 10)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (results.isEmpty()) {
                    Toast.makeText(
                        this,
                        "Pencarian offline / tidak ditemukan. Menampilkan daftar cepat.",
                        Toast.LENGTH_SHORT
                    ).show()
                    showPlaylistDialog()
                } else {
                    val titles = results.map { it.title }.toTypedArray()
                    AlertDialog.Builder(this)
                        .setTitle("Hasil Pencarian YouTube Karaoke")
                        .setItems(titles) { _, which ->
                            addTrackAndPlay(results[which])
                        }
                        .setNegativeButton("Tutup", null)
                        .show()
                }
            }
        }
    }

    private fun showPlaylistDialog() {
        val titles = karaokePlaylist.map { it.title }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Antrean Lagu Karaoke")
            .setItems(titles) { _, which ->
                currentPlaylistIdx = which
                val item = karaokePlaylist[which]
                loadAndPlayVideo(item.videoId, item.title)
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun addTrackAndPlay(item: KaraokeTrackItem) {
        val existingIdx = karaokePlaylist.indexOfFirst { it.videoId == item.videoId }
        currentPlaylistIdx = if (existingIdx >= 0) {
            existingIdx
        } else {
            karaokePlaylist.add(0, item)
            0
        }
        loadAndPlayVideo(item.videoId, item.title)
    }

    private fun extractYoutubeId(input: String): String? {
        val idOnlyRegex = Regex("^[A-Za-z0-9_-]{11}$")
        if (idOnlyRegex.matches(input)) return input
        val urlRegex = Regex("(?:youtube\\.com/(?:watch\\?v=|embed/|shorts/)|youtu\\.be/)([A-Za-z0-9_-]{11})")
        return urlRegex.find(input)?.groupValues?.getOrNull(1)
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(etYoutubeSearch.windowToken, 0)
    }

    private fun setupChannelStrips() {
        val accents = intArrayOf(
            ContextCompat.getColor(this, R.color.ch_c1_blue),
            ContextCompat.getColor(this, R.color.ch_c2_green),
            ContextCompat.getColor(this, R.color.ch_c3_orange),
            ContextCompat.getColor(this, R.color.ch_c4_purple)
        )
        val pillDrawables = intArrayOf(
            R.drawable.bg_pill_cyan,
            R.drawable.bg_pill_green,
            R.drawable.bg_pill_amber,
            R.drawable.bg_pill_purple
        )
        val shortLabels = arrayOf(
            getString(R.string.ch1_name),
            getString(R.string.ch2_name),
            getString(R.string.ch3_name),
            getString(R.string.ch4_name)
        )

        stripViewsList.forEachIndexed { idx, sv ->
            val accent = accents[idx]
            val pillBg = pillDrawables[idx]
            sv.tvName.text = shortLabels[idx]
            sv.tvName.setTextColor(accent)
            sv.ivYoutubeBadge.visibility = if (idx == AudioEngineBridge.CH_MUSIK_YT) View.VISIBLE else View.GONE

            sv.btnDenoise.setBackgroundResource(pillBg)
            sv.btnEq.setBackgroundResource(pillBg)
            sv.btnComp.setBackgroundResource(pillBg)
            sv.btnPresence.setBackgroundResource(pillBg)

            sv.fader.accentColor = accent
            sv.fader.onValueChanged = { db ->
                projectState.channels[idx].faderDb = db
                AudioEngineBridge.nativeSetChannelFaderDb(idx, db)
                PresetManager.notifyStateChanged()
            }

            sv.btnDenoise.setOnClickListener {
                val ch = projectState.channels[idx]
                ch.insertDenoise = !ch.insertDenoise
                AudioEngineBridge.nativeSetChannelInsert(idx, AudioEngineBridge.SLOT_DENOISE, ch.insertDenoise)
                updateTogglePill(sv.btnDenoise, ch.insertDenoise, accent)
            }

            // Pressing EQ opens the Interactive 3-Band EQ Modal Popup
            sv.btnEq.setOnClickListener {
                showEq3BandDialog(idx, accent, pillBg)
            }

            sv.btnComp.setOnClickListener {
                val ch = projectState.channels[idx]
                ch.insertComp = !ch.insertComp
                AudioEngineBridge.nativeSetChannelInsert(idx, AudioEngineBridge.SLOT_COMP, ch.insertComp)
                updateTogglePill(sv.btnComp, ch.insertComp, accent)
            }

            sv.btnPresence.setOnClickListener {
                val ch = projectState.channels[idx]
                ch.insertPresence = !ch.insertPresence
                AudioEngineBridge.nativeSetChannelInsert(idx, AudioEngineBridge.SLOT_PRESENCE, ch.insertPresence)
                updateTogglePill(sv.btnPresence, ch.insertPresence, accent)
            }

            sv.btnMute.setOnClickListener {
                val ch = projectState.channels[idx]
                ch.muted = !ch.muted
                AudioEngineBridge.nativeSetChannelMute(idx, ch.muted)
                sv.btnMute.isSelected = ch.muted
                sv.btnMute.setTextColor(if (ch.muted) 0xFFEF4444.toInt() else 0xFF0F172A.toInt())
                PresetManager.notifyStateChanged()
            }

            sv.btnSolo.setOnClickListener {
                val ch = projectState.channels[idx]
                ch.solo = !ch.solo
                AudioEngineBridge.nativeSetChannelSolo(idx, ch.solo)
                sv.btnSolo.isSelected = ch.solo
                sv.btnSolo.setTextColor(if (ch.solo) 0xFFD97706.toInt() else 0xFF0F172A.toInt())
            }
        }
    }

    private fun showEq3BandDialog(channelIdx: Int, accentColor: Int, pillDrawableRes: Int) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_eq_3band, null)
        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val ch = projectState.channels[channelIdx]
        val dot = dialogView.findViewById<View>(R.id.viewEqAccentDot)
        val tvTitle = dialogView.findViewById<TextView>(R.id.tvEqTitle)
        val btnHpf80 = dialogView.findViewById<TextView>(R.id.btnEqHpf80)
        val btnBypass = dialogView.findViewById<TextView>(R.id.btnEqBypass)
        val eqCurveView = dialogView.findViewById<EqCurveView>(R.id.eqCurveView)
        val seekLow = dialogView.findViewById<SeekBar>(R.id.seekEqLow)
        val tvLowVal = dialogView.findViewById<TextView>(R.id.tvEqLowVal)
        val seekMid = dialogView.findViewById<SeekBar>(R.id.seekEqMid)
        val tvMidVal = dialogView.findViewById<TextView>(R.id.tvEqMidVal)
        val seekHigh = dialogView.findViewById<SeekBar>(R.id.seekEqHigh)
        val tvHighVal = dialogView.findViewById<TextView>(R.id.tvEqHighVal)
        val btnReset = dialogView.findViewById<TextView>(R.id.btnEqReset)
        val btnSaveClose = dialogView.findViewById<TextView>(R.id.btnEqSaveClose)

        dot.setBackgroundColor(accentColor)
        tvTitle.text = "C${channelIdx + 1} EQ • ${ch.name.removePrefix("C${channelIdx + 1} ")}"
        btnBypass.setBackgroundResource(pillDrawableRes)
        eqCurveView.accentColor = accentColor
        tvLowVal.setTextColor(accentColor)
        tvMidVal.setTextColor(accentColor)
        tvHighVal.setTextColor(accentColor)
        btnSaveClose.isSelected = true
        btnSaveClose.setTextColor(0xFFFFFFFF.toInt())

        fun pushEqToNativeAndRedraw() {
            AudioEngineBridge.nativeTuneChannelEffects(
                channelIdx,
                ch.denoiseThreshDb,
                ch.eqLowDb,
                ch.eqMidDb,
                ch.eqHighDb,
                ch.compThreshDb,
                ch.compRatio,
                ch.compMakeupDb,
                ch.presenceBoostDb
            )
            AudioEngineBridge.nativeSetChannelHpf(channelIdx, ch.hpfEnabled)
            AudioEngineBridge.nativeSetChannelInsert(channelIdx, AudioEngineBridge.SLOT_EQ, ch.insertEq)

            eqCurveView.lowDb = ch.eqLowDb
            eqCurveView.midDb = ch.eqMidDb
            eqCurveView.highDb = ch.eqHighDb
            eqCurveView.hpfEnabled = ch.hpfEnabled
            eqCurveView.eqEnabled = ch.insertEq

            tvLowVal.text = String.format(Locale.US, "%+.1f dB", ch.eqLowDb)
            tvMidVal.text = String.format(Locale.US, "%+.1f dB", ch.eqMidDb)
            tvHighVal.text = String.format(Locale.US, "%+.1f dB", ch.eqHighDb)

            updateTogglePill(btnHpf80, ch.hpfEnabled, 0xFF16A34A.toInt())
            btnBypass.isSelected = ch.insertEq
            btnBypass.text = if (ch.insertEq) "EQ ON" else "BYPASS"
            btnBypass.setTextColor(if (ch.insertEq) accentColor else 0xFF64748B.toInt())

            updateTogglePill(stripViewsList[channelIdx].btnEq, ch.insertEq, accentColor)
        }

        seekLow.progress = ((ch.eqLowDb * 10f) + 120f).roundToInt().coerceIn(0, 240)
        seekMid.progress = ((ch.eqMidDb * 10f) + 120f).roundToInt().coerceIn(0, 240)
        seekHigh.progress = ((ch.eqHighDb * 10f) + 120f).roundToInt().coerceIn(0, 240)
        pushEqToNativeAndRedraw()

        seekLow.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                ch.eqLowDb = (p - 120) / 10f
                pushEqToNativeAndRedraw()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekMid.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                ch.eqMidDb = (p - 120) / 10f
                pushEqToNativeAndRedraw()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekHigh.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                ch.eqHighDb = (p - 120) / 10f
                pushEqToNativeAndRedraw()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        btnHpf80.setOnClickListener {
            ch.hpfEnabled = !ch.hpfEnabled
            pushEqToNativeAndRedraw()
        }

        btnBypass.setOnClickListener {
            ch.insertEq = !ch.insertEq
            pushEqToNativeAndRedraw()
        }

        btnReset.setOnClickListener {
            ch.eqLowDb = 0f
            ch.eqMidDb = 0f
            ch.eqHighDb = 0f
            seekLow.progress = 120
            seekMid.progress = 120
            seekHigh.progress = 120
            pushEqToNativeAndRedraw()
        }

        btnSaveClose.setOnClickListener {
            PresetManager.notifyStateChanged()
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun setupMasterBus() {
        val masterAccent = ContextCompat.getColor(this, R.color.master_slate)
        faderMaster.accentColor = masterAccent
        faderMaster.onValueChanged = { db ->
            projectState.masterFaderDb = db
            AudioEngineBridge.nativeSetMasterFaderDb(db)
            tvMasterDb.text = formatDb(db)
            PresetManager.notifyStateChanged()
        }

        btnSoftLimiter.setOnClickListener {
            projectState.softLimiterEnabled = !projectState.softLimiterEnabled
            AudioEngineBridge.nativeSetSoftLimiter(projectState.softLimiterEnabled)
            updateTogglePill(btnSoftLimiter, projectState.softLimiterEnabled, masterAccent)
            PresetManager.notifyStateChanged()
        }

        btnStudioGlue.setOnClickListener {
            projectState.studioGlueEnabled = !projectState.studioGlueEnabled
            AudioEngineBridge.nativeSetStudioGlue(projectState.studioGlueEnabled)
            updateTogglePill(btnStudioGlue, projectState.studioGlueEnabled, 0xFF16A34A.toInt())
            PresetManager.notifyStateChanged()
        }

        knobAuxReverb.apply {
            minValue = 0f
            maxValue = 1.5f
            defaultValue = 0.85f
            accentColor = 0xFF2563EB.toInt()
            onValueChanged = { v ->
                projectState.auxReverbReturn = v
                AudioEngineBridge.nativeSetAuxReverbReturn(v)
                tvAuxRevVal.text = "REV ${(v * 100f / 1.5f).roundToInt()}%"
                PresetManager.notifyStateChanged()
            }
        }
        tvAuxRevVal.setOnClickListener { showReverbEditDialog() }
        knobAuxReverb.setOnLongClickListener {
            showReverbEditDialog()
            true
        }

        btnCaptureBgm.setOnClickListener {
            if (internalCapturer.isRunning()) {
                internalCapturer.stopCapture()
            } else {
                requestBgmInternalCapture()
            }
        }

        btnFloatMode.setOnClickListener {
            onFloatingModeClicked()
        }

        tvUsbInputStatus.setOnClickListener {
            PresetManager.aecInputEnabled = !PresetManager.aecInputEnabled
            AudioEngineBridge.nativeSetAecInputPreset(PresetManager.aecInputEnabled)
            updateMicPresetBadge()
            val msg = if (PresetManager.aecInputEnabled) {
                "Mode Mic: Hardware AEC Aktif (Anti-Echo)"
            } else {
                "Mode Mic: STUDIO (Kejernihan Maksimal)"
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }

        tvOutputRouteStatus.setOnClickListener {
            if (!PresetManager.hasHeadsetOrDac) {
                PresetManager.speakerMonitorOverride = !PresetManager.speakerMonitorOverride
                AudioEngineBridge.nativeSetSpeakerMonitorOverride(PresetManager.speakerMonitorOverride)
                if (PresetManager.speakerMonitorOverride && !PresetManager.aecInputEnabled) {
                    PresetManager.aecInputEnabled = true
                    AudioEngineBridge.nativeSetAecInputPreset(true)
                    updateMicPresetBadge()
                }
                updateMonitorBadge()
                val msg = if (PresetManager.speakerMonitorOverride) {
                    "Monitor Speaker AKTIF + Hardware AEC."
                } else {
                    "Monitor Speaker di-MUTE otomatis (anti-echo)."
                }
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Monitoring aktif via Headset / USB DAC", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun setupVocalFxPads() {
        btnFxAutoTune.setOnClickListener {
            projectState.fxAutoTune = !projectState.fxAutoTune
            applyVocalFxState()
        }
        btnFxHarmony.setOnClickListener {
            projectState.fxSuperHarmony = !projectState.fxSuperHarmony
            applyVocalFxState()
        }
        btnFxDoubler.setOnClickListener {
            projectState.fxDoubler = !projectState.fxDoubler
            applyVocalFxState()
        }
        btnFxOctave.setOnClickListener {
            projectState.fxDeepOctave = !projectState.fxDeepOctave
            applyVocalFxState()
        }
        btnFxMegaphone.setOnClickListener {
            projectState.fxMegaphone = !projectState.fxMegaphone
            applyVocalFxState()
        }
        btnFxNatural.setOnClickListener {
            projectState.fxAutoTune = false
            projectState.fxSuperHarmony = false
            projectState.fxDoubler = false
            projectState.fxDeepOctave = false
            projectState.fxMegaphone = false
            applyVocalFxState()
        }

        btnFxKeyScale.setOnClickListener {
            showKeyScalePickerDialog()
        }
    }

    private fun applyVocalFxState() {
        AudioEngineBridge.nativeSetVocalFxFlags(
            projectState.fxAutoTune,
            projectState.fxSuperHarmony,
            projectState.fxDoubler,
            projectState.fxDeepOctave,
            projectState.fxMegaphone
        )
        syncVocalFxUi()
        PresetManager.notifyStateChanged()
    }

    private fun showKeyScalePickerDialog() {
        val options = mutableListOf("AUTO (Deteksi Musik C3 Otomatis)")
        val pairs = mutableListOf(-1 to -1)
        val scaleFullNames = listOf("Major", "Minor", "Chromatic")
        PresetManager.scaleNames.forEachIndexed { scaleIdx, _ ->
            if (scaleIdx == 2) {
                options.add("C Chromatic (Semua Nada)")
                pairs.add(0 to 2)
            } else {
                PresetManager.keyNames.forEachIndexed { keyIdx, keyName ->
                    options.add("$keyName ${scaleFullNames[scaleIdx]}")
                    pairs.add(keyIdx to scaleIdx)
                }
            }
        }
        val currentSelection = if (projectState.fxAutoKey) {
            0
        } else {
            pairs.indexOfFirst {
                it.first == projectState.fxKeyRoot && it.second == projectState.fxScaleMode
            }.coerceAtLeast(1)
        }

        AlertDialog.Builder(this)
            .setTitle("Tangga Nada (Auto-Key Sync & Harmoni)")
            .setSingleChoiceItems(options.toTypedArray(), currentSelection) { dialog, which ->
                if (which == 0) {
                    projectState.fxAutoKey = true
                    AudioEngineBridge.nativeSetVocalFxAutoKey(true)
                } else {
                    val (keyIdx, scaleIdx) = pairs[which]
                    projectState.fxAutoKey = false
                    projectState.fxKeyRoot = keyIdx
                    projectState.fxScaleMode = scaleIdx
                    AudioEngineBridge.nativeSetVocalFxAutoKey(false)
                    AudioEngineBridge.nativeSetVocalFxScale(keyIdx, scaleIdx, projectState.fxMix)
                }
                syncVocalFxUi()
                PresetManager.notifyStateChanged()
                dialog.dismiss()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun onFloatingModeClicked() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Toast.makeText(
                this,
                "Aktifkan izin mikrofon terlebih dahulu untuk Mode Mengambang",
                Toast.LENGTH_SHORT
            ).show()
            requestAudioPermissionsAndStart()
            return
        }

        if (!Settings.canDrawOverlays(this)) {
            AlertDialog.Builder(this)
                .setTitle("Aktifkan Jendela Mengambang")
                .setMessage(
                    "Izinkan rsp/live tampil di atas aplikasi lain agar Vocal FX Pad, Mixer, " +
                        "dan Reverb bisa mengambang dan di-hide ke gelembung."
                )
                .setPositiveButton("Izinkan") { _, _ ->
                    pendingStartFloatAfterOverlayGrant = true
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    overlayPermissionLauncher.launch(intent)
                }
                .setNegativeButton("Nanti", null)
                .show()
            return
        }

        launchFloatingOverlay()
    }

    private fun launchFloatingOverlay() {
        FloatingMixerService.start(this)
        Toast.makeText(
            this,
            "Jendela Mengambang aktif • Ketuk HIDE untuk jadi gelembung",
            Toast.LENGTH_SHORT
        ).show()
        moveTaskToBack(true)
    }

    private fun showReverbEditDialog() {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_reverb_edit, null)
        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .create()

        val c1 = projectState.channels[0]
        val c2 = projectState.channels[1]

        val btnCenterMicLock = dialogView.findViewById<TextView>(R.id.btnCenterMicLock)
        val btnCharCenterWide = dialogView.findViewById<TextView>(R.id.btnVerbCharCenterWide)
        val btnCharPlate = dialogView.findViewById<TextView>(R.id.btnVerbCharPlate)
        val btnCharHall = dialogView.findViewById<TextView>(R.id.btnVerbCharHall)

        val tvC1Send = dialogView.findViewById<TextView>(R.id.tvEditC1Send)
        val seekC1Send = dialogView.findViewById<SeekBar>(R.id.seekC1VerbSend)
        val tvC2Send = dialogView.findViewById<TextView>(R.id.tvEditC2Send)
        val seekC2Send = dialogView.findViewById<SeekBar>(R.id.seekC2VerbSend)
        val tvWidth = dialogView.findViewById<TextView>(R.id.tvEditStereoWidth)
        val seekWidth = dialogView.findViewById<SeekBar>(R.id.seekVerbWidth)
        val tvPreDelay = dialogView.findViewById<TextView>(R.id.tvEditPreDelay)
        val seekPreDelay = dialogView.findViewById<SeekBar>(R.id.seekVerbPreDelay)
        val tvRoom = dialogView.findViewById<TextView>(R.id.tvEditRoomSize)
        val seekRoom = dialogView.findViewById<SeekBar>(R.id.seekVerbRoom)
        val tvDamp = dialogView.findViewById<TextView>(R.id.tvEditDamping)
        val seekDamp = dialogView.findViewById<SeekBar>(R.id.seekVerbDamp)
        val btnClose = dialogView.findViewById<Button>(R.id.btnCloseReverbEdit)

        fun refreshLabelsAndNative() {
            val c1Pct = (c1.reverbSend * 100f).roundToInt().coerceIn(0, 100)
            val c2Pct = (c2.reverbSend * 100f).roundToInt().coerceIn(0, 100)
            val wPct = (projectState.reverbStereoWidth * 100f).roundToInt().coerceIn(0, 200)
            val pdMs = projectState.reverbPreDelayMs.roundToInt().coerceIn(0, 80)
            val roomPct = (projectState.reverbRoomSize * 100f).roundToInt().coerceIn(20, 95)
            val dampPct = (projectState.reverbDamping * 100f).roundToInt().coerceIn(5, 85)

            seekC1Send.progress = c1Pct
            tvC1Send.text = "$c1Pct%"
            seekC2Send.progress = c2Pct
            tvC2Send.text = "$c2Pct%"
            seekWidth.progress = wPct
            tvWidth.text = if (wPct >= 120) "$wPct% (Wide L/R)" else if (wPct <= 25) "$wPct% (Mono)" else "$wPct%"
            seekPreDelay.progress = pdMs
            tvPreDelay.text = "$pdMs ms"
            seekRoom.progress = (roomPct - 20).coerceIn(0, 75)
            tvRoom.text = "$roomPct%"
            seekDamp.progress = (dampPct - 5).coerceIn(0, 80)
            tvDamp.text = "$dampPct%"

            AudioEngineBridge.nativeSetChannelAuxSend(0, c1.reverbSend)
            AudioEngineBridge.nativeSetChannelAuxSend(1, c2.reverbSend)
            AudioEngineBridge.nativeSetReverbParams(
                projectState.reverbRoomSize,
                projectState.reverbDamping,
                projectState.reverbPreDelayMs,
                projectState.reverbStereoWidth
            )
            btnCenterMicLock.isSelected = kotlin.math.abs(c1.pan) < 0.05f
            PresetManager.notifyStateChanged()
        }

        refreshLabelsAndNative()

        btnCenterMicLock.setOnClickListener {
            c1.pan = 0f
            AudioEngineBridge.nativeSetChannelPan(0, 0f)
            btnCenterMicLock.isSelected = true
            PresetManager.notifyStateChanged()
            Toast.makeText(this, "Mic C1 dikunci di posisi CENTER", Toast.LENGTH_SHORT).show()
        }

        btnCharCenterWide.setOnClickListener {
            c1.pan = 0f
            c1.reverbSend = 0.42f
            projectState.reverbPreDelayMs = 25f
            projectState.reverbStereoWidth = 1.70f
            projectState.reverbRoomSize = 0.72f
            projectState.reverbDamping = 0.36f
            refreshLabelsAndNative()
        }

        btnCharPlate.setOnClickListener {
            c1.pan = 0f
            c1.reverbSend = 0.36f
            projectState.reverbPreDelayMs = 25f
            projectState.reverbStereoWidth = 1.50f
            projectState.reverbRoomSize = 0.64f
            projectState.reverbDamping = 0.28f
            refreshLabelsAndNative()
        }

        btnCharHall.setOnClickListener {
            c1.pan = 0f
            c1.reverbSend = 0.48f
            projectState.reverbPreDelayMs = 30f
            projectState.reverbStereoWidth = 1.82f
            projectState.reverbRoomSize = 0.84f
            projectState.reverbDamping = 0.44f
            refreshLabelsAndNative()
        }

        seekC1Send.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                c1.reverbSend = p / 100f
                tvC1Send.text = "$p%"
                AudioEngineBridge.nativeSetChannelAuxSend(0, c1.reverbSend)
                PresetManager.notifyStateChanged()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekC2Send.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                c2.reverbSend = p / 100f
                tvC2Send.text = "$p%"
                AudioEngineBridge.nativeSetChannelAuxSend(1, c2.reverbSend)
                PresetManager.notifyStateChanged()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekWidth.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                projectState.reverbStereoWidth = p / 100f
                tvWidth.text = if (p >= 120) "$p% (Wide L/R)" else if (p <= 25) "$p% (Mono)" else "$p%"
                AudioEngineBridge.nativeSetReverbParams(
                    projectState.reverbRoomSize,
                    projectState.reverbDamping,
                    projectState.reverbPreDelayMs,
                    projectState.reverbStereoWidth
                )
                PresetManager.notifyStateChanged()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekPreDelay.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                projectState.reverbPreDelayMs = p.toFloat()
                tvPreDelay.text = "$p ms"
                AudioEngineBridge.nativeSetReverbParams(
                    projectState.reverbRoomSize,
                    projectState.reverbDamping,
                    projectState.reverbPreDelayMs,
                    projectState.reverbStereoWidth
                )
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekRoom.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                val roomPct = p + 20
                projectState.reverbRoomSize = roomPct / 100f
                tvRoom.text = "$roomPct%"
                AudioEngineBridge.nativeSetReverbParams(
                    projectState.reverbRoomSize,
                    projectState.reverbDamping,
                    projectState.reverbPreDelayMs,
                    projectState.reverbStereoWidth
                )
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekDamp.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                val dampPct = p + 5
                projectState.reverbDamping = dampPct / 100f
                tvDamp.text = "$dampPct%"
                AudioEngineBridge.nativeSetReverbParams(
                    projectState.reverbRoomSize,
                    projectState.reverbDamping,
                    projectState.reverbPreDelayMs,
                    projectState.reverbStereoWidth
                )
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        btnClose.setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    private fun setupPresetAndSaveControls() {
        ignorePresetCallback = true
        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            PresetManager.presetList
        ).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        spinnerPreset.adapter = adapter
        val initialIdx = PresetManager.presetList.indexOf(projectState.presetName).coerceAtLeast(0)
        spinnerPreset.setSelection(initialIdx, false)

        spinnerPreset.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                (view as? TextView)?.apply {
                    setTextColor(0xFF0F172A.toInt())
                    textSize = 10f
                }
                if (ignorePresetCallback) {
                    ignorePresetCallback = false
                    return
                }
                val selected = PresetManager.presetList[pos]
                PresetManager.applyPreset(selected, projectState)
                syncUiFromState()
                PresetManager.notifyStateChanged()
                Toast.makeText(this@MainActivity, "Preset: $selected", Toast.LENGTH_SHORT).show()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        btnSaveProject.setOnClickListener {
            val savedFile = PresetManager.saveProjectInternal(this, projectState)
            Toast.makeText(this, "Tersimpan: ${savedFile.name}", Toast.LENGTH_SHORT).show()
            saveJsonLauncher.launch(savedFile.name)
        }
    }

    private fun syncUiFromState() {
        isSyncingUi = true
        val accents = intArrayOf(
            ContextCompat.getColor(this, R.color.ch_c1_blue),
            ContextCompat.getColor(this, R.color.ch_c2_green),
            ContextCompat.getColor(this, R.color.ch_c3_orange),
            ContextCompat.getColor(this, R.color.ch_c4_purple)
        )
        projectState.channels.forEachIndexed { idx, ch ->
            val sv = stripViewsList[idx]
            val accent = accents[idx]
            updateTogglePill(sv.btnDenoise, ch.insertDenoise, accent)
            updateTogglePill(sv.btnEq, ch.insertEq, accent)
            updateTogglePill(sv.btnComp, ch.insertComp, accent)
            updateTogglePill(sv.btnPresence, ch.insertPresence, accent)

            sv.fader.currentDb = ch.faderDb
            sv.btnMute.isSelected = ch.muted
            sv.btnMute.setTextColor(if (ch.muted) 0xFFEF4444.toInt() else 0xFF0F172A.toInt())
            sv.btnSolo.isSelected = ch.solo
            sv.btnSolo.setTextColor(if (ch.solo) 0xFFD97706.toInt() else 0xFF0F172A.toInt())
        }

        val masterAccent = ContextCompat.getColor(this, R.color.master_slate)
        faderMaster.currentDb = projectState.masterFaderDb
        tvMasterDb.text = formatDb(projectState.masterFaderDb)
        updateTogglePill(btnSoftLimiter, projectState.softLimiterEnabled, masterAccent)
        updateTogglePill(btnStudioGlue, projectState.studioGlueEnabled, 0xFF16A34A.toInt())
        knobAuxReverb.value = projectState.auxReverbReturn
        tvAuxRevVal.text = "REV ${(projectState.auxReverbReturn * 100f / 1.5f).roundToInt()}%"

        syncVocalFxUi()
        isSyncingUi = false
    }

    private fun syncVocalFxUi() {
        if (projectState.fxAutoKey) {
            val detKey = if (PresetManager.engineStarted) AudioEngineBridge.nativeGetDetectedKey() else -1
            btnFxKeyScale.text = "KEY: AUTO (${PresetManager.formatDetectedKeyLabel(detKey)})"
        } else {
            val keyLabel = PresetManager.keyNames.getOrElse(projectState.fxKeyRoot) { "C" }
            val scaleLabel = PresetManager.scaleNames.getOrElse(projectState.fxScaleMode) { "MAJ" }
            btnFxKeyScale.text = "KEY: $keyLabel $scaleLabel"
        }

        val anyFx = projectState.fxAutoTune ||
            projectState.fxSuperHarmony ||
            projectState.fxDoubler ||
            projectState.fxDeepOctave ||
            projectState.fxMegaphone

        updateFxPadVisual(btnFxAutoTune, projectState.fxAutoTune)
        updateFxPadVisual(btnFxHarmony, projectState.fxSuperHarmony)
        updateFxPadVisual(btnFxDoubler, projectState.fxDoubler)
        updateFxPadVisual(btnFxOctave, projectState.fxDeepOctave)
        updateFxPadVisual(btnFxMegaphone, projectState.fxMegaphone)
        updateFxPadVisual(btnFxNatural, !anyFx)
    }

    private fun updateFxPadVisual(view: TextView, active: Boolean) {
        view.isSelected = active
        view.setTextColor(if (active) 0xFFFFFFFF.toInt() else 0xFF0F172A.toInt())
    }

    private fun requestAudioPermissionsAndStart() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        } else {
            startAudioEngine()
        }
    }

    private fun startAudioEngine() {
        requestCoexistenceAudioFocus()
        if (!PresetManager.engineStarted) {
            val ok = AudioEngineBridge.nativeStart(
                PresetManager.lockedInputDeviceId,
                PresetManager.lockedOutputDeviceId
            )
            PresetManager.engineStarted = ok
            AudioEngineBridge.nativeSetHeadsetConnected(PresetManager.hasHeadsetOrDac)
            AudioEngineBridge.nativeSetSpeakerMonitorOverride(PresetManager.speakerMonitorOverride)
            AudioEngineBridge.nativeSetAecInputPreset(PresetManager.aecInputEnabled)
            PresetManager.syncStateToNative(projectState)
        }
        updateMicPresetBadge()
        updateLatencyBadge()
    }

    private fun refreshHardwareAudioRouting(restartStreams: Boolean) {
        val inputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        val usbInput = inputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
        val newInputId = usbInput?.id ?: -1

        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val preferredOutput = outputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        }
        val newOutputId = preferredOutput?.id ?: -1
        PresetManager.hasHeadsetOrDac = (preferredOutput != null)

        val changed = (newInputId != PresetManager.lockedInputDeviceId ||
            newOutputId != PresetManager.lockedOutputDeviceId)
        PresetManager.lockedInputDeviceId = newInputId
        PresetManager.lockedOutputDeviceId = newOutputId

        updateMicPresetBadge(usbConnected = usbInput != null)
        AudioEngineBridge.nativeSetHeadsetConnected(PresetManager.hasHeadsetOrDac)
        updateMonitorBadge()

        if (restartStreams && changed && PresetManager.engineStarted) {
            AudioEngineBridge.nativeSetAudioDevices(
                PresetManager.lockedInputDeviceId,
                PresetManager.lockedOutputDeviceId
            )
            updateLatencyBadge()
        }
    }

    private fun updateMicPresetBadge(usbConnected: Boolean = PresetManager.lockedInputDeviceId > 0) {
        val label = if (usbConnected) "OTG: USB" else "IN: MIC"
        tvUsbInputStatus.text = if (PresetManager.aecInputEnabled) "$label (AEC)" else label
        tvUsbInputStatus.isSelected = true
        tvUsbInputStatus.setTextColor(if (usbConnected) 0xFF16A34A.toInt() else 0xFF2563EB.toInt())
    }

    private fun updateMonitorBadge() {
        when {
            PresetManager.hasHeadsetOrDac -> {
                tvOutputRouteStatus.text = "MON: HEADSET"
                tvOutputRouteStatus.setBackgroundResource(R.drawable.bg_pill_green)
                tvOutputRouteStatus.isSelected = true
                tvOutputRouteStatus.setTextColor(0xFF16A34A.toInt())
            }
            PresetManager.speakerMonitorOverride -> {
                tvOutputRouteStatus.text = "MON: SPK AEC"
                tvOutputRouteStatus.setBackgroundResource(R.drawable.bg_pill_amber)
                tvOutputRouteStatus.isSelected = true
                tvOutputRouteStatus.setTextColor(0xFFEA580C.toInt())
            }
            else -> {
                tvOutputRouteStatus.text = "MON: SAFE"
                tvOutputRouteStatus.setBackgroundResource(R.drawable.bg_pill_amber)
                tvOutputRouteStatus.isSelected = false
                tvOutputRouteStatus.setTextColor(0xFFEA580C.toInt())
            }
        }
    }

    private fun updateLatencyBadge() {
        val sr = AudioEngineBridge.nativeGetSampleRate().takeIf { it > 0 } ?: 48000
        tvLatencyBadge.text = String.format(Locale.US, "OBOE %dkHz", sr / 1000)
    }

    private fun requestBgmInternalCapture() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Toast.makeText(this, "AudioPlaybackCapture memerlukan Android 10+", Toast.LENGTH_LONG).show()
            return
        }
        MediaProjectionService.start(this)
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjectionLauncher.launch(mgr.createScreenCaptureIntent())
    }

    private fun updateCaptureButtonUi(active: Boolean) {
        btnCaptureBgm.isSelected = active
        btnCaptureBgm.text = if (active) "BGM -> C3 ON" else getString(R.string.btn_capture_bgm)
        btnCaptureBgm.setTextColor(if (active) 0xFFEA580C.toInt() else 0xFF475569.toInt())

        if (::badgeYtCaptureStatus.isInitialized) {
            badgeYtCaptureStatus.isSelected = active
            badgeYtCaptureStatus.text = if (active) "YT -> C3 BGM APP (LIVE)" else "YT -> C3 BGM APP"
            badgeYtCaptureStatus.setTextColor(if (active) 0xFFEA580C.toInt() else 0xFF64748B.toInt())
        }
    }

    private fun updateTogglePill(view: TextView, active: Boolean, activeTextColor: Int) {
        view.isSelected = active
        view.setTextColor(if (active) activeTextColor else 0xFF64748B.toInt())
    }

    private fun formatDb(db: Float): String {
        return if (db <= -35.8f) "-∞ dB" else String.format(Locale.US, "%+.1fdB", db)
    }
}
