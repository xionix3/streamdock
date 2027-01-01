@file:OptIn(ExperimentalForeignApi::class)

package at.streamdock.ios

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import at.streamdock.app.data.Archive
import at.streamdock.app.data.PlayItem
import at.streamdock.app.data.Positions
import at.streamdock.app.data.Recents
import at.streamdock.app.data.XtreamClient.EpgEntry
import at.streamdock.app.player.ArchiveTrack
import at.streamdock.app.player.LiveRecovery
import at.streamdock.app.player.SleepTimer
import at.streamdock.app.player.StallDetector
import at.streamdock.app.sys.currentTimeMillis
import at.streamdock.app.sys.fileSystem
import at.streamdock.app.ui.AppViewModel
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
import kotlin.math.abs

/**
 * Wiedergabe am iPhone/iPad: eigener Player (Compose-Oberfläche [PlayerOverlay]) mit AVPlayer für HLS/MP4
 * (Bild-in-Bild, AirPlay) und VLC für alle anderen Formate (MPEG-TS, MKV, AVI …). Live-TV: Umschalten mit ▲/▼ bzw.
 * Wischen, hängende Streams werden wie am Handy und PC automatisch neu verbunden ([LiveRecovery], [StallDetector]).
 */
internal object IosPlayer {
    class Session(val items: List<PlayItem>, val userAgent: String?)
    /** Ton- bzw. Untertitelspur. */
    class Track(val id: Int, val name: String, val on: Boolean)

    private val kv = UserDefaultsKv()
    /** Merkt sich, wie weit Filme und Folgen angesehen sind (von [IosApp] gesetzt). */
    var positions: Positions? = null
    var recents: Recents? = null

    var session by mutableStateOf<Session?>(null)
        private set
    var index by mutableStateOf(0)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var controls by mutableStateOf(true)
        private set
    /** Offene Seitenleiste: "channels" = Senderliste bzw. Folgen, "av" = Ton & Bild. */
    var panel by mutableStateOf<String?>(null)
        private set
    /** Läuft klein unten weiter, während man in der App einen anderen Sender sucht. */
    var mini by mutableStateOf(false)
        private set
    /** Bild füllen (Ränder abschneiden) statt ganz zeigen. */
    var fill by mutableStateOf(kv.getBoolean("playerFill", false))
        private set
    /** Ton läuft weiter, wenn man das iPhone sperrt oder eine andere App öffnet. */
    var background by mutableStateOf(kv.getBoolean("playerBackground", true))
        private set
    var audio by mutableStateOf<List<Track>>(emptyList())
        private set
    var subtitles by mutableStateOf<List<Track>>(emptyList())
        private set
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
    private var epgAt = 0L
    private var vodFallback = false
    private var vodFailed = false
    private var startedAt = 0L
    /** Seit wann der Sender ohne Hänger läuft; schon als „zuletzt gesehen“ gemerkt. */
    private var playingSince = 0L
    private var counted: PlayItem? = null
    /** Anbieter ohne HLS: Live gleich als MPEG-TS über VLC (merkt sich die App bis zum Beenden). */
    private val tsFirst = HashSet<String>()

    private fun now() = currentTimeMillis()
    private fun engineOf(kind: String): VideoEngine? = IosBridge.host?.videoEngine(kind)

    fun play(items: List<PlayItem>, index: Int, userAgent: String?) {
        if (items.isEmpty()) return
        if (engineOf("av") == null) { systemPlayer(items, index, userAgent); return }
        notePosition(now = true)
        val i = index.coerceIn(0, items.size - 1)
        // Läuft genau dieser Sender schon klein: nur groß machen, nicht neu verbinden (außer er ist gestört)
        val same = mini && healthy() && items[i].live && items[i].url == current?.url
        session = Session(items, userAgent)
        this.index = i
        panel = null
        mini = false
        if (same) showControls() else startCurrent()
        listenToSystem()
        if (watchJob?.isActive != true) {
            sleep.check(playing = false)                 // inzwischen abgelaufen: nicht gleich wieder ausschalten
            watchJob = scope.launch { while (isActive) { delay(1_000); checkSleep(); tick() } }
        }
    }

    // ------------------------------------------------ Einschlaf-Timer
    private val sleep = SleepTimer()
    /** Minuten bis zum Ende der Wiedergabe, null = aus. */
    var sleepLeft by mutableStateOf<Int?>(null)
        private set
    /** Gewählte Zeit in Minuten. */
    val sleepChosen: Int? get() = if (sleepLeft != null) sleep.chosen else null

    fun sleepIn(minutes: Int) {
        when {
            minutes <= 0 -> sleep.off()
            IosShots.uiTest && minutes == 15 -> sleep.startSeconds(20)       // der Test wartet nicht so lange
            else -> sleep.start(minutes)
        }
        sleepLeft = sleep.left()
        showControls()
    }

    private fun checkSleep() {
        when (sleep.check(playing = session != null)) {
            SleepTimer.Event.SOON -> say(SleepTimer.SOON_TEXT, 10_000)
            SleepTimer.Event.OVER -> close()
            SleepTimer.Event.NONE -> Unit
        }
        sleepLeft = sleep.left()
    }

    /** Live-TV klein weiterlaufen lassen; ist es gestört oder angehalten, stattdessen beenden. */
    fun shrink() {
        if (current?.live != true || !healthy() || paused) { close(); return }
        panel = null
        controls = false
        mini = true
    }

    fun enlarge() { mini = false; showControls() }

    private fun healthy() = engine != null && message == null && !buffering && retryJob?.isActive != true && zapJob?.isActive != true

    fun openPanel(name: String?) {
        panel = if (panel == name) null else name
        if (panel == "av") refreshTracks()
        showControls()
    }

    fun close() {
        notePosition(now = true)
        seekJob?.cancel()
        show = null
        goal = null
        tellSystem(null)
        keepAwake(false)
        retryJob?.cancel(); zapJob?.cancel(); watchJob?.cancel(); hideJob?.cancel(); messageJob?.cancel(); epgJob?.cancel()
        engine?.stop()
        engine?.view()?.removeFromSuperview()
        engine = null
        engineKind = null
        recovery = null
        session = null
        message = null
        panel = null
        mini = false
        epg = emptyList()
    }

    fun select(i: Int) {
        val s = session ?: return
        if (i !in s.items.indices) return
        notePosition(now = true)
        index = i
        startCurrent()
    }

    /** Der zuletzt gesehene Sender vor dem laufenden (null = noch keiner). */
    val last: Recents.Stop? get() = current?.takeIf { it.live }?.let { recents?.last(it) }

    /** Zurück zum letzten Sender, samt der Liste, aus der er kam – nochmal wechselt hin und her. */
    fun toLast() {
        val s = session ?: return
        val to = recents?.jump(s.items, index) ?: return
        session = Session(to.items, s.userAgent)
        index = to.index
        startSoon()
    }

    /** Umschalten: Name sofort zeigen, den Sender erst starten, wenn ~½ s nichts mehr kommt (zügig durchblättern). */
    fun zap(delta: Int) {
        val s = session ?: return
        if (!canZap) return
        index = (index + delta).mod(s.items.size)
        startSoon()
    }

    private fun startSoon() {
        retryJob?.cancel()
        zapJob?.cancel()
        message = null
        epg = emptyList()
        showControls()
        zapJob = scope.launch { delay(450); zapJob = null; startCurrent() }
    }

    fun togglePause() {
        val e = engine ?: return
        if (held || e.isPaused()) goOn(e) else hold(e)
        showControls()
    }
    private var pausedAt = 0L
    /** Angehalten – auch wenn die Technik dahinter gerade gar nichts abspielt (z. B. mitten im Neuverbinden). */
    private var held = false
    /** Ein Anruf (Wecker, Siri …) hat das laufende Bild angehalten: danach geht es von selbst weiter. */
    private var cutOff = false

    private fun hold(e: VideoEngine) {
        pausedAt = now()
        if (retryJob?.isActive == true) { retryJob?.cancel(); retryJob = null; pausedAt = 0 }       // später gleich neu verbinden
        held = true
        left = false
        paused = true
        e.pause()
        notePosition(now = true)
    }

    private fun goOn(e: VideoEngine) {
        held = false
        cutOff = false
        left = false
        paused = false
        // Live nach längerer Pause: neu verbinden statt an der toten Verbindung zu hängen
        val r = recovery
        if (current?.live == true && r != null && now() - pausedAt > 10_000) load(r.currentUrl) else e.play()
    }

    // ------------------------------------------------ iPhone gesperrt bzw. andere App vorne
    private var hidden = false
    /** Lief beim Weggehen und wurde seither nicht vom Benutzer angehalten: Steht es beim Zurückkommen, geht es von selbst weiter. */
    private var left = false
    private var leftAt = 0L
    /** Lief so lange als Bild-in-Bild oder über AirPlay – dort angehalten bzw. geschlossen heißt angehalten. */
    private var outside = false

    fun onBackground() {
        val e = engine ?: return
        if (session == null) return
        hidden = true
        outside = false
        notePosition(now = true)                     // iOS darf die App ab jetzt jederzeit beenden
        left = !held && !paused
        leftAt = now()
        if (left) pausedAt = leftAt
        if (background) e.setHidden(true)
    }

    /** Kein Ton im Hintergrund gewünscht: AVPlayer hält iOS meist selbst an, VLC nie. Nicht bei Bild-in-Bild – ob das aufgeht, zeigt sich erst hier. */
    private fun quiet(e: VideoEngine) {
        if (background || !left || held || e.isPaused() || now() - leftAt < 1_500 || e.isElsewhere()) return
        hold(e)
        left = true
    }

    fun onForeground() {
        val e = engine
        if (hidden && e != null && session != null) {
            e.setHidden(false)
            if (left && !outside && (held || e.isPaused())) goOn(e)
        }
        hidden = false
        left = false
        retryNow()
    }

    private fun interrupted(on: Boolean, resume: Boolean) {
        val e = engine ?: return
        if (on) { if (!held) { hold(e); cutOff = true } } else if (cutOff) { cutOff = false; if (resume && held) goOn(e) }
    }

    /** Kopfhörer abgezogen: anhalten statt auf einmal laut weiterzuspielen (bei AVPlayer macht das iOS, bei VLC niemand). */
    private fun headphonesGone() {
        val e = engine ?: return
        cutOff = false
        if (!held) { hold(e); showControls() }
    }

    fun seekTo(seconds: Double) {
        val e = engine ?: return
        if (current?.live != false) return
        show?.let { seekShow(it, e, seconds.toLong()); return }
        val to = seconds.coerceIn(0.0, if (duration > 1) duration - 1 else Double.MAX_VALUE)
        e.seekTo(to)
        position = to
        target = to
        targetUntil = now() + 3_000
        jumps++
        showControls()
    }

    fun seekBy(seconds: Int) = seekTo(position + seconds)

    // ------------------------------------------------ Gespeicherte Sendung (Archiv des Anbieters)
    /** null = Sender, Film oder Folge. */
    var show by mutableStateOf<ArchiveTrack?>(null)
        private set
    /** Der geöffnete Abschnitt läuft; dorthin wird gerade gespult (Sekunden seit Beginn der Sendung). */
    private var opened = false
    private var goal: Long? = null
    private var openedAt = 0L
    private var seekJob: Job? = null

    /** Öffnen ab dieser Stelle. */
    private fun openShow(at: Long) {
        val t = show ?: return
        val ahead = t.open(at)
        stall.reset(now())
        // Läuft die Sendung noch, finge der Player ohne Angabe beim laufenden Bild an
        load(t.url, startAt = maxOf(ahead.toDouble(), 0.1))
        opened = false
        openedAt = now()
        goal = t.base + ahead
        target = -1.0
        position = maxOf(t.base + ahead, 0L).toDouble()
        duration = t.length.toDouble()
    }

    /** Zu dieser Stelle. Muss dafür neu verbunden werden, erst, wenn man kurz nicht mehr tippt. */
    private fun seekShow(t: ArchiveTrack, e: VideoEngine, seconds: Long) {
        val from = position.toLong()
        val to = seconds.coerceIn(0L, maxOf(t.available - 30, 0L))
        val inside = to - t.base
        val here = t.seekable && opened && goal == null && inside >= 0 && inside < e.duration() - 5
        position = to.toDouble()
        jumps++
        showControls()
        if (here) {
            e.seekTo(inside.toDouble())
            target = position
            targetUntil = now() + 3_000
            return
        }
        goal = to
        seekJob?.cancel()
        seekJob = scope.launch { delay(700); seekJob = null; if (show === t) openShow(t.target(from, to)) }
    }

    /** Der geöffnete Abschnitt ist zu Ende bzw. abgerissen oder ging gar nicht erst auf. */
    private fun showOver(t: ArchiveTrack, item: PlayItem) {
        val at = goal ?: position.toLong()
        if (!opened) {
            if (t.next()) openShow(at) else { vodFailed = true; message = "Diese Sendung hat dein Anbieter nicht (mehr) gespeichert." }
            return
        }
        when (t.ended(at)) {
            ArchiveTrack.End.ON -> openShow(at)
            ArchiveTrack.End.LIVE -> if (t.show.live != null) goLive() else close()
            ArchiveTrack.End.BROKEN -> { vodFailed = true; message = "Hier endet, was dein Anbieter gespeichert hat." }
            ArchiveTrack.End.OVER -> { positions?.note(item, t.length, t.length, last = true, now = true); position = 0.0; close() }
        }
    }

    /** Läuft die Sendung noch? Dann geht es vom Archiv auch zurück zum laufenden Bild. */
    fun canGoLive(): Boolean = show?.show?.let { it.live != null && now() / 1000 < it.endsAt } == true
    fun goLive() { val item = current ?: return; show?.show?.live?.let { replace(item, it) } }

    /** Statt des Senders seine gespeicherte Sendung zeigen bzw. umgekehrt – die Senderliste bleibt dieselbe. */
    fun replace(old: PlayItem, new: PlayItem) {
        val s = session ?: return
        if (current !== old) return
        notePosition(now = true)
        session = Session(s.items.toMutableList().also { it[index] = new }, s.userAgent)
        startCurrent()
    }

    /** Laufende Sendung von Anfang an, soweit sie der Anbieter gespeichert hat. */
    fun fromStart(vm: AppViewModel) {
        val item = current ?: return
        scope.launch { vm.fromStart(item)?.let { replace(item, it) } ?: say("Diese Sendung ist nicht von Anfang an gespeichert.", 5_000) }
    }

    /** Jede Sekunde: Stelle in der Sendung, Ende oder Störung erkennen. */
    private fun tickShow(t: ArchiveTrack, e: VideoEngine, item: PlayItem, raw: Double) {
        if (!opened && raw >= 0 && !e.isBuffering() && seekJob?.isActive != true) { opened = true; goal = null; t.works() }
        if (opened && goal == null && raw >= 0) {
            val pos = t.position(raw)
            if (target < 0 || abs(pos - target) < 5 || now() > targetUntil) { target = -1.0; position = pos.coerceIn(0.0, t.length.toDouble()) }
        }
        duration = t.length.toDouble()
        if (held || paused || vodFailed || seekJob?.isActive == true) { stall.reset(now()); return }
        val stuck = stall.sample(now(), buffering, raw.takeIf { it >= 0 })
        val over = e.errorText() != null || e.hasEnded() || stuck == StallDetector.Result.BUFFERING || stuck == StallDetector.Result.FROZEN ||
            !opened && now() - openedAt > 25_000
        if (over) showOver(t, item)
    }

    // ------------------------------------------------ Ton, Untertitel, Bild
    private fun readTracks(kind: String): List<Track> = engine?.tracks(kind).orEmpty().lines().mapNotNull { line ->
        val p = line.split('|')
        if (p.size == 3) p[0].toIntOrNull()?.let { Track(it, p[1], p[2] == "1") } else null
    }

    fun refreshTracks() { audio = readTracks("audio"); subtitles = readTracks("sub") }

    /** [id] -1 = keine (Untertitel aus). */
    fun selectTrack(kind: String, id: Int) {
        engine?.selectTrack(kind, id)
        scope.launch { delay(300); refreshTracks() }
    }

    fun changeFill(on: Boolean) {
        fill = on
        kv.putBoolean("playerFill", on)
        engine?.setFill(on)
    }

    fun changeBackground(on: Boolean) {
        background = on
        kv.putBoolean("playerBackground", on)
        engine?.setBackground(on)
    }

    fun togglePip() { engine?.startPip() }

    fun toggleControls() {
        if (controls) { controls = false; hideJob?.cancel() } else showControls()
    }

    fun showControls() {
        controls = true
        hideJob?.cancel()
        hideJob = scope.launch { delay(if (IosShots.uiTest) 15_000 else 4_500); if (panel == null) controls = false }     // Test: Knöpfe erst suchen
    }

    // ------------------------------------------------------------------ intern
    private fun startCurrent() {
        val item = current ?: return
        session = session?.let { s -> Archive.restore(s.items, index).let { if (it === s.items) s else Session(it, s.userAgent) } }
        retryJob?.cancel(); zapJob?.cancel(); seekJob?.cancel()
        goal = null
        show = item.archive?.let { ArchiveTrack(it) }
        message = null
        vodFallback = false
        vodFailed = false
        filmTries = 0
        paused = false
        held = false
        cutOff = false
        val urls = urlsFor(item)
        recovery = LiveRecovery(urls)
        stall.reset(now())
        startedAt = now()
        playingSince = 0
        // Film bzw. Folge: dort weiter, wo man aufgehört hat
        val from = positions?.startAt(item) ?: 0L
        if (show != null) { recovery = null; openShow(from) } else load(urls[0], startAt = from.toDouble())
        if (from > 0) say("Weiter ab ${Positions.clock(from)}", 5_000)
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

    /** Stelle, zu der gerade gesprungen wird: Bis dahin meldet die Wiedergabe noch die alte. */
    private var target = -1.0
    private var targetUntil = 0L
    private var filmTries = 0
    private var tornAt = 0.0

    private fun load(url: String, kind: String = kindFor(url), startAt: Double = 0.0) {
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
        position = startAt
        duration = 0.0
        target = if (startAt > 0) startAt else -1.0
        targetUntil = Long.MAX_VALUE
        audio = emptyList()
        subtitles = emptyList()
        e.setBackground(background)
        e.load(url, session?.userAgent, startAt)
        e.setFill(fill)
        e.play()
    }

    /** Stand von Film bzw. Folge merken (für „Weiterschauen“). */
    private fun notePosition(now: Boolean = false) {
        val item = current ?: return
        if (item.live || engine == null || position <= 0) return
        positions?.note(item, position.toLong(), duration.toLong(), last = index == session?.items?.lastIndex, now = now)
    }

    // ------------------------------------------------ Sperrbildschirm, Kontrollzentrum, Kopfhörertasten
    private var told = ""
    private var jumps = 0
    private var listening = false

    private fun tellSystem(item: PlayItem?) {
        val sec = now() / 1000
        val show = epg.firstOrNull { it.start <= sec && (it.end == 0L || it.end > sec) }?.title.takeIf { item?.live == true }
        val key = if (item == null) "" else "${item.title}|$show|$paused|${duration.toLong()}|$jumps"
        if (key == told) return
        told = key
        IosBridge.host?.nowPlaying(item?.title, show, item?.logo, item?.live == true, (session?.items?.size ?: 0) > 1, paused, position, duration)
    }

    private fun listenToSystem() {
        if (listening) return
        listening = true
        IosBridge.host?.setRemote(object : RemoteControl {
            override fun play(mode: Int) { if (session != null && (mode < 0 || (mode == 1) == paused)) togglePause() }
            override fun step(delta: Int) { if (canZap) zap(delta) else if (current?.live == false) select(index + delta) }
            override fun seekTo(seconds: Double) = this@IosPlayer.seekTo(seconds)
            override fun skip(seconds: Int) = seekBy(seconds)
            override fun interrupted(on: Boolean, resume: Boolean) { if (session != null) this@IosPlayer.interrupted(on, resume) }
            override fun headphonesGone() { if (session != null) this@IosPlayer.headphonesGone() }
        })
    }

    private var awake = false
    private var ticks = 0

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
        val stored = show
        if (stored == null && pos >= 0) {
            if (target >= 0 && targetUntil == Long.MAX_VALUE) targetUntil = now() + 5_000      // erst jetzt ist der Film geladen
            if (target < 0 || abs(pos - target) < 5 || now() > targetUntil) { target = -1.0; position = pos }
        }
        val length = e.duration()
        if (stored == null && length > 0) duration = length
        buffering = e.isBuffering() || pos < 0
        if (hidden) {
            if (background) e.setHidden(true)                // auch nach dem Umschalten am Sperrbildschirm
            if (e.isElsewhere()) outside = true
            quiet(e)
        }
        // Über das kleine System-Fenster (Bild-in-Bild) wieder gestartet
        if (held && pos >= 0 && !e.isPaused() && now() - pausedAt > 3_000) { held = false; cutOff = false }
        paused = held || e.isPaused()
        keepAwake(!paused)
        tellSystem(item)
        if (panel == "av") refreshTracks()
        if (++ticks % 10 == 0 && !paused) notePosition()
        // Sendung zu Ende: Jetzt/Danach neu holen (gibt es kein Programm, alle zehn Minuten nachsehen)
        val until = epg.firstOrNull()?.end ?: (epgAt / 1000 + 600)
        if (item.live && until in 1..now() / 1000 && now() - epgAt > 60_000) loadEpg(item)
        if (filmTries > 0 && position > tornAt + 60) filmTries = 0
        if (IosShots.uiTest && now() - startedAt < 16_000) log("t=${(now() - startedAt) / 1000}s engine=$engineKind pos=$pos buffering=$buffering error=${e.errorText()}")
        if (stored != null) { tickShow(stored, e, item, pos); return }
        if (held || retryJob?.isActive == true || zapJob?.isActive == true) { stall.reset(now()); return }
        val err = e.errorText()
        if (!item.live) {
            when {
                err != null && !vodFailed -> vodError(item, err)
                e.hasEnded() && !vodFailed -> filmEnded(item)
            }
            return
        }
        when {
            err != null -> return recover("Verbindung unterbrochen")
            e.hasEnded() -> return recover("Stream unterbrochen")
            paused -> { stall.reset(now()); return }
        }
        if (buffering) playingSince = 0 else if (playingSince == 0L) playingSince = now()
        if (playingSince > 0 && now() - playingSince > Recents.STAY_MS && counted !== item) { counted = item; session?.let { recents?.watched(it.items, index) } }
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

    /** Verbindung mitten im Film weg: dort weiter, wo es abriss (höchstens dreimal). */
    private fun filmAgain(item: PlayItem): Boolean {
        if (filmTries >= 3) return false
        filmTries++
        tornAt = position
        say("Verbindung unterbrochen – weiter ab ${Positions.clock(position.toLong())}", 5_000)
        load(item.url, engineKind ?: kindFor(item.url), startAt = position)
        return true
    }

    /** Folge zu Ende: gleich die nächste. Film bzw. letzte Folge: zurück in die App. */
    private fun filmEnded(item: PlayItem) {
        val s = session ?: return
        // Mitten im Film „zu Ende“ heißt: Der Anbieter hat die Verbindung getrennt
        if (duration - position > maxOf(60.0, duration / 10)) {
            if (!filmAgain(item)) { vodFailed = true; message = "Verbindung zum Anbieter unterbrochen" }
            return
        }
        val dur = maxOf(duration.toLong(), positions?.get(item.key)?.dur ?: 0L)
        if (dur > 0) positions?.note(item, dur, dur, last = index == s.items.lastIndex, now = true)
        if (index < s.items.lastIndex) { index++; startCurrent() } else { position = 0.0; close() }
    }

    /** Film/Serie: AVPlayer kann das Format nicht -> einmal mit VLC versuchen. */
    private fun vodError(item: PlayItem, err: String) {
        if (position > 10 && target < 0 && filmAgain(item)) return
        if (!vodFallback && engineKind == "av" && engineOf("vlc") != null) {
            vodFallback = true
            say("Anderes Format – spiele mit VLC ab …", 4_000)
            load(item.url, "vlc", startAt = position)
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

    /** App wieder vorne: einen Versuch, der noch wartet, gleich machen. */
    fun retryNow() {
        val r = recovery ?: return
        if (retryJob?.isActive != true || held || session == null) return
        retryJob?.cancel()
        retryJob = null
        r.stable()
        stall.reset(now())
        load(r.currentUrl)
    }

    private fun say(text: String, ms: Long) {
        message = text
        messageJob?.cancel()
        messageJob = scope.launch { delay(ms); if (message == text) message = null }
    }

    private fun loadEpg(item: PlayItem) {
        val f = epgFetcher ?: return
        if (!item.live) return
        epgAt = now()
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
