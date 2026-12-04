package com.kmp.pinyin.ime

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF

/** Draws keys the same way on every keyboard: a rounded key over a shadow, and centred labels. */
class KeyPainter(private val theme: ImeTheme) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val radius = theme.dp(6f)

    /** A key filling [r] in [color]. */
    fun key(canvas: Canvas, r: RectF, color: Int) {
        fill.color = theme.keyShadow
        canvas.drawRoundRect(r.left, r.top + theme.dp(1.2f), r.right, r.bottom + theme.dp(1.2f), radius, radius, fill)
        fill.color = color
        canvas.drawRoundRect(r, radius, radius, fill)
    }

    /** [label] centred in [r] (its middle moved down by [dy]), [size] in pixels. */
    fun label(canvas: Canvas, r: RectF, label: String, color: Int, size: Float, dy: Float = 0f) {
        text.color = color
        text.textSize = size
        val baseline = r.centerY() + dy - (text.descent() + text.ascent()) / 2
        canvas.drawText(label, r.centerX(), baseline, text)
    }
}
