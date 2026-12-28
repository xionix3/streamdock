package at.streamdock

import at.streamdock.app.net.HttpClient
import at.streamdock.app.net.OkHttpHttpClient
import at.streamdock.app.net.createHttpClient
import java.net.InetAddress
import java.net.ServerSocket
import java.security.cert.CertificateNotYetValidException
import java.util.concurrent.Executors
import javax.net.ssl.SSLHandshakeException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Ohne Netz oder mit gestörtem Server: Was am Bildschirm steht, muss man verstehen (vorher kam es englisch von Java). */
class HttpErrorsTest {
    private val http: HttpClient = createHttpClient()
    private val threads = Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
    private val servers = ArrayList<ServerSocket>()

    @AfterTest fun close() { servers.forEach { it.close() }; threads.shutdownNow() }

    /** Server, der [answer] schickt und auflegt; null = nimmt ab und schweigt. */
    private fun server(answer: String?): String {
        val s = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).also { servers += it }
        threads.execute {
            while (!s.isClosed) runCatching {
                val c = s.accept()
                threads.execute {
                    if (answer == null) runCatching { Thread.sleep(20_000) }
                    else c.use { it.getInputStream().read(ByteArray(4096)); it.getOutputStream().write(answer.toByteArray()); it.getOutputStream().flush() }
                }
            }
        }
        return "127.0.0.1:${s.localPort}"
    }

    private fun fault(url: String): String? = runCatching { http.execute("GET", url, readTimeoutSeconds = 1).use { it.text() } }.exceptionOrNull()?.message

    @Test fun `verstaendliche Meldungen`() {
        assertEquals("Server nicht gefunden – Adresse und Internetverbindung prüfen", fault("http://gibt-es-nicht.invalid/x"))
        assertEquals("Keine Antwort vom Server", fault("http://${server(null)}/x"))
        val closed = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).let { s -> s.close(); s.localPort }
        assertEquals("Keine Verbindung zum Server", fault("http://127.0.0.1:$closed/x"))
        assertEquals("Verbindung zum Server abgebrochen", fault("http://${server("")}/x"))
        assertEquals("Verbindung zum Server abgebrochen", fault("http://${server("HTTP/1.1 200 OK\r\nContent-Length: 1000\r\n\r\n[{\"a\":1},")}/x"))
        assertEquals("Verbindung zum Server abgebrochen", fault("http://${server("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n40\r\n[{\"a\"")}/x"))
        assertEquals("Verbindung zum Server abgebrochen", fault("http://${server("Quatsch\r\n\r\n")}/x"))
        assertEquals("Sichere Verbindung zum Server nicht möglich", fault("https://${server("HTTP/1.1 400 Bad Request\r\n\r\n")}/x"))
        assertEquals("Ungültige Adresse", fault("http://a b/x"))
        assertEquals("Ungültige Adresse", fault("ftp://server/x"))
        assertEquals(null, fault("http://${server("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n[]")}/x"))
    }

    @Test fun `falsche Uhr am Geraet`() {
        val e = SSLHandshakeException("Chain validation failed").apply { initCause(CertificateNotYetValidException("1970")) }
        assertEquals("Sichere Verbindung nicht möglich – stimmen Datum und Uhrzeit am Gerät?", OkHttpHttpClient.readable(e).message)
    }
}
