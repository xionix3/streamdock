package at.streamdock.app.player

import at.streamdock.app.data.ArchiveShow
import at.streamdock.app.sys.currentTimeMillis
import kotlin.math.abs

/**
 * Wiedergabe einer gespeicherten Sendung (für alle Player). Manche Anbieter liefern sie als HLS – darin kann der Player selbst
 * spulen. Die anderen schicken einen Strom ohne Anfang und Ende: Dort wird zum Spulen neu verbunden, ab der gewünschten Minute
 * (genauer geht es bei den Anbietern nicht). Nach außen ist es immer eine durchgehende Sendung: Alle Stellen hier sind Sekunden
 * seit ihrem Beginn.
 */
class ArchiveTrack(val show: ArchiveShow, private val now: () -> Long = { currentTimeMillis() / 1000 }) {
    /** An dieser Stelle beginnt, was gerade geöffnet ist (kann knapp vor dem Anfang der Sendung liegen). */
    var base = 0L
        private set
    var form = show.form
        private set
    var url = ""
        private set
    /** Länge der ganzen Sendung – auch, wenn sie noch läuft. */
    val length: Long = show.end - show.start
    /** So viel davon hat der Anbieter schon gespeichert. */
    val available: Long get() = (minOf(show.end, now()) - show.start).coerceIn(0L, length)
    /**
     * Die Zeitstempel sind mitten in der Sendung gesprungen, weil der Sender während der Aufzeichnung neu gestartet ist. ExoPlayer und
     * AVPlayer rechnen das bei HLS selbst heraus, mpv nicht.
     */
    var jumped = false
        private set
    /** Kann der Player darin selbst spulen? Nach einem Sprung der Zeitstempel fände er die Stelle nicht mehr. */
    val seekable: Boolean get() = !jumped && url.substringBefore('?').endsWith(".m3u8", ignoreCase = true)

    private var forms = 1
    private var tried = 0
    private var failures = 0
    private var openedAt = 0L
    private var seen = 0.0
    private var seenAt = 0L
    private var slip = 0.0
    private var aim: Double? = null
    private var aimedAt = 0L

    /**
     * Öffnen ab der Stelle [at] -> um so viele Sekunden muss der Player danach noch vorspulen. Kann er das selbst (HLS), gibt es gleich
     * die ganze Sendung, sonst nur den Rest ab der Minute, in der die Stelle liegt.
     */
    fun open(at: Long): Long {
        val to = at.coerceIn(0L, maxOf(available - 30, 0L))
        openFrom(show.start)
        if (!seekable) openFrom(show.start + to)
        openedAt = now()
        if (!seekable) return 0L
        sought(to)
        seen = (to - base).toDouble()
        return to - base
    }

    /** Dorthin (Sekunden seit Beginn der Sendung) spult der Player gerade selbst. */
    fun sought(at: Long) { aim = (at - base).toDouble(); aimedAt = now() }

    /**
     * Der Player findet die Stelle nicht, zu der er selbst spult: mpv überspringt alles mit kleineren Zeitstempeln – nach einem Sprung
     * ist das der ganze Rest der Sendung. -> Stelle, ab der neu zu verbinden ist. null = es liegt nicht daran.
     */
    fun lost(): Long? {
        val to = base + (aim ?: seen).toLong()
        if (!seekable || to >= available - 90) return null
        jumped = true
        return to.coerceAtLeast(0L)
    }

    private fun openFrom(time: Long) {
        val from = time.floorDiv(60L) * 60
        base = from - show.start
        val urls = show.urls(from, (((show.end - from) + 59) / 60).toInt().coerceAtLeast(1))
        forms = urls.size
        form = form.coerceIn(0, urls.lastIndex)
        url = urls[form]
        seen = 0.0
        slip = 0.0
        aim = null
        seenAt = now()
    }

    /**
     * Stelle in der Sendung, wenn der Player bei [raw] Sekunden steht. [moved] = gerade wurde gespult, die Stelle darf also irgendwo
     * liegen. Springt sie sonst, waren es die Zeitstempel: Dann zählt es hier einfach weiter.
     */
    fun position(raw: Double, moved: Boolean = true): Double {
        val t = now()
        val on = seen + (t - seenAt)
        if (seekable) {
            // Eine Stelle außerhalb der Sendung gibt es nicht, auch nicht nach dem Spulen
            if (raw !in -60.0..(length - base + 120.0) || !moved && raw !in (seen - 30)..(on + 30)) {
                slip = (aim?.takeIf { moved && t - aimedAt < 60 } ?: on) - raw
                jumped = true
            }
        } else if (raw + slip < seen - 90 || raw + slip > on + 90) slip = seen - raw
        seen = raw + slip
        seenAt = t
        if (!moved || aim?.let { abs(seen - it) < 30 } == true) aim = null       // dort (mpv meldet das Ziel schon, während es noch sucht)
        return base + seen
    }

    /** Läuft: Diese Form der Adresse nimmt der Anbieter – gleich merken. */
    fun works() {
        if (tried > 0 || form != show.form) show.works(form)
        tried = 0
    }

    /** Geht nicht auf: nächste Form der Adresse versuchen. false = alle durch, der Anbieter hat die Sendung nicht (mehr). */
    fun next(): Boolean {
        if (++tried >= forms) { tried = 0; return false }
        form = (form + 1) % forms
        return true
    }

    /**
     * Zum Spulen neu verbinden: ab dieser Stelle, damit es von [from] aus auch wirklich in die gewünschte Richtung geht –
     * zehn Sekunden vor hieße sonst oft: zurück zum Anfang der Minute.
     */
    fun target(from: Long, to: Long): Long {
        val minute = (show.start + to).floorDiv(60L) * 60 - show.start
        return (if (to > from && minute <= from) minute + 60 else to).coerceIn(0L, maxOf(available - 30, 0L))
    }

    enum class End { ON, LIVE, OVER, BROKEN }

    /** Der geöffnete Abschnitt ist an der Stelle [at] zu Ende. */
    fun ended(at: Long): End {
        // Kam gar nichts mehr, nicht endlos weiter versuchen
        val quick = now() - openedAt < 15 && at - base < 15
        failures = if (quick) failures + 1 else 0
        return when {
            at >= length - 90 -> End.OVER
            at < available - 90 -> if (failures > 2) End.BROKEN else End.ON
            now() < show.endsAt -> End.LIVE
            else -> End.OVER
        }
    }
}
