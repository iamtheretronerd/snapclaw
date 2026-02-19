package com.snapclaw.camera

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.util.Log
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PhoneCameraManager(private val context: Context) {
    companion object {
        private const val TAG = "PhoneCameraManager"
        private const val FRAME_INTERVAL_MS = 1000L // 1 fps for Gemini
    }

    private val _currentFrame = MutableStateFlow<Bitmap?>(null)
    val currentFrame: StateFlow<Bitmap?> = _currentFrame.asStateFlow()

    private val _isStreaming = MutableStateFlow(false)
    val isStreaming: StateFlow<Boolean> = _isStreaming.asStateFlow()

    private var cameraProvider: ProcessCameraProvider? = null
    private var imageAnalysis: ImageAnalysis? = null

    private val analysisExecutor = Executors.newSingleThreadExecutor()

    private var lastFrameTime = 0L
    var onFrameAvailable: ((Bitmap) -> Unit)? = null

    fun startCamera(lifecycleOwner: LifecycleOwner, preview: Preview? = null) {
        if (ActivityCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            Log.e(TAG, "Camera permission not granted")
            return
        }

        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)

        cameraProviderFuture.addListener({
            try {
                cameraProvider = cameraProviderFuture.get()

                // Setup image analysis for extracting frames for Gemini
                imageAnalysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                    .build()

                imageAnalysis?.setAnalyzer(analysisExecutor) { imageProxy ->
                    val currentTime = System.currentTimeMillis()
                    if (currentTime - lastFrameTime >= FRAME_INTERVAL_MS) {
                        lastFrameTime = currentTime

                        imageProxy.toBitmap()?.let { bitmap ->
                            _currentFrame.value = bitmap
                            onFrameAvailable?.invoke(bitmap)
                        }
                    }
                    imageProxy.close()
                }

                // Select back camera
                val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA

                // Unbind all before rebinding
                cameraProvider?.unbindAll()

                // Bind use cases
                if (preview != null) {
                    cameraProvider?.bindToLifecycle(
                        lifecycleOwner,
                        cameraSelector,
                        imageAnalysis!!,
                        preview
                    )
                } else {
                    cameraProvider?.bindToLifecycle(
                        lifecycleOwner,
                        cameraSelector,
                        imageAnalysis!!
                    )
                }

                _isStreaming.value = true
                Log.d(TAG, "Camera started successfully")

            } catch (e: Exception) {
                Log.e(TAG, "Failed to start camera", e)
                _isStreaming.value = false
            }
        }, ContextCompat.getMainExecutor(context))
    }

    fun stopCamera() {
        cameraProvider?.unbindAll()
        cameraProvider = null
        imageAnalysis = null
        _isStreaming.value = false
        _currentFrame.value = null
        Log.d(TAG, "Camera stopped")
    }

    fun cleanup() {
        stopCamera()
        analysisExecutor.shutdown()
        try {
            if (!analysisExecutor.awaitTermination(1, TimeUnit.SECONDS)) {
                analysisExecutor.shutdownNow()
            }
        } catch (e: InterruptedException) {
            analysisExecutor.shutdownNow()
        }
    }

    /**
     * Convert YUV_420_888 ImageProxy to Bitmap via NV21 intermediate format.
     * Handles pixel stride properly for both planar and semi-planar formats.
     */
    private fun ImageProxy.toBitmap(): Bitmap? {
        return try {
            if (planes.size < 3) {
                Log.e(TAG, "Expected 3 planes, got ${planes.size}")
                return null
            }

            val yPlane = planes[0]
            val uPlane = planes[1]
            val vPlane = planes[2]

            val ySize = width * height
            val uvSize = width * height / 2

            val nv21 = ByteArray(ySize + uvSize)

            // Copy Y plane
            val yBuffer = yPlane.buffer
            val yRowStride = yPlane.rowStride
            val yPixelStride = yPlane.pixelStride

            if (yRowStride == width && yPixelStride == 1) {
                // Contiguous Y data - fast path
                yBuffer.get(nv21, 0, ySize)
            } else {
                // Row-by-row copy
                for (row in 0 until height) {
                    yBuffer.position(row * yRowStride)
                    yBuffer.get(nv21, row * width, width)
                }
            }

            // Interleave U and V into NV21 format (VU pairs)
            val vBuffer = vPlane.buffer
            val uBuffer = uPlane.buffer
            val uvRowStride = uPlane.rowStride
            val uvPixelStride = uPlane.pixelStride

            val uvHeight = height / 2
            val uvWidth = width / 2

            var offset = ySize
            for (row in 0 until uvHeight) {
                for (col in 0 until uvWidth) {
                    val uvIndex = row * uvRowStride + col * uvPixelStride
                    nv21[offset++] = vBuffer.get(uvIndex) // V
                    nv21[offset++] = uBuffer.get(uvIndex) // U
                }
            }

            val yuvImage = YuvImage(nv21, ImageFormat.NV21, width, height, null)
            val out = ByteArrayOutputStream()
            yuvImage.compressToJpeg(Rect(0, 0, width, height), 50, out)
            BitmapFactory.decodeByteArray(out.toByteArray(), 0, out.size())
        } catch (e: Exception) {
            Log.e(TAG, "Error converting ImageProxy to Bitmap", e)
            null
        }
    }
}
