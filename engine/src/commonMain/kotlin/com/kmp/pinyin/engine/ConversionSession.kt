package com.kmp.pinyin.engine

/**
 * What the input method front ends (Windows, Android) need from a conversion session, whatever
 * the language: [PinyinSession] for Chinese, [com.kmp.pinyin.engine.japanese.JapaneseSession]
 * for Japanese.
 */
interface ConversionSession {
    val isComposing: Boolean

    /** What to show as the text being composed. */
    val composition: String

    val candidateCount: Int

    /** The text of candidate [index] (0 until [candidateCount]). */
    fun candidateText(index: Int): String

    /** Types [c]; false when it is not part of this language's input (the caller handles it). */
    fun type(c: Char): Boolean

    /** Deletes the last thing typed; false when there was nothing. */
    fun backspace(): Boolean

    /** Picks candidate [index]: the text to commit once everything is converted, else null. */
    fun select(index: Int): String?

    /** Commits the first candidate, repeatedly (Space); null when there is nothing to commit. */
    fun commitFirst(): String?

    /** Commits the input unconverted (Enter). */
    fun commitRaw(): String

    fun reset()
}
