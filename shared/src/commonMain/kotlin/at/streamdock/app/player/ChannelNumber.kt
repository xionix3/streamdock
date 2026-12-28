package at.streamdock.app.player

/**
 * Sendernummer mit den Zifferntasten (Fernbedienung, Tastatur): sammelt die Ziffern, bis kurz nichts mehr kommt ([WAIT_MS]) – oder
 * geht sofort weiter, wenn keine Stelle mehr dazupasst. Gezählt wird wie in der Senderliste des Players, ab 1.
 */
class ChannelNumber {
    /** Bisher getippt, leer = nichts. */
    var typed = ""
        private set

    /** Nächste Ziffer. true = vollständig: Eine weitere Stelle gäbe es in einer Liste mit [size] Sendern nicht. */
    fun add(digit: Int, size: Int): Boolean {
        typed += digit
        return typed.toInt() * 10 > size
    }

    /** Platz des Senders in der Liste (0 = erster), solange getippt wird; null = die Nummer gibt es dort nicht. */
    fun index(size: Int): Int? = typed.toIntOrNull()?.minus(1)?.takeIf { it in 0 until size }

    fun clear() { typed = "" }

    companion object {
        const val WAIT_MS = 1_800L
    }
}
