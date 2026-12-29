package at.streamdock.app.reminders

import at.streamdock.app.data.Guide
import at.streamdock.app.sys.currentTimeMillis
import at.streamdock.app.sys.hhmm
import at.streamdock.json.JSONObject

/**
 * Erinnerung an eine Sendung. Zeiten in Sekunden (Unix).
 * switch = true: kurz vor Beginn automatisch auf den Sender umschalten statt nur zu erinnern.
 * record = true: aufnehmen (nur am PC).
 */
data class Reminder(
    val id: String,
    val title: String,
    val channel: String,
    val source: String?,
    val streamId: String,
    val start: Long,
    val end: Long,
    val switch: Boolean = false,
    val record: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("title", title).put("channel", channel)
        .put("source", source).put("streamId", streamId).put("start", start).put("end", end).put("switch", switch).put("record", record)

    /** „20:15 · ORF 1“ – für Hinweise, die erst kurz vor der Sendung erscheinen, ihren Text aber schon vorher bekommen */
    val short: String get() = hhmm(start * 1000) + " · " + channel

    /** „20:15 · ORF 1“, an anderen Tagen „Morgen 20:15 · ORF 1“ (von heute aus gesehen) */
    val label: String get() = (Guide.dayLabel(start).takeIf { it != "Heute" }?.let { "$it " } ?: "") + short

    /** „Gleich: Tatort“ – bzw. „Läuft schon: …“, wenn die App erst danach geöffnet wurde */
    fun headline(now: Long = currentTimeMillis() / 1000): String = (if (now < start + 60) "Gleich: " else "Läuft schon: ") + title

    /** Beschriftung des Knopfes, der sie wieder wegnimmt */
    val removeText: String get() = if (record) "Aufnahme entfernen" else if (switch) "Umschalten entfernen" else "Erinnerung entfernen"

    /** Bis dahin gilt sie – manche Programme nennen kein Ende. */
    val until: Long get() = if (end > start) end else start + 1800

    /** Jetzt fällig? Von einer Minute vor Beginn bis zum Ende der Sendung (die App war vielleicht so lange zu). */
    fun due(now: Long): Boolean = now >= start - LEAD_SECONDS && now < until

    /** Ohne Nachfrage umschalten nur rund um den Beginn: Wer die App erst mitten in der Sendung öffnet, wird gefragt. */
    fun switchNow(now: Long): Boolean = switch && now < start + LATE_SECONDS

    companion object {
        /** Eine Minute vor Beginn erinnern. */
        const val LEAD_SECONDS = 60L
        private const val LATE_SECONDS = 120L

        fun fromJson(o: JSONObject) = Reminder(
            o.getString("id"), o.optString("title"), o.optString("channel"),
            if (o.isNull("source")) null else o.optString("source"), o.getString("streamId"),
            o.optLong("start"), o.optLong("end"), o.optBoolean("switch", false), o.optBoolean("record", false),
        )
    }
}
