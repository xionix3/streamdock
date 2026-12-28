package at.streamdock.app.data

import at.streamdock.app.sys.currentTimeMillis
import at.streamdock.app.sys.localMillis
import at.streamdock.app.sys.localTime
import at.streamdock.app.sys.pad2

/**
 * Abo-Laufzeit eines Anbieter-Zugangs ([PlaylistConfig.expiresAt], Unix-Sekunden).
 * Kommt vom Sync-Server (vom Anbieter gemeldet oder in der Verwaltung eingetragen) oder wird in der App eingetragen.
 */
object Abo {
    /** Ab so vielen Tagen vor Ablauf wird gewarnt (rot). */
    const val WARN_DAYS = 30

    enum class Status { OK, SOON, EXPIRED }

    fun status(expiresAt: Long?, nowMillis: Long = currentTimeMillis()): Status? {
        val exp = expiresAt ?: return null
        val now = nowMillis / 1000
        return when {
            exp <= now -> Status.EXPIRED
            exp - now < WARN_DAYS * 86_400L -> Status.SOON
            else -> Status.OK
        }
    }

    /** Ganze Tage bis zum Ablauf (aufgerundet, 0 = heute abgelaufen). */
    fun daysLeft(expiresAt: Long, nowMillis: Long = currentTimeMillis()): Int {
        val left = expiresAt - nowMillis / 1000
        return if (left <= 0) 0 else ((left + 86_399) / 86_400).toInt()
    }

    /**
     * `exp_date` des Anbieters -> Unix-Sekunden, null = unbegrenzt oder nicht genannt. Üblich sind Sekunden; es gibt aber auch
     * Panels mit Millisekunden, einem Datum als Text oder dem Jahr 9999 für „unbegrenzt“.
     */
    fun fromProvider(raw: String?): Long? {
        val t = raw?.trim().orEmpty()
        val day = Regex("""^(\d{4})-(\d{2})-(\d{2})(?:[ T](\d{2}):(\d{2}))?""").find(t)?.groupValues?.drop(1)?.map { it.toIntOrNull() }
        var s = if (day != null) localMillis(day[0]!!, day[1]!!, day[2]!!, day[3] ?: 23, day[4] ?: 59) / 1000
            else t.toLongOrNull() ?: t.toDoubleOrNull()?.takeIf { it < 1e15 }?.toLong() ?: return null
        if (s > 100_000_000_000L) s /= 1000
        return s.takeIf { it in 1_000_000_000L..4_102_444_800L }              // 2001 bis 2100
    }

    /** Grobe Prüfung einer E-Mail-Adresse (name@domain.tld, ohne Leerzeichen). */
    fun isEmail(s: String): Boolean {
        val t = s.trim()
        val at = t.indexOf('@')
        if (at <= 0 || at != t.lastIndexOf('@') || t.any { it.isWhitespace() }) return false
        val domain = t.substring(at + 1)
        val dot = domain.lastIndexOf('.')
        return dot > 0 && dot < domain.length - 1
    }

    /** „31.12.2026“ */
    fun date(expiresAt: Long): String = localTime(expiresAt * 1000).let { "${pad2(it.day)}.${pad2(it.month)}.${it.year}" }

    /** Text für die Einstellungen, null = kein Datum bekannt. */
    fun label(expiresAt: Long?, nowMillis: Long = currentTimeMillis()): String? {
        val exp = expiresAt ?: return null
        return when (status(exp, nowMillis)) {
            Status.EXPIRED -> "Abo abgelaufen am ${date(exp)}"
            Status.SOON -> when (val d = daysLeft(exp, nowMillis)) {
                1 -> "Abo läuft morgen ab (${date(exp)})"
                else -> "Abo läuft in $d Tagen ab (${date(exp)})"
            }
            else -> "Abo bis ${date(exp)}"
        }
    }

    /**
     * Eingabe „31.12.2026“, „31.12.26“, „31.12.“ (dieses bzw. nächstes Jahr) oder „2026-12-31“ -> Ende dieses Tages
     * (Ortszeit) in Unix-Sekunden. Leer = null (kein Datum). Unlesbar -> IllegalArgumentException.
     */
    fun parse(text: String, nowMillis: Long = currentTimeMillis()): Long? {
        val t = text.trim()
        if (t.isEmpty()) return null
        val iso = Regex("""^(\d{4})-(\d{1,2})-(\d{1,2})$""").find(t)
        val de = Regex("""^(\d{1,2})\.\s*(\d{1,2})\.\s*(\d{2}|\d{4})?$""").find(t)
        val (y, m, d) = when {
            iso != null -> Triple(iso.groupValues[1].toInt(), iso.groupValues[2].toInt(), iso.groupValues[3].toInt())
            de != null -> {
                val day = de.groupValues[1].toInt()
                val month = de.groupValues[2].toInt()
                val yy = de.groupValues[3]
                val now = localTime(nowMillis)
                val year = when {
                    yy.length == 4 -> yy.toInt()
                    yy.length == 2 -> 2000 + yy.toInt()
                    month < now.month || (month == now.month && day < now.day) -> now.year + 1
                    else -> now.year
                }
                Triple(year, month, day)
            }
            else -> throw IllegalArgumentException("Datum bitte als TT.MM.JJJJ eingeben, z. B. 31.12.2026")
        }
        require(m in 1..12 && d in 1..31 && y in 2000..2100) { "Kein gültiges Datum: $t" }
        val ms = localMillis(y, m, d, 23, 59)
        // 31.02. o. Ä. rollt in den nächsten Monat – dann ist die Eingabe falsch
        val back = localTime(ms)
        require(back.day == d && back.month == m) { "Kein gültiges Datum: $t" }
        return ms / 1000
    }
}
