package com.kmp.pinyin.windows

import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import platform.windows.AcquireSRWLockExclusive
import platform.windows.DeleteFileW
import platform.windows.GetFileAttributesExW
import platform.windows.GET_FILEEX_INFO_LEVELS
import platform.windows.GetTickCount64
import platform.windows.InitializeSRWLock
import platform.windows.ReleaseSRWLockExclusive
import platform.windows.SRWLOCK
import platform.windows.VK_CONTROL
import platform.windows.VK_MENU
import platform.windows.VK_OEM_1
import platform.windows.VK_OEM_2
import platform.windows.VK_OEM_3
import platform.windows.VK_OEM_4
import platform.windows.VK_OEM_5
import platform.windows.VK_OEM_6
import platform.windows.VK_OEM_COMMA
import platform.windows.VK_OEM_MINUS
import platform.windows.VK_OEM_PERIOD
import platform.windows.VK_OEM_PLUS
import platform.windows.VK_SHIFT
import platform.windows.WIN32_FILE_ATTRIBUTE_DATA

/**
 * How an action is triggered: a key pressed while typing, a lone tap of a modifier, or a
 * modifier held while Caps Lock is pressed (Ctrl + Caps Lock).
 */
internal enum class BindingKind { KEY, TAP, CAPS }

/**
 * When an action's key acts: while pinyin or Japanese is being typed (each keyboard has its
 * own keys and taps), or the language switches. Two actions of one group never share a key,
 * but one key can serve each group: ` is 去声 in pinyin and the high-pitch key in Japanese,
 * and a Ctrl tap moves the tone point while typing and switches 中/日 otherwise.
 */
internal enum class BindingGroup(val kind: BindingKind) {
    /** Keys pressed while pinyin is being typed: tones, paging. */
    PINYIN_KEYS(BindingKind.KEY),

    /** Taps while pinyin is being typed: the tone point. */
    PINYIN_TAPS(BindingKind.TAP),

    /** Keys pressed while Japanese is being typed: the high-pitch key, paging. */
    JAPANESE_KEYS(BindingKind.KEY),

    /** Taps while Japanese is being typed: the point (注音位) the high-pitch key marks. */
    JAPANESE_TAPS(BindingKind.TAP),

    /** Modifier + Caps Lock, at any time: Japanese in hiragana or katakana (平假名 / 片假名). */
    JAPANESE_KANA(BindingKind.CAPS),

    /** Taps that switch the language: 中/英 (also while typing) and 中/日 (when the tap has no job in the input). */
    SWITCH_TAPS(BindingKind.TAP),
}

/** The actions whose keys can be changed (键位设置), in the order the settings list them. */
internal enum class KeyAction(val id: String, val group: BindingGroup) {
    TONE1("tone1", BindingGroup.PINYIN_KEYS),
    TONE2("tone2", BindingGroup.PINYIN_KEYS),
    TONE3("tone3", BindingGroup.PINYIN_KEYS),
    TONE4("tone4", BindingGroup.PINYIN_KEYS),
    TONE5("tone5", BindingGroup.PINYIN_KEYS),
    PAGE_NEXT("pageNext", BindingGroup.PINYIN_KEYS),
    PAGE_PREV("pagePrev", BindingGroup.PINYIN_KEYS),
    TONE_POINT_LEFT("tonePointLeft", BindingGroup.PINYIN_TAPS),
    TONE_POINT_RIGHT("tonePointRight", BindingGroup.PINYIN_TAPS),
    JA_HIGH("jaHigh", BindingGroup.JAPANESE_KEYS),
    JA_PAGE_NEXT("jaPageNext", BindingGroup.JAPANESE_KEYS),
    JA_PAGE_PREV("jaPagePrev", BindingGroup.JAPANESE_KEYS),
    JA_POINT_LEFT("jaPointLeft", BindingGroup.JAPANESE_TAPS),
    JA_POINT_RIGHT("jaPointRight", BindingGroup.JAPANESE_TAPS),
    JA_HIRAGANA("jaHiragana", BindingGroup.JAPANESE_KANA),
    JA_KATAKANA("jaKatakana", BindingGroup.JAPANESE_KANA),
    MODE_SWITCH("modeSwitch", BindingGroup.SWITCH_TAPS),
    LANG_SWITCH("langSwitch", BindingGroup.SWITCH_TAPS),
    ;

    val kind: BindingKind get() = group.kind

    /** Keys that work with Shift too (the tones, the high-pitch key: ` and ~). */
    val withShift: Boolean get() = this in TONE1..TONE5 || this == JA_HIGH
}

/** Names of the keys an action can be bound to. */
internal object KeyNames {
    /**
     * The keys a pinyin tone or paging key can be: the punctuation-row keys and 0, which have
     * no fixed use while typing pinyin (letters type, 1–9 pick, ' separates syllables).
     */
    val BINDABLE: List<Pair<Int, String>> = listOf(
        VK_OEM_MINUS to "-", VK_OEM_PLUS to "=", VK_OEM_4 to "[", VK_OEM_6 to "]", VK_OEM_5 to "\\",
        VK_OEM_1 to ";", VK_OEM_COMMA to ",", VK_OEM_PERIOD to ".", VK_OEM_2 to "/", VK_OEM_3 to "`",
        '0'.code to "0",
    )

    /** The same keys with Shift: tone keys work either way. */
    private val SHIFTED = mapOf(
        "-" to "_", "=" to "+", "[" to "{", "]" to "}", "\\" to "|", ";" to ":",
        "," to "<", "." to ">", "/" to "?", "`" to "~", "0" to ")",
    )

    /** The modifiers whose lone tap can be bound. */
    val MODIFIERS: List<Pair<Int, String>> = listOf(VK_SHIFT to "Shift", VK_CONTROL to "Ctrl", VK_MENU to "Alt")

    /** The keys a Japanese key can be: the same but - (ー) and 0 (0–9 are accent types). */
    private val BINDABLE_JAPANESE = BINDABLE.filter { it.first != VK_OEM_MINUS && it.first != '0'.code }

    /** The keys an action of [group] can be bound to (for taps and Caps Lock combinations: [MODIFIERS]). */
    fun bindable(group: BindingGroup): List<Pair<Int, String>> = when (group) {
        BindingGroup.PINYIN_KEYS -> BINDABLE
        BindingGroup.JAPANESE_KEYS -> BINDABLE_JAPANESE
        else -> MODIFIERS
    }

    fun isBindable(vk: Int, group: BindingGroup = BindingGroup.PINYIN_KEYS): Boolean = bindable(group).any { it.first == vk }

    /** "-", "Ctrl", …; "" for no key. */
    fun name(vk: Int): String =
        BINDABLE.firstOrNull { it.first == vk }?.second ?: MODIFIERS.firstOrNull { it.first == vk }?.second ?: ""

    /** The key and its shifted character: "- _". */
    fun withShifted(vk: Int): String = name(vk).let { n -> SHIFTED[n]?.let { "$n $it" } ?: n }

    /** The key named [name] for an action of [group]: 0 for "", null if it cannot be bound. */
    fun parse(name: String, group: BindingGroup): Int? = when {
        name.isEmpty() -> 0
        else -> bindable(group).firstOrNull { it.second.equals(name, ignoreCase = true) }?.first
    }
}

/** On/off settings kept with the keys in keys.ini, in the order the settings app lists them. */
internal enum class ImeOption(val id: String) {
    /** 注音即分词: a tone key ends the pinyin syllable it marks (xi + 阴平 + an → xī'an). */
    TONE_SEPARATES("toneSeparates"),
}

/**
 * The key of each [KeyAction] (a virtual-key code, 0 for none) and the [ImeOption]s. Two
 * actions of the same [BindingGroup] never share a key.
 */
internal class KeyBindings private constructor(private val keys: IntArray, private val options: BooleanArray) {

    operator fun get(action: KeyAction): Int = keys[action.ordinal]

    operator fun get(option: ImeOption): Boolean = options[option.ordinal]

    /** These bindings with [option] on or off. */
    fun with(option: ImeOption, on: Boolean): KeyBindings =
        KeyBindings(keys, options.copyOf().also { it[option.ordinal] = on })

    /** The tone (1–5) [vk] gives while pinyin is being typed, or 0. */
    fun toneOf(vk: Int): Int {
        if (vk == 0) return 0
        for (t in 0 until 5) if (keys[KeyAction.TONE1.ordinal + t] == vk) return t + 1
        return 0
    }

    /** The action of [group] bound to [vk], or null. */
    fun actionOf(vk: Int, group: BindingGroup): KeyAction? =
        if (vk == 0) null else KeyAction.entries.firstOrNull { it.group == group && keys[it.ordinal] == vk }

    /**
     * These bindings with [action] on [vk] (0 = none). The action of its group that had [vk]
     * before, if any, takes [action]'s previous key in exchange.
     */
    fun with(action: KeyAction, vk: Int): KeyBindings {
        val k = keys.copyOf()
        val other = actionOf(vk, action.group)
        if (other != null && other != action) k[other.ordinal] = keys[action.ordinal]
        k[action.ordinal] = vk
        return KeyBindings(k, options)
    }

    /** One `id=key` line per action, then `id=on|off` per option; [parse] reads it back. */
    fun serialize(): String = buildString {
        append("# KMP 拼音 键位设置 (KmpPinyinSettings.exe). Keys: - = [ ] \\ ; , . / ` 0 (Japanese: not - 0); taps and + Caps Lock: Shift Ctrl Alt; empty = none.\n")
        for (a in KeyAction.entries) append(a.id).append('=').append(KeyNames.name(keys[a.ordinal])).append('\n')
        for (o in ImeOption.entries) append(o.id).append('=').append(if (options[o.ordinal]) "on" else "off").append('\n')
    }

    override fun equals(other: Any?): Boolean =
        other is KeyBindings && keys.contentEquals(other.keys) && options.contentEquals(other.options)
    override fun hashCode(): Int = keys.contentHashCode() * 31 + options.contentHashCode()
    override fun toString(): String =
        (KeyAction.entries.map { "${it.id}=${KeyNames.name(keys[it.ordinal])}" } +
            ImeOption.entries.map { "${it.id}=${options[it.ordinal]}" }).joinToString()

    companion object {
        val DEFAULT = KeyBindings(
            intArrayOf(
                VK_OEM_MINUS, VK_OEM_4, VK_OEM_6, VK_OEM_3, '0'.code, // - [ ] ` 0: tones 1–5
                VK_OEM_PLUS, 0, // = next page; no previous-page key (PgUp and ↑ always work)
                VK_CONTROL, VK_MENU, // while typing pinyin: Ctrl ◀, Alt ▶
                VK_OEM_3, VK_OEM_PLUS, 0, // Japanese: ` high-pitch key, = next page, no previous-page key
                VK_CONTROL, VK_MENU, // while typing Japanese: Ctrl ◀, Alt ▶
                VK_CONTROL, VK_MENU, // Ctrl + Caps Lock 平假名, Alt + Caps Lock 片假名
                VK_SHIFT, VK_CONTROL, // Shift 中/英; otherwise Ctrl 中/日
            ),
            BooleanArray(ImeOption.entries.size), // every option off
        )

        /**
         * Reads [serialize]'s format. Unknown lines and keys that cannot be bound are ignored
         * (those actions keep their default); a key given twice ends up on the later action.
         */
        fun parse(text: String): KeyBindings {
            var b = DEFAULT
            for (raw in text.lineSequence()) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val eq = line.indexOf('=')
                if (eq <= 0) continue
                val id = line.substring(0, eq).trim()
                val option = ImeOption.entries.firstOrNull { it.id == id }
                if (option != null) {
                    when (line.substring(eq + 1).trim().lowercase()) {
                        "on", "true", "1" -> b = b.with(option, true)
                        "off", "false", "0" -> b = b.with(option, false)
                    }
                    continue
                }
                val action = KeyAction.entries.firstOrNull { it.id == id } ?: continue
                val vk = KeyNames.parse(line.substring(eq + 1).trim(), action.group) ?: continue
                b = b.with(action, vk)
            }
            return b
        }
    }
}

/**
 * The key bindings in force, kept in %APPDATA%\KmpPinyin\keys.ini. The settings app writes
 * the file; every running copy of the input method notices the change within a second.
 */
internal object KeySettings {
    private const val FILE_NAME = "keys.ini"
    private const val CHECK_INTERVAL_MS = 1000uL

    private val lock = nativeHeap.alloc<SRWLOCK>().also { InitializeSRWLock(it.ptr) }
    private var bindings = KeyBindings.DEFAULT

    /** The file's last write time when it was read (-1: no file), and when that was checked. */
    private var stamp = Long.MIN_VALUE
    private var lastCheck = 0uL

    val path: String? get() = userDataDirectory?.let { "$it\\$FILE_NAME" }

    private fun <T> locked(block: () -> T): T {
        AcquireSRWLockExclusive(lock.ptr)
        try {
            return block()
        } finally {
            ReleaseSRWLockExclusive(lock.ptr)
        }
    }

    /** The bindings in force, re-read when the file changed (checked at most once a second). */
    fun current(): KeyBindings = locked {
        val now = GetTickCount64()
        if (stamp == Long.MIN_VALUE || now - lastCheck >= CHECK_INTERVAL_MS) {
            lastCheck = now
            reloadIfChangedLocked()
        }
        bindings
    }

    /** Reads the file now, whatever the time since the last check. */
    fun load(): KeyBindings = locked {
        reloadIfChangedLocked()
        bindings
    }

    /** Writes [b] to the file and puts it in force here. */
    fun save(b: KeyBindings): Boolean = locked {
        val p = path ?: return@locked false
        val ok = writeFileText(p, b.serialize())
        if (ok) {
            bindings = b
            stamp = lastWriteTime(p)
        } else {
            Log.e("cannot save $p")
        }
        ok
    }

    /** Deletes the file: the defaults are in force again. */
    fun reset() = locked {
        path?.let { DeleteFileW(it) }
        bindings = KeyBindings.DEFAULT
        stamp = -1
    }

    private fun reloadIfChangedLocked() {
        val p = path
        val t = if (p == null) -1 else lastWriteTime(p)
        if (t == stamp) return
        stamp = t
        val text = if (p != null && t >= 0) readFileBytes(p)?.decodeToString() else null
        bindings = if (text == null) KeyBindings.DEFAULT else KeyBindings.parse(text)
        Log.i("key bindings: $bindings")
    }

    /** The last write time of [path] (100 ns units), or -1 if there is no such file. */
    private fun lastWriteTime(path: String): Long = memScoped {
        val data = alloc<WIN32_FILE_ATTRIBUTE_DATA>()
        if (GetFileAttributesExW(path, GET_FILEEX_INFO_LEVELS.GetFileExInfoStandard, data.ptr) == 0) return@memScoped -1L
        (data.ftLastWriteTime.dwHighDateTime.toLong() shl 32) or data.ftLastWriteTime.dwLowDateTime.toLong()
    }
}
