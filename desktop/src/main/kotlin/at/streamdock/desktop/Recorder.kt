package at.streamdock.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import at.streamdock.app.data.PlayItem
import at.streamdock.app.player.LiveRecovery
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * Aufnehmen am PC. Solange der Sender im Player läuft, schreibt dessen mpv ihn unverändert mit – über dieselbe Verbindung, denn
 * viele Anbieter erlauben nur eine. Macht man den Player zu oder ist eine vorgemerkte Aufnahme dran, übernimmt ein zweites mpv
 * ohne Bild und Ton. Bei jeder neuen Verbindung beginnt eine neue Datei („Teil 2“): In eine angefangene weiterzuschreiben,
 * brächte beim Spulen die Zeiten durcheinander.
 */
class Recorder(private val scope: CoroutineScope, val files: Recordings, private val userAgent: () -> String?) : MpvListener {

    /** Was aufgenommen wird, seit [since]; [showEnd] = so lange dauert die Sendung laut Programm (Unix-Sekunden). */
    class Take(val item: PlayItem, val title: String, val since: Long, val showEnd: Long?) {
        /** Hört dann von selbst auf, null = erst, wenn man sie beendet. */
        var until by mutableStateOf(showEnd?.let { it + RESERVE })
        internal val parts = ArrayList<File>()
    }

    var take by mutableStateOf<Take?>(null)
        private set
    /** Ohne Bild im Hintergrund, mit eigener Verbindung. */
    var background by mutableStateOf(false)
        private set
    var bytes by mutableLongStateOf(0L)
        private set
    var trouble by mutableStateOf<String?>(null)
        private set
    /** Der Player nimmt gerade auf. */
    val inPlayer: Boolean get() = take != null && !background

    /** Meldung für die App (fertig, Platte voll …). */
    var onNote: ((String) -> Unit)? = null
    /** Im Hintergrund kommt nichts an, obwohl es schon öfter versucht wurde: Der Anbieter lässt wohl keine zweite Verbindung zu. */
    var onBlocked: ((Take) -> Unit)? = null

    /** Das mpv, das gerade schreibt. */
    private var writer: MpvPlayer? = null
    private var own: MpvPlayer? = null
    private var recovery: LiveRecovery? = null
    private var retry: Job? = null
    private var grownAt = 0L
    private var grown = 0L
    private var failures = 0
    /** Dateiart der Aufnahme: .ts verträgt jeder Player, aber nicht jede Tonspur passt hinein – .mkv nimmt alles. */
    private var ext = "ts"
    private var openedAt = 0L

    /** Warum es gar nicht erst geht, null = nichts im Weg. */
    fun obstacle(): String? = files.problem() ?: files.folder.usableSpace.takeIf { it in 1 until 2 * MIN_FREE }
        ?.let { "Zu wenig Platz: Auf dem Laufwerk sind nur noch ${Recordings.size(it)} frei." }

    /** Läuft gerade in [mpv]: ab dem, was man gerade sieht, aufnehmen. */
    fun start(mpv: MpvPlayer, item: PlayItem, title: String, showEnd: Long?) {
        stop()
        take = Take(item, title, now(), showEnd)
        background = false
        ext = "ts"
        write(mpv, mpv.get("time-pos") ?: "0")
    }

    /** Vorgemerkte Aufnahme, ohne dass jemand zusieht. */
    fun startUnseen(item: PlayItem, title: String, showEnd: Long?) {
        stop()
        take = Take(item, title, now(), showEnd)
        ext = "ts"
        unseen(0)
    }

    /** Der Player hat den Sender neu verbunden bzw. wieder geöffnet: dort weiter aufnehmen. */
    fun continueIn(mpv: MpvPlayer) { if (inPlayer) write(mpv, "0") }

    /** Der Player öffnet gleich denselben Sender: eigene Verbindung freigeben, er macht mit [continueIn] weiter. */
    fun handOver() {
        if (take == null || !background) return
        release()
        background = false
    }

    /** Der Player geht zu bzw. zeigt etwas anderes: ohne Bild weiter – nach einem Moment, damit dessen Verbindung vorher weg ist. */
    fun toBackground() { if (inPlayer) unseen(1_500) }

    private fun unseen(waitMs: Long) {
        val t = take ?: return
        writer = null
        background = true
        failures = 0
        grownAt = System.currentTimeMillis() + waitMs
        recovery = LiveRecovery(listOf(t.item.url) + t.item.alternatives)
        retry?.cancel()
        retry = scope.launch {
            delay(waitMs)
            retry = null
            if (take !== t || !background) return@launch
            try {
                own = MpvPlayer.createUnseen(userAgent(), this@Recorder).also { it.load(t.item.url) }
            } catch (e: Throwable) {
                stop("Aufnahme nicht möglich: ${e.message ?: "mpv startet nicht"}")
            }
        }
    }

    private fun write(mpv: MpvPlayer, from: String) {
        val t = take ?: return
        val file = files.newFile(t.title, t.item.title, t.since, t.parts.size + 1, ext)
        t.parts += file
        writer = mpv
        trouble = null
        openedAt = System.currentTimeMillis()
        grownAt = openedAt
        mpv.command("dump-cache", from, "no", file.absolutePath)
    }

    fun stop(note: String? = null) {
        val t = take ?: return
        writer?.command("dump-cache", "0", "no", "")
        writer = null
        take = null
        release()
        background = false
        trouble = null
        bytes = 0; grown = 0
        scope.launch {
            delay(1_200)                                     // mpv schreibt noch den Rest
            val size = files.tidy(t.parts)
            onNote?.invoke(note?.let { if (size > 0) "$it Bis dahin ist „${t.title}“ gespeichert." else it }
                ?: if (size > 0) "Aufgenommen: „${t.title}“ (${Recordings.size(size)})" else "Von „${t.title}“ wurde nichts aufgenommen – es kam nichts an.")
        }
    }

    /** Eigenes mpv beenden – nebenher, das dauert manchmal ein paar Sekunden. */
    private fun release() {
        retry?.cancel()
        retry = null
        val old = own ?: return
        own = null
        Thread({ Thread.sleep(500); old.destroy() }, "aufnahme-ende").apply { isDaemon = true }.start()
    }

    /** Alle 2 s; [playing] = im Player läuft das Bild gerade normal. */
    fun tick(playing: Boolean) {
        val t = take ?: return
        val ms = System.currentTimeMillis()
        bytes = t.parts.sumOf { it.length() }
        if (bytes != grown) { grown = bytes; grownAt = ms; failures = 0; trouble = null }
        val until = t.until
        val file = t.parts.lastOrNull()
        val m = writer
        when {
            until != null && now() >= until -> stop()
            files.folder.usableSpace.let { it in 1 until MIN_FREE } -> stop("Aufnahme beendet: Auf dem Laufwerk ist kein Platz mehr.")
            // Es läuft, aber in der Datei landet nichts: Der Ton passt nicht in .ts – dann eben .mkv
            m != null && file != null && file.length() == 0L && ms - openedAt > 8_000 && (background || playing) -> {
                if (ext == "ts") { ext = "mkv"; t.parts.removeLast(); file.delete(); write(m, "0") }
                else if (!background) stop("Dieser Sender lässt sich nicht aufnehmen.")
                else again("nichts angekommen")
            }
            ms - grownAt > STUCK_MS && background -> { grownAt = ms; again("nichts angekommen") }
            ms - grownAt > STUCK_MS -> trouble = "Es kommt gerade nichts an"       // um die Verbindung kümmert sich der Player
        }
    }

    private fun again(reason: String) {
        val t = take ?: return
        if (retry?.isActive == true) return
        val step = recovery?.next(reason) ?: return
        trouble = "Sender gestört – verbinde neu"
        if (++failures == 3) onBlocked?.invoke(t)
        retry = scope.launch {
            delay(step.delayMs)
            retry = null
            if (take === t && background) { grownAt = System.currentTimeMillis(); own?.load(step.url) }
        }
    }

    // ------------------------------------------------ Ereignisse des eigenen mpv
    override fun onFileLoaded() { own?.let { if (background) { write(it, "0"); recovery?.stable() } } }
    override fun onEndFile(reason: Int, error: Int) { if (background && reason != 2 && reason != 3 && reason != 5) { writer = null; again("unterbrochen") } }
    override fun onQuit() { if (background) stop("Aufnahme abgebrochen.") }

    private fun now() = System.currentTimeMillis() / 1000

    companion object {
        /** Sendungen hören selten pünktlich auf. */
        const val RESERVE = 5 * 60L
        private const val MIN_FREE = 500L * 1024 * 1024
        private const val STUCK_MS = 20_000L
    }
}
