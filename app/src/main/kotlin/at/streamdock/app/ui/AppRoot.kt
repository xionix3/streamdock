@file:OptIn(ExperimentalTvMaterial3Api::class)

package at.streamdock.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import at.streamdock.app.player.Playback
import at.streamdock.core.MediaKind
import kotlinx.coroutines.delay

enum class Screen(val label: String, val icon: ImageVector, val short: String = label) {
    FAVORITES("Favoriten", Icons.Rounded.Star),
    LIVE("Live-TV", Icons.Rounded.LiveTv, "Live"),
    GUIDE("TV-Programm", Icons.Rounded.CalendarMonth, "Programm"),
    MOVIES("Filme", Icons.Rounded.Movie),
    SERIES("Serien", Icons.Rounded.VideoLibrary),
    SEARCH("Suche", Icons.Rounded.Search),
    SETTINGS("Einstellungen", Icons.Rounded.Settings),
}

/** Ausgeschaltete Inhalte (Einstellungen → Inhalte) verschwinden aus dem Menü. */
fun visibleScreens(s: UiState): List<Screen> = Screen.values().filter {
    when (it) {
        Screen.LIVE, Screen.GUIDE -> s.prefs.loadLive
        Screen.MOVIES -> s.prefs.loadMovies
        Screen.SERIES -> s.prefs.loadSeries
        else -> true
    }
}

@Composable
fun AppRoot(vm: AppViewModel) {
    val s by vm.state.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val isTv = remember { isTvDevice(ctx) }
    var chosen by rememberSaveable { mutableStateOf(Screen.FAVORITES) }
    val shot by ShotControl.screen.collectAsStateWithLifecycle()
    LaunchedEffect(shot) { shot?.let { chosen = it; ShotControl.screen.value = null } }
    val screen = if (chosen in visibleScreens(s)) chosen else Screen.FAVORITES
    // Zurück-Taste: erst zu den Favoriten, dann App verlassen
    BackHandler(enabled = screen != Screen.FAVORITES) { chosen = Screen.FAVORITES }
    // Kleines Bild läuft: Zurück auf den Favoriten beendet erst das, dann erst die App
    BackHandler(enabled = Playback.mini && screen == Screen.FAVORITES) { Playback.stop(ctx) }
    var showReminders by remember { mutableStateOf(false) }
    // Link „Mit der StreamDock-App übernehmen“ von der Seite eines neuen Geräts
    s.pairRequest?.let { url -> AddDeviceDialog(vm, initial = url) { vm.clearPairRequest() } }

    BoxWithConstraints(Modifier.fillMaxSize().background(Palette.Background).windowInsetsPadding(WindowInsets.safeDrawing)) {
        val kind = when {
            isTv -> UiKind.TV
            maxWidth < 600.dp -> UiKind.PHONE
            else -> UiKind.TABLET
        }
        val ui = UiInfo(kind)
        val lowHeight = maxHeight < 500.dp          // Tastatur offen bzw. Handy quer: kleines Bild noch kleiner
        CompositionLocalProvider(LocalUi provides ui) {
            when {
                s.playlists.isEmpty() && s.account == null -> Welcome(vm)
                kind == UiKind.PHONE -> Column(Modifier.fillMaxSize()) {
                    TopBar(screen, s, vm, showSettings = true, onBell = { showReminders = true }) { chosen = Screen.SETTINGS }
                    Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = ui.edge)) {
                        StatusBanner(s, vm)
                        Column(Modifier.weight(1f).fillMaxWidth()) { ScreenContent(screen, s, vm) }
                        if (Playback.mini) MiniPlayer(ui, lowHeight)
                    }
                    BottomBar(screen, visibleScreens(s)) { chosen = it }
                }
                else -> Row(Modifier.fillMaxSize()) {
                    Rail(screen, s, compact = kind == UiKind.TABLET, low = lowHeight) { chosen = it }
                    Column(Modifier.weight(1f).fillMaxHeight().padding(start = ui.edge, end = ui.edge, top = if (ui.tv) 20.dp else 8.dp)) {
                        TopBar(screen, s, vm, showSettings = false, onBell = { showReminders = true }) {}
                        StatusBanner(s, vm)
                        Column(Modifier.weight(1f).fillMaxWidth()) { ScreenContent(screen, s, vm) }
                        if (Playback.mini) MiniPlayer(ui, lowHeight)
                    }
                }
            }
            DueReminderWatcher(s, vm)
            if (showReminders) RemindersDialog(s, vm) { showReminders = false }
            CrashNotice(s, vm)
            s.openSeries?.let { c -> EpisodesDialog(vm, c) { vm.closeSeries() } }
            if (s.askSettingsSync) SettingsSyncQuestion(s, vm)
            else s.update?.let { UpdateOffer(s, it, vm) }
        }
    }
}

/** Nach einem Absturz: kurz informieren (mit Konto wurde der Bericht schon an den Server geschickt). */
@Composable
private fun CrashNotice(s: UiState, vm: AppViewModel) {
    val report = s.crashReport ?: return
    var details by remember { mutableStateOf(false) }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    DialogFrame("StreamDock wurde unerwartet beendet", onDismiss = { vm.dismissCrash() }) {
        Hint(
            if (s.crashSent) "Der Fehlerbericht wurde an deinen Sync-Server geschickt (Verwaltung → Fehlerberichte)."
            else "Du kannst den Bericht kopieren und weitergeben – damit lässt sich der Fehler finden.",
        )
        if (details) {
            Spacer(Modifier.height(10.dp))
            Text(report.take(3000), fontSize = 11.sp, color = Palette.Muted, lineHeight = 14.sp)
        }
        Spacer(Modifier.height(16.dp))
        Buttons {
            ActionButton("OK") { vm.dismissCrash() }
            ActionButton(if (details) "Kopieren" else "Details", primary = false) {
                if (details) clipboard.setText(androidx.compose.ui.text.AnnotatedString(report)) else details = true
            }
        }
    }
}

@Composable
private fun ScreenContent(screen: Screen, s: UiState, vm: AppViewModel) {
    when (screen) {
        Screen.FAVORITES -> FavoritesScreen(s, vm)
        Screen.LIVE -> BrowseScreen(s, vm, MediaKind.LIVE)
        Screen.GUIDE -> GuideScreen(s, vm)
        Screen.MOVIES -> BrowseScreen(s, vm, MediaKind.MOVIE)
        Screen.SERIES -> BrowseScreen(s, vm, MediaKind.SERIES)
        Screen.SEARCH -> SearchScreen(s, vm)
        Screen.SETTINGS -> SettingsScreen(s, vm)
    }
}

@Composable
private fun TopBar(screen: Screen, s: UiState, vm: AppViewModel, showSettings: Boolean, onBell: () -> Unit, onSettings: () -> Unit) {
    val ui = LocalUi.current
    Row(
        Modifier.fillMaxWidth().padding(start = if (ui.phone) ui.edge + 4.dp else 4.dp, end = if (ui.phone) 6.dp else 0.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(screen.label, fontSize = if (ui.phone) 24.sp else 28.sp, fontWeight = FontWeight.Bold)
            val sub = when {
                s.active.isEmpty() -> "Kein Anbieter aktiv"
                s.active.size == 1 -> s.active.first().name
                else -> "${s.active.size} Anbieter aktiv"
            }
            if (s.playlists.size > 1) {
                var choosing by remember { mutableStateOf(false) }
                Pressable(onClick = { choosing = true }, shape = RoundedCornerShape(50), contentColor = Palette.Muted) {
                    Row(Modifier.padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(sub, fontSize = 13.sp, maxLines = 1)
                        SdIcon(Icons.Rounded.ArrowDropDown, size = 18.dp)
                    }
                }
                if (choosing) SourceChooser(s, vm) { choosing = false }
            } else {
                Text(sub, fontSize = 13.sp, color = Palette.Muted, maxLines = 1)
            }
        }
        if (s.account != null) {
            SdIcon(if (s.syncing) Icons.Rounded.CloudSync else Icons.Rounded.Cloud, tint = if (s.syncing) Palette.Accent else Palette.Muted, size = 20.dp,
                label = if (s.syncing) "Wird abgeglichen" else "Mit Konto verbunden")
            Spacer(Modifier.width(6.dp))
        }
        BellAction(s, onBell)
        if (screen != Screen.SETTINGS && screen != Screen.SEARCH) IconAction(Icons.Rounded.Refresh, "Senderlisten neu laden", onClick = { vm.load(force = true) })
        if (showSettings) IconAction(Icons.Rounded.Settings, "Einstellungen", onClick = onSettings)
    }
}

@Composable
private fun BottomBar(current: Screen, visible: List<Screen>, onSelect: (Screen) -> Unit) {
    val narrow = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 350          // sonst fehlt „Programm“ ein Stück
    Row(
        Modifier.fillMaxWidth().background(Palette.Panel).padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceAround,
    ) {
        visible.filter { it != Screen.SETTINGS }.forEach { sc ->
            val sel = sc == current
            Pressable(
                onClick = { onSelect(sc) }, shape = RoundedCornerShape(14.dp),
                contentColor = if (sel) Palette.Accent else Palette.Muted,
                activeContainer = Palette.PanelHigh, activeContent = Palette.Accent,
                modifier = Modifier.weight(1f).markSelected(sel),
            ) {
                Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    androidx.compose.foundation.layout.Box(
                        Modifier.clip(RoundedCornerShape(50)).background(if (sel) Palette.Accent.copy(alpha = 0.16f) else androidx.compose.ui.graphics.Color.Transparent)
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                    ) { SdIcon(sc.icon, size = 22.dp) }
                    Spacer(Modifier.height(2.dp))
                    Text(sc.short, fontSize = barText(if (narrow) 10 else 11), maxLines = 1, softWrap = false, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal)
                }
            }
        }
    }
}

/** Seitenleiste. [low]: Handy quer – für alle Bereiche samt Beschriftung fehlt die Höhe, daher nur Symbole (und zur Not scrollt sie). */
@Composable
private fun Rail(current: Screen, s: UiState, compact: Boolean, low: Boolean, onSelect: (Screen) -> Unit) {
    val ui = LocalUi.current
    val first = remember { FocusRequester() }
    // Fernseher: nicht breiter als nötig – sonst bleiben daneben nur zwei Plakate und halbe Sendernamen
    val gap = if (ui.tv) 12.dp else 14.dp
    BoxWithConstraints(Modifier.width(if (compact) (if (low) 68.dp else 92.dp) else if (ui.tv) 208.dp else 228.dp).fillMaxHeight().background(Palette.Panel)) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight)
            .padding(horizontal = if (compact) 8.dp else gap, vertical = if (ui.tv) 24.dp else if (low) 4.dp else 12.dp),
    ) {
        if (!(compact && low)) Row(Modifier.padding(start = if (compact) 10.dp else if (ui.tv) 8.dp else 12.dp, bottom = 22.dp), verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.foundation.layout.Box(
                Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(Brush.linearGradient(listOf(Palette.Accent, Palette.AccentDeep))),
                contentAlignment = Alignment.Center,
            ) { SdIcon(Icons.Rounded.LiveTv, size = 20.dp, tint = Palette.OnAccent) }
            if (!compact) {
                Spacer(Modifier.width(10.dp))
                Text("StreamDock", fontSize = barText(20), maxLines = 1, softWrap = false, fontWeight = FontWeight.Bold)
            }
        }
        visibleScreens(s).forEachIndexed { i, sc ->
            if (sc == Screen.SETTINGS) Spacer(Modifier.weight(1f))
            val sel = sc == current
            Pressable(
                onClick = { onSelect(sc) },
                modifier = (if (i == 0) Modifier.focusRequester(first) else Modifier).fillMaxWidth().padding(vertical = 3.dp).markSelected(sel),
                container = if (sel) Palette.Accent.copy(alpha = 0.14f) else androidx.compose.ui.graphics.Color.Transparent,
                contentColor = if (sel) Palette.Accent else Palette.Text,
            ) {
                if (compact && low) {
                    androidx.compose.foundation.layout.Box(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp).semantics { contentDescription = sc.label }, contentAlignment = Alignment.Center,
                    ) { SdIcon(sc.icon, size = 24.dp) }
                } else if (compact) {
                    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        SdIcon(sc.icon, size = 24.dp)
                        Spacer(Modifier.height(4.dp))
                        Text(sc.short, fontSize = barText(11), maxLines = 1, softWrap = false)
                    }
                } else {
                    Row(Modifier.fillMaxWidth().padding(horizontal = gap, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        SdIcon(sc.icon, size = 24.dp)
                        Spacer(Modifier.width(gap))
                        Text(sc.label, fontSize = barText(17), maxLines = 1, softWrap = false, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
            }
        }
        if (!compact && s.account != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                "Konto: " + s.account?.displayName.orEmpty(), fontSize = 12.sp, color = Palette.Muted, maxLines = 1,
                modifier = Modifier.padding(start = 14.dp),
            )
        }
    }
    }
    if (ui.tv) LaunchedEffect(Unit) { delay(200); runCatching { first.requestFocus() } }
}

@Composable
private fun StatusBanner(s: UiState, vm: AppViewModel) {
    val (line, color) = when {
        s.busy -> (s.status ?: "Lade …") to Palette.Accent
        s.error != null -> s.error.orEmpty() to Palette.Error
        s.notice != null -> s.notice.orEmpty() to Palette.Ok
        s.allOff -> "Kein Anbieter eingeschaltet – deshalb gibt es hier nichts zu sehen." to Palette.Warn
        else -> return
    }
    Row(
        Modifier.fillMaxWidth().padding(bottom = 10.dp).clip(RoundedCornerShape(12.dp))
            .background(color.copy(alpha = 0.12f)).padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(line, color = color, modifier = Modifier.weight(1f).padding(vertical = 6.dp), fontSize = 14.sp, maxLines = 3)
        when {
            s.busy -> {}
            s.error != null -> {
                FocusChip("Erneut", false) { vm.dismissError(); vm.load(force = true) }
                FocusChip("✕", false) { vm.dismissError() }
            }
            s.notice != null -> FocusChip("OK", false) { vm.dismissNotice() }
            else -> FocusChip("Einschalten", false) { vm.useSources(s.playlists.map { it.id }.toSet()) }
        }
    }
}

@Composable
private fun Welcome(vm: AppViewModel) {
    var adding by remember { mutableStateOf(false) }
    var login by remember { mutableStateOf(false) }
    var qr by remember { mutableStateOf(false) }
    val fr = remember { FocusRequester() }
    val ui = LocalUi.current
    // Handy quer: höher als der Bildschirm – dann scrollen statt oben und unten abschneiden
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val low = maxHeight < 640.dp                       // Fernseher (540 dp hoch): alles enger, damit es ohne Scrollen ganz da ist
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(horizontal = 24.dp, vertical = if (low) 14.dp else 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        androidx.compose.foundation.layout.Box(
            Modifier.size(if (low) 60.dp else 84.dp).clip(RoundedCornerShape(if (low) 18.dp else 24.dp))
                .background(Brush.linearGradient(listOf(Palette.Accent, Palette.AccentDeep))),
            contentAlignment = Alignment.Center,
        ) { SdIcon(Icons.Rounded.LiveTv, size = if (low) 32.dp else 44.dp, tint = Palette.OnAccent) }
        Spacer(Modifier.height(if (low) 10.dp else 20.dp))
        Text("StreamDock", fontSize = if (low) 28.sp else 34.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(if (low) 4.dp else 8.dp))
        Text(
            "Favoriten, die bleiben – auch wenn dein Anbieter die Senderliste umbaut.",
            color = Palette.Muted, fontSize = if (low) 15.sp else 16.sp, modifier = Modifier.widthIn(max = 620.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        val gap = if (low) 8.dp else 12.dp
        Spacer(Modifier.height(if (low) 16.dp else 32.dp))
        Column(Modifier.widthIn(max = 420.dp).fillMaxWidth()) {
            ActionButton("Mit Handy anmelden (QR-Code)", Modifier.fillMaxWidth().focusRequester(fr), icon = Icons.Rounded.QrCode2) { qr = true }
            Spacer(Modifier.height(gap))
            ActionButton("Mit StreamDock-Konto anmelden", Modifier.fillMaxWidth(), primary = false, icon = Icons.Rounded.Cloud) { login = true }
            Spacer(Modifier.height(gap))
            ActionButton("Anbieter direkt eintragen", Modifier.fillMaxWidth(), primary = false, icon = Icons.Rounded.Dns) { adding = true }
            Spacer(Modifier.height(gap))
            ActionButton("Demo ansehen (freie Teststreams)", Modifier.fillMaxWidth(), primary = false, icon = Icons.Rounded.PlayCircle) { vm.startDemo() }
        }
        Spacer(Modifier.height(if (low) 10.dp else 16.dp))
        Hint(
            "StreamDock enthält keine Sender – du brauchst den Zugang eines Anbieters (Xtream Codes oder M3U). " +
                "Mit Konto sind deine Anbieter und Favoriten auf allen Geräten gleich, ohne Konto bleiben sie auf diesem Gerät.",
            modifier = Modifier.widthIn(max = 620.dp).padding(horizontal = 8.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
    }
    if (ui.tv) LaunchedEffect(Unit) { delay(200); runCatching { fr.requestFocus() } }
    if (adding) PlaylistDialog(null, s = null, onDismiss = { adding = false }) { cfg, done -> vm.savePlaylist(cfg, done) }
    if (login) LoginDialog(vm, onDismiss = { login = false })
    if (qr) PairQrDialog(vm, onDismiss = { qr = false }, onDone = { qr = false })
}

/** Erste Anmeldung bzw. Abgleich (wieder) eingeschaltet: wie soll dieses Gerät mitmachen? */
@Composable
private fun SettingsSyncQuestion(s: UiState, vm: AppViewModel) {
    DialogFrame("Einstellungen mit deinen anderen Geräten abgleichen?", onDismiss = { vm.dismissSettingsQuestion() }) {
        Hint(
            "Dann sind Inhalte, Sprachen, Qualität und Aktualisierung auf allen Geräten mit Abgleich gleich – die zuletzt gemachte " +
                "Änderung gilt. Welche Anbieter aktiv sind, bleibt pro Gerät. Ändern kannst du das jederzeit in den Einstellungen.",
        )
        Spacer(Modifier.height(16.dp))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (s.serverHasSettings) {
                ActionButton("Ja – Einstellungen vom Server übernehmen") { vm.chooseSettingsSync("server") }
                ActionButton("Ja – meine Einstellungen hochladen", primary = false) { vm.chooseSettingsSync("upload") }
            } else {
                ActionButton("Ja, abgleichen") { vm.chooseSettingsSync("upload") }
            }
            ActionButton("Nein, nur auf diesem Gerät", primary = false) { vm.chooseSettingsSync("off") }
        }
    }
}

/** Neue Version am eigenen Server: laden und installieren. */
@Composable
private fun UpdateOffer(s: UiState, info: at.streamdock.app.data.SyncClient.UpdateInfo, vm: AppViewModel) {
    DialogFrame("Neue Version verfügbar", onDismiss = { vm.laterUpdate() }) {
        Text("Build ${info.build} · ${"%.1f".format(info.size / 1048576.0)} MB  (installiert: Build ${vm.installedBuild})", fontSize = 15.sp, color = Palette.Text)
        Spacer(Modifier.height(6.dp))
        val p = s.updateProgress
        if (p != null) {
            Hint("Wird geladen … ${(p * 100).toInt()} %")
            Spacer(Modifier.height(8.dp))
            androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Palette.Line)) {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth(p).fillMaxHeight().background(Palette.Accent))
            }
        } else {
            Hint("Wird von deinem StreamDock-Server geladen und danach installiert. Deine Daten bleiben erhalten.")
        }
        Spacer(Modifier.height(16.dp))
        Buttons {
            ActionButton(if (p != null) "Lädt …" else "Installieren") { vm.installUpdate() }
            ActionButton("Später", primary = false) { vm.laterUpdate() }
            ActionButton("Überspringen", primary = false) { vm.skipUpdate() }
        }
    }
}


/** Anbieter-Schnellwahl (Kopfzeile): einen Anbieter verwenden oder alle gleichzeitig. Feiner in Einstellungen → Anbieter. */
@Composable
fun SourceChooser(s: UiState, vm: AppViewModel, onDismiss: () -> Unit) {
    val all = s.playlists.map { it.id }.toSet()
    ActionDialog(
        "Anbieter",
        s.playlists.map { p ->
            ((if (s.activeIds == setOf(p.id)) "✓ " else "") + p.name) to { vm.useSources(setOf(p.id)) }
        } + ((if (s.activeIds == all) "✓ " else "") + "Alle gleichzeitig (Favoriten weichen bei Ausfall aus)" to { vm.useSources(all) }),
        onDismiss,
    )
}
