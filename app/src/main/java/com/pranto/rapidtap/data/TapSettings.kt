package com.pranto.rapidtap.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class EngineType { ACCESSIBILITY, ROOT }

enum class ThemeMode { DARK, LIGHT }

object Limits {
    const val INTERVAL_MIN = 10
    const val INTERVAL_MAX = 500
    const val OPACITY_MIN = 15
    const val OPACITY_MAX = 100
    const val BUTTON_MIN = 40
    const val BUTTON_MAX = 160
    const val TRIGGER_MIN = 40
    const val TRIGGER_MAX = 220
    const val SAFETY_MAX_SEC = 120
}

data class TapSettings(
    val sessionOn: Boolean = true,
    val intervalMs: Int = 50,
    val opacityPct: Int = 70,
    val buttonDp: Int = 72,
    val triggerDp: Int = 96,
    val engine: EngineType = EngineType.ACCESSIBILITY,
    /** Auto-release a hold after this many seconds (0 = off). Safety net if a release event is ever lost. */
    val safetyTimeoutSec: Int = 60,
    /** Button centre as a fraction of the screen, stored per orientation. */
    val portraitX: Float = 0.86f,
    val portraitY: Float = 0.60f,
    val landscapeX: Float = 0.90f,
    val landscapeY: Float = 0.55f,
    /** App appearance: always light (white) mode. Kept for stored-settings compatibility. */
    val themeMode: ThemeMode = ThemeMode.LIGHT,
    /** Built-in color theme id (see ThemePresets). */
    val themeId: String = "classic",
    /** Path of the user's custom background image inside app storage, or "" if none. */
    val customThemePath: String = "",
    /** When true, show the main background image (custom image, or the built-in default when [customThemePath] is empty). */
    val useCustomImage: Boolean = true,
    /** Path of the user's custom card background image inside app storage, or "" if none. */
    val customCardThemePath: String = "",
    /** When true, use the custom card image on cards. Ignored while [syncBackgrounds] is on. */
    val useCustomCardImage: Boolean = false,
    /** When true, cards reuse the main background image instead of a separate card image. */
    val syncBackgrounds: Boolean = false,
    /** Custom background image for the main Settings dialog card. Falls back to the main background image. */
    val customSettingsThemePath: String = "",
    val useCustomSettingsImage: Boolean = false,
    /** Custom background image for the floating "Rapid Tap" quick-settings panel card. */
    val customPanelThemePath: String = "",
    val useCustomPanelImage: Boolean = true,
    /** Card surface opacity 0..100 (100 = solid white, 0 = fully transparent). Default 40 = 60% transparency. */
    val cardOpacityPct: Int = 40,
)

fun TapSettings.sanitized(): TapSettings = copy(
    intervalMs = intervalMs.coerceIn(Limits.INTERVAL_MIN, Limits.INTERVAL_MAX),
    opacityPct = opacityPct.coerceIn(Limits.OPACITY_MIN, Limits.OPACITY_MAX),
    buttonDp = buttonDp.coerceIn(Limits.BUTTON_MIN, Limits.BUTTON_MAX),
    triggerDp = triggerDp.coerceIn(Limits.TRIGGER_MIN, Limits.TRIGGER_MAX),
    safetyTimeoutSec = safetyTimeoutSec.coerceIn(0, Limits.SAFETY_MAX_SEC),
    portraitX = portraitX.coerceIn(0.02f, 0.98f),
    portraitY = portraitY.coerceIn(0.02f, 0.98f),
    landscapeX = landscapeX.coerceIn(0.02f, 0.98f),
    landscapeY = landscapeY.coerceIn(0.02f, 0.98f),
    themeMode = ThemeMode.LIGHT,
    // Default main background and floating panel background are always on (cannot be turned off).
    useCustomImage = true,
    useCustomPanelImage = true,
    cardOpacityPct = cardOpacityPct.coerceIn(0, 100),
)

/** SharedPreferences-backed settings with a StateFlow so UI and services react immediately. */
class SettingsStore(context: Context) {
    private val prefs =
        context.applicationContext.getSharedPreferences("rapid_tap_settings", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(load())
    val state: StateFlow<TapSettings> = _state.asStateFlow()
    val current: TapSettings get() = _state.value

    @Synchronized
    fun update(transform: (TapSettings) -> TapSettings) {
        val next = transform(_state.value).sanitized()
        if (next == _state.value) return
        _state.value = next
        save(next)
    }

    private fun load(): TapSettings {
        val d = TapSettings()
        val version = prefs.getInt("defaultsVersion", 1)
        // v2 reset: bundled default background, white-only UI.
        if (version < 2) {
            prefs.edit()
                .remove("themeMode")
                .remove("customThemePath")
                .remove("useCustomImage")
                .remove("customCardThemePath")
                .remove("useCustomCardImage")
                .apply()
        }
        // v3 defaults: card image sync off, card transparency 60% (card opacity 40%).
        if (version < 3) {
            prefs.edit()
                .putBoolean("syncBackgrounds", false)
                .putInt("cardOpacityPct", 40)
                .putInt("defaultsVersion", 3)
                .apply()
        }
        return TapSettings(
            sessionOn = prefs.getBoolean("sessionOn", d.sessionOn),
            intervalMs = prefs.getInt("intervalMs", d.intervalMs),
            opacityPct = prefs.getInt("opacityPct", d.opacityPct),
            buttonDp = prefs.getInt("buttonDp", d.buttonDp),
            triggerDp = prefs.getInt("triggerDp", d.triggerDp),
            engine = runCatching { EngineType.valueOf(prefs.getString("engine", d.engine.name) ?: d.engine.name) }
                .getOrDefault(d.engine),
            safetyTimeoutSec = prefs.getInt("safetyTimeoutSec", d.safetyTimeoutSec),
            portraitX = prefs.getFloat("portraitX", d.portraitX),
            portraitY = prefs.getFloat("portraitY", d.portraitY),
            landscapeX = prefs.getFloat("landscapeX", d.landscapeX),
            landscapeY = prefs.getFloat("landscapeY", d.landscapeY),
            themeMode = runCatching {
                ThemeMode.valueOf(prefs.getString("themeMode", d.themeMode.name) ?: d.themeMode.name)
            }.getOrDefault(d.themeMode),
            themeId = prefs.getString("themeId", d.themeId) ?: d.themeId,
            customThemePath = prefs.getString("customThemePath", "") ?: "",
            useCustomImage = prefs.getBoolean("useCustomImage", d.useCustomImage),
            customCardThemePath = prefs.getString("customCardThemePath", "") ?: "",
            useCustomCardImage = prefs.getBoolean("useCustomCardImage", false),
            syncBackgrounds = prefs.getBoolean("syncBackgrounds", d.syncBackgrounds),
            customSettingsThemePath = prefs.getString("customSettingsThemePath", "") ?: "",
            useCustomSettingsImage = prefs.getBoolean("useCustomSettingsImage", false),
            customPanelThemePath = prefs.getString("customPanelThemePath", "") ?: "",
            useCustomPanelImage = prefs.getBoolean("useCustomPanelImage", d.useCustomPanelImage),
            cardOpacityPct = prefs.getInt("cardOpacityPct", d.cardOpacityPct),
        ).sanitized()
    }

    private fun save(s: TapSettings) {
        prefs.edit()
            .putBoolean("sessionOn", s.sessionOn)
            .putInt("intervalMs", s.intervalMs)
            .putInt("opacityPct", s.opacityPct)
            .putInt("buttonDp", s.buttonDp)
            .putInt("triggerDp", s.triggerDp)
            .putString("engine", s.engine.name)
            .putInt("safetyTimeoutSec", s.safetyTimeoutSec)
            .putFloat("portraitX", s.portraitX)
            .putFloat("portraitY", s.portraitY)
            .putFloat("landscapeX", s.landscapeX)
            .putFloat("landscapeY", s.landscapeY)
            .putString("themeMode", s.themeMode.name)
            .putString("themeId", s.themeId)
            .putString("customThemePath", s.customThemePath)
            .putBoolean("useCustomImage", s.useCustomImage)
            .putString("customCardThemePath", s.customCardThemePath)
            .putBoolean("useCustomCardImage", s.useCustomCardImage)
            .putBoolean("syncBackgrounds", s.syncBackgrounds)
            .putString("customSettingsThemePath", s.customSettingsThemePath)
            .putBoolean("useCustomSettingsImage", s.useCustomSettingsImage)
            .putString("customPanelThemePath", s.customPanelThemePath)
            .putBoolean("useCustomPanelImage", s.useCustomPanelImage)
            .putInt("cardOpacityPct", s.cardOpacityPct)
            .putInt("defaultsVersion", 3)
            .apply()
    }
}
