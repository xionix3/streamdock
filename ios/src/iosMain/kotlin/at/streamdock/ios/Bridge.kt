package at.streamdock.ios

import platform.UIKit.UIView

/*
 * Brücke zur Swift-Seite (iosApp/iosApp/Native.swift): Videowiedergabe mit AVPlayer bzw. VLC und der QR-Scanner.
 * Bewusst klein und nur mit einfachen Typen – alles hier steht im Objective-C-Header von StreamDockKit.
 */

/** Eine Wiedergabe-Technik (AVPlayer oder VLC). Wird vom Player regelmäßig abgefragt. */
interface VideoEngine {
    /** Ansicht mit dem Bild – wird in den Player eingesetzt. */
    fun view(): UIView
    fun load(url: String, userAgent: String?)
    fun play()
    fun pause()
    fun stop()
    /** Position in Sekunden, < 0 = noch keine (verbindet bzw. lädt). */
    fun position(): Double
    /** Länge in Sekunden, < 0 = unbekannt bzw. Live. */
    fun duration(): Double
    fun seekTo(seconds: Double)
    /** Wartet auf Daten. */
    fun isBuffering(): Boolean
    /** Vom Benutzer angehalten. */
    fun isPaused(): Boolean
    /** Fehler beim Abspielen (Text) oder null. */
    fun errorText(): String?
    /** Datei bzw. Stream zu Ende. */
    fun hasEnded(): Boolean
    /** Bild-in-Bild möglich (nur AVPlayer). */
    fun canPip(): Boolean
    fun startPip()
}

/** Ergebnis des QR-Scanners. */
interface ScanCallback {
    /** Gescannter Text, null = abgebrochen. */
    fun onScanned(text: String?)
    /** Kamera nicht verfügbar bzw. nicht erlaubt. */
    fun onError(message: String)
}

/** Von der Swift-Seite beim Start gesetzt ([IosBridge.host]). */
interface NativeHost {
    /** "av" = AVPlayer (HLS/MP4, Bild-in-Bild, AirPlay), "vlc" = alle anderen Formate; null = nicht vorhanden. */
    fun videoEngine(kind: String): VideoEngine?
    fun scanQr(callback: ScanCallback)
}

object IosBridge {
    var host: NativeHost? = null
}
