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

interface WindowsKernel : Library {
    fun SetThreadExecutionState(flags: Int): Int
}

/**
 * Bildschirm am Mac wach halten, solange etwas läuft. Unter Windows und Linux macht das mpv selbst. Am Mac zeichnet
 * StreamDock das Bild (siehe [MpvPlayer.create]) und mpv weiß nichts vom Fenster – der Bildschirm ginge mitten im Film aus.
 * Bei einer Aufnahme ohne Bild darf der Bildschirm ausgehen, der Rechner aber nicht schlafen gehen – das gilt überall.
 */
object StayAwake {
    private val iokit by lazy { Native.load("IOKit", MacIOKit::class.java) }
    private var display = 0
    private var system = 0
    private var recording = false
    private var linux: Process? = null

    private fun text(s: String): Pointer =
        Native.load("CoreFoundation", MacCoreFoundation::class.java).CFStringCreateWithCharacters(null, s.toCharArray(), NativeLong(s.length.toLong()))!!

    /** -> neuer Halter, 0 = keiner */
    private fun mac(on: Boolean, held: Int, type: String, why: String): Int {
        if (on == (held != 0)) return held
        if (!on) { iokit.IOPMAssertionRelease(held); return 0 }
        val id = IntByReference()
        return if (iokit.IOPMAssertionCreateWithName(text(type), 255, text(why), id) == 0) id.value else 0      // 255 = an
    }

    /** true = es klappt bzw. ist hier nicht nötig. */
    @Synchronized
    fun set(on: Boolean): Boolean {
        if (!Platform.isMac()) return true
        return runCatching { display = mac(on, display, "PreventUserIdleDisplaySleep", "StreamDock spielt ab"); on == (display != 0) }.getOrDefault(false)
    }

    /** Aufnahme: Rechner nicht schlafen lassen. Immer aus demselben Thread aufrufen – Windows merkt es sich je Thread. */
    @Synchronized
    fun record(on: Boolean) {
        if (on == recording) return
        recording = on
        runCatching {
            when {
                Platform.isWindows() ->                                          // ES_CONTINUOUS, dazu ES_SYSTEM_REQUIRED
                    Native.load("kernel32", WindowsKernel::class.java).SetThreadExecutionState(if (on) 0x80000001.toInt() else 0x80000000.toInt())
                Platform.isMac() -> system = mac(on, system, "PreventUserIdleSystemSleep", "StreamDock nimmt auf")
                // „cat“ endet von selbst, wenn StreamDock weg ist – und mit ihm die Sperre
                on -> linux = ProcessBuilder("systemd-inhibit", "--what=idle:sleep", "--who=StreamDock", "--why=Aufnahme läuft", "cat")
                    .redirectErrorStream(true).start()
                else -> { linux?.destroy(); linux = null }
            }
        }
    }
}
