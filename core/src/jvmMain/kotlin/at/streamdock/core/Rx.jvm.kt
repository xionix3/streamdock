package at.streamdock.core

import java.util.regex.Matcher
import java.util.regex.Pattern

actual class Rx actual constructor(pattern: String) {
    private val compiled: Pattern = Pattern.compile(pattern)
    private val local = object : ThreadLocal<Matcher>() {
        override fun initialValue(): Matcher = compiled.matcher("")
    }

    private fun m(s: String): Matcher = local.get()!!.reset(s)
    private fun groups(m: Matcher): List<String> = List(m.groupCount() + 1) { m.group(it) ?: "" }

    actual fun matchEntire(s: String): List<String>? = m(s).let { if (it.matches()) groups(it) else null }
    actual fun find(s: String): List<String>? = m(s).let { if (it.find()) groups(it) else null }
    actual fun containsMatchIn(s: String): Boolean = m(s).find()
    actual fun matches(s: String): Boolean = m(s).matches()
    actual fun forEachMatch(s: String, block: (List<String>) -> Unit) {
        val m = m(s)
        val found = ArrayList<List<String>>()
        while (m.find()) found += groups(m)
        found.forEach(block)   // erst danach: [block] darf dasselbe Rx wieder benutzen
    }
}
