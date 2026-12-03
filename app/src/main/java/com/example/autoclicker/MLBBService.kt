package com.example.autoclicker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log

class MLBBService : AccessibilityService() {

    companion object {
        const val ACTION_CHECK_DETECTED = "com.example.autoclicker.CHECK_DETECTED"
        private const val TAG = "MLBBService"
    }

    private val handler = Handler(Looper.getMainLooper())
    private var sequenceRunning = false
    private var receiverRegistered = false

    private val checkReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            if (!getSharedPreferences("auto_prefs", MODE_PRIVATE).getBoolean("service_enabled", false)) return
            if (sequenceRunning) return

            val x = intent.getFloatExtra("x", -1f)
            val y = intent.getFloatExtra("y", -1f)
            if (x < 0f || y < 0f) return

            sequenceRunning = true
            Log.d(TAG, "Centang terdeteksi! Tap di ($x, $y)")
            
            tap(x, y)

            handler.postDelayed({
                switchToNextApk()
                sequenceRunning = false
            }, 1500L)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        registerReceiverSafely()
    }

    private fun switchToNextApk() {
        val prefs = getSharedPreferences("auto_prefs", MODE_PRIVATE)
        val apkList = prefs.getString("target_packages", "").orEmpty().split(",").map { it.trim() }.filter { it.isNotEmpty() }
        
        if (apkList.isEmpty()) return

        var currentIndex = prefs.getInt("current_apk_index", 0)
        if (currentIndex >= apkList.size) currentIndex = 0
        
        val targetPackage = apkList[currentIndex]
        Log.d(TAG, "Membuka APK: $targetPackage")

        packageManager.getLaunchIntentForPackage(targetPackage)?.let {
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try { startActivity(it) } catch (e: Exception) { Log.e(TAG, "Gagal buka APK", e) }
        }

        prefs.edit().putInt("current_apk_index", currentIndex + 1).apply()
    }

    private fun tap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private fun registerReceiverSafely() {
        if (receiverRegistered) return
        val filter = IntentFilter(ACTION_CHECK_DETECTED)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(checkReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(checkReceiver, filter)
        }
        receiverRegistered = true
    }

    override fun onDestroy() {
        if (receiverRegistered) {
            try { unregisterReceiver(checkReceiver) } catch (_: Exception) {}
            receiverRegistered = false
        }
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: android.view.accessibility.AccessibilityEvent?) {}
    override fun onInterrupt() {}
}
