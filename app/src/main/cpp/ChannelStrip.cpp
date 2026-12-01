#include "ChannelStrip.h"
#include <algorithm>
#include <cmath>

namespace rsplive {

void ChannelStrip::prepare(float sampleRate) {
    mSampleRate = std::max(8000.0f, sampleRate);
    mHpf.prepare(mSampleRate);
    mDenoise.prepare(mSampleRate);
    mEq.prepare(mSampleRate);
    mCompressor.prepare(mSampleRate);
    mPresence.prepare(mSampleRate);
    mSmoothedGain = dbToLinear(mGainDb.load(std::memory_order_relaxed));
    mSmoothedFader = dbToLinear(mFaderDb.load(std::memory_order_relaxed));
    reset();
}

void ChannelStrip::reset() {
    mHpf.reset();
    mDenoise.reset();
    mEq.reset();
    mCompressor.reset();
    mPresence.reset();
    mPeakHold = 0.0f;
    mVuLevel.store(0.0f, std::memory_order_relaxed);
}

void ChannelStrip::setGainDb(float gainDb) noexcept {
    mGainDb.store(clampFloat(gainDb, -12.0f, 24.0f), std::memory_order_relaxed);
}

void ChannelStrip::setFaderDb(float faderDb) noexcept {
    mFaderDb.store(clampFloat(faderDb, kMinDb, kMaxDb), std::memory_order_relaxed);
}

void ChannelStrip::setPan(float pan) noexcept {
    mPan.store(clampFloat(pan, -1.0f, 1.0f), std::memory_order_relaxed);
}

void ChannelStrip::setPhaseInvert(bool invert) noexcept {
    mPhaseInvert.store(invert, std::memory_order_relaxed);
}

void ChannelStrip::setHpfEnabled(bool enabled) noexcept {
    mHpf.setEnabled(enabled);
}

void ChannelStrip::setMute(bool mute) noexcept {
    mMute.store(mute, std::memory_order_relaxed);
}

void ChannelStrip::setSolo(bool solo) noexcept {
    mSolo.store(solo, std::memory_order_relaxed);
}

void ChannelStrip::setReverbSend(float amount) noexcept {
    mReverbSend.store(clampFloat(amount, 0.0f, 1.0f), std::memory_order_relaxed);
}

void ChannelStrip::setPreFaderAux(bool preFader) noexcept {
    mPreFaderAux.store(preFader, std::memory_order_relaxed);
}

void ChannelStrip::setInsertEnabled(int32_t slotIndex, bool enabled) noexcept {
    switch (static_cast<InsertSlot>(slotIndex)) {
        case InsertSlot::Denoise:
            mDenoise.setEnabled(enabled);
            break;
        case InsertSlot::Eq:
            mEq.setEnabled(enabled);
            break;
        case InsertSlot::Compressor:
            mCompressor.setEnabled(enabled);
            break;
        case InsertSlot::Presence:
            mPresence.setEnabled(enabled);
            break;
        default:
            break;
    }
}

bool ChannelStrip::isInsertEnabled(int32_t slotIndex) const noexcept {
    switch (static_cast<InsertSlot>(slotIndex)) {
        case InsertSlot::Denoise:
            return mDenoise.isEnabled();
        case InsertSlot::Eq:
            return mEq.isEnabled();
        case InsertSlot::Compressor:
            return mCompressor.isEnabled();
        case InsertSlot::Presence:
            return mPresence.isEnabled();
        default:
            return false;
    }
}

void ChannelStrip::process(float* chL, float* chR,
                           float* busOutL, float* busOutR,
                           float* reverbBusL, float* reverbBusR,
                           int32_t numFrames,
                           bool anyChannelSolo,
                           bool bypassMonitoringToOutput) noexcept {
    const bool muted = mMute.load(std::memory_order_relaxed) ||
                       (anyChannelSolo && !mSolo.load(std::memory_order_relaxed));

    const float targetGain = dbToLinear(mGainDb.load(std::memory_order_relaxed));
    const float phaseSign = mPhaseInvert.load(std::memory_order_relaxed) ? -1.0f : 1.0f;
    const float targetFader = muted ? 0.0f : dbToLinear(mFaderDb.load(std::memory_order_relaxed));
    const float outputGate = bypassMonitoringToOutput ? 0.0f : 1.0f;

    const float panNorm = (mPan.load(std::memory_order_relaxed) + 1.0f) * 0.5f;
    const float theta = panNorm * (kPi * 0.5f);
    const float targetPanL = std::cos(theta);
    const float targetPanR = std::sin(theta);

    const float revSend = mReverbSend.load(std::memory_order_relaxed);
    const bool preFader = mPreFaderAux.load(std::memory_order_relaxed);

    constexpr float kSmooth = 0.02f;

    // 1. Input Gain + 2. Phase Invert
    for (int32_t i = 0; i < numFrames; ++i) {
        mSmoothedGain += kSmooth * (targetGain - mSmoothedGain);
        const float g = mSmoothedGain * phaseSign;
        chL[i] = flushDenormal(chL[i] * g);
        chR[i] = flushDenormal(chR[i] * g);
    }

    // 3. High-Pass Filter (80Hz Low-Cut)
    mHpf.processStereo(chL, chR, numFrames);

    // 4. 4 Slot Insert Effects (Denoise -> 3-Band EQ -> Compressor -> Presence)
    mDenoise.processStereo(chL, chR, numFrames);
    mEq.processStereo(chL, chR, numFrames);
    mCompressor.processStereo(chL, chR, numFrames);
    mPresence.processStereo(chL, chR, numFrames);

    // 4b. TC-Helicon Vocal FX Pad Engine (C1 Lead Vocal)
    if (mVocalFx) {
        mVocalFx->processStereo(chL, chR, numFrames);
    }

    // 5. Constant Power Panning -> 6. Fader -> 7. Reverb Send & Target Bus Accumulation
    float blockPeak = 0.0f;
    for (int32_t i = 0; i < numFrames; ++i) {
        mSmoothedFader += kSmooth * (targetFader - mSmoothedFader);
        mSmoothedPanL += kSmooth * (targetPanL - mSmoothedPanL);
        mSmoothedPanR += kSmooth * (targetPanR - mSmoothedPanR);

        const float pannedL = chL[i] * mSmoothedPanL * 1.41421356f;
        const float pannedR = chR[i] * mSmoothedPanR * 1.41421356f;

        const float postFaderL = pannedL * mSmoothedFader;
        const float postFaderR = pannedR * mSmoothedFader;

        busOutL[i] += postFaderL * outputGate;
        busOutR[i] += postFaderR * outputGate;

        if (revSend > 0.001f && outputGate > 0.0f) {
            const float auxSrcL = preFader ? (muted ? 0.0f : pannedL) : postFaderL;
            const float auxSrcR = preFader ? (muted ? 0.0f : pannedR) : postFaderR;
            reverbBusL[i] += auxSrcL * revSend;
            reverbBusR[i] += auxSrcR * revSend;
        }

        const float absPeak = std::max(std::fabs(postFaderL), std::fabs(postFaderR));
        if (absPeak > blockPeak) {
            blockPeak = absPeak;
        }
    }

    const float decay = std::exp(-static_cast<float>(numFrames) / (0.18f * mSampleRate));
    if (blockPeak >= mPeakHold) {
        mPeakHold = blockPeak;
    } else {
        mPeakHold *= decay;
    }

    const float db = linearToDb(mPeakHold);
    const float normalizedVu = clampFloat((db + 42.0f) / 45.0f, 0.0f, 1.0f);
    mVuLevel.store(normalizedVu, std::memory_order_relaxed);
}

} // namespace rsplive
