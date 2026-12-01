package com.rsp.live

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.example.R
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Floating Overlay Window Service ("Jendela Mengambang") for rsp/live.
 * Allows live vocal FX, mixer faders, and reverb/echo control on top of
 * any karaoke or live-streaming app, with 1-tap HIDE into a draggable 56dp bubble.
 */
class FloatingMixerService : Service() {

    private lateinit var windowManager: WindowManager
    private var cardView: View? = null
    private var bubbleView: View? = null
    private lateinit var cardParams: WindowManager.LayoutParams
    private lateinit var bubbleParams: WindowManager.LayoutParams

    private var isHiddenToBubble = false
    private var isSyncingUi = false
    private var activeTab = 0 // 0 = VOCAL FX, 1 = MIXER, 2 = REVERB/ECHO

    // Floating Card UI refs
    private lateinit var tvFloatVuStatus: TextView
    private lateinit var tabFloatFx: TextView
    private lateinit var tabFloatMix: TextView
    private lateinit var tabFloatVerb: TextView
    private lateinit var panelFloatFx: View
    private lateinit var panelFloatMix: View
    private lateinit var panelFloatVerb: View

    private lateinit var btnFloatKey: TextView
    private lateinit var seekFloatFxMix: SeekBar
    private lateinit var tvFloatFxMix: TextView
    private lateinit var padFloatAutoTune: TextView
    private lateinit var padFloatHarmony: TextView
    private lateinit var padFloatDoubler: TextView
    private lateinit var padFloatOctave: TextView
    private lateinit var padFloatMegaphone: TextView
    private lateinit var padFloatNatural: TextView

    private lateinit var seekFloatC1: SeekBar
    private lateinit var btnFloatC1Mute: TextView
    private lateinit var seekFloatC2: SeekBar
    private lateinit var tvFloatC2Val: TextView
    private lateinit var seekFloatC3: SeekBar
    private lateinit var tvFloatC3Val: TextView
    private lateinit var seekFloatMaster: SeekBar
    private lateinit var tvFloatMasterVal: TextView

    private lateinit var seekFloatVerbSend: SeekBar
    private lateinit var tvFloatVerbVal: TextView
    private lateinit var seekFloatVerbWidth: SeekBar
    private lateinit var tvFloatVerbWidthVal: TextView
    private lateinit var seekFloatEchoSend: SeekBar
    private lateinit var tvFloatEchoVal: TextView
    private lateinit var seekFloatDucking: SeekBar
    private lateinit var tvFloatDuckVal: TextView

    // Bubble UI refs
    private lateinit var tvBubbleStatus: TextView

    private val uiHandler = Handler(Looper.getMainLooper())
    private val vuBuffer = FloatArray(6)
    private val vuTickRunnable = object : Runnable {
        override fun run() {
            if (PresetManager.engineStarted) {
                AudioEngineBridge.nativeGetVuLevels(vuBuffer)
                val micPct = (vuBuffer[0].coerceIn(0f, 1f) * 100f).roundToInt()
                val ducking = AudioEngineBridge.nativeIsFeedbackGuardTriggered()
                if (!isHiddenToBubble && cardView != null) {
                    if (ducking) {
                        tvFloatVuStatus.text = "GUARD: DUCK"
                        tvFloatVuStatus.setTextColor(0xFFFFB74D.toInt())
                    } else {
                        tvFloatVuStatus.text = String.format(Locale.US, "C1 %d%% • CENTER+L/R", micPct)
                        tvFloatVuStatus.setTextColor(0xFF81C784.toInt())
                    }
                } else if (isHiddenToBubble && bubbleView != null) {
                    val s = PresetManager.sharedState
                    val hasFx = s.fxAutoTune || s.fxSuperHarmony || s.fxDoubler || s.fxDeepOctave || s.fxMegaphone
                    tvBubbleStatus.text = if (s.channels[0].muted) "MUTE" else if (hasFx) "FX ON" else "LIVE"
                    tvBubbleStatus.setTextColor(
                        when {
                            s.channels[0].muted -> 0xFFEF5350.toInt()
                            hasFx -> 0xFFFFB74D.toInt()
                            else -> 0xFF81C784.toInt()
                        }
                    )
                }
            }
            uiHandler.postDelayed(this, 100L)
        }
    }

    private val sharedStateListener: () -> Unit = {
        uiHandler.post {
            if (cardView != null) {
                syncUiFromSharedState()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        PresetManager.addStateListener(sharedStateListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopOverlayAndService()
                return START_NOT_STICKY
            }
            ACTION_HIDE_BUBBLE -> {
                ensureForeground()
                ensureAudioEngineStarted()
                showBubbleOnly()
                return START_STICKY
            }
            ACTION_SHOW_CARD -> {
                ensureForeground()
                ensureAudioEngineStarted()
                showCardOnly()
                return START_STICKY
            }
            ACTION_TOGGLE_VISIBILITY -> {
                ensureForeground()
                ensureAudioEngineStarted()
                if (isHiddenToBubble) showCardOnly() else showBubbleOnly()
                return START_STICKY
            }
            else -> {
                ensureForeground()
                ensureAudioEngineStarted()
                if (Settings.canDrawOverlays(this)) {
                    showCardOnly()
                } else {
                    stopOverlayAndService()
                }
                return START_STICKY
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isRunning = false
        uiHandler.removeCallbacks(vuTickRunnable)
        PresetManager.removeStateListener(sharedStateListener)
        removeAllOverlayViews()
        if (!PresetManager.isMainActivityAlive) {
            PresetManager.internalCapturer?.stopCapture()
            AudioEngineBridge.nativeStop()
            PresetManager.engineStarted = false
        }
        super.onDestroy()
    }

    private fun ensureForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureAudioEngineStarted() {
        if (!PresetManager.engineStarted) {
            val ok = AudioEngineBridge.nativeStart(
                PresetManager.lockedInputDeviceId,
                PresetManager.lockedOutputDeviceId
            )
            PresetManager.engineStarted = ok
            AudioEngineBridge.nativeSetHeadsetConnected(PresetManager.hasHeadsetOrDac)
            AudioEngineBridge.nativeSetSpeakerMonitorOverride(PresetManager.speakerMonitorOverride)
            AudioEngineBridge.nativeSetAecInputPreset(PresetManager.aecInputEnabled)
            PresetManager.syncStateToNative(PresetManager.sharedState)
        }
    }

    private fun stopOverlayAndService() {
        uiHandler.removeCallbacks(vuTickRunnable)
        removeAllOverlayViews()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun overlayLayoutType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun screenDimensions(): Pair<Int, Int> {
        val dm = resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).roundToInt()

    private fun createBaseLayoutParams(x: Int, y: Int): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayLayoutType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }
    }

    @SuppressLint("InflateParams")
    private fun showCardOnly() {
        if (!Settings.canDrawOverlays(this)) return
        isHiddenToBubble = false
        removeBubbleView()

        if (cardView == null) {
            val themedCtx = ContextThemeWrapper(this, R.style.Theme_RspLive)
            val view = LayoutInflater.from(themedCtx).inflate(R.layout.layout_floating_mixer, null)
            val (sw, sh) = screenDimensions()
            val startX = if (::bubbleParams.isInitialized) {
                bubbleParams.x.coerceIn(dpToPx(4), (sw - dpToPx(320)).coerceAtLeast(dpToPx(4)))
            } else {
                ((sw - dpToPx(316)) / 2).coerceAtLeast(dpToPx(8))
            }
            val startY = if (::bubbleParams.isInitialized) {
                bubbleParams.y.coerceIn(dpToPx(24), (sh - dpToPx(220)).coerceAtLeast(dpToPx(24)))
            } else {
                dpToPx(64)
            }
            cardParams = createBaseLayoutParams(startX, startY)
            bindCardViews(view)
            setupCardInteractions(view)
            try {
                windowManager.addView(view, cardParams)
                cardView = view
            } catch (_: Throwable) {
                cardView = null
            }
        }
        syncUiFromSharedState()
        selectTab(activeTab)
        uiHandler.removeCallbacks(vuTickRunnable)
        uiHandler.post(vuTickRunnable)
    }

    @SuppressLint("InflateParams")
    private fun showBubbleOnly() {
        if (!Settings.canDrawOverlays(this)) return
        isHiddenToBubble = true
        removeCardView()

        if (bubbleView == null) {
            val themedCtx = ContextThemeWrapper(this, R.style.Theme_RspLive)
            val view = LayoutInflater.from(themedCtx).inflate(R.layout.layout_floating_bubble, null)
            val (sw, sh) = screenDimensions()
            val startX = if (::cardParams.isInitialized) {
                cardParams.x.coerceIn(dpToPx(4), (sw - dpToPx(60)).coerceAtLeast(dpToPx(4)))
            } else {
                (sw - dpToPx(68)).coerceAtLeast(dpToPx(8))
            }
            val startY = if (::cardParams.isInitialized) {
                cardParams.y.coerceIn(dpToPx(32), (sh - dpToPx(80)).coerceAtLeast(dpToPx(32)))
            } else {
                dpToPx(120)
            }
            bubbleParams = createBaseLayoutParams(startX, startY)
            tvBubbleStatus = view.findViewById(R.id.tvBubbleStatus)
            setupBubbleTouch(view)
            try {
                windowManager.addView(view, bubbleParams)
                bubbleView = view
            } catch (_: Throwable) {
                bubbleView = null
            }
        }
        uiHandler.removeCallbacks(vuTickRunnable)
        uiHandler.post(vuTickRunnable)
    }

    private fun removeCardView() {
        cardView?.let { v ->
            try {
                windowManager.removeViewImmediate(v)
            } catch (_: Throwable) {
            }
        }
        cardView = null
    }

    private fun removeBubbleView() {
        bubbleView?.let { v ->
            try {
                windowManager.removeViewImmediate(v)
            } catch (_: Throwable) {
            }
        }
        bubbleView = null
    }

    private fun removeAllOverlayViews() {
        removeCardView()
        removeBubbleView()
    }

    private fun bindCardViews(root: View) {
        tvFloatVuStatus = root.findViewById(R.id.tvFloatVuStatus)
        tabFloatFx = root.findViewById(R.id.tabFloatFx)
        tabFloatMix = root.findViewById(R.id.tabFloatMix)
        tabFloatVerb = root.findViewById(R.id.tabFloatVerb)
        panelFloatFx = root.findViewById(R.id.panelFloatFx)
        panelFloatMix = root.findViewById(R.id.panelFloatMix)
        panelFloatVerb = root.findViewById(R.id.panelFloatVerb)

        btnFloatKey = root.findViewById(R.id.btnFloatKey)
        seekFloatFxMix = root.findViewById(R.id.seekFloatFxMix)
        tvFloatFxMix = root.findViewById(R.id.tvFloatFxMix)
        padFloatAutoTune = root.findViewById(R.id.padFloatAutoTune)
        padFloatHarmony = root.findViewById(R.id.padFloatHarmony)
        padFloatDoubler = root.findViewById(R.id.padFloatDoubler)
        padFloatOctave = root.findViewById(R.id.padFloatOctave)
        padFloatMegaphone = root.findViewById(R.id.padFloatMegaphone)
        padFloatNatural = root.findViewById(R.id.padFloatNatural)

        seekFloatC1 = root.findViewById(R.id.seekFloatC1)
        btnFloatC1Mute = root.findViewById(R.id.btnFloatC1Mute)
        seekFloatC2 = root.findViewById(R.id.seekFloatC2)
        tvFloatC2Val = root.findViewById(R.id.tvFloatC2Val)
        seekFloatC3 = root.findViewById(R.id.seekFloatC3)
        tvFloatC3Val = root.findViewById(R.id.tvFloatC3Val)
        seekFloatMaster = root.findViewById(R.id.seekFloatMaster)
        tvFloatMasterVal = root.findViewById(R.id.tvFloatMasterVal)

        seekFloatVerbSend = root.findViewById(R.id.seekFloatVerbSend)
        tvFloatVerbVal = root.findViewById(R.id.tvFloatVerbVal)
        seekFloatVerbWidth = root.findViewById(R.id.seekFloatVerbWidth)
        tvFloatVerbWidthVal = root.findViewById(R.id.tvFloatVerbWidthVal)
        seekFloatEchoSend = root.findViewById(R.id.seekFloatEchoSend)
        tvFloatEchoVal = root.findViewById(R.id.tvFloatEchoVal)
        seekFloatDucking = root.findViewById(R.id.seekFloatDucking)
        tvFloatDuckVal = root.findViewById(R.id.tvFloatDuckVal)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupCardInteractions(root: View) {
        val dragHandle = root.findViewById<View>(R.id.floatingDragHandle)
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false

        dragHandle.setOnTouchListener { _, event ->
            val (sw, sh) = screenDimensions()
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = cardParams.x
                    startY = cardParams.y
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
                        dragging = true
                    }
                    if (dragging && cardView != null) {
                        val maxX = (sw - root.width.coerceAtLeast(dpToPx(240))).coerceAtLeast(0)
                        val maxY = (sh - root.height.coerceAtLeast(dpToPx(120))).coerceAtLeast(0)
                        cardParams.x = (startX + dx.roundToInt()).coerceIn(0, maxX)
                        cardParams.y = (startY + dy.roundToInt()).coerceIn(0, maxY)
                        try {
                            windowManager.updateViewLayout(root, cardParams)
                        } catch (_: Throwable) {
                        }
                    }
                    true
                }
                else -> false
            }
        }

        root.findViewById<View>(R.id.btnFloatHide).setOnClickListener {
            showBubbleOnly()
        }
        root.findViewById<View>(R.id.btnFloatExpandApp).setOnClickListener {
            showBubbleOnly()
            val openIntent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            startActivity(openIntent)
        }
        root.findViewById<View>(R.id.btnFloatClose).setOnClickListener {
            stopOverlayAndService()
        }

        tabFloatFx.setOnClickListener { selectTab(0) }
        tabFloatMix.setOnClickListener { selectTab(1) }
        tabFloatVerb.setOnClickListener { selectTab(2) }

        // Tab 1: TC-Helicon Vocal FX Pads
        padFloatAutoTune.setOnClickListener {
            val s = PresetManager.sharedState
            s.fxAutoTune = !s.fxAutoTune
            pushVocalFxToNative()
        }
        padFloatHarmony.setOnClickListener {
            val s = PresetManager.sharedState
            s.fxSuperHarmony = !s.fxSuperHarmony
            pushVocalFxToNative()
        }
        padFloatDoubler.setOnClickListener {
            val s = PresetManager.sharedState
            s.fxDoubler = !s.fxDoubler
            pushVocalFxToNative()
        }
        padFloatOctave.setOnClickListener {
            val s = PresetManager.sharedState
            s.fxDeepOctave = !s.fxDeepOctave
            pushVocalFxToNative()
        }
        padFloatMegaphone.setOnClickListener {
            val s = PresetManager.sharedState
            s.fxMegaphone = !s.fxMegaphone
            pushVocalFxToNative()
        }
        padFloatNatural.setOnClickListener {
            val s = PresetManager.sharedState
            s.fxAutoTune = false
            s.fxSuperHarmony = false
            s.fxDoubler = false
            s.fxDeepOctave = false
            s.fxMegaphone = false
            pushVocalFxToNative()
        }

        btnFloatKey.setOnClickListener {
            val s = PresetManager.sharedState
            s.fxKeyRoot = (s.fxKeyRoot + 1) % PresetManager.keyNames.size
            if (s.fxKeyRoot == 0) {
                s.fxScaleMode = (s.fxScaleMode + 1) % PresetManager.scaleNames.size
            }
            AudioEngineBridge.nativeSetVocalFxScale(s.fxKeyRoot, s.fxScaleMode, s.fxMix)
            syncUiFromSharedState()
            PresetManager.notifyStateChanged()
        }
        btnFloatKey.setOnLongClickListener {
            val s = PresetManager.sharedState
            s.fxScaleMode = (s.fxScaleMode + 1) % PresetManager.scaleNames.size
            AudioEngineBridge.nativeSetVocalFxScale(s.fxKeyRoot, s.fxScaleMode, s.fxMix)
            syncUiFromSharedState()
            PresetManager.notifyStateChanged()
            true
        }

        seekFloatFxMix.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || isSyncingUi) return
                val s = PresetManager.sharedState
                s.fxMix = progress / 100f
                tvFloatFxMix.text = "$progress%"
                AudioEngineBridge.nativeSetVocalFxScale(s.fxKeyRoot, s.fxScaleMode, s.fxMix)
                PresetManager.notifyStateChanged()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        // Tab 2: Compact Mixer
        seekFloatC1.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || isSyncingUi) return
                val db = progress - 36f
                PresetManager.sharedState.channels[0].faderDb = db
                AudioEngineBridge.nativeSetChannelFaderDb(0, db)
                PresetManager.notifyStateChanged()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        btnFloatC1Mute.setOnClickListener {
            val c1 = PresetManager.sharedState.channels[0]
            c1.muted = !c1.muted
            AudioEngineBridge.nativeSetChannelMute(0, c1.muted)
            syncUiFromSharedState()
            PresetManager.notifyStateChanged()
        }

        seekFloatC2.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || isSyncingUi) return
                val db = progress - 36f
                PresetManager.sharedState.channels[1].faderDb = db
                tvFloatC2Val.text = formatShortDb(db)
                AudioEngineBridge.nativeSetChannelFaderDb(1, db)
                PresetManager.notifyStateChanged()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekFloatC3.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || isSyncingUi) return
                val db = progress - 36f
                PresetManager.sharedState.channels[2].faderDb = db
                tvFloatC3Val.text = formatShortDb(db)
                AudioEngineBridge.nativeSetChannelFaderDb(2, db)
                PresetManager.notifyStateChanged()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekFloatMaster.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || isSyncingUi) return
                val db = progress - 36f
                PresetManager.sharedState.masterFaderDb = db
                tvFloatMasterVal.text = formatShortDb(db)
                AudioEngineBridge.nativeSetMasterFaderDb(db)
                PresetManager.notifyStateChanged()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        // Tab 3: Reverb & Echo
        seekFloatVerbSend.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || isSyncingUi) return
                val c1 = PresetManager.sharedState.channels[0]
                c1.reverbSend = progress / 100f
                tvFloatVerbVal.text = "$progress%"
                AudioEngineBridge.nativeSetChannelAuxSend(0, c1.reverbSend, c1.delaySend)
                PresetManager.notifyStateChanged()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekFloatVerbWidth.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || isSyncingUi) return
                val s = PresetManager.sharedState
                s.reverbStereoWidth = progress / 100f
                tvFloatVerbWidthVal.text = "$progress%"
                AudioEngineBridge.nativeSetReverbParams(
                    s.reverbRoomSize,
                    s.reverbDamping,
                    s.reverbPreDelayMs,
                    s.reverbStereoWidth
                )
                PresetManager.notifyStateChanged()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekFloatEchoSend.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || isSyncingUi) return
                val c1 = PresetManager.sharedState.channels[0]
                c1.delaySend = progress / 100f
                tvFloatEchoVal.text = "$progress%"
                AudioEngineBridge.nativeSetChannelAuxSend(0, c1.reverbSend, c1.delaySend)
                PresetManager.notifyStateChanged()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekFloatDucking.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || isSyncingUi) return
                val s = PresetManager.sharedState
                s.delayDucking = progress / 100f
                tvFloatDuckVal.text = "$progress%"
                AudioEngineBridge.nativeSetDelayParams(
                    s.delayTimeMs,
                    s.delayFeedback,
                    s.delayDucking
                )
                PresetManager.notifyStateChanged()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupBubbleTouch(root: View) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragged = false

        root.setOnTouchListener { _, event ->
            val (sw, sh) = screenDimensions()
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = bubbleParams.x
                    startY = bubbleParams.y
                    dragged = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragged && (abs(dx) > slop || abs(dy) > slop)) {
                        dragged = true
                    }
                    if (dragged && bubbleView != null) {
                        val maxX = (sw - dpToPx(56)).coerceAtLeast(0)
                        val maxY = (sh - dpToPx(56)).coerceAtLeast(0)
                        bubbleParams.x = (startX + dx.roundToInt()).coerceIn(0, maxX)
                        bubbleParams.y = (startY + dy.roundToInt()).coerceIn(0, maxY)
                        try {
                            windowManager.updateViewLayout(root, bubbleParams)
                        } catch (_: Throwable) {
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragged) {
                        showCardOnly()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun pushVocalFxToNative() {
        val s = PresetManager.sharedState
        AudioEngineBridge.nativeSetVocalFxFlags(
            s.fxAutoTune,
            s.fxSuperHarmony,
            s.fxDoubler,
            s.fxDeepOctave,
            s.fxMegaphone
        )
        syncUiFromSharedState()
        PresetManager.notifyStateChanged()
    }

    private fun selectTab(tabIdx: Int) {
        activeTab = tabIdx
        panelFloatFx.visibility = if (tabIdx == 0) View.VISIBLE else View.GONE
        panelFloatMix.visibility = if (tabIdx == 1) View.VISIBLE else View.GONE
        panelFloatVerb.visibility = if (tabIdx == 2) View.VISIBLE else View.GONE

        tabFloatFx.isSelected = (tabIdx == 0)
        tabFloatMix.isSelected = (tabIdx == 1)
        tabFloatVerb.isSelected = (tabIdx == 2)

        tabFloatFx.setTextColor(if (tabIdx == 0) 0xFF4DD0E1.toInt() else 0xFF9AA4B2.toInt())
        tabFloatMix.setTextColor(if (tabIdx == 1) 0xFF81C784.toInt() else 0xFF9AA4B2.toInt())
        tabFloatVerb.setTextColor(if (tabIdx == 2) 0xFFFFB74D.toInt() else 0xFF9AA4B2.toInt())
    }

    private fun syncUiFromSharedState() {
        if (cardView == null) return
        isSyncingUi = true
        val s = PresetManager.sharedState

        val keyLabel = PresetManager.keyNames.getOrElse(s.fxKeyRoot) { "C" }
        val scaleLabel = PresetManager.scaleNames.getOrElse(s.fxScaleMode) { "MAJ" }
        btnFloatKey.text = "KEY: $keyLabel $scaleLabel"

        val mixPct = (s.fxMix * 100f).roundToInt().coerceIn(0, 100)
        seekFloatFxMix.progress = mixPct
        tvFloatFxMix.text = "$mixPct%"

        val anyFx = s.fxAutoTune || s.fxSuperHarmony || s.fxDoubler || s.fxDeepOctave || s.fxMegaphone
        updatePadVisual(padFloatAutoTune, s.fxAutoTune, 0xFF4DD0E1.toInt())
        updatePadVisual(padFloatHarmony, s.fxSuperHarmony, 0xFF4DD0E1.toInt())
        updatePadVisual(padFloatDoubler, s.fxDoubler, 0xFF81C784.toInt())
        updatePadVisual(padFloatOctave, s.fxDeepOctave, 0xFFFFB74D.toInt())
        updatePadVisual(padFloatMegaphone, s.fxMegaphone, 0xFFFFB74D.toInt())
        updatePadVisual(padFloatNatural, !anyFx, 0xFF81C784.toInt())

        val c1 = s.channels[0]
        val c2 = s.channels[1]
        val c3 = s.channels[2]
        seekFloatC1.progress = (c1.faderDb + 36f).roundToInt().coerceIn(0, 42)
        btnFloatC1Mute.isSelected = c1.muted
        seekFloatC2.progress = (c2.faderDb + 36f).roundToInt().coerceIn(0, 42)
        tvFloatC2Val.text = formatShortDb(c2.faderDb)
        seekFloatC3.progress = (c3.faderDb + 36f).roundToInt().coerceIn(0, 42)
        tvFloatC3Val.text = formatShortDb(c3.faderDb)
        seekFloatMaster.progress = (s.masterFaderDb + 36f).roundToInt().coerceIn(0, 42)
        tvFloatMasterVal.text = formatShortDb(s.masterFaderDb)

        val verbPct = (c1.reverbSend * 100f).roundToInt().coerceIn(0, 100)
        seekFloatVerbSend.progress = verbPct
        tvFloatVerbVal.text = "$verbPct%"

        val widthPct = (s.reverbStereoWidth * 100f).roundToInt().coerceIn(0, 200)
        seekFloatVerbWidth.progress = widthPct
        tvFloatVerbWidthVal.text = "$widthPct%"

        val echoPct = (c1.delaySend * 100f).roundToInt().coerceIn(0, 100)
        seekFloatEchoSend.progress = echoPct
        tvFloatEchoVal.text = "$echoPct%"

        val duckPct = (s.delayDucking * 100f).roundToInt().coerceIn(0, 85)
        seekFloatDucking.progress = duckPct
        tvFloatDuckVal.text = "$duckPct%"

        isSyncingUi = false
    }

    private fun updatePadVisual(view: TextView, active: Boolean, activeColor: Int) {
        view.isSelected = active
        view.setTextColor(if (active) activeColor else 0xFF9AA4B2.toInt())
    }

    private fun formatShortDb(db: Float): String {
        return if (db <= -35.8f) "-∞" else String.format(Locale.US, "%+.0fdB", db)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_float_text)
                setShowBadge(false)
            }
            val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            mgr.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val toggleIntent = Intent(this, FloatingMixerService::class.java).apply {
            action = ACTION_TOGGLE_VISIBILITY
        }
        val togglePending = PendingIntent.getService(
            this,
            101,
            toggleIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            102,
            openAppIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = Intent(this, FloatingMixerService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            103,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notif_float_title))
            .setContentText(getString(R.string.notif_float_text))
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(togglePending)
            .addAction(0, "Show/Hide", togglePending)
            .addAction(0, "Full App", openPending)
            .addAction(0, "Tutup", stopPending)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "rsplive_floating_mixer"
        private const val NOTIFICATION_ID = 4208

        const val ACTION_STOP = "com.rsp.live.action.FLOAT_STOP"
        const val ACTION_HIDE_BUBBLE = "com.rsp.live.action.FLOAT_HIDE_BUBBLE"
        const val ACTION_SHOW_CARD = "com.rsp.live.action.FLOAT_SHOW_CARD"
        const val ACTION_TOGGLE_VISIBILITY = "com.rsp.live.action.FLOAT_TOGGLE"

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context) {
            val intent = Intent(context, FloatingMixerService::class.java).apply {
                action = ACTION_SHOW_CARD
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, FloatingMixerService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
