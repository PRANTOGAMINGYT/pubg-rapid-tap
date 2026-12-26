package com.pranto.rapidtap.data

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

/** Process-wide live state shared by the activity, the overlay service and the engines. */
object RuntimeState {
    val accessibilityConnected = MutableStateFlow(false)
    val overlayRunning = MutableStateFlow(false)
    val rootStatus = MutableStateFlow<RootStatus>(RootStatus.Unknown)

    /** One-shot messages (shown as toasts by the overlay service). */
    val events = MutableSharedFlow<String>(extraBufferCapacity = 8)
}

sealed interface RootStatus {
    data object Unknown : RootStatus
    data object Checking : RootStatus
    data class Ready(val summary: String) : RootStatus
    data class Denied(val reason: String) : RootStatus
    data class Unsupported(val reason: String) : RootStatus
}

data class ActiveEngine(val type: EngineType, val note: String?)

object EngineResolver {
    /** Root is only used when it is actually ready; otherwise we fall back to the Accessibility engine. */
    fun resolve(selected: EngineType, root: RootStatus): ActiveEngine {
        if (selected == EngineType.ROOT) {
            if (root is RootStatus.Ready) return ActiveEngine(EngineType.ROOT, null)
            return ActiveEngine(EngineType.ACCESSIBILITY, "Root unavailable, using Accessibility Engine")
        }
        return ActiveEngine(EngineType.ACCESSIBILITY, null)
    }
}
