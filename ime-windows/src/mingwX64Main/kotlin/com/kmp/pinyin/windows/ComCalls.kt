package com.kmp.pinyin.windows

import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.COpaquePointerVar
import kotlinx.cinterop.CPointed
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.alloc
import kotlinx.cinterop.invoke
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.value
import platform.posix.GUID
import platform.windows.IUnknown

// IUnknown entries shared by every vtable we build (see ComObject).
internal val comQueryInterface = staticCFunction { p: COpaquePointer?, riid: CPointer<GUID>?, ppv: CPointer<COpaquePointerVar>? ->
    guarded("QueryInterface", E_NOINTERFACE) { ComObject.fromThis<ComObject>(p).queryInterface(riid, ppv) }
}
internal val comAddRef = staticCFunction { p: COpaquePointer? ->
    guarded("AddRef", 1u) { ComObject.fromThis<ComObject>(p).addRef() }
}
internal val comRelease = staticCFunction { p: COpaquePointer? ->
    guarded("Release", 0u) { ComObject.fromThis<ComObject>(p).release() }
}

// Calls on foreign COM pointers.
internal fun releaseCom(p: CPointer<*>?) {
    val u = p?.reinterpret<IUnknown>() ?: return
    u.pointed.lpVtbl!!.pointed.Release!!(u)
}

internal fun addRefCom(p: CPointer<*>?) {
    val u = p?.reinterpret<IUnknown>() ?: return
    u.pointed.lpVtbl!!.pointed.AddRef!!(u)
}

/** QueryInterface on a foreign object; the result is AddRef'ed (release it). */
internal fun <T : CPointed> queryCom(p: CPointer<*>?, iid: Guid): CPointer<T>? {
    val u = p?.reinterpret<IUnknown>() ?: return null
    return memScoped {
        val out = alloc<COpaquePointerVar>()
        val hr = u.pointed.lpVtbl!!.pointed.QueryInterface!!(u, iid.ptr, out.ptr)
        if (succeeded(hr)) out.value?.reinterpret() else null
    }
}

/** Runs [block] with a COM pointer, releasing it afterwards. */
internal inline fun <T : CPointed, R> CPointer<T>.use(block: (CPointer<T>) -> R): R =
    try {
        block(this)
    } finally {
        releaseCom(this)
    }
