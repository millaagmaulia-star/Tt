#include "AudioEngine.h"
#include <android/log.h>
#include <algorithm>
#include <cmath>
#include <cstring>
#include <thread>

#define LOG_TAG "RspLiveAudio"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace rsplive {

AudioEngine::AudioEngine() {
    // Configure sensible live karaoke defaults per channel
    // C1: Mic Vokal OTG
    mChannels[0].setGainDb(4.0f);
    mChannels[0].setHpfEnabled(true);
    mChannels[0].setInsertEnabled(static_cast<int32_t>(InsertSlot::Denoise), true);
    mChannels[0].setInsertEnabled(static_cast<int32_t>(InsertSlot::Eq), true);
    mChannels[0].setInsertEnabled(static_cast<int32_t>(InsertSlot::Compressor), true);
    mChannels[0].setInsertEnabled(static_cast<int32_t>(InsertSlot::Presence), true);
    mChannels[0].setReverbSend(0.32f);
    mChannels[0].setDelaySend(0.18f);

    // C2: Mic Tamu / Instr
    mChannels[1].setGainDb(2.0f);
    mChannels[1].setHpfEnabled(true);
    mChannels[1].setInsertEnabled(static_cast<int32_t>(InsertSlot::Denoise), true);
    mChannels[1].setInsertEnabled(static_cast<int32_t>(InsertSlot::Eq), true);
    mChannels[1].setReverbSend(0.20f);

    // C3: Musik YT Internal
    mChannels[2].setGainDb(0.0f);
    mChannels[2].setFaderDb(-4.0f);

    // C4: Line-In
    mChannels[3].setGainDb(0.0f);
    mChannels[3].setFaderDb(-6.0f);
}

AudioEngine::~AudioEngine() {
    stop();
}

bool AudioEngine::start(int32_t inputDeviceId, int32_t outputDeviceId) {
    std::lock_guard<std::mutex> lock(mStreamLock);
    mInputDeviceId = inputDeviceId;
    mOutputDeviceId = outputDeviceId;
    closeStreamsLocked();
    const bool ok = openStreamsLocked();
    mIsRunning.store(ok, std::memory_order_release);
    return ok;
}

void AudioEngine::stop() {
    std::lock_guard<std::mutex> lock(mStreamLock);
    mIsRunning.store(false, std::memory_order_release);
    closeStreamsLocked();
}

void AudioEngine::restartWithDevices(int32_t inputDeviceId, int32_t outputDeviceId) {
    std::lock_guard<std::mutex> lock(mStreamLock);
    if (mInputDeviceId == inputDeviceId && mOutputDeviceId == outputDeviceId && mOutputStream) {
        return;
    }
    mInputDeviceId = inputDeviceId;
    mOutputDeviceId = outputDeviceId;
    closeStreamsLocked();
    const bool ok = openStreamsLocked();
    mIsRunning.store(ok, std::memory_order_release);
}

bool AudioEngine::openStreamsLocked() {
    // 1. Open Output Stream: LowLatency + Exclusive (fallback to Shared) + Float + Usage::Game
    // Usage::Game allows AudioPlaybackCaptureConfiguration to exclude Oboe Master Output
    // while capturing USAGE_MEDIA from YouTubePlayerView -> ZERO feedback loop!
    auto buildOutput = [&](oboe::SharingMode sharingMode) -> oboe::Result {
        oboe::AudioStreamBuilder outBuilder;
        outBuilder.setDirection(oboe::Direction::Output)
                ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
                ->setSharingMode(sharingMode)
                ->setFormat(oboe::AudioFormat::Float)
                ->setChannelCount(oboe::ChannelCount::Stereo)
                ->setUsage(oboe::Usage::Game)
                ->setContentType(oboe::ContentType::Music)
                ->setDataCallback(this)
                ->setErrorCallback(this);
        if (mOutputDeviceId != oboe::kUnspecified) {
            outBuilder.setDeviceId(mOutputDeviceId);
        }
        return outBuilder.openStream(mOutputStream);
    };

    oboe::Result result = buildOutput(oboe::SharingMode::Exclusive);
    bool exclusiveUsed = (result == oboe::Result::OK &&
                          mOutputStream->getSharingMode() == oboe::SharingMode::Exclusive);
    if (result != oboe::Result::OK) {
        LOGW("Exclusive output open failed (%s), falling back to Shared",
             oboe::convertToText(result));
        result = buildOutput(oboe::SharingMode::Shared);
        exclusiveUsed = false;
    }
    if (result != oboe::Result::OK && mOutputDeviceId != oboe::kUnspecified) {
        LOGW("Output device %d failed (%s), falling back to default output",
             mOutputDeviceId, oboe::convertToText(result));
        mOutputDeviceId = oboe::kUnspecified;
        result = buildOutput(oboe::SharingMode::Shared);
    }
    if (result != oboe::Result::OK || !mOutputStream) {
        LOGE("Failed to open output stream: %s", oboe::convertToText(result));
        return false;
    }

    const int32_t sampleRate = mOutputStream->getSampleRate();
    const int32_t framesPerBurst = std::max(32, mOutputStream->getFramesPerBurst());
    mSampleRate.store(sampleRate, std::memory_order_relaxed);
    mFramesPerBurst.store(framesPerBurst, std::memory_order_relaxed);
    mIsExclusiveOutput.store(exclusiveUsed, std::memory_order_relaxed);

    // Tune output buffer to minimal hardware burst multiple (2 * framesPerBurst)
    const int32_t targetBuffer = std::min(mOutputStream->getBufferCapacityInFrames(),
                                          framesPerBurst * 2);
    mOutputStream->setBufferSizeInFrames(targetBuffer);

    // Prepare DSP engines with actual hardware sample rate
    const float sr = static_cast<float>(sampleRate);
    for (auto& ch : mChannels) {
        ch.prepare(sr);
    }
    mReverb.prepare(sr);
    mDelay.prepare(sr);
    mSamplePads.init(sr);
    mYtRingBuffer.clear();

    // 2. Open Input Stream matching output sample rate: LowLatency + Exclusive (fallback Shared)
    auto buildInput = [&](oboe::SharingMode sharingMode, int32_t devId) -> oboe::Result {
        oboe::AudioStreamBuilder inBuilder;
        inBuilder.setDirection(oboe::Direction::Input)
                ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
                ->setSharingMode(sharingMode)
                ->setFormat(oboe::AudioFormat::Float)
                ->setSampleRate(sampleRate)
                ->setInputPreset(oboe::InputPreset::VoicePerformance);
        if (devId != oboe::kUnspecified) {
            inBuilder.setDeviceId(devId);
        }
        return inBuilder.openStream(mInputStream);
    };

    oboe::Result inRes = buildInput(oboe::SharingMode::Exclusive, mInputDeviceId);
    if (inRes != oboe::Result::OK) {
        inRes = buildInput(oboe::SharingMode::Shared, mInputDeviceId);
    }
    if (inRes != oboe::Result::OK && mInputDeviceId != oboe::kUnspecified) {
        LOGW("Input device %d failed (%s), falling back to default mic",
             mInputDeviceId, oboe::convertToText(inRes));
        mInputDeviceId = oboe::kUnspecified;
        inRes = buildInput(oboe::SharingMode::Shared, oboe::kUnspecified);
    }

    if (inRes == oboe::Result::OK && mInputStream) {
        mInputChannelCount.store(std::min(2, std::max(1, mInputStream->getChannelCount())),
                                 std::memory_order_relaxed);
        mInputStream->requestStart();
        LOGI("Input stream started: sr=%d, ch=%d, dev=%d",
             mInputStream->getSampleRate(),
             mInputStream->getChannelCount(),
             mInputStream->getDeviceId());
    } else {
        LOGW("Input stream unavailable (%s); mixer running in playback/YT+Pad mode",
             oboe::convertToText(inRes));
        mInputStream.reset();
    }

    oboe::Result startRes = mOutputStream->requestStart();
    if (startRes != oboe::Result::OK) {
        LOGE("Failed to start output stream: %s", oboe::convertToText(startRes));
        closeStreamsLocked();
        return false;
    }

    LOGI("Oboe Output started: sr=%d, burst=%d, buf=%d, exclusive=%d",
         sampleRate, framesPerBurst, mOutputStream->getBufferSizeInFrames(), exclusiveUsed ? 1 : 0);
    return true;
}

void AudioEngine::closeStreamsLocked() {
    if (mInputStream) {
        mInputStream->requestStop();
        mInputStream->close();
        mInputStream.reset();
    }
    if (mOutputStream) {
        mOutputStream->requestStop();
        mOutputStream->close();
        mOutputStream.reset();
    }
}

void AudioEngine::drainInputStream(int32_t numFrames) noexcept {
    std::fill_n(mChL.data(), numFrames, 0.0f);
    std::fill_n(mChR.data(), numFrames, 0.0f);
    std::fill_n(mCh2L.data(), numFrames, 0.0f);
    std::fill_n(mCh2R.data(), numFrames, 0.0f);
    std::fill_n(mCh4L.data(), numFrames, 0.0f);
    std::fill_n(mCh4R.data(), numFrames, 0.0f);

    if (!mInputStream || mInputStream->getState() != oboe::StreamState::Started) {
        return;
    }

    const int32_t chCount = mInputStream->getChannelCount();
    const int32_t safeCh = std::max(1, chCount);
    const int32_t maxFrames = std::min(numFrames, static_cast<int32_t>(mInputScratch.size()) / safeCh);
    if (maxFrames <= 0) return;

    // Non-blocking read (timeout = 0) to maintain zero-glitch output cadence
    auto readRes = mInputStream->read(mInputScratch.data(), maxFrames, 0);
    if (!readRes || readRes.value() <= 0) {
        return;
    }

    const int32_t framesRead = readRes.value();
    if (safeCh == 1) {
        for (int32_t i = 0; i < framesRead; ++i) {
            const float s = mInputScratch[i];
            // Mono USB OTG / Mic goes to C1 (primary vocal)
            mChL[i] = s;
            mChR[i] = s;
        }
    } else {
        for (int32_t i = 0; i < framesRead; ++i) {
            const float inL = mInputScratch[i * safeCh];
            const float inR = mInputScratch[i * safeCh + 1];
            // Stereo USB OTG soundcard (e.g. F999): Left -> C1 Vocal, Right -> C2 Guest/Instr, Sum -> C4 Line-In
            mChL[i] = inL;
            mChR[i] = inL;
            mCh2L[i] = inR;
            mCh2R[i] = inR;
            mCh4L[i] = inL * 0.5f + inR * 0.5f;
            mCh4R[i] = inR * 0.5f + inL * 0.5f;
        }
    }
}

oboe::DataCallbackResult AudioEngine::onAudioReady(oboe::AudioStream* oboeStream,
                                                   void* audioData,
                                                   int32_t numFrames) {
    auto* output = static_cast<float*>(audioData);
    const int32_t framesToProcess = std::min(numFrames, kMaxFramesPerCallback);

    // Zero master & aux accumulation buffers
    std::fill_n(mMasterL.data(), framesToProcess, 0.0f);
    std::fill_n(mMasterR.data(), framesToProcess, 0.0f);
    std::fill_n(mReverbInL.data(), framesToProcess, 0.0f);
    std::fill_n(mReverbInR.data(), framesToProcess, 0.0f);
    std::fill_n(mDelayInL.data(), framesToProcess, 0.0f);
    std::fill_n(mDelayInR.data(), framesToProcess, 0.0f);
    std::fill_n(mAuxOutL.data(), framesToProcess, 0.0f);
    std::fill_n(mAuxOutR.data(), framesToProcess, 0.0f);

    // 1. Read Hardware Input (USB OTG / Mic) for C1, C2, C4
    drainInputStream(framesToProcess);

    // 2. Read Internal YouTube Capture RingBuffer for C3
    mYtRingBuffer.readFrames(mCh3L.data(), mCh3R.data(), static_cast<size_t>(framesToProcess));

    // Check global Solo status
    const bool anySolo = mChannels[0].isSolo() || mChannels[1].isSolo() ||
                         mChannels[2].isSolo() || mChannels[3].isSolo();

    // 3. Process all 4 Channel Strips
    mChannels[0].process(mChL.data(), mChR.data(), mMasterL.data(), mMasterR.data(),
                         mReverbInL.data(), mReverbInR.data(),
                         mDelayInL.data(), mDelayInR.data(), framesToProcess, anySolo);

    mChannels[1].process(mCh2L.data(), mCh2R.data(), mMasterL.data(), mMasterR.data(),
                         mReverbInL.data(), mReverbInR.data(),
                         mDelayInL.data(), mDelayInR.data(), framesToProcess, anySolo);

    mChannels[2].process(mCh3L.data(), mCh3R.data(), mMasterL.data(), mMasterR.data(),
                         mReverbInL.data(), mReverbInR.data(),
                         mDelayInL.data(), mDelayInR.data(), framesToProcess, anySolo);

    mChannels[3].process(mCh4L.data(), mCh4R.data(), mMasterL.data(), mMasterR.data(),
                         mReverbInL.data(), mReverbInR.data(),
                         mDelayInL.data(), mDelayInR.data(), framesToProcess, anySolo);

    // 4. Aux Bus Processing (Schroeder Reverb + Stereo Delay)
    mReverb.processAccumulate(mReverbInL.data(), mReverbInR.data(),
                              mAuxOutL.data(), mAuxOutR.data(), framesToProcess);
    const float revReturn = mAuxReverbReturn.load(std::memory_order_relaxed);
    for (int32_t i = 0; i < framesToProcess; ++i) {
        mMasterL[i] += mAuxOutL[i] * revReturn;
        mMasterR[i] += mAuxOutR[i] * revReturn;
    }

    std::fill_n(mAuxOutL.data(), framesToProcess, 0.0f);
    std::fill_n(mAuxOutR.data(), framesToProcess, 0.0f);
    mDelay.processAccumulate(mDelayInL.data(), mDelayInR.data(),
                             mAuxOutL.data(), mAuxOutR.data(), framesToProcess);
    const float dlyReturn = mAuxDelayReturn.load(std::memory_order_relaxed);
    for (int32_t i = 0; i < framesToProcess; ++i) {
        mMasterL[i] += mAuxOutL[i] * dlyReturn;
        mMasterR[i] += mAuxOutR[i] * dlyReturn;
    }

    // 5. Mix Pre-loaded RAM Sample Pads into Master Bus
    mSamplePads.mixIntoMaster(mMasterL.data(), mMasterR.data(), framesToProcess);

    // 6. Apply Master Fader
    const float targetMaster = dbToLinear(mMasterFaderDb.load(std::memory_order_relaxed));
    for (int32_t i = 0; i < framesToProcess; ++i) {
        mSmoothedMasterFader += 0.02f * (targetMaster - mSmoothedMasterFader);
        mMasterL[i] *= mSmoothedMasterFader;
        mMasterR[i] *= mSmoothedMasterFader;
    }

    // 7. Brickwall / Soft Limiter (std::tanhf) to prevent clipping on live stream
    mSoftLimiter.processStereo(mMasterL.data(), mMasterR.data(), framesToProcess);

    // 8. Interleave to Oboe Output & Compute Stereo Master Peak VU
    float peakL = 0.0f;
    float peakR = 0.0f;
    const int32_t outChannels = oboeStream->getChannelCount();
    for (int32_t i = 0; i < framesToProcess; ++i) {
        const float l = mMasterL[i];
        const float r = mMasterR[i];
        if (outChannels >= 2) {
            output[i * outChannels] = l;
            output[i * outChannels + 1] = r;
        } else {
            output[i] = 0.5f * (l + r);
        }
        peakL = std::max(peakL, std::fabs(l));
        peakR = std::max(peakR, std::fabs(r));
    }

    // Zero any tail frames if numFrames > kMaxFramesPerCallback
    for (int32_t i = framesToProcess; i < numFrames; ++i) {
        for (int32_t c = 0; c < outChannels; ++c) {
            output[i * outChannels + c] = 0.0f;
        }
    }

    const float decay = std::exp(-static_cast<float>(framesToProcess) /
                                 (0.18f * static_cast<float>(mSampleRate.load(std::memory_order_relaxed))));
    mMasterPeakL = (peakL >= mMasterPeakL) ? peakL : (mMasterPeakL * decay);
    mMasterPeakR = (peakR >= mMasterPeakR) ? peakR : (mMasterPeakR * decay);

    mMasterVuL.store(clampFloat((linearToDb(mMasterPeakL) + 42.0f) / 45.0f, 0.0f, 1.0f),
                     std::memory_order_relaxed);
    mMasterVuR.store(clampFloat((linearToDb(mMasterPeakR) + 42.0f) / 45.0f, 0.0f, 1.0f),
                     std::memory_order_relaxed);

    return oboe::DataCallbackResult::Continue;
}

void AudioEngine::onErrorAfterClose(oboe::AudioStream* /*oboeStream*/, oboe::Result error) {
    LOGW("Oboe stream error after close: %s. Scheduling stream restart...",
         oboe::convertToText(error));
    if (!mIsRunning.load(std::memory_order_acquire)) {
        return;
    }
    bool expected = false;
    if (mRestartInProgress.compare_exchange_strong(expected, true)) {
        std::thread([this]() {
            {
                std::lock_guard<std::mutex> lock(mStreamLock);
                if (mIsRunning.load(std::memory_order_acquire)) {
                    closeStreamsLocked();
                    openStreamsLocked();
                }
            }
            mRestartInProgress.store(false, std::memory_order_release);
        }).detach();
    }
}

void AudioEngine::pushInternalAudioToChannel3(const float* interleavedStereo,
                                              int32_t numFrames) noexcept {
    if (!interleavedStereo || numFrames <= 0) return;
    mYtRingBuffer.writeFrames(interleavedStereo, static_cast<size_t>(numFrames));
}

ChannelStrip& AudioEngine::getChannel(int32_t index) {
    const int32_t clamped = std::max(0, std::min(kNumChannels - 1, index));
    return mChannels[clamped];
}

void AudioEngine::setMasterFaderDb(float db) noexcept {
    mMasterFaderDb.store(clampFloat(db, kMinDb, kMaxDb), std::memory_order_relaxed);
}

void AudioEngine::getVuLevels(float outLevels[6]) const noexcept {
    outLevels[0] = mChannels[0].getVuLevel();
    outLevels[1] = mChannels[1].getVuLevel();
    outLevels[2] = mChannels[2].getVuLevel();
    outLevels[3] = mChannels[3].getVuLevel();
    outLevels[4] = mMasterVuL.load(std::memory_order_relaxed);
    outLevels[5] = mMasterVuR.load(std::memory_order_relaxed);
}

float AudioEngine::getEstimatedLatencyMs() const noexcept {
    const int32_t sr = mSampleRate.load(std::memory_order_relaxed);
    const int32_t burst = mFramesPerBurst.load(std::memory_order_relaxed);
    if (sr <= 0) return 0.0f;
    return (static_cast<float>(burst) * 2.0f * 1000.0f) / static_cast<float>(sr);
}

} // namespace rsplive
