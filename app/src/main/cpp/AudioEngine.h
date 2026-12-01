#pragma once

#include "AudioEffect.h"
#include "ChannelStrip.h"
#include "VocalEffects.h"
#include "VocalFxProcessor.h"
#include <oboe/Oboe.h>
#include <array>
#include <atomic>
#include <memory>
#include <mutex>
#include <vector>

namespace rsplive {

constexpr int32_t kNumChannels = 4;
constexpr int32_t kMaxFramesPerCallback = 2048;

/**
 * Core Ultra-Low Latency C++ Audio Mixer Engine powered by Google Oboe.
 *
 * Configured for YouTube/Media Co-existence & Anti-Echo Protection:
 *  - Output Stream: SharingMode::Shared + PerformanceMode::LowLatency + Usage::Game
 *    (allows WebView YouTube USAGE_MEDIA to play concurrently without blocking).
 *  - Input Stream: SharingMode::Shared + InputPreset::VoiceCommunication
 *    (enables Android HAL hardware Acoustic Echo Cancellation - AEC).
 *  - Auto-Mute Speaker Monitoring: bypasses live mic monitoring to output whenever
 *    no wired headset / 3.5mm / USB DAC is attached (can be toggled by user).
 *  - Adaptive Feedback Guard + Brickwall SoftLimiter on Master Bus.
 */
class AudioEngine : public oboe::AudioStreamDataCallback,
                    public oboe::AudioStreamErrorCallback {
public:
    AudioEngine();
    ~AudioEngine() override;

    bool start(int32_t inputDeviceId = oboe::kUnspecified,
               int32_t outputDeviceId = oboe::kUnspecified);
    void stop();
    void restartWithDevices(int32_t inputDeviceId, int32_t outputDeviceId);

    // Oboe Data & Error Callbacks
    oboe::DataCallbackResult onAudioReady(oboe::AudioStream* oboeStream,
                                          void* audioData,
                                          int32_t numFrames) override;
    void onErrorAfterClose(oboe::AudioStream* oboeStream, oboe::Result error) override;

    // External YouTube Audio Capture push into C3 RingBuffer
    void pushInternalAudioToChannel3(const float* interleavedStereo, int32_t numFrames) noexcept;

    // Channel Access
    ChannelStrip& getChannel(int32_t index);

    // Anti-Feedback & Headset Safety Controls
    void setHeadsetConnected(bool connected) noexcept {
        mHeadsetConnected.store(connected, std::memory_order_relaxed);
    }
    void setSpeakerMonitorOverride(bool allowSpeakerMonitor) noexcept {
        mSpeakerMonitorOverride.store(allowSpeakerMonitor, std::memory_order_relaxed);
    }
    bool isMicMonitoringActive() const noexcept {
        return mHeadsetConnected.load(std::memory_order_relaxed) ||
               mSpeakerMonitorOverride.load(std::memory_order_relaxed);
    }
    bool isFeedbackGuardTriggered() const noexcept {
        return mFeedbackGuardTriggered.load(std::memory_order_relaxed);
    }

    // Master Bus & Aux Controls
    void setMasterFaderDb(float db) noexcept;
    float getMasterFaderDb() const noexcept { return mMasterFaderDb.load(std::memory_order_relaxed); }

    void setSoftLimiterEnabled(bool enabled) noexcept { mSoftLimiter.setEnabled(enabled); }
    bool isSoftLimiterEnabled() const noexcept { return mSoftLimiter.isEnabled(); }

    void setAuxReverbReturn(float amount) noexcept {
        mAuxReverbReturn.store(clampFloat(amount, 0.0f, 1.5f), std::memory_order_relaxed);
    }
    void setAuxDelayReturn(float amount) noexcept {
        mAuxDelayReturn.store(clampFloat(amount, 0.0f, 1.5f), std::memory_order_relaxed);
    }
    void setReverbParams(float roomSize, float damping, float preDelayMs, float stereoWidth) noexcept {
        mReverb.setRoomSize(roomSize);
        mReverb.setDamping(damping);
        mReverb.setPreDelayMs(preDelayMs);
        mReverb.setStereoWidth(stereoWidth);
    }
    void setDelayParams(float delayTimeMs, float feedback, float ducking) noexcept {
        mDelay.setParams(delayTimeMs, feedback, ducking);
    }
    void setAecInputPresetEnabled(bool enabled);
    bool isAecInputPresetEnabled() const noexcept {
        return mUseAecInputPreset.load(std::memory_order_relaxed);
    }
    float getAuxReverbReturn() const noexcept { return mAuxReverbReturn.load(std::memory_order_relaxed); }
    float getAuxDelayReturn() const noexcept { return mAuxDelayReturn.load(std::memory_order_relaxed); }

    // TC-Helicon Vocal FX Pads (C1 Lead Mic)
    void setVocalFxFlags(bool autoTune, bool superHarmony, bool doubler,
                         bool deepOctave, bool megaphone) noexcept {
        mVocalFx.setFlags(autoTune, superHarmony, doubler, deepOctave, megaphone);
    }
    void setVocalFxScale(int32_t keyRoot, int32_t scaleMode, float fxMix) noexcept {
        mVocalFx.setMusicalScale(keyRoot, scaleMode, fxMix);
    }

    // VU Meters (returns 6 floats: C1, C2, C3, C4, MasterL, MasterR)
    void getVuLevels(float outLevels[6]) const noexcept;

    // Telemetry
    int32_t getSampleRate() const noexcept { return mSampleRate.load(std::memory_order_relaxed); }
    int32_t getFramesPerBurst() const noexcept { return mFramesPerBurst.load(std::memory_order_relaxed); }
    bool isExclusiveOutput() const noexcept { return mIsExclusiveOutput.load(std::memory_order_relaxed); }
    float getEstimatedLatencyMs() const noexcept;

private:
    bool openStreamsLocked();
    void closeStreamsLocked();
    void drainInputStream(int32_t numFrames) noexcept;

    std::mutex mStreamLock;
    std::shared_ptr<oboe::AudioStream> mOutputStream;
    std::shared_ptr<oboe::AudioStream> mInputStream;

    int32_t mInputDeviceId{oboe::kUnspecified};
    int32_t mOutputDeviceId{oboe::kUnspecified};
    std::atomic<bool> mIsRunning{false};
    std::atomic<bool> mRestartInProgress{false};

    std::atomic<int32_t> mSampleRate{48000};
    std::atomic<int32_t> mFramesPerBurst{192};
    std::atomic<int32_t> mInputChannelCount{1};
    std::atomic<bool> mIsExclusiveOutput{false};

    // Anti-Feedback & Speaker Monitoring Safety
    std::atomic<bool> mHeadsetConnected{false};
    std::atomic<bool> mSpeakerMonitorOverride{false};
    std::atomic<bool> mUseAecInputPreset{false};
    std::atomic<bool> mFeedbackGuardTriggered{false};
    float mFeedbackDuckGain{1.0f};
    int32_t mConsecutiveHotBlocks{0};

    // DSP Components
    std::array<ChannelStrip, kNumChannels> mChannels;
    TcVocalFxProcessor mVocalFx;
    StereoReverb mReverb;
    StereoDelay mDelay;
    SoftLimiter mSoftLimiter;

    // Lock-free RingBuffer for Channel 3 (Internal YouTube Audio)
    LockFreeStereoRingBuffer mYtRingBuffer{32768};

    // Pre-allocated audio callback scratch buffers (zero allocation in onAudioReady!)
    std::array<float, kMaxFramesPerCallback * 2> mInputScratch{};
    std::array<float, kMaxFramesPerCallback> mChL{};
    std::array<float, kMaxFramesPerCallback> mChR{};
    std::array<float, kMaxFramesPerCallback> mCh2L{};
    std::array<float, kMaxFramesPerCallback> mCh2R{};
    std::array<float, kMaxFramesPerCallback> mCh3L{};
    std::array<float, kMaxFramesPerCallback> mCh3R{};
    std::array<float, kMaxFramesPerCallback> mCh4L{};
    std::array<float, kMaxFramesPerCallback> mCh4R{};
    std::array<float, kMaxFramesPerCallback> mMasterL{};
    std::array<float, kMaxFramesPerCallback> mMasterR{};
    std::array<float, kMaxFramesPerCallback> mReverbInL{};
    std::array<float, kMaxFramesPerCallback> mReverbInR{};
    std::array<float, kMaxFramesPerCallback> mDelayInL{};
    std::array<float, kMaxFramesPerCallback> mDelayInR{};
    std::array<float, kMaxFramesPerCallback> mAuxOutL{};
    std::array<float, kMaxFramesPerCallback> mAuxOutR{};

    // Master Controls & VU
    std::atomic<float> mMasterFaderDb{0.0f};
    std::atomic<float> mAuxReverbReturn{0.85f};
    std::atomic<float> mAuxDelayReturn{0.65f};
    float mSmoothedMasterFader{1.0f};
    float mMasterPeakL{0.0f};
    float mMasterPeakR{0.0f};
    std::atomic<float> mMasterVuL{0.0f};
    std::atomic<float> mMasterVuR{0.0f};
};

} // namespace rsplive
