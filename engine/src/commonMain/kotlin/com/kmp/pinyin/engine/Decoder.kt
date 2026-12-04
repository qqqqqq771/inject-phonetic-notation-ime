package com.kmp.pinyin.engine

/**
 * One piece of converted text: a dictionary word (or a literal letter that could not be
 * converted) together with the raw input it covers.
 */
class Part internal constructor(
    val text: String,
    /** Syllable ids spelling [text]; empty for literal (unconverted) letters. */
    internal val syllables: IntArray,
    /** Raw input split into syllables, e.g. "zhong'guo". */
    val spelling: String,
    internal val word: Word?,
    /** Input position (apostrophes skipped) after each syllable. */
    internal val boundaries: IntArray,
    /** Raw input index of each syllable's first letter. */
    internal val starts: IntArray,
    /** Raw input index right after each syllable's last letter. */
    internal val ends: IntArray,
) {
    val isLiteral: Boolean get() = word == null
}

/** A conversion candidate shown to the user. */
class Candidate internal constructor(
    val text: String,
    internal val parts: List<Part>,
    /** Raw input index (apostrophes skipped) right after the input this candidate consumes. */
    internal val end: Int,
    internal val cost: Float,
) {
    override fun toString(): String = text
}

/**
 * A tone the user gave one syllable of the input (注音): raw input [start, end) is read with
 * [tone] (1–5). Letters that spell a complete syllable (hao) must be read as exactly that
 * syllable; a [loose] mark, given to an initial or a half-typed syllable (sh, zho), lets
 * them stand for any syllable they start (shˋ: shì, shàng, shèng, …).
 */
internal class ToneMark(val start: Int, val end: Int, val tone: Int, val loose: Boolean)

/** Result of decoding the not-yet-converted tail of the input. */
internal class Decoded(
    /** Best whole-tail conversion (the "sentence"), as consecutive parts. */
    val sentence: List<Part>,
    val candidates: List<Candidate>,
)

/**
 * Converts a raw pinyin string into candidates.
 *
 * The input is turned into a lattice of syllable edges:
 *  - full syllables ("zhong")                         penalty 0
 *  - initials used as abbreviations ("z", "zh")      [ABBR_PENALTY]
 *  - a half-typed last syllable ("zho" -> zhong)     [PARTIAL_PENALTY]
 * Keypad (九键) digits stand for the letters on their key, so a span of the input can be
 * several syllables at once ("426": hao, gao, gan, …): one edge per run of syllable ids.
 * Words are matched by walking the syllable trie along lattice paths. A unigram Viterbi
 * pass over word costs (-log frequency) yields the best sentence; the candidate list is
 * that sentence followed by every word starting at the cursor, longest coverage first.
 *
 * Tone marks restrict both: the letters of a marked syllable must be read as one syllable
 * (exactly that one if they spell a complete syllable, else any syllable they start), by
 * words that can carry the marked tone there (hǎo keeps 好, drops 号; shˋ keeps 是, drops 声).
 */
internal class Decoder(private val lexicon: Lexicon) {

    private class Edge(val end: Int, val range: IntRange, var penalty: Float, val kind: Int)

    /** The syllables a span typed with keypad digits spells: in full, as a start only, as an initial. */
    private class KeypadMatch(val full: List<IntRange>, val start: List<IntRange>, val initials: List<IntRange>)

    private val keypadMatches = HashMap<String, KeypadMatch>()

    private fun keypadMatch(typed: String): KeypadMatch {
        keypadMatches[typed]?.let { return it }
        if (keypadMatches.size > MAX_KEYPAD_CACHE) keypadMatches.clear()
        val full = Syllables.matching(typed)
        val start = Syllables.matchingStart(typed).filter { it !in full }.toIntArray()
        val initials = Syllables.initialsSpelledBy(typed).map { Syllables.prefixRange(it)!! }
        return KeypadMatch(runs(full), runs(start), initials).also { keypadMatches[typed] = it }
    }

    /** Ascending ids as runs of consecutive ids. */
    private fun runs(ids: IntArray): List<IntRange> {
        val out = ArrayList<IntRange>()
        var k = 0
        while (k < ids.size) {
            var e = k
            while (e + 1 < ids.size && ids[e + 1] == ids[e] + 1) e++
            out.add(ids[k]..ids[e])
            k = e + 1
        }
        return out
    }

    fun decode(input: String, from: Int, marks: List<ToneMark> = emptyList()): Decoded {
        val n = input.length
        val start = norm(input, from)
        if (start >= n) return Decoded(emptyList(), emptyList())

        val edges = arrayOfNulls<List<Edge>>(n)
        for (i in start until n) {
            if (input[i] == '\'') continue
            val all = buildEdges(input, i)
            edges[i] = if (marks.isEmpty()) all else all.filter { fits(i, it, marks) }
        }

        // When the whole input is already spelled out with complete syllables ("ren"),
        // reading its end as a half-typed syllable ("re" + "n..." -> 热闹) is unlikely.
        val exact = BooleanArray(n + 1)
        exact[n] = true
        for (i in n - 1 downTo start) {
            exact[i] = if (input[i] == '\'') exact[i + 1]
            else edges[i]?.any { it.kind == FULL && exact[norm(input, it.end)] } == true
        }
        if (exact[start]) {
            for (list in edges) list?.forEach { if (it.kind == PARTIAL) it.penalty += EXACT_INPUT_PARTIAL_PENALTY }
        }

        // ---- Viterbi over input positions -------------------------------------------
        val best = FloatArray(n + 1) { Float.MAX_VALUE }
        val backStart = IntArray(n + 1) { -1 }
        val backPart = arrayOfNulls<Part>(n + 1)
        best[start] = 0f

        for (i in start until n) {
            if (input[i] == '\'' || best[i] == Float.MAX_VALUE) continue
            val base = best[i]
            // A literal letter keeps every position reachable.
            val litEnd = norm(input, i + 1)
            val litCost = base + LITERAL_COST
            if (litCost < best[litEnd]) {
                best[litEnd] = litCost
                backStart[litEnd] = i
                backPart[litEnd] = Part(
                    input[i].toString(), IntArray(0), input[i].toString(), null,
                    intArrayOf(litEnd), intArrayOf(i), intArrayOf(i + 1),
                )
            }
            walk(input, edges, marks, i, bestOnly = true) { word, syllables, ends, end, penalty ->
                val c = base + lexicon.cost(word) + penalty
                if (c < best[end]) {
                    best[end] = c
                    backStart[end] = i
                    backPart[end] = makePart(input, word, syllables, i, ends)
                }
            }
        }

        val sentence = ArrayList<Part>()
        var p = n
        while (p > start) {
            sentence.add(backPart[p]!!)
            p = backStart[p]
        }
        sentence.reverse()

        // ---- Candidates ---------------------------------------------------------------
        // A word is only offered if the input after it can still be spelled with syllables
        // ("sh" from "shi" would leave an unconvertible "i").
        val spellable = BooleanArray(n + 1)
        spellable[n] = true
        for (i in n - 1 downTo start) {
            spellable[i] = if (input[i] == '\'') spellable[i + 1]
            else edges[i]?.any { spellable[norm(input, it.end)] } == true
        }
        // Words that do not cover the whole input should follow the best sentence's syllable
        // split: for "zhong'guo'ren", 中 (zhong) is a better second choice than 中古 (zhong'gu).
        val sentenceBoundaries = BooleanArray(n + 1)
        for (part in sentence) for (b in part.boundaries) sentenceBoundaries[b] = true

        val words = ArrayList<Candidate>()
        walk(input, edges, marks, start, bestOnly = false) { word, syllables, ends, end, penalty ->
            if (!spellable[end]) return@walk
            val part = makePart(input, word, syllables, start, ends)
            words.add(Candidate(word.text, listOf(part), end, lexicon.cost(word) + penalty))
        }
        fun aligned(c: Candidate): Boolean =
            c.end == n || c.parts.all { p -> p.boundaries.all { sentenceBoundaries[it] } }
        words.sortWith(
            compareBy<Candidate> { if (aligned(it)) 0 else 1 }
                .thenByDescending { it.end }
                .thenBy { it.cost },
        )

        val result = ArrayList<Candidate>()
        val seen = HashSet<String>()
        if (sentence.size > 1 || words.isEmpty()) {
            val text = sentence.joinToString("") { it.text }
            result.add(Candidate(text, sentence, n, best[n]))
            seen.add(text)
        }
        for (c in words) {
            if (result.size >= MAX_CANDIDATES) break
            if (seen.add(c.text)) result.add(c)
        }
        return Decoded(sentence, result)
    }

    private fun makePart(input: String, word: Word, syllables: IntArray, start: Int, ends: IntArray): Part {
        val sb = StringBuilder()
        val boundaries = IntArray(syllables.size)
        val starts = IntArray(syllables.size)
        var s = start
        for (k in syllables.indices) {
            if (k > 0) sb.append('\'')
            starts[k] = s
            sb.append(input, s, ends[k])
            s = norm(input, ends[k])
            boundaries[k] = s
        }
        return Part(word.text, syllables, sb.toString(), word, boundaries, starts, ends)
    }

    /**
     * An edge may not cut through a marked syllable; on one, it must cover exactly its letters,
     * as that complete syllable unless the mark is [ToneMark.loose].
     */
    private fun fits(i: Int, e: Edge, marks: List<ToneMark>): Boolean {
        for (m in marks) {
            if (i < m.end && e.end > m.start) return i == m.start && e.end == m.end && (m.loose || e.kind == FULL)
        }
        return true
    }

    /**
     * Enumerates the words whose spelling matches a lattice path starting at [start].
     * With [bestOnly] only the most frequent word of each trie node is reported.
     * [visit] receives the word, its syllable ids, the raw end of each syllable,
     * the normalised end position and the accumulated edge penalty.
     */
    private fun walk(
        input: String,
        edges: Array<List<Edge>?>,
        marks: List<ToneMark>,
        start: Int,
        bestOnly: Boolean,
        visit: (Word, IntArray, IntArray, Int, Float) -> Unit,
    ) {
        val walker = Walker(input, edges, marks, bestOnly, visit)
        walker.dfs(start, lexicon.root, 0, 0f)
    }

    private class Walker(
        val input: String,
        val edges: Array<List<Edge>?>,
        val marks: List<ToneMark>,
        val bestOnly: Boolean,
        val visit: (Word, IntArray, IntArray, Int, Float) -> Unit,
    ) {
        private val syl = IntArray(MAX_WORD_SYLLABLES)
        private val ends = IntArray(MAX_WORD_SYLLABLES)

        /** The tone marked on each syllable of the current path, 0 = none. */
        private val tones = IntArray(MAX_WORD_SYLLABLES)

        private fun toneAt(start: Int, end: Int): Int {
            for (m in marks) if (m.start == start && m.end == end) return m.tone
            return 0
        }

        private fun fitsTones(w: Word, depth: Int): Boolean {
            for (d in 0..depth) if (tones[d] != 0 && !w.allows(d, tones[d])) return false
            return true
        }

        fun dfs(pos: Int, node: TrieNode, depth: Int, penalty: Float) {
            val out = edges[pos] ?: return
            val n = input.length
            for (e in out) {
                val next = norm(input, e.end)
                val p = penalty + e.penalty
                tones[depth] = if (marks.isEmpty()) 0 else toneAt(pos, e.end)
                node.forEachChildIn(e.range) { sid, child ->
                    syl[depth] = sid
                    ends[depth] = e.end
                    val ws = child.words
                    if (ws != null && ws.isNotEmpty()) {
                        val s = syl.copyOf(depth + 1)
                        val en = ends.copyOf(depth + 1)
                        if (marks.isEmpty()) {
                            if (bestOnly) visit(ws[0], s, en, next, p) else for (w in ws) visit(w, s, en, next, p)
                        } else if (bestOnly) {
                            ws.firstOrNull { fitsTones(it, depth) }?.let { visit(it, s, en, next, p) }
                        } else {
                            for (w in ws) if (fitsTones(w, depth)) visit(w, s, en, next, p)
                        }
                    }
                    if (depth + 1 < MAX_WORD_SYLLABLES && next < n && child.childCount > 0) {
                        dfs(next, child, depth + 1, p)
                    }
                }
            }
        }
    }

    private fun buildEdges(input: String, i: Int): List<Edge> {
        val n = input.length
        val list = ArrayList<Edge>(4)
        val abbreviations = ArrayList<Edge>(2)
        var j = i + 1
        while (j <= n && j - i <= Syllables.MAX_LENGTH && input[j - 1] != '\'') {
            val t = input.substring(i, j)
            if (t.any(Syllables::isKeyDigit)) {
                val m = keypadMatch(t)
                for (r in m.full) list.add(Edge(j, r, 0f, FULL))
                if (j == n) {
                    val penalty = if (m.full.isEmpty()) PARTIAL_PENALTY else PARTIAL_OF_FULL_PENALTY
                    for (r in m.start) list.add(Edge(j, r, penalty, PARTIAL))
                } else if (m.full.isEmpty()) {
                    for (r in m.initials) abbreviations.add(Edge(j, r, ABBR_PENALTY, ABBR))
                }
                j++
                continue
            }
            val id = Syllables.idOf(t)
            if (id >= 0) list.add(Edge(j, id..id, 0f, FULL))
            if (j == n) {
                // The syllable being typed: let it stand for any syllable it starts.
                val range = Syllables.prefixRange(t)
                if (range != null) {
                    if (id < 0) {
                        list.add(Edge(j, range, PARTIAL_PENALTY, PARTIAL))
                    } else if (range.last > range.first && range.first == id) {
                        list.add(Edge(j, (range.first + 1)..range.last, PARTIAL_OF_FULL_PENALTY, PARTIAL))
                    }
                }
            } else if (id < 0 && Syllables.isInitial(t)) {
                abbreviations.add(Edge(j, Syllables.prefixRange(t)!!, ABBR_PENALTY, ABBR))
            }
            j++
        }
        // An initial only abbreviates a syllable when no complete syllable starts here:
        // the "h" of "nihao" begins "hao", it is not an abbreviation of hui/hai/...
        if (list.none { it.kind == FULL }) list.addAll(abbreviations)
        return list
    }

    companion object {
        const val MAX_CANDIDATES = 300
        private const val MAX_KEYPAD_CACHE = 4096
        const val MAX_WORD_SYLLABLES = 8

        /** An initial standing for a whole syllable in the middle of the input ("z" in "zg"). */
        const val ABBR_PENALTY = 3.0f

        /** A half-typed last syllable that is not a syllable itself ("zho"). */
        const val PARTIAL_PENALTY = 0.5f

        /** Extending a complete last syllable to a longer one ("xia" -> "xian"). */
        const val PARTIAL_OF_FULL_PENALTY = 3.0f

        /** Extra cost of a half-typed reading when the input is fully spelled ("ren" -> 热闹). */
        const val EXACT_INPUT_PARTIAL_PENALTY = 3.0f

        /** A letter that cannot be converted is kept as-is at a prohibitive cost. */
        const val LITERAL_COST = 40f

        private const val FULL = 0
        private const val ABBR = 1
        private const val PARTIAL = 2

        /** First index >= [p] that is not an apostrophe. */
        fun norm(input: String, p: Int): Int {
            var q = p
            while (q < input.length && input[q] == '\'') q++
            return q
        }
    }
}
