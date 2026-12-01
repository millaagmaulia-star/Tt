#pragma once

#include "AudioEffect.h"
#include <array>
#include <atomic>
#include <cmath>

namespace rsplive {

/**
 * 100Hz 2nd-order Butterworth High-Pass Filter (Low-Cut) to remove rumble & plosives.
 */
class HighPass100Hz : public AudioEffect {
public:
    void prepare(float sampleRate) override {
        mSampleRate = sampleRate;
        mFilter.configure(BiquadFilter::Type::HighPass, mSampleRate, 100.0f, 0.7071f);
        mFilter.reset();
    }

    void reset() override {
        mFilter.reset();
    }

    void processStereo(float* left, float* right, int32_t numFrames) noexcept override {
        if (!isEnabled()) return;
        for (int32_t i = 0; i < numFrames; ++i) {
            left[i] = mFilter.processLeft(left[i]);
            right[i] = mFilter.processRight(right[i]);
        }
    }

private:
    BiquadFilter mFilter;
};

/**
 * Smooth downward expander / vocal noise gate to suppress ambient room noise.
 */
class VoiceDenoise : public AudioEffect {
public:
    void prepare(float sampleRate) override {
        mSampleRate = sampleRate;
        mAttackCoeff = std::exp(-1.0f / (0.004f * mSampleRate));
        mReleaseCoeff = std::exp(-1.0f / (0.090f * mSampleRate));
        mGainSmoothCoeff = std::exp(-1.0f / (0.025f * mSampleRate));
        reset();
    }

    void reset() override {
        mEnvelope = 0.0f;
        mGateGain = 1.0f;
        mHoldCounter = 0;
    }

    void setThresholdDb(float db) noexcept {
        mThresholdDb.store(clampFloat(db, -72.0f, -15.0f), std::memory_order_relaxed);
    }

    float getThresholdDb() const noexcept {
        return mThresholdDb.load(std::memory_order_relaxed);
    }

    void processStereo(float* left, float* right, int32_t numFrames) noexcept override {
        if (!isEnabled()) return;

        const float threshLin = dbToLinear(mThresholdDb.load(std::memory_order_relaxed));
        const int32_t holdSamples = static_cast<int32_t>(0.040f * mSampleRate);
        const float floorGain = 0.04f; // -28 dB gentle noise floor

        for (int32_t i = 0; i < numFrames; ++i) {
            const float peak = std::max(std::fabs(left[i]), std::fabs(right[i]));
            if (peak > mEnvelope) {
                mEnvelope = mAttackCoeff * mEnvelope + (1.0f - mAttackCoeff) * peak;
            } else {
                mEnvelope = mReleaseCoeff * mEnvelope + (1.0f - mReleaseCoeff) * peak;
            }

            float targetGain = floorGain;
            if (mEnvelope >= threshLin) {
                targetGain = 1.0f;
                mHoldCounter = holdSamples;
            } else if (mHoldCounter > 0) {
                targetGain = 1.0f;
                --mHoldCounter;
            } else if (mEnvelope > threshLin * 0.35f) {
                const float ratio = (mEnvelope - threshLin * 0.35f) / (threshLin * 0.65f);
                targetGain = floorGain + (1.0f - floorGain) * clampFloat(ratio, 0.0f, 1.0f);
            }

            mGateGain = mGainSmoothCoeff * mGateGain + (1.0f - mGainSmoothCoeff) * targetGain;
            left[i] *= mGateGain;
            right[i] *= mGateGain;
        }
    }

private:
    std::atomic<float> mThresholdDb{-44.0f};
    float mAttackCoeff{0.9f};
    float mReleaseCoeff{0.999f};
    float mGainSmoothCoeff{0.99f};
    float mEnvelope{0.0f};
    float mGateGain{1.0f};
    int32_t mHoldCounter{0};
};

/**
 * 3-Band Studio Parametric EQ (Low Shelf 120Hz, Mid Peaking 1.2kHz, High Shelf 8kHz).
 */
class ParametricEQ : public AudioEffect {
public:
    void prepare(float sampleRate) override {
        mSampleRate = sampleRate;
        updateFilters();
        reset();
    }

    void reset() override {
        mLowShelf.reset();
        mMidPeak.reset();
        mHighShelf.reset();
    }

    void setGains(float lowDb, float midDb, float highDb) noexcept {
        mLowDb.store(clampFloat(lowDb, -12.0f, 12.0f), std::memory_order_relaxed);
        mMidDb.store(clampFloat(midDb, -12.0f, 12.0f), std::memory_order_relaxed);
        mHighDb.store(clampFloat(highDb, -12.0f, 12.0f), std::memory_order_relaxed);
        mDirty.store(true, std::memory_order_release);
    }

    void processStereo(float* left, float* right, int32_t numFrames) noexcept override {
        if (!isEnabled()) return;
        if (mDirty.exchange(false, std::memory_order_acquire)) {
            updateFilters();
        }
        for (int32_t i = 0; i < numFrames; ++i) {
            float l = mLowShelf.processLeft(left[i]);
            float r = mLowShelf.processRight(right[i]);
            l = mMidPeak.processLeft(l);
            r = mMidPeak.processRight(r);
            left[i] = mHighShelf.processLeft(l);
            right[i] = mHighShelf.processRight(r);
        }
    }

private:
    void updateFilters() noexcept {
        mLowShelf.configure(BiquadFilter::Type::LowShelf, mSampleRate, 120.0f, 0.707f,
                            mLowDb.load(std::memory_order_relaxed));
        mMidPeak.configure(BiquadFilter::Type::Peaking, mSampleRate, 1250.0f, 1.1f,
                           mMidDb.load(std::memory_order_relaxed));
        mHighShelf.configure(BiquadFilter::Type::HighShelf, mSampleRate, 8000.0f, 0.707f,
                             mHighDb.load(std::memory_order_relaxed));
    }

    BiquadFilter mLowShelf;
    BiquadFilter mMidPeak;
    BiquadFilter mHighShelf;
    std::atomic<float> mLowDb{1.5f};
    std::atomic<float> mMidDb{-1.0f};
    std::atomic<float> mHighDb{2.5f};
    std::atomic<bool> mDirty{true};
};

/**
 * Feed-forward stereo-linked Vocal Compressor with soft knee and auto-makeup.
 */
class VocalCompressor : public AudioEffect {
public:
    void prepare(float sampleRate) override {
        mSampleRate = sampleRate;
        mAttackCoeff = std::exp(-1.0f / (0.006f * mSampleRate));
        mReleaseCoeff = std::exp(-1.0f / (0.120f * mSampleRate));
        reset();
    }

    void reset() override {
        mEnvDb = -60.0f;
    }

    void setParams(float thresholdDb, float ratio, float makeupDb) noexcept {
        mThresholdDb.store(clampFloat(thresholdDb, -40.0f, 0.0f), std::memory_order_relaxed);
        mRatio.store(clampFloat(ratio, 1.0f, 12.0f), std::memory_order_relaxed);
        mMakeupDb.store(clampFloat(makeupDb, 0.0f, 15.0f), std::memory_order_relaxed);
    }

    void processStereo(float* left, float* right, int32_t numFrames) noexcept override {
        if (!isEnabled()) return;

        const float thresholdDb = mThresholdDb.load(std::memory_order_relaxed);
        const float ratio = mRatio.load(std::memory_order_relaxed);
        const float makeupLin = dbToLinear(mMakeupDb.load(std::memory_order_relaxed));
        const float slope = 1.0f - (1.0f / ratio);

        for (int32_t i = 0; i < numFrames; ++i) {
            const float peak = std::max(std::fabs(left[i]), std::fabs(right[i]));
            const float levelDb = linearToDb(peak);

            if (levelDb > mEnvDb) {
                mEnvDb = mAttackCoeff * mEnvDb + (1.0f - mAttackCoeff) * levelDb;
            } else {
                mEnvDb = mReleaseCoeff * mEnvDb + (1.0f - mReleaseCoeff) * levelDb;
            }

            float gainReductionDb = 0.0f;
            if (mEnvDb > thresholdDb) {
                gainReductionDb = (mEnvDb - thresholdDb) * slope;
            }

            const float gainLin = dbToLinear(-gainReductionDb) * makeupLin;
            left[i] *= gainLin;
            right[i] *= gainLin;
        }
    }

private:
    std::atomic<float> mThresholdDb{-18.0f};
    std::atomic<float> mRatio{3.5f};
    std::atomic<float> mMakeupDb{3.0f};
    float mAttackCoeff{0.9f};
    float mReleaseCoeff{0.999f};
    float mEnvDb{-60.0f};
};

/**
 * Vocal Presence & Air Exciter (4.2 kHz peaking boost + 10 kHz air shelf + subtle warmth).
 */
class PresenceBoost : public AudioEffect {
public:
    void prepare(float sampleRate) override {
        mSampleRate = sampleRate;
        updateFilter();
        reset();
    }

    void reset() override {
        mPresencePeak.reset();
        mAirShelf.reset();
    }

    void setAmount(float boostDb) noexcept {
        mBoostDb.store(clampFloat(boostDb, 0.0f, 9.0f), std::memory_order_relaxed);
        mDirty.store(true, std::memory_order_release);
    }

    void processStereo(float* left, float* right, int32_t numFrames) noexcept override {
        if (!isEnabled()) return;
        if (mDirty.exchange(false, std::memory_order_acquire)) {
            updateFilter();
        }
        for (int32_t i = 0; i < numFrames; ++i) {
            float l = mPresencePeak.processLeft(left[i]);
            float r = mPresencePeak.processRight(right[i]);
            l = mAirShelf.processLeft(l);
            r = mAirShelf.processRight(r);
            // Subtle warm saturation without harshness
            left[i] = std::tanh(l * 1.05f) * 0.96f;
            right[i] = std::tanh(r * 1.05f) * 0.96f;
        }
    }

private:
    void updateFilter() noexcept {
        const float boost = mBoostDb.load(std::memory_order_relaxed);
        mPresencePeak.configure(BiquadFilter::Type::Peaking, mSampleRate, 4200.0f, 1.2f, boost);
        mAirShelf.configure(BiquadFilter::Type::HighShelf, mSampleRate, 10000.0f, 0.707f, boost * 0.55f);
    }

    BiquadFilter mPresencePeak;
    BiquadFilter mAirShelf;
    std::atomic<float> mBoostDb{4.0f};
    std::atomic<bool> mDirty{true};
};

/**
 * Pro Studio Stereo Reverb:
 *  - Input Tone Shaping (190 Hz HPF + 7.2 kHz LPF) to prevent mud & metallic sibilance
 *  - 4-Tap Stereo Early Reflections for natural physical room depth
 *  - Pre-Delay (0..80 ms) to keep dry Center vocals crisp & separated
 *  - Modulated 8-Comb + 4 Unitary Schroeder Allpass Tank (zero metallic ringing)
 *  - Mid/Side Stereo Width Matrix (dry Center mic sharp, reverb wide Left & Right)
 */
class StereoReverb {
public:
    void prepare(float sampleRate) {
        mSampleRate = std::max(8000.0f, sampleRate);
        const float scale = mSampleRate / 44100.0f;
        static constexpr int32_t kCombLengths[8] = {1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617};
        static constexpr int32_t kAllpassLengths[4] = {556, 441, 341, 225};
        static constexpr int32_t kStereoSpread = 37;

        for (int i = 0; i < 8; ++i) {
            mCombSizeL[i] = std::min(kMaxCombSize - 16, std::max(64, static_cast<int32_t>(kCombLengths[i] * scale)));
            mCombSizeR[i] = std::min(kMaxCombSize - 16, std::max(64, static_cast<int32_t>((kCombLengths[i] + kStereoSpread) * scale)));
            mCombIdxL[i] = 0;
            mCombIdxR[i] = 0;
            mCombFilterL[i] = 0.0f;
            mCombFilterR[i] = 0.0f;
        }
        for (int i = 0; i < 4; ++i) {
            mApSizeL[i] = std::min(kMaxAllpassSize - 1, std::max(32, static_cast<int32_t>(kAllpassLengths[i] * scale)));
            mApSizeR[i] = std::min(kMaxAllpassSize - 1, std::max(32, static_cast<int32_t>((kAllpassLengths[i] + kStereoSpread) * scale)));
            mApIdxL[i] = 0;
            mApIdxR[i] = 0;
        }

        static constexpr float kErMsL[4] = {6.7f, 12.9f, 19.3f, 27.8f};
        static constexpr float kErMsR[4] = {8.3f, 15.2f, 22.7f, 31.6f};
        for (int i = 0; i < 4; ++i) {
            mErOffsetsL[i] = std::min(kMaxErSamples - 1, std::max(1, static_cast<int32_t>(kErMsL[i] * 0.001f * mSampleRate)));
            mErOffsetsR[i] = std::min(kMaxErSamples - 1, std::max(1, static_cast<int32_t>(kErMsR[i] * 0.001f * mSampleRate)));
        }

        mInputHpf.configure(BiquadFilter::Type::HighPass, mSampleRate, 190.0f, 0.707f);
        mInputLpf.configure(BiquadFilter::Type::LowPass, mSampleRate, 7200.0f, 0.707f);
        mLfoPhaseInc = (2.0f * kPi * 0.63f) / mSampleRate;
        reset();
    }

    void reset() noexcept {
        mInputHpf.reset();
        mInputLpf.reset();
        mErBufL.fill(0.0f);
        mErBufR.fill(0.0f);
        mErWriteIdx = 0;
        mPreDelayBufL.fill(0.0f);
        mPreDelayBufR.fill(0.0f);
        mPreDelayWriteIdx = 0;
        for (auto& buf : mCombBufL) buf.fill(0.0f);
        for (auto& buf : mCombBufR) buf.fill(0.0f);
        for (auto& buf : mApBufL) buf.fill(0.0f);
        for (auto& buf : mApBufR) buf.fill(0.0f);
        mCombFilterL.fill(0.0f);
        mCombFilterR.fill(0.0f);
        mLfoPhase = 0.0f;
    }

    void setRoomSize(float room) noexcept {
        mRoomSize.store(clampFloat(room, 0.2f, 0.95f), std::memory_order_relaxed);
    }

    void setDamping(float damp) noexcept {
        mDamp.store(clampFloat(damp, 0.05f, 0.85f), std::memory_order_relaxed);
    }

    void setPreDelayMs(float ms) noexcept {
        mPreDelayMs.store(clampFloat(ms, 0.0f, 80.0f), std::memory_order_relaxed);
    }

    void setStereoWidth(float width) noexcept {
        mStereoWidth.store(clampFloat(width, 0.0f, 2.0f), std::memory_order_relaxed);
    }

    float getRoomSize() const noexcept { return mRoomSize.load(std::memory_order_relaxed); }
    float getDamping() const noexcept { return mDamp.load(std::memory_order_relaxed); }
    float getPreDelayMs() const noexcept { return mPreDelayMs.load(std::memory_order_relaxed); }
    float getStereoWidth() const noexcept { return mStereoWidth.load(std::memory_order_relaxed); }

    void processAccumulate(const float* inL, const float* inR,
                           float* outL, float* outR, int32_t numFrames) noexcept {
        const float room = mRoomSize.load(std::memory_order_relaxed);
        const float feedback = 0.68f + room * 0.24f;
        const float damp1 = clampFloat(mDamp.load(std::memory_order_relaxed), 0.08f, 0.82f);
        const float damp2 = 1.0f - damp1;
        const int32_t preDelaySamples = std::min(
            kMaxPreDelaySamples - 1,
            std::max(0, static_cast<int32_t>((mPreDelayMs.load(std::memory_order_relaxed) * 0.001f) * mSampleRate))
        );
        const float width = mStereoWidth.load(std::memory_order_relaxed);
        const float centerCarve = clampFloat(1.0f - std::max(0.0f, width - 1.0f) * 0.44f, 0.34f, 1.0f);

        static constexpr float kErGains[4] = {0.38f, -0.29f, 0.22f, -0.16f};
        constexpr float kTankInputGain = 0.042f;
        constexpr float kTankOutputScale = 0.34f;
        constexpr float kAllpassG = 0.52f;

        for (int32_t n = 0; n < numFrames; ++n) {
            // 1. Clean vocal reverb input conditioning (remove boom & sibilance)
            float cleanL = mInputHpf.processLeft(inL[n]);
            float cleanR = mInputHpf.processRight(inR[n]);
            cleanL = mInputLpf.processLeft(cleanL);
            cleanR = mInputLpf.processRight(cleanR);

            // 2. Stereo Early Reflections
            mErBufL[mErWriteIdx] = cleanL;
            mErBufR[mErWriteIdx] = cleanR;
            float erL = 0.0f;
            float erR = 0.0f;
            for (int t = 0; t < 4; ++t) {
                int32_t rL = mErWriteIdx - mErOffsetsL[t];
                if (rL < 0) rL += kMaxErSamples;
                int32_t rR = mErWriteIdx - mErOffsetsR[t];
                if (rR < 0) rR += kMaxErSamples;
                erL += mErBufL[rL] * kErGains[t];
                erR += mErBufR[rR] * kErGains[t];
            }
            mErWriteIdx = (mErWriteIdx + 1 >= kMaxErSamples) ? 0 : mErWriteIdx + 1;

            // 3. Pre-Delay (separates dry vocal center from L/R late reverb bloom)
            mPreDelayBufL[mPreDelayWriteIdx] = cleanL;
            mPreDelayBufR[mPreDelayWriteIdx] = cleanR;
            int32_t readPd = mPreDelayWriteIdx - preDelaySamples;
            if (readPd < 0) readPd += kMaxPreDelaySamples;
            const float pdL = mPreDelayBufL[readPd];
            const float pdR = mPreDelayBufR[readPd];
            mPreDelayWriteIdx = (mPreDelayWriteIdx + 1 >= kMaxPreDelaySamples) ? 0 : mPreDelayWriteIdx + 1;

            const float inputL = (pdL * 0.72f + pdR * 0.28f) * kTankInputGain;
            const float inputR = (pdR * 0.72f + pdL * 0.28f) * kTankInputGain;

            // Subtle LFO modulation breaks up static metallic modes
            mLfoPhase += mLfoPhaseInc;
            if (mLfoPhase >= 2.0f * kPi) mLfoPhase -= 2.0f * kPi;
            const float modL = std::sin(mLfoPhase) * 3.5f;
            const float modR = std::cos(mLfoPhase * 0.87f) * 3.5f;

            float accL = 0.0f;
            float accR = 0.0f;

            for (int c = 0; c < 8; ++c) {
                const int32_t idxL = mCombIdxL[c];
                float outCombL = mCombBufL[c][idxL];
                if (c < 2) {
                    const int32_t modOff = static_cast<int32_t>(modL + 4.0f);
                    int32_t mIdx = idxL - modOff;
                    if (mIdx < 0) mIdx += mCombSizeL[c];
                    outCombL = 0.65f * outCombL + 0.35f * mCombBufL[c][mIdx];
                }
                mCombFilterL[c] = flushDenormal(outCombL * damp2 + mCombFilterL[c] * damp1);
                mCombBufL[c][idxL] = inputL + mCombFilterL[c] * feedback;
                mCombIdxL[c] = (idxL + 1 >= mCombSizeL[c]) ? 0 : idxL + 1;
                accL += outCombL;

                const int32_t idxR = mCombIdxR[c];
                float outCombR = mCombBufR[c][idxR];
                if (c < 2) {
                    const int32_t modOff = static_cast<int32_t>(modR + 4.0f);
                    int32_t mIdx = idxR - modOff;
                    if (mIdx < 0) mIdx += mCombSizeR[c];
                    outCombR = 0.65f * outCombR + 0.35f * mCombBufR[c][mIdx];
                }
                mCombFilterR[c] = flushDenormal(outCombR * damp2 + mCombFilterR[c] * damp1);
                mCombBufR[c][idxR] = inputR + mCombFilterR[c] * feedback;
                mCombIdxR[c] = (idxR + 1 >= mCombSizeR[c]) ? 0 : idxR + 1;
                accR += outCombR;
            }

            // 4. True Unitary Schroeder Allpass Diffusers (flat magnitude, zero metallic ring)
            for (int a = 0; a < 4; ++a) {
                const int32_t idxL = mApIdxL[a];
                const float bufOutL = mApBufL[a][idxL];
                const float vL = flushDenormal(accL + bufOutL * kAllpassG);
                mApBufL[a][idxL] = vL;
                accL = bufOutL - vL * kAllpassG;
                mApIdxL[a] = (idxL + 1 >= mApSizeL[a]) ? 0 : idxL + 1;

                const int32_t idxR = mApIdxR[a];
                const float bufOutR = mApBufR[a][idxR];
                const float vR = flushDenormal(accR + bufOutR * kAllpassG);
                mApBufR[a][idxR] = vR;
                accR = bufOutR - vR * kAllpassG;
                mApIdxR[a] = (idxR + 1 >= mApSizeR[a]) ? 0 : idxR + 1;
            }

            const float wetL = accL * kTankOutputScale + erL * 0.28f;
            const float wetR = accR * kTankOutputScale + erR * 0.28f;

            // 5. Mid/Side Stereo Widening Matrix (Center Mic clear, Reverb wide Left & Right)
            const float mid = 0.5f * (wetL + wetR) * centerCarve;
            const float side = 0.5f * (wetL - wetR) * width;
            outL[n] += (mid + side);
            outR[n] += (mid - side);
        }
    }

private:
    static constexpr int32_t kMaxPreDelaySamples = 8192;
    static constexpr int32_t kMaxErSamples = 4096;
    static constexpr int32_t kMaxCombSize = 4096;
    static constexpr int32_t kMaxAllpassSize = 1536;

    float mSampleRate{48000.0f};
    BiquadFilter mInputHpf;
    BiquadFilter mInputLpf;
    float mLfoPhase{0.0f};
    float mLfoPhaseInc{0.0001f};

    std::array<float, kMaxErSamples> mErBufL{};
    std::array<float, kMaxErSamples> mErBufR{};
    std::array<int32_t, 4> mErOffsetsL{};
    std::array<int32_t, 4> mErOffsetsR{};
    int32_t mErWriteIdx{0};

    std::array<float, kMaxPreDelaySamples> mPreDelayBufL{};
    std::array<float, kMaxPreDelaySamples> mPreDelayBufR{};
    int32_t mPreDelayWriteIdx{0};

    std::array<std::array<float, kMaxCombSize>, 8> mCombBufL{};
    std::array<std::array<float, kMaxCombSize>, 8> mCombBufR{};
    std::array<int32_t, 8> mCombSizeL{};
    std::array<int32_t, 8> mCombSizeR{};
    std::array<int32_t, 8> mCombIdxL{};
    std::array<int32_t, 8> mCombIdxR{};
    std::array<float, 8> mCombFilterL{};
    std::array<float, 8> mCombFilterR{};

    std::array<std::array<float, kMaxAllpassSize>, 4> mApBufL{};
    std::array<std::array<float, kMaxAllpassSize>, 4> mApBufR{};
    std::array<int32_t, 4> mApSizeL{};
    std::array<int32_t, 4> mApSizeR{};
    std::array<int32_t, 4> mApIdxL{};
    std::array<int32_t, 4> mApIdxR{};

    std::atomic<float> mRoomSize{0.72f};
    std::atomic<float> mDamp{0.38f};
    std::atomic<float> mPreDelayMs{24.0f};
    std::atomic<float> mStereoWidth{1.65f};
};

/**
 * Clean Studio Vocal Echo (Ping-Pong Stereo Delay):
 *  - 260 Hz HPF + 3.6 kHz Warm Analog LPF inside feedback loop (clear vocals, silky repeats)
 *  - Adjustable Delay Time (120..650 ms) & Feedback (0..68%)
 *  - Smart Vocal Ducking: attenuates repeats during active singing and blooms cleanly in pauses
 */
class StereoDelay {
public:
    void prepare(float sampleRate) {
        mSampleRate = std::max(8000.0f, sampleRate);
        mFbHpf.configure(BiquadFilter::Type::HighPass, mSampleRate, 260.0f, 0.707f);
        mFbLpf.configure(BiquadFilter::Type::LowPass, mSampleRate, 3600.0f, 0.707f);
        mDuckAttack = std::exp(-1.0f / (0.008f * mSampleRate));
        mDuckRelease = std::exp(-1.0f / (0.240f * mSampleRate));
        reset();
    }

    void reset() noexcept {
        mBufL.fill(0.0f);
        mBufR.fill(0.0f);
        mWriteIdx = 0;
        mFbHpf.reset();
        mFbLpf.reset();
        mDuckEnv = 0.0f;
        mDuckGain = 1.0f;
    }

    void setParams(float delayTimeMs, float feedback, float ducking) noexcept {
        mDelayTimeMs.store(clampFloat(delayTimeMs, 120.0f, 650.0f), std::memory_order_relaxed);
        mFeedback.store(clampFloat(feedback, 0.0f, 0.68f), std::memory_order_relaxed);
        mDucking.store(clampFloat(ducking, 0.0f, 0.85f), std::memory_order_relaxed);
    }

    void setFeedback(float fb) noexcept {
        mFeedback.store(clampFloat(fb, 0.0f, 0.68f), std::memory_order_relaxed);
    }

    void processAccumulate(const float* inL, const float* inR,
                           float* outL, float* outR, int32_t numFrames) noexcept {
        const float timeMs = mDelayTimeMs.load(std::memory_order_relaxed);
        const float fb = mFeedback.load(std::memory_order_relaxed);
        const float duckAmount = mDucking.load(std::memory_order_relaxed);

        const int32_t delaySamplesL = std::min(
            kMaxDelaySamples - 1,
            std::max(64, static_cast<int32_t>(timeMs * 0.001f * mSampleRate))
        );
        const int32_t delaySamplesR = std::min(
            kMaxDelaySamples - 1,
            std::max(64, static_cast<int32_t>(timeMs * 1.333f * 0.001f * mSampleRate))
        );

        for (int32_t i = 0; i < numFrames; ++i) {
            int32_t readL = mWriteIdx - delaySamplesL;
            if (readL < 0) readL += kMaxDelaySamples;

            int32_t readR = mWriteIdx - delaySamplesR;
            if (readR < 0) readR += kMaxDelaySamples;

            const float delayedL = mBufL[readL];
            const float delayedR = mBufR[readR];

            // Warm analog tape tone-shaping inside feedback loop
            float fbSigL = mFbHpf.processLeft(delayedL);
            float fbSigR = mFbHpf.processRight(delayedR);
            fbSigL = flushDenormal(mFbLpf.processLeft(fbSigL));
            fbSigR = flushDenormal(mFbLpf.processRight(fbSigR));

            // Ping-pong cross feedback with gentle width separation
            mBufL[mWriteIdx] = inL[i] + fbSigR * fb;
            mBufR[mWriteIdx] = inR[i] + fbSigL * fb;

            // Smart Vocal Ducking: keep lyrics crystal clear, bloom echo in pauses
            const float inPeak = std::max(std::fabs(inL[i]), std::fabs(inR[i]));
            if (inPeak > mDuckEnv) {
                mDuckEnv = mDuckAttack * mDuckEnv + (1.0f - mDuckAttack) * inPeak;
            } else {
                mDuckEnv = mDuckRelease * mDuckEnv + (1.0f - mDuckRelease) * inPeak;
            }
            const float voiceActivity = clampFloat((mDuckEnv - 0.015f) * 6.5f, 0.0f, 1.0f);
            const float targetDuck = 1.0f - duckAmount * voiceActivity;
            mDuckGain += 0.015f * (targetDuck - mDuckGain);

            outL[i] += delayedL * 0.62f * mDuckGain;
            outR[i] += delayedR * 0.62f * mDuckGain;

            mWriteIdx = (mWriteIdx + 1 >= kMaxDelaySamples) ? 0 : mWriteIdx + 1;
        }
    }

private:
    static constexpr int32_t kMaxDelaySamples = 65536;
    std::array<float, kMaxDelaySamples> mBufL{};
    std::array<float, kMaxDelaySamples> mBufR{};
    BiquadFilter mFbHpf;
    BiquadFilter mFbLpf;
    float mSampleRate{48000.0f};
    int32_t mWriteIdx{0};
    float mDuckAttack{0.99f};
    float mDuckRelease{0.9999f};
    float mDuckEnv{0.0f};
    float mDuckGain{1.0f};
    std::atomic<float> mDelayTimeMs{310.0f};
    std::atomic<float> mFeedback{0.34f};
    std::atomic<float> mDucking{0.55f};
};

/**
 * Master Bus Brickwall / Soft Limiter using std::tanhf saturation & peak guard.
 */
class SoftLimiter {
public:
    void setEnabled(bool enabled) noexcept {
        mEnabled.store(enabled, std::memory_order_relaxed);
    }

    bool isEnabled() const noexcept {
        return mEnabled.load(std::memory_order_relaxed);
    }

    void processStereo(float* left, float* right, int32_t numFrames) noexcept {
        if (!isEnabled()) {
            // Even when soft limiter is bypassed, guard against invalid NaN/Inf
            for (int32_t i = 0; i < numFrames; ++i) {
                left[i] = clampFloat(flushDenormal(left[i]), -1.0f, 1.0f);
                right[i] = clampFloat(flushDenormal(right[i]), -1.0f, 1.0f);
            }
            return;
        }

        constexpr float kDrive = 1.12f;
        constexpr float kCeiling = 0.985f;
        for (int32_t i = 0; i < numFrames; ++i) {
            left[i] = std::tanhf(flushDenormal(left[i]) * kDrive) * kCeiling;
            right[i] = std::tanhf(flushDenormal(right[i]) * kDrive) * kCeiling;
        }
    }

private:
    std::atomic<bool> mEnabled{true};
};

} // namespace rsplive
