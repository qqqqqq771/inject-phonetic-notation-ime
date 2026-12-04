package com.kmp.pinyin.engine.japanese

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JapaneseBasicsTest {

    private fun kana(romaji: String, flush: Boolean = true): String {
        val b = RomajiBuffer()
        for (c in romaji) b.type(c)
        if (flush) b.flush()
        return b.text.toString()
    }

    @Test
    fun romajiToKana() {
        assertEquals("こんにちは", kana("konnichiha"))
        assertEquals("こんにちは", kana("konnnichiha"))
        assertEquals("おんな", kana("onna"))
        assertEquals("ほんだ", kana("honda"))
        assertEquals("ほんだ", kana("honnda"))
        assertEquals("たんい", kana("tan'i"))
        assertEquals("ほん", kana("honn"))
        assertEquals("ほん", kana("hon"))
        assertEquals("がっこう", kana("gakkou"))
        assertEquals("まっちゃ", kana("matcha"))
        assertEquals("しゃしん", kana("shashin"))
        assertEquals("ちゅうごく", kana("chuugoku"))
        assertEquals("つづく", kana("tsuduku"))
        assertEquals("こーひー", kana("ko-hi-"))
        assertEquals("ふぁいる", kana("fairu"))
        assertEquals("てぃっしゅ", kana("thisshu"))
        assertEquals("じゃあ", kana("jaa"))
        assertEquals("こんにゃく", kana("konnyaku"))
        assertEquals("ぁっ", kana("xaltu"))
        assertEquals("q", kana("q"))
        assertEquals("kqか", kana("kqka"))
    }

    @Test
    fun pendingLetters() {
        val b = RomajiBuffer()
        for (c in "kak") b.type(c)
        assertEquals("か", b.text.toString())
        assertEquals("k", b.pendingShown)
        assertEquals("k", b.pendingText)
        b.type('y')
        assertEquals("ky", b.pendingShown)
        b.type('o')
        assertEquals("かきょ", b.text.toString())
        assertEquals("", b.pendingShown)
        // A trailing n reads as ん; the second n of nn is not shown on its own.
        b.type('n')
        assertEquals("n", b.pendingShown)
        assertEquals("ん", b.pendingText)
        b.type('n')
        assertEquals("かきょん", b.text.toString())
        assertEquals("", b.pendingShown)
        assertEquals("", b.pendingText)
        // Backspace deletes that ん, then one kana at a time.
        assertTrue(b.backspace())
        assertEquals("かきょ", b.text.toString() + b.pendingShown)
        assertTrue(b.backspace())
        assertEquals("かき", b.text.toString())
        b.clear()
        assertFalse(b.backspace())
    }

    @Test
    fun katakana() {
        assertEquals("コーヒー", Romaji.toKatakana("こーひー"))
        assertEquals("ヴァイオリン", Romaji.toKatakana("ゔぁいおりん"))
    }

    // reading surface freq accents, sorted by reading
    private val dict = """
        あめ 雨 900 1
        あめ 飴 300 0
        が が 50000 -
        がくせい 学生 2000 0
        です です 40000 -
        は 歯 500 1
        は 葉 400 0
        は は 60000 -
        はし 箸 700 1
        はし 橋 1000 2
        はし 端 600 0
        はしご 梯子 100 0
        はしる 走る 800 2
        わたし 私 5000 0
        わたしたち 私たち 900 3
    """.trimIndent()

    private fun session() = JapaneseSession(JapaneseLexicon.parse(dict))

    private fun JapaneseSession.typeAll(s: String) = s.forEach { type(it) }

    private val JapaneseSession.texts get() = candidates.map { it.text }

    @Test
    fun lexiconLookup() {
        val lex = JapaneseLexicon.parse(dict)
        assertEquals(15, lex.entryCount)
        assertEquals(listOf("橋", "箸", "端"), lex.lookup("はし"))
        assertEquals(listOf(3, 2).toString(), JapaneseLexicon.parse("こころ 心 10 3,2").accentsOf("心", "こころ").toList().toString())
        assertTrue(lex.accentsOf("が", "が").isEmpty())
        // Unsorted input is sorted on load.
        val unsorted = JapaneseLexicon.parse("はし 橋 10 2\nあめ 雨 5 1\n")
        assertEquals(listOf("雨"), unsorted.lookup("あめ"))
    }

    @Test
    fun convertsAPhrase() {
        val s = session()
        s.typeAll("watashihagakuseidesu")
        assertEquals("わたしはがくせいです", s.composition)
        assertEquals("私は学生です", s.texts.first())
        assertEquals("私は学生です", s.commitFirst())
        assertFalse(s.isComposing)
    }

    @Test
    fun accentTypeNarrowsTheFirstWord() {
        val s = session()
        s.typeAll("hashi")
        assertEquals(listOf("橋", "箸", "端"), s.texts.take(3))
        assertEquals(listOf(2), s.candidates.first().accents.toList())
        assertTrue(s.typeAccent(1))
        assertEquals("1", s.accent)
        assertEquals("箸", s.texts.first())
        assertFalse(s.texts.contains("橋") || s.texts.contains("端"))
        assertTrue(s.texts.contains("歯")) // は ① for the start of the reading
        assertTrue(s.candidates.all { it.accents.contains(1) })
        // ⑫: no word has it, so 2 is refused.
        assertFalse(s.canTypeAccent(2))
        assertFalse(s.typeAccent(2))
        assertEquals("1", s.accent)
        // Backspace takes the digit back first.
        assertTrue(s.backspace())
        assertEquals("", s.accent)
        assertEquals("はし", s.composition)
        assertTrue(s.typeAccent(0))
        assertEquals("端", s.texts.first())
        assertFalse(s.texts.contains("はし")) // kana forms have no accent type
    }

    @Test
    fun accentDigitsAddUp() {
        val s = JapaneseSession(JapaneseLexicon.parse("ながい 長い 10 2\nながいき 長生き 5 12\nながいき 長息 1 3\n"))
        s.typeAll("nagaiki")
        assertTrue(s.typeAccent(1)) // ① none: 1 is the start of ⑫
        assertTrue(s.typeAccent(2))
        assertEquals("12", s.accent)
        assertEquals("長生き", s.texts.first())
        assertFalse(s.texts.contains("長息"))
        assertFalse(s.typeAccent(3)) // at most two digits
    }

    @Test
    fun morae() {
        assertEquals(2, Romaji.morae("きょう"))
        assertEquals(4, Romaji.morae("がっこう"))
        assertEquals(4, Romaji.morae("らーめん"))
        assertEquals(3, Romaji.morae("しゃしん"))
        val s = session()
        s.typeAll("kyou")
        assertEquals(2, s.readingMorae)
        assertEquals(0..1, s.moraRange(0)) // きょ
        assertEquals(2..2, s.moraRange(1)) // う
        assertNull(s.moraRange(2))
        s.reset()
        s.typeAll("hon") // the pending n reads ん: a mora, shown as n
        assertEquals("ほn", s.composition)
        assertEquals(2, s.readingMorae)
        assertEquals(1..1, s.moraRange(1))
        s.reset()
        s.typeAll("hashik") // other pending letters are no mora yet
        assertEquals(2, s.readingMorae)
    }

    @Test
    fun highKeyGivesTheTypeByPosition() {
        val s = session()
        s.typeAll("hashi")
        assertTrue(s.markHigh()) // し, the last mora: ②
        assertEquals("2", s.accent)
        assertEquals("橋", s.texts.first())
        assertTrue(s.markHigh(1)) // は: ①
        assertEquals("1", s.accent)
        assertEquals("箸", s.texts.first())
        assertTrue(s.candidates.all { 1 in it.accents })
        assertTrue(s.markHigh(1)) // the same mora again: cleared
        assertEquals("", s.accent)
        assertFalse(s.markHigh(3)) // beyond the reading
        assertFalse(s.markHigh(0))
        // Backspace drops a type from the high key whole.
        assertTrue(s.markHigh())
        assertTrue(s.backspace())
        assertEquals("", s.accent)
        assertEquals("はし", s.composition)
        // No word of わたし is ②: refused. ③ is わたしたち's.
        s.reset()
        s.typeAll("watashi")
        assertFalse(s.markHigh(2))
        assertEquals("", s.accent)
        assertTrue(s.markHigh())
        assertEquals("私たち", s.texts.first())
    }

    @Test
    fun highKeyWhileTyping() {
        // は + high: ① (歯, and 箸 to come); the type stays while the word is spelled out.
        val s = session()
        s.typeAll("ha")
        assertTrue(s.markHigh())
        assertEquals("1", s.accent)
        assertTrue(s.texts.contains("箸"))
        s.typeAll("shi")
        assertEquals("箸", s.texts.first())
        // After a partial pick the morae count from the rest.
        s.reset()
        s.typeAll("hashiga")
        assertNull(s.select(s.texts.indexOf("箸")))
        assertEquals("箸が", s.composition)
        assertEquals(1, s.readingMorae)
        assertEquals(1..1, s.moraRange(0))
    }

    @Test
    fun katakanaInput() {
        val s = JapaneseSession(JapaneseLexicon.parse(dict + "\nはし はし 300 1")) // and はし written in kana
        s.katakana = true
        s.typeAll("hashi")
        assertEquals("ハシ", s.composition)
        assertEquals("橋", s.texts.first()) // Space still converts
        // Before every hiragana はし, the word written in kana (はし①) too.
        assertTrue(s.texts.indexOf("ハシ") in 0 until s.texts.indexOf("はし"), "${s.texts}")
        assertEquals("ハシ", s.commitRaw()) // Enter: as typed
        s.typeAll("ko-hin")
        assertEquals("コーヒn", s.composition)
        assertEquals("コーヒン", s.commitRaw())
        // Picked words stay as they are; the rest is katakana.
        s.typeAll("hashiga")
        assertNull(s.select(s.texts.indexOf("箸")))
        assertEquals("箸ガ", s.composition)
        // Back to hiragana.
        s.katakana = false
        assertEquals("箸が", s.composition)
        assertTrue(s.texts.indexOf("が") < s.texts.indexOf("ガ"), "${s.texts}")
    }

    @Test
    fun partialSelection() {
        val s = session()
        s.typeAll("hashiga")
        val i = s.texts.indexOf("箸")
        assertTrue(i > 0)
        assertNull(s.select(i))
        assertEquals("箸が", s.composition)
        assertEquals("が", s.texts.first())
        assertEquals("箸が", s.select(0))
        // Picking it taught the lexicon: 箸 now comes first for はし.
        s.typeAll("hashi")
        assertEquals("箸", s.texts.first())
    }

    @Test
    fun accentStaysWhileTypingAndGoesWithThePick() {
        val s = session()
        s.typeAll("hashi")
        assertTrue(s.typeAccent(0))
        s.typeAll("ga")
        assertEquals("0", s.accent)
        assertEquals("端が", s.texts.first())
        val i = s.texts.indexOf("端")
        assertNull(s.select(i))
        assertEquals("", s.accent)
    }

    @Test
    fun trailingLettersAndEnter() {
        val s = session()
        s.typeAll("hashin")
        assertEquals("はしn", s.composition)
        assertEquals("はしん", s.commitRaw())
        s.typeAll("ame")
        assertEquals("雨", s.texts.first())
        assertTrue(s.texts.contains("アメ"))
        s.typeAll("k")
        assertEquals("あめk", s.composition)
        assertEquals("あめk", s.commitRaw())
    }

    @Test
    fun backspaceUnpicksAndUserData() {
        val lex = JapaneseLexicon.parse(dict)
        val s = JapaneseSession(lex)
        s.typeAll("hashiha")
        assertNull(s.select(s.texts.indexOf("端")))
        assertEquals("端は", s.composition)
        s.backspace()
        // Nothing left after 端: it is editable kana again.
        assertEquals("はし", s.composition)
        s.reset()
        s.typeAll("ame")
        s.select(s.texts.indexOf("飴"))
        assertTrue(lex.userDataDirty)
        val data = lex.exportUserData()
        assertEquals("1 飴 あめ\n", data)
        val fresh = JapaneseLexicon.parse(dict)
        fresh.importUserData(data + "garbage\n2 無い ない\n")
        assertEquals("飴", fresh.lookup("あめ").first())
    }
}
