package com.kmp.pinyin.jni

import com.kmp.pinyin.engine.Lexicon
import com.kmp.pinyin.engine.PinyinSession
import com.kmp.pinyin.engine.japanese.AccentNotation
import com.kmp.pinyin.engine.japanese.JapaneseLexicon
import com.kmp.pinyin.engine.japanese.JapaneseSession
import kotlinx.cinterop.CPointed
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.invoke
import kotlinx.cinterop.pointed
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toCPointer
import kotlinx.cinterop.toLong
import kotlinx.cinterop.usePinned
import platform.android.JNIEnvVar
import platform.android.JNINativeInterface
import platform.android.__android_log_write
import platform.android.jboolean
import platform.android.jbyteArray
import platform.android.jclass
import platform.android.jint
import platform.android.jlong
import platform.android.jstring
import kotlin.native.CName

/*
 * JNI surface of the Kotlin/Native engine (pinyin, and Japanese: nativeJa*), bound to the Java class
 * com.kmp.pinyin.ime.NativeEngine (see androidApp). Every entry point catches all
 * exceptions: an exception escaping into the JVM through a C frame would abort the process.
 */

private class NativeHandle(val lexicon: Lexicon) {
    val session = PinyinSession(lexicon)
}

private typealias Env = CPointer<JNIEnvVar>

private val Env.jni: JNINativeInterface get() = pointed.pointed!!

private const val TAG = "KmpPinyinNative"
private const val ANDROID_LOG_ERROR = 6

private fun logError(where: String, t: Throwable) {
    __android_log_write(ANDROID_LOG_ERROR, TAG, "$where: $t\n${t.stackTraceToString()}")
}

private inline fun <T> guard(where: String, default: T, block: () -> T): T =
    try {
        block()
    } catch (t: Throwable) {
        logError(where, t)
        default
    }

private fun Env.newString(s: String): jstring? {
    if (s.isEmpty()) return jni.NewString!!(this, null, 0)
    val chars = s.toCharArray()
    return chars.usePinned { jni.NewString!!(this, it.addressOf(0).reinterpret(), chars.size) }
}

private fun Env.readString(s: jstring?): String? {
    if (s == null) return null
    val len = jni.GetStringLength!!(this, s)
    if (len <= 0) return ""
    val chars = CharArray(len)
    chars.usePinned { jni.GetStringRegion!!(this, s, 0, len, it.addressOf(0).reinterpret()) }
    return chars.concatToString()
}

private fun Env.readBytes(array: jbyteArray?): ByteArray {
    if (array == null) return ByteArray(0)
    val len = jni.GetArrayLength!!(this, array)
    val bytes = ByteArray(len)
    if (len > 0) bytes.usePinned { jni.GetByteArrayRegion!!(this, array, 0, len, it.addressOf(0)) }
    return bytes
}

private fun Boolean.toJ(): jboolean = (if (this) 1 else 0).toUByte()

private fun handle(h: jlong): NativeHandle = h.toCPointer<CPointed>()!!.asStableRef<NativeHandle>().get()

private fun session(h: jlong): PinyinSession = handle(h).session

@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeCreate")
fun nativeCreate(env: Env, clazz: jclass, dictionary: jbyteArray?, userData: jstring?): jlong =
    guard("create", 0L) {
        val lexicon = Lexicon.parse(env.readBytes(dictionary))
        env.readString(userData)?.let { lexicon.importUserData(it) }
        StableRef.create(NativeHandle(lexicon)).asCPointer().toLong()
    }

@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeDestroy")
fun nativeDestroy(env: Env, clazz: jclass, h: jlong) {
    guard("destroy", Unit) {
        if (h != 0L) h.toCPointer<CPointed>()!!.asStableRef<NativeHandle>().dispose()
    }
}

@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeWordCount")
fun nativeWordCount(env: Env, clazz: jclass, h: jlong): jint =
    guard("wordCount", 0) { handle(h).lexicon.wordCount }

@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeType")
fun nativeType(env: Env, clazz: jclass, h: jlong, ch: jint): jboolean =
    guard("type", false) { session(h).type(ch.toChar()) }.toJ()

@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeBackspace")
fun nativeBackspace(env: Env, clazz: jclass, h: jlong): jboolean =
    guard("backspace", false) { session(h).backspace() }.toJ()

@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeIsComposing")
fun nativeIsComposing(env: Env, clazz: jclass, h: jlong): jboolean =
    guard("isComposing", false) { session(h).isComposing }.toJ()

@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeComposition")
fun nativeComposition(env: Env, clazz: jclass, h: jlong): jstring? =
    env.newString(guard("composition", "") { session(h).composition })

/** Candidates [offset, offset+limit) joined by '\n' (candidate texts never contain newlines). */
@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeCandidates")
fun nativeCandidates(env: Env, clazz: jclass, h: jlong, offset: jint, limit: jint): jstring? =
    env.newString(
        guard("candidates", "") {
            val all = session(h).candidates
            val from = offset.coerceIn(0, all.size)
            val to = (from.toLong() + limit.coerceAtLeast(0)).coerceAtMost(all.size.toLong()).toInt()
            all.subList(from, to).joinToString("\n") { it.text }
        },
    )

@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeCandidateCount")
fun nativeCandidateCount(env: Env, clazz: jclass, h: jlong): jint =
    guard("candidateCount", 0) { session(h).candidates.size }

/** Returns the text to commit, or null while part of the input is still unconverted. */
@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeSelect")
fun nativeSelect(env: Env, clazz: jclass, h: jlong, index: jint): jstring? {
    val text = guard("select", null) { session(h).select(index) } ?: return null
    return env.newString(text)
}

@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeCommitFirst")
fun nativeCommitFirst(env: Env, clazz: jclass, h: jlong): jstring? {
    val text = guard("commitFirst", null) { session(h).commitFirst() } ?: return null
    return env.newString(text)
}

@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeCommitRaw")
fun nativeCommitRaw(env: Env, clazz: jclass, h: jlong): jstring? =
    env.newString(guard("commitRaw", "") { session(h).commitRaw() })

@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeReset")
fun nativeReset(env: Env, clazz: jclass, h: jlong) {
    guard("reset", Unit) { session(h).reset() }
}

/** The learned user data to persist, or null when nothing changed since the last export. */
@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeExportUserData")
fun nativeExportUserData(env: Env, clazz: jclass, h: jlong): jstring? {
    val data = guard("exportUserData", null) {
        val lexicon = handle(h).lexicon
        if (lexicon.userDataDirty) lexicon.exportUserData() else null
    } ?: return null
    return env.newString(data)
}

/**
 * The syllables of the input being typed that can take a tone mark (注音), one per line:
 * "start end tone v1 v2 v3 v4 v5", where [start, end) is where the syllable is shown in the
 * composition, tone is the mark it has (1–5, 0 = none) and v1..v5 are its five marked forms.
 */
@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeSyllables")
fun nativeSyllables(env: Env, clazz: jclass, h: jlong): jstring? =
    env.newString(
        guard("syllables", "") {
            session(h).syllables.joinToString("\n") { s ->
                "${s.start} ${s.end} ${s.tone} " + s.variants.joinToString(" ")
            }
        },
    )

/** Marks syllable [index] with [tone] (1–5; 0 or its current tone clears); false if no word has it. */
@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeSetTone")
fun nativeSetTone(env: Env, clazz: jclass, h: jlong, index: jint, tone: jint): jboolean =
    guard("setTone", false) { session(h).setTone(index, tone) }.toJ()

/** Keypad (九键) input: the spellings the first ambiguous syllable can have, joined by '\n'. */
@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeSpellings")
fun nativeSpellings(env: Env, clazz: jclass, h: jlong): jstring? =
    env.newString(guard("spellings", "") { session(h).spellings.joinToString("\n") })

/** Keypad (九键) input: settles the first ambiguous syllable as [spelling]; false if it does not fit. */
@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeChooseSpelling")
fun nativeChooseSpelling(env: Env, clazz: jclass, h: jlong, spelling: jstring?): jboolean =
    guard("chooseSpelling", false) {
        val s = env.readString(spelling)
        s != null && session(h).chooseSpelling(s)
    }.toJ()

/** Keypad (九键) input: the spellings syllable [index] can have (a settled one too), joined by '\n'. */
@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeSpellingsAt")
fun nativeSpellingsAt(env: Env, clazz: jclass, h: jlong, index: jint): jstring? =
    env.newString(guard("spellingsAt", "") { session(h).spellingsAt(index).joinToString("\n") })

/** Keypad (九键) input: settles syllable [index] as [spelling]; false if it does not fit. */
@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeChooseSpellingAt")
fun nativeChooseSpellingAt(env: Env, clazz: jclass, h: jlong, index: jint, spelling: jstring?): jboolean =
    guard("chooseSpellingAt", false) {
        val s = env.readString(spelling)
        s != null && session(h).chooseSpellingAt(index, s)
    }.toJ()

/** 注音即分词: whether a tone ends the last syllable, so the next letter starts a new one. */
@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeSetToneSeparates")
fun nativeSetToneSeparates(env: Env, clazz: jclass, h: jlong, on: jboolean) {
    guard("setToneSeparates", Unit) { session(h).toneSeparates = on.toInt() != 0 }
}

// ---- Japanese (日本語) ---------------------------------------------------------------------

private class JapaneseHandle(val lexicon: JapaneseLexicon) {
    val session = JapaneseSession(lexicon)
}

private fun jaHandle(h: jlong): JapaneseHandle = h.toCPointer<CPointed>()!!.asStableRef<JapaneseHandle>().get()

private fun ja(h: jlong): JapaneseSession = jaHandle(h).session

@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeJaCreate")
fun nativeJaCreate(env: Env, clazz: jclass, dictionary: jbyteArray?, userData: jstring?): jlong =
    guard("jaCreate", 0L) {
        val lexicon = JapaneseLexicon.parse(env.readBytes(dictionary))
        env.readString(userData)?.let { lexicon.importUserData(it) }
        StableRef.create(JapaneseHandle(lexicon)).asCPointer().toLong()
    }

@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeJaDestroy")
fun nativeJaDestroy(env: Env, clazz: jclass, h: jlong) {
    guard("jaDestroy", Unit) {
        if (h != 0L) h.toCPointer<CPointed>()!!.asStableRef<JapaneseHandle>().dispose()
    }
}

@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeJaEntryCount")
fun nativeJaEntryCount(env: Env, clazz: jclass, h: jlong): jint =
    guard("jaEntryCount", 0) { jaHandle(h).lexicon.entryCount }

/** A romaji letter, `-` (ー) or `'` (n'); false when [ch] is not romaji input. */
@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeJaType")
fun nativeJaType(env: Env, clazz: jclass, h: jlong, ch: jint): jboolean =
    guard("jaType", false) { ja(h).type(ch.toChar()) }.toJ()

/** Deletes the last accent digit, else the last letter or kana. */
@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeJaBackspace")
fun nativeJaBackspace(env: Env, clazz: jclass, h: jlong): jboolean =
    guard("jaBackspace", false) { ja(h).backspace() }.toJ()

@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeJaIsComposing")
fun nativeJaIsComposing(env: Env, clazz: jclass, h: jlong): jboolean =
    guard("jaIsComposing", false) { ja(h).isComposing }.toJ()

@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeJaComposition")
fun nativeJaComposition(env: Env, clazz: jclass, h: jlong): jstring? =
    env.newString(guard("jaComposition", "") { ja(h).composition })

/**
 * Candidates [offset, offset+limit), one per line: the text, a tab, and its accent types
 * written as circled numbers (②, ⓪①), empty when it has none.
 */
@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeJaCandidates")
fun nativeJaCandidates(env: Env, clazz: jclass, h: jlong, offset: jint, limit: jint): jstring? =
    env.newString(
        guard("jaCandidates", "") {
            val all = ja(h).candidates
            val from = offset.coerceIn(0, all.size)
            val to = (from.toLong() + limit.coerceAtLeast(0)).coerceAtMost(all.size.toLong()).toInt()
            all.subList(from, to).joinToString("\n") { it.text + "\t" + AccentNotation.of(it.accents) }
        },
    )

@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeJaCandidateCount")
fun nativeJaCandidateCount(env: Env, clazz: jclass, h: jlong): jint =
    guard("jaCandidateCount", 0) { ja(h).candidateCount }

@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeJaSelect")
fun nativeJaSelect(env: Env, clazz: jclass, h: jlong, index: jint): jstring? {
    val text = guard("jaSelect", null) { ja(h).select(index) } ?: return null
    return env.newString(text)
}

@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeJaCommitFirst")
fun nativeJaCommitFirst(env: Env, clazz: jclass, h: jlong): jstring? {
    val text = guard("jaCommitFirst", null) { ja(h).commitFirst() } ?: return null
    return env.newString(text)
}

@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeJaCommitRaw")
fun nativeJaCommitRaw(env: Env, clazz: jclass, h: jlong): jstring? =
    env.newString(guard("jaCommitRaw", "") { ja(h).commitRaw() })

@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeJaReset")
fun nativeJaReset(env: Env, clazz: jclass, h: jlong) {
    guard("jaReset", Unit) { ja(h).reset() }
}

/** Katakana input (片假名): the reading shown, committed with Enter and offered first in katakana. */
@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeJaSetKatakana")
fun nativeJaSetKatakana(env: Env, clazz: jclass, h: jlong, on: jboolean) {
    guard("jaSetKatakana", Unit) { ja(h).katakana = on.toInt() != 0 }
}

/** Adds [digit] to the accent type (1 then 2: ⑫); false, changing nothing, if no word has it. */
@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeJaTypeAccent")
fun nativeJaTypeAccent(env: Env, clazz: jclass, h: jlong, digit: jint): jboolean =
    guard("jaTypeAccent", false) { ja(h).typeAccent(digit) }.toJ()

/** The digits the accent type can take next: bit d set when [nativeJaTypeAccent] with d would work. */
@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeJaAccentMask")
fun nativeJaAccentMask(env: Env, clazz: jclass, h: jlong): jint =
    guard("jaAccentMask", 0) {
        val s = ja(h)
        var mask = 0
        for (d in 0..9) if (s.canTypeAccent(d)) mask = mask or (1 shl d)
        mask
    }

/** The accent type typed so far as digits ("12"), "" for none. */
@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeJaAccent")
fun nativeJaAccent(env: Env, clazz: jclass, h: jlong): jstring? =
    env.newString(guard("jaAccent", "") { ja(h).accent })

@CName("Java_com_kmp_pinyin_ime_NativeEngine_nativeJaExportUserData")
fun nativeJaExportUserData(env: Env, clazz: jclass, h: jlong): jstring? {
    val data = guard("jaExportUserData", null) {
        val lexicon = jaHandle(h).lexicon
        if (lexicon.userDataDirty) lexicon.exportUserData() else null
    } ?: return null
    return env.newString(data)
}
