package com.kmp.pinyin.windows

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.alloc
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.cValue
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toCPointer
import kotlinx.cinterop.toLong
import kotlinx.cinterop.wcstr
import platform.windows.BeginPaint
import platform.windows.BitBlt
import platform.windows.CreateCompatibleBitmap
import platform.windows.CreateCompatibleDC
import platform.windows.CreateFontW
import platform.windows.CreateSolidBrush
import platform.windows.CreateWindowExW
import platform.windows.DefWindowProcW
import platform.windows.DeleteDC
import platform.windows.DeleteObject
import platform.windows.DestroyWindow
import platform.windows.EndPaint
import platform.windows.FillRect
import platform.windows.GWLP_USERDATA
import platform.windows.GetDC
import platform.windows.GetDeviceCaps
import platform.windows.GetMonitorInfoW
import platform.windows.GetTextExtentPoint32W
import platform.windows.GetWindowLongPtrW
import platform.windows.HDC
import platform.windows.HFONT
import platform.windows.HWND
import platform.windows.HWND__
import platform.windows.IsWindowVisible
import platform.windows.KillTimer
import platform.windows.LOGPIXELSY
import platform.windows.MA_NOACTIVATE
import platform.windows.MONITORINFO
import platform.windows.MONITOR_DEFAULTTONEAREST
import platform.windows.MonitorFromPoint
import platform.windows.PAINTSTRUCT
import platform.windows.POINT
import platform.windows.RECT
import platform.windows.RegisterClassExW
import platform.windows.ReleaseDC
import platform.windows.SIZE
import platform.windows.SRCCOPY
import platform.windows.SWP_NOACTIVATE
import platform.windows.SWP_SHOWWINDOW
import platform.windows.SW_HIDE
import platform.windows.SelectObject
import platform.windows.SetBkMode
import platform.windows.SetTextColor
import platform.windows.SetTimer
import platform.windows.SetWindowLongPtrW
import platform.windows.SetWindowPos
import platform.windows.ShowWindow
import platform.windows.TRANSPARENT
import platform.windows.TextOutW
import platform.windows.UINT
import platform.windows.WM_ERASEBKGND
import platform.windows.WM_LBUTTONUP
import platform.windows.WM_MOUSEACTIVATE
import platform.windows.WM_PAINT
import platform.windows.WM_TIMER
import platform.windows.WNDCLASSEXW
import platform.windows.WPARAM
import platform.windows.LPARAM
import platform.windows.LRESULT
import platform.windows.WS_EX_NOACTIVATE
import platform.windows.WS_EX_TOOLWINDOW
import platform.windows.WS_EX_TOPMOST
import platform.windows.WS_POPUP

private const val CLASS_NAME = "KmpPinyinCandidateWindow"
private const val HIDE_TIMER: ULong = 1u

private fun rgb(r: Int, g: Int, b: Int): UInt = (r or (g shl 8) or (b shl 16)).toUInt()

private val HWND_TOPMOST: HWND = (-1L).toCPointer<HWND__>()!!

private val windowProc = staticCFunction { hwnd: HWND?, msg: UINT, wParam: WPARAM, lParam: LPARAM ->
    guarded("wndProc", 0L) { handleMessage(hwnd, msg, wParam, lParam) }
}

private fun handleMessage(hwnd: HWND?, msg: UINT, wParam: WPARAM, lParam: LPARAM): LRESULT {
    val window = GetWindowLongPtrW(hwnd, GWLP_USERDATA).takeIf { it != 0L }
        ?.toCPointer<kotlinx.cinterop.CPointed>()?.asStableRef<CandidateWindow>()?.get()
    return when (msg.toInt()) {
        WM_PAINT -> {
            window?.paint(hwnd!!)
            0L
        }
        WM_ERASEBKGND -> 1L
        WM_MOUSEACTIVATE -> MA_NOACTIVATE.toLong()
        WM_LBUTTONUP -> {
            val x = (lParam and 0xFFFF).toShort().toInt()
            val y = ((lParam shr 16) and 0xFFFF).toShort().toInt()
            window?.click(x, y)
            0L
        }
        WM_TIMER -> {
            KillTimer(hwnd, wParam)
            window?.onHideTimer()
            0L
        }
        else -> DefWindowProcW(hwnd, msg, wParam, lParam)
    }
}

private val windowClass: Boolean by lazy {
    memScoped {
        val wc = alloc<WNDCLASSEXW>()
        wc.cbSize = sizeOf<WNDCLASSEXW>().convert()
        wc.lpfnWndProc = windowProc
        wc.hInstance = dllModule.reinterpretInstance()
        wc.lpszClassName = CLASS_NAME.wcstr.ptr // copied into the class atom
        RegisterClassExW(wc.ptr).toInt() != 0
    }
}

@Suppress("NOTHING_TO_INLINE")
private inline fun platform.windows.HMODULE.reinterpretInstance(): platform.windows.HINSTANCE =
    kotlinx.cinterop.interpretCPointer(this.rawValue)!!

/**
 * The candidate popup: the composition (pinyin or kana) on top, one page of candidates below
 * (numbered for Chinese; with their accent types for Japanese). It never takes focus; clicking
 * a candidate reports its index on the page. Also used to flash the 中/日/英 mode indicator.
 */
internal class CandidateWindow(private val onClick: (indexOnPage: Int) -> Unit) {
    private val self = StableRef.create(this)
    private var hwnd: HWND? = null
    private var smallFont: HFONT? = null
    private var font: HFONT? = null
    private var scale = 1f

    private var composition = ""
    private var candidates: List<String> = emptyList()
    private var highlight = 0
    private var pageInfo = ""
    private var message: String? = null

    /** Part of [composition] to emphasise (the syllable being tone-marked), or null. */
    private var mark: IntRange? = null

    /** Small grey text after each candidate (Japanese: its accent types, ①②), or empty. */
    private var notes: List<String> = emptyList()

    /** Shown after the composition in the accent colour (Japanese: the accent type typed, ⑫). */
    private var hint = ""

    /** Whether candidates are numbered (digits pick them); in Japanese the digits are accent types. */
    private var numbered = true

    private fun label(i: Int, c: String) = if (numbered) "${i + 1}.$c" else c

    private fun note(i: Int) = notes.getOrNull(i) ?: ""
    private val cells = ArrayList<IntArray>() // left, top, right, bottom per candidate
    private var width = 0
    private var height = 0

    fun create() {
        if (hwnd != null || !windowClass) return
        hwnd = CreateWindowExW(
            (WS_EX_TOPMOST or WS_EX_TOOLWINDOW or WS_EX_NOACTIVATE).convert(),
            CLASS_NAME, "", WS_POPUP.convert(), 0, 0, 1, 1, null, null,
            dllModule.reinterpretInstance(), null,
        )
        val h = hwnd ?: return
        SetWindowLongPtrW(h, GWLP_USERDATA, self.asCPointer().toLong())
        val dc = GetDC(null)
        val dpi = if (dc != null) GetDeviceCaps(dc, LOGPIXELSY) else 96
        if (dc != null) ReleaseDC(null, dc)
        scale = dpi / 96f
        font = makeFont(20)
        smallFont = makeFont(15)
    }

    private fun makeFont(px: Int): HFONT? = CreateFontW(
        -(px * scale).toInt(), 0, 0, 0, 400, 0u, 0u, 0u, 1u /* DEFAULT_CHARSET */,
        0u, 0u, 5u /* CLEARTYPE_QUALITY */, 0u, "Microsoft YaHei UI",
    )

    fun destroy() {
        hwnd?.let {
            SetWindowLongPtrW(it, GWLP_USERDATA, 0)
            DestroyWindow(it)
        }
        hwnd = null
        font?.let { DeleteObject(it) }
        smallFont?.let { DeleteObject(it) }
        font = null
        smallFont = null
        self.dispose()
    }

    val isVisible: Boolean get() = hwnd?.let { IsWindowVisible(it) != 0 } == true

    /** Shows the composition and a candidate page below (or above) the text at [x],[bottom]/[top]. */
    fun show(
        composition: String,
        candidates: List<String>,
        highlight: Int,
        pageInfo: String,
        x: Int,
        top: Int,
        bottom: Int,
        mark: IntRange? = null,
        notes: List<String> = emptyList(),
        hint: String = "",
        numbered: Boolean = true,
    ) {
        val h = hwnd ?: return
        KillTimer(h, HIDE_TIMER)
        this.message = null
        this.composition = composition
        this.candidates = candidates
        this.notes = notes
        this.hint = hint
        this.numbered = numbered
        this.highlight = highlight
        this.pageInfo = pageInfo
        this.mark = mark?.takeIf { it.first >= 0 && it.last < composition.length && !it.isEmpty() }
        layout()
        place(x, top, bottom)
    }

    /** Flashes a short message (the input mode) for a moment. */
    fun flash(text: String, x: Int, top: Int, bottom: Int) {
        val h = hwnd ?: return
        message = text
        layout()
        place(x, top, bottom)
        SetTimer(h, HIDE_TIMER, 900u, null)
    }

    fun hide() {
        val h = hwnd ?: return
        KillTimer(h, HIDE_TIMER)
        ShowWindow(h, SW_HIDE)
    }

    fun onHideTimer() {
        if (message != null) {
            message = null
            hwnd?.let { ShowWindow(it, SW_HIDE) }
        }
    }

    private fun px(v: Int) = (v * scale).toInt()

    private fun measure(dc: HDC, f: HFONT?, text: String): Pair<Int, Int> = memScoped {
        SelectObject(dc, f)
        val size = alloc<SIZE>()
        GetTextExtentPoint32W(dc, text, text.length, size.ptr)
        size.cx to size.cy
    }

    private fun layout() {
        val dc = GetDC(hwnd) ?: return
        try {
            val pad = px(8)
            cells.clear()
            val msg = message
            if (msg != null) {
                val (w, h) = measure(dc, font, msg)
                width = w + pad * 4
                height = h + pad * 2
                return
            }
            var (cw, ch) = measure(dc, smallFont, composition.ifEmpty { " " })
            if (hint.isNotEmpty()) cw += px(8) + measure(dc, font, hint).first
            val lineTop = pad + ch + px(4)
            var x = pad
            var lineHeight = 0
            for ((i, c) in candidates.withIndex()) {
                var (w, h) = measure(dc, font, label(i, c))
                val n = note(i)
                if (n.isNotEmpty()) w += px(2) + measure(dc, smallFont, n).first
                cells.add(intArrayOf(x - px(4), lineTop - px(2), x + w + px(4), lineTop + h + px(2)))
                x += w + px(14)
                lineHeight = maxOf(lineHeight, h)
            }
            val (pw, _) = if (pageInfo.isEmpty()) 0 to 0 else measure(dc, smallFont, pageInfo)
            width = maxOf(cw + pad * 2, x + pw + pad)
            height = lineTop + maxOf(lineHeight, ch) + px(2) + pad
        } finally {
            ReleaseDC(hwnd, dc)
        }
    }

    private fun place(x: Int, top: Int, bottom: Int) {
        val h = hwnd ?: return
        var left = x
        var y = bottom + px(4)
        memScoped {
            val mi = alloc<MONITORINFO>()
            mi.cbSize = sizeOf<MONITORINFO>().convert()
            val mon = MonitorFromPoint(cValue<POINT> { this.x = x; this.y = bottom }, MONITOR_DEFAULTTONEAREST.convert())
            if (mon != null && GetMonitorInfoW(mon, mi.ptr) != 0) {
                val work = mi.rcWork
                if (left + width > work.right) left = work.right - width
                if (left < work.left) left = work.left
                if (y + height > work.bottom) y = top - height - px(4)
                if (y < work.top) y = work.top
            }
        }
        SetWindowPos(h, HWND_TOPMOST, left, y, width, height, (SWP_NOACTIVATE or SWP_SHOWWINDOW).convert())
        Log.d { "popup at $left,$y size ${width}x$height visible=$isVisible" }
        platform.windows.InvalidateRect(h, null, 0)
    }

    fun click(x: Int, y: Int) {
        if (message != null) return
        val i = cells.indexOfFirst { x >= it[0] && x < it[2] && y >= it[1] && y < it[3] }
        if (i >= 0) onClick(i)
    }

    fun paint(h: HWND) {
        memScoped {
            val ps = alloc<PAINTSTRUCT>()
            val dc = BeginPaint(h, ps.ptr) ?: return
            val mem = CreateCompatibleDC(dc)
            val bmp = CreateCompatibleBitmap(dc, width, height)
            val oldBmp = SelectObject(mem, bmp)
            draw(mem!!)
            BitBlt(dc, 0, 0, width, height, mem, 0, 0, SRCCOPY.convert())
            SelectObject(mem, oldBmp)
            DeleteObject(bmp)
            DeleteDC(mem)
            EndPaint(h, ps.ptr)
        }
    }

    private fun fill(dc: HDC, l: Int, t: Int, r: Int, b: Int, color: UInt) = memScoped {
        val rc = alloc<RECT>()
        rc.left = l
        rc.top = t
        rc.right = r
        rc.bottom = b
        val brush = CreateSolidBrush(color)
        FillRect(dc, rc.ptr, brush)
        DeleteObject(brush)
    }

    private fun text(dc: HDC, f: HFONT?, color: UInt, x: Int, y: Int, s: String) {
        SelectObject(dc, f)
        SetTextColor(dc, color)
        TextOutW(dc, x, y, s, s.length)
    }

    private fun draw(dc: HDC) {
        // Border + background.
        fill(dc, 0, 0, width, height, rgb(0xB8, 0xBE, 0xC8))
        fill(dc, 1, 1, width - 1, height - 1, rgb(0xFF, 0xFF, 0xFF))
        SetBkMode(dc, TRANSPARENT)
        val pad = px(8)
        val msg = message
        if (msg != null) {
            text(dc, font, rgb(0x2F, 0x6F, 0xED), pad * 2, pad, msg)
            return
        }
        val m = mark
        if (m == null) {
            text(dc, smallFont, rgb(0x5F, 0x63, 0x68), pad, pad, composition)
        } else {
            // Tone mode: the syllable being marked in the accent colour, underlined.
            val before = composition.substring(0, m.first)
            val marked = composition.substring(m.first, m.last + 1)
            val (bw, _) = measure(dc, smallFont, before)
            val (mw, mh) = measure(dc, smallFont, marked)
            text(dc, smallFont, rgb(0x5F, 0x63, 0x68), pad, pad, before)
            text(dc, smallFont, rgb(0x2F, 0x6F, 0xED), pad + bw, pad, marked)
            fill(dc, pad + bw, pad + mh, pad + bw + mw, pad + mh + maxOf(1, px(2)), rgb(0x2F, 0x6F, 0xED))
            text(dc, smallFont, rgb(0x5F, 0x63, 0x68), pad + bw + mw, pad, composition.substring(m.last + 1))
        }
        if (hint.isNotEmpty()) {
            // The accent type typed so far, right after the reading.
            val (cw, ch) = measure(dc, smallFont, composition)
            val (_, hh) = measure(dc, font, hint)
            text(dc, font, rgb(0x2F, 0x6F, 0xED), pad + cw + px(8), pad + (ch - hh) / 2, hint)
        }
        for ((i, c) in candidates.withIndex()) {
            val cell = cells[i]
            if (i == highlight) fill(dc, cell[0], cell[1], cell[2], cell[3], rgb(0xE3, 0xEC, 0xFD))
            val color = if (i == highlight) rgb(0x2F, 0x6F, 0xED) else rgb(0x1F, 0x1F, 0x1F)
            val l = label(i, c)
            text(dc, font, color, cell[0] + px(4), cell[1] + px(2), l)
            val n = note(i)
            if (n.isNotEmpty()) {
                val (lw, _) = measure(dc, font, l)
                val noteColor = if (i == highlight) rgb(0x6F, 0x9A, 0xF2) else rgb(0x9A, 0x9E, 0xA5)
                text(dc, smallFont, noteColor, cell[0] + px(4) + lw + px(2), cell[1] + px(6), n)
            }
        }
        if (pageInfo.isNotEmpty() && cells.isNotEmpty()) {
            val last = cells.last()
            text(dc, smallFont, rgb(0x9A, 0x9E, 0xA5), last[2] + px(8), last[1] + px(5), pageInfo)
        }
    }
}
