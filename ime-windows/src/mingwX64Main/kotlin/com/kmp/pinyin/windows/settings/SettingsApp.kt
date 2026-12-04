package com.kmp.pinyin.windows.settings

import com.kmp.pinyin.windows.BindingGroup
import com.kmp.pinyin.windows.BindingKind
import com.kmp.pinyin.windows.ImeOption
import com.kmp.pinyin.windows.KeyAction
import com.kmp.pinyin.windows.KeyBindings
import com.kmp.pinyin.windows.KeyNames
import com.kmp.pinyin.windows.KeySettings
import com.kmp.pinyin.windows.guarded
import com.kmp.pinyin.windows.userDataDirectory
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toKString
import kotlinx.cinterop.wcstr
import platform.windows.AdjustWindowRectEx
import platform.windows.BeginPaint
import platform.windows.BitBlt
import platform.windows.CreateCompatibleBitmap
import platform.windows.CreateCompatibleDC
import platform.windows.CreateFontW
import platform.windows.CreatePen
import platform.windows.CreateSolidBrush
import platform.windows.CreateWindowExW
import platform.windows.DT_CENTER
import platform.windows.DT_END_ELLIPSIS
import platform.windows.DT_LEFT
import platform.windows.DT_NOPREFIX
import platform.windows.DT_RIGHT
import platform.windows.DT_SINGLELINE
import platform.windows.DT_VCENTER
import platform.windows.DefWindowProcW
import platform.windows.DeleteDC
import platform.windows.DeleteObject
import platform.windows.DispatchMessageW
import platform.windows.DrawTextW
import platform.windows.EndPaint
import platform.windows.FillRect
import platform.windows.FindWindowW
import platform.windows.GetDC
import platform.windows.GetDeviceCaps
import platform.windows.GetMessageW
import platform.windows.GetModuleFileNameW
import platform.windows.GetModuleHandleW
import platform.windows.GetStockObject
import platform.windows.GetSystemMetrics
import platform.windows.GetTextExtentPoint32W
import platform.windows.HDC
import platform.windows.HFONT
import platform.windows.HTCLIENT
import platform.windows.HWND
import platform.windows.IDC_ARROW
import platform.windows.IDC_HAND
import platform.windows.IMAGE_ICON
import platform.windows.ImmDisableIME
import platform.windows.ImmDisableTextFrameService
import platform.windows.InvalidateRect
import platform.windows.LOGPIXELSY
import platform.windows.LPARAM
import platform.windows.LRESULT
import platform.windows.LR_DEFAULTSIZE
import platform.windows.LR_LOADFROMFILE
import platform.windows.LoadCursorW
import platform.windows.LoadImageW
import platform.windows.MSG
import platform.windows.NULL_BRUSH
import platform.windows.NULL_PEN
import platform.windows.PAINTSTRUCT
import platform.windows.PS_SOLID
import platform.windows.PostQuitMessage
import platform.windows.RECT
import platform.windows.RegisterClassExW
import platform.windows.ReleaseDC
import platform.windows.RoundRect
import platform.windows.SIZE
import platform.windows.SM_CXSCREEN
import platform.windows.SM_CXSMICON
import platform.windows.SM_CYSCREEN
import platform.windows.SM_CYSMICON
import platform.windows.SRCCOPY
import platform.windows.SW_RESTORE
import platform.windows.SW_SHOW
import platform.windows.SW_SHOWNORMAL
import platform.windows.SelectObject
import platform.windows.SetBkMode
import platform.windows.SetCursor
import platform.windows.SetForegroundWindow
import platform.windows.SetProcessDPIAware
import platform.windows.SetTextColor
import platform.windows.ShellExecuteW
import platform.windows.ShowWindow
import platform.windows.TME_LEAVE
import platform.windows.TRACKMOUSEEVENT
import platform.windows.TRANSPARENT
import platform.windows.TrackMouseEvent
import platform.windows.TranslateMessage
import platform.windows.UINT
import platform.windows.UpdateWindow
import platform.windows.VK_BACK
import platform.windows.VK_CAPITAL
import platform.windows.VK_CONTROL
import platform.windows.VK_DELETE
import platform.windows.VK_ESCAPE
import platform.windows.VK_LWIN
import platform.windows.VK_MENU
import platform.windows.VK_OEM_MINUS
import platform.windows.VK_RETURN
import platform.windows.VK_RWIN
import platform.windows.VK_SHIFT
import platform.windows.VK_SPACE
import platform.windows.VK_TAB
import platform.windows.WA_INACTIVE
import platform.windows.WCHARVar
import platform.windows.WM_ACTIVATE
import platform.windows.WM_DESTROY
import platform.windows.WM_ERASEBKGND
import platform.windows.WM_KEYDOWN
import platform.windows.WM_LBUTTONDOWN
import platform.windows.WM_MOUSELEAVE
import platform.windows.WM_MOUSEMOVE
import platform.windows.WM_PAINT
import platform.windows.WM_SETCURSOR
import platform.windows.WM_SYSKEYDOWN
import platform.windows.WM_SYSKEYUP
import platform.windows.WNDCLASSEXW
import platform.windows.WPARAM
import platform.windows.WS_CAPTION
import platform.windows.WS_MINIMIZEBOX
import platform.windows.WS_OVERLAPPED
import platform.windows.WS_SYSMENU
import kotlin.math.roundToInt

/**
 * KmpPinyinSettings.exe: the settings of the KMP 拼音 input method. 键位设置 changes the keys
 * the input method uses (tone keys, paging keys, modifier taps); 关于 says where things are.
 * Every change is saved at once to %APPDATA%\KmpPinyin\keys.ini, which the input method
 * re-reads within a second.
 */
fun main() {
    // Keys pressed here are captured as bindings: no input method (this one included) may eat them.
    ImmDisableTextFrameService(ALL_THREADS)
    ImmDisableIME(ALL_THREADS)
    SetProcessDPIAware()
    FindWindowW(CLASS_NAME, null)?.let { existing ->
        ShowWindow(existing, SW_RESTORE)
        SetForegroundWindow(existing)
        return
    }
    val window = SettingsWindow
    if (!window.create()) return
    memScoped {
        val msg = alloc<MSG>()
        while (GetMessageW(msg.ptr, null, 0u, 0u) > 0) {
            TranslateMessage(msg.ptr)
            DispatchMessageW(msg.ptr)
        }
    }
}

private const val ALL_THREADS = 0xFFFFFFFFu
private const val CLASS_NAME = "KmpPinyinSettingsWindow"

private fun rgb(r: Int, g: Int, b: Int): UInt = (r or (g shl 8) or (b shl 16)).toUInt()

private object Colors {
    val window = rgb(0xF3, 0xF3, 0xF3)
    val card = rgb(0xFF, 0xFF, 0xFF)
    val border = rgb(0xE3, 0xE3, 0xE3)
    val text = rgb(0x1F, 0x1F, 0x1F)
    val secondary = rgb(0x5F, 0x63, 0x68)
    val tertiary = rgb(0x9A, 0xA0, 0xA6)
    val accent = rgb(0x2F, 0x6F, 0xED)
    val accentSoft = rgb(0xE8, 0xF0, 0xFE)
    val selected = rgb(0xE6, 0xE6, 0xE6)
    val hover = rgb(0xEC, 0xEC, 0xEC)
    val control = rgb(0xFB, 0xFB, 0xFB)
    val controlHover = rgb(0xF0, 0xF0, 0xF0)
    val controlBorder = rgb(0xD0, 0xD0, 0xD0)
    val warning = rgb(0xC4, 0x2B, 0x1C)
    val white = rgb(0xFF, 0xFF, 0xFF)
}

/** Labels of the actions, and what each tone looks like (hāo …), or what a double tap does. */
private fun labelOf(a: KeyAction) = when (a) {
    KeyAction.TONE1 -> "阴平"
    KeyAction.TONE2 -> "阳平"
    KeyAction.TONE3 -> "上声"
    KeyAction.TONE4 -> "去声"
    KeyAction.TONE5 -> "轻声"
    KeyAction.PAGE_NEXT, KeyAction.JA_PAGE_NEXT -> "下一页"
    KeyAction.PAGE_PREV, KeyAction.JA_PAGE_PREV -> "上一页"
    KeyAction.TONE_POINT_LEFT, KeyAction.JA_POINT_LEFT -> "注音位左移"
    KeyAction.TONE_POINT_RIGHT, KeyAction.JA_POINT_RIGHT -> "注音位右移"
    KeyAction.JA_HIGH -> "高音键"
    KeyAction.JA_HIRAGANA -> "平假名"
    KeyAction.JA_KATAKANA -> "片假名"
    KeyAction.MODE_SWITCH -> "中 / 英切换"
    KeyAction.LANG_SWITCH -> "中 / 日切换"
}

private fun hintOf(a: KeyAction) = when (a) {
    KeyAction.TONE1 -> "hāo"
    KeyAction.TONE2 -> "háo"
    KeyAction.TONE3 -> "hǎo"
    KeyAction.TONE4 -> "hào"
    KeyAction.TONE5 -> "hao"
    KeyAction.TONE_POINT_LEFT -> "双击：到第一个音节"
    KeyAction.TONE_POINT_RIGHT -> "双击：到最后一个音节"
    KeyAction.JA_HIGH -> "はし：は ①　し ②"
    KeyAction.JA_POINT_LEFT -> "双击：到第一拍"
    KeyAction.JA_POINT_RIGHT -> "双击：到最后一拍"
    KeyAction.JA_HIRAGANA -> "ひらがな"
    KeyAction.JA_KATAKANA -> "カタカナ"
    KeyAction.MODE_SWITCH -> "输入中也可用"
    KeyAction.LANG_SWITCH -> "未在输入时"
    else -> ""
}

/** Labels of the options, and an example of what each does. */
private fun labelOf(o: ImeOption) = when (o) {
    ImeOption.TONE_SEPARATES -> "注音即分词"
}

private fun hintOf(o: ImeOption) = when (o) {
    ImeOption.TONE_SEPARATES -> "xi + 阴平 + an → xī'an"
}

/** Something on the page that reacts to the mouse. */
private sealed class Target {
    data class Nav(val page: Int) : Target()
    data class Option(val option: ImeOption, val on: Boolean) : Target()
    data class Chip(val action: KeyAction) : Target()
    data class Segment(val action: KeyAction, val vk: Int) : Target()
    data object Reset : Target()
    data object OpenFolder : Target()
}

private class Region(val target: Target, val l: Int, val t: Int, val r: Int, val b: Int) {
    fun contains(x: Int, y: Int) = x in l until r && y in t until b
}

private val windowProc = staticCFunction { hwnd: HWND?, msg: UINT, wParam: WPARAM, lParam: LPARAM ->
    guarded("settings wndProc", 0L) { SettingsWindow.handle(hwnd, msg, wParam, lParam) }
}

/** The settings window: drawn with GDI, laid out in 96-dpi units scaled to the screen. */
private object SettingsWindow {
    const val CLIENT_W = 760
    const val CLIENT_H = 700
    const val NAV_W = 200
    const val LEFT = 224
    const val RIGHT = CLIENT_W - 24
    const val ROW = 36
    const val PAGE_PINYIN = 0
    const val PAGE_JAPANESE = 1
    const val PAGE_SWITCH = 2
    const val PAGE_ABOUT = 3

    private var hwnd: HWND? = null
    private var scale = 1f
    private lateinit var fonts: Fonts

    private var page = PAGE_PINYIN
    private var bindings = KeyBindings.DEFAULT

    /** The action waiting for a key press, or null. */
    private var capturing: KeyAction? = null
    private var status = ""
    private var statusIsWarning = false

    private val regions = ArrayList<Region>()
    private var hovered: Target? = null
    private var trackingLeave = false

    private class Fonts(
        val body: HFONT?,
        val small: HFONT?,
        val section: HFONT?,
        val title: HFONT?,
        val heading: HFONT?,
        val key: HFONT?,
    )

    private fun px(v: Int) = (v * scale).roundToInt()

    private fun font(size: Int, weight: Int = 400, face: String = "Microsoft YaHei UI"): HFONT? = CreateFontW(
        -px(size), 0, 0, 0, weight, 0u, 0u, 0u, 1u /* DEFAULT_CHARSET */, 0u, 0u, 5u /* CLEARTYPE_QUALITY */, 0u, face,
    )

    fun create(): Boolean {
        val instance = GetModuleHandleW(null)
        val icon = exeDirectory()?.let { "$it\\KmpPinyin.ico" }
        val registered = memScoped {
            val wc = alloc<WNDCLASSEXW>()
            wc.cbSize = sizeOf<WNDCLASSEXW>().convert()
            wc.lpfnWndProc = windowProc
            wc.hInstance = instance
            wc.hCursor = LoadCursorW(null, IDC_ARROW)
            if (icon != null) {
                wc.hIcon = LoadImageW(null, icon.wcstr.ptr, IMAGE_ICON.convert(), 0, 0, (LR_LOADFROMFILE or LR_DEFAULTSIZE).convert())?.reinterpretAs()
                wc.hIconSm = LoadImageW(
                    null, icon.wcstr.ptr, IMAGE_ICON.convert(), GetSystemMetrics(SM_CXSMICON), GetSystemMetrics(SM_CYSMICON),
                    LR_LOADFROMFILE.convert(),
                )?.reinterpretAs()
            }
            wc.lpszClassName = CLASS_NAME.wcstr.ptr
            RegisterClassExW(wc.ptr).toInt() != 0
        }
        if (!registered) return false

        val dc = GetDC(null)
        scale = (if (dc != null) GetDeviceCaps(dc, LOGPIXELSY) else 96) / 96f
        if (dc != null) ReleaseDC(null, dc)
        fonts = Fonts(
            body = font(14),
            small = font(12),
            section = font(15, 600),
            title = font(19, 600),
            heading = font(24, 600),
            key = font(16, 400, "Consolas"),
        )
        bindings = KeySettings.load()
        status = if (KeySettings.path == null) "找不到 %APPDATA%，设置无法保存。" else DEFAULT_STATUS
        statusIsWarning = KeySettings.path == null

        val style = WS_OVERLAPPED or WS_CAPTION or WS_SYSMENU or WS_MINIMIZEBOX
        val (w, h) = memScoped {
            val rc = alloc<RECT>()
            rc.left = 0
            rc.top = 0
            rc.right = px(CLIENT_W)
            rc.bottom = px(CLIENT_H)
            AdjustWindowRectEx(rc.ptr, style.convert(), 0, 0u)
            (rc.right - rc.left) to (rc.bottom - rc.top)
        }
        val x = maxOf(0, (GetSystemMetrics(SM_CXSCREEN) - w) / 2)
        val y = maxOf(0, (GetSystemMetrics(SM_CYSCREEN) - h) / 2 - px(20))
        hwnd = CreateWindowExW(0u, CLASS_NAME, "KMP 拼音 设置", style.convert(), x, y, w, h, null, null, instance, null)
        val window = hwnd ?: return false
        ShowWindow(window, SW_SHOW)
        UpdateWindow(window)
        return true
    }

    fun handle(h: HWND?, msg: UINT, wParam: WPARAM, lParam: LPARAM): LRESULT {
        when (msg.toInt()) {
            WM_PAINT -> {
                paint(h!!)
                return 0
            }
            WM_ERASEBKGND -> return 1
            WM_DESTROY -> {
                PostQuitMessage(0)
                return 0
            }
            WM_MOUSEMOVE -> {
                if (!trackingLeave) memScoped {
                    val tme = alloc<TRACKMOUSEEVENT>()
                    tme.cbSize = sizeOf<TRACKMOUSEEVENT>().convert()
                    tme.dwFlags = TME_LEAVE.convert()
                    tme.hwndTrack = h
                    trackingLeave = TrackMouseEvent(tme.ptr) != 0
                }
                setHovered(hit(lParam))
                return 0
            }
            WM_MOUSELEAVE -> {
                trackingLeave = false
                setHovered(null)
                return 0
            }
            WM_SETCURSOR -> if ((lParam and 0xFFFF).toInt() == HTCLIENT && hovered != null) {
                SetCursor(LoadCursorW(null, IDC_HAND))
                return 1
            }
            WM_LBUTTONDOWN -> {
                click(hit(lParam))
                return 0
            }
            WM_KEYDOWN, WM_SYSKEYDOWN -> if (capturing != null) {
                onKey(wParam.toInt())
                return 0
            }
            // With a key being captured, Alt must not open the window menu.
            WM_SYSKEYUP -> if (capturing != null) return 0
            WM_ACTIVATE -> if ((wParam and 0xFFFFu).toInt() == WA_INACTIVE && capturing != null) {
                capturing = null
                status = DEFAULT_STATUS
                statusIsWarning = false
                invalidate()
            }
        }
        return DefWindowProcW(h, msg, wParam, lParam)
    }

    private fun invalidate() {
        hwnd?.let { InvalidateRect(it, null, 0) }
    }

    private fun hit(lParam: LPARAM): Target? {
        val x = ((lParam and 0xFFFF).toShort().toInt() / scale).toInt()
        val y = (((lParam shr 16) and 0xFFFF).toShort().toInt() / scale).toInt()
        return regions.lastOrNull { it.contains(x, y) }?.target
    }

    private fun setHovered(t: Target?) {
        if (t == hovered) return
        hovered = t
        invalidate()
    }

    private fun setStatus(text: String, warning: Boolean = false) {
        status = text
        statusIsWarning = warning
    }

    private fun click(t: Target?) {
        if (t !is Target.Chip) capturing = null
        when (t) {
            is Target.Nav -> {
                page = t.page
                setStatus(DEFAULT_STATUS)
            }
            is Target.Chip -> if (capturing == t.action) {
                capturing = null
                setStatus(DEFAULT_STATUS)
            } else {
                capturing = t.action
                setStatus("为「${labelOf(t.action)}」按下新的键；Backspace / Delete 清除，Esc 取消。")
            }
            is Target.Segment -> apply(t.action, t.vk)
            is Target.Option -> setOption(t.option, t.on)
            Target.Reset -> {
                if (save(KeyBindings.DEFAULT)) setStatus("已恢复默认键位。")
            }
            Target.OpenFolder -> userDataDirectory?.let {
                ShellExecuteW(hwnd, "open", it, null, null, SW_SHOWNORMAL)
            }
            null -> if (status != DEFAULT_STATUS && !statusIsWarning) setStatus(DEFAULT_STATUS)
        }
        invalidate()
    }

    /** A key pressed while [capturing]. */
    private fun onKey(vk: Int) {
        val action = capturing ?: return
        when {
            vk == VK_SHIFT || vk == VK_CONTROL || vk == VK_MENU || vk == VK_CAPITAL ||
                vk == VK_LWIN || vk == VK_RWIN || vk in 0xA0..0xA5 -> return // wait for the key itself
            vk == VK_ESCAPE -> {
                capturing = null
                setStatus("已取消。")
            }
            vk == VK_BACK || vk == VK_DELETE -> {
                capturing = null
                apply(action, 0)
            }
            KeyNames.isBindable(vk, action.group) -> {
                capturing = null
                apply(action, vk)
            }
            action.group == BindingGroup.JAPANESE_KEYS && KeyNames.isBindable(vk) ->
                setStatus("${describeRefused(vk)}在日语输入时是${if (vk == VK_OEM_MINUS) "长音 ー" else "声调型"}，请换一个键。", warning = true)
            else -> setStatus("${describeRefused(vk)}在输入时已有用途；请按标点键或 0。", warning = true)
        }
        invalidate()
    }

    private fun describeRefused(vk: Int): String = when (vk) {
        in 'A'.code..'Z'.code, in '0'.code..'9'.code -> "「${vk.toChar()}」"
        VK_OEM_MINUS -> "「-」"
        VK_SPACE -> "空格"
        VK_RETURN -> "回车"
        VK_TAB -> "Tab"
        0xDE -> "「'」"
        else -> "该键"
    }

    /** Binds [action] to [vk] (0 = none), saves, and says what changed. */
    private fun apply(action: KeyAction, vk: Int) {
        val old = bindings
        if (old[action] == vk) {
            setStatus("「${labelOf(action)}」已是 ${describe(action, vk)}。")
            return
        }
        val next = old.with(action, vk)
        val other = old.actionOf(vk, action.group)?.takeIf { it != action }
        if (!save(next)) return
        val swap = other?.let { "；「${labelOf(it)}」改为 ${describe(it, next[it])}" } ?: ""
        setStatus("「${labelOf(action)}」改为 ${describe(action, vk)}$swap。已保存。")
    }

    /** Turns [option] on or off, saves, and says so. */
    private fun setOption(option: ImeOption, on: Boolean) {
        val state = if (on) "开启" else "关闭"
        if (bindings[option] == on) {
            setStatus("「${labelOf(option)}」已是$state。")
            return
        }
        if (save(bindings.with(option, on))) setStatus("「${labelOf(option)}」已$state。已保存。")
    }

    private fun describe(action: KeyAction, vk: Int): String = when {
        vk == 0 -> "无"
        action.kind == BindingKind.TAP -> KeyNames.name(vk)
        action.kind == BindingKind.CAPS -> "${KeyNames.name(vk)} + Caps Lock"
        else -> "「${KeyNames.name(vk)}」"
    }

    private fun save(b: KeyBindings): Boolean {
        if (!KeySettings.save(b)) {
            setStatus("无法保存设置文件 ${KeySettings.path ?: ""}", warning = true)
            return false
        }
        bindings = b
        return true
    }

    // ---- Drawing ------------------------------------------------------------------------

    private fun paint(h: HWND) = memScoped {
        val ps = alloc<PAINTSTRUCT>()
        val dc = BeginPaint(h, ps.ptr) ?: return@memScoped
        val w = px(CLIENT_W)
        val hh = px(CLIENT_H)
        val mem = CreateCompatibleDC(dc)!!
        val bmp = CreateCompatibleBitmap(dc, w, hh)
        val oldBmp = SelectObject(mem, bmp)
        SetBkMode(mem, TRANSPARENT)
        draw(mem)
        BitBlt(dc, 0, 0, w, hh, mem, 0, 0, SRCCOPY.convert())
        SelectObject(mem, oldBmp)
        DeleteObject(bmp)
        DeleteDC(mem)
        EndPaint(h, ps.ptr)
    }

    private fun fill(dc: HDC, l: Int, t: Int, r: Int, b: Int, color: UInt) = memScoped {
        val rc = alloc<RECT>()
        rc.left = px(l)
        rc.top = px(t)
        rc.right = px(r)
        rc.bottom = px(b)
        val brush = CreateSolidBrush(color)
        FillRect(dc, rc.ptr, brush)
        DeleteObject(brush)
    }

    /** A rounded rectangle filled with [color] (null: not filled), with a [border] line (null: none). */
    private fun round(dc: HDC, l: Int, t: Int, r: Int, b: Int, radius: Int, color: UInt?, border: UInt?, borderWidth: Int = 1) {
        val pen = if (border != null) CreatePen(PS_SOLID, maxOf(1, px(borderWidth)), border) else null
        val brush = if (color != null) CreateSolidBrush(color) else null
        val oldPen = SelectObject(dc, pen ?: GetStockObject(NULL_PEN))
        val oldBrush = SelectObject(dc, brush ?: GetStockObject(NULL_BRUSH))
        // Without a pen the shape stops a pixel short on the right and bottom.
        val extra = if (pen == null) 1 else 0
        RoundRect(dc, px(l), px(t), px(r) + extra, px(b) + extra, px(radius * 2), px(radius * 2))
        SelectObject(dc, oldPen)
        SelectObject(dc, oldBrush)
        pen?.let { DeleteObject(it) }
        brush?.let { DeleteObject(it) }
    }

    private fun text(dc: HDC, s: String, l: Int, t: Int, r: Int, b: Int, font: HFONT?, color: UInt, align: UInt = DT_LEFT.toUInt()) =
        memScoped {
            val rc = alloc<RECT>()
            rc.left = px(l)
            rc.top = px(t)
            rc.right = px(r)
            rc.bottom = px(b)
            SelectObject(dc, font)
            SetTextColor(dc, color)
            DrawTextW(dc, s, -1, rc.ptr, align or (DT_SINGLELINE or DT_VCENTER or DT_NOPREFIX or DT_END_ELLIPSIS).toUInt())
        }

    /** Width of [s] in 96-dpi units. */
    private fun width(dc: HDC, s: String, font: HFONT?): Int = memScoped {
        SelectObject(dc, font)
        val size = alloc<SIZE>()
        GetTextExtentPoint32W(dc, s, s.length, size.ptr)
        (size.cx / scale).roundToInt()
    }

    private fun draw(dc: HDC) {
        regions.clear()
        fill(dc, 0, 0, CLIENT_W, CLIENT_H, Colors.window)
        text(dc, "KMP 拼音", 24, 16, NAV_W, 52, fonts.title, Colors.text)
        navItem(dc, PAGE_PINYIN, "拼音键位", 64)
        navItem(dc, PAGE_JAPANESE, "日语键位", 104)
        navItem(dc, PAGE_SWITCH, "切换键", 144)
        navItem(dc, PAGE_ABOUT, "关于", 184)
        when (page) {
            PAGE_PINYIN -> drawPinyinKeys(dc)
            PAGE_JAPANESE -> drawJapaneseKeys(dc)
            PAGE_SWITCH -> drawSwitchKeys(dc)
            else -> drawAbout(dc)
        }
    }

    private fun navItem(dc: HDC, index: Int, label: String, top: Int) {
        val target = Target.Nav(index)
        val bottom = top + 36
        when {
            page == index -> round(dc, 12, top, NAV_W - 12, bottom, 4, Colors.selected, null)
            hovered == target -> round(dc, 12, top, NAV_W - 12, bottom, 4, Colors.hover, null)
        }
        if (page == index) round(dc, 12, top + 10, 15, bottom - 10, 1, Colors.accent, null)
        text(dc, label, 28, top, NAV_W - 12, bottom, fonts.body, Colors.text)
        regions.add(Region(target, 12, top, NAV_W - 12, bottom))
    }

    private fun heading(dc: HDC, title: String, subtitle: String) {
        text(dc, title, LEFT, 12, RIGHT, 50, fonts.heading, Colors.text)
        text(dc, subtitle, LEFT, 50, RIGHT, 72, fonts.small, Colors.secondary)
    }

    /** 拼音键位: the keys while pinyin is being typed (中). */
    private fun drawPinyinKeys(dc: HDC) {
        heading(dc, "拼音键位", "输入拼音时的按键。改动即时保存，正在使用的输入法一秒内生效。")
        var y = 80
        y = card(dc, y, "注音键", "输入拼音时按下；按住 Shift 同样有效", KeyAction.entries.filter { it in KeyAction.TONE1..KeyAction.TONE5 }) + 10
        y = card(dc, y, "翻页", "PgUp / PgDn、↑ / ↓ 始终可用", listOf(KeyAction.PAGE_NEXT, KeyAction.PAGE_PREV)) + 10
        y = card(dc, y, "注音位", "单击修饰键：单独按下再松开", listOf(KeyAction.TONE_POINT_LEFT, KeyAction.TONE_POINT_RIGHT)) + 10
        y = optionCard(dc, y, "选项", "全拼输入", listOf(ImeOption.TONE_SEPARATES)) + 12
        footer(dc, y)
    }

    /** 日语键位: the keys while Japanese is being typed (日), and the keys it has for good. */
    private fun drawJapaneseKeys(dc: HDC) {
        heading(dc, "日语键位", "输入日语（罗马字）时的按键。高音键标出注音位所在的拍为最后一个高音拍。")
        var y = 80
        y = card(
            dc, y, "高音键与翻页", "输入日语时按下；高音键按住 Shift 同样有效",
            listOf(KeyAction.JA_HIGH, KeyAction.JA_PAGE_NEXT, KeyAction.JA_PAGE_PREV),
        ) + 10
        y = card(dc, y, "注音位", "单击修饰键：单独按下再松开", listOf(KeyAction.JA_POINT_LEFT, KeyAction.JA_POINT_RIGHT)) + 10
        y = card(dc, y, "假名", "按住修饰键再按 Caps Lock；未在日语时也切到日语", listOf(KeyAction.JA_HIRAGANA, KeyAction.JA_KATAKANA)) + 10
        y = infoCard(
            dc, y, "固定键", "不可更改",
            listOf(
                "0 – 9" to "声调型：先按 1 再按 2 为 12 型",
                "-" to "长音 ー",
                "'" to "结束 n：kon'i → こんい",
            ),
        ) + 12
        footer(dc, y)
    }

    /** 切换键: the taps that switch the language, for both keyboards. */
    private fun drawSwitchKeys(dc: HDC) {
        heading(dc, "切换键", "拼音与日语共用。输入时，同一修饰键若也是注音位键，则先移动注音位。")
        var y = 80
        y = card(dc, y, "切换", "单击修饰键：单独按下再松开", listOf(KeyAction.MODE_SWITCH, KeyAction.LANG_SWITCH)) + 12
        footer(dc, y)
    }

    /** A card of on/off options; returns its bottom. */
    private fun optionCard(dc: HDC, top: Int, title: String, caption: String, options: List<ImeOption>): Int {
        val bottom = top + ROW + options.size * ROW + 6
        round(dc, LEFT, top, RIGHT, bottom, 6, Colors.card, Colors.border)
        text(dc, title, LEFT + 16, top, RIGHT - 16, top + ROW, fonts.section, Colors.text)
        text(dc, caption, LEFT + 16, top, RIGHT - 16, top + ROW, fonts.small, Colors.tertiary, DT_RIGHT.toUInt())
        for ((i, option) in options.withIndex()) {
            val rowTop = top + ROW + i * ROW
            fill(dc, LEFT + 16, rowTop, RIGHT - 16, rowTop + 1, Colors.border)
            val label = labelOf(option)
            text(dc, label, LEFT + 16, rowTop, RIGHT - 160, rowTop + ROW, fonts.body, Colors.text)
            val x = LEFT + 16 + width(dc, label, fonts.body) + 14
            text(dc, hintOf(option), x, rowTop, RIGHT - 160, rowTop + ROW, fonts.small, Colors.tertiary)
            toggle(dc, option, rowTop)
        }
        return bottom
    }

    /** 开 | 关 for an option. */
    private fun toggle(dc: HDC, option: ImeOption, rowTop: Int) {
        val w = 56
        val r = RIGHT - 16
        val l = r - w * 2
        val t = rowTop + 4
        val b = rowTop + ROW - 4
        round(dc, l, t, r, b, 4, Colors.control, Colors.controlBorder)
        val current = bindings[option]
        for ((i, on) in listOf(true, false).withIndex()) {
            val target = Target.Option(option, on)
            val sl = l + i * w
            val sr = sl + w
            when {
                on == current -> round(dc, sl, t, sr, b, 4, Colors.accent, null)
                hovered == target -> round(dc, sl + 1, t + 1, sr - 1, b - 1, 3, Colors.controlHover, null)
            }
            text(dc, if (on) "开" else "关", sl, t, sr, b, fonts.body, if (on == current) Colors.white else Colors.text, DT_CENTER.toUInt())
            regions.add(Region(target, sl, t, sr, b))
        }
    }

    /** The status line and 恢复默认 (all the keys of every page). */
    private fun footer(dc: HDC, y: Int) {
        text(dc, status, LEFT + 2, y, RIGHT - 120, y + 32, fonts.small, if (statusIsWarning) Colors.warning else Colors.secondary)
        button(dc, Target.Reset, "恢复默认", RIGHT - 104, y, RIGHT, y + 32)
    }

    /** A card of fixed keys: the key, and what it does. Returns its bottom. */
    private fun infoCard(dc: HDC, top: Int, title: String, caption: String, rows: List<Pair<String, String>>): Int {
        val bottom = top + ROW + rows.size * ROW + 6
        round(dc, LEFT, top, RIGHT, bottom, 6, Colors.card, Colors.border)
        text(dc, title, LEFT + 16, top, RIGHT - 16, top + ROW, fonts.section, Colors.text)
        text(dc, caption, LEFT + 16, top, RIGHT - 16, top + ROW, fonts.small, Colors.tertiary, DT_RIGHT.toUInt())
        for ((i, row) in rows.withIndex()) {
            val rowTop = top + ROW + i * ROW
            fill(dc, LEFT + 16, rowTop, RIGHT - 16, rowTop + 1, Colors.border)
            text(dc, row.second, LEFT + 16, rowTop, RIGHT - 160, rowTop + ROW, fonts.body, Colors.text)
            text(dc, row.first, RIGHT - 148, rowTop, RIGHT - 16, rowTop + ROW, fonts.key, Colors.secondary, DT_CENTER.toUInt())
        }
        return bottom
    }

    /** A card of rows, one per action; returns its bottom. */
    private fun card(dc: HDC, top: Int, title: String, caption: String, actions: List<KeyAction>): Int {
        val bottom = top + ROW + actions.size * ROW + 6
        round(dc, LEFT, top, RIGHT, bottom, 6, Colors.card, Colors.border)
        text(dc, title, LEFT + 16, top, RIGHT - 16, top + ROW, fonts.section, Colors.text)
        text(dc, caption, LEFT + 16, top, RIGHT - 16, top + ROW, fonts.small, Colors.tertiary, DT_RIGHT.toUInt())
        for ((i, action) in actions.withIndex()) {
            val rowTop = top + ROW + i * ROW
            fill(dc, LEFT + 16, rowTop, RIGHT - 16, rowTop + 1, Colors.border)
            val label = labelOf(action)
            text(dc, label, LEFT + 16, rowTop, RIGHT - 260, rowTop + ROW, fonts.body, Colors.text)
            val hint = hintOf(action)
            if (hint.isNotEmpty()) {
                val x = LEFT + 16 + width(dc, label, fonts.body) + 14
                text(dc, hint, x, rowTop, RIGHT - 260, rowTop + ROW, fonts.small, Colors.tertiary)
            }
            if (action.kind == BindingKind.KEY) chip(dc, action, rowTop) else segments(dc, action, rowTop)
        }
        return bottom
    }

    /** The key of a tone or paging action; click it, then press a key. */
    private fun chip(dc: HDC, action: KeyAction, rowTop: Int) {
        val target = Target.Chip(action)
        val r = RIGHT - 16
        val l = r - 132
        val t = rowTop + 4
        val b = rowTop + ROW - 4
        val vk = bindings[action]
        when {
            capturing == action -> {
                round(dc, l, t, r, b, 4, Colors.accentSoft, Colors.accent, 2)
                text(dc, "请按键…", l, t, r, b, fonts.body, Colors.accent, DT_CENTER.toUInt())
            }
            else -> {
                round(dc, l, t, r, b, 4, if (hovered == target) Colors.controlHover else Colors.control, Colors.controlBorder)
                if (vk == 0) {
                    text(dc, "无", l, t, r, b, fonts.body, Colors.tertiary, DT_CENTER.toUInt())
                } else {
                    // Tone keys and the high-pitch key work with Shift too: show both characters.
                    val name = if (action.withShift) KeyNames.withShifted(vk) else KeyNames.name(vk)
                    text(dc, name, l, t, r, b, fonts.key, Colors.text, DT_CENTER.toUInt())
                }
            }
        }
        regions.add(Region(target, l, t, r, b))
    }

    /** Shift | Ctrl | Alt | 无 for a modifier-tap action. */
    private fun segments(dc: HDC, action: KeyAction, rowTop: Int) {
        val options = KeyNames.MODIFIERS + (0 to "无")
        val w = 56
        val r = RIGHT - 16
        val l = r - w * options.size
        val t = rowTop + 4
        val b = rowTop + ROW - 4
        round(dc, l, t, r, b, 4, Colors.control, Colors.controlBorder)
        val current = bindings[action]
        for ((i, option) in options.withIndex()) {
            val (vk, name) = option
            val target = Target.Segment(action, vk)
            val sl = l + i * w
            val sr = sl + w
            when {
                vk == current -> round(dc, sl, t, sr, b, 4, Colors.accent, null)
                hovered == target -> round(dc, sl + 1, t + 1, sr - 1, b - 1, 3, Colors.controlHover, null)
            }
            if (i > 0 && vk != current && options[i - 1].first != current) {
                fill(dc, sl, t + 6, sl + 1, b - 6, Colors.controlBorder)
            }
            val color = when {
                vk == current -> Colors.white
                vk == 0 -> Colors.secondary
                else -> Colors.text
            }
            text(dc, name, sl, t, sr, b, fonts.body, color, DT_CENTER.toUInt())
            regions.add(Region(target, sl, t, sr, b))
        }
    }

    private fun button(dc: HDC, target: Target, label: String, l: Int, t: Int, r: Int, b: Int) {
        round(dc, l, t, r, b, 4, if (hovered == target) Colors.controlHover else Colors.control, Colors.controlBorder)
        text(dc, label, l, t, r, b, fonts.body, Colors.text, DT_CENTER.toUInt())
        regions.add(Region(target, l, t, r, b))
    }

    private fun drawAbout(dc: HDC) {
        heading(dc, "关于", "KMP 拼音输入法")
        val top = 80
        val dir = userDataDirectory ?: "（找不到 %APPDATA%）"
        val lines = listOf(
            "输入法" to "TSF 文本服务；转换引擎由 Kotlin/Native 编译（Kotlin Multiplatform）",
            "设置文件" to (KeySettings.path ?: dir),
            "用户词频" to "$dir\\user_dict.txt、user_dict_ja.txt",
            "读音数据" to "mozillazg/pinyin-data、phrase-pinyin-data（MIT 许可）",
            "日语数据" to "JMdict（EDRDG）、Kanjium、wordfreq（CC BY-SA 4.0）",
        )
        val bottom = top + 16 + lines.size * 44 + 52
        round(dc, LEFT, top, RIGHT, bottom, 6, Colors.card, Colors.border)
        for ((i, line) in lines.withIndex()) {
            val y = top + 12 + i * 44
            text(dc, line.first, LEFT + 16, y, RIGHT - 16, y + 20, fonts.small, Colors.tertiary)
            text(dc, line.second, LEFT + 16, y + 20, RIGHT - 16, y + 42, fonts.body, Colors.text)
        }
        button(dc, Target.OpenFolder, "打开设置文件夹", LEFT + 16, bottom - 48, LEFT + 156, bottom - 16)
    }

    private const val DEFAULT_STATUS = "点击按键框，再按下新的键。"
}

/** The folder of this executable (where the installer put KmpPinyin.ico). */
private fun exeDirectory(): String? = memScoped {
    val buf = allocArray<WCHARVar>(1024)
    val n = GetModuleFileNameW(null, buf, 1024u).toInt()
    if (n <= 0) null else buf.toKString().take(n).substringBeforeLast('\\')
}

@Suppress("NOTHING_TO_INLINE")
private inline fun <T : kotlinx.cinterop.CPointed> kotlinx.cinterop.CPointer<*>.reinterpretAs(): kotlinx.cinterop.CPointer<T> =
    kotlinx.cinterop.interpretCPointer(this.rawValue)!!
