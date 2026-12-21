package at.streamdock.core

/**
 * Wie [String.toDoubleOrNull], aber ohne Regex für übliche Zahlen.
 *
 * Kotlin/JVM prüft in toDoubleOrNull jeden Text mit einem Regex – auf Android legt das je Aufruf nativen
 * ICU-Speicher an (siehe [Rx]). Der JSON-Leser ruft das für jede Zahl der Senderliste auf (Millionen Mal).
 */
fun String.toDoubleFast(): Double? {
    val s = this
    val n = s.length
    var i = 0
    if (i < n && (s[i] == '+' || s[i] == '-')) i++
    var digits = 0
    while (i < n && s[i] in '0'..'9') { i++; digits++ }
    if (i < n && s[i] == '.') {
        i++
        while (i < n && s[i] in '0'..'9') { i++; digits++ }
    }
    if (digits > 0 && i < n && (s[i] == 'e' || s[i] == 'E')) {
        var j = i + 1
        if (j < n && (s[j] == '+' || s[j] == '-')) j++
        val start = j
        while (j < n && s[j] in '0'..'9') j++
        if (j > start) i = j
    }
    if (digits > 0 && i == n) return s.toDouble()
    // Seltene Formen (Leerzeichen am Rand, NaN, Infinity, 0x…, 1.5f) wie bisher; ohne Ziffer ist es nie eine Zahl
    return if (s.any { it in '0'..'9' } || "NaN" in s || "Infinity" in s) s.toDoubleOrNull() else null
}
