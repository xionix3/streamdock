package at.streamdock.core

/**
 * Gleiche Texte nur einmal im Speicher halten (Kategorien, Dateiendungen, Wort-Bausteine der Namen).
 * Bei 100.000+ Einträgen spart das viele Megabyte – sonst hat jede Zeile ihre eigene Kopie.
 * Nicht threadsicher: pro Lade- bzw. Aufbereitungs-Durchgang eine eigene Instanz.
 */
class Interner(initialCapacity: Int = 256) {
    private val map = HashMap<String, String>(initialCapacity)

    fun of(s: String): String = map.getOrPut(s) { s }

    fun ofOrNull(s: String?): String? = if (s == null) null else of(s)
}
