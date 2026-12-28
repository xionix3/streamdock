package at.streamdock.app.net

import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.internal.http2.StreamResetException
import okio.Buffer
import okio.ForwardingSource
import okio.IOException
import okio.buffer
import java.io.EOFException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateNotYetValidException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

fun okHttpBuilder(): OkHttpClient.Builder = OkHttpClient.Builder()
    .connectTimeout(20, TimeUnit.SECONDS)
    .readTimeout(120, TimeUnit.SECONDS)
    .followRedirects(true)
    .followSslRedirects(true)

actual fun createHttpClient(): HttpClient = OkHttpHttpClient(okHttpBuilder().build())

/** HTTP über OkHttp (Android, Desktop). [okhttp] lässt sich auch für Bilder o. Ä. mitbenutzen. */
class OkHttpHttpClient(val okhttp: OkHttpClient) : HttpClient {

    private val variants = ConcurrentHashMap<Pair<Boolean, Int>, OkHttpClient>()

    private fun client(follow: Boolean, readTimeout: Int): OkHttpClient =
        if (follow && readTimeout == okhttp.readTimeoutMillis / 1000) okhttp
        else variants.getOrPut(follow to readTimeout) {
            okhttp.newBuilder().followRedirects(follow).followSslRedirects(follow)
                .readTimeout(readTimeout.toLong(), TimeUnit.SECONDS).build()
        }

    override fun execute(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?,
        contentType: String,
        followRedirects: Boolean,
        readTimeoutSeconds: Int,
    ): HttpResponse {
        val b = try { Request.Builder().url(url) } catch (e: IllegalArgumentException) { throw IOException("Ungültige Adresse") }
        headers.forEach { (k, v) -> b.header(k, v) }
        when {
            body != null -> b.method(method, body.toRequestBody(contentType.toMediaTypeOrNull()))
            method == "GET" || method == "HEAD" -> b.method(method, null)
            method == "DELETE" -> b.delete()
            else -> b.method(method, ByteArray(0).toRequestBody(null))
        }
        val resp = try { client(followRedirects, readTimeoutSeconds).newCall(b.build()).execute() } catch (e: IOException) { throw readable(e) }
        val names = HashMap<String, String>()
        for (name in resp.headers.names()) resp.header(name)?.let { names[name.lowercase()] = it }
        val rb = resp.body
        val source = rb?.source()?.let { raw ->
            object : ForwardingSource(raw) {
                override fun read(sink: Buffer, byteCount: Long): Long =
                    try { super.read(sink, byteCount) } catch (e: IOException) { throw readable(e) }
            }.buffer()
        }
        return HttpResponse(resp.code, names, rb?.contentLength() ?: -1L, source ?: Buffer()) { resp.close() }
    }

    companion object {
        /** „Unable to resolve host …“, „timeout“, „unexpected end of stream“ – das sagt am Fernseher niemandem etwas. */
        fun readable(e: IOException): IOException {
            val causes = generateSequence<Throwable>(e) { it.cause }.take(10).toList()
            val text = when {
                causes.any { it is UnknownHostException } -> "Server nicht gefunden – Adresse und Internetverbindung prüfen"
                causes.any { it is SocketTimeoutException } -> "Keine Antwort vom Server"
                // Nach dem Ausstecken steht bei manchen TV-Sticks die Uhr auf 1970 – dann gilt noch kein Zertifikat
                causes.any { it is CertificateNotYetValidException || it is CertificateExpiredException } ->
                    "Sichere Verbindung nicht möglich – stimmen Datum und Uhrzeit am Gerät?"
                causes.any { it is SSLException } -> "Sichere Verbindung zum Server nicht möglich"
                causes.any { it is ConnectException || it is NoRouteToHostException } -> "Keine Verbindung zum Server"
                causes.any { it is SocketException || it is EOFException || it is ProtocolException || it is StreamResetException } ->
                    "Verbindung zum Server abgebrochen"
                else -> return e
            }
            return NetworkException(text, e)
        }
    }
}
