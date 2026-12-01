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

void AudioEngine::setAecInputPresetEnabled(bool enabled) {
    std::lock_guard<std::mutex> lock(mStreamLock);
    const bool prev = mUseAecInputPreset.exchange(enabled, std::memory_order_relaxed);
    if (prev != enabled && mIsRunning.load(std::memory_order_acquire)) {
        closeStreamsLocked();
        openStreamsLocked();
    }
}

bool AudioEngine::openStreamsLocked() {
    // 1. Open Output Stream with SharingMode::Shared + PerformanceMode::LowLatency
    // SharingMode::Shared allows system/WebView YouTube audio (USAGE_MEDIA) to mix
    // simultaneously with our Oboe DSP output (USAGE_GAME) without blocking YouTube playback.
    auto buildOutput = [&](int32_t deviceId) -> oboe::Result {
        oboe::AudioStreamBuilder outBuilder;
        outBuilder.setDirection(oboe::Direction::Output)
                ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
                ->setSharingMode(oboe::SharingMode::Shared)
                ->setFormat(oboe::AudioFormat::Float)
                ->setChannelCount(oboe::ChannelCount::Stereo)
                ->setUsage(oboe::Usage::Game)
                ->setContentType(oboe::ContentType::Music)
                ->setDataCallback(this)
                ->setErrorCallback(this);
        if (deviceId != oboe::kUnspecified) {
            outBuilder.setDeviceId(deviceId);
        }
        return outBuilder.openStream(mOutputStream);
    };

    oboe::Result result = buildOutput(mOutputDeviceId);
    if (result != oboe::Result::OK && mOutputDeviceId != oboe::kUnspecified) {
        LOGW("Output device %d failed (%s), falling back to default shared output",
             mOutputDeviceId, oboe::convertToText(result));
        mOutputDeviceId = oboe::kUnspecified;
        result = buildOutput(oboe::kUnspecified);
    }
    if (result != oboe::Result::OK || !mOutputStream) {
        LOGE("Failed to open output stream: %s", oboe::convertToText(result));
        return false;
    }

    const int32_t sampleRate = mOutputStream->getSampleRate();
    const int32_t framesPerBurst = std::max(32, mOutputStream->getFramesPerBurst());
    mSampleRate.store(sampleRate, std::memory_order_relaxed);
    mFramesPerBurst.store(framesPerBurst, std::memory_order_relaxed);
    mIsExclusiveOutput.store(false, std::memory_order_relaxed);

    // Low-latency buffer tuning (2 bursts) while staying glitch-free in Shared mode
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
    mFeedbackDuckGain = 1.0f;
    mConsecutiveHotBlocks = 0;
    mFeedbackGuardTriggered.store(false, std::memory_order_relaxed);

    // 2. Open Input Stream in Shared mode:
    // - VoiceRecognition (default when headset/safe-mute): full-band vocal capture that NEVER triggers
    //   Android VoIP/Communication policy ducking or stalls Chromium WebView YouTube playback.
    // - VoiceCommunication (when Speaker Monitor AEC is enabled): activates hardware Acoustic Echo Canceler.
    const bool useAec = mUseAecInputPreset.load(std::memory_order_relaxed);
    const oboe::InputPreset preset = useAec ? oboe::InputPreset::VoiceCommunication
                                            : oboe::InputPreset::VoiceRecognition;
    auto buildInput = [&](int32_t devId) -> oboe::Result {
        oboe::AudioStreamBuilder inBuilder;
        inBuilder.setDirection(oboe::Direction::Input)
                ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
                ->setSharingMode(oboe::SharingMode::Shared)
                ->setFormat(oboe::AudioFormat::Float)
                ->setSampleRate(sampleRate)
                ->setInputPreset(preset);
        if (devId != oboe::kUnspecified) {
            inBuilder.setDeviceId(devId);
        }
        return inBuilder.openStream(mInputStream);
    };

    oboe::Result inRes = buildInput(mInputDeviceId);
    if (inRes != oboe::Result::OK && mInputDeviceId != oboe::kUnspecified) {
        LOGW("Input device %d failed (%s), falling back to default AEC mic",
             mInputDeviceId, oboe::convertToText(inRes));
        mInputDeviceId = oboe::kUnspecified;
        inRes = buildInput(oboe::kUnspecified);
    }

    if (inRes == oboe::Result::OK && mInputStream) {
        mInputChannelCount.store(std::min(2, std::max(1, mInputStream->getChannelCount())),
                                 std::memory_order_relaxed);
        mInputStream->requestStart();
        LOGI("Input stream started (VoiceCommunication AEC, Shared): sr=%d, ch=%d, dev=%d",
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

    LOGI("Oboe Shared Output started: sr=%d, burst=%d, buf=%d",
         sampleRate, framesPerBurst, mOutputStream->getBufferSizeInFrames());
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

    auto readRes = mInputStream->read(mInputScratch.data(), maxFrames, 0);
    if (!readRes || readRes.value() <= 0) {
        return;
    }

    const int32_t framesRead = readRes.value();
    if (safeCh == 1) {
        for (int32_t i = 0; i < framesRead; ++i) {
            const float s = mInputScratch[i];
            mChL[i] = s;
            mChR[i] = s;
        }
    } else {
        for (int32_t i = 0; i < framesRead; ++i) {
            const float inL = mInputScratch[i * safeCh];
            const float inR = mInputScratch[i * safeCh + 1];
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

    std::fill_n(mMasterL.data(), framesToProcess, 0.0f);
    std::fill_n(mMasterR.data(), framesToProcess, 0.0f);
    std::fill_n(mReverbInL.data(), framesToProcess, 0.0f);
    std::fill_n(mReverbInR.data(), framesToProcess, 0.0f);
    std::fill_n(mDelayInL.data(), framesToProcess, 0.0f);
    std::fill_n(mDelayInR.data(), framesToProcess, 0.0f);
    std::fill_n(mAuxOutL.data(), framesToProcess, 0.0f);
    std::fill_n(mAuxOutR.data(), framesToProcess, 0.0f);

    // 1. Read Hardware Input (AEC VoiceCommunication) for C1, C2, C4
    drainInputStream(framesToProcess);

    // 2. Read Internal YouTube Capture RingBuffer for C3
    mYtRingBuffer.readFrames(mCh3L.data(), mCh3R.data(), static_cast<size_t>(framesToProcess));

    const bool anySolo = mChannels[0].isSolo() || mChannels[1].isSolo() ||
                         mChannels[2].isSolo() || mChannels[3].isSolo();

    // Auto-mute mic monitoring when no headset/earphone/USB DAC is attached
    // to prevent speaker -> microphone acoustic feedback looping.
    const bool bypassMicMonitor = !isMicMonitoringActive();

    // 3. Process all 4 Channel Strips
    mChannels[0].process(mChL.data(), mChR.data(), mMasterL.data(), mMasterR.data(),
                         mReverbInL.data(), mReverbInR.data(),
                         mDelayInL.data(), mDelayInR.data(),
                         framesToProcess, anySolo, bypassMicMonitor);

    mChannels[1].process(mCh2L.data(), mCh2R.data(), mMasterL.data(), mMasterR.data(),
                         mReverbInL.data(), mReverbInR.data(),
                         mDelayInL.data(), mDelayInR.data(),
                         framesToProcess, anySolo, bypassMicMonitor);

    mChannels[2].process(mCh3L.data(), mCh3R.data(), mMasterL.data(), mMasterR.data(),
                         mReverbInL.data(), mReverbInR.data(),
                         mDelayInL.data(), mDelayInR.data(),
                         framesToProcess, anySolo, false);

    mChannels[3].process(mCh4L.data(), mCh4R.data(), mMasterL.data(), mMasterR.data(),
                         mReverbInL.data(), mReverbInR.data(),
                         mDelayInL.data(), mDelayInR.data(),
                         framesToProcess, anySolo, bypassMicMonitor);

    // 4. Aux Bus Processing: Clean Vocal Echo first -> 18% glued into Natural Stereo Reverb
    mDelay.processAccumulate(mDelayInL.data(), mDelayInR.data(),
                             mAuxOutL.data(), mAuxOutR.data(), framesToProcess);
    const float dlyReturn = mAuxDelayReturn.load(std::memory_order_relaxed);
    for (int32_t i = 0; i < framesToProcess; ++i) {
        const float echoL = mAuxOutL[i] * dlyReturn;
        const float echoR = mAuxOutR[i] * dlyReturn;
        mMasterL[i] += echoL;
        mMasterR[i] += echoR;
        mReverbInL[i] += echoL * 0.18f;
        mReverbInR[i] += echoR * 0.18f;
    }

    std::fill_n(mAuxOutL.data(), framesToProcess, 0.0f);
    std::fill_n(mAuxOutR.data(), framesToProcess, 0.0f);
    mReverb.processAccumulate(mReverbInL.data(), mReverbInR.data(),
                              mAuxOutL.data(), mAuxOutR.data(), framesToProcess);
    const float revReturn = mAuxReverbReturn.load(std::memory_order_relaxed);
    for (int32_t i = 0; i < framesToProcess; ++i) {
        mMasterL[i] += mAuxOutL[i] * revReturn;
        mMasterR[i] += mAuxOutR[i] * revReturn;
    }

    // 5. Mix Pre-loaded RAM Sample Pads into Master Bus
    mSamplePads.mixIntoMaster(mMasterL.data(), mMasterR.data(), framesToProcess);

    // 6. Master Fader + Adaptive Anti-Feedback Gain Limiter Guard
    const float targetMaster = dbToLinear(mMasterFaderDb.load(std::memory_order_relaxed));
    float preLimiterPeak = 0.0f;
    for (int32_t i = 0; i < framesToProcess; ++i) {
        mSmoothedMasterFader += 0.02f * (targetMaster - mSmoothedMasterFader);
        mMasterL[i] *= mSmoothedMasterFader;
        mMasterR[i] *= mSmoothedMasterFader;
        preLimiterPeak = std::max(preLimiterPeak,
                                  std::max(std::fabs(mMasterL[i]), std::fabs(mMasterR[i])));
    }

    // Feedback / oscillation guard: if sustained peaks exceed 0.90 while mic monitoring
    // is active, smoothly attenuate master output to suppress howling before SoftLimiter.
    if (!bypassMicMonitor && preLimiterPeak > 0.90f) {
        mConsecutiveHotBlocks++;
    } else if (preLimiterPeak < 0.65f) {
        mConsecutiveHotBlocks = 0;
    }

    const bool guardTriggered = (mConsecutiveHotBlocks >= 6);
    mFeedbackGuardTriggered.store(guardTriggered, std::memory_order_relaxed);
    const float targetDuck = guardTriggered ? 0.35f : 1.0f;
    const float duckCoeff = guardTriggered ? 0.12f : 0.004f;
    for (int32_t i = 0; i < framesToProcess; ++i) {
        mFeedbackDuckGain += duckCoeff * (targetDuck - mFeedbackDuckGain);
        mMasterL[i] *= mFeedbackDuckGain;
        mMasterR[i] *= mFeedbackDuckGain;
    }

    // 7. Brickwall / Soft Limiter (std::tanhf) to guarantee zero digital clipping
    mSoftLimiter.processStereo(mMasterL.data(), mMasterR.data(), framesToProcess);

    // 8. Interleave to Oboe Output & Compute Stereo Master Peak VU
    float peakL = 0.0f;
    float peakR = 0.0f;
    const int32_t outChannels = oboeStream->getChannelCount();
    for (int32_t i = 0; i < framesToProcess; ++i) {
        const float l = clampFloat(mMasterL[i], -0.985f, 0.985f);
        const float r = clampFloat(mMasterR[i], -0.985f, 0.985f);
        if (outChannels >= 2) {
            output[i * outChannels] = l;
            output[i * outChannels + 1] = r;
        } else {
            output[i] = 0.5f * (l + r);
        }
        peakL = std::max(peakL, std::fabs(l));
        peakR = std::max(peakR, std::fabs(r));
    }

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
