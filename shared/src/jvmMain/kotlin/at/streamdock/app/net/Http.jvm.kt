package at.streamdock.app.net

import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

actual fun createHttpClient(): HttpClient = OkHttpHttpClient(
    OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
)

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
        val b = Request.Builder().url(url)
        headers.forEach { (k, v) -> b.header(k, v) }
        when {
            body != null -> b.method(method, body.toRequestBody(contentType.toMediaTypeOrNull()))
            method == "GET" || method == "HEAD" -> b.method(method, null)
            method == "DELETE" -> b.delete()
            else -> b.method(method, ByteArray(0).toRequestBody(null))
        }
        val resp = client(followRedirects, readTimeoutSeconds).newCall(b.build()).execute()
        val names = HashMap<String, String>()
        for (name in resp.headers.names()) resp.header(name)?.let { names[name.lowercase()] = it }
        val rb = resp.body
        return HttpResponse(resp.code, names, rb?.contentLength() ?: -1L, rb?.source() ?: Buffer()) { resp.close() }
    }
}
