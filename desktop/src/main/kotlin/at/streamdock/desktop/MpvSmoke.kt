package at.streamdock.desktop

import java.io.File

/**
 * Selbsttest der Bildausgabe in den Speicher (macOS-Weg) – läuft in der CI ohne Bildschirm:
 *   ./gradlew :desktop:mpvSmoke -Purl=<Stream>
 * Lädt libmpv, startet mpv ohne Fenster, spielt den Stream und prüft, dass Bilder mit Inhalt ankommen.
 */
fun main(args: Array<String>) {
    val url = args.firstOrNull() ?: "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8"
    println("libmpv: " + MpvLib.versionText + (MpvLib.error?.let { " – $it" } ?: ""))
    if (MpvLib.lib == null) kotlin.system.exitProcess(2)
    val dir = File(System.getProperty("java.io.tmpdir"), "streamdock-smoke").apply { mkdirs() }
    val player = MpvPlayer.create(0, dir, null, object : MpvListener {
        override fun onEndFile(reason: Int, error: Int) { if (reason == 4) println("Fehler beim Abspielen: $error") }
    }, volume = 0, hwdec = false)
    val r = player.frames ?: run { println("keine Bildausgabe"); kotlin.system.exitProcess(3) }
    var frames = 0
    var nonBlack = 0
    r.resize(640, 360)
    r.onFrame = { px, w, h ->
        frames++
        var lit = 0
        var i = 0
        while (i < px.size) {                       // jedes 64. Pixel: B, G, R
            if ((px[i].toInt() and 0xff) + (px[i + 1].toInt() and 0xff) + (px[i + 2].toInt() and 0xff) > 60) lit++
            i += 4 * 64
        }
        if (lit > 50) nonBlack++
        if (frames == 1) println("erstes Bild: ${w}×$h")
    }
    player.load(url)
    val until = System.currentTimeMillis() + 45_000
    while (System.currentTimeMillis() < until && nonBlack < 10) Thread.sleep(200)
    // Die Überwachung im Player (StallDetector) liest diese Eigenschaften – müssen da sein und die Position muss laufen
    // (kommen als Meldungen von mpv, auf ausgelasteten Rechnern etwas nach dem ersten Bild)
    val wait = System.currentTimeMillis() + 5_000
    while (System.currentTimeMillis() < wait && listOf("time-pos", "paused-for-cache", "idle-active").any { player.get(it) == null }) Thread.sleep(50)
    val pos1 = player.get("time-pos")?.toDoubleOrNull()
    val cache = player.get("paused-for-cache")
    val idle = player.get("idle-active")
    Thread.sleep(1500)
    val pos2 = player.get("time-pos")?.toDoubleOrNull()
    player.destroy()
    println("Bilder: $frames, davon mit Inhalt: $nonBlack · time-pos $pos1 -> $pos2 · paused-for-cache $cache · idle-active $idle")
    val watchOk = pos1 != null && pos2 != null && pos2 > pos1 && cache in setOf("yes", "no") && idle == "no"
    if (!watchOk) println("Eigenschaften für die Stream-Überwachung fehlen")
    val awakeOk = !com.sun.jna.Platform.isMac() || (StayAwake.set(true) && held() && StayAwake.set(false) && !held())
    println("Bildschirm wach halten: " + if (awakeOk) "ok" else "klappt nicht")
    kotlin.system.exitProcess(if (nonBlack >= 10 && watchOk && awakeOk) 0 else 1)
}

/** Kennt macOS unsere Anmeldung „Bildschirm anlassen“? */
private fun held(): Boolean =
    ProcessBuilder("pmset", "-g", "assertions").start().inputStream.bufferedReader().readText().contains("StreamDock spielt ab")
