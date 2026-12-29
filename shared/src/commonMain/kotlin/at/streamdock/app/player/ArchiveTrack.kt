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
    /** Kann der Player darin selbst spulen? */
    val seekable: Boolean get() = url.substringBefore('?').endsWith(".m3u8", ignoreCase = true)

    private var forms = 1
    private var tried = 0
    private var failures = 0
    private var openedAt = 0L
    private var seen = 0.0
    private var seenAt = 0L
    private var slip = 0.0

    /**
     * Öffnen ab der Stelle [at] -> um so viele Sekunden muss der Player danach noch vorspulen. Kann er das selbst (HLS), gibt es gleich
     * die ganze Sendung, sonst nur den Rest ab der Minute, in der die Stelle liegt.
     */
    fun open(at: Long): Long {
        val to = at.coerceIn(0L, maxOf(available - 30, 0L))
        openFrom(show.start)
        if (!seekable) openFrom(show.start + to)
        openedAt = now()
        return if (seekable) to - base else 0L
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
        seenAt = now()
    }

    /**
     * Stelle in der Sendung, wenn der Player bei [raw] Sekunden steht. In einem Strom ohne Anfang und Ende springen die Zeitstempel,
     * sobald der Sender während der Aufzeichnung neu gestartet ist – hier zählt es dann einfach weiter.
     */
    fun position(raw: Double): Double {
        if (seekable) return base + raw
        val t = now()
        val at = raw + slip
        if (at < seen - 90 || at > seen + (t - seenAt) + 90) slip = seen - raw
        seen = raw + slip
        seenAt = t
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
