package com.github.ahatem.qtranslate.ui.swing.shared.clipboard

import com.github.ahatem.qtranslate.api.core.Logger
import com.sun.jna.Native
import com.sun.jna.win32.StdCallLibrary

/**
 * Clipboard change detection backed by the Windows clipboard sequence number.
 *
 * Windows advances the sequence on every clipboard write, even when the published data is
 * byte-for-byte identical, so a selection equal to the current clipboard contents is still
 * detected as a copy. The counter is a DWORD and wraps; tokens only ever compare for
 * inequality against a token taken moments earlier, so a wrap between mark and check still
 * reads as a change, which is the correct answer.
 *
 * The constructor takes the native binding so unit tests can substitute a fake; production
 * uses [create], which loads user32.
 */
internal class WindowsClipboardChangeMonitor internal constructor(
    private val user32: User32,
) : ClipboardChangeMonitor {

    /**
     * The current sequence, or null when the native call itself fails.
     *
     * Zero is a valid starting token. A new logon session reports zero until the first
     * clipboard write, so refusing it left every hotkey capture dead after a reboot until the
     * user copied something by hand (#445). The native API also returns zero when the
     * process lacks clipboard access, but that failure is persistent, so a zero token can
     * only ever be followed by more zeros, which [hasChangedSince] reads as "unchanged". The
     * capture then ends unconfirmed instead of accepting stale text.
     */
    override fun mark(): Long? = read()

    /**
     * A zero reading is never a change. Against a non-zero token it is the failure value,
     * and treating it as a new generation would fabricate a copy that never happened. A
     * DWORD wrap that lands exactly on zero is read as unchanged for that one generation,
     * which can only cost a capture, never invent one.
     */
    override fun hasChangedSince(token: Long): Boolean {
        val current = read() ?: return false
        return current != 0L && current != token
    }

    private fun read(): Long? =
        runCatching { user32.GetClipboardSequenceNumber().toLong() }.getOrNull()

    internal interface User32 : StdCallLibrary {
        fun GetClipboardSequenceNumber(): Int
    }

    companion object {
        /** Null when user32 cannot be loaded, so the caller can fall back. */
        fun create(logger: Logger): WindowsClipboardChangeMonitor? = try {
            WindowsClipboardChangeMonitor(Native.load("user32", User32::class.java))
        } catch (t: Throwable) {
            logger.warn("Windows clipboard sequence number unavailable: ${t.message}")
            null
        }
    }
}
