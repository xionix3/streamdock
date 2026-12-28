package at.streamdock.json

import at.streamdock.core.toDoubleFast

/** Zeichenquelle für [JsonReader] (-1 = Ende). */
fun interface CharInput {
    fun read(buf: CharArray, off: Int, len: Int): Int
}

enum class JsonToken { BEGIN_ARRAY, END_ARRAY, BEGIN_OBJECT, END_OBJECT, NAME, STRING, NUMBER, BOOLEAN, NULL, END_DOCUMENT }

/**
 * Streaming-Leser mit der API von android.util.JsonReader / Gson – für große Antworten
 * (100.000 Filme, Programm mehrerer Tage), ohne alles in den Speicher zu laden.
 * Großzügig wie Gson im „lenient“-Modus: einfache Anführungszeichen, Namen ohne Anführungszeichen, ';' statt ','.
 */
class JsonReader(private val input: CharInput) : AutoCloseable {

    private val buf = CharArray(16 * 1024)
    private var pos = 0
    private var limit = 0

    private var stack = IntArray(32)
    private var depth = 1

    private var peeked: JsonToken? = null
    private var peekedText: String? = null
    private var peekedBool = false

    init { stack[0] = EMPTY_DOCUMENT }

    fun peek(): JsonToken = peeked ?: doPeek().also { peeked = it }

    fun hasNext(): Boolean {
        val p = peek()
        return p != JsonToken.END_OBJECT && p != JsonToken.END_ARRAY && p != JsonToken.END_DOCUMENT
    }

    fun beginArray() { expect(JsonToken.BEGIN_ARRAY); push(EMPTY_ARRAY) }
    fun endArray() { expect(JsonToken.END_ARRAY); depth-- }
    fun beginObject() { expect(JsonToken.BEGIN_OBJECT); push(EMPTY_OBJECT) }
    fun endObject() { expect(JsonToken.END_OBJECT); depth-- }

    fun nextName(): String { expect(JsonToken.NAME); return peekedText!! }

    /** Text oder Zahl (als Text, wie Gson). */
    fun nextString(): String {
        val p = peek()
        if (p != JsonToken.STRING && p != JsonToken.NUMBER) throw JSONException("Text erwartet, aber $p")
        peeked = null
        return peekedText!!
    }

    fun nextBoolean(): Boolean { expect(JsonToken.BOOLEAN); return peekedBool }
    fun nextNull() { expect(JsonToken.NULL) }

    fun nextLong(): Long {
        val s = nextString().trim()
        return s.toLongOrNull() ?: s.toDoubleFast()?.takeIf { it == kotlin.math.floor(it) }?.toLong()
            ?: throw JSONException("Zahl erwartet: $s")
    }

    fun nextInt(): Int {
        val l = nextLong()
        if (l < Int.MIN_VALUE || l > Int.MAX_VALUE) throw JSONException("Zahl zu groß: $l")
        return l.toInt()
    }

    fun nextDouble(): Double {
        val s = nextString().trim()
        return s.toDoubleFast() ?: throw JSONException("Zahl erwartet: $s")
    }

    /** Überspringt den nächsten Wert samt Inhalt. */
    fun skipValue() {
        var count = 0
        do {
            when (peek()) {
                JsonToken.BEGIN_ARRAY -> { push(EMPTY_ARRAY); count++ }
                JsonToken.BEGIN_OBJECT -> { push(EMPTY_OBJECT); count++ }
                JsonToken.END_ARRAY, JsonToken.END_OBJECT -> { depth--; count-- }
                JsonToken.END_DOCUMENT -> return
                else -> {}
            }
            peeked = null
        } while (count > 0)
    }

    override fun close() {
        peeked = null
        depth = 1
        stack[0] = CLOSED
        (input as? AutoCloseable)?.close()
    }

    // ------------------------------------------------------------------ intern

    private fun expect(t: JsonToken) {
        val p = peek()
        if (p != t) throw JSONException("$t erwartet, aber $p")
        peeked = null
    }

    private fun push(scope: Int) {
        if (depth == stack.size) stack = stack.copyOf(depth * 2)
        stack[depth++] = scope
    }

    private fun doPeek(): JsonToken {
        val top = depth - 1
        when (stack[top]) {
            EMPTY_ARRAY -> {
                stack[top] = NONEMPTY_ARRAY
                val c = nextNonWhitespace()
                if (c == ']'.code) return JsonToken.END_ARRAY
                // Übertragung genau hier abgerissen: Ein Schritt zurück läse die Klammer wieder und wieder, bis der Speicher voll ist
                if (c == -1) throw syntax("Unerwartetes Ende")
                pos--
            }
            NONEMPTY_ARRAY -> {
                when (nextNonWhitespace()) {
                    ']'.code -> return JsonToken.END_ARRAY
                    ','.code, ';'.code -> {}
                    else -> throw syntax("',' oder ']' erwartet")
                }
            }
            EMPTY_OBJECT, NONEMPTY_OBJECT -> {
                val wasEmpty = stack[top] == EMPTY_OBJECT
                stack[top] = DANGLING_NAME
                if (!wasEmpty) {
                    when (nextNonWhitespace()) {
                        '}'.code -> return JsonToken.END_OBJECT
                        ','.code, ';'.code -> {}
                        else -> throw syntax("',' oder '}' erwartet")
                    }
                }
                return when (val c = nextNonWhitespace()) {
                    '"'.code, '\''.code -> { peekedText = readQuoted(c.toChar()); JsonToken.NAME }
                    '}'.code -> if (wasEmpty) JsonToken.END_OBJECT else throw syntax("Name erwartet")
                    -1 -> throw syntax("Unerwartetes Ende")
                    else -> { pos--; peekedText = readLiteral(); if (peekedText!!.isEmpty()) throw syntax("Name erwartet"); JsonToken.NAME }
                }
            }
            DANGLING_NAME -> {
                stack[top] = NONEMPTY_OBJECT
                when (nextNonWhitespace()) {
                    ':'.code -> {}
                    '='.code -> { if (fill(1) && buf[pos] == '>') pos++ }
                    else -> throw syntax("':' erwartet")
                }
            }
            EMPTY_DOCUMENT -> stack[top] = NONEMPTY_DOCUMENT
            NONEMPTY_DOCUMENT -> {
                if (nextNonWhitespace() == -1) return JsonToken.END_DOCUMENT
                pos--
            }
            CLOSED -> throw JSONException("JsonReader ist geschlossen")
        }
        return when (val c = nextNonWhitespace()) {
            '"'.code, '\''.code -> { peekedText = readQuoted(c.toChar()); JsonToken.STRING }
            '['.code -> JsonToken.BEGIN_ARRAY
            '{'.code -> JsonToken.BEGIN_OBJECT
            -1 -> throw syntax("Unerwartetes Ende")
            else -> {
                pos--
                val lit = readLiteral()
                when {
                    lit.isEmpty() -> throw syntax("Unerwartetes Zeichen '${c.toChar()}'")
                    lit == "true" || lit == "TRUE" -> { peekedBool = true; JsonToken.BOOLEAN }
                    lit == "false" || lit == "FALSE" -> { peekedBool = false; JsonToken.BOOLEAN }
                    lit == "null" || lit == "NULL" -> JsonToken.NULL
                    isNumber(lit) -> { peekedText = lit; JsonToken.NUMBER }
                    else -> { peekedText = lit; JsonToken.STRING }
                }
            }
        }
    }

    private fun isNumber(s: String): Boolean {
        val c = s[0]
        return (c == '-' || c in '0'..'9') && s.toDoubleFast() != null
    }

    private fun syntax(msg: String) = JSONException("JSON: $msg")

    /** Stellt sicher, dass mindestens [n] Zeichen ab [pos] im Puffer stehen (ein Zeichen davor bleibt erhalten). */
    private fun fill(n: Int): Boolean {
        if (limit - pos >= n) return true
        val from = if (pos > 0) pos - 1 else 0
        if (from > 0) {
            buf.copyInto(buf, 0, from, limit)
            limit -= from
            pos -= from
        }
        while (limit - pos < n) {
            val r = input.read(buf, limit, buf.size - limit)
            if (r <= 0) return limit - pos >= n
            limit += r
        }
        return true
    }

    private fun nextNonWhitespace(): Int {
        while (true) {
            if (pos >= limit && !fill(1)) return -1
            val c = buf[pos++]
            when (c) {
                ' ', '\n', '\r', '\t', '\uFEFF' -> continue
                '/' -> {
                    // Kommentare (lenient)
                    if (!fill(1)) return c.code
                    when (buf[pos]) {
                        '*' -> { pos++; skipUntil("*/") }
                        '/' -> { pos++; skipUntil("\n") }
                        else -> return c.code
                    }
                }
                '#' -> skipUntil("\n")
                else -> return c.code
            }
        }
    }

    private fun skipUntil(end: String) {
        while (fill(end.length)) {
            var match = true
            for (k in end.indices) if (buf[pos + k] != end[k]) { match = false; break }
            if (match) { pos += end.length; return }
            pos++
        }
        pos = limit
    }

    private fun readQuoted(quote: Char): String {
        var sb: StringBuilder? = null
        while (true) {
            var p = pos
            var start = p
            while (p < limit) {
                val c = buf[p++]
                if (c == quote) {
                    pos = p
                    return if (sb == null) buf.concatToString(start, p - 1) else sb.appendRange(buf, start, p - 1).toString()
                }
                if (c == '\\') {
                    if (sb == null) sb = StringBuilder(maxOf((p - start) * 2, 16))
                    sb.appendRange(buf, start, p - 1)
                    pos = p
                    sb.append(readEscape())
                    p = pos
                    start = p
                }
            }
            if (sb == null) sb = StringBuilder(maxOf((p - start) * 2, 16))
            sb.appendRange(buf, start, p)
            pos = p
            if (!fill(1)) throw syntax("Text nicht abgeschlossen")
        }
    }

    private fun readEscape(): Char {
        if (!fill(1)) throw syntax("Unvollständige Escape-Sequenz")
        return when (val e = buf[pos++]) {
            'u' -> {
                if (!fill(4)) throw syntax("Unvollständiges \\u")
                var r = 0
                for (k in 0 until 4) {
                    val d = buf[pos + k].digitToIntOrNull(16) ?: throw syntax("Ungültiges \\u")
                    r = (r shl 4) or d
                }
                pos += 4
                r.toChar()
            }
            't' -> '\t'
            'b' -> '\b'
            'n' -> '\n'
            'r' -> '\r'
            'f' -> '\u000C'
            else -> e
        }
    }

    /** Unquotierter Wert (Zahl, true/false/null oder lenienter Text/Name). */
    private fun readLiteral(): String {
        var sb: StringBuilder? = null
        while (true) {
            var p = pos
            while (p < limit) {
                when (buf[p]) {
                    '/', '\\', ';', '#', '=', '{', '}', '[', ']', ':', ',', ' ', '\t', '\u000C', '\r', '\n' -> {
                        val s = if (sb == null) buf.concatToString(pos, p) else sb.appendRange(buf, pos, p).toString()
                        pos = p
                        return s
                    }
                }
                p++
            }
            if (sb == null) sb = StringBuilder()
            sb.appendRange(buf, pos, p)
            pos = p
            if (!fill(1)) return sb.toString()
        }
    }

    private companion object {
        const val EMPTY_ARRAY = 1
        const val NONEMPTY_ARRAY = 2
        const val EMPTY_OBJECT = 3
        const val DANGLING_NAME = 4
        const val NONEMPTY_OBJECT = 5
        const val EMPTY_DOCUMENT = 6
        const val NONEMPTY_DOCUMENT = 7
        const val CLOSED = 8
    }
}

/** Zeichen aus einem String (für Tests und kleine Antworten). */
class StringCharInput(private val s: String) : CharInput {
    private var i = 0
    override fun read(buf: CharArray, off: Int, len: Int): Int {
        if (i >= s.length) return -1
        val n = minOf(len, s.length - i)
        for (k in 0 until n) buf[off + k] = s[i + k]
        i += n
        return n
    }
}
