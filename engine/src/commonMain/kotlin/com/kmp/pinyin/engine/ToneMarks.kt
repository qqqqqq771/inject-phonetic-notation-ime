package com.kmp.pinyin.engine

/**
 * Tone marks for pinyin (汉语四声 + 轻声): choosing the vowel that carries the mark and
 * writing it, to show the tones the user gave the syllables being typed (注音).
 *
 * Mark placement follows the standard rule: a, else o, else e, else the last of i/u/ü
 * (so liù, guì). `v` (as typed for ü) becomes `ü`, and lue/nue become lüe/nüe. Marking
 * keeps a syllable's length, except that one with no vowel yet (an initial still being
 * typed) gets a tone letter after it: shˋ.
 */
object ToneMarks {
    const val NEUTRAL = 5

    private const val PLAIN = "aoeiuüAOEIUÜ"
    private val MARKED = arrayOf(
        "āáǎà", "ōóǒò", "ēéěè", "īíǐì", "ūúǔù", "ǖǘǚǜ",
        "ĀÁǍÀ", "ŌÓǑÒ", "ĒÉĚÈ", "ĪÍǏÌ", "ŪÚǓÙ", "ǕǗǙǛ",
    )

    /** Tone letters (1–4) written after a syllable that has no vowel to mark yet: shˋ. */
    private const val SPACING = "ˉˊˇˋ"

    private val toneOfChar: Map<Char, Pair<Char, Int>> = buildMap {
        for ((i, marks) in MARKED.withIndex()) {
            for ((t, c) in marks.withIndex()) put(c, PLAIN[i] to t + 1)
        }
    }

    /** [c] without its tone mark ('ǎ' → 'a', 'ǚ' → 'ü'); other characters unchanged. */
    fun baseOf(c: Char): Char = toneOfChar[c]?.first ?: c

    /** The tone written in [text] (1–4), or [NEUTRAL] if it has no mark. */
    fun toneOf(text: CharSequence): Int {
        for (c in text) {
            toneOfChar[c]?.let { return it.second }
            SPACING.indexOf(c).let { if (it >= 0) return it + 1 }
        }
        return NEUTRAL
    }

    /** Lowercase, unmarked, ü spelled v: the form used by [Syllables]. */
    private fun key(text: CharSequence): String = buildString(text.length) {
        for (c in text) {
            val b = baseOf(c).lowercaseChar()
            append(if (b == 'ü') 'v' else b)
        }
    }

    /** Index of the vowel that takes the mark in syllable [key] (see [key]), or -1. */
    private fun toneVowel(key: String): Int {
        key.indexOf('a').let { if (it >= 0) return it }
        key.indexOf('o').let { if (it >= 0) return it }
        key.indexOf('e').let { if (it >= 0) return it }
        return key.indexOfLast { it == 'i' || it == 'u' || it == 'v' }
    }

    /**
     * [syllable] marked with [tone] (1–4; [NEUTRAL] removes the mark). Any existing mark is
     * replaced, case is kept and v/ü is normalised to ü. The result has the same length,
     * unless there is no vowel to carry the mark (an initial: sh), which gets a tone letter
     * after it instead (shˋ).
     */
    fun mark(syllable: String, tone: Int): String {
        val plain = syllable.filter { it !in SPACING }
        val chars = CharArray(plain.length) { baseOf(plain[it]) }
        for (i in chars.indices) {
            if (chars[i] == 'v') chars[i] = 'ü' else if (chars[i] == 'V') chars[i] = 'Ü'
        }
        val k = key(plain)
        if (k == "lue" || k == "nue") chars[1] = if (chars[1].isUpperCase()) 'Ü' else 'ü'
        val v = toneVowel(k)
        if (tone in 1..4 && v < 0) return chars.concatToString() + SPACING[tone - 1]
        if (tone in 1..4) {
            val p = PLAIN.indexOf(chars[v])
            if (p >= 0) chars[v] = MARKED[p][tone - 1]
        }
        return chars.concatToString()
    }

    /** The five marked forms of [syllable], tone 1 first: hāo háo hǎo hào hao. */
    fun variants(syllable: String): List<String> = (1..NEUTRAL).map { mark(syllable, it) }
}
