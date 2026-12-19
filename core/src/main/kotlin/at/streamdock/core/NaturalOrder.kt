package at.streamdock.core

import java.text.Normalizer

/**
 * Alphabetische Sortierung, wie man sie erwartet: Groß/klein und Akzente egal, Zahlen nach Wert
 * ("ORF 2" vor "ORF 10"), Sonderzeichen am Anfang ("|AT|") ignoriert.
 */
object NaturalOrder {
    private val MARKS = Regex("\\p{M}+")
    private val NON_ALNUM = Regex("[^\\p{L}\\p{N}]+")

    fun key(s: String): String =
        NON_ALNUM.replace(MARKS.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "").lowercase().replace("ß", "ss"), " ").trim()

    fun compareKeys(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var ei = i
                while (ei < a.length && a[ei].isDigit()) ei++
                var ej = j
                while (ej < b.length && b[ej].isDigit()) ej++
                val na = a.substring(i, ei).trimStart('0')
                val nb = b.substring(j, ej).trimStart('0')
                if (na.length != nb.length) return na.length - nb.length
                val c = na.compareTo(nb)
                if (c != 0) return c
                i = ei
                j = ej
            } else {
                if (ca != cb) return ca - cb
                i++
                j++
            }
        }
        return (a.length - i) - (b.length - j)
    }

    /** Liste nach Namen sortieren (Schlüssel werden nur einmal berechnet). */
    fun <T> sort(list: List<T>, name: (T) -> String): List<T> =
        list.map { key(name(it)) to it }.sortedWith { x, y -> compareKeys(x.first, y.first) }.map { it.second }
}
