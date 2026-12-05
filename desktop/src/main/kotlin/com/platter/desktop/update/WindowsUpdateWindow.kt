package com.platter.desktop.update

import com.google.gson.Gson
import com.platter.desktop.i18n.t
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** A window outside Platter's install directory, so it can stay open while Windows replaces the app. */
internal object WindowsUpdateWindow {
    private val resources = listOf(
        "/update/apply-update.ps1",
        "/update/update-window.xaml",
        "/icons/platter-64.png",
        "/fonts/inter_regular.ttf",
        "/fonts/inter_semi_bold.ttf",
    )

    fun start(msi: Path, directory: Path) {
        val session = Files.createTempDirectory(directory, "window-")
        val ready = session.resolve("ready")
        var helper: Process? = null
        try {
            for (resource in resources) {
                checkNotNull(javaClass.getResourceAsStream(resource)) { "Missing update resource $resource" }.use {
                    Files.copy(it, session.resolve(resource.substringAfterLast('/')))
                }
            }
            writeLabels(session.resolve("labels.json"), Updater.versionOf(msi.fileName.toString()))

            val parent = ProcessHandle.current()
            val command = mutableListOf(
                "powershell.exe", "-NoProfile", "-STA", "-ExecutionPolicy", "Bypass", "-WindowStyle", "Hidden",
                "-File", session.resolve("apply-update.ps1").toString(),
                "-ParentId", parent.pid().toString(),
                "-Msi", msi.toAbsolutePath().toString(),
                "-Log", directory.resolve("install.log").toAbsolutePath().toString(),
            )
            parent.info().command().orElse(null)?.takeIf { it.endsWith("Platter.exe", ignoreCase = true) }?.let {
                command += listOf("-Exe", it)
            }
            helper = ProcessBuilder(command)
                .directory(directory.toFile())
                .redirectErrorStream(true)
                .redirectOutput(directory.resolve("update-window.log").toFile())
                .start()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (helper.isAlive && System.nanoTime() < deadline) {
                if (Files.exists(ready)) return
                Thread.sleep(25)
            }
            throw IOException(t("Could not open the update window"))
        } catch (failure: Exception) {
            helper?.destroyForcibly()
            resources.forEach { remove(session.resolve(it.substringAfterLast('/'))) }
            remove(session.resolve("labels.json"))
            remove(ready)
            remove(session)
            throw failure
        }
    }

    private fun remove(path: Path) {
        runCatching { Files.deleteIfExists(path) }
    }

    private fun writeLabels(path: Path, version: String?) {
        val labels = mapOf(
            "version" to listOfNotNull("Platter", version).joinToString(" "),
            "installing" to t("Installing update"),
            "reopens" to t("Platter will reopen automatically."),
            "failed" to t("Update could not be installed"),
            "closeAndRetry" to t("Close Platter and try again."),
            "errorCode" to t("Windows Installer error %s", "{0}"),
            "installed" to t("Update installed"),
            "restartWindows" to t("Restart Windows to finish the update."),
            "openFailed" to t("Could not open Platter"),
            "open" to t("Open Platter"),
            "log" to t("Installation log"),
            "close" to t("Close"),
        )
        Files.writeString(path, Gson().toJson(labels))
    }
}
