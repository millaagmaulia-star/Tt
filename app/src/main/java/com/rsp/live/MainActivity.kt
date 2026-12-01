package com.rsp.live

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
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
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.R
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.PlayerConstants
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.YouTubePlayer
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.listeners.AbstractYouTubePlayerListener
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.options.IFramePlayerOptions
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.views.YouTubePlayerView
import com.rsp.live.ui.KaraokeCatalogAdapter
import com.rsp.live.ui.KaraokeTrackItem
import com.rsp.live.ui.RotaryKnobView
import com.rsp.live.ui.VerticalFaderView
import com.rsp.live.ui.VuMeterView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private data class StripViews(
        val root: View,
        val tvName: TextView,
        val btnDenoise: TextView,
        val btnEq: TextView,
        val btnComp: TextView,
        val btnPresence: TextView,
        val knobGain: RotaryKnobView,
        val tvGainVal: TextView,
        val btnHpf: TextView,
        val btnPhase: TextView,
        val fader: VerticalFaderView,
        val vuMeter: VuMeterView,
        val knobPan: RotaryKnobView,
        val tvPanVal: TextView,
        val tvFaderDb: TextView,
        val btnMute: TextView,
        val btnSolo: TextView
    )

    private lateinit var audioManager: AudioManager
    private lateinit var internalCapturer: InternalAudioCapturer
    private var projectState = MixerProjectState()
    private var audioFocusRequest: AudioFocusRequest? = null

    private lateinit var stripViewsList: List<StripViews>
    private lateinit var faderMaster: VerticalFaderView
    private lateinit var vuMasterLeft: VuMeterView
    private lateinit var vuMasterRight: VuMeterView
    private lateinit var tvMasterDb: TextView
    private lateinit var btnSoftLimiter: TextView
    private lateinit var btnEditReverb: TextView
    private lateinit var knobAuxReverb: RotaryKnobView
    private lateinit var knobAuxDelay: RotaryKnobView
    private lateinit var tvAuxRevVal: TextView
    private lateinit var tvAuxDlyVal: TextView

    private lateinit var tvUsbInputStatus: TextView
    private lateinit var tvOutputRouteStatus: TextView
    private lateinit var tvFeedbackGuard: TextView
    private lateinit var tvLatencyBadge: TextView
    private lateinit var btnCaptureYtAudio: TextView
    private lateinit var spinnerPreset: Spinner
    private lateinit var btnSaveProject: TextView

    private lateinit var youtubePlayerView: YouTubePlayerView
    private lateinit var webViewYoutubeFallback: WebView
    private lateinit var tvYoutubeStatus: TextView
    private lateinit var btnYoutubeMode: TextView
    private lateinit var btnReloadYoutube: TextView
    private var activeYouTubePlayer: YouTubePlayer? = null
    private var pendingVideoToPlay: String? = null
    private var useWebFallbackMode: Boolean = false
    private lateinit var etYoutubeSearch: EditText
    private lateinit var btnPlayYoutube: Button
    private lateinit var rvKaraokeList: RecyclerView
    private lateinit var karaokeAdapter: KaraokeCatalogAdapter

    private val karaokeCatalog = mutableListOf(
        KaraokeTrackItem("YouTube Embed Test Audio/Video", "Official Embed", "M7lc1UVf-VE", "TEST"),
        KaraokeTrackItem("Lofi Hip Hop Radio - Backing Beats", "Lofi Girl Live", "jfKfPfyJRdk", "LIVE"),
        KaraokeTrackItem("Synthwave Chill Radio - Vocal Jam", "Lofi Girl Synth", "4xDzrJKXOOY", "JAM"),
        KaraokeTrackItem("Chillhop Instrumental Radio", "Chillhop Music", "7NOSDKb0HlU", "CHILL")
    )

    private var lockedInputDeviceId: Int = -1
    private var lockedOutputDeviceId: Int = -1
    private var hasHeadsetOrDac: Boolean = false
    private var speakerMonitorOverride: Boolean = false
    private var aecInputEnabled: Boolean = false
    private var engineStarted = false
    private var ignorePresetCallback = true

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                activeYouTubePlayer?.setVolume(100)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                // Keep YouTube & Oboe running together
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                audioManager.mode = AudioManager.MODE_NORMAL
            }
        }
    }

    // 60fps VU Meter & Feedback Guard polling
    private val vuHandler = Handler(Looper.getMainLooper())
    private val vuBuffer = FloatArray(6)
    private val vuPollRunnable = object : Runnable {
        override fun run() {
            if (engineStarted) {
                AudioEngineBridge.nativeGetVuLevels(vuBuffer)
                for (i in 0 until 4) {
                    stripViewsList[i].vuMeter.level = vuBuffer[i]
                }
                vuMasterLeft.level = vuBuffer[4]
                vuMasterRight.level = vuBuffer[5]

                val guardTripped = AudioEngineBridge.nativeIsFeedbackGuardTriggered()
                if (guardTripped) {
                    tvFeedbackGuard.text = "GUARD: DUCK"
                    tvFeedbackGuard.setTextColor(0xFFFFB74D.toInt())
                    tvFeedbackGuard.isSelected = false
                } else {
                    updateMicPresetBadge()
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
            Toast.makeText(this, "Penangkapan audio internal dibatalkan", Toast.LENGTH_SHORT).show()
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
        setContentView(R.layout.activity_main)

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.rootContainer)) { view, insets ->
            val sysBars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(sysBars.left, sysBars.top, sysBars.right, sysBars.bottom)
            insets
        }

        // Enable WebView cookies so YouTube IFrame player never stalls on Error 152/153
        CookieManager.getInstance().setAcceptCookie(true)

        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.mode = AudioManager.MODE_NORMAL
        requestCoexistenceAudioFocus()

        internalCapturer = InternalAudioCapturer(applicationContext).apply {
            onCaptureStateChanged = { active, err ->
                runOnUiThread {
                    updateCaptureButtonUi(active)
                    if (!err.isNullOrBlank()) {
                        Toast.makeText(this@MainActivity, err, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        PresetManager.loadLatestProject(this)?.let { loaded ->
            projectState = loaded
        }

        bindViews()
        setupChannelStrips()
        setupMasterBus()
        setupSamplePads()
        setupPresetAndSaveControls()
        setupYouTubeSection()
        syncUiFromState()

        refreshHardwareAudioRouting(restartStreams = false)
        requestAudioPermissionsAndStart()
    }

    override fun onStart() {
        super.onStart()
        audioManager.registerAudioDeviceCallback(audioDeviceCallback, Handler(Looper.getMainLooper()))
        refreshHardwareAudioRouting(restartStreams = engineStarted)
    }

    override fun onResume() {
        super.onResume()
        audioManager.mode = AudioManager.MODE_NORMAL
        requestCoexistenceAudioFocus()
        vuHandler.removeCallbacks(vuPollRunnable)
        vuHandler.post(vuPollRunnable)
    }

    override fun onPause() {
        super.onPause()
        vuHandler.removeCallbacks(vuPollRunnable)
    }

    override fun onStop() {
        super.onStop()
        audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)
    }

    override fun onDestroy() {
        super.onDestroy()
        vuHandler.removeCallbacks(vuPollRunnable)
        abandonCoexistenceAudioFocus()
        if (::webViewYoutubeFallback.isInitialized) {
            webViewYoutubeFallback.stopLoading()
            webViewYoutubeFallback.destroy()
        }
        internalCapturer.stopCapture()
        AudioEngineBridge.nativeStop()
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
        tvFeedbackGuard = findViewById(R.id.tvFeedbackGuard)
        tvLatencyBadge = findViewById(R.id.tvLatencyBadge)
        btnCaptureYtAudio = findViewById(R.id.btnCaptureYtAudio)
        spinnerPreset = findViewById(R.id.spinnerPreset)
        btnSaveProject = findViewById(R.id.btnSaveProject)

        faderMaster = findViewById(R.id.faderMaster)
        vuMasterLeft = findViewById(R.id.vuMasterLeft)
        vuMasterRight = findViewById(R.id.vuMasterRight)
        tvMasterDb = findViewById(R.id.tvMasterDb)
        btnSoftLimiter = findViewById(R.id.btnSoftLimiter)
        btnEditReverb = findViewById(R.id.btnEditReverb)
        knobAuxReverb = findViewById(R.id.knobAuxReverb)
        knobAuxDelay = findViewById(R.id.knobAuxDelay)
        tvAuxRevVal = findViewById(R.id.tvAuxRevVal)
        tvAuxDlyVal = findViewById(R.id.tvAuxDlyVal)

        youtubePlayerView = findViewById(R.id.youtubePlayerView)
        webViewYoutubeFallback = findViewById(R.id.webViewYoutubeFallback)
        tvYoutubeStatus = findViewById(R.id.tvYoutubeStatus)
        btnYoutubeMode = findViewById(R.id.btnYoutubeMode)
        btnReloadYoutube = findViewById(R.id.btnReloadYoutube)
        etYoutubeSearch = findViewById(R.id.etYoutubeSearch)
        btnPlayYoutube = findViewById(R.id.btnPlayYoutube)
        rvKaraokeList = findViewById(R.id.rvKaraokeList)

        val stripIds = listOf(R.id.stripC1, R.id.stripC2, R.id.stripC3, R.id.stripC4)
        stripViewsList = stripIds.map { id ->
            val root = findViewById<View>(id)
            StripViews(
                root = root,
                tvName = root.findViewById(R.id.tvChannelName),
                btnDenoise = root.findViewById(R.id.btnInsertDenoise),
                btnEq = root.findViewById(R.id.btnInsertEq),
                btnComp = root.findViewById(R.id.btnInsertComp),
                btnPresence = root.findViewById(R.id.btnInsertPresence),
                knobGain = root.findViewById(R.id.knobGain),
                tvGainVal = root.findViewById(R.id.tvGainValue),
                btnHpf = root.findViewById(R.id.btnHpf),
                btnPhase = root.findViewById(R.id.btnPhase),
                fader = root.findViewById(R.id.faderChannel),
                vuMeter = root.findViewById(R.id.vuMeterChannel),
                knobPan = root.findViewById(R.id.knobPan),
                tvPanVal = root.findViewById(R.id.tvPanValue),
                tvFaderDb = root.findViewById(R.id.tvFaderDb),
                btnMute = root.findViewById(R.id.btnMute),
                btnSolo = root.findViewById(R.id.btnSolo)
            )
        }
    }

    private fun setupChannelStrips() {
        val accents = intArrayOf(
            0xFF4DD0E1.toInt(),
            0xFF81C784.toInt(),
            0xFFFFB74D.toInt(),
            0xFF4DD0E1.toInt()
        )
        val shortLabels = arrayOf(
            getString(R.string.ch1_name),
            getString(R.string.ch2_name),
            getString(R.string.ch3_name),
            getString(R.string.ch4_name)
        )

        stripViewsList.forEachIndexed { idx, sv ->
            val accent = accents[idx]
            sv.tvName.text = shortLabels[idx]
            sv.tvName.setTextColor(accent)
            sv.fader.accentColor = accent
            sv.knobGain.apply {
                minValue = -12f
                maxValue = 24f
                defaultValue = 0f
                accentColor = accent
                onValueChanged = { gain ->
                    projectState.channels[idx].gainDb = gain
                    AudioEngineBridge.nativeSetChannelGainDb(idx, gain)
                    sv.tvGainVal.text = String.format(Locale.US, "G %+.0f", gain)
                }
            }
            sv.knobPan.apply {
                minValue = -1f
                maxValue = 1f
                defaultValue = 0f
                isBipolar = true
                accentColor = accent
                onValueChanged = { pan ->
                    projectState.channels[idx].pan = pan
                    AudioEngineBridge.nativeSetChannelPan(idx, pan)
                    sv.tvPanVal.text = formatPan(pan)
                }
            }
            sv.fader.onValueChanged = { db ->
                projectState.channels[idx].faderDb = db
                AudioEngineBridge.nativeSetChannelFaderDb(idx, db)
                sv.tvFaderDb.text = formatDb(db)
            }

            sv.btnDenoise.setOnClickListener {
                val ch = projectState.channels[idx]
                ch.insertDenoise = !ch.insertDenoise
                AudioEngineBridge.nativeSetChannelInsert(idx, AudioEngineBridge.SLOT_DENOISE, ch.insertDenoise)
                updateTogglePill(sv.btnDenoise, ch.insertDenoise, 0xFF4DD0E1.toInt())
            }
            sv.btnEq.setOnClickListener {
                val ch = projectState.channels[idx]
                ch.insertEq = !ch.insertEq
                AudioEngineBridge.nativeSetChannelInsert(idx, AudioEngineBridge.SLOT_EQ, ch.insertEq)
                updateTogglePill(sv.btnEq, ch.insertEq, 0xFF4DD0E1.toInt())
            }
            sv.btnComp.setOnClickListener {
                val ch = projectState.channels[idx]
                ch.insertComp = !ch.insertComp
                AudioEngineBridge.nativeSetChannelInsert(idx, AudioEngineBridge.SLOT_COMP, ch.insertComp)
                updateTogglePill(sv.btnComp, ch.insertComp, 0xFF4DD0E1.toInt())
            }
            sv.btnPresence.setOnClickListener {
                val ch = projectState.channels[idx]
                ch.insertPresence = !ch.insertPresence
                AudioEngineBridge.nativeSetChannelInsert(idx, AudioEngineBridge.SLOT_PRESENCE, ch.insertPresence)
                updateTogglePill(sv.btnPresence, ch.insertPresence, 0xFF4DD0E1.toInt())
            }
            sv.btnHpf.setOnClickListener {
                val ch = projectState.channels[idx]
                ch.hpfEnabled = !ch.hpfEnabled
                AudioEngineBridge.nativeSetChannelHpf(idx, ch.hpfEnabled)
                updateTogglePill(sv.btnHpf, ch.hpfEnabled, 0xFF81C784.toInt())
            }
            sv.btnPhase.setOnClickListener {
                val ch = projectState.channels[idx]
                ch.phaseInverted = !ch.phaseInverted
                AudioEngineBridge.nativeSetChannelPhaseInvert(idx, ch.phaseInverted)
                updateTogglePill(sv.btnPhase, ch.phaseInverted, 0xFF4DD0E1.toInt())
            }
            sv.btnMute.setOnClickListener {
                val ch = projectState.channels[idx]
                ch.muted = !ch.muted
                AudioEngineBridge.nativeSetChannelMute(idx, ch.muted)
                sv.btnMute.isSelected = ch.muted
            }
            sv.btnSolo.setOnClickListener {
                val ch = projectState.channels[idx]
                ch.solo = !ch.solo
                AudioEngineBridge.nativeSetChannelSolo(idx, ch.solo)
                sv.btnSolo.isSelected = ch.solo
            }
        }
    }

    private fun setupMasterBus() {
        faderMaster.accentColor = 0xFFFFB74D.toInt()
        faderMaster.onValueChanged = { db ->
            projectState.masterFaderDb = db
            AudioEngineBridge.nativeSetMasterFaderDb(db)
            tvMasterDb.text = formatDb(db)
        }

        btnSoftLimiter.setOnClickListener {
            projectState.softLimiterEnabled = !projectState.softLimiterEnabled
            AudioEngineBridge.nativeSetSoftLimiter(projectState.softLimiterEnabled)
            updateTogglePill(btnSoftLimiter, projectState.softLimiterEnabled, 0xFF81C784.toInt())
        }

        btnEditReverb.setOnClickListener { showReverbEditDialog() }
        tvAuxRevVal.setOnClickListener { showReverbEditDialog() }

        knobAuxReverb.apply {
            minValue = 0f
            maxValue = 1.5f
            defaultValue = 0.85f
            accentColor = 0xFF4DD0E1.toInt()
            onValueChanged = { v ->
                projectState.auxReverbReturn = v
                AudioEngineBridge.nativeSetAuxReturns(v, projectState.auxDelayReturn)
                tvAuxRevVal.text = "REV ${(v * 100f / 1.5f).roundToInt()}%"
            }
        }

        knobAuxDelay.apply {
            minValue = 0f
            maxValue = 1.5f
            defaultValue = 0.65f
            accentColor = 0xFFFFB74D.toInt()
            onValueChanged = { v ->
                projectState.auxDelayReturn = v
                AudioEngineBridge.nativeSetAuxReturns(projectState.auxReverbReturn, v)
                tvAuxDlyVal.text = "DLY ${(v * 100f / 1.5f).roundToInt()}%"
            }
        }

        btnCaptureYtAudio.setOnClickListener {
            if (internalCapturer.isRunning()) {
                internalCapturer.stopCapture()
            } else {
                requestYouTubeInternalCapture()
            }
        }

        tvOutputRouteStatus.setOnClickListener {
            if (!hasHeadsetOrDac) {
                speakerMonitorOverride = !speakerMonitorOverride
                AudioEngineBridge.nativeSetSpeakerMonitorOverride(speakerMonitorOverride)
                if (speakerMonitorOverride && !aecInputEnabled) {
                    aecInputEnabled = true
                    AudioEngineBridge.nativeSetAecInputPreset(true)
                    updateMicPresetBadge()
                }
                updateMonitorBadge()
                val msg = if (speakerMonitorOverride) {
                    "Monitor Speaker AKTIF + Hardware AEC."
                } else {
                    "Monitor Speaker di-MUTE otomatis (anti-echo)."
                }
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Monitoring aktif via Headset / USB DAC", Toast.LENGTH_SHORT).show()
            }
        }

        tvFeedbackGuard.setOnClickListener {
            aecInputEnabled = !aecInputEnabled
            AudioEngineBridge.nativeSetAecInputPreset(aecInputEnabled)
            updateMicPresetBadge()
            val msg = if (aecInputEnabled) {
                "Mode Mic: AEC Aktif (Echo Canceler)"
            } else {
                "Mode Mic: STUDIO (Bebas Konflik Audio YouTube)"
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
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
        val tvC1DelaySend = dialogView.findViewById<TextView>(R.id.tvEditC1DelaySend)
        val seekC1DelaySend = dialogView.findViewById<SeekBar>(R.id.seekC1DelaySend)
        val tvDelayTime = dialogView.findViewById<TextView>(R.id.tvEditDelayTime)
        val seekDelayTime = dialogView.findViewById<SeekBar>(R.id.seekDelayTime)
        val tvDelayFeedback = dialogView.findViewById<TextView>(R.id.tvEditDelayFeedback)
        val seekDelayFeedback = dialogView.findViewById<SeekBar>(R.id.seekDelayFeedback)
        val tvDelayDucking = dialogView.findViewById<TextView>(R.id.tvEditDelayDucking)
        val seekDelayDucking = dialogView.findViewById<SeekBar>(R.id.seekDelayDucking)
        val btnClose = dialogView.findViewById<Button>(R.id.btnCloseReverbEdit)

        fun refreshLabelsAndNative() {
            val c1Pct = (c1.reverbSend * 100f).roundToInt().coerceIn(0, 100)
            val c2Pct = (c2.reverbSend * 100f).roundToInt().coerceIn(0, 100)
            val wPct = (projectState.reverbStereoWidth * 100f).roundToInt().coerceIn(0, 200)
            val pdMs = projectState.reverbPreDelayMs.roundToInt().coerceIn(0, 80)
            val roomPct = (projectState.reverbRoomSize * 100f).roundToInt().coerceIn(20, 95)
            val dampPct = (projectState.reverbDamping * 100f).roundToInt().coerceIn(5, 85)

            val c1DlyPct = (c1.delaySend * 100f).roundToInt().coerceIn(0, 100)
            val dlyTimeMs = projectState.delayTimeMs.roundToInt().coerceIn(120, 650)
            val dlyFbPct = (projectState.delayFeedback * 100f).roundToInt().coerceIn(0, 68)
            val dlyDuckPct = (projectState.delayDucking * 100f).roundToInt().coerceIn(0, 85)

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

            seekC1DelaySend.progress = c1DlyPct
            tvC1DelaySend.text = "$c1DlyPct%"

            seekDelayTime.progress = (dlyTimeMs - 120).coerceIn(0, 530)
            tvDelayTime.text = "$dlyTimeMs ms"

            seekDelayFeedback.progress = dlyFbPct
            tvDelayFeedback.text = "$dlyFbPct%"

            seekDelayDucking.progress = dlyDuckPct
            tvDelayDucking.text = "$dlyDuckPct%"

            AudioEngineBridge.nativeSetChannelAuxSend(0, c1.reverbSend, c1.delaySend)
            AudioEngineBridge.nativeSetChannelAuxSend(1, c2.reverbSend, c2.delaySend)
            AudioEngineBridge.nativeSetReverbParams(
                projectState.reverbRoomSize,
                projectState.reverbDamping,
                projectState.reverbPreDelayMs,
                projectState.reverbStereoWidth
            )
            AudioEngineBridge.nativeSetDelayParams(
                projectState.delayTimeMs,
                projectState.delayFeedback,
                projectState.delayDucking
            )
            btnCenterMicLock.isSelected = kotlin.math.abs(c1.pan) < 0.05f
        }

        refreshLabelsAndNative()

        btnCenterMicLock.setOnClickListener {
            c1.pan = 0f
            AudioEngineBridge.nativeSetChannelPan(0, 0f)
            stripViewsList[0].knobPan.value = 0f
            stripViewsList[0].tvPanVal.text = "C"
            btnCenterMicLock.isSelected = true
            Toast.makeText(this, "Mic C1 dikunci di posisi CENTER", Toast.LENGTH_SHORT).show()
        }

        btnCharCenterWide.setOnClickListener {
            c1.pan = 0f
            c1.reverbSend = 0.44f
            c1.delaySend = 0.20f
            projectState.reverbPreDelayMs = 26f
            projectState.reverbStereoWidth = 1.72f
            projectState.reverbRoomSize = 0.72f
            projectState.reverbDamping = 0.36f
            projectState.delayTimeMs = 310f
            projectState.delayFeedback = 0.34f
            projectState.delayDucking = 0.58f
            stripViewsList[0].knobPan.value = 0f
            stripViewsList[0].tvPanVal.text = "C"
            refreshLabelsAndNative()
        }

        btnCharPlate.setOnClickListener {
            c1.pan = 0f
            c1.reverbSend = 0.36f
            c1.delaySend = 0.16f
            projectState.reverbPreDelayMs = 18f
            projectState.reverbStereoWidth = 1.50f
            projectState.reverbRoomSize = 0.64f
            projectState.reverbDamping = 0.28f
            projectState.delayTimeMs = 265f
            projectState.delayFeedback = 0.28f
            projectState.delayDucking = 0.62f
            stripViewsList[0].knobPan.value = 0f
            stripViewsList[0].tvPanVal.text = "C"
            refreshLabelsAndNative()
        }

        btnCharHall.setOnClickListener {
            c1.pan = 0f
            c1.reverbSend = 0.50f
            c1.delaySend = 0.24f
            projectState.reverbPreDelayMs = 36f
            projectState.reverbStereoWidth = 1.85f
            projectState.reverbRoomSize = 0.86f
            projectState.reverbDamping = 0.46f
            projectState.delayTimeMs = 365f
            projectState.delayFeedback = 0.38f
            projectState.delayDucking = 0.60f
            stripViewsList[0].knobPan.value = 0f
            stripViewsList[0].tvPanVal.text = "C"
            refreshLabelsAndNative()
        }

        seekC1Send.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                c1.reverbSend = p / 100f
                tvC1Send.text = "$p%"
                AudioEngineBridge.nativeSetChannelAuxSend(0, c1.reverbSend, c1.delaySend)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekC2Send.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                c2.reverbSend = p / 100f
                tvC2Send.text = "$p%"
                AudioEngineBridge.nativeSetChannelAuxSend(1, c2.reverbSend, c2.delaySend)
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

        seekC1DelaySend.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                c1.delaySend = p / 100f
                tvC1DelaySend.text = "$p%"
                AudioEngineBridge.nativeSetChannelAuxSend(0, c1.reverbSend, c1.delaySend)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekDelayTime.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                val ms = p + 120
                projectState.delayTimeMs = ms.toFloat()
                tvDelayTime.text = "$ms ms"
                AudioEngineBridge.nativeSetDelayParams(
                    projectState.delayTimeMs,
                    projectState.delayFeedback,
                    projectState.delayDucking
                )
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekDelayFeedback.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                projectState.delayFeedback = p / 100f
                tvDelayFeedback.text = "$p%"
                AudioEngineBridge.nativeSetDelayParams(
                    projectState.delayTimeMs,
                    projectState.delayFeedback,
                    projectState.delayDucking
                )
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekDelayDucking.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                projectState.delayDucking = p / 100f
                tvDelayDucking.text = "$p%"
                AudioEngineBridge.nativeSetDelayParams(
                    projectState.delayTimeMs,
                    projectState.delayFeedback,
                    projectState.delayDucking
                )
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        btnClose.setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    private fun setupSamplePads() {
        findViewById<View>(R.id.padApplause).setOnClickListener {
            AudioEngineBridge.nativeTriggerSamplePad(AudioEngineBridge.PAD_TEPUK_TANGAN)
        }
        findViewById<View>(R.id.padLaugh).setOnClickListener {
            AudioEngineBridge.nativeTriggerSamplePad(AudioEngineBridge.PAD_TAWA)
        }
        findViewById<View>(R.id.padJingle).setOnClickListener {
            AudioEngineBridge.nativeTriggerSamplePad(AudioEngineBridge.PAD_JINGLE)
        }
        findViewById<View>(R.id.padAirhorn).setOnClickListener {
            AudioEngineBridge.nativeTriggerSamplePad(AudioEngineBridge.PAD_AIRHORN)
        }
        findViewById<View>(R.id.padDrumRoll).setOnClickListener {
            AudioEngineBridge.nativeTriggerSamplePad(AudioEngineBridge.PAD_DRUM_ROLL)
        }
        findViewById<View>(R.id.padCheer).setOnClickListener {
            AudioEngineBridge.nativeTriggerSamplePad(AudioEngineBridge.PAD_CHEER)
        }
    }

    private fun setupPresetAndSaveControls() {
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
                    setTextColor(0xFF4DD0E1.toInt())
                    textSize = 10.5f
                }
                if (ignorePresetCallback) {
                    ignorePresetCallback = false
                    return
                }
                val selected = PresetManager.presetList[pos]
                PresetManager.applyPreset(selected, projectState)
                syncUiFromState()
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

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupYoutubeWebFallbackView() {
        webViewYoutubeFallback.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString =
                "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webViewYoutubeFallback, true)
        webViewYoutubeFallback.webChromeClient = WebChromeClient()
        webViewYoutubeFallback.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                return !url.startsWith("http://") && !url.startsWith("https://")
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (useWebFallbackMode) {
                    tvYoutubeStatus.text = "WEB YT AKTIF • Putar langsung & tangkap ke C3"
                    tvYoutubeStatus.setTextColor(0xFF81C784.toInt())
                }
            }
        }
    }

    private fun configureInnerPlayerWebView(root: View) {
        if (root is WebView) {
            root.settings.mediaPlaybackRequiresUserGesture = false
            root.settings.domStorageEnabled = true
            CookieManager.getInstance().setAcceptThirdPartyCookies(root, true)
            return
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                configureInnerPlayerWebView(root.getChildAt(i))
            }
        }
    }

    private fun setYoutubeWebMode(enableWeb: Boolean, videoId: String, reason: String? = null) {
        useWebFallbackMode = enableWeb
        if (enableWeb) {
            activeYouTubePlayer?.pause()
            youtubePlayerView.visibility = View.GONE
            webViewYoutubeFallback.visibility = View.VISIBLE
            btnYoutubeMode.text = "IFRAME"
            btnYoutubeMode.setBackgroundResource(R.drawable.bg_pill_cyan)
            btnYoutubeMode.setTextColor(0xFF4DD0E1.toInt())
            requestCoexistenceAudioFocus()
            val url = "https://m.youtube.com/watch?v=$videoId"
            webViewYoutubeFallback.loadUrl(url)
            tvYoutubeStatus.text = reason ?: "WEB YT: Memuat $videoId..."
            tvYoutubeStatus.setTextColor(0xFFFFB74D.toInt())
        } else {
            webViewYoutubeFallback.stopLoading()
            webViewYoutubeFallback.loadUrl("about:blank")
            webViewYoutubeFallback.visibility = View.GONE
            youtubePlayerView.visibility = View.VISIBLE
            btnYoutubeMode.text = "WEB YT"
            btnYoutubeMode.setBackgroundResource(R.drawable.bg_pill_amber)
            btnYoutubeMode.setTextColor(0xFFFFB74D.toInt())
            loadYouTubeVideo(videoId, "YouTube ($videoId)")
        }
    }

    private fun setupYouTubeSection() {
        setupYoutubeWebFallbackView()
        lifecycle.addObserver(youtubePlayerView)

        val options = IFramePlayerOptions.Builder(this)
            .controls(1)
            .rel(0)
            .ivLoadPolicy(3)
            .ccLoadPolicy(0)
            .build()

        youtubePlayerView.initialize(object : AbstractYouTubePlayerListener() {
            override fun onReady(youTubePlayer: YouTubePlayer) {
                activeYouTubePlayer = youTubePlayer
                configureInnerPlayerWebView(youtubePlayerView)
                youTubePlayer.unMute()
                youTubePlayer.setVolume(100)
                val targetId = pendingVideoToPlay ?: projectState.currentVideoId
                if (!useWebFallbackMode) {
                    if (pendingVideoToPlay != null) {
                        pendingVideoToPlay = null
                        youTubePlayer.loadVideo(targetId, 0f)
                    } else {
                        youTubePlayer.cueVideo(targetId, 0f)
                    }
                    tvYoutubeStatus.text = "YouTube Ready • ID: $targetId"
                    tvYoutubeStatus.setTextColor(0xFF81C784.toInt())
                }
            }

            override fun onStateChange(
                youTubePlayer: YouTubePlayer,
                state: PlayerConstants.PlayerState
            ) {
                if (useWebFallbackMode) return
                when (state) {
                    PlayerConstants.PlayerState.PLAYING -> {
                        requestCoexistenceAudioFocus()
                        youTubePlayer.unMute()
                        youTubePlayer.setVolume(100)
                        tvYoutubeStatus.text = "PLAYING • ID: ${projectState.currentVideoId}"
                        tvYoutubeStatus.setTextColor(0xFF4DD0E1.toInt())
                    }
                    PlayerConstants.PlayerState.BUFFERING -> {
                        tvYoutubeStatus.text = "Buffering video YouTube..."
                        tvYoutubeStatus.setTextColor(0xFFFFB74D.toInt())
                    }
                    PlayerConstants.PlayerState.PAUSED -> {
                        tvYoutubeStatus.text = "PAUSED • ID: ${projectState.currentVideoId}"
                        tvYoutubeStatus.setTextColor(0xFF9AA4B2.toInt())
                    }
                    PlayerConstants.PlayerState.ENDED -> {
                        tvYoutubeStatus.text = "Video selesai • Pilih lagu berikutnya"
                        tvYoutubeStatus.setTextColor(0xFF9AA4B2.toInt())
                    }
                    else -> Unit
                }
            }

            override fun onError(
                youTubePlayer: YouTubePlayer,
                error: PlayerConstants.PlayerError
            ) {
                // Auto-switch to built-in m.youtube.com WebView player whenever embed is blocked (e.g. 152-4 / 153 / 150 / 101)
                if (!useWebFallbackMode && (
                        error == PlayerConstants.PlayerError.VIDEO_NOT_PLAYABLE_IN_EMBEDDED_PLAYER ||
                        error == PlayerConstants.PlayerError.REQUEST_MISSING_HTTP_REFERER ||
                        error == PlayerConstants.PlayerError.UNKNOWN ||
                        error == PlayerConstants.PlayerError.HTML_5_PLAYER
                    )
                ) {
                    setYoutubeWebMode(
                        enableWeb = true,
                        videoId = projectState.currentVideoId,
                        reason = "Embed diblokir -> Dialihkan ke Web YouTube Player"
                    )
                    return
                }
                val message = when (error) {
                    PlayerConstants.PlayerError.VIDEO_NOT_PLAYABLE_IN_EMBEDDED_PLAYER ->
                        "Video memblokir embed. Gunakan mode WEB YT."
                    PlayerConstants.PlayerError.REQUEST_MISSING_HTTP_REFERER ->
                        "Referer embed ditolak (153). Dialihkan ke WEB YT."
                    PlayerConstants.PlayerError.VIDEO_NOT_FOUND ->
                        "Video tidak ditemukan di YouTube."
                    PlayerConstants.PlayerError.INVALID_PARAMETER_IN_REQUEST ->
                        "URL atau Video ID YouTube tidak valid."
                    PlayerConstants.PlayerError.HTML_5_PLAYER ->
                        "Gangguan player HTML5. Tekan WEB YT atau RELOAD."
                    PlayerConstants.PlayerError.UNKNOWN ->
                        "Gagal embed (152). Gunakan mode WEB YT."
                }
                tvYoutubeStatus.text = "ERROR: $message"
                tvYoutubeStatus.setTextColor(0xFFEF5350.toInt())
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
            }
        }, handleNetworkEvents = true, playerOptions = options)

        karaokeAdapter = KaraokeCatalogAdapter { track ->
            loadYouTubeVideo(track.videoId, track.title)
        }
        rvKaraokeList.layoutManager = LinearLayoutManager(this)
        rvKaraokeList.adapter = karaokeAdapter
        karaokeAdapter.submitList(karaokeCatalog, projectState.currentVideoId)

        btnPlayYoutube.setOnClickListener { handleYouTubeSearchOrUrl() }
        btnYoutubeMode.setOnClickListener {
            setYoutubeWebMode(!useWebFallbackMode, projectState.currentVideoId)
        }
        btnReloadYoutube.setOnClickListener {
            if (useWebFallbackMode) {
                webViewYoutubeFallback.loadUrl("https://m.youtube.com/watch?v=${projectState.currentVideoId}")
            } else {
                loadYouTubeVideo(projectState.currentVideoId, "Reload (${projectState.currentVideoId})")
            }
        }
        etYoutubeSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                handleYouTubeSearchOrUrl()
                true
            } else {
                false
            }
        }
    }

    private fun handleYouTubeSearchOrUrl() {
        val raw = etYoutubeSearch.text.toString().trim()
        if (raw.isEmpty()) {
            karaokeAdapter.submitList(karaokeCatalog, projectState.currentVideoId)
            return
        }

        val extractedId = extractYouTubeVideoId(raw)
        if (extractedId != null) {
            if (karaokeCatalog.none { it.videoId == extractedId }) {
                karaokeCatalog.add(
                    0,
                    KaraokeTrackItem("YouTube Track ($extractedId)", "Custom URL / ID", extractedId, "CUSTOM")
                )
            }
            loadYouTubeVideo(extractedId, "YouTube ($extractedId)")
            return
        }

        // Live YouTube keyword search for karaoke tracks
        tvYoutubeStatus.text = "Mencari \"$raw\" di YouTube..."
        tvYoutubeStatus.setTextColor(0xFFFFB74D.toInt())
        lifecycleScope.launch(Dispatchers.IO) {
            val searchQuery = if (raw.contains("karaoke", ignoreCase = true)) raw else "$raw karaoke"
            val found = YouTubeSearchHelper.searchTracks(searchQuery, maxResults = 12)
            withContext(Dispatchers.Main) {
                if (found.isNotEmpty()) {
                    karaokeCatalog.clear()
                    karaokeCatalog.addAll(found)
                    karaokeAdapter.submitList(karaokeCatalog, found.first().videoId)
                    loadYouTubeVideo(found.first().videoId, found.first().title)
                } else {
                    // Fallback: open YouTube search directly in built-in Web YouTube Player
                    val encoded = java.net.URLEncoder.encode(searchQuery, "UTF-8")
                    useWebFallbackMode = true
                    youtubePlayerView.visibility = View.GONE
                    webViewYoutubeFallback.visibility = View.VISIBLE
                    btnYoutubeMode.text = "IFRAME"
                    btnYoutubeMode.setBackgroundResource(R.drawable.bg_pill_cyan)
                    btnYoutubeMode.setTextColor(0xFF4DD0E1.toInt())
                    webViewYoutubeFallback.loadUrl("https://m.youtube.com/results?search_query=$encoded")
                    tvYoutubeStatus.text = "WEB YT: Pencarian \"$searchQuery\""
                    tvYoutubeStatus.setTextColor(0xFF4DD0E1.toInt())
                }
            }
        }
    }

    private fun loadYouTubeVideo(videoId: String, label: String) {
        projectState.currentVideoId = videoId
        requestCoexistenceAudioFocus()
        if (useWebFallbackMode) {
            webViewYoutubeFallback.loadUrl("https://m.youtube.com/watch?v=$videoId")
            karaokeAdapter.submitList(karaokeCatalog, videoId)
            tvYoutubeStatus.text = "WEB YT: $label"
            tvYoutubeStatus.setTextColor(0xFF4DD0E1.toInt())
            return
        }
        val player = activeYouTubePlayer
        if (player == null) {
            pendingVideoToPlay = videoId
            tvYoutubeStatus.text = "Menyiapkan YouTube Player untuk $videoId..."
            tvYoutubeStatus.setTextColor(0xFFFFB74D.toInt())
            return
        }
        player.unMute()
        player.setVolume(100)
        player.loadVideo(videoId, 0f)
        karaokeAdapter.submitList(karaokeCatalog, videoId)
        tvYoutubeStatus.text = "Memutar: $label"
        tvYoutubeStatus.setTextColor(0xFF4DD0E1.toInt())
    }

    private fun extractYouTubeVideoId(input: String): String? {
        val trimmed = input.trim()
        val bareIdRegex = Regex("^[A-Za-z0-9_-]{11}$")
        if (bareIdRegex.matches(trimmed)) return trimmed

        val patterns = listOf(
            Regex("(?:v=|/)([A-Za-z0-9_-]{11})(?:[&?/]|$)"),
            Regex("youtu\\.be/([A-Za-z0-9_-]{11})"),
            Regex("youtube\\.com/shorts/([A-Za-z0-9_-]{11})"),
            Regex("youtube\\.com/live/([A-Za-z0-9_-]{11})"),
            Regex("youtube\\.com/embed/([A-Za-z0-9_-]{11})")
        )
        for (regex in patterns) {
            val match = regex.find(trimmed)
            if (match != null && match.groupValues.size > 1) {
                return match.groupValues[1]
            }
        }
        return null
    }

    private fun syncUiFromState() {
        projectState.channels.forEachIndexed { idx, ch ->
            val sv = stripViewsList[idx]
            updateTogglePill(sv.btnDenoise, ch.insertDenoise, 0xFF4DD0E1.toInt())
            updateTogglePill(sv.btnEq, ch.insertEq, 0xFF4DD0E1.toInt())
            updateTogglePill(sv.btnComp, ch.insertComp, 0xFF4DD0E1.toInt())
            updateTogglePill(sv.btnPresence, ch.insertPresence, 0xFF4DD0E1.toInt())
            updateTogglePill(sv.btnHpf, ch.hpfEnabled, 0xFF81C784.toInt())
            updateTogglePill(sv.btnPhase, ch.phaseInverted, 0xFF4DD0E1.toInt())

            sv.knobGain.value = ch.gainDb
            sv.tvGainVal.text = String.format(Locale.US, "G %+.0f", ch.gainDb)
            sv.fader.currentDb = ch.faderDb
            sv.tvFaderDb.text = formatDb(ch.faderDb)
            sv.knobPan.value = ch.pan
            sv.tvPanVal.text = formatPan(ch.pan)
            sv.btnMute.isSelected = ch.muted
            sv.btnSolo.isSelected = ch.solo
        }

        faderMaster.currentDb = projectState.masterFaderDb
        tvMasterDb.text = formatDb(projectState.masterFaderDb)
        updateTogglePill(btnSoftLimiter, projectState.softLimiterEnabled, 0xFF81C784.toInt())
        knobAuxReverb.value = projectState.auxReverbReturn
        tvAuxRevVal.text = "REV ${(projectState.auxReverbReturn * 100f / 1.5f).roundToInt()}%"
        knobAuxDelay.value = projectState.auxDelayReturn
        tvAuxDlyVal.text = "DLY ${(projectState.auxDelayReturn * 100f / 1.5f).roundToInt()}%"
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
        val ok = AudioEngineBridge.nativeStart(lockedInputDeviceId, lockedOutputDeviceId)
        engineStarted = ok
        AudioEngineBridge.nativeSetHeadsetConnected(hasHeadsetOrDac)
        AudioEngineBridge.nativeSetSpeakerMonitorOverride(speakerMonitorOverride)
        AudioEngineBridge.nativeSetAecInputPreset(aecInputEnabled)
        PresetManager.syncStateToNative(projectState)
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
        hasHeadsetOrDac = (preferredOutput != null)

        val changed = (newInputId != lockedInputDeviceId || newOutputId != lockedOutputDeviceId)
        lockedInputDeviceId = newInputId
        lockedOutputDeviceId = newOutputId

        if (usbInput != null) {
            tvUsbInputStatus.text = "OTG: USB AUDIO"
            updateTogglePill(tvUsbInputStatus, true, 0xFF81C784.toInt())
        } else {
            tvUsbInputStatus.text = "IN: MIC"
            updateTogglePill(tvUsbInputStatus, true, 0xFF4DD0E1.toInt())
        }

        AudioEngineBridge.nativeSetHeadsetConnected(hasHeadsetOrDac)
        updateMonitorBadge()

        if (restartStreams && changed && engineStarted) {
            AudioEngineBridge.nativeSetAudioDevices(lockedInputDeviceId, lockedOutputDeviceId)
            updateLatencyBadge()
        }
    }

    private fun updateMicPresetBadge() {
        if (aecInputEnabled) {
            tvFeedbackGuard.text = "MIC: AEC"
            tvFeedbackGuard.setTextColor(0xFF4DD0E1.toInt())
            tvFeedbackGuard.isSelected = true
        } else {
            tvFeedbackGuard.text = "MIC: STD"
            tvFeedbackGuard.setTextColor(0xFF81C784.toInt())
            tvFeedbackGuard.isSelected = true
        }
    }

    private fun updateMonitorBadge() {
        when {
            hasHeadsetOrDac -> {
                tvOutputRouteStatus.text = "MON: HEADSET/DAC"
                tvOutputRouteStatus.setBackgroundResource(R.drawable.bg_pill_green)
                tvOutputRouteStatus.isSelected = true
                tvOutputRouteStatus.setTextColor(0xFF81C784.toInt())
            }
            speakerMonitorOverride -> {
                tvOutputRouteStatus.text = "MON: SPK (AEC)"
                tvOutputRouteStatus.setBackgroundResource(R.drawable.bg_pill_amber)
                tvOutputRouteStatus.isSelected = true
                tvOutputRouteStatus.setTextColor(0xFFFFB74D.toInt())
            }
            else -> {
                tvOutputRouteStatus.text = "MON: SAFE-MUTE"
                tvOutputRouteStatus.setBackgroundResource(R.drawable.bg_pill_amber)
                tvOutputRouteStatus.isSelected = false
                tvOutputRouteStatus.setTextColor(0xFFFFB74D.toInt())
            }
        }
    }

    private fun updateLatencyBadge() {
        val sr = AudioEngineBridge.nativeGetSampleRate()
        val lat = AudioEngineBridge.nativeGetLatencyMs()
        tvLatencyBadge.text = String.format(Locale.US, "OBOE %dkHz • %.1fms • SHARED", sr / 1000, lat)
    }

    private fun requestYouTubeInternalCapture() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Toast.makeText(this, "AudioPlaybackCapture memerlukan Android 10+", Toast.LENGTH_LONG).show()
            return
        }
        MediaProjectionService.start(this)
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjectionLauncher.launch(mgr.createScreenCaptureIntent())
    }

    private fun updateCaptureButtonUi(active: Boolean) {
        btnCaptureYtAudio.isSelected = active
        btnCaptureYtAudio.text = if (active) "YT -> C3 ON" else getString(R.string.btn_capture_yt)
        btnCaptureYtAudio.setTextColor(if (active) 0xFF4DD0E1.toInt() else 0xFFECEFF4.toInt())
    }

    private fun updateTogglePill(view: TextView, active: Boolean, activeTextColor: Int) {
        view.isSelected = active
        view.setTextColor(if (active) activeTextColor else 0xFF9AA4B2.toInt())
    }

    private fun formatDb(db: Float): String {
        return if (db <= -35.8f) "-∞ dB" else String.format(Locale.US, "%+.1fdB", db)
    }

    private fun formatPan(pan: Float): String {
        return when {
            pan < -0.06f -> "L${(-pan * 100f).roundToInt()}"
            pan > 0.06f -> "R${(pan * 100f).roundToInt()}"
            else -> "C"
        }
    }
}
