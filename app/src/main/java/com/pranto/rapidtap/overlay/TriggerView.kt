package com.pranto.rapidtap.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import androidx.core.graphics.ColorUtils
import kotlin.math.hypot
import kotlin.math.max

/**
 * The ONE auto-click button. The view is square (max of button/trigger size); the visible circle and
 * the touch-sensitive circle are sized independently around the same centre.
 */
class TriggerView(context: Context) : View(context) {

    interface Listener {
        fun onDown(ev: MotionEvent)
        fun onMove(ev: MotionEvent)
        fun onUp(cancelled: Boolean)
    }

    var listener: Listener? = null

    private var buttonPx = 0f
    private var triggerPx = 0f
    private var sessionOn = true
    private var editMode = false
    private var press = 0f
    private var accent = Color.parseColor("#4F5BD5")
    private var anim: ValueAnimator? = null
    private var tracking = false

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    fun configure(buttonPx: Float, triggerPx: Float, sessionOn: Boolean, editMode: Boolean) {
        this.buttonPx = buttonPx
        this.triggerPx = triggerPx
        this.sessionOn = sessionOn
        this.editMode = editMode
        invalidate()
    }

    fun setAccentColor(color: Int) {
        if (accent != color) {
            accent = color
            invalidate()
        }
    }

    fun setHeld(held: Boolean) {
        anim?.cancel()
        anim = ValueAnimator.ofFloat(press, if (held) 1f else 0f).apply {
            duration = 90
            addUpdateListener {
                press = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        anim?.cancel()
        anim = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = buttonPx / 2f * (1f - 0.05f * press)

        if (press > 0f) {
            stroke.pathEffect = null
            stroke.strokeWidth = r * 0.16f
            stroke.color = ColorUtils.setAlphaComponent(accent, (120 * press).toInt())
            canvas.drawCircle(cx, cy, r * (1f + 0.12f * press), stroke)
        }

        fill.color = if (sessionOn) BODY else BODY_OFF
        canvas.drawCircle(cx, cy, r, fill)

        stroke.pathEffect = null
        stroke.strokeWidth = max(2f, r * 0.06f)
        stroke.color = when {
            editMode -> AMBER
            !sessionOn -> RING_OFF
            else -> ColorUtils.blendARGB(RING, accent, press)
        }
        canvas.drawCircle(cx, cy, r - stroke.strokeWidth / 2f, stroke)

        // glyph: dot + ring
        fill.color = if (editMode) AMBER else if (sessionOn) accent else RING_OFF
        canvas.drawCircle(cx, cy, r * 0.16f, fill)
        stroke.strokeWidth = max(1.5f, r * 0.05f)
        stroke.color = ColorUtils.setAlphaComponent(fill.color, 140)
        canvas.drawCircle(cx, cy, r * 0.42f, stroke)

        if (editMode || kotlin.math.abs(triggerPx - buttonPx) > 1f) {
            // Trigger area: always faintly visible so its outline can be judged; brighter in edit mode.
            val density = resources.displayMetrics.density
            val sw = if (editMode) 2f * density else max(1.5f, 1.2f * density)
            stroke.strokeWidth = sw
            stroke.color = if (editMode) ColorUtils.setAlphaComponent(AMBER, 220)
            else ColorUtils.setAlphaComponent(Color.WHITE, 90)
            stroke.pathEffect = DashPathEffect(
                if (editMode) floatArrayOf(12f, 10f) else floatArrayOf(6f * density, 5f * density),
                0f,
            )
            canvas.drawCircle(cx, cy, (triggerPx / 2f - sw).coerceAtLeast(0f), stroke)
            stroke.pathEffect = null
        }
    }

    private fun hit(x: Float, y: Float): Boolean =
        hypot(x - width / 2f, y - height / 2f) <= triggerPx / 2f

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!hit(ev.x, ev.y)) return false
                tracking = true
                listener?.onDown(ev)
                return true
            }
            MotionEvent.ACTION_MOVE -> if (tracking) listener?.onMove(ev)
            MotionEvent.ACTION_UP -> if (tracking) {
                tracking = false
                listener?.onUp(false)
            }
            MotionEvent.ACTION_CANCEL -> if (tracking) {
                tracking = false
                listener?.onUp(true)
            }
        }
        return tracking
    }

    private companion object {
        val AMBER = Color.parseColor("#FFB84D")
        val BODY = Color.parseColor("#E61A1C25")
        val BODY_OFF = Color.parseColor("#B31A1C25")
        val RING = Color.parseColor("#66FFFFFF")
        val RING_OFF = Color.parseColor("#44FFFFFF")
    }
}
