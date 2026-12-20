import SwiftUI
import AVFoundation
import StreamDockKit

/// Einstieg der iPhone-/iPad-App: die gesamte Oberfläche kommt aus Kotlin (Compose Multiplatform, Modul :ios).
@main
struct StreamDockApp: App {
    init() {
        // Ton auch im Stumm-Modus und im Hintergrund (Bild-in-Bild, Sperrbildschirm)
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
        // Wiedergabe (AVPlayer/VLC) und QR-Scanner kommen aus Swift (Native.swift)
        IosBridge.shared.host = NativeBridgeHost()
    }

    var body: some Scene {
        WindowGroup {
            ZStack {
                Color(red: 0.043, green: 0.051, blue: 0.063).ignoresSafeArea()
                ComposeView().ignoresSafeArea(.keyboard)
            }
            .preferredColorScheme(.dark)
        }
    }
}

struct ComposeView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}
