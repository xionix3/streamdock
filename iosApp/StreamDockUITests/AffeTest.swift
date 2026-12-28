import XCTest

/// Zufällige Bedienung am iPhone und iPad (Workflow ios-test.yml, Branch test/iphone-affe…): tippen, wischen, lange drücken,
/// schreiben, drehen, verlassen und zurückkommen – findet Abstürze und Hänger. Die letzten Schritte vor einem Fehler stehen im
/// Protokoll (OUT/log.txt). BEREICH: nur dieser Bereich (so ruft ihn der Workflow auf, jeden für sich), leer = alle nacheinander.
final class AffeTest: XCTestCase {
    private let app = XCUIApplication()
    private let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
    private let out = ProcessInfo.processInfo.environment["OUT"] ?? "/tmp/ios-test"
    private var errors = 0
    private var last: [String] = []

    /// Zufall mit Startzahl – jeder Lauf lässt sich wiederholen.
    private struct Dice: RandomNumberGenerator {
        var s: UInt64
        mutating func next() -> UInt64 {
            s &+= 0x9E37_79B9_7F4A_7C15
            var z = s
            z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
            z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
            return z ^ (z >> 31)
        }
    }

    func testAffe() throws {
        continueAfterFailure = true
        try? FileManager.default.createDirectory(atPath: out, withIntermediateDirectories: true)
        if !FileManager.default.fileExists(atPath: out + "/log.txt") { FileManager.default.createFile(atPath: out + "/log.txt", contents: nil) }
        let only = ProcessInfo.processInfo.environment["BEREICH"] ?? ""
        for (n, screen) in ["live", "favorites", "movies", "guide", "series", "settings"].enumerated() where only.isEmpty || only == screen {
            var dice = Dice(s: UInt64(n + 1) &* 7919)
            last = []
            start(screen)
            let end = Date().addingTimeInterval(110)
            var steps = 0
            var crashed = false
            while Date() < end {
                let t = Date()
                act(&dice)
                steps += 1
                if Date().timeIntervalSince(t) > 40 { bad("\(screen): reagiert nicht (\(Int(Date().timeIntervalSince(t))) s) · zuletzt: \(last.joined(separator: " · "))"); shot("haengt-\(n)") }
                if app.state == .notRunning || app.state == .unknown {
                    bad("\(screen): abgestürzt nach \(steps) Schritten · zuletzt: \(last.joined(separator: " · "))")
                    crashed = true
                    break
                }
                if app.state != .runningForeground { app.activate(); Thread.sleep(forTimeInterval: 1) }
            }
            shot("ende-\(n)-\(screen)")
            if !crashed { say("OK     \(screen): \(steps) Schritte ohne Absturz") }
        }
        XCUIDevice.shared.orientation = .portrait
        if only.isEmpty { say(errors == 0 ? "== Ergebnis: bestanden" : "== Ergebnis: FEHLER (\(errors))") }
        XCTAssertEqual(errors, 0)
    }

    private func act(_ d: inout Dice) {
        let x = Double.random(in: 0.02...0.98, using: &d), y = Double.random(in: 0.07...0.93, using: &d)
        let p = app.coordinate(withNormalizedOffset: CGVector(dx: x, dy: y))
        let where_ = "\(Int(x * 100)),\(Int(y * 100))"
        switch Int.random(in: 0..<100, using: &d) {
        case 0..<56: note("tippen \(where_)"); p.tap()
        case 56..<70:
            let y2 = Double.random(in: 0.1...0.9, using: &d)
            note("wischen \(where_) → \(Int(y2 * 100))")
            p.press(forDuration: 0.02, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: x, dy: y2)))
        case 70..<77:
            let x2 = Double.random(in: 0.1...0.9, using: &d)
            note("quer wischen \(where_) → \(Int(x2 * 100))")
            p.press(forDuration: 0.02, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: x2, dy: y)))
        case 77..<83: note("lang \(where_)"); p.press(forDuration: 0.9)
        case 83..<87: note("doppelt \(where_)"); p.doubleTap()
        case 87..<92:
            // Auf der Bildschirmtastatur tippen: typeText bricht den Test ab, wenn sie genau dann zugeht
            let keys = app.keyboards.firstMatch
            guard keys.exists else { return }
            let f = keys.frame
            note("schreiben")
            for _ in 0..<5 {
                let k = CGVector(dx: f.minX + f.width * Double.random(in: 0.03...0.97, using: &d), dy: f.minY + f.height * Double.random(in: 0.1...0.9, using: &d))
                app.coordinate(withNormalizedOffset: .zero).withOffset(k).tap()
            }
        case 92..<95:
            let o = [UIDeviceOrientation.portrait, .landscapeLeft, .landscapeRight].randomElement(using: &d)!
            note("drehen \(o.rawValue)"); XCUIDevice.shared.orientation = o
        case 95..<97: note("verlassen"); XCUIDevice.shared.press(.home); Thread.sleep(forTimeInterval: 1.5); app.activate()
        default:
            for l in ["Erlauben", "Nicht erlauben", "OK", "Abbrechen"] where springboard.buttons[l].exists { note("System: \(l)"); springboard.buttons[l].tap(); break }
        }
    }

    private func start(_ screen: String) {
        note("starten: \(screen)")
        app.terminate()
        app.launchArguments = ["-AppleLanguages", "(de)", "-AppleLocale", "de_AT", "-sdUiTest", "YES", "-sdShotScreen", screen,
                               "-sdLogin", "http://127.0.0.1:8787|test|testtest"]
        app.launch()
        note("gestartet")
        Thread.sleep(forTimeInterval: 6)
    }
    /// Den Schritt vorher aufschreiben: Bleibt er hängen, hält der Wächter im Workflow fest, wo die App gerade steht.
    private func note(_ s: String) {
        last.append(s); if last.count > 25 { last.removeFirst() }
        try? last.joined(separator: "\n").write(toFile: out + "/schritt.txt", atomically: false, encoding: .utf8)
    }
    private func say(_ s: String) {
        print("APPTEST: \(s)")
        if let h = FileHandle(forWritingAtPath: out + "/log.txt") { h.seekToEndOfFile(); h.write((s + "\n").data(using: .utf8)!); h.closeFile() }
    }
    private func bad(_ s: String) { errors += 1; say("FEHLER " + s) }
    private func shot(_ name: String) { try? XCUIScreen.main.screenshot().pngRepresentation.write(to: URL(fileURLWithPath: "\(out)/\(name).png")) }
}
