package at.streamdock.core

import kotlin.math.max
import kotlin.math.min

object Similarity {

    /**
     * Ähnlichkeit zweier bereinigter Namen (0..1).
     * Harte Regel: Zahlen müssen exakt übereinstimmen – "Sky Sport 1" ist NIE "Sky Sport 2",
     * egal wie ähnlich die Buchstaben sind.
     */
    fun score(a: NormalizedName, b: NormalizedName): Double {
        if (a.key == b.key) return 1.0
        if (numbers(a.tokens) != numbers(b.tokens)) return 0.0
        val dice = tokenDice(a.tokens, b.tokens)
        val jw = jaroWinkler(a.key, b.key)
        return max(dice, jw * 0.97)
    }

    fun numbers(t: List<String>): List<String> = t.filter { it[0].isDigit() }.sorted()

    /** Wie [numbers] (t) == [numbers], legt aber im Normalfall (keine oder eine Zahl) nichts an. */
    fun sameNumbers(numbers: List<String>, t: List<String>): Boolean {
        var n = 0
        for (x in t) if (x[0].isDigit()) { if (++n > numbers.size || n == 1 && numbers.size == 1 && x != numbers[0]) return false }
        return n == numbers.size && (n < 2 || numbers(t) == numbers)
    }

    /** Token-Überlappung mit Toleranz für Tippfehler/Abkürzungen pro Token. */
    fun tokenDice(a: List<String>, b: List<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val used = BooleanArray(b.size)
        var hits = 0.0
        for (x in a) {
            var best = 0.0; var bi = -1
            for ((i, y) in b.withIndex()) {
                if (used[i]) continue
                val s = when {
                    x == y -> 1.0
                    x[0].isDigit() || y[0].isDigit() -> 0.0
                    min(x.length, y.length) >= 3 && (x.startsWith(y) || y.startsWith(x)) -> 0.85
                    min(x.length, y.length) >= 4 && levenshtein(x, y, 1) <= 1 -> 0.9
                    else -> 0.0
                }
                if (s > best) { best = s; bi = i }
            }
            if (bi >= 0) { used[bi] = true; hits += best }
        }
        return 2 * hits / (a.size + b.size)
    }

    fun jaroWinkler(s1: String, s2: String): Double {
        if (s1 == s2) return 1.0
        if (s1.isEmpty() || s2.isEmpty()) return 0.0
        val range = max(0, max(s1.length, s2.length) / 2 - 1)
        val m1 = BooleanArray(s1.length); val m2 = BooleanArray(s2.length)
        var matches = 0
        for (i in s1.indices) {
            val lo = max(0, i - range); val hi = min(i + range + 1, s2.length)
            for (j in lo until hi) {
                if (m2[j] || s1[i] != s2[j]) continue
                m1[i] = true; m2[j] = true; matches++; break
            }
        }
        if (matches == 0) return 0.0
        var t = 0; var k = 0
        for (i in s1.indices) {
            if (!m1[i]) continue
            while (!m2[k]) k++
            if (s1[i] != s2[k]) t++
            k++
        }
        val m = matches.toDouble()
        val jaro = (m / s1.length + m / s2.length + (m - t / 2.0) / m) / 3.0
        var prefix = 0
        while (prefix < min(4, min(s1.length, s2.length)) && s1[prefix] == s2[prefix]) prefix++
        return jaro + prefix * 0.1 * (1 - jaro)
    }

    /**
     * Editierdistanz inkl. vertauschter Nachbarbuchstaben ("sprot" -> "sport" = 1),
     * mit Abbruch, sobald [limit] sicher überschritten ist.
     */
    fun levenshtein(a: String, b: String, limit: Int): Int {
        if (kotlin.math.abs(a.length - b.length) > limit) return limit + 1
        var prev2 = IntArray(b.length + 1)
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            var rowMin = cur[0]
            for (j in 1..b.length) {
                val c = if (a[i - 1] == b[j - 1]) 0 else 1
                var v = min(min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + c)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) v = min(v, prev2[j - 2] + 1)
                cur[j] = v
                if (v < rowMin) rowMin = v
            }
            // Bei Vertauschungen kann die Zeile kurz über dem Limit liegen und wieder fallen -> +1 Puffer
            if (rowMin > limit + 1) return limit + 1
            val tmp = prev2; prev2 = prev; prev = cur; cur = tmp
        }
        return prev[b.length]
    }
}
