package com.rsp.live

/**
 * JNI Bridge to the C++ Google Oboe Ultra-Low Latency DSP Engine (librsplive.so).
 */
object AudioEngineBridge {

    init {
        System.loadLibrary("rsplive")
    }

    const val CH_MIC_VOKAL = 0
    const val CH_MIC_TAMU = 1
    const val CH_MUSIK_YT = 2
    const val CH_LINE_IN = 3

    const val SLOT_DENOISE = 0
    const val SLOT_EQ = 1
    const val SLOT_COMP = 2
    const val SLOT_PRESENCE = 3

    external fun nativeStart(inputDeviceId: Int, outputDeviceId: Int): Boolean
    external fun nativeStop()
    external fun nativeSetAudioDevices(inputDeviceId: Int, outputDeviceId: Int)

    external fun nativePushYoutubeAudio(stereoBuffer: FloatArray, numFrames: Int)

    external fun nativeSetHeadsetConnected(connected: Boolean)
    external fun nativeSetSpeakerMonitorOverride(allow: Boolean)
    external fun nativeIsMicMonitoringActive(): Boolean
    external fun nativeIsFeedbackGuardTriggered(): Boolean

    external fun nativeSetChannelGainDb(channel: Int, gainDb: Float)
    external fun nativeSetChannelFaderDb(channel: Int, faderDb: Float)
    external fun nativeSetChannelPan(channel: Int, pan: Float)
    external fun nativeSetChannelHpf(channel: Int, enabled: Boolean)
    external fun nativeSetChannelPhaseInvert(channel: Int, inverted: Boolean)
    external fun nativeSetChannelMute(channel: Int, muted: Boolean)
    external fun nativeSetChannelSolo(channel: Int, solo: Boolean)
    external fun nativeSetChannelInsert(channel: Int, slot: Int, enabled: Boolean)
    external fun nativeSetChannelAuxSend(channel: Int, reverbSend: Float)
    external fun nativeTuneChannelEffects(
        channel: Int,
        denoiseThreshDb: Float,
        eqLowDb: Float,
        eqMidDb: Float,
        eqHighDb: Float,
        compThreshDb: Float,
        compRatio: Float,
        compMakeupDb: Float,
        presenceBoostDb: Float
    )

    external fun nativeSetMasterFaderDb(db: Float)
    external fun nativeSetSoftLimiter(enabled: Boolean)
    external fun nativeSetStudioGlue(enabled: Boolean)
    external fun nativeSetAuxReverbReturn(reverbReturn: Float)
    external fun nativeSetReverbParams(
        roomSize: Float,
        damping: Float,
        preDelayMs: Float,
        stereoWidth: Float
    )
    external fun nativeSetVocalFxFlags(
        autoTune: Boolean,
        superHarmony: Boolean,
        doubler: Boolean,
        deepOctave: Boolean,
        megaphone: Boolean
    )
    external fun nativeSetVocalFxAutoKey(autoKey: Boolean)
    external fun nativeSetVocalFxScale(
        keyRoot: Int,
        scaleMode: Int,
        fxMix: Float
    )
    external fun nativeGetDetectedKey(): Int
    external fun nativeSetAecInputPreset(enabled: Boolean)

    external fun nativeGetVuLevels(outArray: FloatArray)
    external fun nativeGetSampleRate(): Int
    external fun nativeGetLatencyMs(): Float
    external fun nativeIsExclusiveOutput(): Boolean
}
