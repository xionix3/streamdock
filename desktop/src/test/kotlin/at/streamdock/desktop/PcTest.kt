package at.streamdock.desktop

import at.streamdock.app.data.PlaylistConfig
import at.streamdock.app.data.XtreamClient
import at.streamdock.app.ui.AppViewModel
import at.streamdock.core.MediaKind
import java.awt.MouseInfo
import java.awt.Rectangle
import java.awt.Robot
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.File
import java.net.URI
import javax.imageio.ImageIO
import javax.swing.RootPaneContainer
import javax.swing.SwingUtilities
import kotlin.math.abs
import kotlin.system.exitProcess

/**
 * Bedienungstest der PC-App (Linux, Windows, macOS) mit nachgemachtem Anbieter (scripts/fake-xtream.py):
 *   ./gradlew :desktop:pcTest -Pout=<Ordner>
 * Startet die echte App, bedient sie mit Maus und Tastatur und fotografiert den ganzen Bildschirm – so, wie man es sieht.
 * Ergebnis: <Ordner>/log.txt und Bilder; Exit-Code 1, wenn etwas nicht passt.
 */
object PcTest {
    @JvmStatic
    fun main(args: Array<String>) {
        val out = File(args.firstOrNull() ?: "pc-test").absoluteFile.apply { mkdirs() }
        PcHook.ready = { vm, player, window ->
            Thread({
                val run = PcRun(out, vm, player, window)
                Thread({ Thread.sleep(8 * 60_000L); run.bad("Zeit abgelaufen"); exitProcess(2) }, "pc-test-zeit").apply { isDaemon = true }.start()
                try { run.all() } catch (e: Throwable) { run.bad("Test abgebrochen: " + e.stackTraceToString().take(3000)) }
                exitProcess(if (run.failed) 1 else 0)
            }, "pc-test").start()
        }
        main()
    }
}

private class PcRun(private val out: File, private val vm: AppViewModel, private val player: PlayerController, private val window: Window) {
    var failed = false
    private val robot = Robot()
    private val log = File(out, "log.txt").apply { writeText("") }
    private val server = "http://127.0.0.1:8080"
    private val mac = System.getProperty("os.name").startsWith("Mac")

    fun say(s: String) { println(s); log.appendText(s + "\n") }
    fun ok(s: String) = say("OK     $s")
    fun bad(s: String) { failed = true; say("FEHLER $s") }
    fun check(ok: Boolean, s: String) = if (ok) ok(s) else bad(s)

    private fun ui(f: () -> Unit) = SwingUtilities.invokeAndWait(f)
    private fun <T> read(f: () -> T): T { var r: Any? = null; ui { r = f() }; @Suppress("UNCHECKED_CAST") return r as T }
    private fun pause(ms: Long) = Thread.sleep(ms)
    private fun until(seconds: Int, f: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) { if (runCatching(f).getOrDefault(false)) return true; pause(200) }
        return false
    }
    private fun control(q: String): String = URI("$server/control?$q").toURL().openStream().bufferedReader().use { it.readText() }
    /** offen, insgesamt, höchstens gleichzeitig (seit reset) */
    private fun streams(): Triple<Int, Int, Int> = control("stats=1").trim().split(" ").map { it.toInt() }.let { Triple(it[0], it[1], it[2]) }

    // ------------------------------------------------ Bildschirm, Maus, Tasten
    private val screen: Rectangle get() = window.graphicsConfiguration.bounds
    private fun grab(r: Rectangle = screen): BufferedImage = robot.createScreenCapture(r)
    private fun shot(name: String): BufferedImage = grab().also { ImageIO.write(it, "png", File(out, "$name.png")) }
    /** Bereich im Fenster (Koordinaten ab der linken oberen Ecke des Inhalts, negativ = von rechts bzw. unten). */
    private fun at(x: Int, y: Int): Pair<Int, Int> {
        val c = (window as RootPaneContainer).contentPane
        val o = c.locationOnScreen
        return (o.x + if (x < 0) c.width + x else x) to (o.y + if (y < 0) c.height + y else y)
    }
    private fun click(x: Int, y: Int, button: Int = InputEvent.BUTTON1_DOWN_MASK) {
        val (sx, sy) = at(x, y)
        robot.mouseMove(sx, sy); pause(150)
        robot.mousePress(button); pause(60); robot.mouseRelease(button); pause(500)
    }
    private fun key(code: Int, times: Int = 1, gap: Long = 120) = repeat(times) {
        robot.keyPress(code); pause(40); robot.keyRelease(code); pause(gap)
    }

    /** Fernsehbild (Testbild: bunt und hell) in diesem Ausschnitt? */
    private fun picture(i: BufferedImage): Boolean {
        val colors = HashSet<Int>()
        var bright = 0; var n = 0
        for (y in 0 until i.height step 6) for (x in 0 until i.width step 6) {
            val p = i.getRGB(x, y); val r = p shr 16 and 255; val g = p shr 8 and 255; val b = p and 255
            colors += (r shr 6 shl 4) or (g shr 6 shl 2) or (b shr 6); n++
            if (maxOf(r, g, b) > 90) bright++
        }
        return bright > n * 0.4 && colors.size >= 8
    }
    private fun changed(a: BufferedImage, b: BufferedImage): Double {
        var d = 0; var n = 0
        for (y in 0 until minOf(a.height, b.height) step 3) for (x in 0 until minOf(a.width, b.width) step 3) {
            val p = a.getRGB(x, y); val q = b.getRGB(x, y); n++
            if (abs((p shr 16 and 255) - (q shr 16 and 255)) > 40 || abs((p shr 8 and 255) - (q shr 8 and 255)) > 40 || abs((p and 255) - (q and 255)) > 40) d++
        }
        return d.toDouble() / n
    }
    /** Mitte des Videobereichs (eingebettet neben der Seitenleiste bzw. Vollbild). */
    private fun videoArea(full: Boolean): Rectangle {
        if (full) return Rectangle(screen.x + screen.width / 2 - 200, screen.y + screen.height / 2 - 110, 400, 220)
        val side = if (read { player.showList }) 330 else 0
        val (x, y) = at(0, 64); val (r, b) = at(-1, -1)
        return Rectangle((x + r - side) / 2 - 200, (y + b) / 2 - 110, 400, 220)
    }
    private fun plays(what: String, full: Boolean = false, seconds: Int = 25) {
        val area = videoArea(full)
        val seen = until(seconds) { picture(grab(area)) }
        val moving = seen && until(8) { val a = grab(area); pause(900); changed(a, grab(area)) > 0.002 }
        check(moving, "$what: Bild ist zu sehen und läuft" + if (seen && !moving) " – Bild steht" else if (!seen) " – kein Bild" else "")
    }

    // ------------------------------------------------ Ablauf
    fun all() {
        say("System: ${System.getProperty("os.name")} ${System.getProperty("os.version")} · Java ${System.getProperty("java.version")} · Schirm ${screen.width}×${screen.height}" +
            " · Fenster ${window.width}×${window.height} · ${MpvLib.versionText}")
        pause(3_000)
        shot("01-willkommen")
        say("== Anbieter eintragen, Listen laden")
        ui { vm.savePlaylist(PlaylistConfig("testanbieter", "Testanbieter", PlaylistConfig.Type.XTREAM, server = server, username = "t", password = "t")) }
        val loaded = until(60) { vm.state.value.let { !it.busy && (it.catalog?.items?.size ?: 0) > 100 } }
        check(loaded, "Senderlisten geladen (${vm.state.value.catalog?.items?.size ?: 0} Einträge)")
        if (!loaded) { shot("02-fehler"); return }
        val live = vm.state.value.categories[MediaKind.LIVE].orEmpty().first().items
        ui {
            vm.addFavorites(live.take(4), "Nachrichten")
            vm.addFavorites(live.drop(4).take(4), "Sport")
            vm.addFavorites(live.takeLast(2), "Kinder")
        }
        pause(1_500)

        say("== Bereiche")
        for ((s, name) in listOf(Screen.LIVE to "03-live", Screen.GUIDE to "04-programm", Screen.MOVIES to "05-filme", Screen.SERIES to "06-serien",
            Screen.SEARCH to "07-suche", Screen.SETTINGS to "08-einstellungen", Screen.FAVORITES to "09-favoriten")) {
            if (s == Screen.SEARCH) Shots.query.value = "de"
            Shots.screen.value = s
            pause(2_500)
            shot(name)
        }

        say("== Gruppe wählen, Sender abspielen")
        click(200, 151)                                                   // zweite Gruppe in der Seitenliste
        pause(800)
        val before = grab(window.bounds)
        ImageIO.write(before, "png", File(out, "10-gruppe.png"))
        control("reset=1")
        click(600, 151)                                                   // erster oder zweiter Sender der Gruppe
        check(until(5) { read { player.session != null } }, "Klick auf einen Sender öffnet den Player")
        if (read { player.session == null }) ui { vm.play(live.take(4), 0) }
        plays("Player im Fenster")
        shot("11-player")
        check(streams().first == 1, "eine Verbindung zum Anbieter (offen: ${streams().first})")

        say("== Menü und Hinweis über dem Bild")
        ui { player.showList = false }
        pause(1_500)
        click(-282, 31)                                                   // Stern = zu Favoriten
        pause(800)
        shot("12-player-favoriten")
        key(KeyEvent.VK_ESCAPE)
        pause(500)
        if (read { player.session == null }) { ui { vm.play(live.take(4), 0) }; plays("Player nach dem Menü") }
        val now = System.currentTimeMillis() / 1000
        ui { vm.addReminder(live[5], XtreamClient.EpgEntry("Testsendung", now + 50, now + 1800), "Testsender") }
        pause(18_000)
        shot("13-player-erinnerung")
        ui { vm.state.value.reminders.forEach { vm.removeReminder(it.id) } }

        say("== Umschalten")
        control("reset=1")
        key(KeyEvent.VK_DOWN, times = 3, gap = 150)
        pause(3_000)
        plays("nach schnellem Umschalten")
        streams().let { (open, total, most) -> check(total <= 2 && most <= 2, "3× ▼ schnell hintereinander: $total neue Verbindung(en), höchstens $most gleichzeitig, offen $open") }

        say("== Anbieter trennt die Verbindung")
        control("reset=1"); control("cut=1")
        check(until(20) { streams().second >= 1 }, "verbindet nach einem Abbruch von selbst neu")
        plays("nach dem Abbruch")

        say("== Vollbild")
        ui { player.toggleFullscreen() }
        plays("Vollbild", full = true)
        robot.mouseMove(screen.x + screen.width - 3, screen.y + screen.height / 2)
        pause(4_000)
        shot("14-vollbild")
        ui { vm.addReminder(live[6], XtreamClient.EpgEntry("Zweite Sendung", now + 60, now + 1800), "Testsender") }
        ui { vm.addReminder(live[7], XtreamClient.EpgEntry("Dritte Sendung", System.currentTimeMillis() / 1000 + 50, now + 1800), "Testsender") }
        pause(18_000)
        shot("15-vollbild-erinnerung")
        ui { vm.state.value.reminders.forEach { vm.removeReminder(it.id) } }
        key(KeyEvent.VK_ESCAPE)
        check(until(5) { read { !player.fullscreen } }, "Esc beendet das Vollbild")
        if (read { player.fullscreen }) ui { player.fullscreen = false }
        plays("nach dem Vollbild")

        say("== Zurück")
        key(KeyEvent.VK_ESCAPE)
        pause(2_500)
        shot("16-zurueck")
        say("  Player offen: ${read { player.session != null }} · Verbindungen offen: ${streams().first}")
        ui { player.close() }
        check(until(8) { streams().first == 0 }, "geschlossen: Verbindung zum Anbieter ist frei (offen: ${streams().first})")
        robot.mouseMove(at(600, 151).first, at(600, 151).second)
        pause(1_000)
        val diff = changed(before, grab(window.bounds))
        check(diff < 0.03, "danach steht wieder dieselbe Gruppe da (%.1f %% anders)".format(diff * 100))
        shot("17-wieder-da")
        say("Maus: ${MouseInfo.getPointerInfo()?.location} · Schirme: ${Toolkit.getDefaultToolkit().screenSize}")
        say(if (failed) "== Ergebnis: FEHLER" else "== Ergebnis: OK")
    }
}
