@file:OptIn(ExperimentalTvMaterial3Api::class)

package at.streamdock.app.ui

import androidx.compose.ui.text.style.TextOverflow
import at.streamdock.app.data.Abo
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Stream
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import at.streamdock.app.player.PlayerPrefs
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import at.streamdock.app.BuildConfig
import at.streamdock.app.data.PlaylistConfig
import at.streamdock.core.Languages
import at.streamdock.core.MediaKind
import at.streamdock.core.Quality
import java.text.DateFormat
import java.util.Date

@Composable
fun SettingsScreen(s: UiState, vm: AppViewModel) {
    var editing by remember { mutableStateOf<PlaylistConfig?>(null) }
    var adding by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<PlaylistConfig?>(null) }
    var expiryFor by remember { mutableStateOf<PlaylistConfig?>(null) }
    var login by remember { mutableStateOf(false) }
    var confirmLogout by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<PlaylistConfig?>(null) }
    var removing by remember { mutableStateOf<at.streamdock.app.data.SyncClient.Device?>(null) }
    var languages by remember { mutableStateOf(false) }
    var liveLanguages by remember { mutableStateOf(false) }
    var deviceMenu by remember { mutableStateOf<at.streamdock.app.data.SyncClient.Device?>(null) }
    var showReminders by remember { mutableStateOf(false) }
    val p = s.prefs
    val ctx = LocalContext.current
    val isTv = remember { isTvDevice(ctx) }
    var background by remember { mutableStateOf(PlayerPrefs.background(ctx)) }
    var pip by remember { mutableStateOf(PlayerPrefs.pip(ctx)) }
    var mini by remember { mutableStateOf(PlayerPrefs.mini(ctx)) }
    var unlockAdult by remember { mutableStateOf(false) }
    var pinSetup by remember { mutableStateOf(false) }
    var changePass by remember { mutableStateOf(false) }
    if (changePass) ChangePasswordDialog(vm) { changePass = false }
    var addDevice by remember { mutableStateOf(false) }
    if (addDevice) AddDeviceDialog(vm) { addDevice = false }
    var aboMail by remember { mutableStateOf(false) }
    if (aboMail) s.account?.let { acc ->
        TextInputDialog("Erinnerung per Mail", "Deine E-Mail-Adresse", initial = acc.email, confirm = "Einschalten",
            onDismiss = { aboMail = false }) { text -> vm.setAboMail(text, true) { e -> if (e != null) vm.showError(e) } }
    }
    if (unlockAdult) UnlockAdultDialog(s, vm) { unlockAdult = false }
    if (pinSetup) PinSetupDialog(s, vm) { pinSetup = false }

    LazyColumn(Modifier.widthIn(max = 880.dp), contentPadding = ContentPadding) {
        // ------------------------------------------------ Konto
        item {
            SectionCard("Konto") {
                val acc = s.account
                if (acc == null) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
                        Text("Nicht angemeldet", fontSize = 17.sp, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(4.dp))
                        Hint("Mit einem StreamDock-Konto (eigener Sync-Server) sind Anbieter und Favoriten auf allen Geräten gleich.")
                        Spacer(Modifier.height(12.dp))
                        ActionButton("Anmelden", icon = Icons.Rounded.Cloud) { login = true }
                        Spacer(Modifier.height(6.dp))
                    }
                } else {
                    Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(46.dp).clip(CircleShape).background(Palette.Accent.copy(alpha = 0.18f)),
                            contentAlignment = Alignment.Center,
                        ) { Text(initials(acc.displayName.ifBlank { acc.username }), color = Palette.Accent, fontWeight = FontWeight.Bold) }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(acc.displayName.ifBlank { acc.username }, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                            Text("${acc.username} · ${acc.serverUrl.removePrefix("http://").removePrefix("https://")}", fontSize = 13.sp, color = Palette.Muted)
                        }
                    }
                    SettingRow(
                        if (s.syncing) "Synchronisiere …" else "Jetzt synchronisieren",
                        s.syncStatus ?: "Anbieter und Favoriten mit dem Server abgleichen", icon = Icons.Rounded.CloudSync,
                    ) { vm.syncNow() }
                    SettingRow("Gerät hinzufügen", "Fernseher, Box, PC oder Handy per QR-Code mit diesem Konto anmelden",
                        icon = Icons.Rounded.QrCodeScanner) { addDevice = true }
                    SettingRow("Passwort ändern", "für die Anmeldung auf allen Geräten", icon = Icons.Rounded.Key) { changePass = true }
                    if (acc.aboMailAvailable) SettingRow(
                        "Vor Abo-Ablauf per Mail erinnern",
                        if (acc.aboMail) "an ${acc.email} – zum Ausschalten auswählen" else "dein Server schickt dir rechtzeitig eine Mail",
                        value = if (acc.aboMail) "an" else "aus", icon = Icons.Rounded.Notifications,
                    ) {
                        if (acc.aboMail) vm.setAboMail(acc.email, false) { e -> if (e != null) vm.showError(e) } else aboMail = true
                    }
                    SettingRow("Abmelden", "Anbieter und Favoriten des Kontos werden von diesem Gerät entfernt", icon = Icons.AutoMirrored.Rounded.Logout) {
                        confirmLogout = true
                    }
                }
            }
        }

        // ------------------------------------------------ Geräte & Abgleich der Einstellungen
        if (s.account != null) item {
            SectionCard("Einstellungen abgleichen") {
                Hint(
                    "Geräte mit Abgleich haben dieselben Einstellungen (Inhalte, Sprachen, Qualität, Aktualisierung …) – die zuletzt gemachte " +
                        "Änderung gilt. Welche Anbieter aktiv sind, bleibt pro Gerät.",
                    Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                )
                val me = s.devices.firstOrNull { it.current }
                SettingRow("Dieses Gerät", me?.name ?: "", value = if (s.deviceSync == true) "Abgleich an" else "nur lokal", icon = Icons.Rounded.Devices) {
                    me?.let { vm.setDeviceSync(it, s.deviceSync != true) }
                }
                s.devices.filter { !it.current }.forEach { d ->
                    val seen = if (d.lastSeen > 0) DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(d.lastSeen * 1000)) else "–"
                    SettingRow(d.name, "zuletzt $seen", value = when (d.settingsSync) { true -> "Abgleich an"; false -> "nur lokal"; null -> "offen" }) {
                        deviceMenu = d
                    }
                }
            }
        }

        // ------------------------------------------------ Anbieter
        item {
            SectionCard("Anbieter") {
                if (s.playlists.isEmpty()) Hint("Noch kein Anbieter.", Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
                s.playlists.forEach { pl ->
                    val on = pl.id in s.activeIds
                    FocusItem(onClick = { menuFor = pl }, onLongClick = { vm.toggleActive(pl) }) {
                        Box(
                            Modifier.size(22.dp).clip(RoundedCornerShape(6.dp))
                                .background(if (on) Palette.Accent else Palette.Background)
                                .border(2.dp, if (on) Palette.Accent else Palette.Line, RoundedCornerShape(6.dp)),
                            contentAlignment = Alignment.Center,
                        ) { if (on) Text("✓", color = Palette.OnAccent, fontSize = 14.sp, fontWeight = FontWeight.Bold) }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(pl.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                            Spacer(Modifier.height(2.dp))
                            Text(pl.subtitle + if (s.account != null && !pl.synced) " · nur auf diesem Gerät" else "",
                                maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, color = LocalMuted())
                            AboLine(pl)
                        }
                        when {
                            pl.managed -> Badge("verwaltet", Palette.Muted)
                            pl.synced -> Badge("Konto", Palette.Accent)
                        }
                    }
                }
                SettingRow("Anbieter hinzufügen", if (s.account?.canAddSources == true) "wird im Konto gespeichert" else null, icon = Icons.Rounded.PlaylistAdd) {
                    adding = true
                }
                Hint(
                    "Tippen = Optionen · Mehrere Anbieter können gleichzeitig aktiv sein – Favoriten weichen automatisch auf einen anderen aus, wenn einer ausfällt.",
                    Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }
        }

        // ------------------------------------------------ Inhalte
        item {
            SectionCard("Inhalte auf diesem Gerät") {
                SettingRow("Live-TV laden", value = if (p.loadLive) "An" else "Aus", icon = Icons.Rounded.LiveTv) { vm.setLoad(MediaKind.LIVE, !p.loadLive) }
                SettingRow("Filme laden", value = if (p.loadMovies) "An" else "Aus", icon = Icons.Rounded.Movie) { vm.setLoad(MediaKind.MOVIE, !p.loadMovies) }
                SettingRow("Serien laden", value = if (p.loadSeries) "An" else "Aus", icon = Icons.Rounded.VideoLibrary) { vm.setLoad(MediaKind.SERIES, !p.loadSeries) }
                val langText = if (p.languages.isEmpty()) "alle" else p.languages.mapNotNull { Languages.NAMES[it] }.sorted().joinToString(", ")
                val liveText = if (p.liveLanguages.isEmpty()) "alle" else p.liveLanguages.mapNotNull { Languages.NAMES[it] }.sorted().joinToString(", ")
                SettingRow("Sprachen bei Live-TV", liveText, icon = Icons.Rounded.Translate) { liveLanguages = true }
                SettingRow("Sprachen bei Filmen & Serien", langText, icon = Icons.Rounded.Translate) { languages = true }
                Hint(
                    "Weniger Inhalte = schnellerer Start und weniger Speicher. Die Senderlisten werden höchstens alle ${p.refreshHours} h " +
                        "neu vom Anbieter geladen – oder mit ⟳ oben.",
                    Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }
        }

        // ------------------------------------------------ Favoriten
        item {
            SectionCard("Favoriten & Senderpaket") {
                SettingRow("Erinnerungen", if (s.reminders.isEmpty()) "keine" else "${s.reminders.size} geplant", icon = Icons.Rounded.Notifications) { showReminders = true }
                SettingRow("Österreich & Deutschland einrichten", "ORF, ServusTV, ATV, PULS 4, ARD/ZDF, Private, Sky, DAZN, Eurosport …", icon = Icons.Rounded.AutoAwesome) {
                    vm.setupDachPreset()
                }
                SettingRow("Neue Paket-Sender automatisch ergänzen", value = if (p.autoPreset) "An" else "Aus", icon = Icons.Rounded.Add) {
                    vm.setAutoPreset(!p.autoPreset)
                }
                val order = listOf(Quality.FHD, Quality.HD, Quality.UHD, Quality.SD)
                SettingRow("Bevorzugte Qualität", value = p.quality.label(), icon = Icons.Rounded.HighQuality) {
                    vm.setQuality(order[(order.indexOf(p.quality) + 1).mod(order.size)])
                }
            }
        }

        // ------------------------------------------------ Wiedergabe & Aktualisierung
        item {
            SectionCard("Wiedergabe & Aktualisierung") {
                val last = if (s.lastRefresh > 0) DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(s.lastRefresh)) else "nie"
                SettingRow("Senderlisten jetzt neu laden", "Zuletzt: $last", icon = Icons.Rounded.Refresh) { vm.load(force = true) }
                val opts = listOf(6, 12, 24, 48)
                SettingRow("Automatisch aktualisieren", value = "alle ${p.refreshHours} h", icon = Icons.Rounded.Schedule) {
                    vm.setRefreshHours(opts[(opts.indexOf(p.refreshHours) + 1).mod(opts.size)])
                }
                SettingRow("Live-Format (Xtream)", value = if (p.liveFormat == "ts") "MPEG-TS" else "HLS", icon = Icons.Rounded.Stream) {
                    vm.setLiveFormat(if (p.liveFormat == "ts") "m3u8" else "ts")
                }
                SettingRow(
                    "Erwachsenen-Inhalte",
                    "Erwachsenen-Kategorien und als „Erwachsene“ markierte Favoriten-Gruppen" +
                        if (s.parentalPin != null) " · mit PIN geschützt" else "",
                    value = when {
                        !p.hideAdult -> "sichtbar"
                        !s.adultHidden && s.adultUntil == Long.MAX_VALUE -> "freigeschaltet"
                        !s.adultHidden -> "frei bis " + java.text.SimpleDateFormat("HH:mm", java.util.Locale.GERMANY).format(java.util.Date(s.adultUntil))
                        else -> "ausgeblendet"
                    },
                    icon = Icons.Rounded.VisibilityOff,
                ) { if (s.adultHidden) unlockAdult = true else vm.lockAdult() }
                SettingRow(
                    "Jugendschutz-PIN",
                    "Gilt auf allen Geräten des Kontos",
                    value = if (s.parentalPin != null) "festgelegt" else "keine",
                    icon = Icons.Rounded.Lock,
                ) { pinSetup = true }
                SettingRow(
                    "Kleines Bild beim Zurückgehen",
                    "Live-TV läuft nach Zurück aus dem Player klein mit Ton weiter, während du einen anderen Sender suchst",
                    value = if (mini) "An" else "Aus", icon = Icons.Rounded.Tv,
                ) { mini = !mini; PlayerPrefs.setMini(ctx, mini) }
                if (!isTv) {
                    SettingRow(
                        "Ton bei gesperrtem Bildschirm",
                        "Läuft im Hintergrund weiter – Pause und Umschalten über Sperrbildschirm bzw. Benachrichtigung",
                        value = if (background) "An" else "Aus", icon = Icons.Rounded.Headphones,
                    ) { background = !background; PlayerPrefs.setBackground(ctx, background) }
                    SettingRow(
                        "Kleines Fenster beim Verlassen",
                        "Bild im Bild: Home-Taste bzw. Wischgeste während der Wiedergabe, oder Knopf oben rechts im Player",
                        value = if (pip) "An" else "Aus", icon = Icons.Rounded.PictureInPictureAlt,
                    ) { pip = !pip; PlayerPrefs.setPip(ctx, pip) }
                }
            }
        }

        // ------------------------------------------------ Gerät
        item {
            SectionCard("Gerät") {
                SettingRow("Alle Daten auf diesem Gerät löschen", "Abmelden, Anbieter, Favoriten und Zwischenspeicher entfernen", icon = Icons.Rounded.DeleteForever) {
                    confirmReset = true
                }
                val latest = s.latestBuild
                val installed = BuildConfig.VERSION_CODE
                val store = vm.updateStore
                SettingRow(
                    "StreamDock ${BuildConfig.VERSION_NAME} · installiert: Build $installed",
                    when {
                        store != null -> "Updates kommen über $store · antippen = dort nachsehen"
                        s.account == null -> "Updates kommen über deinen StreamDock-Server (mit Konto)"
                        latest == null -> "Neueste Version: wird geprüft … · antippen = jetzt prüfen"
                        latest > installed -> "Neu: Build $latest verfügbar · antippen = installieren"
                        else -> "Aktuell – neueste Version am Server: Build $latest · antippen = nochmal prüfen"
                    },
                    icon = Icons.Rounded.Info,
                ) { if (store == null || !openStore(ctx)) vm.checkForUpdate() }
            }
        }
    }

    menuFor?.let { pl ->
        val on = pl.id in s.activeIds
        ActionDialog(
            pl.name,
            buildList<Pair<String, () -> Unit>> {
                add((if (on) "Auf diesem Gerät deaktivieren" else "Auf diesem Gerät aktivieren") to { vm.toggleActive(pl) })
                if (!pl.managed) {
                    add("Bearbeiten …" to { editing = pl })
                    add((if (pl.synced) "Löschen (auch im Konto) …" else "Löschen …") to { deleting = pl })
                }
                add("Abo gültig bis …" to { expiryFor = pl })
                if (pl.expiresAt != null) add("Abo-Datum löschen" to { vm.setExpiry(pl, null) { err -> if (err != null) vm.showError(err) } })
            },
        ) { menuFor = null }
    }
    expiryFor?.let { pl ->
        TextInputDialog("Abo gültig bis", "TT.MM.JJJJ, z. B. 31.12.2026", pl.expiresAt?.let { Abo.date(it) } ?: "",
            onDismiss = { expiryFor = null }) { text -> vm.setExpiryText(pl, text) }
    }
    if (adding) PlaylistDialog(null, s, onDismiss = { adding = false }) { cfg, done -> vm.savePlaylist(cfg, done) }
    editing?.let { pl -> PlaylistDialog(pl, s, onDismiss = { editing = null }) { cfg, done -> vm.savePlaylist(cfg, done) } }
    if (login) LoginDialog(vm, onDismiss = { login = false })
    if (showReminders) RemindersDialog(s, vm) { showReminders = false }
    if (languages) LanguageDialog(p, vm) { languages = false }
    if (liveLanguages) LanguageDialog(p, vm, live = true) { liveLanguages = false }
    deviceMenu?.let { d ->
        ActionDialog(
            d.name,
            listOf(
                (if (d.settingsSync == true) "Einstellungs-Abgleich aus" else "Einstellungs-Abgleich an") to { vm.setDeviceSync(d, d.settingsSync != true) },
                "Gerät entfernen (abmelden) …" to { removing = d },
            ),
        ) { deviceMenu = null }
    }
    deleting?.let { pl ->
        ConfirmDialog("„${pl.name}“ löschen?", providerDeleteText(pl), "Löschen", onDismiss = { deleting = null }) { vm.deletePlaylist(pl) }
    }
    removing?.let { d ->
        ConfirmDialog("„${d.name}“ abmelden?", DEVICE_REMOVE_TEXT, "Abmelden", onDismiss = { removing = null }) { vm.removeDevice(d) }
    }
    if (confirmLogout) {
        ConfirmDialog(
            "Abmelden?", "Die Anbieter und Favoriten deines Kontos werden von diesem Gerät entfernt. Am Server bleibt alles erhalten – " +
                "nach erneutem Anmelden ist alles wieder da.", "Abmelden", onDismiss = { confirmLogout = false },
        ) { vm.logout() }
    }
    if (confirmReset) {
        ConfirmDialog(
            "Alles löschen?", "Setzt die App auf diesem Gerät komplett zurück. Daten auf deinem Sync-Server bleiben erhalten.",
            "Alles löschen", onDismiss = { confirmReset = false },
        ) { vm.resetDevice() }
    }
}

/** Seite der App im Play Store öffnen; false = kein Play Store auf dem Gerät. */
private fun openStore(ctx: android.content.Context): Boolean = runCatching {
    ctx.startActivity(
        android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("market://details?id=${ctx.packageName}"))
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}.isSuccess

/** Sprachauswahl für Filme & Serien (Mehrfachauswahl). */
@Composable
private fun LanguageDialog(p: Prefs, vm: AppViewModel, live: Boolean = false, onDismiss: () -> Unit) {
    var chosen by remember { mutableStateOf(if (live) p.liveLanguages else p.languages) }
    var unknown by remember { mutableStateOf(if (live) p.liveUnknownLanguage else p.unknownLanguage) }
    DialogFrame(if (live) "Sprachen bei Live-TV" else "Sprachen bei Filmen & Serien", onDismiss) {
        Hint("Erkannt wird die Sprache an Kategorie oder Titel (z. B. „DE | Action“, „|EN| Drama“). Nichts gewählt = alles anzeigen.")
        Spacer(Modifier.height(8.dp))
        androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 380.dp)) {
            items(Languages.NAMES.entries.toList(), key = { it.key }) { (code, name) ->
                val on = code in chosen
                FocusItem(onClick = { chosen = if (on) chosen - code else chosen + code }) {
                    CheckBox(on)
                    Spacer(Modifier.width(14.dp))
                    Text(name, fontSize = 16.sp)
                }
            }
            item {
                FocusItem(onClick = { unknown = !unknown }) {
                    CheckBox(unknown)
                    Spacer(Modifier.width(14.dp))
                    TwoLines("Ohne erkennbare Sprache", "z. B. Kategorien wie „4K Movies“")
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
            ActionButton("Übernehmen") { onDismiss(); if (live) vm.setLiveLanguages(chosen, unknown) else vm.setLanguages(chosen, unknown) }
            ActionButton("Alle", primary = false) { chosen = emptySet(); unknown = true }
        }
    }
}

@Composable
private fun CheckBox(on: Boolean) {
    Box(
        Modifier.size(22.dp).clip(RoundedCornerShape(6.dp))
            .background(if (on) Palette.Accent else Palette.Background)
            .border(2.dp, if (on) Palette.Accent else Palette.Line, RoundedCornerShape(6.dp)),
        contentAlignment = Alignment.Center,
    ) { if (on) Text("✓", color = Palette.OnAccent, fontSize = 14.sp, fontWeight = FontWeight.Bold) }
}

private fun Quality.label() = when (this) {
    Quality.UHD -> "4K / UHD"
    Quality.FHD -> "Full HD"
    Quality.HD -> "HD"
    Quality.SD -> "SD"
    Quality.UNKNOWN -> "egal"
}

@Suppress("unused")
private val lockIcon = Icons.Rounded.Lock


/** Abo-Ende unter dem Anbieter: rot und fett, wenn es bald abläuft oder abgelaufen ist. */
@Composable
private fun AboLine(pl: PlaylistConfig) {
    val text = Abo.label(pl.expiresAt) ?: return
    val due = Abo.status(pl.expiresAt) != Abo.Status.OK
    Text(text, color = if (due) Palette.Error else Palette.Muted, fontSize = 13.sp, fontWeight = if (due) FontWeight.Bold else FontWeight.Normal)
}
