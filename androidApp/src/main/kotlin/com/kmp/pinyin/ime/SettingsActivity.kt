package com.kmp.pinyin.ime

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/**
 * The input method's settings: opened from ⚙ 设置 in the keyboard's toolbar, and from the
 * system's input method settings. Changes are saved at once and in force from the next
 * text field the keyboard opens in.
 */
class SettingsActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "KMP 拼音 设置"
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val pad = dp(20)

        val toneSeparates = Switch(this).apply {
            text = "注音即分词"
            textSize = 17f
            isChecked = prefs.getBoolean(PREF_TONE_SEPARATES, false)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean(PREF_TONE_SEPARATES, on).apply() }
        }
        val toneSeparatesHelp = TextView(this).apply {
            textSize = 13f
            text = "全拼（26 键）输入时，给正在打的音节注音即结束这个音节，接着打的字母开始下一个音节：" +
                "xi + 阴平 + an → xī'an（西安），而不是 xian。九键不受影响（用左栏选拼音分词）。"
        }
        val setup = Button(this).apply {
            text = "启用输入法与使用说明"
            setOnClickListener { startActivity(Intent(this@SettingsActivity, SetupActivity::class.java)) }
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(section("拼音"))
            addView(toneSeparates, params(top = dp(8)))
            addView(toneSeparatesHelp, params(top = dp(4)))
            addView(setup, params(top = dp(32)))
        }
        setContentView(ScrollView(this).apply { addView(content) })
    }

    private fun section(title: String) = TextView(this).apply {
        text = title
        textSize = 14f
        gravity = Gravity.START
        setTextColor(0xFF2F6FED.toInt())
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun params(top: Int) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { topMargin = top }

    companion object {
        /** The preferences the input method reads (PinyinImeService). */
        const val PREFS = "settings"

        /** 注音即分词: a tone ends the pinyin syllable it marks (26 keys). */
        const val PREF_TONE_SEPARATES = "tone_separates"
    }
}
