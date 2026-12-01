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
    var insertEq: Boolean = true,
    var insertComp: Boolean = false,
    var insertPresence: Boolean = false,
    var reverbSend: Float = 0f,
    var denoiseThreshDb: Float = -44f,
    var eqLowDb: Float = 0.0f,
    var eqMidDb: Float = 0.0f,
    var eqHighDb: Float = 0.0f,
    var compThreshDb: Float = -18f,
    var compRatio: Float = 3.5f,
    var compMakeupDb: Float = 3.0f,
    var presenceBoostDb: Float = 4.0f
)

data class MixerProjectState(
    var presetName: String = PresetManager.PRESET_KARAOKE_CLEAR,
    var currentVideoId: String = "M7lc1UVf-VE",
    var masterFaderDb: Float = 0f,
    var softLimiterEnabled: Boolean = true,
    var studioGlueEnabled: Boolean = true,
    var auxReverbReturn: Float = 0.85f,
    var reverbRoomSize: Float = 0.72f,
    var reverbDamping: Float = 0.36f,
    var reverbPreDelayMs: Float = 25.0f,
    var reverbStereoWidth: Float = 1.60f,
    var fxAutoTune: Boolean = false,
    var fxSuperHarmony: Boolean = false,
    var fxDoubler: Boolean = false,
    var fxDeepOctave: Boolean = false,
    var fxMegaphone: Boolean = false,
    var fxAutoKey: Boolean = true,
    var fxKeyRoot: Int = 0,
    var fxScaleMode: Int = 0,
    var fxMix: Float = 0.72f,
    val channels: MutableList<ChannelState> = mutableListOf(
        ChannelState(
            index = 0,
            name = "C1 MIC VOKAL",
            gainDb = 4f,
            faderDb = 0f,
            pan = 0f,
            hpfEnabled = true,
            insertDenoise = true,
            insertEq = true,
            insertComp = true,
            insertPresence = true,
            reverbSend = 0.38f,
            eqLowDb = 1.0f,
            eqMidDb = -1.0f,
            eqHighDb = 2.5f
        ),
        ChannelState(
            index = 1,
            name = "C2 MIC TAMU",
            gainDb = 2f,
            faderDb = -2f,
            pan = 0f,
            hpfEnabled = true,
            insertDenoise = true,
            insertEq = true,
            insertComp = false,
            insertPresence = false,
            reverbSend = 0.22f,
            eqLowDb = 0.5f,
            eqMidDb = 0.0f,
            eqHighDb = 1.5f
        ),
        ChannelState(
            index = 2,
            name = "C3 BGM APP",
            gainDb = 0f,
            faderDb = -4f,
            pan = 0f,
            hpfEnabled = false,
            insertDenoise = false,
            insertEq = true,
            insertComp = false,
            insertPresence = false,
            reverbSend = 0.0f,
            eqLowDb = 0.0f,
            eqMidDb = 0.0f,
            eqHighDb = 0.0f
        ),
        ChannelState(
            index = 3,
            name = "C4 LINE-IN",
            gainDb = 0f,
            faderDb = -6f,
            pan = 0f,
            hpfEnabled = false,
            insertDenoise = false,
            insertEq = true,
            insertComp = false,
            insertPresence = false,
            reverbSend = 0.05f,
            eqLowDb = 0.0f,
            eqMidDb = 0.0f,
            eqHighDb = 0.0f
        )
    )
)

/**
 * Manages studio DSP presets, 3-band EQ states, Auto-Key Sync, Studio Glue Bus,
 * Clean Plate/Hall Reverb parameters, and JSON project persistence.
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

    fun formatDetectedKeyLabel(keyCode: Int): String {
        if (keyCode < 0) return "--"
        val root = keyNames.getOrElse(keyCode % 12) { "C" }
        val mode = if (keyCode >= 12) "MIN" else "MAJ"
        return "$root $mode"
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
                }
                c3.apply {
                    faderDb = -4.0f
                    insertEq = true
                    eqLowDb = 0.0f
                    eqMidDb = 0.0f
                    eqHighDb = 0.0f
                    reverbSend = 0.0f
                }
                state.auxReverbReturn = 0.88f
                state.reverbRoomSize = 0.72f
                state.reverbDamping = 0.36f
                state.reverbPreDelayMs = 25f
                state.reverbStereoWidth = 1.60f
                state.softLimiterEnabled = true
                state.studioGlueEnabled = true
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
                }
                c3.apply {
                    faderDb = -5.0f
                    insertEq = true
                    eqLowDb = 1.5f
                    eqMidDb = -0.5f
                    eqHighDb = 0.5f
                }
                state.auxReverbReturn = 0.96f
                state.reverbRoomSize = 0.80f
                state.reverbDamping = 0.48f
                state.reverbPreDelayMs = 25f
                state.reverbStereoWidth = 1.72f
                state.softLimiterEnabled = true
                state.studioGlueEnabled = true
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
                state.reverbRoomSize = 0.65f
                state.reverbDamping = 0.30f
                state.reverbPreDelayMs = 25f
                state.reverbStereoWidth = 1.55f
                state.softLimiterEnabled = true
                state.studioGlueEnabled = true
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
            AudioEngineBridge.nativeSetChannelAuxSend(idx, ch.reverbSend)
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
        AudioEngineBridge.nativeSetStudioGlue(state.studioGlueEnabled)
        AudioEngineBridge.nativeSetAuxReverbReturn(state.auxReverbReturn)
        AudioEngineBridge.nativeSetReverbParams(
            state.reverbRoomSize,
            state.reverbDamping,
            state.reverbPreDelayMs,
            state.reverbStereoWidth
        )
        AudioEngineBridge.nativeSetVocalFxFlags(
            state.fxAutoTune,
            state.fxSuperHarmony,
            state.fxDoubler,
            state.fxDeepOctave,
            state.fxMegaphone
        )
        AudioEngineBridge.nativeSetVocalFxAutoKey(state.fxAutoKey)
        AudioEngineBridge.nativeSetVocalFxScale(
            state.fxKeyRoot,
            state.fxScaleMode,
            state.fxMix
        )
    }

    fun toJson(state: MixerProjectState): JSONObject {
        val root = JSONObject()
        root.put("app", "rsp/live")
        root.put("version", 4)
        root.put("savedAt", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date()))
        root.put("presetName", state.presetName)
        root.put("currentVideoId", state.currentVideoId)
        root.put("masterFaderDb", state.masterFaderDb.toDouble())
        root.put("softLimiterEnabled", state.softLimiterEnabled)
        root.put("studioGlueEnabled", state.studioGlueEnabled)
        root.put("auxReverbReturn", state.auxReverbReturn.toDouble())
        root.put("reverbRoomSize", state.reverbRoomSize.toDouble())
        root.put("reverbDamping", state.reverbDamping.toDouble())
        root.put("reverbPreDelayMs", state.reverbPreDelayMs.toDouble())
        root.put("reverbStereoWidth", state.reverbStereoWidth.toDouble())
        root.put("fxAutoTune", state.fxAutoTune)
        root.put("fxSuperHarmony", state.fxSuperHarmony)
        root.put("fxDoubler", state.fxDoubler)
        root.put("fxDeepOctave", state.fxDeepOctave)
        root.put("fxMegaphone", state.fxMegaphone)
        root.put("fxAutoKey", state.fxAutoKey)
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
                currentVideoId = obj.optString("currentVideoId", "M7lc1UVf-VE"),
                masterFaderDb = obj.optDouble("masterFaderDb", 0.0).toFloat(),
                softLimiterEnabled = obj.optBoolean("softLimiterEnabled", true),
                studioGlueEnabled = obj.optBoolean("studioGlueEnabled", true),
                auxReverbReturn = obj.optDouble("auxReverbReturn", 0.85).toFloat(),
                reverbRoomSize = obj.optDouble("reverbRoomSize", 0.72).toFloat(),
                reverbDamping = obj.optDouble("reverbDamping", 0.36).toFloat(),
                reverbPreDelayMs = obj.optDouble("reverbPreDelayMs", 25.0).toFloat(),
                reverbStereoWidth = obj.optDouble("reverbStereoWidth", 1.60).toFloat(),
                fxAutoTune = obj.optBoolean("fxAutoTune", false),
                fxSuperHarmony = obj.optBoolean("fxSuperHarmony", false),
                fxDoubler = obj.optBoolean("fxDoubler", false),
                fxDeepOctave = obj.optBoolean("fxDeepOctave", false),
                fxMegaphone = obj.optBoolean("fxMegaphone", false),
                fxAutoKey = obj.optBoolean("fxAutoKey", true),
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
                        hpfEnabled = c.optBoolean("hpfEnabled", i < 2),
                        phaseInverted = c.optBoolean("phaseInverted", false),
                        muted = c.optBoolean("muted", false),
                        solo = c.optBoolean("solo", false),
                        insertDenoise = c.optBoolean("insertDenoise", i < 2),
                        insertEq = c.optBoolean("insertEq", true),
                        insertComp = c.optBoolean("insertComp", i == 0),
                        insertPresence = c.optBoolean("insertPresence", i == 0),
                        reverbSend = c.optDouble("reverbSend", 0.0).toFloat(),
                        denoiseThreshDb = c.optDouble("denoiseThreshDb", -44.0).toFloat(),
                        eqLowDb = c.optDouble("eqLowDb", 0.0).toFloat(),
                        eqMidDb = c.optDouble("eqMidDb", 0.0).toFloat(),
                        eqHighDb = c.optDouble("eqHighDb", 0.0).toFloat(),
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
