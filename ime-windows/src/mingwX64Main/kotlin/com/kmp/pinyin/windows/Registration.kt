package com.kmp.pinyin.windows

import kotlinx.cinterop.COpaquePointerVar
import kotlinx.cinterop.CPointed
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.invoke
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.value
import kotlinx.cinterop.wcstr
import platform.windows.CLSCTX_INPROC_SERVER
import platform.windows.COINIT_APARTMENTTHREADED
import platform.windows.CoCreateInstance
import platform.windows.CoInitializeEx
import platform.windows.CoUninitialize
import platform.windows.ERROR_SUCCESS
import platform.windows.HKEYVar
import platform.windows.HKEY_LOCAL_MACHINE
import platform.windows.KEY_WRITE
import platform.windows.REG_OPTION_NON_VOLATILE
import platform.windows.REG_SZ
import platform.windows.RegCloseKey
import platform.windows.RegCreateKeyExW
import platform.windows.RegDeleteTreeW
import platform.windows.RegSetValueExW
import tsf.ITfCategoryMgr
import tsf.ITfInputProcessorProfileMgr

/**
 * Self-registration (regsvr32): the in-proc COM server under HKLM, the TSF language
 * profile for zh-CN and the TIP categories. Requires administrator rights.
 */
internal object Registration {
    private const val LANGID_ZH_CN: UShort = 0x0804u
    private const val DESCRIPTION = "KMP 拼音输入法"

    private val clsidKey get() = "Software\\Classes\\CLSID\\${Guids.CLSID_TextService}"

    private val categories = listOf(
        Guids.GUID_TFCAT_TIP_KEYBOARD,
        Guids.GUID_TFCAT_TIPCAP_IMMERSIVESUPPORT,
        Guids.GUID_TFCAT_TIPCAP_SYSTRAYSUPPORT,
    )

    fun register(): Int {
        if (!setString(clsidKey, null, DESCRIPTION) ||
            !setString("$clsidKey\\InprocServer32", null, dllPath) ||
            !setString("$clsidKey\\InprocServer32", "ThreadingModel", "Apartment")
        ) {
            Log.e("cannot write HKLM\\$clsidKey (administrator rights are required)")
            return E_ACCESSDENIED
        }
        return withCom {
            var hr = create<ITfInputProcessorProfileMgr>(Guids.CLSID_TF_InputProcessorProfiles, Guids.IID_ITfInputProcessorProfileMgr) { mgr ->
                memScoped {
                    val icon = iconFile
                    mgr.pointed.lpVtbl!!.pointed.RegisterProfile!!(
                        mgr, Guids.CLSID_TextService.ptr, LANGID_ZH_CN, Guids.GUID_Profile.ptr,
                        DESCRIPTION.wcstr.ptr, DESCRIPTION.length.convert(),
                        icon.wcstr.ptr, icon.length.convert(), 0u,
                        null, 0u, 1, 0u,
                    )
                }
            }
            if (!succeeded(hr)) {
                Log.e("RegisterProfile failed 0x${hr.toUInt().toString(16)}")
                return@withCom hr
            }
            hr = create<ITfCategoryMgr>(Guids.CLSID_TF_CategoryMgr, Guids.IID_ITfCategoryMgr) { mgr ->
                var result = S_OK
                for (cat in categories) {
                    val r = mgr.pointed.lpVtbl!!.pointed.RegisterCategory!!(
                        mgr, Guids.CLSID_TextService.ptr, cat.ptr, Guids.CLSID_TextService.ptr,
                    )
                    if (!succeeded(r)) result = r
                }
                result
            }
            if (!succeeded(hr)) Log.e("RegisterCategory failed 0x${hr.toUInt().toString(16)}")
            Log.i("registered $dllPath")
            hr
        }
    }

    fun unregister(): Int = withCom {
        create<ITfInputProcessorProfileMgr>(Guids.CLSID_TF_InputProcessorProfiles, Guids.IID_ITfInputProcessorProfileMgr) { mgr ->
            mgr.pointed.lpVtbl!!.pointed.UnregisterProfile!!(mgr, Guids.CLSID_TextService.ptr, LANGID_ZH_CN, Guids.GUID_Profile.ptr, 0u)
        }
        create<ITfCategoryMgr>(Guids.CLSID_TF_CategoryMgr, Guids.IID_ITfCategoryMgr) { mgr ->
            for (cat in categories) {
                mgr.pointed.lpVtbl!!.pointed.UnregisterCategory!!(mgr, Guids.CLSID_TextService.ptr, cat.ptr, Guids.CLSID_TextService.ptr)
            }
            S_OK
        }
        RegDeleteTreeW(HKEY_LOCAL_MACHINE, clsidKey)
        Log.i("unregistered")
        S_OK
    }

    /** The language-bar icon: KmpPinyin.ico next to the DLL. */
    private val iconFile: String get() = "$dllDirectory\\KmpPinyin.ico"

    private inline fun withCom(block: () -> Int): Int {
        val hr = CoInitializeEx(null, COINIT_APARTMENTTHREADED)
        try {
            return block()
        } finally {
            if (succeeded(hr)) CoUninitialize()
        }
    }

    private inline fun <T : CPointed> create(clsid: Guid, iid: Guid, block: (CPointer<T>) -> Int): Int {
        val obj = memScoped {
            val out = alloc<COpaquePointerVar>()
            val hr = CoCreateInstance(clsid.ptr, null, CLSCTX_INPROC_SERVER.convert(), iid.ptr, out.ptr)
            if (!succeeded(hr)) return hr
            out.value!!.reinterpret<T>()
        }
        return obj.use(block)
    }

    private fun setString(subKey: String, name: String?, value: String): Boolean = memScoped {
        val key = alloc<HKEYVar>()
        if (RegCreateKeyExW(
                HKEY_LOCAL_MACHINE, subKey, 0u, null, REG_OPTION_NON_VOLATILE.convert(),
                KEY_WRITE.convert(), null, key.ptr, null,
            ) != ERROR_SUCCESS
        ) return@memScoped false
        try {
            val data = value.wcstr
            RegSetValueExW(key.value, name, 0u, REG_SZ.convert(), data.ptr.reinterpret(), data.size.convert()) == ERROR_SUCCESS
        } finally {
            RegCloseKey(key.value)
        }
    }
}

private const val E_ACCESSDENIED = 0x80070005.toInt()
