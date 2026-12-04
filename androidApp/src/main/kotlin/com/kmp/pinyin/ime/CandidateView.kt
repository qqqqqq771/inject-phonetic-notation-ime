package com.kmp.pinyin.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.OverScroller

/**
 * Canvas-drawn, scrollable candidate list.
 *  - [horizontal] = true: the single-line strip above the keyboard.
 *  - [horizontal] = false: the expanded grid that replaces the keyboard.
 * The first candidate is highlighted; a tap selects, drag/fling scrolls. A candidate may have
 * a note drawn small after it (Japanese: its accent types, ②).
 */
@SuppressLint("ViewConstructor")
class CandidateView(
    context: Context,
    private val theme: ImeTheme,
    private val horizontal: Boolean,
) : View(context) {

    fun interface OnSelect {
        fun onSelect(index: Int)
    }

    var onSelect: OnSelect? = null

    private var items: List<String> = emptyList()
    private var notes: List<String> = emptyList()
    private val cells = ArrayList<RectF>()
    private var content = 0f
    private var offset = 0f
    private var pressedIndex = -1

    private val scroller = OverScroller(context)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = theme.sp(19f)
        textAlign = Paint.Align.CENTER
    }
    private val notePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = theme.sp(11f)
        textAlign = Paint.Align.LEFT
    }
    private val noteGap = theme.dp(2f)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cellPadding = theme.dp(13f)
    private val gridRowHeight = theme.dp(52f)

    private val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            scroller.forceFinished(true)
            pressedIndex = indexAt(e.x, e.y)
            invalidate()
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            pressedIndex = -1
            scrollTo(offset + if (horizontal) dx else dy)
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            pressedIndex = -1
            val max = maxOffset().toInt()
            if (horizontal) {
                scroller.fling(offset.toInt(), 0, -vx.toInt(), 0, 0, max, 0, 0)
            } else {
                scroller.fling(0, offset.toInt(), 0, -vy.toInt(), 0, 0, 0, max)
            }
            postInvalidateOnAnimation()
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val i = indexAt(e.x, e.y)
            pressedIndex = -1
            invalidate()
            if (i >= 0) onSelect?.onSelect(i)
            return true
        }
    })

    fun setItems(list: List<String>, notes: List<String> = emptyList()) {
        items = list
        this.notes = notes
        offset = 0f
        scroller.forceFinished(true)
        pressedIndex = -1
        relayout()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        relayout()
    }

    private fun note(i: Int): String = notes.getOrNull(i) ?: ""

    /** The width of candidate [i]'s text and note. */
    private fun contentWidth(i: Int): Float {
        val n = note(i)
        return textPaint.measureText(items[i]) + if (n.isEmpty()) 0f else noteGap + notePaint.measureText(n)
    }

    private fun relayout() {
        cells.clear()
        content = 0f
        if (width == 0 || height == 0) return
        if (horizontal) {
            var x = 0f
            val minW = theme.dp(44f)
            for (i in items.indices) {
                val w = maxOf(contentWidth(i) + 2 * cellPadding, minW)
                cells.add(RectF(x, 0f, x + w, height.toFloat()))
                x += w
            }
            content = x
        } else {
            // Pack cells into rows; each row's cells are stretched to fill the width.
            val minW = width / 5f
            var y = 0f
            var row = ArrayList<Pair<Int, Float>>()
            fun flush() {
                if (row.isEmpty()) return
                val used = row.sumOf { it.second.toDouble() }.toFloat()
                val extra = (width - used) / row.size
                var x = 0f
                for ((index, w) in row) {
                    val cw = w + extra
                    cells[index].set(x, y, x + cw, y + gridRowHeight)
                    x += cw
                }
                y += gridRowHeight
                row = ArrayList()
            }
            var rowWidth = 0f
            for (i in items.indices) {
                val w = maxOf(contentWidth(i) + 2 * cellPadding, minW).coerceAtMost(width.toFloat())
                if (rowWidth + w > width) {
                    flush()
                    rowWidth = 0f
                }
                cells.add(RectF())
                row.add(cells.lastIndex to w)
                rowWidth += w
            }
            flush()
            content = y
        }
    }

    private fun maxOffset(): Float = maxOf(0f, content - if (horizontal) width else height)

    private fun scrollTo(value: Float) {
        offset = value.coerceIn(0f, maxOffset())
        invalidate()
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            offset = (if (horizontal) scroller.currX else scroller.currY).toFloat().coerceIn(0f, maxOffset())
            postInvalidateOnAnimation()
        }
    }

    private fun indexAt(x: Float, y: Float): Int {
        val cx = if (horizontal) x + offset else x
        val cy = if (horizontal) y else y + offset
        return cells.indexOfFirst { it.contains(cx, cy) }
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        if (horizontal) canvas.translate(-offset, 0f) else canvas.translate(0f, -offset)
        val visibleStart = offset
        val visibleEnd = offset + if (horizontal) width else height
        val baselineShift = -(textPaint.descent() + textPaint.ascent()) / 2
        fillPaint.color = theme.divider
        for ((i, r) in cells.withIndex()) {
            val start = if (horizontal) r.left else r.top
            val end = if (horizontal) r.right else r.bottom
            if (end < visibleStart || start > visibleEnd) continue
            if (i == pressedIndex) {
                fillPaint.color = theme.pressedKey
                canvas.drawRect(r, fillPaint)
                fillPaint.color = theme.divider
            }
            textPaint.color = if (i == 0) theme.accent else theme.text
            val n = note(i)
            if (n.isEmpty()) {
                canvas.drawText(items[i], r.centerX(), r.centerY() + baselineShift, textPaint)
            } else {
                // The text and its note, centred together.
                val textWidth = textPaint.measureText(items[i])
                val left = r.centerX() - contentWidth(i) / 2
                canvas.drawText(items[i], left + textWidth / 2, r.centerY() + baselineShift, textPaint)
                notePaint.color = theme.secondaryText
                canvas.drawText(n, left + textWidth + noteGap, r.centerY() + baselineShift, notePaint)
            }
            if (!horizontal) {
                canvas.drawRect(r.left, r.bottom - 1f, r.right, r.bottom, fillPaint)
                canvas.drawRect(r.right - 1f, r.top + theme.dp(12f), r.right, r.bottom - theme.dp(12f), fillPaint)
            }
        }
        canvas.restore()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val handled = detector.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (pressedIndex != -1) {
                pressedIndex = -1
                invalidate()
            }
        }
        return handled || super.onTouchEvent(event)
    }
}
