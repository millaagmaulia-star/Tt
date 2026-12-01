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
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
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
    private lateinit var tvYoutubeStatus: TextView
    private var activeYouTubePlayer: YouTubePlayer? = null
    private lateinit var etYoutubeSearch: EditText
    private lateinit var btnPlayYoutube: Button
    private lateinit var rvKaraokeList: RecyclerView
    private lateinit var karaokeAdapter: KaraokeCatalogAdapter

    private val karaokeCatalog = mutableListOf(
        KaraokeTrackItem("Lofi Hip Hop Radio - Backing Beats", "Lofi Girl Live", "jfKfPfyJRdk", "LIVE"),
        KaraokeTrackItem("Synthwave Chill Radio - Vocal Jam", "Lofi Girl Synth", "4xDzrJKXOOY", "JAM"),
        KaraokeTrackItem("Chillhop Instrumental Radio", "Chillhop Music", "7NOSDKb0HlU", "CHILL"),
        KaraokeTrackItem("YouTube Embed Test Audio/Video", "Official Embed", "M7lc1UVf-VE", "TEST")
    )

    private var lockedInputDeviceId: Int = -1
    private var lockedOutputDeviceId: Int = -1
    private var hasHeadsetOrDac: Boolean = false
    private var speakerMonitorOverride: Boolean = false
    private var engineStarted = false
    private var ignorePresetCallback = true

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                activeYouTubePlayer?.setVolume(100)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                // Keep both Oboe and YouTube active without pausing
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                // Re-assert normal media mode so WebView YouTube is never stranded
                audioManager.mode = AudioManager.MODE_NORMAL
            }
        }
    }

    // 60fps VU Meter & Feedback Guard polling (zero allocation per frame)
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
                    tvFeedbackGuard.text = "AEC+GUARD"
                    tvFeedbackGuard.setTextColor(0xFF81C784.toInt())
                    tvFeedbackGuard.isSelected = true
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

        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        // Ensure normal media routing so WebView YouTube audio is never attenuated/rerouted to earpiece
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
        knobAuxReverb = findViewById(R.id.knobAuxReverb)
        knobAuxDelay = findViewById(R.id.knobAuxDelay)
        tvAuxRevVal = findViewById(R.id.tvAuxRevVal)
        tvAuxDlyVal = findViewById(R.id.tvAuxDlyVal)

        youtubePlayerView = findViewById(R.id.youtubePlayerView)
        tvYoutubeStatus = findViewById(R.id.tvYoutubeStatus)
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
            0xFF4DD0E1.toInt(), // C1 Cyan
            0xFF81C784.toInt(), // C2 Green
            0xFFFFB74D.toInt(), // C3 Orange
            0xFF4DD0E1.toInt()  // C4 Cyan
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

        // Allow tapping monitor badge to toggle Speaker Monitor Override when no headset is plugged
        tvOutputRouteStatus.setOnClickListener {
            if (!hasHeadsetOrDac) {
                speakerMonitorOverride = !speakerMonitorOverride
                AudioEngineBridge.nativeSetSpeakerMonitorOverride(speakerMonitorOverride)
                updateMonitorBadge()
                val msg = if (speakerMonitorOverride) {
                    "Monitor Speaker AKTIF (dengan AEC). Gunakan headset jika terasa feedback."
                } else {
                    "Monitor Speaker di-MUTE otomatis (aman dari pantulan/echo)."
                }
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Monitoring aktif via Headset / USB DAC", Toast.LENGTH_SHORT).show()
            }
        }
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

    private fun setupYouTubeSection() {
        lifecycle.addObserver(youtubePlayerView)
        val options = IFramePlayerOptions.Builder()
            .controls(1)
            .rel(0)
            .ivLoadPolicy(3)
            .ccLoadPolicy(0)
            .build()

        youtubePlayerView.initialize(object : AbstractYouTubePlayerListener() {
            override fun onReady(youTubePlayer: YouTubePlayer) {
                activeYouTubePlayer = youTubePlayer
                youTubePlayer.unMute()
                youTubePlayer.setVolume(100)
                youTubePlayer.cueVideo(projectState.currentVideoId, 0f)
                tvYoutubeStatus.text = "YouTube Ready • Co-existence Audio Shared Aktif"
                tvYoutubeStatus.setTextColor(0xFF81C784.toInt())
            }

            override fun onStateChange(
                youTubePlayer: YouTubePlayer,
                state: PlayerConstants.PlayerState
            ) {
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
                val message = when (error) {
                    PlayerConstants.PlayerError.VIDEO_NOT_PLAYABLE_IN_EMBEDDED_PLAYER ->
                        "Video diblokir untuk embed oleh pemiliknya (Error 101/150). Pilih video karaoke lain."
                    PlayerConstants.PlayerError.VIDEO_NOT_FOUND ->
                        "Video tidak ditemukan atau telah dihapus dari YouTube."
                    PlayerConstants.PlayerError.INVALID_PARAMETER_IN_REQUEST ->
                        "URL atau Video ID YouTube tidak valid."
                    PlayerConstants.PlayerError.HTML_5_PLAYER ->
                        "Gangguan pemutar HTML5 YouTube. Periksa koneksi internet Anda."
                    PlayerConstants.PlayerError.UNKNOWN ->
                        "Terjadi kesalahan pemutaran YouTube. Coba video lain."
                }
                tvYoutubeStatus.text = "ERROR: $message"
                tvYoutubeStatus.setTextColor(0xFFEF5350.toInt())
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
            }
        }, options)

        karaokeAdapter = KaraokeCatalogAdapter { track ->
            loadYouTubeVideo(track.videoId, track.title)
        }
        rvKaraokeList.layoutManager = LinearLayoutManager(this)
        rvKaraokeList.adapter = karaokeAdapter
        karaokeAdapter.submitList(karaokeCatalog, projectState.currentVideoId)

        btnPlayYoutube.setOnClickListener { handleYouTubeSearchOrUrl() }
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
        } else {
            val filtered = karaokeCatalog.filter {
                it.title.contains(raw, ignoreCase = true) ||
                    it.artist.contains(raw, ignoreCase = true) ||
                    it.tag.contains(raw, ignoreCase = true)
            }
            karaokeAdapter.submitList(
                if (filtered.isNotEmpty()) filtered else karaokeCatalog,
                projectState.currentVideoId
            )
            if (filtered.isEmpty()) {
                Toast.makeText(
                    this,
                    "Tempel URL atau Video ID YouTube (11 karakter) lalu tekan PLAY",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun loadYouTubeVideo(videoId: String, label: String) {
        projectState.currentVideoId = videoId
        requestCoexistenceAudioFocus()
        val player = activeYouTubePlayer
        if (player == null) {
            Toast.makeText(this, "Menunggu YouTube Player siap...", Toast.LENGTH_SHORT).show()
            return
        }
        player.unMute()
        player.setVolume(100)
        player.loadVideo(videoId, 0f)
        karaokeAdapter.submitList(karaokeCatalog, videoId)
        tvYoutubeStatus.text = "Memuat: $label"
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
        PresetManager.syncStateToNative(projectState)
        updateLatencyBadge()
    }

    /**
     * Locks C1 Input Stream to USB OTG Audio when connected, locks Master Output to
     * Wired Headset / 3.5mm Jack / USB DAC, and automatically mutes mic speaker
     * monitoring when no headset/earphone is attached to eliminate acoustic feedback.
     */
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
            tvUsbInputStatus.text = "IN: MIC (AEC)"
            updateTogglePill(tvUsbInputStatus, true, 0xFF4DD0E1.toInt())
        }

        AudioEngineBridge.nativeSetHeadsetConnected(hasHeadsetOrDac)
        updateMonitorBadge()

        if (restartStreams && changed && engineStarted) {
            AudioEngineBridge.nativeSetAudioDevices(lockedInputDeviceId, lockedOutputDeviceId)
            updateLatencyBadge()
        }
    }

    private fun updateMonitorBadge() {
        when {
            hasHeadsetOrDac -> {
                tvOutputRouteStatus.text = "MON: HEADSET/DAC"
                tvOutputRouteStatus.isSelected = false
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
