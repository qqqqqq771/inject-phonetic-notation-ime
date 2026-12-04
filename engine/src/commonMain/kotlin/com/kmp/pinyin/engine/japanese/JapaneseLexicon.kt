package com.kmp.pinyin.engine.japanese

import kotlin.math.ln

/**
 * The Japanese dictionary: words keyed by their reading in hiragana, each with a frequency and
 * its pitch-accent types (アクセント型: 0 = 平板, 1 = 頭高, n = the pitch falls after mora n).
 *
 * Entries are kept sorted by reading in flat arrays over one character pool, so that all the
 * words a stretch of input can be read as are found by narrowing a range, one kana at a time.
 */
class JapaneseLexicon private constructor(
    private val pool: String,
    private val rOff: IntArray,
    private val rLen: IntArray,
    private val sOff: IntArray,
    private val sLen: IntArray,
    private val baseFreq: DoubleArray,
    private val accentBits: IntArray,
    private val kinds: ByteArray,
    total: Double,
) {
    val entryCount: Int get() = rOff.size

    /** ln of each entry's frequency, raised by user learning. */
    private val logFreq = FloatArray(baseFreq.size) { ln(baseFreq[it]).toFloat() }

    /** ln(sum of all frequencies); an entry's cost is `lnTotal - ln(freq)`. */
    internal val lnTotal: Float = ln(maxOf(total, 1.0)).toFloat()

    /** User learning: key "surface reading" -> times the user committed it (most recent last). */
    private val userCounts = LinkedHashMap<String, Int>()

    var userDataDirty: Boolean = false
        private set

    internal fun cost(e: Int): Float = lnTotal - logFreq[e]

    internal fun reading(e: Int): String = pool.substring(rOff[e], rOff[e] + rLen[e])

    internal fun surface(e: Int): String = pool.substring(sOff[e], sOff[e] + sLen[e])

    internal fun readingLength(e: Int): Int = rLen[e]

    /** The entry's accent types, most usual first; empty when unknown. */
    internal fun accents(e: Int): IntArray {
        val bits = accentBits[e]
        return IntArray(bits and 7) { (bits ushr (3 + 6 * it)) and 63 }
    }

    internal fun hasAccents(e: Int): Boolean = accentBits[e] and 7 != 0

    /** [WORD], [STEM] (an inflected stem: 食べ, 書い) or [FUNCTION] (a particle or auxiliary). */
    internal fun kind(e: Int): Int = kinds[e].toInt()

    /**
     * Whether one of the entry's accent types, written in decimal, is [digits] ([exact]) or
     * starts with them ("1" also matches 10–19).
     */
    internal fun accentMatches(e: Int, digits: String, exact: Boolean): Boolean {
        val bits = accentBits[e]
        for (k in 0 until (bits and 7)) {
            val s = ((bits ushr (3 + 6 * k)) and 63).toString()
            if (if (exact) s == digits else s.startsWith(digits)) return true
        }
        return false
    }

    /** All the words whose reading is exactly [reading], as (surface) strings, likeliest first. */
    fun lookup(reading: String): List<String> {
        val found = ArrayList<Int>()
        forEachMatch(reading, 0, reading.length) { len, from, to ->
            if (len == reading.length) for (e in from until to) found.add(e)
        }
        return found.sortedBy { cost(it) }.map { surface(it) }
    }

    /** The accent types of [surface] read as [reading] (empty when not in the dictionary or unknown). */
    fun accentsOf(surface: String, reading: String): IntArray {
        val e = find(surface, reading)
        return if (e < 0) IntArray(0) else accents(e)
    }

    private inline fun firstIndex(from: Int, to: Int, predicate: (Int) -> Boolean): Int {
        var lo = from
        var hi = to
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (predicate(mid)) hi = mid else lo = mid + 1
        }
        return lo
    }

    /**
     * For each length len in 1..[maxLen] such that some entry's reading is exactly
     * text[start, start + len), calls [block] with len and the entries' index range [from, to).
     */
    internal inline fun forEachMatch(text: CharSequence, start: Int, maxLen: Int, block: (len: Int, from: Int, to: Int) -> Unit) {
        var lo = 0
        var hi = rOff.size
        val limit = minOf(maxLen, text.length - start)
        for (depth in 0 until limit) {
            // [lo, hi) all start with text[start, start + depth); those exactly that long come first.
            val c = text[start + depth]
            val longer = firstIndex(lo, hi) { rLen[it] > depth }
            lo = firstIndex(longer, hi) { pool[rOff[it] + depth] >= c }
            hi = firstIndex(lo, hi) { pool[rOff[it] + depth] > c }
            if (lo >= hi) return
            val exactEnd = firstIndex(lo, hi) { rLen[it] > depth + 1 }
            if (exactEnd > lo) block(depth + 1, lo, exactEnd)
        }
    }

    /** The range [from, to) of entries whose reading starts with [prefix], packed as from shl 32 or to. */
    internal fun prefixRange(prefix: CharSequence): Long {
        var lo = 0
        var hi = rOff.size
        for (depth in prefix.indices) {
            val c = prefix[depth]
            val longer = firstIndex(lo, hi) { rLen[it] > depth }
            lo = firstIndex(longer, hi) { pool[rOff[it] + depth] >= c }
            hi = firstIndex(lo, hi) { pool[rOff[it] + depth] > c }
            if (lo >= hi) return 0L
        }
        return (lo.toLong() shl 32) or hi.toLong()
    }

    private fun find(surface: String, reading: String): Int {
        var found = -1
        forEachMatch(reading, 0, reading.length) { len, from, to ->
            if (len == reading.length) {
                for (e in from until to) if (sLen[e] == surface.length && pool.regionMatches(sOff[e], surface, 0, surface.length)) found = e
            }
        }
        return found
    }

    /** Records that the user committed entry [e]: it ranks higher from now on. */
    internal fun learn(e: Int) {
        val key = surface(e) + " " + reading(e)
        val count = (userCounts.remove(key) ?: 0) + 1
        userCounts[key] = count
        while (userCounts.size > MAX_USER_ENTRIES) userCounts.remove(userCounts.keys.first())
        applyUserCount(e, count)
        userDataDirty = true
    }

    private fun applyUserCount(e: Int, count: Int) {
        logFreq[e] = ln(baseFreq[e] + USER_BOOST * count).toFloat()
    }

    /** Serialises the user's learned data: one `count surface reading` line per entry. */
    fun exportUserData(): String {
        userDataDirty = false
        val sb = StringBuilder()
        for ((key, count) in userCounts) sb.append(count).append(' ').append(key).append('\n')
        return sb.toString()
    }

    /** Applies user data previously produced by [exportUserData]. Malformed or unknown lines are skipped. */
    fun importUserData(data: String) {
        for (line in data.lineSequence()) {
            val parts = line.trim().split(' ')
            if (parts.size != 3) continue
            val count = parts[0].toIntOrNull() ?: continue
            if (count <= 0) continue
            val e = find(parts[1], parts[2])
            if (e < 0) continue
            userCounts[parts[1] + " " + parts[2]] = count
            applyUserCount(e, count)
        }
        userDataDirty = false
    }

    companion object {
        /** Each user commit adds this much frequency (a common word is ~1e4..1e6). */
        internal const val USER_BOOST = 50_000.0
        internal const val MAX_USER_ENTRIES = 20_000

        /**
         * Parses the dictionary text format (see tools/build_ja_dict.py), one entry per line:
         * `reading surface freq accents [s|f]`, accents being comma-separated types or `-` and
         * the last column marking stems and function words, sorted by reading. A `#total N` line says frequencies are per N words (else they are summed);
         * other `#` lines and malformed lines are skipped.
         */
        fun parse(text: String): JapaneseLexicon {
            val pool = StringBuilder(text.length / 2)
            var n = 0
            var cap = 1 shl 14
            var rOff = IntArray(cap)
            var rLen = IntArray(cap)
            var sOff = IntArray(cap)
            var sLen = IntArray(cap)
            var freq = DoubleArray(cap)
            var accents = IntArray(cap)
            var kinds = ByteArray(cap)
            var total = 0.0
            var declaredTotal = 0.0
            var lastReading = ""
            var lastOff = 0
            var sorted = true
            var start = 0
            val end = text.length
            if (end > 0 && text[0] == '﻿') start = 1
            while (start < end) {
                var lineEnd = text.indexOf('\n', start)
                if (lineEnd < 0) lineEnd = end
                var p = start
                val stop = if (lineEnd > start && text[lineEnd - 1] == '\r') lineEnd - 1 else lineEnd
                start = lineEnd + 1
                fun token(): String? {
                    while (p < stop && text[p] == ' ') p++
                    if (p >= stop) return null
                    val s = p
                    while (p < stop && text[p] != ' ') p++
                    return text.substring(s, p)
                }
                val reading = token() ?: continue
                if (reading.startsWith('#')) {
                    if (reading == "#total") token()?.toDoubleOrNull()?.let { declaredTotal = it }
                    continue
                }
                val surface = token() ?: continue
                val f = token()?.toDoubleOrNull() ?: continue
                val acc = token() ?: "-"
                val kind = when (token()) {
                    "s" -> STEM
                    "f" -> FUNCTION
                    else -> WORD
                }
                if (f <= 0.0 || reading.length > MAX_READING) continue
                if (n == cap) {
                    cap *= 2
                    rOff = rOff.copyOf(cap)
                    rLen = rLen.copyOf(cap)
                    sOff = sOff.copyOf(cap)
                    sLen = sLen.copyOf(cap)
                    freq = freq.copyOf(cap)
                    accents = accents.copyOf(cap)
                    kinds = kinds.copyOf(cap)
                }
                if (reading != lastReading || n == 0) {
                    if (reading < lastReading) sorted = false
                    lastOff = pool.length
                    pool.append(reading)
                    lastReading = reading
                }
                rOff[n] = lastOff
                rLen[n] = reading.length
                if (surface == reading) {
                    sOff[n] = lastOff
                } else {
                    sOff[n] = pool.length
                    pool.append(surface)
                }
                sLen[n] = surface.length
                freq[n] = f
                accents[n] = packAccents(acc)
                kinds[n] = kind.toByte()
                total += f
                n++
            }
            var order = IntArray(n) { it }
            val poolText = pool.toString()
            if (!sorted) {
                order = order.sortedWith(
                    compareBy<Int> { poolText.substring(rOff[it], rOff[it] + rLen[it]) }.thenByDescending { freq[it] },
                ).toIntArray()
            }
            return JapaneseLexicon(
                poolText,
                IntArray(n) { rOff[order[it]] }, IntArray(n) { rLen[order[it]] },
                IntArray(n) { sOff[order[it]] }, IntArray(n) { sLen[order[it]] },
                DoubleArray(n) { freq[order[it]] }, IntArray(n) { accents[order[it]] },
                ByteArray(n) { kinds[order[it]] },
                if (declaredTotal > 0.0) declaredTotal else total,
            )
        }

        fun parse(utf8: ByteArray): JapaneseLexicon = parse(utf8.decodeToString())

        /** "3,2" → count 2, 3, 2 packed: count in bits 0–2, then up to 4 types of 6 bits each. */
        private fun packAccents(s: String): Int {
            if (s == "-") return 0
            var bits = 0
            var count = 0
            for (part in s.split(',')) {
                val v = part.toIntOrNull() ?: continue
                if (v !in 0..63 || count == 4) continue
                bits = bits or (v shl (3 + 6 * count))
                count++
            }
            return bits or count
        }

        internal const val MAX_READING = 32

        /** Entry kinds: a word, an inflected stem, a function word (see [kind]). */
        internal const val WORD = 0
        internal const val STEM = 1
        internal const val FUNCTION = 2
    }
}
