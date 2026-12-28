package at.streamdock.desktop

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Platform
import com.sun.jna.Pointer
import java.util.concurrent.atomic.AtomicBoolean

@Suppress("FunctionName")
interface User32 : Library {
    fun GetWindowLongPtrW(window: Pointer, index: Int): Long
    fun SetWindowLongPtrW(window: Pointer, index: Int, value: Long): Long
    fun GetWindowRect(window: Pointer, rect: Pointer): Boolean
    fun GetWindowPlacement(window: Pointer, placement: Pointer): Boolean
    fun SetWindowPlacement(window: Pointer, placement: Pointer): Boolean
    fun SetWindowPos(window: Pointer, after: Pointer?, x: Int, y: Int, width: Int, height: Int, flags: Int): Boolean
    fun MonitorFromWindow(window: Pointer, flags: Int): Pointer?
    fun GetMonitorInfoW(monitor: Pointer, info: Pointer): Boolean
    fun AllowSetForegroundWindow(process: Int): Boolean
}

/**
 * Vollbild unter Windows: Das Hauptfenster verliert Rahmen und Titelleiste und liegt über dem ganzen Bildschirm. Ein eigenes
 * Vollbild-Fenster bräuchte ein neues Videofenster – also eine neue Verbindung zum Anbieter und ein paar Sekunden Schwarz.
 */
class WindowsFullscreen(private val window: java.awt.Window) {
    private val user32 = Native.load("user32", User32::class.java)
    private val placement = Memory(44)                 // WINDOWPLACEMENT
    private val rect = Memory(16)                      // RECT: links, oben, rechts, unten
    private var style = 0L
    private var on = false

    fun set(full: Boolean) {
        if (full == on) return
        on = full
        val w = Native.getWindowPointer(window)
        if (full) {
            style = user32.GetWindowLongPtrW(w, GWL_STYLE)
            placement.setInt(0, 44)
            user32.GetWindowPlacement(w, placement)
            user32.GetWindowRect(w, rect)
            val info = Memory(40).apply { setInt(0, 40) }      // MONITORINFO: Größe, dann der ganze Bildschirm als RECT
            val monitor = user32.MonitorFromWindow(w, MONITOR_DEFAULTTONEAREST) ?: return
            if (!user32.GetMonitorInfoW(monitor, info)) return
            user32.SetWindowLongPtrW(w, GWL_STYLE, style and (WS_CAPTION or WS_THICKFRAME or WS_MAXIMIZE).inv())
            place(w, info, 4, SWP_NOOWNERZORDER or SWP_FRAMECHANGED)
        } else {
            user32.SetWindowLongPtrW(w, GWL_STYLE, style and WS_MAXIMIZE.inv())
            if (style and WS_MAXIMIZE != 0L) user32.SetWindowPlacement(w, placement)
            else place(w, rect, 0, SWP_NOOWNERZORDER or SWP_NOZORDER or SWP_FRAMECHANGED)
            user32.SetWindowPos(w, null, 0, 0, 0, 0, SWP_NOSIZE or SWP_NOMOVE or SWP_NOZORDER or SWP_NOOWNERZORDER or SWP_FRAMECHANGED)
        }
    }

    /** Fenster an das RECT ab [at] in [r] setzen. */
    private fun place(w: Pointer, r: Memory, at: Long, flags: Int) {
        val x = r.getInt(at)
        val y = r.getInt(at + 4)
        user32.SetWindowPos(w, null, x, y, r.getInt(at + 8) - x, r.getInt(at + 12) - y, flags)
    }

    private companion object {
        const val GWL_STYLE = -16
        const val WS_CAPTION = 0x00C00000L
        const val WS_THICKFRAME = 0x00040000L
        const val WS_MAXIMIZE = 0x01000000L
        const val MONITOR_DEFAULTTONEAREST = 2
        const val SWP_NOSIZE = 0x0001
        const val SWP_NOMOVE = 0x0002
        const val SWP_NOZORDER = 0x0004
        const val SWP_FRAMECHANGED = 0x0020
        const val SWP_NOOWNERZORDER = 0x0200
    }
}

fun interface XErrorHandler : Callback {
    fun invoke(display: Pointer?, event: Pointer?): Int
}

/**
 * Linux: Java übergeht belanglose Fehler des Fenstersystems (etwa eine Abfrage zu einem gerade geschlossenen Fenster). Sobald
 * mpv seine Bildausgabe schließt, gilt aber wieder die Voreinstellung von X11 – und die beendet beim nächsten solchen Fehler
 * das ganze Programm. Deshalb die Behandlung von Java merken und danach wieder einsetzen.
 */
object X11Errors {
    private val setHandler: com.sun.jna.Function? by lazy {
        if (!Platform.isLinux()) null
        else runCatching { NativeLibrary.getInstance("libX11.so.6").getFunction("XSetErrorHandler") }.getOrNull()
    }
    private val ignore = XErrorHandler { _, _ -> 0 }
    @Volatile private var fromJava: Pointer? = null

    /** Vor dem ersten Start von mpv: Behandlung von Java merken. */
    @Synchronized
    fun remember() {
        if (fromJava == null) setHandler?.let { f -> fromJava = f.invokePointer(arrayOf(ignore)); restore() }
    }

    fun restore() { setHandler?.invokePointer(arrayOf(fromJava ?: ignore)) }

    /** [close] schließt mpv – währenddessen und danach gilt die Behandlung von Java. */
    fun guard(close: () -> Unit) {
        if (setHandler == null) { close(); return }
        val done = AtomicBoolean()
        val watch = Thread({ while (!done.get()) { restore(); Thread.sleep(2) } }, "x11-errors").apply { isDaemon = true; start() }
        try { close() } finally { done.set(true); watch.join(); restore() }
    }
}
