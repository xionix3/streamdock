import XCTest

/// Rundgang für die Bildschirmaufnahme für App Review (Workflow review-video.yml):
/// Start vom Home-Bildschirm → Demo → Sender abspielen → Live-TV → Programm mit Erinnerung → Suche
/// → Film abspielen → Einstellungen (Anbieter hinzufügen). Kein Test im engeren Sinn: Was nicht gefunden wird,
/// steht als „TOUR:“ im Protokoll und wird übersprungen, damit die Aufnahme trotzdem vollständig läuft.
/// Die App startet mit `-sdUiTest YES`, dann meldet Compose seine Elemente an XCTest (Beschriftungen).
final class ReviewTour: XCTestCase {
    private let app = XCUIApplication()
    private let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")

    func testTour() {
        continueAfterFailure = true
        app.launchArguments += ["-AppleLanguages", "(de)", "-AppleLocale", "de_AT", "-sdUiTest", "YES"]

        // Zeitpunkt für den Zuschnitt des Videos (Simulator und Mac haben dieselbe Uhr)
        print("TOUR-START \(Date().timeIntervalSince1970)")
        XCUIDevice.shared.press(.home)
        pause(3)
        log("App starten")
        app.launch()
        pause(5)

        log("Demo ansehen")
        tap("Demo ansehen", fallback: CGVector(dx: 0.5, dy: 0.72))
        pause(8)
        closeBanners()
        pause(2)

        log("Sender abspielen: Demo Eins HD")
        let hint = element(beginsWith: "A–Z sortiert")
        if hint.waitForExistence(timeout: 5) {
            point(x: 0.5, y: hint.frame.midY + 51).tap()
        } else {
            log("Hinweis über der Liste fehlt – tippe auf Position")
            at(CGVector(dx: 0.5, dy: 0.30))
        }
        pause(16)
        closePlayer()
        pause(3)

        log("Live-TV")
        tab("Live-TV", 1)
        pause(5)

        log("TV-Programm")
        tab("Programm", 2)
        pause(4)
        dismissTips()
        pause(2)
        log("Sendung antippen")
        let jetzt = app.buttons["Jetzt"]
        if jetzt.waitForExistence(timeout: 5) {
            point(x: 0.88, y: jetzt.frame.midY + 72).tap()
        } else {
            at(CGVector(dx: 0.88, dy: 0.43))
        }
        pause(3)
        // Dialoge von Compose meldet XCTest nicht: Knöpfe über ihre Position (Dialog in der Bildschirmmitte)
        log("Erinnern")
        at(CGVector(dx: 0.454, dy: 0.566))
        pause(1.5)
        allowNotifications()
        pause(3)
        // falls der Dialog noch offen ist: daneben tippen schließt ihn (sonst harmlos: Statusleiste)
        at(CGVector(dx: 0.5, dy: 0.06))
        pause(2)

        log("Suche")
        tab("Suche", 3)
        pause(2)
        typeOnKeyboard("sport")
        pause(5)
        pressSearchKey()
        pause(3)

        // Menü „Mehr“ ist ein Compose-Popup: Einträge über ihre Position (Filme, Serien, Einstellungen)
        log("Filme")
        tab("Mehr", 4)
        pause(2)
        at(CGVector(dx: 0.722, dy: 0.743))
        pause(5)
        log("Film abspielen: Big Buck Bunny")
        at(CGVector(dx: 0.25, dy: 0.41))
        pause(16)
        closePlayer()
        pause(3)

        log("Einstellungen")
        tab("Mehr", 4)
        pause(2)
        at(CGVector(dx: 0.75, dy: 0.852))
        pause(5)
        log("Anbieter hinzufügen")
        tap("Anbieter hinzufügen", timeout: 4)
        pause(6)
        log("Abbrechen")
        at(CGVector(dx: 0.4625, dy: 0.75))
        pause(4)
        log("Ende")
    }

    // MARK: - Hilfen

    private func log(_ s: String) { print("TOUR: \(s)") }

    private func pause(_ seconds: Double) { Thread.sleep(forTimeInterval: seconds) }

    private func at(_ v: CGVector) {
        app.coordinate(withNormalizedOffset: v).tap()
    }

    /// Punkt: x als Anteil der Breite, y in Punkten von oben.
    private func point(x: CGFloat, y: CGFloat) -> XCUICoordinate {
        app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: app.frame.width * x, dy: y))
    }

    private func element(beginsWith text: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH %@", text)).firstMatch
    }

    /// Untere Leiste am iPhone: über die Beschriftung, sonst über die Position.
    private func tab(_ label: String, _ index: Int) {
        let b = app.buttons[label]
        if b.waitForExistence(timeout: 2), b.isHittable {
            b.tap()
        } else {
            log("Reiter nicht gefunden: \(label) – tippe auf Position")
            let x: [CGFloat] = [0.09, 0.295, 0.5, 0.705, 0.905]
            at(CGVector(dx: x[index], dy: 0.915))
        }
    }

    /// Element mit genau dieser Beschriftung antippen.
    @discardableResult
    private func tap(_ label: String, timeout: TimeInterval = 10, fallback: CGVector? = nil) -> Bool {
        let p = NSPredicate(format: "label ==[c] %@ OR label BEGINSWITH[c] %@", label, label + ",")
        let e = app.descendants(matching: .any).matching(p).firstMatch
        if e.waitForExistence(timeout: timeout), e.isHittable {
            e.tap()
            return true
        }
        log("nicht gefunden: \(label)" + (fallback != nil ? " – tippe auf Position" : ""))
        if let f = fallback {
            at(f)
            return true
        }
        return false
    }

    /// Hinweis-Leisten oben (Demo-Hinweis, Meldungen) schließen, damit die Liste an ihrem Platz steht.
    private func closeBanners() {
        for _ in 0..<3 {
            let b = app.buttons.matching(NSPredicate(format: "label == %@", "Schließen")).allElementsBoundByIndex
                .first { $0.isHittable && $0.frame.minY < 300 }
            guard let b else { return }
            log("Hinweis schließen")
            b.tap()
            pause(1.5)
        }
    }

    /// Tippen über die Bildschirmtastatur (Compose meldet den Eingabefokus nicht an XCTest).
    private func typeOnKeyboard(_ text: String) {
        pause(1)
        dismissTips()
        if !app.keyboards.firstMatch.waitForExistence(timeout: 3) {
            log("keine Tastatur – tippe ins Suchfeld")
            at(CGVector(dx: 0.45, dy: 0.17))
        }
        for ch in text {
            dismissTips()
            let k = app.keyboards.keys[String(ch)]
            if k.waitForExistence(timeout: 2) {
                k.tap()
                pause(0.25)
            } else {
                log("Taste fehlt: \(ch)")
            }
        }
    }

    /// Ist die App-Oberfläche (untere Leiste) wieder bedienbar?
    private func tabBarVisible() -> Bool {
        let b = app.buttons["Favoriten"]
        return b.exists && b.isHittable
    }

    /// System-Player schließen: Knopf „X“ oben links (mit dem ersten Tippen erscheint die Steuerung).
    private func closePlayer() {
        log("Player schließen")
        for _ in 0..<4 {
            if tabBarVisible() { return }
            point(x: 43.0 / 402.0, y: 83).tap()
            pause(1.5)
        }
        if !tabBarVisible() {
            log("Player noch offen – wische nach unten")
            app.swipeDown(velocity: .fast)
            pause(1.5)
        }
    }

    /// Einmalige System-Hinweise (z. B. zum Wischen-Tippen auf der Tastatur) wegtippen.
    private func dismissTips() {
        for l in ["Continue", "Weiter", "Fortfahren"] {
            let b = app.buttons[l]
            if b.exists && b.isHittable {
                log("Hinweis „\(l)“ wegtippen")
                b.tap()
                pause(1)
            }
        }
    }

    /// Taste „Suchen“ der Bildschirmtastatur: schließt die Tastatur.
    private func pressSearchKey() {
        for l in ["Suchen", "suchen", "Search", "search", "Return"] {
            let k = app.keyboards.buttons[l]
            if k.exists && k.isHittable {
                k.tap()
                return
            }
        }
        log("Suchen-Taste nicht gefunden")
    }

    private func allowNotifications() {
        for l in ["Erlauben", "Allow"] {
            let b = springboard.buttons[l]
            if b.waitForExistence(timeout: 2) {
                b.tap()
                return
            }
        }
    }
}
