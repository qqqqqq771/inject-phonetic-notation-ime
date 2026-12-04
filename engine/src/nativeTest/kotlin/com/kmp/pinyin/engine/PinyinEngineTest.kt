package com.kmp.pinyin.engine

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread
import platform.posix.getenv
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.measureTime

@OptIn(ExperimentalForeignApi::class)
internal fun readFile(path: String): ByteArray {
    val f = fopen(path, "rb") ?: error("cannot open $path")
    val out = ArrayList<ByteArray>()
    var total = 0
    try {
        while (true) {
            val buf = ByteArray(1 shl 16)
            val n = buf.usePinned { fread(it.addressOf(0), 1u, buf.size.toULong(), f) }.toInt()
            if (n <= 0) break
            out.add(if (n == buf.size) buf else buf.copyOf(n))
            total += n
        }
    } finally {
        fclose(f)
    }
    val all = ByteArray(total)
    var off = 0
    for (b in out) {
        b.copyInto(all, off)
        off += b.size
    }
    return all
}

@OptIn(ExperimentalForeignApi::class)
private val dictionaryBytes: ByteArray by lazy {
    val path = getenv("PINYIN_DICT")?.toKString() ?: "../dict/pinyin_dict.txt"
    readFile(path)
}

class PinyinEngineTest {
    private fun newLexicon() = Lexicon.parse(dictionaryBytes)
    private val lexicon = newLexicon()

    private fun session(input: String) = PinyinSession(lexicon).also { s -> input.forEach { s.type(it) } }

    private fun top(input: String, n: Int = 5) = session(input).candidates.take(n).map { it.text }

    @Test
    fun syllableTableIsSortedAndRangesWork() {
        assertEquals(Syllables.all.sorted(), Syllables.all)
        val zh = Syllables.prefixRange("zh")!!
        assertTrue(zh.all { Syllables.spelling(it).startsWith("zh") })
        assertEquals(Syllables.idOf("lue"), Syllables.idOf("lve"))
        assertNull(Syllables.prefixRange("zx"))
    }

    @Test
    fun loadsDictionary() {
        assertTrue(lexicon.wordCount > 50_000, "words: ${lexicon.wordCount}")
        assertEquals("中国", lexicon.lookup("zhong", "guo").first())
    }

    @Test
    fun fullSyllables() {
        assertEquals("中国", top("zhongguo").first())
        assertEquals("你好", top("nihao").first())
        assertEquals("我们", top("women").first())
        assertEquals("的", top("de").first())
    }

    @Test
    fun sentence() {
        assertEquals("我是中国人", top("woshizhongguoren").first())
        assertEquals("今天天气很好", top("jintiantianqihenhao").first())
    }

    @Test
    fun abbreviations() {
        assertTrue("中国" in top("zg", 10), top("zg", 10).toString())
        assertTrue("我们" in top("wm", 10), top("wm", 10).toString())
    }

    @Test
    fun halfTypedLastSyllable() {
        assertEquals("中国", top("zhongg").first())
        assertEquals("中", top("zhon").first())
    }

    @Test
    fun ambiguousSegmentation() {
        val xian = top("xian", 10)
        assertTrue("西安" in xian, xian.toString())
        assertTrue("现" in xian || "先" in xian, xian.toString())
        assertEquals("西安", top("xi'an").first())
        assertEquals("方案", top("fangan").first())
    }

    @Test
    fun noAbbreviationInsideFullySpelledInput() {
        val c = top("nihao", 10)
        assertEquals(listOf("你好", "你"), c.take(2), c.toString())
        assertTrue("你会" !in c && "你还" !in c, c.toString())
    }

    @Test
    fun partialCandidatesFollowBestSegmentation() {
        val c = session("zhongguoren").candidates.map { it.text }
        assertEquals(listOf("中国人", "中国"), c.take(2))
        assertTrue(c.indexOf("中") in 2 until c.indexOf("中古").let { if (it < 0) Int.MAX_VALUE else it }, c.take(20).toString())
    }

    @Test
    fun halfTypedReadingIsDemotedWhenInputIsComplete() {
        val c = top("ren", 8)
        assertEquals("人", c.first())
        assertTrue("热闹" !in c, c.toString())
        assertEquals("热闹", top("renao").first())
        // A genuinely unfinished last syllable still expands.
        assertEquals("你好", top("nih").first())
    }

    @Test
    fun compositionShowsSyllables() {
        val s = session("zhongguoren")
        assertEquals("zhong'guo'ren", s.composition)
    }

    @Test
    fun partialSelectionThenCommit() {
        val s = session("zhongguoren")
        val idx = s.candidates.indexOfFirst { it.text == "中国" }
        assertTrue(idx >= 0)
        assertNull(s.select(idx))
        assertTrue(s.isComposing)
        assertEquals("中国ren", s.composition)
        val ren = s.candidates.indexOfFirst { it.text == "人" }
        assertEquals("中国人", s.select(ren))
        assertFalse(s.isComposing)
    }

    @Test
    fun backspaceUndoesPickWhenItsInputIsGone() {
        val s = session("nihao")
        val ni = s.candidates.indexOfFirst { it.text == "你" }
        assertNull(s.select(ni))
        assertEquals("你hao", s.composition)
        repeat(3) { s.backspace() }
        assertEquals("ni", s.input)
        // The pick of 你 is undone because no unconverted input is left behind it.
        assertEquals("ni", s.composition)
        assertTrue(s.backspace())
        assertTrue(s.backspace())
        assertFalse(s.isComposing)
        assertFalse(s.backspace())
    }

    @Test
    fun spaceAndEnter() {
        assertEquals("你好", session("nihao").commitFirst())
        assertEquals("nihao", session("nihao").commitRaw())
    }

    @Test
    fun rejectsNonPinyinCharacters() {
        val s = PinyinSession(lexicon)
        assertFalse(s.type('1'))
        assertFalse(s.type('\''))
        assertTrue(s.type('A'))
        assertEquals("a", s.input)
    }

    @Test
    fun unconvertibleInputStillHasACandidate() {
        val s = session("iphone")
        assertTrue(s.candidates.isNotEmpty())
        assertTrue(s.commitFirst()!!.startsWith("i"))
    }

    @Test
    fun learningPromotesPickedWord() {
        val lex = newLexicon()
        val s = PinyinSession(lex)
        "shi".forEach { s.type(it) }
        val before = s.candidates.map { it.text }
        val target = before[6]
        assertTrue(before.all { it.length == 1 }, "only single characters expected: $before")
        s.reset()
        repeat(3) {
            "shi".forEach { s.type(it) }
            s.select(s.candidates.indexOfFirst { it.text == target })
        }
        "shi".forEach { s.type(it) }
        val after = s.candidates.map { it.text }
        assertTrue(after.indexOf(target) < 6, "$target: $before -> $after")
        assertTrue(lex.userDataDirty)

        // Learned data survives an export/import round trip.
        val data = lex.exportUserData()
        val fresh = newLexicon()
        fresh.importUserData(data)
        val s2 = PinyinSession(fresh)
        "shi".forEach { s2.type(it) }
        assertEquals(after.indexOf(target), s2.candidates.indexOfFirst { it.text == target })
    }

    @Test
    fun learnsPhraseBuiltFromSeveralPicks() {
        val lex = newLexicon()
        val s = PinyinSession(lex)
        "ketelin".forEach { s.type(it) }
        // Assemble 科 + 特 + 林 one by one (not a dictionary word).
        for (ch in listOf("科", "特", "林")) {
            val i = s.candidates.indexOfFirst { it.text == ch }
            assertTrue(i >= 0, "$ch in ${s.candidates.take(20)}")
            s.select(i)
        }
        assertFalse(s.isComposing)
        assertTrue("科特林" !in newLexicon().lookup("ke", "te", "lin"))
        assertTrue("科特林" in lex.lookup("ke", "te", "lin"))
        assertTrue("科特林" in PinyinSession(lex).also { x -> "ketelin".forEach { x.type(it) } }.candidates.take(3).map { it.text })
    }

    @Test
    fun decodingIsFast() {
        val s = PinyinSession(lexicon)
        val text = "zhonghuarenmingongheguowansuishijierenmindatuanjiewansui"
        val t = measureTime {
            for (c in text) {
                s.type(c)
                s.candidates
                s.composition
            }
        }
        println("typing ${text.length} letters with full decode each: $t, top=${s.candidates.first()}")
        assertTrue(t.inWholeMilliseconds < 5_000, "too slow: $t")
    }

    @Test
    fun loadTime() {
        val t = measureTime { Lexicon.parse(dictionaryBytes) }
        println("dictionary parse: $t")
    }

    // ---- Tone marks (注音) narrowing the candidates -----------------------------------

    private fun texts(s: PinyinSession, n: Int = 300) = s.candidates.take(n).map { it.text }

    @Test
    fun toneFiltersCandidates() {
        val s = session("hao")
        assertEquals(listOf("hao"), s.syllables.map { it.letters })
        assertTrue("好" in texts(s) && "号" in texts(s))
        assertTrue(s.setTone(0, 3))
        assertEquals("hǎo", s.composition)
        assertEquals(3, s.syllables[0].tone)
        assertEquals("好", texts(s).first())
        assertTrue("号" !in texts(s), "号 is hào/háo, not hǎo")
        assertTrue("郝" in texts(s))
        // The same tone again clears the mark.
        assertTrue(s.setTone(0, 3))
        assertEquals("hao", s.composition)
        assertTrue("号" in texts(s))
    }

    @Test
    fun toneOnOneSyllableOfAWord() {
        val s = session("aihao")
        assertTrue(s.setTone(1, 4))
        assertEquals("ai'hào", s.composition)
        assertEquals("爱好", texts(s).first())
        assertTrue(s.setTone(1, 3))
        // The word 爱好 (ài hào) is gone; 爱 + 好 (hǎo) may still spell the same text.
        assertTrue(s.candidates.none { it.text == "爱好" && it.parts.size == 1 }, "${texts(s, 10)}")
        assertTrue(s.setTone(0, 4))
        assertEquals("ài'hǎo", s.composition)
        assertEquals(listOf(4, 3), s.syllables.map { it.tone })
    }

    @Test
    fun neutralTone() {
        val s = session("women")
        assertTrue(s.setTone(1, 5))
        assertEquals("wo·men", s.composition)
        assertEquals(2 to 6, s.syllables[1].start to s.syllables[1].end) // the dot is part of it
        assertEquals("我们", texts(s).first())
        assertTrue(s.setTone(1, 2)) // a neutral syllable also takes its character's own tone
        assertEquals("我们", texts(s).first())
    }

    @Test
    fun toneWithNoWordIsRefused() {
        val s = session("zhong")
        assertFalse(s.setTone(0, 2)) // no zhóng
        assertEquals("zhong", s.composition)
        assertEquals(0, s.syllables[0].tone)
        assertTrue(s.setTone(0, 4))
        assertFalse(s.setTone(0, 2))
        assertEquals("zhòng", s.composition)
    }

    @Test
    fun umlautSyllable() {
        val s = session("lv")
        assertTrue(s.setTone(0, 4))
        assertEquals("lǜ", s.composition)
        assertTrue(texts(s).all { it in setOf("绿", "律", "率", "虑", "滤", "氯") || it.length == 1 })
        assertTrue("驴" !in texts(s) && "吕" !in texts(s))
        assertEquals(listOf("lǖ", "lǘ", "lǚ", "lǜ", "lü"), s.syllables[0].variants)
    }

    @Test
    fun marksFollowTheInput() {
        val s = session("hao")
        s.setTone(0, 3)
        "ma".forEach { s.type(it) }
        assertEquals("hǎo'ma", s.composition)
        assertEquals(listOf(3, 0), s.syllables.map { it.tone })
        // Extending the marked last syllable (ma -> man) drops its mark.
        val t = session("ma")
        t.setTone(0, 3)
        t.type('n')
        assertEquals("man", t.composition)
        assertEquals(0, t.syllables[0].tone)
        // Deleting into a marked syllable drops it too.
        s.backspace()
        s.backspace()
        assertEquals(3, s.syllables[0].tone)
        s.backspace()
        assertEquals(0, s.syllables.single().tone)
        assertEquals("ha", s.composition)
    }

    @Test
    fun marksOfAPickedPartAreGone() {
        val s = session("nihao")
        s.setTone(1, 3)
        val ni = s.candidates.indexOfFirst { it.text == "你" }
        assertNull(s.select(ni))
        assertEquals("你hǎo", s.composition)
        assertEquals(listOf("hao"), s.syllables.map { it.letters })
        assertEquals(1, s.syllables[0].start)
        assertTrue("号" !in texts(s))
        assertEquals("你好", s.select(0))
    }

    @Test
    fun learnedPhraseGetsItsCharactersTones() {
        val lex = newLexicon()
        val s = PinyinSession(lex).also { x -> "ketelin".forEach { x.type(it) } }
        for (ch in listOf("科", "特", "林")) s.select(s.candidates.indexOfFirst { it.text == ch })
        assertFalse(s.isComposing)
        val t = PinyinSession(lex).also { x -> "ketelin".forEach { x.type(it) } }
        assertTrue(t.setTone(2, 2)) // 林 lín
        assertTrue("科特林" in texts(t, 5))
        assertTrue(t.setTone(2, 4))
        assertTrue("科特林" !in texts(t))
    }

    // ---- Tones on initials and half-typed syllables: any syllable they start -----------

    @Test
    fun toneOnAnInitial() {
        val s = session("sh")
        assertEquals(listOf("sh"), s.syllables.map { it.letters })
        assertEquals(listOf("shˉ", "shˊ", "shˇ", "shˋ", "sh"), s.syllables[0].variants)
        assertTrue("声" in texts(s) && "是" in texts(s))
        assertTrue(s.setTone(0, 4))
        assertEquals("shˋ", s.composition)
        assertEquals(4, s.syllables[0].tone)
        assertTrue("是" in texts(s) && "上" in texts(s) && "事" in texts(s))
        assertTrue("声" !in texts(s), "声 is shēng")
        assertTrue("诗" !in texts(s) && "书" !in texts(s))
        assertTrue(s.setTone(0, 4)) // cleared
        assertTrue("声" in texts(s))
    }

    @Test
    fun toneOfAnInitialStaysWhileTheSyllableIsSpelled() {
        val s = session("sh")
        s.setTone(0, 4)
        s.type('i')
        assertEquals("shì", s.composition)
        assertEquals(4, s.syllables[0].tone)
        assertEquals("是", texts(s).first())
        assertTrue("诗" !in texts(s) && "十" !in texts(s))
        s.backspace()
        assertEquals("shˋ", s.composition)
        assertTrue("声" !in texts(s))
        s.backspace()
        assertEquals("sˋ", s.composition)
        s.backspace()
        assertFalse(s.isComposing)
        // A new syllable after it leaves the mark where it was.
        val t = session("sh")
        t.setTone(0, 4)
        "'g".forEach { t.type(it) }
        assertEquals("shˋ'g", t.composition)
        assertEquals(listOf(4, 0), t.syllables.map { it.tone })
    }

    @Test
    fun tonesOnAbbreviations() {
        val s = session("zhg")
        assertEquals(listOf("zh", "g"), s.syllables.map { it.letters })
        assertTrue(s.setTone(0, 1))
        assertTrue(s.setTone(1, 2))
        assertEquals("zhˉ'gˊ", s.composition)
        assertEquals("中国", texts(s).first())
        assertTrue(s.setTone(0, 4))
        assertTrue("中国" !in texts(s), "${texts(s, 10)}")
    }

    @Test
    fun toneOnAHalfTypedSyllable() {
        val s = session("zho")
        assertTrue(s.setTone(0, 4))
        assertEquals("zhò", s.composition)
        assertTrue("众" in texts(s) && "重" in texts(s))
        assertTrue("钟" !in texts(s) && "周" !in texts(s))
        "ng".forEach { s.type(it) }
        assertEquals("zhòng", s.composition)
        assertTrue("钟" !in texts(s))
    }

    @Test
    fun toneOnAnInitialWithNoWordIsRefused() {
        val s = session("q")
        val ok = (1..5).filter { s.setTone(0, it).also { set -> if (set) s.setTone(0, 0) } }
        assertTrue(ok.containsAll(listOf(1, 2, 3, 4)), "$ok")
        assertEquals("q", s.composition)
    }

    // ---- Keypad (九键): digits 2–9 stand for the letters on their key --------------------

    @Test
    fun keypadDigitsDecode() {
        val s = session("64426") // ni hao
        assertEquals("你好", texts(s).first())
        assertEquals("ni'hao", s.composition)
        assertEquals(listOf("ni", "hao"), s.syllables.map { it.letters })
        assertEquals("中国", top("94664486").first()) // zhong guo
        assertTrue("中国人" in top("94664486736", 3), "${top("94664486736")}")
    }

    @Test
    fun keypadEnterCommitsTheLettersRead() {
        assertEquals("nihao", session("64426").commitRaw())
        assertEquals("nihao", session("64'426").commitRaw())
    }

    @Test
    fun keypadSeparator() {
        val s = session("64'426")
        assertEquals("ni'hao", s.composition)
        assertEquals("你好", texts(s).first())
    }

    @Test
    fun keypadSpellingOptions() {
        val s = session("64426")
        val options = s.spellings
        assertEquals("ni", options.first())
        assertTrue(options.containsAll(listOf("mi", "m", "n", "o")), "$options")
        assertTrue(options.indexOf("mi") < options.indexOf("m"), "syllables before single letters: $options")
        assertTrue(s.chooseSpelling("mi"))
        assertEquals("mi'426", s.input)
        assertTrue(s.composition.startsWith("mi'"), s.composition)
        assertTrue(texts(s).none { it == "你好" })
        // The next ambiguous syllable is offered now.
        assertTrue(s.spellings.first() in setOf("hao", "gao", "gan", "ham"), "${s.spellings}")
        assertTrue(s.chooseSpelling("hao"))
        assertEquals("mi'hao", s.input)
        assertTrue(s.spellings.isEmpty())
        assertFalse(s.chooseSpelling("x"))
    }

    @Test
    fun keypadChoosingAnInitial() {
        val s = session("9448") // z g …
        assertTrue(s.chooseSpelling("z"))
        assertEquals("z'448", s.input)
        assertTrue(s.chooseSpelling("g"))
        assertEquals("z'g'48", s.input)
        assertFalse(session("64").chooseSpelling("ab")) // not on those keys
    }

    @Test
    fun keypadTones() {
        val s = session("426")
        assertTrue("号" in texts(s))
        assertTrue(s.setTone(0, 3))
        assertTrue("号" !in texts(s) && "好" in texts(s))
        // A tone on an initial typed on the keypad: 7 4 = sh, …
        val t = session("74")
        assertTrue(t.chooseSpelling("sh"))
        assertTrue(t.setTone(0, 4))
        assertTrue("是" in texts(t) && "声" !in texts(t))
    }

    @Test
    fun keypadSpellingsFollowTheSyllable() {
        // 326426: settle fang, then go back to it: its keys offer fang, dang, fan, …
        val s = session("326426")
        assertTrue(s.chooseSpelling("fang"))
        assertEquals("fang'26", s.input)
        assertEquals(s.spellings, s.spellingsAt(1)) // the next one to settle is the last one
        assertTrue("an" in s.spellings, "${s.spellings}")
        val back = s.spellingsAt(0)
        assertEquals("fang", back.first())
        assertTrue(back.containsAll(listOf("fan", "dang", "dan", "d", "e", "f")), "$back")
        // A shorter spelling hands its last key on to the next syllable.
        assertTrue(s.chooseSpellingAt(0, "fan"))
        assertEquals("fan'426", s.input)
        assertTrue("gan" in s.spellings && "hao" in s.spellings, "${s.spellings}")
        assertFalse(s.chooseSpellingAt(0, "hao")) // not on those keys
        assertFalse(s.chooseSpellingAt(5, "a"))
    }

    @Test
    fun keypadSettlingALaterSyllableFirst() {
        // 64426 reads ni'hao; settle the second syllable first.
        val s = session("64426")
        assertTrue(s.chooseSpellingAt(1, "gan"))
        assertEquals("64'gan", s.input) // a separator keeps the digits before it apart
        // The first one now offers what its own keys spell, not ones taking gan's keys.
        assertEquals("ni", s.spellings.first())
        assertTrue(s.spellings.none { it.length > 2 }, "${s.spellings}")
        assertTrue(s.chooseSpelling("mi"))
        assertEquals("mi'gan", s.input)
        // Re-settling one with as many keys keeps the next: mi → ni.
        assertTrue(s.chooseSpellingAt(0, "ni"))
        assertEquals("ni'gan", s.input)
        // A typed separator is the user's: spellings stop there.
        val t = session("326'426")
        assertTrue(t.chooseSpellingAt(1, "hao"))
        assertEquals("326'hao", t.input)
        assertTrue("fang" !in t.spellings, "${t.spellings}")
        // Backspace takes the separator put in before a settled spelling along with it.
        val u = session("64426")
        assertTrue(u.chooseSpellingAt(1, "gan"))
        repeat(3) { u.backspace() }
        assertEquals("64", u.input)
    }

    @Test
    fun keypadSettlingKeepsTheTone() {
        val s = session("64426")
        assertTrue(s.setTone(0, 3)) // nǐ
        assertTrue(s.chooseSpellingAt(0, "ni"))
        assertEquals(3, s.syllables.first().tone)
        assertTrue(s.chooseSpellingAt(0, "m")) // other keys: the tone goes
        assertEquals(0, s.syllables.first().tone)
    }

    @Test
    fun toneSeparatesSyllables() {
        // 注音即分词: xi + 阴平 + an → xī'an.
        val s = session("xi")
        s.toneSeparates = true
        assertTrue(s.setTone(0, 1))
        "an".forEach { s.type(it) }
        assertEquals("xi'an", s.input)
        assertEquals("xī'an", s.composition)
        assertEquals("西安", texts(s).first())
        // Backspace takes the separator along with the letter after it.
        s.backspace()
        s.backspace()
        assertEquals("xi", s.input)
        assertEquals("xī", s.composition)
        // Off (the default): the letter goes on spelling the syllable.
        val t = session("xi")
        assertTrue(t.setTone(0, 1))
        t.type('a')
        assertEquals("xia", t.input)
        // Keypad digits are never split by a tone.
        val u = session("94")
        u.toneSeparates = true
        assertTrue(u.setTone(0, 1))
        u.type('2')
        assertEquals("942", u.input)
    }

    @Test
    fun keypadDecodingIsFast() {
        val s = PinyinSession(lexicon)
        val digits = "946644873669426644749642644" // zhongguorenmingongheguo…
        val t = measureTime {
            for (c in digits) {
                s.type(c)
                s.candidates
                s.composition
                s.spellings
            }
        }
        println("typing ${digits.length} keypad digits with full decode each: $t, top=${s.candidates.first()}")
        assertTrue(t.inWholeMilliseconds < 8_000, "too slow: $t")
    }
}
