package at.streamdock.app

import android.content.Context
import android.os.Build
import at.streamdock.app.net.HttpClient
import at.streamdock.app.net.OkHttpHttpClient
import at.streamdock.app.net.createHttpClient
import at.streamdock.app.net.okHttpBuilder
import okhttp3.OkHttpClient
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Android bis 7.0 (z. B. ältere Fire TV Sticks) kennt die Stammzertifikate von Let’s Encrypt noch nicht. Gesicherte Adressen – auch
 * die meisten eigenen Sync-Server – wären dort nicht erreichbar. Hier kommen sie zu den Zertifikaten des Geräts dazu; geprüft
 * wird weiterhin wie sonst auch. Neuere Fassungen brauchen das nicht und bleiben unberührt.
 */
object OldAndroidTls {
    private fun trust(ks: KeyStore?): X509TrustManager =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(ks) }
            .trustManagers.filterIsInstance<X509TrustManager>().first()

    /** null = nicht nötig (oder es klappt nicht: dann wie bisher). */
    private fun client(ctx: Context): OkHttpClient? {
        if (Build.VERSION.SDK_INT > Build.VERSION_CODES.N) return null
        return runCatching {
            val all = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
            trust(null).acceptedIssuers.forEachIndexed { i, c -> all.setCertificateEntry("geraet$i", c) }
            ctx.resources.openRawResource(R.raw.isrg_roots).use { CertificateFactory.getInstance("X.509").generateCertificates(it) }
                .forEachIndexed { i, c -> all.setCertificateEntry("isrg$i", c) }
            val tm = trust(all)
            val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }
            HttpsURLConnection.setDefaultSSLSocketFactory(ssl.socketFactory)            // der Player lädt darüber
            okHttpBuilder().sslSocketFactory(ssl.socketFactory, tm).build()
        }.getOrNull()
    }

    /** Verbindungen der App; [pictures] bekommt den Client auch für Senderlogos und Plakate. */
    fun http(ctx: Context, pictures: (OkHttpClient) -> Unit): HttpClient {
        val c = client(ctx) ?: return createHttpClient()
        pictures(c)
        return OkHttpHttpClient(c)
    }
}
