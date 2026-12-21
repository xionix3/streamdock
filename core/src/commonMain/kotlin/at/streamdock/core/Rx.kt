package at.streamdock.core

/**
 * Regulärer Ausdruck für Stellen, die sehr oft laufen (Senderliste aufbereiten: 100.000+ Namen).
 *
 * Android: jeder [Regex]-Aufruf legt einen neuen Matcher mit nativem ICU-Speicher an, der erst bei der nächsten
 * Speicherbereinigung frei wird. ART räumt ab Android 10 erst auf, wenn der native Speicher ein Mehrfaches des
 * Java-Speichers erreicht – bei großen Listen 1–3 GB, dann beendet das System die App. [Rx] nimmt auf der JVM
 * je Thread einen Matcher und setzt ihn nur zurück. Gleiche Muster-Syntax und Ergebnisse wie [Regex].
 */
expect class Rx(pattern: String) {
    /** Gruppenwerte (0 = ganzer Treffer, fehlende Gruppen = ""), wenn der ganze Text passt, sonst null. */
    fun matchEntire(s: String): List<String>?
    /** Gruppenwerte des ersten Treffers oder null. */
    fun find(s: String): List<String>?
    fun containsMatchIn(s: String): Boolean
    fun matches(s: String): Boolean
    /** Für jeden Treffer die Gruppenwerte. */
    fun forEachMatch(s: String, block: (List<String>) -> Unit)
}
