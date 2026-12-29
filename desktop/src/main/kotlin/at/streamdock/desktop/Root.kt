package at.streamdock.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import at.streamdock.app.reminders.Reminder
import at.streamdock.app.ui.AppViewModel
import at.streamdock.app.ui.UiState
import at.streamdock.core.MediaKind
import kotlinx.coroutines.delay
import java.io.File

enum class Screen(val label: String, val icon: ImageVector, val short: String = label) {
    FAVORITES("Favoriten", Icons.Rounded.Star),
    LIVE("Live-TV", Icons.Rounded.LiveTv),
    GUIDE("TV-Programm", Icons.Rounded.CalendarMonth, "Programm"),
    MOVIES("Filme", Icons.Rounded.Movie),
    SERIES("Serien", Icons.Rounded.VideoLibrary),
    RECORDINGS("Aufnahmen", Icons.Rounded.VideoFile),
    SEARCH("Suche", Icons.Rounded.Search),
    SETTINGS("Einstellungen", Icons.Rounded.Settings),
}

/** Menüpunkte für ausgeschaltete Inhalte (Einstellungen → Inhalte) ausblenden. */
fun visibleScreens(s: UiState): List<Screen> = Screen.entries.filter {
    when (it) {
        Screen.LIVE, Screen.GUIDE -> s.prefs.loadLive
        Screen.MOVIES -> s.prefs.loadMovies
        Screen.SERIES -> s.prefs.loadSeries
        Screen.RECORDINGS -> Recordings.available
        else -> true
    }
}

@Composable
fun DesktopRoot(vm: AppViewModel, player: PlayerController, dir: File, onAttention: () -> Unit) {
    val s by vm.state.collectAsState()
    var screen by remember { mutableStateOf(Screen.FAVORITES) }
    var showReminders by remember { mutableStateOf(false) }
    remember { player.recorder.onNote = { vm.tell(it) } }
    val shot by Shots.screen.collectAsState()
    LaunchedEffect(shot) { shot?.let { screen = it; Shots.screen.value = null } }

    // Erinnerungen fällig? Fenster nach vorne holen und fragen.
    var due by remember { mutableStateOf<Reminder?>(null) }
    val shown = remember { HashSet<String>() }
    LaunchedEffect(Unit) {
        while (true) {
            val now = System.currentTimeMillis() / 1000
            val inPlayer = player.session != null && !player.mini
            vm.refreshReminders()
            if ((due?.until ?: now + 1) <= now) due = null               // niemand da gewesen, Sendung vorbei: Frage weg
            vm.state.value.reminders.firstOrNull { it.record && it.due(now) }?.let { recordPlanned(vm, player, it, shown) }
            val r = vm.state.value.reminders.firstOrNull { !it.record && it.id !in shown && it.due(now) }
            if (r != null && r.switchNow(now)) {
                // Umschalten: ohne Nachfrage auf den Sender wechseln und das Fenster nach vorne holen
                shown += r.id
                vm.switchFor(r)
                onAttention()
            } else if (r != null && inPlayer && player.question == null) {
                // Im Player neben dem Bild fragen: Ein Dialog läge hinter dem Video
                shown += r.id
                val item = player.current
                if (item?.live != true || item.streamId != r.streamId || (r.source != null && item.sourceId != r.source))
                    player.question = PlayerController.Question(r.headline(), r.label, "Jetzt ansehen", onDecline = { vm.removeReminder(r.id) }) { vm.watch(r) }
                else vm.removeReminder(r.id)
                onAttention()
            } else if (r != null && !inPlayer && due == null) {
                shown += r.id
                due = r
                onAttention()
            }
            delay(15_000)
        }
    }
    LaunchedEffect(s.pendingPlay, s.catalog) { if (s.pendingPlay != null && s.catalog != null) vm.consumePendingPlay() }

    // Hinter dem Player bleibt alles, wie es war: Nach dem Zurückgehen steht man wieder bei derselben Gruppe und an derselben Stelle
    val playing = player.session != null
    val big = playing && !player.mini
    val focus = LocalFocusManager.current
    LaunchedEffect(big) { if (big) focus.clearFocus() }
    Box(Modifier.fillMaxSize().background(Palette.Background)) {
        Box(Modifier.fillMaxSize().padding(bottom = if (playing && player.mini) MINI_HEIGHT else 0.dp)) {
        if (s.playlists.isEmpty() && s.account == null) {
            WelcomeScreen(s, vm)
        } else {
            val screens = visibleScreens(s)
            val current = if (screen in screens) screen else Screen.FAVORITES
            Row(Modifier.fillMaxSize()) {
                NavigationRail(containerColor = Palette.Panel, modifier = Modifier.fillMaxHeight()) {
                    // Kleines Fenster mit kleinem Bild: Die Leiste ist höher als der Platz – dann scrollt sie
                    Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
                    Spacer(Modifier.height(12.dp))
                    Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(Palette.Accent), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.PlayArrow, null, tint = Palette.OnAccent, modifier = Modifier.size(28.dp))
                    }
                    Spacer(Modifier.height(18.dp))
                    screens.forEach { sc ->
                        NavigationRailItem(
                            selected = current == sc,
                            onClick = { screen = sc },
                            icon = { Icon(sc.icon, sc.label) },
                            label = { Text(sc.short, fontSize = 11.sp, maxLines = 1, softWrap = false) },
                            colors = NavigationRailItemDefaults.colors(
                                selectedIconColor = Palette.OnAccent, indicatorColor = Palette.Accent,
                                unselectedIconColor = Palette.Muted, unselectedTextColor = Palette.Muted, selectedTextColor = Palette.Accent,
                            ),
                        )
                    }
                    }
                }
                Column(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 24.dp)) {
                    TopBar(s, vm, current) { showReminders = true }
                    Banners(s, vm)
                    player.recorder.take?.takeIf { current != Screen.RECORDINGS }?.let { t ->
                        Box(Modifier.padding(bottom = 10.dp).clip(RoundedCornerShape(10.dp))) { RecordStrip(player.recorder, t) }
                    }
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        when (current) {
                            Screen.FAVORITES -> FavoritesScreen(s, vm)
                            Screen.LIVE -> BrowseScreen(s, vm, MediaKind.LIVE)
                            Screen.GUIDE -> GuideScreen(s, vm, player)
                            Screen.MOVIES -> BrowseScreen(s, vm, MediaKind.MOVIE)
                            Screen.SERIES -> BrowseScreen(s, vm, MediaKind.SERIES)
                            Screen.RECORDINGS -> RecordingsScreen(s, vm, player)
                            Screen.SEARCH -> SearchScreen(s, vm)
                            Screen.SETTINGS -> SettingsScreen(s, vm, dir, player) { showReminders = true }
                        }
                    }
                }
            }
        }

        }
        if (playing) PlayerScreen(player, vm)

        // Dialoge lägen hinter dem Video – sie warten, bis der große Player zu ist
        if (!big) {
            s.crashReport?.let { report -> CrashDialog(report, s.crashSent) { vm.dismissCrash() } }
            s.openSeries?.let { c -> EpisodesDialog(vm, c) { vm.closeSeries() } }
            player.question?.let { q ->
                SimpleDialog(q.title, onDismiss = { player.question = null; q.onDecline() }, confirm = {
                    Row {
                        q.other?.let { (label, go) -> TextButton(onClick = { player.question = null; go() }) { Text(label) } }
                        TextButton(onClick = { player.question = null; q.onConfirm() }) { Text(q.confirm) }
                    }
                }) { Hint(q.text) }
            }
            due?.let { r ->
                SimpleDialog(
                    r.headline(), onDismiss = { due = null; vm.removeReminder(r.id) },
                    confirm = { TextButton(onClick = { due = null; vm.watch(r) }) { Text("Jetzt ansehen") } },
                ) { Hint(r.label) }
            }
            if (showReminders) RemindersDialog(s, vm) { showReminders = false }
            if (s.askSettingsSync) SettingsSyncQuestion(s, vm)
            else s.update?.let { UpdateOffer(s, it, vm) }
        }
    }
}

/** Vorgemerkte Aufnahme ist dran. Läuft noch eine andere, wartet sie – außer die hat nur mehr die Reserve nach ihrem Ende übrig. */
private fun recordPlanned(vm: AppViewModel, player: PlayerController, r: Reminder, told: MutableSet<String>) {
    if (vm.state.value.catalog == null) return                              // lädt noch
    player.recorder.take?.let { t ->
        if ((t.showEnd ?: Long.MAX_VALUE) > System.currentTimeMillis() / 1000 + Reminder.LEAD_SECONDS) {
            if (told.add("wartet " + r.id)) vm.tell("„${r.title}“ wird erst aufgenommen, wenn „${t.title}“ fertig ist – es geht immer nur eine Aufnahme auf einmal.")
            return
        }
    }
    val item = vm.channelFor(r.source, r.streamId)?.let { vm.livePlayItem(it) }
    vm.removeReminder(r.id)
    vm.tell(
        if (item == null) "„${r.title}“ lässt sich nicht aufnehmen: ${r.channel} gibt es bei deinem Anbieter nicht mehr."
        else player.record(item, r.title, r.until) ?: "Aufnahme gestartet: ${r.title} (${r.channel})",
    )
}

/** Neue Version am eigenen Server: laden, installieren, neu starten. */
@Composable
private fun UpdateOffer(s: UiState, info: at.streamdock.app.data.SyncClient.UpdateInfo, vm: AppViewModel) {
    val p = s.updateProgress
    SimpleDialog(
        "Neue Version verfügbar", onDismiss = { vm.laterUpdate() },
        confirm = { TextButton(enabled = p == null, onClick = { vm.installUpdate() }) { Text(if (p != null) "Lädt …" else "Installieren & neu starten") } },
    ) {
        Text("Build ${info.build} · ${"%.0f".format(info.size / 1048576.0)} MB  (installiert: Build ${vm.installedBuild})", color = Palette.Text, fontSize = 15.sp)
        Spacer(Modifier.height(8.dp))
        if (p != null) {
            Hint("Wird geladen … ${(p * 100).toInt()} %")
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Palette.Line)) {
                Box(Modifier.fillMaxWidth(p).fillMaxHeight().background(Palette.Accent))
            }
        } else {
            Hint("Wird von deinem StreamDock-Server geladen und installiert, danach startet StreamDock neu. Deine Daten bleiben erhalten.")
            TextButton(onClick = { vm.skipUpdate() }) { Text("Diese Version überspringen") }
        }
    }
}

/** Erste Anmeldung bzw. Abgleich (wieder) eingeschaltet: wie soll dieses Gerät mitmachen? */
@Composable
private fun SettingsSyncQuestion(s: UiState, vm: AppViewModel) {
    SimpleDialog("Einstellungen mit deinen anderen Geräten abgleichen?", onDismiss = { vm.dismissSettingsQuestion() }) {
        Hint(
            "Dann sind Inhalte, Sprachen, Qualität und Aktualisierung auf allen Geräten mit Abgleich gleich – die zuletzt gemachte " +
                "Änderung gilt. Welche Anbieter aktiv sind, bleibt pro Gerät. Ändern kannst du das jederzeit in den Einstellungen.",
        )
        Spacer(Modifier.height(16.dp))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (s.serverHasSettings) {
                PrimaryButton("Ja – Einstellungen vom Server übernehmen") { vm.chooseSettingsSync("server") }
                SecondaryButton("Ja – meine Einstellungen hochladen") { vm.chooseSettingsSync("upload") }
            } else {
                PrimaryButton("Ja, abgleichen") { vm.chooseSettingsSync("upload") }
            }
            SecondaryButton("Nein, nur auf diesem Gerät") { vm.chooseSettingsSync("off") }
        }
    }
}

@Composable
private fun TopBar(s: UiState, vm: AppViewModel, screen: Screen, onReminders: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(screen.label, color = Palette.Text, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.width(18.dp))
        if (s.busy) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Palette.Accent)
            Spacer(Modifier.width(8.dp))
        }
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            val source = if (s.multiSource) "${s.activeIds.size} Anbieter" else s.active.firstOrNull()?.name
            Text(
                s.status ?: listOfNotNull(s.catalog?.items?.size?.let { "$it Einträge" }, source.takeIf { s.playlists.size <= 1 })
                    .joinToString(" · "),
                color = Palette.Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (s.status == null && s.playlists.size > 1) {
                // Anbieter-Schnellwahl: einen verwenden oder alle gleichzeitig (fein: Einstellungen → Anbieter)
                var choosing by remember { mutableStateOf(false) }
                Row(
                    Modifier.padding(start = 6.dp).clip(RoundedCornerShape(50)).clickable { choosing = true }
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text((if (s.catalog != null) "· " else "") + (source ?: "Kein Anbieter aktiv"), color = Palette.Muted,
                        fontSize = 13.sp, maxLines = 1)
                    Icon(Icons.Rounded.ArrowDropDown, "Anbieter wählen", tint = Palette.Muted, modifier = Modifier.size(18.dp))
                }
                if (choosing) {
                    val all = s.playlists.map { it.id }.toSet()
                    ActionDialog(
                        "Anbieter",
                        s.playlists.map { p -> ((if (s.activeIds == setOf(p.id)) "✓ " else "") + p.name) to { vm.useSources(setOf(p.id)) } } +
                            (((if (s.activeIds == all) "✓ " else "") + "Alle gleichzeitig (Favoriten weichen bei Ausfall aus)") to { vm.useSources(all) }),
                    ) { choosing = false }
                }
            }
        }
        IconButton(onClick = onReminders) {
            Icon(if (s.reminders.isEmpty()) Icons.Rounded.NotificationsNone else Icons.Rounded.Notifications, "Erinnerungen",
                tint = if (s.reminders.isEmpty()) Palette.Muted else Palette.Warn)
        }
        if (s.account != null) {
            IconButton(onClick = { vm.syncNow() }) {
                Icon(if (s.syncing) Icons.Rounded.CloudSync else Icons.Rounded.Cloud, "Mit Server abgleichen",
                    tint = if (s.syncing) Palette.Accent else Palette.Muted)
            }
        }
        IconButton(onClick = { vm.load(force = true) }, enabled = !s.busy) {
            Icon(Icons.Rounded.Refresh, "Senderlisten neu laden", tint = Palette.Muted)
        }
    }
}

@Composable
private fun Banners(s: UiState, vm: AppViewModel) {
    s.error?.let { Banner(it, Palette.Error) { vm.dismissError() } }
    s.notice?.let { Banner(it, Palette.Accent) { vm.dismissNotice() } }
    if (s.allOff) Banner("Kein Anbieter eingeschaltet – deshalb gibt es hier nichts zu sehen.", Palette.Warn, "Einschalten") {
        vm.useSources(s.playlists.map { it.id }.toSet())
    }
}

@Composable
private fun Banner(text: String, color: Color, button: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(bottom = 10.dp).clip(RoundedCornerShape(10.dp)).background(color.copy(alpha = 0.14f))
            .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = color, fontSize = 14.sp, modifier = Modifier.weight(1f))
        if (button != null) TextButton(onClick = onClick) { Text(button, color = color) }
        else IconButton(onClick = onClick) { Icon(Icons.Rounded.Close, "Schließen", tint = color) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WelcomeScreen(s: UiState, vm: AppViewModel) {
    var login by remember { mutableStateOf(false) }
    var provider by remember { mutableStateOf(false) }
    var qr by remember { mutableStateOf(false) }
    EmptyState(
        Icons.Rounded.PlayArrow, "Willkommen bei StreamDock",
        "Melde dich an deinem StreamDock-Server an – dann sind Anbieter und Favoriten sofort da. " +
            "Oder trag deinen IPTV-Anbieter direkt ein. StreamDock enthält keine Sender – du brauchst einen eigenen Zugang.",
    ) {
        // Nebeneinander ist nur für zwei Platz – in einer Zeile wären die letzten beiden gar nicht zu sehen
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PrimaryButton("Mit Handy anmelden (QR-Code)", Icons.Rounded.QrCode2) { qr = true }
            SecondaryButton("Am Server anmelden", Icons.Rounded.Cloud) { login = true }
            SecondaryButton("Anbieter eintragen", Icons.Rounded.Dns) { provider = true }
            SecondaryButton("Demo ansehen", Icons.Rounded.PlayCircle) { vm.startDemo() }
        }
        s.error?.let { Spacer(Modifier.height(16.dp)); Hint(it, color = Palette.Error) }
    }
    if (login) LoginDialog(vm) { login = false }
    if (qr) PairQrDialog(vm, onDismiss = { qr = false }, onDone = { qr = false })
    if (provider) ProviderDialog(null, vm) { provider = false }
}

@Composable
private fun CrashDialog(report: String, sent: Boolean, onDismiss: () -> Unit) {
    var details by remember { mutableStateOf(false) }
    SimpleDialog("StreamDock wurde zuletzt unerwartet beendet", onDismiss) {
        Hint(if (sent) "Ein Fehlerbericht wurde an deinen Server geschickt (Verwaltung → Fehlerberichte)." else "Der Fehlerbericht ist auf diesem Gerät gespeichert.")
        Spacer(Modifier.height(8.dp))
        Text(if (details) "Details ausblenden" else "Details anzeigen", color = Palette.Accent, fontSize = 14.sp,
            modifier = Modifier.clickable { details = !details }.padding(vertical = 6.dp))
        if (details) {
            SelectionContainer {
                Text(report, color = Palette.Muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace,
                    modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()))
            }
        }
    }
}

/** Am PC gibt es keinen Dienst im Hintergrund: Ohne StreamDock meldet sich nichts. */
const val REMINDERS_NEED_APP = "Erinnern und Umschalten funktionieren, solange StreamDock läuft – auch, wenn das Fenster verkleinert ist."

@Composable
fun RemindersDialog(s: UiState, vm: AppViewModel, onDismiss: () -> Unit) {
    LaunchedEffect(Unit) { vm.refreshReminders() }
    SimpleDialog("Erinnerungen", onDismiss) {
        if (s.reminders.isEmpty()) {
            Hint("Keine Erinnerungen. Im TV-Programm oder im Programm eines Senders (Rechtsklick → Programm) kannst du dich an Sendungen erinnern lassen.")
        } else {
            LazyColumn(Modifier.heightIn(max = 420.dp).widthIn(min = 420.dp)) {
                items(s.reminders, key = { it.id }) { r ->
                    ListRow(onClick = {}, menu = listOf("Entfernen" to { vm.removeReminder(r.id) })) {
                        TwoLines(r.title, r.label + if (r.record) " · Aufnahme" else if (r.switch) " · Umschalten" else "", Modifier.weight(1f))
                        TextButton(onClick = { vm.removeReminder(r.id) }) { Text("Entfernen") }
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Hint(REMINDERS_NEED_APP)
    }
}
