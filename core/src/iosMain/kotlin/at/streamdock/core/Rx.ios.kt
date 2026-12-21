package at.streamdock.core

actual class Rx actual constructor(pattern: String) {
    private val r = Regex(pattern)
    actual fun matchEntire(s: String): List<String>? = r.matchEntire(s)?.groupValues
    actual fun find(s: String): List<String>? = r.find(s)?.groupValues
    actual fun containsMatchIn(s: String): Boolean = r.containsMatchIn(s)
    actual fun matches(s: String): Boolean = r.matches(s)
    actual fun forEachMatch(s: String, block: (List<String>) -> Unit) {
        r.findAll(s).map { it.groupValues }.toList().forEach(block)
    }
}
