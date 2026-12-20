import AVFoundation
import AVKit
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

    static func topController() -> UIViewController? {
        let windows = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.flatMap { $0.windows }
        var vc = (windows.first { $0.isKeyWindow } ?? windows.first)?.rootViewController
        while let next = vc?.presentedViewController { vc = next }
        return vc
    }
}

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

    func load(url: String, userAgent: String?) {
        ended = false
        guard let u = URL(string: url) else { player.replaceCurrentItem(with: nil); return }
        var options: [String: Any] = [:]
        if let ua = userAgent, !ua.isEmpty { options["AVURLAssetHTTPHeaderFieldsKey"] = ["User-Agent": ua] }
        player.replaceCurrentItem(with: AVPlayerItem(asset: AVURLAsset(url: u, options: options)))
    }

    func play() { player.play() }
    func pause() { player.pause() }

    func stop() {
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
}

// MARK: - VLC (MPEG-TS, MKV, AVI … – alles, was AVPlayer nicht kann)

#if canImport(MobileVLCKit)
final class VLCEngine: NSObject, VideoEngine {
    private let player = VLCMediaPlayer()
    private let box = UIView()

    override init() {
        super.init()
        box.backgroundColor = .black
        player.drawable = box
    }

    func view() -> UIView { box }

    func load(url: String, userAgent: String?) {
        guard let u = URL(string: url) else { return }
        let media = VLCMedia(url: u)
        if let ua = userAgent, !ua.isEmpty { media.addOption(":http-user-agent=\(ua)") }
        media.addOption(":network-caching=2000")
        player.media = media
    }

    func play() { player.play() }
    func pause() { player.pause() }
    func stop() { player.stop() }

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
    func hasEnded() -> Bool { player.state == .ended }
    func canPip() -> Bool { false }
    func startPip() {}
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
