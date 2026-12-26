package com.pranto.rapidtap.overlay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.graphics.PointF
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.ContextCompat
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.pranto.rapidtap.R
import com.pranto.rapidtap.data.EngineResolver
import com.pranto.rapidtap.data.EngineType
import com.pranto.rapidtap.data.RuntimeState
import com.pranto.rapidtap.data.SettingsStore
import com.pranto.rapidtap.data.TapSettings
import com.pranto.rapidtap.engine.AccessibilityEngine
import com.pranto.rapidtap.engine.ClickEngine
import com.pranto.rapidtap.engine.PressRequest
import com.pranto.rapidtap.engine.RootEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Owns the floating window (button + edit icon) and the settings-panel window.
 *
 * Hold-to-fire: the physical finger goes DOWN on the button, so Android binds that touch stream to
 * our overlay window. We then make the window touch-transparent (FLAG_NOT_TOUCHABLE, alpha <= 0.75
 * so Android's untrusted-overlay rule lets touches through). Generated taps at the button centre now
 * reach the app below, while the real finger's MOVE/UP/CANCEL keep arriving here to stop the clicks.
 */
class OverlayController(
    private val context: Context,
    private val store: SettingsStore,
    private val rootEngine: RootEngine,
    private val a11yEngine: AccessibilityEngine,
    private val scope: CoroutineScope,
) : TriggerView.Listener {

    private val themed = ContextThemeWrapper(context, R.style.Theme_RapidTap)
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())

    private var frame: FrameLayout? = null
    private var trigger: TriggerView? = null
    private var editIcon: EditIconView? = null
    private var lp: WindowManager.LayoutParams? = null
    private var settingsJob: Job? = null
    private var screenReceiver: BroadcastReceiver? = null

    private var panelView: ComposeView? = null
    private var panelOwner: OverlayLifecycleOwner? = null

    private var screenW = 0
    private var screenH = 0
    private var rotation = 0
    private var cx = 0f
    private var cy = 0f
    private var sizePx = 0
    private var padPx = 0

    private var editMode = false
    private var holding = false
    private var holdStart = 0L
    private var activeEngine: ClickEngine? = null
    private var dragRawX = 0f
    private var dragRawY = 0f
    private var dragStartCx = 0f
    private var dragStartCy = 0f
    private var lastToastAt = 0L

    private val safetyStop = Runnable { forceRelease("Auto-stopped by the safety timeout") }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).roundToInt()

    // ------------------------------------------------------------------ lifecycle

    fun show(): Boolean {
        if (frame != null) return true
        if (!Settings.canDrawOverlays(context)) return false
        readDisplay()

        val t = TriggerView(themed).also { it.listener = this }
        val e = EditIconView(themed).also { it.setOnClickListener { onEditIconClicked() } }
        val f = FrameLayout(themed).apply {
            addView(t)
            addView(e)
        }
        @Suppress("DEPRECATION")
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_SPLIT_TOUCH,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= 30) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        frame = f
        trigger = t
        editIcon = e
        lp = params

        restorePosition(store.current)
        applyLayout(store.current)
        applyPosition()
        try {
            wm.addView(f, params)
        } catch (ex: Exception) {
            frame = null
            trigger = null
            editIcon = null
            lp = null
            return false
        }
        registerScreenReceiver()
        settingsJob = scope.launch { store.state.collect { onSettings(it) } }
        return true
    }

    fun hide() {
        endHold()
        closePanel()
        settingsJob?.cancel()
        settingsJob = null
        screenReceiver?.let { runCatching { context.unregisterReceiver(it) } }
        screenReceiver = null
        handler.removeCallbacksAndMessages(null)
        frame?.let { runCatching { wm.removeViewImmediate(it) } }
        frame = null
        trigger = null
        editIcon = null
        lp = null
    }

    fun onConfigurationChanged() {
        if (frame == null) return
        endHold()
        closePanel()
        readDisplay()
        restorePosition(store.current)
        applyLayout(store.current)
        applyPosition()
    }

    /** Stops any running burst right now (screen off, safety timeout, session disabled, ...). */
    fun forceRelease(reason: String?) {
        if (!holding) return
        endHold()
        if (reason != null) toast(reason)
    }

    // ------------------------------------------------------------------ settings -> UI

    private fun onSettings(s: TapSettings) {
        if (!s.sessionOn) endHold()
        applyLayout(s)
        applyPosition()
    }

    private fun applyLayout(s: TapSettings) {
        val t = trigger ?: return
        val e = editIcon ?: return
        val buttonPx = dp(s.buttonDp)
        val triggerPx = dp(s.triggerDp)
        sizePx = max(buttonPx, triggerPx)
        val editPx = dp(28)
        padPx = editPx / 2

        t.layoutParams = FrameLayout.LayoutParams(sizePx, sizePx, Gravity.BOTTOM or Gravity.START)
        e.layoutParams = FrameLayout.LayoutParams(editPx, editPx, Gravity.TOP or Gravity.END)
        t.configure(buttonPx.toFloat(), triggerPx.toFloat(), s.sessionOn, editMode)
        e.editMode = editMode
        frame?.alpha = s.opacityPct / 100f
    }

    /** Positions the window so the button centre sits at (cx, cy), clamped to the screen. */
    private fun applyPosition() {
        val params = lp ?: return
        val half = sizePx / 2f
        params.width = sizePx + padPx
        params.height = sizePx + padPx
        params.x = (cx - half).roundToInt().coerceIn(0, max(0, screenW - params.width))
        params.y = (cy - padPx - half).roundToInt().coerceIn(0, max(0, screenH - params.height))
        cx = params.x + half
        cy = params.y + padPx + half
        pushWindow()
    }

    private fun pushWindow() {
        val f = frame ?: return
        val params = lp ?: return
        if (f.isAttachedToWindow) runCatching { wm.updateViewLayout(f, params) }
    }

    private fun refreshVisuals() {
        val s = store.current
        val dp1 = dp(s.buttonDp).toFloat()
        trigger?.configure(dp1, dp(s.triggerDp).toFloat(), s.sessionOn, editMode)
        editIcon?.editMode = editMode
    }

    private fun readDisplay() {
        if (Build.VERSION.SDK_INT >= 30) {
            val bounds = wm.currentWindowMetrics.bounds
            screenW = bounds.width()
            screenH = bounds.height()
        } else {
            @Suppress("DEPRECATION")
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            screenW = dm.widthPixels
            screenH = dm.heightPixels
        }
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        rotation = dm.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: 0
    }

    private fun isPortrait() = screenH >= screenW

    private fun restorePosition(s: TapSettings) {
        val fx = if (isPortrait()) s.portraitX else s.landscapeX
        val fy = if (isPortrait()) s.portraitY else s.landscapeY
        cx = fx * screenW
        cy = fy * screenH
    }

    private fun savePosition() {
        if (screenW == 0 || screenH == 0) return
        val fx = cx / screenW
        val fy = cy / screenH
        store.update {
            if (isPortrait()) it.copy(portraitX = fx, portraitY = fy)
            else it.copy(landscapeX = fx, landscapeY = fy)
        }
    }

    // ------------------------------------------------------------------ touch handling

    override fun onDown(ev: MotionEvent) {
        if (editMode) {
            dragRawX = ev.rawX
            dragRawY = ev.rawY
            dragStartCx = cx
            dragStartCy = cy
            return
        }
        if (panelView != null) return
        if (!store.current.sessionOn) {
            toast("Session is OFF. Turn it on in the settings panel.")
            return
        }
        val engine = pickEngine()
        val reason = engine.unavailableReason()
        if (reason != null) {
            toast(reason)
            return
        }

        holding = true
        holdStart = SystemClock.uptimeMillis()
        activeEngine = engine
        val centre = centreOnScreen()
        trigger?.setHeld(true)
        setPassThrough(true)
        engine.press(
            PressRequest(centre.x, centre.y, screenW, screenH, rotation, FLAG_SETTLE_MS),
            { store.current.intervalMs },
        )
        val timeout = store.current.safetyTimeoutSec
        if (timeout > 0) handler.postDelayed(safetyStop, timeout * 1000L)
    }

    override fun onMove(ev: MotionEvent) {
        if (!editMode) return
        cx = (dragStartCx + (ev.rawX - dragRawX)).coerceIn(0f, screenW.toFloat())
        cy = (dragStartCy + (ev.rawY - dragRawY)).coerceIn(0f, screenH.toFloat())
        applyPosition()
    }

    override fun onUp(cancelled: Boolean) {
        if (editMode || !holding) return
        val heldFor = SystemClock.uptimeMillis() - holdStart
        endHold()
        if (cancelled && heldFor < 300) {
            toast("Android cancelled the touch as clicking started. Hold-to-click is not supported by this engine on this device.")
        }
    }

    private fun endHold() {
        if (!holding) return
        holding = false
        handler.removeCallbacks(safetyStop)
        activeEngine?.release()
        activeEngine = null
        setPassThrough(false)
        trigger?.setHeld(false)
    }

    private fun pickEngine(): ClickEngine {
        val active = EngineResolver.resolve(store.current.engine, RuntimeState.rootStatus.value)
        return if (active.type == EngineType.ROOT && rootEngine.unavailableReason() == null) rootEngine
        else a11yEngine
    }

    private fun setPassThrough(on: Boolean) {
        val params = lp ?: return
        params.flags = if (on) {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        }
        // Android 12+ blocks touches that pass through an untrusted overlay above the system limit (default 0.8).
        params.alpha = if (on) passThroughAlpha() else 1f
        pushWindow()
    }

    private fun passThroughAlpha(): Float {
        if (Build.VERSION.SDK_INT >= 31) {
            val im = context.getSystemService(Context.INPUT_SERVICE) as? InputManager
            val limit = im?.maximumObscuringOpacityForTouch ?: 0.8f
            return min(0.75f, (limit - 0.05f).coerceAtLeast(0.1f))
        }
        return 0.75f
    }

    private fun centreOnScreen(): PointF {
        val t = trigger ?: return PointF(cx, cy)
        val loc = IntArray(2)
        t.getLocationOnScreen(loc)
        return PointF(loc[0] + t.width / 2f, loc[1] + t.height / 2f)
    }

    // ------------------------------------------------------------------ edit icon / edit mode / panel

    private fun onEditIconClicked() {
        if (editMode) {
            editMode = false
            savePosition()
            refreshVisuals()
            return
        }
        if (panelView != null) closePanel() else openPanel()
    }

    private fun startEditMode() {
        endHold()
        closePanel()
        editMode = true
        refreshVisuals()
    }

    private fun openPanel() {
        if (panelView != null) return
        endHold()
        val owner = OverlayLifecycleOwner().also { it.create() }
        val usableH = if (Build.VERSION.SDK_INT >= 30) {
            val metrics = wm.currentWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            max(1, metrics.bounds.height() - insets.top - insets.bottom)
        } else {
            screenH
        }
        val maxH = ((usableH / context.resources.displayMetrics.density) * 0.88f).toInt()
        val view = ComposeView(themed).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setContent {
                SettingsPanel(
                    store = store,
                    maxHeightDp = maxH,
                    onClose = ::closePanel,
                    onMove = ::startEditMode,
                )
            }
        }
        owner.resume()
        val width = min(screenW - dp(24), dp(360))
        val buttonInTopHalf = cy < screenH / 2f
        val params = WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL or (if (buttonInTopHalf) Gravity.BOTTOM else Gravity.TOP)
            y = dp(16)
        }
        try {
            wm.addView(view, params)
            panelView = view
            panelOwner = owner
        } catch (ex: Exception) {
            owner.destroy()
        }
    }

    private fun closePanel() {
        panelView?.let { v ->
            runCatching { wm.removeViewImmediate(v) }
            v.disposeComposition()
        }
        panelView = null
        panelOwner?.destroy()
        panelOwner = null
    }

    // ------------------------------------------------------------------ misc

    private fun registerScreenReceiver() {
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                forceRelease(null)
            }
        }
        screenReceiver = r
        ContextCompat.registerReceiver(
            context, r, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    private fun toast(msg: String) {
        val now = SystemClock.uptimeMillis()
        if (now - lastToastAt < 1500) return
        lastToastAt = now
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        /** Time for the NOT_TOUCHABLE flag to reach the input dispatcher before the first tap. */
        const val FLAG_SETTLE_MS = 25L
    }
}
