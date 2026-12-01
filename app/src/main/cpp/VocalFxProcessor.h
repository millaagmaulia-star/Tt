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
 * Zero-Allocation Real-Time FFT + Chromagram Auto-Key Detector on Channel 3 (C3 BGM APP).
 * Downsamples C3 by 4x (~12 kHz) into a 2048-point Radix-2 FFT (~5.8 Hz resolution),
 * builds a 12-bin Chromagram, correlates against Krumhansl-Schmuckler Major/Minor profiles,
 * and applies >= 2.2s smoothing + hysteresis so key detection stays rock-solid.
 */
class AutoKeyDetector {
public:
    void prepare(float sampleRate) noexcept {
        mSampleRate = std::max(8000.0f, sampleRate);
        mDecimRate = mSampleRate / static_cast<float>(kDecimFactor);

        // Precompute Hann window
        for (int32_t i = 0; i < kFftSize; ++i) {
            mWindow[i] = 0.5f * (1.0f - std::cos((2.0f * kPi * static_cast<float>(i)) /
                                                 static_cast<float>(kFftSize - 1)));
        }

        // Precompute bit-reversal indices (log2(2048) = 11)
        for (int32_t i = 0; i < kFftSize; ++i) {
            int32_t rev = 0;
            int32_t val = i;
            for (int b = 0; b < 11; ++b) {
                rev = (rev << 1) | (val & 1);
                val >>= 1;
            }
            mBitRev[i] = rev;
        }

        // Precompute twiddle factors for radix-2 stages
        for (int32_t i = 0; i < kFftSize / 2; ++i) {
            const float angle = -2.0f * kPi * static_cast<float>(i) / static_cast<float>(kFftSize);
            mCosTable[i] = std::cos(angle);
            mSinTable[i] = std::sin(angle);
        }

        reset();
    }

    void reset() noexcept {
        mDecimRing.fill(0.0f);
        mSmoothedChroma.fill(0.0f);
        mDecimWriteIdx = 0;
        mDecimCounter = 0;
        mHopCounter = 0;
        mHoldFrames = 0;
        mCandidateKey = 0;
        mDetectedKeyCode.store(-1, std::memory_order_relaxed);
    }

    void pushStereo(const float* inL, const float* inR, int32_t numFrames) noexcept {
        for (int32_t i = 0; i < numFrames; ++i) {
            const float mono = 0.5f * (inL[i] + inR[i]);
            mDecimAccum += mono;
            if (++mDecimCounter >= kDecimFactor) {
                const float avg = mDecimAccum * (1.0f / static_cast<float>(kDecimFactor));
                mDecimAccum = 0.0f;
                mDecimCounter = 0;

                mDecimRing[mDecimWriteIdx] = avg;
                mDecimWriteIdx = (mDecimWriteIdx + 1) & kFftMask;

                if (++mHopCounter >= kHopSize) {
                    mHopCounter = 0;
                    analyzeFftFrame();
                }
            }
        }
    }

    // Encodes detected key as (scaleMode * 12 + keyRoot), or -1 if C3 is silent
    int32_t getDetectedKeyCode() const noexcept {
        return mDetectedKeyCode.load(std::memory_order_relaxed);
    }

private:
    static constexpr int32_t kDecimFactor = 4;
    static constexpr int32_t kFftSize = 2048;
    static constexpr int32_t kFftMask = kFftSize - 1;
    static constexpr int32_t kHopSize = 512; // ~42.6ms hop @ 12kHz

    void analyzeFftFrame() noexcept {
        // Compute frame RMS energy to ignore silence
        float energy = 0.0f;
        for (int32_t i = 0; i < kFftSize; ++i) {
            const float s = mDecimRing[(mDecimWriteIdx + i) & kFftMask];
            energy += s * s;
            const int32_t r = mBitRev[i];
            mReal[r] = s * mWindow[i];
            mImag[r] = 0.0f;
        }
        const float rms = std::sqrt(energy / static_cast<float>(kFftSize));
        if (rms < 0.004f) {
            return;
        }

        // In-place Cooley-Tukey Radix-2 FFT
        for (int32_t len = 2; len <= kFftSize; len <<= 1) {
            const int32_t half = len >> 1;
            const int32_t tableStep = kFftSize / len;
            for (int32_t i = 0; i < kFftSize; i += len) {
                for (int32_t j = 0; j < half; ++j) {
                    const float cosW = mCosTable[j * tableStep];
                    const float sinW = mSinTable[j * tableStep];
                    const int32_t evenIdx = i + j;
                    const int32_t oddIdx = evenIdx + half;
                    const float tr = mReal[oddIdx] * cosW - mImag[oddIdx] * sinW;
                    const float ti = mReal[oddIdx] * sinW + mImag[oddIdx] * cosW;
                    mReal[oddIdx] = mReal[evenIdx] - tr;
                    mImag[oddIdx] = mImag[evenIdx] - ti;
                    mReal[evenIdx] += tr;
                    mImag[evenIdx] += ti;
                }
            }
        }

        // Accumulate Chromagram over 75 Hz .. 1350 Hz musical fundamental/harmonic band
        std::array<float, 12> instantChroma{};
        const float binHz = mDecimRate / static_cast<float>(kFftSize);
        const int32_t minBin = std::max(2, static_cast<int32_t>(75.0f / binHz));
        const int32_t maxBin = std::min(kFftSize / 2 - 1, static_cast<int32_t>(1350.0f / binHz));

        for (int32_t b = minBin; b <= maxBin; ++b) {
            const float mag = std::sqrt(mReal[b] * mReal[b] + mImag[b] * mImag[b]);
            if (mag < 1e-4f) continue;
            const float freq = static_cast<float>(b) * binHz;
            const float midi = 69.0f + 12.0f * std::log2(freq / 440.0f);
            const int32_t pc = ((static_cast<int32_t>(std::round(midi)) % 12) + 12) % 12;
            instantChroma[pc] += mag;
        }

        // Normalize instantaneous chroma
        float chromaSum = 1e-6f;
        for (float v : instantChroma) chromaSum += v;
        for (float& v : instantChroma) v /= chromaSum;

        // Exponential chroma smoothing (~2.5s time constant @ ~23.4 Hz hop rate -> alpha ~ 0.017)
        constexpr float kChromaAlpha = 0.017f;
        for (int32_t p = 0; p < 12; ++p) {
            mSmoothedChroma[p] += kChromaAlpha * (instantChroma[p] - mSmoothedChroma[p]);
        }

        // Krumhansl-Schmuckler Major & Minor profiles
        static constexpr float kMajorProfile[12] = {
            6.35f, 2.23f, 3.48f, 2.33f, 4.38f, 4.09f, 2.52f, 5.19f, 2.39f, 3.66f, 2.29f, 2.88f
        };
        static constexpr float kMinorProfile[12] = {
            6.33f, 2.68f, 3.52f, 5.38f, 2.60f, 3.53f, 2.54f, 4.75f, 3.98f, 2.69f, 3.34f, 3.17f
        };

        int32_t bestCode = 0;
        float bestScore = -1e9f;
        for (int32_t root = 0; root < 12; ++root) {
            float majScore = 0.0f;
            float minScore = 0.0f;
            for (int32_t p = 0; p < 12; ++p) {
                const float c = mSmoothedChroma[(root + p) % 12];
                majScore += c * kMajorProfile[p];
                minScore += c * kMinorProfile[p];
            }
            if (majScore > bestScore) {
                bestScore = majScore;
                bestCode = root; // scaleMode = 0 (Major)
            }
            if (minScore > bestScore) {
                bestScore = minScore;
                bestCode = 12 + root; // scaleMode = 1 (Minor)
            }
        }

        const int32_t current = mDetectedKeyCode.load(std::memory_order_relaxed);
        if (current < 0) {
            mCandidateKey = bestCode;
            mHoldFrames = 0;
            mDetectedKeyCode.store(bestCode, std::memory_order_relaxed);
            return;
        }

        // >= 2.2 seconds hysteresis dwell (~52 hop frames) before switching detected key
        if (bestCode == mCandidateKey) {
            if (++mHoldFrames >= 52 && bestCode != current) {
                mDetectedKeyCode.store(bestCode, std::memory_order_relaxed);
            }
        } else {
            mCandidateKey = bestCode;
            mHoldFrames = 0;
        }
    }

    float mSampleRate{48000.0f};
    float mDecimRate{12000.0f};
    float mDecimAccum{0.0f};
    int32_t mDecimCounter{0};
    int32_t mDecimWriteIdx{0};
    int32_t mHopCounter{0};
    int32_t mCandidateKey{0};
    int32_t mHoldFrames{0};
    std::atomic<int32_t> mDetectedKeyCode{-1};

    std::array<float, kFftSize> mDecimRing{};
    std::array<float, kFftSize> mWindow{};
    std::array<int32_t, kFftSize> mBitRev{};
    std::array<float, kFftSize / 2> mCosTable{};
    std::array<float, kFftSize / 2> mSinTable{};
    std::array<float, kFftSize> mReal{};
    std::array<float, kFftSize> mImag{};
    std::array<float, 12> mSmoothedChroma{};
};

/**
 * TC-Helicon Inspired Real-Time Vocal FX Processor:
 *  - Pad 1: AUTO TONE   (AMDF pitch detection + musical scale quantization synced to AutoKeyDetector)
 *  - Pad 2: SUPER HARM  (Dual-Voice Pitch Shifter +4 semitones & -5 semitones, 40% Wet/Dry mix)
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
        mHarmShifterUp4.prepare(mSampleRate);
        mHarmShifterDown5.prepare(mSampleRate);
        mDoublerShifterL.prepare(mSampleRate);
        mDoublerShifterR.prepare(mSampleRate);
        mOctaveShifter.prepare(mSampleRate);

        mHarmHpf.configure(BiquadFilter::Type::HighPass, mSampleRate, 220.0f, 0.707f);
        mHarmLpf.configure(BiquadFilter::Type::LowPass, mSampleRate, 6200.0f, 0.707f);
        mOctLpf.configure(BiquadFilter::Type::LowPass, mSampleRate, 1800.0f, 0.707f);
        mMegaHpf.configure(BiquadFilter::Type::HighPass, mSampleRate, 480.0f, 0.85f);
        mMegaLpf.configure(BiquadFilter::Type::LowPass, mSampleRate, 2650.0f, 0.85f);

        mHarmDelayL = std::min(kDelayBufSize - 2, std::max(1, static_cast<int32_t>(0.011f * mSampleRate)));
        mHarmDelayR = std::min(kDelayBufSize - 2, std::max(1, static_cast<int32_t>(0.016f * mSampleRate)));
        mDblDelayL = std::min(kDelayBufSize - 2, std::max(1, static_cast<int32_t>(0.013f * mSampleRate)));
        mDblDelayR = std::min(kDelayBufSize - 2, std::max(1, static_cast<int32_t>(0.021f * mSampleRate)));
        reset();
    }

    void reset() noexcept {
        mAutoTuneShifter.reset();
        mHarmShifterUp4.reset();
        mHarmShifterDown5.reset();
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

    void setAutoKeyEnabled(bool enabled) noexcept {
        mAutoKeyEnabled.store(enabled, std::memory_order_relaxed);
    }

    void setMusicalScale(int32_t keyRoot, int32_t scaleMode, float fxMix) noexcept {
        mKeyRoot.store(((keyRoot % 12) + 12) % 12, std::memory_order_relaxed);
        mScaleMode.store(clampInt(scaleMode, 0, 2), std::memory_order_relaxed);
        mFxMix.store(clampFloat(fxMix, 0.0f, 1.0f), std::memory_order_relaxed);
    }

    void updateAutoDetectedKey(int32_t detectedKeyCode) noexcept {
        if (detectedKeyCode >= 0 && mAutoKeyEnabled.load(std::memory_order_relaxed)) {
            mAutoKeyRoot.store(detectedKeyCode % 12, std::memory_order_relaxed);
            mAutoScaleMode.store((detectedKeyCode >= 12) ? 1 : 0, std::memory_order_relaxed);
        }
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

        const bool autoKey = mAutoKeyEnabled.load(std::memory_order_relaxed);
        const int32_t keyRoot = autoKey ? mAutoKeyRoot.load(std::memory_order_relaxed)
                                        : mKeyRoot.load(std::memory_order_relaxed);
        const int32_t scaleMode = autoKey ? mAutoScaleMode.load(std::memory_order_relaxed)
                                          : mScaleMode.load(std::memory_order_relaxed);
        const float fxMix = mFxMix.load(std::memory_order_relaxed);

        // Dual-Voice Pitch Shifter (+4 semitone & -5 semitone)
        // Automatically refines +4 -> +3 if synced key is Minor for natural harmonic fit
        const float upperSemis = (scaleMode == 1) ? 3.0f : 4.0f;
        const float harmRatioUp4 = std::pow(2.0f, upperSemis / 12.0f);
        const float harmRatioDown5 = std::pow(2.0f, -5.0f / 12.0f);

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

            // 1. Lead Voice (Auto-Tuned to active Key/Scale or natural dry)
            float leadL = left[i];
            float leadR = right[i];
            if (useAutoTune) {
                const float tuned = mAutoTuneShifter.processSample(monoIn, mSmoothedAutoRatio);
                const float autoBlend = tuned * 0.84f + monoIn * 0.16f;
                leadL = autoBlend;
                leadR = autoBlend;
            }

            // 2. Radio FX character (Bandpass 480Hz-2.65kHz + warm overdrive)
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

            // 3. SUPER HARM: Dual-Voice (+4 semitone & -5 semitone) with crisp 40% Wet/Dry blend
            if (useHarm) {
                const float rawUp4 = mHarmShifterUp4.processSample(leadMono, harmRatioUp4);
                const float rawDown5 = mHarmShifterDown5.processSample(leadMono, harmRatioDown5);
                const float cleanUp4 = mHarmLpf.processLeft(mHarmHpf.processLeft(rawUp4));
                const float cleanDown5 = mHarmLpf.processRight(mHarmHpf.processRight(rawDown5));

                mHarmBufL[mDelayWriteIdx] = cleanUp4;
                mHarmBufR[mDelayWriteIdx] = cleanDown5;
                const float delUp4 = mHarmBufL[(mDelayWriteIdx - mHarmDelayL) & kDelayMask];
                const float delDown5 = mHarmBufR[(mDelayWriteIdx - mHarmDelayR) & kDelayMask];

                // 40% Wet / 60% Dry natural harmony balance
                const float wetRatio = 0.40f * clampFloat(fxMix / 0.72f, 0.4f, 1.35f);
                const float safeWet = clampFloat(wetRatio, 0.0f, 0.55f);
                const float dryWeight = 1.0f - safeWet * 0.35f;
                const float wetL = delUp4 * 0.75f + delDown5 * 0.25f;
                const float wetR = delDown5 * 0.75f + delUp4 * 0.25f;

                outL = leadL * dryWeight + wetL * safeWet * 1.15f;
                outR = leadR * dryWeight + wetR * safeWet * 1.15f;
            }

            // 4. Stereo Vocal Doubler (±11 cents + Haas spread)
            if (useDoubler) {
                const float dL = mDoublerShifterL.processSample(leadMono, kDblRatioL);
                const float dR = mDoublerShifterR.processSample(leadMono, kDblRatioR);
                mDblBufL[mDelayWriteIdx] = dL;
                mDblBufR[mDelayWriteIdx] = dR;
                const float delDL = mDblBufL[(mDelayWriteIdx - mDblDelayL) & kDelayMask];
                const float delDR = mDblBufR[(mDelayWriteIdx - mDblDelayR) & kDelayMask];
                const float dblLevel = 0.44f * fxMix;
                outL += delDL * dblLevel;
                outR += delDR * dblLevel;
            }

            // 5. Sub-Octave Deep Voice (-12 semitones)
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
        float energy = 0.0f;
        for (int32_t i = 0; i < 512; ++i) {
            const float s = mAnalysisBuf[(mAnalysisIdx - 1 - i) & kAnalysisMask];
            energy += s * s;
        }
        const float rms = std::sqrt(energy / 512.0f);
        if (rms < 0.012f) {
            return 1.0f;
        }

        const int32_t minLag = std::max(40, static_cast<int32_t>(mSampleRate / 620.0f));
        const int32_t maxLag = std::min(680, static_cast<int32_t>(mSampleRate / 78.0f));
        if (maxLag <= minLag) return 1.0f;

        float bestNorm = 10.0f;
        int32_t bestLag = 0;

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

        static constexpr int32_t kMajorScale[7] = {0, 2, 4, 5, 7, 9, 11};
        static constexpr int32_t kMinorScale[7] = {0, 2, 3, 5, 7, 8, 10};

        float targetMidi = std::round(detectedMidi);
        if (scaleMode != 2) {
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
    DualHeadPitchShifter mHarmShifterUp4;
    DualHeadPitchShifter mHarmShifterDown5;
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
    int32_t mHarmDelayR{768};
    int32_t mDblDelayL{624};
    int32_t mDblDelayR{1008};

    std::atomic<bool> mAutoTune{false};
    std::atomic<bool> mSuperHarmony{false};
    std::atomic<bool> mDoubler{false};
    std::atomic<bool> mDeepOctave{false};
    std::atomic<bool> mMegaphone{false};
    std::atomic<bool> mAutoKeyEnabled{true};
    std::atomic<int32_t> mKeyRoot{0};
    std::atomic<int32_t> mScaleMode{0};
    std::atomic<int32_t> mAutoKeyRoot{0};
    std::atomic<int32_t> mAutoScaleMode{0};
    std::atomic<float> mFxMix{0.72f};
};

} // namespace rsplive
