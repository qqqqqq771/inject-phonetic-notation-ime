package com.kmp.pinyin.engine.japanese

import com.kmp.pinyin.engine.ConversionSession

/** A conversion candidate of the Japanese input. */
class JapaneseCandidate internal constructor(
    val text: String,
    /** How many characters of the unconverted reading it covers. */
    internal val length: Int,
    /** The dictionary entries it is made of: one for a word, several for a phrase, none for kana. */
    internal val entries: IntArray,
    /** Its pitch-accent types (アクセント型) when it is one dictionary word, else empty. */
    val accents: IntArray,
)

/**
 * One composition of the Japanese input method: romaji typed so far (shown as kana), the
 * candidates the reading converts to, and the words the user already picked.
 *
 * Typical flow: [type] romaji → show [composition] and [candidates] → [select] one. A
 * candidate covering only the start of the reading fixes that part and the rest stays
 * editable; once everything is covered [select] returns the text to commit.
 *
 * Accent types narrow the candidates of the first word: [typeAccent] 1 keeps the words of
 * type ① (箸 of はし, not 橋 ② or 端 ⓪); digits add up to a number, so 1 then 2 asks for ⑫.
 * A digit that would leave no word is refused. [markHigh] (the high-pitch key, 高音键) gives
 * the type by position instead: the mora where the pitch drops (the last high one) makes the
 * type its position, so は of はし asks for ① (箸), し for ② (橋).
 *
 * [katakana] (片假名) shows and commits the reading in katakana (コーヒー, Enter: as typed);
 * conversion stays the same, so Space still converts.
 *
 * Not thread-safe: use one session per input context, from one thread.
 */
class JapaneseSession(private val lexicon: JapaneseLexicon) : ConversionSession {

    private class Fixed(val text: String, val end: Int, val entries: IntArray)

    private class Decoded(
        val candidates: List<JapaneseCandidate>,
        /** The entries that could be the first word (for checking accent digits). */
        val firstWords: IntArray,
    )

    private val buffer = RomajiBuffer()
    private val fixed = ArrayList<Fixed>()
    private val accentDigits = StringBuilder()

    /** The type was given by the high-pitch key: exactly that type, and Backspace drops it whole. */
    private var accentExact = false
    private var decoded: Decoded? = null

    override val isComposing: Boolean get() = !buffer.isEmpty

    /**
     * Katakana input (片假名): the reading is shown, committed with [commitRaw] and offered
     * first in katakana, and kana left unconverted in a phrase are katakana too.
     */
    var katakana: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /** [s] in the kana of the input: hiragana, or katakana when [katakana]. */
    private fun kana(s: String): String = if (katakana) Romaji.toKatakana(s) else s

    /** The accent type typed so far, as digits ("12"), or "" for none. */
    val accent: String get() = accentDigits.toString()

    /** Index in the kana where the unconverted reading starts. */
    private val cursor: Int get() = fixed.lastOrNull()?.end ?: 0

    /** The unconverted reading: kana typed after the picked words, plus pending letters as committed (n → ん). */
    private val reading: String get() = buffer.text.substring(cursor) + buffer.pendingText

    /** What to show: the picked words, then the kana and the letters not yet converted ("私はがくせ", "なk"). */
    override val composition: String
        get() = buildString {
            for (f in fixed) append(f.text)
            append(kana(buffer.text.substring(cursor)))
            append(buffer.pendingShown)
        }

    /**
     * The morae (拍) of the unconverted reading typed so far: きょう 2, がっこう 4. A pending n
     * counts (it reads ん); other pending letters do not.
     */
    val readingMorae: Int
        get() = Romaji.morae(buffer.text, cursor, buffer.text.length) + if (buffer.pendingText == "ん") 1 else 0

    /**
     * Where mora [index] (0-based) of the unconverted reading is shown in [composition], as a
     * range of characters (きょ is one mora; a pending n is its ん), or null when there is no
     * such mora.
     */
    fun moraRange(index: Int): IntRange? {
        if (index < 0) return null
        val shown = fixed.sumOf { it.text.length } - cursor // buffer.text[i] is shown at shown + i
        val t = buffer.text
        var mora = 0
        var i = cursor
        while (i < t.length) {
            val start = i++
            while (i < t.length && Romaji.joinsMora(t[i])) i++
            if (mora++ == index) return (shown + start) until (shown + i)
        }
        if (buffer.pendingText == "ん" && mora == index) {
            return (shown + t.length) until (shown + t.length + buffer.pendingShown.length)
        }
        return null
    }

    /** Conversion candidates of the unconverted reading, best first. */
    val candidates: List<JapaneseCandidate> get() = if (isComposing) decoded().candidates else emptyList()

    override val candidateCount: Int get() = candidates.size

    override fun candidateText(index: Int): String = candidates[index].text

    private fun invalidate() {
        decoded = null
    }

    private fun decoded(): Decoded {
        decoded?.let { return it }
        var d = decode(reading)
        if (d.candidates.isEmpty() && accentDigits.isNotEmpty()) {
            // The input changed under the accent type and no word fits it any more: drop it.
            accentDigits.clear()
            accentExact = false
            d = decode(reading)
        }
        return d.also { decoded = it }
    }

    /**
     * Types a romaji letter (a–z), `-` (ー) or `'` (n' → ん). Returns false when [c] is not
     * romaji input (the caller handles it).
     */
    override fun type(c: Char): Boolean {
        if (!Romaji.accepts(c.lowercaseChar())) return false
        if (c == '\'' && !isComposing) return false
        if (buffer.text.length + buffer.pending.length >= MAX_INPUT_LENGTH) return true
        buffer.type(c)
        invalidate()
        return true
    }

    /**
     * Adds [digit] (0–9) to the accent type of the first word: 1 keeps the words of type ①,
     * and a 2 after it asks for ⑫. Returns false, changing nothing, when no word of the
     * reading has such a type (or nothing is being typed).
     */
    fun typeAccent(digit: Int): Boolean {
        if (!canTypeAccent(digit)) return false
        accentDigits.append('0' + digit)
        accentExact = false
        invalidate()
        return true
    }

    /**
     * The high-pitch key (高音键): mora [mora] (counted from 1; the last one typed by default)
     * is the last high one (アクセント核), so the first word must be of type [mora] — は of
     * はし gives ① (箸), し gives ② (橋). Given again for the same mora, it clears the type.
     * Returns false, changing nothing, when no word of the reading has that type.
     */
    fun markHigh(mora: Int = readingMorae): Boolean {
        if (!isComposing || mora !in 1..readingMorae) return false
        val digits = mora.toString()
        if (accentExact && accent == digits) {
            clearAccent()
            return true
        }
        if (decoded().firstWords.none { lexicon.accentMatches(it, digits, exact = true) }) return false
        accentDigits.setLength(0)
        accentDigits.append(digits)
        accentExact = true
        invalidate()
        return true
    }

    /** Whether [typeAccent] with [digit] would be accepted. */
    fun canTypeAccent(digit: Int): Boolean {
        if (!isComposing || digit !in 0..9) return false
        if (accentDigits.length >= 2) return false
        val digits = accent + ('0' + digit)
        return decoded().firstWords.any { lexicon.accentMatches(it, digits, exact = false) }
    }

    /** Clears the accent type. */
    fun clearAccent() {
        if (accentDigits.isEmpty()) return
        accentDigits.clear()
        accentExact = false
        invalidate()
    }

    /**
     * Deletes the last accent digit if there is one (a type from the high-pitch key goes
     * whole), else the last pending letter or kana. Returns false when there was nothing to delete.
     */
    override fun backspace(): Boolean {
        if (accentDigits.isNotEmpty()) {
            if (accentExact) accentDigits.clear() else accentDigits.setLength(accentDigits.length - 1)
            accentExact = false
            invalidate()
            return true
        }
        if (!buffer.backspace()) return false
        // Un-pick words whose reading is no longer (completely) there, and the last one when
        // nothing after it is left, so the user can convert it again.
        while (fixed.isNotEmpty()) {
            val end = fixed.last().end
            if (end < buffer.text.length || (end == buffer.text.length && buffer.pending.isNotEmpty())) break
            fixed.removeAt(fixed.lastIndex)
        }
        invalidate()
        return true
    }

    /**
     * Picks candidate [index]. Returns the text to commit when the whole input has been
     * converted (the session is then reset), or null while input remains.
     */
    override fun select(index: Int): String? {
        val candidate = candidates.getOrNull(index) ?: return null
        val end = cursor + candidate.length
        // Pending letters the candidate covers become part of the kana (n → ん).
        if (end > buffer.text.length) buffer.flush()
        fixed.add(Fixed(candidate.text, minOf(end, buffer.text.length), candidate.entries))
        accentDigits.clear()
        accentExact = false
        invalidate()
        if (cursor < buffer.text.length || buffer.pending.isNotEmpty()) return null
        val text = fixed.joinToString("") { it.text }
        for (f in fixed) for (e in f.entries) lexicon.learn(e)
        reset()
        return text
    }

    /** Commits the picked words plus the rest as kana (Enter key). */
    override fun commitRaw(): String {
        val text = buildString {
            for (f in fixed) append(f.text)
            append(kana(reading))
        }
        reset()
        return text
    }

    /** Commits the first candidate, repeatedly (Space key). Returns null when there is nothing to commit. */
    override fun commitFirst(): String? {
        var guard = 0
        while (isComposing && guard++ <= MAX_INPUT_LENGTH) {
            if (candidates.isEmpty()) return commitRaw()
            select(0)?.let { return it }
        }
        return null
    }

    override fun reset() {
        buffer.clear()
        fixed.clear()
        accentDigits.clear()
        accentExact = false
        invalidate()
    }

    // ---- Conversion ----------------------------------------------------------------------

    private fun decode(c: String): Decoded {
        val n = c.length
        if (n == 0) return Decoded(emptyList(), IntArray(0))
        val maxLen = JapaneseLexicon.MAX_READING

        // best[i * K + p]: the cheapest reading of c[i, n) after a word of kind p (or the start);
        // its first word ends at stepEnd[...], is entry stepEntry[...] (-1: one kana as is) of
        // kind stepKind[...].
        val best = FloatArray((n + 1) * K)
        val stepEnd = IntArray((n + 1) * K)
        val stepEntry = IntArray((n + 1) * K)
        val stepKind = IntArray((n + 1) * K)
        for (p in 0 until K) best[n * K + p] = connect(p, END)
        val kindCost = FloatArray(KINDS)
        val kindEntry = IntArray(KINDS)
        for (i in n - 1 downTo 0) {
            for (p in 0 until K) {
                best[i * K + p] = connect(p, JapaneseLexicon.WORD) + UNKNOWN_COST + best[(i + 1) * K + JapaneseLexicon.WORD]
                stepEnd[i * K + p] = i + 1
                stepEntry[i * K + p] = -1
                stepKind[i * K + p] = JapaneseLexicon.WORD
            }
            lexicon.forEachMatch(c, i, maxLen) { len, from, to ->
                // The cheapest entry of each kind for c[i, i + len).
                kindCost.fill(Float.MAX_VALUE)
                for (e in from until to) {
                    val k = lexicon.kind(e)
                    val ce = lexicon.cost(e)
                    if (ce < kindCost[k]) {
                        kindCost[k] = ce
                        kindEntry[k] = e
                    }
                }
                for (k in 0 until KINDS) {
                    if (kindCost[k] == Float.MAX_VALUE) continue
                    val rest = kindCost[k] + WORD_PENALTY + best[(i + len) * K + k]
                    for (p in 0 until K) {
                        val total = connect(p, k) + rest
                        if (total < best[i * K + p]) {
                            best[i * K + p] = total
                            stepEnd[i * K + p] = i + len
                            stepEntry[i * K + p] = kindEntry[k]
                            stepKind[i * K + p] = k
                        }
                    }
                }
            }
        }

        // The words the reading can start with, and (from two kana on) the words it may be the start of.
        val first = ArrayList<Int>()
        val firstLen = ArrayList<Int>()
        lexicon.forEachMatch(c, 0, maxLen) { len, from, to ->
            for (e in from until to) {
                first.add(e)
                firstLen.add(len)
            }
        }
        // Gathered from one kana on, for checking accent types (の + ① may be 飲む); shown from
        // MIN_PREDICTION kana on, or once a type narrows them.
        val predictions = ArrayList<Int>()
        run {
            val range = lexicon.prefixRange(c)
            val from = (range ushr 32).toInt()
            val to = range.toInt()
            for (e in from until to) if (lexicon.readingLength(e) > n) predictions.add(e)
        }

        val digits = accent
        // Exact types when some word has one ("1": ①), else types starting with the digits (⑩–⑲).
        val exact = digits.isEmpty() || accentExact ||
            first.any { lexicon.accentMatches(it, digits, true) } ||
            predictions.any { lexicon.accentMatches(it, digits, true) }
        fun fits(e: Int) = digits.isEmpty() || lexicon.accentMatches(e, digits, exact)

        val out = ArrayList<JapaneseCandidate>()
        val seen = HashSet<String>()
        val katakanaForm = Romaji.toKatakana(c)
        fun add(text: String, length: Int, entries: IntArray, accents: IntArray) {
            // Typing katakana: the reading in katakana comes before any hiragana spelling of it
            // (a word written in kana, such as はし①, too).
            if (katakana && length == n && text == c && text != katakanaForm && seen.add("$n\u0000$katakanaForm")) {
                out.add(JapaneseCandidate(katakanaForm, n, IntArray(0), IntArray(0)))
            }
            if (seen.add("$length\u0000$text")) out.add(JapaneseCandidate(text, length, entries, accents))
        }
        fun word(e: Int, length: Int) = add(lexicon.surface(e), length, intArrayOf(e), lexicon.accents(e))

        // 1. The best phrase for the whole reading (its first word of the accent type, if one is set).
        var start = -1
        var firstEnd = 0
        var firstKind = JapaneseLexicon.WORD
        if (digits.isEmpty()) {
            start = stepEntry[START]
            firstEnd = stepEnd[START]
            firstKind = stepKind[START]
        } else {
            var bestCost = Float.MAX_VALUE
            for (k in first.indices) {
                val e = first[k]
                if (!fits(e)) continue
                val kind = lexicon.kind(e)
                val total = connect(START, kind) + lexicon.cost(e) + best[firstLen[k] * K + kind]
                if (total < bestCost) {
                    bestCost = total
                    start = e
                    firstEnd = firstLen[k]
                    firstKind = kind
                }
            }
        }
        if ((digits.isEmpty() || start >= 0) && firstEnd < n) {
            val text = StringBuilder()
            val entries = ArrayList<Int>()
            if (start >= 0) {
                text.append(lexicon.surface(start))
                entries.add(start)
            } else {
                text.append(kana(c.substring(0, firstEnd)))
            }
            var i = firstEnd
            var p = firstKind
            while (i < n) {
                val at = i * K + p
                val e = stepEntry[at]
                if (e >= 0) {
                    text.append(lexicon.surface(e))
                    entries.add(e)
                } else {
                    text.append(kana(c.substring(i, stepEnd[at])))
                }
                p = stepKind[at]
                i = stepEnd[at]
            }
            add(text.toString(), n, entries.toIntArray(), IntArray(0))
        }

        // 2. Words for the whole reading.
        first.indices.filter { firstLen[it] == n && fits(first[it]) }
            .sortedBy { lexicon.cost(first[it]) }
            .forEach { word(first[it], n) }

        // 3. The reading itself, in hiragana and katakana (katakana first when typing it).
        if (digits.isEmpty()) {
            val forms = listOf(c, Romaji.toKatakana(c))
            for (form in if (katakana) forms.reversed() else forms) add(form, n, IntArray(0), IntArray(0))
        }

        // 4. Longer words the reading is the start of.
        if (n >= MIN_PREDICTION || digits.isNotEmpty()) {
            predictions.filter { fits(it) }.sortedBy { lexicon.cost(it) }.take(MAX_PREDICTIONS).forEach { word(it, n) }
        }

        // 5. Words for the start of the reading, longest first.
        first.indices.filter { firstLen[it] < n && fits(first[it]) }
            .sortedWith(compareByDescending<Int> { firstLen[it] }.thenBy { lexicon.cost(first[it]) })
            .forEach { word(first[it], firstLen[it]) }

        val firstWords = IntArray(first.size + predictions.size)
        for (k in first.indices) firstWords[k] = first[k]
        for (k in predictions.indices) firstWords[first.size + k] = predictions[k]
        return Decoded(out, firstWords)
    }

    companion object {
        const val MAX_INPUT_LENGTH = 64

        /** The extra cost of each word in a phrase: fewer, longer words read better. */
        private const val WORD_PENALTY = 2.5f

        /** Word kinds (JapaneseLexicon.WORD, STEM, FUNCTION), plus the start and end of the phrase. */
        private const val KINDS = 3
        private const val START = KINDS
        private const val END = KINDS + 1
        private const val K = KINDS + 1 // "previous" states: the kinds and the start

        /**
         * What it costs for a word of kind [next] (or the end) to follow one of kind [prev] (or
         * the start): a stem wants a function word after it (書い|て, 食べ|ます), and a phrase
         * seldom starts with a particle or strings particles together (は|し is not 橋).
         */
        private fun connect(prev: Int, next: Int): Float = when {
            prev == START && next == JapaneseLexicon.FUNCTION -> 3f
            prev == JapaneseLexicon.STEM && next == JapaneseLexicon.FUNCTION -> -2f
            prev == JapaneseLexicon.STEM -> 3f // another word, or the end
            prev == JapaneseLexicon.FUNCTION && next == JapaneseLexicon.FUNCTION -> 1f
            else -> 0f
        }

        /** The cost of a kana read as itself (no dictionary word): worse than any word. */
        private const val UNKNOWN_COST = 28f
        private const val MIN_PREDICTION = 2
        private const val MAX_PREDICTIONS = 12
    }
}
