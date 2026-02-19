package com.snapclaw.viewmodel

import android.app.Application
import android.graphics.Bitmap
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.snapclaw.camera.PhoneCameraManager
import com.snapclaw.gemini.AudioManager
import com.snapclaw.gemini.GeminiConfig
import com.snapclaw.gemini.GeminiConnectionState
import com.snapclaw.gemini.GeminiLiveService
import com.snapclaw.openclaw.OpenClawBridge
import com.snapclaw.openclaw.OpenClawConnectionState
import com.snapclaw.openclaw.ToolCallRouter
import com.snapclaw.service.StreamingForegroundService
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

sealed class SessionMode {
    object Glasses : SessionMode()
    object Phone : SessionMode()
}

sealed class StreamState {
    object Idle : StreamState()
    object Starting : StreamState()
    object Streaming : StreamState()
    data class Error(val message: String) : StreamState()
}

data class GeminiSessionState(
    val isConnected: Boolean = false,
    val isModelSpeaking: Boolean = false,
    val inputTranscript: String = "",
    val outputTranscript: String = "",
    val connectionState: GeminiConnectionState = GeminiConnectionState.Disconnected
)

class GeminiSessionViewModel(application: Application) : AndroidViewModel(application) {
    companion object {
        private const val TAG = "GeminiSessionVM"
    }

    private val geminiService = GeminiLiveService()
    private val audioManager = AudioManager(application)
    val openClawBridge = OpenClawBridge()
    private val toolCallRouter = ToolCallRouter(openClawBridge)
    val phoneCameraManager = PhoneCameraManager(application)

    private val _sessionMode = MutableStateFlow<SessionMode>(SessionMode.Glasses)
    val sessionMode: StateFlow<SessionMode> = _sessionMode.asStateFlow()

    private val _streamState = MutableStateFlow<StreamState>(StreamState.Idle)
    val streamState: StateFlow<StreamState> = _streamState.asStateFlow()

    private val _geminiState = MutableStateFlow(GeminiSessionState())
    val geminiState: StateFlow<GeminiSessionState> = _geminiState.asStateFlow()

    private val _openClawConnectionState = MutableStateFlow<OpenClawConnectionState>(OpenClawConnectionState.NotConfigured)
    val openClawConnectionState: StateFlow<OpenClawConnectionState> = _openClawConnectionState.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private var videoFrameJob: Job? = null
    private var openClawConfig: Triple<String, Int, String>? = null
    private var lastVideoFrameTime = 0L

    init {
        setupGeminiCallbacks()
        setupAudioCallbacks()
        setupPhoneCameraCallbacks()

        // Monitor connection states
        viewModelScope.launch {
            geminiService.connectionState.collect { state ->
                _geminiState.value = _geminiState.value.copy(
                    connectionState = state,
                    isConnected = state is GeminiConnectionState.Ready
                )

                when (state) {
                    is GeminiConnectionState.Ready -> {
                        _streamState.value = StreamState.Streaming
                    }
                    is GeminiConnectionState.Error -> {
                        _streamState.value = StreamState.Error(state.message)
                        _lastError.value = state.message
                    }
                    is GeminiConnectionState.Disconnected -> {
                        if (_streamState.value is StreamState.Streaming) {
                            _streamState.value = StreamState.Idle
                            StreamingForegroundService.stop(getApplication())
                        }
                    }
                    else -> {}
                }
            }
        }

        viewModelScope.launch {
            geminiService.isModelSpeaking.collect { isSpeaking ->
                _geminiState.value = _geminiState.value.copy(isModelSpeaking = isSpeaking)
                // Mute mic when model is speaking to prevent echo (phone mode)
                if (_sessionMode.value == SessionMode.Phone) {
                    audioManager.setMicMuted(isSpeaking)
                }
            }
        }

        viewModelScope.launch {
            openClawBridge.connectionState.collect { state ->
                _openClawConnectionState.value = state
            }
        }
    }

    private fun setupGeminiCallbacks() {
        geminiService.onAudioReceived = { audioData ->
            audioManager.queueAudioData(audioData)
        }

        geminiService.onTurnComplete = {
            Log.d(TAG, "Turn complete")
        }

        geminiService.onInterrupted = {
            Log.d(TAG, "Interrupted")
            audioManager.clearPlaybackQueue()
        }

        geminiService.onDisconnected = { reason ->
            Log.d(TAG, "Disconnected: $reason")
            _lastError.value = reason
            _streamState.value = StreamState.Idle
            StreamingForegroundService.stop(getApplication())
        }

        geminiService.onInputTranscription = { text ->
            _geminiState.value = _geminiState.value.copy(inputTranscript = text)
        }

        geminiService.onOutputTranscription = { text ->
            _geminiState.value = _geminiState.value.copy(outputTranscript = text)
        }

        geminiService.onToolCall = { toolCall ->
            viewModelScope.launch {
                openClawConfig?.let { (host, port, token) ->
                    try {
                        val responseJson = toolCallRouter.handleToolCall(toolCall, host, port, token)
                        geminiService.sendToolResponse(responseJson)
                    } catch (e: Exception) {
                        Log.e(TAG, "Tool call failed", e)
                    }
                } ?: run {
                    Log.w(TAG, "Tool call received but OpenClaw not configured")
                }
            }
        }

        geminiService.onToolCallCancellation = { cancellation ->
            toolCallRouter.cancelToolCalls(cancellation)
        }
    }

    private fun setupAudioCallbacks() {
        audioManager.onAudioData = { audioData ->
            geminiService.sendAudio(audioData)
        }
    }

    private fun setupPhoneCameraCallbacks() {
        phoneCameraManager.onFrameAvailable = { bitmap ->
            if (_sessionMode.value == SessionMode.Phone &&
                geminiService.connectionState.value is GeminiConnectionState.Ready) {
                sendVideoFrameThrottled(bitmap)
            }
        }
    }

    fun startSession(mode: SessionMode) {
        if (_streamState.value is StreamState.Starting || _streamState.value is StreamState.Streaming) {
            Log.w(TAG, "Session already active, ignoring startSession")
            return
        }

        _sessionMode.value = mode
        _streamState.value = StreamState.Starting
        _geminiState.value = GeminiSessionState()

        viewModelScope.launch {
            // Load config
            val apiKey = GeminiConfig.getApiKey(getApplication()).first()
            val systemPrompt = GeminiConfig.getSystemPrompt(getApplication()).first()
            val host = GeminiConfig.getOpenClawHost(getApplication()).first()
            val port = GeminiConfig.getOpenClawPort(getApplication()).first()
            val token = GeminiConfig.getOpenClawGatewayToken(getApplication()).first()

            if (!GeminiConfig.isConfigured(apiKey)) {
                _lastError.value = "Gemini API key not configured. Go to Settings to add your key."
                _streamState.value = StreamState.Error("Gemini API key not configured")
                return@launch
            }

            openClawConfig = Triple(host, port, token)

            // Check OpenClaw connection if configured
            if (GeminiConfig.isOpenClawConfigured(host, token)) {
                openClawBridge.checkConnection(host, port, token)
            }

            // Start audio with appropriate mode
            val isPhoneMode = mode == SessionMode.Phone
            audioManager.startPlayback()
            val recordingStarted = audioManager.startRecording(usePhoneMode = isPhoneMode)
            if (!recordingStarted) {
                _lastError.value = "Failed to start microphone. Check audio permission."
                _streamState.value = StreamState.Error("Microphone unavailable")
                return@launch
            }

            // Connect to Gemini
            val success = geminiService.connect(apiKey, systemPrompt)
            if (success) {
                // Start foreground service to keep process alive when screen off
                StreamingForegroundService.start(getApplication())
            } else {
                _streamState.value = StreamState.Error("Failed to connect to Gemini")
                _lastError.value = "Failed to connect to Gemini. Check your API key and internet connection."
                audioManager.stopRecording()
                audioManager.stopPlayback()
            }
        }
    }

    fun stopSession() {
        // Stop foreground service
        StreamingForegroundService.stop(getApplication())

        videoFrameJob?.cancel()
        videoFrameJob = null

        geminiService.disconnect()
        audioManager.stopRecording()
        audioManager.stopPlayback()

        if (_sessionMode.value == SessionMode.Phone) {
            phoneCameraManager.stopCamera()
        }

        _streamState.value = StreamState.Idle
        _geminiState.value = GeminiSessionState()
        openClawBridge.resetSession()
    }

    /**
     * Send a video frame from glasses, throttled to ~1fps.
     */
    fun sendVideoFrame(bitmap: Bitmap) {
        if (geminiService.connectionState.value is GeminiConnectionState.Ready) {
            sendVideoFrameThrottled(bitmap)
        }
    }

    private fun sendVideoFrameThrottled(bitmap: Bitmap) {
        val now = System.currentTimeMillis()
        if (now - lastVideoFrameTime >= GeminiConfig.VIDEO_FRAME_INTERVAL_MS) {
            lastVideoFrameTime = now
            geminiService.sendVideoFrame(bitmap)
        }
    }

    fun clearError() {
        _lastError.value = null
    }

    override fun onCleared() {
        super.onCleared()
        stopSession()
        geminiService.cleanup()
        audioManager.cleanup()
        phoneCameraManager.cleanup()
    }
}
