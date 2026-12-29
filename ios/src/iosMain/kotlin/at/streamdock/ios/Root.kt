package at.streamdock.ios

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import at.streamdock.app.data.XtreamClient.EpgEntry
import at.streamdock.app.sys.currentTimeMillis
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBar
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import at.streamdock.app.reminders.Reminder
import at.streamdock.app.ui.AppViewModel
import at.streamdock.app.ui.UiState
import at.streamdock.core.MediaKind
import kotlinx.coroutines.delay

internal enum class Screen(val label: String, val icon: ImageVector, val shortLabel: String = label) {
    FAVORITES("Favoriten", Icons.Rounded.Star),
    LIVE("Live-TV", Icons.Rounded.LiveTv),
    GUIDE("TV-Programm", Icons.Rounded.CalendarMonth, "Programm"),
    MOVIES("Filme", Icons.Rounded.Movie),
    SERIES("Serien", Icons.Rounded.VideoLibrary),
    SEARCH("Suche", Icons.Rounded.Search),
    SETTINGS("Einstellungen", Icons.Rounded.Settings),
}

/** Menüpunkte für ausgeschaltete Inhalte (Einstellungen → Inhalte) ausblenden. */
internal fun visibleScreens(s: UiState): List<Screen> = Screen.entries.filter {
    when (it) {
        Screen.LIVE, Screen.GUIDE -> s.prefs.loadLive
        Screen.MOVIES -> s.prefs.loadMovies
        Screen.SERIES -> s.prefs.loadSeries
        else -> true
    }
}

@Composable
internal fun IosRoot(vm: AppViewModel) {
    val s by vm.state.collectAsState()
    var screen by remember { mutableStateOf(IosShots.screen ?: Screen.FAVORITES) }
    var showReminders by remember { mutableStateOf(false) }

    // Erinnerungen, solange die App offen ist (sonst kommt eine Mitteilung)
    var due by remember { mutableStateOf<Reminder?>(null) }
    val shown = remember { HashSet<String>() }
    LaunchedEffect(Unit) {
        while (true) {
            val now = currentTimeMillis() / 1000
            vm.refreshReminders()
            if ((due?.until ?: now + 1) <= now) due = null               // niemand da gewesen, Sendung vorbei: Frage weg
            val r = vm.state.value.reminders.firstOrNull { it.id !in shown && it.due(now) }
            if (r != null && r.switchNow(now)) {
                shown += r.id
                vm.switchFor(r)
            } else if (r != null && due == null) {
                shown += r.id
                due = r
            }
            delay(15_000)
        }
    }
    LaunchedEffect(Unit) { IosPlayer.epgFetcher = { vm.epgFor(it, 3) } }
    var shotPlayed by remember { mutableStateOf(false) }
    LaunchedEffect(s.catalog) {
        val live = s.catalog?.items?.filter { it.channel.kind == MediaKind.LIVE }.orEmpty()
        if (IosShots.play && !shotPlayed && live.isNotEmpty()) { shotPlayed = true; vm.play(live.take(10), 0) }
        if (IosShots.remind && !shotPlayed && live.size > 3) {
            shotPlayed = true
            val now = currentTimeMillis() / 1000
            vm.addReminder(live[3], EpgEntry("Testsendung", now + 80, now + 1800))
        }
    }
    LaunchedEffect(s.pendingPlay, s.catalog) { if (s.pendingPlay != null && s.catalog != null) vm.consumePendingPlay() }

    // Platz für das kleine Bild (Streifen über der unteren Leiste) – das Bild selbst liegt darüber, siehe PlayerOverlay
    var miniSlot by remember { mutableStateOf<Rect?>(null) }
    val miniPlace: @Composable () -> Unit = {
        if (IosPlayer.mini) Box(Modifier.fillMaxWidth().height(miniHeight).onGloballyPositioned { miniSlot = it.boundsInRoot() })
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Palette.Background)) {
        val wide = maxWidth >= 700.dp
        val low = maxHeight < 500.dp
        CompositionLocalProvider(LocalWide provides wide) {
            // Unter dem großen Player ist die App nicht zu sehen – dann soll VoiceOver sie auch nicht vorlesen
            val covered = IosPlayer.session != null && !IosPlayer.mini
            // Aus der Suche gestartet: Die Tastatur läge sonst über dem Bild
            val typing = LocalFocusManager.current
            LaunchedEffect(covered) { if (covered) typing.clearFocus() }
            Box(Modifier.fillMaxSize().closesKeyboard().then(if (covered) Modifier.clearAndSetSemantics { } else Modifier)) {
            if (s.playlists.isEmpty() && s.account == null) {
                WelcomeScreen(s, vm)
            } else {
                val screens = visibleScreens(s)
                val current = if (screen in screens) screen else Screen.FAVORITES
                // Bereich gewechselt: Tastatur eines Suchfelds schließen
                val focusManager = LocalFocusManager.current
                LaunchedEffect(current) { focusManager.clearFocus() }
                val content: @Composable () -> Unit = {
                    when (current) {
                        Screen.FAVORITES -> FavoritesScreen(s, vm)
                        Screen.LIVE -> BrowseScreen(s, vm, MediaKind.LIVE)
                        Screen.GUIDE -> GuideScreen(s, vm)
                        Screen.MOVIES -> BrowseScreen(s, vm, MediaKind.MOVIE)
                        Screen.SERIES -> BrowseScreen(s, vm, MediaKind.SERIES)
                        Screen.SEARCH -> SearchScreen(s, vm)
                        Screen.SETTINGS -> SettingsScreen(s, vm) { showReminders = true }
                    }
                }
                if (wide) {
                    Row(Modifier.fillMaxSize()) {
                        NavigationRail(containerColor = Palette.Panel, modifier = Modifier.fillMaxHeight()) {
                            // iPhone quer: weniger Höhe als Bereiche – dann scrollt die Leiste
                            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
                            Spacer(Modifier.height(if (low) 2.dp else 12.dp))
                            screens.forEach { sc ->
                                NavigationRailItem(
                                    selected = current == sc,
                                    onClick = { screen = sc },
                                    icon = { Icon(sc.icon, sc.label) },
                                    label = if (low) null else ({ Text(sc.shortLabel, fontSize = 11.sp, maxLines = 1, softWrap = false) }),
                                    colors = NavigationRailItemDefaults.colors(
                                        selectedIconColor = Palette.OnAccent, indicatorColor = Palette.Accent,
                                        unselectedIconColor = Palette.Muted, unselectedTextColor = Palette.Muted, selectedTextColor = Palette.Accent,
                                    ),
                                )
                            }
                            }
                        }
                        Column(Modifier.weight(1f).fillMaxHeight()) {
                            Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 20.dp)) {
                                TopBar(s, vm, current) { showReminders = true }
                                Banners(s, vm)
                                Box(Modifier.weight(1f).fillMaxWidth()) { content() }
                            }
                            miniPlace()
                        }
                    }
                } else {
                    // iPhone: vier Hauptbereiche unten, der Rest unter „Mehr“
                    val main = listOf(Screen.FAVORITES, Screen.LIVE, Screen.GUIDE, Screen.SEARCH).filter { it in screens }
                    val more = screens.filter { it !in main }
                    var moreOpen by remember { mutableStateOf(false) }
                    Column(Modifier.fillMaxSize()) {
                        Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp)) {
                            TopBar(s, vm, current) { showReminders = true }
                            Banners(s, vm)
                            Box(Modifier.weight(1f).fillMaxWidth()) { content() }
                        }
                        miniPlace()
                        NavigationBar(containerColor = Palette.Panel) {
                            val colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Palette.OnAccent, indicatorColor = Palette.Accent,
                                unselectedIconColor = Palette.Muted, unselectedTextColor = Palette.Muted, selectedTextColor = Palette.Accent,
                            )
                            main.forEach { sc ->
                                NavigationBarItem(
                                    selected = current == sc, onClick = { screen = sc },
                                    icon = { Icon(sc.icon, sc.label) },
                                    label = { Text(sc.shortLabel, fontSize = 11.sp, maxLines = 1) },
                                    colors = colors,
                                )
                            }
                            if (more.isNotEmpty()) {
                                NavigationBarItem(
                                    selected = current in more, onClick = { moreOpen = true },
                                    icon = {
                                        Box {
                                            Icon(if (current in more) current.icon else Icons.Rounded.MoreHoriz, "Mehr")
                                            DropdownMenu(expanded = moreOpen, onDismissRequest = { moreOpen = false }) {
                                                more.forEach { sc ->
                                                    DropdownMenuItem(
                                                        text = { Text(sc.label) },
                                                        leadingIcon = { Icon(sc.icon, null) },
                                                        onClick = { moreOpen = false; screen = sc },
                                                    )
                                                }
                                            }
                                        }
                                    },
                                    label = {
                                        val name = if (current in more) current.shortLabel else "Mehr"
                                        // „Einstellungen“ passt am kleinsten iPhone nur ohne den weiten Buchstabenabstand
                                        val long = name.length > 10
                                        Text(name, fontSize = if (long) 9.sp else 11.sp, letterSpacing = if (long) 0.sp else TextUnit.Unspecified, maxLines = 1, softWrap = false)
                                    },
                                    colors = colors,
                                )
                            }
                        }
                    }
                }
            }
            }

            s.crashReport?.let { report -> CrashDialog(report, s.crashSent) { vm.dismissCrash() } }
            s.openSeries?.let { c -> EpisodesDialog(vm, c) { vm.closeSeries() } }
            due?.let { r ->
                SimpleDialog(
                    r.headline(), onDismiss = { due = null; vm.removeReminder(r.id) },
                    confirm = { TextButton(onClick = { due = null; vm.watch(r) }) { Text("Jetzt ansehen") } },
                ) { Hint(r.label) }
            }
            if (showReminders) RemindersDialog(s, vm) { showReminders = false }
            if (s.askSettingsSync) SettingsSyncQuestion(s, vm)
            if (IosPlayer.session != null) PlayerOverlay(s, vm, miniSlot)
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
    val wide = LocalWide.current
    val title: @Composable () -> Unit = {
        Text(screen.label, color = Palette.Text, fontSize = if (wide) 26.sp else 21.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
    val info: @Composable (Modifier) -> Unit = { m ->
        Row(m, verticalAlignment = Alignment.CenterVertically) {
            if (s.busy) {
                CircularProgressIndicator(Modifier.size(if (wide) 16.dp else 12.dp), strokeWidth = 2.dp, color = Palette.Accent)
                Spacer(Modifier.width(8.dp))
            }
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
    }
    Row(Modifier.fillMaxWidth().padding(top = if (wide) 18.dp else 4.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        // Am iPhone hochkant untereinander: Neben dem Titel blieb für den Anbieter kein Platz
        if (wide) { title(); Spacer(Modifier.width(18.dp)); info(Modifier.weight(1f)) }
        else Column(Modifier.weight(1f)) { title(); info(Modifier) }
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

@Composable
private fun WelcomeScreen(s: UiState, vm: AppViewModel) {
    var login by remember { mutableStateOf(false) }
    var provider by remember { mutableStateOf(false) }
    EmptyState(
        Icons.Rounded.PlayArrow, "Willkommen bei StreamDock",
        "Melde dich an deinem StreamDock-Server an – dann sind Anbieter und Favoriten sofort da. " +
            "Oder trag deinen IPTV-Anbieter direkt ein. StreamDock enthält keine Sender – du brauchst einen eigenen Zugang.",
    ) {
        Column(Modifier.widthIn(max = 360.dp), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
            PrimaryButton("Am Server anmelden", Icons.Rounded.Cloud) { login = true }
            SecondaryButton("Anbieter eintragen", Icons.Rounded.Dns) { provider = true }
            SecondaryButton("Demo ansehen", Icons.Rounded.PlayCircle) { vm.startDemo() }
        }
        s.error?.let { Spacer(Modifier.height(16.dp)); Hint(it, color = Palette.Error) }
    }
    if (login) LoginDialog(vm) { login = false }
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

@Composable
internal fun RemindersDialog(s: UiState, vm: AppViewModel, onDismiss: () -> Unit) {
    LaunchedEffect(Unit) { vm.refreshReminders() }
    SimpleDialog("Erinnerungen", onDismiss) {
        if (s.reminders.isEmpty()) {
            Hint("Keine Erinnerungen. Im TV-Programm oder im Programm eines Senders (lange drücken → Programm) kannst du dich an Sendungen erinnern lassen.")
        } else {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(s.reminders, key = { it.id }) { r ->
                    ListRow(onClick = {}, menu = listOf("Entfernen" to { vm.removeReminder(r.id) })) {
                        TwoLines(r.title, r.label + if (r.switch) " · Umschalten" else "", Modifier.weight(1f))
                        TextButton(onClick = { vm.removeReminder(r.id) }) { Text("Entfernen") }
                    }
                }
            }
        }
    }
}
