package at.streamdock.desktop

import at.streamdock.app.ui.editableGroups
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.ViewDay
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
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
import at.streamdock.app.data.KeyValueStore
import at.streamdock.app.data.PlayItem
import at.streamdock.app.data.PlaylistConfig
import at.streamdock.app.data.XtreamClient.EpgEntry
import at.streamdock.app.player.LiveRecovery
import at.streamdock.app.player.StallDetector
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

/** Zustand der Wiedergabe (Senderliste, Vollbild, Lautstärke, Spuren, Ausfallsicherung). */
class PlayerController(private val dataDir: File, private val kv: KeyValueStore, private val userAgent: () -> String?) : MpvListener {

    data class Session(val items: List<PlayItem>, val playlists: Map<String, PlaylistConfig>)

    var session by mutableStateOf<Session?>(null)
        private set
    var index by mutableStateOf(0)
        private set
    var fullscreen by mutableStateOf(false)
    var showList by mutableStateOf(true)
    /** Seitenleiste: "channels" = Senderliste, "av" = Ton & Bild */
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

    // Überwachung (Live) wie in der Android-App: hängt der Stream, lädt er zu lange, steht das Bild oder bricht er ab,
    // wird neu verbunden – dieselbe Adresse, dann andere Quellen, danach immer wieder mit wachsender Pause.
    private var recovery: LiveRecovery? = null
    private val stall = StallDetector()
    private var retryJob: Job? = null
    private var pausedAt = 0L

    init {
        scope.launch { while (isActive) { delay(2_000); watch(); StayAwake.set(session != null && mpv != null && !paused) } }
    }

    val current: PlayItem? get() = session?.items?.getOrNull(index)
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
        session = Session(items, playlists)
        index = start.coerceIn(0, (items.size - 1).coerceAtLeast(0))
        showList = items.size > 1 && items.first().live
        panel = if (items.size > 1) "channels" else "av"
        if (mpv != null) startCurrent()
    }

    fun close() {
        StayAwake.set(false)
        retryJob?.cancel()
        recovery = null
        session = null
        fullscreen = false
        epg = emptyList()
        message = null
        tracks = emptyList()
    }

    /**
     * Natives Videofenster ist da -> mpv starten. Beim Wechsel ins Vollbild-Fenster entsteht ein neues
     * Videofenster; laufende Filme machen an derselben Stelle weiter.
     */
    fun attach(wid: Long, canvas: Any) {
        try {
            mpv?.let { old ->
                if (current?.live == false) resumeAt = old.get("time-pos")?.toDoubleOrNull() ?: 0.0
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
        mpv?.let { if (current?.live == false) resumeAt = it.get("time-pos")?.toDoubleOrNull() ?: resumeAt }
        mpv?.destroy()
        mpv = null
        owner = null
        frame = null
    }

    fun select(i: Int) {
        val s = session ?: return
        if (i !in s.items.indices) return
        index = i
        startCurrent()
    }

    fun next() {
        val s = session ?: return
        if (current?.live == true) select((index + 1) % s.items.size) else mpv?.command("seek", "60")
    }

    fun prev() {
        val s = session ?: return
        if (current?.live == true) select((index - 1 + s.items.size) % s.items.size) else mpv?.command("seek", "-60")
    }

    fun seek(seconds: Int) { if (current?.live == false) mpv?.command("seek", seconds.toString()) }
    fun togglePause() = mpv?.command("cycle", "pause")
    private var lastToggle = 0L
    private var lastClick = 0L

    /** Doppelklick kann von mpv und vom Fenster gleichzeitig kommen -> kurz entprellen. */
    fun toggleFullscreen() {
        val now = System.currentTimeMillis()
        if (now - lastToggle < 600) return
        lastToggle = now
        fullscreen = !fullscreen
    }

    fun toggleGuide() {
        showGuide = !showGuide
        kv.putBoolean("playerGuide", showGuide)
        if (showGuide) refreshEpg()
    }

    /** Einzelklicks aus mpv: zwei kurz hintereinander = Doppelklick = Vollbild an/aus. */
    private fun click() {
        val now = System.currentTimeMillis()
        if (now - lastClick < 450) { lastClick = 0; toggleFullscreen() } else lastClick = now
    }
    fun back() { if (fullscreen) fullscreen = false else close() }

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
    }

    private fun startCurrent(keepPosition: Boolean = false) {
        val item = current ?: return
        retryJob?.cancel()
        recovery = LiveRecovery(listOf(item.url) + item.alternatives)
        stall.reset(System.currentTimeMillis())
        pausedAt = 0
        message = null
        tracks = emptyList()
        if (!keepPosition) { epg = emptyList(); resumeAt = 0.0 }
        val m = mpv ?: return
        m.set("start", if (resumeAt > 5 && !item.live) "+%.1f".format(java.util.Locale.ROOT, resumeAt) else "none")
        m.load(item.url)
        applyAspect()
        refreshEpg()
    }

    fun refreshEpg() {
        val item = current ?: return
        val f = epgFetcher ?: return
        if (!item.live) return
        scope.launch {
            val list = runCatching { f(item) }.getOrDefault(emptyList())
            if (current == item) epg = list
        }
    }

    /** Tastatur – greift immer, auch wenn das Videofenster den Fokus hat. */
    fun onKey(e: KeyEvent): Boolean {
        if (session == null || e.id != KeyEvent.KEY_PRESSED) return false
        when (e.keyCode) {
            KeyEvent.VK_ESCAPE, KeyEvent.VK_BACK_SPACE -> back()
            KeyEvent.VK_F, KeyEvent.VK_F11 -> toggleFullscreen()
            KeyEvent.VK_UP, KeyEvent.VK_PAGE_UP -> prev()
            KeyEvent.VK_DOWN, KeyEvent.VK_PAGE_DOWN -> next()
            KeyEvent.VK_LEFT -> if (current?.live == false) seek(-10) else return false
            KeyEvent.VK_RIGHT -> if (current?.live == false) seek(10) else return false
            KeyEvent.VK_SPACE -> togglePause()
            KeyEvent.VK_PLUS, KeyEvent.VK_ADD, KeyEvent.VK_EQUALS -> changeVolume(5)
            KeyEvent.VK_MINUS, KeyEvent.VK_SUBTRACT -> changeVolume(-5)
            KeyEvent.VK_M -> toggleMute()
            KeyEvent.VK_A -> cycleAudio()
            KeyEvent.VK_U -> cycleSubtitles()
            KeyEvent.VK_I -> showInfo()
            KeyEvent.VK_E, KeyEvent.VK_G -> toggleGuide()
            KeyEvent.VK_L, KeyEvent.VK_ENTER -> if ((session?.items?.size ?: 0) > 1 || showList) { panel = "channels"; showList = !showList }
            else -> return false
        }
        return true
    }

    // ------------------------------------------------ Ereignisse aus mpv
    override fun onFileLoaded() {
        message = null
        if (resumeAt > 0) { mpv?.set("start", "none"); resumeAt = 0.0 }
        refreshTracks()
        current?.let { item -> scope.launch { delay(700); if (current == item) mpv?.osd(infoText(item), 4000) } }
    }

    override fun onEndFile(reason: Int, error: Int) {
        val item = current ?: return
        if (reason == 2 || reason == 3 || reason == 5) return          // neu geladen / beendet / Weiterleitung
        if (item.live) {
            recover(if (reason == 4) "Verbindung unterbrochen" else "Stream unterbrochen")
        } else if (reason == 0) {
            val s = session ?: return
            if (index < s.items.lastIndex) select(index + 1) else message = "Zu Ende"
        } else {
            message = "Wiedergabe fehlgeschlagen"
            mpv?.osd("Wiedergabe fehlgeschlagen", 6000)
        }
    }

    /** Alle 2 s: lädt der Live-Stream zu lange oder steht das Bild -> neu verbinden. */
    private fun watch() {
        val now = System.currentTimeMillis()
        val item = current
        val m = mpv
        if (item == null || !item.live || m == null || paused || retryJob?.isActive == true) {
            stall.reset(now)
            return
        }
        val buffering = m.get("paused-for-cache") == "yes" || m.get("idle-active") == "yes"
        val pos = m.get("time-pos")?.toDoubleOrNull()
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

    override fun onMessage(args: List<String>) {
        if (args.firstOrNull() != "sd") return
        when (args.getOrNull(1)) {
            "next" -> next()
            "prev" -> prev()
            "back" -> back()
            "list" -> if ((session?.items?.size ?: 0) > 1 || showList) { panel = "channels"; showList = !showList }
            "fullscreen" -> toggleFullscreen()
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

@Composable
fun PlayerScreen(p: PlayerController, vm: AppViewModel) {
    val s = p.session ?: return
    val item = p.current
    LaunchedEffect(item) {
        while (true) { delay(60_000); p.refreshEpg() }
    }
    Column(Modifier.fillMaxSize().background(Color.Black)) {
        if (!p.fullscreen) PlayerHeader(p, vm, item)
        Row(Modifier.fillMaxWidth().weight(1f)) {
            Box(Modifier.weight(1f).fillMaxHeight().background(Color.Black), contentAlignment = Alignment.Center) {
                if (p.available && !p.embedded) {
                    SoftwareVideo(p)
                } else if (p.available) {
                    SwingPanel(
                        background = Color.Black,
                        modifier = Modifier.fillMaxSize(),
                        factory = {
                            MpvCanvas(onReady = { wid, c -> p.attach(wid, c) }, onGone = { c -> p.detach(c) },
                                onDoubleClick = { p.toggleFullscreen() })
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
            if (!p.fullscreen && p.showList) SidePanel(p, s)
        }
        if (p.showGuide && item?.live == true) GuideStrip(p, vm, item)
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
    val nowS = System.currentTimeMillis() / 1000
    val list = p.epg.filter { it.end == 0L || it.end > nowS }
    Column(Modifier.fillMaxWidth().background(Palette.Panel).padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Programm · ${item.title}", color = Palette.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            FavoriteButton(vm, item)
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

/** Stern: laufenden Sender zu einer Favoriten-Gruppe (oder einer neuen) hinzufügen. */
@Composable
private fun FavoriteButton(vm: AppViewModel, item: PlayItem) {
    val st by vm.state.collectAsState()
    var open by remember { mutableStateOf(false) }
    var newGroup by remember { mutableStateOf(false) }
    val c = remember(item, st.catalog) { vm.channelFor(item.sourceId, item.streamId) }
    if (!item.live || c == null) return
    val fav = remember(st.favorites, c) { vm.isFavorite(c) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(if (fav) Icons.Rounded.Star else Icons.Rounded.StarBorder, "Zu Favoriten", tint = if (fav) Palette.Warn else Palette.Text)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Text("„${item.title}“ zu …", color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
            st.editableGroups().forEach { g ->
                DropdownMenuItem(text = { Text(g) }, onClick = { open = false; vm.addFavorites(listOf(c), g) })
            }
            HorizontalDivider()
            DropdownMenuItem(text = { Text("Neue Gruppe …") }, onClick = { open = false; newGroup = true })
        }
    }
    if (newGroup) TextInputDialog("Neue Gruppe", "Name der Gruppe", onDismiss = { newGroup = false }) { name ->
        if (name.isNotBlank()) vm.addFavorites(listOf(c), name.trim())
    }
}

/** Platzhalter im Hauptfenster, während das Video im Vollbild-Fenster läuft. */
@Composable
fun FullscreenPlaceholder(p: PlayerController) {
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(p.current?.title.orEmpty(), color = Palette.Text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Hint("Läuft im Vollbild – Doppelklick, Esc oder F zum Zurückkehren.")
            Spacer(Modifier.height(16.dp))
            PrimaryButton("Vollbild beenden") { p.fullscreen = false }
        }
    }
}

@Composable
private fun PlayerHeader(p: PlayerController, vm: AppViewModel, item: PlayItem?) {
    Row(
        Modifier.fillMaxWidth().background(Palette.Panel).padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = { p.close() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Zurück (Esc)", tint = Palette.Text) }
        Spacer(Modifier.width(4.dp))
        Column(Modifier.weight(1f)) {
            Text(item?.title.orEmpty(), color = Palette.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val nowS = System.currentTimeMillis() / 1000
            val now = p.epg.firstOrNull { it.start <= nowS && (it.end == 0L || it.end > nowS) }
            val next = p.epg.firstOrNull { it.start > nowS }
            val line = p.message ?: listOfNotNull(
                now?.let { "Jetzt: ${it.title}" },
                next?.let { "${hm(it.start)} ${it.title}" },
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
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { p.prev() }) { Icon(Icons.Rounded.SkipPrevious, if (live) "Vorheriger Sender (↑)" else "1 min zurück", tint = Palette.Text) }
            IconButton(onClick = { p.next() }) { Icon(Icons.Rounded.SkipNext, if (live) "Nächster Sender (↓)" else "1 min vor", tint = Palette.Text) }
            IconButton(onClick = { p.toggleMute() }) {
                Icon(if (p.muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp, "Ton aus/an (M)",
                    tint = if (p.muted) Palette.Warn else Palette.Text)
            }
            Slider(
                value = p.volume, onValueChange = { p.applyVolume(it) }, valueRange = 0f..150f, modifier = Modifier.width(130.dp),
                colors = SliderDefaults.colors(thumbColor = Palette.Accent, activeTrackColor = Palette.Accent, inactiveTrackColor = Palette.Line),
            )
            Text("${p.volume.toInt()}%", color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.width(40.dp))
            if (item != null) FavoriteButton(vm, item)
            if (live) IconButton(onClick = { p.toggleGuide() }) {
                Icon(Icons.Rounded.ViewDay, "Programm unten ein/aus (E)", tint = if (p.showGuide) Palette.Accent else Palette.Text)
            }
            IconButton(onClick = { p.showInfo() }) { Icon(Icons.Rounded.Info, "Info (I)", tint = Palette.Text) }
            IconButton(onClick = { if (p.showList && p.panel == "av") p.showList = false else { p.panel = "av"; p.showList = true; p.refreshTracks() } }) {
                Icon(Icons.Rounded.Tune, "Ton & Bild", tint = if (p.showList && p.panel == "av") Palette.Accent else Palette.Text)
            }
            // Senderliste nur, wenn es etwas zum Umschalten gibt (mehr als ein Sender bzw. eine Folge)
            val many = (p.session?.items?.size ?: 0) > 1
            IconButton(
                onClick = { if (p.showList && p.panel == "channels") p.showList = false else { p.panel = "channels"; p.showList = true } },
                enabled = many,
            ) {
                Icon(Icons.AutoMirrored.Rounded.List, if (many) "Senderliste (L)" else "Nur ein Sender – keine Senderliste",
                    tint = when { !many -> Palette.Muted.copy(alpha = 0.4f); p.showList && p.panel == "channels" -> Palette.Accent; else -> Palette.Text })
            }
            IconButton(onClick = { p.toggleFullscreen() }) { Icon(Icons.Rounded.Fullscreen, "Vollbild (F)", tint = Palette.Text) }
        }
    }
}

@Composable
private fun SidePanel(p: PlayerController, s: PlayerController.Session) {
    Column(Modifier.width(330.dp).fillMaxHeight().background(Palette.Panel)) {
        Row(Modifier.padding(start = 12.dp, top = 10.dp, bottom = 6.dp)) {
            if (s.items.size > 1) Chip(if (s.items.first().live) "Sender (${s.items.size})" else "Folgen (${s.items.size})", p.panel == "channels") { p.panel = "channels" }
            Chip("Ton & Bild", p.panel == "av") { p.panel = "av"; p.refreshTracks() }
        }
        if (p.panel == "channels" && s.items.size > 1) ChannelList(p, s) else AvSettings(p)
    }
}

@Composable
private fun ChannelList(p: PlayerController, s: PlayerController.Session) {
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
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("${i + 1}", color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.width(30.dp))
                Text(
                    it.title, color = if (sel) Palette.Accent else Palette.Text, fontSize = 14.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                )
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
        Section("Wiedergabe") {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                TwoLines("Hardware-Beschleunigung", "Bei Bildfehlern ausschalten", Modifier.weight(1f))
                Switch(checked = p.hwdec, onCheckedChange = { p.setHardwareDecoding(it) })
            }
        }
        Spacer(Modifier.height(10.dp))
        Hint(
            "Tasten: ↑ ↓ Sender · ← → spulen · Leertaste Pause · + − Lautstärke (oder Mausrad im Bild) · M stumm · " +
                "A Tonspur · U Untertitel · I Info · L Liste · F / Doppelklick Vollbild · Esc zurück",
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
