package com.kmp.pinyin.windows

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.UShortVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.windows.CloseHandle
import platform.windows.CreateDirectoryW
import platform.windows.CreateFileW
import platform.windows.DWORDVar
import platform.windows.FILE_APPEND_DATA
import platform.windows.FILE_ATTRIBUTE_NORMAL
import platform.windows.FILE_SHARE_READ
import platform.windows.FILE_SHARE_WRITE
import platform.windows.GENERIC_READ
import platform.windows.GENERIC_WRITE
import platform.windows.GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS
import platform.windows.GET_MODULE_HANDLE_EX_FLAG_PIN
import platform.windows.GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT
import platform.windows.GetEnvironmentVariableW
import platform.windows.GetFileSizeEx
import platform.windows.GetModuleFileNameW
import platform.windows.GetModuleHandleExW
import platform.windows.HANDLE
import platform.windows.HMODULE
import platform.windows.HMODULEVar
import platform.windows.INVALID_HANDLE_VALUE
import platform.windows.LARGE_INTEGER
import platform.windows.MOVEFILE_REPLACE_EXISTING
import platform.windows.MoveFileExW
import platform.windows.OPEN_ALWAYS
import platform.windows.OPEN_EXISTING
import platform.windows.CREATE_ALWAYS
import platform.windows.OutputDebugStringW
import platform.windows.ReadFile
import platform.windows.WCHARVar
import platform.windows.WriteFile

/** A function compiled into this DLL; its address identifies our module. */
private val moduleMarker = staticCFunction<Int> { 0 }

/** HMODULE of KmpPinyinIme.dll (not of the host process). */
internal val dllModule: HMODULE by lazy {
    memScoped {
        val h = alloc<HMODULEVar>()
        GetModuleHandleExW(
            (GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS or GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT).convert(),
            moduleMarker.reinterpret(),
            h.ptr,
        )
        h.value!!
    }
}

/**
 * Keeps the DLL loaded for the life of the host process: the Kotlin/Native runtime (and its
 * GC thread) cannot be torn down, so the module must never be unloaded under it.
 */
internal fun pinDll() {
    memScoped {
        val h = alloc<HMODULEVar>()
        GetModuleHandleExW(
            (GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS or GET_MODULE_HANDLE_EX_FLAG_PIN).convert(),
            moduleMarker.reinterpret(),
            h.ptr,
        )
    }
}

internal val dllPath: String by lazy {
    memScoped {
        val buf = allocArray<WCHARVar>(1024)
        val n = GetModuleFileNameW(dllModule, buf, 1024u).toInt()
        buf.toKString().take(n)
    }
}

internal val dllDirectory: String get() = dllPath.substringBeforeLast('\\')

internal fun env(name: String): String? = memScoped {
    val buf = allocArray<WCHARVar>(1024)
    val n = GetEnvironmentVariableW(name, buf, 1024u).toInt()
    if (n in 1 until 1024) buf.toKString() else null
}

/** %APPDATA%\KmpPinyin (created on demand), or null when unavailable (e.g. sandboxed apps). */
internal val userDataDirectory: String? by lazy {
    env("KMP_PINYIN_USER_DIR")?.let { return@lazy it }
    val base = env("APPDATA") ?: return@lazy null
    val dir = "$base\\KmpPinyin"
    CreateDirectoryW(dir, null)
    dir
}

private fun open(path: String, access: UInt, disposition: Int): HANDLE? {
    val h = CreateFileW(
        path, access, (FILE_SHARE_READ or FILE_SHARE_WRITE).convert(), null,
        disposition.convert(), FILE_ATTRIBUTE_NORMAL.convert(), null,
    )
    return if (h == null || h == INVALID_HANDLE_VALUE) null else h
}

internal fun readFileBytes(path: String): ByteArray? {
    val h = open(path, GENERIC_READ, OPEN_EXISTING) ?: return null
    try {
        val size = memScoped {
            val li = alloc<LARGE_INTEGER>()
            if (GetFileSizeEx(h, li.ptr) == 0) return null
            li.QuadPart
        }
        if (size <= 0 || size > 64L * 1024 * 1024) return ByteArray(0)
        val bytes = ByteArray(size.toInt())
        var off = 0
        memScoped {
            val read = alloc<DWORDVar>()
            bytes.usePinned { pinned ->
                while (off < bytes.size) {
                    val ok = ReadFile(h, pinned.addressOf(off), (bytes.size - off).convert(), read.ptr, null)
                    if (ok == 0 || read.value == 0u) break
                    off += read.value.toInt()
                }
            }
        }
        return if (off == bytes.size) bytes else bytes.copyOf(off)
    } finally {
        CloseHandle(h)
    }
}

private fun writeAll(h: HANDLE, bytes: ByteArray): Boolean {
    if (bytes.isEmpty()) return true
    return memScoped {
        val written = alloc<DWORDVar>()
        bytes.usePinned { WriteFile(h, it.addressOf(0), bytes.size.convert(), written.ptr, null) } != 0 &&
            written.value.toInt() == bytes.size
    }
}

/** Writes [text] as UTF-8 to [path] atomically (temp file + rename). */
internal fun writeFileText(path: String, text: String): Boolean {
    val tmp = "$path.tmp"
    val h = open(tmp, GENERIC_WRITE.toUInt(), CREATE_ALWAYS) ?: return false
    val ok = try {
        writeAll(h, text.encodeToByteArray())
    } finally {
        CloseHandle(h)
    }
    return ok && MoveFileExW(tmp, path, MOVEFILE_REPLACE_EXISTING.convert()) != 0
}

/** Minimal logging: the debugger output plus %TEMP%\KmpPinyinIme.log. */
internal object Log {
    private val file: String? by lazy { env("TEMP")?.let { "$it\\KmpPinyinIme.log" } }

    /** Verbose tracing, enabled by the KMP_PINYIN_DEBUG environment variable. */
    val debug: Boolean by lazy { env("KMP_PINYIN_DEBUG") != null }

    fun i(message: String) = write("I", message)

    inline fun d(message: () -> String) {
        if (debug) write("D", message())
    }

    fun e(message: String, t: Throwable? = null) =
        write("E", if (t == null) message else "$message: $t\n${t.stackTraceToString()}")

    fun write(level: String, message: String) {
        val line = "[KmpPinyin $level] $message\n"
        OutputDebugStringW(line)
        val path = file ?: return
        val h = open(path, FILE_APPEND_DATA.toUInt(), OPEN_ALWAYS) ?: return
        try {
            writeAll(h, line.encodeToByteArray())
        } finally {
            CloseHandle(h)
        }
    }
}

/** Runs [block], logging and swallowing any exception: nothing may unwind into COM callers. */
internal inline fun <T> guarded(where: String, fallback: T, block: () -> T): T =
    try {
        block()
    } catch (t: Throwable) {
        Log.e(where, t)
        fallback
    }

internal fun CPointer<UShortVar>?.str(): String = this?.reinterpret<WCHARVar>()?.toKString() ?: ""
