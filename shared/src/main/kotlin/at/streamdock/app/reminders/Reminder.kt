package at.streamdock.app.reminders

import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Erinnerung an eine Sendung. Zeiten in Sekunden (Unix).
 * switch = true: kurz vor Beginn automatisch auf den Sender umschalten statt nur zu erinnern.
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
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("title", title).put("channel", channel)
        .put("source", source).put("streamId", streamId).put("start", start).put("end", end).put("switch", switch)

    /** "20:15 · ORF 1" */
    val label: String get() = SimpleDateFormat("HH:mm", Locale.GERMANY).format(Date(start * 1000)) + " · " + channel

    companion object {
        /** Eine Minute vor Beginn erinnern. */
        const val LEAD_SECONDS = 60L

        fun fromJson(o: JSONObject) = Reminder(
            o.getString("id"), o.optString("title"), o.optString("channel"),
            if (o.isNull("source")) null else o.optString("source"), o.getString("streamId"),
            o.optLong("start"), o.optLong("end"), o.optBoolean("switch", false),
        )
    }
}
