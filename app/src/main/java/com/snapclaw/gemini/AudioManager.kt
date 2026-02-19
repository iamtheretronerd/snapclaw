package com.snapclaw.gemini

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager as AndroidAudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Process
import android.util.Log
import androidx.core.app.ActivityCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.LinkedBlockingQueue

class AudioManager(private val context: Context) {
    companion object {
        private const val TAG = "AudioManager"
        private const val INPUT_SAMPLE_RATE = 16000
        private const val OUTPUT_SAMPLE_RATE = 24000
        private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        private const val BUFFER_SIZE_MULTIPLIER = 2
        private const val CHUNK_DURATION_MS = 100
        private const val PLAYBACK_BUFFER_SIZE = 50 // Larger buffer for smoother playback
    }

    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private val recordingScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var isRecording = false
    private var isPlaying = false
    private var shouldMuteMic = false

    private val playbackQueue = LinkedBlockingQueue<ByteArray>()
    private var recordingJob: Job? = null
    private var playbackThread: Thread? = null

    var onAudioData: ((ByteArray) -> Unit)? = null

    fun startRecording(usePhoneMode: Boolean = false): Boolean {
        if (ActivityCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Log.e(TAG, "Record audio permission not granted")
            return false
        }

        if (isRecording) return true

        val minBufferSize = AudioRecord.getMinBufferSize(INPUT_SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        if (minBufferSize == AudioRecord.ERROR || minBufferSize == AudioRecord.ERROR_BAD_VALUE) {
            Log.e(TAG, "Invalid buffer size: $minBufferSize")
            return false
        }
        val bufferSize = minBufferSize * BUFFER_SIZE_MULTIPLIER

        // VOICE_COMMUNICATION provides built-in echo cancellation (AEC)
        // For phone mode, this is critical since mic and speaker are co-located
        // For glasses mode, mic is on glasses so AEC is less critical but still helpful
        val audioSource = MediaRecorder.AudioSource.VOICE_COMMUNICATION

        try {
            audioRecord = AudioRecord(
                audioSource,
                INPUT_SAMPLE_RATE,
                CHANNEL_CONFIG,
                AUDIO_FORMAT,
                bufferSize
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create AudioRecord", e)
            return false
        }

        if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "AudioRecord initialization failed")
            audioRecord?.release()
            audioRecord = null
            return false
        }

        audioRecord?.startRecording()
        isRecording = true

        recordingJob = recordingScope.launch {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)

            // 100ms chunks at 16kHz, 16-bit mono = 3200 bytes
            val chunkSize = (INPUT_SAMPLE_RATE * 2 * CHUNK_DURATION_MS / 1000)
            val buffer = ByteArray(chunkSize)

            while (isActive && isRecording) {
                if (shouldMuteMic) {
                    // Send silence when muted (Gemini needs continuous audio stream)
                    val silence = ByteArray(chunkSize)
                    onAudioData?.invoke(silence)
                    delay(CHUNK_DURATION_MS.toLong())
                    continue
                }

                val read = audioRecord?.read(buffer, 0, buffer.size) ?: 0
                if (read > 0) {
                    // Send ALL audio to Gemini - it has its own VAD
                    // Don't filter here, let Gemini handle voice activity detection
                    val audioData = buffer.copyOf(read)
                    onAudioData?.invoke(audioData)
                } else if (read < 0) {
                    Log.e(TAG, "AudioRecord read error: $read")
                    delay(10)
                }
            }
        }

        Log.d(TAG, "Recording started (source=$audioSource, rate=$INPUT_SAMPLE_RATE)")
        return true
    }

    fun stopRecording() {
        isRecording = false
        recordingJob?.cancel()
        recordingJob = null
        try {
            audioRecord?.stop()
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping AudioRecord", e)
        }
        audioRecord?.release()
        audioRecord = null
        Log.d(TAG, "Recording stopped")
    }

    fun startPlayback(): Boolean {
        if (isPlaying) return true

        val minBufferSize = AudioTrack.getMinBufferSize(
            OUTPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AUDIO_FORMAT
        )
        if (minBufferSize == AudioTrack.ERROR || minBufferSize == AudioTrack.ERROR_BAD_VALUE) {
            Log.e(TAG, "Invalid playback buffer size: $minBufferSize")
            return false
        }
        val bufferSize = minBufferSize * BUFFER_SIZE_MULTIPLIER

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        val format = AudioFormat.Builder()
            .setSampleRate(OUTPUT_SAMPLE_RATE)
            .setEncoding(AUDIO_FORMAT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()

        try {
            audioTrack = AudioTrack.Builder()
                .setAudioAttributes(audioAttributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create AudioTrack", e)
            return false
        }

        audioTrack?.play()
        isPlaying = true

        // Use a dedicated thread with blocking take() so AudioTrack.write()
        // naturally rate-limits playback to exactly 24kHz.
        // A coroutine poll()+delay() loop causes audio to play too fast
        // when chunks accumulate in the queue.
        playbackThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)

            while (isPlaying) {
                try {
                    val data = playbackQueue.take() // blocks until data available
                    audioTrack?.write(data, 0, data.size) // blocks until buffer space available
                } catch (e: InterruptedException) {
                    break
                }
            }
        }, "AudioPlayback").also { it.start() }

        Log.d(TAG, "Playback started (rate=$OUTPUT_SAMPLE_RATE)")
        return true
    }

    fun stopPlayback() {
        isPlaying = false
        playbackThread?.interrupt()
        playbackThread = null
        playbackQueue.clear()
        try {
            audioTrack?.stop()
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping AudioTrack", e)
        }
        audioTrack?.release()
        audioTrack = null
        Log.d(TAG, "Playback stopped")
    }

    fun queueAudioData(data: ByteArray) {
        if (!isPlaying) return
        playbackQueue.offer(data)
    }

    fun clearPlaybackQueue() {
        playbackQueue.clear()
    }

    fun setMicMuted(muted: Boolean) {
        shouldMuteMic = muted
    }

    fun isMicMuted(): Boolean = shouldMuteMic

    fun cleanup() {
        stopRecording()
        stopPlayback()
        recordingScope.cancel()
    }
}
