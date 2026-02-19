package com.snapclaw.openclaw

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

class ToolCallRouter(
    private val openClawBridge: OpenClawBridge
) {
    companion object {
        private const val TAG = "ToolCallRouter"
    }

    private val _pendingToolCalls = MutableStateFlow<Set<String>>(emptySet())
    val pendingToolCalls: StateFlow<Set<String>> = _pendingToolCalls.asStateFlow()

    /**
     * Handles a tool call from Gemini and returns the JSON string to send back.
     */
    suspend fun handleToolCall(
        toolCall: GeminiToolCall,
        host: String,
        port: Int,
        token: String
    ): String {
        val functionCalls = toolCall.toolCall?.functionCalls ?: emptyList()

        // Process all function calls first (suspend operations happen here)
        data class ProcessedCall(
            val id: String,
            val name: String,
            val response: JsonObject
        )

        val processedCalls = mutableListOf<ProcessedCall>()

        for (functionCall in functionCalls) {
            val callId = functionCall.id
            val functionName = functionCall.name

            val resultContent: JsonObject = when (functionName) {
                "execute" -> {
                    val task = functionCall.getTaskArg()

                    if (task.isNotEmpty()) {
                        _pendingToolCalls.value = _pendingToolCalls.value + callId

                        val result = openClawBridge.delegateTask(
                            task = task,
                            toolName = functionName,
                            host = host,
                            port = port,
                            token = token
                        )

                        _pendingToolCalls.value = _pendingToolCalls.value - callId

                        when (result) {
                            is ToolCallResult.Success -> buildJsonObject {
                                put("result", result.content)
                            }
                            is ToolCallResult.Failure -> buildJsonObject {
                                put("error", result.error)
                            }
                        }
                    } else {
                        buildJsonObject {
                            put("error", "No task provided")
                        }
                    }
                }
                else -> {
                    Log.w(TAG, "Unknown function: $functionName")
                    buildJsonObject {
                        put("error", "Unknown function: $functionName")
                    }
                }
            }

            processedCalls.add(ProcessedCall(callId, functionName, resultContent))
        }

        // Now build the JSON response (no suspend calls needed)
        val responseJson = buildJsonObject {
            put("toolResponse", buildJsonObject {
                putJsonArray("functionResponses") {
                    for (call in processedCalls) {
                        add(buildJsonObject {
                            put("id", call.id)
                            put("name", call.name)
                            put("response", call.response)
                        })
                    }
                }
            })
        }

        return responseJson.toString()
    }

    fun cancelToolCalls(cancellation: GeminiToolCallCancellation) {
        val ids = cancellation.ids
        Log.d(TAG, "Cancelling tool calls: ${ids.joinToString(", ")}")
        _pendingToolCalls.value = _pendingToolCalls.value - ids.toSet()
    }
}
