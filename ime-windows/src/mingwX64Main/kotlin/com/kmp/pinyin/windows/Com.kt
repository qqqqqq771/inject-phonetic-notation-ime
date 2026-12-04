package com.kmp.pinyin.windows

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.COpaquePointerVar
import kotlinx.cinterop.CPointed
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.get
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.value
import platform.posix.GUID

// ---- HRESULTs ------------------------------------------------------------------------
internal const val S_OK = 0
internal const val S_FALSE = 1
internal const val E_NOTIMPL = 0x80004001.toInt()
internal const val E_NOINTERFACE = 0x80004002.toInt()
internal const val E_POINTER = 0x80004003.toInt()
internal const val E_FAIL = 0x80004005.toInt()
internal const val E_UNEXPECTED = 0x8000FFFF.toInt()
internal const val CLASS_E_NOAGGREGATION = 0x80040110.toInt()
internal const val CLASS_E_CLASSNOTAVAILABLE = 0x80040111.toInt()
internal const val TF_E_SYNCHRONOUS = 0x80040205.toInt()

internal fun succeeded(hr: Int) = hr >= 0

/** An immutable GUID with a permanently allocated native copy for passing to COM. */
internal class Guid private constructor(
    private val d1: UInt,
    private val d2: UShort,
    private val d3: UShort,
    private val d4: UByteArray,
    private val text: String,
) {
    val ptr: CPointer<GUID> by lazy {
        val g = nativeHeap.alloc<GUID>()
        g.Data1 = d1
        g.Data2 = d2
        g.Data3 = d3
        for (i in 0 until 8) g.Data4[i] = d4[i]
        g.ptr
    }

    fun matches(p: CPointer<GUID>?): Boolean {
        val g = p?.pointed ?: return false
        if (g.Data1 != d1 || g.Data2 != d2 || g.Data3 != d3) return false
        for (i in 0 until 8) if (g.Data4[i] != d4[i]) return false
        return true
    }

    /** "{xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx}" as used in the registry. */
    override fun toString(): String = "{$text}"

    companion object {
        fun of(s: String): Guid {
            val h = s.trim('{', '}').uppercase()
            val p = h.split('-')
            require(p.size == 5 && h.length == 36) { "bad guid $s" }
            val tail = p[3] + p[4]
            val d4 = UByteArray(8) { tail.substring(it * 2, it * 2 + 2).toUByte(16) }
            return Guid(p[0].toUInt(16), p[1].toUShort(16), p[2].toUShort(16), d4, h)
        }
    }
}

/**
 * Base class for COM objects implemented in Kotlin.
 *
 * Every implemented interface is a small native block `{ vtable*, StableRef* }`: the
 * interface pointer handed to COM points at that block, so a vtable callback recovers the
 * Kotlin object from `this` via [fromThis]. All interfaces share one reference count.
 * Objects live on their apartment thread (TSF objects are STA), so the count is not atomic.
 */
internal abstract class ComObject {
    private var refCount = 1
    private val self: StableRef<ComObject> = StableRef.create(this)
    private val interfaces = ArrayList<Pair<Guid, CPointer<COpaquePointerVar>>>(4)

    /** Registers an implemented interface; the first one also answers IUnknown. */
    protected fun implement(iid: Guid, vtable: CPointer<*>) {
        val block = nativeHeap.allocArray<COpaquePointerVar>(2)
        block[0] = vtable
        block[1] = self.asCPointer()
        interfaces.add(iid to block)
    }

    /** The native pointer of interface [iid] (no AddRef). */
    fun <T : CPointed> pointer(iid: Guid): CPointer<T> =
        interfaces.first { it.first === iid }.second.reinterpret()

    fun queryInterface(riid: CPointer<GUID>?, ppv: CPointer<COpaquePointerVar>?): Int {
        if (ppv == null) return E_POINTER
        val hit = if (Guids.IID_IUnknown.matches(riid)) interfaces.firstOrNull()
        else interfaces.firstOrNull { it.first.matches(riid) }
        if (hit == null) {
            ppv.pointed.value = null
            return E_NOINTERFACE
        }
        ppv.pointed.value = hit.second
        addRef()
        return S_OK
    }

    fun addRef(): UInt = (++refCount).toUInt()

    fun release(): UInt {
        val left = --refCount
        if (left == 0) {
            try {
                onFinalRelease()
            } finally {
                interfaces.forEach { nativeHeap.free(it.second.rawValue) }
                interfaces.clear()
                self.dispose()
            }
        }
        return left.coerceAtLeast(0).toUInt()
    }

    protected open fun onFinalRelease() {}

    companion object {
        /** Recovers the Kotlin object behind an interface pointer created by [implement]. */
        @Suppress("UNCHECKED_CAST")
        fun <T : ComObject> fromThis(thisPtr: CPointer<*>?): T =
            thisPtr!!.reinterpret<COpaquePointerVar>()[1]!!.asStableRef<ComObject>().get() as T
    }
}

/** GUIDs of the COM interfaces and TSF categories used here. */
internal object Guids {
    // This input method.
    val CLSID_TextService = Guid.of("B6D3F1A2-5C7E-4E8B-9A1D-3F2C6E8B7A41")
    val GUID_Profile = Guid.of("C2A4E6F8-1B3D-4F5A-8C7E-9D0B2A4C6E81")

    val IID_IUnknown = Guid.of("00000000-0000-0000-C000-000000000046")
    val IID_IClassFactory = Guid.of("00000001-0000-0000-C000-000000000046")

    val IID_ITfTextInputProcessor = Guid.of("AA80E7F7-2021-11D2-93E0-0060B067B86E")
    val IID_ITfKeyEventSink = Guid.of("AA80E7F5-2021-11D2-93E0-0060B067B86E")
    val IID_ITfThreadMgrEventSink = Guid.of("AA80E80E-2021-11D2-93E0-0060B067B86E")
    val IID_ITfCompositionSink = Guid.of("A781718C-579A-4B15-A280-32B8577ACC5E")
    val IID_ITfEditSession = Guid.of("AA80E803-2021-11D2-93E0-0060B067B86E")
    val IID_ITfKeystrokeMgr = Guid.of("AA80E7F0-2021-11D2-93E0-0060B067B86E")
    val IID_ITfSource = Guid.of("4EA48A35-60AE-446F-8FD6-E6A8D82459F7")
    val IID_ITfContextComposition = Guid.of("D40C8AAE-AC92-4FC7-9A11-0EE0E23AA39B")
    val IID_ITfInsertAtSelection = Guid.of("55CE16BA-3014-41C1-9CEB-FADE1446AC6C")
    val IID_ITfInputProcessorProfileMgr = Guid.of("71C6E74C-0F28-11D8-A82A-00065B84435C")
    val IID_ITfCategoryMgr = Guid.of("C3ACEFB5-F69D-4905-938F-FCADCF4BE830")

    val CLSID_TF_InputProcessorProfiles = Guid.of("33C53A50-F456-4884-B049-85FD643ECFED")
    val CLSID_TF_CategoryMgr = Guid.of("A4B544A1-438D-4B41-9325-869523E2D6C7")

    val GUID_TFCAT_TIP_KEYBOARD = Guid.of("34745C63-B2F0-4784-8B67-5E12C8701A31")
    val GUID_TFCAT_TIPCAP_IMMERSIVESUPPORT = Guid.of("13A016DF-560B-46CD-947A-4C3AF1E0E35D")
    val GUID_TFCAT_TIPCAP_SYSTRAYSUPPORT = Guid.of("25504FB4-7BAB-4BC1-9C69-CF81890F0EF5")
}
