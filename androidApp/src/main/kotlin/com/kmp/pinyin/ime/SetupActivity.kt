package com.kmp.pinyin.ime

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Launcher screen: enable / select the input method and try it out. */
class SetupActivity : Activity() {

    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = dp(20)

        status = TextView(this).apply { textSize = 15f }

        val enable = Button(this).apply {
            text = "1. 在系统设置中启用「KMP 拼音输入法」"
            setOnClickListener { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        }
        val pick = Button(this).apply {
            text = "2. 切换到 KMP 拼音输入法"
            setOnClickListener {
                (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
            }
        }
        val tryIt = EditText(this).apply {
            hint = "3. 在这里试试输入：nihao、zhongguoren、zg …"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
        }
        val help = TextView(this).apply {
            textSize = 13f
            text = """
                • 26 键全拼，支持简拼（zg → 中国）与未打完的音节（zhongg → 中国）
                • 九键：未输入时点候选栏的「⌨ 键盘」切换 26 键 / 9 键；64426 → 你好，1 分词，左栏选拼音；用 ◀ ▶ 移动注音位后，左栏改为该音节的拼音（已选的也能改：fang → fan）
                • 空格上屏首选，回车上屏字母，候选可点选；部分选择后继续转换剩余拼音
                • ▾ 展开全部候选；123 键切换数字与常用标点；⇧ 输入一个大写字母
                • 注音筛选：输入时点注音行的声调，只留下该音读这个声调的候选（hao + 上声 → 好 郝；只打声母也行：sh + 去声 → 是 上 事）；◀ ▶ 切换要注音的音节，未输入时移动光标；双击跳到首 / 尾
                • 设置（未输入时点候选栏的「⚙ 设置」）：注音即分词，全拼时给音节注音即结束该音节（xi + 阴平 + an → xī'an）
                • 日本語：「⌨ 键盘」里选日本語，罗马字输入（watashiha → 私は，ー 长音，n' → ん）；「かな / カナ」键切换平假名 / 片假名（片假名时读音显示为片假名，回车上屏片假名）；注音行变为两行 0–9 アクセント型：点 1 只留①型的词（hashi + 1 → 箸），再点 2 即⑫型；不可能的数字变灰，⌫ 先删数字；未输入时点数字直接上屏
                • 引擎为 Kotlin/Native（libpinyin.so），会记住常用选择；日语数据来自 JMdict（EDRDG）、Kanjium、wordfreq（CC BY-SA 4.0）
            """.trimIndent()
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(TextView(context).apply {
                text = getString(R.string.ime_name)
                textSize = 24f
            })
            addView(status, params(top = dp(12)))
            addView(enable, params(top = dp(16)))
            addView(pick, params(top = dp(8)))
            addView(tryIt, params(top = dp(16)))
            addView(help, params(top = dp(16)))
        }
        setContentView(ScrollView(this).apply { addView(content) })
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) updateStatus()
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
    }

    private fun updateStatus() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        val enabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        val current = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) ?: ""
        val selected = current.startsWith("$packageName/")
        status.text = buildString {
            append(if (enabled) "✓ 已启用" else "✗ 未启用")
            append("　　")
            append(if (selected) "✓ 当前输入法" else "✗ 不是当前输入法")
        }
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun params(top: Int) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { topMargin = top }
}
