package at.streamdock.desktop

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLong
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference

interface MacCoreFoundation : Library {
    fun CFStringCreateWithCharacters(allocator: Pointer?, chars: CharArray, length: NativeLong): Pointer?
}

interface MacIOKit : Library {
    fun IOPMAssertionCreateWithName(type: Pointer, level: Int, name: Pointer, id: IntByReference): Int
    fun IOPMAssertionRelease(id: Int): Int
}

/**
 * Bildschirm am Mac wach halten, solange etwas läuft. Unter Windows und Linux macht das mpv selbst. Am Mac zeichnet
 * StreamDock das Bild (siehe [MpvPlayer.create]) und mpv weiß nichts vom Fenster – der Bildschirm ginge mitten im Film aus.
 */
object StayAwake {
    private val iokit by lazy { Native.load("IOKit", MacIOKit::class.java) }
    private val type by lazy { text("PreventUserIdleDisplaySleep") }
    private val name by lazy { text("StreamDock spielt ab") }
    private var held = 0

    private fun text(s: String): Pointer =
        Native.load("CoreFoundation", MacCoreFoundation::class.java).CFStringCreateWithCharacters(null, s.toCharArray(), NativeLong(s.length.toLong()))!!

    /** true = es klappt bzw. ist hier nicht nötig. */
    @Synchronized
    fun set(on: Boolean): Boolean {
        if (!Platform.isMac() || on == (held != 0)) return true
        return runCatching {
            if (on) {
                val id = IntByReference()
                if (iokit.IOPMAssertionCreateWithName(type, 255, name, id) != 0) return false      // 255 = an
                held = id.value
            } else {
                iokit.IOPMAssertionRelease(held)
                held = 0
            }
        }.isSuccess
    }
}
