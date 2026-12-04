package com.kmp.pinyin.engine

import kotlin.math.ln

/** A dictionary word reachable through one syllable path of the trie. */
class Word internal constructor(
    val text: String,
    freq: Double,
) {
    var freq: Double = freq
        internal set

    /** Natural log of [freq]; cost = lnTotal - logFreq. */
    internal var logFreq: Float = ln(freq).toFloat()
        private set

    internal fun setFreq(value: Double) {
        freq = value
        logFreq = ln(value).toFloat()
    }

    /**
     * The tones each syllable can be read with, [TONE_BITS] bits per syllable (bit 0 = tone 1,
     * bit 4 = neutral); an all-zero slot means unknown, which matches every tone.
     */
    internal var tones: Long = 0L

    /** Whether syllable [index] of this word can be read with [tone] (1–5). */
    internal fun allows(index: Int, tone: Int): Boolean {
        if (index >= MAX_TONE_SYLLABLES) return true
        val mask = ((tones ushr (TONE_BITS * index)) and TONE_SLOT).toInt()
        return mask == 0 || mask and (1 shl (tone - 1)) != 0
    }

    internal companion object {
        const val TONE_BITS = 5
        const val TONE_SLOT = (1L shl TONE_BITS) - 1
        const val MAX_TONE_SYLLABLES = 12
    }
}

/**
 * Trie node keyed by syllable id. Children are kept in parallel arrays sorted by id so
 * that a syllable id range (abbreviation / half-typed syllable) maps to a contiguous slice.
 */
internal class TrieNode {
    private var keys: IntArray = EMPTY_KEYS
    private var nodes: Array<TrieNode?> = EMPTY_NODES
    private var size = 0

    /** Words ending at this node, sorted by descending frequency. */
    var words: MutableList<Word>? = null
        private set

    val childCount: Int get() = size

    fun child(id: Int): TrieNode? {
        val i = indexOf(id)
        return if (i >= 0) nodes[i] else null
    }

    fun getOrCreate(id: Int): TrieNode {
        val i = indexOf(id)
        if (i >= 0) return nodes[i]!!
        val at = -(i + 1)
        if (size == keys.size) {
            val cap = if (size == 0) 2 else size * 2
            keys = keys.copyOf(cap)
            nodes = nodes.copyOf(cap)
        }
        keys.copyInto(keys, at + 1, at, size)
        nodes.copyInto(nodes, at + 1, at, size)
        val node = TrieNode()
        keys[at] = id
        nodes[at] = node
        size++
        return node
    }

    /** Calls [block] for each child whose syllable id lies in [range], in id order. */
    inline fun forEachChildIn(range: IntRange, block: (syllable: Int, node: TrieNode) -> Unit) {
        var i = indexOf(range.first)
        if (i < 0) i = -(i + 1)
        while (i < size && keys[i] <= range.last) {
            block(keys[i], nodes[i]!!)
            i++
        }
    }

    fun addWord(word: Word) {
        val list = words ?: ArrayList<Word>(2).also { words = it }
        list.add(word)
    }

    fun findWord(text: String): Word? = words?.firstOrNull { it.text == text }

    fun sortWords() {
        words?.sortByDescending { it.freq }
    }

    fun forEachNode(block: (TrieNode) -> Unit) {
        block(this)
        for (i in 0 until size) nodes[i]!!.forEachNode(block)
    }

    private fun indexOf(id: Int): Int {
        var lo = 0
        var hi = size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val k = keys[mid]
            when {
                k < id -> lo = mid + 1
                k > id -> hi = mid - 1
                else -> return mid
            }
        }
        return -(lo + 1)
    }

    private companion object {
        val EMPTY_KEYS = IntArray(0)
        val EMPTY_NODES = arrayOfNulls<TrieNode>(0)
    }
}

/**
 * The pinyin dictionary: words indexed by their syllable sequence, plus the user's learned
 * data (selection counts and new phrases) layered on top of the system frequencies.
 */
class Lexicon private constructor() {
    internal val root = TrieNode()

    /** ln(sum of all system frequencies); a word's cost is `lnTotal - ln(freq)`. */
    internal var lnTotal: Float = 0f
        private set

    var wordCount: Int = 0
        private set

    /** User learning: key "text syl1 syl2 ..." -> number of times the user committed it. */
    private val userCounts = LinkedHashMap<String, Int>()

    /** Base system frequency for words that were added by learning (absent from the system dictionary). */
    private val learnedBase = HashMap<String, Double>()

    var userDataDirty: Boolean = false
        private set

    internal fun cost(word: Word): Float = lnTotal - word.logFreq

    /** Looks up the word list for an exact syllable sequence (mainly for tests/tools). */
    fun lookup(vararg syllables: String): List<String> {
        var node: TrieNode = root
        for (s in syllables) {
            val id = Syllables.idOf(s)
            if (id < 0) return emptyList()
            node = node.child(id) ?: return emptyList()
        }
        return node.words?.map { it.text } ?: emptyList()
    }

    private fun insert(text: String, syllables: IntArray, freq: Double, tones: Long = charTones(text, syllables)): Word {
        var node = root
        for (id in syllables) node = node.getOrCreate(id)
        node.findWord(text)?.let { return it }
        val word = Word(text, freq)
        word.tones = tones
        node.addWord(word)
        wordCount++
        return word
    }

    /** Tones of a word that has none of its own (a learned phrase): its characters' tones. */
    private fun charTones(text: String, syllables: IntArray): Long {
        if (text.length != syllables.size) return 0L
        var tones = 0L
        for (i in 0 until minOf(text.length, Word.MAX_TONE_SYLLABLES)) {
            val ch = root.child(syllables[i])?.findWord(text[i].toString()) ?: continue
            tones = tones or ((ch.tones and Word.TONE_SLOT) shl (Word.TONE_BITS * i))
        }
        return tones
    }

    private fun nodeFor(syllables: IntArray): TrieNode? {
        var node: TrieNode = root
        for (id in syllables) node = node.child(id) ?: return null
        return node
    }

    /**
     * Records that the user committed [text] spelled by [syllables]: bumps its frequency,
     * or creates it as a new phrase. Returns false when the input is not learnable.
     */
    internal fun learn(text: String, syllables: IntArray): Boolean {
        if (syllables.isEmpty() || syllables.size > MAX_LEARN_SYLLABLES) return false
        if (text.length != syllables.size) return false
        val key = userKey(text, syllables)
        val count = (userCounts.remove(key) ?: 0) + 1
        userCounts[key] = count // re-insert: most recent last
        while (userCounts.size > MAX_USER_ENTRIES) {
            val oldest = userCounts.keys.first()
            userCounts.remove(oldest)
        }
        applyUserCount(text, syllables, count)
        userDataDirty = true
        return true
    }

    private fun applyUserCount(text: String, syllables: IntArray, count: Int) {
        val node = nodeFor(syllables)
        val existing = node?.findWord(text)
        val key = userKey(text, syllables)
        val base = if (existing != null) {
            learnedBase.getOrPut(key) { existing.freq }
        } else {
            learnedBase[key] = 0.0
            0.0
        }
        val boosted = base + USER_BOOST * count
        if (existing != null) {
            existing.setFreq(boosted)
            node.sortWords()
        } else {
            insert(text, syllables, boosted)
            nodeFor(syllables)!!.sortWords()
        }
    }

    /** Serialises the user's learned data: one `count text syl1 syl2 ...` line per entry. */
    fun exportUserData(): String {
        userDataDirty = false
        val sb = StringBuilder()
        for ((key, count) in userCounts) sb.append(count).append(' ').append(key).append('\n')
        return sb.toString()
    }

    /** Applies user data previously produced by [exportUserData]. Malformed lines are skipped. */
    fun importUserData(data: String) {
        forEachLine(data) { line ->
            val parts = line.split(' ')
            if (parts.size < 3) return@forEachLine
            val count = parts[0].toIntOrNull() ?: return@forEachLine
            val text = parts[1]
            val ids = IntArray(parts.size - 2) { Syllables.idOf(parts[it + 2]) }
            if (count <= 0 || ids.any { it < 0 } || text.length != ids.size) return@forEachLine
            val key = userKey(text, ids)
            userCounts[key] = count
            applyUserCount(text, ids, count)
        }
        userDataDirty = false
    }

    private fun userKey(text: String, syllables: IntArray): String =
        text + " " + syllables.joinToString(" ") { Syllables.spelling(it) }

    companion object {
        /** Each user commit adds this much frequency (a common word is ~1e4..1e5, total ~1e8). */
        internal const val USER_BOOST = 20_000.0
        internal const val MAX_LEARN_SYLLABLES = 8
        internal const val MAX_USER_ENTRIES = 20_000

        /**
         * Parses the dictionary text format: `word freq syl1 [syl2 ...]` per line, each
         * syllable optionally followed by the tones it is read with (`hao34`: hǎo or hào; see
         * tools/build_dict.sh). Unknown syllables or malformed lines are skipped.
         */
        fun parse(text: String): Lexicon {
            val lexicon = Lexicon()
            var total = 0.0
            val ids = IntArray(Syllables.MAX_LENGTH * 4)
            forEachLine(text) { line ->
                // Manual tokenising: this runs ~55k times at start-up.
                var p = 0
                val n = line.length
                fun nextToken(): String? {
                    while (p < n && line[p] == ' ') p++
                    if (p >= n) return null
                    val start = p
                    while (p < n && line[p] != ' ') p++
                    return line.substring(start, p)
                }
                val word = nextToken() ?: return@forEachLine
                val freq = nextToken()?.toDoubleOrNull() ?: return@forEachLine
                var count = 0
                var tones = 0L
                while (true) {
                    val s = nextToken() ?: break
                    // A syllable may carry its tones: "hao34" = hǎo or hào.
                    var cut = s.length
                    var mask = 0
                    while (cut > 0 && s[cut - 1] in '1'..'5') {
                        mask = mask or (1 shl (s[cut - 1] - '1'))
                        cut--
                    }
                    val id = Syllables.idOf(if (cut == s.length) s else s.substring(0, cut))
                    if (id < 0 || count == ids.size) return@forEachLine
                    if (count < Word.MAX_TONE_SYLLABLES) tones = tones or (mask.toLong() shl (Word.TONE_BITS * count))
                    ids[count++] = id
                }
                if (count == 0 || freq <= 0.0) return@forEachLine
                lexicon.insert(word, ids.copyOf(count), freq, tones)
                total += freq
            }
            lexicon.lnTotal = ln(maxOf(total, 1.0)).toFloat()
            lexicon.root.forEachNode { it.sortWords() }
            return lexicon
        }

        fun parse(utf8: ByteArray): Lexicon = parse(utf8.decodeToString())

        private inline fun forEachLine(text: String, block: (String) -> Unit) {
            var start = 0
            val n = text.length
            // Skip a UTF-8 BOM if the file has one.
            if (n > 0 && text[0] == '﻿') start = 1
            while (start < n) {
                var end = text.indexOf('\n', start)
                if (end < 0) end = n
                var lineEnd = end
                if (lineEnd > start && text[lineEnd - 1] == '\r') lineEnd--
                if (lineEnd > start) block(text.substring(start, lineEnd))
                start = end + 1
            }
        }
    }
}
