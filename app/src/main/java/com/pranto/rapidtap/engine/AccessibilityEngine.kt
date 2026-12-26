package com.pranto.rapidtap.engine

import android.os.SystemClock
import com.pranto.rapidtap.data.EngineType
import com.pranto.rapidtap.data.RuntimeState
import com.pranto.rapidtap.service.TapAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * dispatchGesture() cancels a gesture that is still running when a new one arrives, so this engine
 * keeps exactly ONE gesture in flight: it waits for the callback of every tap before scheduling the
 * next one. Timing is fixed-rate (start-to-start) and never bursts to "catch up".
 */
class AccessibilityEngine : ClickEngine {
    override val type = EngineType.ACCESSIBILITY

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null

    override fun unavailableReason(): String? =
        if (TapAccessibilityService.instance == null) {
            "Accessibility service is off. Enable Rapid Tap in Accessibility settings."
        } else null

    override fun press(request: PressRequest, intervalMs: () -> Int) {
        job?.cancel()
        job = scope.launch {
            delay(request.initialDelayMs)
            var next = SystemClock.elapsedRealtime()
            var failures = 0
            while (isActive) {
                val service = TapAccessibilityService.instance
                if (service == null) {
                    RuntimeState.events.tryEmit("Accessibility service was turned off. Clicking stopped.")
                    break
                }
                val interval = intervalMs().coerceAtLeast(MIN_INTERVAL_MS)
                val ok = service.tap(request.x, request.y, (interval / 3L).coerceIn(1L, 20L))
                failures = if (ok) 0 else failures + 1
                if (failures >= MAX_FAILURES) {
                    RuntimeState.events.tryEmit("Android keeps rejecting the tap gesture. Clicking stopped.")
                    break
                }
                next += interval
                val now = SystemClock.elapsedRealtime()
                if (next < now) next = now
                delay(next - now)
            }
        }
    }

    override fun release() {
        job?.cancel()
        job = null
    }

    fun shutdown() {
        release()
        scope.cancel()
    }

    private companion object {
        const val MIN_INTERVAL_MS = 10
        const val MAX_FAILURES = 40
    }
}
