package at.streamdock.desktop

import at.streamdock.app.data.PlaylistConfig
import at.streamdock.app.data.XtreamClient
import at.streamdock.app.ui.AppViewModel
import at.streamdock.core.MediaKind
import kotlinx.coroutines.runBlocking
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
        guide()
        PcHook.ready = { vm, player, window ->
            Thread({
                val run = PcRun(out, vm, player, window)
                Thread({ Thread.sleep(24 * 60_000L); run.stuck(); exitProcess(2) }, "pc-test-zeit").apply { isDaemon = true }.start()
                try { run.all() } catch (e: Throwable) { run.bad("Test abgebrochen: " + e.stackTraceToString().take(3000)) }
                exitProcess(if (run.failed) 1 else 0)
            }, "pc-test").start()
        }
        main()
    }

    /** Programm, wie es sonst vom eigenen Server kommt: 40 Stunden für alle Testsender. */
    private fun guide() {
        val from = System.currentTimeMillis() / 1000 / 1800 * 1800 - 7200
        val titles = listOf("Zeit im Bild", "Universum: Die Alpen von oben – Leben zwischen Fels und Eis", "Tatort", "Sport am Sonntag", "Wetter", "Der Bergdoktor", "Kulturmontag")
        val items = (0 until 60).map { n ->
            var a = from
            val list = generateSequence(n) { it + 1 }.map { k -> val b = a + (15 + 15 * (k % 6)) * 60L; "[$a,$b,\"${titles[k % 7]}\"]".also { a = b } }.takeWhile { a < from + 40 * 3600 }
            """{"s":"testanbieter","i":"${100000 + n}","p":[${list.joinToString(",")}]}"""
        }
        File(appDir(), "epg.json").writeText("""{"generatedAt":$from,"items":[${items.joinToString(",")}]}""")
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

    /** Zeit abgelaufen: Woran hängt die Oberfläche? */
    fun stuck() {
        bad("Zeit abgelaufen")
        Thread.getAllStackTraces().filterKeys { it.name.startsWith("AWT-EventQueue") || it.name.startsWith("mpv") || it.name == "pc-test" }
            .forEach { (t, st) -> say("  ${t.name} (${t.state})\n" + st.take(25).joinToString("\n") { "      $it" }) }
    }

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
    private fun remind(c: Int, title: String) = ui {
        val now = System.currentTimeMillis() / 1000
        vm.addReminder(vm.state.value.categories[MediaKind.LIVE].orEmpty().first().items[c], XtreamClient.EpgEntry(title, now + 45, now + 1800), "Testsender")
    }
    private fun forgetReminders() = ui { vm.state.value.reminders.forEach { vm.removeReminder(it.id) } }

    // ------------------------------------------------ Bildschirm, Maus, Tasten
    private val screen: Rectangle get() = window.graphicsConfiguration.bounds
    /** Inhalt des Hauptfensters (ohne Titelleiste) am Bildschirm. */
    private val content: Rectangle get() = (window as RootPaneContainer).contentPane.let { Rectangle(it.locationOnScreen, it.size) }
    private fun grab(r: Rectangle = screen): BufferedImage = robot.createScreenCapture(r)
    private fun shot(name: String): BufferedImage = grab().also { ImageIO.write(it, "png", File(out, "$name.png")) }
    /** Stelle im Fenster ab der linken oberen Ecke des Inhalts, negativ = von rechts bzw. unten. */
    private fun at(x: Int, y: Int): Pair<Int, Int> = content.let { c -> (c.x + if (x < 0) c.width + x else x) to (c.y + if (y < 0) c.height + y else y) }
    private fun click(x: Int, y: Int, times: Int = 1) {
        val (sx, sy) = at(x, y)
        robot.mouseMove(sx, sy); pause(200)
        repeat(times) { robot.mousePress(InputEvent.BUTTON1_DOWN_MASK); pause(50); robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK); pause(90) }
        pause(450)
    }
    private fun key(code: Int, times: Int = 1, gap: Long = 120) = repeat(times) {
        robot.keyPress(code); pause(40); robot.keyRelease(code); pause(gap)
    }

    /** Fernsehbild (Testbild: bunt und hell) in diesem Ausschnitt? */
    private fun picture(i: BufferedImage): Boolean {
        val colors = HashSet<Int>()
        var bright = 0; var n = 0
        for (y in 0 until i.height step 4) for (x in 0 until i.width step 4) {
            val p = i.getRGB(x, y); val r = p shr 16 and 255; val g = p shr 8 and 255; val b = p and 255
            colors += (r shr 6 shl 4) or (g shr 6 shl 2) or (b shr 6); n++
            if (maxOf(r, g, b) > 90) bright++
        }
        return bright > n * 0.4 && colors.size >= 8
    }
    /** Ist der hellblaue Knopf einer Frage in dem Streifen ab dieser Höhe zu sehen? */
    private fun button(i: BufferedImage, y: Int): Boolean {
        val from = y - screen.y
        var n = 0
        for (yy in from until minOf(i.height, from + 75)) for (x in 0 until i.width) {
            val p = i.getRGB(x, yy)
            if (abs((p shr 16 and 255) - 0x4F) < 30 && abs((p shr 8 and 255) - 0xC3) < 30 && abs((p and 255) - 0xF7) < 30) n++
        }
        return n > 1_500
    }
    private fun changed(a: BufferedImage, b: BufferedImage): Double {
        var d = 0; var n = 0
        for (y in 0 until minOf(a.height, b.height) step 3) for (x in 0 until minOf(a.width, b.width) step 3) {
            val p = a.getRGB(x, y); val q = b.getRGB(x, y); n++
            if (abs((p shr 16 and 255) - (q shr 16 and 255)) > 40 || abs((p shr 8 and 255) - (q shr 8 and 255)) > 40 || abs((p and 255) - (q and 255)) > 40) d++
        }
        return d.toDouble() / n
    }
    /** Mitte des Bildes: im Fenster neben der Seitenleiste, im Vollbild, klein unten links. */
    private fun videoArea(): Rectangle {
        if (read { player.fullscreen }) return Rectangle(screen.x + screen.width / 2 - 200, screen.y + screen.height / 2 - 110, 400, 220)
        if (read { player.popup }) return content.let { Rectangle(it.x + it.width / 2 - 100, it.y + it.height / 2 - 75, 200, 110) }
        if (read { player.mini }) return at(20, -108).let { (x, y) -> Rectangle(x, y, 168, 92) }
        val side = if (read { player.showList }) 330 else 0
        val (x, y) = at(0, 64); val (r, b) = at(-1, -1)
        return Rectangle((x + r - side) / 2 - 200, (y + b) / 2 - 110, 400, 220)
    }
    private fun plays(what: String, seconds: Int = 25): Boolean {
        val area = videoArea()
        val seen = until(seconds) { picture(grab(area)) }
        val moving = seen && until(8) { val a = grab(area); pause(900); changed(a, grab(area)) > 0.002 }
        check(moving, "$what: Bild ist zu sehen und läuft" + if (seen && !moving) " – Bild steht" else if (!seen) " – kein Bild" else "")
        return moving
    }

    // ------------------------------------------------ Ablauf
    fun all() {
        say("System: ${System.getProperty("os.name")} ${System.getProperty("os.version")} · Java ${System.getProperty("java.version")} · Schirm ${screen.width}×${screen.height}" +
            " · Fenster ${window.bounds.let { "${it.width}×${it.height} bei ${it.x},${it.y}" }} · ${MpvLib.versionText}")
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
        // Nur einzelne Teile: -Dnur=archiv,aufnahme
        System.getProperty("nur")?.split(',')?.let { only ->
            if ("archiv" in only) archive(live)
            if ("aufnahme" in only) recording(live)
            if ("letzter" in only) { ui { vm.play(live, 0) }; plays("Sender 1"); lastChannel() }
            say(if (failed) "== Ergebnis: FEHLER" else "== Ergebnis: OK")
            return
        }
        areas()
        val before = group(live)
        if (inWindow()) {
            zapping()
            lastChannel()
            popup()
            fullscreen()
            small(before)
            numbers(live)
        }
        films()
        episodes()
        archive(live)
        recording(live)
        whileMinimized()
        secondStart()
        say("Maus: ${MouseInfo.getPointerInfo()?.location} · Schirme: ${Toolkit.getDefaultToolkit().screenSize}")
        say(if (failed) "== Ergebnis: FEHLER" else "== Ergebnis: OK")
    }

    private fun areas() {
        say("== Bereiche")
        ui { vm.dismissNotice() }
        for ((s, name) in listOf(Screen.LIVE to "03-live", Screen.GUIDE to "04-programm", Screen.MOVIES to "05-filme", Screen.SERIES to "06-serien",
            Screen.SEARCH to "07-suche", Screen.SETTINGS to "08-einstellungen", Screen.RECORDINGS to "08b-aufnahmen", Screen.FAVORITES to "09-favoriten")) {
            if (s == Screen.SEARCH) Shots.query.value = "de"
            Shots.screen.value = s
            pause(2_500)
            shot(name)
            if (s == Screen.GUIDE) { click(335, 207); pause(1_500); shot("04b-programm-abend") }          // „Morgen 20:15“
        }
    }

    private fun group(live: List<at.streamdock.core.IndexedChannel>): BufferedImage {
        say("== Gruppe wählen, Sender abspielen")
        click(200, 151)                                                   // zweite Gruppe in der Seitenliste
        pause(800)
        robot.mouseMove(at(-3, -3).first, at(-3, -3).second)
        pause(500)
        val before = grab(content)
        ImageIO.write(before, "png", File(out, "10-gruppe.png"))
        control("reset=1")
        click(600, 151)                                                   // erster oder zweiter Sender der Gruppe
        check(until(5) { read { player.session != null } }, "Klick auf einen Sender öffnet den Player")
        if (read { player.session == null }) ui { vm.play(live.take(4), 0) }
        return before
    }

    private fun inWindow(): Boolean {
        val good = plays("Player im Fenster")
        shot("11-player")
        if (!good) return false
        streams().let { check(it.first == 1 && it.second == 1, "eine Verbindung zum Anbieter (offen: ${it.first}, insgesamt ${it.second})") }

        say("== Favoriten und Hinweis neben dem Bild")
        click(if (read { content.width } < 1_100) -280 else -382, 31)     // Stern = zu Favoriten
        check(until(3) { read { player.showList && player.panel == "fav" } }, "Stern öffnet die Auswahl der Gruppe neben dem Bild")
        // Von unten nach oben suchen (Höhe je nach Schrift und Programm im Kopf): darunter liegt nur ein Knopf, der leer nichts tut
        val typing = (430 downTo 330 step 20).any { y -> click(-165, y); until(1) { read { player.typing } } }
        check(typing, "Feld „Neue Gruppe“ nimmt den Klick an")
        if (typing) {
            key(KeyEvent.VK_F); key(KeyEvent.VK_M)
            pause(400)
            check(read { !player.fullscreen && !player.muted }, "Tippen im Feld löst keine Player-Tasten aus")
        }
        shot("12-player-favoriten")
        key(KeyEvent.VK_ESCAPE)
        check(until(3) { read { player.panel == "channels" && player.session != null } }, "Esc schließt nur die Auswahl")
        remind(5, "Testsendung")
        check(until(25) { read { player.question != null } }, "fällige Erinnerung fragt neben dem Bild")
        pause(800)
        check(button(shot("13-player-erinnerung"), at(0, 64).second), "Frage ist zu sehen")
        plays("neben der Frage")
        click(-78, 95)
        check(until(3) { read { player.question == null } }, "„Hier bleiben“ schließt die Frage")
        check(read { vm.state.value.reminders.isEmpty() }, "damit ist die Erinnerung erledigt")
        ui { player.question = null }
        forgetReminders()
        return true
    }

    private fun zapping() {
        say("== Umschalten")
        control("reset=1")
        val start = read { player.index }
        key(KeyEvent.VK_DOWN, times = 3, gap = 150)
        check(until(3) { read { player.index } == (start + 3) % 4 }, "3× ▼ geht drei Sender weiter")
        pause(3_000)
        plays("nach schnellem Umschalten")
        streams().let { (open, total, most) -> check(total == 1 && most <= 2, "dabei nur $total neue Verbindung(en), höchstens $most gleichzeitig, offen $open") }

        say("== Anbieter trennt die Verbindung")
        control("reset=1"); control("cut=1")
        check(until(20) { streams().second >= 1 }, "verbindet nach einem Abbruch von selbst neu")
        plays("nach dem Abbruch")

        say("== Anbieter länger gestört")
        control("bad=1"); control("cut=1")
        check(until(40) { read { player.message?.startsWith("Stream nicht erreichbar") == true } }, "sagt, dass er es wieder versucht (${read { player.message }})")
        shot("13b-gestoert")
        pause(6_000)                                                      // inzwischen sind die Pausen länger
        until(20) { read { player.message?.startsWith("Stream nicht erreichbar") == true } }
        control("reset=1"); control("bad=0")
        ui { player.retryNow() }
        check(until(4) { streams().second >= 1 }, "Fenster wieder vorne: versucht es sofort")
        plays("nach der Störung")
    }

    /** Vollbild ein und aus; [inside] = was im Vollbild noch geprüft wird. */
    private fun fullscreenRound(name: String, inside: () -> Unit) {
        val old = read { window.bounds }
        control("reset=1")
        if (mac) ui { player.toggleFullscreen() } else { key(KeyEvent.VK_F); if (!until(3) { read { player.fullscreen } }) { bad("Taste F: kein Vollbild"); ui { player.toggleFullscreen() } } }
        pause(3_000)
        plays("Vollbild")
        if (!mac) read { content }.let { check(it == screen, "über den ganzen Bildschirm (${it.width}×${it.height} bei ${it.x},${it.y})") }
        robot.mouseMove(screen.x + screen.width - 3, screen.y + screen.height / 2)
        pause(4_000)
        shot(name)
        inside()
        key(KeyEvent.VK_ESCAPE)
        check(until(5) { read { !player.fullscreen } }, "Esc beendet das Vollbild")
        if (read { player.fullscreen }) ui { player.fullscreen = false }
        pause(2_500)
        plays("nach dem Vollbild")
        val now = read { window.bounds }
        check(abs(now.width - old.width) < 4 && abs(now.height - old.height) < 4 && (mac || read { window.insets.top > 0 }),
            "Fenster wieder wie vorher (${now.width}×${now.height} bei ${now.x},${now.y}, vorher ${old.width}×${old.height} bei ${old.x},${old.y})")
        check(streams().second == 0, "ohne neue Verbindung (${streams().second})")
    }

    private fun fullscreen() {
        say("== Vollbild")
        fullscreenRound("14-vollbild") {
            remind(6, "Zweite Sendung")
            check(until(25) { read { player.question != null } }, "Erinnerung im Vollbild")
            pause(800)
            check(button(shot("15-vollbild-erinnerung"), screen.y), "Frage ist zu sehen")
            plays("Vollbild mit Frage")
            ui { player.question = null }
            forgetReminders()
        }
        if (mac) return
        val frame = window as java.awt.Frame
        val big = read { frame.extendedState and java.awt.Frame.MAXIMIZED_BOTH != 0 }
        say("== Vollbild aus einem ${if (big) "nicht maximierten" else "maximierten"} Fenster")
        ui { frame.extendedState = if (big) java.awt.Frame.NORMAL else java.awt.Frame.MAXIMIZED_BOTH }
        pause(1_500)
        fullscreenRound("15b-vollbild") {}
        ui { frame.extendedState = if (big) java.awt.Frame.MAXIMIZED_BOTH else java.awt.Frame.NORMAL }
        pause(1_500)
    }

    private fun small(before: BufferedImage) {
        say("== Zurück: klein weiter")
        control("reset=1")
        key(KeyEvent.VK_ESCAPE)
        check(until(3) { read { player.mini } }, "Esc: läuft klein weiter")
        if (read { player.session == null }) return
        if (read { !player.mini }) ui { player.back() }
        pause(1_000)
        robot.mouseMove(at(-3, 3).first, at(-3, 3).second)
        plays("kleines Bild")
        shot("16-klein")
        check(streams().second == 0, "ohne neue Verbindung (${streams().second})")
        ui { vm.dismissNotice() }                                          // „Erinnerung gesetzt …“ schöbe alles nach unten
        pause(500)
        val top = { i: BufferedImage -> i.getSubimage(0, 0, i.width, i.height - 140) }
        changed(top(before), top(grab(content))).let { check(it < 0.02, "darüber dieselbe Gruppe wie vorher (%.1f %% anders)".format(it * 100)) }

        Shots.screen.value = Screen.SEARCH
        pause(1_500)
        click(400, 100)                                                   // Suchfeld
        key(KeyEvent.VK_F); key(KeyEvent.VK_M); key(KeyEvent.VK_A)
        pause(1_500)
        check(read { !player.fullscreen && !player.muted && player.mini }, "Suchen, während das kleine Bild läuft: Tasten gehen ins Suchfeld")
        plays("kleines Bild beim Suchen")
        shot("17-klein-suche")
        click(100, -60)
        check(until(3) { read { !player.mini && player.session != null } }, "Klick auf das kleine Bild macht es wieder groß")
        if (read { player.mini }) ui { player.enlarge() }
        pause(1_000)
        plays("wieder groß")
        shot("18-wieder-gross")
        check(streams().second == 0, "alles mit derselben Verbindung (${streams().second} neue)")

        Shots.screen.value = Screen.FAVORITES
        key(KeyEvent.VK_ESCAPE)
        until(3) { read { player.mini } }
        pause(800)
        click(-36, -62)                                                   // ✕ beim kleinen Bild
        check(until(3) { read { player.session == null } }, "✕ beendet das kleine Bild")
        ui { player.close() }
        check(until(8) { streams().first == 0 }, "geschlossen: Verbindung zum Anbieter ist frei (offen: ${streams().first})")
        robot.mouseMove(at(-3, -3).first, at(-3, -3).second)
        pause(1_500)
        changed(before, grab(content)).let { check(it < 0.03, "danach steht wieder dieselbe Gruppe da (%.1f %% anders)".format(it * 100)) }
        shot("19-wieder-da")
        Shots.screen.value = Screen.LIVE
        pause(1_500)
        shot("19b-live-zuletzt-gesehen")
    }

    // Am Mac bleibt Java hängen, wenn ein Programm sein maximiertes Fenster selbst verkleinert (der gelbe Knopf geht)
    private fun minimize() = !mac && true.also { val f = window as java.awt.Frame; ui { f.extendedState = f.extendedState or java.awt.Frame.ICONIFIED }; pause(1_000) }
    private fun restored(seconds: Int) = until(seconds) { read { (window as java.awt.Frame).extendedState and java.awt.Frame.ICONIFIED == 0 } }

    private fun lastChannel() {
        say("== Letzter Sender")
        fun now() = read { player.current?.streamId }
        pause(13_000)                                                     // gezählt wird, was länger als 10 s läuft
        val a = now()
        key(KeyEvent.VK_DOWN)
        until(5) { now() != a }
        pause(14_000)
        val b = now()
        control("reset=1")
        key(KeyEvent.VK_RIGHT)
        check(until(5) { now() == a } && a != b, "→ springt zum letzten Sender")
        pause(1_500)
        plays("letzter Sender")
        check(streams().second == 1, "dabei nur eine neue Verbindung (${streams().second})")
        key(KeyEvent.VK_RIGHT)
        check(until(5) { now() == b }, "nochmal → wieder zurück")
        check(vm.recentChannels().take(2).map { it.channel.streamId }.toSet() == setOf(a, b), "beide stehen unter „Zuletzt gesehen“")
        plays("wieder zurück")
        // In einen dritten nur kurz hineingeschaut: → zurück und → wieder hin
        key(KeyEvent.VK_DOWN)
        check(until(5) { now() != b } && now() != a, "weiter zum nächsten Sender")
        val c = now()
        pause(4_000)
        key(KeyEvent.VK_RIGHT)
        check(until(5) { now() == b }, "nur kurz hineingeschaut: → zurück")
        pause(3_000)
        key(KeyEvent.VK_RIGHT)
        check(until(5) { now() == c }, "→ wieder hin")
        plays("nach kurzem Hineinschauen")
        pause(1_500)
        shot("letzter-sender")                                            // mit dem Hinweis „→ zurück zu …“
    }

    private fun numbers(live: List<at.streamdock.core.IndexedChannel>) {
        say("== Sendernummer mit den Zifferntasten")
        fun now() = read { player.index + 1 }
        ui { vm.play(live, 0) }
        if (!plays("Sender 1 von ${live.size}")) { ui { player.close() }; return }
        key(KeyEvent.VK_3)
        check(until(5) { now() == 3 }, "3: dritter Sender (${now()})")
        if (live.size >= 12) {
            key(KeyEvent.VK_1); key(KeyEvent.VK_2)
            check(until(5) { now() == 12 }, "1 und 2: zwölfter Sender (${now()})")
        }
        key(KeyEvent.VK_5); key(KeyEvent.VK_ENTER)
        check(until(2) { now() == 5 } && read { player.showList }, "5 und Enter: gleich hin (${now()})")
        pause(1_500)
        "${live.size + 1}".forEach { key(KeyEvent.VK_0 + (it - '0')) }
        pause(2_600)
        check(now() == 5, "${live.size + 1} gibt es nicht: Sender bleibt (${now()})")
        // Klick ins Bild: Unter Windows gehen die Tasten danach an mpv statt an die App
        val v = videoArea()
        robot.mouseMove(v.x + v.width / 2, v.y + v.height / 2); pause(200)
        robot.mousePress(InputEvent.BUTTON1_DOWN_MASK); pause(50); robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK); pause(900)
        key(KeyEvent.VK_Q)
        pause(2_000)
        plays("nach einem Klick ins Bild und Q")
        key(KeyEvent.VK_2)
        check(until(5) { now() == 2 }, "Ziffern gehen auch dann (${now()})")

        say("== Einschlaf-Timer")
        ui { player.panel = "av"; player.showList = true; player.sleepIn(30) }
        pause(2_500)
        check(read { player.sleepLeft } == 30, "endet in ${read { player.sleepLeft }} Min.")
        shot("19c-einschlaf-timer")
        ui { player.sleepSeconds(8) }
        pause(3_500)
        shot("19d-gleich-schluss")
        check(until(12) { read { player.session == null } }, "Zeit um: Wiedergabe endet von selbst")
        ui { player.close() }
        check(until(8) { streams().first == 0 }, "Verbindung zum Anbieter ist frei")
    }

    private fun popup() {
        say("== Kleines Fenster im Vordergrund")
        fun size() = read { window.bounds }.let { "${it.width}×${it.height} bei ${it.x},${it.y}" }
        val before = size()
        control("reset=1")
        key(KeyEvent.VK_P)
        check(until(6) { read { window.isAlwaysOnTop && window.width < 600 } }, "kleines Fenster, bleibt vorne (${size()})")
        pause(1_500)
        plays("kleines Fenster")
        shot("15b-kleines-fenster")
        key(KeyEvent.VK_ESCAPE)
        check(until(6) { read { !window.isAlwaysOnTop } && size() == before }, "Esc: Fenster wieder wie vorher (${size()}, vorher $before)")
        pause(1_000)
        plays("wieder normal")
        check(streams().second == 0, "ohne neue Verbindung (${streams().second})")
    }

    private fun whileMinimized() {
        if (!minimize()) return
        say("== Erinnerung, während das Fenster verkleinert ist")
        remind(0, "Abendfilm")
        check(restored(25), "Fenster kommt von selbst wieder")
        pause(1_500)
        shot("25b-erinnerung-verkleinert")
        key(KeyEvent.VK_ESCAPE)
        forgetReminders()
    }

    private fun secondStart() {
        say("== Noch einmal starten")
        val small = minimize()
        val p = ProcessBuilder(ProcessHandle.current().info().command().orElse("java"), "at.streamdock.desktop.MainKt").apply {
            environment()["CLASSPATH"] = System.getProperty("java.class.path")
            redirectErrorStream(true); redirectOutput(File(out, "zweiter-start.txt"))
        }.start()
        check(p.waitFor(20, java.util.concurrent.TimeUnit.SECONDS) && p.exitValue() == 0, "zweiter Start beendet sich von selbst")
        p.destroyForcibly()
        if (small) check(restored(5), "stattdessen kommt das offene Fenster wieder")
        pause(1_000)
        shot("26-zweiter-start")
    }

    private fun films() {
        say("== Film: weiterschauen")
        val film = vm.state.value.categories[MediaKind.MOVIE].orEmpty().first().items.first()
        ui { vm.play(listOf(film), 0) }
        check(until(20) { (read { player.position } ?: 0.0) > 1 }, "Film läuft")
        repeat(3) { key(KeyEvent.VK_DOWN); pause(1_200) }                 // je 1 min vor
        check(until(10) { (read { player.position } ?: 0.0) > 175 }, "▼ springt je 1 Minute vor (${read { player.position }?.toInt()} s)")
        plays("Film nach dem Spulen")
        shot("20-film")
        key(KeyEvent.VK_ESCAPE)
        check(until(5) { read { player.session == null } }, "Esc beendet einen Film (kein kleines Bild)")
        ui { player.close() }
        val noted = vm.positions.value[vm.resumeKey(film)]
        check((noted?.pos ?: 0L) > 170L && noted?.done == false, "Stelle gemerkt (${noted?.pos} von ${noted?.dur} s)")
        Shots.screen.value = Screen.MOVIES
        pause(2_500)
        check(vm.resumeItems(MediaKind.MOVIE).map { it.channel.uid } == listOf(film.channel.uid), "steht unter „Weiterschauen“")
        shot("21-filme-weiterschauen")
        // Rechtsklick auf das erste Plakat, zweiter Eintrag: „Infos zum Film“
        val (px, py) = at(470, 260)
        val before = grab(content)
        robot.mouseMove(px, py); pause(300)
        robot.mousePress(InputEvent.BUTTON3_DOWN_MASK); pause(60); robot.mouseRelease(InputEvent.BUTTON3_DOWN_MASK); pause(900)
        shot("21b-film-menue")
        robot.mouseMove(px + 40, py + 56); pause(200)
        robot.mousePress(InputEvent.BUTTON1_DOWN_MASK); pause(60); robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK); pause(2_500)
        shot("21c-film-infos")
        check(read { player.session == null } && changed(before, grab(content)) > 0.02, "Infos zum Film gehen auf")
        key(KeyEvent.VK_ESCAPE)
        pause(900)
        check(changed(before, grab(content)) < 0.01, "Esc schließt sie")
        control("reset=1")
        ui { vm.play(listOf(film), 0) }
        check(until(20) { (read { player.position } ?: 0.0) > 165 }, "geht dort weiter (${read { player.position }?.toInt()} s)")
        pause(1_500)
        shot("22-film-weiter")
        key(KeyEvent.VK_HOME)
        check(until(10) { (read { player.position } ?: 999.0) < 30 }, "Pos1: von vorn (${read { player.position }?.toInt()} s)")
        ui { player.close() }
        check(until(8) { streams().first == 0 }, "Film zu: Verbindung ist frei")
    }

    private fun episodes() {
        say("== Serie: Folgen hintereinander")
        val series = vm.state.value.categories[MediaKind.SERIES].orEmpty().first().items.first()
        ui { vm.play(listOf(series), 0) }
        pause(2_500)
        shot("23-folgen")
        check(read { vm.state.value.openSeries != null && player.session == null }, "Serie zeigt ihre Folgen")
        ui { vm.closeSeries() }
        val list = runBlocking { vm.loadEpisodes(series.channel) }
        check(list.size == 3, "${list.size} Folgen geladen")
        ui { vm.playEpisodes(series.channel, list, 0) }
        check(until(20) { (read { player.position } ?: 0.0) > 1 }, "Folge 1 läuft")
        shot("24-folge")
        if (!until(40) { read { player.index } == 1 && (read { player.position } ?: 0.0) > 1 }) { bad("danach nicht von selbst Folge 2"); shot("24-folge-ende"); ui { player.close() }; return }
        ok("danach von selbst Folge 2")
        check(vm.positions.value[vm.episodeKey(series.channel, list[0])]?.done == true, "Folge 1 gilt als gesehen")
        check(vm.nextEpisode(series.channel, list) == 1, "Folgenliste beginnt bei Folge 2")
        check(until(40) { read { player.index } == 2 && (read { player.position } ?: 0.0) > 1 }, "dann Folge 3")
        check(until(40) { read { player.session == null } }, "nach der letzten zurück in die App")
        ui { player.close() }
        check(vm.resumeItems(MediaKind.SERIES).isEmpty(), "alles gesehen: nicht mehr unter „Weiterschauen“")
        ui { vm.play(listOf(series), 0) }
        pause(2_500)
        shot("25-folgen-gesehen")
        ui { vm.closeSeries() }
        check(until(8) { streams().first == 0 }, "keine Verbindung mehr offen")
    }

    private fun pos(): Double = read { player.position } ?: -1.0

    private fun archive(live: List<at.streamdock.core.IndexedChannel>) {
        say("== Vergangene Sendungen")
        val c = live.first { vm.hasArchive(it) }
        val list = runBlocking { vm.pastShows(c) }
        val now = System.currentTimeMillis() / 1000
        check(list.size > 40 && list.first().running(now) && list.drop(1).none { it.running(now) }, "${list.size} Sendungen, zuoberst die laufende (${list.firstOrNull()?.title})")
        Shots.query.value = c.channel.name
        Shots.screen.value = Screen.SEARCH
        ui { vm.dismissNotice() }
        pause(2_500)
        // Rechtsklick auf den ersten Treffer, vierter Eintrag: „Vergangene Sendungen …“
        val (x, y) = at(700, 225)
        robot.mouseMove(x, y); pause(300)
        robot.mousePress(InputEvent.BUTTON3_DOWN_MASK); pause(60); robot.mouseRelease(InputEvent.BUTTON3_DOWN_MASK); pause(900)
        shot("27-archiv-menue")
        robot.mouseMove(x + 40, y + 120); pause(200)
        robot.mousePress(InputEvent.BUTTON1_DOWN_MASK); pause(60); robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK); pause(2_500)
        shot("27b-archiv-liste")
        key(KeyEvent.VK_ESCAPE); pause(500)

        control("reset=1"); control("archiv=hls")
        ui { vm.playPast(c, list[2]) }
        check(until(20) { pos() > 1 }, "Sendung von vorhin läuft (HLS)")
        plays("gespeicherte Sendung")
        shot("28-archiv-player")
        check(read { player.track?.seekable } == true && read { player.track?.length } == list[2].end - list[2].start + 600, "Länge steht fest, spulen kann der Player selbst")
        val a = pos()
        key(KeyEvent.VK_RIGHT, times = 3, gap = 400)
        check(until(8) { pos() > a + 28 }, "3× → springt 30 s vor (von ${a.toInt()} auf ${pos().toInt()} s)")
        ui { player.seekTo(1200) }
        check(until(10) { pos() in 1195.0..1215.0 }, "direkt zu Minute 20 (${pos().toInt()} s)")
        plays("nach dem Spulen")
        key(KeyEvent.VK_ESCAPE)
        check(until(5) { read { player.session == null } }, "Esc beendet die Sendung")
        ui { player.close() }
        vm.positions.value[vm.pastKey(c, list[2].start)]?.pos.let { check((it ?: 0) > 1_190, "Stelle gemerkt ($it s)") }

        say("== Zeitstempel springen mitten in der Sendung (Sender neu gestartet)")
        control("reset=1"); control("archiv=springt")
        val jumped = { read { player.track?.jumped } == true }
        ui { vm.playPast(c, list[3]) }
        check(until(20) { pos() > 1 }, "läuft")
        ui { player.seekTo(588) }
        check(until(15) { pos() in 586.0..599.0 } && !jumped(), "kurz vor dem Sprung (${pos().toInt()} s)")
        check(until(40) { pos() > 606 } && jumped() && pos() < 640, "im laufenden Bild darüber hinweg: zählt weiter (${pos().toInt()} s)")
        plays("über den Sprung hinweg")
        ui { player.close() }
        until(8) { streams().first == 0 }
        ui { vm.playPast(c, list[4]) }
        check(until(20) { pos() > 1 } && !jumped(), "nächste Sendung läuft")
        ui { player.seekTo(1200) }
        check(until(20) { jumped() && pos() in 1200.5..1230.0 }, "Minute 20, hinter dem Sprung (${pos().toInt()} s)")
        plays("hinter dem Sprung")
        val j = pos()
        key(KeyEvent.VK_RIGHT); pause(300); key(KeyEvent.VK_RIGHT)
        check(until(12) { pos() in j + 18..j + 90 }, "2× → spult vor (von ${j.toInt()} auf ${pos().toInt()} s)")
        plays("noch weiter")
        ui { player.seekTo(30) }
        check(until(12) { pos() in 0.5..50.0 }, "zurück zum Anfang (${pos().toInt()} s)")
        plays("wieder am Anfang")
        ui { player.close() }
        until(8) { streams().first == 0 }

        say("== Anbieter liefert nur einen Strom ohne Spulen")
        control("archiv=ts"); control("reset=1")
        ui { vm.playPast(c, list[3]) }
        check(until(25) { pos() > 1 && read { player.track?.seekable } == false }, "läuft trotzdem (andere Form der Adresse)")
        plays("Strom")
        ui { player.seekTo(605) }
        check(until(12) { read { player.message == null && player.track?.base == 600L } && pos() > 600 }, "Spulen verbindet neu ab der Minute (${pos().toInt()} s)")
        plays("nach dem Spulen im Strom")
        val b = pos()
        key(KeyEvent.VK_LEFT)
        check(until(12) { pos() in 0.0..(b - 5) && read { player.track?.base } == (b.toLong() - 10) / 60 * 60 }, "← geht zurück (von ${b.toInt()} auf ${pos().toInt()} s)")
        until(8) { read { player.message == null } && pos() > 0 }
        shot("29-archiv-strom")
        control("cut=1")
        pause(1_000)
        plays("nach einem Abbruch geht es weiter", 30)
        ui { player.close() }
        until(8) { streams().first == 0 }

        say("== Laufende Sendung von Anfang an")
        // Die Sendungen des Testservers beginnen zur Viertelstunde: In der ersten Minute gibt es noch nichts von Anfang an
        val quarter = System.currentTimeMillis() / 1000 % 900
        if (quarter < 80) pause((80 - quarter) * 1000) else if (quarter > 840) pause((980 - quarter) * 1000)
        control("archiv=hls"); control("reset=1")
        ui { vm.play(live, live.indexOf(c)) }
        plays("live")
        ui { player.fromStart(vm) }
        check(until(20) { read { player.track != null } && pos() in 0.5..60.0 }, "Von Anfang an: beginnt vorne (${pos().toInt()} s)")
        check(read { player.session?.items?.size } == live.size, "Senderliste bleibt")
        plays("von Anfang an")
        shot("30-von-anfang-an")
        ui { player.goLive() }
        check(until(15) { read { player.track == null && player.current?.live == true } }, "Zum Live-Bild")
        plays("wieder live")

        say("== Nicht mehr gespeichert")
        control("archiv=aus")
        ui { vm.playPast(c, list[5]) }
        check(until(25) { read { player.message }?.startsWith("Diese Sendung hat dein Anbieter nicht") == true }, "sagt, dass es sie nicht mehr gibt (${read { player.message }})")
        shot("31-archiv-weg")
        control("archiv=hls")
        ui { player.close() }
        check(until(8) { streams().first == 0 }, "keine Verbindung mehr offen (${streams().first})")
    }

    private fun recording(live: List<at.streamdock.core.IndexedChannel>) {
        if (!Recordings.available) return
        say("== Aufnehmen")
        val folder = File(out, "aufnahmen")
        val r = read { player.recorder }
        read { r.files.changeFolder(folder) }?.let { bad(it) }
        fun files() = folder.listFiles().orEmpty().filter { it.length() > 0 }.sortedBy { it.name }
        control("reset=1")
        ui { vm.play(live, 1) }
        if (!plays("Sender für die Aufnahme")) return
        pause(1_500)
        key(KeyEvent.VK_R)
        check(until(3) { read { r.take != null && r.inPlayer } }, "R beginnt die Aufnahme (${read { r.take?.title }})")
        pause(12_000)
        shot("32-aufnahme")
        check(read { r.bytes } > 1_000_000, "es wird mitgeschrieben (${read { r.bytes } / 1024} KB)")
        plays("Bild läuft dabei weiter")
        check(streams().second == 1, "über dieselbe Verbindung (${streams().second})")
        key(KeyEvent.VK_SPACE)
        pause(800)
        check(!read { player.paused }, "Pause geht dabei nicht")

        key(KeyEvent.VK_DOWN)
        check(until(3) { read { player.question != null } } && read { player.index } == 1, "Umschalten fragt vorher nach")
        pause(700)
        shot("33-aufnahme-frage")
        ui { player.question = null }

        say("== Verbindung reißt während der Aufnahme ab")
        control("cut=1")
        check(until(25) { files().size == 2 && files().last().length() > 100_000 }, "danach geht es in einer zweiten Datei weiter (${files().joinToString { it.name }})")
        plays("nach dem Abbruch")
        pause(3_000)
        key(KeyEvent.VK_R)
        check(until(3) { read { r.take == null } }, "R beendet sie")
        pause(2_500)
        val first = read { r.files.list() }.first()
        check(first.parts.size == 2 && first.bytes > 1_500_000 && first.channel.isNotBlank() && first.at != null, "steht bei den Aufnahmen: ${first.title} · ${first.channel} · ${first.at} · ${Recordings.size(first.bytes)}")

        say("== Player zu, Aufnahme läuft weiter")
        ui { vm.play(live, 2) }
        plays("anderer Sender")
        pause(1_000)
        ui { player.toggleRecord() }
        pause(5_000)
        control("reset=1")
        ui { player.close() }
        check(until(15) { read { r.background && r.bytes > 300_000 } && files().any { it.name.endsWith("(Teil 2).ts") && it.name != first.parts.last().name && it.length() > 200_000 } }, "ohne Bild weiter (${read { r.bytes } / 1024} KB)")
        streams().let { check(it.first == 1 && it.third <= 2, "mit einer Verbindung (offen ${it.first}, höchstens ${it.third})") }
        Shots.screen.value = Screen.RECORDINGS
        pause(2_000)
        shot("34-aufnahmen")

        say("== Sender wieder öffnen: Der Player übernimmt")
        ui { vm.play(live, 2) }
        plays("wieder geöffnet")
        check(until(10) { read { r.inPlayer } && streams().first == 1 }, "eine Verbindung für beides (offen ${streams().first})")
        val before = read { r.bytes }
        check(until(12) { read { r.bytes } > before + 100_000 }, "es wird weiter aufgenommen")
        ui { r.stop(); player.close() }
        check(until(10) { streams().first == 0 }, "beendet: keine Verbindung mehr offen (${streams().first})")

        say("== Aufnahme abspielen")
        pause(1_500)
        ui { player.open(r.files.items(first), 0, emptyMap()) }
        check(until(10) { pos() > 1 }, "Aufnahme läuft")
        plays("Aufnahme")
        shot("35-aufnahme-abspielen")
        ui { player.close() }

        say("== Vorgemerkte Aufnahme")
        ui {
            val t = System.currentTimeMillis() / 1000
            vm.addReminder(live[4], XtreamClient.EpgEntry("Nachtfilm: \"Größe\" / Teil 1?", t + 70, t + 3600), record = true)
        }
        pause(1_000)
        shot("36-vorgemerkt")
        check(until(40) { read { r.take != null && r.background } }, "beginnt von selbst, ohne Player")
        check(until(20) { read { r.bytes } > 300_000 }, "nimmt auf (${read { r.bytes } / 1024} KB)")
        check(vm.state.value.reminders.isEmpty(), "ist dann nicht mehr vorgemerkt")
        check(files().any { it.name.startsWith("Nachtfilm Größe Teil 1") }, "Dateiname ohne verbotene Zeichen (${files().map { it.name }.firstOrNull { it.startsWith("Nacht") }})")
        var gone = false
        ui { player.quit(emptyList()) { gone = true } }
        check(read { player.question != null } && !gone, "Beenden fragt während der Aufnahme nach")
        pause(900)
        shot("37-beenden-frage")
        ui { player.question = null; r.stop() }
        pause(2_500)
        val all = read { r.files.list() }
        shot("38-aufnahmen-liste")
        ui { all.forEach { r.files.delete(it) } }
        check(files().isEmpty(), "Löschen entfernt die Dateien (${files().size} übrig)")
        check(until(8) { streams().first == 0 }, "keine Verbindung mehr offen (${streams().first})")
        folder.deleteRecursively()
    }
}
