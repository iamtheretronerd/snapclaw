package com.snapclaw.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.snapclaw.gemini.GeminiConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

data class SettingsUiState(
    val apiKey: String = "",
    val openClawHost: String = "",
    val openClawPort: Int = 18789,
    val openClawToken: String = "",
    val openClawHookToken: String = "",
    val systemPrompt: String = "",
    val isConfigured: Boolean = false,
    val isOpenClawConfigured: Boolean = false
)

class SettingsViewModel(application: Application) : AndroidViewModel(application) {
    
    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()
    
    private val _saveSuccess = MutableStateFlow(false)
    val saveSuccess: StateFlow<Boolean> = _saveSuccess.asStateFlow()
    
    init {
        loadSettings()
    }
    
    private fun loadSettings() {
        viewModelScope.launch {
            val apiKey = GeminiConfig.getApiKey(getApplication()).first()
            val host = GeminiConfig.getOpenClawHost(getApplication()).first()
            val port = GeminiConfig.getOpenClawPort(getApplication()).first()
            val token = GeminiConfig.getOpenClawGatewayToken(getApplication()).first()
            val hookToken = GeminiConfig.getOpenClawHookToken(getApplication()).first()
            val prompt = GeminiConfig.getSystemPrompt(getApplication()).first()

            _uiState.value = SettingsUiState(
                apiKey = apiKey,
                openClawHost = host,
                openClawPort = port,
                openClawToken = token,
                openClawHookToken = hookToken,
                systemPrompt = prompt,
                isConfigured = GeminiConfig.isConfigured(apiKey),
                isOpenClawConfigured = GeminiConfig.isOpenClawConfigured(host, token)
            )
        }
    }
    
    fun updateApiKey(key: String) {
        _uiState.value = _uiState.value.copy(apiKey = key)
    }
    
    fun updateOpenClawHost(host: String) {
        _uiState.value = _uiState.value.copy(openClawHost = host)
    }
    
    fun updateOpenClawPort(port: String) {
        val portNum = port.toIntOrNull() ?: 18789
        _uiState.value = _uiState.value.copy(openClawPort = portNum)
    }
    
    fun updateOpenClawToken(token: String) {
        _uiState.value = _uiState.value.copy(openClawToken = token)
    }

    fun updateOpenClawHookToken(token: String) {
        _uiState.value = _uiState.value.copy(openClawHookToken = token)
    }

    fun updateSystemPrompt(prompt: String) {
        _uiState.value = _uiState.value.copy(systemPrompt = prompt)
    }
    
    fun saveSettings() {
        viewModelScope.launch {
            val state = _uiState.value

            GeminiConfig.setApiKey(getApplication(), state.apiKey)
            GeminiConfig.setOpenClawHost(getApplication(), state.openClawHost)
            GeminiConfig.setOpenClawPort(getApplication(), state.openClawPort)
            GeminiConfig.setOpenClawGatewayToken(getApplication(), state.openClawToken)
            GeminiConfig.setOpenClawHookToken(getApplication(), state.openClawHookToken)
            GeminiConfig.setSystemPrompt(getApplication(), state.systemPrompt)

            _uiState.value = state.copy(
                isConfigured = GeminiConfig.isConfigured(state.apiKey),
                isOpenClawConfigured = GeminiConfig.isOpenClawConfigured(state.openClawHost, state.openClawToken)
            )

            _saveSuccess.value = true
        }
    }
    
    fun resetSaveSuccess() {
        _saveSuccess.value = false
    }
    
    fun resetToDefaults() {
        _uiState.value = SettingsUiState(
            apiKey = "",
            openClawHost = "http://YOUR_MAC_HOSTNAME.local",
            openClawPort = 18789,
            openClawToken = "",
            openClawHookToken = "",
            systemPrompt = GeminiConfig.DEFAULT_SYSTEM_INSTRUCTION,
            isConfigured = false,
            isOpenClawConfigured = false
        )
    }
}