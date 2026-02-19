package com.snapclaw.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import com.snapclaw.MainActivity
import com.snapclaw.R

/**
 * Lightweight foreground service that acts as a lifecycle anchor to keep
 * the streaming process alive when the screen turns off.
 *
 * This service does NOT own or manage any audio/WebSocket/camera resources.
 * Those stay in GeminiSessionViewModel and friends. This service only:
 * 1. Holds foreground priority (MICROPHONE type) so Android doesn't kill the process
 * 2. Shows a persistent notification
 * 3. Acquires a partial WakeLock to prevent CPU sleep
 */
class StreamingForegroundService : Service() {

    companion object {
        private const val TAG = "StreamingFgService"
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "streaming_channel"

        const val ACTION_START = "com.snapclaw.action.START_STREAMING"
        const val ACTION_STOP = "com.snapclaw.action.STOP_STREAMING"

        fun start(context: Context) {
            val intent = Intent(context, StreamingForegroundService::class.java).apply {
                action = ACTION_START
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            try {
                val intent = Intent(context, StreamingForegroundService::class.java).apply {
                    action = ACTION_STOP
                }
                context.startService(intent)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to stop service: ${e.message}")
            }
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startStreaming()
            ACTION_STOP -> stopStreaming()
        }
        return START_NOT_STICKY
    }

    private fun startStreaming() {
        Log.d(TAG, "Starting foreground service")
        createNotificationChannel()
        val notification = buildNotification()

        startForeground(
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        )

        acquireWakeLock()
    }

    private fun stopStreaming() {
        Log.d(TAG, "Stopping foreground service")
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Streaming Session",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Active streaming session with Gemini AI"
            setShowBadge(false)
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        // Tap notification -> return to the app
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        // Stop action in notification
        val stopIntent = PendingIntent.getService(
            this,
            0,
            Intent(this, StreamingForegroundService::class.java).apply {
                action = ACTION_STOP
            },
            PendingIntent.FLAG_IMMUTABLE
        )

        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("SnapClaw")
            .setContentText("Streaming session active")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    null,
                    "Stop",
                    stopIntent
                ).build()
            )
            .build()
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "SnapClaw::StreamingWakeLock"
        ).apply {
            acquire(4 * 60 * 60 * 1000L) // 4 hour safety timeout
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) it.release()
        }
        wakeLock = null
    }

    override fun onDestroy() {
        super.onDestroy()
        releaseWakeLock()
        Log.d(TAG, "Service destroyed")
    }
}
