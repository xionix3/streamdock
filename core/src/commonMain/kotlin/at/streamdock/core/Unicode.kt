package at.streamdock.core

/** Unicode-Zerlegung NFKD (ᴴᴰ → HD, ¹ → 1, é → e + ´) – JVM: java.text.Normalizer, iOS: Foundation. */
expect fun nfkd(s: String): String

/** Unicode-Zerlegung NFD (é → e + ´). */
expect fun nfd(s: String): String

/**
 * Ohne Regex-Unicode-Klassen (\p{M}, \p{L} …), weil Kotlin/Native (iOS) sie nicht alle kennt.
 */
private val MARK_CATEGORIES = setOf(CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK, CharCategory.ENCLOSING_MARK)
private val NUMBER_CATEGORIES = setOf(CharCategory.DECIMAL_DIGIT_NUMBER, CharCategory.LETTER_NUMBER, CharCategory.OTHER_NUMBER)

/** Entfernt Kombinationszeichen (Akzente nach [nfd]/[nfkd]), wie Regex("\\p{M}+").replace(s, ""). */
fun stripMarks(s: String): String {
    if (s.none { it.category in MARK_CATEGORIES }) return s
    val sb = StringBuilder(s.length)
    for (c in s) if (c.category !in MARK_CATEGORIES) sb.append(c)
    return sb.toString()
}

/** Buchstabe oder Ziffer/Zahlzeichen (\p{L} bzw. \p{N}). */
fun isLetterOrNumber(c: Char): Boolean = c.isLetter() || c.category in NUMBER_CATEGORIES

/** Folgen aus anderen Zeichen durch [replacement] ersetzen, wie Regex("[^\\p{L}\\p{N}]+").replace(s, replacement). */
fun replaceNonAlnumRuns(s: String, replacement: String): String {
    val sb = StringBuilder(s.length)
    var inRun = false
    for (c in s) {
        if (isLetterOrNumber(c)) {
            sb.append(c)
            inRun = false
        } else if (!inRun) {
            sb.append(replacement)
            inRun = true
        }
    }
    return sb.toString()
}
