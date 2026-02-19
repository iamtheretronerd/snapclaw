package com.snapclaw.openclaw

import kotlinx.serialization.Serializable

data class GeminiToolCall(
    val toolCall: ToolCallData? = null
) {
    companion object {
        fun fromJson(json: Map<String, Any?>): GeminiToolCall? {
            val toolCallJson = json["toolCall"] as? Map<String, Any?> ?: return null
            return GeminiToolCall(ToolCallData.fromJson(toolCallJson))
        }
    }
}

data class ToolCallData(
    val functionCalls: List<FunctionCall>
) {
    companion object {
        fun fromJson(json: Map<String, Any?>): ToolCallData {
            val calls = (json["functionCalls"] as? List<*>)?.mapNotNull { item ->
                (item as? Map<String, Any?>)?.let { FunctionCall.fromJson(it) }
            } ?: emptyList()
            return ToolCallData(calls)
        }
    }
}

data class FunctionCall(
    val id: String,
    val name: String,
    val args: Map<String, Any?>? = null
) {
    companion object {
        fun fromJson(json: Map<String, Any?>): FunctionCall {
            @Suppress("UNCHECKED_CAST")
            val args = json["args"] as? Map<String, Any?>
            return FunctionCall(
                id = json["id"] as? String ?: "",
                name = json["name"] as? String ?: "",
                args = args
            )
        }
    }

    /**
     * Extract the "task" argument as a clean string.
     * Handles both quoted JSON string values and plain strings.
     */
    fun getTaskArg(): String {
        val raw = args?.get("task") ?: return ""
        val str = raw.toString()
        // Remove surrounding quotes if present (from JSON string values)
        return str.removeSurrounding("\"")
    }
}

data class GeminiToolCallCancellation(
    val toolCallCancellation: CancellationData? = null
) {
    val ids: List<String>
        get() = toolCallCancellation?.ids ?: emptyList()

    companion object {
        fun fromJson(json: Map<String, Any?>): GeminiToolCallCancellation? {
            val cancelJson = json["toolCallCancellation"] as? Map<String, Any?> ?: return null
            return GeminiToolCallCancellation(CancellationData.fromJson(cancelJson))
        }
    }
}

data class CancellationData(
    val ids: List<String>
) {
    companion object {
        fun fromJson(json: Map<String, Any?>): CancellationData {
            val ids = (json["ids"] as? List<*>)?.filterIsInstance<String>() ?: emptyList()
            return CancellationData(ids)
        }
    }
}

sealed class ToolCallStatus {
    object Idle : ToolCallStatus()
    data class Executing(val toolName: String) : ToolCallStatus()
    data class Completed(val toolName: String) : ToolCallStatus()
    data class Failed(val toolName: String, val error: String) : ToolCallStatus()
}

sealed class ToolCallResult {
    data class Success(val content: String) : ToolCallResult()
    data class Failure(val error: String) : ToolCallResult()
}

// Function declarations for Gemini setup
object ToolDeclarations {
    fun allDeclarations(): List<Map<String, Any>> {
        return listOf(
            mapOf(
                "name" to "execute",
                "description" to "Execute a task through the personal assistant gateway. Use this for ANY action: sending messages, web search, managing lists, reminders, notes, smart home control, app interactions, or any other task.",
                "parameters" to mapOf(
                    "type" to "object",
                    "properties" to mapOf(
                        "task" to mapOf(
                            "type" to "string",
                            "description" to "The complete task description with all relevant context (names, content, platforms, quantities, etc.)"
                        )
                    ),
                    "required" to listOf("task")
                ),
                "behavior" to "BLOCKING"
            )
        )
    }
}
