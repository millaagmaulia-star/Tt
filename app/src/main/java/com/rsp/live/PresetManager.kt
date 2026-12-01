package com.rsp.live

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ChannelState(
    val index: Int,
    val name: String,
    var gainDb: Float = 0f,
    var faderDb: Float = 0f,
    var pan: Float = 0f,
    var hpfEnabled: Boolean = false,
    var phaseInverted: Boolean = false,
    var muted: Boolean = false,
    var solo: Boolean = false,
    var insertDenoise: Boolean = false,
    var insertEq: Boolean = false,
    var insertComp: Boolean = false,
    var insertPresence: Boolean = false,
    var reverbSend: Float = 0f,
    var delaySend: Float = 0f,
    var denoiseThreshDb: Float = -44f,
    var eqLowDb: Float = 1.5f,
    var eqMidDb: Float = -1.0f,
    var eqHighDb: Float = 2.5f,
    var compThreshDb: Float = -18f,
    var compRatio: Float = 3.5f,
    var compMakeupDb: Float = 3.0f,
    var presenceBoostDb: Float = 4.0f
)

data class MixerProjectState(
    var presetName: String = PresetManager.PRESET_KARAOKE_CLEAR,
    var masterFaderDb: Float = 0f,
    var softLimiterEnabled: Boolean = true,
    var auxReverbReturn: Float = 0.85f,
    var auxDelayReturn: Float = 0.65f,
    var reverbRoomSize: Float = 0.72f,
    var reverbDamping: Float = 0.38f,
    var reverbPreDelayMs: Float = 24.0f,
    var reverbStereoWidth: Float = 1.65f,
    var delayTimeMs: Float = 310f,
    var delayFeedback: Float = 0.34f,
    var delayDucking: Float = 0.55f,
    var fxAutoTune: Boolean = false,
    var fxSuperHarmony: Boolean = false,
    var fxDoubler: Boolean = false,
    var fxDeepOctave: Boolean = false,
    var fxMegaphone: Boolean = false,
    var fxKeyRoot: Int = 0,
    var fxScaleMode: Int = 0,
    var fxMix: Float = 0.72f,
    val channels: MutableList<ChannelState> = mutableListOf(
        ChannelState(
            index = 0,
            name = "C1 MIC VOKAL OTG",
            gainDb = 4f,
            faderDb = 0f,
            pan = 0f,
            hpfEnabled = true,
            insertDenoise = true,
            insertEq = true,
            insertComp = true,
            insertPresence = true,
            reverbSend = 0.38f,
            delaySend = 0.18f
        ),
        ChannelState(
            index = 1,
            name = "C2 MIC TAMU/INSTR",
            gainDb = 2f,
            faderDb = -2f,
            pan = 0f,
            hpfEnabled = true,
            insertDenoise = true,
            insertEq = true,
            insertComp = false,
            insertPresence = false,
            reverbSend = 0.22f,
            delaySend = 0.08f
        ),
        ChannelState(
            index = 2,
            name = "C3 BGM APP",
            gainDb = 0f,
            faderDb = -4f,
            pan = 0f,
            hpfEnabled = false,
            insertDenoise = false,
            insertEq = false,
            insertComp = false,
            insertPresence = false,
            reverbSend = 0.0f,
            delaySend = 0.0f
        ),
        ChannelState(
            index = 3,
            name = "C4 LINE-IN",
            gainDb = 0f,
            faderDb = -6f,
            pan = 0f,
            hpfEnabled = false,
            insertDenoise = false,
            insertEq = false,
            insertComp = false,
            insertPresence = false,
            reverbSend = 0.05f,
            delaySend = 0.0f
        )
    )
)

/**
 * Manages studio DSP presets ("Karaoke Clear", "Warm Studio", "Live Pop"),
 * stereo reverb spatial parameters (Center Mic + Wide L/R Reverb), and JSON project persistence.
 */
object PresetManager {

    const val PRESET_KARAOKE_CLEAR = "Karaoke Clear"
    const val PRESET_WARM_STUDIO = "Warm Studio"
    const val PRESET_LIVE_POP = "Live Pop"

    val presetList = listOf(
        PRESET_KARAOKE_CLEAR,
        PRESET_WARM_STUDIO,
        PRESET_LIVE_POP
    )

    val keyNames = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
    val scaleNames = listOf("MAJ", "MIN", "CHROM")

    @Volatile
    var sharedState: MixerProjectState = MixerProjectState()
    var hasHeadsetOrDac: Boolean = false
    var speakerMonitorOverride: Boolean = false
    var aecInputEnabled: Boolean = false
    var engineStarted: Boolean = false
    var isMainActivityAlive: Boolean = false
    var internalCapturer: InternalAudioCapturer? = null
    var lockedInputDeviceId: Int = -1
    var lockedOutputDeviceId: Int = -1

    private val stateListeners = mutableListOf<() -> Unit>()

    fun addStateListener(listener: () -> Unit) {
        if (!stateListeners.contains(listener)) {
            stateListeners.add(listener)
        }
    }

    fun removeStateListener(listener: () -> Unit) {
        stateListeners.remove(listener)
    }

    fun notifyStateChanged() {
        stateListeners.toList().forEach { it.invoke() }
    }

    fun applyPreset(presetName: String, state: MixerProjectState) {
        state.presetName = presetName
        val c1 = state.channels[0]
        val c2 = state.channels[1]
        val c3 = state.channels[2]
        val c4 = state.channels[3]

        when (presetName) {
            PRESET_KARAOKE_CLEAR -> {
                c1.apply {
                    gainDb = 4.5f
                    faderDb = 0.5f
                    pan = 0f
                    hpfEnabled = true
                    insertDenoise = true
                    insertEq = true
                    insertComp = true
                    insertPresence = true
                    denoiseThreshDb = -44f
                    eqLowDb = 1.0f
                    eqMidDb = -1.5f
                    eqHighDb = 3.2f
                    compThreshDb = -18f
                    compRatio = 3.5f
                    compMakeupDb = 3.0f
                    presenceBoostDb = 4.5f
                    reverbSend = 0.40f
                    delaySend = 0.18f
                }
                c2.apply {
                    gainDb = 2.0f
                    faderDb = -2.5f
                    pan = 0f
                    hpfEnabled = true
                    insertDenoise = true
                    insertEq = true
                    insertComp = true
                    insertPresence = false
                    reverbSend = 0.24f
                    delaySend = 0.10f
                }
                c3.apply {
                    faderDb = -4.0f
                    insertEq = false
                    reverbSend = 0.0f
                    delaySend = 0.0f
                }
                state.auxReverbReturn = 0.88f
                state.auxDelayReturn = 0.60f
                state.reverbRoomSize = 0.72f
                state.reverbDamping = 0.36f
                state.reverbPreDelayMs = 24f
                state.reverbStereoWidth = 1.65f
                state.delayTimeMs = 310f
                state.delayFeedback = 0.34f
                state.delayDucking = 0.58f
                state.softLimiterEnabled = true
            }

            PRESET_WARM_STUDIO -> {
                c1.apply {
                    gainDb = 3.5f
                    faderDb = 0.0f
                    pan = 0f
                    hpfEnabled = true
                    insertDenoise = true
                    insertEq = true
                    insertComp = true
                    insertPresence = true
                    denoiseThreshDb = -48f
                    eqLowDb = 3.2f
                    eqMidDb = 0.5f
                    eqHighDb = 1.5f
                    compThreshDb = -20f
                    compRatio = 3.0f
                    compMakeupDb = 2.5f
                    presenceBoostDb = 2.2f
                    reverbSend = 0.48f
                    delaySend = 0.12f
                }
                c2.apply {
                    gainDb = 1.5f
                    faderDb = -3.0f
                    pan = 0f
                    hpfEnabled = true
                    insertDenoise = true
                    insertEq = true
                    insertComp = false
                    insertPresence = false
                    reverbSend = 0.28f
                    delaySend = 0.06f
                }
                c3.apply {
                    faderDb = -5.0f
                    insertEq = true
                    eqLowDb = 1.5f
                    eqMidDb = -0.5f
                    eqHighDb = 0.5f
                }
                state.auxReverbReturn = 0.96f
                state.auxDelayReturn = 0.45f
                state.reverbRoomSize = 0.80f
                state.reverbDamping = 0.52f
                state.reverbPreDelayMs = 28f
                state.reverbStereoWidth = 1.75f
                state.delayTimeMs = 340f
                state.delayFeedback = 0.28f
                state.delayDucking = 0.65f
                state.softLimiterEnabled = true
            }

            PRESET_LIVE_POP -> {
                c1.apply {
                    gainDb = 6.0f
                    faderDb = 1.5f
                    pan = 0f
                    hpfEnabled = true
                    insertDenoise = true
                    insertEq = true
                    insertComp = true
                    insertPresence = true
                    denoiseThreshDb = -40f
                    eqLowDb = 0.5f
                    eqMidDb = -2.0f
                    eqHighDb = 4.2f
                    compThreshDb = -16f
                    compRatio = 4.5f
                    compMakeupDb = 4.5f
                    presenceBoostDb = 5.5f
                    reverbSend = 0.34f
                    delaySend = 0.26f
                }
                c2.apply {
                    gainDb = 3.0f
                    faderDb = -1.5f
                    pan = 0f
                    hpfEnabled = true
                    insertDenoise = true
                    insertEq = true
                    insertComp = true
                    insertPresence = true
                    reverbSend = 0.24f
                    delaySend = 0.16f
                }
                c3.apply {
                    faderDb = -2.5f
                    insertEq = true
                    eqLowDb = 2.0f
                    eqMidDb = -1.5f
                    eqHighDb = 2.0f
                }
                c4.faderDb = -4.0f
                state.auxReverbReturn = 0.82f
                state.auxDelayReturn = 0.78f
                state.reverbRoomSize = 0.65f
                state.reverbDamping = 0.28f
                state.reverbPreDelayMs = 18f
                state.reverbStereoWidth = 1.55f
                state.delayTimeMs = 275f
                state.delayFeedback = 0.38f
                state.delayDucking = 0.50f
                state.softLimiterEnabled = true
            }
        }

        syncStateToNative(state)
    }

    fun syncStateToNative(state: MixerProjectState) {
        for (ch in state.channels) {
            val idx = ch.index
            AudioEngineBridge.nativeSetChannelGainDb(idx, ch.gainDb)
            AudioEngineBridge.nativeSetChannelFaderDb(idx, ch.faderDb)
            AudioEngineBridge.nativeSetChannelPan(idx, ch.pan)
            AudioEngineBridge.nativeSetChannelHpf(idx, ch.hpfEnabled)
            AudioEngineBridge.nativeSetChannelPhaseInvert(idx, ch.phaseInverted)
            AudioEngineBridge.nativeSetChannelMute(idx, ch.muted)
            AudioEngineBridge.nativeSetChannelSolo(idx, ch.solo)
            AudioEngineBridge.nativeSetChannelInsert(idx, AudioEngineBridge.SLOT_DENOISE, ch.insertDenoise)
            AudioEngineBridge.nativeSetChannelInsert(idx, AudioEngineBridge.SLOT_EQ, ch.insertEq)
            AudioEngineBridge.nativeSetChannelInsert(idx, AudioEngineBridge.SLOT_COMP, ch.insertComp)
            AudioEngineBridge.nativeSetChannelInsert(idx, AudioEngineBridge.SLOT_PRESENCE, ch.insertPresence)
            AudioEngineBridge.nativeSetChannelAuxSend(idx, ch.reverbSend, ch.delaySend)
            AudioEngineBridge.nativeTuneChannelEffects(
                idx,
                ch.denoiseThreshDb,
                ch.eqLowDb,
                ch.eqMidDb,
                ch.eqHighDb,
                ch.compThreshDb,
                ch.compRatio,
                ch.compMakeupDb,
                ch.presenceBoostDb
            )
        }
        AudioEngineBridge.nativeSetMasterFaderDb(state.masterFaderDb)
        AudioEngineBridge.nativeSetSoftLimiter(state.softLimiterEnabled)
        AudioEngineBridge.nativeSetAuxReturns(state.auxReverbReturn, state.auxDelayReturn)
        AudioEngineBridge.nativeSetReverbParams(
            state.reverbRoomSize,
            state.reverbDamping,
            state.reverbPreDelayMs,
            state.reverbStereoWidth
        )
        AudioEngineBridge.nativeSetDelayParams(
            state.delayTimeMs,
            state.delayFeedback,
            state.delayDucking
        )
        AudioEngineBridge.nativeSetVocalFxFlags(
            state.fxAutoTune,
            state.fxSuperHarmony,
            state.fxDoubler,
            state.fxDeepOctave,
            state.fxMegaphone
        )
        AudioEngineBridge.nativeSetVocalFxScale(
            state.fxKeyRoot,
            state.fxScaleMode,
            state.fxMix
        )
    }

    fun toJson(state: MixerProjectState): JSONObject {
        val root = JSONObject()
        root.put("app", "rsp/live")
        root.put("version", 3)
        root.put("savedAt", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date()))
        root.put("presetName", state.presetName)
        root.put("masterFaderDb", state.masterFaderDb.toDouble())
        root.put("softLimiterEnabled", state.softLimiterEnabled)
        root.put("auxReverbReturn", state.auxReverbReturn.toDouble())
        root.put("auxDelayReturn", state.auxDelayReturn.toDouble())
        root.put("reverbRoomSize", state.reverbRoomSize.toDouble())
        root.put("reverbDamping", state.reverbDamping.toDouble())
        root.put("reverbPreDelayMs", state.reverbPreDelayMs.toDouble())
        root.put("reverbStereoWidth", state.reverbStereoWidth.toDouble())
        root.put("delayTimeMs", state.delayTimeMs.toDouble())
        root.put("delayFeedback", state.delayFeedback.toDouble())
        root.put("delayDucking", state.delayDucking.toDouble())
        root.put("fxAutoTune", state.fxAutoTune)
        root.put("fxSuperHarmony", state.fxSuperHarmony)
        root.put("fxDoubler", state.fxDoubler)
        root.put("fxDeepOctave", state.fxDeepOctave)
        root.put("fxMegaphone", state.fxMegaphone)
        root.put("fxKeyRoot", state.fxKeyRoot)
        root.put("fxScaleMode", state.fxScaleMode)
        root.put("fxMix", state.fxMix.toDouble())

        val arr = JSONArray()
        for (ch in state.channels) {
            arr.put(JSONObject().apply {
                put("index", ch.index)
                put("name", ch.name)
                put("gainDb", ch.gainDb.toDouble())
                put("faderDb", ch.faderDb.toDouble())
                put("pan", ch.pan.toDouble())
                put("hpfEnabled", ch.hpfEnabled)
                put("phaseInverted", ch.phaseInverted)
                put("muted", ch.muted)
                put("solo", ch.solo)
                put("insertDenoise", ch.insertDenoise)
                put("insertEq", ch.insertEq)
                put("insertComp", ch.insertComp)
                put("insertPresence", ch.insertPresence)
                put("reverbSend", ch.reverbSend.toDouble())
                put("delaySend", ch.delaySend.toDouble())
                put("denoiseThreshDb", ch.denoiseThreshDb.toDouble())
                put("eqLowDb", ch.eqLowDb.toDouble())
                put("eqMidDb", ch.eqMidDb.toDouble())
                put("eqHighDb", ch.eqHighDb.toDouble())
                put("compThreshDb", ch.compThreshDb.toDouble())
                put("compRatio", ch.compRatio.toDouble())
                put("compMakeupDb", ch.compMakeupDb.toDouble())
                put("presenceBoostDb", ch.presenceBoostDb.toDouble())
            })
        }
        root.put("channels", arr)
        return root
    }

    fun saveProjectInternal(context: Context, state: MixerProjectState): File {
        val dir = File(context.filesDir, "projects").apply { mkdirs() }
        val jsonText = toJson(state).toString(2)
        val latest = File(dir, "latest_project.json")
        latest.writeText(jsonText)

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val snapshot = File(dir, "rsp_live_$stamp.json")
        snapshot.writeText(jsonText)
        return snapshot
    }

    fun exportProjectToUri(context: Context, uri: Uri, state: MixerProjectState): Boolean {
        return try {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(toJson(state).toString(2).toByteArray(Charsets.UTF_8))
                out.flush()
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun loadLatestProject(context: Context): MixerProjectState? {
        val latest = File(context.filesDir, "projects/latest_project.json")
        if (!latest.exists()) return null
        return try {
            val obj = JSONObject(latest.readText())
            val state = MixerProjectState(
                presetName = obj.optString("presetName", PRESET_KARAOKE_CLEAR),
                masterFaderDb = obj.optDouble("masterFaderDb", 0.0).toFloat(),
                softLimiterEnabled = obj.optBoolean("softLimiterEnabled", true),
                auxReverbReturn = obj.optDouble("auxReverbReturn", 0.85).toFloat(),
                auxDelayReturn = obj.optDouble("auxDelayReturn", 0.65).toFloat(),
                reverbRoomSize = obj.optDouble("reverbRoomSize", 0.72).toFloat(),
                reverbDamping = obj.optDouble("reverbDamping", 0.38).toFloat(),
                reverbPreDelayMs = obj.optDouble("reverbPreDelayMs", 24.0).toFloat(),
                reverbStereoWidth = obj.optDouble("reverbStereoWidth", 1.65).toFloat(),
                delayTimeMs = obj.optDouble("delayTimeMs", 310.0).toFloat(),
                delayFeedback = obj.optDouble("delayFeedback", 0.34).toFloat(),
                delayDucking = obj.optDouble("delayDucking", 0.55).toFloat(),
                fxAutoTune = obj.optBoolean("fxAutoTune", false),
                fxSuperHarmony = obj.optBoolean("fxSuperHarmony", false),
                fxDoubler = obj.optBoolean("fxDoubler", false),
                fxDeepOctave = obj.optBoolean("fxDeepOctave", false),
                fxMegaphone = obj.optBoolean("fxMegaphone", false),
                fxKeyRoot = obj.optInt("fxKeyRoot", 0),
                fxScaleMode = obj.optInt("fxScaleMode", 0),
                fxMix = obj.optDouble("fxMix", 0.72).toFloat()
            )
            val arr = obj.optJSONArray("channels")
            if (arr != null && arr.length() == 4) {
                for (i in 0 until 4) {
                    val c = arr.getJSONObject(i)
                    state.channels[i] = ChannelState(
                        index = i,
                        name = c.optString("name", state.channels[i].name),
                        gainDb = c.optDouble("gainDb", 0.0).toFloat(),
                        faderDb = c.optDouble("faderDb", 0.0).toFloat(),
                        pan = c.optDouble("pan", 0.0).toFloat(),
                        hpfEnabled = c.optBoolean("hpfEnabled", false),
                        phaseInverted = c.optBoolean("phaseInverted", false),
                        muted = c.optBoolean("muted", false),
                        solo = c.optBoolean("solo", false),
                        insertDenoise = c.optBoolean("insertDenoise", false),
                        insertEq = c.optBoolean("insertEq", false),
                        insertComp = c.optBoolean("insertComp", false),
                        insertPresence = c.optBoolean("insertPresence", false),
                        reverbSend = c.optDouble("reverbSend", 0.0).toFloat(),
                        delaySend = c.optDouble("delaySend", 0.0).toFloat(),
                        denoiseThreshDb = c.optDouble("denoiseThreshDb", -44.0).toFloat(),
                        eqLowDb = c.optDouble("eqLowDb", 1.5).toFloat(),
                        eqMidDb = c.optDouble("eqMidDb", -1.0).toFloat(),
                        eqHighDb = c.optDouble("eqHighDb", 2.5).toFloat(),
                        compThreshDb = c.optDouble("compThreshDb", -18.0).toFloat(),
                        compRatio = c.optDouble("compRatio", 3.5).toFloat(),
                        compMakeupDb = c.optDouble("compMakeupDb", 3.0).toFloat(),
                        presenceBoostDb = c.optDouble("presenceBoostDb", 4.0).toFloat()
                    )
                }
            }
            state
        } catch (_: Throwable) {
            null
        }
    }
}
