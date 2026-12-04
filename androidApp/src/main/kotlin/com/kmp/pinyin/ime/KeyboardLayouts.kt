package com.kmp.pinyin.ime

/**
 * What a key does. KEYPAD keys are the nine-key (九键) keys: their text is a digit 2–9 that the
 * engine reads as the letters on the key, or `'` (key 1, 分词). CLEAR drops the input (重输).
 * KANA switches Japanese between hiragana and katakana (かな / カナ).
 */
enum class KeyType { CHAR, SHIFT, BACKSPACE, SPACE, ENTER, TO_SYMBOLS, TO_LETTERS, KEYPAD, CLEAR, KANA }

/**
 * One key. [text] is what a CHAR key types; [weight] is its width in standard key widths.
 */
class Key(
    val label: String,
    val type: KeyType = KeyType.CHAR,
    val text: String = label,
    val weight: Float = 1f,
) {
    val isFunctional: Boolean get() = type != KeyType.CHAR && type != KeyType.SPACE && type != KeyType.KEYPAD
}

/** A keyboard row; [indent] is the empty margin on each side, in key widths. */
class KeyRow(val keys: List<Key>, val indent: Float = 0f)

object KeyboardLayouts {
    private fun chars(s: String) = s.map { Key(it.toString()) }

    private fun bottomRow(switchKey: Key, comma: String = "，", kana: Boolean = false) = KeyRow(
        listOfNotNull(
            switchKey,
            if (kana) Key("かな", KeyType.KANA) else null,
            Key(comma),
            Key("", KeyType.SPACE, " ", if (kana) 3.5f else 4.5f),
            Key("。"),
            Key("⏎", KeyType.ENTER, weight = 2f),
        ),
    )

    /** The 26-key QWERTY pinyin layout. */
    val letters: List<KeyRow> = listOf(
        KeyRow(chars("qwertyuiop")),
        KeyRow(chars("asdfghjkl"), indent = 0.5f),
        KeyRow(
            listOf(Key("⇧", KeyType.SHIFT, weight = 1.5f)) + chars("zxcvbnm") +
                Key("⌫", KeyType.BACKSPACE, weight = 1.5f),
        ),
        bottomRow(Key("123", KeyType.TO_SYMBOLS, weight = 1.5f)),
    )

    /** Digits and regular punctuation. `'` separates syllables while composing. */
    val symbols: List<KeyRow> = listOf(
        KeyRow(chars("1234567890")),
        KeyRow(listOf("-", "/", "：", "；", "（", "）", "￥", "@", "“", "”").map { Key(it) }),
        KeyRow(
            listOf(Key("'", weight = 1.5f)) +
                listOf("、", "？", "！", "…", "～", ".", "%").map { Key(it) } +
                Key("⌫", KeyType.BACKSPACE, weight = 1.5f),
        ),
        bottomRow(Key("ABC", KeyType.TO_LETTERS, weight = 1.5f)),
    )

    /**
     * The Japanese romaji layout: ー (long vowel) ends the second row; at the bottom かな / カナ
     * (hiragana or katakana) and 、 。.
     */
    val japaneseLetters: List<KeyRow> = listOf(
        KeyRow(chars("qwertyuiop")),
        KeyRow(chars("asdfghjkl") + Key("ー")),
        KeyRow(
            listOf(Key("⇧", KeyType.SHIFT, weight = 1.5f)) + chars("zxcvbnm") +
                Key("⌫", KeyType.BACKSPACE, weight = 1.5f),
        ),
        bottomRow(Key("123", KeyType.TO_SYMBOLS, weight = 1.5f), comma = "、", kana = true),
    )

    /** Digits and Japanese punctuation. `'` ends an n while typing (n' → ん). */
    val japaneseSymbols: List<KeyRow> = listOf(
        KeyRow(chars("1234567890")),
        KeyRow(listOf("-", "/", "：", "；", "（", "）", "￥", "＠", "「", "」").map { Key(it) }),
        KeyRow(
            listOf(Key("'", weight = 1.5f)) +
                listOf("、", "？", "！", "～", "・", "『", "』").map { Key(it) } +
                Key("⌫", KeyType.BACKSPACE, weight = 1.5f),
        ),
        bottomRow(Key("ABC", KeyType.TO_LETTERS, weight = 1.5f), comma = "、"),
    )
}
