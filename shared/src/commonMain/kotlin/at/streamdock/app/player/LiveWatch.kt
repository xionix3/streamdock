package at.streamdock.app.player

/**
 * Überwachung von Live-Streams für den PC- und den iPhone-Player (Android hat dieselbe Logik in `Playback`):
 * lädt ein Sender zu lange, steht das Bild oder bricht er ab, wird neu verbunden – erst dieselbe Adresse,
 * dann die anderen Quellen desselben Senders, danach immer wieder mit wachsender Pause (5 s, 10 s … höchstens 30 s).
 */
class LiveRecovery(private val urls: List<String>) {
    init { require(urls.isNotEmpty()) }

    /** Gerade verwendete Quelle (0 = Hauptadresse). */
    var urlIndex = 0
        private set
    private var retries = 0
    private var rounds = 0

    /** Nächster Versuch: Adresse, Wartezeit, Meldung und wie lange sie stehen bleibt. */
    data class Step(val url: String, val delayMs: Long, val message: String, val showMs: Long)

    val currentUrl: String get() = urls[urlIndex]

    fun next(reason: String, canZap: Boolean = false): Step = when {
        retries < 2 -> {
            retries++
            Step(urls[urlIndex], if (retries == 1) 300L else 2_000L, "$reason – verbinde neu …", 4_000L)
        }
        urlIndex + 1 < urls.size -> {
            urlIndex++
            retries = 0
            Step(urls[urlIndex], 0L, "Quelle gestört – versuche Alternative $urlIndex …", 4_000L)
        }
        else -> {
            rounds++
            urlIndex = 0
            retries = 0
            val wait = (5_000L * rounds).coerceAtMost(30_000L)
            Step(urls[0], wait, "Stream nicht erreichbar – neuer Versuch in ${wait / 1000} s" +
                if (canZap) "\n▲/▼: anderer Sender" else "", wait.coerceAtLeast(6_000L))
        }
    }

    /** Läuft wieder stabil: beim nächsten Ausfall von vorn anfangen (bei der Quelle, die gerade geht). */
    fun stable() {
        retries = 0
        rounds = 0
    }
}

/**
 * Erkennt hängende Live-Streams aus regelmäßigen Messungen (alle ~2 s):
 * lädt länger als [bufferingLimitMs] oder Position steht länger als [frozenLimitMs] -> neu verbinden.
 */
class StallDetector(
    private val bufferingLimitMs: Long = 15_000L,
    private val frozenLimitMs: Long = 12_000L,
    private val stableMs: Long = 30_000L,
) {
    enum class Result { NONE, STABLE, BUFFERING, FROZEN }

    private var bufferingSince = 0L
    private var lastPos: Double? = null
    private var lastProgressAt = 0L
    private var stableSince = 0L

    /** Nach Senderwechsel, Pause oder Neuverbinden. */
    fun reset(nowMs: Long) {
        bufferingSince = 0L
        lastPos = null
        lastProgressAt = nowMs
        stableSince = 0L
    }

    /**
     * @param buffering Player wartet auf Daten
     * @param position Wiedergabeposition in Sekunden, null = noch keine (verbindet bzw. lädt)
     */
    fun sample(nowMs: Long, buffering: Boolean, position: Double?): Result {
        if (buffering || position == null) {
            stableSince = 0L
            if (bufferingSince == 0L) bufferingSince = nowMs
            else if (nowMs - bufferingSince > bufferingLimitMs) return Result.BUFFERING
            return Result.NONE
        }
        bufferingSince = 0L
        if (position != lastPos) {
            lastPos = position
            lastProgressAt = nowMs
            if (stableSince == 0L) stableSince = nowMs
            if (nowMs - stableSince > stableMs) return Result.STABLE
        } else if (nowMs - lastProgressAt > frozenLimitMs) {
            return Result.FROZEN
        }
        return Result.NONE
    }
}
