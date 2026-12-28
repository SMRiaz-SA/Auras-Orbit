package com.lagradost.runtime.security

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinNT
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary

internal object WindowsContainerToken {
    private interface TokenApi : StdCallLibrary {
        fun OpenProcessToken(process: WinNT.HANDLE, access: Int, token: WinNT.HANDLEByReference): Boolean
        fun GetTokenInformation(token: WinNT.HANDLE, kind: Int, buffer: Pointer, length: Int, size: IntByReference): Boolean
    }

    fun verify() {
        val api = Native.load("Advapi32", TokenApi::class.java)
        val token = WinNT.HANDLEByReference()
        check(api.OpenProcessToken(Kernel32.INSTANCE.GetCurrentProcess(), WinNT.TOKEN_QUERY, token)) {
            "Cannot inspect worker token"
        }
        val handle = token.value
        try {
            Memory(64).use { buffer ->
                val size = IntByReference()
                check(api.GetTokenInformation(handle, 29, buffer, 64, size) && buffer.getInt(0) != 0) {
                    "Worker must be an AppContainer"
                }
                buffer.clear()
                check(api.GetTokenInformation(handle, 30, buffer, 64, size) && buffer.getInt(0) == 0) {
                    "Worker must have no AppContainer capabilities"
                }
            }
        } finally {
            Kernel32.INSTANCE.CloseHandle(handle)
        }
    }
}
