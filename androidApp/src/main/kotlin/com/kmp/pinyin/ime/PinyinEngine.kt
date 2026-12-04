package com.kmp.pinyin.ime

import android.content.Context
import android.util.Log
import java.io.File

/** JNI entry points implemented in Kotlin/Native (engine-jni -> libpinyin.so). */
internal object NativeEngine {
    init {
        System.loadLibrary("pinyin")
    }

    @JvmStatic external fun nativeCreate(dictionary: ByteArray, userData: String?): Long
    @JvmStatic external fun nativeDestroy(handle: Long)
    @JvmStatic external fun nativeWordCount(handle: Long): Int
    @JvmStatic external fun nativeType(handle: Long, ch: Int): Boolean
    @JvmStatic external fun nativeBackspace(handle: Long): Boolean
    @JvmStatic external fun nativeIsComposing(handle: Long): Boolean
    @JvmStatic external fun nativeComposition(handle: Long): String
    @JvmStatic external fun nativeCandidates(handle: Long, offset: Int, limit: Int): String
    @JvmStatic external fun nativeCandidateCount(handle: Long): Int
    @JvmStatic external fun nativeSelect(handle: Long, index: Int): String?
    @JvmStatic external fun nativeCommitFirst(handle: Long): String?
    @JvmStatic external fun nativeCommitRaw(handle: Long): String
    @JvmStatic external fun nativeReset(handle: Long)
    @JvmStatic external fun nativeExportUserData(handle: Long): String?
    @JvmStatic external fun nativeSyllables(handle: Long): String
    @JvmStatic external fun nativeSetTone(handle: Long, index: Int, tone: Int): Boolean
    @JvmStatic external fun nativeSpellings(handle: Long): String
    @JvmStatic external fun nativeChooseSpelling(handle: Long, spelling: String): Boolean
    @JvmStatic external fun nativeSpellingsAt(handle: Long, index: Int): String
    @JvmStatic external fun nativeChooseSpellingAt(handle: Long, index: Int, spelling: String): Boolean
    @JvmStatic external fun nativeSetToneSeparates(handle: Long, on: Boolean)

    @JvmStatic external fun nativeJaCreate(dictionary: ByteArray, userData: String?): Long
    @JvmStatic external fun nativeJaDestroy(handle: Long)
    @JvmStatic external fun nativeJaEntryCount(handle: Long): Int
    @JvmStatic external fun nativeJaType(handle: Long, ch: Int): Boolean
    @JvmStatic external fun nativeJaBackspace(handle: Long): Boolean
    @JvmStatic external fun nativeJaIsComposing(handle: Long): Boolean
    @JvmStatic external fun nativeJaComposition(handle: Long): String
    @JvmStatic external fun nativeJaCandidates(handle: Long, offset: Int, limit: Int): String
    @JvmStatic external fun nativeJaCandidateCount(handle: Long): Int
    @JvmStatic external fun nativeJaSelect(handle: Long, index: Int): String?
    @JvmStatic external fun nativeJaCommitFirst(handle: Long): String?
    @JvmStatic external fun nativeJaCommitRaw(handle: Long): String
    @JvmStatic external fun nativeJaReset(handle: Long)
    @JvmStatic external fun nativeJaSetKatakana(handle: Long, on: Boolean)
    @JvmStatic external fun nativeJaTypeAccent(handle: Long, digit: Int): Boolean
    @JvmStatic external fun nativeJaAccentMask(handle: Long): Int
    @JvmStatic external fun nativeJaAccent(handle: Long): String
    @JvmStatic external fun nativeJaExportUserData(handle: Long): String?
}

/**
 * A syllable of the input being typed that can take a tone mark (注音): its [index] among
 * them, where it is shown in the composition ([start] until [end]), the tone it is marked
 * with (1–5, 0 = none) and its five marked forms ([variants], tone 1 first: hāo háo hǎo hào hao).
 */
class ToneTarget(val index: Int, val start: Int, val end: Int, val tone: Int, val variants: List<String>)

/**
 * What the input method needs from a conversion engine, whatever the language: [PinyinEngine]
 * or [JapaneseEngine]. All calls must come from one thread (the IME's main thread).
 */
interface Conversion {
    val isComposing: Boolean

    /** What to show above the candidates: pinyin, or kana. */
    val composition: String
    val candidateCount: Int

    /** Candidates [offset, offset + limit): their texts, and a note for each (Japanese: accent types). */
    fun candidatePage(offset: Int, limit: Int): Pair<List<String>, List<String>>

    /** Feeds a letter or another character of the input; false when it is not part of it. */
    fun type(c: Char): Boolean
    fun backspace(): Boolean

    /** Text to commit, or null while part of the input is still unconverted. */
    fun select(index: Int): String?
    fun commitFirst(): String?
    fun commitRaw(): String
    fun reset()

    /** Learned data to persist, or null if unchanged; call on the engine thread. */
    fun exportUserData(): String?

    /** Writes [data] atomically; safe to call from a background thread. */
    fun writeUserData(data: String)
    fun close()
}

/**
 * Kotlin-side handle of the native pinyin engine. All calls must come from one thread
 * (the IME's main thread) after [load] returns.
 */
class PinyinEngine private constructor(private var handle: Long, private val userFile: File) : Conversion {

    val wordCount: Int get() = NativeEngine.nativeWordCount(handle)
    override val isComposing: Boolean get() = NativeEngine.nativeIsComposing(handle)
    override val composition: String get() = NativeEngine.nativeComposition(handle)
    override val candidateCount: Int get() = NativeEngine.nativeCandidateCount(handle)

    /** Feeds a letter, a keypad digit (2–9, 九键) or `'`; false when the character is not pinyin input. */
    override fun type(c: Char): Boolean = NativeEngine.nativeType(handle, c.code)

    override fun backspace(): Boolean = NativeEngine.nativeBackspace(handle)

    fun candidates(offset: Int, limit: Int): List<String> {
        val joined = NativeEngine.nativeCandidates(handle, offset, limit)
        return if (joined.isEmpty()) emptyList() else joined.split('\n')
    }

    override fun candidatePage(offset: Int, limit: Int): Pair<List<String>, List<String>> =
        candidates(offset, limit) to emptyList()

    /** Text to commit, or null while part of the input is still unconverted. */
    override fun select(index: Int): String? = NativeEngine.nativeSelect(handle, index)

    override fun commitFirst(): String? = NativeEngine.nativeCommitFirst(handle)

    override fun commitRaw(): String = NativeEngine.nativeCommitRaw(handle)

    /** The syllables of the input that can take a tone mark, in order. */
    fun syllables(): List<ToneTarget> {
        val encoded = NativeEngine.nativeSyllables(handle)
        if (encoded.isEmpty()) return emptyList()
        return encoded.split('\n').mapIndexedNotNull { i, line ->
            val f = line.split(' ')
            if (f.size != 8) null else ToneTarget(i, f[0].toInt(), f[1].toInt(), f[2].toInt(), f.subList(3, 8))
        }
    }

    /**
     * Marks syllable [index] with [tone] (1–5) so only candidates with that tone remain;
     * 0, or the tone it already has, clears it. False when no word has that tone there.
     */
    fun setTone(index: Int, tone: Int): Boolean = NativeEngine.nativeSetTone(handle, index, tone)

    /**
     * Keypad (九键) input: the spellings the first syllable still typed with digits can have,
     * the likeliest first ("ni", "mi", "m", "n", "o" for 6 4 …); empty when none is ambiguous.
     */
    fun spellings(): List<String> {
        val joined = NativeEngine.nativeSpellings(handle)
        return if (joined.isEmpty()) emptyList() else joined.split('\n')
    }

    /** Settles the first ambiguous keypad syllable as [spelling] (one of [spellings]). */
    fun chooseSpelling(spelling: String): Boolean = NativeEngine.nativeChooseSpelling(handle, spelling)

    /**
     * Keypad (九键) input: the spellings syllable [index] of [syllables] can have, its own first;
     * a settled one offers the other spellings of its keys too (fang → fang, dang, fan, …).
     */
    fun spellingsAt(index: Int): List<String> {
        val joined = NativeEngine.nativeSpellingsAt(handle, index)
        return if (joined.isEmpty()) emptyList() else joined.split('\n')
    }

    /** Settles syllable [index] as [spelling] (one of [spellingsAt]). */
    fun chooseSpellingAt(index: Int, spelling: String): Boolean = NativeEngine.nativeChooseSpellingAt(handle, index, spelling)

    /** 注音即分词 (全拼): a tone given to the last syllable ends it (xi + 阴平 + an → xī'an). */
    var toneSeparates: Boolean = false
        set(value) {
            field = value
            NativeEngine.nativeSetToneSeparates(handle, value)
        }

    override fun reset() = NativeEngine.nativeReset(handle)

    override fun exportUserData(): String? = NativeEngine.nativeExportUserData(handle)

    override fun writeUserData(data: String) = writeAtomically(userFile, data)

    override fun close() {
        if (handle != 0L) {
            NativeEngine.nativeDestroy(handle)
            handle = 0L
        }
    }

    companion object {
        private const val TAG = "KmpPinyin"
        private const val DICTIONARY_ASSET = "pinyin_dict.txt"
        private const val USER_FILE = "user_dict.txt"

        /** Loads the dictionary asset and the user's learned data. Slow: call off the main thread. */
        fun load(context: Context): PinyinEngine {
            val started = System.nanoTime()
            val dict = context.assets.open(DICTIONARY_ASSET).use { it.readBytes() }
            val userFile = File(context.filesDir, USER_FILE)
            val userData = if (userFile.exists()) userFile.readText() else null
            val handle = NativeEngine.nativeCreate(dict, userData)
            check(handle != 0L) { "native engine failed to load" }
            val engine = PinyinEngine(handle, userFile)
            Log.i(TAG, "engine ready: ${engine.wordCount} words in ${(System.nanoTime() - started) / 1_000_000} ms")
            return engine
        }
    }
}

/** Writes [data] to [file] through a temporary file; safe to call from a background thread. */
internal fun writeAtomically(file: File, data: String) {
    try {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(data)
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    } catch (e: Exception) {
        Log.w("KmpPinyin", "saving ${file.name} failed", e)
    }
}

/** A Japanese candidate: its [text] and its accent types as circled numbers ([accents]: ②, ⓪①; "" for none). */
class JapaneseCandidate(val text: String, val accents: String)

/**
 * Kotlin-side handle of the native Japanese engine (romaji → kana → kanji, with accent-type
 * filtering). All calls must come from one thread (the IME's main thread) after [load] returns.
 */
class JapaneseEngine private constructor(private var handle: Long, private val userFile: File) : Conversion {

    val entryCount: Int get() = NativeEngine.nativeJaEntryCount(handle)
    override val isComposing: Boolean get() = NativeEngine.nativeJaIsComposing(handle)
    override val composition: String get() = NativeEngine.nativeJaComposition(handle)
    override val candidateCount: Int get() = NativeEngine.nativeJaCandidateCount(handle)

    /** The accent type typed so far as digits ("12"), "" for none. */
    val accent: String get() = NativeEngine.nativeJaAccent(handle)

    /** Bit d is set when accent digit d can be typed now. */
    val accentMask: Int get() = NativeEngine.nativeJaAccentMask(handle)

    /** Feeds a romaji letter, `-` (ー) or `'` (n'); false when [c] is not romaji input. */
    override fun type(c: Char): Boolean = NativeEngine.nativeJaType(handle, c.code)

    /** Deletes the last accent digit, else the last letter or kana. */
    override fun backspace(): Boolean = NativeEngine.nativeJaBackspace(handle)

    /** Adds [digit] to the accent type of the first word (1 then 2: ⑫); false if no word has it. */
    fun typeAccent(digit: Int): Boolean = NativeEngine.nativeJaTypeAccent(handle, digit)

    /** Katakana input (片假名): the reading is shown and committed (Enter) in katakana. */
    var katakana: Boolean = false
        set(value) {
            field = value
            NativeEngine.nativeJaSetKatakana(handle, value)
        }

    fun candidates(offset: Int, limit: Int): List<JapaneseCandidate> {
        val joined = NativeEngine.nativeJaCandidates(handle, offset, limit)
        if (joined.isEmpty()) return emptyList()
        return joined.split('\n').map { line ->
            val tab = line.indexOf('\t')
            if (tab < 0) JapaneseCandidate(line, "") else JapaneseCandidate(line.substring(0, tab), line.substring(tab + 1))
        }
    }

    override fun candidatePage(offset: Int, limit: Int): Pair<List<String>, List<String>> =
        candidates(offset, limit).let { c -> c.map { it.text } to c.map { it.accents } }

    override fun select(index: Int): String? = NativeEngine.nativeJaSelect(handle, index)

    override fun commitFirst(): String? = NativeEngine.nativeJaCommitFirst(handle)

    override fun commitRaw(): String = NativeEngine.nativeJaCommitRaw(handle)

    override fun reset() = NativeEngine.nativeJaReset(handle)

    override fun exportUserData(): String? = NativeEngine.nativeJaExportUserData(handle)

    override fun writeUserData(data: String) = writeAtomically(userFile, data)

    override fun close() {
        if (handle != 0L) {
            NativeEngine.nativeJaDestroy(handle)
            handle = 0L
        }
    }

    companion object {
        private const val TAG = "KmpPinyin"
        private const val DICTIONARY_ASSET = "ja_dict.txt"
        private const val USER_FILE = "user_dict_ja.txt"

        /** Loads the Japanese dictionary asset and the learned data. Slow: call off the main thread. */
        fun load(context: Context): JapaneseEngine {
            val started = System.nanoTime()
            val dict = context.assets.open(DICTIONARY_ASSET).use { it.readBytes() }
            val userFile = File(context.filesDir, USER_FILE)
            val userData = if (userFile.exists()) userFile.readText() else null
            val handle = NativeEngine.nativeJaCreate(dict, userData)
            check(handle != 0L) { "native Japanese engine failed to load" }
            val engine = JapaneseEngine(handle, userFile)
            Log.i(TAG, "Japanese engine ready: ${engine.entryCount} entries in ${(System.nanoTime() - started) / 1_000_000} ms")
            return engine
        }
    }
}

/** Pitch-accent types written the way Japanese dictionaries do: ⓪ ① ② … ⑳, then (21). */
object AccentMarks {
    fun circled(type: Int): String = when (type) {
        0 -> "⓪"
        in 1..20 -> (0x2460 + type - 1).toChar().toString()
        in 21..35 -> (0x3251 + type - 21).toChar().toString()
        in 36..50 -> (0x32B1 + type - 36).toChar().toString()
        else -> "($type)"
    }
}
