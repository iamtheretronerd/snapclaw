package com.snapclaw

import android.app.Application
import android.util.Log

class SnapClawApplication : Application() {
    companion object {
        private const val TAG = "SnapClawApp"
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "SnapClaw Application initialized")
    }
}
