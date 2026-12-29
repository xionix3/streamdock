package at.streamdock.desktop

import at.streamdock.app.data.Abo
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import at.streamdock.app.data.PlaylistConfig
import at.streamdock.app.ui.DEVICE_REMOVE_TEXT
import at.streamdock.app.ui.providerDeleteText
import at.streamdock.app.ui.AppViewModel
import at.streamdock.app.ui.UiState
import at.streamdock.core.Languages
import at.streamdock.core.MediaKind
import at.streamdock.core.Quality
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(s: UiState, vm: AppViewModel, dir: File, player: PlayerController, onReminders: () -> Unit) {
    var login by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf<PlaylistConfig?>(null) }
    var expiryFor by remember { mutableStateOf<PlaylistConfig?>(null) }
    var add by remember { mutableStateOf(false) }
    var confirmLogout by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<PlaylistConfig?>(null) }
    var removing by remember { mutableStateOf<at.streamdock.app.data.SyncClient.Device?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    var languages by remember { mutableStateOf(false) }
    var unlockAdult by remember { mutableStateOf(false) }
    var pinSetup by remember { mutableStateOf(false) }
    var changePass by remember { mutableStateOf(false) }
    if (changePass) ChangePasswordDialog(vm) { changePass = false }
    var addDevice by remember { mutableStateOf(false) }
    if (addDevice) AddDeviceDialog(vm) { addDevice = false }
    var aboMail by remember { mutableStateOf(false) }
    if (aboMail) s.account?.let { AboMailDialog(vm, it.email) { aboMail = false } }
    if (unlockAdult) UnlockAdultDialog(s, vm) { unlockAdult = false }
    if (pinSetup) PinSetupDialog(s, vm) { pinSetup = false }
    var liveLanguages by remember { mutableStateOf(false) }
    val p = s.prefs

    ScrollColumn(Modifier.widthIn(max = 880.dp)) {
        // ---------------------------------------------------------- Konto
        Card {
            Title("StreamDock-Konto")
            val acc = s.account
            if (acc == null) {
                Hint("Mit deinem eigenen StreamDock-Server sind Anbieter und Favoriten auf allen Geräten gleich.")
                Spacer(Modifier.height(12.dp))
                PrimaryButton("Am Server anmelden", Icons.Rounded.Cloud) { login = true }
            } else {
                Text("${acc.displayName} (${acc.username})", color = Palette.Text, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                Hint(acc.serverUrl + (s.syncStatus?.let { " · $it" } ?: ""))
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PrimaryButton(if (s.syncing) "Gleiche ab …" else "Jetzt abgleichen", Icons.Rounded.CloudSync, enabled = !s.syncing) { vm.syncNow() }
                    SecondaryButton("Gerät hinzufügen", Icons.Rounded.QrCode2) { addDevice = true }
                    SecondaryButton("Passwort ändern", Icons.Rounded.Key) { changePass = true }
                    SecondaryButton("Abmelden", Icons.Rounded.PowerSettingsNew) { confirmLogout = true }
                }
                if (acc.aboMailAvailable) {
                    Spacer(Modifier.height(10.dp))
                    ListRow(
                        onClick = { aboMail = true },
                        menu = if (acc.aboMail) listOf("E-Mail-Adresse ändern" to { aboMail = true }) else emptyList(),
                    ) {
                        Explained(
                            "Vor Abo-Ablauf per Mail erinnern",
                            if (acc.aboMail) "an ${acc.email}" else "aus – dein Server schickt dir rechtzeitig eine Mail",
                            Modifier.weight(1f),
                        )
                        Switch(checked = acc.aboMail, onCheckedChange = { on ->
                            if (on && acc.email.isBlank()) aboMail = true
                            else vm.setAboMail(acc.email, on) { e -> if (e != null) vm.showError(e) }
                        })
                    }
                }
            }
        }

        // ---------------------------------------------------------- Abgleich der Einstellungen
        if (s.account != null) Card {
            Title("Einstellungen abgleichen")
            Hint("Geräte mit Abgleich haben dieselben Einstellungen (Inhalte, Sprachen, Qualität, Aktualisierung …) – die zuletzt gemachte Änderung gilt. Welche Anbieter aktiv sind, bleibt pro Gerät.")
            Spacer(Modifier.height(8.dp))
            s.devices.forEach { d ->
                val on = if (d.current) s.deviceSync == true else d.settingsSync == true
                val seen = if (d.lastSeen > 0) SimpleDateFormat("dd.MM. HH:mm", Locale.GERMANY).format(Date(d.lastSeen * 1000)) else "–"
                ListRow(
                    onClick = { vm.setDeviceSync(d, !on) },
                    menu = listOf(if (d.current) "Abmelden …" to { confirmLogout = true } else "Gerät entfernen (abmelden) …" to { removing = d }),
                ) {
                    Explained(
                        d.name + if (d.current) " (dieses Gerät)" else "",
                        when {
                            d.current -> if (on) "Abgleich an" else "nur lokal"
                            d.settingsSync == null -> "noch nicht entschieden · zuletzt $seen"
                            else -> (if (on) "Abgleich an" else "nur lokal") + " · zuletzt $seen"
                        },
                        Modifier.weight(1f),
                    )
                    Switch(checked = on, onCheckedChange = { vm.setDeviceSync(d, it) })
                }
            }
        }

        // ---------------------------------------------------------- Anbieter
        Card {
            Title("Anbieter auf diesem Gerät")
            Hint("Häkchen = wird geladen. Mehrere gleichzeitig möglich – Favoriten nehmen dann automatisch eine andere Quelle, wenn ein Sender ausfällt.")
            Spacer(Modifier.height(10.dp))
            s.playlists.forEach { pl ->
                val on = pl.id in s.activeIds
                ListRow(
                    onClick = { vm.toggleActive(pl) },
                    menu = (if (pl.managed) emptyList() else listOf(
                        "Bearbeiten …" to { edit = pl },
                        "Löschen …" to { deleting = pl },
                    )) + listOfNotNull(
                        "Abo gültig bis …" to { expiryFor = pl },
                        if (pl.expiresAt != null) ("Abo-Datum löschen" to { vm.setExpiry(pl, null) { err -> if (err != null) vm.showError(err) } }) else null,
                    ),
                ) {
                    Checkbox(checked = on, onCheckedChange = { vm.toggleActive(pl) })
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Explained(pl.name, pl.subtitle + (if (s.account != null && !pl.synced) " · nur auf diesem Gerät" else "") +
                            lastRefreshText(vm, s, pl), Modifier.fillMaxWidth())
                        AboLine(pl)
                    }
                    when {
                        pl.managed -> Badge("verwaltet", Palette.Accent)
                        pl.synced -> Badge("Konto", Palette.Ok)
                    }
                }
            }
            if (s.account?.canAddSources != false) {
                Spacer(Modifier.height(8.dp))
                SecondaryButton("Anbieter hinzufügen", Icons.Rounded.Add) { add = true }
            }
        }

        // ---------------------------------------------------------- Inhalte
        Card {
            Title("Inhalte auf diesem Gerät")
            Hint("Weniger laden = schnellerer Start. Ausgeschaltete Bereiche verschwinden aus dem Menü.")
            Spacer(Modifier.height(6.dp))
            SwitchRow("Live-TV", p.loadLive) { vm.setLoad(MediaKind.LIVE, it) }
            SwitchRow("Filme", p.loadMovies) { vm.setLoad(MediaKind.MOVIE, it) }
            SwitchRow("Serien", p.loadSeries) { vm.setLoad(MediaKind.SERIES, it) }
            Spacer(Modifier.height(6.dp))
            ListRow(onClick = { liveLanguages = true }) {
                Explained(
                    "Sprachen bei Live-TV",
                    if (p.liveLanguages.isEmpty()) "Alle Sprachen" else p.liveLanguages.mapNotNull { Languages.NAMES[it] }.joinToString(", "),
                    Modifier.weight(1f),
                )
            }
            ListRow(onClick = { languages = true }) {
                Explained(
                    "Sprachen bei Filmen & Serien",
                    if (p.languages.isEmpty()) "Alle Sprachen" else p.languages.mapNotNull { Languages.NAMES[it] }.joinToString(", "),
                    Modifier.weight(1f),
                )
            }
            // Jugendschutz: Ausblenden geht immer, Zeigen mit PIN (wahlweise nur für eine Zeit lang)
            ListRow(onClick = { if (s.adultHidden) unlockAdult = true else vm.lockAdult() }) {
                Explained(
                    "Erwachsenen-Inhalte",
                    "Erwachsenen-Kategorien und als „Erwachsene“ markierte Favoriten-Gruppen · " + when {
                        !p.hideAdult -> "sichtbar (klicken = ausblenden)"
                        !s.adultHidden && s.adultUntil == Long.MAX_VALUE -> "auf diesem Gerät freigeschaltet (klicken = sperren)"
                        !s.adultHidden -> "freigeschaltet bis " +
                            java.text.SimpleDateFormat("HH:mm", java.util.Locale.GERMANY).format(java.util.Date(s.adultUntil)) + " (klicken = sperren)"
                        else -> "ausgeblendet (klicken = freischalten)"
                    },
                    Modifier.weight(1f),
                )
                Switch(checked = !s.adultHidden, onCheckedChange = { if (it) unlockAdult = true else vm.lockAdult() })
            }
            ListRow(onClick = { pinSetup = true }) {
                Explained("Jugendschutz-PIN", if (s.parentalPin != null) "festgelegt – gilt auf allen Geräten des Kontos" else "keine – jeder kann Erwachsenen-Inhalte zeigen", Modifier.weight(1f))
            }
        }

        // ---------------------------------------------------------- Favoriten
        Card {
            Title("Favoriten")
            SwitchRow("Österreich & Deutschland automatisch ergänzen", p.autoPreset, "ORF, ServusTV, ARD/ZDF, Private, Sky, DAZN …") { vm.setAutoPreset(it) }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SecondaryButton("AT/DE-Paket jetzt einrichten", Icons.Rounded.AutoAwesome) { vm.setupDachPreset() }
                SecondaryButton("Erinnerungen (${s.reminders.size})", Icons.Rounded.Notifications) { onReminders() }
            }
        }

        // ---------------------------------------------------------- Wiedergabe
        Card {
            Title("Wiedergabe")
            Label("Bevorzugte Qualität, wenn ein Sender mehrfach vorkommt")
            FlowRow {
                listOf(Quality.UHD to "4K", Quality.FHD to "Full HD", Quality.HD to "HD", Quality.SD to "SD").forEach { (q, t) ->
                    Chip(t, p.quality == q) { vm.setQuality(q) }
                }
            }
            Label("Live-Format")
            FlowRow {
                Chip("MPEG-TS (empfohlen)", p.liveFormat == "ts") { vm.setLiveFormat("ts") }
                Chip("HLS (m3u8)", p.liveFormat == "m3u8") { vm.setLiveFormat("m3u8") }
            }
            Label("Senderlisten vom Anbieter neu laden")
            FlowRow {
                listOf(6, 12, 24, 48).forEach { h -> Chip("alle $h h", p.refreshHours == h) { vm.setRefreshHours(h) } }
            }
            SwitchRow(
                "Kleines Bild beim Zurückgehen", player.miniOnBack,
                "Live-TV läuft nach Zurück aus dem Player unten klein mit Ton weiter, während du einen anderen Sender suchst",
            ) { player.changeMiniOnBack(it) }
            Spacer(Modifier.height(6.dp))
            Hint("Engine: ${MpvLib.versionText}" + (MpvLib.error?.let { " – $it" } ?: ""))
        }

        // ---------------------------------------------------------- Gerät
        Card {
            Title("Dieses Gerät")
            Hint("Daten: ${dir.absolutePath}")
            val latest = s.latestBuild
            val installed = vm.installedBuild
            Hint("Version: ${System.getProperty("jpackage.app-version") ?: "Entwicklung"}" +
                (if (installed > 0) " · installiert: Build $installed" else "") +
                when {
                    latest == null -> ""
                    latest > installed && installed > 0 -> " · neu: Build $latest verfügbar"
                    else -> " · neueste am Server: Build $latest"
                })
            Spacer(Modifier.height(6.dp))
            vm.updateStore?.let { Hint("Updates kommen über $it.") }
                ?: SecondaryButton("Nach Update suchen", Icons.Rounded.Refresh) { vm.checkForUpdate() }
            Spacer(Modifier.height(10.dp))
            SecondaryButton("Alles zurücksetzen", Icons.Rounded.DeleteForever, danger = true) { confirmReset = true }
        }
    }

    if (login) LoginDialog(vm) { login = false }
    if (add) ProviderDialog(null, vm) { add = false }
    expiryFor?.let { pl ->
        TextInputDialog("Abo gültig bis", "TT.MM.JJJJ, z. B. 31.12.2026", pl.expiresAt?.let { Abo.date(it) } ?: "", onDismiss = { expiryFor = null }) { text ->
            vm.setExpiryText(pl, text)
        }
    }
    edit?.let { ProviderDialog(it, vm) { edit = null } }
    if (languages) LanguageDialog(s, vm) { languages = false }
    if (liveLanguages) LanguageDialog(s, vm, live = true) { liveLanguages = false }
    deleting?.let { pl ->
        ConfirmDialog("„${pl.name}“ löschen?", providerDeleteText(pl), "Löschen", { deleting = null }) { vm.deletePlaylist(pl) }
    }
    removing?.let { d ->
        ConfirmDialog("„${d.name}“ abmelden?", DEVICE_REMOVE_TEXT, "Abmelden", { removing = null }) { vm.removeDevice(d) }
    }
    if (confirmLogout) ConfirmDialog(
        "Abmelden?", "Anbieter und Favoriten des Kontos verschwinden von diesem Gerät (am Server bleiben sie).",
        "Abmelden", { confirmLogout = false },
    ) { vm.logout() }
    if (confirmReset) ConfirmDialog(
        "Alles zurücksetzen?", "Löscht alle Anbieter, Favoriten und Einstellungen auf diesem Gerät.",
        "Zurücksetzen", { confirmReset = false },
    ) { vm.resetDevice() }
}

private fun lastRefreshText(vm: AppViewModel, s: UiState, p: PlaylistConfig): String {
    if (p.id !in s.activeIds || s.lastRefresh == 0L) return ""
    return " · geladen " + SimpleDateFormat("dd.MM. HH:mm", Locale.GERMANY).format(Date(s.lastRefresh))
}

@Composable
private fun Title(text: String) = Text(text, color = Palette.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 6.dp))

@Composable
private fun Label(text: String) = Text(text, color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp, bottom = 6.dp))

@Composable
private fun SwitchRow(title: String, on: Boolean, sub: String? = null, onChange: (Boolean) -> Unit) {
    ListRow(onClick = { onChange(!on) }) {
        Explained(title, sub, Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = onChange)
    }
}

@Composable
fun ConfirmDialog(title: String, text: String, action: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    SimpleDialog(title, onDismiss, confirm = { TextButton(onClick = { onDismiss(); onConfirm() }) { Text(action, color = Palette.Error) } }) {
        Hint(text)
    }
}

@Composable
fun LoginDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    var server by remember { mutableStateOf(vm.lastServerUrl) }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var qr by remember { mutableStateOf(false) }
    if (qr) { PairQrDialog(vm, onDismiss = { qr = false }, onDone = onDismiss); return }
    SimpleDialog(
        "Am StreamDock-Server anmelden", onDismiss,
        confirm = {
            TextButton(enabled = !busy && server.isNotBlank() && user.isNotBlank(), onClick = {
                busy = true; error = null
                vm.login(server.trim(), user.trim(), pass) { err ->
                    busy = false
                    if (err == null) onDismiss() else error = err
                }
            }) { Text(if (busy) "Melde an …" else "Anmelden") }
        },
    ) {
        SecondaryButton("Mit Handy anmelden (QR-Code) – nichts eintippen", Icons.Rounded.QrCode2) { qr = true }
        Spacer(Modifier.height(10.dp))
        Field(server, { server = it }, "Server-Adresse", placeholder = "https://sync.example.at")
        Field(user, { user = it }, "Benutzername")
        Field(pass, { pass = it }, "Passwort", password = true)
        error?.let { Hint(it, color = Palette.Error) }
    }
}

@Composable
fun ProviderDialog(existing: PlaylistConfig?, vm: AppViewModel, onDismiss: () -> Unit) {
    var type by remember { mutableStateOf(existing?.type ?: PlaylistConfig.Type.XTREAM) }
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var server by remember { mutableStateOf(existing?.server ?: "") }
    var user by remember { mutableStateOf(existing?.username ?: "") }
    var pass by remember { mutableStateOf(existing?.password ?: "") }
    var url by remember { mutableStateOf(existing?.m3uUrl ?: "") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun build(): PlaylistConfig {
        val id = existing?.id ?: AppViewModel.newId()
        val n = name.trim().ifEmpty { "Mein Anbieter" }
        return if (type == PlaylistConfig.Type.M3U) PlaylistConfig.fromM3uLink(id, n, url).copy(synced = existing?.synced == true)
        else PlaylistConfig(id, n, PlaylistConfig.Type.XTREAM, server.trim(), user.trim(), pass, synced = existing?.synced == true)
    }

    SimpleDialog(
        if (existing == null) "Anbieter hinzufügen" else "Anbieter bearbeiten", onDismiss,
        confirm = {
            TextButton(enabled = !busy, onClick = {
                busy = true; error = null
                vm.savePlaylist(build()) { err -> busy = false; if (err == null) onDismiss() else error = err }
            }) { Text(if (busy) "Speichere …" else "Speichern") }
        },
    ) {
        Row {
            Chip("Xtream Codes", type == PlaylistConfig.Type.XTREAM) { type = PlaylistConfig.Type.XTREAM }
            Chip("M3U-Link", type == PlaylistConfig.Type.M3U) { type = PlaylistConfig.Type.M3U }
        }
        Spacer(Modifier.height(8.dp))
        Field(name, { name = it }, "Name")
        if (type == PlaylistConfig.Type.XTREAM) {
            Field(server, { v ->
                // Kompletten Link eingefügt? -> zerlegen
                val parsed = PlaylistConfig.fromM3uLink("x", "x", v)
                if (parsed.type == PlaylistConfig.Type.XTREAM && v.contains("get.php")) {
                    server = parsed.server; user = parsed.username; pass = parsed.password
                } else server = v
            }, "Server", placeholder = "http://anbieter.tv:8080 – oder kompletten Link einfügen")
            Field(user, { user = it }, "Benutzername")
            Field(pass, { pass = it }, "Passwort", password = true)
        } else {
            Field(url, { url = it }, "M3U-Link", placeholder = "http://…/get.php?username=…&password=…")
            Hint("Xtream-Links (get.php) werden automatisch erkannt – dann gibt es auch Filme, Serien und Programm.")
        }
        error?.let { Spacer(Modifier.height(6.dp)); Hint(it, color = Palette.Error) }
    }
}

@Composable
private fun LanguageDialog(s: UiState, vm: AppViewModel, live: Boolean = false, onDismiss: () -> Unit) {
    var chosen by remember { mutableStateOf(if (live) s.prefs.liveLanguages else s.prefs.languages) }
    var unknown by remember { mutableStateOf(if (live) s.prefs.liveUnknownLanguage else s.prefs.unknownLanguage) }
    SimpleDialog(
        if (live) "Sprachen bei Live-TV" else "Sprachen bei Filmen & Serien", onDismiss,
        confirm = { TextButton(onClick = { onDismiss(); if (live) vm.setLiveLanguages(chosen, unknown) else vm.setLanguages(chosen, unknown) }) { Text("Übernehmen") } },
    ) {
        Hint("Erkannt an Kategorie oder Titel (z. B. „DE | Action“). Nichts gewählt = alles anzeigen.")
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.heightIn(max = 380.dp)) {
            items(Languages.NAMES.entries.toList(), key = { it.key }) { (code, name) ->
                val on = code in chosen
                ListRow(onClick = { chosen = if (on) chosen - code else chosen + code }) {
                    Checkbox(checked = on, onCheckedChange = { chosen = if (on) chosen - code else chosen + code })
                    Spacer(Modifier.width(8.dp))
                    Text(name, color = Palette.Text, fontSize = 15.sp)
                }
            }
            item {
                ListRow(onClick = { unknown = !unknown }) {
                    Checkbox(checked = unknown, onCheckedChange = { unknown = it })
                    Spacer(Modifier.width(8.dp))
                    Explained("Ohne erkennbare Sprache", "z. B. Kategorien wie „4K Movies“", Modifier.weight(1f))
                }
            }
        }
        TextButton(onClick = { chosen = emptySet(); unknown = true }) { Text("Alle anzeigen") }
    }
}

/** Eigenes Konto-Passwort ändern (das erste Passwort erzeugt die Verwaltung). */
@Composable
private fun ChangePasswordDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    var old by remember { mutableStateOf("") }
    var new1 by remember { mutableStateOf("") }
    var new2 by remember { mutableStateOf("") }
    var logoutOthers by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf(false) }
    if (done) {
        SimpleDialog("Passwort geändert", onDismiss) {
            Hint(if (logoutOthers) "Die anderen Geräte sind abgemeldet." else "Andere Geräte bleiben angemeldet.")
        }
        return
    }
    SimpleDialog(
        "Passwort ändern", onDismiss,
        confirm = {
            TextButton(enabled = !busy, onClick = {
                error = when {
                    old.isEmpty() -> "Bitte das bisherige Passwort eingeben"
                    new1.length < 6 -> "Das neue Passwort braucht mindestens 6 Zeichen"
                    new1 != new2 -> "Die beiden Eingaben stimmen nicht überein"
                    else -> null
                }
                if (error == null) {
                    busy = true
                    vm.changePassword(old, new1, logoutOthers) { e ->
                        busy = false
                        if (e == null) done = true else error = e
                    }
                }
            }) { Text(if (busy) "Speichere …" else "Speichern") }
        },
    ) {
        Hint("Gilt für die Anmeldung auf allen Geräten. Vergessen? Die Verwaltung kann es zurücksetzen.")
        Spacer(Modifier.height(10.dp))
        Field(old, { old = it }, "Bisheriges Passwort", password = true)
        Field(new1, { new1 = it }, "Neues Passwort (mind. 6 Zeichen)", password = true)
        Field(new2, { new2 = it }, "Neues Passwort wiederholen", password = true)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = logoutOthers, onCheckedChange = { logoutOthers = it })
            Text("Andere Geräte abmelden", color = Palette.Text, fontSize = 14.sp)
        }
        error?.let { Text(it, color = Palette.Error, fontSize = 13.sp) }
    }
}

/** E-Mail für die Abo-Erinnerung eintragen und einschalten (verschickt der Sync-Server). */
@Composable
private fun AboMailDialog(vm: AppViewModel, initial: String, onDismiss: () -> Unit) {
    var email by remember { mutableStateOf(initial) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    SimpleDialog(
        "Erinnerung per Mail", onDismiss,
        confirm = {
            TextButton(enabled = !busy, onClick = {
                busy = true
                vm.setAboMail(email, true) { e ->
                    busy = false
                    if (e == null) onDismiss() else error = e
                }
            }) { Text(if (busy) "Speichere …" else "Einschalten") }
        },
    ) {
        Hint("Dein StreamDock-Server schickt dir eine Mail, bevor dein Abo abläuft – und eine, wenn es abgelaufen ist.")
        Spacer(Modifier.height(10.dp))
        Field(email, { email = it }, "Deine E-Mail-Adresse")
        error?.let { Text(it, color = Palette.Error, fontSize = 13.sp) }
    }
}

/** Abo-Ende unter dem Anbieter: rot und fett, wenn es bald abläuft oder abgelaufen ist. */
@Composable
fun AboLine(pl: PlaylistConfig) {
    val text = Abo.label(pl.expiresAt) ?: return
    val due = Abo.status(pl.expiresAt) != Abo.Status.OK
    Text(text, color = if (due) Palette.Error else Palette.Muted, fontSize = 12.sp, fontWeight = if (due) FontWeight.Bold else FontWeight.Normal)
}

/** Eintrag mit Erklärung: Sie darf umbrechen, am schmalen Bildschirm wäre sie sonst abgeschnitten. */
@Composable
private fun Explained(title: String, sub: String?, modifier: Modifier = Modifier) = TwoLines(title, sub, modifier, lines = 4)
