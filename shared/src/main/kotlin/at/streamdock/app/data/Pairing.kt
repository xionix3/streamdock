package at.streamdock.app.data

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** QR-Code als Matrix (true = dunkel), mit Rand in Modulen. */
object Qr {
    fun matrix(text: String, border: Int = 2): Array<BooleanArray> {
        val hints = mapOf(
            EncodeHintType.MARGIN to 0,
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.CHARACTER_SET to "UTF-8",
        )
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
        val n = m.width
        return Array(n + 2 * border) { y ->
            BooleanArray(n + 2 * border) { x ->
                val xx = x - border
                val yy = y - border
                xx in 0 until n && yy in 0 until n && m.get(xx, yy)
            }
        }
    }
}

/**
 * „Mit Handy anmelden“: Das neue Gerät (Fernseher, Box, PC) öffnet im Heimnetz einen kleinen Empfänger und zeigt
 * dessen Adresse als QR-Code. Das angemeldete Handy scannt ihn (StreamDock-App → Einstellungen → Gerät hinzufügen),
 * holt beim Server eine Einladung und schickt Server-Adresse + Einladung hierher – nichts eintippen.
 * Ohne App öffnet die Handy-Kamera eine Seite, auf der man Server, Benutzername und Passwort am Handy eingibt.
 *
 * [onPayload] läuft im Empfangs-Thread (darf blockieren: dort wird angemeldet) und gibt null (ok) oder eine Fehlermeldung zurück.
 */
class PairReceiver(private val deviceName: String, private val onPayload: (Payload) -> String?) {

    sealed class Payload {
        abstract val server: String
        data class Invite(override val server: String, val code: String) : Payload()
        data class Credentials(override val server: String, val username: String, val password: String) : Payload()
    }

    val secret: String = randomKey(20)
    @Volatile var url: String? = null
        private set
    private var socket: ServerSocket? = null
    private val done = AtomicBoolean(false)
    private val wrong = AtomicInteger(0)

    /** Startet den Empfänger. -> Adresse für den QR-Code; Fehler, wenn das Gerät in keinem Heimnetz hängt. */
    fun start(): String {
        val ip = lanAddress() ?: throw IllegalStateException("Kein WLAN/Heimnetz gefunden – bitte Server-Adresse und Zugang eintippen")
        val s = ServerSocket()
        s.reuseAddress = true
        try { s.bind(InetSocketAddress(PORT)) } catch (_: Exception) { s.bind(InetSocketAddress(0)) }
        socket = s
        val u = "http://$ip:${s.localPort}/pair?k=$secret"
        url = u
        thread(name = "streamdock-pair", isDaemon = true) {
            while (!s.isClosed) {
                val c = try { s.accept() } catch (_: Exception) { break }
                thread(isDaemon = true) { runCatching { c.use { handle(it) } } }
            }
        }
        return u
    }

    fun stop() {
        runCatching { socket?.close() }
        socket = null
    }

    private fun handle(c: Socket) {
        c.soTimeout = 15_000
        val inp = BufferedInputStream(c.getInputStream())
        val line = readLine(inp) ?: return
        val parts = line.split(" ")
        if (parts.size < 2) return
        val method = parts[0]
        val target = parts[1]
        var length = 0
        while (true) {
            val h = readLine(inp) ?: return
            if (h.isEmpty()) break
            val i = h.indexOf(':')
            if (i > 0 && h.substring(0, i).trim().equals("content-length", true)) length = h.substring(i + 1).trim().toIntOrNull() ?: 0
        }
        val path = target.substringBefore('?')
        val query = parseQuery(target.substringAfter('?', ""))
        val out = c.getOutputStream()
        if (path != "/pair") return respond(out, 404, "text/plain", "Nicht gefunden")
        when (method) {
            "GET" -> {
                if (query["k"] != secret || done.get()) return respond(out, 403, "text/html", page(false))
                respond(out, 200, "text/html", page(true))
            }
            "POST" -> {
                if (length !in 1..16_384) return respond(out, 400, "application/json", err("Ungültige Anfrage"))
                val body = ByteArray(length)
                var read = 0
                while (read < length) {
                    val n = inp.read(body, read, length - read)
                    if (n < 0) break
                    read += n
                }
                val o = runCatching { JSONObject(String(body, 0, read, Charsets.UTF_8)) }.getOrNull()
                    ?: return respond(out, 400, "application/json", err("Ungültige Anfrage"))
                if (o.optString("k") != secret) {
                    if (wrong.incrementAndGet() > 20) stop()
                    return respond(out, 403, "application/json", err("QR-Code abgelaufen – am Gerät neu anzeigen lassen"))
                }
                if (done.get()) return respond(out, 409, "application/json", err("Dieses Gerät ist schon angemeldet"))
                val server = o.optString("server").trim()
                val payload = when {
                    server.isEmpty() -> null
                    o.optString("invite").isNotEmpty() -> Payload.Invite(server, o.optString("invite"))
                    o.optString("username").isNotEmpty() -> Payload.Credentials(server, o.optString("username").trim(), o.optString("password"))
                    else -> null
                } ?: return respond(out, 400, "application/json", err("Server-Adresse und Zugang fehlen"))
                val error = try { onPayload(payload) } catch (e: Exception) { e.message ?: "Anmeldung fehlgeschlagen" }
                if (error != null) return respond(out, 400, "application/json", err(error))
                done.set(true)
                respond(out, 200, "application/json", JSONObject().put("ok", true).put("device", deviceName).toString())
                thread(isDaemon = true) { Thread.sleep(500); stop() }
            }
            else -> respond(out, 405, "text/plain", "Nicht erlaubt")
        }
    }

    private fun err(text: String) = JSONObject().put("error", text).toString()

    private fun respond(out: OutputStream, code: Int, type: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val status = when (code) { 200 -> "OK"; 400 -> "Bad Request"; 403 -> "Forbidden"; 404 -> "Not Found"; 409 -> "Conflict"; else -> "Error" }
        val head = "HTTP/1.1 $code $status\r\nContent-Type: $type; charset=utf-8\r\nContent-Length: ${bytes.size}\r\n" +
            "Cache-Control: no-store\r\nConnection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.ISO_8859_1))
        out.write(bytes)
        out.flush()
    }

    private fun page(ok: Boolean): String = PAGE
        .replace("__DEVICE__", escape(deviceName))
        .replace("__STATE__", if (ok) "" else "expired")

    companion object {
        const val PORT = 8790

        /** Handy-Seite: Daten an das Gerät schicken, das den QR-Code zeigt (Antwort an [PairReceiver]). */
        fun send(http: OkHttpClient, url: String, body: JSONObject): String {
            val u = URI(url)
            val target = "${u.scheme}://${u.host}:${if (u.port > 0) u.port else PORT}/pair"
            val client = http.newBuilder().callTimeout(45, TimeUnit.SECONDS).readTimeout(45, TimeUnit.SECONDS).build()
            val req = Request.Builder().url(target).post(body.toString().toRequestBody("application/json".toMediaType())).build()
            client.newCall(req).execute().use { r ->
                val o = runCatching { JSONObject(r.body?.string().orEmpty()) }.getOrElse { JSONObject() }
                if (!r.isSuccessful) throw IllegalStateException(o.optString("error").ifEmpty { "Gerät antwortet nicht (HTTP ${r.code})" })
                return o.optString("device").ifEmpty { "Gerät" }
            }
        }

        /** Schlüssel aus einem gescannten QR-Code bzw. Link (`…/pair?k=…`), sonst null. */
        fun keyOf(url: String): String? = runCatching { parseQuery(URI(url.trim()).rawQuery ?: "")["k"] }.getOrNull()?.takeIf { it.isNotEmpty() }

        /** Kopplungs-Code aus einem gescannten QR-Code von /tv (`<Server>/pair?c=…`) bzw. eingetippt, sonst null. */
        fun codeOf(text: String): String? {
            val t = text.trim()
            val fromUrl = runCatching { parseQuery(URI(t).rawQuery ?: "")["c"] }.getOrNull()
            val raw = fromUrl ?: t.takeIf { !it.contains("/") }
            val code = raw?.uppercase()?.filter { it in "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" }
            return code?.takeIf { it.length in 6..8 }
        }

        private fun parseQuery(q: String): Map<String, String> = q.split('&').filter { it.contains('=') }.associate {
            URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }

        private fun readLine(inp: BufferedInputStream): String? {
            val sb = StringBuilder()
            while (true) {
                val b = inp.read()
                if (b < 0) return if (sb.isEmpty()) null else sb.toString()
                if (b == '\n'.code) return sb.toString().trimEnd('\r')
                sb.append(b.toChar())
                if (sb.length > 8192) return null
            }
        }

        private fun randomKey(n: Int): String {
            val abc = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"
            val r = SecureRandom()
            return (1..n).map { abc[r.nextInt(abc.length)] }.joinToString("")
        }

        private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

        /** IPv4 im Heimnetz (WLAN/LAN), virtuelle Adapter möglichst nicht. */
        fun lanAddress(): String? {
            val cands = runCatching { NetworkInterface.getNetworkInterfaces().toList() }.getOrDefault(emptyList())
                .filter { runCatching { it.isUp && !it.isLoopback && !it.isVirtual }.getOrDefault(false) }
                .flatMap { nif -> nif.inetAddresses.toList().filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }.map { nif to it } }
            val bad = Regex("(?i)(docker|veth|br-|vbox|vmnet|virtual|hyper|tun|tap|zt|wg|tailscale)")
            return (cands.firstOrNull { !bad.containsMatchIn(it.first.name + " " + it.first.displayName) } ?: cands.firstOrNull())
                ?.second?.hostAddress
        }

        private val PAGE = """<!doctype html>
<html lang="de"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>StreamDock – __DEVICE__ anmelden</title>
<style>
body{margin:0;font:16px/1.45 system-ui,sans-serif;background:#0e1013;color:#e8eaed}main{max-width:440px;margin:0 auto;padding:26px 18px}
h1{font-size:21px;margin:0 0 6px}p{color:#9aa0a6}.card{background:#171a1f;border:1px solid #2a2f37;border-radius:14px;padding:16px;margin-top:16px}
a.btn,button{display:block;width:100%;padding:14px;border-radius:10px;border:0;font:600 16px system-ui,sans-serif;text-align:center;text-decoration:none;background:#4fc3f7;color:#062433}
label{display:block;font-size:14px;color:#9aa0a6;margin:10px 0 4px}input{box-sizing:border-box;width:100%;padding:12px;border-radius:10px;border:1px solid #2a2f37;background:#0b0d10;color:#e8eaed;font-size:16px}
.ok{color:#81c784}.err{color:#ef9a9a}.hidden{display:none}#msg{margin-top:12px;min-height:22px}
</style></head><body><main>
<h1>„__DEVICE__“ bei StreamDock anmelden</h1>
<div id="expired" class="hidden"><p class="err">Dieser QR-Code ist abgelaufen. Am Gerät „Mit Handy anmelden“ nochmal öffnen.</p></div>
<div id="live">
<div id="app" class="hidden"><a class="btn" id="open">Mit der StreamDock-App übernehmen</a>
<p style="font-size:14px">Die App schickt die Anmeldung von diesem Handy – nichts eintippen.</p></div>
<div class="card"><b>Ohne App</b>
<label for="s">Server-Adresse</label><input id="s" inputmode="url" autocapitalize="none" spellcheck="false" placeholder="z. B. https://tv.example.at">
<label for="u">Benutzername</label><input id="u" autocomplete="username" autocapitalize="none" spellcheck="false">
<label for="p">Passwort</label><input id="p" type="password" autocomplete="current-password">
<div style="height:14px"></div><button id="go">Auf „__DEVICE__“ anmelden</button><div id="msg"></div></div></div>
</main><script>
(function(){var $=function(i){return document.getElementById(i)};
if("__STATE__"==="expired"){$("expired").classList.remove("hidden");$("live").classList.add("hidden");return}
var k=new URLSearchParams(location.search).get("k")||"";
try{$("s").value=localStorage.getItem("sd.server")||""}catch(e){}
if(/Android/i.test(navigator.userAgent)){$("open").href="intent://pair?u="+encodeURIComponent(location.href)+"#Intent;scheme=streamdock;package=at.streamdock.app;end";$("app").classList.remove("hidden")}
function say(t,ok){var m=$("msg");m.textContent=t;m.className=ok?"ok":"err"}
$("go").onclick=function(){var s=$("s").value.trim(),u=$("u").value.trim(),p=$("p").value;
if(!s||!u||!p){say("Bitte alle drei Felder ausfüllen.");return}
try{localStorage.setItem("sd.server",s)}catch(e){}
$("go").disabled=true;say("Melde an …",true);
fetch("/pair",{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify({k:k,server:s,username:u,password:p})})
.then(function(r){return r.json().then(function(j){return{ok:r.ok,j:j}})})
.then(function(x){$("go").disabled=false;if(x.ok){$("p").value="";say("✓ Angemeldet – am Gerät geht es gleich weiter.",true)}else say(x.j.error||"Anmeldung fehlgeschlagen")})
.catch(function(){$("go").disabled=false;say("Gerät nicht erreichbar")})}})();
</script></body></html>"""
    }
}
