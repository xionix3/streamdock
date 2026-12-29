package at.streamdock.desktop

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Platform as JnaPlatform
import com.sun.jna.Pointer
import at.streamdock.json.JSONArray
import java.awt.Canvas
import java.awt.Color
import java.awt.DisplayMode
import java.awt.GraphicsEnvironment
import java.io.File
import javax.swing.SwingUtilities

/**
 * Wiedergabe über libmpv – dieselbe Engine, die Flutter-Apps wie Fladder über media_kit nutzen.
 * Hardware-Decoding, alle gängigen Formate, eingebettet ins App-Fenster (Option "wid").
 */
@Suppress("FunctionName")
interface LibMpv : Library {
    fun mpv_client_api_version(): Long
    fun mpv_create(): Pointer?
    fun mpv_initialize(ctx: Pointer): Int
    fun mpv_terminate_destroy(ctx: Pointer)
    fun mpv_set_option_string(ctx: Pointer, name: String, data: String): Int
    fun mpv_set_property_string(ctx: Pointer, name: String, data: String): Int
    fun mpv_get_property_string(ctx: Pointer, name: String): Pointer?
    fun mpv_free(data: Pointer)
    fun mpv_command_async(ctx: Pointer, userdata: Long, args: Array<String>): Int
    fun mpv_observe_property(ctx: Pointer, userdata: Long, name: String, format: Int): Int
    fun mpv_request_log_messages(ctx: Pointer, level: String): Int
    fun mpv_wait_event(ctx: Pointer, timeout: Double): Pointer
    fun mpv_wakeup(ctx: Pointer)
    fun mpv_error_string(error: Int): String

    // Render-API (macOS: kein Einbetten per "wid" möglich -> Bild in den Speicher, Compose zeichnet es)
    fun mpv_render_context_create(res: com.sun.jna.ptr.PointerByReference, mpv: Pointer, params: Pointer): Int
    fun mpv_render_context_set_update_callback(ctx: Pointer, callback: RenderUpdate?, data: Pointer?)
    fun mpv_render_context_update(ctx: Pointer): Long
    fun mpv_render_context_render(ctx: Pointer, params: Pointer): Int
    fun mpv_render_context_free(ctx: Pointer)
}

/** mpv meldet: neues Bild bereit (aus einem mpv-Thread; dort keine mpv-Funktionen aufrufen). */
fun interface RenderUpdate : Callback {
    fun invoke(data: Pointer?)
}

private interface CLib : Library {
    fun setlocale(category: Int, locale: String?): String?
}

object MpvLib {
    @Volatile var error: String? = null
        private set

    val lib: LibMpv? by lazy { load() }

    /** "libmpv 2.3" o. ä. für die Einstellungen. */
    val versionText: String
        get() = lib?.let { l ->
            val v = runCatching { l.mpv_client_api_version() }.getOrDefault(0L)
            "libmpv (Client-API ${v shr 16}.${v and 0xffff})"
        } ?: "nicht gefunden"

    private fun load(): LibMpv? {
        // Mitgelieferte Bibliothek (Windows: libmpv-2.dll im Programmordner) zuerst suchen
        val dirs = listOfNotNull(
            System.getProperty("compose.application.resources.dir"),
            File(System.getProperty("user.dir"), "resources").path,
        ).filter { File(it).isDirectory }
        if (dirs.isNotEmpty()) {
            val old = System.getProperty("jna.library.path").orEmpty()
            System.setProperty("jna.library.path", (dirs + old).filter { it.isNotBlank() }.joinToString(File.pathSeparator))
        }
        // libmpv verweigert den Start (mpv_create = NULL), wenn Zahlen nicht im C-Format formatiert werden
        // (Java setzt die System-Locale). LC_NUMERIC: Linux 1, macOS 4.
        if (JnaPlatform.isLinux()) runCatching { Native.load("c", CLib::class.java).setlocale(1, "C") }
        if (JnaPlatform.isMac()) runCatching { Native.load("c", CLib::class.java).setlocale(4, "C") }
        val names = when {
            JnaPlatform.isWindows() -> listOf("libmpv-2", "mpv-2", "libmpv-1", "mpv-1", "mpv")
            JnaPlatform.isMac() -> listOf("mpv", "mpv.2", "libmpv.2.dylib")
            else -> listOf("mpv", "libmpv.so.2", "libmpv.so.1")
        }
        var last: Throwable? = null
        var first: Throwable? = null
        for (n in names) {
            try {
                return Native.load(n, LibMpv::class.java)
            } catch (e: Throwable) {
                if (first == null) first = e
                last = e
            }
        }
        if (JnaPlatform.isMac()) last = first
        error = if (JnaPlatform.isWindows()) "libmpv-2.dll fehlt im Programmordner (${last?.message})"
        else if (JnaPlatform.isMac()) "libmpv fehlt im Programm (${last?.message})"
        else "libmpv ist nicht installiert – bitte nachinstallieren: sudo apt install libmpv2  (Fedora: sudo dnf install mpv-libs)"
        return null
    }
}

/** Ereignisse aus mpv – werden im Swing-Thread zugestellt. */
interface MpvListener {
    fun onFileLoaded() {}
    /** reason: 0 = Ende, 2 = gestoppt (neue Datei), 3 = beendet, 4 = Fehler */
    fun onEndFile(reason: Int, error: Int) {}
    fun onMessage(args: List<String>) {}
    fun onFullscreen(on: Boolean) {}
    fun onPause(paused: Boolean) {}
    fun onVolume(volume: Double) {}
    fun onMute(muted: Boolean) {}
    fun onTracksChanged() {}
    /** mpv hat sich von selbst beendet. */
    fun onQuit() {}
}

class MpvPlayer private constructor(private val lib: LibMpv, private val h: Pointer, private val listener: MpvListener) {

    /** Nur ohne Fenster-Einbettung (macOS): Bilder kommen über [frames]. */
    var frames: MpvSwRenderer? = null
        private set

    @Volatile private var alive = true
    @Volatile private var closing = false
    private val thread = Thread({ loop() }, "mpv-events").apply { isDaemon = true }

    @Volatile private var seekingSince = 0L
    @Volatile private var soughtAt = 0L
    /** So lange (ms) sucht mpv schon die Stelle, zu der gespult wurde, 0 = gar nicht. */
    val seekingFor: Long get() = seekingSince.let { if (it == 0L) 0L else System.currentTimeMillis() - it }
    /** Gerade geöffnet oder gespult (auch über die Leiste von mpv): Nur dann darf die Stelle springen. */
    val moved: Boolean get() = seekingSince > 0 || System.currentTimeMillis() - soughtAt < 5_000

    /** Zuletzt gemeldete Werte der beobachteten Eigenschaften ([WATCHED]). */
    private val seen = java.util.concurrent.ConcurrentHashMap<String, String>()

    // Befehle nur einreihen, nicht auf das Ergebnis warten: Hängt mpv (Grafiktreiber, Netz), fröre sonst die ganze App mit ein
    fun command(vararg args: String) {
        if (!alive) return
        synchronized(this) { if (alive) lib.mpv_command_async(h, 0, arrayOf(*args)) }
    }

    fun set(name: String, value: String) = command("set", name, value)

    fun get(name: String): String? {
        if (name in WATCHED) return seen[name]
        if (!alive) return null
        synchronized(this) {
            if (!alive) return null
            val p = lib.mpv_get_property_string(h, name) ?: return null
            return try { p.getString(0, "UTF-8") } finally { lib.mpv_free(p) }
        }
    }

    fun load(url: String) = command("loadfile", url, "replace")

    /** Ton- und Untertitelspuren der aktuellen Datei. */
    data class Track(val id: Int, val type: String, val title: String, val lang: String, val codec: String, val selected: Boolean)

    fun tracks(): List<Track> = runCatching {
        val a = JSONArray(get("track-list") ?: "[]")
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { t ->
            Track(t.optInt("id"), t.optString("type"), t.optString("title"), t.optString("lang"), t.optString("codec"), t.optBoolean("selected"))
        }
    }.getOrDefault(emptyList())
    fun osd(text: String, ms: Int = 4000) = command("show-text", text, ms.toString())

    /** Beenden (blockiert kurz, bis mpv nicht mehr ins Fenster zeichnet). */
    fun destroy() {
        if (closing) return
        frames?.close()
        closing = true
        synchronized(this) { if (alive) lib.mpv_wakeup(h) }
        thread.join(4000)
    }

    private fun loop() {
        while (true) {
            if (closing) break
            val ev = lib.mpv_wait_event(h, 0.5)
            val id = ev.getInt(0)
            if (id == 0) continue
            if (id == EV_SHUTDOWN) { SwingUtilities.invokeLater { if (!closing) listener.onQuit() }; break }
            val err = ev.getInt(4)
            val data: Pointer? = ev.getPointer(16)
            when (id) {
                EV_FILE_LOADED -> { settled(); post { listener.onFileLoaded() } }
                EV_SEEK -> seekingSince = System.currentTimeMillis()
                EV_PLAYBACK_RESTART -> if (seekingSince > 0) settled()
                EV_LOG_MESSAGE -> if (!drawSimply && data?.getPointer(16)?.getString(0, "UTF-8")?.contains("software renderer") == true) {
                    drawSimply = true
                    set("vo", "x11")
                    // Beim Wechsel der Bildausgabe vergisst mpv kurz die Fehlerbehandlung von Java
                    Thread { X11Errors.guard { Thread.sleep(1_500) } }.apply { isDaemon = true }.start()
                }
                EV_END_FILE -> {
                    seen.remove("time-pos")                      // gehört noch zur alten Datei
                    val reason = data?.getInt(0) ?: 0
                    val error = data?.getInt(4) ?: err
                    post { listener.onEndFile(reason, error) }
                }
                EV_CLIENT_MESSAGE -> if (data != null) {
                    val n = data.getInt(0)
                    val arr = data.getPointer(8)
                    val args = if (arr == null) emptyList() else (0 until n).mapNotNull { i ->
                        arr.getPointer(i.toLong() * Native.POINTER_SIZE)?.getString(0, "UTF-8")
                    }
                    post { listener.onMessage(args) }
                }
                EV_PROPERTY_CHANGE -> if (data != null) {
                    val format = data.getInt(8)
                    val value = data.getPointer(16)
                    val watched = WATCHED.getOrNull(ev.getLong(8).toInt() - FIRST_WATCHED)
                    val name = watched ?: data.getPointer(0)?.getString(0, "UTF-8")
                    if (watched != null) {
                        val v = if (value == null) null else when (format) {
                            FORMAT_DOUBLE -> value.getDouble(0).toString()
                            FORMAT_FLAG -> if (value.getInt(0) != 0) "yes" else "no"
                            FORMAT_STRING -> value.getPointer(0)?.getString(0, "UTF-8")
                            else -> null                     // gibt es gerade nicht (lädt noch)
                        }
                        if (v == null) seen.remove(watched) else seen[watched] = v
                        if (watched == "track-list") post { listener.onTracksChanged() }
                    } else if (format == FORMAT_FLAG && value != null) {
                        val on = value.getInt(0) != 0
                        when (name) {
                            "fullscreen" -> post { listener.onFullscreen(on) }
                            "pause" -> post { listener.onPause(on) }
                            "mute" -> post { listener.onMute(on) }
                        }
                    } else if (format == FORMAT_DOUBLE && value != null && name == "volume") {
                        val v = value.getDouble(0)
                        post { listener.onVolume(v) }
                    }
                }
            }
        }
        synchronized(this) {
            alive = false
            X11Errors.guard { lib.mpv_terminate_destroy(h) }
        }
    }

    private fun settled() { seekingSince = 0L; soughtAt = System.currentTimeMillis() }

    private fun post(f: () -> Unit) = SwingUtilities.invokeLater { if (alive && !closing) f() }

    companion object {
        private const val EV_SHUTDOWN = 1
        private const val EV_LOG_MESSAGE = 2
        private const val EV_END_FILE = 7
        private const val EV_FILE_LOADED = 8
        private const val EV_CLIENT_MESSAGE = 16
        private const val EV_SEEK = 20
        private const val EV_PLAYBACK_RESTART = 21
        private const val EV_PROPERTY_CHANGE = 22
        private const val FORMAT_STRING = 1
        private const val FORMAT_FLAG = 3
        private const val FORMAT_DOUBLE = 5

        /** Eigenschaften, die mpv von selbst meldet – abfragen müsste auf mpv warten. */
        private val WATCHED = listOf("time-pos", "duration", "paused-for-cache", "idle-active", "track-list")
        private const val FIRST_WATCHED = 10

        /**
         * Linux ohne brauchbare Grafikkarte (virtueller Rechner, Fernzugriff, fehlender Treiber): einfach zeichnen. OpenGL würde
         * dort vom Prozessor nachgebildet – zehnfache Last und die meisten Bilder fallen aus. Ob es so ist, meldet mpv selbst.
         */
        @Volatile private var drawSimply = false

        /**
         * Läuft PipeWire? Wenn nicht, gar nicht erst danach fragen: Das geschähe bei jedem Sender neu, und beim Aufgeben bleibt
         * libpipewire manchmal hängen – und mit ihr die Wiedergabe.
         */
        private fun pipewire(): Boolean {
            val name = System.getenv("PIPEWIRE_REMOTE")?.ifBlank { null } ?: "pipewire-0"
            val dirs = listOf(System.getenv("PIPEWIRE_RUNTIME_DIR"), System.getenv("XDG_RUNTIME_DIR"), "/run/pipewire")
            return name.startsWith("[") || dirs.any { !it.isNullOrBlank() && File(it, name).exists() } || File(name).isAbsolute && File(name).exists()
        }

        /**
         * Tastenbelegung im Video: Senderwechsel, Liste, Vollbild … (sendet "script-message sd …"). Von den mitgelieferten Tasten
         * von mpv bleibt keine – Q beendete sonst die Wiedergabe, 1 bis 8 verstellten Kontrast und Farbe. Ältere Fassungen kennen
         * den Schalter dafür nicht: Die schlimmsten stehen deshalb hier.
         */
        private val INPUT_CONF = """
            UP script-message sd prev
            DOWN script-message sd next
            PGUP script-message sd prev
            PGDWN script-message sd next
            ESC script-message sd back
            BS script-message sd back
            ENTER script-message sd list
            TAB script-message sd list
            l script-message sd list
            i script-message sd info
            f script-message sd fullscreen
            F11 script-message sd fullscreen
            p script-message sd popup
            MBTN_LEFT script-message sd click
            MBTN_LEFT_DBL ignore
            e script-message sd guide
            g script-message sd guide
            MBTN_BACK script-message sd back
            WHEEL_UP add volume 5
            WHEEL_DOWN add volume -5
            + add volume 5
            - add volume -5
            KP_ADD add volume 5
            KP_SUBTRACT add volume -5
            m cycle mute
            a cycle audio
            u cycle sub
            LEFT script-message sd left
            RIGHT script-message sd right
            HOME script-message sd start
            r script-message sd record
            SPACE script-message sd pause
            MBTN_RIGHT script-message sd pause
            PLAYPAUSE script-message sd pause
            PLAY script-message sd pause
            PAUSE script-message sd pause
            NEXT script-message sd next
            PREV script-message sd prev
            MUTE cycle mute
        """.trimIndent() + (0..9).joinToString("") { "\n$it script-message sd digit $it\nKP$it script-message sd digit $it" } +
            listOf("q", "Q", "Ctrl+w", "Ctrl+c", "STOP", "POWER", "CLOSE_WIN", "s", "S", "Ctrl+s", "[", "]", "{", "}", "d", "`", "T", "<", ">", ".", ",")
                .joinToString("") { "\n$it ignore" }

        /**
         * Ohne Bild und Ton, nur zum Mitschreiben (siehe [Recorder]). Vom Bild wird nur entschlüsselt, was nötig ist, damit es
         * weitergeht – das braucht kaum Rechenzeit. Ganz ohne bliebe es stehen, und der Ton stapelte sich im Speicher.
         */
        fun createUnseen(userAgent: String?, listener: MpvListener): MpvPlayer {
            val lib = MpvLib.lib ?: throw IllegalStateException(MpvLib.error ?: "libmpv nicht verfügbar")
            val h = lib.mpv_create() ?: throw IllegalStateException("mpv konnte nicht gestartet werden")
            val opts = mapOf(
                "vo" to "null", "ao" to "null", "hwdec" to "no", "vd-lavc-skipframe" to "nonkey", "vd-lavc-threads" to "1", "osc" to "no", "input-default-bindings" to "no",
                "idle" to "yes", "keep-open" to "no", "ytdl" to "no", "cache" to "yes", "demuxer-max-bytes" to "64MiB", "demuxer-max-back-bytes" to "4MiB",
                "network-timeout" to "20", "terminal" to "no",
            )
            opts.forEach { (k, v) -> lib.mpv_set_option_string(h, k, v) }
            if (!userAgent.isNullOrBlank()) lib.mpv_set_option_string(h, "user-agent", userAgent)
            val rc = lib.mpv_initialize(h)
            if (rc < 0) {
                lib.mpv_terminate_destroy(h)
                throw IllegalStateException("mpv: " + lib.mpv_error_string(rc))
            }
            return MpvPlayer(lib, h, listener).also { it.thread.start() }
        }

        /**
         * Erzeugt mpv und bindet es an das native Fenster [wid]. wid = 0: kein Fenster (macOS) – mpv zeichnet über die
         * Render-API in den Speicher, das Bild holt die Oberfläche über [frames].
         */
        fun create(wid: Long, dataDir: File, userAgent: String?, listener: MpvListener, volume: Int = 100, hwdec: Boolean = true): MpvPlayer {
            val lib = MpvLib.lib ?: throw IllegalStateException(MpvLib.error ?: "libmpv nicht verfügbar")
            X11Errors.remember()
            val h = lib.mpv_create() ?: throw IllegalStateException("mpv konnte nicht gestartet werden")
            val conf = File(dataDir, "input.conf").apply { writeText(INPUT_CONF + "\n") }
            fun opt(k: String, v: String) = lib.mpv_set_option_string(h, k, v)
            if (wid != 0L) {
                opt("wid", wid.toString())
                opt("hwdec", if (hwdec) "auto-safe" else "no")
                // Ohne brauchbare Grafikkarte (alter PC, virtueller Rechner, Fernzugriff) wenigstens einfach zeichnen
                if (JnaPlatform.isWindows()) opt("vo", "gpu,direct3d")
                else {
                    opt("vo", if (drawSimply) "x11" else "gpu,x11")
                    // Nicht mpv suchen lassen: Unter Wayland (Ubuntu, Fedora …) nähme es ein eigenes Fenster statt unseres. Und ohne
                    // Grafikkarte schließt es bei der Suche eine fremde Verbindung (Nr. 0) – Bild steht, App stürzt ab.
                    opt("gpu-context", "x11egl")
                    if (!drawSimply) lib.mpv_request_log_messages(h, "warn")
                    if (!pipewire()) opt("ao", "pulse,alsa")
                    // Bildschirm ohne Bildrate (Fernzugriff, virtueller Rechner): Angehalten drehte sich mpv sonst im Kreis
                    val rate = runCatching { GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.displayMode.refreshRate }
                    if (rate.getOrDefault(0) == DisplayMode.REFRESH_RATE_UNKNOWN) opt("display-fps-override", "60")
                }
            } else {
                opt("vo", "libmpv")
                opt("hwdec", if (hwdec) "auto-copy-safe" else "no")     // Bild muss in den Speicher
            }
            opt("volume", volume.coerceIn(0, 150).toString())
            opt("osc", "yes")
            opt("script-opts", "osc-layout=bottombar,osc-seekbarstyle=bar,osc-hidetimeout=1200")
            opt("input-default-bindings", "yes")                    // braucht die Bedienleiste im Bild
            opt("input-builtin-bindings", "no")
            opt("input-vo-keyboard", "yes")
            opt("input-conf", conf.absolutePath)
            opt("idle", "yes")
            if (wid != 0L) opt("force-window", "yes")
            opt("keep-open", "no")
            opt("ytdl", "no")
            opt("cache", "yes")
            opt("demuxer-max-bytes", "64MiB")
            opt("demuxer-max-back-bytes", "16MiB")
            opt("network-timeout", "20")
            opt("osd-font-size", "30")
            opt("osd-border-size", "2")
            opt("osd-duration", "3500")
            opt("volume-max", "150")
            opt("audio-client-name", "StreamDock")
            opt("terminal", "no")
            if (!userAgent.isNullOrBlank()) opt("user-agent", userAgent)
            val rc = lib.mpv_initialize(h)
            if (rc < 0) {
                lib.mpv_terminate_destroy(h)
                throw IllegalStateException("mpv: " + lib.mpv_error_string(rc))
            }
            lib.mpv_observe_property(h, 1, "fullscreen", FORMAT_FLAG)
            lib.mpv_observe_property(h, 2, "pause", FORMAT_FLAG)
            lib.mpv_observe_property(h, 3, "volume", FORMAT_DOUBLE)
            lib.mpv_observe_property(h, 4, "mute", FORMAT_FLAG)
            val formats = listOf(FORMAT_DOUBLE, FORMAT_DOUBLE, FORMAT_FLAG, FORMAT_FLAG, FORMAT_STRING)
            WATCHED.forEachIndexed { i, p -> lib.mpv_observe_property(h, FIRST_WATCHED + i.toLong(), p, formats[i]) }
            val player = MpvPlayer(lib, h, listener)
            if (wid == 0L) player.frames = MpvSwRenderer.create(lib, h)
            return player.also { it.thread.start() }
        }
    }
}

/**
 * Natives Fenster, in das mpv zeichnet. mpv wird erst gestartet, wenn das Fenster existiert,
 * und beendet, bevor es verschwindet (sonst stürzt die Grafikausgabe ab).
 */
class MpvCanvas(
    private val onReady: (Long, Any) -> Unit,
    private val onGone: (Any) -> Unit,
    onClick: () -> Unit = {},
    onDoubleClick: () -> Unit = {},
) : Canvas() {
    init {
        background = Color.BLACK
        // Falls Mausereignisse nicht bei mpv, sondern beim Fenster ankommen (je nach System)
        addMouseListener(object : java.awt.event.MouseAdapter() {
            override fun mouseClicked(e: java.awt.event.MouseEvent) {
                if (!javax.swing.SwingUtilities.isLeftMouseButton(e)) return
                if (e.clickCount == 2) onDoubleClick() else if (e.clickCount == 1) onClick()
            }
        })
    }

    override fun addNotify() {
        super.addNotify()
        val wid = Native.getComponentID(this)
        SwingUtilities.invokeLater { if (isDisplayable) onReady(wid, this) }
    }

    override fun removeNotify() {
        onGone(this)
        super.removeNotify()
    }
}


/**
 * Bild von mpv in den Speicher (Render-API, Software): für macOS, wo sich mpv nicht in ein Java-Fenster einbetten
 * lässt. Ein eigener Thread zeichnet, sobald mpv ein neues Bild meldet; [onFrame] bekommt BGRA-Pixel (ohne Alpha).
 */
class MpvSwRenderer private constructor(private val lib: LibMpv, private val ctx: Pointer) {
    @Volatile private var running = true
    @Volatile var width = 1280
        private set
    @Volatile var height = 720
        private set
    @Volatile var onFrame: ((pixels: ByteArray, w: Int, h: Int) -> Unit)? = null
    private val signal = java.util.concurrent.Semaphore(0)
    private val keep: RenderUpdate = RenderUpdate { signal.release() }    // Referenz halten (sonst räumt der GC sie weg)
    private val thread = Thread({ loop() }, "mpv-render").apply { isDaemon = true }
    private val lock = Any()

    /** Größe in Pixeln, in der gezeichnet wird (wird auf höchstens 1920 × 1080 begrenzt). */
    fun resize(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val scale = minOf(1.0, 1920.0 / w, 1080.0 / h)
        width = (w * scale).toInt().coerceAtLeast(2) and 1.inv()
        height = (h * scale).toInt().coerceAtLeast(2) and 1.inv()
        signal.release()
    }

    /** Ein Bild zeichnen (auch für den Selbsttest). -> Pixel oder null */
    fun renderOnce(w: Int = width, h: Int = height): ByteArray? = synchronized(lock) {
        if (!running) return null
        val stride = w.toLong() * 4
        val buf = Memory(stride * h)
        val size = Memory(8).apply { setInt(0, w); setInt(4, h) }
        val fmt = Memory(8).apply { setString(0, "bgr0") }
        val strideMem = Memory(8).apply { setLong(0, stride) }
        val params = params(PARAM_SW_SIZE to size, PARAM_SW_FORMAT to fmt, PARAM_SW_STRIDE to strideMem, PARAM_SW_POINTER to buf)
        val rc = lib.mpv_render_context_render(ctx, params)
        java.lang.ref.Reference.reachabilityFence(size)     // Speicher erst nach dem Aufruf freigeben
        java.lang.ref.Reference.reachabilityFence(fmt)
        java.lang.ref.Reference.reachabilityFence(strideMem)
        if (rc < 0) return null
        buf.getByteArray(0, (stride * h).toInt())
    }

    private fun loop() {
        while (running) {
            signal.tryAcquire(500, java.util.concurrent.TimeUnit.MILLISECONDS)
            if (!running) break
            val flags = synchronized(lock) { if (running) lib.mpv_render_context_update(ctx) else 0L }
            if (flags and UPDATE_FRAME == 0L) continue
            val w = width
            val h = height
            val px = renderOnce(w, h) ?: continue
            onFrame?.invoke(px, w, h)
        }
    }

    fun close() {
        if (!running) return
        running = false
        signal.release()
        thread.join(2000)
        synchronized(lock) {
            lib.mpv_render_context_set_update_callback(ctx, null, null)
            lib.mpv_render_context_free(ctx)
        }
    }

    companion object {
        private const val PARAM_API_TYPE = 1
        private const val PARAM_SW_SIZE = 17
        private const val PARAM_SW_FORMAT = 18
        private const val PARAM_SW_STRIDE = 19
        private const val PARAM_SW_POINTER = 20
        private const val UPDATE_FRAME = 1L

        /** mpv_render_param[] { int type; void *data; } mit Abschluss {0, NULL} */
        private fun params(vararg p: Pair<Int, Pointer>): Pointer {
            val entry = 2L * Native.POINTER_SIZE
            val m = Memory(entry * (p.size + 1))
            m.clear()
            p.forEachIndexed { i, (type, data) ->
                m.setInt(i * entry, type)
                m.setPointer(i * entry + Native.POINTER_SIZE, data)
            }
            return m
        }

        fun create(lib: LibMpv, h: Pointer): MpvSwRenderer {
            val api = Memory(8).apply { setString(0, "sw") }
            val ref = com.sun.jna.ptr.PointerByReference()
            val rc = lib.mpv_render_context_create(ref, h, params(PARAM_API_TYPE to api))
            java.lang.ref.Reference.reachabilityFence(api)
            if (rc < 0) throw IllegalStateException("mpv Render-API: " + lib.mpv_error_string(rc))
            val r = MpvSwRenderer(lib, ref.value)
            lib.mpv_render_context_set_update_callback(ref.value, r.keep, null)
            r.thread.start()
            return r
        }
    }
}
