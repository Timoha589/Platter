package com.platter.desktop.data

import com.sun.jna.Platform
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg.HKEY_CURRENT_USER
import java.nio.file.Files
import java.nio.file.Path

internal object WindowsStartup {
    private const val RUN_KEY = "Software\\Microsoft\\Windows\\CurrentVersion\\Run"
    private const val ENTRY_NAME = "Platter"

    // A Gradle run uses java.exe. Only the packaged launcher can start Platter on its own.
    private val launcher by lazy {
        if (!Platform.isWindows()) null
        else ProcessHandle.current().info().command().orElse(null)
            ?.let(Path::of)
            ?.takeIf { it.fileName.toString().equals("Platter.exe", ignoreCase = true) && Files.isRegularFile(it) }
    }
    val available: Boolean get() = launcher != null

    fun isEnabled(): Boolean {
        val exe = launcher ?: return false
        return hasEntry() && Advapi32Util.registryGetStringValue(HKEY_CURRENT_USER, RUN_KEY, ENTRY_NAME)
            .equals("\"$exe\"", ignoreCase = true)
    }

    fun setEnabled(enabled: Boolean) {
        val exe = checkNotNull(launcher)
        if (enabled) {
            val command = "\"$exe\""
            require(command.length <= 260)
            if (!Advapi32Util.registryKeyExists(HKEY_CURRENT_USER, RUN_KEY)) {
                Advapi32Util.registryCreateKey(HKEY_CURRENT_USER, RUN_KEY)
            }
            Advapi32Util.registrySetStringValue(HKEY_CURRENT_USER, RUN_KEY, ENTRY_NAME, command)
        } else if (hasEntry()) {
            Advapi32Util.registryDeleteValue(HKEY_CURRENT_USER, RUN_KEY, ENTRY_NAME)
        }
    }

    private fun hasEntry(): Boolean = Advapi32Util.registryValueExists(HKEY_CURRENT_USER, RUN_KEY, ENTRY_NAME)
}
