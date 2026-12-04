package com.kmp.pinyin.engine

/**
 * A syllable of the input still being typed, as the current conversion splits it, which can
 * take a tone mark (注音): a complete syllable (hao), an initial (sh) or a half-typed one (zho).
 */
class InputSyllable internal constructor(
    /** Its letters: as typed ("hao", "lv", "sh"), or as read from keypad digits ("426" → "hao"). */
    val letters: String,
    /** The tone the user gave it (1–5), or 0 for none. */
    val tone: Int,
    /** Where it is shown in [PinyinSession.composition]: [start, end). */
    val start: Int,
    val end: Int,
    internal val rawStart: Int,
    internal val rawEnd: Int,
) {
    /** Its five marked forms, tone 1 first: hāo háo hǎo hào hao (an initial: shˉ shˊ shˇ shˋ sh). */
    val variants: List<String> get() = ToneMarks.variants(letters)

    override fun toString() = if (tone == 0) letters else "$letters$tone"
}

/**
 * One composition of the pinyin input method: raw letters typed so far, the candidates
 * they convert to, and the segments the user already picked.
 *
 * Typical flow: [type] letters -> show [composition] and [candidates] -> [select] a
 * candidate. Selecting a candidate that does not cover the whole input fixes that part
 * (e.g. "中" of "zhongguo") and the rest stays editable; once everything is covered
 * [select] returns the text to commit and the session resets.
 *
 * Tone marks ([setTone]) narrow the candidates: with "hao" marked 3 (hǎo), 好 stays and
 * 号 (hào) goes; with just "sh" marked 4 (shˋ), 是 and 上 stay and 声 (shēng) goes.
 *
 * Keypad (九键) input types digits 2–9 for the letters on each key ("64426" → 你好); the
 * composition shows the letters they are read as, and [spellings] / [chooseSpelling] let the
 * user settle what the first ambiguous syllable is spelled. [spellingsAt] / [chooseSpellingAt]
 * do the same for any syllable, a settled one too: its keys are remembered, so "fang" of 3264
 * can become "fan" again.
 *
 * With [toneSeparates] (注音即分词), a tone given to the last syllable ends it: the next
 * letter starts a new syllable (xi + 阴平 + an → xī'an, not xian).
 *
 * Not thread-safe: use one session per input context, from one thread.
 */
class PinyinSession(private val lexicon: Lexicon) : ConversionSession {

    private class Fixed(val candidate: Candidate)

    private class Layout(val composition: String, val syllables: List<InputSyllable>)

    private val decoder = Decoder(lexicon)
    private val raw = StringBuilder()

    /**
     * What was typed for each character of [raw]: the keypad digit a settled spelling stands
     * in for (九键: the letters "fang" keep 3264 here), the character itself otherwise, or a
     * mark for a separator the input method put in ([AUTO], [TONE]).
     */
    private val keys = StringBuilder()
    private val fixed = ArrayList<Fixed>()
    private val marks = ArrayList<ToneMark>()
    private var decoded: Decoded? = null
    private var layout: Layout? = null

    /** Raw typed input, letters and `'` separators. */
    val input: String get() = raw.toString()

    /**
     * 注音即分词: a tone given to the last syllable ends it, so the next letter starts a new
     * syllable (xi + 阴平 + an → xī'an). Letters only: keypad digits are settled with [chooseSpelling].
     */
    var toneSeparates = false

    override val isComposing: Boolean get() = raw.isNotEmpty()

    /** Raw index where the still-unconverted input starts. */
    private val cursor: Int get() = fixed.lastOrNull()?.candidate?.end ?: 0

    private fun decoded(): Decoded =
        decoded ?: decoder.decode(raw.toString(), cursor, marks).also { decoded = it }

    private fun invalidate() {
        decoded = null
        layout = null
    }

    /** Conversion candidates for the unconverted input, best first. */
    val candidates: List<Candidate> get() = if (raw.isEmpty()) emptyList() else decoded().candidates

    override val candidateCount: Int get() = candidates.size

    override fun candidateText(index: Int): String = candidates[index].text

    /**
     * What to show as the composing string: the already-picked text followed by the
     * remaining input split into syllables, e.g. "中国ren'min", with the tones the user
     * marked ("rén'mín"; a neutral tone shows as a dot: "wǒ·men").
     */
    override val composition: String get() = layout().composition

    /** The syllables of the unconverted input that can take a tone mark, in order. */
    val syllables: List<InputSyllable> get() = layout().syllables

    private fun layout(): Layout {
        layout?.let { return it }
        if (raw.isEmpty()) return Layout("", emptyList()).also { layout = it }
        val sb = StringBuilder()
        for (f in fixed) sb.append(f.candidate.text)
        val syllables = ArrayList<InputSyllable>()
        val rest = decoded().sentence
        var first = true
        var literalRun = false
        for (part in rest) {
            if (part.isLiteral) {
                // Runs of literal letters stay together.
                if (!first && !literalRun) sb.append(SEPARATOR)
                sb.append(part.spelling)
            } else {
                for (k in part.starts.indices) {
                    val letters = lettersOf(part, k)
                    val tone = toneAt(part.starts[k], part.ends[k])
                    if (!first && tone != ToneMarks.NEUTRAL) sb.append(SEPARATOR)
                    val at = sb.length
                    when (tone) {
                        0 -> sb.append(letters)
                        ToneMarks.NEUTRAL -> sb.append('·').append(ToneMarks.mark(letters, tone))
                        else -> sb.append(ToneMarks.mark(letters, tone))
                    }
                    syllables.add(InputSyllable(letters, tone, at, sb.length, part.starts[k], part.ends[k]))
                    first = false
                }
            }
            first = false
            literalRun = part.isLiteral
        }
        if (raw.endsWith(SEPARATOR) && rest.isNotEmpty()) sb.append(SEPARATOR)
        return Layout(sb.toString(), syllables).also { layout = it }
    }

    /**
     * The letters of syllable [k] of [part]: as typed, or for keypad digits the start of the
     * syllable they are read as, as long as what was typed.
     */
    private fun lettersOf(part: Part, k: Int): String {
        val typed = raw.substring(part.starts[k], part.ends[k])
        if (typed.none(Syllables::isKeyDigit)) return typed
        return Syllables.spelling(part.syllables[k]).take(typed.length)
    }

    private fun toneAt(start: Int, end: Int): Int =
        marks.firstOrNull { it.start == start && it.end == end }?.tone ?: 0

    /**
     * Gives syllable [index] of [syllables] the tone [tone] (1–5, 5 = neutral), so that only
     * candidates read with that tone there remain; 0, or the tone it already has, clears it.
     * On an initial or a half-typed syllable (sh, zho) the tone applies to every syllable it
     * may become, and it stays as the syllable is spelled out (shˋ + i → shì).
     * Returns false, changing nothing, when no word can be read with that tone there.
     */
    fun setTone(index: Int, tone: Int): Boolean {
        val syllable = syllables.getOrNull(index) ?: return false
        if (tone !in 0..ToneMarks.NEUTRAL) return false
        val old = marks.indexOfFirst { it.start == syllable.rawStart && it.end == syllable.rawEnd }
        val previous = if (old >= 0) marks.removeAt(old) else null
        invalidate()
        if (tone == 0 || tone == previous?.tone) return true
        val loose = Syllables.idOf(syllable.letters) < 0
        if (addMark(ToneMark(syllable.rawStart, syllable.rawEnd, tone, loose))) return true
        if (previous != null) marks.add(previous)
        invalidate()
        return false
    }

    /**
     * Adds [mark] if the input can still be read with it; with no word for that tone there,
     * its letters would only be kept as bare letters.
     */
    private fun addMark(mark: ToneMark): Boolean {
        marks.add(mark)
        invalidate()
        val read = decoded().sentence.any { p ->
            !p.isLiteral && p.starts.indices.any { p.starts[it] == mark.start && p.ends[it] == mark.end }
        }
        if (!read) {
            marks.remove(mark)
            invalidate()
        }
        return read
    }

    /**
     * Appends a letter (a-z, case-insensitive), a keypad digit (2–9, standing for the letters
     * on its key) or a `'` syllable separator.
     * Returns false when [c] is not part of pinyin input (the caller handles it).
     */
    override fun type(c: Char): Boolean {
        val ch = c.lowercaseChar()
        when {
            ch == SEPARATOR -> if (raw.isEmpty()) return false // a doubled one is swallowed below
            ch !in 'a'..'z' && !Syllables.isKeyDigit(ch) -> return false
        }
        if (raw.length >= MAX_INPUT_LENGTH) return true
        if (ch == SEPARATOR && raw.last() == SEPARATOR) {
            keys[keys.length - 1] = SEPARATOR // typed now: a boundary of the user's own
            return true
        }
        // 注音即分词: the tone on the last syllable ended it.
        if (toneSeparates && ch in 'a'..'z' && raw.isNotEmpty() && raw.last() != SEPARATOR &&
            raw.length < MAX_INPUT_LENGTH - 1 && marks.any { it.end == raw.length }
        ) {
            raw.append(SEPARATOR)
            keys.append(TONE)
        }
        var grown: ToneMark? = null
        if (ch != SEPARATOR) {
            // A marked last syllable that the new letter extends: a complete one (ma + n -> man)
            // is no longer it and loses the mark; one still being spelled (sh + i -> shi) keeps it.
            val last = marks.firstOrNull { it.end == raw.length }
            if (last != null && Syllables.canStart(raw.substring(last.start, last.end) + ch)) {
                marks.remove(last)
                if (last.loose) grown = ToneMark(last.start, last.end + 1, last.tone, loose = true)
            }
        }
        raw.append(ch)
        keys.append(ch)
        invalidate()
        grown?.let { addMark(it) }
        return true
    }

    /** Deletes the last typed character. Returns false when there was nothing to delete. */
    override fun backspace(): Boolean {
        if (raw.isEmpty()) return false
        val length = raw.length
        raw.setLength(length - 1)
        keys.setLength(length - 1)
        // A separator the input method put in goes with what came after it: one a tone put in
        // (注音即分词), or one before a settled spelling (九键) that is gone. One after a settled
        // spelling stays: it keeps the spelling apart from what is typed next.
        if (raw.isNotEmpty() && raw.last() == SEPARATOR &&
            (keys.last() == TONE || (keys.last() == AUTO && !isSettled(raw.length - 2)))
        ) {
            raw.setLength(raw.length - 1)
            keys.setLength(keys.length - 1)
        }
        // Un-pick segments whose input is no longer (completely) there, so the user can
        // re-convert it instead of being left with picked text and no input.
        while (fixed.isNotEmpty() && fixed.last().candidate.end >= raw.length) {
            fixed.removeAt(fixed.lastIndex)
        }
        // A tone given while spelling a syllable shrinks back with it (shì -> shˋ); others go.
        val shrunk = marks.firstOrNull { it.loose && it.end == length && it.end - 1 > it.start }
        marks.removeAll { it.end > raw.length }
        invalidate()
        shrunk?.let { addMark(ToneMark(it.start, it.end - 1, it.tone, loose = true)) }
        return true
    }

    /**
     * Picks candidate [index]. Returns the text to commit when the whole input has been
     * converted (the session is then reset), or null while input remains.
     */
    override fun select(index: Int): String? {
        val candidate = candidates.getOrNull(index) ?: return null
        fixed.add(Fixed(candidate))
        marks.removeAll { it.start < candidate.end }
        invalidate()
        if (candidate.end < raw.length) return null
        val text = fixed.joinToString("") { it.candidate.text }
        learn()
        reset()
        return text
    }

    /**
     * What [commitRaw] would commit now: the picked words plus the unconverted letters (keypad
     * digits as the letters they are read as, without separators).
     */
    private val rawText: String
        get() = buildString {
            for (f in fixed) append(f.candidate.text)
            if (firstKeyDigit() < 0) {
                append(raw, cursor, raw.length)
            } else {
                for (part in decoded().sentence) {
                    if (part.isLiteral) append(part.spelling) else for (k in part.starts.indices) append(lettersOf(part, k))
                }
            }
        }

    /** Raw index of the first keypad digit still to convert, or -1. */
    private fun firstKeyDigit(): Int {
        for (i in cursor until raw.length) if (Syllables.isKeyDigit(raw[i])) return i
        return -1
    }

    /**
     * Keypad (九键) input: the spellings the first syllable still typed with digits can have, to
     * settle with [chooseSpelling]. Its reading in the best conversion comes first, then the
     * other syllables its keys spell (longest first), then the letters of its first key:
     * for "64426", "ni", "mi", "m", "n", "o". Empty when no digits are left.
     */
    val spellings: List<String>
        get() {
            val q = firstKeyDigit()
            if (q < 0) return emptyList()
            return spellingsFrom(q, syllables.firstOrNull { it.rawStart == q }?.letters)
        }

    /**
     * Settles the first syllable still typed with keypad digits as [spelling] (one of
     * [spellings]): its digits become those letters, followed by a separator when more input
     * follows. Returns false, changing nothing, if [spelling] does not fit the digits.
     */
    fun chooseSpelling(spelling: String): Boolean {
        val q = firstKeyDigit()
        return q >= 0 && settle(q, spelling)
    }

    /**
     * Keypad (九键) input: the spellings syllable [index] of [syllables] can have, its own
     * first, as [spellings] gives them; a syllable already settled ("fang" of 3264) offers what
     * its keys spell too (fang, dang, fan, …). Empty when it was not typed with digits.
     */
    fun spellingsAt(index: Int): List<String> {
        val syllable = syllables.getOrNull(index) ?: return emptyList()
        return spellingsFrom(syllable.rawStart, syllable.letters)
    }

    /**
     * Settles syllable [index] of [syllables] as [spelling] (one of [spellingsAt]): the keys
     * from there on are read again, so a shorter spelling hands its last keys to the next
     * syllable ("fang'26" → "fan'426"). Returns false, changing nothing, if it does not fit.
     */
    fun chooseSpellingAt(index: Int, spelling: String): Boolean {
        val syllable = syllables.getOrNull(index) ?: return false
        return settle(syllable.rawStart, spelling)
    }

    /** Whether raw[i] is a letter of a settled spelling (it stands in for a keypad digit). */
    private fun isSettled(i: Int): Boolean =
        i >= 0 && i < raw.length && raw[i] in 'a'..'z' && Syllables.isKeyDigit(keys[i])

    /**
     * The raw indices of the keys a spelling at [q] can stand for, at most a syllable's worth.
     * They run on over separators the input method put in, but stop at a separator the user
     * typed, at another settled spelling and at the end.
     */
    private fun keyRun(q: Int): IntArray {
        val run = ArrayList<Int>()
        var i = q
        while (i < raw.length && run.size < Syllables.MAX_LENGTH) {
            if (raw[i] == SEPARATOR) {
                if (keys[i] != AUTO || isSettled(i + 1)) break
            } else {
                run.add(i)
            }
            i++
        }
        return run.toIntArray()
    }

    private fun spellingsFrom(q: Int, own: String?): List<String> {
        if (q < cursor) return emptyList()
        val run = keyRun(q)
        val typed = CharArray(run.size) { keys[run[it]] }.concatToString()
        if (typed.none(Syllables::isKeyDigit)) return emptyList()
        val options = LinkedHashSet<String>()
        own?.let { options.add(it) }
        for (len in typed.length downTo 1) {
            for (id in Syllables.matching(typed.substring(0, len))) options.add(Syllables.spelling(id))
        }
        if (Syllables.isKeyDigit(typed[0])) for (c in Syllables.keyLetters(typed[0])) options.add(c.toString())
        return options.toList()
    }

    /**
     * Writes [spelling] over the keys from raw index [start] ([keyRun]): they are first read
     * as typed again (settled letters back to digits, the input method's separators gone),
     * then the spelling takes its keys, with a separator after it when more input follows
     * and one before it when it does not start the input. A tone stays on the syllable there
     * when the spelling keeps its keys.
     */
    private fun settle(start: Int, spelling: String): Boolean {
        if (start < cursor || spelling.isEmpty()) return false
        val run = keyRun(start)
        if (spelling.length > run.size) return false
        for (k in spelling.indices) {
            val key = keys[run[k]]
            val fits = if (Syllables.isKeyDigit(key)) spelling[k] in Syllables.keyLetters(key) else key == spelling[k]
            if (!fits) return false
        }
        val own = syllables.firstOrNull { it.rawStart == start }
        val tone = own?.let { o -> marks.firstOrNull { it.start == o.rawStart && it.end == o.rawEnd } }
            ?.takeIf { it.end - it.start == spelling.length }?.tone ?: 0
        val last = run.last()
        marks.removeAll { it.start <= last && it.end > start }
        for (i in last downTo start) {
            if (raw[i] == SEPARATOR) dropAt(i) else raw[i] = keys[i]
        }
        for (k in spelling.indices) raw[start + k] = spelling[k]
        var q = start
        val end = q + spelling.length
        if (end < raw.length && raw[end] != SEPARATOR) insertAt(end, AUTO)
        if (q > cursor && raw[q - 1] != SEPARATOR) insertAt(q++, AUTO)
        if (tone != 0) marks.add(ToneMark(q, q + spelling.length, tone, loose = Syllables.idOf(spelling) < 0))
        invalidate()
        return true
    }

    /** Puts a separator the input method made ([key]: [AUTO]) at raw index [i]; marks after it move on. */
    private fun insertAt(i: Int, key: Char) {
        raw.insert(i, SEPARATOR)
        keys.insert(i, key)
        for (m in marks.indices) {
            val mark = marks[m]
            if (mark.start >= i) marks[m] = ToneMark(mark.start + 1, mark.end + 1, mark.tone, mark.loose)
        }
    }

    /** Deletes raw index [i] (no mark is on it); marks after it move back. */
    private fun dropAt(i: Int) {
        raw.deleteAt(i)
        keys.deleteAt(i)
        for (m in marks.indices) {
            val mark = marks[m]
            if (mark.start > i) marks[m] = ToneMark(mark.start - 1, mark.end - 1, mark.tone, mark.loose)
        }
    }

    /** Commits picked text plus the remaining raw letters unconverted (Enter key). */
    override fun commitRaw(): String {
        val text = rawText
        reset()
        return text
    }

    /** Commits the first candidate (Space key). Returns null when there is nothing to commit. */
    override fun commitFirst(): String? {
        var guard = 0
        while (isComposing && guard++ <= MAX_INPUT_LENGTH) {
            if (candidates.isEmpty()) return commitRaw()
            select(0)?.let { return it }
        }
        return null
    }

    override fun reset() {
        raw.clear()
        keys.clear()
        fixed.clear()
        marks.clear()
        invalidate()
    }

    private fun learn() {
        val parts = fixed.flatMap { it.candidate.parts }
        for (p in parts) if (!p.isLiteral) lexicon.learn(p.text, p.syllables)
        // A phrase assembled from several picks is remembered as a new word.
        if (fixed.size > 1 && parts.none { it.isLiteral }) {
            val text = parts.joinToString("") { it.text }
            val syllables = parts.flatMap { it.syllables.asList() }.toIntArray()
            lexicon.learn(text, syllables)
        }
    }

    companion object {
        const val MAX_INPUT_LENGTH = 64
        private const val SEPARATOR = '\''

        /** In [keys]: a separator put in around a settled keypad spelling. */
        private const val AUTO = '|'

        /** In [keys]: a separator a tone put in (注音即分词). */
        private const val TONE = '^'
    }
}
