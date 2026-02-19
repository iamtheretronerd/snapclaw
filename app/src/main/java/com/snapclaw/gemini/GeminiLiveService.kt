package com.snapclaw.gemini

import android.graphics.Bitmap
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.doubleOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import com.snapclaw.openclaw.GeminiToolCall
import com.snapclaw.openclaw.GeminiToolCallCancellation
import com.snapclaw.openclaw.ToolDeclarations

sealed class GeminiConnectionState {
    object Disconnected : GeminiConnectionState()
    object Connecting : GeminiConnectionState()
    object SettingUp : GeminiConnectionState()
    object Ready : GeminiConnectionState()
    data class Error(val message: String) : GeminiConnectionState()
}

class GeminiLiveService {
    companion object {
        private const val TAG = "GeminiLiveService"
    }

    private val _connectionState = MutableStateFlow<GeminiConnectionState>(GeminiConnectionState.Disconnected)
    val connectionState: StateFlow<GeminiConnectionState> = _connectionState.asStateFlow()

    private val _isModelSpeaking = MutableStateFlow(false)
    val isModelSpeaking: StateFlow<Boolean> = _isModelSpeaking.asStateFlow()

    var onAudioReceived: ((ByteArray) -> Unit)? = null
    var onTurnComplete: (() -> Unit)? = null
    var onInterrupted: (() -> Unit)? = null
    var onDisconnected: ((String?) -> Unit)? = null
    var onInputTranscription: ((String) -> Unit)? = null
    var onOutputTranscription: ((String) -> Unit)? = null
    var onToolCall: ((GeminiToolCall) -> Unit)? = null
    var onToolCallCancellation: ((GeminiToolCallCancellation) -> Unit)? = null

    private var webSocket: WebSocket? = null
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS) // No read timeout for WebSocket
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var connectContinuation: kotlinx.coroutines.CancellableContinuation<Boolean>? = null
    private var lastUserSpeechEnd: Long = 0
    private var responseLatencyLogged = false
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun connect(apiKey: String, systemPrompt: String): Boolean = withContext(Dispatchers.IO) {
        val url = GeminiConfig.getWebSocketUrl(apiKey) ?: run {
            _connectionState.value = GeminiConnectionState.Error("No API key configured")
            return@withContext false
        }

        _connectionState.value = GeminiConnectionState.Connecting

        val request = Request.Builder()
            .url(url)
            .build()

        return@withContext suspendCancellableCoroutine { continuation ->
            connectContinuation = continuation

            val listener = object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    Log.d(TAG, "WebSocket opened")
                    _connectionState.value = GeminiConnectionState.SettingUp
                    sendSetupMessage(systemPrompt)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleMessage(text)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    handleMessage(bytes.utf8())
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    Log.d(TAG, "WebSocket closing: $code - $reason")
                    webSocket.close(code, reason)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    Log.d(TAG, "WebSocket closed: $code - $reason")
                    handleDisconnect("Connection closed (code $code: $reason)")
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    Log.e(TAG, "WebSocket failure", t)
                    handleDisconnect(t.message)
                }
            }

            this@GeminiLiveService.webSocket = client.newWebSocket(request, listener)

            // Timeout after 15 seconds
            serviceScope.launch {
                delay(15000)
                if (_connectionState.value == GeminiConnectionState.Connecting ||
                    _connectionState.value == GeminiConnectionState.SettingUp) {
                    handleDisconnect("Connection timed out")
                }
            }

            continuation.invokeOnCancellation {
                disconnect()
            }
        }
    }

    fun disconnect() {
        webSocket?.close(1000, "User disconnect")
        webSocket = null
        _connectionState.value = GeminiConnectionState.Disconnected
        _isModelSpeaking.value = false
        connectContinuation?.resume(false)
        connectContinuation = null
    }

    fun sendAudio(data: ByteArray) {
        if (_connectionState.value != GeminiConnectionState.Ready) return

        val base64 = android.util.Base64.encodeToString(data, android.util.Base64.NO_WRAP)
        val message = buildJsonObject {
            put("realtimeInput", buildJsonObject {
                put("audio", buildJsonObject {
                    put("mimeType", "audio/pcm;rate=16000")
                    put("data", base64)
                })
            })
        }
        sendMessage(message.toString())
    }

    fun sendVideoFrame(bitmap: Bitmap) {
        if (_connectionState.value != GeminiConnectionState.Ready) return

        val outputStream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, GeminiConfig.VIDEO_JPEG_QUALITY, outputStream)
        val byteArray = outputStream.toByteArray()
        val base64 = android.util.Base64.encodeToString(byteArray, android.util.Base64.NO_WRAP)

        val message = buildJsonObject {
            put("realtimeInput", buildJsonObject {
                put("video", buildJsonObject {
                    put("mimeType", "image/jpeg")
                    put("data", base64)
                })
            })
        }
        sendMessage(message.toString())
    }

    /**
     * Send a pre-serialized tool response JSON string to Gemini.
     */
    fun sendToolResponse(jsonString: String) {
        Log.d(TAG, "Sending tool response: ${jsonString.take(200)}")
        sendMessage(jsonString)
    }

    private fun sendSetupMessage(systemPrompt: String) {
        val setup = buildJsonObject {
            put("setup", buildJsonObject {
                put("model", GeminiConfig.MODEL)
                put("generationConfig", buildJsonObject {
                    putJsonArray("responseModalities") {
                        add(JsonPrimitive("AUDIO"))
                    }
                    put("thinkingConfig", buildJsonObject {
                        put("thinkingBudget", 0)
                    })
                })
                put("systemInstruction", buildJsonObject {
                    putJsonArray("parts") {
                        add(buildJsonObject {
                            put("text", systemPrompt)
                        })
                    }
                })
                putJsonArray("tools") {
                    add(buildJsonObject {
                        put("functionDeclarations", buildDeclarationsArray())
                    })
                }
                put("realtimeInputConfig", buildJsonObject {
                    put("automaticActivityDetection", buildJsonObject {
                        put("disabled", false)
                        put("startOfSpeechSensitivity", "START_SENSITIVITY_HIGH")
                        put("endOfSpeechSensitivity", "END_SENSITIVITY_LOW")
                        put("silenceDurationMs", 500)
                        put("prefixPaddingMs", 40)
                    })
                    put("activityHandling", "START_OF_ACTIVITY_INTERRUPTS")
                    put("turnCoverage", "TURN_INCLUDES_ALL_INPUT")
                })
                put("inputAudioTranscription", buildJsonObject { })
                put("outputAudioTranscription", buildJsonObject { })
            })
        }
        sendMessage(setup.toString())
    }

    private fun buildDeclarationsArray(): JsonArray {
        val declarations = ToolDeclarations.allDeclarations()
        return JsonArray(declarations.map { decl ->
            JsonObject(decl.mapValues { (_, value) ->
                when (value) {
                    is String -> JsonPrimitive(value)
                    is List<*> -> JsonArray(value.map { JsonPrimitive(it.toString()) })
                    is Map<*, *> -> buildJsonFromMap(value as Map<String, *>)
                    else -> JsonPrimitive(value.toString())
                }
            })
        })
    }

    private fun buildJsonFromMap(map: Map<String, *>): JsonObject {
        return JsonObject(map.mapValues { (_, value) ->
            when (value) {
                is String -> JsonPrimitive(value)
                is List<*> -> JsonArray(value.map { JsonPrimitive(it.toString()) })
                is Map<*, *> -> buildJsonFromMap(value as Map<String, *>)
                else -> JsonPrimitive(value.toString())
            }
        })
    }

    private fun sendMessage(message: String) {
        val sent = webSocket?.send(message) ?: false
        if (!sent) {
            Log.w(TAG, "Failed to send message (WebSocket may be closed)")
        }
    }

    private fun handleMessage(text: String) {
        try {
            val element = json.parseToJsonElement(text)
            val jsonObj = element as? JsonObject ?: return

            // Setup complete
            if (jsonObj.containsKey("setupComplete")) {
                Log.d(TAG, "Setup complete - ready for streaming")
                _connectionState.value = GeminiConnectionState.Ready
                connectContinuation?.resume(true)
                connectContinuation = null
                return
            }

            // GoAway - server will close soon
            val goAway = jsonObj["goAway"] as? JsonObject
            if (goAway != null) {
                val timeLeft = goAway["timeLeft"] as? JsonObject
                val seconds = (timeLeft?.get("seconds") as? JsonPrimitive)?.intOrNull ?: 0
                Log.w(TAG, "GoAway received, server closing in ${seconds}s")
                handleDisconnect("Server closing (time left: ${seconds}s)")
                return
            }

            // Tool call from model
            val mapData = jsonObj.toMap()
            val toolCall = GeminiToolCall.fromJson(mapData)
            if (toolCall?.toolCall != null) {
                Log.d(TAG, "Tool call received: ${toolCall.toolCall.functionCalls.size} function(s)")
                onToolCall?.invoke(toolCall)
                return
            }

            // Tool call cancellation
            val cancellation = GeminiToolCallCancellation.fromJson(mapData)
            if (cancellation?.toolCallCancellation != null) {
                Log.d(TAG, "Tool call cancellation: ${cancellation.ids.joinToString(", ")}")
                onToolCallCancellation?.invoke(cancellation)
                return
            }

            // Server content
            val serverContent = jsonObj["serverContent"] as? JsonObject
            if (serverContent != null) {
                handleServerContent(serverContent)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error handling message", e)
        }
    }

    private fun handleServerContent(serverContent: JsonObject) {
        // Interrupted
        val interrupted = serverContent["interrupted"]
        if (interrupted != null && interrupted.toString() == "true") {
            _isModelSpeaking.value = false
            onInterrupted?.invoke()
            return
        }

        // Model turn (audio/text)
        val modelTurn = serverContent["modelTurn"] as? JsonObject
        val parts = modelTurn?.get("parts") as? JsonArray
        parts?.forEach { part ->
            val partObj = part as? JsonObject ?: return@forEach
            val inlineData = partObj["inlineData"] as? JsonObject
            if (inlineData != null) {
                val mimeType = (inlineData["mimeType"] as? JsonPrimitive)?.content ?: ""
                if (mimeType.startsWith("audio/pcm")) {
                    val base64Data = (inlineData["data"] as? JsonPrimitive)?.content ?: ""
                    val audioData = android.util.Base64.decode(base64Data, android.util.Base64.DEFAULT)

                    if (!_isModelSpeaking.value) {
                        _isModelSpeaking.value = true
                        // Log latency
                        if (lastUserSpeechEnd > 0 && !responseLatencyLogged) {
                            val latency = System.currentTimeMillis() - lastUserSpeechEnd
                            Log.d(TAG, "[Latency] ${latency}ms (user speech end -> first audio)")
                            responseLatencyLogged = true
                        }
                    }
                    onAudioReceived?.invoke(audioData)
                }
            }

            val text = (partObj["text"] as? JsonPrimitive)?.content
            if (text != null && text.isNotEmpty()) {
                Log.d(TAG, "Gemini text: $text")
            }
        }

        // Turn complete
        val turnComplete = serverContent["turnComplete"]
        if (turnComplete != null && turnComplete.toString() == "true") {
            _isModelSpeaking.value = false
            responseLatencyLogged = false
            onTurnComplete?.invoke()
        }

        // Input transcription
        val inputTranscription = serverContent["inputTranscription"] as? JsonObject
        val inputText = (inputTranscription?.get("text") as? JsonPrimitive)?.content
        if (inputText != null && inputText.isNotEmpty()) {
            Log.d(TAG, "You: $inputText")
            lastUserSpeechEnd = System.currentTimeMillis()
            responseLatencyLogged = false
            onInputTranscription?.invoke(inputText)
        }

        // Output transcription
        val outputTranscription = serverContent["outputTranscription"] as? JsonObject
        val outputText = (outputTranscription?.get("text") as? JsonPrimitive)?.content
        if (outputText != null && outputText.isNotEmpty()) {
            Log.d(TAG, "AI: $outputText")
            onOutputTranscription?.invoke(outputText)
        }
    }

    private fun handleDisconnect(reason: String?) {
        _connectionState.value = GeminiConnectionState.Disconnected
        _isModelSpeaking.value = false
        connectContinuation?.resume(false)
        connectContinuation = null
        onDisconnected?.invoke(reason)
    }

    private fun JsonObject.toMap(): Map<String, Any?> {
        return this.entries.associate { (key, element) ->
            key to when (element) {
                is JsonPrimitive -> {
                    if (element.isString) element.content
                    else element.booleanOrNull ?: element.intOrNull ?: element.longOrNull ?: element.doubleOrNull ?: element.content
                }
                is JsonObject -> element.toMap()
                is JsonArray -> element.map {
                    when (it) {
                        is JsonObject -> it.toMap()
                        is JsonPrimitive -> {
                            if (it.isString) it.content
                            else it.booleanOrNull ?: it.intOrNull ?: it.longOrNull ?: it.doubleOrNull ?: it.content
                        }
                        else -> it.toString()
                    }
                }
                else -> element.toString()
            }
        }
    }

    fun cleanup() {
        disconnect()
        serviceScope.cancel()
    }
}
