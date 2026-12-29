package at.streamdock.app.player

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import at.streamdock.app.data.PlayItem
import at.streamdock.app.data.PlaybackQueue

/**
 * Senderliste über dem laufenden Bild (Fernseher: ◀, Handy: Knopf oben rechts) mit der laufenden Sendung.
 * ▲/▼ gehen rundherum, CH± seitenweise, OK schaltet um, ◀/▶/Zurück schließt. Ohne Taste verschwindet sie von selbst.
 */
class ChannelList(
    private val activity: Activity, private val root: FrameLayout, tv: Boolean,
    private val onPick: (Int) -> Unit, private val onIdle: () -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val density = activity.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()
    private val idle = Runnable { onIdle() }
    /** Schaltet eine Erinnerung um, spielt der Player danach eine andere Liste – diese hier geht dann zu, statt unter der Anzeige zu wechseln. */
    private val items = Playback.items
    private val rows = object : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(i: Int): PlayItem = items[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, old: View?, parent: ViewGroup): View = (old ?: row()).also { fill(it, i) }
    }
    // Sendungen kommen nach und nach (die sichtbaren Sender werden beim Anzeigen abgefragt). Die Zeilen direkt ergänzen:
    // Meldet man der Liste stattdessen neue Daten, geht ein Tippen genau in diesem Augenblick verloren.
    private val refresh = object : Runnable {
        override fun run() {
            if (items !== Playback.items) { onIdle(); return }
            for (k in 0 until view.childCount) fill(view.getChildAt(k), view.firstVisiblePosition + k)
            handler.postDelayed(this, 1_500)
        }
    }

    private val view = ListView(activity).apply {
        setBackgroundColor(0xE60E1116.toInt())
        divider = null
        isVerticalScrollBarEnabled = false
        selector = ColorDrawable(0xFF1565C0.toInt())
        cacheColorHint = Color.TRANSPARENT
        clipToPadding = false
        setPadding(0, dp(if (tv) 24 else 12), 0, dp(if (tv) 24 else 12))
        contentDescription = "Senderliste"
        adapter = rows
        setOnItemClickListener { _, _, i, _ -> if (items === Playback.items) onPick(i) else onIdle() }
        setOnScrollListener(object : android.widget.AbsListView.OnScrollListener {
            override fun onScrollStateChanged(v: android.widget.AbsListView?, state: Int) = alive()
            override fun onScroll(v: android.widget.AbsListView?, first: Int, visible: Int, total: Int) {}
        })
    }

    init {
        root.addView(view, FrameLayout.LayoutParams(dp(if (tv) 440 else 340), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START))
        view.setSelectionFromTop(Playback.index, dp(if (tv) 200 else 120))
        view.requestFocus()
        handler.postDelayed(refresh, 1_500)
        alive()
    }

    private fun alive() { handler.removeCallbacks(idle); handler.postDelayed(idle, 25_000) }

    fun remove() {
        handler.removeCallbacksAndMessages(null)
        root.removeView(view)
    }

    /** Taste der Fernbedienung; true = erledigt. */
    fun key(e: KeyEvent, close: () -> Unit): Boolean {
        val n = rows.count
        if (e.keyCode == KeyEvent.KEYCODE_BACK || n == 0) return false
        val down = e.action == KeyEvent.ACTION_DOWN
        if (down) alive()
        val at = view.selectedItemPosition.coerceAtLeast(0)
        val page = (view.childCount - 2).coerceAtLeast(1)
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MENU -> if (down) close()
            // Ganz oben ▲ → ganz unten und umgekehrt, wie in den Listen der App
            KeyEvent.KEYCODE_DPAD_UP -> if (at > 0) return false else if (down) view.setSelection(n - 1)
            KeyEvent.KEYCODE_DPAD_DOWN -> if (at < n - 1) return false else if (down) view.setSelection(0)
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_DOWN -> if (down) view.setSelection((at + page).coerceAtMost(n - 1))
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_UP -> if (down) view.setSelection((at - page).coerceAtLeast(0))
            else -> return false
        }
        return true
    }

    // ------------------------------------------------ Zeilen
    private class Holder(val number: TextView, val title: TextView, val sub: TextView)

    private fun text(size: Float, color: Int) = TextView(activity).apply {
        textSize = size
        setTextColor(color)
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun row(): View {
        val h = Holder(text(14f, MUTED), text(17f, Color.WHITE), text(13f, MUTED))
        // Zu langer Name der markierten Zeile läuft durch (bei Event-Sendern steht das Spiel erst hinten)
        h.title.ellipsize = TextUtils.TruncateAt.MARQUEE
        h.title.marqueeRepeatLimit = 5
        val lines = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(h.title)
            addView(h.sub)
        }
        return LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(54)
            setPadding(dp(8), dp(5), dp(16), dp(5))
            h.number.gravity = Gravity.END
            addView(h.number, LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(14) })
            addView(lines, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            tag = h
        }
    }

    private fun fill(v: View, i: Int) {
        val h = v.tag as Holder
        val item = items.getOrNull(i) ?: return
        val on = i == Playback.index
        h.number.text = "${i + 1}"
        if (h.title.text.toString() != item.title) h.title.text = item.title        // neu gesetzt, finge er wieder von vorn an
        h.title.setTextColor(if (on) CURRENT else NORMAL)
        h.title.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        val now = PlaybackQueue.actions?.nowOn(item)
        h.sub.text = now.orEmpty()
        h.sub.visibility = if (now.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    private companion object {
        val MUTED = 0xFFB4BCC6.toInt()
        val NORMAL: ColorStateList = ColorStateList.valueOf(Color.WHITE)
        /** Laufender Sender hellblau – auf der blauen Auswahl weiß, sonst wäre er dort schlecht zu lesen. */
        val CURRENT = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf()), intArrayOf(Color.WHITE, 0xFF4FC3F7.toInt()))
    }
}
