package com.kmp.pinyin.windows

import platform.windows.Sleep
import platform.windows.VK_CONTROL
import platform.windows.VK_MENU
import platform.windows.VK_OEM_1
import platform.windows.VK_OEM_3
import platform.windows.VK_OEM_4
import platform.windows.VK_OEM_6
import platform.windows.VK_OEM_COMMA
import platform.windows.VK_OEM_MINUS
import platform.windows.VK_OEM_PLUS
import platform.windows.VK_SHIFT
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KeyBindingsTest {
    private val default = KeyBindings.DEFAULT

    @BeforeTest
    @AfterTest
    fun clean() = KeySettings.reset()

    @Test
    fun defaults() {
        assertEquals(listOf(1, 2, 3, 4, 5), listOf(VK_OEM_MINUS, VK_OEM_4, VK_OEM_6, VK_OEM_3, '0'.code).map(default::toneOf))
        assertEquals(0, default.toneOf(VK_OEM_PLUS))
        assertEquals(0, default.toneOf(0))
        assertEquals(VK_OEM_PLUS, default[KeyAction.PAGE_NEXT])
        assertEquals(0, default[KeyAction.PAGE_PREV])
        assertEquals(VK_CONTROL, default[KeyAction.TONE_POINT_LEFT])
        assertEquals(VK_MENU, default[KeyAction.TONE_POINT_RIGHT])
        assertEquals(VK_SHIFT, default[KeyAction.MODE_SWITCH])
        assertEquals(VK_CONTROL, default[KeyAction.LANG_SWITCH])
        // Japanese: ` (also 去声: another keyboard), = and Ctrl / Alt, like pinyin.
        assertEquals(VK_OEM_3, default[KeyAction.JA_HIGH])
        assertEquals(VK_OEM_PLUS, default[KeyAction.JA_PAGE_NEXT])
        assertEquals(0, default[KeyAction.JA_PAGE_PREV])
        assertEquals(VK_CONTROL, default[KeyAction.JA_POINT_LEFT])
        assertEquals(VK_MENU, default[KeyAction.JA_POINT_RIGHT])
        // Ctrl + Caps Lock 平假名, Alt + Caps Lock 片假名.
        assertEquals(VK_CONTROL, default[KeyAction.JA_HIRAGANA])
        assertEquals(VK_MENU, default[KeyAction.JA_KATAKANA])
        assertFalse(default[ImeOption.TONE_SEPARATES])
    }

    @Test
    fun optionsAndKanaKeys() {
        val b = default.with(ImeOption.TONE_SEPARATES, true).with(KeyAction.JA_KATAKANA, VK_CONTROL)
        assertTrue(b[ImeOption.TONE_SEPARATES])
        assertEquals(VK_MENU, b[KeyAction.JA_HIRAGANA]) // swapped within the Caps Lock group
        assertEquals(VK_CONTROL, b[KeyAction.LANG_SWITCH]) // other groups keep theirs
        val text = b.serialize()
        assertTrue("toneSeparates=on\n" in text, text)
        assertTrue("jaKatakana=Ctrl\n" in text, text)
        assertEquals(b, KeyBindings.parse(text))
        assertTrue(default != b)
        assertTrue(KeyBindings.parse("toneSeparates=true")[ImeOption.TONE_SEPARATES])
        assertFalse(KeyBindings.parse("toneSeparates=maybe")[ImeOption.TONE_SEPARATES])
        assertEquals(VK_MENU, KeyBindings.parse("jaKatakana=-")[KeyAction.JA_KATAKANA]) // not a modifier: default
    }

    @Test
    fun aKeyTakenFromAnotherActionIsSwapped() {
        val b = default.with(KeyAction.TONE1, VK_OEM_4) // [ was 阳平
        assertEquals(1, b.toneOf(VK_OEM_4))
        assertEquals(2, b.toneOf(VK_OEM_MINUS)) // 阳平 gets 阴平's old key
        val c = default.with(KeyAction.PAGE_PREV, VK_OEM_PLUS) // = was next page, previous had none
        assertEquals(VK_OEM_PLUS, c[KeyAction.PAGE_PREV])
        assertEquals(0, c[KeyAction.PAGE_NEXT])
        // Switches swap among themselves; the tone-point taps (another group) keep their keys.
        val d = default.with(KeyAction.MODE_SWITCH, VK_CONTROL)
        assertEquals(VK_SHIFT, d[KeyAction.LANG_SWITCH])
        assertEquals(VK_CONTROL, d[KeyAction.TONE_POINT_LEFT])
        val f = default.with(KeyAction.TONE_POINT_LEFT, VK_SHIFT)
        assertEquals(VK_SHIFT, f[KeyAction.MODE_SWITCH])
        assertEquals(VK_CONTROL, f[KeyAction.LANG_SWITCH])
        // Each keyboard has its own keys: Japanese swaps stay in Japanese.
        val g = default.with(KeyAction.JA_HIGH, VK_OEM_PLUS)
        assertEquals(VK_OEM_3, g[KeyAction.JA_PAGE_NEXT])
        assertEquals(VK_OEM_PLUS, g[KeyAction.PAGE_NEXT])
        assertEquals(4, g.toneOf(VK_OEM_3))
        val h = default.with(KeyAction.JA_POINT_LEFT, VK_MENU)
        assertEquals(VK_CONTROL, h[KeyAction.JA_POINT_RIGHT])
        assertEquals(VK_CONTROL, h[KeyAction.TONE_POINT_LEFT])
        // Taps and keys are separate: binding none leaves the others alone.
        val e = default.with(KeyAction.TONE5, 0)
        assertEquals(0, e[KeyAction.TONE5])
        assertEquals(0, e.toneOf('0'.code))
        assertEquals(VK_OEM_PLUS, e[KeyAction.PAGE_NEXT])
    }

    @Test
    fun serializeAndParse() {
        val b = default.with(KeyAction.TONE3, VK_OEM_1).with(KeyAction.PAGE_PREV, VK_OEM_COMMA)
            .with(KeyAction.TONE_POINT_RIGHT, VK_SHIFT).with(KeyAction.TONE4, 0)
            .with(KeyAction.JA_HIGH, VK_OEM_1).with(KeyAction.JA_POINT_LEFT, 0)
        val text = b.serialize()
        assertTrue("jaHigh=;\n" in text, text)
        assertTrue("jaPointLeft=\n" in text, text)
        assertTrue("tone3=;\n" in text, text)
        assertTrue("pagePrev=,\n" in text, text)
        assertTrue("tone4=\n" in text, text)
        assertEquals(b, KeyBindings.parse(text))
    }

    @Test
    fun parseIgnoresWhatItDoesNotKnow() {
        val b = KeyBindings.parse("# comment\n tone1 = ; \nnoSuchAction=-\ntone2=a\nmodeSwitch=Win\ntoneLeft\n\r\npageNext=\n")
        assertEquals(1, b.toneOf(VK_OEM_1))
        assertEquals(VK_OEM_4, b[KeyAction.TONE2]) // "a" cannot be bound: default kept
        assertEquals(VK_SHIFT, b[KeyAction.MODE_SWITCH])
        assertEquals(0, b[KeyAction.PAGE_NEXT])
        assertEquals(default, KeyBindings.parse(""))
        // Modifier names are case-insensitive.
        assertEquals(VK_MENU, KeyBindings.parse("modeSwitch=alt")[KeyAction.MODE_SWITCH])
    }

    @Test
    fun namesAndBindableKeys() {
        assertEquals("- _", KeyNames.withShifted(VK_OEM_MINUS))
        assertEquals("Ctrl", KeyNames.name(VK_CONTROL))
        assertEquals("", KeyNames.name(0))
        assertTrue(KeyNames.isBindable(VK_OEM_COMMA))
        assertTrue(!KeyNames.isBindable('A'.code) && !KeyNames.isBindable('1'.code) && !KeyNames.isBindable(0xDE /* ' */))
        assertNull(KeyNames.parse("Shift", BindingGroup.PINYIN_KEYS))
        assertEquals(VK_MENU, KeyBindings.parse("langSwitch=Alt")[KeyAction.LANG_SWITCH])
        assertNotNull(KeyNames.parse("Shift", BindingGroup.SWITCH_TAPS))
        // Japanese: - is ー and 0–9 are accent types.
        assertTrue(KeyNames.isBindable(VK_OEM_MINUS) && KeyNames.isBindable('0'.code))
        assertTrue(!KeyNames.isBindable(VK_OEM_MINUS, BindingGroup.JAPANESE_KEYS) && !KeyNames.isBindable('0'.code, BindingGroup.JAPANESE_KEYS))
        assertTrue(KeyNames.isBindable(VK_OEM_1, BindingGroup.JAPANESE_KEYS))
        assertEquals(VK_OEM_3, KeyBindings.parse("jaHigh=-")[KeyAction.JA_HIGH]) // refused: default kept
        assertEquals(VK_OEM_1, KeyBindings.parse("jaHigh=;")[KeyAction.JA_HIGH])
        assertEquals("` ~", KeyNames.withShifted(VK_OEM_3))
    }

    @Test
    fun settingsFileIsReadAgainWhenItChanges() {
        assertEquals(default, KeySettings.current())
        val path = assertNotNull(KeySettings.path)
        // Another process (the settings app) writes the file.
        assertTrue(writeFileText(path, "tone1=;\n"))
        Sleep(1100u) // checked at most once a second
        assertEquals(1, KeySettings.current().toneOf(VK_OEM_1))
        // Saving here puts the bindings in force at once.
        val b = default.with(KeyAction.PAGE_NEXT, VK_OEM_COMMA)
        assertTrue(KeySettings.save(b))
        assertEquals(b, KeySettings.current())
        assertEquals(b, KeyBindings.parse(readFileBytes(path)!!.decodeToString()))
        KeySettings.reset()
        assertEquals(default, KeySettings.current())
    }
}
