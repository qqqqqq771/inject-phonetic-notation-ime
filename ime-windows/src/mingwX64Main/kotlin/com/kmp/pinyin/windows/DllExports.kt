@file:Suppress("FunctionName", "unused")

package com.kmp.pinyin.windows

import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.COpaquePointerVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.pointed
import kotlinx.cinterop.set
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.value
import platform.posix.GUID
import kotlin.experimental.ExperimentalNativeApi

/** IClassFactory for [TextService]; a process-lifetime singleton. */
private object ClassFactory : ComObject() {
    init {
        // IClassFactory is not in the TSF interop: build its 5-slot vtable by hand.
        val vtbl = nativeHeap.allocArray<COpaquePointerVar>(5)
        vtbl[0] = comQueryInterface
        vtbl[1] = staticCFunction { _: COpaquePointer? -> 2u } // never destroyed
        vtbl[2] = staticCFunction { _: COpaquePointer? -> 1u }
        vtbl[3] = staticCFunction { _: COpaquePointer?, outer: COpaquePointer?, riid: CPointer<GUID>?, ppv: CPointer<COpaquePointerVar>? ->
            guarded("CreateInstance", E_FAIL) { createInstance(outer, riid, ppv) }
        }
        vtbl[4] = staticCFunction { _: COpaquePointer?, _: Int -> S_OK } // LockServer: the DLL is pinned anyway
        implement(Guids.IID_IClassFactory, vtbl)
    }

    private fun createInstance(outer: COpaquePointer?, riid: CPointer<GUID>?, ppv: CPointer<COpaquePointerVar>?): Int {
        if (ppv == null) return E_POINTER
        ppv.pointed.value = null
        if (outer != null) return CLASS_E_NOAGGREGATION
        val service = TextService()
        val hr = service.queryInterface(riid, ppv)
        service.release() // the caller now holds the only reference (if QI succeeded)
        return hr
    }
}

@OptIn(ExperimentalNativeApi::class)
@CName("DllGetClassObject")
fun DllGetClassObject(rclsid: CPointer<GUID>?, riid: CPointer<GUID>?, ppv: CPointer<COpaquePointerVar>?): Int =
    guarded("DllGetClassObject", E_FAIL) {
        pinDll()
        if (ppv == null) return@guarded E_POINTER
        ppv.pointed.value = null
        if (!Guids.CLSID_TextService.matches(rclsid)) return@guarded CLASS_E_CLASSNOTAVAILABLE
        ClassFactory.queryInterface(riid, ppv)
    }

/** The Kotlin/Native runtime cannot be unloaded, so neither can this DLL. */
@OptIn(ExperimentalNativeApi::class)
@CName("DllCanUnloadNow")
fun DllCanUnloadNow(): Int = S_FALSE

@OptIn(ExperimentalNativeApi::class)
@CName("DllRegisterServer")
fun DllRegisterServer(): Int = guarded("DllRegisterServer", E_FAIL) { Registration.register() }

@OptIn(ExperimentalNativeApi::class)
@CName("DllUnregisterServer")
fun DllUnregisterServer(): Int = guarded("DllUnregisterServer", E_FAIL) { Registration.unregister() }
