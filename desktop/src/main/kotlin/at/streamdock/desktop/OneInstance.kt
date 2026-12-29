package at.streamdock.desktop

import com.sun.jna.Native
import com.sun.jna.Platform
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.channels.FileLock

/**
 * StreamDock nur einmal öffnen: Zwei Fenster schrieben dieselben Dateien (Favoriten, Einstellungen) und nähmen sich beim
 * Anbieter gegenseitig die Verbindung weg. Ein zweiter Start holt stattdessen das offene Fenster nach vorne – verständigt
 * über eine Datei im Datenordner, die das offene Programm wegräumt.
 */
object OneInstance {
    private var channel: FileChannel? = null
    private var lock: FileLock? = null
    @Volatile private var leaving = false
    /** Fenster nach vorne holen (setzt das Hauptfenster). */
    @Volatile var onShow: (() -> Unit)? = null

    /** false = StreamDock ist schon offen und kommt nach vorne; dieses Programm beendet sich. */
    fun claim(dir: File): Boolean {
        val wish = File(dir, "zeigen")
        val ch = try { RandomAccessFile(File(dir, "offen.lock"), "rw").channel } catch (_: IOException) { return true }
        channel = ch
        if (!take(ch)) {
            // Windows lässt nur das gerade gestartete Programm Fenster nach vorne holen – dieses Recht weitergeben
            if (Platform.isWindows()) runCatching { Native.load("user32", User32::class.java).AllowSetForegroundWindow(-1) }
            runCatching { wish.writeText("") }
            val end = System.currentTimeMillis() + 5_000
            while (lock == null && System.currentTimeMillis() < end) {
                Thread.sleep(150)
                if (take(ch)) break                       // das andere hat sich gerade beendet
                if (!wish.exists()) return false          // … hat geantwortet
            }
            // Keine Antwort: Das andere hängt – dann lieber doch starten
        }
        wish.delete()
        Thread({
            while (!leaving) {
                Thread.sleep(500)
                if (!leaving && wish.exists() && wish.delete()) onShow?.invoke()
            }
        }, "zweiter-start").apply { isDaemon = true }.start()
        return true
    }

    /** true = Sperre bekommen (bzw. der Ordner kann keine – dann wie bisher). */
    private fun take(ch: FileChannel): Boolean = try { lock = ch.tryLock(); lock != null } catch (_: IOException) { true }

    /** Vor dem Neustart nach einem Update: Die neue Version darf übernehmen, während sich diese beendet. */
    fun release() {
        leaving = true
        runCatching { lock?.release(); channel?.close() }
    }
}
