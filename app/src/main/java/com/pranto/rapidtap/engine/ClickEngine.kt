package com.pranto.rapidtap.engine

import com.pranto.rapidtap.data.EngineType

/**
 * @param x,y screen-pixel position of the tap (centre of the floating button)
 * @param rotation Surface.ROTATION_* of the display when the press started
 * @param initialDelayMs lets the overlay finish becoming touch-transparent before the first tap
 */
data class PressRequest(
    val x: Float,
    val y: Float,
    val screenWidth: Int,
    val screenHeight: Int,
    val rotation: Int,
    val initialDelayMs: Long,
)

interface ClickEngine {
    val type: EngineType

    /** null when the engine can fire right now, otherwise a human-readable reason. */
    fun unavailableReason(): String?

    /** Start generating taps until [release]. Safe to call again; it restarts cleanly. */
    fun press(request: PressRequest, intervalMs: () -> Int)

    /** Stop generating taps immediately and lift any active contact. Idempotent. */
    fun release()
}
