package at.streamdock.app.data

import at.streamdock.app.sys.fileSystem
import okio.BufferedSink
import okio.Path
import okio.use

/**
 * Dateien so ersetzen, dass immer ein ganzer Stand da ist: daneben schreiben, dann tauschen.
 *
 * Mit [write] … keep = true (Favoriten, Einstellungen am PC) kommt der neue Stand vor dem Tauschen sicher auf den Datenträger und
 * der vorige bleibt als „….bak“ liegen: TV-Sticks hängen oft am USB-Anschluss des Fernsehers und verlieren beim Ausschalten
 * schlagartig den Strom. Eine gerade geschriebene Datei kann danach leer sein – alle Favoriten wären weg.
 */
object SafeFile {
    fun backup(file: Path): Path = file.parent!! / (file.name + ".bak")

    fun write(file: Path, keep: Boolean = false, block: BufferedSink.() -> Unit) {
        // Eigener Name je Schreibvorgang: Zwei gleichzeitige Speicherungen (z. B. zwei Favoriten-Gruppen der Demo)
        // schrieben sonst in dieselbe .tmp-Datei – die zweite Umbenennung scheiterte mit „No such file or directory“.
        val tmp = file.parent!! / (file.name + "." + kotlin.random.Random.nextLong().toULong().toString(36) + ".tmp")
        try {
            fileSystem.write(tmp) { block() }
            if (keep) {
                runCatching { fileSystem.openReadWrite(tmp, mustExist = true).use { it.flush() } }
                if ((fileSystem.metadataOrNull(file)?.size ?: 0L) > 0L) runCatching { fileSystem.atomicMove(file, backup(file)) }
            }
            fileSystem.atomicMove(tmp, file)
        } catch (e: Throwable) {
            runCatching { fileSystem.delete(tmp) }        // voller Speicher: nicht auch noch den angefangenen Rest liegen lassen
            throw e
        }
    }

    /** Erster lesbarer Stand: die Datei selbst, sonst der vorige. [parse] wirft, wenn der Inhalt nicht taugt. */
    fun <T : Any> read(file: Path, parse: (String) -> T): T? =
        listOf(file, backup(file)).firstNotNullOfOrNull { f ->
            runCatching { parse(fileSystem.read(f) { readUtf8() }) }.getOrNull()
        }

    fun delete(file: Path) {
        runCatching { fileSystem.delete(file) }
        runCatching { fileSystem.delete(backup(file)) }
    }
}
