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
    /** [startAt] = Stelle in Sekunden, an der es losgeht (0 = von vorn). */
    fun load(url: String, userAgent: String?, startAt: Double)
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
    /** Das Bild läuft gerade außerhalb der App (Bild-in-Bild, AirPlay). */
    fun isElsewhere(): Boolean
    /** Spuren zur Auswahl ([kind] = "audio" bzw. "sub"): je Zeile „Nummer|Name|1“, letzte Stelle 1 = läuft gerade, sonst 0. */
    fun tracks(kind: String): String
    /** Spur wählen, -1 = keine (Untertitel aus). */
    fun selectTrack(kind: String, id: Int)
    /** Bild füllen (Ränder abschneiden) oder ganz zeigen. */
    fun setFill(on: Boolean)
    /** Ton weiter, wenn man das iPhone sperrt oder eine andere App öffnet? Bild-in-Bild geht unabhängig davon. */
    fun setBackground(sound: Boolean)
    /** Die App ist nicht zu sehen, der Ton läuft weiter ([on]) – bzw. sie ist wieder da. */
    fun setHidden(on: Boolean)
}

/** Tasten am Sperrbildschirm, im Kontrollzentrum und am Kopfhörer; Unterbrechungen durch das iPhone. */
interface RemoteControl {
    /** 1 = weiter, 0 = Pause, -1 = umschalten. */
    fun play(mode: Int)
    /** Nächster (1) bzw. voriger (-1) Sender, bei Serien die Folge. */
    fun step(delta: Int)
    fun seekTo(seconds: Double)
    /** Film: um so viele Sekunden vor bzw. zurück (negativ). */
    fun skip(seconds: Int)
    /** Anruf, Wecker, Siri …: [on] = beginnt gerade, sonst vorbei; [resume] = iOS empfiehlt, wieder weiterzuspielen. */
    fun interrupted(on: Boolean, resume: Boolean)
    /** Kopfhörer abgezogen bzw. getrennt. */
    fun headphonesGone()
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
    fun setRemote(remote: RemoteControl)
    /** Was gerade läuft, für Sperrbildschirm und Kontrollzentrum (title = null: nichts mehr). [detail] = Sendung, [logo] = Bildadresse,
     *  [steps] = es gibt noch andere Sender bzw. Folgen (⏮/⏭). */
    fun nowPlaying(title: String?, detail: String?, logo: String?, live: Boolean, steps: Boolean, paused: Boolean, position: Double, duration: Double)
}

object IosBridge {
    var host: NativeHost? = null
}
