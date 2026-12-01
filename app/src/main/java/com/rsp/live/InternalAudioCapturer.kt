package com.rsp.live

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import androidx.annotation.RequiresApi
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Captures internal playback audio from the integrated YouTube WebView (USAGE_MEDIA / USAGE_UNKNOWN)
 * using Android 10+ AudioPlaybackCaptureConfiguration and streams float stereo PCM frames
 * directly into Channel 3 (C3) lock-free RingBuffer inside the C++ Oboe AudioEngine.
 *
 * Feedback-Loop Prevention:
 *   Oboe Master Output runs on AudioAttributes.USAGE_GAME, while this capturer
 *   explicitly calls excludeUsage(AudioAttributes.USAGE_GAME) and
 *   excludeUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).
 *   Therefore Master Output is never re-captured into Channel 3.
 */
class InternalAudioCapturer(private val context: Context) {

    private var audioRecord: AudioRecord? = null
    private var mediaProjection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var captureThread: Thread? = null
    private val isCapturing = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())

    var onCaptureStateChanged: ((Boolean, String?) -> Unit)? = null

    fun isRunning(): Boolean = isCapturing.get()

    @SuppressLint("MissingPermission")
    @RequiresApi(Build.VERSION_CODES.Q)
    fun startCapture(projection: MediaProjection, sampleRate: Int): Boolean {
        if (isCapturing.get()) return true

        return try {
            mediaProjection = projection
            val cb = object : MediaProjection.Callback() {
                override fun onStop() {
                    mainHandler.post {
                        if (isCapturing.get()) {
                            stopCapture()
                        }
                    }
                }
            }
            projectionCallback = cb
            projection.registerCallback(cb, mainHandler)

            val targetRate = if (sampleRate > 0) sampleRate else 48000

            val captureConfig = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .excludeUsage(AudioAttributes.USAGE_GAME)
                .excludeUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .build()

            val audioFormat = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .setSampleRate(targetRate)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()

            val minBufBytes = AudioRecord.getMinBufferSize(
                targetRate,
                AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_FLOAT
            ).coerceAtLeast(1024 * 8)

            val bufferSizeInBytes = minBufBytes.coerceAtLeast(2048 * 2 * 4)

            val record = AudioRecord.Builder()
                .setAudioFormat(audioFormat)
                .setBufferSizeInBytes(bufferSizeInBytes)
                .setAudioPlaybackCaptureConfig(captureConfig)
                .build()

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                stopCapture()
                onCaptureStateChanged?.invoke(false, "AudioRecord init failed")
                return false
            }

            audioRecord = record
            isCapturing.set(true)
            record.startRecording()

            captureThread = Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                val framesPerRead = 256
                val floatBuffer = FloatArray(framesPerRead * 2) // Stereo interleaved PCM float

                while (isCapturing.get()) {
                    val samplesRead = record.read(
                        floatBuffer,
                        0,
                        floatBuffer.size,
                        AudioRecord.READ_BLOCKING
                    )
                    if (samplesRead > 0) {
                        val frames = samplesRead / 2
                        if (frames > 0) {
                            AudioEngineBridge.nativePushYoutubeAudio(floatBuffer, frames)
                        }
                    } else if (samplesRead < 0) {
                        Log.w(TAG, "AudioRecord read error: $samplesRead")
                        break
                    }
                }
            }, "RspLive-YtAudioCapture").apply {
                start()
            }

            onCaptureStateChanged?.invoke(true, null)
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to start AudioPlaybackCapture", t)
            stopCapture()
            onCaptureStateChanged?.invoke(false, t.localizedMessage ?: "Capture error")
            false
        }
    }

    fun stopCapture() {
        val wasRunning = isCapturing.getAndSet(false)
        try {
            captureThread?.join(300)
        } catch (_: InterruptedException) {
        }
        captureThread = null

        try {
            audioRecord?.apply {
                if (recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    stop()
                }
                release()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Error stopping AudioRecord", t)
        }
        audioRecord = null

        try {
            projectionCallback?.let { cb ->
                mediaProjection?.unregisterCallback(cb)
            }
            mediaProjection?.stop()
        } catch (_: Throwable) {
        }
        projectionCallback = null
        mediaProjection = null

        MediaProjectionService.stop(context)
        if (wasRunning) {
            onCaptureStateChanged?.invoke(false, null)
        }
    }

    companion object {
        private const val TAG = "InternalAudioCapturer"
    }
}
