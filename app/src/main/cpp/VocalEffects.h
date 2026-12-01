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
 * Pro Stereo Reverb (Pre-Delay + 8 parallel LP-comb + 4 series allpass + Mid/Side Stereo Width).
 * Keeps dry centered vocals focused in Phantom Center while spreading lush reverb tail L/R.
 * Zero dynamic allocation inside processAccumulate().
 */
class StereoReverb {
public:
    void prepare(float sampleRate) {
        mSampleRate = std::max(8000.0f, sampleRate);
        const float scale = mSampleRate / 44100.0f;
        static constexpr int32_t kCombLengths[8] = {1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617};
        static constexpr int32_t kAllpassLengths[4] = {556, 441, 341, 225};
        static constexpr int32_t kStereoSpread = 31;

        for (int i = 0; i < 8; ++i) {
            mCombSizeL[i] = std::min(kMaxCombSize - 1, std::max(64, static_cast<int32_t>(kCombLengths[i] * scale)));
            mCombSizeR[i] = std::min(kMaxCombSize - 1, std::max(64, static_cast<int32_t>((kCombLengths[i] + kStereoSpread) * scale)));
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
        reset();
    }

    void reset() noexcept {
        mPreDelayBufL.fill(0.0f);
        mPreDelayBufR.fill(0.0f);
        mPreDelayWriteIdx = 0;
        for (auto& buf : mCombBufL) buf.fill(0.0f);
        for (auto& buf : mCombBufR) buf.fill(0.0f);
        for (auto& buf : mApBufL) buf.fill(0.0f);
        for (auto& buf : mApBufR) buf.fill(0.0f);
        mCombFilterL.fill(0.0f);
        mCombFilterR.fill(0.0f);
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
        // 0.0 = mono, 1.0 = natural stereo, 1.65 = wide L/R center-carved pro vocal reverb
        mStereoWidth.store(clampFloat(width, 0.0f, 2.0f), std::memory_order_relaxed);
    }

    float getRoomSize() const noexcept { return mRoomSize.load(std::memory_order_relaxed); }
    float getDamping() const noexcept { return mDamp.load(std::memory_order_relaxed); }
    float getPreDelayMs() const noexcept { return mPreDelayMs.load(std::memory_order_relaxed); }
    float getStereoWidth() const noexcept { return mStereoWidth.load(std::memory_order_relaxed); }

    void processAccumulate(const float* inL, const float* inR,
                           float* outL, float* outR, int32_t numFrames) noexcept {
        const float feedback = 0.70f + mRoomSize.load(std::memory_order_relaxed) * 0.25f;
        const float damp1 = mDamp.load(std::memory_order_relaxed);
        const float damp2 = 1.0f - damp1;
        const int32_t preDelaySamples = std::min(
            kMaxPreDelaySamples - 1,
            std::max(0, static_cast<int32_t>((mPreDelayMs.load(std::memory_order_relaxed) * 0.001f) * mSampleRate))
        );
        const float width = mStereoWidth.load(std::memory_order_relaxed);
        // Carve center slightly when stereo width > 1.0 so dry mic stays dominant in Center
        const float centerCarve = clampFloat(1.0f - std::max(0.0f, width - 1.0f) * 0.42f, 0.35f, 1.0f);

        constexpr float kInputGain = 0.016f;
        constexpr float kWetScale = 1.15f;

        for (int32_t n = 0; n < numFrames; ++n) {
            // 1. Pre-delay buffer (separates dry vocal center from L/R reverb bloom)
            mPreDelayBufL[mPreDelayWriteIdx] = inL[n];
            mPreDelayBufR[mPreDelayWriteIdx] = inR[n];
            int32_t readPd = mPreDelayWriteIdx - preDelaySamples;
            if (readPd < 0) readPd += kMaxPreDelaySamples;
            const float pdL = mPreDelayBufL[readPd];
            const float pdR = mPreDelayBufR[readPd];
            mPreDelayWriteIdx = (mPreDelayWriteIdx + 1 >= kMaxPreDelaySamples) ? 0 : mPreDelayWriteIdx + 1;

            const float inputL = (pdL * 0.7f + pdR * 0.3f) * kInputGain;
            const float inputR = (pdR * 0.7f + pdL * 0.3f) * kInputGain;
            float accL = 0.0f;
            float accR = 0.0f;

            for (int c = 0; c < 8; ++c) {
                const int32_t idxL = mCombIdxL[c];
                const float outCombL = mCombBufL[c][idxL];
                mCombFilterL[c] = flushDenormal(outCombL * damp2 + mCombFilterL[c] * damp1);
                mCombBufL[c][idxL] = inputL + mCombFilterL[c] * feedback;
                mCombIdxL[c] = (idxL + 1 >= mCombSizeL[c]) ? 0 : idxL + 1;
                accL += outCombL;

                const int32_t idxR = mCombIdxR[c];
                const float outCombR = mCombBufR[c][idxR];
                mCombFilterR[c] = flushDenormal(outCombR * damp2 + mCombFilterR[c] * damp1);
                mCombBufR[c][idxR] = inputR + mCombFilterR[c] * feedback;
                mCombIdxR[c] = (idxR + 1 >= mCombSizeR[c]) ? 0 : idxR + 1;
                accR += outCombR;
            }

            for (int a = 0; a < 4; ++a) {
                const int32_t idxL = mApIdxL[a];
                const float bufOutL = mApBufL[a][idxL];
                const float newL = -accL + bufOutL;
                mApBufL[a][idxL] = flushDenormal(accL + bufOutL * 0.5f);
                mApIdxL[a] = (idxL + 1 >= mApSizeL[a]) ? 0 : idxL + 1;
                accL = newL;

                const int32_t idxR = mApIdxR[a];
                const float bufOutR = mApBufR[a][idxR];
                const float newR = -accR + bufOutR;
                mApBufR[a][idxR] = flushDenormal(accR + bufOutR * 0.5f);
                mApIdxR[a] = (idxR + 1 >= mApSizeR[a]) ? 0 : idxR + 1;
                accR = newR;
            }

            // 2. Mid/Side Stereo Widening Matrix (Center Mic clear, Reverb wide Left & Right)
            const float mid = 0.5f * (accL + accR) * centerCarve;
            const float side = 0.5f * (accL - accR) * width;
            outL[n] += (mid + side) * kWetScale;
            outR[n] += (mid - side) * kWetScale;
        }
    }

private:
    static constexpr int32_t kMaxPreDelaySamples = 8192;
    static constexpr int32_t kMaxCombSize = 4096;
    static constexpr int32_t kMaxAllpassSize = 1536;

    float mSampleRate{48000.0f};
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
    std::atomic<float> mStereoWidth{1.60f};
};

/**
 * Stereo Studio Delay with cross-feedback and warm high-cut damping.
 */
class StereoDelay {
public:
    void prepare(float sampleRate) {
        mSampleRate = sampleRate;
        mDelaySamplesL = std::min(kMaxDelaySamples - 1, static_cast<int32_t>(0.265f * mSampleRate));
        mDelaySamplesR = std::min(kMaxDelaySamples - 1, static_cast<int32_t>(0.345f * mSampleRate));
        reset();
    }

    void reset() noexcept {
        mBufL.fill(0.0f);
        mBufR.fill(0.0f);
        mWriteIdx = 0;
        mDampStateL = 0.0f;
        mDampStateR = 0.0f;
    }

    void setFeedback(float fb) noexcept {
        mFeedback.store(clampFloat(fb, 0.0f, 0.72f), std::memory_order_relaxed);
    }

    void processAccumulate(const float* inL, const float* inR,
                           float* outL, float* outR, int32_t numFrames) noexcept {
        const float fb = mFeedback.load(std::memory_order_relaxed);
        constexpr float kDamp = 0.35f;

        for (int32_t i = 0; i < numFrames; ++i) {
            int32_t readL = mWriteIdx - mDelaySamplesL;
            if (readL < 0) readL += kMaxDelaySamples;

            int32_t readR = mWriteIdx - mDelaySamplesR;
            if (readR < 0) readR += kMaxDelaySamples;

            const float delayedL = mBufL[readL];
            const float delayedR = mBufR[readR];

            mDampStateL = flushDenormal(mDampStateL + kDamp * (delayedL - mDampStateL));
            mDampStateR = flushDenormal(mDampStateR + kDamp * (delayedR - mDampStateR));

            // Gentle ping-pong cross-feed for spacious stereo echo
            mBufL[mWriteIdx] = inL[i] + mDampStateR * fb;
            mBufR[mWriteIdx] = inR[i] + mDampStateL * fb;

            outL[i] += delayedL * 0.75f;
            outR[i] += delayedR * 0.75f;

            mWriteIdx = (mWriteIdx + 1 >= kMaxDelaySamples) ? 0 : mWriteIdx + 1;
        }
    }

private:
    static constexpr int32_t kMaxDelaySamples = 65536;
    std::array<float, kMaxDelaySamples> mBufL{};
    std::array<float, kMaxDelaySamples> mBufR{};
    float mSampleRate{48000.0f};
    int32_t mDelaySamplesL{12720};
    int32_t mDelaySamplesR{16560};
    int32_t mWriteIdx{0};
    float mDampStateL{0.0f};
    float mDampStateR{0.0f};
    std::atomic<float> mFeedback{0.34f};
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
