import AVFoundation
import AVKit
import MediaPlayer
import UIKit
import StreamDockKit
#if canImport(MobileVLCKit)
import MobileVLCKit
#endif

/// Swift-Seite der Brücke (Kotlin: ios/…/Bridge.kt): Videowiedergabe mit AVPlayer bzw. VLC und QR-Scanner.
final class NativeBridgeHost: NSObject, NativeHost {
    private var engines: [String: VideoEngine] = [:]

    func videoEngine(kind: String) -> VideoEngine? {
        if let e = engines[kind] { return e }
        var made: VideoEngine?
        switch kind {
        case "av":
            made = AVEngine()
        case "vlc":
            #if canImport(MobileVLCKit)
            made = VLCEngine()
            #else
            made = nil
            #endif
        default:
            made = nil
        }
        if let e = made { engines[kind] = e }
        return made
    }

    func scanQr(callback: ScanCallback) {
        let present = {
            guard let top = NativeBridgeHost.topController() else { callback.onError(message: "Scanner lässt sich nicht öffnen"); return }
            let vc = QrScannerController { text in callback.onScanned(text: text) }
            vc.modalPresentationStyle = .fullScreen
            top.present(vc, animated: true)
        }
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized:
            present()
        case .notDetermined:
            AVCaptureDevice.requestAccess(for: .video) { ok in
                DispatchQueue.main.async {
                    if ok { present() } else { callback.onError(message: "Ohne Kamera kein Scannen – Code stattdessen eintippen") }
                }
            }
        default:
            callback.onError(message: "Kamera nicht erlaubt: Einstellungen → StreamDock → Kamera einschalten (oder Code eintippen)")
        }
    }

    // Sperrbildschirm, Kontrollzentrum, Kopfhörertasten

    func setRemote(remote: RemoteControl) {
        let c = MPRemoteCommandCenter.shared()
        c.playCommand.addTarget { _ in remote.play(mode: 1); return .success }
        c.pauseCommand.addTarget { _ in remote.play(mode: 0); return .success }
        c.togglePlayPauseCommand.addTarget { _ in remote.play(mode: -1); return .success }
        c.nextTrackCommand.addTarget { _ in remote.step(delta: 1); return .success }
        c.previousTrackCommand.addTarget { _ in remote.step(delta: -1); return .success }
        c.skipForwardCommand.preferredIntervals = [10]
        c.skipForwardCommand.addTarget { _ in remote.skip(seconds: 10); return .success }
        c.skipBackwardCommand.preferredIntervals = [10]
        c.skipBackwardCommand.addTarget { _ in remote.skip(seconds: -10); return .success }
        c.changePlaybackPositionCommand.addTarget { e in
            guard let to = e as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            remote.seekTo(seconds: to.positionTime)
            return .success
        }
        let center = NotificationCenter.default
        // Anruf, Wecker, Siri: anhalten und danach weiter (iOS hält nur AVPlayer an und startet ihn nicht wieder)
        center.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: .main) { n in
            guard let raw = n.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt, let type = AVAudioSession.InterruptionType(rawValue: raw) else { return }
            let options = AVAudioSession.InterruptionOptions(rawValue: n.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0)
            remote.interrupted(on: type == .began, resume: options.contains(.shouldResume))
        }
        center.addObserver(forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main) { n in
            guard let raw = n.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt,
                  AVAudioSession.RouteChangeReason(rawValue: raw) == .oldDeviceUnavailable else { return }
            remote.headphonesGone()
        }
        #if DEBUG
        TestCalls.listen()
        #endif
    }

    func nowPlaying(title: String?, detail: String?, logo: String?, live: Bool, steps: Bool, paused: Bool, position: Double, duration: Double) {
        guard let title = title else {
            MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
            artworkOf = nil
            artwork = nil
            return
        }
        if logo != artworkOf { loadArtwork(logo) }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: title,
            MPNowPlayingInfoPropertyIsLiveStream: live,
            MPNowPlayingInfoPropertyPlaybackRate: paused ? 0.0 : 1.0,
        ]
        if let detail = detail, !detail.isEmpty { info[MPMediaItemPropertyArtist] = detail }
        if let artwork = artwork { info[MPMediaItemPropertyArtwork] = artwork }
        if !live && duration > 0 {
            info[MPMediaItemPropertyPlaybackDuration] = duration
            info[MPNowPlayingInfoPropertyElapsedPlaybackTime] = position
        }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
        let c = MPRemoteCommandCenter.shared()
        c.changePlaybackPositionCommand.isEnabled = !live
        // ⏮/⏭ schalten um bzw. zur nächsten Folge; bei einem einzelnen Film stattdessen 10 s zurück bzw. vor
        c.nextTrackCommand.isEnabled = steps
        c.previousTrackCommand.isEnabled = steps
        c.skipForwardCommand.isEnabled = !live && !steps
        c.skipBackwardCommand.isEnabled = !live && !steps
    }

    // Senderlogo bzw. Filmplakat am Sperrbildschirm
    private var artworkOf: String?
    private var artwork: MPMediaItemArtwork?

    private func loadArtwork(_ logo: String?) {
        artworkOf = logo
        artwork = nil
        guard let logo = logo, logo.hasPrefix("http"), let url = URL(string: logo) else { return }
        URLSession.shared.dataTask(with: url) { [weak self] data, _, _ in
            guard let data = data, data.count < 4_000_000, let image = UIImage(data: data), image.size.width > 0 else { return }
            let made = MPMediaItemArtwork(boundsSize: image.size) { _ in image }
            DispatchQueue.main.async {
                // Inzwischen umgeschaltet oder geschlossen: gehört nicht mehr hierher
                guard let self = self, self.artworkOf == logo, var info = MPNowPlayingInfoCenter.default().nowPlayingInfo else { return }
                self.artwork = made
                info[MPMediaItemPropertyArtwork] = made
                MPNowPlayingInfoCenter.default().nowPlayingInfo = info
            }
        }.resume()
    }

    static func topController() -> UIViewController? {
        let windows = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.flatMap { $0.windows }
        var vc = (windows.first { $0.isKeyWindow } ?? windows.first)?.rootViewController
        while let next = vc?.presentedViewController { vc = next }
        return vc
    }
}

#if DEBUG
/// Nur für den Bedienungstest: Einen Anruf und abgezogene Kopfhörer gibt es im Simulator nicht – der Test löst dieselben Nachrichten aus.
enum TestCalls {
    static func listen() {
        guard UserDefaults.standard.bool(forKey: "sdUiTest") else { return }
        for name in ["anruf", "anruf-vorbei", "kopfhoerer-ab"] {
            CFNotificationCenterAddObserver(CFNotificationCenterGetDarwinNotifyCenter(), nil, { _, _, name, _, _ in
                let which = name.map { $0.rawValue as String } ?? ""
                DispatchQueue.main.async { TestCalls.post(which) }
            }, "at.streamdock.test.\(name)" as CFString, nil, .deliverImmediately)
        }
    }

    private static func post(_ name: String) {
        let center = NotificationCenter.default
        switch name {
        case "at.streamdock.test.anruf":
            center.post(name: AVAudioSession.interruptionNotification, object: AVAudioSession.sharedInstance(),
                        userInfo: [AVAudioSessionInterruptionTypeKey: AVAudioSession.InterruptionType.began.rawValue])
        case "at.streamdock.test.anruf-vorbei":
            center.post(name: AVAudioSession.interruptionNotification, object: AVAudioSession.sharedInstance(),
                        userInfo: [AVAudioSessionInterruptionTypeKey: AVAudioSession.InterruptionType.ended.rawValue,
                                   AVAudioSessionInterruptionOptionKey: AVAudioSession.InterruptionOptions.shouldResume.rawValue])
        case "at.streamdock.test.kopfhoerer-ab":
            center.post(name: AVAudioSession.routeChangeNotification, object: AVAudioSession.sharedInstance(),
                        userInfo: [AVAudioSessionRouteChangeReasonKey: AVAudioSession.RouteChangeReason.oldDeviceUnavailable.rawValue])
        default: break
        }
    }
}
#endif

// MARK: - AVPlayer (HLS, MP4 – Bild-in-Bild, AirPlay, Ton im Hintergrund)

final class PlayerLayerView: UIView {
    override class var layerClass: AnyClass { AVPlayerLayer.self }
    var playerLayer: AVPlayerLayer { layer as! AVPlayerLayer }
}

final class AVEngine: NSObject, VideoEngine {
    private let player = AVPlayer()
    private let box = PlayerLayerView()
    private var pip: AVPictureInPictureController?
    private var ended = false
    private var endObserver: NSObjectProtocol?
    private var ready: NSKeyValueObservation?

    override init() {
        super.init()
        box.backgroundColor = .black
        box.playerLayer.player = player
        box.playerLayer.videoGravity = .resizeAspect
        player.allowsExternalPlayback = true
        if AVPictureInPictureController.isPictureInPictureSupported() {
            pip = AVPictureInPictureController(playerLayer: box.playerLayer)
            pip?.canStartPictureInPictureAutomaticallyFromInline = true
        }
        endObserver = NotificationCenter.default.addObserver(forName: .AVPlayerItemDidPlayToEndTime, object: nil, queue: .main) { [weak self] n in
            guard let self = self, let item = n.object as? AVPlayerItem, item === self.player.currentItem else { return }
            self.ended = true
        }
    }

    deinit {
        if let o = endObserver { NotificationCenter.default.removeObserver(o) }
    }

    func view() -> UIView { box }

    func load(url: String, userAgent: String?, startAt: Double) {
        ended = false
        ready = nil
        guard let u = URL(string: url) else { player.replaceCurrentItem(with: nil); return }
        var options: [String: Any] = [:]
        if let ua = userAgent, !ua.isEmpty { options["AVURLAssetHTTPHeaderFieldsKey"] = ["User-Agent": ua] }
        let item = AVPlayerItem(asset: AVURLAsset(url: u, options: options))
        if startAt > 0 {
            // Springen geht erst, wenn der Film bereit ist
            ready = item.observe(\.status, options: [.initial, .new]) { [weak self] it, _ in
                guard it.status == .readyToPlay else { return }
                DispatchQueue.main.async {
                    self?.ready = nil
                    it.seek(to: CMTime(seconds: startAt, preferredTimescale: 600), completionHandler: nil)
                }
            }
        }
        player.replaceCurrentItem(with: item)
    }

    func play() { player.play() }
    func pause() { player.pause() }

    func stop() {
        ready = nil
        player.pause()
        player.replaceCurrentItem(with: nil)
        ended = false
    }

    func position() -> Double {
        guard player.currentItem?.status == .readyToPlay else { return -1 }
        let t = player.currentTime()
        return t.isNumeric ? t.seconds : -1
    }

    func duration() -> Double {
        guard let d = player.currentItem?.duration, d.isNumeric else { return -1 }
        return d.seconds
    }

    func seekTo(seconds: Double) {
        player.seek(to: CMTime(seconds: seconds, preferredTimescale: 600))
    }

    func isBuffering() -> Bool {
        guard let item = player.currentItem else { return false }
        return item.status == .unknown || player.timeControlStatus == .waitingToPlayAtSpecifiedRate
    }

    func isPaused() -> Bool {
        player.currentItem != nil && player.timeControlStatus == .paused && player.currentItem?.status == .readyToPlay && !ended
    }

    func errorText() -> String? {
        if let e = player.currentItem?.error { return e.localizedDescription }
        if player.currentItem?.status == .failed { return "Wiedergabe fehlgeschlagen" }
        return nil
    }

    func hasEnded() -> Bool { ended }
    func canPip() -> Bool { pip != nil }

    func startPip() {
        guard let p = pip else { return }
        if p.isPictureInPictureActive { p.stopPictureInPicture() } else { p.startPictureInPicture() }
    }

    func isElsewhere() -> Bool { pip?.isPictureInPictureActive == true || player.isExternalPlaybackActive }

    private func choices(_ kind: String) -> AVMediaSelectionGroup? {
        guard let item = player.currentItem, item.status == .readyToPlay else { return nil }
        return item.asset.mediaSelectionGroup(forMediaCharacteristic: kind == "audio" ? .audible : .legible)
    }

    func tracks(kind: String) -> String {
        guard let item = player.currentItem, let group = choices(kind) else { return "" }
        let now = item.currentMediaSelection.selectedMediaOption(in: group)
        return trackLines(group.options.enumerated().map { ($0.offset, $0.element.displayName, $0.element == now) })
    }

    func selectTrack(kind: String, id: Int32) {
        guard let item = player.currentItem, let group = choices(kind) else { return }
        item.select(group.options.indices.contains(Int(id)) ? group.options[Int(id)] : nil, in: group)
    }

    func setFill(on: Bool) { box.playerLayer.videoGravity = on ? .resizeAspectFill : .resizeAspect }

    /// Von sich aus hält iOS jedes Video an, sobald das iPhone gesperrt wird
    func setBackground(sound: Bool) { player.audiovisualBackgroundPlaybackPolicy = sound ? .continuesIfPossible : .automatic }

    /// Wieder in der App: das kleine Fenster (Bild-in-Bild) zurück ins große Bild holen – von selbst bleibt es darüber stehen
    func setHidden(on: Bool) {
        if !on, let p = pip, p.isPictureInPictureActive { p.stopPictureInPicture() }
    }
}

/// Spuren für die Kotlin-Seite: je Zeile „Nummer|Name|1“ (1 = läuft gerade)
private func trackLines(_ list: [(Int, String, Bool)]) -> String {
    list.map { "\($0.0)|\($0.1.replacingOccurrences(of: "|", with: "/").replacingOccurrences(of: "\n", with: " "))|\($0.2 ? 1 : 0)" }
        .joined(separator: "\n")
}

// MARK: - VLC (MPEG-TS, MKV, AVI … – alles, was AVPlayer nicht kann)

#if canImport(MobileVLCKit)
final class VLCBox: UIView {
    var onLayout: (() -> Void)?
    override func layoutSubviews() { super.layoutSubviews(); onLayout?() }
}

final class VLCEngine: NSObject, VideoEngine {
    private let player = VLCMediaPlayer()
    private let box = VLCBox()
    private var fill = false
    /// Seit dem Laden gelaufen bzw. bis zum Ende gelaufen (siehe hasEnded)
    private var running = false
    private var ended = false
    /// Bildspur, die gerade ruht, weil die App nicht zu sehen ist
    private var restingTrack: Int32?

    override init() {
        super.init()
        box.backgroundColor = .black
        player.drawable = box
        box.onLayout = { [weak self] in self?.applyFill() }
    }

    func view() -> UIView { box }

    func load(url: String, userAgent: String?, startAt: Double) {
        guard let u = URL(string: url) else { return }
        running = false
        ended = false
        restingTrack = nil
        let media = VLCMedia(url: u)
        if startAt > 0 { media.addOption(":start-time=\(Int(startAt))") }
        if let ua = userAgent, !ua.isEmpty { media.addOption(":http-user-agent=\(ua)") }
        media.addOption(":network-caching=2000")
        player.media = media
    }

    func play() { player.play() }
    func pause() { player.pause() }
    func stop() { running = false; player.stop() }

    func position() -> Double {
        let st = player.state
        if st == .opening || st == .stopped || st == .error || st == .ended { return -1 }
        let ms = player.time.intValue
        return ms > 0 ? Double(ms) / 1000 : (player.isPlaying ? 0 : -1)
    }

    func duration() -> Double {
        guard let length = player.media?.length else { return -1 }
        let ms = length.intValue
        return ms > 0 ? Double(ms) / 1000 : -1
    }

    func seekTo(seconds: Double) {
        player.time = VLCTime(int: Int32(seconds * 1000))
    }

    // VLC meldet auch beim normalen Abspielen immer wieder „buffering“ – als Laden gilt nur das Öffnen;
    // hängt der Stream später, merkt das die Überwachung an der stehenden Position.
    func isBuffering() -> Bool { player.state == .opening }
    func isPaused() -> Bool { player.state == .paused }
    func errorText() -> String? { player.state == .error ? "Stream lässt sich nicht öffnen" : nil }
    /// Am Ende steht VLC nur einen Augenblick auf „zu Ende“ und gleich danach auf „gestoppt“. Wer nur einmal je Sekunde nachsieht,
    /// erwischt meist das zweite – dann blieb der Player nach einer Folge mit dem Ladekreis stehen.
    func hasEnded() -> Bool {
        if player.isPlaying { running = true }
        if player.state == .ended || (running && player.state == .stopped) { ended = true }
        return ended
    }
    func canPip() -> Bool { false }
    func startPip() {}
    func isElsewhere() -> Bool { false }

    func tracks(kind: String) -> String {
        let audio = kind == "audio"
        let names = (audio ? player.audioTrackNames : player.videoSubTitlesNames) as? [String] ?? []
        let ids = (audio ? player.audioTrackIndexes : player.videoSubTitlesIndexes) as? [NSNumber] ?? []
        let now = Int(audio ? player.currentAudioTrackIndex : player.currentVideoSubTitleIndex)
        // Der erste Eintrag ist „Deaktivieren“ mit der Nummer -1
        return trackLines(zip(ids, names).filter { $0.0.intValue >= 0 }.map { ($0.0.intValue, $0.1, $0.0.intValue == now) })
    }

    func selectTrack(kind: String, id: Int32) {
        if kind == "audio" { player.currentAudioTrackIndex = id } else { player.currentVideoSubTitleIndex = id }
    }

    func setFill(on: Bool) { fill = on; applyFill() }

    func setBackground(sound: Bool) {}

    /// Im Hintergrund darf keine App Bilder berechnen: nur der Ton läuft weiter (so macht es auch die App von VLC selbst)
    func setHidden(on: Bool) {
        if on {
            guard restingTrack == nil, player.isPlaying, player.numberOfAudioTracks > 0, player.currentVideoTrackIndex >= 0 else { return }
            restingTrack = player.currentVideoTrackIndex
            player.currentVideoTrackIndex = -1
        } else if let track = restingTrack {
            restingTrack = nil
            player.currentVideoTrackIndex = track
            applyFill()
        }
    }

    /// Füllen heißt bei VLC: auf das Seitenverhältnis der Ansicht zuschneiden (nach dem Drehen neu)
    private func applyFill() {
        let size = box.bounds.size
        guard fill, size.width > 0, size.height > 0 else { player.videoCropGeometry = nil; return }
        let text = strdup("\(Int(size.width)):\(Int(size.height))")
        player.videoCropGeometry = text
        free(text)
    }
}
#endif

// MARK: - QR-Scanner („Mit Handy anmelden“)

final class QrScannerController: UIViewController, AVCaptureMetadataOutputObjectsDelegate {
    private let session = AVCaptureSession()
    private var preview: AVCaptureVideoPreviewLayer?
    private var done: ((String?) -> Void)?

    init(done: @escaping (String?) -> Void) {
        self.done = done
        super.init(nibName: nil, bundle: nil)
    }

    required init?(coder: NSCoder) { fatalError("nicht benutzt") }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .black
        if let device = AVCaptureDevice.default(for: .video),
           let input = try? AVCaptureDeviceInput(device: device), session.canAddInput(input) {
            session.addInput(input)
            let output = AVCaptureMetadataOutput()
            if session.canAddOutput(output) {
                session.addOutput(output)
                output.setMetadataObjectsDelegate(self, queue: .main)
                output.metadataObjectTypes = [.qr]
            }
            let layer = AVCaptureVideoPreviewLayer(session: session)
            layer.videoGravity = .resizeAspectFill
            view.layer.addSublayer(layer)
            preview = layer
        }

        let hint = UILabel()
        hint.text = "QR-Code von Fernseher, Box oder PC in den Rahmen halten"
        hint.textColor = .white
        hint.font = .systemFont(ofSize: 16, weight: .medium)
        hint.textAlignment = .center
        hint.numberOfLines = 0
        hint.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(hint)

        let frame = UIView()
        frame.layer.borderColor = UIColor(red: 0.31, green: 0.76, blue: 0.97, alpha: 1).cgColor
        frame.layer.borderWidth = 3
        frame.layer.cornerRadius = 16
        frame.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(frame)

        let close = UIButton(type: .system)
        close.setTitle("Abbrechen", for: .normal)
        close.titleLabel?.font = .systemFont(ofSize: 18, weight: .semibold)
        close.tintColor = .white
        close.translatesAutoresizingMaskIntoConstraints = false
        close.addTarget(self, action: #selector(cancel), for: .touchUpInside)
        view.addSubview(close)

        NSLayoutConstraint.activate([
            frame.centerXAnchor.constraint(equalTo: view.centerXAnchor),
            frame.centerYAnchor.constraint(equalTo: view.centerYAnchor),
            frame.widthAnchor.constraint(equalToConstant: 250),
            frame.heightAnchor.constraint(equalToConstant: 250),
            hint.leadingAnchor.constraint(equalTo: view.safeAreaLayoutGuide.leadingAnchor, constant: 24),
            hint.trailingAnchor.constraint(equalTo: view.safeAreaLayoutGuide.trailingAnchor, constant: -24),
            hint.bottomAnchor.constraint(equalTo: frame.topAnchor, constant: -28),
            close.centerXAnchor.constraint(equalTo: view.centerXAnchor),
            close.bottomAnchor.constraint(equalTo: view.safeAreaLayoutGuide.bottomAnchor, constant: -24),
        ])
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        preview?.frame = view.bounds
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        let s = session
        DispatchQueue.global(qos: .userInitiated).async { if !s.isRunning { s.startRunning() } }
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        let s = session
        DispatchQueue.global(qos: .userInitiated).async { if s.isRunning { s.stopRunning() } }
    }

    func metadataOutput(_ output: AVCaptureMetadataOutput, didOutput metadataObjects: [AVMetadataObject], from connection: AVCaptureConnection) {
        guard let code = metadataObjects.first as? AVMetadataMachineReadableCodeObject, let text = code.stringValue else { return }
        UINotificationFeedbackGenerator().notificationOccurred(.success)
        finish(text)
    }

    @objc private func cancel() { finish(nil) }

    private func finish(_ text: String?) {
        guard let d = done else { return }
        done = nil
        dismiss(animated: true) { d(text) }
    }
}
