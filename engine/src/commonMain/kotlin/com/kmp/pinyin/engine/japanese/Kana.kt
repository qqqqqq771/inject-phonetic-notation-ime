package com.kmp.pinyin.engine.japanese

/**
 * Romaji (ローマ字) as Japanese input methods read it, one letter at a time: [convert] turns
 * the letters waiting in a [RomajiBuffer] into hiragana as soon as they spell a kana.
 *
 * Besides the table: a doubled consonant is っ (kk → っk), n before a consonant is ん
 * (onna → おんな, honda → ほんだ), nn is one ん (honnda → ほんだ, konnnichiha → こんにちは),
 * n' is ん (tan'i → たんい) and - is ー. Letters that spell nothing are kept as letters.
 */
internal object Romaji {
    private const val VOWELS = "aiueo"

    private val TABLE: Map<String, String> = HashMap<String, String>().apply {
        fun row(consonant: String, kana: String) {
            val parts = kana.split(' ')
            for (k in 0 until 5) put(consonant + VOWELS[k], parts[k])
        }
        row("", "あ い う え お")
        row("k", "か き く け こ")
        row("g", "が ぎ ぐ げ ご")
        row("s", "さ し す せ そ")
        row("z", "ざ じ ず ぜ ぞ")
        row("t", "た ち つ て と")
        row("d", "だ ぢ づ で ど")
        row("n", "な に ぬ ね の")
        row("h", "は ひ ふ へ ほ")
        row("b", "ば び ぶ べ ぼ")
        row("p", "ぱ ぴ ぷ ぺ ぽ")
        row("m", "ま み む め も")
        row("y", "や い ゆ いぇ よ")
        row("r", "ら り る れ ろ")
        row("w", "わ うぃ う うぇ を")
        row("l", "ぁ ぃ ぅ ぇ ぉ")
        row("x", "ぁ ぃ ぅ ぇ ぉ")
        row("v", "ゔぁ ゔぃ ゔ ゔぇ ゔぉ")
        row("f", "ふぁ ふぃ ふ ふぇ ふぉ")
        row("j", "じゃ じ じゅ じぇ じょ")
        row("q", "くぁ くぃ く くぇ くぉ")
        row("c", "か し く せ こ")
        row("sh", "しゃ し しゅ しぇ しょ")
        row("ch", "ちゃ ち ちゅ ちぇ ちょ")
        row("ts", "つぁ つぃ つ つぇ つぉ")
        row("ky", "きゃ きぃ きゅ きぇ きょ")
        row("gy", "ぎゃ ぎぃ ぎゅ ぎぇ ぎょ")
        row("sy", "しゃ しぃ しゅ しぇ しょ")
        row("zy", "じゃ じぃ じゅ じぇ じょ")
        row("jy", "じゃ じぃ じゅ じぇ じょ")
        row("ty", "ちゃ ちぃ ちゅ ちぇ ちょ")
        row("cy", "ちゃ ちぃ ちゅ ちぇ ちょ")
        row("dy", "ぢゃ ぢぃ ぢゅ ぢぇ ぢょ")
        row("ny", "にゃ にぃ にゅ にぇ にょ")
        row("hy", "ひゃ ひぃ ひゅ ひぇ ひょ")
        row("by", "びゃ びぃ びゅ びぇ びょ")
        row("py", "ぴゃ ぴぃ ぴゅ ぴぇ ぴょ")
        row("my", "みゃ みぃ みゅ みぇ みょ")
        row("ry", "りゃ りぃ りゅ りぇ りょ")
        row("fy", "ふゃ ふぃ ふゅ ふぇ ふょ")
        row("vy", "ゔゃ ゔぃ ゔゅ ゔぇ ゔょ")
        row("th", "てゃ てぃ てゅ てぇ てょ")
        row("dh", "でゃ でぃ でゅ でぇ でょ")
        row("wh", "うぁ うぃ う うぇ うぉ")
        row("kw", "くぁ くぃ く くぇ くぉ")
        row("gw", "ぐぁ ぐぃ ぐ ぐぇ ぐぉ")
        row("tw", "とぁ とぃ とぅ とぇ とぉ")
        row("dw", "どぁ どぃ どぅ どぇ どぉ")
        row("xy", "ゃ ぃ ゅ ぇ ょ")
        row("ly", "ゃ ぃ ゅ ぇ ょ")
        for (s in listOf("xtu", "ltu", "xtsu", "ltsu")) put(s, "っ")
        put("xwa", "ゎ")
        put("lwa", "ゎ")
        put("xka", "ゕ")
        put("lka", "ゕ")
        put("xke", "ゖ")
        put("lke", "ゖ")
        put("xn", "ん")
    }

    /** Every proper prefix of a table entry: letters that may still become a kana. */
    private val PREFIXES: Set<String> = HashSet<String>().apply {
        for (key in TABLE.keys) for (k in 1 until key.length) add(key.substring(0, k))
    }

    /** Whether romaji input accepts [c]: a letter, `-` (ー) or `'` (ends an n: n' → ん). */
    fun accepts(c: Char): Boolean = c in 'a'..'z' || c == '-' || c == '\''

    /**
     * Converts as much of [b]'s pending letters as possible, appending the kana to its text.
     * Letters that may still spell a kana stay pending.
     */
    fun convert(b: RomajiBuffer) {
        val p = b.pending
        while (p.isNotEmpty()) {
            if (p[0] == 'n' && p.length >= 2) {
                val next = p[1]
                if (next == 'n') {
                    // The first n of nn is ん; the second only waits to see whether a vowel follows.
                    if (!b.nDoubled) b.text.append('ん')
                    p.deleteAt(0)
                    b.nDoubled = !b.nDoubled
                    continue
                }
                if (next !in VOWELS && next != 'y') {
                    if (!b.nDoubled) b.text.append('ん')
                    p.deleteAt(0)
                    b.nDoubled = false
                    continue
                }
            }
            val key = p.toString()
            TABLE[key]?.let {
                b.text.append(it)
                p.clear()
                b.nDoubled = false
                return
            }
            if (key in PREFIXES) return
            if (p.length >= 2 && p[0] != 'n' && p[0] !in VOWELS && (p[0] == p[1] || (p[0] == 't' && p[1] == 'c'))) {
                b.text.append('っ') // kk, tt, ss…, and tch (matcha → まっちゃ)
                p.deleteAt(0)
                b.nDoubled = false
                continue
            }
            // Spells nothing: the first letter stays a letter.
            b.text.append(p[0])
            p.deleteAt(0)
            b.nDoubled = false
        }
    }

    /** Hiragana → katakana (ー and other characters unchanged). */
    /** Whether [c] is a small kana that joins the mora before it (ゃ of きゃ). っ, ん and ー are morae of their own. */
    fun joinsMora(c: Char): Boolean = c in "ぁぃぅぇぉゃゅょゎァィゥェォャュョヮ"

    /** The number of morae (拍) in [s] from [from] until [to]: きょう 2, がっこう 4, らーめん 4. */
    fun morae(s: CharSequence, from: Int = 0, to: Int = s.length): Int {
        var n = 0
        for (i in from until to) if (!joinsMora(s[i]) || i == from) n++
        return n
    }

    fun toKatakana(s: String): String = buildString(s.length) {
        for (c in s) append(if (c in 'ぁ'..'ゖ' || c == 'ゝ' || c == 'ゞ') c + 0x60 else c)
    }
}

/**
 * Romaji being typed: the kana it spells so far ([text]) and the letters that do not spell
 * one yet ([pending]: "k", "ky", "ts", "n").
 */
internal class RomajiBuffer {
    val text = StringBuilder()
    val pending = StringBuilder()

    /** The pending "n" is the second of "nn", whose ん is already in [text]. */
    var nDoubled = false

    val isEmpty: Boolean get() = text.isEmpty() && pending.isEmpty()

    /** Types a letter, `-` or `'`; false (nothing changed) for any other character. */
    fun type(c: Char): Boolean {
        val ch = c.lowercaseChar()
        when (ch) {
            '-' -> {
                flush()
                text.append('ー')
            }
            '\'' -> flush()
            in 'a'..'z' -> {
                pending.append(ch)
                Romaji.convert(this)
            }
            else -> return false
        }
        return true
    }

    /** The pending letters as they would be committed: n → ん, others as letters. */
    val pendingText: String
        get() = when {
            pending.isEmpty() -> ""
            pending.length == 1 && pending[0] == 'n' -> if (nDoubled) "" else "ん"
            else -> pending.toString()
        }

    /** What to show for the pending letters: as typed, except an n already shown as ん. */
    val pendingShown: String get() = if (nDoubled && pending.length == 1) "" else pending.toString()

    /** Turns the pending letters into text (n → ん). */
    fun flush() {
        text.append(pendingText)
        pending.clear()
        nDoubled = false
    }

    /**
     * Deletes the last pending letter, or else the last character of [text] (one kana, as
     * Japanese input methods do). Returns false when there was nothing to delete.
     */
    fun backspace(): Boolean {
        when {
            pending.isNotEmpty() -> {
                // The second n of nn is not shown on its own: delete the ん it stands with.
                if (nDoubled && pending.length == 1 && text.isNotEmpty()) text.setLength(text.length - 1)
                pending.setLength(pending.length - 1)
                nDoubled = false
            }
            text.isNotEmpty() -> text.setLength(text.length - 1)
            else -> return false
        }
        return true
    }

    fun clear() {
        text.clear()
        pending.clear()
        nDoubled = false
    }
}
