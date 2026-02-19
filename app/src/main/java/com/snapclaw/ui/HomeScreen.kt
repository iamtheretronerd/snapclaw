package com.snapclaw.ui

import android.app.Activity
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.meta.wearable.dat.core.types.RegistrationState
import com.snapclaw.viewmodel.GeminiSessionViewModel
import com.snapclaw.viewmodel.GlassesStreamViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    glassesViewModel: GlassesStreamViewModel,
    geminiViewModel: GeminiSessionViewModel,
    activity: Activity,
    onNavigateToStream: () -> Unit,
    onNavigateToSettings: () -> Unit,
    onNavigateToPhoneMode: () -> Unit,
    onRequestCameraPermission: suspend () -> Boolean
) {
    val registrationState by glassesViewModel.registrationState.collectAsState()
    val devices by glassesViewModel.devices.collectAsState()
    val hasActiveDevice by glassesViewModel.hasActiveDevice.collectAsState()
    val lastError by geminiViewModel.lastError.collectAsState()
    val glassesError by glassesViewModel.recentError.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    val isRegistered = registrationState is RegistrationState.Registered

    // Show errors
    LaunchedEffect(lastError) {
        lastError?.let {
            snackbarHostState.showSnackbar(it)
            geminiViewModel.clearError()
        }
    }
    LaunchedEffect(glassesError) {
        glassesError?.let {
            snackbarHostState.showSnackbar(it)
            glassesViewModel.dismissError()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("SnapClaw") },
                actions = {
                    IconButton(onClick = onNavigateToSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Status Card
            StatusCard(
                isRegistered = isRegistered,
                deviceCount = devices.size,
                hasActiveDevice = hasActiveDevice
            )

            Spacer(modifier = Modifier.weight(1f))

            // Main Actions
            if (isRegistered) {
                // Glasses Mode
                if (hasActiveDevice) {
                    Button(
                        onClick = onNavigateToStream,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(56.dp),
                        shape = MaterialTheme.shapes.medium
                    ) {
                        Text("Start with Glasses")
                    }
                } else {
                    Text(
                        "No glasses connected. Put on your Ray-Ban Meta glasses and ensure they're paired.",
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Unregister option
                OutlinedButton(
                    onClick = { glassesViewModel.startUnregistration(activity) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Unregister Device")
                }
            } else {
                // Registration needed
                RegistrationCard(
                    onRegister = { glassesViewModel.startRegistration(activity) }
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Phone Mode Button - always available
            OutlinedButton(
                onClick = onNavigateToPhoneMode,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Text("Start with Phone Camera")
            }

            Spacer(modifier = Modifier.weight(1f))

            // Footer
            Text(
                "Built with Gemini Live + Meta DAT SDK",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun StatusCard(
    isRegistered: Boolean,
    deviceCount: Int,
    hasActiveDevice: Boolean
) {
    val statusText = when {
        isRegistered && hasActiveDevice -> "Ready - Glasses connected"
        isRegistered -> "Registered - No glasses detected"
        else -> "Not registered"
    }

    val statusColor = when {
        isRegistered && hasActiveDevice -> MaterialTheme.colorScheme.primary
        isRegistered -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.error
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            statusText,
            style = MaterialTheme.typography.titleMedium,
            color = statusColor
        )

        if (isRegistered) {
            Text(
                "$deviceCount device(s) found",
                style = MaterialTheme.typography.bodySmall,
                color = statusColor.copy(alpha = 0.7f)
            )
        }
    }
}

@Composable
private fun RegistrationCard(onRegister: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            "Connect your Meta glasses",
            style = MaterialTheme.typography.titleMedium
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            "You need to register with the Meta AI app first.",
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            "1. Open Meta AI app\n2. Go to Settings > App Info\n3. Tap version 5 times to enable Developer Mode\n4. Enable Developer Mode toggle",
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Start
        )

        Spacer(modifier = Modifier.height(16.dp))

        Button(
            onClick = onRegister,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Register Device")
        }
    }
}
