package at.streamdock.json

import at.streamdock.core.toDoubleFast

/**
 * Kleines JSON-Modell mit derselben API wie org.json (Android), damit der gemeinsame Code
 * auf Android, Desktop und iOS gleich läuft. Reihenfolge der Schlüssel bleibt erhalten.
 *
 * Wie bei Android gilt: put(name, null) entfernt den Schlüssel, optString() liefert "" für fehlende Werte,
 * Zahlen und Wahrheitswerte werden bei opt…/get… aus Text umgewandelt.
 */
class JSONException(message: String) : RuntimeException(message)

class JSONObject() {
    internal val map = LinkedHashMap<String, Any>()

    constructor(json: String) : this() {
        val v = JsonParser(json).parseDocument()
        if (v !is JSONObject) throw JSONException("Kein JSON-Objekt")
        map.putAll(v.map)
    }

    constructor(values: Map<String, *>) : this() {
        for ((k, v) in values) if (v != null) map[k] = wrap(v)
    }

    fun put(name: String, value: Any?): JSONObject {
        if (value == null) map.remove(name) else map[name] = checked(value)
        return this
    }

    fun opt(name: String): Any? = map[name]
    fun has(name: String): Boolean = map.containsKey(name)
    fun isNull(name: String): Boolean = map[name].let { it == null || it === NULL }
    fun remove(name: String): Any? = map.remove(name)
    fun length(): Int = map.size
    fun keys(): Iterator<String> = map.keys.toList().iterator()

    fun optString(name: String, fallback: String = ""): String = toStr(map[name]) ?: fallback
    fun getString(name: String): String = toStr(map[name]) ?: throw missing(name, "Text")

    fun optBoolean(name: String, fallback: Boolean = false): Boolean = toBool(map[name]) ?: fallback
    fun getBoolean(name: String): Boolean = toBool(map[name]) ?: throw missing(name, "Wahrheitswert")

    fun optInt(name: String, fallback: Int = 0): Int = toInt(map[name]) ?: fallback
    fun getInt(name: String): Int = toInt(map[name]) ?: throw missing(name, "Zahl")

    fun optLong(name: String, fallback: Long = 0L): Long = toLong(map[name]) ?: fallback
    fun getLong(name: String): Long = toLong(map[name]) ?: throw missing(name, "Zahl")

    fun optDouble(name: String, fallback: Double = Double.NaN): Double = toDouble(map[name]) ?: fallback
    fun getDouble(name: String): Double = toDouble(map[name]) ?: throw missing(name, "Zahl")

    fun optJSONObject(name: String): JSONObject? = map[name] as? JSONObject
    fun getJSONObject(name: String): JSONObject = optJSONObject(name) ?: throw missing(name, "Objekt")

    fun optJSONArray(name: String): JSONArray? = map[name] as? JSONArray
    fun getJSONArray(name: String): JSONArray = optJSONArray(name) ?: throw missing(name, "Liste")

    override fun toString(): String = StringBuilder().also { JsonWriter.write(this, it) }.toString()

    private fun missing(name: String, what: String) = JSONException("$name: kein $what")

    companion object {
        /** Ausdrücklicher JSON-Wert null (wie org.json.JSONObject.NULL). */
        val NULL: Any = JsonNull
    }
}

class JSONArray() {
    internal val list = ArrayList<Any>()

    constructor(json: String) : this() {
        val v = JsonParser(json).parseDocument()
        if (v !is JSONArray) throw JSONException("Keine JSON-Liste")
        list.addAll(v.list)
    }

    constructor(values: Collection<*>) : this() {
        for (v in values) list.add(if (v == null) JsonNull else wrap(v))
    }

    fun length(): Int = list.size
    fun put(value: Any?): JSONArray { list.add(if (value == null) JsonNull else checked(value)); return this }
    fun opt(index: Int): Any? = list.getOrNull(index)
    fun isNull(index: Int): Boolean = list.getOrNull(index).let { it == null || it === JsonNull }

    fun optString(index: Int, fallback: String = ""): String = toStr(opt(index)) ?: fallback
    fun getString(index: Int): String = toStr(opt(index)) ?: throw JSONException("[$index]: kein Text")
    fun optBoolean(index: Int, fallback: Boolean = false): Boolean = toBool(opt(index)) ?: fallback
    fun optInt(index: Int, fallback: Int = 0): Int = toInt(opt(index)) ?: fallback
    fun getInt(index: Int): Int = toInt(opt(index)) ?: throw JSONException("[$index]: keine Zahl")
    fun optLong(index: Int, fallback: Long = 0L): Long = toLong(opt(index)) ?: fallback
    fun getLong(index: Int): Long = toLong(opt(index)) ?: throw JSONException("[$index]: keine Zahl")
    fun optJSONObject(index: Int): JSONObject? = opt(index) as? JSONObject
    fun getJSONObject(index: Int): JSONObject = optJSONObject(index) ?: throw JSONException("[$index]: kein Objekt")
    fun optJSONArray(index: Int): JSONArray? = opt(index) as? JSONArray
    fun getJSONArray(index: Int): JSONArray = optJSONArray(index) ?: throw JSONException("[$index]: keine Liste")

    override fun toString(): String = StringBuilder().also { JsonWriter.write(this, it) }.toString()
}

internal object JsonNull {
    override fun toString() = "null"
}

/** Erlaubte Werte: Text, Zahl, Wahrheitswert, Objekt, Liste, NULL. */
private fun checked(v: Any): Any = when (v) {
    is String, is Boolean, is Int, is Long, is JSONObject, is JSONArray, JsonNull -> v
    is Double -> { if (v.isNaN() || v.isInfinite()) throw JSONException("Ungültige Zahl: $v"); v }
    is Float -> checked(v.toDouble())
    is Short -> v.toInt()
    is Byte -> v.toInt()
    is Char -> v.toString()
    is Enum<*> -> v.name
    else -> throw JSONException("Nicht als JSON darstellbar: ${v::class.simpleName}")
}

/** Wie JSONObject.wrap: Listen und Maps werden zu JSON-Listen bzw. -Objekten. */
private fun wrap(v: Any): Any = when (v) {
    is JSONObject, is JSONArray, JsonNull -> v
    is Collection<*> -> JSONArray(v)
    is Array<*> -> JSONArray(v.toList())
    is Map<*, *> -> JSONObject(v.entries.associate { it.key.toString() to it.value })
    else -> checked(v)
}

private fun toStr(v: Any?): String? = when (v) {
    null -> null
    is String -> v
    else -> v.toString()
}

private fun toBool(v: Any?): Boolean? = when (v) {
    is Boolean -> v
    is String -> when {
        v.equals("true", ignoreCase = true) -> true
        v.equals("false", ignoreCase = true) -> false
        else -> null
    }
    else -> null
}

private fun toDouble(v: Any?): Double? = when (v) {
    is Double -> v
    is Int -> v.toDouble()
    is Long -> v.toDouble()
    is String -> v.trim().toDoubleFast()
    else -> null
}

private fun toInt(v: Any?): Int? = when (v) {
    is Int -> v
    is Long -> v.toInt()
    is Double -> v.toInt()
    is String -> v.trim().let { s -> s.toIntOrNull() ?: s.toDoubleFast()?.toInt() }
    else -> null
}

private fun toLong(v: Any?): Long? = when (v) {
    is Long -> v
    is Int -> v.toLong()
    is Double -> v.toLong()
    is String -> v.trim().let { s -> s.toLongOrNull() ?: s.toDoubleFast()?.toLong() }
    else -> null
}

internal object JsonWriter {
    fun write(v: Any, out: StringBuilder) {
        when (v) {
            is JSONObject -> {
                out.append('{')
                var first = true
                for ((k, value) in v.map) {
                    if (!first) out.append(',')
                    first = false
                    string(k, out)
                    out.append(':')
                    write(value, out)
                }
                out.append('}')
            }
            is JSONArray -> {
                out.append('[')
                v.list.forEachIndexed { i, value -> if (i > 0) out.append(','); write(value, out) }
                out.append(']')
            }
            is String -> string(v, out)
            is Double -> out.append(number(v))
            else -> out.append(v.toString())
        }
    }

    /** 3.0 -> "3" (wie org.json), sonst normale Darstellung. */
    private fun number(d: Double): String =
        if (d == kotlin.math.floor(d) && kotlin.math.abs(d) < 9.0E15) d.toLong().toString() else d.toString()

    fun string(s: String, out: StringBuilder) {
        out.append('"')
        for (c in s) {
            when (c) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                '\u2028', '\u2029' -> out.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> if (c.code < 0x20) out.append("\\u").append(c.code.toString(16).padStart(4, '0')) else out.append(c)
            }
        }
        out.append('"')
    }
}

/** Liest ein ganzes JSON-Dokument in [JSONObject]/[JSONArray]. */
internal class JsonParser(private val s: String) {
    private var i = 0

    fun parseDocument(): Any {
        val v = value()
        ws()
        if (i < s.length) throw error("Zusätzliche Zeichen")
        return v
    }

    private fun error(msg: String) = JSONException("$msg an Stelle $i")

    private fun ws() {
        while (i < s.length) {
            val c = s[i]
            if (c == ' ' || c == '\n' || c == '\r' || c == '\t' || c == '\uFEFF') i++ else break
        }
    }

    private fun value(): Any {
        ws()
        if (i >= s.length) throw error("Unerwartetes Ende")
        return when (val c = s[i]) {
            '{' -> obj()
            '[' -> arr()
            '"' -> str()
            else -> {
                val start = i
                while (i < s.length && s[i] !in ",:]}[{ \n\r\t") i++
                val lit = s.substring(start, i)
                when (lit) {
                    "true" -> true
                    "false" -> false
                    "null" -> JsonNull
                    "" -> throw error("Unerwartetes Zeichen '$c'")
                    else -> number(lit) ?: throw error("Ungültiger Wert '$lit'")
                }
            }
        }
    }

    private fun number(lit: String): Any? {
        if (lit.none { it == '.' || it == 'e' || it == 'E' }) {
            lit.toLongOrNull()?.let { l -> return if (l in Int.MIN_VALUE..Int.MAX_VALUE) l.toInt() else l }
        }
        return lit.toDoubleFast()
    }

    private fun obj(): JSONObject {
        val o = JSONObject()
        i++ // {
        ws()
        if (i < s.length && s[i] == '}') { i++; return o }
        while (true) {
            ws()
            if (i >= s.length || s[i] != '"') throw error("Schlüssel erwartet")
            val k = str()
            ws()
            if (i >= s.length || s[i] != ':') throw error("':' erwartet")
            i++
            o.map[k] = value()
            ws()
            if (i >= s.length) throw error("Unerwartetes Ende")
            when (s[i++]) {
                ',' -> continue
                '}' -> return o
                else -> throw error("',' oder '}' erwartet")
            }
        }
    }

    private fun arr(): JSONArray {
        val a = JSONArray()
        i++ // [
        ws()
        if (i < s.length && s[i] == ']') { i++; return a }
        while (true) {
            a.list.add(value())
            ws()
            if (i >= s.length) throw error("Unerwartetes Ende")
            when (s[i++]) {
                ',' -> continue
                ']' -> return a
                else -> throw error("',' oder ']' erwartet")
            }
        }
    }

    private fun str(): String {
        i++ // "
        val start = i
        // schneller Weg ohne Escapes
        while (i < s.length) {
            val c = s[i]
            if (c == '"') return s.substring(start, i++)
            if (c == '\\') break
            i++
        }
        val b = StringBuilder(i - start + 16).appendRange(s, start, i)
        while (i < s.length) {
            val c = s[i++]
            when (c) {
                '"' -> return b.toString()
                '\\' -> {
                    if (i >= s.length) throw error("Unerwartetes Ende")
                    when (val e = s[i++]) {
                        'n' -> b.append('\n'); 't' -> b.append('\t'); 'r' -> b.append('\r')
                        'b' -> b.append('\b'); 'f' -> b.append('\u000C')
                        'u' -> {
                            if (i + 4 > s.length) throw error("Unvollständiges \\u")
                            val code = s.substring(i, i + 4).toIntOrNull(16) ?: throw error("Ungültiges \\u")
                            b.append(code.toChar()); i += 4
                        }
                        else -> b.append(e)
                    }
                }
                else -> b.append(c)
            }
        }
        throw error("Text nicht abgeschlossen")
    }
}
