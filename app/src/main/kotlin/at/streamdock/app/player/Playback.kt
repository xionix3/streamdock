package at.streamdock.app.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import at.streamdock.app.StreamDockApp
import at.streamdock.app.data.Archive
import at.streamdock.app.data.CrashLog
import at.streamdock.app.data.PlayItem
import at.streamdock.app.data.PlaybackQueue
import at.streamdock.app.data.PlaylistConfig
import at.streamdock.app.data.Positions
import at.streamdock.app.data.Recents
import at.streamdock.app.reminders.Reminder
import at.streamdock.app.ui.isTvDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Wiedergabe-Einstellungen nur für dieses Gerät (Handy/Tablet). */
object PlayerPrefs {
    private fun p(ctx: Context) = ctx.getSharedPreferences("player", Context.MODE_PRIVATE)
    fun background(ctx: Context) = p(ctx).getBoolean("background", true)
    fun setBackground(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("background", on).apply()
    fun pip(ctx: Context) = p(ctx).getBoolean("pip", true)
    fun setPip(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("pip", on).apply()
    /** Zurück aus dem Player (Live-TV): klein mit Ton in der App weiterlaufen lassen (alle Geräte, auch TV). */
    fun mini(ctx: Context) = p(ctx).getBoolean("mini", true)
    fun setMini(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("mini", on).apply()

    /** Ton läuft weiter, wenn der Bildschirm gesperrt bzw. die App verlassen wird (nicht am Fernseher). */
    fun backgroundAllowed(ctx: Context) = !isTvDevice(ctx) && background(ctx)
}

/**
 * Der Player lebt hier statt im Fenster: So läuft der Ton weiter, wenn das Fenster im Hintergrund ist
 * (gesperrter Bildschirm, kleines Fenster), und Sperrbildschirm/Benachrichtigung können umschalten.
 * Das Fenster ([PlayerActivity]) ist nur die Oberfläche dazu.
 */
@OptIn(UnstableApi::class)
object Playback {
    var player: ExoPlayer? = null
        private set
    private lateinit var app: Context
    private var altIndex = 0
    private var currentUrl: String? = null
    private var pausedAt = 0L
    private val scope = MainScope()
    private var epgJob: Job? = null
    /** Ende der Sendung, deren Name gerade am Sperrbildschirm steht (Sekunden, 0 = keine). */
    private var epgEnds = 0L
    private val time = SimpleDateFormat("HH:mm", Locale.GERMANY)

    // Überwachung (Live): hängt der Stream, lädt er zu lange, steht das Bild oder endet er, wird neu verbunden –
    // erst dieselbe Adresse, dann andere Quellen desselben Senders, danach immer wieder mit wachsender Pause.
    private var watchJob: Job? = null
    private var retryJob: Job? = null
    private var zapJob: Job? = null
    private var ticks = 0
    private var urlRetries = 0
    private var rounds = 0
    private var bufferingSince = 0L
    private var lastPos = -1L
    private var lastProgressAt = 0L
    private var stableSince = 0L
    /** Schon als „zuletzt gesehen“ gemerkt. */
    private var counted: PlayItem? = null
    private const val BUFFERING_LIMIT_MS = 15_000L
    private const val FROZEN_LIMIT_MS = 12_000L
    private const val STABLE_MS = 30_000L
    private const val NO_NETWORK = "Kein Netz – sobald es wieder da ist, geht es weiter"

    // Steht nur das Bild, läuft die Uhr des Players mit dem Ton weiter – deshalb zählen hier die gezeigten Bilder
    private var lastFrames = -1
    private var lastFrameAt = 0L
    private var pictureTries = 0
    /** Ab so vielen gezeigten Bildern (~2 s) gilt das Bild als bewegt; Radiosender mit Standbild kommen nie dorthin. */
    private const val MOVING_FRAMES = 50
    /** Beim Verlassen war gerade ein anderer Sender gewählt, aber noch nicht gestartet. */
    private var freshOnReturn = false

    /** Läuft gerade im kleinen Bild in der App (nach Zurück aus dem Player, während man einen anderen Sender sucht). */
    var mini by mutableStateOf(false)
        private set
    /** Zählt bei jedem Wechsel ins kleine Bild hoch – die Ansicht dazu wird dann neu aufgebaut. */
    var miniSeq by mutableIntStateOf(0)
        private set
    /** Name des laufenden Senders und eine Störung dazu (null = alles gut) – fürs kleine Bild. */
    var nowPlaying by mutableStateOf("")
        private set
    var trouble by mutableStateOf<String?>(null)
        private set
    /** Was dieses Gerät am laufenden Sender/Film nicht kann (z. B. Dolby-Ton) – null = alles in Ordnung. */
    var limit by mutableStateOf<String?>(null)
        private set
    /** Die App öffnet gerade den Player – beim Verlassen des Hauptfensters deshalb nicht anhalten. */
    @Volatile var opening = false
    /**
     * Fenster, das den Player gerade bedient. Android baut ein geschlossenes Fenster erst ab, wenn die App Zeit hat –
     * auf langsamen Geräten nach dem Öffnen des nächsten. Das alte darf dem neuen dann nichts mehr abdrehen.
     */
    var window: Any? = null

    /** Nur für den Bedienungstest: Die Steuerung bleibt stehen, bis der Test sie abgelesen hat. */
    var holdControls = false

    /** Einschlaf-Timer – beendet auch das kleine Bild bzw. den Ton bei gesperrtem Bildschirm. */
    val sleep = SleepTimer()

    private fun checkSleep() {
        when (sleep.check(playing = true)) {
            SleepTimer.Event.SOON -> onMessage?.invoke("${current()?.title.orEmpty()}\n${SleepTimer.SOON_TEXT}", 10_000)
            // Gleich still sein und die Verbindung freigeben. Das Vollbild schließt sich selbst und beendet dabei alles – ist der
            // Bildschirm gesperrt, lässt sich Android damit manchmal Zeit. Sonst läuft nur das kleine Bild in der App
            SleepTimer.Event.OVER -> { leave(); onFinished.let { if (it != null) it() else stop(app) } }
            SleepTimer.Event.NONE -> Unit
        }
    }

    fun showMini() { miniSeq++; mini = true }
    fun hideMini() { mini = false }

    /** Läuft oder lädt normal: kein Fehler und keine Warteschleife bis zum nächsten Verbindungsversuch. */
    fun healthy(): Boolean {
        val p = player ?: return false
        return p.playerError == null && retryJob?.isActive != true &&
            (p.playbackState == Player.STATE_READY || p.playbackState == Player.STATE_BUFFERING)
    }

    /** Störung melden: im Player als Einblendung, im kleinen Bild als zweite Zeile. */
    private fun notice(item: PlayItem, text: String, ms: Long) {
        trouble = text.substringBefore('\n')
        onMessage?.invoke("${item.title}\n$text", ms)
    }

    /** Meldung für die Oberfläche (Text, Anzeigedauer in ms) – nur solange ein Fenster offen ist. */
    var onMessage: ((String, Long) -> Unit)? = null
    /** Anderer Sender läuft (Umschalten, auch vom Sperrbildschirm). */
    var onChannelChanged: (() -> Unit)? = null
    /** Jetzt/Danach des laufenden Senders. */
    var onEpg: ((PlayItem, List<String>) -> Unit)? = null
    /** Film bzw. letzte Folge zu Ende: Das Fenster schließt sich. */
    var onFinished: (() -> Unit)? = null
    /** Fällige Erinnerung samt Antwort (true = umschalten, false = hier bleiben); true = das Vollbild ist vorne und kümmert sich darum. */
    var onReminder: ((Reminder, (Boolean) -> Unit) -> Boolean)? = null

    val items: List<PlayItem> get() = PlaybackQueue.items
    val index: Int get() = PlaybackQueue.index.coerceIn(0, (items.size - 1).coerceAtLeast(0))
    fun current(): PlayItem? = items.getOrNull(index)
    fun canZap() = items.size > 1 && current()?.live == true
    /** Gibt es in dieser Richtung noch etwas? Sender gehen rundherum, Folgen nicht. */
    fun canSkip(delta: Int) = if (current()?.live == true) canZap() else index + delta in items.indices
    private fun positions() = (app as StreamDockApp).repo.positions
    private fun recents() = (app as StreamDockApp).repo.recents

    fun ensure(ctx: Context): ExoPlayer {
        app = ctx.applicationContext
        return player ?: build(app).also { player = it }
    }

    private fun build(ctx: Context): ExoPlayer {
        val repo = (ctx as StreamDockApp).repo
        sleep.check(playing = false)                 // inzwischen abgelaufen: nicht gleich wieder ausschalten
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
        repo.settings.userAgent.takeIf { it.isNotBlank() }?.let { http.setUserAgent(it) }
        val renderers = DefaultRenderersFactory(ctx)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        val p = ExoPlayer.Builder(ctx, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(ctx, http)))
            .setLoadControl(loadControl())
            // Anruf/andere App: leiser bzw. Pause; Kopfhörer raus: Pause; WLAN und CPU bleiben bei gesperrtem Bildschirm wach
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) = handleError(error)
            override fun onTracksChanged(tracks: Tracks) = checkTracks(tracks)
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) {
                    trouble = null
                    if (!opened) { opened = true; goal = null; track?.works() }
                }
                // Live-Stream „zu Ende“ heißt: Anbieter hat die Verbindung geschlossen
                if (state == Player.STATE_ENDED && current()?.live == true && player?.playWhenReady == true) recover("Stream unterbrochen")
                // Folge zu Ende: gleich die nächste. Film bzw. letzte Folge: zurück in die App
                val film = current()?.takeIf { !it.live }
                if (state == Player.STATE_ENDED && film != null && track != null) { showOver(film); return }
                if (state == Player.STATE_ENDED && film != null) {
                    val dur = player?.duration?.takeIf { it != C.TIME_UNSET } ?: 0L
                    // Mitten im Film „zu Ende“ heißt: Der Anbieter hat die Verbindung getrennt
                    if (dur - (player?.currentPosition ?: 0L) > maxOf(60_000L, dur / 10) && filmAgain(film)) return
                    notePosition(ended = true)
                    if (!skip(+1)) onFinished?.invoke()
                }
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady) { pausedAt = SystemClock.elapsedRealtime(); notePosition(now = true); return }
                // Live nach längerer Pause: neu verbinden statt alten Puffer abzuspielen (bzw. an der toten Verbindung zu hängen)
                val item = current()
                if (pausedAt > 0 && item?.live == true && SystemClock.elapsedRealtime() - pausedAt > 10_000) {
                    currentUrl?.let { start(item, it) }
                }
                pausedAt = 0
            }
        })
        watchJob?.cancel()
        watchJob = scope.launch { while (isActive) { delay(2_000); watch(); noteState(); if (++ticks % 5 == 0 && player?.isPlaying == true) notePosition(); checkSleep(); renewEpg() } }
        return p
    }

    /** Für Fehlerberichte: wo das Bild gerade läuft und in welchem Format. */
    private fun noteState() {
        val p = player ?: return
        val where = when { mini -> "kleines Bild"; p.surfaceSize.width > 0 -> "Vollbild"; else -> "ohne Bild" }
        val v = p.videoFormat
        val picture = v?.let { " · ${it.width}×${it.height} ${it.sampleMimeType?.substringAfter('/')}" + if (ColorInfo.isTransferHdr(it.colorInfo)) " HDR" else "" }
        CrashLog.state(app, where + picture.orEmpty() + if (p.playWhenReady) "" else " · angehalten")
    }

    /** Stand von Film bzw. Folge merken (für „Weiterschauen“). */
    private fun notePosition(ended: Boolean = false, now: Boolean = ended) {
        val p = player ?: return
        val item = current() ?: return
        // Nur, wenn dieser Eintrag wirklich geladen ist – nicht gerade beim Wechsel zum nächsten
        if (item.live || p.currentMediaItem?.mediaId != currentUrl) return
        track?.let { positions().note(item, showPosition() / 1000, it.length, last = true, now = now); return }
        val dur = p.duration.takeIf { it != C.TIME_UNSET && it > 0 }?.div(1000) ?: 0L
        positions().note(item, if (ended && dur > 0) dur else p.currentPosition / 1000, dur, last = index == items.lastIndex, now = now)
    }

    fun playCurrent() {
        val item = current() ?: return
        PlaybackQueue.items = Archive.restore(items, index)
        track = item.archive?.let { ArchiveTrack(it) }
        seekJob?.cancel()
        goal = null
        zapJob?.cancel()
        retryJob?.cancel()
        altIndex = 0
        urlRetries = 0
        rounds = 0
        pictureTries = 0
        freshOnReturn = false
        filmTries = 0
        tornAt = 0
        nowPlaying = item.title
        trouble = null
        limit = null
        epgEnds = 0
        val from = positions().startAt(item)
        if (track != null) startShow(item, from) else start(item, item.url, from)
        onChannelChanged?.invoke()
        if (from > 0) onMessage?.invoke("${item.title}\nWeiter ab ${Positions.clock(from)}  ·  ⏮ = von vorn", 7_000)
        loadEpg()
    }

    /** Sofort zum nächsten bzw. vorigen Sender oder zur nächsten bzw. vorigen Folge (Sperrbildschirm, Benachrichtigung, Ende einer Folge). */
    fun skip(delta: Int): Boolean {
        if (!canSkip(delta)) return false
        notePosition(now = true)
        PlaybackQueue.index = (index + delta).mod(items.size)
        playCurrent()
        return true
    }

    /** Bestimmten Sender starten (Senderliste im Vollbild). Läuft er schon, bleibt alles, wie es ist. */
    fun zapTo(i: Int) {
        if (i !in items.indices || (i == index && !switching() && healthy())) return
        PlaybackQueue.index = i
        playCurrent()
    }

    /**
     * Umschalten mit der Fernbedienung: Name/Nummer sofort zeigen, den Sender erst starten, wenn ~½ s keine Taste
     * mehr kommt – so kann man mit ▲/▼ (auch gedrückt halten) zügig durch die Liste gehen.
     */
    fun zapDeferred(delta: Int): Boolean {
        if (items.size < 2) return false
        PlaybackQueue.index = (index + delta).mod(items.size)
        startSoon()
        return true
    }

    private fun startSoon() {
        retryJob?.cancel()
        zapJob?.cancel()
        nowPlaying = current()?.title.orEmpty()
        onChannelChanged?.invoke()
        zapJob = scope.launch { delay(450); zapJob = null; playCurrent() }
    }

    /** Der letzte Sender vor dem laufenden – null, wenn es noch keinen gibt. */
    fun last(): Recents.Stop? = current()?.takeIf { it.live }?.let { recents().last(it) }

    /** Zurück zum letzten Sender (Fernseher ▶) und samt der Liste, aus der er kam – nochmal drücken wechselt hin und her. */
    fun toLast(): Boolean {
        val s = recents().jump(items, index) ?: return false
        PlaybackQueue.items = s.items
        PlaybackQueue.index = s.index
        startSoon()
        return true
    }

    private fun switching() = zapJob?.isActive == true

    /** Alle 2 s: lädt der Live-Stream zu lange oder steht das Bild, neu verbinden. */
    private fun watch() {
        val p = player ?: return
        val now = SystemClock.elapsedRealtime()
        if (current()?.live != true || !p.playWhenReady || switching() || retryJob?.isActive == true) {
            bufferingSince = 0; lastProgressAt = now; stableSince = 0; lastFrameAt = now
            return
        }
        when (p.playbackState) {
            Player.STATE_BUFFERING -> {
                stableSince = 0
                if (bufferingSince == 0L) bufferingSince = now
                else if (now - bufferingSince > BUFFERING_LIMIT_MS) recover("lädt seit ${BUFFERING_LIMIT_MS / 1000} s nicht")
            }
            Player.STATE_READY -> {
                bufferingSince = 0
                val pos = p.currentPosition
                if (!p.isPlaying) { lastProgressAt = now; lastFrameAt = now; return }       // z. B. Ton kurz an andere App abgegeben
                if (pos != lastPos) {
                    lastPos = pos
                    lastProgressAt = now
                    if (stableSince == 0L) stableSince = now
                    if (pictureStuck(p, now)) { pictureTries++; recover("Bild steht"); return }
                    if (now - stableSince > Recents.STAY_MS && current() !== counted) { counted = current(); recents().watched(items, index) }
                    if (now - stableSince > STABLE_MS) { urlRetries = 0; rounds = 0 }
                } else if (now - lastProgressAt > FROZEN_LIMIT_MS) recover("Bild steht")
            }
            else -> bufferingSince = 0
        }
    }

    /**
     * Steht das Bild, während der Ton weiterläuft (z. B. springt beim Anbieter nur die Zeit der Bildspur)? Ohne Bildspur oder
     * wenn gerade kein Fenster das Bild zeigt (Bildschirm gesperrt), gibt es nichts zu prüfen. Neu verbunden wird, wenn vorher
     * ein bewegtes Bild da war, höchstens zweimal hintereinander, bzw. einmal, wenn gar keins kam: Hilft es nicht, soll
     * wenigstens der Ton ungestört weiterlaufen.
     */
    private fun pictureStuck(p: ExoPlayer, now: Long): Boolean {
        val frames = if (p.videoFormat == null || p.surfaceSize.width <= 0) -1
        else p.videoDecoderCounters?.let { it.ensureUpdated(); it.renderedOutputBufferCount } ?: -1
        if (frames < 0 || frames != lastFrames) {
            if (frames > MOVING_FRAMES && now - stableSince > STABLE_MS) pictureTries = 0
            lastFrames = frames
            lastFrameAt = now
            return false
        }
        if (now - lastFrameAt <= FROZEN_LIMIT_MS) return false
        return if (frames >= MOVING_FRAMES) pictureTries < 2 else frames == 0 && pictureTries == 0
    }

    /** Ton- oder Bildformat, das dieses Gerät nicht wiedergeben kann: sagen, statt einfach stumm bzw. schwarz zu bleiben. */
    private fun checkTracks(tracks: Tracks) {
        fun missing(type: Int): String? {
            if (!tracks.containsType(type) || tracks.isTypeSupported(type, true)) return null
            return when (tracks.groups.first { it.type == type }.getTrackFormat(0).sampleMimeType) {
                MimeTypes.AUDIO_AC3 -> "Dolby Digital"
                MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "Dolby Digital Plus"
                MimeTypes.AUDIO_AC4 -> "Dolby AC-4"
                MimeTypes.AUDIO_TRUEHD -> "Dolby TrueHD"
                MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_DTS_EXPRESS -> "DTS"
                MimeTypes.AUDIO_MPEG_L2 -> "MPEG-2-Ton"
                MimeTypes.VIDEO_H265 -> "HEVC"
                MimeTypes.VIDEO_AV1 -> "AV1"
                MimeTypes.VIDEO_MPEG2 -> "MPEG-2"
                else -> "dieses Format"
            }
        }
        val text = missing(C.TRACK_TYPE_VIDEO)?.let { "Kein Bild: Dieses Gerät kann $it nicht abspielen" }
            ?: missing(C.TRACK_TYPE_AUDIO)?.let { "Kein Ton: Dieses Gerät kann $it nicht abspielen" }
        if (text == limit) return
        limit = text
        if (text != null) current()?.let { onMessage?.invoke(it.title, 8_000) }
    }

    /**
     * Player nicht mehr zu sehen und kein Ton im Hintergrund (Home-Taste oder Standby am Fernseher): anhalten und die Verbindung
     * freigeben. Viele Anbieter erlauben nur eine, und der Fernseher hielte sie sonst besetzt, während man am Handy
     * weiterschauen will. Beim Zurückkommen geht es mit einer neuen weiter ([comeBack]), ein Film an derselben Stelle.
     */
    fun leave() {
        val p = player ?: return
        freshOnReturn = switching()
        zapJob?.cancel()
        notePosition(now = true)
        p.playWhenReady = false
        retryJob?.cancel()
        p.stop()
    }

    /** Wieder zu sehen: dort weiter, wo man war – Live neu verbunden, ein Film an derselben Stelle. */
    fun comeBack() {
        val p = player ?: return
        val item = current() ?: return
        when {
            freshOnReturn -> playCurrent()
            item.live && p.playbackState == Player.STATE_IDLE -> start(item, currentUrl ?: item.url)
            track != null && p.playbackState == Player.STATE_IDLE -> startShow(item, showPosition() / 1000)
            else -> { if (p.playbackState == Player.STATE_IDLE) p.prepare(); p.playWhenReady = true }
        }
    }

    /** Netz wieder da: gleich neu verbinden statt die Pause bis zum nächsten Versuch abzuwarten; ein Film geht an derselben Stelle weiter. */
    fun networkBack() {
        val p = player ?: return
        val item = current() ?: return
        if (!p.playWhenReady || switching() || (retryJob?.isActive != true && p.playerError == null)) return
        val at = if (item.live) 0 else maxOf(p.currentPosition, 0) / 1000
        retryJob?.cancel()
        retryJob = null
        urlRetries = 0; rounds = 0; altIndex = 0; filmTries = 0
        if (track != null) { startShow(item, showPosition() / 1000); return }
        start(item, if (item.live) item.url else currentUrl ?: item.url, at)
    }

    /** Neu verbinden: dieselbe Adresse (2×), dann Alternativen, dann immer wieder mit wachsender Pause (max. 30 s). */
    private fun recover(reason: String) {
        val item = current() ?: return
        if (!item.live || switching()) return
        retryJob?.cancel()
        bufferingSince = 0; stableSince = 0; lastPos = -1; lastProgressAt = SystemClock.elapsedRealtime(); lastFrameAt = lastProgressAt
        val url: String
        val wait: Long
        when {
            // Ohne Netz helfen keine anderen Quellen. Ist es wieder da, meldet sich [networkBack] – zur Sicherheit trotzdem nachsehen
            StreamDockApp.offline -> {
                url = item.url
                wait = 15_000L
                notice(item, NO_NETWORK, wait)
            }
            urlRetries < 2 -> {
                urlRetries++
                url = currentUrl ?: item.url
                wait = if (urlRetries == 1) 300L else 2_000L
                notice(item, "$reason – verbinde neu …", 4000)
            }
            altIndex < item.alternatives.size -> {
                url = item.alternatives[altIndex++]
                urlRetries = 0
                wait = 0L
                notice(item, "Quelle gestört – versuche Alternative $altIndex …", 4000)
            }
            else -> {
                rounds++
                altIndex = 0
                urlRetries = 0
                url = item.url
                wait = (5_000L * rounds).coerceAtMost(30_000L)
                notice(item, "Stream nicht erreichbar – neuer Versuch in ${wait / 1000} s" +
                    if (items.size > 1) "\n▲/▼: anderer Sender" else "", wait.coerceAtLeast(6_000L))
            }
        }
        retryJob = scope.launch {
            delay(wait)
            retryJob = null
            if (current() === item && player?.playWhenReady == true) start(item, url)
        }
    }

    private fun metadata(item: PlayItem, show: String?): MediaMetadata {
        val line = show ?: if (item.live) "Live-TV · StreamDock" else "StreamDock"
        return MediaMetadata.Builder()
            .setTitle(item.title)
            .setDisplayTitle(item.title)
            .setArtist(line)                 // Sperrbildschirm und Benachrichtigung
            .setSubtitle(line)               // Uhr, Auto und andere, die nur die Beschreibung lesen
            .apply { item.logo?.takeIf { it.startsWith("http") }?.let { setArtworkUri(Uri.parse(it)) } }
            .build()
    }

    // ------------------------------------------------ Gespeicherte Sendung (Archiv des Anbieters)
    /** null = Sender, Film oder Folge. */
    var track: ArchiveTrack? = null
        private set
    /** Der geöffnete Abschnitt läuft; dorthin wird gerade gespult (Sekunden seit Beginn der Sendung). */
    private var opened = false
    private var goal: Long? = null
    private var seekJob: Job? = null

    /** Stelle in der Sendung (ms). */
    fun showPosition(): Long {
        val t = track ?: return 0
        goal?.let { return it.coerceAtLeast(0) * 1000 }
        return (t.position((player?.currentPosition ?: 0L) / 1000.0) * 1000).toLong().coerceIn(0L, t.length * 1000)
    }

    private fun startShow(item: PlayItem, at: Long, play: Boolean = true) {
        val t = track ?: return
        val ahead = t.open(at)
        start(item, t.url, ahead, play)
        opened = false
        goal = t.base + ahead
    }

    /** Zu dieser Stelle (ms). Muss dafür neu verbunden werden, erst, wenn kurz keine Taste mehr kommt. */
    fun seekShow(ms: Long) {
        val t = track ?: return
        val p = player ?: return
        val item = current() ?: return
        val from = showPosition() / 1000
        val to = (ms / 1000).coerceIn(0L, maxOf(t.available - 30, 0L))
        val inside = (to - t.base) * 1000
        if (t.seekable && opened && goal == null && inside >= 0 && p.duration != C.TIME_UNSET && inside < p.duration - 5_000) { p.seekTo(inside); return }
        goal = to
        onMessage?.invoke("${Positions.clock(to)} / ${Positions.clock(t.length)}", 3_000)
        seekJob?.cancel()
        seekJob = scope.launch { delay(700); seekJob = null; if (track === t && current() === item) startShow(item, t.target(from, to), p.playWhenReady) }
    }

    /** Der geöffnete Abschnitt ist zu Ende bzw. abgerissen oder ging gar nicht erst auf. */
    private fun showOver(item: PlayItem) {
        val t = track ?: return
        if (seekJob?.isActive == true) return
        val at = showPosition() / 1000
        if (!opened) {
            if (t.next()) startShow(item, at) else notice(item, "Diese Sendung hat dein Anbieter nicht (mehr) gespeichert.", 12_000)
            return
        }
        when (t.ended(at)) {
            ArchiveTrack.End.ON -> startShow(item, at)
            ArchiveTrack.End.LIVE -> if (t.show.live != null) goLive() else onFinished?.invoke()
            ArchiveTrack.End.BROKEN -> notice(item, "Hier endet, was dein Anbieter gespeichert hat.", 12_000)
            ArchiveTrack.End.OVER -> { positions().note(item, t.length, t.length, last = true, now = true); onFinished?.invoke() }
        }
    }

    /** Läuft die Sendung noch? Dann geht es vom Archiv auch zurück zum laufenden Bild. */
    fun canGoLive(): Boolean = track?.show?.let { it.live != null && System.currentTimeMillis() / 1000 < it.endsAt } == true
    fun goLive() { val item = current() ?: return; track?.show?.live?.let { replace(item, it) } }

    /** Laufende Sendung von Anfang an, soweit sie der Anbieter gespeichert hat. */
    fun fromStart() {
        val item = current() ?: return
        scope.launch {
            val show = PlaybackQueue.actions?.fromStart(item)
            if (current() !== item) return@launch
            if (show != null) replace(item, show) else onMessage?.invoke("${item.title}\nDiese Sendung ist nicht von Anfang an gespeichert", 5_000)
        }
    }

    /** Statt des Senders seine gespeicherte Sendung zeigen bzw. umgekehrt – die Senderliste bleibt dieselbe. */
    private fun replace(old: PlayItem, new: PlayItem) {
        val i = index
        if (items.getOrNull(i) !== old) return
        notePosition(now = true)
        PlaybackQueue.items = items.toMutableList().also { it[i] = new }
        playCurrent()
    }

    /** Vorher angehaltenen Film wieder ins Bild holen, ohne ihn weiterlaufen zu lassen. */
    fun still() {
        val item = current() ?: return
        if (track != null) startShow(item, showPosition() / 1000, play = false) else player?.prepare()
    }

    private fun start(item: PlayItem, url: String, from: Long = 0, play: Boolean = true) {
        val p = player ?: return
        currentUrl = url
        pausedAt = 0
        bufferingSince = 0; lastPos = -1; stableSince = 0; lastProgressAt = SystemClock.elapsedRealtime()
        lastFrames = -1; lastFrameAt = lastProgressAt
        val media = MediaItem.Builder().setUri(url).setMediaId(url).setMediaMetadata(metadata(item, null))
        // Eine Sendung, die noch läuft, sieht für den Player wie Live-TV aus: Er soll trotzdem vorne anfangen und nicht schneller spielen
        if (item.archive != null) media.setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setMinPlaybackSpeed(1f).setMaxPlaybackSpeed(1f).build())
        if (from > 0 || item.archive != null) p.setMediaItem(media.build(), from * 1000) else p.setMediaItem(media.build())
        p.prepare()
        p.playWhenReady = play
    }

    /** Film: Versuche nach einem Abbruch mittendrin und die Stelle (ms), an der er abriss. */
    private var filmTries = 0
    private var tornAt = 0L

    /** Film mittendrin abgerissen: gleich dort weiter statt mit einer Fehlermeldung stehen zu bleiben (höchstens dreimal hintereinander). */
    private fun filmAgain(item: PlayItem): Boolean {
        val at = player?.currentPosition ?: return false
        if (at > tornAt + 60_000) filmTries = 0
        if (at < 10_000 || filmTries >= 3) return false
        filmTries++
        tornAt = at
        notice(item, "Verbindung unterbrochen – weiter ab ${Positions.clock(at / 1000)}", 5000)
        val url = currentUrl ?: item.url
        retryJob?.cancel()
        retryJob = scope.launch {
            delay(2_000L * filmTries)
            retryJob = null
            if (current() === item && player?.playWhenReady == true) start(item, url, at / 1000)
        }
        return true
    }

    private fun handleError(e: PlaybackException) {
        val p = player ?: return
        if (e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            p.seekToDefaultPosition()
            p.prepare()
            return
        }
        if (switching()) return                      // gleich startet ohnehin ein anderer Sender
        val item = current() ?: return
        if (item.live) { recover("Verbindung unterbrochen (${e.errorCodeName.removePrefix("ERROR_CODE_")})"); return }
        if (StreamDockApp.offline) { notice(item, NO_NETWORK, 15_000); return }
        if (track != null) { showOver(item); return }
        if (filmAgain(item)) return
        if (altIndex < item.alternatives.size) {
            val url = item.alternatives[altIndex++]
            notice(item, "Quelle gestört – versuche Alternative $altIndex …", 4000)
            start(item, url)
            return
        }
        notice(item, "Stream nicht verfügbar (${e.errorCodeName})", 8000)
    }

    /** Sendung zu Ende: am Sperrbildschirm und in der Benachrichtigung die nächste zeigen (im Bild nicht von selbst). */
    private fun renewEpg() {
        val now = System.currentTimeMillis() / 1000
        if (epgEnds !in 1..now) return
        epgEnds = now + 300                       // klappt es nicht, in fünf Minuten wieder
        loadEpg(show = false)
    }

    /** Jetzt/Danach holen – fürs Fenster ([show]) und für Sperrbildschirm/Benachrichtigung. */
    fun loadEpg(show: Boolean = true) {
        val item = current() ?: return
        val pl: PlaylistConfig = PlaybackQueue.playlists[item.sourceId] ?: return
        val id = item.streamId ?: return
        if (!item.live || pl.type != PlaylistConfig.Type.XTREAM || !::app.isInitialized) return
        val repo = (app as StreamDockApp).repo
        epgJob?.cancel()
        epgJob = scope.launch {
            val epg = withContext(Dispatchers.IO) { runCatching { repo.xtream(pl).shortEpg(id) }.getOrNull() }
            if (epg.isNullOrEmpty() || current() !== item) return@launch
            val now = System.currentTimeMillis() / 1000
            val coming = epg.filter { it.end == 0L || it.end > now }.take(2)
            val lines = coming.mapIndexed { i, e ->
                val span = if (e.start > 0) "${time.format(Date(e.start * 1000))}–${time.format(Date(e.end * 1000))}  " else ""
                (if (i == 0) "Jetzt: " else "Danach: ") + span + e.title
            }
            if (lines.isEmpty()) return@launch
            epgEnds = coming.first().end
            if (show) onEpg?.invoke(item, lines)
            // Sendung auch am Sperrbildschirm zeigen (gleiche Adresse → läuft ohne Unterbrechung weiter)
            val p = player ?: return@launch
            val mi = p.currentMediaItem ?: return@launch
            if (p.mediaItemCount == 1 && mi.localConfiguration?.uri?.toString() == currentUrl) {
                p.replaceMediaItem(0, mi.buildUpon().setMediaMetadata(metadata(item, lines[0].removePrefix("Jetzt: "))).build())
            }
        }
    }

    /** Wiedergabe ganz beenden: Player freigeben, Hintergrund-Dienst und Benachrichtigung weg. */
    fun stop(ctx: Context) {
        notePosition(now = true)
        mini = false
        trouble = null
        limit = null
        opening = false
        epgJob?.cancel()
        watchJob?.cancel()
        retryJob?.cancel()
        zapJob?.cancel()
        seekJob?.cancel()
        goal = null
        track = null
        player?.let { it.stop(); it.release() }
        player = null
        currentUrl = null
        CrashLog.state(ctx, "kein Player")
        ctx.applicationContext.stopService(Intent(ctx.applicationContext, PlaybackService::class.java))
    }
}

/**
 * ⏮/⏭ in der Steuerung im Bild, am Sperrbildschirm, in der Benachrichtigung und bei Bild-im-Bild: anderer Sender bzw. andere
 * Folge. [deferred]: Sender erst starten, wenn kurz nichts mehr kommt (mehrmals schnell hintereinander gedrückt).
 * Bei einer gespeicherten Sendung zählt außerdem deren Länge und Stelle – der Player selbst kennt nur den geöffneten Abschnitt.
 */
@OptIn(UnstableApi::class)
class SkipPlayer(player: Player, private val deferred: Boolean = false) : ForwardingPlayer(player) {
    private fun can(command: Int): Boolean = when (command) {
        Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> Playback.canSkip(+1)
        Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> Playback.canSkip(-1)
        Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD -> Playback.track != null
        else -> false
    }

    private var line: Pair<ArchiveTrack, Timeline>? = null

    override fun getCurrentTimeline(): Timeline {
        val t = Playback.track ?: return super.getCurrentTimeline()
        line?.takeIf { it.first === t }?.let { return it.second }
        return SinglePeriodTimeline(t.length * 1_000_000, true, false, false, null, currentMediaItem ?: MediaItem.EMPTY).also { line = t to it }
    }
    override fun getDuration(): Long = Playback.track?.let { it.length * 1000 } ?: super.getDuration()
    override fun getContentDuration(): Long = Playback.track?.let { it.length * 1000 } ?: super.getContentDuration()
    override fun getCurrentPosition(): Long = if (Playback.track != null) Playback.showPosition() else super.getCurrentPosition()
    override fun getContentPosition(): Long = if (Playback.track != null) Playback.showPosition() else super.getContentPosition()
    override fun getBufferedPosition(): Long = if (Playback.track != null) Playback.showPosition() + totalBufferedDuration else super.getBufferedPosition()
    override fun getContentBufferedPosition(): Long = if (Playback.track != null) Playback.showPosition() + totalBufferedDuration else super.getContentBufferedPosition()
    override fun isCurrentMediaItemSeekable(): Boolean = Playback.track != null || super.isCurrentMediaItemSeekable()
    override fun isCurrentMediaItemLive(): Boolean = Playback.track == null && super.isCurrentMediaItemLive()
    override fun isCurrentMediaItemDynamic(): Boolean = Playback.track == null && super.isCurrentMediaItemDynamic()
    override fun seekTo(positionMs: Long) { if (Playback.track != null) Playback.seekShow(positionMs) else super.seekTo(positionMs) }
    override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
        if (Playback.track != null) Playback.seekShow(if (positionMs == C.TIME_UNSET) 0 else positionMs) else super.seekTo(mediaItemIndex, positionMs)
    }
    override fun seekBack() { if (Playback.track != null) Playback.seekShow(currentPosition - seekBackIncrement) else super.seekBack() }
    override fun seekForward() { if (Playback.track != null) Playback.seekShow(currentPosition + seekForwardIncrement) else super.seekForward() }

    private fun go(delta: Int): Boolean = if (deferred && Playback.canZap()) Playback.zapDeferred(delta) else Playback.skip(delta)

    override fun getAvailableCommands(): Player.Commands {
        val b = super.getAvailableCommands().buildUpon()
        COMMANDS.forEach { b.addIf(it, can(it)) }
        return b.build()
    }

    override fun isCommandAvailable(command: Int): Boolean = can(command) || super.isCommandAvailable(command)
    override fun hasNextMediaItem() = Playback.canSkip(+1)
    override fun hasPreviousMediaItem() = Playback.canSkip(-1)
    override fun seekToNext() { go(+1) }
    override fun seekToNextMediaItem() { go(+1) }
    override fun seekToPreviousMediaItem() { go(-1) }

    /** Film bzw. Folge: erst an den Anfang, ganz am Anfang zur vorigen Folge. */
    override fun seekToPrevious() {
        val live = Playback.current()?.live == true
        if (live || currentPosition <= maxSeekToPreviousPosition) { if (go(-1)) return }
        if (!live) seekTo(0)
    }

    private companion object {
        val COMMANDS = intArrayOf(
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD,
        )
    }
}

/**
 * Puffer: ExoPlayer hält ihn als 64-KB-Blöcke im Java-Speicher, Standard bis 50 s bzw. ~130 MB bei 4K. Auf TV-Sticks
 * (384 MB Java, davon ~180 MB für große Senderlisten mit Programm) wäre das zu viel. Für Live-TV reichen 30 s;
 * die Bytes werden nach dem Java-Speicher des Geräts begrenzt (384 MB → 48 MB, 512 MB+ → 64 MB).
 */
private fun loadControl(): androidx.media3.exoplayer.DefaultLoadControl {
    val max = Runtime.getRuntime().maxMemory()
    val bytes = (max / 8).coerceIn(24L * 1024 * 1024, 64L * 1024 * 1024).toInt()
    return androidx.media3.exoplayer.DefaultLoadControl.Builder()
        .setBufferDurationsMs(15_000, 30_000, 2_500, 5_000)
        .setTargetBufferBytes(bytes)
        .setPrioritizeTimeOverSizeThresholds(false)
        .build()
}
