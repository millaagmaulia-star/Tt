#pragma once

#include "AudioEffect.h"
#include <array>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <vector>

namespace rsplive {

/**
 * Pre-loaded RAM Sample Pad Engine for zero-latency, zero-allocation playback.
 * Pads:
 *   0: Tepuk Tangan (Applause)
 *   1: Tawa (Laugh)
 *   2: Jingle (Bright Studio Chord)
 *   3: Airhorn (Stadium Dual-Detuned Brass Blast)
 *   4: Drum Roll (Snare Roll + Crash)
 *   5: Cheer (Crowd Roar & Fanfare)
 */
class SamplePadEngine {
public:
    static constexpr int32_t kNumPads = 6;

    void init(float sampleRate) {
        mSampleRate = std::max(8000.0f, sampleRate);
        synthesizeAllPads();
        for (int i = 0; i < kNumPads; ++i) {
            mPlayheads[i] = -1;
            mTriggerPending[i].store(false, std::memory_order_relaxed);
        }
    }

    void triggerPad(int32_t padIndex) noexcept {
        if (padIndex >= 0 && padIndex < kNumPads) {
            mTriggerPending[padIndex].store(true, std::memory_order_release);
        }
    }

    void setPadGain(float gain) noexcept {
        mMasterPadGain.store(clampFloat(gain, 0.0f, 1.5f), std::memory_order_relaxed);
    }

    /**
     * Load custom stereo interleaved PCM float buffer into RAM for a specific pad
     * (called from non-audio thread before triggering).
     */
    void loadCustomPadBuffer(int32_t padIndex, const float* stereoData, int32_t numFrames) {
        if (padIndex < 0 || padIndex >= kNumPads || !stereoData || numFrames <= 0) return;
        mPlayheads[padIndex] = -1;
        mPadBuffersL[padIndex].resize(static_cast<size_t>(numFrames));
        mPadBuffersR[padIndex].resize(static_cast<size_t>(numFrames));
        for (int32_t i = 0; i < numFrames; ++i) {
            mPadBuffersL[padIndex][i] = stereoData[i * 2];
            mPadBuffersR[padIndex][i] = stereoData[i * 2 + 1];
        }
    }

    void mixIntoMaster(float* masterL, float* masterR, int32_t numFrames) noexcept {
        const float padGain = mMasterPadGain.load(std::memory_order_relaxed);

        for (int p = 0; p < kNumPads; ++p) {
            if (mTriggerPending[p].exchange(false, std::memory_order_acquire)) {
                mPlayheads[p] = 0;
            }

            int32_t pos = mPlayheads[p];
            if (pos < 0) continue;

            const auto& bufL = mPadBuffersL[p];
            const auto& bufR = mPadBuffersR[p];
            const int32_t total = static_cast<int32_t>(bufL.size());

            for (int32_t i = 0; i < numFrames; ++i) {
                if (pos >= total) {
                    pos = -1;
                    break;
                }
                masterL[i] += bufL[pos] * padGain;
                masterR[i] += bufR[pos] * padGain;
                ++pos;
            }
            mPlayheads[p] = pos;
        }
    }

private:
    static float pseudoRandom(uint32_t& state) noexcept {
        state = state * 1664525u + 1013904223u;
        return static_cast<float>(static_cast<int32_t>(state)) / 2147483648.0f;
    }

    void synthesizeAllPads() {
        const float sr = mSampleRate;

        // 0: Tepuk Tangan (Applause - 1.6s dense handclap transients + stereo crowd texture)
        {
            const int32_t frames = static_cast<int32_t>(sr * 1.6f);
            mPadBuffersL[0].assign(frames, 0.0f);
            mPadBuffersR[0].assign(frames, 0.0f);
            uint32_t rng = 0x12345678u;
            BiquadFilter bpL, bpR;
            bpL.configure(BiquadFilter::Type::Peaking, sr, 1800.0f, 0.8f, 5.0f);
            bpR.configure(BiquadFilter::Type::Peaking, sr, 2100.0f, 0.8f, 5.0f);
            float lpL = 0.0f, lpR = 0.0f;
            for (int32_t i = 0; i < frames; ++i) {
                const float t = static_cast<float>(i) / sr;
                const float env = std::min(1.0f, t / 0.05f) * std::exp(-t * 1.7f);
                const float clapModL = 0.55f + 0.45f * std::sin(2.0f * kPi * 13.5f * t + std::sin(t * 27.0f));
                const float clapModR = 0.55f + 0.45f * std::cos(2.0f * kPi * 15.2f * t + std::cos(t * 31.0f));
                const float nL = pseudoRandom(rng);
                const float nR = pseudoRandom(rng);
                lpL = lpL * 0.45f + nL * 0.55f;
                lpR = lpR * 0.45f + nR * 0.55f;
                mPadBuffersL[0][i] = bpL.processLeft(lpL) * env * clapModL * 0.42f;
                mPadBuffersR[0][i] = bpR.processRight(lpR) * env * clapModR * 0.42f;
            }
        }

        // 1: Tawa (Laugh - 1.2s rhythmic "ha-ha-ha" formant bursts)
        {
            const int32_t frames = static_cast<int32_t>(sr * 1.2f);
            mPadBuffersL[1].assign(frames, 0.0f);
            mPadBuffersR[1].assign(frames, 0.0f);
            uint32_t rng = 0x87654321u;
            BiquadFilter formant;
            formant.configure(BiquadFilter::Type::Peaking, sr, 880.0f, 2.2f, 9.0f);
            for (int32_t i = 0; i < frames; ++i) {
                const float t = static_cast<float>(i) / sr;
                const float pulse = std::max(0.0f, std::sin(2.0f * kPi * 5.2f * t));
                const float env = std::pow(pulse, 1.4f) * std::exp(-t * 1.35f);
                const float pitch = 210.0f - 45.0f * t;
                const float voice = std::sin(2.0f * kPi * pitch * t) * 0.5f +
                                    std::sin(4.0f * kPi * pitch * t) * 0.25f +
                                    pseudoRandom(rng) * 0.35f;
                const float s = formant.processLeft(voice) * env * 0.36f;
                mPadBuffersL[1][i] = s * 0.95f;
                mPadBuffersR[1][i] = s * 1.05f;
            }
        }

        // 2: Jingle (Bright Studio Cmaj9 arpeggio chime - 1.4s)
        {
            const int32_t frames = static_cast<int32_t>(sr * 1.4f);
            mPadBuffersL[2].assign(frames, 0.0f);
            mPadBuffersR[2].assign(frames, 0.0f);
            constexpr float notes[4] = {523.25f, 659.25f, 783.99f, 1174.66f}; // C5, E5, G5, D6
            constexpr float starts[4] = {0.0f, 0.09f, 0.18f, 0.27f};
            for (int32_t i = 0; i < frames; ++i) {
                const float t = static_cast<float>(i) / sr;
                float sumL = 0.0f, sumR = 0.0f;
                for (int n = 0; n < 4; ++n) {
                    if (t >= starts[n]) {
                        const float dt = t - starts[n];
                        const float env = std::min(1.0f, dt / 0.008f) * std::exp(-dt * 3.1f);
                        const float tone = std::sin(2.0f * kPi * notes[n] * dt) * 0.7f +
                                           std::sin(4.0f * kPi * notes[n] * dt) * 0.3f;
                        const float pan = 0.25f + 0.16f * static_cast<float>(n);
                        sumL += tone * env * (1.0f - pan) * 0.28f;
                        sumR += tone * env * pan * 0.28f;
                    }
                }
                mPadBuffersL[2][i] = sumL;
                mPadBuffersR[2][i] = sumR;
            }
        }

        // 3: Airhorn (Classic stadium dual-oscillator horn blast - 0.95s)
        {
            const int32_t frames = static_cast<int32_t>(sr * 0.95f);
            mPadBuffersL[3].assign(frames, 0.0f);
            mPadBuffersR[3].assign(frames, 0.0f);
            for (int32_t i = 0; i < frames; ++i) {
                const float t = static_cast<float>(i) / sr;
                const float env = std::min(1.0f, t / 0.015f) *
                                  (t > 0.75f ? std::max(0.0f, 1.0f - (t - 0.75f) / 0.20f) : 1.0f);
                const float f1 = 440.0f;
                const float f2 = 443.5f;
                const float f3 = 554.37f;
                auto brass = [&](float f) {
                    return std::tanh(1.8f * (std::sin(2.0f * kPi * f * t) +
                                             0.55f * std::sin(4.0f * kPi * f * t) +
                                             0.35f * std::sin(6.0f * kPi * f * t)));
                };
                const float s = (brass(f1) + brass(f2) + 0.65f * brass(f3)) * 0.16f * env;
                mPadBuffersL[3][i] = s;
                mPadBuffersR[3][i] = s;
            }
        }

        // 4: Drum Roll (Accelerating snare roll + crash cymbal - 1.5s)
        {
            const int32_t frames = static_cast<int32_t>(sr * 1.5f);
            mPadBuffersL[4].assign(frames, 0.0f);
            mPadBuffersR[4].assign(frames, 0.0f);
            uint32_t rng = 0xCAFEBABEu;
            for (int32_t i = 0; i < frames; ++i) {
                const float t = static_cast<float>(i) / sr;
                float out = 0.0f;
                if (t < 1.05f) {
                    const float hitRate = 11.0f + 10.0f * t;
                    const float phase = std::fmod(t * hitRate, 1.0f);
                    const float hitEnv = std::exp(-phase * 14.0f) * (0.35f + 0.65f * (t / 1.05f));
                    const float snare = std::sin(2.0f * kPi * 195.0f * t) * 0.45f +
                                        pseudoRandom(rng) * 0.75f;
                    out = snare * hitEnv * 0.42f;
                } else {
                    const float dt = t - 1.05f;
                    const float crashEnv = std::exp(-dt * 4.5f);
                    const float kick = std::sin(2.0f * kPi * (110.0f * std::exp(-dt * 12.0f)) * dt) *
                                       std::exp(-dt * 9.0f) * 0.55f;
                    out = (pseudoRandom(rng) * 0.45f * crashEnv) + kick;
                }
                mPadBuffersL[4][i] = out;
                mPadBuffersR[4][i] = out;
            }
        }

        // 5: Cheer (Stadium crowd swell + bright chord - 1.8s)
        {
            const int32_t frames = static_cast<int32_t>(sr * 1.8f);
            mPadBuffersL[5].assign(frames, 0.0f);
            mPadBuffersR[5].assign(frames, 0.0f);
            uint32_t rng = 0xFACE1234u;
            BiquadFilter crowdL, crowdR;
            crowdL.configure(BiquadFilter::Type::Peaking, sr, 1300.0f, 0.75f, 7.0f);
            crowdR.configure(BiquadFilter::Type::Peaking, sr, 1650.0f, 0.75f, 7.0f);
            for (int32_t i = 0; i < frames; ++i) {
                const float t = static_cast<float>(i) / sr;
                const float env = std::min(1.0f, t / 0.14f) * std::exp(-t * 1.15f);
                const float swell = 0.5f * (std::sin(2.0f * kPi * 293.66f * t) +
                                            std::sin(2.0f * kPi * 369.99f * t) +
                                            std::sin(2.0f * kPi * 440.00f * t)) * 0.14f;
                const float noiseL = crowdL.processLeft(pseudoRandom(rng) * 0.45f) + swell;
                const float noiseR = crowdR.processRight(pseudoRandom(rng) * 0.45f) + swell;
                mPadBuffersL[5][i] = noiseL * env * 0.45f;
                mPadBuffersR[5][i] = noiseR * env * 0.45f;
            }
        }
    }

    float mSampleRate{48000.0f};
    std::array<std::vector<float>, kNumPads> mPadBuffersL;
    std::array<std::vector<float>, kNumPads> mPadBuffersR;
    std::array<int32_t, kNumPads> mPlayheads{{-1, -1, -1, -1, -1, -1}};
    std::array<std::atomic<bool>, kNumPads> mTriggerPending{};
    std::atomic<float> mMasterPadGain{0.85f};
};

} // namespace rsplive
