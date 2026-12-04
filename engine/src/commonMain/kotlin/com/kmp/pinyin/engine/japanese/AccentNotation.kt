package com.kmp.pinyin.engine.japanese

/** Pitch-accent types written the way Japanese dictionaries do: ⓪ ① ② … ⑳, then (21). */
object AccentNotation {
    fun circled(type: Int): String = when (type) {
        0 -> "⓪"
        in 1..20 -> (0x2460 + type - 1).toChar().toString()
        in 21..35 -> (0x3251 + type - 21).toChar().toString()
        in 36..50 -> (0x32B1 + type - 36).toChar().toString()
        else -> "($type)"
    }

    /** All of [types] in a row: "③②". */
    fun of(types: IntArray): String = types.joinToString("") { circled(it) }

    /** Typed accent digits ("12") as one circled number ("⑫"); "" stays "". */
    fun ofDigits(digits: String): String = digits.toIntOrNull()?.let { circled(it) } ?: ""
}
