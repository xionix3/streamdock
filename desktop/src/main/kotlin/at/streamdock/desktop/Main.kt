package at.streamdock.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import at.streamdock.app.data.KeyValueStore
import at.streamdock.app.data.PlayItem
import at.streamdock.app.data.PlaylistConfig
import at.streamdock.app.data.Repository
import at.streamdock.app.data.SafeFile
import at.streamdock.app.data.Settings
import at.streamdock.app.reminders.Reminder
import at.streamdock.app.ui.AppViewModel
import at.streamdock.app.ui.Platform
import coil3.ImageLoader
import coil3.compose.setSingletonImageLoaderFactory
import coil3.disk.DiskCache
import coil3.request.crossfade
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okio.Path.Companion.toOkioPath
import at.streamdock.json.JSONArray
import at.streamdock.json.JSONObject
import java.awt.GraphicsEnvironment
import java.awt.KeyboardFocusManager
import java.io.File
import java.net.InetAddress
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Privater Datenordner: Windows %APPDATA%\StreamDock, Linux ~/.local/share/streamdock. */
fun appDir(): File {
    val os = System.getProperty("os.name").lowercase()
    val home = System.getProperty("user.home")
    val dir = when {
        os.contains("win") -> File(System.getenv("APPDATA") ?: "$home\\AppData\\Roaming", "StreamDock")
        os.contains("mac") -> File(home, "Library/Application Support/StreamDock")
        else -> File(System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() } ?: "$home/.local/share", "streamdock")
    }
    dir.mkdirs()
    return dir
}

fun deviceName(): String {
    val host = System.getenv("COMPUTERNAME") ?: System.getenv("HOSTNAME")
        ?: runCatching { InetAddress.getLocalHost().hostName }.getOrNull() ?: "PC"
    val os = System.getProperty("os.name").let { if (it.startsWith("Linux")) "Linux" else it }
    return "$os - $host".take(60)
}

/**
 * Einstellungen als JSON-Datei. Änderungen kommen kurz gesammelt im Hintergrund auf die Platte, beim Beenden sofort. Klappt das
 * nicht (Platte voll), gelten sie trotzdem weiter, bis das Programm endet.
 */
class FileKv(file: File) : KeyValueStore {
    private val path = file.toOkioPath()
    private var o: JSONObject = SafeFile.read(path) { JSONObject(it) } ?: JSONObject()
    private val writer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "einstellungen").apply { isDaemon = true } }
    private val writing = Any()
    private var waiting = false

    init {
        Runtime.getRuntime().addShutdownHook(Thread { synchronized(writing) { if (synchronized(this) { waiting }) write() } })
    }

    @Synchronized private fun save() {
        if (waiting) return
        waiting = true
        writer.schedule({ write() }, 200, TimeUnit.MILLISECONDS)
    }

    private fun write() = synchronized(writing) {
        val text = synchronized(this) { waiting = false; o.toString() }
        runCatching { SafeFile.write(path, keep = true) { writeUtf8(text) } }
        Unit
    }

    @Synchronized override fun getString(key: String, def: String?): String? = if (o.has(key) && !o.isNull(key)) o.optString(key) else def
    @Synchronized override fun putString(key: String, value: String?) { if (value == null) o.remove(key) else o.put(key, value); save() }
    @Synchronized override fun getStringSet(key: String): Set<String>? =
        o.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() }
    @Synchronized override fun putStringSet(key: String, value: Set<String>) {
        val a = JSONArray()
        value.forEach { a.put(it) }
        o.put(key, a); save()
    }
    @Synchronized override fun getInt(key: String, def: Int): Int = if (o.has(key)) o.optInt(key, def) else def
    @Synchronized override fun putInt(key: String, value: Int) { o.put(key, value); save() }
    @Synchronized override fun getLong(key: String, def: Long): Long = if (o.has(key)) o.optLong(key, def) else def
    @Synchronized override fun putLong(key: String, value: Long) { o.put(key, value); save() }
    @Synchronized override fun getBoolean(key: String, def: Boolean): Boolean = if (o.has(key)) o.optBoolean(key, def) else def
    @Synchronized override fun putBoolean(key: String, value: Boolean) { o.put(key, value); save() }
    @Synchronized override fun clear() { o = JSONObject(); save() }
}

class DesktopPlatform(private val dir: File, private val player: PlayerController) : Platform {
    private val crashFile = File(dir, "crash-last.txt")
    private val reminderFile = File(dir, "reminders.json")

    override val versionName: String get() = System.getProperty("jpackage.app-version") ?: "dev"

    override fun writeCrash(title: String, e: Throwable) = writeCrashFile(crashFile, title, e)
    override fun readCrash(): String? = crashFile.takeIf { it.exists() }?.readText()
    override fun clearCrash() { crashFile.delete() }

    @Synchronized private fun all(): List<Reminder> = runCatching {
        val a = SafeFile.read(reminderFile.toOkioPath()) { JSONArray(it) } ?: JSONArray()
        (0 until a.length()).map { Reminder.fromJson(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    @Synchronized private fun save(list: List<Reminder>) {
        val a = JSONArray()
        list.forEach { a.put(it.toJson()) }
        runCatching { SafeFile.write(reminderFile.toOkioPath(), keep = true) { writeUtf8(a.toString()) } }
    }

    override fun addReminder(r: Reminder) = save(all().filterNot { it.id == r.id } + r)
    override fun removeReminder(id: String) = save(all().filterNot { it.id == id })
    override fun upcomingReminders(): List<Reminder> {
        val now = System.currentTimeMillis() / 1000
        val list = all()
        val keep = list.filter { it.until > now }
        if (keep.size != list.size) save(keep)
        return keep.sortedBy { it.start }
    }

    override fun startPlayer(items: List<PlayItem>, index: Int, playlists: Map<String, PlaylistConfig>) =
        player.open(items, index, playlists)

    // ------------------------------------------------ App-Updates über den eigenen Server
    private val os = System.getProperty("os.name").lowercase()
    private val appPath: String? = System.getProperty("jpackage.app-path")

    override val buildNumber: Int
        get() = System.getProperty("jpackage.app-version")?.substringAfterLast('.')?.toIntOrNull() ?: 0

    /** Windows: MSI (nicht im Microsoft-Store-Paket, das liegt unter …\WindowsApps\ und wird vom Store aktualisiert).
     *  Linux: nur die deb-Installation (/opt/streamdock), nicht das entpackte tar.gz. */
    override val updatePlatform: String?
        get() = when {
            appPath == null -> null
            os.contains("win") && appPath.contains("\\WindowsApps\\", ignoreCase = true) -> null
            os.contains("win") -> "windows"
            os.contains("linux") && appPath.startsWith("/opt/") -> "linux"
            else -> null
        }

    /** Mac App Store: Das Paket trägt eine Quittung des Stores. */
    override val store: String?
        get() = when {
            os.contains("win") && appPath?.contains("\\WindowsApps\\", ignoreCase = true) == true -> "den Microsoft Store"
            os.contains("mac") && appPath != null && File(File(appPath).parentFile?.parentFile, "_MASReceipt/receipt").exists() -> "den Mac App Store"
            else -> null
        }

    override fun updateFile(build: Int): String =
        File(dir, "updates/StreamDock-$build" + if (os.contains("win")) ".msi" else ".deb").path

    init {
        // Schon installierte Update-Datei wieder weg (rund 150 MB)
        val mine = buildNumber
        if (mine > 0) File(dir, "updates").listFiles().orEmpty()
            .filter { f -> f.name.startsWith("StreamDock-") && (f.name.substringAfter('-').substringBefore('.').toIntOrNull() ?: 0) <= mine }
            .forEach { it.delete() }
    }

    override fun installUpdate(path: String): String? {
        val file = File(path)
        val exe = appPath ?: return "Unbekannter Programmpfad"
        return if (os.contains("win")) {
            // Kleines Skript: kurz warten (App beendet sich), MSI installieren, App neu starten. Die Pfade kommen als
            // Umgebungsvariablen: Ins Skript geschrieben, läse die Eingabeaufforderung Umlaute (C:\Users\Jürgen\…) falsch.
            val cmd = File(file.parentFile, "update.cmd")
            cmd.writeText(
                "@echo off\r\n" +
                    "ping -n 3 127.0.0.1 >nul\r\n" +
                    "msiexec /i \"%SD_MSI%\" /passive /norestart\r\n" +
                    "start \"\" \"%SD_EXE%\"\r\n",
            )
            ProcessBuilder("cmd", "/c", cmd.name).directory(cmd.parentFile).apply {
                environment()["SD_MSI"] = file.absolutePath
                environment()["SD_EXE"] = exe
            }.start()
            exitSoon()
            null
        } else {
            val p = ProcessBuilder("pkexec", "dpkg", "-i", file.absolutePath).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            if (p.waitFor() != 0) return "Installation abgebrochen: " + out.lines().lastOrNull { it.isNotBlank() }.orEmpty()
            OneInstance.release()
            ProcessBuilder(exe).start()
            exitSoon()
            null
        }
    }

    private fun exitSoon() {
        Thread {
            Thread.sleep(600)
            runCatching { player.recorder.stop(); player.close() }
            System.exit(0)
        }.apply { isDaemon = true }.start()
    }
}

fun writeCrashFile(file: File, title: String, e: Throwable) {
    val rt = Runtime.getRuntime()
    val mb = { b: Long -> b / (1024 * 1024) }
    val text = buildString {
        appendLine(title)
        appendLine("Zeit: " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.GERMANY).format(Date()))
        appendLine("App: StreamDock Desktop ${System.getProperty("jpackage.app-version") ?: "dev"}")
        appendLine("System: ${System.getProperty("os.name")} ${System.getProperty("os.version")} (${System.getProperty("os.arch")}), Java ${System.getProperty("java.version")}")
        appendLine("Speicher: ${mb(rt.totalMemory() - rt.freeMemory())} / ${mb(rt.maxMemory())} MB")
        appendLine("Wiedergabe: ${MpvLib.versionText}")
        appendLine()
        append(e.stackTraceToString().take(12_000))
    }
    runCatching { file.writeText(text) }
}

/** Nur für den Bedienungstest (src/test/…/PcTest.kt): bekommt App-Logik, Player und Fenster, sobald alles steht. */
object PcHook {
    var ready: ((AppViewModel, PlayerController, java.awt.Window) -> Unit)? = null
}

/** Fenster zeigen, auch ein verkleinertes (fällige Erinnerung, zweiter Start). */
private fun bringUp(w: java.awt.Frame) {
    val small = w.extendedState and java.awt.Frame.ICONIFIED != 0
    if (com.sun.jna.Platform.isMac()) {
        // Verkleinerte Fenster holt der Klick aufs hüpfende Symbol zurück – Java kann beim Wiederherstellen hängen bleiben
        runCatching {
            if (small) java.awt.Taskbar.getTaskbar().requestUserAttention(true, true)
            else java.awt.Desktop.getDesktop().requestForeground(false)
        }
    } else {
        if (small) w.extendedState = w.extendedState and java.awt.Frame.ICONIFIED.inv()
        // Windows ließe ein Programm im Hintergrund sonst nur in der Taskleiste blinken
        if (com.sun.jna.Platform.isWindows()) { w.isAlwaysOnTop = true; w.isAlwaysOnTop = false }
    }
    w.toFront()
    w.requestFocus()
}

fun main() {
    System.setProperty("jna.encoding", "UTF-8")
    val dir = appDir()
    if (!Shots.active && !OneInstance.claim(dir)) return
    val crashFile = File(dir, "crash-last.txt")
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { t, e ->
        writeCrashFile(crashFile, "Absturz in Thread ${t.name}", e)
        if (previous != null) previous.uncaughtException(t, e) else e.printStackTrace()
    }

    val kv = FileKv(File(dir, "settings.json"))
    val settings = Settings(kv, deviceName())
    val repo = Repository(dir.path, settings)
    val player = PlayerController(dir, kv, repo.positions, repo.recents) { settings.userAgent.takeIf { it.isNotBlank() } }
    val platform = DesktopPlatform(dir, player)

    // Tasten für den Player an einer Stelle abfangen – egal ob Oberfläche oder Videofenster den Fokus hat
    KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher { e -> player.onKey(e) }

    application {
        setSingletonImageLoaderFactory { ctx ->
            ImageLoader.Builder(ctx)
                .diskCache { DiskCache.Builder().directory(File(dir, "images").toOkioPath()).maxSizeBytes(300L * 1024 * 1024).build() }
                .crossfade(true)
                .build()
        }
        val vm = remember { AppViewModel(CoroutineScope(SupervisorJob() + Dispatchers.Main), repo, platform) }
        remember { player.epgFetcher = { item -> vm.epgFor(item, 12) } }
        // Größe wie beim letzten Mal, sonst 1360 × 860. Ist der Bildschirm (ohne Taskleiste) dafür zu klein, gleich maximiert –
        // sonst läge die Titelleiste oberhalb des Bildschirms.
        val usable = remember { GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds }
        val last = remember { kv.getString("window", null)?.split(' ')?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 3 } ?: listOf(1360, 860, 0) }
        val fits = usable.width >= last[0] && usable.height >= last[1]
        val ws = rememberWindowState(
            placement = if (!Shots.active && (!fits || last[2] == 1)) WindowPlacement.Maximized else WindowPlacement.Floating,
            size = if (Shots.active) DpSize(Shots.size.first.dp, Shots.size.second.dp)
            else DpSize(minOf(last[0], usable.width - 60).dp, minOf(last[1], usable.height - 60).dp),
            position = if (Shots.active) WindowPosition(0.dp, 0.dp) else WindowPosition(Alignment.Center),
        )
        LaunchedEffect(ws.size, ws.placement) {
            kotlinx.coroutines.delay(1_000)
            val max = ws.placement == WindowPlacement.Maximized
            val size = if (max) last.take(2) else listOf(ws.size.width.value.toInt(), ws.size.height.value.toInt())
            if (!Shots.active && !ws.isMinimized && ws.placement != WindowPlacement.Fullscreen && !player.fullscreen && !player.popup)
                kv.putString("window", (size + if (max) 1 else 0).joinToString(" "))
        }
        // Vollbild ist dieses Fenster selbst, kein eigenes: Das Videofenster bleibt bestehen, das Bild läuft ohne neue Verbindung weiter
        var mainWindow by remember { mutableStateOf<java.awt.Window?>(null) }
        if (com.sun.jna.Platform.isWindows()) {
            // Das Vollbild von Java ließe Rahmen und Titelleiste stehen
            val full = remember(mainWindow) { mainWindow?.let { WindowsFullscreen(it) } }
            LaunchedEffect(player.fullscreen) { full?.set(player.fullscreen) }
        } else {
            val mac = com.sun.jna.Platform.isMac()
            val settle = if (mac) 1_500L else 300L                                   // so lange dauert der Übergang des Systems
            // Wie das Fenster vor dem Vollbild war – null, sobald es wieder so ist
            var before by remember { mutableStateOf<Pair<WindowPlacement, WindowPosition>?>(null) }
            LaunchedEffect(player.fullscreen) {
                if (player.fullscreen) {
                    if (before == null) before = ws.placement to ws.position      // sonst noch auf dem Rückweg: es gilt der Stand von davor
                    ws.placement = WindowPlacement.Fullscreen
                } else before?.let { (placement, position) ->
                    if (ws.placement == WindowPlacement.Fullscreen && placement != WindowPlacement.Fullscreen) {
                        // Nur „Floating“ verlässt das Vollbild; ein vorher maximiertes Fenster danach wieder maximieren
                        ws.placement = WindowPlacement.Floating
                        kotlinx.coroutines.delay(settle)
                        if (placement == WindowPlacement.Maximized) ws.placement = WindowPlacement.Maximized
                        else if (!mac) ws.position = position                                     // Linux: sonst links oben am Schirm
                    }
                    before = null
                }
            }
            // Über den grünen Knopf bzw. die Menüleiste oder die Fensterverwaltung verlassen
            LaunchedEffect(ws.placement) { if (ws.placement != WindowPlacement.Fullscreen) { kotlinx.coroutines.delay(1_500); player.fullscreen = false } }
        }

        // „Bild im Bild“: dasselbe Fenster klein unten rechts und über den anderen Programmen, danach wieder wie vorher.
        // Größe und Platz hier direkt am Fenster setzen: Über [ws] käme eine Änderung der Mindestgröße dazwischen.
        var normal by remember { mutableStateOf<Pair<WindowPlacement, java.awt.Rectangle>?>(null) }
        val least = remember { java.awt.Dimension(minOf(960, usable.width), minOf(620, usable.height)) }
        LaunchedEffect(player.popup) {
            val w = mainWindow ?: return@LaunchedEffect
            // Am Mac ist „maximiert“ nur eine Größe wie jede andere (und Java bliebe beim Umschalten mitunter hängen)
            val states = !com.sun.jna.Platform.isMac()
            if (player.popup) {
                if (normal == null) normal = ws.placement to w.bounds              // sonst noch auf dem Rückweg: es gilt der Stand von davor
                w.minimumSize = java.awt.Dimension(340, 230)
                if (states && ws.placement != WindowPlacement.Floating) { ws.placement = WindowPlacement.Floating; kotlinx.coroutines.delay(400) }
                val gc = w.graphicsConfiguration
                val edge = java.awt.Toolkit.getDefaultToolkit().getScreenInsets(gc)
                val screen = gc.bounds.let { java.awt.Rectangle(it.x + edge.left, it.y + edge.top, it.width - edge.left - edge.right, it.height - edge.top - edge.bottom) }
                // Größe und Platz wie beim letzten Mal, wenn das auf diesen Bildschirm passt
                w.bounds = kv.getString("popup", null)?.split(' ')?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 4 }
                    ?.let { java.awt.Rectangle(it[0], it[1], it[2], it[3]) }?.takeIf { screen.contains(it) }
                    ?: java.awt.Rectangle(screen.x + screen.width - 496, screen.y + screen.height - 356, 480, 340)
                w.isAlwaysOnTop = true
            } else normal?.let { (place, bounds) ->
                if (w.isAlwaysOnTop) kv.putString("popup", w.bounds.let { "${it.x} ${it.y} ${it.width} ${it.height}" })
                w.isAlwaysOnTop = false
                if (states && place == WindowPlacement.Maximized) {
                    w.setSize(minOf(1360, usable.width - 60), minOf(860, usable.height - 60))
                    w.setLocationRelativeTo(null)
                    kotlinx.coroutines.delay(400)
                    w.minimumSize = least
                    ws.placement = WindowPlacement.Maximized
                } else {
                    w.bounds = bounds
                    // Erst wenn das Fenster wieder groß ist – unter Linux bliebe es sonst bei der Mindestgröße
                    kotlinx.coroutines.delay(400)
                    w.minimumSize = least
                }
                normal = null
            }
        }

        Window(
            // Das kleine Fenster schließen beendet nur die Wiedergabe
            onCloseRequest = { if (player.popup) player.close() else player.quit(vm.state.value.reminders) { exitApplication() } },
            state = ws,
            title = "StreamDock",
            icon = painterResource("icon.png"),
        ) {
            if (Shots.active) LaunchedEffect(Unit) { Shots.run(vm, window) { player.close(); exitApplication() } }
            LaunchedEffect(Unit) {
                mainWindow = window
                window.background = java.awt.Color(0x0B0D10)            // sonst blitzt es beim Öffnen und Vergrößern weiß auf
                window.minimumSize = least
                // Fenster wieder aktiv: Favoriten anderer Geräte holen bzw. offene hochladen
                window.addWindowFocusListener(object : java.awt.event.WindowFocusListener {
                    override fun windowGainedFocus(e: java.awt.event.WindowEvent?) { vm.onForeground(); player.retryNow() }
                    override fun windowLostFocus(e: java.awt.event.WindowEvent?) {}
                })
                OneInstance.onShow = { java.awt.EventQueue.invokeLater { bringUp(window) } }
                PcHook.ready?.invoke(vm, player, window)
            }
            StreamDockTheme {
                // Kleines Bild: Tasten wieder an die App, nicht ans Videofenster (sonst tippt man beim Suchen in den Player)
                LaunchedEffect(player.mini) { if (player.mini) { window.requestFocus(); window.contentPane.requestFocusInWindow() } }
                // Im Vollbild ist die Frage ohnehin zu sehen
                DesktopRoot(vm, player, dir, onAttention = { if (!player.fullscreen || window.isMinimized) bringUp(window) })
            }
        }
    }
}
