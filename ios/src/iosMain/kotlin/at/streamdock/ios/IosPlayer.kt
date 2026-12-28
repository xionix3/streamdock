@file:OptIn(ExperimentalForeignApi::class)

package at.streamdock.ios

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import at.streamdock.app.data.PlayItem
import at.streamdock.app.data.XtreamClient.EpgEntry
import at.streamdock.app.player.LiveRecovery
import at.streamdock.app.player.StallDetector
import at.streamdock.app.sys.currentTimeMillis
import at.streamdock.app.sys.fileSystem
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okio.Path.Companion.toPath
import okio.buffer
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.play
import platform.AVKit.AVPlayerViewController
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIColor
import platform.UIKit.UIView
import platform.UIKit.UIViewAutoresizingFlexibleHeight
import platform.UIKit.UIViewAutoresizingFlexibleWidth
import platform.UIKit.UIViewController

/**
 * Wiedergabe am iPhone/iPad: eigener Player (Compose-Oberfläche [PlayerOverlay]) mit AVPlayer für HLS/MP4
 * (Bild-in-Bild, AirPlay) und VLC für alle anderen Formate (MPEG-TS, MKV, AVI …). Live-TV: Umschalten mit ▲/▼ bzw.
 * Wischen, hängende Streams werden wie am Handy und PC automatisch neu verbunden ([LiveRecovery], [StallDetector]).
 */
internal object IosPlayer {
    class Session(val items: List<PlayItem>, val userAgent: String?)

    var session by mutableStateOf<Session?>(null)
        private set
    var index by mutableStateOf(0)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var controls by mutableStateOf(true)
        private set
    var showList by mutableStateOf(false)
    var paused by mutableStateOf(false)
        private set
    var buffering by mutableStateOf(true)
        private set
    var position by mutableStateOf(0.0)
        private set
    var duration by mutableStateOf(0.0)
        private set
    var pipPossible by mutableStateOf(false)
        private set
    var epg by mutableStateOf<List<EpgEntry>>(emptyList())
        private set
    /** Technik des laufenden Streams ("av"/"vlc") – für die Info-Zeile. */
    var engineKind by mutableStateOf<String?>(null)
        private set

    /** Holt Jetzt/Danach (vom Hauptfenster gesetzt). */
    var epgFetcher: (suspend (PlayItem) -> List<EpgEntry>)? = null

    val current: PlayItem? get() = session?.items?.getOrNull(index)
    val canZap: Boolean get() = (session?.items?.size ?: 0) > 1 && current?.live == true

    /** Hält das Bild der jeweils aktiven Technik; steckt in der Oberfläche (UIKitView). */
    val container: UIView by lazy { UIView().apply { backgroundColor = UIColor.blackColor } }

    private val scope = MainScope()
    private var engine: VideoEngine? = null
    private var recovery: LiveRecovery? = null
    private val stall = StallDetector()
    private var retryJob: Job? = null
    private var zapJob: Job? = null
    private var watchJob: Job? = null
    private var hideJob: Job? = null
    private var messageJob: Job? = null
    private var epgJob: Job? = null
    private var vodFallback = false
    private var vodFailed = false
    private var startedAt = 0L
    /** Anbieter ohne HLS: Live gleich als MPEG-TS über VLC (merkt sich die App bis zum Beenden). */
    private val tsFirst = HashSet<String>()

    private fun now() = currentTimeMillis()
    private fun engineOf(kind: String): VideoEngine? = IosBridge.host?.videoEngine(kind)

    fun play(items: List<PlayItem>, index: Int, userAgent: String?) {
        if (items.isEmpty()) return
        if (engineOf("av") == null) { systemPlayer(items, index, userAgent); return }
        session = Session(items, userAgent)
        this.index = index.coerceIn(0, items.size - 1)
        showList = false
        startCurrent()
        if (watchJob?.isActive != true) watchJob = scope.launch { while (isActive) { delay(1_000); tick() } }
    }

    fun close() {
        keepAwake(false)
        retryJob?.cancel(); zapJob?.cancel(); watchJob?.cancel(); hideJob?.cancel(); messageJob?.cancel(); epgJob?.cancel()
        engine?.stop()
        engine?.view()?.removeFromSuperview()
        engine = null
        engineKind = null
        recovery = null
        session = null
        message = null
        showList = false
        epg = emptyList()
    }

    fun select(i: Int) {
        val s = session ?: return
        if (i !in s.items.indices) return
        index = i
        startCurrent()
    }

    /** Umschalten: Name sofort zeigen, den Sender erst starten, wenn ~½ s nichts mehr kommt (zügig durchblättern). */
    fun zap(delta: Int) {
        val s = session ?: return
        if (!canZap) return
        index = (index + delta).mod(s.items.size)
        retryJob?.cancel()
        zapJob?.cancel()
        message = null
        epg = emptyList()
        showControls()
        zapJob = scope.launch { delay(450); zapJob = null; startCurrent() }
    }

    fun togglePause() {
        val e = engine ?: return
        if (e.isPaused()) {
            // Live nach längerer Pause: neu verbinden statt an der toten Verbindung zu hängen
            val item = current
            if (item?.live == true && now() - pausedAt > 10_000) recovery?.let { load(it.currentUrl) } else e.play()
        } else {
            pausedAt = now()
            e.pause()
        }
        paused = !paused
        showControls()
    }
    private var pausedAt = 0L

    fun seekBy(seconds: Int) {
        val e = engine ?: return
        if (current?.live != false) return
        val pos = e.position()
        if (pos >= 0) e.seekTo((pos + seconds).coerceAtLeast(0.0))
        showControls()
    }

    fun togglePip() { engine?.startPip() }

    fun toggleControls() {
        if (controls) { controls = false; hideJob?.cancel() } else showControls()
    }

    fun showControls() {
        controls = true
        hideJob?.cancel()
        hideJob = scope.launch { delay(4_500); if (!showList) controls = false }
    }

    // ------------------------------------------------------------------ intern
    private fun startCurrent() {
        val item = current ?: return
        retryJob?.cancel(); zapJob?.cancel()
        message = null
        vodFallback = false
        vodFailed = false
        paused = false
        val urls = urlsFor(item)
        recovery = LiveRecovery(urls)
        stall.reset(now())
        startedAt = now()
        load(urls[0])
        showControls()
        loadEpg(item)
    }

    /** Xtream-Live: zuerst als HLS (AVPlayer), dann das Original-MPEG-TS über VLC; danach die Alternativen. */
    private fun urlsFor(item: PlayItem): List<String> {
        val vlc = engineOf("vlc") != null
        val out = ArrayList<String>()
        for (u in listOf(item.url) + item.alternatives) {
            val hls = adapt(item.live, u)
            when {
                hls == u -> out += u
                !vlc -> out += hls
                item.sourceId != null && item.sourceId in tsFirst -> { out += u; out += hls }
                else -> { out += hls; out += u }
            }
        }
        return out.distinct()
    }

    private fun kindFor(url: String): String {
        val path = url.substringBefore('?').lowercase()
        val av = AV_FORMATS.any { path.endsWith(it) }
        return if (av || engineOf("vlc") == null) "av" else "vlc"
    }

    private val AV_FORMATS = listOf(".m3u8", ".mp4", ".m4v", ".mov", ".m4a", ".mp3", ".aac")

    private fun load(url: String, kind: String = kindFor(url)) {
        val e = engineOf(kind) ?: engineOf("av") ?: return
        if (engine !== e) {
            engine?.stop()
            engine?.view()?.removeFromSuperview()
            engine = e
            val v = e.view()
            v.setFrame(container.bounds)
            v.autoresizingMask = UIViewAutoresizingFlexibleWidth or UIViewAutoresizingFlexibleHeight
            container.addSubview(v)
        }
        engineKind = kind
        pipPossible = e.canPip()
        buffering = true
        e.load(url, session?.userAgent)
        e.play()
    }

    private var awake = false

    /** Bildschirm wach halten, solange etwas läuft. AVPlayer macht das selbst, VLC nicht – da sperrte sich das iPhone mitten im Bild. */
    private fun keepAwake(on: Boolean) {
        if (on == awake) return
        awake = on
        UIApplication.sharedApplication.setIdleTimerDisabled(on)
    }

    /** Jede Sekunde: Zustand für die Anzeige, bei Live hängende Streams erkennen. */
    private fun tick() {
        val item = current ?: return
        val e = engine ?: return
        val pos = e.position()
        position = pos.coerceAtLeast(0.0)
        duration = e.duration().coerceAtLeast(0.0)
        buffering = e.isBuffering() || pos < 0
        paused = e.isPaused()
        keepAwake(!paused)
        if (IosShots.uiTest && now() - startedAt < 16_000) log("t=${(now() - startedAt) / 1000}s engine=$engineKind pos=$pos buffering=$buffering error=${e.errorText()}")
        if (retryJob?.isActive == true || zapJob?.isActive == true) { stall.reset(now()); return }
        val err = e.errorText()
        if (!item.live) {
            when {
                err != null && !vodFailed -> vodError(item, err)
                e.hasEnded() -> { val s = session ?: return; if (index < s.items.lastIndex) select(index + 1) else close() }
            }
            return
        }
        when {
            err != null -> return recover("Verbindung unterbrochen")
            e.hasEnded() -> return recover("Stream unterbrochen")
            paused -> { stall.reset(now()); return }
        }
        when (stall.sample(now(), buffering, pos.takeIf { it >= 0 })) {
            StallDetector.Result.STABLE -> {
                recovery?.stable()
                if (engineKind == "vlc") item.sourceId?.let { tsFirst += it }
            }
            StallDetector.Result.BUFFERING -> recover("lädt seit 15 s nicht")
            StallDetector.Result.FROZEN -> recover("Bild steht")
            StallDetector.Result.NONE -> Unit
        }
    }

    /** Film/Serie: AVPlayer kann das Format nicht -> einmal mit VLC versuchen. */
    private fun vodError(item: PlayItem, err: String) {
        if (!vodFallback && engineKind == "av" && engineOf("vlc") != null) {
            vodFallback = true
            say("Anderes Format – spiele mit VLC ab …", 4_000)
            load(item.url, "vlc")
            return
        }
        vodFailed = true
        message = "Wiedergabe nicht möglich: $err"
    }

    /** Neu verbinden: dieselbe Adresse (2×), dann andere Quellen, dann immer wieder mit wachsender Pause (max. 30 s). */
    private fun recover(reason: String) {
        val item = current ?: return
        val r = recovery ?: return
        retryJob?.cancel()
        stall.reset(now())
        val step = r.next(reason, canZap = canZap)
        say(step.message, step.showMs)
        retryJob = scope.launch {
            delay(step.delayMs)
            retryJob = null
            if (current === item && session != null) load(step.url)
        }
    }

    private fun say(text: String, ms: Long) {
        message = text
        messageJob?.cancel()
        messageJob = scope.launch { delay(ms); if (message == text) message = null }
    }

    private fun loadEpg(item: PlayItem) {
        val f = epgFetcher ?: return
        if (!item.live) return
        epgJob?.cancel()
        epgJob = scope.launch {
            val list = runCatching { f(item) }.getOrDefault(emptyList())
            if (current === item) epg = list
        }
    }

    private fun log(line: String) {
        runCatching {
            val sink = fileSystem.appendingSink("${IosApp.dir}/player-log.txt".toPath()).buffer()
            try { sink.writeUtf8(line + "\n") } finally { sink.close() }
        }
    }

    /** Live-Streams von Xtream-Anbietern: „…/123.ts“ → „…/123.m3u8“ (gleicher Stream als HLS für AVPlayer). */
    fun adapt(live: Boolean, u: String): String {
        val path = u.substringBefore('?')
        val query = u.substring(path.length)
        return if (live && path.endsWith(".ts", ignoreCase = true)) path.dropLast(3) + ".m3u8" + query else u
    }

    fun adapt(item: PlayItem): String = adapt(item.live, item.url)

    // ------------------------------------------------------------------ Rückfall: System-Player
    /** Nur wenn die Swift-Seite keine Wiedergabe anbietet (sollte nicht vorkommen). */
    private fun systemPlayer(items: List<PlayItem>, index: Int, userAgent: String?) {
        val item = items.getOrNull(index) ?: return
        val url = NSURL.URLWithString(adapt(item)) ?: return
        val options: Map<Any?, *>? = userAgent?.let { ua -> mapOf<Any?, Any?>("AVURLAssetHTTPHeaderFieldsKey" to mapOf<Any?, Any?>("User-Agent" to ua)) }
        val player = AVPlayer(playerItem = AVPlayerItem(asset = AVURLAsset(uRL = url, options = options)))
        val vc = AVPlayerViewController()
        vc.player = player
        vc.allowsPictureInPicturePlayback = true
        topController()?.presentViewController(vc, animated = true) { player.play() }
    }

    private fun topController(): UIViewController? {
        @Suppress("DEPRECATION")
        var vc = UIApplication.sharedApplication.keyWindow?.rootViewController
        while (vc?.presentedViewController != null) vc = vc.presentedViewController
        return vc
    }
}
