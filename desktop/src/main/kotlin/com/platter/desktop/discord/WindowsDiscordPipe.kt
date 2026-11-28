package com.platter.desktop.discord

import com.sun.jna.Platform
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinBase
import com.sun.jna.platform.win32.WinError
import com.sun.jna.platform.win32.WinNT
import com.sun.jna.ptr.IntByReference
import java.io.IOException

internal class WindowsDiscordPipe private constructor(private val handle: WinNT.HANDLE) : DiscordPipe {
    private val kernel = Kernel32.INSTANCE
    private val transferred = IntByReference()

    override fun read(size: Int): ByteArray {
        val buffer = ByteArray(size)
        if (kernel.ReadFile(handle, buffer, size, transferred, null)) return buffer.copyOf(transferred.value)
        if (kernel.GetLastError() == WinError.ERROR_NO_DATA &&
            kernel.PeekNamedPipe(handle, null, 0, null, transferred, null)
        ) return ByteArray(0)
        throw IOException("Could not read from Discord")
    }

    override fun write(bytes: ByteArray) {
        if (!kernel.WriteFile(handle, bytes, bytes.size, transferred, null) || transferred.value != bytes.size) {
            throw IOException("Could not write to Discord")
        }
    }

    override fun close() {
        kernel.CloseHandle(handle)
    }

    companion object {
        private const val SECURITY_SQOS_PRESENT = 0x00100000
        private const val SECURITY_IDENTIFICATION = 0x00010000

        val supported: Boolean get() = Platform.isWindows()

        fun open(): DiscordPipe? {
            if (!supported) return null
            for (index in 0..9) {
                openPath("""\\?\pipe\discord-ipc-$index""")?.let { return it }
            }
            return null
        }

        internal fun openPath(path: String): DiscordPipe? {
            val kernel = Kernel32.INSTANCE
            val handle = kernel.CreateFile(
                path, WinNT.GENERIC_READ or WinNT.GENERIC_WRITE, 0, null, WinNT.OPEN_EXISTING,
                SECURITY_SQOS_PRESENT or SECURITY_IDENTIFICATION, null,
            )
            if (handle == WinBase.INVALID_HANDLE_VALUE) return null
            val mode = IntByReference(WinBase.PIPE_READMODE_BYTE or WinBase.PIPE_NOWAIT)
            if (kernel.SetNamedPipeHandleState(handle, mode, null, null)) return WindowsDiscordPipe(handle)
            kernel.CloseHandle(handle)
            return null
        }
    }
}
