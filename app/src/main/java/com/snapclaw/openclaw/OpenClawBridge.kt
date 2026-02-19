package com.snapclaw.openclaw

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

sealed class OpenClawConnectionState {
    object NotConfigured : OpenClawConnectionState()
    object Checking : OpenClawConnectionState()
    object Connected : OpenClawConnectionState()
    data class Unreachable(val reason: String) : OpenClawConnectionState()
}

class OpenClawBridge {
    companion object {
        private const val TAG = "OpenClawBridge"
    }

    private val _lastToolCallStatus = MutableStateFlow<ToolCallStatus>(ToolCallStatus.Idle)
    val lastToolCallStatus: StateFlow<ToolCallStatus> = _lastToolCallStatus.asStateFlow()

    private val _connectionState = MutableStateFlow<OpenClawConnectionState>(OpenClawConnectionState.NotConfigured)
    val connectionState: StateFlow<OpenClawConnectionState> = _connectionState.asStateFlow()

    private val client = OkHttpClient.Builder()
        .connectTimeout(120, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()

    private val pingClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    private var sessionKey: String = newSessionKey()
    private val conversationHistory = mutableListOf<Map<String, String>>()
    private val maxHistoryTurns = 10
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun checkConnection(host: String, port: Int, token: String) {
        if (host == "http://YOUR_MAC_HOSTNAME.local" || token == "YOUR_OPENCLAW_GATEWAY_TOKEN") {
            _connectionState.value = OpenClawConnectionState.NotConfigured
            return
        }

        _connectionState.value = OpenClawConnectionState.Checking

        val url = "$host:$port/v1/chat/completions"
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .get()
            .build()

        try {
            withContext(Dispatchers.IO) {
                pingClient.newCall(request).execute().use { response ->
                    // Any response from the server means it's reachable
                    // GET on a POST endpoint typically returns 405 Method Not Allowed, which is fine
                    if (response.code in 200..499) {
                        _connectionState.value = OpenClawConnectionState.Connected
                        Log.d(TAG, "Gateway reachable (HTTP ${response.code})")
                    } else {
                        _connectionState.value = OpenClawConnectionState.Unreachable("HTTP ${response.code}")
                    }
                }
            }
        } catch (e: IOException) {
            _connectionState.value = OpenClawConnectionState.Unreachable(e.message ?: "Connection failed")
            Log.e(TAG, "Gateway unreachable: ${e.message}")
        }
    }

    fun resetSession() {
        sessionKey = newSessionKey()
        conversationHistory.clear()
        Log.d(TAG, "New session: $sessionKey")
    }

    suspend fun delegateTask(
        task: String,
        toolName: String = "execute",
        host: String,
        port: Int,
        token: String
    ): ToolCallResult = withContext(Dispatchers.IO) {
        _lastToolCallStatus.value = ToolCallStatus.Executing(toolName)

        val url = "$host:$port/v1/chat/completions"

        // Add new user message to history
        conversationHistory.add(mapOf("role" to "user", "content" to task))

        // Trim history
        if (conversationHistory.size > maxHistoryTurns * 2) {
            conversationHistory.subList(0, conversationHistory.size - maxHistoryTurns * 2).clear()
        }

        val requestBody = buildJsonObject {
            put("model", "openclaw")
            putJsonArray("messages") {
                conversationHistory.forEach { message ->
                    add(buildJsonObject {
                        put("role", message["role"])
                        put("content", message["content"])
                    })
                }
            }
            put("stream", false)
        }

        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/json")
            .header("x-openclaw-session-key", sessionKey)
            .post(requestBody.toString().toRequestBody("application/json".toMediaType()))
            .build()

        Log.d(TAG, "Sending ${conversationHistory.size} messages in conversation")

        try {
            client.newCall(request).execute().use { response ->
                val body = response.body?.string() ?: ""

                if (response.code !in 200..299) {
                    val errorMsg = "HTTP ${response.code} - ${body.take(200)}"
                    Log.e(TAG, "Chat failed: $errorMsg")
                    _lastToolCallStatus.value = ToolCallStatus.Failed(toolName, errorMsg)
                    return@withContext ToolCallResult.Failure("Agent returned HTTP ${response.code}")
                }

                // Parse response
                try {
                    val jsonResponse = json.parseToJsonElement(body)
                    val jsonObj = jsonResponse as? JsonObject
                    val choices = jsonObj?.get("choices") as? JsonArray
                    val firstChoice = choices?.getOrNull(0) as? JsonObject
                    val message = firstChoice?.get("message") as? JsonObject
                    val contentElement = message?.get("content")
                    val content = if (contentElement is JsonPrimitive) contentElement.content else contentElement?.toString()

                    if (content != null) {
                        conversationHistory.add(mapOf("role" to "assistant", "content" to content))
                        Log.d(TAG, "Agent result: ${content.take(200)}")
                        _lastToolCallStatus.value = ToolCallStatus.Completed(toolName)
                        return@withContext ToolCallResult.Success(content)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to parse response as JSON, using raw: ${e.message}")
                }

                // Fallback to raw response
                conversationHistory.add(mapOf("role" to "assistant", "content" to body))
                Log.d(TAG, "Agent raw: ${body.take(200)}")
                _lastToolCallStatus.value = ToolCallStatus.Completed(toolName)
                return@withContext ToolCallResult.Success(body)
            }
        } catch (e: IOException) {
            Log.e(TAG, "Agent error: ${e.message}")
            _lastToolCallStatus.value = ToolCallStatus.Failed(toolName, e.message ?: "Unknown error")
            return@withContext ToolCallResult.Failure("Agent error: ${e.message}")
        }
    }

    private fun newSessionKey(): String {
        val timestamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(Date())
        return "agent:main:glass:$timestamp"
    }
}
