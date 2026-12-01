#include <jni.h>
#include "AudioEngine.h"
#include <memory>

namespace {
std::unique_ptr<rsplive::AudioEngine> gEngine;

rsplive::AudioEngine* engine() {
    if (!gEngine) {
        gEngine = std::make_unique<rsplive::AudioEngine>();
    }
    return gEngine.get();
}
} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeStart(JNIEnv* /*env*/, jobject /*thiz*/,
                                                jint inputDeviceId, jint outputDeviceId) {
    return engine()->start(inputDeviceId, outputDeviceId) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeStop(JNIEnv* /*env*/, jobject /*thiz*/) {
    if (gEngine) {
        gEngine->stop();
    }
}

JNIEXPORT void JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeSetAudioDevices(JNIEnv* /*env*/, jobject /*thiz*/,
                                                          jint inputDeviceId, jint outputDeviceId) {
    engine()->restartWithDevices(inputDeviceId, outputDeviceId);
}

JNIEXPORT void JNICALL
Java_com_rsp_live_AudioEngineBridge_nativePushYoutubeAudio(JNIEnv* env, jobject /*thiz*/,
                                                           jfloatArray stereoBuffer, jint numFrames) {
    if (!stereoBuffer || numFrames <= 0) return;
    jfloat* ptr = env->GetFloatArrayElements(stereoBuffer, nullptr);
    if (ptr) {
        engine()->pushInternalAudioToChannel3(ptr, numFrames);
        env->ReleaseFloatArrayElements(stereoBuffer, ptr, JNI_ABORT);
    }
}

JNIEXPORT void JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeSetHeadsetConnected(JNIEnv* /*env*/, jobject /*thiz*/,
                                                              jboolean connected) {
    engine()->setHeadsetConnected(connected == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeSetSpeakerMonitorOverride(JNIEnv* /*env*/, jobject /*thiz*/,
                                                                    jboolean allow) {
    engine()->setSpeakerMonitorOverride(allow == JNI_TRUE);
}

JNIEXPORT jboolean JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeIsMicMonitoringActive(JNIEnv* /*env*/, jobject /*thiz*/) {
    return engine()->isMicMonitoringActive() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeIsFeedbackGuardTriggered(JNIEnv* /*env*/, jobject /*thiz*/) {
    return engine()->isFeedbackGuardTriggered() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeSetChannelGainDb(JNIEnv* /*env*/, jobject /*thiz*/,
                                                           jint ch, jfloat gainDb) {
    engine()->getChannel(ch).setGainDb(gainDb);
}

JNIEXPORT void JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeSetChannelFaderDb(JNIEnv* /*env*/, jobject /*thiz*/,
                                                            jint ch, jfloat faderDb) {
    engine()->getChannel(ch).setFaderDb(faderDb);
}

JNIEXPORT void JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeSetChannelPan(JNIEnv* /*env*/, jobject /*thiz*/,
                                                        jint ch, jfloat pan) {
    engine()->getChannel(ch).setPan(pan);
}

JNIEXPORT void JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeSetChannelHpf(JNIEnv* /*env*/, jobject /*thiz*/,
                                                        jint ch, jboolean enabled) {
    engine()->getChannel(ch).setHpfEnabled(enabled == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeSetChannelPhaseInvert(JNIEnv* /*env*/, jobject /*thiz*/,
                                                                jint ch, jboolean inverted) {
    engine()->getChannel(ch).setPhaseInvert(inverted == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeSetChannelMute(JNIEnv* /*env*/, jobject /*thiz*/,
                                                         jint ch, jboolean muted) {
    engine()->getChannel(ch).setMute(muted == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeSetChannelSolo(JNIEnv* /*env*/, jobject /*thiz*/,
                                                         jint ch, jboolean solo) {
    engine()->getChannel(ch).setSolo(solo == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeSetChannelInsert(JNIEnv* /*env*/, jobject /*thiz*/,
                                                           jint ch, jint slot, jboolean enabled) {
    engine()->getChannel(ch).setInsertEnabled(slot, enabled == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeSetChannelAuxSend(JNIEnv* /*env*/, jobject /*thiz*/,
                                                            jint ch, jfloat reverbSend) {
    engine()->getChannel(ch).setReverbSend(reverbSend);
}

JNIEXPORT void JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeTuneChannelEffects(JNIEnv* /*env*/, jobject /*thiz*/,
                                                             jint ch, jfloat denoiseThreshDb,
                                                             jfloat eqLowDb, jfloat eqMidDb, jfloat eqHighDb,
                                                             jfloat compThreshDb, jfloat compRatio,
                                                             jfloat compMakeupDb, jfloat presenceBoostDb) {
    auto& strip = engine()->getChannel(ch);
    strip.setDenoiseThreshold(denoiseThreshDb);
    strip.setEqGains(eqLowDb, eqMidDb, eqHighDb);
    strip.setCompressorParams(compThreshDb, compRatio, compMakeupDb);
    strip.setPresenceBoost(presenceBoostDb);
}

JNIEXPORT void JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeSetMasterFaderDb(JNIEnv* /*env*/, jobject /*thiz*/,
                                                           jfloat db) {
    engine()->setMasterFaderDb(db);
}

JNIEXPORT void JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeSetSoftLimiter(JNIEnv* /*env*/, jobject /*thiz*/,
                                                         jboolean enabled) {
    engine()->setSoftLimiterEnabled(enabled == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeSetStudioGlue(JNIEnv* /*env*/, jobject /*thiz*/,
                                                        jboolean enabled) {
    engine()->setStudioGlueEnabled(enabled == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeSetAuxReverbReturn(JNIEnv* /*env*/, jobject /*thiz*/,
                                                             jfloat reverbReturn) {
    engine()->setAuxReverbReturn(reverbReturn);
}

JNIEXPORT void JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeSetReverbParams(JNIEnv* /*env*/, jobject /*thiz*/,
                                                          jfloat roomSize, jfloat damping,
                                                          jfloat preDelayMs, jfloat stereoWidth) {
    engine()->setReverbParams(roomSize, damping, preDelayMs, stereoWidth);
}

JNIEXPORT void JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeSetAecInputPreset(JNIEnv* /*env*/, jobject /*thiz*/,
                                                            jboolean enabled) {
    engine()->setAecInputPresetEnabled(enabled == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeSetVocalFxFlags(JNIEnv* /*env*/, jobject /*thiz*/,
                                                          jboolean autoTune, jboolean superHarmony,
                                                          jboolean doubler, jboolean deepOctave,
                                                          jboolean megaphone) {
    engine()->setVocalFxFlags(
        autoTune == JNI_TRUE,
        superHarmony == JNI_TRUE,
        doubler == JNI_TRUE,
        deepOctave == JNI_TRUE,
        megaphone == JNI_TRUE
    );
}

JNIEXPORT void JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeSetVocalFxAutoKey(JNIEnv* /*env*/, jobject /*thiz*/,
                                                            jboolean autoKey) {
    engine()->setVocalFxAutoKey(autoKey == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeSetVocalFxScale(JNIEnv* /*env*/, jobject /*thiz*/,
                                                          jint keyRoot, jint scaleMode,
                                                          jfloat fxMix) {
    engine()->setVocalFxScale(keyRoot, scaleMode, fxMix);
}

JNIEXPORT jint JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeGetDetectedKey(JNIEnv* /*env*/, jobject /*thiz*/) {
    return engine()->getDetectedKeyCode();
}

JNIEXPORT void JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeGetVuLevels(JNIEnv* env, jobject /*thiz*/,
                                                      jfloatArray outArray) {
    if (!outArray || env->GetArrayLength(outArray) < 6) return;
    float levels[6] = {0.0f};
    engine()->getVuLevels(levels);
    env->SetFloatArrayRegion(outArray, 0, 6, levels);
}

JNIEXPORT jint JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeGetSampleRate(JNIEnv* /*env*/, jobject /*thiz*/) {
    return engine()->getSampleRate();
}

JNIEXPORT jfloat JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeGetLatencyMs(JNIEnv* /*env*/, jobject /*thiz*/) {
    return engine()->getEstimatedLatencyMs();
}

JNIEXPORT jboolean JNICALL
Java_com_rsp_live_AudioEngineBridge_nativeIsExclusiveOutput(JNIEnv* /*env*/, jobject /*thiz*/) {
    return engine()->isExclusiveOutput() ? JNI_TRUE : JNI_FALSE;
}

} // extern "C"
