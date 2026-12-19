package at.streamdock.desktop

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Platform as JnaPlatform
import com.sun.jna.Pointer
import java.awt.Canvas
import java.awt.Color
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
    fun mpv_command(ctx: Pointer, args: Array<String>): Int
    fun mpv_observe_property(ctx: Pointer, userdata: Long, name: String, format: Int): Int
    fun mpv_wait_event(ctx: Pointer, timeout: Double): Pointer
    fun mpv_wakeup(ctx: Pointer)
    fun mpv_error_string(error: Int): String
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
        if (JnaPlatform.isLinux()) {
            // libmpv verweigert den Start, wenn Zahlen nicht im C-Format formatiert werden (Java setzt die System-Locale)
            runCatching { Native.load("c", CLib::class.java).setlocale(1 /* LC_NUMERIC */, "C") }
        }
        val names = if (JnaPlatform.isWindows()) listOf("libmpv-2", "mpv-2", "libmpv-1", "mpv-1", "mpv")
        else listOf("mpv", "libmpv.so.2", "libmpv.so.1")
        var last: Throwable? = null
        for (n in names) {
            try {
                return Native.load(n, LibMpv::class.java)
            } catch (e: Throwable) {
                last = e
            }
        }
        error = if (JnaPlatform.isWindows()) "libmpv-2.dll fehlt im Programmordner (${last?.message})"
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
}

class MpvPlayer private constructor(private val lib: LibMpv, private val h: Pointer, private val listener: MpvListener) {

    @Volatile private var alive = true
    @Volatile private var closing = false
    private val thread = Thread({ loop() }, "mpv-events").apply { isDaemon = true }

    fun command(vararg args: String) {
        if (!alive) return
        synchronized(this) { if (alive) lib.mpv_command(h, arrayOf(*args)) }
    }

    fun set(name: String, value: String) {
        if (!alive) return
        synchronized(this) { if (alive) lib.mpv_set_property_string(h, name, value) }
    }

    fun get(name: String): String? {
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

    fun tracks(): List<Track> {
        val n = get("track-list/count")?.toIntOrNull() ?: return emptyList()
        return (0 until n).mapNotNull { i ->
            val type = get("track-list/$i/type") ?: return@mapNotNull null
            val id = get("track-list/$i/id")?.toIntOrNull() ?: return@mapNotNull null
            Track(id, type, get("track-list/$i/title").orEmpty(), get("track-list/$i/lang").orEmpty(),
                get("track-list/$i/codec").orEmpty(), get("track-list/$i/selected") == "yes")
        }
    }
    fun osd(text: String, ms: Int = 4000) = command("show-text", text, ms.toString())

    /** Beenden (blockiert kurz, bis mpv nicht mehr ins Fenster zeichnet). */
    fun destroy() {
        if (closing) return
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
            if (id == EV_SHUTDOWN) break
            val err = ev.getInt(4)
            val data: Pointer? = ev.getPointer(16)
            when (id) {
                EV_FILE_LOADED -> post { listener.onFileLoaded() }
                EV_END_FILE -> {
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
                    val name = data.getPointer(0)?.getString(0, "UTF-8")
                    val format = data.getInt(8)
                    val value = data.getPointer(16)
                    if (format == FORMAT_FLAG && value != null) {
                        val on = value.getInt(0) != 0
                        when (name) {
                            "fullscreen" -> post { listener.onFullscreen(on) }
                            "pause" -> post { listener.onPause(on) }
                            "mute" -> post { listener.onMute(on) }
                        }
                    } else if (format == FORMAT_DOUBLE && value != null && name == "volume") {
                        val v = value.getDouble(0)
                        post { listener.onVolume(v) }
                    } else if (name == "track-list") {
                        post { listener.onTracksChanged() }
                    }
                }
            }
        }
        synchronized(this) {
            alive = false
            lib.mpv_terminate_destroy(h)
        }
    }

    private fun post(f: () -> Unit) = SwingUtilities.invokeLater { if (alive && !closing) f() }

    companion object {
        private const val EV_SHUTDOWN = 1
        private const val EV_END_FILE = 7
        private const val EV_FILE_LOADED = 8
        private const val EV_CLIENT_MESSAGE = 16
        private const val EV_PROPERTY_CHANGE = 22
        private const val FORMAT_FLAG = 3
        private const val FORMAT_DOUBLE = 5

        /** Tastenbelegung im Video: Senderwechsel, Liste, Vollbild … (sendet "script-message sd …") */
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
            LEFT seek -10
            RIGHT seek 10
            SPACE cycle pause
        """.trimIndent()

        /** Erzeugt mpv und bindet es an das native Fenster [wid]. */
        fun create(wid: Long, dataDir: File, userAgent: String?, listener: MpvListener, volume: Int = 100, hwdec: Boolean = true): MpvPlayer {
            val lib = MpvLib.lib ?: throw IllegalStateException(MpvLib.error ?: "libmpv nicht verfügbar")
            val h = lib.mpv_create() ?: throw IllegalStateException("mpv konnte nicht gestartet werden")
            val conf = File(dataDir, "input.conf").apply { writeText(INPUT_CONF + "\n") }
            fun opt(k: String, v: String) = lib.mpv_set_option_string(h, k, v)
            opt("wid", wid.toString())
            opt("vo", "gpu")
            opt("hwdec", if (hwdec) "auto-safe" else "no")
            opt("volume", volume.coerceIn(0, 150).toString())
            opt("osc", "yes")
            opt("script-opts", "osc-layout=bottombar,osc-seekbarstyle=bar,osc-hidetimeout=1200")
            opt("input-default-bindings", "yes")
            opt("input-vo-keyboard", "yes")
            opt("input-conf", conf.absolutePath)
            opt("idle", "yes")
            opt("force-window", "yes")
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
            lib.mpv_observe_property(h, 5, "track-list", 0)
            return MpvPlayer(lib, h, listener).also { it.thread.start() }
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
    onDoubleClick: () -> Unit = {},
) : Canvas() {
    init {
        background = Color.BLACK
        // Falls Mausereignisse nicht bei mpv, sondern beim Fenster ankommen (je nach System)
        addMouseListener(object : java.awt.event.MouseAdapter() {
            override fun mouseClicked(e: java.awt.event.MouseEvent) {
                if (e.clickCount == 2 && javax.swing.SwingUtilities.isLeftMouseButton(e)) onDoubleClick()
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
