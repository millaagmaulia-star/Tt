#pragma once

#include "AudioEffect.h"
#include <array>
#include <atomic>
#include <cmath>
#include <cstdint>

namespace rsplive {

/**
 * Glitch-free Dual-Head Hann-Windowed Circular Delay Pitch Shifter.
 * Zero dynamic allocation; constant-energy crossfade between two rotating taps.
 */
class DualHeadPitchShifter {
public:
    void prepare(float sampleRate) noexcept {
        mSampleRate = std::max(8000.0f, sampleRate);
        mWindowSamples = clampFloat(mSampleRate * 0.024f, 512.0f, 2048.0f);
        reset();
    }

    void reset() noexcept {
        mBuf.fill(0.0f);
        mWriteIdx = 0;
        mPhase = 0.0f;
    }

    inline float processSample(float input, float pitchRatio) noexcept {
        const float ratio = clampFloat(pitchRatio, 0.45f, 2.05f);
        mBuf[mWriteIdx] = flushDenormal(input);

        const float phaseA = mPhase;
        float phaseB = mPhase + 0.5f;
        if (phaseB >= 1.0f) phaseB -= 1.0f;

        const float delayA = phaseA * mWindowSamples;
        const float delayB = phaseB * mWindowSamples;

        const float tapA = readInterpolated(delayA);
        const float tapB = readInterpolated(delayB);

        const float winA = 0.5f * (1.0f - std::cos(2.0f * kPi * phaseA));
        const float winB = 0.5f * (1.0f - std::cos(2.0f * kPi * phaseB));

        mPhase += (1.0f - ratio) / mWindowSamples;
        while (mPhase < 0.0f) mPhase += 1.0f;
        while (mPhase >= 1.0f) mPhase -= 1.0f;

        mWriteIdx = (mWriteIdx + 1) & kMask;
        return flushDenormal(tapA * winA + tapB * winB);
    }

private:
    static constexpr int32_t kBufSize = 4096;
    static constexpr int32_t kMask = kBufSize - 1;

    inline float readInterpolated(float delaySamples) const noexcept {
        const float d = clampFloat(delaySamples, 1.0f, static_cast<float>(kBufSize - 4));
        const int32_t dInt = static_cast<int32_t>(d);
        const float frac = d - static_cast<float>(dInt);
        const int32_t idx0 = (mWriteIdx - dInt) & kMask;
        const int32_t idx1 = (idx0 - 1) & kMask;
        return mBuf[idx0] + frac * (mBuf[idx1] - mBuf[idx0]);
    }

    std::array<float, kBufSize> mBuf{};
    int32_t mWriteIdx{0};
    float mPhase{0.0f};
    float mSampleRate{48000.0f};
    float mWindowSamples{1152.0f};
};

/**
 * TC-Helicon Inspired Real-Time Vocal FX Processor:
 *  - Pad 1: AUTO TONE   (AMDF pitch detection + musical scale quantization)
 *  - Pad 2: SUPER HARM  (Dual stereo musical harmony voices: +3rd Left, +5th/-4th Right)
 *  - Pad 3: DOUBLER     (Stereo ±11 cents + Haas 13ms/21ms studio thickening)
 *  - Pad 4: DEEP OCT    (Warm -12 semitone sub-octave vocal body)
 *  - Pad 5: RADIO FX    (Bandpass 480Hz-2.6kHz + warm stage megaphone saturation)
 *  - Pad 6: NATURAL     (Clears all character/pitch pads -> pure studio mic)
 */
class TcVocalFxProcessor {
public:
    void prepare(float sampleRate) noexcept {
        mSampleRate = std::max(8000.0f, sampleRate);
        mAutoTuneShifter.prepare(mSampleRate);
        mHarmShifterL.prepare(mSampleRate);
        mHarmShifterR.prepare(mSampleRate);
        mDoublerShifterL.prepare(mSampleRate);
        mDoublerShifterR.prepare(mSampleRate);
        mOctaveShifter.prepare(mSampleRate);

        mHarmHpf.configure(BiquadFilter::Type::HighPass, mSampleRate, 260.0f, 0.707f);
        mHarmLpf.configure(BiquadFilter::Type::LowPass, mSampleRate, 6200.0f, 0.707f);
        mOctLpf.configure(BiquadFilter::Type::LowPass, mSampleRate, 1800.0f, 0.707f);
        mMegaHpf.configure(BiquadFilter::Type::HighPass, mSampleRate, 480.0f, 0.85f);
        mMegaLpf.configure(BiquadFilter::Type::LowPass, mSampleRate, 2650.0f, 0.85f);

        mHarmDelayL = std::min(kDelayBufSize - 2, std::max(1, static_cast<int32_t>(0.011f * mSampleRate)));
        mHarmDelayR = std::min(kDelayBufSize - 2, std::max(1, static_cast<int32_t>(0.017f * mSampleRate)));
        mDblDelayL = std::min(kDelayBufSize - 2, std::max(1, static_cast<int32_t>(0.013f * mSampleRate)));
        mDblDelayR = std::min(kDelayBufSize - 2, std::max(1, static_cast<int32_t>(0.021f * mSampleRate)));
        reset();
    }

    void reset() noexcept {
        mAutoTuneShifter.reset();
        mHarmShifterL.reset();
        mHarmShifterR.reset();
        mDoublerShifterL.reset();
        mDoublerShifterR.reset();
        mOctaveShifter.reset();
        mHarmHpf.reset();
        mHarmLpf.reset();
        mOctLpf.reset();
        mMegaHpf.reset();
        mMegaLpf.reset();
        mAnalysisBuf.fill(0.0f);
        mHarmBufL.fill(0.0f);
        mHarmBufR.fill(0.0f);
        mDblBufL.fill(0.0f);
        mDblBufR.fill(0.0f);
        mAnalysisIdx = 0;
        mFramesSincePitch = 0;
        mDelayWriteIdx = 0;
        mTargetAutoRatio = 1.0f;
        mSmoothedAutoRatio = 1.0f;
    }

    void setFlags(bool autoTune, bool superHarmony, bool doubler,
                  bool deepOctave, bool megaphone) noexcept {
        mAutoTune.store(autoTune, std::memory_order_relaxed);
        mSuperHarmony.store(superHarmony, std::memory_order_relaxed);
        mDoubler.store(doubler, std::memory_order_relaxed);
        mDeepOctave.store(deepOctave, std::memory_order_relaxed);
        mMegaphone.store(megaphone, std::memory_order_relaxed);
    }

    void setMusicalScale(int32_t keyRoot, int32_t scaleMode, float fxMix) noexcept {
        mKeyRoot.store(((keyRoot % 12) + 12) % 12, std::memory_order_relaxed);
        mScaleMode.store(clampInt(scaleMode, 0, 2), std::memory_order_relaxed);
        mFxMix.store(clampFloat(fxMix, 0.0f, 1.0f), std::memory_order_relaxed);
    }

    bool isAnyFxActive() const noexcept {
        return mAutoTune.load(std::memory_order_relaxed) ||
               mSuperHarmony.load(std::memory_order_relaxed) ||
               mDoubler.load(std::memory_order_relaxed) ||
               mDeepOctave.load(std::memory_order_relaxed) ||
               mMegaphone.load(std::memory_order_relaxed);
    }

    void processStereo(float* left, float* right, int32_t numFrames) noexcept {
        const bool useAutoTune = mAutoTune.load(std::memory_order_relaxed);
        const bool useHarm = mSuperHarmony.load(std::memory_order_relaxed);
        const bool useDoubler = mDoubler.load(std::memory_order_relaxed);
        const bool useOctave = mDeepOctave.load(std::memory_order_relaxed);
        const bool useMega = mMegaphone.load(std::memory_order_relaxed);

        if (!useAutoTune && !useHarm && !useDoubler && !useOctave && !useMega) {
            return;
        }

        const int32_t keyRoot = mKeyRoot.load(std::memory_order_relaxed);
        const int32_t scaleMode = mScaleMode.load(std::memory_order_relaxed);
        const float fxMix = mFxMix.load(std::memory_order_relaxed);

        // Musical Harmony intervals: +3rd (Major +4 or Minor +3) & +5th (+7)
        const float thirdSemis = (scaleMode == 1) ? 3.0f : 4.0f;
        const float harmRatioL = std::pow(2.0f, thirdSemis / 12.0f);
        const float harmRatioR = std::pow(2.0f, 7.0f / 12.0f);

        constexpr float kDblRatioL = 1.00637f; // +11 cents
        constexpr float kDblRatioR = 0.99367f; // -11 cents
        constexpr float kOctRatio = 0.50f;     // -12 semitones

        for (int32_t i = 0; i < numFrames; ++i) {
            const float monoIn = 0.5f * (left[i] + right[i]);

            // Update pitch analysis ring buffer when Auto-Tone is active
            mAnalysisBuf[mAnalysisIdx] = monoIn;
            mAnalysisIdx = (mAnalysisIdx + 1) & kAnalysisMask;
            if (useAutoTune && (++mFramesSincePitch >= 256)) {
                mFramesSincePitch = 0;
                mTargetAutoRatio = estimatePitchCorrectionRatio(keyRoot, scaleMode);
            }
            mSmoothedAutoRatio += 0.012f * (mTargetAutoRatio - mSmoothedAutoRatio);

            // 1. Lead Voice (either crisp Auto-Tuned or natural dry)
            float leadL = left[i];
            float leadR = right[i];
            if (useAutoTune) {
                const float tuned = mAutoTuneShifter.processSample(monoIn, mSmoothedAutoRatio);
                // Blend 82% tuned + 18% natural body so consonants stay intelligible
                const float autoBlend = tuned * 0.82f + monoIn * 0.18f;
                leadL = autoBlend;
                leadR = autoBlend;
            }

            // 2. Megaphone / Radio character (shapes lead if enabled)
            if (useMega) {
                float mL = mMegaHpf.processLeft(leadL);
                float mR = mMegaHpf.processRight(leadR);
                mL = mMegaLpf.processLeft(mL);
                mR = mMegaLpf.processRight(mR);
                leadL = std::tanh(mL * 2.1f) * 0.85f;
                leadR = std::tanh(mR * 2.1f) * 0.85f;
            }

            float outL = leadL;
            float outR = leadR;
            const float leadMono = 0.5f * (leadL + leadR);

            // 3. TC-Helicon Super Harmony (Dual stereo musical voices placed Left & Right)
            if (useHarm) {
                const float rawH1 = mHarmShifterL.processSample(leadMono, harmRatioL);
                const float rawH2 = mHarmShifterR.processSample(leadMono, harmRatioR);
                const float cleanH1 = mHarmLpf.processLeft(mHarmHpf.processLeft(rawH1));
                const float cleanH2 = mHarmLpf.processRight(mHarmHpf.processRight(rawH2));

                mHarmBufL[mDelayWriteIdx] = cleanH1;
                mHarmBufR[mDelayWriteIdx] = cleanH2;
                const float delH1 = mHarmBufL[(mDelayWriteIdx - mHarmDelayL) & kDelayMask];
                const float delH2 = mHarmBufR[(mDelayWriteIdx - mHarmDelayR) & kDelayMask];

                const float harmLevel = 0.56f * fxMix;
                // Pan Voice 1 (+3rd) strongly Left, Voice 2 (+5th) strongly Right; lead stays Center
                outL += (delH1 * 0.80f + delH2 * 0.25f) * harmLevel;
                outR += (delH2 * 0.80f + delH1 * 0.25f) * harmLevel;
            }

            // 4. Stereo Vocal Doubler (±11 cents + Haas spread)
            if (useDoubler) {
                const float dL = mDoublerShifterL.processSample(leadMono, kDblRatioL);
                const float dR = mDoublerShifterR.processSample(leadMono, kDblRatioR);
                mDblBufL[mDelayWriteIdx] = dL;
                mDblBufR[mDelayWriteIdx] = dR;
                const float delDL = mDblBufL[(mDelayWriteIdx - mDblDelayL) & kDelayMask];
                const float delDR = mDblBufR[(mDelayWriteIdx - mDblDelayR) & kDelayMask];
                const float dblLevel = 0.45f * fxMix;
                outL += delDL * dblLevel;
                outR += delDR * dblLevel;
            }

            // 5. Sub-Octave Deep Voice (-12 semitones, Center warm body)
            if (useOctave) {
                const float sub = mOctLpf.processLeft(mOctaveShifter.processSample(leadMono, kOctRatio));
                const float octLevel = 0.48f * fxMix;
                outL += sub * octLevel;
                outR += sub * octLevel;
            }

            mDelayWriteIdx = (mDelayWriteIdx + 1) & kDelayMask;
            left[i] = flushDenormal(outL);
            right[i] = flushDenormal(outR);
        }
    }

private:
    static constexpr int32_t kAnalysisSize = 1024;
    static constexpr int32_t kAnalysisMask = kAnalysisSize - 1;
    static constexpr int32_t kDelayBufSize = 2048;
    static constexpr int32_t kDelayMask = kDelayBufSize - 1;

    static inline int32_t clampInt(int32_t v, int32_t lo, int32_t hi) noexcept {
        return std::max(lo, std::min(hi, v));
    }

    float estimatePitchCorrectionRatio(int32_t keyRoot, int32_t scaleMode) const noexcept {
        // Compute energy over last 512 samples
        float energy = 0.0f;
        for (int32_t i = 0; i < 512; ++i) {
            const float s = mAnalysisBuf[(mAnalysisIdx - 1 - i) & kAnalysisMask];
            energy += s * s;
        }
        const float rms = std::sqrt(energy / 512.0f);
        if (rms < 0.012f) {
            return 1.0f; // Silence/breath: stay neutral
        }

        const int32_t minLag = std::max(40, static_cast<int32_t>(mSampleRate / 620.0f));
        const int32_t maxLag = std::min(680, static_cast<int32_t>(mSampleRate / 78.0f));
        if (maxLag <= minLag) return 1.0f;

        float bestNorm = 10.0f;
        int32_t bestLag = 0;

        // Coarse search (step 2 for ultra-low CPU) + fine refine
        for (int32_t lag = minLag; lag <= maxLag; lag += 2) {
            float diffSum = 0.0f;
            float magSum = 1e-5f;
            for (int32_t j = 0; j < 256; j += 2) {
                const float a = mAnalysisBuf[(mAnalysisIdx - 1 - j) & kAnalysisMask];
                const float b = mAnalysisBuf[(mAnalysisIdx - 1 - j - lag) & kAnalysisMask];
                diffSum += std::fabs(a - b);
                magSum += std::fabs(a) + std::fabs(b);
            }
            const float norm = diffSum / magSum;
            if (norm < bestNorm) {
                bestNorm = norm;
                bestLag = lag;
            }
        }

        if (bestLag <= 0 || bestNorm > 0.34f) {
            return 1.0f;
        }

        // Refine around bestLag ± 1
        int32_t refinedLag = bestLag;
        for (int32_t lag = std::max(minLag, bestLag - 1); lag <= std::min(maxLag, bestLag + 1); ++lag) {
            float diffSum = 0.0f;
            float magSum = 1e-5f;
            for (int32_t j = 0; j < 256; ++j) {
                const float a = mAnalysisBuf[(mAnalysisIdx - 1 - j) & kAnalysisMask];
                const float b = mAnalysisBuf[(mAnalysisIdx - 1 - j - lag) & kAnalysisMask];
                diffSum += std::fabs(a - b);
                magSum += std::fabs(a) + std::fabs(b);
            }
            const float norm = diffSum / magSum;
            if (norm < bestNorm) {
                bestNorm = norm;
                refinedLag = lag;
            }
        }

        const float detectedHz = mSampleRate / static_cast<float>(refinedLag);
        const float detectedMidi = 69.0f + 12.0f * std::log2(detectedHz / 440.0f);

        // Quantize to selected musical scale
        static constexpr int32_t kMajorScale[7] = {0, 2, 4, 5, 7, 9, 11};
        static constexpr int32_t kMinorScale[7] = {0, 2, 3, 5, 7, 8, 10};

        float targetMidi = std::round(detectedMidi);
        if (scaleMode != 2) { // Major or Minor scale snap
            const int32_t* scale = (scaleMode == 1) ? kMinorScale : kMajorScale;
            const int32_t baseOctave = static_cast<int32_t>(std::floor(detectedMidi / 12.0f)) * 12;
            float minDist = 100.0f;
            for (int32_t octShift = -12; octShift <= 12; octShift += 12) {
                for (int32_t s = 0; s < 7; ++s) {
                    const float cand = static_cast<float>(baseOctave + octShift + keyRoot + scale[s]);
                    const float d = std::fabs(cand - detectedMidi);
                    if (d < minDist) {
                        minDist = d;
                        targetMidi = cand;
                    }
                }
            }
        }

        const float ratio = std::pow(2.0f, (targetMidi - detectedMidi) / 12.0f);
        return clampFloat(ratio, 0.78f, 1.28f);
    }

    float mSampleRate{48000.0f};
    DualHeadPitchShifter mAutoTuneShifter;
    DualHeadPitchShifter mHarmShifterL;
    DualHeadPitchShifter mHarmShifterR;
    DualHeadPitchShifter mDoublerShifterL;
    DualHeadPitchShifter mDoublerShifterR;
    DualHeadPitchShifter mOctaveShifter;

    BiquadFilter mHarmHpf;
    BiquadFilter mHarmLpf;
    BiquadFilter mOctLpf;
    BiquadFilter mMegaHpf;
    BiquadFilter mMegaLpf;

    std::array<float, kAnalysisSize> mAnalysisBuf{};
    int32_t mAnalysisIdx{0};
    int32_t mFramesSincePitch{0};
    float mTargetAutoRatio{1.0f};
    float mSmoothedAutoRatio{1.0f};

    std::array<float, kDelayBufSize> mHarmBufL{};
    std::array<float, kDelayBufSize> mHarmBufR{};
    std::array<float, kDelayBufSize> mDblBufL{};
    std::array<float, kDelayBufSize> mDblBufR{};
    int32_t mDelayWriteIdx{0};
    int32_t mHarmDelayL{528};
    int32_t mHarmDelayR{816};
    int32_t mDblDelayL{624};
    int32_t mDblDelayR{1008};

    std::atomic<bool> mAutoTune{false};
    std::atomic<bool> mSuperHarmony{false};
    std::atomic<bool> mDoubler{false};
    std::atomic<bool> mDeepOctave{false};
    std::atomic<bool> mMegaphone{false};
    std::atomic<int32_t> mKeyRoot{0};
    std::atomic<int32_t> mScaleMode{0};
    std::atomic<float> mFxMix{0.72f};
};

} // namespace rsplive
