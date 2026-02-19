package com.snapclaw.gemini

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

object GeminiConfig {
    private const val WEBSOCKET_BASE_URL = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    const val MODEL = "models/gemini-2.5-flash-native-audio-preview-12-2025"
    
    const val INPUT_AUDIO_SAMPLE_RATE = 16000.0
    const val OUTPUT_AUDIO_SAMPLE_RATE = 24000.0
    const val AUDIO_CHANNELS = 1
    const val AUDIO_BITS_PER_SAMPLE = 16
    
    const val VIDEO_FRAME_INTERVAL_MS = 1000L // 1 second
    const val VIDEO_JPEG_QUALITY = 50
    
    private val GEMINI_API_KEY = stringPreferencesKey("gemini_api_key")
    private val OPENCLAW_HOST = stringPreferencesKey("openclaw_host")
    private val OPENCLAW_PORT = stringPreferencesKey("openclaw_port")
    private val OPENCLAW_GATEWAY_TOKEN = stringPreferencesKey("openclaw_gateway_token")
    private val OPENCLAW_HOOK_TOKEN = stringPreferencesKey("openclaw_hook_token")
    private val GEMINI_SYSTEM_PROMPT = stringPreferencesKey("gemini_system_prompt")
    
    const val DEFAULT_SYSTEM_INSTRUCTION = """You are an AI assistant for someone wearing Meta Ray-Ban smart glasses. You can see through their camera and have a voice conversation. Keep responses concise and natural.

CRITICAL: You have NO memory, NO storage, and NO ability to take actions on your own. You cannot remember things, keep lists, set reminders, search the web, send messages, or do anything persistent. You are ONLY a voice interface.

You have exactly ONE tool: execute. This connects you to a powerful personal assistant that can do anything -- send messages, search the web, manage lists, set reminders, create notes, research topics, control smart home devices, interact with apps, and much more.

ALWAYS use execute when the user asks you to:
- Send a message to someone (any platform: WhatsApp, Telegram, iMessage, Slack, etc.)
- Search or look up anything (web, local info, facts, news)
- Add, create, or modify anything (shopping lists, reminders, notes, todos, events)
- Research, analyze, or draft anything
- Control or interact with apps, devices, or services
- Remember or store any information for later

Be detailed in your task description. Include all relevant context: names, content, platforms, quantities, etc. The assistant works better with complete information.

NEVER pretend to do these things yourself.

IMPORTANT: Before calling execute, ALWAYS speak a brief acknowledgment first. For example:
- "Sure, let me add that to your shopping list." then call execute.
- "Got it, searching for that now." then call execute.
- "On it, sending that message." then call execute.
Never call execute silently -- the user needs verbal confirmation that you heard them and are working on it. The tool may take several seconds to complete, so the acknowledgment lets them know something is happening.

For messages, confirm recipient and content before delegating unless clearly urgent."""
    
    fun getApiKey(context: Context): Flow<String> {
        return context.dataStore.data.map { it[GEMINI_API_KEY] ?: "YOUR_GEMINI_API_KEY" }
    }
    
    fun getOpenClawHost(context: Context): Flow<String> {
        return context.dataStore.data.map { it[OPENCLAW_HOST] ?: "http://YOUR_MAC_HOSTNAME.local" }
    }
    
    fun getOpenClawPort(context: Context): Flow<Int> {
        return context.dataStore.data.map { (it[OPENCLAW_PORT] ?: "18789").toIntOrNull() ?: 18789 }
    }
    
    fun getOpenClawGatewayToken(context: Context): Flow<String> {
        return context.dataStore.data.map { it[OPENCLAW_GATEWAY_TOKEN] ?: "YOUR_OPENCLAW_GATEWAY_TOKEN" }
    }
    
    fun getSystemPrompt(context: Context): Flow<String> {
        return context.dataStore.data.map { it[GEMINI_SYSTEM_PROMPT] ?: DEFAULT_SYSTEM_INSTRUCTION }
    }
    
    suspend fun setApiKey(context: Context, apiKey: String) {
        context.dataStore.edit { it[GEMINI_API_KEY] = apiKey }
    }
    
    suspend fun setOpenClawHost(context: Context, host: String) {
        context.dataStore.edit { it[OPENCLAW_HOST] = host }
    }
    
    suspend fun setOpenClawPort(context: Context, port: Int) {
        context.dataStore.edit { it[OPENCLAW_PORT] = port.toString() }
    }
    
    suspend fun setOpenClawGatewayToken(context: Context, token: String) {
        context.dataStore.edit { it[OPENCLAW_GATEWAY_TOKEN] = token }
    }

    fun getOpenClawHookToken(context: Context): Flow<String> {
        return context.dataStore.data.map { it[OPENCLAW_HOOK_TOKEN] ?: "" }
    }

    suspend fun setOpenClawHookToken(context: Context, token: String) {
        context.dataStore.edit { it[OPENCLAW_HOOK_TOKEN] = token }
    }

    suspend fun setSystemPrompt(context: Context, prompt: String) {
        context.dataStore.edit { it[GEMINI_SYSTEM_PROMPT] = prompt }
    }
    
    fun getWebSocketUrl(apiKey: String): String? {
        return if (apiKey != "YOUR_GEMINI_API_KEY" && apiKey.isNotEmpty()) {
            "$WEBSOCKET_BASE_URL?key=$apiKey"
        } else null
    }
    
    fun isConfigured(apiKey: String): Boolean {
        return apiKey != "YOUR_GEMINI_API_KEY" && apiKey.isNotEmpty()
    }
    
    fun isOpenClawConfigured(host: String, token: String): Boolean {
        return token != "YOUR_OPENCLAW_GATEWAY_TOKEN" && 
               token.isNotEmpty() && 
               host != "http://YOUR_MAC_HOSTNAME.local"
    }
}