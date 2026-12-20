import XCTest

/// Rundgang für die Bildschirmaufnahme für App Review (Workflow review-video.yml):
/// Start vom Home-Bildschirm → Demo → Favorit abspielen → Live-TV → Programm mit Erinnerung → Suche
/// → Film abspielen → Einstellungen (Anbieter hinzufügen). Kein Test im engeren Sinn: Was nicht gefunden wird,
/// steht als „TOUR:“ im Protokoll und wird übersprungen, damit die Aufnahme trotzdem vollständig läuft.
final class ReviewTour: XCTestCase {
    private let app = XCUIApplication()
    private let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")

    /// Untere Leiste am iPhone (Anteile der Bildschirmbreite): Favoriten, Live-TV, Programm, Suche, Mehr
    private let tabX: [CGFloat] = [0.09, 0.295, 0.5, 0.705, 0.905]
    private let tabY: CGFloat = 0.915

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
        pause(7)

        log("Favorit abspielen: Kino Klassik")
        tap("Kino Klassik", fallback: CGVector(dx: 0.5, dy: 0.656))
        pause(15)
        closePlayer()
        pause(3)

        log("Live-TV")
        tab(1)
        pause(5)

        log("TV-Programm")
        tab(2)
        pause(6)
        log("Sendung antippen")
        at(CGVector(dx: 0.88, dy: 0.43))
        pause(3)
        if tap("Erinnern", timeout: 4) {
            pause(1)
            allowNotifications()
            pause(3)
            log("Erinnerungen ansehen")
            if tap("Erinnerungen", timeout: 3) {
                pause(4)
                tap("Schließen", timeout: 3)
            }
        } else {
            if !tap("Schließen", timeout: 2) { tap("Abbrechen", timeout: 2) }
        }
        pause(3)

        log("Suche")
        tab(3)
        pause(2)
        if app.keyboards.count == 0 { at(CGVector(dx: 0.45, dy: 0.17)); pause(1) }
        app.typeText("sport")
        pause(6)

        log("Filme")
        tab(4)
        pause(2)
        tap("Filme", timeout: 4)
        pause(5)
        log("Film abspielen: Big Buck Bunny")
        tap("Big Buck Bunny", fallback: CGVector(dx: 0.25, dy: 0.41))
        pause(15)
        closePlayer()
        pause(3)

        log("Einstellungen")
        tab(4)
        pause(2)
        tap("Einstellungen", timeout: 4)
        pause(5)
        log("Anbieter hinzufügen")
        tap("Anbieter hinzufügen", timeout: 4)
        pause(6)
        tap("Abbrechen", timeout: 3)
        pause(4)
        log("Ende")
    }

    // MARK: - Hilfen

    private func log(_ s: String) { print("TOUR: \(s)") }

    private func pause(_ seconds: Double) { Thread.sleep(forTimeInterval: seconds) }

    private func at(_ v: CGVector) {
        app.coordinate(withNormalizedOffset: v).tap()
    }

    private func tab(_ i: Int) {
        at(CGVector(dx: tabX[i], dy: tabY))
    }

    /// Element mit genau dieser Beschriftung antippen (Compose meldet Texte und Knöpfe über die Bedienungshilfen).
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
        print(String(app.debugDescription.prefix(6000)))
        return false
    }

    /// System-Player schließen: Steuerung einblenden, Schließen-Knopf, sonst nach unten wischen.
    private func closePlayer() {
        log("Player schließen")
        at(CGVector(dx: 0.5, dy: 0.5))
        pause(1)
        for l in ["Schließen", "Fertig", "Close", "Done"] {
            let b = app.buttons[l]
            if b.waitForExistence(timeout: 1), b.isHittable {
                b.tap()
                return
            }
        }
        log("kein Schließen-Knopf – wische nach unten; Knöpfe: " + app.buttons.allElementsBoundByIndex.prefix(20).map { $0.label }.joined(separator: " | "))
        app.swipeDown(velocity: .fast)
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
