package com.pranto.rapidtap.overlay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.ContextThemeWrapper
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
import com.pranto.rapidtap.ui.ThemePresets
import androidx.compose.ui.graphics.toArgb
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
    private var editGravity = Gravity.TOP or Gravity.RIGHT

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

        t.layoutParams = FrameLayout.LayoutParams(sizePx, sizePx, Gravity.CENTER)
        e.layoutParams = FrameLayout.LayoutParams(editPx, editPx, editGravity)
        t.setAccentColor(ThemePresets.byId(s.themeId).accent.toArgb())
        t.configure(buttonPx.toFloat(), triggerPx.toFloat(), s.sessionOn, editMode)
        e.editMode = editMode
        frame?.alpha = s.opacityPct / 100f
    }

    /**
     * Positions the window so the button centre sits at (cx, cy). The window may dip slightly
     * off-screen (~45% of its size) so the button can be tucked against a screen edge, while the
     * button centre always stays on-screen so taps still land inside the display.
     */
    private fun applyPosition() {
        val params = lp ?: return
        val half = sizePx / 2f
        val win = sizePx + 2 * padPx
        val overhang = (sizePx * 0.45f).roundToInt()
        params.width = win
        params.height = win
        params.x = (cx - half - padPx).roundToInt()
            .coerceIn(-overhang, max(-overhang, screenW - win + overhang))
        params.y = (cy - half - padPx).roundToInt()
            .coerceIn(-overhang, max(-overhang, screenH - win + overhang))
        cx = params.x + half + padPx
        cy = params.y + half + padPx
        placeEditIcon()
        pushWindow()
    }

    /**
     * Picks where the edit icon sits around the button based on the room available on screen:
     * top-right, top-left, right side, left side, bottom-right, bottom-left. Avoids the status bar,
     * navigation bar and display cutout so the icon is always reachable.
     */
    private fun placeEditIcon() {
        val e = editIcon ?: return
        val inset = systemInsets()
        val m = dp(4)
        val half = sizePx / 2f
        val inner = half - padPx // icon edge nearest to the button centre
        val outer = half + padPx // icon edge at the window edge
        val leftLimit = inset.left + m
        val topLimit = inset.top + m
        val rightLimit = screenW - inset.right - m
        val bottomLimit = screenH - inset.bottom - m

        // Each option: gravity + icon bounds [left, top, right, bottom] in screen coordinates.
        val options = listOf(
            Gravity.TOP or Gravity.RIGHT to floatArrayOf(cx + inner, cy - outer, cx + outer, cy - inner),
            Gravity.TOP or Gravity.LEFT to floatArrayOf(cx - outer, cy - outer, cx - inner, cy - inner),
            Gravity.RIGHT or Gravity.CENTER_VERTICAL to floatArrayOf(cx + inner, cy - padPx, cx + outer, cy + padPx),
            Gravity.LEFT or Gravity.CENTER_VERTICAL to floatArrayOf(cx - outer, cy - padPx, cx - inner, cy + padPx),
            Gravity.BOTTOM or Gravity.RIGHT to floatArrayOf(cx + inner, cy + inner, cx + outer, cy + outer),
            Gravity.BOTTOM or Gravity.LEFT to floatArrayOf(cx - outer, cy + inner, cx - inner, cy + outer),
        )
        fun overflow(b: FloatArray): Float =
            max(0f, leftLimit - b[0]) + max(0f, b[2] - rightLimit) +
                max(0f, topLimit - b[1]) + max(0f, b[3] - bottomLimit)

        val chosen = options.firstOrNull { overflow(it.second) == 0f }?.first
            ?: options.minByOrNull { overflow(it.second) }!!.first
        if (chosen != editGravity) {
            editGravity = chosen
            val editPx = dp(28)
            e.layoutParams = FrameLayout.LayoutParams(editPx, editPx, chosen)
        }
    }

    /** System bar / cutout insets of the display, so the edit icon does not hide under them. */
    private fun systemInsets(): Rect {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val i = wm.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                )
                return Rect(i.left, i.top, i.right, i.bottom)
            } catch (_: Exception) {
            }
        }
        val res = context.resources
        val topId = res.getIdentifier("status_bar_height", "dimen", "android")
        val navId = res.getIdentifier("navigation_bar_height", "dimen", "android")
        val top = if (topId > 0) res.getDimensionPixelSize(topId) else dp(24)
        val nav = if (navId > 0) res.getDimensionPixelSize(navId) else dp(16)
        return Rect(0, top, 0, nav)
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

    @Suppress("DEPRECATION")
    private fun readDisplay() {
        val dm = DisplayMetrics()
        wm.defaultDisplay.getRealMetrics(dm)
        screenW = dm.widthPixels
        screenH = dm.heightPixels
        rotation = wm.defaultDisplay.rotation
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
        // Android blocks touches that pass through an untrusted overlay more opaque than 0.8.
        params.alpha = if (on) 0.75f else 1f
        pushWindow()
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
        val maxH = ((screenH / context.resources.displayMetrics.density) * 0.88f).toInt()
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
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL or (if (buttonInTopHalf) Gravity.BOTTOM else Gravity.TOP)
            y = dp(28)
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
