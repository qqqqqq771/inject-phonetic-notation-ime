package com.kmp.pinyin.windows

import com.kmp.pinyin.engine.ConversionSession
import com.kmp.pinyin.engine.PinyinSession
import com.kmp.pinyin.engine.japanese.AccentNotation
import com.kmp.pinyin.engine.japanese.JapaneseSession
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.invoke
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.value
import kotlinx.cinterop.wcstr
import platform.windows.ClientToScreen
import platform.windows.GUITHREADINFO
import platform.windows.GetGUIThreadInfo
import platform.windows.CallNextHookEx
import platform.windows.GetCurrentThreadId
import platform.windows.GetKeyState
import platform.windows.GetLastError
import platform.windows.HC_ACTION
import platform.windows.HHOOK
import platform.windows.LPARAM
import platform.windows.SetWindowsHookExW
import platform.windows.UnhookWindowsHookEx
import platform.windows.VK_LCONTROL
import platform.windows.VK_LMENU
import platform.windows.VK_LSHIFT
import platform.windows.VK_RCONTROL
import platform.windows.VK_RMENU
import platform.windows.VK_RSHIFT
import platform.windows.WH_KEYBOARD
import platform.windows.WH_MOUSE
import platform.windows.WM_LBUTTONDOWN
import platform.windows.WM_MBUTTONDOWN
import platform.windows.WM_MOUSEHWHEEL
import platform.windows.WM_MOUSEWHEEL
import platform.windows.WM_NCLBUTTONDOWN
import platform.windows.WM_NCMBUTTONDOWN
import platform.windows.WM_NCRBUTTONDOWN
import platform.windows.WM_NCXBUTTONDOWN
import platform.windows.WM_RBUTTONDOWN
import platform.windows.WM_XBUTTONDOWN
import platform.windows.WPARAM
import kotlin.native.concurrent.ThreadLocal
import platform.windows.POINT
import platform.windows.RECT
import platform.windows.VK_BACK
import platform.windows.VK_CAPITAL
import platform.windows.KEYEVENTF_KEYUP
import platform.windows.keybd_event
import platform.windows.VK_CONTROL
import platform.windows.VK_DELETE
import platform.windows.VK_DOWN
import platform.windows.VK_END
import platform.windows.VK_ESCAPE
import platform.windows.VK_HOME
import platform.windows.VK_LWIN
import platform.windows.VK_RWIN
import platform.windows.VK_LEFT
import platform.windows.VK_MENU
import platform.windows.VK_NEXT
import platform.windows.VK_NUMPAD0
import platform.windows.VK_NUMPAD1
import platform.windows.GetDoubleClickTime
import platform.windows.GetTickCount64
import platform.windows.VK_NUMPAD9
import platform.windows.VK_OEM_1
import platform.windows.VK_OEM_2
import platform.windows.VK_OEM_3
import platform.windows.VK_OEM_4
import platform.windows.VK_OEM_5
import platform.windows.VK_OEM_6
import platform.windows.VK_OEM_7
import platform.windows.VK_OEM_COMMA
import platform.windows.VK_OEM_MINUS
import platform.windows.VK_OEM_PERIOD
import platform.windows.VK_OEM_PLUS
import platform.windows.VK_PRIOR
import platform.windows.VK_RETURN
import platform.windows.VK_RIGHT
import platform.windows.VK_SHIFT
import platform.windows.VK_SPACE
import platform.windows.VK_TAB
import platform.windows.VK_UP
import tsf.ITfComposition
import tsf.ITfCompositionSink
import tsf.ITfCompositionSinkVtbl
import tsf.ITfContext
import tsf.ITfContextComposition
import tsf.ITfContextView
import tsf.ITfDocumentMgr
import tsf.ITfEditSession
import tsf.ITfEditSessionVtbl
import tsf.ITfInsertAtSelection
import tsf.ITfKeyEventSink
import tsf.ITfKeyEventSinkVtbl
import tsf.ITfKeystrokeMgr
import tsf.ITfRange
import tsf.ITfSource
import tsf.ITfTextInputProcessor
import tsf.ITfTextInputProcessorVtbl
import tsf.ITfThreadMgr
import tsf.ITfThreadMgrEventSink
import tsf.ITfThreadMgrEventSinkVtbl
import tsf.TF_AE_NONE
import tsf.TF_ANCHOR_END
import tsf.TF_ES_ASYNCDONTCARE
import tsf.TF_ES_READWRITE
import tsf.TF_ES_SYNC
import tsf.TF_IAS_QUERYONLY
import tsf.TF_SELECTION
import tsf.TF_ST_CORRECTION

private const val PAGE_SIZE = 7
private const val TF_INVALID_COOKIE = 0xFFFFFFFFu

/** The scan code of Caps Lock, for the press [TextService] makes to turn it back. */
private const val CAPS_LOCK_SCAN = 0x3A

/** What a key press does while Chinese or Japanese is typed. */
private sealed class Action {
    class Letter(val c: Char) : Action()
    object Separator : Action()
    object Backspace : Action()
    object Cancel : Action()
    object CommitRaw : Action()
    object SelectHighlighted : Action()
    class SelectOnPage(val index: Int) : Action()
    object PagePrev : Action()
    object PageNext : Action()
    object MoveLeft : Action()
    object MoveRight : Action()
    /** Commits the first candidate (if composing), then [text]; [text] null = a quote pair. */
    class Punct(val text: String?, val double: Boolean = false) : Action()
    /** Eaten without effect (keys that would move the caret inside a composition). */
    object Swallow : Action()

    /** Gives the syllable at the tone point [tone] (1–5), narrowing the candidates. */
    class Tone(val tone: Int) : Action()

    /** Japanese: adds [digit] to the accent type of the first word (1, then 2: ⑫). */
    class Accent(val digit: Int) : Action()

    /** Japanese: the high-pitch key (高音键), marking the mora at the point. */
    object High : Action()
}

private fun isModifier(vk: Int) = vk == VK_SHIFT || vk == VK_CONTROL || vk == VK_MENU

/** Some apps (WPF) pass TSF the side-specific codes (VK_LCONTROL, …): work on the generic ones. */
private fun genericVk(vk: Int) = when (vk) {
    VK_LSHIFT, VK_RSHIFT -> VK_SHIFT
    VK_LCONTROL, VK_RCONTROL -> VK_CONTROL
    VK_LMENU, VK_RMENU -> VK_MENU
    else -> vk
}

/** The text service of this UI thread, for [keyboardHookProc]. */
@ThreadLocal
private var hookService: TextService? = null

/**
 * A WH_KEYBOARD hook on the text service's own thread. It sees every key message, including
 * the ones apps never pass to TSF (WPF holds back all keys while Alt is down), so it is what
 * tells a lone Ctrl/Alt/Shift tap from a shortcut such as Ctrl+C or Alt+F, and what catches
 * Ctrl / Alt + Caps Lock (平假名 / 片假名), which it eats.
 */
private val keyboardHookProc = staticCFunction { code: Int, w: WPARAM, l: LPARAM ->
    val eat = code == HC_ACTION && guarded("keyboard hook", false) { hookService?.onRawKey(w.toInt(), l) ?: false }
    if (eat) 1L else CallNextHookEx(null, code, w, l)
}

/**
 * A WH_MOUSE hook on the same thread: a click or a wheel turn while a modifier is held makes
 * it part of a mouse gesture (Shift+click selects, Ctrl+wheel zooms), not a tap.
 */
private val mouseHookProc = staticCFunction { code: Int, w: WPARAM, l: LPARAM ->
    if (code == HC_ACTION) when (w.toInt()) {
        WM_LBUTTONDOWN, WM_RBUTTONDOWN, WM_MBUTTONDOWN, WM_XBUTTONDOWN, WM_MOUSEWHEEL, WM_MOUSEHWHEEL,
        WM_NCLBUTTONDOWN, WM_NCRBUTTONDOWN, WM_NCMBUTTONDOWN, WM_NCXBUTTONDOWN,
        -> guarded("mouse hook", Unit) { hookService?.cancelModifierTap() }
    }
    CallNextHookEx(null, code, w, l)
}

private fun keyDown(vk: Int) = GetKeyState(vk).toInt() < 0
private fun toggled(vk: Int) = (GetKeyState(vk).toInt() and 1) != 0

/** Chinese punctuation for a US-layout key, or null if the key is not punctuation. */
private fun punctuation(vk: Int, shift: Boolean): Action.Punct? {
    fun p(s: String) = Action.Punct(s)
    return when (vk) {
        VK_OEM_COMMA -> p(if (shift) "《" else "，")
        VK_OEM_PERIOD -> p(if (shift) "》" else "。")
        VK_OEM_2 -> p(if (shift) "？" else "、")
        VK_OEM_1 -> p(if (shift) "：" else "；")
        VK_OEM_7 -> Action.Punct(null, double = shift)
        VK_OEM_4 -> p(if (shift) "「" else "【")
        VK_OEM_6 -> p(if (shift) "」" else "】")
        VK_OEM_5 -> p(if (shift) "｜" else "、")
        VK_OEM_3 -> p(if (shift) "～" else "·")
        VK_OEM_MINUS -> if (shift) p("——") else null
        VK_OEM_PLUS -> if (shift) p("+") else null
        in 0x30..0x39 -> if (!shift) null else p(
            when (vk - 0x30) {
                1 -> "！"; 2 -> "@"; 3 -> "#"; 4 -> "￥"; 5 -> "%"
                6 -> "……"; 7 -> "&"; 8 -> "*"; 9 -> "（"; else -> "）"
            },
        )
        else -> null
    }
}

/** Japanese (full-width) punctuation for a US-layout key, or null if the key is not punctuation. */
private fun japanesePunctuation(vk: Int, shift: Boolean): Action.Punct? {
    fun p(s: String) = Action.Punct(s)
    return when (vk) {
        VK_OEM_COMMA -> p(if (shift) "＜" else "、")
        VK_OEM_PERIOD -> p(if (shift) "＞" else "。")
        VK_OEM_2 -> p(if (shift) "？" else "・")
        VK_OEM_1 -> p(if (shift) "：" else "；")
        VK_OEM_7 -> Action.Punct(null, double = shift)
        VK_OEM_4 -> p(if (shift) "『" else "「")
        VK_OEM_6 -> p(if (shift) "』" else "」")
        VK_OEM_5 -> p(if (shift) "｜" else "￥")
        VK_OEM_3 -> p(if (shift) "～" else "｀")
        VK_OEM_MINUS -> if (shift) p("＿") else null
        VK_OEM_PLUS -> if (shift) p("＋") else null
        in 0x30..0x39 -> if (!shift) null else p(
            when (vk - 0x30) {
                1 -> "！"; 2 -> "＠"; 3 -> "＃"; 4 -> "＄"; 5 -> "％"
                6 -> "＾"; 7 -> "＆"; 8 -> "＊"; 9 -> "（"; else -> "）"
            },
        )
        else -> null
    }
}

/**
 * The TSF text input processor: one per UI thread. It owns a [PinyinSession] on the shared
 * lexicon, and a [JapaneseSession] once Japanese is switched on (日), shows the input inline as
 * a TSF composition and the candidates in a popup.
 */
internal class TextService : ComObject() {
    private var threadMgr: CPointer<ITfThreadMgr>? = null
    private var clientId = 0u
    private var threadMgrSinkCookie = TF_INVALID_COOKIE
    private var keySinkAdvised = false

    private var session: PinyinSession? = null
    private var japaneseSession: JapaneseSession? = null

    /** The language typed: Japanese (日) or Chinese (中); [english] (英) passes keys on instead. */
    private var japanese = false
    private var english = false

    /** The session of the language typed. */
    private val active: ConversionSession? get() = if (japanese) japaneseSession else session

    /** The modifier (Shift/Ctrl/Alt) held with no other key so far, or 0: a tap acts on key-up. */
    private var loneModifier = 0
    private var keyboardHook: HHOOK? = null
    private var mouseHook: HHOOK? = null

    /** A key-up eaten in OnTestKeyUp, which OnKeyUp must report as eaten too. */
    private var eatenKeyUp = 0

    /** What OnKeyUp does for [eatenKeyUp]: move the tone point this way (-1/+1), or nothing (0). */
    private var eatenStep = 0

    // Ctrl / Alt + Caps Lock (平假名 / 片假名): the hook eats the Caps Lock key, but Windows has
    // turned Caps Lock on or off by then, so a press of our own (let through) turns it back.
    // Whether it was on is taken at the key before (the modifier): at the Caps Lock key-down
    // the hook already sees it turned.
    private var capsEaten = false
    private var capsWasOn = false
    private var capsBeforeKey = false
    private var capsOwnPresses = 0

    /** Alt was the Caps Lock combination's modifier: eat its key-up too, or the app's menu opens. */
    private var eatAltUp = false
    private var singleQuoteOpen = false
    private var doubleQuoteOpen = false

    private var composition: CPointer<ITfComposition>? = null
    private var compositionContext: CPointer<ITfContext>? = null
    private var window: CandidateWindow? = null

    // Display state, refreshed under the engine lock and rendered by the edit session.
    private val pendingCommit = StringBuilder()
    private var compositionText = ""
    private var pageTexts: List<String> = emptyList()
    private var pageNotes: List<String> = emptyList() // Japanese: the accent types of each candidate
    private var accentHint = "" // Japanese: the accent type typed (⑫)
    private var pageInfo = ""
    private var page = 0
    private var highlight = 0
    private var lastRect = intArrayOf(100, 100, 100, 120) // left, top, right, bottom

    // Tone marks (注音) narrow the candidates. The point (注音位) is what the tone keys mark:
    // a syllable of the pinyin, or in Japanese the mora the high-pitch key marks (the last
    // high one: は of はし gives ①). It is the last one (-1) unless modifier taps (Ctrl/Alt)
    // moved it. Which keys do what is the user's choice (键位设置): see KeySettings.
    // pointMark (where it is in the composition) is display state, like compositionText.
    private var pointIndex = -1
    private var pointMark: IntRange? = null

    /** The last modifier tap that moved the point, and when (a second one soon after is a double tap). */
    private var lastTapVk = 0
    private var lastTapTime = 0uL

    init {
        implement(Guids.IID_ITfTextInputProcessor, tipVtbl)
        implement(Guids.IID_ITfKeyEventSink, keySinkVtbl)
        implement(Guids.IID_ITfThreadMgrEventSink, threadMgrSinkVtbl)
        implement(Guids.IID_ITfCompositionSink, compositionSinkVtbl)
    }

    // ---- ITfTextInputProcessor ----------------------------------------------------------

    fun activate(ptim: CPointer<ITfThreadMgr>?, tid: UInt): Int {
        val tm = ptim ?: return E_POINTER
        Log.i("Activate tid=$tid")
        addRefCom(tm)
        threadMgr = tm
        clientId = tid

        queryCom<ITfKeystrokeMgr>(tm, Guids.IID_ITfKeystrokeMgr)?.use { km ->
            val hr = km.pointed.lpVtbl!!.pointed.AdviseKeyEventSink!!(km, tid, pointer(Guids.IID_ITfKeyEventSink), 1)
            keySinkAdvised = succeeded(hr)
            if (!keySinkAdvised) Log.e("AdviseKeyEventSink failed 0x${hr.toUInt().toString(16)}")
        }
        queryCom<ITfSource>(tm, Guids.IID_ITfSource)?.use { src ->
            memScoped {
                val cookie = alloc<UIntVar>()
                val hr = src.pointed.lpVtbl!!.pointed.AdviseSink!!(
                    src, Guids.IID_ITfThreadMgrEventSink.ptr,
                    pointer<ITfThreadMgrEventSink>(Guids.IID_ITfThreadMgrEventSink).reinterpret(), cookie.ptr,
                )
                threadMgrSinkCookie = if (succeeded(hr)) cookie.value else TF_INVALID_COOKIE
            }
        }
        session = EngineHost.newSession()
        hookService = this
        keyboardHook = SetWindowsHookExW(WH_KEYBOARD, keyboardHookProc, null, GetCurrentThreadId())
        if (keyboardHook == null) Log.e("SetWindowsHookEx failed ${GetLastError()}")
        mouseHook = SetWindowsHookExW(WH_MOUSE, mouseHookProc, null, GetCurrentThreadId())
        if (mouseHook == null) Log.e("SetWindowsHookEx(WH_MOUSE) failed ${GetLastError()}")
        window = CandidateWindow { index -> onCandidateClicked(index) }.also { it.create() }
        return S_OK
    }

    fun deactivate(): Int {
        Log.i("Deactivate")
        if (composition != null) {
            EngineHost.locked {
                active?.reset()
                refreshLocked()
            }
            requestEdit(compositionContext)
        }
        dropComposition()
        window?.destroy()
        window = null
        val tm = threadMgr
        if (tm != null) {
            if (keySinkAdvised) queryCom<ITfKeystrokeMgr>(tm, Guids.IID_ITfKeystrokeMgr)?.use { km ->
                km.pointed.lpVtbl!!.pointed.UnadviseKeyEventSink!!(km, clientId)
            }
            if (threadMgrSinkCookie != TF_INVALID_COOKIE) queryCom<ITfSource>(tm, Guids.IID_ITfSource)?.use { src ->
                src.pointed.lpVtbl!!.pointed.UnadviseSink!!(src, threadMgrSinkCookie)
            }
            releaseCom(tm)
        }
        keySinkAdvised = false
        threadMgrSinkCookie = TF_INVALID_COOKIE
        threadMgr = null
        keyboardHook?.let { UnhookWindowsHookEx(it) }
        keyboardHook = null
        mouseHook?.let { UnhookWindowsHookEx(it) }
        mouseHook = null
        if (hookService === this) hookService = null
        EngineHost.locked { EngineHost.saveLocked() }
        session = null
        japaneseSession = null
        return S_OK
    }

    // ---- ITfKeyEventSink -----------------------------------------------------------------

    fun onKeySinkFocus(foreground: Boolean) {
        if (!foreground) window?.hide()
    }

    fun testKeyDown(context: CPointer<ITfContext>?, rawVk: Int, lParam: Long): Boolean {
        val vk = genericVk(rawVk)
        // Also seen by the keyboard hook first (same result); apps like WPF never pass Alt here.
        trackModifier(vk, repeat = (lParam shr 30) and 1L != 0L)
        return EngineHost.locked { classify(vk) } != null
    }

    /**
     * A key message seen by the thread's keyboard hook, before the app or TSF handles it;
     * true eats it. Key-ups are for OnTestKeyUp/OnKeyUp, but for the Caps Lock combinations.
     */
    fun onRawKey(rawVk: Int, lParam: Long): Boolean {
        val vk = genericVk(rawVk)
        val up = (lParam shr 31) and 1L != 0L
        if (vk == VK_CAPITAL) {
            if (capsOwnPresses > 0) {
                capsOwnPresses--
                return false
            }
            if (up) {
                if (!capsEaten) return false
                capsEaten = false
                val on = toggled(VK_CAPITAL)
                Log.d { "Caps Lock combination done: Caps Lock was ${if (capsWasOn) "on" else "off"}, is ${if (on) "on" else "off"}" }
                if (on != capsWasOn) pressCapsLock()
                return true
            }
            if (capsEaten) return true // held down: the repeats
            val katakana = kanaCombination()
            if (katakana != null) {
                capsEaten = true
                capsWasOn = capsBeforeKey
                loneModifier = 0
                lastTapVk = 0
                if (keyDown(VK_MENU)) eatAltUp = true
                setKana(katakana)
                return true
            }
        }
        if (up) {
            if (vk == VK_MENU && eatAltUp) {
                eatAltUp = false
                return true
            }
            return false
        }
        if (vk != VK_CAPITAL) capsBeforeKey = toggled(VK_CAPITAL)
        trackModifier(vk, repeat = (lParam shr 30) and 1L != 0L)
        return false
    }

    /**
     * Whether the one modifier held makes Caps Lock 片假名 (true) or 平假名 (false), as
     * 日语键位 binds them; null when it is neither (or more than one is held).
     */
    private fun kanaCombination(): Boolean? {
        val held = KeyNames.MODIFIERS.map { it.first }.filter { keyDown(it) }
        if (held.size != 1) return null
        val keys = KeySettings.current()
        return when (held[0]) {
            keys[KeyAction.JA_KATAKANA] -> true
            keys[KeyAction.JA_HIRAGANA] -> false
            else -> null
        }
    }

    /** Presses Caps Lock once (turning it back), letting the press through the hook. */
    private fun pressCapsLock() {
        capsOwnPresses = 2
        keybd_event(VK_CAPITAL.convert(), CAPS_LOCK_SCAN.convert(), 0u, 0u)
        keybd_event(VK_CAPITAL.convert(), CAPS_LOCK_SCAN.convert(), KEYEVENTF_KEYUP.convert(), 0u)
    }

    /** A mouse click or wheel turn: the modifier held is not tapped alone. */
    fun cancelModifierTap() {
        loneModifier = 0
    }

    /** Keeps [loneModifier] up to date on a key-down; any other key ends a double tap. */
    private fun trackModifier(vk: Int, repeat: Boolean) {
        if (vk != lastTapVk) lastTapVk = 0
        if (!isModifier(vk)) {
            loneModifier = 0
            return
        }
        if (repeat) return
        val others = listOf(VK_SHIFT, VK_CONTROL, VK_MENU, VK_LWIN, VK_RWIN).filter { it != vk }
        loneModifier = if (others.any { keyDown(it) }) 0 else vk
    }

    fun keyDown(context: CPointer<ITfContext>?, rawVk: Int): Boolean {
        val vk = genericVk(rawVk)
        val handled = EngineHost.locked {
            val action = classify(vk) ?: return@locked false
            Log.d { "keyDown vk=0x${vk.toString(16)} ${action::class.simpleName} ctx=$context" }
            perform(action)
            refreshLocked()
            true
        }
        if (handled) requestEdit(context)
        return handled
    }

    /**
     * Key-up of a lone modifier (bindings from 键位设置; by default): while pinyin or Japanese
     * is being typed, Ctrl / Alt move the point (a syllable, a mora) left / right and are eaten
     * (no menu on Alt). Otherwise Shift toggles 中/英 and Ctrl 中/日, and the tap passes on
     * (Alt, if bound to one of those, is eaten). Any other tap is the application's.
     */
    fun testKeyUp(context: CPointer<ITfContext>?, rawVk: Int): Boolean {
        val vk = genericVk(rawVk)
        if (vk != loneModifier) return false
        loneModifier = 0
        Log.d { "lone modifier tap vk=0x${vk.toString(16)}" }
        val keys = KeySettings.current()
        val tap = pointTap(vk, keys)
        if (tap != null && tap.step != 0) {
            // Pinyin without a syllable yet ("v"), romaji without a kana ("k"): nothing to move.
            if (!tap.movable) return false
            eatenKeyUp = vk
            eatenStep = tap.step
            return true
        }
        when (vk) {
            keys[KeyAction.MODE_SWITCH] -> toggleMode(context)
            keys[KeyAction.LANG_SWITCH] -> toggleLanguage(context)
            else -> return false
        }
        if (vk == VK_MENU) {
            eatenKeyUp = vk
            eatenStep = 0
            return true
        }
        return false
    }

    private class PointTap(val step: Int, val movable: Boolean)

    /**
     * While pinyin or Japanese is being typed: how a tap of [vk] moves the point (-1 left, +1
     * right, 0 not at all: the keys of that keyboard), and whether there is a syllable or mora
     * to move over. Null when nothing is being typed.
     */
    private fun pointTap(vk: Int, keys: KeyBindings): PointTap? = EngineHost.locked {
        val s = active
        if (english || s == null || !s.isComposing) return@locked null
        val left = keys[if (japanese) KeyAction.JA_POINT_LEFT else KeyAction.TONE_POINT_LEFT]
        val right = keys[if (japanese) KeyAction.JA_POINT_RIGHT else KeyAction.TONE_POINT_RIGHT]
        PointTap(
            step = when (vk) {
                left -> -1
                right -> 1
                else -> 0
            },
            movable = pointCountLocked(s) > 0,
        )
    }

    fun keyUp(context: CPointer<ITfContext>?, rawVk: Int): Boolean {
        val vk = genericVk(rawVk)
        // An app may call OnKeyUp without OnTestKeyUp first.
        if (vk == loneModifier && !testKeyUp(context, rawVk)) return false
        if (vk != eatenKeyUp) return false
        eatenKeyUp = 0
        if (eatenStep != 0) movePoint(context, vk, eatenStep)
        return true
    }

    /** 中/英 (日/英): switching to English commits what is being typed as it is. */
    private fun toggleMode(context: CPointer<ITfContext>?) {
        if (session == null) return
        EngineHost.locked {
            english = !english
            val s = active
            if (english && s != null && s.isComposing) commit(s.commitRaw())
            refreshLocked()
        }
        requestEdit(context ?: compositionContext)
        flashMode()
    }

    /**
     * 中/日, from English too: what is being typed is committed as it is. The Japanese
     * dictionary is loaded the first time.
     */
    private fun toggleLanguage(context: CPointer<ITfContext>?) {
        if (session == null) return
        val ok = EngineHost.locked {
            if (!japanese && japaneseSession == null) japaneseSession = EngineHost.newJapaneseSessionLocked()
            if (!japanese && japaneseSession == null) return@locked false
            active?.let { if (it.isComposing) commit(it.commitRaw()) }
            japanese = !japanese
            english = false
            pointIndex = -1
            refreshLocked()
            true
        }
        requestEdit(context ?: compositionContext)
        flashMode(if (ok) null else "无日语词典")
    }

    /**
     * Ctrl / Alt + Caps Lock: Japanese input in hiragana or katakana (平假名 / 片假名), from 中
     * or 英 too. Pinyin being typed is committed as it is; kana being typed show in the new kana.
     */
    private fun setKana(katakana: Boolean) {
        if (session == null) return
        val ok = EngineHost.locked {
            if (japaneseSession == null) japaneseSession = EngineHost.newJapaneseSessionLocked()
            val js = japaneseSession ?: return@locked false
            if (!japanese) {
                session?.let { if (it.isComposing) commit(it.commitRaw()) }
                japanese = true
                pointIndex = -1
            }
            english = false
            js.katakana = katakana
            refreshLocked()
            true
        }
        requestEdit(compositionContext)
        flashMode(if (!ok) "无日语词典" else if (katakana) "ア" else "あ")
    }

    private fun flashMode(text: String? = null) {
        val r = caretRect() ?: lastRect
        window?.flash(text ?: if (english) "英" else if (japanese) "日" else "中", r[0], r[1], r[3])
    }

    /** Decides what [vk] does now; null = let the application have the key. Holds the lock. */
    private fun classify(vk: Int): Action? {
        val s = active ?: return null
        if (keyDown(VK_CONTROL) || keyDown(VK_MENU)) return null
        val shift = keyDown(VK_SHIFT)
        if (english) return null
        val composing = s.isComposing

        if (vk in 0x41..0x5A) {
            if (!composing && (shift || toggled(VK_CAPITAL))) return null
            return Action.Letter('a' + (vk - 0x41))
        }
        if (composing) {
            when (vk) {
                VK_BACK -> return Action.Backspace
                VK_ESCAPE -> return Action.Cancel
                VK_RETURN -> return Action.CommitRaw
                VK_SPACE -> return Action.SelectHighlighted
                VK_PRIOR, VK_UP -> return Action.PagePrev
                VK_NEXT, VK_DOWN -> return Action.PageNext
                VK_LEFT -> return Action.MoveLeft
                VK_RIGHT -> return Action.MoveRight
                VK_TAB, VK_HOME, VK_END, VK_DELETE -> return Action.Swallow
            }
        }
        return if (japanese) classifyJapanese(vk, shift, composing) else classifyChinese(vk, shift, composing)
    }

    private fun classifyChinese(vk: Int, shift: Boolean, composing: Boolean): Action? {
        if (composing) {
            if (vk in VK_NUMPAD1..VK_NUMPAD9) return Action.SelectOnPage(vk - VK_NUMPAD1)
            // Tone and paging keys are the user's choice (键位设置): - [ ] ` 0 and = by default.
            val keys = KeySettings.current()
            keys.toneOf(vk).let { if (it != 0) return Action.Tone(it) }
            if (!shift) when (vk) {
                keys[KeyAction.PAGE_NEXT] -> return Action.PageNext
                keys[KeyAction.PAGE_PREV] -> return Action.PagePrev
                in 0x31..0x39 -> return Action.SelectOnPage(vk - 0x31)
                VK_OEM_7 -> return Action.Separator
            }
        }
        return punctuation(vk, shift)
    }

    /**
     * Japanese: while typing, 0–9 (and the numpad) are accent types (1 then 2: ⑫), not
     * candidate numbers; - is ー and ' ends an n (n'). The high-pitch key (` and ~ by default)
     * and the paging keys are those of the settings (日语键位).
     */
    private fun classifyJapanese(vk: Int, shift: Boolean, composing: Boolean): Action? {
        if (vk == VK_OEM_MINUS && !shift) return Action.Letter('-')
        if (composing) {
            if (vk in VK_NUMPAD0..VK_NUMPAD9) return Action.Accent(vk - VK_NUMPAD0)
            val keys = KeySettings.current()
            if (vk == keys[KeyAction.JA_HIGH]) return Action.High
            if (!shift) {
                if (vk in 0x30..0x39) return Action.Accent(vk - 0x30)
                if (vk == VK_OEM_7) return Action.Separator
                when (vk) {
                    keys[KeyAction.JA_PAGE_NEXT] -> return Action.PageNext
                    keys[KeyAction.JA_PAGE_PREV] -> return Action.PagePrev
                }
            }
        }
        return japanesePunctuation(vk, shift)
    }

    /** Applies [action] to the session. Holds the lock. */
    private fun perform(action: Action) {
        val s = active ?: return
        when (action) {
            is Action.Letter -> {
                // 注音即分词 (拼音键位): a tone ends the syllable it marks.
                if (s is PinyinSession) s.toneSeparates = KeySettings.current()[ImeOption.TONE_SEPARATES]
                if (s.type(action.c)) {
                    pointIndex = -1
                    resetPaging()
                }
            }
            Action.Separator -> if (s.type('\'')) resetPaging()
            Action.Backspace -> {
                s.backspace()
                pointIndex = -1
                resetPaging()
            }
            Action.Cancel -> s.reset()
            Action.CommitRaw -> commit(s.commitRaw())
            Action.SelectHighlighted -> select(page * PAGE_SIZE + highlight)
            is Action.SelectOnPage -> if (action.index < pageTexts.size) select(page * PAGE_SIZE + action.index)
            Action.PagePrev -> if (page > 0) {
                page--
                highlight = 0
            }
            Action.PageNext -> if ((page + 1) * PAGE_SIZE < s.candidateCount) {
                page++
                highlight = 0
            }
            Action.MoveLeft -> when {
                highlight > 0 -> highlight--
                page > 0 -> {
                    page--
                    highlight = PAGE_SIZE - 1
                }
            }
            Action.MoveRight -> when {
                highlight < pageTexts.size - 1 -> highlight++
                (page + 1) * PAGE_SIZE < s.candidateCount -> {
                    page++
                    highlight = 0
                }
            }
            is Action.Punct -> {
                if (s.isComposing) commit(s.commitFirst() ?: s.commitRaw())
                val text = action.text ?: if (action.double) {
                    doubleQuoteOpen = !doubleQuoteOpen
                    if (doubleQuoteOpen) "“" else "”"
                } else {
                    singleQuoteOpen = !singleQuoteOpen
                    if (singleQuoteOpen) "‘" else "’"
                }
                pendingCommit.append(text)
            }
            Action.Swallow -> {}
            is Action.Tone -> if (s is PinyinSession) {
                val index = pointLocked(s)
                // Refused (no word has that tone there): nothing changes.
                if (index >= 0 && s.setTone(index, action.tone)) {
                    pointIndex = index
                    resetPaging()
                }
            }
            // Refused (no word of the reading has that type): nothing changes.
            is Action.Accent -> if (s is JapaneseSession && s.typeAccent(action.digit)) resetPaging()
            Action.High -> if (s is JapaneseSession) {
                val index = pointLocked(s)
                if (index >= 0 && s.markHigh(index + 1)) {
                    pointIndex = index
                    resetPaging()
                }
            }
        }
    }

    private fun resetPaging() {
        page = 0
        highlight = 0
    }

    private fun select(index: Int) {
        val s = active ?: return
        val text = s.select(index)
        if (text != null) commit(text)
        pointIndex = -1
        resetPaging()
    }

    private fun commit(text: String) {
        if (text.isEmpty()) return
        pendingCommit.append(text)
        EngineHost.onCommitLocked()
    }

    /** Recomputes what to display from the session. Holds the lock. */
    private fun refreshLocked() {
        val s = active
        if (s == null || !s.isComposing) {
            pointIndex = -1
            pointMark = null
            compositionText = ""
            pageTexts = emptyList()
            pageNotes = emptyList()
            accentHint = ""
            pageInfo = ""
            resetPaging()
            return
        }
        compositionText = s.composition
        pointMark = when (s) {
            is PinyinSession -> s.syllables.getOrNull(pointLocked(s))?.let { it.start until it.end }
            is JapaneseSession -> s.moraRange(pointLocked(s))
            else -> null
        }
        val count = s.candidateCount
        val pages = maxOf(1, (count + PAGE_SIZE - 1) / PAGE_SIZE)
        page = page.coerceIn(0, pages - 1)
        val onPage = page * PAGE_SIZE until minOf(count, page * PAGE_SIZE + PAGE_SIZE)
        pageTexts = onPage.map { s.candidateText(it) }
        // Japanese: each word's accent types (②), and the type typed so far (⑫).
        val js = s as? JapaneseSession
        pageNotes = js?.candidates?.let { c -> onPage.map { AccentNotation.of(c[it].accents) } } ?: emptyList()
        accentHint = js?.let { AccentNotation.ofDigits(it.accent) } ?: ""
        highlight = highlight.coerceIn(0, maxOf(0, pageTexts.size - 1))
        pageInfo = if (pages > 1) "${page + 1}/$pages" else ""
    }

    private fun onCandidateClicked(index: Int) {
        EngineHost.locked {
            if (index < pageTexts.size) select(page * PAGE_SIZE + index)
            refreshLocked()
        }
        requestEdit(compositionContext)
    }

    /** For tests: composition | page candidates | page info | text waiting to be committed. */
    internal val debugState: String
        get() = "$compositionText|${pageTexts.joinToString(",")}|$pageInfo|$pendingCommit"

    /** For tests: the syllable (pinyin) or mora (Japanese) at the point, or -1 when there is none. */
    internal val debugToneIndex: Int get() = EngineHost.locked { active?.let { pointLocked(it) } ?: -1 }

    /** For tests: where the point is shown in the composition. */
    internal val debugPointMark: IntRange? get() = pointMark

    /** For tests: the Japanese accent type typed (⑫), and the accent types of the page's candidates. */
    internal val debugAccent: String get() = accentHint
    internal val debugNotes: List<String> get() = pageNotes

    /** For tests: 中, 日 or 英. */
    internal val debugMode: String get() = if (english) "英" else if (japanese) "日" else "中"

    /** For tests: the kana Japanese is typed in, あ (hiragana) or ア (katakana). */
    internal val debugKana: String get() = if (japaneseSession?.katakana == true) "ア" else "あ"

    /** For tests: what Ctrl (false) or Alt (true) + Caps Lock does once the hook has caught it. */
    internal fun debugKanaCombination(katakana: Boolean) = setKana(katakana)

    // ---- ITfThreadMgrEventSink / ITfCompositionSink -------------------------------------

    fun onDocumentFocus() {
        // Focus moved to another document: drop the unfinished input.
        val ctx = compositionContext
        val composing = EngineHost.locked {
            val c = active?.isComposing == true
            active?.reset()
            pendingCommit.clear()
            refreshLocked()
            c
        }
        if (composing && ctx != null) requestEdit(ctx)
        window?.hide()
    }

    fun onCompositionTerminated() {
        // The application ended our composition (e.g. a mouse click): keep its text, reset.
        dropComposition()
        EngineHost.locked {
            active?.reset()
            refreshLocked()
        }
        window?.hide()
    }

    private fun dropComposition() {
        releaseCom(composition)
        composition = null
        releaseCom(compositionContext)
        compositionContext = null
    }

    // ---- Edit sessions -------------------------------------------------------------------

    /** Asks TSF for a read/write lock on [context] to render the current state. */
    private fun requestEdit(context: CPointer<ITfContext>?) {
        val ctx = context ?: return
        val es = EditSession(this, ctx)
        try {
            memScoped {
                val hrSession = alloc<IntVar>()
                val vt = ctx.pointed.lpVtbl!!.pointed
                val esPtr = es.pointer<ITfEditSession>(Guids.IID_ITfEditSession)
                var hr = vt.RequestEditSession!!(ctx, clientId, esPtr, (TF_ES_SYNC or TF_ES_READWRITE).convert(), hrSession.ptr)
                if (succeeded(hr) && hrSession.value == TF_E_SYNCHRONOUS) {
                    hr = vt.RequestEditSession!!(ctx, clientId, esPtr, (TF_ES_ASYNCDONTCARE or TF_ES_READWRITE).convert(), hrSession.ptr)
                }
                if (!succeeded(hr)) Log.e("RequestEditSession failed 0x${hr.toUInt().toString(16)}")
            }
        } finally {
            es.release()
        }
    }

    /** Runs inside an edit session: writes pending commits and the composition. */
    fun render(ec: UInt, ctx: CPointer<ITfContext>) {
        val commitText = pendingCommit.toString()
        pendingCommit.clear()
        val compText = compositionText
        Log.d { "render ec=$ec commit='$commitText' comp='$compText' hasComposition=${composition != null} cands=${pageTexts.size}" }

        if (commitText.isNotEmpty()) {
            val comp = composition
            if (comp != null) {
                compositionRange()?.use { range ->
                    setText(ec, range, commitText, 0u)
                    collapseToEndAndSelect(ec, ctx, range)
                }
                comp.pointed.lpVtbl!!.pointed.EndComposition!!(comp, ec)
                dropComposition()
            } else {
                insertAtSelection(ec, ctx, commitText)
            }
        }

        if (compText.isNotEmpty()) {
            if (composition == null) startComposition(ec, ctx)
            val range = compositionRange()
            if (range != null) {
                range.use {
                    setText(ec, it, compText, TF_ST_CORRECTION.convert())
                    updateRect(ec, ctx, it)
                    collapseToEndAndSelect(ec, ctx, it)
                }
            } else {
                // The document refused a composition: show the pinyin in the popup only.
                caretRect()?.let { lastRect = it }
            }
            // The syllable at the tone point is underlined; Japanese candidates are not numbered
            // (digits are accent types) and show their accent types.
            window?.show(
                compText, pageTexts, highlight, pageInfo, lastRect[0], lastRect[1], lastRect[3],
                mark = pointMark, notes = pageNotes, hint = accentHint, numbered = !japanese,
            )
        } else {
            val comp = composition
            if (comp != null) {
                compositionRange()?.use { setText(ec, it, "", 0u) }
                comp.pointed.lpVtbl!!.pointed.EndComposition!!(comp, ec)
                dropComposition()
            }
            window?.hide()
        }
    }

    // ---- Tone marks (注音) ---------------------------------------------------------------

    /** What the point moves over: the syllables of the pinyin, the morae of the Japanese reading. Holds the lock. */
    private fun pointCountLocked(s: ConversionSession): Int = when (s) {
        is PinyinSession -> s.syllables.size
        is JapaneseSession -> s.readingMorae
        else -> 0
    }

    /** The index of the syllable or mora at the point, or -1 when nothing can be marked. Holds the lock. */
    private fun pointLocked(s: ConversionSession): Int {
        val count = pointCountLocked(s)
        return if (pointIndex in 0 until count) pointIndex else count - 1
    }

    /**
     * A point modifier tap ([vk]) while pinyin or Japanese is being typed: [step] -1 (Ctrl by
     * default) moves the point one syllable (mora) left and a double tap puts it on the first;
     * +1 (Alt) moves it right, and a double tap puts it on the last. It stops at either end.
     */
    private fun movePoint(context: CPointer<ITfContext>?, vk: Int, step: Int) {
        val now = GetTickCount64()
        val double = vk == lastTapVk && now - lastTapTime <= GetDoubleClickTime().toULong()
        lastTapVk = if (double) 0 else vk // a third tap is a single one again
        lastTapTime = now
        EngineHost.locked {
            val s = active ?: return@locked
            val last = pointCountLocked(s) - 1
            if (last < 0) return@locked
            val point = pointLocked(s)
            pointIndex = when {
                step < 0 -> if (double) 0 else maxOf(0, point - 1)
                else -> if (double) last else minOf(last, point + 1)
            }
            refreshLocked()
            Log.d { "point: ${s.composition} at ${pointIndex + 1}/${last + 1}${if (double) " (double tap)" else ""}" }
        }
        requestEdit(context ?: compositionContext)
    }

    private fun compositionRange(): CPointer<ITfRange>? {
        val comp = composition ?: return null
        return memScoped {
            val out = alloc<CPointerVar<ITfRange>>()
            if (succeeded(comp.pointed.lpVtbl!!.pointed.GetRange!!(comp, out.ptr))) out.value else null
        }
    }

    private fun startComposition(ec: UInt, ctx: CPointer<ITfContext>) {
        val ias = queryCom<ITfInsertAtSelection>(ctx, Guids.IID_ITfInsertAtSelection) ?: return
        val range = ias.use {
            memScoped {
                val out = alloc<CPointerVar<ITfRange>>()
                val hr = it.pointed.lpVtbl!!.pointed.InsertTextAtSelection!!(it, ec, TF_IAS_QUERYONLY.convert(), null, 0, out.ptr)
                if (succeeded(hr)) out.value else null
            }
        } ?: return
        range.use { r ->
            queryCom<ITfContextComposition>(ctx, Guids.IID_ITfContextComposition)?.use { cc ->
                memScoped {
                    val out = alloc<CPointerVar<ITfComposition>>()
                    val sink = pointer<ITfCompositionSink>(Guids.IID_ITfCompositionSink)
                    val hr = cc.pointed.lpVtbl!!.pointed.StartComposition!!(cc, ec, r, sink, out.ptr)
                    if (succeeded(hr) && out.value != null) {
                        composition = out.value
                        addRefCom(ctx)
                        compositionContext = ctx
                    } else {
                        Log.e("StartComposition failed 0x${hr.toUInt().toString(16)}")
                    }
                }
            }
        }
    }

    private fun insertAtSelection(ec: UInt, ctx: CPointer<ITfContext>, text: String) {
        val ias = queryCom<ITfInsertAtSelection>(ctx, Guids.IID_ITfInsertAtSelection) ?: return
        ias.use {
            memScoped {
                val out = alloc<CPointerVar<ITfRange>>()
                val hr = it.pointed.lpVtbl!!.pointed.InsertTextAtSelection!!(it, ec, 0u, text.wcstr.ptr, text.length, out.ptr)
                if (succeeded(hr)) out.value?.use { r -> collapseToEndAndSelect(ec, ctx, r) }
                else Log.e("InsertTextAtSelection failed 0x${hr.toUInt().toString(16)}")
            }
        }
    }

    private fun setText(ec: UInt, range: CPointer<ITfRange>, text: String, flags: UInt) {
        memScoped {
            range.pointed.lpVtbl!!.pointed.SetText!!(range, ec, flags, if (text.isEmpty()) null else text.wcstr.ptr, text.length)
        }
    }

    /** Puts the caret at the end of [range] (which itself is left unchanged). */
    private fun collapseToEndAndSelect(ec: UInt, ctx: CPointer<ITfContext>, range: CPointer<ITfRange>) {
        val caret = memScoped {
            val out = alloc<CPointerVar<ITfRange>>()
            if (succeeded(range.pointed.lpVtbl!!.pointed.Clone!!(range, out.ptr))) out.value else null
        } ?: return
        caret.use { c ->
            c.pointed.lpVtbl!!.pointed.Collapse!!(c, ec, TF_ANCHOR_END)
            memScoped {
                val sel = alloc<TF_SELECTION>()
                sel.range = c
                sel.style.ase = TF_AE_NONE
                sel.style.fInterimChar = 0
                ctx.pointed.lpVtbl!!.pointed.SetSelection!!(ctx, ec, 1u, sel.ptr)
            }
        }
    }

    /** Screen rectangle of [range] for placing the popup; falls back to the system caret. */
    private fun updateRect(ec: UInt, ctx: CPointer<ITfContext>, range: CPointer<ITfRange>) {
        val view = memScoped {
            val out = alloc<CPointerVar<ITfContextView>>()
            if (succeeded(ctx.pointed.lpVtbl!!.pointed.GetActiveView!!(ctx, out.ptr))) out.value else null
        }
        val rect = view?.use { v ->
            memScoped {
                val rc = alloc<RECT>()
                val clipped = alloc<IntVar>()
                val hr = v.pointed.lpVtbl!!.pointed.GetTextExt!!(v, ec, range, rc.ptr, clipped.ptr)
                if (succeeded(hr) && (rc.bottom != 0 || rc.left != 0)) intArrayOf(rc.left, rc.top, rc.right, rc.bottom) else null
            }
        }
        lastRect = rect ?: caretRect() ?: lastRect
        Log.d { "textExt=${rect?.joinToString()} caret=${caretRect()?.joinToString()} -> ${lastRect.joinToString()}" }
    }

    /** The focused window's caret in screen coordinates, if it has one. */
    private fun caretRect(): IntArray? = memScoped {
        val gti = alloc<GUITHREADINFO>()
        gti.cbSize = sizeOf<GUITHREADINFO>().convert()
        if (GetGUIThreadInfo(0u, gti.ptr) == 0 || gti.hwndCaret == null) return@memScoped null
        val pt = alloc<POINT>()
        pt.x = gti.rcCaret.left
        pt.y = gti.rcCaret.top
        ClientToScreen(gti.hwndCaret, pt.ptr)
        val h = gti.rcCaret.bottom - gti.rcCaret.top
        intArrayOf(pt.x, pt.y, pt.x + 1, pt.y + h)
    }
}

/** A one-shot ITfEditSession that renders [service]'s state into [context]. */
private class EditSession(private val service: TextService, private val context: CPointer<ITfContext>) : ComObject() {
    init {
        service.addRef()
        addRefCom(context)
        implement(Guids.IID_ITfEditSession, editSessionVtbl)
    }

    fun run(ec: UInt): Int {
        service.render(ec, context)
        return S_OK
    }

    override fun onFinalRelease() {
        releaseCom(context)
        service.release()
    }
}

// ---- Vtables -----------------------------------------------------------------------------

private fun svc(p: CPointer<*>?): TextService = ComObject.fromThis(p)

private val tipVtbl by lazy {
    nativeHeap.alloc<ITfTextInputProcessorVtbl>().apply {
        QueryInterface = comQueryInterface.reinterpret()
        AddRef = comAddRef.reinterpret()
        Release = comRelease.reinterpret()
        Activate = staticCFunction { p: CPointer<ITfTextInputProcessor>?, ptim: CPointer<ITfThreadMgr>?, tid: UInt ->
            guarded("Activate", E_FAIL) { svc(p).activate(ptim, tid) }
        }
        Deactivate = staticCFunction { p: CPointer<ITfTextInputProcessor>? ->
            guarded("Deactivate", S_OK) { svc(p).deactivate() }
        }
    }.ptr
}

private val keySinkVtbl by lazy {
    nativeHeap.alloc<ITfKeyEventSinkVtbl>().apply {
        QueryInterface = comQueryInterface.reinterpret()
        AddRef = comAddRef.reinterpret()
        Release = comRelease.reinterpret()
        OnSetFocus = staticCFunction { p: CPointer<ITfKeyEventSink>?, fg: Int ->
            guarded("OnSetFocus", S_OK) {
                svc(p).onKeySinkFocus(fg != 0)
                S_OK
            }
        }
        OnTestKeyDown = staticCFunction { p: CPointer<ITfKeyEventSink>?, pic: CPointer<ITfContext>?, w: ULong, l: Long, eaten: CPointer<IntVar>? ->
            eaten?.pointed?.value = 0
            guarded("OnTestKeyDown", S_OK) {
                eaten?.pointed?.value = if (svc(p).testKeyDown(pic, w.toInt(), l)) 1 else 0
                S_OK
            }
        }
        OnKeyDown = staticCFunction { p: CPointer<ITfKeyEventSink>?, pic: CPointer<ITfContext>?, w: ULong, _: Long, eaten: CPointer<IntVar>? ->
            eaten?.pointed?.value = 0
            guarded("OnKeyDown", S_OK) {
                eaten?.pointed?.value = if (svc(p).keyDown(pic, w.toInt())) 1 else 0
                S_OK
            }
        }
        OnTestKeyUp = staticCFunction { p: CPointer<ITfKeyEventSink>?, pic: CPointer<ITfContext>?, w: ULong, _: Long, eaten: CPointer<IntVar>? ->
            eaten?.pointed?.value = 0
            guarded("OnTestKeyUp", S_OK) {
                eaten?.pointed?.value = if (svc(p).testKeyUp(pic, w.toInt())) 1 else 0
                S_OK
            }
        }
        OnKeyUp = staticCFunction { p: CPointer<ITfKeyEventSink>?, pic: CPointer<ITfContext>?, w: ULong, _: Long, eaten: CPointer<IntVar>? ->
            eaten?.pointed?.value = 0
            guarded("OnKeyUp", S_OK) {
                eaten?.pointed?.value = if (svc(p).keyUp(pic, w.toInt())) 1 else 0
                S_OK
            }
        }
        OnPreservedKey = staticCFunction { _: CPointer<ITfKeyEventSink>?, _: CPointer<ITfContext>?, _: CPointer<platform.posix.GUID>?, eaten: CPointer<IntVar>? ->
            eaten?.pointed?.value = 0
            S_OK
        }
    }.ptr
}

private val threadMgrSinkVtbl by lazy {
    nativeHeap.alloc<ITfThreadMgrEventSinkVtbl>().apply {
        QueryInterface = comQueryInterface.reinterpret()
        AddRef = comAddRef.reinterpret()
        Release = comRelease.reinterpret()
        OnInitDocumentMgr = staticCFunction { _: CPointer<ITfThreadMgrEventSink>?, _: CPointer<ITfDocumentMgr>? -> S_OK }
        OnUninitDocumentMgr = staticCFunction { _: CPointer<ITfThreadMgrEventSink>?, _: CPointer<ITfDocumentMgr>? -> S_OK }
        OnSetFocus = staticCFunction { p: CPointer<ITfThreadMgrEventSink>?, _: CPointer<ITfDocumentMgr>?, _: CPointer<ITfDocumentMgr>? ->
            guarded("ThreadMgr.OnSetFocus", S_OK) {
                svc(p).onDocumentFocus()
                S_OK
            }
        }
        OnPushContext = staticCFunction { _: CPointer<ITfThreadMgrEventSink>?, _: CPointer<ITfContext>? -> S_OK }
        OnPopContext = staticCFunction { _: CPointer<ITfThreadMgrEventSink>?, _: CPointer<ITfContext>? -> S_OK }
    }.ptr
}

private val compositionSinkVtbl by lazy {
    nativeHeap.alloc<ITfCompositionSinkVtbl>().apply {
        QueryInterface = comQueryInterface.reinterpret()
        AddRef = comAddRef.reinterpret()
        Release = comRelease.reinterpret()
        OnCompositionTerminated = staticCFunction { p: CPointer<ITfCompositionSink>?, _: UInt, _: CPointer<ITfComposition>? ->
            guarded("OnCompositionTerminated", S_OK) {
                svc(p).onCompositionTerminated()
                S_OK
            }
        }
    }.ptr
}

private val editSessionVtbl by lazy {
    nativeHeap.alloc<ITfEditSessionVtbl>().apply {
        QueryInterface = comQueryInterface.reinterpret()
        AddRef = comAddRef.reinterpret()
        Release = comRelease.reinterpret()
        DoEditSession = staticCFunction { p: CPointer<ITfEditSession>?, ec: UInt ->
            guarded("DoEditSession", E_FAIL) { ComObject.fromThis<EditSession>(p).run(ec) }
        }
    }.ptr
}
