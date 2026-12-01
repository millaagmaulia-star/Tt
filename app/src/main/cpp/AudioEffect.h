#pragma once

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <vector>

namespace rsplive {

constexpr float kPi = 3.14159265358979323846f;
constexpr float kMinDb = -36.0f;
constexpr float kMaxDb = 6.0f;

inline float flushDenormal(float x) noexcept {
    if (std::fabs(x) < 1e-20f || !std::isfinite(x)) {
        return 0.0f;
    }
    return x;
}

inline float dbToLinear(float db) noexcept {
    if (db <= kMinDb) {
        return 0.0f;
    }
    return std::pow(10.0f, db * 0.05f);
}

inline float linearToDb(float linear) noexcept {
    if (linear <= 1e-6f) {
        return -60.0f;
    }
    return 20.0f * std::log10(linear);
}

inline float clampFloat(float v, float lo, float hi) noexcept {
    return std::max(lo, std::min(hi, v));
}

/**
 * Base interface for stereo real-time DSP effects.
 * Guaranteed allocation-free during processStereo().
 */
class AudioEffect {
public:
    virtual ~AudioEffect() = default;

    virtual void prepare(float sampleRate) = 0;
    virtual void reset() = 0;
    virtual void processStereo(float* left, float* right, int32_t numFrames) noexcept = 0;

    void setEnabled(bool enabled) noexcept {
        mEnabled.store(enabled, std::memory_order_relaxed);
    }

    bool isEnabled() const noexcept {
        return mEnabled.load(std::memory_order_relaxed);
    }

protected:
    std::atomic<bool> mEnabled{false};
    float mSampleRate{48000.0f};
};

/**
 * Stereo 2nd-order IIR Biquad filter (Transposed Direct Form II).
 */
class BiquadFilter {
public:
    enum class Type {
        HighPass,
        LowPass,
        LowShelf,
        HighShelf,
        Peaking
    };

    void configure(Type type, float sampleRate, float freqHz, float q, float gainDb = 0.0f) noexcept {
        const float sr = std::max(8000.0f, sampleRate);
        const float fc = clampFloat(freqHz, 20.0f, sr * 0.45f);
        const float w0 = 2.0f * kPi * fc / sr;
        const float cosW0 = std::cos(w0);
        const float sinW0 = std::sin(w0);
        const float alpha = sinW0 / (2.0f * std::max(0.1f, q));
        const float a = std::pow(10.0f, gainDb / 40.0f);

        float b0 = 1.0f, b1 = 0.0f, b2 = 0.0f;
        float a0 = 1.0f, a1 = 0.0f, a2 = 0.0f;

        switch (type) {
            case Type::HighPass: {
                b0 = (1.0f + cosW0) * 0.5f;
                b1 = -(1.0f + cosW0);
                b2 = (1.0f + cosW0) * 0.5f;
                a0 = 1.0f + alpha;
                a1 = -2.0f * cosW0;
                a2 = 1.0f - alpha;
                break;
            }
            case Type::LowPass: {
                b0 = (1.0f - cosW0) * 0.5f;
                b1 = 1.0f - cosW0;
                b2 = (1.0f - cosW0) * 0.5f;
                a0 = 1.0f + alpha;
                a1 = -2.0f * cosW0;
                a2 = 1.0f - alpha;
                break;
            }
            case Type::LowShelf: {
                const float sqrtA2Alpha = 2.0f * std::sqrt(a) * alpha;
                b0 = a * ((a + 1.0f) - (a - 1.0f) * cosW0 + sqrtA2Alpha);
                b1 = 2.0f * a * ((a - 1.0f) - (a + 1.0f) * cosW0);
                b2 = a * ((a + 1.0f) - (a - 1.0f) * cosW0 - sqrtA2Alpha);
                a0 = (a + 1.0f) + (a - 1.0f) * cosW0 + sqrtA2Alpha;
                a1 = -2.0f * ((a - 1.0f) + (a + 1.0f) * cosW0);
                a2 = (a + 1.0f) + (a - 1.0f) * cosW0 - sqrtA2Alpha;
                break;
            }
            case Type::HighShelf: {
                const float sqrtA2Alpha = 2.0f * std::sqrt(a) * alpha;
                b0 = a * ((a + 1.0f) + (a - 1.0f) * cosW0 + sqrtA2Alpha);
                b1 = -2.0f * a * ((a - 1.0f) + (a + 1.0f) * cosW0);
                b2 = a * ((a + 1.0f) + (a - 1.0f) * cosW0 - sqrtA2Alpha);
                a0 = (a + 1.0f) - (a - 1.0f) * cosW0 + sqrtA2Alpha;
                a1 = 2.0f * ((a - 1.0f) - (a + 1.0f) * cosW0);
                a2 = (a + 1.0f) - (a - 1.0f) * cosW0 - sqrtA2Alpha;
                break;
            }
            case Type::Peaking: {
                b0 = 1.0f + alpha * a;
                b1 = -2.0f * cosW0;
                b2 = 1.0f - alpha * a;
                a0 = 1.0f + alpha / a;
                a1 = -2.0f * cosW0;
                a2 = 1.0f - alpha / a;
                break;
            }
        }

        const float invA0 = 1.0f / a0;
        mB0 = b0 * invA0;
        mB1 = b1 * invA0;
        mB2 = b2 * invA0;
        mA1 = a1 * invA0;
        mA2 = a2 * invA0;
    }

    void reset() noexcept {
        mZ1L = mZ2L = 0.0f;
        mZ1R = mZ2R = 0.0f;
    }

    inline float processLeft(float x) noexcept {
        const float y = mB0 * x + mZ1L;
        mZ1L = flushDenormal(mB1 * x - mA1 * y + mZ2L);
        mZ2L = flushDenormal(mB2 * x - mA2 * y);
        return y;
    }

    inline float processRight(float x) noexcept {
        const float y = mB0 * x + mZ1R;
        mZ1R = flushDenormal(mB1 * x - mA1 * y + mZ2R);
        mZ2R = flushDenormal(mB2 * x - mA2 * y);
        return y;
    }

private:
    float mB0{1.0f}, mB1{0.0f}, mB2{0.0f}, mA1{0.0f}, mA2{0.0f};
    float mZ1L{0.0f}, mZ2L{0.0f};
    float mZ1R{0.0f}, mZ2R{0.0f};
};

/**
 * Lock-free Single-Producer Single-Consumer (SPSC) RingBuffer for stereo float frames.
 * Power-of-two capacity ensures fast bitwise index wrapping with zero mutexes.
 */
class LockFreeStereoRingBuffer {
public:
    explicit LockFreeStereoRingBuffer(size_t capacityFramesPowerOfTwo = 16384)
        : mCapacity(nextPowerOfTwo(capacityFramesPowerOfTwo)),
          mMask(mCapacity - 1),
          mBuffer(mCapacity * 2, 0.0f) {}

    size_t writeFrames(const float* interleavedStereo, size_t numFrames) noexcept {
        const size_t writeIdx = mWriteIndex.load(std::memory_order_relaxed);
        const size_t readIdx = mReadIndex.load(std::memory_order_acquire);
        const size_t available = mCapacity - (writeIdx - readIdx);
        const size_t toWrite = std::min(numFrames, available);

        for (size_t i = 0; i < toWrite; ++i) {
            const size_t pos = ((writeIdx + i) & mMask) * 2;
            mBuffer[pos] = interleavedStereo[i * 2];
            mBuffer[pos + 1] = interleavedStereo[i * 2 + 1];
        }

        mWriteIndex.store(writeIdx + toWrite, std::memory_order_release);
        return toWrite;
    }

    size_t readFrames(float* outLeft, float* outRight, size_t numFrames) noexcept {
        const size_t readIdx = mReadIndex.load(std::memory_order_relaxed);
        const size_t writeIdx = mWriteIndex.load(std::memory_order_acquire);
        const size_t available = writeIdx - readIdx;
        const size_t toRead = std::min(numFrames, available);

        for (size_t i = 0; i < toRead; ++i) {
            const size_t pos = ((readIdx + i) & mMask) * 2;
            outLeft[i] = mBuffer[pos];
            outRight[i] = mBuffer[pos + 1];
        }
        for (size_t i = toRead; i < numFrames; ++i) {
            outLeft[i] = 0.0f;
            outRight[i] = 0.0f;
        }

        mReadIndex.store(readIdx + toRead, std::memory_order_release);
        return toRead;
    }

    size_t availableFrames() const noexcept {
        return mWriteIndex.load(std::memory_order_acquire) -
               mReadIndex.load(std::memory_order_acquire);
    }

    void clear() noexcept {
        mReadIndex.store(0, std::memory_order_relaxed);
        mWriteIndex.store(0, std::memory_order_relaxed);
    }

private:
    static size_t nextPowerOfTwo(size_t n) noexcept {
        size_t p = 1;
        while (p < n) p <<= 1;
        return p;
    }

    const size_t mCapacity;
    const size_t mMask;
    std::vector<float> mBuffer;
    alignas(64) std::atomic<size_t> mWriteIndex{0};
    alignas(64) std::atomic<size_t> mReadIndex{0};
};

} // namespace rsplive
