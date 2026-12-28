package at.streamdock.app.player

import kotlin.time.TimeSource

/**
 * Einschlaf-Timer: beendet die Wiedergabe nach der gewählten Zeit. Läuft beim Umschalten und bei der nächsten Folge weiter.
 * Zählt mit einer Uhr, die nicht springt – viele TV-Sticks stellen Datum und Uhrzeit erst nach dem Einschalten.
 */
class SleepTimer(private val clock: () -> Long = steady()) {
    private var end = -1L
    private var told = false

    /** Gewählte Zeit in Minuten, null = aus. */
    var chosen: Int? = null
        private set

    fun start(minutes: Int) = startSeconds(minutes * 60L).also { chosen = minutes }

    /** Für Tests: kürzer als eine Minute. */
    fun startSeconds(seconds: Long) { end = clock() + seconds * 1_000; told = false; chosen = null }

    fun off() { end = -1; chosen = null }

    /** Minuten bis zum Ende (aufgerundet), null = aus. */
    fun left(): Int? = if (end < 0) null else ((end - clock() + 59_999) / 60_000).toInt().coerceAtLeast(0)

    enum class Event { NONE, SOON, OVER }

    /**
     * Regelmäßig aufrufen. SOON = nur noch eine Minute (einmal), OVER = jetzt beenden. Läuft gerade nichts ([playing] = false), endet
     * er still – sonst wäre gleich wieder Schluss, wenn man später etwas anderes einschaltet.
     */
    fun check(playing: Boolean): Event {
        if (end < 0) return Event.NONE
        val rest = end - clock()
        return when {
            rest <= 0 -> { off(); if (playing) Event.OVER else Event.NONE }
            rest <= 60_000 && !told && playing -> { told = true; Event.SOON }
            else -> Event.NONE
        }
    }

    companion object {
        /** Zur Auswahl, in Minuten. */
        val CHOICES = listOf(15, 30, 60, 90, 120)
        const val SOON_TEXT = "Einschlaf-Timer: In einer Minute ist Schluss"

        fun label(minutes: Int): String = when (minutes) {
            60 -> "1 Stunde"
            90 -> "1½ Stunden"
            120 -> "2 Stunden"
            else -> "$minutes Minuten"
        }

        private fun steady(): () -> Long { val t0 = TimeSource.Monotonic.markNow(); return { t0.elapsedNow().inWholeMilliseconds } }
    }
}
