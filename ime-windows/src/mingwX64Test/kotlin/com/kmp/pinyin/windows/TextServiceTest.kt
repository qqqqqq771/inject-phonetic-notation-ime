package com.kmp.pinyin.windows

import kotlinx.cinterop.COpaquePointerVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.invoke
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.value
import platform.windows.CLSCTX_INPROC_SERVER
import platform.windows.COINIT_APARTMENTTHREADED
import platform.windows.CoCreateInstance
import platform.windows.CoInitializeEx
import platform.windows.VK_BACK
import platform.windows.VK_NUMPAD0
import platform.windows.VK_NUMPAD2
import platform.windows.VK_CONTROL
import platform.windows.VK_MENU
import platform.windows.VK_ESCAPE
import platform.windows.VK_OEM_1
import platform.windows.VK_OEM_2
import platform.windows.VK_OEM_3
import platform.windows.VK_OEM_4
import platform.windows.VK_OEM_6
import platform.windows.VK_OEM_COMMA
import platform.windows.VK_OEM_MINUS
import platform.windows.VK_OEM_PERIOD
import platform.windows.VK_OEM_PLUS
import platform.windows.VK_SHIFT
import platform.windows.VK_PRIOR
import platform.windows.VK_RETURN
import platform.windows.VK_SPACE
import tsf.ITfKeyEventSink
import tsf.ITfTextInputProcessor
import tsf.ITfThreadMgr
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import platform.windows.GetDoubleClickTime
import platform.windows.Sleep

/**
 * Drives the text service through its real COM vtables, activated on a real TSF thread
 * manager. There is no document here, so edit sessions are skipped and committed text stays
 * in the service's pending buffer, which [TextService.debugState] exposes.
 */
class TextServiceTest {
    private val clsidThreadMgr = Guid.of("529A9E6B-6587-4F23-AB9E-9C7D683E3C50")
    private val iidThreadMgr = Guid.of("AA80E801-2021-11D2-93E0-0060B067B86E")

    private lateinit var threadMgr: CPointer<ITfThreadMgr>
    private var tid = 0u
    private lateinit var service: TextService
    private lateinit var tip: CPointer<ITfTextInputProcessor>
    private lateinit var keySink: CPointer<ITfKeyEventSink>

    @BeforeTest
    fun setUp() {
        KeySettings.reset() // the default keys
        CoInitializeEx(null, COINIT_APARTMENTTHREADED)
        threadMgr = memScoped {
            val out = alloc<COpaquePointerVar>()
            val hr = CoCreateInstance(clsidThreadMgr.ptr, null, CLSCTX_INPROC_SERVER.convert(), iidThreadMgr.ptr, out.ptr)
            assertTrue(succeeded(hr), "CoCreateInstance(ThreadMgr) 0x${hr.toUInt().toString(16)}")
            out.value!!.reinterpret()
        }
        tid = memScoped {
            val id = alloc<UIntVar>()
            assertEquals(S_OK, threadMgr.pointed.lpVtbl!!.pointed.Activate!!(threadMgr, id.ptr))
            id.value
        }
        // Create the service the way COM does: through DllGetClassObject + IClassFactory.
        tip = memScoped {
            val factory = alloc<COpaquePointerVar>()
            assertEquals(S_OK, DllGetClassObject(Guids.CLSID_TextService.ptr, Guids.IID_IClassFactory.ptr, factory.ptr))
            val f = factory.value!!.reinterpret<COpaquePointerVar>()
            val vtbl = f.pointed.value!!.reinterpret<COpaquePointerVar>()
            val create = vtbl[3]!!.reinterpret<kotlinx.cinterop.CFunction<(COpaquePointer?, COpaquePointer?, COpaquePointer?, COpaquePointer?) -> Int>>()
            val out = alloc<COpaquePointerVar>()
            assertEquals(S_OK, create(f, null, Guids.IID_ITfTextInputProcessor.ptr, out.ptr))
            out.value!!.reinterpret()
        }
        service = ComObject.fromThis(tip)
        keySink = assertNotNull(queryCom(tip, Guids.IID_ITfKeyEventSink))
        assertEquals(S_OK, tip.pointed.lpVtbl!!.pointed.Activate!!(tip, threadMgr, tid))
    }

    @AfterTest
    fun tearDown() {
        assertEquals(S_OK, tip.pointed.lpVtbl!!.pointed.Deactivate!!(tip))
        releaseCom(keySink)
        releaseCom(tip)
        threadMgr.pointed.lpVtbl!!.pointed.Deactivate!!(threadMgr)
        releaseCom(threadMgr)
        KeySettings.reset()
    }

    /** Sends a key through ITfKeyEventSink like TSF does; returns whether it was eaten. */
    private fun key(vk: Int): Boolean = memScoped {
        val vt = keySink.pointed.lpVtbl!!.pointed
        val eaten = alloc<IntVar>()
        assertEquals(S_OK, vt.OnTestKeyDown!!(keySink, null, vk.convert(), 0, eaten.ptr))
        val test = eaten.value != 0
        if (!test) return@memScoped false
        assertEquals(S_OK, vt.OnKeyDown!!(keySink, null, vk.convert(), 0, eaten.ptr))
        assertTrue(eaten.value != 0, "OnKeyDown must agree with OnTestKeyDown for vk=$vk")
        true
    }

    /** Taps a modifier alone (down, up) like TSF does; returns whether the tap was eaten. */
    private fun tap(vk: Int): Boolean = memScoped {
        val vt = keySink.pointed.lpVtbl!!.pointed
        val eaten = alloc<IntVar>()
        assertEquals(S_OK, vt.OnTestKeyDown!!(keySink, null, vk.convert(), 0, eaten.ptr))
        assertEquals(0, eaten.value, "a modifier key-down is never eaten")
        assertEquals(S_OK, vt.OnTestKeyUp!!(keySink, null, vk.convert(), 0, eaten.ptr))
        if (eaten.value == 0) return@memScoped false
        assertEquals(S_OK, vt.OnKeyUp!!(keySink, null, vk.convert(), 0, eaten.ptr))
        assertTrue(eaten.value != 0, "OnKeyUp must agree with OnTestKeyUp")
        true
    }

    private fun type(text: String) = text.forEach { assertTrue(key(it.uppercaseChar().code), "letter $it") }

    private fun state() = service.debugState.split('|')

    @Test
    fun lettersComposeAndSpaceCommitsFirstCandidate() {
        type("nihao")
        val (comp, cands, _, pending) = state()
        assertEquals("ni'hao", comp)
        assertEquals("你好", cands.split(',').first())
        assertEquals("", pending)
        assertTrue(key(VK_SPACE))
        assertEquals(listOf("", "", "", "你好"), state())
    }

    @Test
    fun digitSelectsOnPageAndPartialSelectionContinues() {
        type("zhongguoren")
        val cands = state()[1].split(',')
        assertEquals("中国人", cands[0])
        val i = cands.indexOf("中国")
        assertTrue(i in 0..6, "中国 on first page: $cands")
        assertTrue(key('1'.code + i))
        val (comp, rest, _, pending) = state()
        assertEquals("中国ren", comp)
        assertEquals("人", rest.split(',').first())
        assertEquals("", pending)
        assertTrue(key('1'.code))
        assertEquals("中国人", state()[3])
    }

    @Test
    fun pagingBackspaceEscapeAndEnter() {
        type("shi")
        val first = state()
        assertTrue(first[2].startsWith("1/"), "multi-page: ${first[2]}")
        assertTrue(key(0xBB /* = */))
        assertTrue(state()[2].startsWith("2/"))
        assertTrue(key(VK_PRIOR))
        assertEquals(first, state())

        assertTrue(key(VK_BACK))
        assertEquals("sh", state()[0])
        assertTrue(key(VK_ESCAPE))
        assertEquals(listOf("", "", "", ""), state())
        // Not composing: backspace/space/enter belong to the application.
        assertTrue(!key(VK_BACK) && !key(VK_SPACE) && !key(VK_RETURN))

        type("kotlin")
        assertTrue(key(VK_RETURN))
        assertEquals("kotlin", state()[3])
    }

    @Test
    fun punctuationCommitsCompositionFirst() {
        type("women")
        assertTrue(key(VK_OEM_COMMA))
        assertEquals("我们，", state()[3])
        assertTrue(key(0xBE /* . */))
        assertEquals("我们，。", state()[3])
        // Digits pass through when idle.
        assertTrue(!key('1'.code))
    }

    // Tone keys (注音) work whenever pinyin is being typed: - 阴平, [ 阳平, ] 上声, ` 去声, 0 轻声.

    @Test
    fun toneKeyNarrowsCandidates() {
        type("hao")
        assertTrue("号" in state()[1].split(','))
        assertTrue(key(VK_OEM_6)) // ] 上声
        val (comp, cands) = state()
        assertEquals("hǎo", comp)
        assertEquals("好", cands.split(',').first())
        assertTrue("号" !in cands.split(','), cands)
        assertTrue(key(VK_OEM_6)) // the same tone again clears it
        assertEquals("hao", state()[0])
        assertTrue("号" in state()[1].split(','))
        assertTrue(key(VK_OEM_3)) // ` 去声
        assertEquals("hào", state()[0])
        assertTrue(key(VK_OEM_MINUS)) // - 阴平
        assertEquals("hāo", state()[0])
        assertTrue(key(VK_OEM_4)) // [ 阳平
        assertEquals("háo", state()[0])
        // Digits still pick candidates.
        assertTrue(key('1'.code))
        assertEquals("", state()[0])
        assertTrue(state()[3].isNotEmpty())
    }

    @Test
    fun neutralToneKeyAndTonePoint() {
        type("nihaoma")
        assertEquals(2, service.debugToneIndex) // the last syllable
        assertTrue(key('0'.code)) // 0 轻声
        assertEquals("ni'hao·ma", state()[0])
        assertTrue(tap(VK_CONTROL)) // one left
        assertEquals(1, service.debugToneIndex)
        assertTrue(key(VK_OEM_6))
        assertEquals("ni'hǎo·ma", state()[0])
        assertTrue(state()[1].split(',').first().startsWith("你好"), state()[1])
        // Typing puts the tone point back on the last syllable.
        type("a") // ni'hao'ma'a
        assertEquals(3, service.debugToneIndex)
        assertTrue(key(VK_ESCAPE))
        assertEquals(-1, service.debugToneIndex)
    }

    @Test
    fun ctrlMovesLeftAltRightDoubleTapJumpsToTheEnds() {
        type("zhongguoren")
        assertEquals(2, service.debugToneIndex)
        assertTrue(tap(VK_CONTROL))
        assertEquals(1, service.debugToneIndex)
        assertTrue(tap(VK_MENU)) // a different key: a single tap
        assertEquals(2, service.debugToneIndex)
        assertTrue(tap(VK_MENU)) // Alt twice in a row: the last syllable (already there)
        assertEquals(2, service.debugToneIndex)
        assertTrue(tap(VK_CONTROL))
        assertTrue(tap(VK_CONTROL)) // a double tap: the first syllable
        assertEquals(0, service.debugToneIndex)
        assertTrue(tap(VK_CONTROL)) // stops there
        assertEquals(0, service.debugToneIndex)
        Sleep(GetDoubleClickTime() + 100u)
        assertTrue(tap(VK_MENU))
        assertEquals(1, service.debugToneIndex)
        assertTrue(tap(VK_MENU))
        assertEquals(2, service.debugToneIndex)
        // Two slow taps are two single moves.
        assertTrue(tap(VK_CONTROL))
        Sleep(GetDoubleClickTime() + 100u)
        assertTrue(tap(VK_CONTROL))
        assertEquals(0, service.debugToneIndex)
        // Another key in between ends a double tap.
        assertTrue(tap(VK_MENU))
        assertTrue(key(VK_OEM_3))
        assertTrue(tap(VK_MENU))
        assertEquals(2, service.debugToneIndex)
        assertEquals("zhong'guò'ren", state()[0])
    }

    @Test
    fun modifierTapsAndToneKeysAreTheApplicationsWhenIdle() {
        assertFalse(tap(VK_MENU)) // nothing typed
        assertFalse(key(VK_OEM_MINUS))
        assertFalse(key('0'.code))
        assertTrue(key(VK_OEM_4)) // [ is 【 when nothing is being typed
        assertEquals("【", state()[3])
        type("v") // no pinyin syllable in it
        assertFalse(tap(VK_CONTROL)) // the tone point's key while pinyin is typed: not 中/日
        assertEquals(-1, service.debugToneIndex)
        assertEquals("中", service.debugMode)
        assertEquals("v", state()[0])
    }

    @Test
    fun toneOnAnInitial() {
        type("sh")
        // First-page characters that cannot be read with the fourth tone (时 shí, 生 shēng, …).
        val notFourth = setOf("时", "生", "声", "诗", "书", "十", "实", "身", "神", "什")
        val gone = state()[1].split(',').filter { it in notFourth }
        assertTrue(gone.isNotEmpty(), state()[1])
        assertTrue(key(VK_OEM_3)) // ` 去声
        val (comp, cands) = state()
        assertEquals("shˋ", comp)
        assertTrue("是" in cands.split(','), cands)
        assertTrue(cands.split(',').none { it in notFourth }, cands)
    }

    // ---- Keys from the settings (键位设置) -----------------------------------------------

    @Test
    fun keysFromTheSettings() {
        val keys = KeyBindings.DEFAULT
            .with(KeyAction.TONE3, VK_OEM_1) // ; 上声 (] is punctuation again)
            .with(KeyAction.PAGE_NEXT, VK_OEM_PERIOD) // . next page
            .with(KeyAction.PAGE_PREV, VK_OEM_COMMA) // , previous page
            .with(KeyAction.TONE_POINT_LEFT, VK_SHIFT) // Shift ◀ while typing pinyin (Ctrl: nothing then)
        assertEquals(VK_SHIFT, keys[KeyAction.MODE_SWITCH]) // still 中/英 at other times
        assertEquals(VK_CONTROL, keys[KeyAction.LANG_SWITCH])
        assertTrue(KeySettings.save(keys))

        type("hao")
        assertTrue(key(VK_OEM_1))
        assertEquals("hǎo", state()[0])
        assertTrue("号" !in state()[1].split(','))
        assertTrue(key(VK_OEM_1)) // again: cleared
        assertTrue(state()[2].startsWith("1/"), state()[2])
        assertTrue(key(VK_OEM_PERIOD))
        assertTrue(state()[2].startsWith("2/"), state()[2])
        assertTrue(key(VK_OEM_COMMA))
        assertTrue(state()[2].startsWith("1/"), state()[2])
        assertFalse(key(VK_OEM_PLUS)) // = no longer pages: it is the application's
        assertEquals("hao", state()[0])

        // Shift taps move the tone point left (Alt still right); idle, Shift switches to English.
        type("ma")
        assertEquals(1, service.debugToneIndex)
        assertTrue(tap(VK_SHIFT))
        assertEquals(0, service.debugToneIndex)
        assertTrue(tap(VK_MENU))
        assertEquals(1, service.debugToneIndex)
        assertTrue(key(VK_OEM_6)) // ] commits the first candidate, then 】
        assertTrue(state()[3].endsWith("】"), state()[3])
        assertEquals("", state()[0])
        assertFalse(tap(VK_SHIFT)) // passes on
        assertEquals("英", service.debugMode)
        assertFalse(key('A'.code))
        assertFalse(tap(VK_SHIFT))
        assertTrue(key('A'.code)) // Chinese again
    }

    @Test
    fun altAsTheModeSwitchIsEaten() {
        assertTrue(KeySettings.save(KeyBindings.DEFAULT.with(KeyAction.MODE_SWITCH, VK_MENU)))
        assertTrue(tap(VK_MENU)) // eaten: no menu
        assertEquals("英", service.debugMode)
        assertFalse(key('A'.code))
        assertTrue(tap(VK_MENU))
        type("nihao")
        assertTrue(tap(VK_CONTROL))
        assertEquals(0, service.debugToneIndex)
        assertTrue(tap(VK_MENU)) // while pinyin is typed Alt still moves the tone point right
        assertEquals(1, service.debugToneIndex)
        assertEquals("中", service.debugMode)
        assertFalse(tap(VK_SHIFT)) // Shift has no job now
        assertEquals("ni'hao", state()[0])
    }

    @Test
    fun mouseClickCancelsAModifierTap() = memScoped {
        val vt = keySink.pointed.lpVtbl!!.pointed
        val eaten = alloc<IntVar>()
        vt.OnTestKeyDown!!(keySink, null, VK_SHIFT.convert(), 0, eaten.ptr)
        service.cancelModifierTap() // what the mouse hook does on a click (Shift+click selects)
        vt.OnTestKeyUp!!(keySink, null, VK_SHIFT.convert(), 0, eaten.ptr)
        assertEquals("中", service.debugMode)
    }

    // ---- Japanese (日) -------------------------------------------------------------------

    private fun japanese() {
        assertFalse(tap(VK_CONTROL)) // idle: Ctrl switches 中/日 and passes on
        assertEquals("日", service.debugMode)
    }

    private fun candidates() = state()[1].split(',')

    @Test
    fun ctrlSwitchesToJapaneseAndBack() {
        japanese()
        type("hashi")
        assertEquals("はし", state()[0])
        assertEquals("橋", candidates().first())
        assertEquals("②", service.debugNotes.first())
        // While typing, Ctrl moves the mora point (as the tone point in pinyin): still 日.
        assertTrue(tap(VK_CONTROL))
        assertEquals("日", service.debugMode)
        assertTrue(key(VK_RETURN)) // the kana as they are
        assertFalse(tap(VK_CONTROL)) // idle: 中 again
        assertEquals("中", service.debugMode)
        assertEquals("|||はし", service.debugState)
        type("ni")
        assertEquals("ni", state()[0])
    }

    @Test
    fun highKeyMarksTheMoraAtThePoint() {
        japanese()
        type("hashi")
        assertEquals(1, service.debugToneIndex) // the point: the last mora, し
        assertEquals(1..1, service.debugPointMark)
        assertTrue(key(VK_OEM_3)) // ` : the pitch drops after し, ②
        assertEquals("②", service.debugAccent)
        assertEquals("橋", candidates().first())
        assertTrue(tap(VK_CONTROL)) // the point one mora left: は
        assertEquals(0, service.debugToneIndex)
        assertEquals(0..0, service.debugPointMark)
        assertTrue(key(VK_OEM_3)) // ①
        assertEquals("①", service.debugAccent)
        assertEquals("箸", candidates().first())
        assertTrue(service.debugNotes.all { '①' in it }, service.debugNotes.toString())
        assertTrue(key(VK_OEM_3)) // again on the same mora: no type
        assertEquals("", service.debugAccent)
        assertTrue(tap(VK_MENU)) // right: し
        assertEquals(1, service.debugToneIndex)
        assertTrue(key(VK_OEM_3))
        assertTrue(key(VK_BACK)) // a type from the high key goes whole
        assertEquals("", service.debugAccent)
        assertEquals("はし", state()[0])
        assertTrue(key(VK_ESCAPE))
        // Pressed while typing, after は: ①, and the point goes on with the typing.
        type("ha")
        assertTrue(key(VK_OEM_3))
        assertEquals("①", service.debugAccent)
        type("shi")
        assertEquals(1, service.debugToneIndex)
        assertEquals("①", service.debugAccent)
        assertEquals("箸", candidates().first())
        assertTrue(key(VK_SPACE))
        assertEquals("箸", state()[3])
        assertEquals("", service.debugAccent)
        // Idle, ` is the application's punctuation (｀), not a type.
        assertTrue(key(VK_OEM_3))
        assertEquals("箸｀", state()[3])
    }

    @Test
    fun capsLockCombinationsPickTheKana() {
        type("ni") // pinyin being typed
        service.debugKanaCombination(true) // Alt + Caps Lock: 片假名, from 中 too
        assertEquals("日", service.debugMode)
        assertEquals("ア", service.debugKana)
        assertEquals("ni", state()[3]) // the pinyin, committed as typed
        type("hashi")
        assertEquals("ハシ", state()[0])
        assertTrue(candidates().first() in setOf("橋", "箸"), "${candidates()}") // conversion is the same
        service.debugKanaCombination(false) // Ctrl + Caps Lock: 平假名
        assertEquals("あ", service.debugKana)
        assertEquals("はし", state()[0])
        service.debugKanaCombination(true)
        assertTrue(key(VK_RETURN)) // Enter: the kana as shown
        assertTrue(state()[3].endsWith("ハシ"), state()[3])
        // 中 and back keeps katakana.
        assertFalse(tap(VK_CONTROL))
        assertEquals("中", service.debugMode)
        assertFalse(tap(VK_CONTROL))
        assertEquals("ア", service.debugKana)
        type("ko")
        assertTrue(key(VK_OEM_MINUS))
        assertEquals("コー", state()[0])
    }

    @Test
    fun toneSeparatesFromTheSettings() {
        type("xi")
        assertTrue(key(VK_OEM_MINUS)) // 阴平
        type("an")
        assertEquals("xian", state()[0]) // off: the letters go on spelling xi
        assertTrue(key(VK_ESCAPE))
        assertTrue(KeySettings.save(KeyBindings.DEFAULT.with(ImeOption.TONE_SEPARATES, true)))
        type("xi")
        assertTrue(key(VK_OEM_MINUS))
        type("an")
        assertEquals("xī'an", state()[0]) // 注音即分词
        assertEquals("西安", candidates().first())
        assertTrue(key(VK_BACK))
        assertTrue(key(VK_BACK))
        assertEquals("xī", state()[0])
    }

    @Test
    fun japanesePointTapsLikePinyin() {
        japanese()
        type("kyouto") // きょ う と: three morae
        assertEquals(2, service.debugToneIndex)
        assertEquals(3..3, service.debugPointMark) // と of きょうと
        assertTrue(tap(VK_CONTROL))
        assertTrue(tap(VK_CONTROL)) // a double tap: the first mora, きょ
        assertEquals(0, service.debugToneIndex)
        assertEquals(0..1, service.debugPointMark)
        assertTrue(tap(VK_MENU))
        assertTrue(tap(VK_MENU)) // the last
        assertEquals(2, service.debugToneIndex)
        // Romaji without a kana yet: nothing to move, the tap is not eaten (and is no 中/日).
        assertTrue(key(VK_ESCAPE))
        type("k")
        assertFalse(tap(VK_CONTROL))
        assertEquals("日", service.debugMode)
        assertEquals(-1, service.debugToneIndex)
    }

    @Test
    fun japaneseKeysFromTheSettings() {
        assertTrue(KeySettings.save(KeyBindings.DEFAULT.with(KeyAction.JA_HIGH, VK_OEM_1)
            .with(KeyAction.JA_POINT_LEFT, VK_MENU).with(KeyAction.JA_PAGE_NEXT, VK_OEM_PERIOD)))
        japanese()
        type("hashi")
        assertTrue(tap(VK_MENU)) // Alt is the left tap now
        assertEquals(0, service.debugToneIndex)
        assertTrue(key(VK_OEM_1)) // ; the high key
        assertEquals("①", service.debugAccent)
        assertTrue(key(VK_OEM_3)) // ` is no longer: it is punctuation, committing the first candidate
        assertTrue(state()[3].startsWith("箸"), state()[3])
        assertTrue(state()[3].endsWith("｀"), state()[3])
        // Pinyin keeps its own: ` is still 去声 there.
        assertFalse(tap(VK_CONTROL))
        assertEquals("中", service.debugMode)
        type("hao")
        assertTrue(key(VK_OEM_3))
        assertEquals("hào", state()[0])
    }

    @Test
    fun accentDigitsFilterTheJapaneseCandidates() {
        japanese()
        type("hashi")
        assertTrue(key('1'.code)) // ①
        assertEquals("①", service.debugAccent)
        assertEquals("箸", candidates().first())
        assertTrue(service.debugNotes.all { '①' in it }, service.debugNotes.toString())
        assertTrue(key('9'.code)) // ⑲: no such word, eaten and refused
        assertEquals("①", service.debugAccent)
        assertTrue(key(VK_BACK)) // the digit goes first
        assertEquals("", service.debugAccent)
        assertEquals("はし", state()[0])
        assertTrue(key(VK_NUMPAD0)) // the numpad too: ⓪
        assertEquals("端", candidates().first())
        assertTrue(key(VK_BACK))
        assertTrue(key(VK_NUMPAD2))
        assertEquals("橋", candidates().first())
        assertTrue(key(VK_SPACE))
        assertEquals("橋", state()[3])
        assertEquals("", service.debugAccent)
        assertFalse(key('1'.code)) // idle: digits are the application's
    }

    @Test
    fun japaneseSentenceKeysAndPunctuation() {
        japanese()
        type("tegamiwokaiteimasu")
        assertEquals("てがみをかいています", state()[0])
        assertEquals("手紙を書いています", candidates().first())
        assertTrue(key(VK_OEM_PERIOD)) // commits the first candidate, then 。
        assertEquals("手紙を書いています。", state()[3])
        type("ra")
        assertTrue(key(VK_OEM_MINUS)) // ー
        type("men")
        assertEquals("らーめn", state()[0])
        assertTrue(key(VK_RETURN)) // as kana: n becomes ん
        assertTrue(state()[3].endsWith("らーめん"), state()[3])
        type("kon")
        assertTrue(key(0xDE)) // ' ends the n
        type("i")
        assertEquals("こんい", state()[0])
        assertTrue(key(VK_ESCAPE))
        for (vk in listOf(VK_OEM_COMMA, VK_OEM_4, VK_OEM_6, VK_OEM_2)) assertTrue(key(vk))
        assertTrue(state()[3].endsWith("、「」・"), state()[3])
        assertFalse(tap(VK_SHIFT)) // 英
        assertFalse(key('A'.code))
        assertFalse(tap(VK_SHIFT)) // back to 日, not 中
        assertEquals("日", service.debugMode)
        type("a")
        assertEquals("あ", state()[0])
    }
}
