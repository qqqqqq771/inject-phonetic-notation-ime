package com.kmp.pinyin.engine.japanese

import com.kmp.pinyin.engine.readFile
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.posix.getenv
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTime

@OptIn(ExperimentalForeignApi::class)
private val lexicon: JapaneseLexicon by lazy {
    val bytes = readFile(getenv("JA_DICT")?.toKString() ?: "../dict/ja_dict.txt")
    lateinit var lex: JapaneseLexicon
    val t = measureTime { lex = JapaneseLexicon.parse(bytes) }
    println("ja dictionary: ${lex.entryCount} entries in $t")
    lex
}

/** The Japanese engine on the real dictionary (dict/ja_dict.txt). */
class JapaneseEngineTest {
    private fun session(romaji: String, accent: String = ""): JapaneseSession {
        val s = JapaneseSession(lexicon)
        romaji.forEach { s.type(it) }
        for (d in accent) assertTrue(s.typeAccent(d - '0'), "accent $d refused for $romaji")
        return s
    }

    private fun first(romaji: String, accent: String = "") = session(romaji, accent).candidates.first().text

    @Test
    fun phrases() {
        val expected = mapOf(
            "watashihagakuseidesu" to "私は学生です",
            "kyouhaiitenkidesune" to "今日はいい天気ですね",
            "nihongowobenkyoushiteimasu" to "日本語を勉強しています",
            "tegamiwokaiteimasu" to "手紙を書いています",
            "ashitahaamegafurudeshou" to "明日は雨が降るでしょう",
            "korehananidesuka" to "これは何ですか",
            "tabemashita" to "食べました",
            "takakatta" to "高かった",
            "kaite" to "書いて",
            "ikimashou" to "行きましょう",
            "yoroshikuonegaishimasu" to "よろしくお願いします",
        )
        for ((romaji, text) in expected) assertEquals(text, first(romaji), romaji)
    }

    @Test
    fun accentTypesPickTheWord() {
        assertEquals("橋", first("hashi"))
        assertEquals("端", first("hashi", "0"))
        assertEquals("箸", first("hashi", "1"))
        assertEquals("橋", first("hashi", "2"))
        assertEquals("飴", first("ame", "0"))
        assertEquals("雨", first("ame", "1"))
        assertEquals("髪", first("kami", "2"))
        // Every candidate left has the type, and the reading in kana is not one of them.
        val s = session("hashi", "1")
        assertTrue(s.candidates.all { 1 in it.accents }, s.candidates.map { it.text }.toString())
        assertFalse(s.candidates.any { it.text == "ハシ" })
        // ⑨ for はし: no word has it.
        assertFalse(s.canTypeAccent(9))
        assertFalse(session("hashi").typeAccent(9))
    }

    @Test
    fun highKeyMarksTheMoraWhereThePitchDrops() {
        val s = session("hashi")
        assertTrue(s.markHigh()) // し: ②
        assertEquals("橋", s.candidates.first().text)
        assertTrue(s.markHigh(1)) // は: ①
        assertEquals("箸", s.candidates.first().text)
        // Pressed while typing, after は: ① stays as the word is spelled out.
        val t = session("ha")
        assertTrue(t.markHigh())
        "shi".forEach { t.type(it) }
        assertEquals("箸", t.candidates.first().text)
        // 弟 is ④: the pitch drops after the fourth mora, the last one.
        val u = session("otouto")
        assertTrue(u.markHigh())
        assertEquals("弟", u.candidates.first().text)
    }

    @Test
    fun accentTypeOfTheFirstWordInAPhrase() {
        // 箸 ① を使う: the type is that of the first word.
        val s = session("hashiwotsukau", "1")
        assertEquals("箸を使う", s.candidates.first().text)
    }

    @Test
    fun typingIsFast() {
        val romaji = "nihongowobenkyoushiteimasukaratomodachitohanashitaidesu"
        lexicon // loaded outside the measurement
        val t = measureTime {
            val s = JapaneseSession(lexicon)
            for (c in romaji) {
                s.type(c)
                s.candidates
            }
        }
        println("typed ${romaji.length} letters, candidates each time: $t")
        assertTrue(t < 2000.milliseconds, "too slow: $t")
    }
}
