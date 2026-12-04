package com.kmp.pinyin.ime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

/** The keyboards the user can pick: 26-key pinyin, nine-key (九键) pinyin, Japanese romaji. */
enum class KeyboardKind { QWERTY, NINE, JAPANESE }

/**
 * The keyboard picker opened from the toolbar (切换输入键盘): one tile per keyboard, the one in
 * use highlighted. It covers the keys while open.
 */
@SuppressLint("ViewConstructor")
class KeyboardChooserView(context: Context, private val theme: ImeTheme) : LinearLayout(context) {

    fun interface OnChoose {
        fun onChoose(kind: KeyboardKind)
    }

    var onChoose: OnChoose? = null

    private val tiles = listOf(
        KeyboardKind.QWERTY to tile("26键", "全键盘") { onChoose?.onChoose(KeyboardKind.QWERTY) },
        KeyboardKind.NINE to tile("9键", "九宫格") { onChoose?.onChoose(KeyboardKind.NINE) },
        KeyboardKind.JAPANESE to tile("日本語", "ローマ字") { onChoose?.onChoose(KeyboardKind.JAPANESE) },
    )

    /** The keyboard in use. */
    var current = KeyboardKind.QWERTY
        set(value) {
            field = value
            for ((kind, tile) in tiles) style(tile, kind == value)
        }

    init {
        orientation = VERTICAL
        setBackgroundColor(theme.background)
        val pad = theme.dp(12f).toInt()
        setPadding(pad, pad / 2, pad, pad)
        addView(
            TextView(context).apply {
                text = "选择键盘"
                textSize = 13f
                setTextColor(theme.secondaryText)
            },
        )
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            for ((_, tile) in tiles) addView(tile, tileParams())
        }
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, theme.dp(96f).toInt()).apply { topMargin = pad / 2 })
        current = KeyboardKind.QWERTY
    }

    private fun tileParams() = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
        val m = theme.dp(6f).toInt()
        setMargins(m, 0, m, 0)
    }

    private fun tile(title: String, caption: String, onClick: () -> Unit) = TextView(context).apply {
        text = "$title\n$caption"
        textSize = 16f
        gravity = Gravity.CENTER
        setLineSpacing(theme.dp(2f), 1f)
        setOnClickListener { onClick() }
    }

    private fun style(tile: TextView, current: Boolean) {
        tile.background = GradientDrawable().apply {
            cornerRadius = theme.dp(8f)
            setColor(theme.key)
            if (current) setStroke(theme.dp(2f).toInt(), theme.accent)
        }
        tile.setTextColor(if (current) theme.accent else theme.text)
    }
}
