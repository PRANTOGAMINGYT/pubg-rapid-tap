package com.pranto.rapidtap.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

/** Small rounded-square config button. Only ever opens settings (or confirms Done in edit mode). */
class EditIconView(context: Context) : View(context) {

    var editMode = false
        set(value) {
            field = value
            invalidate()
        }

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ic = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    init {
        isClickable = true
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        bg.color = Color.parseColor(if (editMode) "#F2FFB84D" else "#CC1A1C25")
        canvas.drawRoundRect(0f, 0f, w, h, w * 0.3f, w * 0.3f, bg)
        ic.strokeWidth = w * 0.09f
        ic.color = Color.parseColor(if (editMode) "#FF14151A" else "#E6ECEEF5")
        if (editMode) {
            canvas.drawLine(w * 0.28f, h * 0.52f, w * 0.43f, h * 0.67f, ic)
            canvas.drawLine(w * 0.43f, h * 0.67f, w * 0.73f, h * 0.34f, ic)
        } else {
            canvas.drawLine(w * 0.32f, h * 0.66f, w * 0.68f, h * 0.30f, ic)
            canvas.drawLine(w * 0.28f, h * 0.74f, w * 0.52f, h * 0.74f, ic)
        }
    }
}
