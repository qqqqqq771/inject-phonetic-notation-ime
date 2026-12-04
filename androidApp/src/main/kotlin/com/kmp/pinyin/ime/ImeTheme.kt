package com.kmp.pinyin.ime

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.util.TypedValue

/** Colours and sizes shared by the keyboard and candidate views (follows system dark mode). */
class ImeTheme(context: Context) {
    private val dm = context.resources.displayMetrics
    val dark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES

    val background = if (dark) Color.rgb(0x21, 0x23, 0x26) else Color.rgb(0xE4, 0xE7, 0xEC)
    val key = if (dark) Color.rgb(0x46, 0x49, 0x4E) else Color.WHITE
    val functionalKey = if (dark) Color.rgb(0x33, 0x36, 0x3A) else Color.rgb(0xC5, 0xCB, 0xD3)
    val pressedKey = if (dark) Color.rgb(0x5E, 0x62, 0x68) else Color.rgb(0xB0, 0xB6, 0xBF)
    val keyShadow = if (dark) Color.rgb(0x12, 0x13, 0x15) else Color.rgb(0xA8, 0xAD, 0xB4)
    val accent = Color.rgb(0x2F, 0x6F, 0xED)
    val text = if (dark) Color.rgb(0xEE, 0xEE, 0xEE) else Color.rgb(0x1F, 0x1F, 0x1F)
    val secondaryText = if (dark) Color.rgb(0xA0, 0xA4, 0xAA) else Color.rgb(0x5F, 0x63, 0x68)
    val divider = if (dark) Color.rgb(0x3A, 0x3D, 0x42) else Color.rgb(0xCC, 0xD0, 0xD6)

    fun dp(v: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, dm)
    fun sp(v: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, dm)

    /** Height of one key row: 54dp, smaller in landscape so the editor stays visible. */
    val rowHeight: Int
        get() {
            val byScreen = dm.heightPixels * 0.105f
            return minOf(dp(54f), byScreen).toInt()
        }
}
