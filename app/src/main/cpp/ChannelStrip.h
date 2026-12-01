#pragma once

#include "AudioEffect.h"
#include "VocalEffects.h"
#include "VocalFxProcessor.h"
#include <atomic>
#include <cstdint>

namespace rsplive {

enum class InsertSlot : int32_t {
    Denoise = 0,
    Eq = 1,
    Compressor = 2,
    Presence = 3
};

/**
 * Modular Channel Strip DSP processor.
 * Signal Chain:
 *   Input Gain -> Phase Invert -> 100Hz HPF ->
 *   [Insert 0: VoiceDenoise] -> [Insert 1: ParametricEQ] ->
 *   [Insert 2: VocalCompressor] -> [Insert 3: PresenceBoost] ->
 *   Constant Power Panning -> Fader -> Pre/Post-Fader Aux Sends -> Master Bus
 */
class ChannelStrip {
public:
    void prepare(float sampleRate);
    void reset();

    void process(float* chL, float* chR,
                 float* masterL, float* masterR,
                 float* reverbBusL, float* reverbBusR,
                 float* delayBusL, float* delayBusR,
                 int32_t numFrames,
                 bool anyChannelSolo,
                 bool bypassMonitoringToOutput = false) noexcept;

    // Parameter Setters (Thread-safe atomics)
    void setGainDb(float gainDb) noexcept;
    void setFaderDb(float faderDb) noexcept;
    void setPan(float pan) noexcept; // -1.0 (L) .. 0.0 (C) .. +1.0 (R)
    void setPhaseInvert(bool invert) noexcept;
    void setHpfEnabled(bool enabled) noexcept;
    void setMute(bool mute) noexcept;
    void setSolo(bool solo) noexcept;
    void setInsertEnabled(int32_t slotIndex, bool enabled) noexcept;
    void setReverbSend(float amount) noexcept; // 0.0 .. 1.0
    void setDelaySend(float amount) noexcept;  // 0.0 .. 1.0
    void setPreFaderAux(bool preFader) noexcept;

    // Detailed effect tuning (for presets)
    void setDenoiseThreshold(float db) noexcept { mDenoise.setThresholdDb(db); }
    void setEqGains(float lowDb, float midDb, float highDb) noexcept { mEq.setGains(lowDb, midDb, highDb); }
    void setCompressorParams(float threshDb, float ratio, float makeupDb) noexcept {
        mCompressor.setParams(threshDb, ratio, makeupDb);
    }
    void setPresenceBoost(float boostDb) noexcept { mPresence.setAmount(boostDb); }
    void setVocalFxProcessor(TcVocalFxProcessor* fx) noexcept { mVocalFx = fx; }

    // Parameter Getters
    float getGainDb() const noexcept { return mGainDb.load(std::memory_order_relaxed); }
    float getFaderDb() const noexcept { return mFaderDb.load(std::memory_order_relaxed); }
    float getPan() const noexcept { return mPan.load(std::memory_order_relaxed); }
    bool isPhaseInverted() const noexcept { return mPhaseInvert.load(std::memory_order_relaxed); }
    bool isHpfEnabled() const noexcept { return mHpf.isEnabled(); }
    bool isMuted() const noexcept { return mMute.load(std::memory_order_relaxed); }
    bool isSolo() const noexcept { return mSolo.load(std::memory_order_relaxed); }
    bool isInsertEnabled(int32_t slotIndex) const noexcept;
    float getReverbSend() const noexcept { return mReverbSend.load(std::memory_order_relaxed); }
    float getDelaySend() const noexcept { return mDelaySend.load(std::memory_order_relaxed); }

    // 60fps UI VU Meter normalized value [0.0f .. 1.0f]
    float getVuLevel() const noexcept { return mVuLevel.load(std::memory_order_relaxed); }

private:
    float mSampleRate{48000.0f};

    // DSP Nodes
    HighPass100Hz mHpf;
    VoiceDenoise mDenoise;
    ParametricEQ mEq;
    VocalCompressor mCompressor;
    PresenceBoost mPresence;
    TcVocalFxProcessor* mVocalFx{nullptr};

    // Atomic parameters
    std::atomic<float> mGainDb{0.0f};
    std::atomic<float> mFaderDb{0.0f};
    std::atomic<float> mPan{0.0f};
    std::atomic<bool> mPhaseInvert{false};
    std::atomic<bool> mMute{false};
    std::atomic<bool> mSolo{false};
    std::atomic<float> mReverbSend{0.0f};
    std::atomic<float> mDelaySend{0.0f};
    std::atomic<bool> mPreFaderAux{false};

    // Smoothed linear gains (audio-thread only)
    float mSmoothedGain{1.0f};
    float mSmoothedFader{1.0f};
    float mSmoothedPanL{0.70710678f};
    float mSmoothedPanR{0.70710678f};

    // VU meter ballistics
    float mPeakHold{0.0f};
    std::atomic<float> mVuLevel{0.0f};
};

} // namespace rsplive
