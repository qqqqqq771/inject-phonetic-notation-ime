package com.kmp.pinyin.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration

/**
 * The tone row (注音行) just above the letter keys: ◀, the tiles, ▶.
 *
 * Chinese: the tiles are the five tones (阴平 阳平 上声 去声 轻声). While pinyin is being typed,
 * [target] is the syllable being marked: each tile shows it in that tone (hāo háo hǎo hào hao),
 * the tone it is marked with is highlighted, and tapping a tile marks it, which narrows the
 * candidates.
 *
 * Japanese ([japanese]): the tiles are the digits 0–9 in two rows, the accent types (アクセント型)
 * of the word being typed. Each shows the type it would give (① for 1; after 1, ⑫ for 2), and
 * digits no word fits are dimmed. While nothing is being typed they type the digit.
 *
 * ◀ ▶ move the target between syllables, or the text cursor when nothing is being typed;
 * holding them repeats, and a double tap jumps to the first / last syllable (the start / end
 * of the line).
 */
@SuppressLint("ViewConstructor")
class ToneBarView(context: Context, private val theme: ImeTheme) : View(context) {

    fun interface OnTone {
        /** [tone] is 1–5 (5 = 轻声). */
        fun onTone(tone: Int)
    }

    fun interface OnDigit {
        /** Japanese: [digit] 0–9 was tapped. */
        fun onDigit(digit: Int)
    }

    fun interface OnMove {
        /** [step] is -1 (◀) or +1 (▶); [toEnd]: a double tap, go all the way. */
        fun onMove(step: Int, toEnd: Boolean)
    }

    var onTone: OnTone? = null
    var onDigit: OnDigit? = null
    var onMove: OnMove? = null

    /** Japanese: two rows of accent digits instead of the five tones. */
    var japanese = false
        set(value) {
            if (field == value) return
            field = value
            pressed = NONE
            invalidate()
        }

    /** The syllable the tiles mark, or null when nothing is being typed. */
    var target: ToneTarget? = null
        set(value) {
            val same = field?.variants == value?.variants && field?.tone == value?.tone
            field = value
            if (!same) invalidate()
        }

    /** Japanese: whether kana is being typed, the accent type typed so far ("1"), and the digits that can follow (bit d). */
    private var composing = false
    private var accent = ""
    private var accentMask = 0

    fun setAccentState(composing: Boolean, accent: String, mask: Int) {
        if (composing == this.composing && accent == this.accent && mask == accentMask) return
        this.composing = composing
        this.accent = accent
        accentMask = mask
        invalidate()
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = theme.sp(18f)
    }
    private val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = theme.sp(9f)
    }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = theme.sp(16f)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var pressed = NONE
    private var repeatStep = 0

    /** Whether the arrow being held has auto-repeated (a long press is no double-tap half). */
    private var repeated = false

    /** Whether the arrow being held was the second tap of a double tap. */
    private var doubleTapped = false

    /** The arrow last tapped (briefly), and when it was released: a double tap's first half. */
    private var lastArrow = NONE
    private var lastArrowUp = 0L

    private val repeater = object : Runnable {
        override fun run() {
            repeated = true
            onMove?.onMove(repeatStep, toEnd = false)
            postDelayed(this, REPEAT_INTERVAL_MS)
        }
    }

    private val arrowWidth: Float get() = theme.dp(44f)
    private val tileCount: Int get() = if (japanese) DIGITS else TONES
    private val rows: Int get() = if (japanese) 2 else 1
    private val tileWidth: Float get() = (width - 2 * arrowWidth) / COLUMNS

    /** Cell [i]: [LEFT], [RIGHT], or tile 0 until [tileCount] (five per row). */
    private fun cellBounds(i: Int, out: RectF) {
        when (i) {
            LEFT -> out.set(0f, 0f, arrowWidth, height.toFloat())
            RIGHT -> out.set(width - arrowWidth, 0f, width.toFloat(), height.toFloat())
            else -> {
                val rowHeight = height.toFloat() / rows
                val left = arrowWidth + (i % COLUMNS) * tileWidth
                val top = (i / COLUMNS) * rowHeight
                out.set(left, top, left + tileWidth, top + rowHeight)
            }
        }
    }

    private fun cellAt(x: Float, y: Float): Int = when {
        x < arrowWidth -> LEFT
        x >= width - arrowWidth -> RIGHT
        else -> {
            val column = ((x - arrowWidth) / tileWidth).toInt().coerceIn(0, COLUMNS - 1)
            val row = (y / (height.toFloat() / rows)).toInt().coerceIn(0, rows - 1)
            row * COLUMNS + column
        }
    }

    /** Japanese: whether [digit] can be typed now (always, when nothing is being typed). */
    private fun digitEnabled(digit: Int) = !composing || (accentMask shr digit) and 1 != 0

    override fun onDraw(canvas: Canvas) {
        val gap = theme.dp(3f)
        val radius = theme.dp(6f)
        for (i in listOf(LEFT, RIGHT)) {
            cellBounds(i, rect)
            rect.inset(gap, gap)
            fill.color = if (i == pressed) theme.pressedKey else theme.functionalKey
            canvas.drawRoundRect(rect, radius, radius, fill)
            arrowPaint.color = theme.text
            val y = rect.centerY() - (arrowPaint.descent() + arrowPaint.ascent()) / 2
            canvas.drawText(if (i == LEFT) "◀" else "▶", rect.centerX(), y, arrowPaint)
        }
        for (i in 0 until tileCount) {
            cellBounds(i, rect)
            rect.inset(gap, gap)
            if (japanese) drawDigit(canvas, i, radius, gap) else drawTone(canvas, i + 1, radius, gap)
        }
    }

    private fun drawTone(canvas: Canvas, tone: Int, radius: Float, gap: Float) {
        val t = target
        val current = t != null && t.tone == tone
        fill.color = when {
            tone - 1 == pressed && t != null -> theme.pressedKey
            current -> theme.key
            else -> theme.functionalKey
        }
        canvas.drawRoundRect(rect, radius, radius, fill)

        labelPaint.color = when {
            t == null -> theme.secondaryText
            current -> theme.accent
            else -> theme.text
        }
        val label = t?.variants?.get(tone - 1) ?: MARKS[tone - 1]
        fitLabel(label, rect.width() - gap * 2, theme.sp(18f))
        val labelY = rect.centerY() - (labelPaint.descent() + labelPaint.ascent()) / 2 - theme.dp(4f)
        canvas.drawText(label, rect.centerX(), labelY, labelPaint)

        captionPaint.color = if (current) theme.accent else theme.secondaryText
        canvas.drawText(NAMES[tone - 1], rect.centerX(), rect.bottom - theme.dp(4f), captionPaint)
    }

    private fun drawDigit(canvas: Canvas, digit: Int, radius: Float, gap: Float) {
        val enabled = digitEnabled(digit)
        fill.color = when {
            digit == pressed && enabled -> theme.pressedKey
            composing && enabled -> theme.key
            else -> theme.functionalKey
        }
        canvas.drawRoundRect(rect, radius, radius, fill)
        // While typing, the type the digit gives (⑫ after 1); else the digit itself.
        val label = if (composing && enabled) AccentMarks.circled((accent + digit).toInt()) else digit.toString()
        labelPaint.color = when {
            !enabled -> theme.secondaryText and 0x00FFFFFF or (0x55 shl 24)
            composing -> theme.accent
            else -> theme.text
        }
        fitLabel(label, rect.width() - gap * 2, theme.sp(17f))
        val shift = if (composing) theme.dp(3f) else 0f
        val labelY = rect.centerY() - (labelPaint.descent() + labelPaint.ascent()) / 2 - shift
        canvas.drawText(label, rect.centerX(), labelY, labelPaint)
        if (composing && enabled) {
            captionPaint.color = theme.secondaryText
            canvas.drawText(digit.toString(), rect.centerX(), rect.bottom - theme.dp(2f), captionPaint)
        }
    }

    /** Shrinks the label paint so long labels (zhuang) still fit their tile. */
    private fun fitLabel(label: String, room: Float, size: Float) {
        labelPaint.textSize = size
        val w = labelPaint.measureText(label)
        if (w > room) labelPaint.textSize *= room / w
    }

    private fun stopRepeat() {
        removeCallbacks(repeater)
        repeatStep = 0
    }

    override fun onDetachedFromWindow() {
        stopRepeat()
        super.onDetachedFromWindow()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val cell = cellAt(event.x, event.y)
        val arrow = cell == LEFT || cell == RIGHT
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressed = cell
                if (arrow) {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    val step = if (cell == LEFT) -1 else 1
                    doubleTapped = cell == lastArrow &&
                        event.eventTime - lastArrowUp <= ViewConfiguration.getDoubleTapTimeout()
                    lastArrow = NONE
                    repeated = false
                    if (doubleTapped) {
                        onMove?.onMove(step, toEnd = true)
                    } else {
                        repeatStep = step
                        onMove?.onMove(step, toEnd = false)
                        postDelayed(repeater, REPEAT_DELAY_MS)
                    }
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> if (cell != pressed && pressed != NONE) {
                stopRepeat()
                pressed = NONE
                lastArrow = NONE
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                if (pressed == cell && !arrow) {
                    if (japanese && digitEnabled(cell)) {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        onDigit?.onDigit(cell)
                    } else if (!japanese && target != null) {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        onTone?.onTone(cell + 1)
                    }
                }
                if (pressed == cell && arrow && !repeated && !doubleTapped) {
                    lastArrow = cell
                    lastArrowUp = event.eventTime
                }
                stopRepeat()
                pressed = NONE
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                stopRepeat()
                pressed = NONE
                invalidate()
            }
        }
        return true
    }

    private companion object {
        const val TONES = 5
        const val DIGITS = 10
        const val COLUMNS = 5
        const val LEFT = 100
        const val RIGHT = 101
        const val NONE = -1
        const val REPEAT_DELAY_MS = 400L
        const val REPEAT_INTERVAL_MS = 60L
        val MARKS = arrayOf("ˉ", "ˊ", "ˇ", "ˋ", "˙")
        val NAMES = arrayOf("阴平 1", "阳平 2", "上声 3", "去声 4", "轻声 5")
    }
}
