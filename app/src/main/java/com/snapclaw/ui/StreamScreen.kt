package com.snapclaw.ui

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.snapclaw.camera.PhoneCameraManager
import com.snapclaw.gemini.GeminiConnectionState
import com.snapclaw.viewmodel.GeminiSessionState
import com.snapclaw.viewmodel.GeminiSessionViewModel
import com.snapclaw.viewmodel.GlassesStreamViewModel
import com.snapclaw.viewmodel.StreamState
import androidx.camera.core.Preview
import androidx.camera.view.PreviewView

@Composable
fun StreamScreen(
    glassesViewModel: GlassesStreamViewModel,
    geminiViewModel: GeminiSessionViewModel,
    isPhoneMode: Boolean,
    onStopStream: () -> Unit
) {
    val glassesState by glassesViewModel.glassesState.collectAsState()
    val geminiState by geminiViewModel.geminiState.collectAsState()
    val streamState by geminiViewModel.streamState.collectAsState()
    val lastError by geminiViewModel.lastError.collectAsState()

    Box(modifier = Modifier.fillMaxSize()) {
        // Video Feed
        if (isPhoneMode) {
            PhoneCameraPreview(
                phoneCameraManager = geminiViewModel.phoneCameraManager,
                lifecycleOwner = LocalLifecycleOwner.current
            )
        } else {
            GlassesVideoFeed(
                currentFrame = glassesState.currentFrame,
                isStreaming = glassesState.isStreaming
            )
        }

        // Loading indicator
        AnimatedVisibility(
            visible = streamState is StreamState.Starting,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.5f)),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    CircularProgressIndicator(color = Color.White)
                    Text(
                        "Connecting to Gemini...",
                        color = Color.White,
                        style = MaterialTheme.typography.bodyLarge
                    )
                }
            }
        }

        // Error overlay
        if (streamState is StreamState.Error) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.7f)),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.padding(32.dp)
                ) {
                    Text(
                        "Connection Error",
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        (streamState as StreamState.Error).message,
                        color = Color.White.copy(alpha = 0.8f),
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center
                    )
                    Button(onClick = onStopStream) {
                        Text("Go Back")
                    }
                }
            }
        }

        // Connection Status Overlay
        ConnectionStatusOverlay(
            geminiState = geminiState,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
        )

        // Transcript Overlay
        if (geminiState.inputTranscript.isNotEmpty() || geminiState.outputTranscript.isNotEmpty()) {
            TranscriptOverlay(
                inputText = geminiState.inputTranscript,
                outputText = geminiState.outputTranscript,
                isModelSpeaking = geminiState.isModelSpeaking,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 60.dp)
            )
        }

        // Controls
        StreamControls(
            onStopStream = onStopStream,
            isModelSpeaking = geminiState.isModelSpeaking,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }
}

@Composable
private fun PhoneCameraPreview(
    phoneCameraManager: PhoneCameraManager,
    lifecycleOwner: androidx.lifecycle.LifecycleOwner
) {
    // Use DisposableEffect to properly manage camera lifecycle
    DisposableEffect(lifecycleOwner) {
        onDispose {
            // Camera will be stopped when the session stops via ViewModel
        }
    }

    AndroidView(
        factory = { ctx ->
            val previewView = PreviewView(ctx).apply {
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            }
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            phoneCameraManager.startCamera(lifecycleOwner, preview)
            previewView
        },
        modifier = Modifier.fillMaxSize()
    )
}

@Composable
private fun GlassesVideoFeed(
    currentFrame: Bitmap?,
    isStreaming: Boolean
) {
    if (currentFrame != null) {
        Image(
            bitmap = currentFrame.asImageBitmap(),
            contentDescription = "Glasses camera feed",
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop
        )
    } else {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (isStreaming) {
                    CircularProgressIndicator(color = Color.White)
                    Text(
                        "Receiving glasses feed...",
                        color = Color.White,
                        style = MaterialTheme.typography.bodyLarge
                    )
                } else {
                    Text(
                        "Waiting for glasses stream...",
                        color = Color.White,
                        style = MaterialTheme.typography.bodyLarge
                    )
                }
            }
        }
    }
}

@Composable
private fun ConnectionStatusOverlay(
    geminiState: GeminiSessionState,
    modifier: Modifier = Modifier
) {
    val connectionColor = when (geminiState.connectionState) {
        is GeminiConnectionState.Ready -> Color(0xFF4CAF50)
        is GeminiConnectionState.Connecting,
        is GeminiConnectionState.SettingUp -> Color(0xFFFFA726)
        is GeminiConnectionState.Error -> Color(0xFFE53935)
        else -> Color.Gray
    }

    val statusText = when (geminiState.connectionState) {
        is GeminiConnectionState.Ready -> if (geminiState.isModelSpeaking) "AI Speaking" else "Live"
        is GeminiConnectionState.Connecting -> "Connecting..."
        is GeminiConnectionState.SettingUp -> "Setting up..."
        is GeminiConnectionState.Error -> "Error"
        else -> "Disconnected"
    }

    Surface(
        modifier = modifier
            .padding(top = 8.dp)
            .clip(RoundedCornerShape(16.dp)),
        color = Color.Black.copy(alpha = 0.6f)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                "●",
                color = connectionColor,
                style = MaterialTheme.typography.labelMedium
            )
            Text(
                statusText,
                color = Color.White,
                style = MaterialTheme.typography.labelMedium
            )
        }
    }
}

@Composable
private fun TranscriptOverlay(
    inputText: String,
    outputText: String,
    isModelSpeaking: Boolean,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.Black.copy(alpha = 0.7f))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (inputText.isNotEmpty()) {
            Text(
                "You: $inputText",
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium
            )
        }

        if (outputText.isNotEmpty()) {
            Text(
                "AI: $outputText",
                color = Color(0xFF81D4FA),
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

@Composable
private fun StreamControls(
    onStopStream: () -> Unit,
    isModelSpeaking: Boolean,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Mic indicator
        FloatingActionButton(
            onClick = { /* Audio is always streaming */ },
            shape = CircleShape,
            containerColor = if (isModelSpeaking) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
            modifier = Modifier.size(72.dp)
        ) {
            Icon(
                imageVector = if (isModelSpeaking) Icons.Default.MicOff else Icons.Default.Mic,
                contentDescription = if (isModelSpeaking) "AI Speaking (mic muted)" else "Listening",
                modifier = Modifier.size(32.dp),
                tint = if (isModelSpeaking) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (isModelSpeaking) {
            Text(
                "AI is speaking...",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Text(
                "Listening...",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Stop button
        Button(
            onClick = onStopStream,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error
            )
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = null,
                modifier = Modifier.padding(end = 8.dp)
            )
            Text("Stop Session")
        }
    }
}
