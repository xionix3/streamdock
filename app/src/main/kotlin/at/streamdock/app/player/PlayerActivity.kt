package at.streamdock.app.player

import android.app.AlertDialog
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewParent
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.lifecycle.Lifecycle
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import at.streamdock.app.R
import at.streamdock.app.data.PlayItem
import at.streamdock.app.data.PlaybackQueue
import at.streamdock.app.reminders.Reminder
import at.streamdock.app.ui.isTvDevice
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Vollbild-Player. Live: ▲/▼ bzw. CH+/CH− schaltet um (Name sofort, Bild nach kurzer Pause – gedrückt halten geht
 * zügig durch die Liste), ◀ zeigt die Senderliste ([ChannelList]), ▶ springt zum letzten Sender und wieder zurück, OK
 * bzw. INFO zeigt Infos, zweimal OK die Steuerung (dann bewegt ▲/▼ den Fokus darin), lange OK / MENÜ / lange aufs Bild tippen:
 * laufenden Sender zu Favoriten. Zifferntasten: Sendernummer wie in der Liste, 0 = letzter Sender.
 * Am Handy: nach oben/unten wischen oder ⏮/⏭ schaltet um, Liste und letzten Sender gibt es als Knöpfe oben rechts.
 * Filme und Folgen gehen dort weiter, wo man aufgehört hat; nach einer Folge kommt von selbst die nächste.
 * Hängt ein Stream, lädt zu lange oder steht das Bild, verbindet [Playback] neu (danach andere Quellen desselben Senders).
 *
 * Handy/Tablet: Home bzw. Wischgeste → kleines Fenster (Bild im Bild); gesperrter Bildschirm bzw. andere App →
 * Ton läuft weiter (Benachrichtigung/Sperrbildschirm mit Pause und ⏮/⏭). Beides abschaltbar in den Einstellungen.
 * Der Player selbst lebt in [Playback], damit er das Fenster überdauert.
 */
@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {

    companion object {
        /** Nur zurück zum laufenden Sender (Benachrichtigung), nicht neu starten. */
        const val EXTRA_RESUME = "resume"
    }

    private lateinit var player: ExoPlayer
    private lateinit var playerView: PlayerView
    private lateinit var info: TextView
    private lateinit var root: FrameLayout
    private lateinit var pipButton: ImageButton
    private lateinit var listButton: ImageButton
    private lateinit var lastButton: TextView
    /** Offene Senderliste. */
    private var list: ChannelList? = null
    private val handler = Handler(Looper.getMainLooper())
    private val hideInfo = Runnable { info.visibility = View.GONE }
    private var pausedByStop = false
    private var isTv = false
    /** Steuerung per OK geöffnet: ▲/▼ bewegen dann den Fokus darin statt umzuschalten. */
    private var controllerByUser = false
    private var controllerOpen = false
    /** Taste, deren Drücken hier schon erledigt ist – ihr Loslassen blendete sonst noch die Steuerung ein. */
    private var taken = 0
    /** Mit Zurück verlassen, Live-TV läuft im kleinen Bild in der App weiter. */
    private var toMini = false
    /** Aus der App geöffnet und seither nicht verlassen: Dann liegt sie direkt unter dem Player. */
    private var overApp = false
    /** Offene Frage zu einer fälligen Erinnerung. */
    private var question: AlertDialog? = null
    /** Offene Auswahl bzw. Eingabe (Favoriten, neue Gruppe, Einschlaf-Timer). */
    private var dialog: AlertDialog? = null

    /** Im kleinen Fenster (Bild im Bild) ist dafür kein Platz: Android zeigte sie dort winzig und ohne Bedienung weiter an. */
    private fun closeDialogs() { dialog?.dismiss(); question?.dismiss() }

    private val listener = object : Player.Listener {
        override fun onVideoSizeChanged(videoSize: VideoSize) = updatePip()
        override fun onIsPlayingChanged(isPlaying: Boolean) = updatePip()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        overApp = Playback.opening
        Playback.opening = false
        Playback.hideMini()
        if (Playback.items.isEmpty()) {
            // Android hat die App im Hintergrund beendet, und man holt den Player aus „Letzte Apps“: Was lief, ist vergessen –
            // dann wenigstens die App zeigen statt kurz schwarz und zurück zum Startbildschirm
            startActivity(Intent(this, at.streamdock.app.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
            return
        }
        Playback.window = this
        isTv = isTvDevice(this)

        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        playerView = PlayerView(this).apply {
            useController = true
            controllerAutoShow = Playback.current()?.live != true     // Live: nicht von selbst einblenden
            controllerShowTimeoutMs = if (Playback.holdControls) 0 else if (isTv) 7000 else 4000       // mit Pfeiltasten dauert der Weg zum Knopf länger
            setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
            keepScreenOn = true
        }
        info = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 20f
            setBackgroundColor(0xCC0E1013.toInt())
            setPadding(36, 24, 36, 24)
            visibility = View.GONE
        }
        val d = resources.displayMetrics.density
        fun button(icon: Int, label: String, onClick: () -> Unit) = ImageButton(this).apply {
            setImageResource(icon)
            setBackgroundColor(0x660E1013)
            val pad = (12 * d).toInt()
            setPadding(pad, pad, pad, pad)
            contentDescription = label
            visibility = View.GONE
            setOnClickListener { onClick() }
        }
        pipButton = button(R.drawable.ic_pip, "Kleines Fenster") { enterPip() }
        listButton = button(R.drawable.ic_list, "Senderliste öffnen") { openList() }
        // Mit dem Namen daneben: Das Zeichen allein sagt nicht, wohin es geht
        lastButton = TextView(this).apply {
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_last, 0, 0, 0)
            compoundDrawablePadding = (8 * d).toInt()
            setTextColor(Color.WHITE)
            textSize = 15f
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = (240 * d).toInt()
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0x660E1013)
            val pad = (12 * d).toInt()
            setPadding(pad, pad, pad, pad)
            visibility = View.GONE
            setOnClickListener { playerView.hideController(); Playback.toLast() }
        }
        val top = LinearLayout(this).apply {
            val gap = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = (10 * d).toInt() }
            addView(lastButton, gap)
            addView(listButton, gap)
            addView(pipButton, gap)
        }
        root.addView(playerView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(
            info,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START)
                .apply { setMargins(48, 40, 48, 40) },
        )
        root.addView(
            top,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END)
                .apply { val m = (16 * d).toInt(); setMargins(m, m, m, m) },
        )
        setContentView(root)

        // Läuft schon (zurück aus der Benachrichtigung bzw. Fenster neu aufgebaut): nur anhängen, nicht neu starten
        val running = Playback.player?.currentMediaItem != null
        player = Playback.ensure(this)
        playerView.player = SkipPlayer(player, deferred = true)
        playerView.setOnLongClickListener { addToFavorites(); true }
        playerView.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v ->
            pipButton.visibility = if (v == View.VISIBLE && pipAllowed() && !inPip()) View.VISIBLE else View.GONE
            listButton.visibility = if (v == View.VISIBLE && !isTv && !inPip() && Playback.canZap()) View.VISIBLE else View.GONE
            val last = if (v == View.VISIBLE && !isTv && !inPip()) Playback.last() else null
            lastButton.visibility = if (last != null) View.VISIBLE else View.GONE
            if (last != null) { lastButton.text = last.name; lastButton.contentDescription = "Letzter Sender: ${last.item.title}" }
            if (v != View.VISIBLE) controllerByUser = false else { showSleep(); showReplay() }
            // Geht sie auf, während sie gerade erst verschwindet, stünde der Fokus sonst auf irgendeinem Knopf unten: OK hieße dann
            // „Einschlaf-Timer“ statt Pause
            val open = playerView.isControllerFullyVisible
            if (open && !controllerOpen) playerView.findViewById<View>(androidx.media3.ui.R.id.exo_play_pause)?.requestFocus()
            controllerOpen = open
        })
        sleepButton = addButton(R.drawable.ic_sleep) { chooseSleep() }
        replayButton = addButton(R.drawable.ic_replay) { playerView.hideController(); if (Playback.canGoLive()) Playback.goLive() else Playback.fromStart() }
        showSleep()
        showReplay()
        player.addListener(listener)
        attachCallbacks()
        liveMode()
        val resume = running && (savedInstanceState != null || intent.getBooleanExtra(EXTRA_RESUME, false))
        if (resume) showInfo(current().title) else Playback.playCurrent()
        updatePip()
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (closeList()) return
                // Live-TV: klein mit Ton weiter, während man in der App einen anderen Sender sucht (nicht, wenn er gestört ist)
                toMini = current().live && player.playWhenReady && Playback.healthy() && !inPip() && PlayerPrefs.mini(this@PlayerActivity)
                if (toMini) {
                    Playback.showMini()
                    // Über Benachrichtigung, letzte Apps oder kleines Fenster hergekommen: Unter dem Player liegt nicht die App,
                    // sondern z. B. der Startbildschirm – der Ton liefe ohne Bild weiter. Dann die App selbst nach vorne holen.
                    if (!overApp) runCatching {
                        startActivity(
                            Intent(this@PlayerActivity, at.streamdock.app.MainActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                        )
                    }
                }
                finish()
            }
        })
    }

    private fun attachCallbacks() {
        Playback.onMessage = { text, ms -> showInfo(text, ms) }
        Playback.onChannelChanged = { liveMode(); showReplay(); showInfo(current().title); updatePip() }
        Playback.onEpg = { item, lines ->
            val hint = if (isTv) (if (Playback.canZap()) "◀ Senderliste  ·  " else "") + Playback.last()?.let { "▶ zurück zu ${it.name}  ·  " }.orEmpty() + "lange OK: zu Favoriten"
            else (if (Playback.canZap()) "Wischen: anderer Sender  ·  " else "") + "lange tippen: zu Favoriten"
            if (item === Playback.current() && list == null) showInfo(item.title + "\n" + lines.joinToString("\n") + "\n" + hint, 6000)
        }
        Playback.onReminder = ::remind
        Playback.onFinished = { finish() }
    }

    // ------------------------------------------------ Senderliste
    private fun openList() {
        if (list != null || inPip()) return
        if (!Playback.canZap()) { showInfo(current().title + "\nNur ein Sender in dieser Liste"); return }
        playerView.hideController()
        info.visibility = View.GONE
        list = ChannelList(this, root, isTv, onPick = { i -> closeList(); Playback.zapTo(i) }, onIdle = { closeList() })
    }

    private fun closeList(): Boolean {
        val l = list ?: return false
        list = null
        l.remove()
        playerView.requestFocus()
        return true
    }

    // ------------------------------------------------ Zifferntasten der Fernbedienung: Sendernummer, gezählt wie in der Senderliste
    private val number = ChannelNumber()
    private val goNumber = Runnable { goToNumber() }

    private fun digitOf(keyCode: Int): Int? = when (keyCode) {
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> keyCode - KeyEvent.KEYCODE_0
        in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> keyCode - KeyEvent.KEYCODE_NUMPAD_0
        else -> null
    }

    private fun digit(d: Int) {
        closeList()
        playerView.hideController()
        if (d == 0 && number.typed.isEmpty()) {
            if (!Playback.toLast()) showInfo(current().title + "\nNoch kein letzter Sender")
            return
        }
        val items = Playback.items
        val full = number.add(d, items.size)
        banner("${number.typed}  ${number.index(items.size)?.let { items[it].title } ?: "–"}")
        handler.removeCallbacks(goNumber)
        if (full) goToNumber() else handler.postDelayed(goNumber, ChannelNumber.WAIT_MS)
    }

    private fun goToNumber() {
        val typed = number.typed
        val size = Playback.items.size
        val i = number.index(size)
        dropNumber()
        if (i == null) { banner("$typed gibt es nicht – die Liste hat $size Sender"); return }
        val same = i == Playback.index
        Playback.zapTo(i)
        if (same) { showInfo(current().title); Playback.loadEpg() }
    }

    private fun dropNumber() { handler.removeCallbacks(goNumber); number.clear() }

    // ------------------------------------------------ Einschlaf-Timer
    private var sleepButton: ImageButton? = null

    /** Knopf in der Leiste unten, neben dem Zahnrad – dort kommt man am Fernseher auch mit den Pfeiltasten hin. */
    private fun addButton(icon: Int, onClick: () -> Unit): ImageButton? {
        val cog = playerView.findViewById<ImageButton>(androidx.media3.ui.R.id.exo_settings) ?: return null
        val bar = cog.parent as? ViewGroup ?: return null
        val size = cog.layoutParams as? ViewGroup.MarginLayoutParams ?: return null
        return ImageButton(this).apply {
            setImageResource(icon)
            scaleType = cog.scaleType
            background = cog.background?.constantState?.newDrawable(resources)
            setPadding(cog.paddingLeft, cog.paddingTop, cog.paddingRight, cog.paddingBottom)
            setOnClickListener { onClick() }
            bar.addView(this, 0, LinearLayout.LayoutParams(size))
        }
    }

    private fun showSleep() {
        val left = Playback.sleep.left()
        sleepButton?.setColorFilter(if (left != null) 0xFF4FC3F7.toInt() else Color.WHITE)
        sleepButton?.contentDescription = "Einschlaf-Timer" + if (left != null) ", noch $left Minuten" else ""
    }

    // ------------------------------------------------ Laufende Sendung von Anfang an, danach zurück zum laufenden Bild
    private var replayButton: ImageButton? = null

    private fun showReplay() {
        val live = Playback.canGoLive()
        replayButton?.visibility = if (live || PlaybackQueue.actions?.canReplay(current()) == true) View.VISIBLE else View.GONE
        replayButton?.setImageResource(if (live) R.drawable.ic_live else R.drawable.ic_replay)
        replayButton?.contentDescription = if (live) "Zum Live-Bild" else "Sendung von Anfang an"
    }

    private fun chooseSleep() {
        val left = Playback.sleep.left()
        // „Ausschalten“ zuerst: Am Handy quer passt die Liste nicht ganz ins Bild, ganz unten sähe man es nicht
        val choices = (if (left != null) listOf(0) else emptyList()) + SleepTimer.CHOICES
        dialog = AlertDialog.Builder(this)
            .setTitle(if (left != null) "Einschlaf-Timer: noch $left Min." else "Einschlaf-Timer: Wiedergabe endet nach")
            .setItems(choices.map { if (it > 0) SleepTimer.label(it) else "Ausschalten" }.toTypedArray()) { _, i ->
                val minutes = choices[i]
                if (minutes > 0) Playback.sleep.start(minutes) else Playback.sleep.off()
                showInfo("${current().title}\nEinschlaf-Timer" + if (minutes > 0) ": Schluss in ${SleepTimer.label(minutes)}" else " aus")
                showSleep()
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    // ------------------------------------------------ Handy: nach oben/unten wischen schaltet um (wie am iPhone)
    private var touchAt = 0f to 0f
    private var swiping = false
    private var fingers = 1

    /**
     * Losgelassen: +1 = nach oben gewischt (nächster Sender), -1 = nach unten, 0 = kein Wischen. Es zählen Weg und Dauer, nicht
     * das Tempo am Schluss – wer den Finger vor dem Loslassen abbremst, hat trotzdem gewischt.
     */
    private fun swiped(ev: MotionEvent): Int {
        val d = resources.displayMetrics.density
        val (x, y) = touchAt
        val dy = ev.y - y
        return when {
            fingers > 1 || ev.eventTime - ev.downTime > 1_200 -> 0
            // Vom Rand aus gehört die Geste Android (Benachrichtigungen, Startbildschirm)
            y < 40 * d || y > root.height - 40 * d -> 0
            abs(dy) < 70 * d || abs(dy) < 1.7f * abs(ev.x - x) -> 0
            else -> if (dy < 0) +1 else -1
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!::player.isInitialized || list != null || !Playback.canZap() || inPip()) return super.dispatchTouchEvent(ev)
        fingers = maxOf(fingers, ev.pointerCount)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { touchAt = ev.x to ev.y; swiping = false; fingers = 1 }
            MotionEvent.ACTION_MOVE -> if (!swiping && hypot(ev.x - touchAt.first, ev.y - touchAt.second) > 24 * resources.displayMetrics.density) {
                // Wischen ist kein Tippen: sonst ginge zusätzlich die Steuerung auf bzw. nach kurzem Halten die Favoriten-Auswahl
                swiping = true
                val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                super.dispatchTouchEvent(cancel)
                cancel.recycle()
            }
            MotionEvent.ACTION_UP -> if (swiping) swiped(ev).let { if (it != 0) { playerView.hideController(); Playback.zapDeferred(it) } }
        }
        return if (swiping) true else super.dispatchTouchEvent(ev)
    }

    /**
     * Fällige Erinnerung, während das Vollbild vorne ist. Die Rückfrage der App läge dahinter, und Benachrichtigungen
     * blendet ein Fernseher nicht ein – deshalb hier. Nach einer Minute verschwindet die Frage von selbst.
     */
    private fun remind(r: Reminder, answer: (Boolean) -> Unit): Boolean {
        if (inPip() || isFinishing || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return false
        fun running() = current().let { it.live && it.streamId == r.streamId && (r.source == null || it.sourceId == r.source) }
        if (running()) { answer(false); return true }
        // Umschalten und kurz sagen, warum (bzw. dass es den Sender nicht mehr gibt)
        val go = {
            answer(true)
            handler.postDelayed({
                showInfo(if (running()) "${current().title}\n${r.title}" else "${r.channel} ist derzeit nicht in der Senderliste", 8000)
            }, 1500)
            Unit
        }
        question?.dismiss()
        if (r.switch) { go(); return true }
        val d = AlertDialog.Builder(this)
            .setTitle(r.headline())
            .setMessage(r.label)
            .setPositiveButton("Jetzt ansehen") { _, _ -> go() }
            .setNegativeButton("Hier bleiben") { _, _ -> answer(false) }
            .setOnCancelListener { answer(false) }
            .show()
        // Android 14 gibt sonst der ganzen Knopfleiste den Fokus – der erste Druck auf OK ginge ins Leere
        d.getButton(AlertDialog.BUTTON_POSITIVE)?.let { b ->
            var bar: ViewParent? = b.parent
            while (bar != null) { (bar as? ScrollView)?.isFocusable = false; bar = bar.parent }
            b.requestFocus()
        }
        question = d
        handler.postDelayed({ d.dismiss() }, 60_000)
        return true
    }

    /** Neuer Sender aus der App (z. B. Umschalt-Erinnerung), während der Player schon läuft. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        overApp = Playback.opening
        Playback.opening = false
        Playback.hideMini()
        toMini = false
        if (intent.getBooleanExtra(EXTRA_RESUME, false) && Playback.player?.currentMediaItem != null) return
        if (PlaybackQueue.items.isEmpty()) return
        closeList()                       // gehört noch zum alten Sender
        Playback.playCurrent()
    }

    /** Laufenden Sender zu einer Favoriten-Gruppe (oder einer neuen) hinzufügen. */
    private fun addToFavorites() {
        val item = current()
        val actions = PlaybackQueue.actions
        if (!item.live || actions == null) { showInfo("${item.title}\nZu Favoriten geht nur bei Live-Sendern"); return }
        val groups = actions.favoriteGroups()
        val labels = (groups + "+ Neue Gruppe …").toTypedArray()
        dialog = AlertDialog.Builder(this)
            .setTitle("„${item.title}“ zu Favoriten")
            .setItems(labels) { _, which ->
                if (which < groups.size) showInfo(actions.addToFavorites(item, groups[which]))
                else {
                    val input = EditText(this).apply {
                        hint = "Name der Gruppe"
                        setSingleLine(true)
                        // Handy quer: sonst deckt die Tastatur alles mit einem weißen Eingabefeld samt Knopf „Weiter“ zu
                        imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                    }
                    val add = {
                        val name = input.text.toString().trim()
                        if (name.isNotEmpty()) showInfo(actions.addToFavorites(item, name))
                    }
                    val edge = (20 * resources.displayMetrics.density).toInt()
                    val box = FrameLayout(this).apply { setPadding(edge, 0, edge, 0); addView(input) }
                    val d = AlertDialog.Builder(this).setTitle("Neue Gruppe").setView(box)
                        .setPositiveButton("Hinzufügen") { _, _ -> add() }
                        .setNegativeButton("Abbrechen", null)
                        .show()
                    dialog = d
                    // „Fertig“ bzw. Enter auf der Tastatur legt die Gruppe gleich an
                    input.setOnEditorActionListener { _, action, event ->
                        (action == EditorInfo.IME_ACTION_DONE || event?.action == KeyEvent.ACTION_DOWN).also { if (it) { add(); d.dismiss() } }
                    }
                }
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    private fun current(): PlayItem = Playback.current() ?: PlayItem("", "", live = false)

    /** Live: Steuerung nicht von selbst einblenden (sonst fängt sie nach Fehlern/beim Start ▲/▼ ab). */
    private fun liveMode() {
        val live = current().live
        playerView.controllerAutoShow = !live
        if (live && !controllerByUser) playerView.hideController()
        // Live gibt es nichts zu spulen: nur Pause und ⏮/⏭ zum Umschalten zeigen, keine Zeit und keinen Balken
        playerView.setShowRewindButton(!live)
        playerView.setShowFastForwardButton(!live)
        playerView.setShowPreviousButton(!live || Playback.canZap())
        playerView.setShowNextButton(Playback.items.size > 1)
        playerView.findViewById<View>(androidx.media3.ui.R.id.exo_time)?.visibility = if (live) View.INVISIBLE else View.VISIBLE
        playerView.findViewById<View>(androidx.media3.ui.R.id.exo_progress)?.apply { alpha = if (live) 0f else 1f; isFocusable = !live }
    }

    private fun showInfo(text: String, ms: Long = 4000) =
        banner((if (current().live) "${Playback.index + 1}  $text" else text) + Playback.limit?.let { "\n$it" }.orEmpty(), ms)

    private fun banner(text: String, ms: Long = 4000) {
        if (inPip()) return
        info.text = text
        info.visibility = View.VISIBLE
        handler.removeCallbacks(hideInfo)
        handler.postDelayed(hideInfo, ms)
    }

    // ------------------------------------------------ Kleines Fenster (Bild im Bild)
    private fun pipAllowed(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !isTv && PlayerPrefs.pip(this) &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun inPip(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode

    @RequiresApi(Build.VERSION_CODES.O)
    private fun pipParams(): PictureInPictureParams {
        val v = player.videoSize
        val ratio = if (v.width > 0 && v.height > 0) {
            val r = v.width * v.pixelWidthHeightRatio / v.height
            Rational((r.coerceIn(1 / 2.39f, 2.39f) * 1000).toInt(), 1000)
        } else Rational(16, 9)
        val b = PictureInPictureParams.Builder().setAspectRatio(ratio)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Wischgeste nach Hause geht direkt ins kleine Fenster, solange etwas läuft
            b.setAutoEnterEnabled(pipAllowed() && player.isPlaying).setSeamlessResizeEnabled(true)
        }
        return b.build()
    }

    private fun updatePip() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !::player.isInitialized || isTv) return
        runCatching { setPictureInPictureParams(pipParams()) }
    }

    private fun enterPip() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !pipAllowed()) return
        playerView.hideController()
        runCatching { enterPictureInPictureMode(pipParams()) }
    }

    /** Home-Taste (Android 8–11; ab 12 erledigt das setAutoEnterEnabled). */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && ::player.isInitialized && player.isPlaying) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            overApp = false
            closeList()
            closeDialogs()
            listButton.visibility = View.GONE
            lastButton.visibility = View.GONE
            playerView.useController = false
            info.visibility = View.GONE
            pipButton.visibility = View.GONE
        } else {
            playerView.useController = true
            // Kleines Fenster weggewischt bzw. geschlossen: Wiedergabe beenden
            if (lifecycle.currentState == Lifecycle.State.CREATED) finish()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_UP && event.keyCode == taken) { taken = 0; return true }
        val done = handleKey(event)
        // Das erste Drücken zählt: Hat es ein Knopf im Bild bekommen, bekommt er auch das Loslassen (sonst täte er bei etwas längerem OK nichts)
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) taken = if (done) event.keyCode else 0
        return done || super.dispatchKeyEvent(event)
    }

    /** true = erledigt, sonst geht die Taste an die Steuerung im Bild bzw. an Android. */
    private fun handleKey(event: KeyEvent): Boolean {
        val figure = digitOf(event.keyCode)
        if (figure != null && ::player.isInitialized && Playback.canZap()) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) digit(figure)
            return true
        }
        list?.let { return it.key(event) { closeList() } }
        if (number.typed.isNotEmpty() && event.action == KeyEvent.ACTION_DOWN) when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { goToNumber(); return true }                     // OK: gleich hin
            KeyEvent.KEYCODE_BACK -> { dropNumber(); showInfo(current().title); return true }
            else -> dropNumber()
        }
        if (event.keyCode == KeyEvent.KEYCODE_INFO && Playback.items.isNotEmpty()) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) { showInfo(current().title); Playback.loadEpg() }
            return true
        }
        if (Playback.items.isNotEmpty() && current().live) {
            val center = event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER
            if (event.action == KeyEvent.ACTION_DOWN && (event.keyCode == KeyEvent.KEYCODE_MENU || event.keyCode == KeyEvent.KEYCODE_BOOKMARK ||
                    (center && event.repeatCount == 3))) {
                addToFavorites()
                return true
            }
            if (center && event.repeatCount > 0) return true          // lange OK: nicht zusätzlich Infos zeigen
        }
        if (event.action == KeyEvent.ACTION_DOWN && Playback.items.isNotEmpty() && current().live) {
            val inController = controllerByUser && playerView.isControllerFullyVisible
            val delta = when (event.keyCode) {
                KeyEvent.KEYCODE_CHANNEL_UP -> +1
                KeyEvent.KEYCODE_CHANNEL_DOWN -> -1
                KeyEvent.KEYCODE_DPAD_UP -> if (inController) 0 else -1
                KeyEvent.KEYCODE_DPAD_DOWN -> if (inController) 0 else +1
                else -> 0
            }
            if (delta != 0) {
                if (playerView.isControllerFullyVisible) playerView.hideController()
                if (!Playback.zapDeferred(delta)) showInfo(current().title + "\nNur ein Sender in dieser Liste")
                return true
            }
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && !inController && Playback.canZap()) { openList(); return true }
            if (event.keyCode == KeyEvent.KEYCODE_LAST_CHANNEL || (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && !inController)) {
                if (event.repeatCount > 0) return true
                if (playerView.isControllerFullyVisible) playerView.hideController()
                if (!Playback.toLast()) showInfo(current().title + "\nNoch kein letzter Sender")
                return true
            }
            if (!playerView.isControllerFullyVisible && (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER)) {
                if (info.visibility == View.VISIBLE) { controllerByUser = true; playerView.showController() }
                else { showInfo(current().title); Playback.loadEpg() }
                return true
            }
        }
        return false
    }

    override fun onStart() {
        super.onStart()
        if (!::player.isInitialized) return
        attachCallbacks()
        // Bringt ein neuer Sender das Fenster nach vorne (onNewIntent), startet der – nicht noch einmal der alte
        if (pausedByStop && !Playback.opening) Playback.comeBack()
        else if (!Playback.opening && player.playbackState == Player.STATE_IDLE && !player.playWhenReady && player.playerError == null && player.currentMediaItem != null) {
            // Vorher selbst angehalten: das Bild des Films wieder zeigen – bei Live-TV gibt es keins mehr, dann die Steuerung mit ▶
            if (current().live) { controllerByUser = true; playerView.showController() } else Playback.still()
        }
        pausedByStop = false
        // Hintergrund-Dienst (Benachrichtigung/Sperrbildschirm) starten, solange das Fenster vorne ist – das erlaubt Android
        if (PlayerPrefs.backgroundAllowed(this)) runCatching { startService(Intent(this, PlaybackService::class.java).putExtra(PlaybackService.EXTRA_FROM_WINDOW, true)) }
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) overApp = false
        if (!::player.isInitialized || isChangingConfigurations || toMini || Playback.window !== this) return
        // Gesperrter Bildschirm bzw. andere App: mit „Ton bei gesperrtem Bildschirm“ weiterspielen, sonst anhalten
        if (!PlayerPrefs.backgroundAllowed(this)) {
            pausedByStop = player.playWhenReady
            Playback.leave()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        closeDialogs()
        if (::player.isInitialized) {
            player.removeListener(listener)
            playerView.player = null
            // Schon ein neues Player-Fenster offen (schnell den nächsten Sender gewählt): Das bedient den Player jetzt
            if (Playback.window === this) {
                Playback.window = null
                Playback.onMessage = null
                Playback.onChannelChanged = null
                Playback.onEpg = null
                Playback.onReminder = null
                Playback.onFinished = null
                // Fenster wirklich zu (Zurück, kleines Fenster weggewischt) bzw. ohne Hintergrund-Wiedergabe: Schluss.
                // Hat Android nur das Fenster im Hintergrund abgebaut, läuft der Ton über den Dienst weiter.
                // Mit Zurück ins kleine Bild: läuft in der App weiter (die beendet es selbst, wenn man sie verlässt).
                // Wird es nur neu aufgebaut (andere Schriftgröße, Bildschirmauflösung …), läuft das Bild gleich weiter.
                if (!toMini && !isChangingConfigurations && (isFinishing || !PlayerPrefs.backgroundAllowed(this))) Playback.stop(this)
            }
        }
        super.onDestroy()
    }
}
