package com.kmp.pinyin.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs

/**
 * The nine-key (九键) pinyin keyboard. Keys 2–9 type their digit, which the engine reads as
 * the letters on the key; key 1 (分词) separates syllables. The column on the left lists
 * [items]: the spellings the digits typed can have (tap one to settle it), or punctuation
 * when nothing is being typed.
 *
 *     | items | 1 分词 | 2 ABC | 3 DEF  | ⌫    |
 *     | items | 4 GHI  | 5 JKL | 6 MNO  | 重输 |
 *     | items | 7 PQRS | 8 TUV | 9 WXYZ | ⏎    |
 *     | 123   |        space           | ⏎    |
 *
 * Like [KeyboardView], keys fire when the finger lifts and backspace fires on touch-down and
 * repeats while held. The column scrolls when dragged.
 */
@SuppressLint("ViewConstructor")
class NineKeyView(context: Context, private val theme: ImeTheme) : View(context) {

    fun interface OnItem {
        fun onItem(index: Int)
    }

    var listener: KeyboardView.Listener? = null
    var onItem: OnItem? = null

    /** The entries of the left column. */
    var items: List<String> = emptyList()
        set(value) {
            if (value == field) return
            field = value
            scroll = 0f
            invalidate()
        }

    /** Whether [items] are spellings: the first one, the current reading, is highlighted. */
    var itemsAreSpellings = false
        set(value) {
            field = value
            invalidate()
        }

    var enterLabel = "⏎"
        set(value) {
            field = value
            invalidate()
        }

    var spaceLabel = ""
        set(value) {
            field = value
            invalidate()
        }

    /** A key's place on the 5 × 4 grid; [digit] is drawn small above its label. */
    private class Cell(val key: Key, val col: Int, val row: Int, val cols: Int = 1, val rows: Int = 1, val digit: String = "")

    private class Box(val cell: Cell, val rect: RectF)

    private val cells = listOf(
        Cell(Key("分词", KeyType.KEYPAD, "'"), 1, 0, digit = "1"),
        Cell(Key("ABC", KeyType.KEYPAD, "2"), 2, 0, digit = "2"),
        Cell(Key("DEF", KeyType.KEYPAD, "3"), 3, 0, digit = "3"),
        Cell(Key("GHI", KeyType.KEYPAD, "4"), 1, 1, digit = "4"),
        Cell(Key("JKL", KeyType.KEYPAD, "5"), 2, 1, digit = "5"),
        Cell(Key("MNO", KeyType.KEYPAD, "6"), 3, 1, digit = "6"),
        Cell(Key("PQRS", KeyType.KEYPAD, "7"), 1, 2, digit = "7"),
        Cell(Key("TUV", KeyType.KEYPAD, "8"), 2, 2, digit = "8"),
        Cell(Key("WXYZ", KeyType.KEYPAD, "9"), 3, 2, digit = "9"),
        Cell(Key("⌫", KeyType.BACKSPACE), 4, 0),
        Cell(Key("重输", KeyType.CLEAR), 4, 1),
        Cell(Key("⏎", KeyType.ENTER), 4, 2, rows = 2),
        Cell(Key("123", KeyType.TO_SYMBOLS), 0, 3),
        Cell(Key("", KeyType.SPACE, " "), 1, 3, cols = 3),
    )

    private val painter = KeyPainter(theme)
    private val gap = theme.dp(5f)
    private var boxes: List<Box> = emptyList()
    private val pressed = HashMap<Int, Box>() // pointer id -> key

    private val listRect = RectF()
    private val itemHeight = theme.dp(42f)
    private var scroll = 0f
    private val listPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val linePaint = Paint().apply { color = theme.divider }
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    /** The finger on the column, where it went down, and whether it has dragged it. */
    private var listPointer = -1
    private var listDownY = 0f
    private var listDownScroll = 0f
    private var listDragged = false

    private val repeatHandler = Handler(Looper.getMainLooper())
    private var repeatingKey: Key? = null
    private val repeatRunnable = object : Runnable {
        override fun run() {
            val key = repeatingKey ?: return
            listener?.onKey(key)
            repeatHandler.postDelayed(this, REPEAT_INTERVAL_MS)
        }
    }

    init {
        setBackgroundColor(theme.background)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(width, theme.rowHeight * ROWS + paddingTop + paddingBottom + gap.toInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val unit = (w - gap) / COLUMN_WEIGHTS.sum()
        val rowH = (h - paddingTop - paddingBottom - gap) / ROWS.toFloat()
        fun x(col: Int) = gap + COLUMN_WEIGHTS.take(col).sum() * unit
        fun y(row: Int) = paddingTop + gap + row * rowH
        boxes = cells.map { c -> Box(c, RectF(x(c.col), y(c.row), x(c.col + c.cols) - gap, y(c.row + c.rows) - gap)) }
        listRect.set(x(0), y(0), x(1) - gap, y(ROWS - 1) - gap)
        scroll = scroll.coerceIn(0f, maxScroll())
    }

    private fun maxScroll(): Float = maxOf(0f, items.size * itemHeight - listRect.height())

    override fun onDraw(canvas: Canvas) {
        drawList(canvas)
        val pressedBoxes = pressed.values.toSet()
        for (box in boxes) {
            val key = box.cell.key
            val r = box.rect
            val fill = when {
                box in pressedBoxes -> theme.pressedKey
                key.type == KeyType.ENTER -> theme.accent
                key.isFunctional -> theme.functionalKey
                else -> theme.key
            }
            painter.key(canvas, r, fill)
            when (key.type) {
                KeyType.KEYPAD -> {
                    painter.label(canvas, r, box.cell.digit, theme.secondaryText, theme.sp(11f), dy = -r.height() * 0.22f)
                    painter.label(canvas, r, key.label, theme.text, theme.sp(if (key.label.length > 3) 15f else 17f), dy = r.height() * 0.1f)
                }
                KeyType.ENTER -> painter.label(canvas, r, enterLabel, 0xFFFFFFFF.toInt(), theme.sp(15f))
                KeyType.SPACE -> painter.label(canvas, r, spaceLabel, theme.secondaryText, theme.sp(13f))
                else -> painter.label(canvas, r, key.label, theme.text, theme.sp(15f))
            }
        }
    }

    private fun drawList(canvas: Canvas) {
        painter.key(canvas, listRect, theme.functionalKey)
        canvas.save()
        canvas.clipRect(listRect)
        listPaint.textSize = theme.sp(16f)
        for ((i, item) in items.withIndex()) {
            val top = listRect.top + i * itemHeight - scroll
            if (top + itemHeight < listRect.top || top > listRect.bottom) continue
            if (i > 0) canvas.drawLine(listRect.left + gap, top, listRect.right - gap, top, linePaint)
            listPaint.color = if (itemsAreSpellings && i == 0) theme.accent else theme.text
            val baseline = top + itemHeight / 2 - (listPaint.descent() + listPaint.ascent()) / 2
            canvas.drawText(item, listRect.centerX(), baseline, listPaint)
        }
        canvas.restore()
    }

    private fun hit(x: Float, y: Float): Box? {
        boxes.firstOrNull { it.rect.contains(x, y) }?.let { return it }
        if (listRect.contains(x, y)) return null
        // Touches in the gaps go to the nearest key.
        return boxes.minByOrNull {
            val dx = maxOf(it.rect.left - x, 0f, x - it.rect.right)
            val dy = maxOf(it.rect.top - y, 0f, y - it.rect.bottom)
            dx * dx + dy * dy
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val i = event.actionIndex
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                // A new finger releases keys held by the other fingers.
                for (id in pressed.keys.toList()) release(id, fire = true)
                val x = event.getX(i)
                val y = event.getY(i)
                if (listRect.contains(x, y)) {
                    if (listPointer < 0) {
                        listPointer = event.getPointerId(i)
                        listDownY = y
                        listDownScroll = scroll
                        listDragged = false
                    }
                    return true
                }
                val box = hit(x, y) ?: return true
                pressed[event.getPointerId(i)] = box
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                if (box.cell.key.type == KeyType.BACKSPACE) {
                    listener?.onKey(box.cell.key)
                    repeatingKey = box.cell.key
                    repeatHandler.postDelayed(repeatRunnable, REPEAT_DELAY_MS)
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                for (k in 0 until event.pointerCount) {
                    val id = event.getPointerId(k)
                    if (id == listPointer) {
                        val dy = event.getY(k) - listDownY
                        if (abs(dy) > touchSlop) listDragged = true
                        if (listDragged) {
                            scroll = (listDownScroll - dy).coerceIn(0f, maxScroll())
                            invalidate()
                        }
                        continue
                    }
                    val current = pressed[id] ?: continue
                    if (current.cell.key.type == KeyType.BACKSPACE) continue
                    val box = hit(event.getX(k), event.getY(k)) ?: continue
                    if (box !== current) {
                        pressed[id] = box
                        invalidate()
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val id = event.getPointerId(i)
                if (id == listPointer) {
                    listPointer = -1
                    if (!listDragged) tapList(event.getY(i))
                } else {
                    release(id, fire = true)
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                listPointer = -1
                for (id in pressed.keys.toList()) release(id, fire = false)
            }
        }
        return true
    }

    private fun tapList(y: Float) {
        val index = ((y - listRect.top + scroll) / itemHeight).toInt()
        if (y < listRect.top || index !in items.indices) return
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        onItem?.onItem(index)
    }

    private fun release(pointerId: Int, fire: Boolean) {
        val box = pressed.remove(pointerId) ?: return
        if (box.cell.key.type == KeyType.BACKSPACE) {
            stopRepeat()
        } else if (fire) {
            listener?.onKey(box.cell.key)
        }
        invalidate()
    }

    private fun stopRepeat() {
        repeatingKey = null
        repeatHandler.removeCallbacks(repeatRunnable)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopRepeat()
        pressed.clear()
        listPointer = -1
    }

    private companion object {
        const val ROWS = 4
        val COLUMN_WEIGHTS = floatArrayOf(1.25f, 1f, 1f, 1f, 1.25f)
        const val REPEAT_DELAY_MS = 400L
        const val REPEAT_INTERVAL_MS = 50L
    }
}
