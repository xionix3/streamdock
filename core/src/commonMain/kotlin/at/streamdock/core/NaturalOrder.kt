package at.streamdock.core


/**
 * Alphabetische Sortierung, wie man sie erwartet: Groß/klein und Akzente egal, Zahlen nach Wert
 * ("ORF 2" vor "ORF 10"), Sonderzeichen am Anfang ("|AT|") ignoriert.
 */
object NaturalOrder {
    fun key(s: String): String =
        replaceNonAlnumRuns(stripMarks(nfd(s)).lowercase().replace("ß", "ss"), " ").trim()

    private fun isAsciiDigit(c: Char) = c in '0'..'9'

    fun compareKeys(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            // Nur 0–9 als Zahl: mit isDigit() zählten auch arabische/indische Ziffern (١٢٣) – deren Zeichencode liegt
            // aber nicht zwischen den Buchstaben wie bei 0–9, die Reihenfolge war dann nicht mehr eindeutig
            // („Comparison method violates its general contract!“ beim Sortieren großer Filmlisten).
            if (isAsciiDigit(ca) && isAsciiDigit(cb)) {
                var ei = i
                while (ei < a.length && isAsciiDigit(a[ei])) ei++
                var ej = j
                while (ej < b.length && isAsciiDigit(b[ej])) ej++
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
