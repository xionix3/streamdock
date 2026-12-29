package at.streamdock.app.data

import at.streamdock.app.sys.currentTimeMillis
import at.streamdock.app.sys.localTime
import at.streamdock.app.sys.pad2
import at.streamdock.app.data.XtreamClient.EpgEntry
import kotlin.math.abs

/**
 * Vergangene (oder gerade laufende) Sendung, die der Anbieter noch gespeichert hat.
 * [shift]: So viele Sekunden geht seine Uhr gegenüber der Weltzeit vor – seine Adressen verlangen seine Ortszeit; null = unbekannt.
 */
data class PastShow(val title: String, val start: Long, val end: Long, val desc: String = "", val shift: Int? = null) {
    /** Zum Nachlesen im Programm (Beschreibung nachladen, Erinnerungen …). */
    val entry: EpgEntry get() = EpgEntry(title, start, end, desc)
    fun running(now: Long = currentTimeMillis() / 1000): Boolean = start <= now && now < end
}

/**
 * Eine gespeicherte Sendung zum Abspielen. [start] und [end] in Unix-Sekunden, [endsAt] = so lange steht sie im Programm (danach
 * kommt noch etwas Reserve). [build] liefert die Adressen ab einem Zeitpunkt für so viele Minuten, die beste Form zuerst;
 * [form] ist die, die bei diesem Anbieter zuletzt ging. [live] = der Sender selbst, falls man die laufende Sendung einholt.
 */
class ArchiveShow(
    val start: Long, val end: Long, val endsAt: Long, val form: Int, val live: PlayItem?,
    private val onForm: (Int) -> Unit, private val build: (from: Long, minutes: Int) -> List<String>,
) {
    fun urls(from: Long, minutes: Int): List<String> = build(from, minutes)
    fun works(form: Int) = onForm(form)
}

object Archive {
    /** Sendungen fangen selten pünktlich an: So viele Sekunden kommen hinten dazu, damit das Ende nicht fehlt. */
    const val RESERVE = 10 * 60L

    /** „2026-12-28 20:15:00“ -> Unix-Sekunden, als wäre es Weltzeit; null = kein Datum. */
    fun parse(s: String?): Long? {
        val n = IntArray(6)
        var at = 0
        var digits = 0
        for (c in s.orEmpty()) {
            if (c in '0'..'9') { if (at > 5 || digits > 4) return null; n[at] = n[at] * 10 + (c - '0'); digits++ }
            else if (digits > 0) { at++; digits = 0 }
        }
        if (at < 4 || n[0] !in 1970..2200 || n[1] !in 1..12 || n[2] !in 1..31 || n[3] > 24 || n[4] > 59) return null
        return days(n[0], n[1], n[2]) * 86_400 + n[3] * 3600 + n[4] * 60 + n[5].coerceAtMost(59)
    }

    /** Unix-Sekunden -> Jahr, Monat, Tag, Stunde, Minute, Sekunde (Weltzeit). */
    fun parts(t: Long): IntArray {
        val day = t.floorDiv(86_400L)
        val sec = t.mod(86_400L).toInt()
        // Kalender ab dem 1. März zählen, dann steht der Schalttag am Ende (Verfahren von Howard Hinnant)
        val z = day + 719_468
        val era = z.floorDiv(146_097L)
        val doe = z.mod(146_097L)
        val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val month = (if (mp < 10) mp + 3 else mp - 9).toInt()
        val year = (yoe + era * 400 + (if (month <= 2) 1 else 0)).toInt()
        return intArrayOf(year, month, (doy - (153 * mp + 2) / 5 + 1).toInt(), sec / 3600, sec / 60 % 60, sec % 60)
    }

    private fun days(year: Int, month: Int, day: Int): Long {
        val y = (if (month <= 2) year - 1 else year).toLong()
        val era = y.floorDiv(400L)
        val yoe = y - era * 400
        val doy = (153 * (month + (if (month > 2) -3 else 9)) + 2) / 5 + day - 1
        return era * 146_097 + yoe * 365 + yoe / 4 - yoe / 100 + doy - 719_468
    }

    /** Ortszeit des Anbieters, wie er sie in der Adresse haben will: „2026-12-28:20-15“. */
    fun stamp(t: Long, shift: Int): String = parts(t + shift).let { "${it[0]}-${pad2(it[1])}-${pad2(it[2])}:${pad2(it[3])}-${pad2(it[4])}" }

    /** Um so viel geht die Uhr des Anbieters vor, abgelesen an seiner Angabe [local] zum Zeitpunkt [t]; Unsinniges zählt nicht. */
    fun shift(local: String?, t: Long): Int? {
        val s = (parse(local) ?: return null) - t
        val quarter = ((abs(s) + 450) / 900 * 900).toInt()           // Zeitzonen gehen auf Viertelstunden auf, Uhren selten ganz genau
        return if (t <= 0 || abs(s) > 15 * 3600) null else if (s < 0) -quarter else quarter
    }

    /** Ortszeit dieses Geräts (für Adressen aus M3U-Listen). */
    fun localParts(t: Long): IntArray = localTime(t * 1000).let { intArrayOf(it.year, it.month, it.day, it.hour, it.minute, t.mod(60L).toInt()) }

    /** Kein Programm bekannt: die letzten [days] Tage in vollen Stunden, neueste zuerst. */
    fun hours(days: Int, now: Long): List<PastShow> {
        val first = now / 3600 * 3600
        return (0 until days.coerceIn(1, 7) * 24).map { i ->
            val start = first - i * 3600L
            val from = localTime(start * 1000).hour
            PastShow("$from bis ${(from + 1) % 24} Uhr", start, start + 3600)
        }
    }

    /** Statt eines Senders kann in der Liste gerade seine gespeicherte Sendung stehen – schaltet man weiter, steht dort wieder er. */
    fun restore(items: List<PlayItem>, index: Int): List<PlayItem> {
        fun back(i: Int) = if (i == index) null else items[i].archive?.live
        return if (items.indices.none { back(it) != null }) items else items.mapIndexed { i, it -> back(i) ?: it }
    }

    /** Was davon gibt es noch? Neueste zuerst, jede nur einmal. */
    fun usable(list: List<PastShow>, days: Int, now: Long): List<PastShow> {
        val oldest = now - days * 86_400L
        return list.filter { it.start in oldest until now - 60 && it.end > it.start && it.title.isNotBlank() }
            .sortedByDescending { it.start }.distinctBy { it.start }
    }
}
