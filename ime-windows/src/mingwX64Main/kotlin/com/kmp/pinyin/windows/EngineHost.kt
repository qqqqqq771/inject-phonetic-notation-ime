package com.kmp.pinyin.windows

import com.kmp.pinyin.engine.Lexicon
import com.kmp.pinyin.engine.PinyinSession
import com.kmp.pinyin.engine.japanese.JapaneseLexicon
import com.kmp.pinyin.engine.japanese.JapaneseSession
import kotlinx.cinterop.alloc
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import platform.windows.AcquireSRWLockExclusive
import platform.windows.GetTickCount64
import platform.windows.InitializeSRWLock
import platform.windows.ReleaseSRWLockExclusive
import platform.windows.SRWLOCK

/**
 * The process-wide Kotlin/Native engine.
 *
 * TSF creates one text service per UI thread; they share the lexicons (dictionary + user
 * learning) and each owns a [PinyinSession], and a [JapaneseSession] once Japanese is used
 * (the Japanese dictionary is loaded then). Every engine access goes through [locked].
 * The lock must never be held while calling into TSF (edit sessions can re-enter).
 */
internal object EngineHost {
    private const val DICTIONARY_FILE = "pinyin_dict.txt"
    private const val USER_FILE = "user_dict.txt"
    private const val JA_DICTIONARY_FILE = "ja_dict.txt"
    private const val JA_USER_FILE = "user_dict_ja.txt"

    private val lock = nativeHeap.alloc<SRWLOCK>().also { InitializeSRWLock(it.ptr) }
    private var lexicon: Lexicon? = null
    private var loadFailed = false
    private var japanese: JapaneseLexicon? = null
    private var japaneseLoadFailed = false
    private var commitsSinceSave = 0

    fun <T> locked(block: () -> T): T {
        AcquireSRWLockExclusive(lock.ptr)
        try {
            return block()
        } finally {
            ReleaseSRWLockExclusive(lock.ptr)
        }
    }

    /** Creates a session on the shared lexicon (loading it on first use), or null if unavailable. */
    fun newSession(): PinyinSession? = locked { load()?.let { PinyinSession(it) } }

    private fun load(): Lexicon? {
        lexicon?.let { return it }
        if (loadFailed) return null
        val started = GetTickCount64()
        val path = env("KMP_PINYIN_DICT") ?: "$dllDirectory\\$DICTIONARY_FILE"
        val bytes = readFileBytes(path)
        if (bytes == null || bytes.isEmpty()) {
            Log.e("dictionary not found: $path")
            loadFailed = true
            return null
        }
        val lex = Lexicon.parse(bytes)
        userFile()?.let { f -> readFileBytes(f)?.let { lex.importUserData(it.decodeToString()) } }
        lexicon = lex
        Log.i("dictionary loaded: ${lex.wordCount} words in ${GetTickCount64() - started} ms")
        return lex
    }

    /** A Japanese session (loading the Japanese dictionary on first use), or null if unavailable. Holds the lock. */
    fun newJapaneseSessionLocked(): JapaneseSession? = loadJapanese()?.let { JapaneseSession(it) }

    private fun loadJapanese(): JapaneseLexicon? {
        japanese?.let { return it }
        if (japaneseLoadFailed) return null
        val started = GetTickCount64()
        val path = env("KMP_JA_DICT") ?: "$dllDirectory\\$JA_DICTIONARY_FILE"
        val bytes = readFileBytes(path)
        if (bytes == null || bytes.isEmpty()) {
            Log.e("Japanese dictionary not found: $path")
            japaneseLoadFailed = true
            return null
        }
        val lex = JapaneseLexicon.parse(bytes)
        userFile(JA_USER_FILE)?.let { f -> readFileBytes(f)?.let { lex.importUserData(it.decodeToString()) } }
        japanese = lex
        Log.i("Japanese dictionary loaded: ${lex.entryCount} entries in ${GetTickCount64() - started} ms")
        return lex
    }

    private fun userFile(name: String = USER_FILE): String? = userDataDirectory?.let { "$it\\$name" }

    /** Call (holding the lock) after each commit; persists learning every few commits. */
    fun onCommitLocked() {
        if (++commitsSinceSave >= 10) saveLocked()
    }

    fun saveLocked() {
        commitsSinceSave = 0
        lexicon?.takeIf { it.userDataDirty }?.let { lex ->
            userFile()?.let { if (!writeFileText(it, lex.exportUserData())) Log.e("cannot save $it") }
        }
        japanese?.takeIf { it.userDataDirty }?.let { lex ->
            userFile(JA_USER_FILE)?.let { if (!writeFileText(it, lex.exportUserData())) Log.e("cannot save $it") }
        }
    }
}
