package com.pranto.rapidtap.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent
import com.pranto.rapidtap.data.RuntimeState
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** Does nothing except inject taps for [com.pranto.rapidtap.engine.AccessibilityEngine]. */
class TapAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        RuntimeState.accessibilityConnected.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        clear()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clear()
        super.onDestroy()
    }

    private fun clear() {
        if (instance === this) instance = null
        RuntimeState.accessibilityConnected.value = false
    }

    /** Dispatches one tap and suspends until Android reports it completed or cancelled. */
    suspend fun tap(x: Float, y: Float, durationMs: Long): Boolean =
        suspendCancellableCoroutine { cont ->
            val safeX = x.coerceAtLeast(0f)
            val safeY = y.coerceAtLeast(0f)
            val safeDuration = durationMs.coerceIn(1L, GestureDescription.getMaxGestureDuration())
            val callback = object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            }
            val accepted = try {
                val path = Path().apply { moveTo(safeX, safeY) }
                val gesture = GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0L, safeDuration))
                    .build()
                dispatchGesture(gesture, callback, null)
            } catch (e: Exception) {
                false
            }
            if (!accepted && cont.isActive) cont.resume(false)
        }

    companion object {
        @Volatile
        var instance: TapAccessibilityService? = null
            private set
    }
}
