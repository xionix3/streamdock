package at.streamdock.desktop

import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import at.streamdock.app.ui.editableGroups
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.ViewDay
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import at.streamdock.app.data.Archive
import at.streamdock.app.data.KeyValueStore
import at.streamdock.app.data.PlayItem
import at.streamdock.app.data.PlaylistConfig
import at.streamdock.app.data.Positions
import at.streamdock.app.data.Recents
import at.streamdock.app.data.XtreamClient.EpgEntry
import at.streamdock.app.player.ArchiveTrack
import at.streamdock.app.player.ChannelNumber
import at.streamdock.app.player.LiveRecovery
import at.streamdock.app.player.SleepTimer
import at.streamdock.app.player.StallDetector
import at.streamdock.app.reminders.Reminder
import at.streamdock.app.ui.AppViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.awt.event.KeyEvent
import java.io.File
import kotlin.math.abs

/** Zustand der Wiedergabe (Senderliste, Vollbild, kleines Bild, Lautstärke, Spuren, Ausfallsicherung). */
class PlayerController(
    private val dataDir: File, private val kv: KeyValueStore, private val positions: Positions, private val recents: Recents,
    private val userAgent: () -> String?,
) : MpvListener {

    /** Frage über dem Bild (fällige Erinnerung, laufende Aufnahme) – ein Dialog der App läge am PC hinter dem Videofenster. */
    class Question(
        val title: String, val text: String, val confirm: String, val onDecline: () -> Unit = {}, val decline: String = "Hier bleiben",
        val other: Pair<String, () -> Unit>? = null, val onConfirm: () -> Unit,
    )

    data class Session(val items: List<PlayItem>, val playlists: Map<String, PlaylistConfig>)

    var session by mutableStateOf<Session?>(null)
        private set
    var index by mutableStateOf(0)
        private set
    var fullscreen by mutableStateOf(false)
    /** Läuft klein unten im Hauptfenster weiter, während man einen anderen Sender sucht. */
    var mini by mutableStateOf(false)
        private set
    /** Eigenes kleines Fenster, das über den anderen Programmen bleibt („Bild im Bild“). Das Fenster selbst ändert Main.kt. */
    var popup by mutableStateOf(false)
        private set
    /** Zurück aus einem laufenden Live-Sender: klein weiterlaufen lassen (Einstellungen → Wiedergabe). */
    var miniOnBack by mutableStateOf(kv.getBoolean("playerMini", true))
        private set
    var question by mutableStateOf<Question?>(null)
    /** Gerade wird in ein Feld im Player getippt – dann gehören die Tasten dem Feld. */
    var typing = false
    var showList by mutableStateOf(true)
    /** Seitenleiste: "channels" = Senderliste, "av" = Ton & Bild, "fav" = zu Favoriten */
    var panel by mutableStateOf("channels")
    var paused by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var epg by mutableStateOf<List<EpgEntry>>(emptyList())
        private set
    var volume by mutableFloatStateOf(kv.getInt("playerVolume", 100).toFloat())
        private set
    var muted by mutableStateOf(false)
        private set
    var tracks by mutableStateOf<List<MpvPlayer.Track>>(emptyList())
        private set
    var aspect by mutableStateOf("auto")
        private set
    var hwdec by mutableStateOf(kv.getBoolean("playerHwdec", true))
        private set
    /** Programm des laufenden Senders unten einblenden (E / G) */
    var showGuide by mutableStateOf(kv.getBoolean("playerGuide", false))
        private set

    /** Wird vom App-Fenster gesetzt (holt Jetzt/Danach über die gemeinsame App-Logik). */
    var epgFetcher: (suspend (PlayItem) -> List<EpgEntry>)? = null

    private var mpv: MpvPlayer? = null
    private var owner: Any? = null
    private var resumeAt = 0.0
    private var savedVolume = volume.toInt()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    val recorder = Recorder(scope, Recordings(kv), userAgent)
    /** Gespeicherte Sendung des Anbieters, null = Sender, Film oder Folge. */
    var track by mutableStateOf<ArchiveTrack?>(null)
        private set
    /** Der geöffnete Abschnitt läuft; dorthin wird gerade gespult (Sekunden seit Beginn der Sendung). */
    private var opened = false
    private var goal by mutableStateOf<Long?>(null)
    private var seekJob: Job? = null

    // Überwachung (Live) wie in der Android-App: hängt der Stream, lädt er zu lange, steht das Bild oder bricht er ab,
    // wird neu verbunden – dieselbe Adresse, dann andere Quellen, danach immer wieder mit wachsender Pause.
    private var recovery: LiveRecovery? = null
    private val stall = StallDetector()
    private var retryJob: Job? = null
    private var zapJob: Job? = null
    private var pausedAt = 0L
    /** Seit wann der Sender ohne Hänger läuft; schon als „zuletzt gesehen“ gemerkt. */
    private var playingSince = 0L
    private var counted: PlayItem? = null

    private val sleep = SleepTimer()
    /** Einschlaf-Timer: Minuten bis zum Ende der Wiedergabe, null = aus. */
    var sleepLeft by mutableStateOf<Int?>(null)
        private set
    /** Gewählte Zeit in Minuten. */
    val sleepChosen: Int? get() = if (sleepLeft != null) sleep.chosen else null
    fun sleepIn(minutes: Int) { if (minutes > 0) sleep.start(minutes) else sleep.off(); sleepLeft = sleep.left() }
    internal fun sleepSeconds(seconds: Long) = sleep.startSeconds(seconds)          // für den Bedienungstest

    init {
        scope.launch {
            var n = 0
            while (isActive) {
                delay(2_000)
                X11Errors.restore()
                watch()
                if (track?.jumped == true && !jumpKnown) showControls()
                recorder.tick(playing = healthy() && opened)
                StayAwake.set(session != null && mpv != null && !paused)
                StayAwake.record(recorder.take != null)
                when (sleep.check(playing = session != null)) {
                    SleepTimer.Event.SOON -> mpv?.osd(SleepTimer.SOON_TEXT, 10_000)
                    SleepTimer.Event.OVER -> close()
                    SleepTimer.Event.NONE -> Unit
                }
                sleepLeft = sleep.left()
                if (++n % 5 == 0 && !paused) notePosition()
            }
        }
    }

    val current: PlayItem? get() = session?.items?.getOrNull(index)
    /** Stelle im Film bzw. in der gespeicherten Sendung (Sekunden), null = lädt noch. */
    val position: Double? get() = goal?.toDouble() ?: mpv?.let { m -> m.get("time-pos")?.toDoubleOrNull()?.let { track?.position(it, m.moved) ?: it } }
    private val length: Double? get() = track?.length?.toDouble() ?: mpv?.get("duration")?.toDoubleOrNull()
    val available: Boolean get() = MpvLib.lib != null

    /** macOS: mpv lässt sich nicht ins Fenster einbetten – das Bild kommt über die Render-API und Compose zeichnet es. */
    val embedded: Boolean get() = !com.sun.jna.Platform.isMac()
    var frame by mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null)
        private set
    private var renderSize = 1280 to 720

    fun resizeVideo(w: Int, h: Int) {
        renderSize = w to h
        mpv?.frames?.resize(w, h)
    }

    /** Mausbewegung/Klick an mpv weitergeben (Bedienleiste im Bild), Koordinaten in Pixeln der Anzeige. */
    fun mouse(x: Float, y: Float, w: Int, h: Int, button: String? = null, down: Boolean = false) {
        val r = mpv?.frames ?: return
        if (w <= 0 || h <= 0) return
        mpv?.command("mouse", (x * r.width / w).toInt().toString(), (y * r.height / h).toInt().toString())
        if (button != null) mpv?.command(if (down) "keydown" else "keyup", button)
    }

    fun wheel(up: Boolean) = mpv?.command("keypress", if (up) "WHEEL_UP" else "WHEEL_DOWN")

    fun open(items: List<PlayItem>, start: Int, playlists: Map<String, PlaylistConfig>) {
        if (recorder.inPlayer && items.getOrNull(start)?.url != current?.url) { leaving { open(items, start, playlists) }; return }
        notePosition(now = true)
        resumeAt = 0.0
        // Läuft genau dieser Sender schon klein: nur groß machen, nicht neu verbinden (außer er ist gestört)
        val same = mini && healthy() && items.getOrNull(start)?.let { it.live && it.url == current?.url } == true
        session = Session(items, playlists)
        index = start.coerceIn(0, (items.size - 1).coerceAtLeast(0))
        showList = items.size > 1 && items.first().live
        panel = if (items.size > 1) "channels" else "av"
        changeSize(small = false)
        zapJob?.cancel()
        if (mpv != null && !same) startCurrent()
    }

    /** Klein bzw. groß. Die Bedienleiste, die mpv ins Bild zeichnet, stört im kleinen nur. */
    private fun changeSize(small: Boolean) {
        mini = small
        showControls()
    }

    /** Kann mpv in der gespeicherten Sendung nicht selbst spulen, zeigte seine Leiste nur Falsches – dann gilt die unter dem Bild. */
    private fun showControls() {
        jumpKnown = track?.jumped == true
        mpv?.command("script-message", "osc-visibility", if (mini || track?.seekable == false) "never" else "auto", "no-osd")
    }
    private var jumpKnown = false

    /** Nimmt der Player gerade auf, vorher fragen: Weg von diesem Sender geht nur ohne die Aufnahme oder mit einer zweiten Verbindung. */
    private fun leaving(go: () -> Unit) {
        val t = recorder.take
        if (t == null || !recorder.inPlayer) { go(); return }
        question = Question(
            "„${t.title}“ wird gerade aufgenommen", "Im Hintergrund weiter aufnehmen geht nur, wenn dein Anbieter zwei Verbindungen zugleich erlaubt.",
            "Aufnahme beenden", decline = "Hier bleiben", other = "Im Hintergrund weiter" to { recorder.toBackground(); go() },
        ) { recorder.stop(); go() }
    }

    fun close() {
        notePosition(now = true)
        recorder.toBackground()
        StayAwake.set(false)
        retryJob?.cancel()
        zapJob?.cancel()
        seekJob?.cancel()
        goal = null
        track = null
        opened = false
        dropNumber()
        recovery = null
        session = null
        if (fullscreen || popup) lastToggle = System.currentTimeMillis()
        fullscreen = false
        mini = false
        popup = false
        question = null
        typing = false
        epg = emptyList()
        message = null
        tracks = emptyList()
    }

    /** Programm beenden – läuft eine Aufnahme oder ist bald eine dran, erst fragen. */
    fun quit(planned: List<Reminder>, exit: () -> Unit) {
        val end = { recorder.stop(); close(); exit() }
        val t = recorder.take
        val next = planned.firstOrNull { it.record && it.start < System.currentTimeMillis() / 1000 + 12 * 3600 }
        when {
            t != null -> question = Question("„${t.title}“ wird gerade aufgenommen", "Beendest du StreamDock, hört die Aufnahme hier auf.", "Beenden", decline = "Weiter aufnehmen") { end() }
            next != null -> question = Question("Vorgemerkte Aufnahme: ${next.title} (${next.label})", "Aufgenommen wird nur, solange StreamDock läuft – das Fenster darf dabei verkleinert sein.",
                "Trotzdem beenden", decline = "Offen lassen") { end() }
            else -> end()
        }
    }

    /** Läuft normal: kein Neuverbinden, keine Störung. */
    fun healthy(): Boolean = mpv != null && message == null && retryJob?.isActive != true
    fun enlarge() = changeSize(small = false)
    fun changeMiniOnBack(on: Boolean) { miniOnBack = on; kv.putBoolean("playerMini", on) }

    /** Stand von Film bzw. Folge merken (für „Weiterschauen“). */
    private fun notePosition(now: Boolean = false) {
        val item = current ?: return
        val pos = position?.toLong() ?: return
        if (item.live) return
        positions.note(item, pos, length?.toLong() ?: 0, last = index == session?.items?.lastIndex, now = now)
    }

    /** Natives Videofenster ist da -> mpv starten. Entsteht ein neues, machen laufende Filme an derselben Stelle weiter. */
    fun attach(wid: Long, canvas: Any) {
        try {
            mpv?.let { old ->
                if (current?.live == false) resumeAt = position ?: 0.0
                old.destroy()
            }
            mpv = MpvPlayer.create(wid, dataDir, userAgent(), this, volume.toInt(), hwdec)
            mpv?.frames?.let { r ->
                r.resize(renderSize.first, renderSize.second)
                r.onFrame = { px, w, h ->
                    val img = org.jetbrains.skia.Image.makeRaster(
                        org.jetbrains.skia.ImageInfo(w, h, org.jetbrains.skia.ColorType.BGRA_8888, org.jetbrains.skia.ColorAlphaType.OPAQUE),
                        px, w * 4,
                    ).toComposeImageBitmap()
                    javax.swing.SwingUtilities.invokeLater { if (owner === canvas) frame = img }
                }
            }
            owner = canvas
            startCurrent(keepPosition = true)
        } catch (e: Throwable) {
            message = e.message ?: "Wiedergabe nicht möglich"
        }
    }

    /** Videofenster verschwindet -> mpv beenden (vorher, nicht nachher). Nur wenn es noch "seins" ist. */
    fun detach(canvas: Any) {
        if (owner !== canvas) return
        notePosition(now = true)
        if (mpv != null && current?.live == false) resumeAt = position ?: resumeAt
        mpv?.destroy()
        mpv = null
        owner = null
        frame = null
    }

    fun select(i: Int) {
        val s = session ?: return
        if (i !in s.items.indices) return
        if (recorder.inPlayer && i != index) { leaving { select(i) }; return }
        notePosition(now = true)
        zapJob?.cancel()
        index = i
        startCurrent()
    }

    // Sendernummer mit den Zifferntasten – gezählt wird wie in der Senderliste daneben, 0 = letzter Sender
    private val number = ChannelNumber()
    private var numberJob: Job? = null

    fun digit(d: Int) {
        val items = session?.items ?: return
        if (current?.live != true) return
        if (d == 0 && number.typed.isEmpty()) { toLast(); return }
        val full = number.add(d, items.size)
        mpv?.osd("${number.typed}  ${number.index(items.size)?.let { items[it].title } ?: "–"}", 3_000)
        numberJob?.cancel()
        numberJob = scope.launch { if (!full) delay(ChannelNumber.WAIT_MS); goNumber() }
    }

    private fun goNumber() {
        val size = session?.items?.size ?: 0
        val i = number.index(size)
        val typed = number.typed
        number.clear()
        when {
            i == null -> mpv?.osd("$typed gibt es nicht – die Liste hat $size Sender", 3_000)
            i == index && healthy() -> showInfo()
            else -> select(i)
        }
    }

    private fun dropNumber() { numberJob?.cancel(); number.clear() }

    /** Der zuletzt gesehene Sender vor dem laufenden (null = noch keiner). */
    val last: Recents.Stop? get() = current?.takeIf { it.live }?.let { recents.last(it) }

    /** Zurück zum letzten Sender, samt der Liste, aus der er kam – nochmal wechselt hin und her. */
    fun toLast() {
        val s = session ?: return
        if (last == null) { mpv?.osd("Noch kein letzter Sender", 2_000); return }
        if (recorder.inPlayer) { leaving { toLast() }; return }
        val to = recents.jump(s.items, index) ?: return
        session = s.copy(items = to.items)
        index = to.index
        showList = showList && to.items.size > 1
        startSoon()
    }

    fun next() = step(+1)
    fun prev() = step(-1)

    /**
     * Anderer Sender (Film: 1 min vor/zurück). Name sofort zeigen, den Sender erst starten, wenn ~½ s keine Taste mehr kommt:
     * Beim schnellen Durchblättern entstünde sonst für jeden eine Verbindung – viele Anbieter erlauben nur eine.
     */
    private fun step(delta: Int) {
        val s = session ?: return
        if (current?.live != true) { seek(delta * 60); return }
        if (s.items.size < 2) return
        if (recorder.inPlayer) { leaving { step(delta) }; return }
        index = (index + delta).mod(s.items.size)
        startSoon()
    }

    private fun startSoon() {
        retryJob?.cancel()
        zapJob?.cancel()
        dropNumber()
        message = null
        epg = emptyList()
        mpv?.osd("${index + 1}  ${current?.title.orEmpty()}", 2_000)
        zapJob = scope.launch { delay(450); zapJob = null; startCurrent() }
    }

    fun seek(seconds: Int) {
        if (current?.live != false) return
        val t = track
        if (t == null || t.seekable && opened && goal == null) mpv?.command("seek", seconds.toString())
        else seekTo((position?.toLong() ?: return) + seconds)
    }

    /** Zu dieser Stelle (Sekunden). Muss dafür neu verbunden werden, erst, wenn kurz keine Taste mehr kommt. */
    fun seekTo(to: Long) {
        val t = track ?: run { mpv?.command("seek", to.toString(), "absolute"); return }
        val from = goal ?: position?.toLong() ?: 0L
        val at = to.coerceIn(0L, maxOf(t.available - 30, 0L))
        val inside = at - t.base
        if (t.seekable && opened && inside >= 0 && inside < (mpv?.get("duration")?.toDoubleOrNull() ?: 0.0) - 5) {
            t.sought(at)
            mpv?.command("seek", inside.toString(), "absolute")
            return
        }
        goal = at
        seekJob?.cancel()
        mpv?.osd("${Positions.clock(at)} / ${Positions.clock(t.length)}", 3_000)
        seekJob = scope.launch { delay(600); seekJob = null; if (track === t) openShow(t.target(from, at)) }
    }

    /** Film bzw. Sendung von vorn. */
    fun restart() { if (current?.live == false) seekTo(0) }

    fun togglePause() {
        if (recorder.inPlayer && !paused) mpv?.osd("Während einer Aufnahme geht keine Pause", 3_000) else mpv?.command("cycle", "pause")
    }

    // ------------------------------------------------ Gespeicherte Sendung (Archiv des Anbieters)
    /** Statt des laufenden Senders dessen gespeicherte Sendung zeigen – die Senderliste daneben bleibt. */
    fun replace(old: PlayItem, new: PlayItem) {
        val s = session ?: return
        if (current != old) return
        if (recorder.inPlayer) { leaving { replace(old, new) }; return }
        session = s.copy(items = s.items.toMutableList().also { it[index] = new })
        startCurrent()
    }

    /** Laufende Sendung von Anfang an, soweit sie der Anbieter gespeichert hat. */
    fun fromStart(vm: AppViewModel) {
        val item = current ?: return
        scope.launch { vm.fromStart(item)?.let { replace(item, it) } ?: mpv?.osd("Diese Sendung hat dein Anbieter nicht von Anfang an gespeichert", 4_000) }
    }

    /** Vom Archiv zum laufenden Bild des Senders. */
    fun goLive() {
        val live = track?.show?.live ?: return
        notePosition(now = true)
        replace(current ?: return, live)
    }

    /** Öffnen ab dieser Stelle (Sekunden seit Beginn der Sendung). */
    private fun openShow(at: Long) {
        val t = track ?: return
        val m = mpv ?: return
        opened = false
        val ahead = t.open(at)
        goal = t.base + ahead
        seenPos = (t.base + ahead).toDouble()
        message = null
        m.set("start", if (ahead > 0) "+$ahead" else "none")
        m.set("demuxer-lavf-o", "live_start_index=0")          // läuft die Sendung noch, finge HLS sonst am Ende an
        m.load(t.url)
        showControls()
    }

    /** Der geöffnete Abschnitt ist zu Ende oder ging gar nicht erst auf. */
    private fun showEnded(t: ArchiveTrack, item: PlayItem) {
        if (!opened) {
            if (t.next()) openShow(seenPos.toLong())
            else fail("Diese Sendung hat dein Anbieter nicht (mehr) gespeichert.")
            return
        }
        if (mpv?.moved == true) t.lost()?.let { openShow(it); return }
        when (t.ended(seenPos.toLong())) {
            ArchiveTrack.End.ON -> openShow(seenPos.toLong())
            ArchiveTrack.End.LIVE -> if (t.show.live != null) goLive() else close()
            ArchiveTrack.End.BROKEN -> fail("Hier endet, was dein Anbieter gespeichert hat.")
            ArchiveTrack.End.OVER -> { positions.note(item, t.length, t.length, last = true, now = true); close() }
        }
    }

    private fun fail(text: String) {
        goal = null
        message = text
        mpv?.osd(text, 6_000)
    }

    // ------------------------------------------------ Aufnehmen
    /** R bzw. ●: was gerade läuft, aufnehmen – bis zum Ende der Sendung, wenn das Programm eines kennt. */
    fun toggleRecord() {
        if (!Recordings.available) return
        val t = recorder.take
        if (t != null) {
            if (recorder.inPlayer) { recorder.stop(); mpv?.osd("Aufnahme beendet", 3_000) }
            else question = Question("Es läuft schon eine Aufnahme: „${t.title}“", "${t.item.title} – es geht immer nur eine auf einmal.", "Diese beenden", decline = "Weiterlaufen lassen") { recorder.stop() }
            return
        }
        val item = current ?: return
        if (!item.live) return
        val m = mpv
        if (m == null || !opened || !healthy()) { mpv?.osd("Aufnehmen geht erst, wenn der Sender läuft", 3_000); return }
        recorder.obstacle()?.let { mpv?.osd(it, 6_000); recorder.onNote?.invoke(it); return }
        val nowS = System.currentTimeMillis() / 1000
        val show = epg.firstOrNull { it.start <= nowS && it.end > nowS }
        recorder.start(m, item, show?.title ?: item.title, show?.end)
        m.osd("● Aufnahme läuft: ${show?.title ?: item.title}" + (recorder.take?.until?.let { "\nEndet von selbst um ${hm(it)}  ·  R beendet sie jetzt" } ?: "\nR beendet sie"), 6_000)
    }

    /** Diesen Sender aufnehmen, auch wenn niemand zusieht: Läuft er gerade im Player, über dessen Verbindung. -> Hindernis */
    fun record(item: PlayItem, title: String, showEnd: Long?): String? {
        recorder.obstacle()?.let { return it }
        val m = mpv
        if (m != null && opened && healthy() && current?.live == true && current?.url == item.url) recorder.start(m, item, title, showEnd)
        else recorder.startUnseen(item, title, showEnd)
        return null
    }

    /** Laufende Sendung aus dem Programm heraus aufnehmen. */
    fun recordShow(vm: AppViewModel, c: at.streamdock.core.IndexedChannel, e: EpgEntry) {
        val t = recorder.take
        if (t != null) { vm.tell("Es läuft schon eine Aufnahme: „${t.title}“ – es geht immer nur eine auf einmal."); return }
        val item = vm.livePlayItem(c) ?: return
        vm.tell(record(item, e.title, e.end.takeIf { it > 0 }) ?: "Aufnahme gestartet: ${e.title}")
    }

    /** Anbieter lässt wohl nur eine Verbindung zu: Wer gerade fernsieht, muss sich entscheiden. */
    private fun blocked(t: Recorder.Take) {
        if (session == null) return
        question = Question("Die Aufnahme von „${t.title}“ kommt nicht zustande", "Dein Anbieter lässt wohl nur eine Verbindung zu. Zum Aufnehmen auf ${t.item.title} umschalten?",
            "Umschalten", decline = "Weiter ansehen") { open(listOf(t.item), 0, session?.playlists.orEmpty()) }
    }

    init { recorder.onBlocked = ::blocked }

    private var lastToggle = 0L
    private var lastClick = 0L

    /**
     * Darf das Fenster schon wieder umschalten? Ein Doppelklick kann von mpv und vom Fenster gleichzeitig kommen, eine gehaltene
     * Taste wiederholt sich, und das Fenstersystem braucht für jeden Wechsel einen Moment.
     */
    private fun mayToggle(): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastToggle < 600) return false
        lastToggle = now
        return true
    }

    fun toggleFullscreen() {
        if (!mayToggle()) return
        if (popup) popup = false else fullscreen = !fullscreen          // aus dem kleinen Fenster erst wieder ins normale
    }

    /** Kleines Fenster an/aus – aus dem Vollbild muss man erst zurück (das Fenster braucht dafür einen Moment). */
    fun togglePopup() { if (session != null && !fullscreen && !mini && mayToggle()) popup = !popup }

    fun toggleGuide() {
        showGuide = !showGuide
        kv.putBoolean("playerGuide", showGuide)
        if (showGuide) refreshEpg()
    }

    /** Einzelklicks aus mpv: zwei kurz hintereinander = Doppelklick = Vollbild an/aus. */
    fun click() {
        if (mini) { enlarge(); return }
        val now = System.currentTimeMillis()
        if (now - lastClick < 450) { lastClick = 0; toggleFullscreen() } else lastClick = now
    }
    /** Esc/Zurück: Vollbild → Fenster → Live-TV klein weiter (nicht, wenn es gestört oder angehalten ist) → zu. */
    fun back() {
        when {
            fullscreen -> { fullscreen = false; lastToggle = System.currentTimeMillis() }
            popup -> { popup = false; lastToggle = System.currentTimeMillis() }
            current?.live == true && miniOnBack && healthy() && !paused -> { question = null; changeSize(small = true) }
            else -> close()
        }
    }

    // ------------------------------------------------ Lautstärke, Spuren, Bild
    fun applyVolume(v: Float) {
        volume = v.coerceIn(0f, 150f)
        mpv?.set("volume", volume.toInt().toString())
        if (muted) mpv?.set("mute", "no")
    }

    fun changeVolume(delta: Int) {
        applyVolume(volume + delta)
        mpv?.osd("Lautstärke ${volume.toInt()} %", 1200)
    }

    fun toggleMute() { mpv?.command("cycle", "mute") }
    fun cycleAudio() { mpv?.command("cycle", "audio") }
    fun cycleSubtitles() { mpv?.command("cycle", "sub") }
    fun selectAudio(id: Int) { mpv?.set("aid", id.toString()); refreshTracks() }
    fun selectSubtitle(id: Int?) { mpv?.set("sid", id?.toString() ?: "no"); refreshTracks() }

    fun setAspectMode(mode: String) {
        aspect = mode
        applyAspect()
    }

    private fun applyAspect() {
        val m = mpv ?: return
        when (aspect) {
            "fill" -> { m.set("video-aspect-override", "-1"); m.set("panscan", "1.0") }
            "16:9", "4:3" -> { m.set("video-aspect-override", aspect); m.set("panscan", "0") }
            else -> { m.set("video-aspect-override", "-1"); m.set("panscan", "0") }
        }
    }

    fun setHardwareDecoding(on: Boolean) {
        hwdec = on
        kv.putBoolean("playerHwdec", on)
        mpv?.set("hwdec", if (on) "auto-safe" else "no")
    }

    fun refreshTracks() { tracks = mpv?.tracks().orEmpty() }

    fun showInfo() {
        val item = current ?: return
        mpv?.osd(infoText(item), 6000)
    }

    private fun infoText(item: PlayItem): String = buildString {
        append(item.title)
        val nowS = System.currentTimeMillis() / 1000
        val now = epg.firstOrNull { it.start <= nowS && (it.end == 0L || it.end > nowS) }
        val next = epg.firstOrNull { it.start > nowS }
        if (now != null) append("\nJetzt: ${hm(now.start)}–${hm(now.end)}  ${now.title}")
        if (next != null) append("\nDanach: ${hm(next.start)}  ${next.title}")
        last?.let { append("\n→  zurück zu ${it.name}") }
    }

    private fun startCurrent(keepPosition: Boolean = false) {
        val item = current ?: return
        session = session?.let { it.copy(items = Archive.restore(it.items, index)) }
        retryJob?.cancel()
        seekJob?.cancel()
        goal = null
        opened = false
        dropNumber()
        if (item.live && item.url == recorder.take?.item?.url) recorder.handOver()
        track = item.archive?.let { a -> track?.takeIf { it.show === a } ?: ArchiveTrack(a) }
        recovery = LiveRecovery(listOf(item.url) + item.alternatives)
        stall.reset(System.currentTimeMillis())
        pausedAt = 0
        playingSince = 0
        message = null
        tracks = emptyList()
        if (!keepPosition) { epg = emptyList(); resumeAt = 0.0; filmTries = 0; seenPos = 0.0; seenDur = 0.0 }
        // Film bzw. Folge: dort weiter, wo man aufgehört hat
        resumedAt = 0
        if (!item.live && resumeAt <= 5) positions.startAt(item).takeIf { it > 0 }?.let { resumeAt = it.toDouble(); resumedAt = it }
        val m = mpv ?: return
        if (track != null) { val at = resumeAt.toLong(); resumeAt = 0.0; openShow(at); applyAspect(); return }
        m.set("start", if (resumeAt > 5 && !item.live) "+%.1f".format(java.util.Locale.ROOT, resumeAt) else "none")
        m.set("demuxer-lavf-o", "")
        m.load(item.url)
        showControls()
        applyAspect()
        refreshEpg()
    }

    private var epgAt = 0L

    /** Jede Minute gefragt: holt das Programm erst wieder, wenn es zu Ende geht – gibt es keins, alle zehn Minuten. */
    fun renewEpg() {
        val now = System.currentTimeMillis()
        val left = epg.count { it.end == 0L || it.end * 1000 > now }
        if (now - epgAt > (if (left > 2) 60 else if (left > 0) 2 else 10) * 60_000L) refreshEpg()
    }

    fun refreshEpg() {
        val item = current ?: return
        val f = epgFetcher ?: return
        if (!item.live) return
        epgAt = System.currentTimeMillis()
        scope.launch {
            val list = runCatching { f(item) }.getOrDefault(emptyList())
            if (current == item) epg = list
        }
    }

    private var resumedAt = 0L
    /** Film: zuletzt gesehene Stelle und Länge (Sekunden), Versuche nach einem Abbruch mittendrin. */
    private var seenPos = 0.0
    private var seenDur = 0.0
    private var filmTries = 0
    private var tornAt = 0.0

    /** Tastatur – greift immer, auch wenn das Videofenster den Fokus hat (nicht beim kleinen Bild: da wird in der App getippt). */
    fun onKey(e: KeyEvent): Boolean {
        if (session == null || mini || e.id != KeyEvent.KEY_PRESSED) return false
        if (typing) {
            if (e.keyCode == KeyEvent.VK_ESCAPE) { panel = "channels"; typing = false; return true }
            return false
        }
        when (e.keyCode) {
            KeyEvent.VK_ESCAPE, KeyEvent.VK_BACK_SPACE ->
                if (showList && panel == "fav" && !fullscreen && !popup) { panel = "channels"; showList = (session?.items?.size ?: 0) > 1 } else back()
            KeyEvent.VK_F, KeyEvent.VK_F11 -> toggleFullscreen()
            KeyEvent.VK_P -> togglePopup()
            KeyEvent.VK_UP, KeyEvent.VK_PAGE_UP -> prev()
            KeyEvent.VK_DOWN, KeyEvent.VK_PAGE_DOWN -> next()
            KeyEvent.VK_LEFT -> if (current?.live == false) seek(-10) else return false
            KeyEvent.VK_RIGHT -> if (current?.live == false) seek(10) else toLast()
            KeyEvent.VK_SPACE -> togglePause()
            KeyEvent.VK_PLUS, KeyEvent.VK_ADD, KeyEvent.VK_EQUALS -> changeVolume(5)
            KeyEvent.VK_MINUS, KeyEvent.VK_SUBTRACT -> changeVolume(-5)
            KeyEvent.VK_M -> toggleMute()
            KeyEvent.VK_A -> cycleAudio()
            KeyEvent.VK_U -> cycleSubtitles()
            KeyEvent.VK_I -> showInfo()
            KeyEvent.VK_R -> toggleRecord()
            KeyEvent.VK_HOME -> if (current?.live == false) restart() else return false
            KeyEvent.VK_E, KeyEvent.VK_G -> toggleGuide()
            in KeyEvent.VK_0..KeyEvent.VK_9 -> digit(e.keyCode - KeyEvent.VK_0)
            in KeyEvent.VK_NUMPAD0..KeyEvent.VK_NUMPAD9 -> digit(e.keyCode - KeyEvent.VK_NUMPAD0)
            KeyEvent.VK_L, KeyEvent.VK_ENTER -> toggleList()
            else -> return false
        }
        return true
    }

    /** Senderliste ein/aus – mitten in einer Sendernummer heißt Enter „gleich hin“. */
    private fun toggleList() {
        if (number.typed.isNotEmpty()) { numberJob?.cancel(); goNumber(); return }
        if ((session?.items?.size ?: 0) > 1 || showList) { panel = "channels"; showList = !showList }
    }

    // ------------------------------------------------ Ereignisse aus mpv
    override fun onFileLoaded() {
        message = null
        val again = track != null && goal != null && resumedAt == 0L && (goal ?: 0L) > 0L
        opened = true
        goal = null
        track?.works()
        if (resumeAt > 0) { mpv?.set("start", "none"); resumeAt = 0.0 }
        refreshTracks()
        if (current?.live == true) mpv?.let { recorder.continueIn(it) }
        if (again) return                                                  // nur gespult
        val from = resumedAt
        resumedAt = 0
        current?.let { item ->
            scope.launch {
                delay(700)
                if (current == item) mpv?.osd(if (from > 0) "${item.title}\nWeiter ab ${Positions.clock(from)}  ·  ${if (embedded) "Pos1" else "fn ←"}: von vorn" else infoText(item), if (from > 0) 6000 else 4000)
            }
        }
    }

    override fun onEndFile(reason: Int, error: Int) {
        val item = current ?: return
        if (reason == 2 || reason == 3 || reason == 5) return          // neu geladen / beendet / Weiterleitung
        track?.let { if (seekJob?.isActive != true) showEnded(it, item); return }
        if (item.live) {
            recover(if (reason == 4) "Verbindung unterbrochen" else "Stream unterbrochen")
            return
        }
        val s = session ?: return
        // Ohne Lautsprecher (kein Tongerät) meldet mpv auch das normale Ende als Fehler – es zählt, wie weit der Film war
        val left = seenDur - seenPos
        val torn = if (reason == 0) left > maxOf(60.0, seenDur / 10) else seenPos > 10 && left > 5
        when {
            // Mitten im Film: Der Anbieter hat die Verbindung getrennt – dort weiter, wo es abriss
            torn && filmTries < 3 -> {
                filmTries++
                tornAt = seenPos
                resumeAt = seenPos
                startCurrent(keepPosition = true)
                message = "Verbindung unterbrochen – weiter ab ${Positions.clock(seenPos.toLong())}"
            }
            // Folge zu Ende: gleich die nächste. Film bzw. letzte Folge: zurück in die App
            !torn && (reason == 0 || seenPos > 10) -> {
                val dur = maxOf(seenDur.toLong(), positions[item.key]?.dur ?: 0L)
                if (dur > 0) positions.note(item, dur, dur, last = index == s.items.lastIndex, now = true)
                if (index < s.items.lastIndex) { index++; startCurrent() } else close()
            }
            else -> {
                message = "Wiedergabe fehlgeschlagen"
                mpv?.osd("Wiedergabe fehlgeschlagen", 6000)
            }
        }
    }

    /** Alle 2 s: lädt der Live-Stream zu lange oder steht das Bild -> neu verbinden. */
    private fun watch() {
        val now = System.currentTimeMillis()
        val item = current
        val m = mpv
        if (m != null && m.seekingFor > 8_000) track?.lost()?.let { openShow(it); return }
        if (item != null && !item.live && m != null) {
            position?.let { seenPos = it }
            if (filmTries > 0 && seenPos > tornAt + 60) filmTries = 0
            length?.let { seenDur = it }
        }
        if (item == null || !item.live || m == null || paused || retryJob?.isActive == true || zapJob?.isActive == true) {
            stall.reset(now)
            return
        }
        val buffering = m.get("paused-for-cache") == "yes" || m.get("idle-active") == "yes"
        val pos = m.get("time-pos")?.toDoubleOrNull()
        if (buffering || pos == null) playingSince = 0L else if (playingSince == 0L) playingSince = now
        if (playingSince > 0 && now - playingSince > Recents.STAY_MS && counted !== item) { counted = item; session?.let { recents.watched(it.items, index) } }
        when (stall.sample(now, buffering, pos)) {
            StallDetector.Result.STABLE -> recovery?.stable()
            StallDetector.Result.BUFFERING -> recover("lädt seit 15 s nicht")
            StallDetector.Result.FROZEN -> recover("Bild steht")
            StallDetector.Result.NONE -> Unit
        }
    }

    /** Neu verbinden: dieselbe Adresse (2×), dann Alternativen, dann immer wieder mit wachsender Pause (max. 30 s). */
    private fun recover(reason: String) {
        val item = current ?: return
        val r = recovery ?: return
        if (!item.live) return
        retryJob?.cancel()
        stall.reset(System.currentTimeMillis())
        val step = r.next(reason, canZap = (session?.items?.size ?: 0) > 1)
        message = step.message.substringBefore('\n')
        mpv?.osd("${item.title}\n${step.message}", step.showMs.toInt())
        retryJob = scope.launch {
            delay(step.delayMs)
            if (current === item && !paused) mpv?.load(step.url)
            retryJob = null
        }
    }

    /** Fenster wieder vorne (z. B. nach dem Standby): einen Versuch, der noch wartet, gleich machen. */
    fun retryNow() {
        val r = recovery ?: return
        if (retryJob?.isActive != true || current?.live != true || paused) return
        retryJob?.cancel()
        retryJob = null
        r.stable()
        stall.reset(System.currentTimeMillis())
        mpv?.load(r.currentUrl)
    }

    override fun onMessage(args: List<String>) {
        if (args.firstOrNull() != "sd") return
        when (args.getOrNull(1)) {
            "next" -> next()
            "prev" -> prev()
            "right" -> if (current?.live == true) toLast() else seek(10)
            "left" -> if (current?.live == true) mpv?.command("seek", "-10") else seek(-10)
            "start" -> restart()
            "pause" -> togglePause()
            "record" -> toggleRecord()
            "back" -> back()
            "list" -> toggleList()
            "digit" -> args.getOrNull(2)?.toIntOrNull()?.let { digit(it) }
            "fullscreen" -> toggleFullscreen()
            "popup" -> togglePopup()
            "click" -> click()
            "guide" -> toggleGuide()
            "info" -> showInfo()
        }
    }

    override fun onFullscreen(on: Boolean) {
        // Eingebettet kann mpv nicht selbst Vollbild – auf das App-Fenster umlenken
        if (on) {
            toggleFullscreen()
            mpv?.set("fullscreen", "no")
        }
    }

    override fun onPause(paused: Boolean) {
        if (paused && recorder.inPlayer) { mpv?.set("pause", "no"); mpv?.osd("Während einer Aufnahme geht keine Pause", 3_000); return }
        this.paused = paused
        if (paused) { pausedAt = System.currentTimeMillis(); return }
        // Live nach längerer Pause: neu verbinden statt alten Puffer abzuspielen bzw. an der toten Verbindung zu hängen
        val r = recovery
        if (pausedAt > 0 && current?.live == true && r != null && System.currentTimeMillis() - pausedAt > 10_000) {
            stall.reset(System.currentTimeMillis())
            mpv?.load(r.currentUrl)
        }
        pausedAt = 0
    }
    override fun onMute(muted: Boolean) { this.muted = muted }
    /** mpv hat sich selbst beendet – ohne Player bliebe das Bild einfach schwarz. */
    override fun onQuit() = close()
    override fun onTracksChanged() = refreshTracks()

    override fun onVolume(volume: Double) {
        this.volume = volume.toFloat()
        val v = volume.toInt()
        if (abs(v - savedVolume) >= 1) {
            savedVolume = v
            kv.putInt("playerVolume", v)
        }
    }
}

/** Höhe der Leiste mit dem kleinen Bild unten im Hauptfenster. */
val MINI_HEIGHT = 124.dp

/**
 * Player im Fenster bzw. Vollbild – oder klein als Leiste unten ([PlayerController.mini]). Das Bild bleibt dabei immer an
 * derselben Stelle im Aufbau und bekommt nur einen anderen Platz: Sonst würde das Videofenster abgebaut und der Sender neu
 * verbunden. Unter Windows und Linux liegt das Video als eigenes Fenster über allem, was die App dort zeichnet – deshalb
 * stehen Fragen und Auswahl daneben statt darüber.
 */
@Composable
fun PlayerScreen(p: PlayerController, vm: AppViewModel) {
    val s = p.session ?: return
    val item = p.current
    val mini = p.mini && !p.fullscreen
    LaunchedEffect(item) {
        while (true) { delay(60_000); p.renewEpg() }
    }
    // Im großen Player kommt kein Klick zur Liste darunter durch
    val cover = if (mini) Modifier else Modifier.background(Color.Black).pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
    Layout(
        modifier = Modifier.fillMaxSize().then(cover),
        content = {
            Box { if (mini) Box(Modifier.fillMaxSize().background(Palette.Panel)) }
            Column { if (!mini) { if (!p.fullscreen && !p.popup) PlayerHeader(p, vm, item); p.question?.let { QuestionBar(p, it) } } }
            Box(Modifier.background(Color.Black), contentAlignment = Alignment.Center) { VideoSurface(p) }
            Box { if (mini) MiniInfo(p, vm, item) else if (!p.fullscreen && !p.popup && p.showList) SidePanel(p, s, vm) }
            Column {
                if (p.popup) PopupBar(p, item)
                else if (!mini && !p.fullscreen) {
                    p.track?.let { ArchiveStrip(p, it) }
                    p.recorder.take?.let { RecordStrip(p.recorder, it) }
                }
                if (!p.popup && !mini && p.showGuide && item?.live == true) GuideStrip(p, vm, item)
            }
        },
    ) { parts, c ->
        val w = c.maxWidth
        val h = c.maxHeight
        fun fixed(width: Int, height: Int) = Constraints.fixed(width.coerceAtLeast(0), height.coerceAtLeast(0))
        if (mini) {
            val bar = MINI_HEIGHT.roundToPx()
            val gap = 8.dp.roundToPx()
            val vh = bar - 2 * gap
            val vw = vh * 16 / 9
            val back = parts[0].measure(fixed(w, bar))
            val video = parts[2].measure(fixed(vw, vh))
            val info = parts[3].measure(fixed(w - vw - 2 * gap, bar))
            val rest = listOf(parts[1], parts[4]).map { it.measure(fixed(0, 0)) }
            layout(w, h) {
                back.place(0, h - bar)
                video.place(gap, h - bar + gap)
                info.place(gap + vw, h - bar)
                rest.forEach { it.place(0, h) }
            }
        } else {
            val back = parts[0].measure(fixed(0, 0))
            val top = parts[1].measure(Constraints(minWidth = w, maxWidth = w, maxHeight = h))
            val guide = parts[4].measure(Constraints(minWidth = w, maxWidth = w, maxHeight = h / 2))
            val rest = (h - top.height - guide.height).coerceAtLeast(0)
            val side = parts[3].measure(Constraints(maxWidth = w, minHeight = rest, maxHeight = rest))
            val video = parts[2].measure(fixed(w - side.width, rest))
            layout(w, h) {
                back.place(0, 0)
                top.place(0, 0)
                video.place(0, top.height)
                side.place(w - side.width, top.height)
                guide.place(0, h - guide.height)
            }
        }
    }
}

@Composable
private fun VideoSurface(p: PlayerController) {
    if (p.available && !p.embedded) {
        SoftwareVideo(p)
    } else if (p.available) {
        SwingPanel(
            background = Color.Black,
            modifier = Modifier.fillMaxSize(),
            factory = {
                MpvCanvas(onReady = { wid, c -> p.attach(wid, c) }, onGone = { c -> p.detach(c) },
                    onClick = { if (p.mini) p.enlarge() }, onDoubleClick = { p.toggleFullscreen() })
            },
        )
    } else {
        Column(Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Wiedergabe nicht verfügbar", color = Palette.Text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Text(MpvLib.error ?: "libmpv fehlt", color = Palette.Muted, fontSize = 14.sp)
        }
    }
}

/** Neben dem kleinen Bild: Sender, Sendung, wieder groß, beenden. */
@Composable
private fun MiniInfo(p: PlayerController, vm: AppViewModel, item: PlayItem?) {
    val nowS by vm.clock.collectAsState()
    Row(
        Modifier.fillMaxSize().clickable { p.enlarge() }.padding(start = 16.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(item?.title.orEmpty(), color = Palette.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val now = p.epg.firstOrNull { it.start <= nowS && (it.end == 0L || it.end > nowS) }
            (p.message ?: now?.let { "Jetzt: ${it.title}" })?.let {
                Text(it, color = if (p.message != null) Palette.Warn else Palette.Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(4.dp))
            if (p.recorder.inPlayer) Text("● Wird gerade aufgenommen", color = Palette.Error, fontSize = 13.sp, maxLines = 1)
            else Hint("Läuft weiter, während du einen anderen Sender suchst")
        }
        IconButton(onClick = { p.toggleMute() }) {
            Icon(if (p.muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp, "Ton aus/an",
                tint = if (p.muted) Palette.Warn else Palette.Text)
        }
        IconButton(onClick = { p.enlarge() }) { Icon(Icons.Rounded.Fullscreen, "Wieder groß", tint = Palette.Text) }
        IconButton(onClick = { p.close() }) { Icon(Icons.Rounded.Close, "Beenden", tint = Palette.Text) }
    }
}

/** Unter dem Bild im kleinen Fenster: Sender, umschalten, Ton, wieder normal. */
@Composable
private fun PopupBar(p: PlayerController, item: PlayItem?) {
    Row(Modifier.fillMaxWidth().height(40.dp).background(Palette.Panel).padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (p.recorder.inPlayer) Icon(Icons.Rounded.FiberManualRecord, "Wird gerade aufgenommen", tint = Palette.Error, modifier = Modifier.padding(end = 6.dp).size(16.dp))
        Text(p.message ?: item?.title.orEmpty(), color = if (p.message != null) Palette.Warn else Palette.Text, fontSize = 14.sp, fontWeight = FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        @Composable fun small(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, tint: Color = Palette.Text, onClick: () -> Unit) =
            IconButton(onClick = onClick, modifier = Modifier.size(36.dp)) { Icon(icon, label, tint = tint, modifier = Modifier.size(20.dp)) }
        if (item?.live == true && (p.session?.items?.size ?: 0) > 1) {
            small(Icons.Rounded.SkipPrevious, "Vorheriger Sender (↑)") { p.prev() }
            small(Icons.Rounded.SkipNext, "Nächster Sender (↓)") { p.next() }
        }
        small(if (p.muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp, "Ton aus/an (M)", if (p.muted) Palette.Warn else Palette.Text) { p.toggleMute() }
        small(Icons.Rounded.OpenInFull, "Wieder normal (Esc)") { p.togglePopup() }
    }
}

/** Frage zwischen Kopfzeile und Bild (auch im Vollbild): fällige Erinnerung. Verschwindet nach einer Minute von selbst. */
@Composable
private fun QuestionBar(p: PlayerController, q: PlayerController.Question) {
    // Restzeit als schmaler Balken. Er zeichnet nebenbei laufend neu: Nur einmal gezeichnet, blieb die Leiste unter Windows im
    // Vollbild leer, weil das Videofenster beim Platzmachen darüberwischt.
    var left by remember(q) { mutableStateOf(1f) }
    LaunchedEffect(q) {
        val end = System.currentTimeMillis() + 60_000
        while (left > 0f) { delay(200); left = ((end - System.currentTimeMillis()) / 60_000f).coerceAtLeast(0f) }
        if (p.question === q) p.question = null
    }
    Box(Modifier.fillMaxWidth().height(3.dp).background(Palette.PanelHigh)) { Box(Modifier.fillMaxWidth(left).fillMaxHeight().background(Palette.Accent)) }
    Row(Modifier.fillMaxWidth().background(Palette.PanelHigh).padding(horizontal = 18.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.Notifications, null, tint = Palette.Warn)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(q.title, color = Palette.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(q.text, color = Palette.Muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(10.dp))
        PrimaryButton(q.confirm) { p.question = null; q.onConfirm() }
        q.other?.let { (label, go) -> Spacer(Modifier.width(10.dp)); SecondaryButton(label) { p.question = null; go() } }
        Spacer(Modifier.width(10.dp))
        SecondaryButton(q.decline) { p.question = null; q.onDecline() }
    }
}

/** Unter dem Bild einer gespeicherten Sendung: spulen, zurück zum laufenden Bild. */
@Composable
private fun ArchiveStrip(p: PlayerController, t: ArchiveTrack) {
    var at by remember(t) { mutableStateOf(0L) }
    var drag by remember(t) { mutableStateOf<Float?>(null) }
    LaunchedEffect(t) { while (true) { p.position?.let { at = it.toLong().coerceIn(0L, t.length) }; delay(400) } }
    val limit = (t.available.toFloat() / t.length).coerceIn(0.01f, 1f)
    Row(Modifier.fillMaxWidth().height(48.dp).background(Palette.Panel).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { p.togglePause() }) { Icon(if (p.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, "Pause (Leertaste)", tint = Palette.Text) }
        IconButton(onClick = { p.restart() }) { Icon(Icons.Rounded.Replay, "Von vorn (Pos1)", tint = Palette.Text) }
        Text(Positions.clock(drag?.let { (it * t.length).toLong() } ?: at), color = Palette.Text, fontSize = 13.sp, modifier = Modifier.width(64.dp).padding(start = 8.dp))
        Slider(
            value = drag ?: (at.toFloat() / t.length), modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
            onValueChange = { drag = minOf(it, limit) }, onValueChangeFinished = { drag?.let { p.seekTo((it * t.length).toLong()) }; drag = null },
            colors = SliderDefaults.colors(thumbColor = Palette.Accent, activeTrackColor = Palette.Accent, inactiveTrackColor = Palette.Line),
        )
        Text(Positions.clock(t.length), color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.padding(start = 6.dp))
        if (t.show.live != null && System.currentTimeMillis() / 1000 < t.show.endsAt) {
            Spacer(Modifier.width(14.dp))
            SecondaryButton("Zum Live-Bild", Icons.Rounded.LiveTv) { p.goLive() }
        }
    }
}

/** macOS: Bild aus dem Speicher zeichnen; Maus an mpv (Bedienleiste), Doppelklick = Vollbild. Tasten laufen global. */
@Composable
private fun SoftwareVideo(p: PlayerController) {
    androidx.compose.runtime.DisposableEffect(Unit) {
        val token = Any()
        p.attach(0, token)
        onDispose { p.detach(token) }
    }
    var size by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    var lastClick by remember { mutableStateOf(0L) }
    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .onSizeChanged { size = it; p.resizeVideo(it.width, it.height) }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent()
                        val pos = e.changes.firstOrNull()?.position ?: continue
                        when (e.type) {
                            androidx.compose.ui.input.pointer.PointerEventType.Move,
                            androidx.compose.ui.input.pointer.PointerEventType.Enter -> p.mouse(pos.x, pos.y, size.width, size.height)
                            androidx.compose.ui.input.pointer.PointerEventType.Press -> p.mouse(pos.x, pos.y, size.width, size.height, "MBTN_LEFT", down = true)
                            androidx.compose.ui.input.pointer.PointerEventType.Release -> {
                                p.mouse(pos.x, pos.y, size.width, size.height, "MBTN_LEFT", down = false)
                                val now = System.currentTimeMillis()
                                if (now - lastClick < 400) p.toggleFullscreen()
                                lastClick = now
                            }
                            androidx.compose.ui.input.pointer.PointerEventType.Scroll ->
                                e.changes.firstOrNull()?.scrollDelta?.y?.let { if (it != 0f) p.wheel(it < 0) }
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        p.frame?.let { img ->
            androidx.compose.foundation.Image(img, contentDescription = null, modifier = Modifier.fillMaxSize(),
                contentScale = androidx.compose.ui.layout.ContentScale.Fit)
        }
    }
}

/** Unten eingeblendet: Programm des laufenden Senders – jetzt, danach, mit Erinnern/Umschalten. */
@Composable
private fun GuideStrip(p: PlayerController, vm: AppViewModel, item: PlayItem) {
    val st by vm.state.collectAsState()
    val c = remember(item, st.catalog) { vm.channelFor(item.sourceId, item.streamId) }
    val nowS by vm.clock.collectAsState()
    val list = p.epg.filter { it.end == 0L || it.end > nowS }
    Column(Modifier.fillMaxWidth().background(Palette.Panel).padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Programm · ${item.title}", color = Palette.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            FavoriteButton(p, vm, item)
            IconButton(onClick = { p.toggleGuide() }) { Icon(Icons.Rounded.Close, "Programm ausblenden (E)", tint = Palette.Muted) }
        }
        if (list.isEmpty()) Hint("Für diesen Sender gibt es kein Programm.")
        else LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(list, key = { "${it.start}-${it.title}" }) { e ->
                val running = e.start <= nowS && (e.end == 0L || e.end > nowS)
                Column(
                    Modifier.width(250.dp).clip(RoundedCornerShape(10.dp))
                        .background(if (running) Palette.Accent.copy(alpha = 0.14f) else Palette.PanelHigh)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (running) "jetzt · bis ${hm(e.end)}" else "${hm(e.start)}–${hm(e.end)}",
                            color = if (running) Palette.Accent else Palette.Muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        if (!running && c != null) ReminderButtons(st, vm, c, e)
                        else if (c != null && vm.canReplay(c, e)) Text("Von Anfang an", color = Palette.Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { p.fromStart(vm) }.padding(horizontal = 8.dp, vertical = 4.dp))
                    }
                    Text(e.title, color = Palette.Text, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        fontWeight = if (running) FontWeight.SemiBold else FontWeight.Normal)
                    if (running && e.end > e.start) {
                        val f = ((nowS - e.start).toFloat() / (e.end - e.start)).coerceIn(0f, 1f)
                        Spacer(Modifier.height(6.dp))
                        Box(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(Palette.Line)) {
                            Box(Modifier.fillMaxWidth(f).fillMaxHeight().background(Palette.Accent))
                        }
                    }
                }
            }
        }
    }
}

/** Stern: laufenden Sender zu einer Favoriten-Gruppe (oder einer neuen) hinzufügen – Auswahl in der Seitenleiste. */
@Composable
private fun FavoriteButton(p: PlayerController, vm: AppViewModel, item: PlayItem, modifier: Modifier = Modifier) {
    val st by vm.state.collectAsState()
    val c = remember(item, st.catalog) { vm.channelFor(item.sourceId, item.streamId) }
    if (!item.live || c == null) return
    val fav = remember(st.favorites, c) { vm.isFavorite(c) }
    val open = p.showList && p.panel == "fav" && !p.fullscreen
    IconButton(modifier = modifier, onClick = {
        if (open) { p.panel = "channels"; p.showList = (p.session?.items?.size ?: 0) > 1 } else { p.fullscreen = false; p.panel = "fav"; p.showList = true }
    }) {
        Icon(if (fav) Icons.Rounded.Star else Icons.Rounded.StarBorder, "Zu Favoriten", tint = if (fav) Palette.Warn else if (open) Palette.Accent else Palette.Text)
    }
}

/** Seitenleiste: Gruppe für den laufenden Sender wählen oder neu anlegen. */
@Composable
private fun FavoritePanel(p: PlayerController, vm: AppViewModel) {
    val st by vm.state.collectAsState()
    val item = p.current ?: return
    val c = remember(item, st.catalog) { vm.channelFor(item.sourceId, item.streamId) } ?: return
    val inside = remember(st.favorites, c) { st.favorites.filter { st.resolutions[it.id]?.channel?.channel?.uid == c.channel.uid }.map { it.group }.toSet() }
    var name by remember { mutableStateOf("") }
    val done = { g: String -> vm.addFavorites(listOf(c), g); p.typing = false; p.panel = "channels"; p.showList = (p.session?.items?.size ?: 0) > 1 }
    DisposableEffect(Unit) { onDispose { p.typing = false } }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Text("„${item.title}“ zu Favoriten", color = Palette.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(vertical = 8.dp))
        LazyColumn(Modifier.weight(1f, fill = false)) {
            items(st.editableGroups()) { g -> Option(g + if (g in inside) "  · schon drin" else "", g in inside) { done(g) } }
        }
        OutlinedTextField(
            name, { name = it }, singleLine = true, label = { Text("Neue Gruppe") },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).onFocusChanged { p.typing = it.isFocused },
        )
        Spacer(Modifier.height(8.dp))
        PrimaryButton("Neue Gruppe anlegen", enabled = name.isNotBlank()) { done(name.trim()) }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun PlayerHeader(p: PlayerController, vm: AppViewModel, item: PlayItem?) = BoxWithConstraints {
    val tight = maxWidth < 1_100.dp                                       // sonst bliebe für den Titel kaum Platz
    val roomy = maxWidth >= 1_400.dp
    val nowS by vm.clock.collectAsState()
    Row(
        Modifier.fillMaxWidth().background(Palette.Panel).padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = { p.back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Zurück (Esc)", tint = Palette.Text) }
        Spacer(Modifier.width(4.dp))
        Column(Modifier.weight(1f)) {
            Text(item?.title.orEmpty(), color = Palette.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val now = p.epg.firstOrNull { it.start <= nowS && (it.end == 0L || it.end > nowS) }
            val next = p.epg.firstOrNull { it.start > nowS }
            val line = p.message ?: listOfNotNull(
                now?.let { "Jetzt: ${it.title}" },
                next?.let { "${hm(it.start)} ${it.title}" },
                p.sleepLeft?.let { "endet in $it Min." },
            ).joinToString("  ·  ")
            if (line.isNotBlank()) {
                Text(line, color = if (p.message != null) Palette.Warn else Palette.Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (p.message == null && now != null && now.end > now.start) {
                val f = ((nowS - now.start).toFloat() / (now.end - now.start)).coerceIn(0f, 1f)
                Spacer(Modifier.height(4.dp))
                Box(Modifier.width(260.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(Palette.Line)) {
                    Box(Modifier.fillMaxWidth(f).fillMaxHeight().background(Palette.Accent))
                }
            }
        }
        val live = item?.live == true
        val st by vm.state.collectAsState()
        val replay = remember(item, st.catalog, nowS) { item != null && vm.canReplay(item) }
        // Schmales Fenster: Knöpfe enger, sonst bliebe vom Titel nichts übrig
        val small = if (tight) Modifier.size(40.dp) else Modifier
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
            if (replay) IconButton(onClick = { p.fromStart(vm) }, modifier = small) { Icon(Icons.Rounded.Replay, "Sendung von Anfang an", tint = Palette.Text) }
            if (live && Recordings.available) IconButton(onClick = { p.toggleRecord() }, modifier = small) {
                Icon(if (p.recorder.inPlayer) Icons.Rounded.StopCircle else Icons.Rounded.FiberManualRecord, if (p.recorder.inPlayer) "Aufnahme beenden (R)" else "Aufnehmen (R)", tint = Palette.Error)
            }
            IconButton(onClick = { p.prev() }, modifier = small) {
                Icon(if (live) Icons.Rounded.SkipPrevious else Icons.Rounded.FastRewind, if (live) "Vorheriger Sender (↑)" else "1 min zurück (↑)", tint = Palette.Text)
            }
            IconButton(onClick = { p.next() }, modifier = small) {
                Icon(if (live) Icons.Rounded.SkipNext else Icons.Rounded.FastForward, if (live) "Nächster Sender (↓)" else "1 min vor (↓)", tint = Palette.Text)
            }
            p.last?.let { to ->
                IconButton(onClick = { p.toLast() }, modifier = small) { Icon(Icons.Rounded.SwapHoriz, "Letzter Sender (→): ${to.item.title}", tint = Palette.Text) }
                // Bei genug Platz mit dem Namen: Das Zeichen allein sagt nicht, wohin es geht
                if (roomy) Text(
                    to.name, color = Palette.Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 180.dp).clickable { p.toLast() }.padding(end = 8.dp),
                )
            }
            IconButton(onClick = { p.toggleMute() }, modifier = small) {
                Icon(if (p.muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp, "Ton aus/an (M)",
                    tint = if (p.muted) Palette.Warn else Palette.Text)
            }
            Slider(
                value = p.volume, onValueChange = { p.applyVolume(it) }, valueRange = 0f..150f, modifier = Modifier.width(if (tight) 90.dp else 130.dp),
                colors = SliderDefaults.colors(thumbColor = Palette.Accent, activeTrackColor = Palette.Accent, inactiveTrackColor = Palette.Line),
            )
            if (!tight) Text("${p.volume.toInt()}%", color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.width(40.dp))
            if (item != null) FavoriteButton(p, vm, item, small)
            if (live) IconButton(onClick = { p.toggleGuide() }, modifier = small) {
                Icon(Icons.Rounded.ViewDay, "Programm unten ein/aus (E)", tint = if (p.showGuide) Palette.Accent else Palette.Text)
            }
            if (!tight) IconButton(onClick = { p.showInfo() }) { Icon(Icons.Rounded.Info, "Info (I)", tint = Palette.Text) }
            IconButton(onClick = { if (p.showList && p.panel == "av") p.showList = false else { p.panel = "av"; p.showList = true; p.refreshTracks() } }, modifier = small) {
                Icon(Icons.Rounded.Tune, "Ton & Bild", tint = if (p.showList && p.panel == "av") Palette.Accent else Palette.Text)
            }
            // Senderliste nur, wenn es etwas zum Umschalten gibt (mehr als ein Sender bzw. eine Folge)
            val many = (p.session?.items?.size ?: 0) > 1
            IconButton(
                onClick = { if (p.showList && p.panel == "channels") p.showList = false else { p.panel = "channels"; p.showList = true } },
                enabled = many, modifier = small,
            ) {
                Icon(Icons.AutoMirrored.Rounded.List, if (many) "Senderliste (L)" else "Nur ein Sender – keine Senderliste",
                    tint = when { !many -> Palette.Muted.copy(alpha = 0.4f); p.showList && p.panel == "channels" -> Palette.Accent; else -> Palette.Text })
            }
            IconButton(onClick = { p.togglePopup() }, modifier = small) { Icon(Icons.Rounded.PictureInPictureAlt, "Kleines Fenster im Vordergrund (P)", tint = Palette.Text) }
            IconButton(onClick = { p.toggleFullscreen() }, modifier = small) { Icon(Icons.Rounded.Fullscreen, "Vollbild (F)", tint = Palette.Text) }
            IconButton(onClick = { p.close() }, modifier = small) { Icon(Icons.Rounded.Close, "Beenden", tint = Palette.Text) }
        }
    }
}

@Composable
private fun SidePanel(p: PlayerController, s: PlayerController.Session, vm: AppViewModel) {
    Column(Modifier.width(330.dp).fillMaxHeight().background(Palette.Panel)) {
        Row(Modifier.padding(start = 12.dp, top = 10.dp, bottom = 6.dp)) {
            // Statt eines Senders kann dort gerade seine gespeicherte Sendung stehen
            val what = if (s.items.any { it.live }) "Sender" else if (s.items.first().key?.startsWith("r|") == true) "Teile" else "Folgen"
            if (s.items.size > 1) Chip("$what (${s.items.size})", p.panel == "channels") { p.panel = "channels" }
            Chip("Ton & Bild", p.panel == "av") { p.panel = "av"; p.refreshTracks() }
        }
        when {
            p.panel == "fav" && p.current?.live == true -> FavoritePanel(p, vm)
            p.panel == "channels" && s.items.size > 1 -> ChannelList(p, s, vm)
            else -> AvSettings(p)
        }
    }
}

@Composable
private fun ChannelList(p: PlayerController, s: PlayerController.Session, vm: AppViewModel) {
    val state = rememberLazyListState(initialFirstVisibleItemIndex = (p.index - 3).coerceAtLeast(0))
    LaunchedEffect(p.index) {
        val visible = state.layoutInfo.visibleItemsInfo.map { it.index }
        if (p.index !in visible) state.animateScrollToItem((p.index - 3).coerceAtLeast(0))
    }
    LazyColumn(state = state, modifier = Modifier.fillMaxSize()) {
        itemsIndexed(s.items) { i, it ->
            val sel = i == p.index
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 1.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (sel) Palette.Accent.copy(alpha = 0.18f) else Color.Transparent)
                    .clickable { p.select(i) }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val now = runningNow(vm, it)
                Text("${i + 1}", color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.width(30.dp))
                Column(Modifier.weight(1f).padding(vertical = if (now == null) 2.dp else 0.dp)) {
                    Text(
                        it.title, color = if (sel) Palette.Accent else Palette.Text, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                    )
                    if (now != null) Text(now, color = Palette.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (sel) Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(if (p.paused) Palette.Warn else Palette.Ok))
            }
        }
    }
}

private val LANG = mapOf(
    "de" to "Deutsch", "ger" to "Deutsch", "deu" to "Deutsch", "en" to "Englisch", "eng" to "Englisch",
    "fr" to "Französisch", "fre" to "Französisch", "fra" to "Französisch", "it" to "Italienisch", "ita" to "Italienisch",
    "es" to "Spanisch", "spa" to "Spanisch", "tr" to "Türkisch", "tur" to "Türkisch", "nl" to "Niederländisch", "dut" to "Niederländisch",
    "pl" to "Polnisch", "pol" to "Polnisch", "hr" to "Kroatisch", "srp" to "Serbisch", "sr" to "Serbisch", "ru" to "Russisch", "rus" to "Russisch",
    "ar" to "Arabisch", "ara" to "Arabisch", "pt" to "Portugiesisch", "por" to "Portugiesisch", "qaa" to "Originalton", "mul" to "mehrsprachig",
)

private fun trackLabel(t: MpvPlayer.Track, n: Int): String {
    val lang = LANG[t.lang.lowercase()] ?: t.lang.uppercase().ifBlank { null }
    return listOfNotNull(lang ?: "Spur $n", t.title.takeIf { it.isNotBlank() && it != t.lang }, t.codec.takeIf { it.isNotBlank() }?.uppercase())
        .joinToString(" · ")
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun AvSettings(p: PlayerController) {
    LaunchedEffect(Unit) { p.refreshTracks() }
    val audio = p.tracks.filter { it.type == "audio" }
    val subs = p.tracks.filter { it.type == "sub" }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
        Section("Tonspur") {
            if (audio.isEmpty()) Hint("Keine Auswahl (eine Tonspur)")
            audio.forEachIndexed { i, t -> Option(trackLabel(t, i + 1), t.selected) { p.selectAudio(t.id) } }
        }
        Section("Untertitel") {
            Option("Aus", subs.none { it.selected }) { p.selectSubtitle(null) }
            subs.forEachIndexed { i, t -> Option(trackLabel(t, i + 1), t.selected) { p.selectSubtitle(t.id) } }
        }
        Section("Bildformat") {
            Option("Automatisch", p.aspect == "auto") { p.setAspectMode("auto") }
            Option("16:9", p.aspect == "16:9") { p.setAspectMode("16:9") }
            Option("4:3", p.aspect == "4:3") { p.setAspectMode("4:3") }
            Option("Bild füllen (Ränder abschneiden)", p.aspect == "fill") { p.setAspectMode("fill") }
        }
        Section("Einschlaf-Timer") {
            FlowRow {
                Chip("Aus", p.sleepLeft == null) { p.sleepIn(0) }
                SleepTimer.CHOICES.forEach { m -> Chip(SleepTimer.label(m), p.sleepChosen == m) { p.sleepIn(m) } }
            }
            p.sleepLeft?.let { Hint("Die Wiedergabe endet in $it Min.") }
        }
        Section("Wiedergabe") {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                TwoLines("Hardware-Beschleunigung", "Bei Bildfehlern ausschalten", Modifier.weight(1f))
                Switch(checked = p.hwdec, onCheckedChange = { p.setHardwareDecoding(it) })
            }
        }
        Spacer(Modifier.height(10.dp))
        Hint(
            "Tasten: ↑ ↓ Sender (Film: 1 min) · Ziffern Sendernummer · → bzw. 0 letzter Sender · ← → spulen · Pos1 von vorn · Leertaste Pause · + − Lautstärke (oder Mausrad im Bild) · M stumm · " +
                "A Tonspur · U Untertitel · I Info · " + (if (Recordings.available) "R aufnehmen · " else "") + "L Liste · F / Doppelklick Vollbild · Esc zurück",
            color = Palette.Muted.copy(alpha = 0.8f),
        )
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Text(title, color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
    Column(content = content)
}

@Composable
private fun Option(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .background(if (selected) Palette.Accent.copy(alpha = 0.16f) else Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).clip(RoundedCornerShape(5.dp)).background(if (selected) Palette.Accent else Palette.Line))
        Spacer(Modifier.width(10.dp))
        Text(label, color = if (selected) Palette.Accent else Palette.Text, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
