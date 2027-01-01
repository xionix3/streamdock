import Vision
import XCTest

/// Bedienungstest am iPhone und iPad (Workflow ios-test.yml) mit nachgemachtem Anbieter (scripts/fake-xtream.py) und
/// Testserver (scripts/test-server.py): anmelden, Sender abspielen, klein weiterlaufen lassen, umschalten, Ton & Bild,
/// Film verlassen und fortsetzen, Folgen einer Serie, alle Bereiche. Jeder Schritt wird fotografiert.
/// Ergebnis im Ordner aus der Umgebung (OUT): log.txt und Bilder. „FEHLER“ im Protokoll = Test nicht bestanden.
final class AppTest: XCTestCase {
    private let app = XCUIApplication()
    private let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
    private let out = ProcessInfo.processInfo.environment["OUT"] ?? "/tmp/ios-test"
    private var pad: Bool { UIDevice.current.userInterfaceIdiom == .pad }
    private var nr = 0
    private var errors = 0

    func testApp() throws {
        continueAfterFailure = true
        try? FileManager.default.createDirectory(atPath: out, withIntermediateDirectories: true)
        FileManager.default.createFile(atPath: out + "/log.txt", contents: nil)

        say("== Startseite")
        app.launchArguments = ["-AppleLanguages", "(de)", "-AppleLocale", "de_AT", "-sdUiTest", "YES"]
        app.launch()
        pause(6)
        shot("willkommen")
        XCUIDevice.shared.orientation = .landscapeLeft
        pause(3)
        shot("willkommen-quer")
        XCUIDevice.shared.orientation = .portrait
        pause(2)

        say("== Anmelden, Favoriten")
        start("favorites")
        check(app.buttons.matching(channel).firstMatch.waitForExistence(timeout: 60), "angemeldet, Favoriten mit Sendern da")
        pause(3)
        shot("favoriten")
        tree("favoriten")

        part("menue", rowMenu)
        part("live", live)
        part("filme", films)
        part("serien", series)
        part("bereiche", areas)
        part("erinnerung", reminder)
        part("hintergrund", background)
        part("archiv", archive)
        say(errors == 0 ? "== Ergebnis: bestanden" : "== Ergebnis: FEHLER (\(errors))")
        XCTAssertEqual(errors, 0)
    }

    // MARK: - Ablauf

    /// Nur einzelne Teile (Branch test/iphone-nur-erinnerung-hintergrund …), sonst alle.
    private let only = (ProcessInfo.processInfo.environment["NUR"] ?? "").components(separatedBy: "iphone-nur-").last!.split(separator: "-").map(String.init)
    private func part(_ name: String, _ run: () -> Void) { if only.isEmpty || only.contains(name) { run() } }

    private func areas() {
        say("== Übrige Bereiche")
        start("guide")
        pause(6)
        shot("programm")
        start("search", ["-sdShotQuery", "de"])
        pause(5)
        shot("suche")
        start("settings")
        pause(3)
        for i in 1...6 { shot("einstellungen-\(i)"); app.swipeUp(); pause(1.5) }
        XCUIDevice.shared.orientation = .landscapeLeft
        start("live")
        pause(3)
        shot("live-quer")
        XCUIDevice.shared.orientation = .portrait
        pause(2)
    }

    /// Eine Sendung ist vorgemerkt: Die App fragt, startet den Sender und fragt nach einem Neustart nicht noch einmal.
    private func reminder() {
        say("== Erinnerung")
        start("live", ["-sdRemind", "YES"])
        _ = until(15) { self.allow() }                     // Mitteilungen erlauben
        check(element("Gleich: Testsendung").waitForExistence(timeout: 45), "Erinnerung fragt")
        shot("erinnerung")
        tap("Jetzt ansehen")
        check(until(25) { self.picture(self.middle) }, "Sender läuft")
        shot("erinnerung-angenommen")
        start("live")
        pause(20)
        check(!element("Testsendung", contains: true).exists && !app.buttons["Schließen"].exists, "beantwortet: fragt nach dem Neustart nicht wieder")
        shot("erinnerung-neustart")
    }

    /// Menü einer Senderzeile: über ⋮ und durch langes Drücken, auch gleich nach dem Scrollen. Darüber gehen Favoriten, Programm …
    private func rowMenu() {
        say("== Menü einer Zeile")
        start("live")
        _ = app.buttons["Menü"].firstMatch.waitForExistence(timeout: 30)
        pause(3)
        let dots = app.buttons.matching(NSPredicate(format: "label == %@", "Menü"))
        func menu(_ how: String, _ open: () -> Void) {
            open()
            let there = wait(5, for: "Zu Favoriten") != nil
            check(there, how)
            shot("menue")
            if !there { tree("menue") }
            tap(at: pad ? CGPoint(x: 150, y: 75) : CGPoint(x: 60, y: 40))
            check(find("Zu Favoriten") == nil, "Tippen daneben schließt es")
        }
        menu("⋮ öffnet das Menü") { tap(dots.element(boundBy: 1), "Menü") }
        menu("lange drücken öffnet es auch") { app.buttons.matching(channel).element(boundBy: 1).press(forDuration: 1.5) }
        scroll()
        menu("⋮ gleich nach dem Scrollen") { tap(dots.element(boundBy: 2), "Menü") }
    }

    private func allow() -> Bool {
        for l in ["Erlauben", "Allow", "OK"] where springboard.buttons[l].exists { springboard.buttons[l].tap(); pause(1); return true }
        return false
    }

    private func live() {
        say("== Live-TV: abspielen")
        start("live")
        let row = app.buttons.matching(channel).firstMatch
        check(row.waitForExistence(timeout: 30), "Senderliste da")
        shot("live")
        tap(row, "erster Sender")
        check(app.buttons["Schließen"].waitForExistence(timeout: 6), "Player offen")
        check(until(25) { self.picture(self.middle) }, "Bild ist zu sehen")
        check(until(8) { self.moving(self.whole) }, "Bild läuft")
        controls()
        shot("player")
        tree("player")

        say("== klein weiter")
        press("Kleines Bild")
        let end = app.buttons["Kleines Bild beenden"]
        if !end.waitForExistence(timeout: 5) { bad("läuft nicht klein weiter"); shot("nicht-klein"); return }
        ok("läuft klein weiter")
        pause(1.5)
        let small = CGRect(x: app.frame.minX + (pad ? 90 : 0) + 14, y: end.frame.midY - 22, width: 80, height: 44)
        shot("klein")
        check(until(6) { self.picture(small) }, "kleines Bild ist zu sehen")
        check(until(8) { self.moving(small) }, "kleines Bild läuft")
        tree("klein")
        // Dafür ist es da: nebenbei einen anderen Sender suchen und antippen
        tap(app.buttons.matching(channel).element(boundBy: 4), "weiter unten in der Liste")
        check(until(6) { self.title(4) || self.title(5) } && !end.exists, "anderer Sender aus der Liste, während es klein läuft")
        check(until(20) { self.picture(self.middle) }, "sein Bild ist zu sehen")
        press("Kleines Bild")
        check(end.waitForExistence(timeout: 5), "wieder klein")

        tap("Suche")
        pause(2)
        shot("klein-suche")
        // Die Tastatur ist offen und verdeckt am iPhone Leiste und kleines Bild: Ein Tipp daneben schließt sie
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.6, dy: 0.45)).tap()
        check(until(4) { !self.app.keyboards.firstMatch.exists }, "Tipp daneben schließt die Tastatur")
        check(end.exists, "läuft beim Wechsel des Bereichs weiter")
        app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: app.frame.width * 0.6, dy: end.frame.midY)).tap()
        check(app.buttons["Schließen"].waitForExistence(timeout: 5) && !end.exists, "Tippen macht es wieder groß")
        check(until(6) { self.picture(self.middle) }, "wieder groß: Bild ist zu sehen")

        say("== Ton & Bild, Senderliste, Wischen")
        press("Ton & Bild")
        pause(1)
        shot("ton-und-bild")
        tap("Bildschirm füllen", starts: true)
        pause(1.5)
        shot("bild-gefuellt")
        tap("Ganz zeigen", starts: true)
        tap("Leiste schließen")
        press("Senderliste")
        pause(1)
        shot("senderliste")
        let shows = NSPredicate(format: "label MATCHES %@", "(?s).*(Zeit im Bild|Universum|Tatort|Sport am Sonntag|Wetter|Bergdoktor|Kulturmontag).*")
        check(app.descendants(matching: .any).matching(shows).count >= 3, "Senderliste zeigt die laufenden Sendungen")
        tap("3  ", starts: true)
        check(until(6) { self.title(3) }, "anderer Sender aus der Liste")
        check(until(20) { self.picture(self.middle) }, "sein Bild ist zu sehen")
        app.swipeUp()
        check(until(6) { self.title(4) }, "nach oben wischen: nächster Sender")
        app.swipeDown()
        check(until(6) { self.title(3) }, "nach unten wischen: voriger Sender")

        say("== Letzter Sender")                         // gezählt wird, was länger als 10 s läuft
        pause(15)
        app.swipeUp()
        check(until(6) { self.title(4) }, "weiter zum nächsten Sender")
        pause(17)
        controls()
        shot("letzter-sender")
        tap("Letzter Sender")
        check(until(6) { self.title(3) }, "Knopf springt zum letzten Sender")
        check(until(20) { self.picture(self.middle) }, "sein Bild ist zu sehen")
        press("Letzter Sender")
        check(until(6) { self.title(4) }, "nochmal: wieder zurück")
        pause(6)
        app.swipeUp()
        check(until(6) { self.title(5) }, "weiter zum nächsten Sender")
        press("Letzter Sender")
        check(until(6) { self.title(4) }, "nur kurz hineingeschaut: zurück")
        press("Letzter Sender")
        check(until(6) { self.title(5) }, "und wieder hin")
        press("Letzter Sender")
        check(until(6) { self.title(4) }, "und wieder zurück")
        pause(6)

        say("== Anruf, Kopfhörer")
        event("anruf")
        check(until(5) { self.held() }, "Anruf hält das Bild an")
        shot("anruf")
        event("anruf-vorbei")
        check(until(8) { !self.held() }, "danach geht es von selbst weiter")
        check(until(15) { self.moving(self.whole) }, "Bild läuft wieder")
        event("kopfhoerer-ab")
        check(until(5) { self.held() }, "Kopfhörer abgezogen: hält an")
        event("anruf")
        event("anruf-vorbei")
        pause(3)
        check(held(), "ein Anruf danach startet es nicht von selbst")
        press("Weiter")
        check(until(15) { !self.held() && self.moving(self.whole) }, "mit „Weiter“ läuft es wieder")

        press("Zu Favoriten")
        pause(1.5)
        shot("zu-favoriten")
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.04)).tap()
        pause(1)
        XCUIDevice.shared.orientation = .landscapeLeft
        pause(3)
        controls()
        shot("player-quer")
        XCUIDevice.shared.orientation = .portrait
        pause(2)

        say("== Einschlaf-Timer")
        press("Ton & Bild")
        pause(1)
        let timer = element("Nach 30 Minuten")
        for _ in 0..<4 where !(timer.exists && timer.isHittable) {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.8, dy: 0.8)).press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.8, dy: 0.3)))
            pause(1)
        }
        tap(timer, "Nach 30 Minuten")
        check(element("Einschlaf-Timer: noch 30", contains: true).waitForExistence(timeout: 4), "Einschlaf-Timer eingestellt")
        shot("einschlaf-timer")
        check(title(4), "Wischen auf der Leiste schaltet nicht um")
        tap("Nach 15 Minuten", starts: true)               // im Test sind das 20 Sekunden
        tap("Leiste schließen")
        check(app.buttons["Schließen"].waitForExistence(timeout: 3), "läuft vorerst weiter")
        pause(4)
        shot("gleich-schluss")
        // Unter dem Player liegende Knöpfe gibt es für XCTest erst wieder, wenn er zu ist
        check(until(40) { self.app.buttons["Suche"].exists && !self.app.buttons["Kleines Bild beenden"].exists }, "Zeit um: Player geht von selbst zu")
        shot("nach-dem-timer")
        start("live")
        pause(3)
        if !pad { tap("Alle", starts: true); pause(1.5) }
        check(element("Zuletzt gesehen").waitForExistence(timeout: 4), "„Zuletzt gesehen“ ist da")
        shot("zuletzt-gesehen")
    }

    private func films() {
        say("== Film: spulen, später dort weiter")
        start("movies")
        let poster = app.buttons.matching(film).firstMatch
        check(poster.waitForExistence(timeout: 30), "Filme da")
        shot("filme")
        if !tap(poster, "erster Film") { return }
        check(until(25) { self.picture(self.middle) }, "Film: Bild ist zu sehen")
        controls()
        shot("film")
        tree("film")
        controls()
        let bar = CGVector(dx: 0, dy: app.frame.height - (pad ? 42 : 44))
        let left = app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: app.frame.width * 0.24, dy: bar.dy))
        left.press(forDuration: 0.15, thenDragTo: app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: app.frame.width * 0.6, dy: bar.dy)))
        pause(4)
        controls()
        shot("film-gespult")
        let at = clock()
        check(at > 90, "ziehen am Balken springt weiter (\(at) s)")
        check(until(8) { self.moving(self.whole) }, "Film läuft nach dem Spulen")
        press("Schließen")
        pause(3)
        start("movies")
        pause(4)
        shot("filme-angefangen")
        if !pad { tap("Alle", starts: true); pause(1.5) }
        check(element("Weiterschauen").waitForExistence(timeout: 4), "„Weiterschauen“ ist da")
        shot("weiterschauen")
        if !tap("Weiterschauen", starts: true) { return }
        pause(1)
        let again = app.buttons.matching(film).firstMatch
        if !again.waitForExistence(timeout: 3) { bad("unter „Weiterschauen“ steht nichts"); return }
        again.press(forDuration: 1.2)
        pause(1.5)
        shot("film-menue")
        tap("Infos zum Film", starts: true)
        check(until(10) { self.element("Handlung von Film", contains: true).exists || self.element("keine Infos", contains: true).exists }, "Infos zum Film")
        shot("film-infos")
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.04)).tap()
        pause(1)
        tap(again, "angefangener Film")
        check(element("Weiter ab").waitForExistence(timeout: 12), "Hinweis „Weiter ab …“")
        check(until(20) { self.picture(self.middle) }, "Bild ist zu sehen")
        controls()
        let now = clock()
        check(now > 60 && now < at + 60, "Film geht dort weiter (\(now) s)")
        shot("film-weiter")
        press("Schließen")
        pause(2)
    }

    private func series() {
        say("== Serie: Folgen nacheinander")
        start("series")
        let poster = app.buttons.matching(film).firstMatch
        check(poster.waitForExistence(timeout: 30), "Serien da")
        shot("serien")
        if !tap(poster, "erste Serie") { return }
        pause(4)
        shot("folgen")
        // Dialoge von Compose meldet XCTest nicht immer: sonst über die Position (Bildschirmmitte)
        let first = element("S1 E1")
        if first.exists { first.tap() } else {
            for y in [0.44, 0.47, 0.50, 0.53] where !app.buttons["Schließen"].exists {
                app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: y)).tap()
                pause(2)
            }
        }
        check(until(20) { self.picture(self.middle) }, "Folge läuft")
        controls()
        shot("folge")
        check(until(40) { self.element("Folge 2", contains: true).exists || self.controlsShow("Folge 2") }, "danach von selbst Folge 2")
        check(until(60) { !self.app.buttons["Schließen"].exists && !self.picture(self.middle) }, "nach der letzten zurück in der App")
        pause(2)
        shot("nach-der-letzten")
        start("series")
        pause(3)
        tap(poster, "erste Serie")
        pause(3)
        shot("folgen-gesehen")
    }

    /// iPhone gesperrt oder eine andere App vorne: Der Ton läuft weiter, und danach ist das Bild gleich wieder da.
    private func background() {
        say("== Andere App vorne")
        start("movies")
        if tap(app.buttons.matching(film).firstMatch, "Film (MKV, über VLC)") { away("VLC") }
        let mp4 = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "EN - Kino Richsterwaldlin")).firstMatch
        start("search", ["-sdShotQuery", "Kino Richsterwaldlin"])
        pause(2)
        if tap(mp4, "Film (MP4, über AVPlayer)") { away("AVPlayer") }
        start("search", ["-sdShotQuery", "Kino Richsterwaldlin", "-sd.playerBackground", "NO"])
        pause(2)
        // Am iPad läuft es dabei als Bild-in-Bild weiter – das hat mit dem Schalter nichts zu tun
        if tap(mp4, "Film (MP4), Ton im Hintergrund aus") { away("AVPlayer, ausgeschaltet", runs: pad) }
        start("movies", ["-sd.playerBackground", "NO"])
        if tap(app.buttons.matching(film).firstMatch, "Film (MKV), Ton im Hintergrund aus") { away("VLC, ausgeschaltet", runs: false) }

        say("== Gesperrt")
        start("live")
        if !tap(app.buttons.matching(channel).firstMatch, "erster Sender") { return }
        check(until(25) { self.picture(self.middle) }, "Sender läuft")
        let device = XCUIDevice.shared, button = NSSelectorFromString("pressLockButton")
        guard device.responds(to: button) else { say("HINWEIS Sperren geht hier nicht"); return }
        _ = device.perform(button)
        pause(12)
        _ = device.perform(button)                         // aufwecken
        pause(2)
        shot("sperrbildschirm")
        device.press(.home)
        pause(2)
        app.activate()
        pause(1.5)
        shot("entsperrt")
        check(until(10) { self.moving(self.whole) }, "gesperrt gewesen: Bild läuft gleich wieder")
        check(!held(), "nicht angehalten")
        press("Schließen")
    }

    /// Vergangene Sendungen: Liste, abspielen und spulen – als HLS (AVPlayer) und als Strom ohne Spulen (VLC); laufende von Anfang an.
    private func archive() {
        /// Zeile eines Senders, von dem es vergangene Sendungen gibt und dessen Programm bekannt ist – am Handy steht oben oft keine
        func stored() -> XCUIElement? {
            _ = app.buttons["Menü"].firstMatch.waitForExistence(timeout: 30)
            pause(3)
            for _ in 0..<9 {
                let top = app.buttons["Mehrere auswählen"].frame.maxY + 8
                let rows = app.buttons.matching(NSPredicate(format: "value CONTAINS %@ AND label CONTAINS %@", "vergangene Sendungen", "Jetzt:")).allElementsBoundByIndex
                if let r = rows.first(where: { $0.frame.minY > top && $0.frame.maxY < app.frame.height - 90 }) { return r }
                scroll()
            }
            bad("kein Sender mit Archiv in der Liste")
            tree("archiv-liste")
            return nil
        }
        func open(_ show: String) -> Bool {
            start("live")
            guard let row = stored() else { return false }
            let y = row.frame.midY
            guard let menu = app.buttons.matching(NSPredicate(format: "label == %@", "Menü")).allElementsBoundByIndex.first(where: { $0.frame.minY < y && $0.frame.maxY > y })
            else { bad("kein Menü an der Zeile"); return false }
            tap(menu, "Menü")
            let entry = wait(6, for: "Vergangene Sendungen")
            shot("archiv-menue")
            guard let entry else { bad("im Menü steht nichts von vergangenen Sendungen"); tree("archiv-menue"); return false }
            tap(at: entry)
            let past = wait(12, for: show)
            shot("archiv-sendungen")
            check(past != nil, "Liste mit „\(show)“")
            guard let past else { tree("archiv-sendungen"); return false }
            tap(at: past)
            return true
        }
        say("== Vergangene Sendung (HLS, über AVPlayer)")
        provider("archiv=hls")
        if open("Vergangenes 95") {
            check(until(30) { self.picture(self.middle) }, "Bild ist zu sehen")
            check(until(10) { self.moving(self.whole) }, "Bild läuft")
            let a = clock2()
            for _ in 0..<3 { press("10 s vor") }
            pause(3)
            let b = clock2()
            check(a >= 0 && b >= a + 25 && b < a + 60, "3 × 10 s vor (\(a) → \(b) s)")
            drag(0.6)
            let c = clock2()
            check(c > 900 && c < 2_100, "ziehen am Balken springt weit nach vorn (\(c) s)")
            check(until(15) { self.moving(self.whole) }, "Bild läuft nach dem Spulen")
            shot("archiv-gespult")
            press("Schließen")
            pause(2)
        }
        say("== Vergangene Sendung (Strom ohne Spulen, über VLC)")
        provider("archiv=ts")
        if open("Vergangenes 94") {
            check(until(45) { self.picture(self.middle) }, "Bild ist zu sehen")
            check(until(10) { self.moving(self.whole) }, "Bild läuft")
            drag(0.5)
            pause(5)
            let c = clock2()
            check(c > 700 && c < 1_900, "Spulen verbindet neu (\(c) s)")
            check(until(25) { self.moving(self.whole) }, "danach läuft es weiter")
            shot("archiv-strom")
            press("Schließen")
            pause(2)
        }
        say("== Laufende Sendung von Anfang an")
        // Die Sendungen des Testservers beginnen zur Viertelstunde: In der ersten Minute gibt es noch nichts von Anfang an
        let quarter = Date().timeIntervalSince1970.truncatingRemainder(dividingBy: 900)
        if quarter < 80 { pause(80 - quarter) } else if quarter > 820 { pause(980 - quarter) }
        provider("archiv=hls")
        start("live")
        if let row = stored(), tap(row, "Sender mit Archiv") {
            check(until(25) { self.picture(self.middle) }, "Sender läuft")
            controls()
            shot("archiv-live")
            press("Sendung von Anfang an")
            check(until(25) { self.controls(); return self.app.buttons["Zum Live-Bild"].exists }, "läuft aus dem Archiv")
            check(until(20) { self.moving(self.whole) }, "Bild läuft")
            let a = clock2()
            check(a >= 0 && a < 90, "beginnt vorne (\(a) s)")
            shot("archiv-von-anfang")
            press("Zum Live-Bild")
            check(until(25) { self.picture(self.middle) } && until(8) { self.controls(); return self.app.buttons["Senderliste"].exists }, "zurück zum laufenden Bild")
            press("Schließen")
        }
    }

    /// Stelle in der Sendung: die erste Zeitangabe, sobald die Steuerung da ist.
    private func clock2() -> Int { controls(); return clock() }

    /// Am Balken unten bis zu diesem Anteil der Breite ziehen.
    private func drag(_ to: Double) {
        controls()
        let y = app.frame.height - (pad ? 42 : 44), zero = app.coordinate(withNormalizedOffset: .zero), a = Double(clock2())
        // Der Balken geht von 24 % bis rund 82 % der Breite; er beginnt dort, wo die Sendung gerade steht
        let from = 0.24 + 0.55 * max(0, a) / 2_400
        zero.withOffset(CGVector(dx: app.frame.width * from, dy: y)).press(forDuration: 0.15, thenDragTo: zero.withOffset(CGVector(dx: app.frame.width * to, dy: y)))
        pause(5)
    }

    /// Verhalten des nachgemachten Anbieters ändern (siehe scripts/fake-xtream.py) – ohne URLSession, die unverschlüsselt nicht darf.
    private func provider(_ query: String) {
        let s = socket(AF_INET, SOCK_STREAM, 0)
        var a = sockaddr_in()
        a.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        a.sin_family = sa_family_t(AF_INET)
        a.sin_port = in_port_t(8080).bigEndian
        a.sin_addr.s_addr = inet_addr("127.0.0.1")
        let open = withUnsafePointer(to: &a) { $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { connect(s, $0, socklen_t(MemoryLayout<sockaddr_in>.size)) } }
        guard open == 0 else { bad("Anbieter nicht erreichbar"); return }
        let request = Array("GET /control?\(query) HTTP/1.0\r\n\r\n".utf8)
        send(s, request, request.count, 0)
        var answer = [UInt8](repeating: 0, count: 500)
        recv(s, &answer, 500, 0)
        close(s)
    }

    private func away(_ what: String, runs: Bool = true) {
        check(until(25) { self.picture(self.middle) }, "\(what): Film läuft")
        check(!app.keyboards.firstMatch.exists, "\(what): keine Tastatur über dem Bild")
        pause(2)
        controls()
        let a = clock()
        XCUIDevice.shared.press(.home)
        pause(10)
        let name = what.replacingOccurrences(of: ", ", with: "-")
        shot("weg-\(name)")
        pause(9)
        app.activate()
        pause(1)
        controls()
        let b = clock()
        if runs { check(a >= 0 && b >= a + 19, "\(what): Ton läuft ohne die App weiter (\(a) → \(b) s)") }
        else { check(a >= 0 && b >= a && b < a + 15, "\(what): hält so lange an (\(a) → \(b) s)") }
        check(until(10) { self.moving(self.whole) }, "\(what): danach läuft das Bild gleich wieder")
        check(!app.keyboards.firstMatch.exists, "\(what): auch dann keine Tastatur")
        shot("zurueck-\(name)")
        press("Schließen")
        pause(2)
    }

    // MARK: - Hilfen

    // Die Beschriftung einer Zeile enthält alle ihre Texte untereinander
    private var channel: NSPredicate { NSPredicate(format: "label MATCHES %@", "(?s)([A-Z0-9?]{1,2}\\n)?[A-Z]{2}: .*") }
    private var film: NSPredicate { NSPredicate(format: "label MATCHES %@", "(?s)([A-Z0-9?]{1,2}\\n)?[A-Z]{2} - .*") }
    private var middle: CGRect { CGRect(x: app.frame.midX - 90, y: app.frame.midY - 40, width: 180, height: 80) }
    /// Das ganze Bild (16:9) – in der Mitte allein bewegt sich beim Testbild manchmal sekundenlang nichts
    private var whole: CGRect {
        let w = min(app.frame.width, app.frame.height * 16 / 9), h = w * 9 / 16
        return CGRect(x: app.frame.midX - w / 2 + 2, y: app.frame.midY - h / 2 + 2, width: w - 4, height: h - 4)
    }

    private func start(_ screen: String, _ more: [String] = []) {
        app.terminate()
        app.launchArguments = ["-AppleLanguages", "(de)", "-AppleLocale", "de_AT", "-sdUiTest", "YES", "-sdShotScreen", screen,
                               "-sdLogin", "http://127.0.0.1:8787|test|testtest"] + more
        app.launch()
        pause(3)
        for l in ["Erlauben", "Allow", "OK"] where springboard.buttons[l].exists { springboard.buttons[l].tap(); pause(1) }
    }

    private func say(_ s: String) {
        print("APPTEST: \(s)")
        if let h = FileHandle(forWritingAtPath: out + "/log.txt") { h.seekToEndOfFile(); h.write((s + "\n").data(using: .utf8)!); h.closeFile() }
    }
    private func ok(_ s: String) { say("OK     " + s) }
    private func bad(_ s: String) { errors += 1; say("FEHLER " + s) }
    private func check(_ good: Bool, _ s: String) { good ? ok(s) : bad(s) }
    private func pause(_ seconds: Double) { Thread.sleep(forTimeInterval: seconds) }
    private func until(_ seconds: Double, _ f: () -> Bool) -> Bool {
        let end = Date().addingTimeInterval(seconds)
        repeat { if f() { return true }; pause(0.4) } while Date() < end
        return false
    }

    private func shot(_ name: String) {
        nr += 1
        let file = String(format: "%@/%02d-%@.png", out, nr, name)
        try? XCUIScreen.main.screenshot().pngRepresentation.write(to: URL(fileURLWithPath: file))
    }
    /// Elemente, wie XCTest sie sieht (zum Nachsehen, wenn etwas nicht gefunden wird)
    private func tree(_ name: String) { try? app.debugDescription.write(toFile: out + "/baum-\(name).txt", atomically: true, encoding: .utf8) }

    private func element(_ text: String, contains: Bool = false) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: contains ? "label CONTAINS %@" : "label BEGINSWITH %@", text)).firstMatch
    }
    @discardableResult
    private func tap(_ label: String, starts: Bool = false) -> Bool { tap(starts ? element(label) : app.buttons[label], label) }
    /// Fehlt das Element, steht das im Protokoll und der Test geht weiter (XCTest bräche sonst ganz ab)
    @discardableResult
    private func tap(_ e: XCUIElement, _ name: String) -> Bool {
        let there = e.waitForExistence(timeout: 3)
        if !there { bad("nicht gefunden: \(name)") }
        else if e.isHittable { e.tap() }
        else { say("       laut System nicht antippbar: \(name)"); e.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap() }
        pause(0.6)
        return there
    }
    /// Text auf dem Schirm suchen, auch in Menüs und Dialogen, die Compose nicht meldet (dann im Bild) -> Mitte in Punkten
    private func find(_ text: String) -> CGPoint? {
        let e = element(text, contains: true)
        if e.exists && !e.frame.isEmpty { return CGPoint(x: e.frame.midX, y: e.frame.midY) }
        guard let image = XCUIScreen.main.screenshot().image.cgImage else { return nil }
        for level in [VNRequestTextRecognitionLevel.accurate, .fast] {
            let r = VNRecognizeTextRequest()
            r.recognitionLevel = level
            r.usesLanguageCorrection = false
            guard (try? VNImageRequestHandler(cgImage: image).perform([r])) != nil else { continue }
            for o in r.results ?? [] {
                guard let t = o.topCandidates(1).first?.string, t.range(of: text, options: .caseInsensitive) != nil else { continue }
                return CGPoint(x: o.boundingBox.midX * app.frame.width, y: (1 - o.boundingBox.midY) * app.frame.height)
            }
        }
        return nil
    }
    private func wait(_ sec: Double, for text: String) -> CGPoint? {
        let end = Date().addingTimeInterval(sec)
        repeat { if let p = find(text) { return p }; pause(0.7) } while Date() < end
        return nil
    }
    private func tap(at p: CGPoint) {
        app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: p.x, dy: p.y)).tap()
        pause(0.8)
    }
    /// Senderliste ein Stück weiter, ohne dass sie nachläuft (am iPad steht links daneben die Liste der Kategorien).
    private func scroll() {
        let x = pad ? 0.75 : 0.5
        app.coordinate(withNormalizedOffset: CGVector(dx: x, dy: 0.75))
            .press(forDuration: 0.1, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: x, dy: 0.45)), withVelocity: .slow, thenHoldForDuration: 0.5)
        pause(1)
    }
    /// Steuerung des Players einblenden (verschwindet von selbst: sonst nach 4,5 s, im Test nach 15 s).
    private func controls() {
        if app.buttons["Schließen"].exists { return }
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.3)).tap()
        _ = app.buttons["Schließen"].waitForExistence(timeout: 2)
    }
    /// Knopf der Steuerung im Bild: Sie blendet sich manchmal genau zwischen Suchen und Tippen aus – dann noch einmal.
    private func press(_ label: String) {
        for _ in 0..<3 {
            controls()
            // Momentaufnahme statt des Knopfs selbst: Ist er in dem Moment weg, bräche der ganze Test ab
            if app.buttons[label].waitForExistence(timeout: 2), let f = try? app.buttons[label].snapshot().frame, f.width > 0, app.frame.contains(CGPoint(x: f.midX, y: f.midY)) {
                app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: f.midX, dy: f.midY)).tap()
                pause(0.6)
                return
            }
        }
        bad("nicht gefunden: \(label)")
    }
    private func controlsShow(_ text: String) -> Bool { controls(); return element(text, contains: true).exists }
    private func title(_ n: Int) -> Bool { controls(); return element("\(n)  ").exists }
    /// Angehalten? (dann heißt der Knopf in der Mitte „Weiter“)
    private func held() -> Bool { controls(); return app.buttons["Weiter"].exists }
    /// Anruf bzw. abgezogene Kopfhörer (siehe TestCalls in Native.swift)
    private func event(_ name: String) {
        CFNotificationCenterPostNotification(CFNotificationCenterGetDarwinNotifyCenter(), CFNotificationName("at.streamdock.test.\(name)" as CFString), nil, nil, true)
        pause(1)
    }
    /// Erste Zeitangabe („2:31“) in Sekunden – die Stelle im Film.
    private func clock() -> Int {
        let t = app.descendants(matching: .any).matching(NSPredicate(format: "label MATCHES %@", "([0-9]+:)?[0-9]+:[0-9]{2}")).firstMatch
        guard t.waitForExistence(timeout: 2) else { return -1 }
        return t.label.split(separator: ":").reduce(0) { $0 * 60 + (Int($1) ?? 0) }
    }

    // MARK: - Bilder vergleichen

    private func pixels(_ r: CGRect) -> [UInt8] {
        guard let whole = XCUIScreen.main.screenshot().image.cgImage else { return [] }
        let f = CGFloat(whole.width) / app.frame.width
        guard let part = whole.cropping(to: CGRect(x: r.minX * f, y: r.minY * f, width: r.width * f, height: r.height * f)) else { return [] }
        var buf = [UInt8](repeating: 0, count: 60 * 34 * 4)
        buf.withUnsafeMutableBytes { p in
            let c = CGContext(data: p.baseAddress, width: 60, height: 34, bitsPerComponent: 8, bytesPerRow: 240,
                              space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
            c?.draw(part, in: CGRect(x: 0, y: 0, width: 60, height: 34))
        }
        return buf
    }
    /// Testbild (bunt und hell) in diesem Ausschnitt?
    private func picture(_ r: CGRect) -> Bool {
        let p = pixels(r)
        guard !p.isEmpty else { return false }
        var colors = Set<Int>(), bright = 0
        for i in stride(from: 0, to: p.count, by: 4) {
            colors.insert(Int(p[i] >> 6) << 4 | Int(p[i + 1] >> 6) << 2 | Int(p[i + 2] >> 6))
            if max(p[i], p[i + 1], p[i + 2]) > 80 { bright += 1 }
        }
        return bright * 4 > p.count / 4 * 1 && colors.count >= 6
    }
    private func moving(_ r: CGRect) -> Bool {
        let a = pixels(r)
        pause(1)
        let b = pixels(r)
        guard a.count == b.count, !a.isEmpty else { return false }
        return zip(a, b).filter { abs(Int($0) - Int($1)) > 40 }.count > 20
    }
}
