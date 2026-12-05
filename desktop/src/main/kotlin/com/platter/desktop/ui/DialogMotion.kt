package com.platter.desktop.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import java.awt.Component
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.io.File
import javax.swing.JDialog
import javax.swing.JFileChooser
import javax.swing.Timer
import javax.swing.WindowConstants
import kotlin.math.roundToInt

// Matches the separate update window in apply-update.ps1.
internal const val DIALOG_MOTION_MS = 180
internal val DialogOpenEasing = CubicBezierEasing(1f / 3, 1f, 2f / 3, 1f)
internal val DialogCloseEasing = CubicBezierEasing(1f / 3, 0f, 2f / 3, 0f)

private const val SPI_GETCLIENTAREAANIMATION = 0x1042

private interface AnimationPreferences : StdCallLibrary {
    fun SystemParametersInfoW(action: Int, parameter: Int, value: IntByReference, flags: Int): Boolean
}

private val animationPreferences by lazy { Native.load("user32", AnimationPreferences::class.java) }

internal fun dialogAnimationsEnabled(): Boolean {
    if (!Platform.isWindows()) return true
    val enabled = IntByReference()
    return runCatching {
        !animationPreferences.SystemParametersInfoW(SPI_GETCLIENTAREAANIMATION, 0, enabled, 0) || enabled.value != 0
    }.getOrDefault(true)
}

/** The Swing picker stays modal until its last frame on approval, cancellation, or title-bar close. */
internal class FolderChooser(directory: File?) : JFileChooser(directory) {
    private var motion: FolderDialogMotion? = null

    override fun createDialog(parent: Component?): JDialog {
        val dialog = super.createDialog(parent)
        motion = null
        if (!Platform.isWindows() || !dialogAnimationsEnabled()) return dialog

        val animation = FolderDialogMotion(dialog)
        if (!animation.prepare()) return dialog
        motion = animation
        dialog.defaultCloseOperation = WindowConstants.DO_NOTHING_ON_CLOSE
        dialog.addWindowListener(object : WindowAdapter() {
            override fun windowOpened(event: WindowEvent) = animation.open()
            override fun windowClosing(event: WindowEvent) = cancelSelection()
        })
        return dialog
    }

    override fun approveSelection() {
        val animation = motion
        if (animation == null) super.approveSelection() else animation.close { super.approveSelection() }
    }

    override fun cancelSelection() {
        val animation = motion
        if (animation == null) super.cancelSelection() else animation.close { super.cancelSelection() }
    }
}

private class FolderDialogMotion(private val dialog: JDialog) {
    private val user32 = User32.INSTANCE
    private val handle = HWND(Native.getComponentPointer(dialog))
    private val style = user32.GetWindowLong(handle, WinUser.GWL_EXSTYLE)
    private var opacity = 0f
    private var timer: Timer? = null
    private var closing = false

    fun prepare(): Boolean = style and WinUser.WS_EX_LAYERED == 0 && startLayer()

    fun open() {
        if (closing) return
        animateTo(1f, DialogOpenEasing) {
            opacity = 1f
            restoreStyle()
        }
    }

    fun close(complete: () -> Unit) {
        if (closing) return
        closing = true
        dialog.isEnabled = false
        animateTo(0f, DialogCloseEasing, complete)
    }

    private fun animateTo(target: Float, easing: Easing, complete: () -> Unit) {
        timer?.stop()
        val initial = opacity
        if (initial == target || !startLayer()) {
            complete()
            return
        }
        val started = System.nanoTime()
        timer = Timer(16) { tick ->
            val running = tick.source as Timer
            if (!dialog.isShowing) {
                running.stop()
                return@Timer
            }
            val progress = ((System.nanoTime() - started) / (DIALOG_MOTION_MS * 1_000_000f)).coerceAtMost(1f)
            opacity = initial + (target - initial) * easing.transform(progress)
            if (!setOpacity() || progress == 1f) {
                running.stop()
                complete()
            }
        }.also { it.start() }
    }

    // Swing's Window.setOpacity requires an undecorated dialog. Keep the picker's native title bar.
    private fun startLayer(): Boolean {
        user32.SetWindowLong(handle, WinUser.GWL_EXSTYLE, style or WinUser.WS_EX_LAYERED)
        if (setOpacity()) return true
        restoreStyle()
        return false
    }

    private fun setOpacity(): Boolean =
        user32.SetLayeredWindowAttributes(handle, 0, (255 * opacity).roundToInt().toByte(), WinUser.LWA_ALPHA)

    private fun restoreStyle() {
        user32.SetWindowLong(handle, WinUser.GWL_EXSTYLE, style)
        dialog.repaint()
    }
}
