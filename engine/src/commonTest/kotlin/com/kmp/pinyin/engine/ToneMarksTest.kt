package com.kmp.pinyin.engine

import kotlin.test.Test
import kotlin.test.assertEquals

class ToneMarksTest {
    @Test
    fun markFollowsPlacementRules() {
        assertEquals("hǎo", ToneMarks.mark("hao", 3))
        assertEquals("zhōng", ToneMarks.mark("zhong", 1))
        assertEquals("xué", ToneMarks.mark("xue", 2))
        assertEquals("liù", ToneMarks.mark("liu", 4)) // iu: mark the u
        assertEquals("guì", ToneMarks.mark("gui", 4)) // ui: mark the i
        assertEquals("ér", ToneMarks.mark("er", 2))
        assertEquals("jù", ToneMarks.mark("ju", 4))
        assertEquals("yú", ToneMarks.mark("yu", 2))
        assertEquals("Wǒ", ToneMarks.mark("Wo", 3))
    }

    @Test
    fun umlautIsNormalised() {
        assertEquals("lǚ", ToneMarks.mark("lv", 3))
        assertEquals("nǚ", ToneMarks.mark("nü", 3))
        assertEquals("lüè", ToneMarks.mark("lve", 4))
        assertEquals("nüè", ToneMarks.mark("nue", 4))
        assertEquals("lü", ToneMarks.mark("lv", ToneMarks.NEUTRAL))
        assertEquals("lù", ToneMarks.mark("lu", 4)) // plain u stays u
    }

    @Test
    fun remarkingReplacesTheToneAndNeutralClearsIt() {
        assertEquals("hāo", ToneMarks.mark("hǎo", 1))
        assertEquals("hao", ToneMarks.mark("hǎo", ToneMarks.NEUTRAL))
        assertEquals(3, ToneMarks.toneOf("hǎo"))
        assertEquals(ToneMarks.NEUTRAL, ToneMarks.toneOf("hao"))
        assertEquals(listOf("hāo", "háo", "hǎo", "hào", "hao"), ToneMarks.variants("hao"))
    }

    @Test
    fun noVowelGetsATrailingToneLetter() {
        assertEquals(listOf("shˉ", "shˊ", "shˇ", "shˋ", "sh"), ToneMarks.variants("sh"))
        assertEquals("zhō", ToneMarks.mark("zho", 1)) // a half-typed syllable has its vowel
        assertEquals("shˇ", ToneMarks.mark("shˋ", 3))
        assertEquals("sh", ToneMarks.mark("shˋ", ToneMarks.NEUTRAL))
        assertEquals(4, ToneMarks.toneOf("shˋ"))
    }
}
