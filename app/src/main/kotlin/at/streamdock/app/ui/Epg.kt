@file:OptIn(ExperimentalTvMaterial3Api::class)

package at.streamdock.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Star
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import at.streamdock.app.StreamDockApp
import at.streamdock.app.data.XtreamClient
import at.streamdock.app.player.Playback
import at.streamdock.app.reminders.Reminder
import at.streamdock.app.reminders.Reminders
import at.streamdock.core.IndexedChannel
import at.streamdock.core.MediaKind
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val HM = SimpleDateFormat("HH:mm", Locale.GERMANY)
fun hm(epochSeconds: Long): String = HM.format(Date(epochSeconds * 1000))

/** Live-Sender-Zeile mit "Jetzt / Danach" und Fortschrittsbalken. */
@Composable
fun RowScope.LiveRowContent(vm: AppViewModel, c: IndexedChannel, title: String, fallback: String?, favorite: Boolean, trailing: @Composable () -> Unit = {}) {
    val epgMap by vm.epg.collectAsStateWithLifecycle()
    val nowS by vm.clock.collectAsStateWithLifecycle()
    LaunchedEffect(c.channel.uid, nowS) { vm.requestEpg(c) }          // Sendung zu Ende: die nächsten holen
    val list = epgMap[c.channel.uid].orEmpty()
    val now = list.firstOrNull { it.start <= nowS && (it.end == 0L || it.end > nowS) }
    val next = list.firstOrNull { it.start > nowS }
    Logo(c.channel.logo, title)
    Column(Modifier.weight(1f)) {
        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = runningTitle())
        Spacer(Modifier.height(2.dp))
        val line = when {
            now != null -> "Jetzt: ${now.title}" + (next?.let { "  ·  ${hm(it.start)} ${it.title}" } ?: "")
            next != null -> "${hm(next.start)} ${next.title}"
            else -> fallback
        }
        if (!line.isNullOrBlank()) Text(line, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, color = LocalMuted())
        if (now != null && now.end > now.start) {
            val f = ((nowS - now.start).toFloat() / (now.end - now.start)).coerceIn(0f, 1f)
            Spacer(Modifier.height(5.dp))
            Box(Modifier.fillMaxWidth(0.6f).height(3.dp).clip(RoundedCornerShape(2.dp)).background(LocalMuted().copy(alpha = 0.25f))) {
                Box(Modifier.fillMaxWidth(f).fillMaxHeight().background(accentOrContent()))
            }
        }
    }
    if (vm.hasArchive(c)) SdIcon(Icons.Rounded.History, Modifier.padding(end = if (favorite) 6.dp else 0.dp), size = 18.dp, tint = LocalMuted(), label = "Vergangene Sendungen abrufbar")
    if (favorite) SdIcon(Icons.Rounded.Star, size = 18.dp, tint = Palette.Warn, label = "Favorit")
    trailing()
}

/**
 * Sendung vormerken (true = umschalten). Ab Android 13 fragt das Handy vorher nach der Erlaubnis für Benachrichtigungen –
 * ohne sie käme bei geschlossener App kein Hinweis an.
 */
@Composable
fun rememberReminderSetter(vm: AppViewModel, c: IndexedChannel, label: String, done: () -> Unit = {}): (XtreamClient.EpgEntry, Boolean) -> Unit {
    val ctx = LocalContext.current
    var pending by remember { mutableStateOf<Pair<XtreamClient.EpgEntry, Boolean>?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        pending?.let { (e, switch) -> vm.addReminder(c, e, label, switch); pending = null; done() }
    }
    return { e, switch ->
        val needsPermission = Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (needsPermission) { pending = e to switch; ask.launch(Manifest.permission.POST_NOTIFICATIONS) }
        else { vm.addReminder(c, e, label, switch); done() }
    }
}

/** Programm eines Senders mit Erinnerungen. */
@Composable
fun ProgrammeDialog(s: UiState, vm: AppViewModel, c: IndexedChannel, label: String, onDismiss: () -> Unit) {
    var list by remember { mutableStateOf<List<XtreamClient.EpgEntry>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var choose by remember { mutableStateOf<XtreamClient.EpgEntry?>(null) }
    var past by remember { mutableStateOf(false) }
    if (past) { ArchiveDialog(vm, c, label, onDismiss); return }
    val remind = rememberReminderSetter(vm, c, label)
    val ctx = LocalContext.current
    // Ein Fernseher blendet keine Benachrichtigungen ein und lässt Apps nicht von selbst nach vorne: geht nur in der offenen App
    val open = remember { if (isTvDevice(ctx)) ", wenn StreamDock offen ist" else "" }
    choose?.let { e ->
        if (e.start * 1000 <= System.currentTimeMillis()) ActionDialog(e.title, listOf(
            "Jetzt ansehen" to { onDismiss(); vm.play(listOf(c), 0) },
            "Von Anfang an" to { onDismiss(); vm.playPast(c, e) },
        )) { choose = null }
        else ActionDialog("${e.title} · ${hm(e.start)}", listOf(
            "Erinnern – Hinweis 1 Minute vorher$open" to { remind(e, false) },
            "Umschalten – 1 Minute vorher automatisch auf den Sender$open" to { remind(e, true) },
        )) { choose = null }
    }
    LaunchedEffect(c.channel.uid) {
        try { list = vm.programme(c) } catch (e: Exception) { error = e.message ?: "Programm nicht verfügbar" }
    }
    DialogFrame(label, onDismiss) {
        val l = list
        val nowS = System.currentTimeMillis() / 1000
        when {
            c.channel.kind != MediaKind.LIVE -> Hint("Kein Programm für diesen Eintrag.")
            error != null -> Hint(error ?: "", color = Palette.Error)
            l == null -> Hint("Programm wird geladen …")
            l.isEmpty() -> Hint("Der Anbieter liefert für diesen Sender kein Programm.")
            else -> LazyColumn(Modifier.heightIn(max = 480.dp)) {
                if (vm.hasArchive(c)) item(key = "archiv") {
                    FocusItem(onClick = { past = true }) {
                        SdIcon(Icons.Rounded.History, tint = accentOrContent())
                        Spacer(Modifier.width(12.dp))
                        Text("Vergangene Sendungen …", fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    }
                }
                items(l, key = { "${it.start}-${it.title}" }) { e ->
                    val running = e.start <= nowS && (e.end == 0L || e.end > nowS)
                    val again = running && vm.canReplay(c, e)
                    val reminder = s.reminders.firstOrNull { it.id == "${c.channel.uid}@${e.start}" }
                    FocusItem(onClick = {
                        if (again) choose = e
                        else if (running) { onDismiss(); vm.play(listOf(c), 0) }
                        else if (reminder != null) vm.removeReminder(reminder.id)
                        else choose = e
                    }) {
                        Text(hm(e.start), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(56.dp))
                        TwoLines(e.title, when {
                            again -> "läuft gerade – tippen zum Ansehen, auch von Anfang an"
                            running -> "läuft gerade – tippen zum Ansehen"
                            reminder?.switch == true -> "Umschalten aktiv – tippen zum Entfernen"
                            reminder != null -> "Erinnerung aktiv – tippen zum Entfernen"
                            else -> "tippen für Erinnerung oder Umschalten"
                        })
                        SdIcon(
                            when { running -> Icons.Rounded.PlayArrow; reminder?.switch == true -> Icons.Rounded.LiveTv
                                reminder != null -> Icons.Rounded.NotificationsActive; else -> Icons.Rounded.NotificationsNone },
                            tint = if (reminder != null) Palette.Warn else LocalMuted(),
                        )
                    }
                }
            }
        }
    }
}

/** Liste aller Erinnerungen. */
@Composable
fun RemindersDialog(s: UiState, vm: AppViewModel, onDismiss: () -> Unit) {
    DialogFrame("Erinnerungen", onDismiss) {
        if (s.reminders.isEmpty()) Hint("Keine Erinnerungen. Bei einem Sender lange drücken → „Programm & Erinnerungen“.")
        else LazyColumn(Modifier.heightIn(max = 460.dp)) {
            items(s.reminders, key = { it.id }) { r ->
                FocusItem(onClick = { vm.removeReminder(r.id) }) {
                    SdIcon(if (r.switch) Icons.Rounded.LiveTv else Icons.Rounded.Notifications, tint = Palette.Warn)
                    Spacer(Modifier.width(12.dp))
                    TwoLines(r.title, Reminders.format(r) + " · tippen zum Löschen")
                }
            }
        }
    }
}

/**
 * Ist die App offen (wichtig am TV), erscheint die Erinnerung direkt als Dialog – läuft gerade ein Sender im Vollbild, dort.
 * Umschalten geht ohne Nachfrage. Ist die App nicht vorne, meldet sich stattdessen [Reminders.notify].
 */
@Composable
fun DueReminderWatcher(s: UiState, vm: AppViewModel) {
    val ctx = LocalContext.current
    var due by remember { mutableStateOf<Reminder?>(null) }
    val shown = remember { HashSet<String>() }
    DisposableEffect(Unit) { Reminders.watchers++; onDispose { Reminders.watchers-- } }
    LaunchedEffect(s.reminders) {
        while (true) {
            val nowS = System.currentTimeMillis() / 1000
            val visible = StreamDockApp.visibleActivities > 0
            s.reminders.firstOrNull { it.id !in shown && it.start - nowS in -120..70 && (visible || !it.switch) }?.let { r ->
                shown += r.id
                val go = { if (r.switch) vm.switchFor(r) else vm.watch(r); Reminders.clear(ctx, r) }
                val inPlayer = Playback.onReminder?.invoke(r) { yes -> if (yes) go() else vm.removeReminder(r.id) } == true
                if (!inPlayer) { if (r.switch) go() else due = r }
            }
            delay(20_000)
            vm.refreshReminders()
        }
    }
    val nowS = System.currentTimeMillis() / 1000
    due?.takeIf { nowS < maxOf(it.end, it.start + 120) }?.let { r ->        // App erst nach der Sendung wieder geöffnet: nichts mehr
        ConfirmDialog(
            r.headline(), Reminders.format(r), "Jetzt ansehen", danger = false,
            onDismiss = { due = null; vm.removeReminder(r.id) },
        ) { Reminders.clear(ctx, r); vm.watch(r) }
    }
    LaunchedEffect(s.pendingPlay, s.catalog) { if (s.pendingPlay != null && s.catalog != null) vm.consumePendingPlay() }
}

@Composable
fun BellAction(s: UiState, onClick: () -> Unit) {
    if (s.reminders.isEmpty()) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconAction(Icons.Rounded.NotificationsActive, "Erinnerungen", onClick = onClick, tint = Palette.Warn)
    }
}
