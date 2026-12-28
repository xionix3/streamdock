package at.streamdock.app.net

import okio.Buffer
import okio.BufferedSource
import okio.IOException

/** Antwort eines HTTP-Aufrufs; [body] wird gestreamt gelesen. Nach Gebrauch schließen. */
class HttpResponse(
    val code: Int,
    private val headers: Map<String, String>,
    /** Länge laut Server, -1 = unbekannt. */
    val contentLength: Long,
    val body: BufferedSource,
    private val onClose: () -> Unit = {},
) : AutoCloseable {
    val isSuccessful: Boolean get() = code in 200..299

    fun header(name: String): String? = headers[name.lowercase()]

    fun text(): String = body.readUtf8()

    override fun close() {
        runCatching { body.close() }
        onClose()
    }
}

/** Keine Verbindung zustande gekommen oder mittendrin abgerissen – nicht: Der Server lehnt ab oder schickt Unsinn. */
class NetworkException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Blockierender HTTP-Client (JVM: OkHttp, iOS: NSURLSession) – nur aus [at.streamdock.app.sys.ioDispatcher] aufrufen. */
interface HttpClient {
    fun execute(
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        /** Wird als UTF-8 gesendet. */
        body: String? = null,
        contentType: String = "application/json; charset=utf-8",
        followRedirects: Boolean = true,
        readTimeoutSeconds: Int = 120,
    ): HttpResponse
}

expect fun createHttpClient(): HttpClient

/** Teile einer http(s)-Adresse. [port] = -1, wenn nicht angegeben. */
class ParsedUrl(val scheme: String, val host: String, val port: Int, val path: String, val query: String?) {
    val defaultPort: Int get() = if (scheme == "https") 443 else 80
    val effectivePort: Int get() = if (port > 0) port else defaultPort

    fun queryParameter(name: String): String? = Url.parseQuery(query.orEmpty())[name]
}

object Url {
    private const val HEX = "0123456789ABCDEF"

    /** Prozent-Kodierung (alles außer A–Z a–z 0–9 - . _ ~) für Abfrage-Parameter. */
    fun encode(s: String): String {
        val sb = StringBuilder(s.length + 8)
        for (b in s.encodeToByteArray()) {
            val c = b.toInt() and 0xFF
            if (c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code || c in '0'.code..'9'.code ||
                c == '-'.code || c == '.'.code || c == '_'.code || c == '~'.code
            ) {
                sb.append(c.toChar())
            } else {
                sb.append('%').append(HEX[c shr 4]).append(HEX[c and 15])
            }
        }
        return sb.toString()
    }

    /** %XX und (in Abfragen) '+' zurückwandeln. */
    fun decode(s: String, plusIsSpace: Boolean = true): String {
        if ('%' !in s && (!plusIsSpace || '+' !in s)) return s
        val out = Buffer()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '%' && i + 2 < s.length -> {
                    val v = s.substring(i + 1, i + 3).toIntOrNull(16)
                    if (v != null) { out.writeByte(v); i += 3 } else { out.writeUtf8CodePoint(c.code); i++ }
                }
                c == '+' && plusIsSpace -> { out.writeByte(' '.code); i++ }
                else -> {
                    val cp = s.codePointAt(i)
                    out.writeUtf8CodePoint(cp)
                    i += if (cp >= 0x10000) 2 else 1
                }
            }
        }
        return out.readUtf8()
    }

    private fun String.codePointAt(i: Int): Int {
        val c = this[i]
        if (c.isHighSurrogate() && i + 1 < length && this[i + 1].isLowSurrogate()) {
            return 0x10000 + ((c.code - 0xD800) shl 10) + (this[i + 1].code - 0xDC00)
        }
        return c.code
    }

    /** Adresse mit angehängten Abfrage-Parametern. */
    fun withQuery(base: String, params: List<Pair<String, String>>): String {
        if (params.isEmpty()) return base
        val q = params.joinToString("&") { encode(it.first) + "=" + encode(it.second) }
        return base + (if ('?' in base) "&" else "?") + q
    }

    fun parseQuery(q: String): Map<String, String> = q.split('&').filter { it.contains('=') }.associate {
        decode(it.substringBefore('=')) to decode(it.substringAfter('='))
    }

    /** Nur http(s); null bei ungültiger Adresse. */
    fun parse(raw: String): ParsedUrl? {
        val s = raw.trim()
        val i = s.indexOf("://")
        if (i <= 0) return null
        val scheme = s.substring(0, i).lowercase()
        if (scheme != "http" && scheme != "https") return null
        var rest = s.substring(i + 3).substringBefore('#')
        if (rest.any { it == ' ' || it == '\n' || it == '\t' }) return null
        val authEnd = rest.indexOfFirst { it == '/' || it == '?' }.let { if (it < 0) rest.length else it }
        val authority = rest.substring(0, authEnd).substringAfterLast('@')
        rest = rest.substring(authEnd)
        val host: String
        val portText: String?
        if (authority.startsWith("[")) {
            val close = authority.indexOf(']')
            if (close < 0) return null
            host = authority.substring(1, close)
            portText = authority.substring(close + 1).takeIf { it.startsWith(":") }?.substring(1)
        } else {
            val c = authority.lastIndexOf(':')
            host = if (c >= 0) authority.substring(0, c) else authority
            portText = if (c >= 0) authority.substring(c + 1) else null
        }
        if (host.isEmpty()) return null
        val port = when {
            portText.isNullOrEmpty() -> -1
            else -> portText.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        }
        val path = rest.substringBefore('?').ifEmpty { "/" }
        val query = if ('?' in rest) rest.substringAfter('?') else null
        return ParsedUrl(scheme, host.lowercase(), port, path, query)
    }
}
