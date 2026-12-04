package com.kmp.pinyin.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View

/**
 * Canvas-drawn soft keyboard. Keys fire when the finger lifts; a new finger going down
 * fires the keys still held by other fingers first, so fast two-thumb typing keeps order.
 * Backspace fires on touch-down and auto-repeats while held.
 */
@SuppressLint("ViewConstructor")
class KeyboardView(context: Context, private val theme: ImeTheme) : View(context) {

    fun interface Listener {
        fun onKey(key: Key)
    }

    var listener: Listener? = null

    var rows: List<KeyRow> = KeyboardLayouts.letters
        set(value) {
            field = value
            pressed.clear()
            relayout()
            invalidate()
        }

    /** Shift state, drawn on the shift key and as upper-case letter labels. */
    var shifted = false
        set(value) {
            field = value
            invalidate()
        }

    /** Label of the enter key ("发送", "搜索", ...). */
    var enterLabel = "⏎"
        set(value) {
            field = value
            invalidate()
        }

    /** Label shown on the space bar. */
    var spaceLabel = "KMP 拼音"
        set(value) {
            field = value
            invalidate()
        }

    /** Label of the kana key: the kana Japanese is typed in, かな or カナ. */
    var kanaLabel = "かな"
        set(value) {
            field = value
            invalidate()
        }

    private class KeyBox(val key: Key, val rect: RectF)

    private var boxes: List<KeyBox> = emptyList()
    private val pressed = HashMap<Int, KeyBox>() // pointer id -> key

    private val painter = KeyPainter(theme)
    private val gap = theme.dp(5f)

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
        val height = theme.rowHeight * rows.size + paddingTop + paddingBottom + gap.toInt()
        setMeasuredDimension(width, height)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = relayout()

    private fun relayout() {
        if (width == 0) return
        val rowH = (height - paddingTop - paddingBottom - gap) / rows.size.toFloat()
        val unit = (width - gap) / 10f // every layout row is 10 key widths wide
        val list = ArrayList<KeyBox>()
        rows.forEachIndexed { r, row ->
            var x = gap + row.indent * unit
            val top = paddingTop + gap + r * rowH
            for (key in row.keys) {
                val w = key.weight * unit
                list.add(KeyBox(key, RectF(x, top, x + w - gap, top + rowH - gap)))
                x += w
            }
        }
        boxes = list
    }

    override fun onDraw(canvas: Canvas) {
        val pressedKeys = pressed.values.toSet()
        for (box in boxes) {
            val key = box.key
            val r = box.rect
            val active = box in pressedKeys || (key.type == KeyType.SHIFT && shifted)
            val fill = when {
                active && key.type == KeyType.SHIFT -> theme.accent
                active -> theme.pressedKey
                key.type == KeyType.ENTER -> theme.accent
                key.isFunctional -> theme.functionalKey
                else -> theme.key
            }
            painter.key(canvas, r, fill)

            val label = labelFor(key)
            val color = when {
                key.type == KeyType.ENTER || (key.type == KeyType.SHIFT && shifted) -> 0xFFFFFFFF.toInt()
                key.type == KeyType.SPACE -> theme.secondaryText
                else -> theme.text
            }
            val size = when {
                key.type == KeyType.SPACE -> theme.sp(13f)
                key.type == KeyType.CHAR && label.length == 1 -> theme.sp(21f)
                else -> theme.sp(15f)
            }
            painter.label(canvas, r, label, color, size)
        }
    }

    private fun labelFor(key: Key): String = when (key.type) {
        KeyType.ENTER -> enterLabel
        KeyType.SPACE -> spaceLabel
        KeyType.KANA -> kanaLabel
        KeyType.CHAR -> if (shifted && key.label.length == 1 && key.label[0] in 'a'..'z') key.label.uppercase() else key.label
        else -> key.label
    }

    private fun hit(x: Float, y: Float): KeyBox? {
        boxes.firstOrNull { it.rect.contains(x, y) }?.let { return it }
        // Touches in the gaps go to the nearest key.
        return boxes.minByOrNull {
            val dx = maxOf(it.rect.left - x, 0f, x - it.rect.right)
            val dy = maxOf(it.rect.top - y, 0f, y - it.rect.bottom)
            dx * dx + dy * dy
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                // A new finger releases keys held by the other fingers.
                for (id in pressed.keys.toList()) release(id, fire = true)
                val i = event.actionIndex
                val box = hit(event.getX(i), event.getY(i)) ?: return true
                pressed[event.getPointerId(i)] = box
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                if (box.key.type == KeyType.BACKSPACE) {
                    listener?.onKey(box.key)
                    repeatingKey = box.key
                    repeatHandler.postDelayed(repeatRunnable, REPEAT_DELAY_MS)
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    val id = event.getPointerId(i)
                    val current = pressed[id] ?: continue
                    if (current.key.type == KeyType.BACKSPACE) continue
                    val box = hit(event.getX(i), event.getY(i)) ?: continue
                    if (box !== current) {
                        pressed[id] = box
                        invalidate()
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                release(event.getPointerId(event.actionIndex), fire = true)
            }
            MotionEvent.ACTION_CANCEL -> {
                for (id in pressed.keys.toList()) release(id, fire = false)
            }
        }
        return true
    }

    private fun release(pointerId: Int, fire: Boolean) {
        val box = pressed.remove(pointerId) ?: return
        if (box.key.type == KeyType.BACKSPACE) {
            stopRepeat()
        } else if (fire) {
            listener?.onKey(box.key)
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
    }

    private companion object {
        const val REPEAT_DELAY_MS = 400L
        const val REPEAT_INTERVAL_MS = 50L
    }
}
