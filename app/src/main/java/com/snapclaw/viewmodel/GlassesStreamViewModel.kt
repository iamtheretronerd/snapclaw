package com.snapclaw.viewmodel

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.meta.wearable.dat.camera.StreamSession
import com.meta.wearable.dat.camera.startStreamSession
import com.meta.wearable.dat.camera.types.PhotoData
import com.meta.wearable.dat.camera.types.StreamConfiguration
import com.meta.wearable.dat.camera.types.StreamSessionState
import com.meta.wearable.dat.camera.types.VideoFrame
import com.meta.wearable.dat.camera.types.VideoQuality
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.selectors.AutoDeviceSelector
import com.meta.wearable.dat.core.selectors.DeviceSelector
import com.meta.wearable.dat.core.types.DeviceCompatibility
import com.meta.wearable.dat.core.types.DeviceIdentifier
import com.meta.wearable.dat.core.types.Permission
import com.meta.wearable.dat.core.types.PermissionStatus
import com.meta.wearable.dat.core.types.RegistrationState
import com.meta.wearable.dat.mockdevice.MockDeviceKit
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream

data class GlassesStreamState(
    val isStreaming: Boolean = false,
    val currentFrame: Bitmap? = null,
    val capturedPhoto: Bitmap? = null,
    val isCapturing: Boolean = false,
    val sessionState: StreamSessionState = StreamSessionState.STOPPED
)

class GlassesStreamViewModel(
    application: Application,
    private val geminiSessionViewModel: GeminiSessionViewModel
) : AndroidViewModel(application) {
    companion object {
        private const val TAG = "GlassesStreamVM"
    }

    private val _glassesState = MutableStateFlow(GlassesStreamState())
    val glassesState: StateFlow<GlassesStreamState> = _glassesState.asStateFlow()

    private val _registrationState = MutableStateFlow<RegistrationState?>(null)
    val registrationState: StateFlow<RegistrationState?> = _registrationState.asStateFlow()

    private val _devices = MutableStateFlow<Set<DeviceIdentifier>>(emptySet())
    val devices: StateFlow<Set<DeviceIdentifier>> = _devices.asStateFlow()

    private val _hasActiveDevice = MutableStateFlow(false)
    val hasActiveDevice: StateFlow<Boolean> = _hasActiveDevice.asStateFlow()

    private val _recentError = MutableStateFlow<String?>(null)
    val recentError: StateFlow<String?> = _recentError.asStateFlow()

    val deviceSelector: DeviceSelector = AutoDeviceSelector()
    private var streamSession: StreamSession? = null
    private var videoJob: Job? = null
    private var stateJob: Job? = null
    private var deviceSelectorJob: Job? = null
    private val deviceMonitoringJobs = mutableMapOf<DeviceIdentifier, Job>()

    private var monitoringStarted = false

    fun startMonitoring() {
        if (monitoringStarted) return
        monitoringStarted = true

        // Monitor device selector for active device
        deviceSelectorJob = viewModelScope.launch {
            deviceSelector.activeDevice(Wearables.devices).collect { device ->
                _hasActiveDevice.value = device != null
            }
        }

        // Monitor registration state
        viewModelScope.launch {
            Wearables.registrationState.collect { state ->
                _registrationState.value = state
            }
        }

        // Monitor devices
        viewModelScope.launch {
            Wearables.devices.collect { devicesList ->
                _devices.value = devicesList
                monitorDeviceCompatibility(devicesList)
            }
        }
    }

    private fun monitorDeviceCompatibility(devices: Set<DeviceIdentifier>) {
        // Cancel monitoring for removed devices
        val removedDevices = deviceMonitoringJobs.keys - devices
        removedDevices.forEach { deviceId ->
            deviceMonitoringJobs[deviceId]?.cancel()
            deviceMonitoringJobs.remove(deviceId)
        }

        // Start monitoring for new devices
        val newDevices = devices - deviceMonitoringJobs.keys
        newDevices.forEach { deviceId ->
            val job = viewModelScope.launch {
                Wearables.devicesMetadata[deviceId]?.collect { metadata ->
                    if (metadata.compatibility == DeviceCompatibility.DEVICE_UPDATE_REQUIRED) {
                        val deviceName = metadata.name.ifEmpty { deviceId.toString() }
                        _recentError.value = "Device '$deviceName' requires a firmware update"
                    }
                }
            }
            deviceMonitoringJobs[deviceId] = job
        }
    }

    fun startRegistration(activity: Activity) {
        Wearables.startRegistration(activity)
    }

    fun startUnregistration(activity: Activity) {
        Wearables.startUnregistration(activity)
    }

    suspend fun requestCameraPermission(
        onRequestPermission: suspend (Permission) -> PermissionStatus
    ): Boolean {
        val result = Wearables.checkPermissionStatus(Permission.CAMERA)

        result.onFailure { error, _ ->
            _recentError.value = "Permission check error: ${error.description}"
            return false
        }

        val status = result.getOrNull()
        if (status == PermissionStatus.Granted) {
            return true
        }

        return when (onRequestPermission(Permission.CAMERA)) {
            PermissionStatus.Granted -> true
            PermissionStatus.Denied -> {
                _recentError.value = "Camera permission denied"
                false
            }
        }
    }

    fun startGlassesStream() {
        if (_glassesState.value.isStreaming) return

        videoJob?.cancel()
        stateJob?.cancel()

        try {
            val session = Wearables.startStreamSession(
                getApplication(),
                deviceSelector,
                StreamConfiguration(videoQuality = VideoQuality.MEDIUM, 24)
            ).also { streamSession = it }

            // Collect video frames
            videoJob = viewModelScope.launch {
                session.videoStream.collect { videoFrame ->
                    handleVideoFrame(videoFrame)
                }
            }

            // Monitor stream state
            stateJob = viewModelScope.launch {
                session.state.collect { currentState ->
                    val prevState = _glassesState.value.sessionState
                    _glassesState.update { it.copy(sessionState = currentState) }

                    // Update streaming flag
                    _glassesState.update {
                        it.copy(isStreaming = currentState == StreamSessionState.STREAMING)
                    }

                    // Stop when stream stops unexpectedly
                    if (currentState != prevState && currentState == StreamSessionState.STOPPED) {
                        Log.d(TAG, "Stream stopped")
                        stopGlassesStream()
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start glasses stream", e)
            _recentError.value = "Failed to start glasses stream: ${e.message}"
        }
    }

    fun stopGlassesStream() {
        videoJob?.cancel()
        stateJob?.cancel()
        videoJob = null
        stateJob = null
        streamSession?.close()
        streamSession = null
        _glassesState.value = GlassesStreamState()
    }

    fun capturePhoto() {
        if (_glassesState.value.isCapturing) return
        if (_glassesState.value.sessionState != StreamSessionState.STREAMING) return

        _glassesState.update { it.copy(isCapturing = true) }

        viewModelScope.launch {
            streamSession?.capturePhoto()
                ?.onSuccess { photoData ->
                    handlePhotoData(photoData)
                    _glassesState.update { it.copy(isCapturing = false) }
                }
                ?.onFailure {
                    Log.e(TAG, "Photo capture failed")
                    _glassesState.update { it.copy(isCapturing = false) }
                }
        }
    }

    private fun handleVideoFrame(videoFrame: VideoFrame) {
        val bitmap = convertI420ToBitmap(videoFrame) ?: return
        _glassesState.update { it.copy(currentFrame = bitmap) }
        // Forward to Gemini for AI processing
        geminiSessionViewModel.sendVideoFrame(bitmap)
    }

    private fun handlePhotoData(photo: PhotoData) {
        val bitmap = when (photo) {
            is PhotoData.Bitmap -> photo.bitmap
            is PhotoData.HEIC -> {
                try {
                    val byteArray = ByteArray(photo.data.remaining())
                    photo.data.get(byteArray)
                    BitmapFactory.decodeByteArray(byteArray, 0, byteArray.size)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to decode HEIC photo", e)
                    null
                }
            }
        }

        bitmap?.let {
            _glassesState.update { it.copy(capturedPhoto = bitmap) }
        }
    }

    /**
     * Convert I420 video frame to Bitmap via NV21 intermediate format.
     * I420 layout: YYYYYYYY:UU:VV (planar)
     * NV21 layout: YYYYYYYY:VUVU (semi-planar, interleaved)
     */
    private fun convertI420ToBitmap(videoFrame: VideoFrame): Bitmap? {
        return try {
            val buffer = videoFrame.buffer
            val dataSize = buffer.remaining()
            val byteArray = ByteArray(dataSize)

            val originalPosition = buffer.position()
            buffer.get(byteArray)
            buffer.position(originalPosition)

            val nv21 = convertI420toNV21(byteArray, videoFrame.width, videoFrame.height)

            val yuvImage = YuvImage(nv21, ImageFormat.NV21, videoFrame.width, videoFrame.height, null)
            val out = ByteArrayOutputStream()
            yuvImage.compressToJpeg(Rect(0, 0, videoFrame.width, videoFrame.height), 50, out)

            BitmapFactory.decodeByteArray(out.toByteArray(), 0, out.size())
        } catch (e: Exception) {
            Log.e(TAG, "Error converting video frame", e)
            null
        }
    }

    private fun convertI420toNV21(input: ByteArray, width: Int, height: Int): ByteArray {
        val output = ByteArray(input.size)
        val size = width * height
        val quarter = size / 4

        // Copy Y plane unchanged
        input.copyInto(output, 0, 0, size)

        // Interleave U and V planes: I420 has U then V, NV21 needs VU interleaved
        for (n in 0 until quarter) {
            output[size + n * 2] = input[size + quarter + n] // V
            output[size + n * 2 + 1] = input[size + n]       // U
        }

        return output
    }

    fun dismissError() {
        _recentError.value = null
    }

    override fun onCleared() {
        super.onCleared()
        stopGlassesStream()
        deviceMonitoringJobs.values.forEach { it.cancel() }
        deviceMonitoringJobs.clear()
        deviceSelectorJob?.cancel()
    }

    class Factory(
        private val application: Application,
        private val geminiSessionViewModel: GeminiSessionViewModel
    ) : androidx.lifecycle.ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
            if (modelClass.isAssignableFrom(GlassesStreamViewModel::class.java)) {
                return GlassesStreamViewModel(application, geminiSessionViewModel) as T
            }
            throw IllegalArgumentException("Unknown ViewModel class")
        }
    }
}
