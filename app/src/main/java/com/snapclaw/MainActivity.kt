package com.snapclaw

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.types.Permission
import com.meta.wearable.dat.core.types.PermissionStatus
import com.snapclaw.ui.HomeScreen
import com.snapclaw.ui.SettingsScreen
import com.snapclaw.ui.StreamScreen
import com.snapclaw.ui.theme.SnapClawTheme
import com.snapclaw.viewmodel.GeminiSessionViewModel
import com.snapclaw.viewmodel.GlassesStreamViewModel
import com.snapclaw.viewmodel.SessionMode
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume

class MainActivity : ComponentActivity() {

    companion object {
        private const val TAG = "MainActivity"
        private val REQUIRED_PERMISSIONS = arrayOf(
            Manifest.permission.BLUETOOTH,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.INTERNET,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CAMERA
        )
    }

    private val geminiViewModel: GeminiSessionViewModel by viewModels()
    private val glassesViewModel: GlassesStreamViewModel by viewModels {
        GlassesStreamViewModel.Factory(application, geminiViewModel)
    }

    // Wearables permission handling - must be registered in onCreate
    private var permissionContinuation: CancellableContinuation<PermissionStatus>? = null
    private val permissionMutex = Mutex()

    private val wearablesPermissionLauncher = registerForActivityResult(
        Wearables.RequestPermissionContract()
    ) { result ->
        val permissionStatus = result.getOrDefault(PermissionStatus.Denied)
        permissionContinuation?.resume(permissionStatus)
        permissionContinuation = null
    }

    // Android permissions launcher
    private val androidPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val allGranted = permissions.entries.all { it.value }
        if (allGranted) {
            initializeApp()
        } else {
            val denied = permissions.entries.filter { !it.value }.map { it.key }
            Log.w(TAG, "Permissions denied: $denied")
            // Still initialize - some features may work without all permissions
            initializeApp()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Check and request permissions
        if (allPermissionsGranted()) {
            initializeApp()
        } else {
            androidPermissionLauncher.launch(REQUIRED_PERMISSIONS)
        }

        setContent {
            SnapClawTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    SnapClawApp(
                        glassesViewModel = glassesViewModel,
                        geminiViewModel = geminiViewModel,
                        activity = this@MainActivity,
                        onRequestCameraPermission = ::requestWearablesCameraPermission
                    )
                }
            }
        }
    }

    private fun allPermissionsGranted(): Boolean {
        return REQUIRED_PERMISSIONS.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun initializeApp() {
        try {
            // Initialize Meta Wearables SDK
            Wearables.initialize(this)
            // Start monitoring glasses
            glassesViewModel.startMonitoring()
            Log.d(TAG, "App initialized successfully")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize Wearables SDK", e)
        }
    }

    /**
     * Request wearable camera permission using the proper activity result launcher.
     * This follows the Meta SDK sample pattern with a Mutex for sequential requests.
     */
    suspend fun requestWearablesCameraPermission(): Boolean {
        return glassesViewModel.requestCameraPermission { permission ->
            permissionMutex.withLock {
                suspendCancellableCoroutine { continuation ->
                    permissionContinuation = continuation
                    continuation.invokeOnCancellation { permissionContinuation = null }
                    wearablesPermissionLauncher.launch(permission)
                }
            }
        }
    }
}

@Composable
fun SnapClawApp(
    glassesViewModel: GlassesStreamViewModel,
    geminiViewModel: GeminiSessionViewModel,
    activity: MainActivity,
    onRequestCameraPermission: suspend () -> Boolean
) {
    val navController = rememberNavController()
    val coroutineScope = rememberCoroutineScope()

    NavHost(navController = navController, startDestination = "home") {
        composable("home") {
            HomeScreen(
                glassesViewModel = glassesViewModel,
                geminiViewModel = geminiViewModel,
                activity = activity,
                onNavigateToStream = {
                    coroutineScope.launch {
                        val hasPermission = onRequestCameraPermission()
                        if (hasPermission) {
                            geminiViewModel.startSession(SessionMode.Glasses)
                            glassesViewModel.startGlassesStream()
                            navController.navigate("stream_glasses")
                        }
                    }
                },
                onNavigateToPhoneMode = {
                    geminiViewModel.startSession(SessionMode.Phone)
                    navController.navigate("stream_phone")
                },
                onNavigateToSettings = {
                    navController.navigate("settings")
                },
                onRequestCameraPermission = onRequestCameraPermission
            )
        }

        composable("stream_glasses") {
            StreamScreen(
                glassesViewModel = glassesViewModel,
                geminiViewModel = geminiViewModel,
                isPhoneMode = false,
                onStopStream = {
                    geminiViewModel.stopSession()
                    glassesViewModel.stopGlassesStream()
                    navController.popBackStack()
                }
            )
        }

        composable("stream_phone") {
            StreamScreen(
                glassesViewModel = glassesViewModel,
                geminiViewModel = geminiViewModel,
                isPhoneMode = true,
                onStopStream = {
                    geminiViewModel.stopSession()
                    navController.popBackStack()
                }
            )
        }

        composable("settings") {
            SettingsScreen(
                onNavigateBack = {
                    navController.popBackStack()
                }
            )
        }
    }
}
