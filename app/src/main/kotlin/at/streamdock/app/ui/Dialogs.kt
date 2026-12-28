@file:OptIn(ExperimentalTvMaterial3Api::class)

package at.streamdock.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import at.streamdock.app.data.PlaylistConfig
import kotlinx.coroutines.delay
import androidx.compose.material3.Text as M3Text

@Composable
fun DialogFrame(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.padding(16.dp).widthIn(min = 300.dp, max = 560.dp).clip(RoundedCornerShape(20.dp)).background(Palette.Panel)
                .border(1.dp, Palette.Line, RoundedCornerShape(20.dp)).verticalScroll(rememberScrollState()).padding(22.dp),
        ) {
            Text(title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Palette.Text)
            Spacer(Modifier.height(14.dp))
            content()
        }
    }
}

/** Kontextmenü (lange tippen / lange OK). */
@Composable
fun ActionDialog(title: String, actions: List<Pair<String, () -> Unit>>, onDismiss: () -> Unit) {
    DialogFrame(title, onDismiss) {
        val first = remember { FocusRequester() }
        LazyColumn(Modifier.heightIn(max = 460.dp)) {
            itemsIndexed(actions) { i, (label, action) ->
                FocusItem(
                    onClick = { action(); onDismiss() },
                    modifier = if (i == 0) Modifier.focusRequester(first) else Modifier,
                ) { Text(label, fontSize = 16.sp) }
            }
        }
        LaunchedEffect(Unit) { delay(80); runCatching { first.requestFocus() } }
    }
}

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, danger: Boolean = true, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    DialogFrame(title, onDismiss) {
        // Fernbedienung: gleich auf dem Knopf, bei dem ein zweiter schneller Druck auf OK nichts anrichtet
        val fr = remember { FocusRequester() }
        Hint(text)
        Spacer(Modifier.height(20.dp))
        Buttons {
            ActionButton(confirm, if (danger) Modifier else Modifier.focusRequester(fr), primary = !danger, danger = danger) { onDismiss(); onConfirm() }
            ActionButton("Abbrechen", if (danger) Modifier.focusRequester(fr) else Modifier, primary = false, onClick = onDismiss)
        }
        LaunchedEffect(Unit) { delay(80); runCatching { fr.requestFocus() } }
    }
}

@Composable
fun TextInputDialog(
    title: String,
    label: String,
    initial: String = "",
    confirm: String = "OK",
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var value by remember { mutableStateOf(initial) }
    DialogFrame(title, onDismiss) {
        val fr = remember { FocusRequester() }
        Field(label, value, modifier = Modifier.focusRequester(fr), ime = ImeAction.Done) { value = it }
        Spacer(Modifier.height(16.dp))
        Buttons {
            ActionButton(confirm) { onDismiss(); onConfirm(value) }
            ActionButton("Abbrechen", primary = false, onClick = onDismiss)
        }
        LaunchedEffect(Unit) { delay(80); runCatching { fr.requestFocus() } }
    }
}

@Composable
fun ChooseGroupDialog(title: String, groups: List<String>, onDismiss: () -> Unit, onChoose: (String) -> Unit) {
    var creating by remember { mutableStateOf(false) }
    if (creating) {
        TextInputDialog("Neue Gruppe", "Name der Gruppe", onDismiss = { creating = false; onDismiss() }) { name ->
            if (name.isNotBlank()) onChoose(name.trim())
        }
        return
    }
    ActionDialog(
        title,
        groups.map { g -> g to { onChoose(g) } } + ("+ Neue Gruppe …" to { creating = true }),
        onDismiss = { if (!creating) onDismiss() },
    )
}

/** Anbieter (Xtream oder M3U) anlegen/bearbeiten. [onSave] meldet null (ok) oder eine Fehlermeldung zurück. */
@Composable
fun PlaylistDialog(
    existing: PlaylistConfig?,
    s: UiState?,
    onDismiss: () -> Unit,
    onSave: (PlaylistConfig, (String?) -> Unit) -> Unit,
) {
    var type by remember { mutableStateOf(existing?.type ?: PlaylistConfig.Type.XTREAM) }
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var server by remember { mutableStateOf(existing?.server ?: "") }
    var user by remember { mutableStateOf(existing?.username ?: "") }
    var pass by remember { mutableStateOf(existing?.password ?: "") }
    var url by remember { mutableStateOf(existing?.m3uUrl ?: "") }
    var showPass by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    DialogFrame(if (existing == null) "Anbieter hinzufügen" else "Anbieter bearbeiten", onDismiss) {
        Row {
            FocusChip("Xtream Codes", type == PlaylistConfig.Type.XTREAM) { type = PlaylistConfig.Type.XTREAM }
            FocusChip("M3U-Link", type == PlaylistConfig.Type.M3U) { type = PlaylistConfig.Type.M3U }
        }
        Spacer(Modifier.height(8.dp))
        Field("Name (z. B. Mein Anbieter)", name) { name = it }
        if (type == PlaylistConfig.Type.XTREAM) {
            Field("Server – oder kompletten Xtream-Link einfügen", server, keyboard = KeyboardType.Uri) { v ->
                // Kompletten Link eingefügt? Dann Felder automatisch füllen
                val p = PlaylistConfig.fromM3uLink("x", "", v)
                if (p.type == PlaylistConfig.Type.XTREAM && v.contains("get.php")) {
                    server = p.server; user = p.username; pass = p.password
                } else server = v
            }
            Field("Benutzername", user) { user = it }
            Field("Passwort", pass, keyboard = KeyboardType.Password, hidden = !showPass,
                trailing = { IconAction(if (showPass) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, if (showPass) "Passwort verbergen" else "Passwort anzeigen",
                onClick = { showPass = !showPass }) }) { pass = it }
        } else {
            Field("M3U-Link", url, keyboard = KeyboardType.Uri) { url = it }
            Hint("Ein Xtream-Link (…/get.php?username=…) wird automatisch als Xtream-Zugang erkannt.")
        }
        val acc = s?.account
        if (existing == null && acc != null) {
            Spacer(Modifier.height(8.dp))
            Hint(
                if (acc.canAddSources) "Wird in deinem Konto gespeichert und ist auf allen Geräten verfügbar."
                else "Dein Konto erlaubt keine eigenen Anbieter – er wird nur auf diesem Gerät gespeichert.",
            )
        }
        error?.let { Spacer(Modifier.height(10.dp)); Hint(it, color = Palette.Error) }
        Spacer(Modifier.height(18.dp))
        Buttons {
            ActionButton(if (busy) "Speichere …" else "Speichern & laden") {
                if (busy) return@ActionButton
                val id = existing?.id ?: AppViewModel.newId()
                val n = name.trim().ifEmpty { "Mein Anbieter" }
                val cfg = if (type == PlaylistConfig.Type.M3U) PlaylistConfig.fromM3uLink(id, n, url)
                else PlaylistConfig(id, n, PlaylistConfig.Type.XTREAM, server.trim(), user.trim(), pass.trim())
                val base = existing?.let { cfg.copy(synced = it.synced, managed = it.managed) } ?: cfg
                busy = true; error = null
                onSave(base) { err -> busy = false; if (err == null) onDismiss() else error = err }
            }
            ActionButton("Abbrechen", primary = false, onClick = onDismiss)
        }
    }
}

/** Anmeldung am eigenen StreamDock-Sync-Server. */
@Composable
fun LoginDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    var server by remember { mutableStateOf(vm.lastServerUrl) }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var showPass by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var qr by remember { mutableStateOf(false) }
    if (qr) { PairQrDialog(vm, onDismiss = { qr = false }, onDone = onDismiss); return }
    DialogFrame("Mit StreamDock-Konto anmelden", onDismiss) {
        Hint("Anbieter und Favoriten kommen dann automatisch vom Sync-Server – auf jedem Gerät gleich.")
        Spacer(Modifier.height(12.dp))
        ActionButton("Mit Handy anmelden (QR-Code) – nichts eintippen") { qr = true }
        Spacer(Modifier.height(14.dp))
        Hint("Oder selbst eingeben:")
        Spacer(Modifier.height(4.dp))
        Field("Server-Adresse (z. B. http://192.168.1.50:8787)", server, keyboard = KeyboardType.Uri) { server = it }
        Field("Benutzername", user) { user = it }
        Field("Passwort", pass, keyboard = KeyboardType.Password, hidden = !showPass, ime = ImeAction.Done,
            trailing = { IconAction(if (showPass) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, if (showPass) "Passwort verbergen" else "Passwort anzeigen",
                onClick = { showPass = !showPass }) }) { pass = it }
        error?.let { Spacer(Modifier.height(10.dp)); Hint(it, color = Palette.Error) }
        Spacer(Modifier.height(18.dp))
        Buttons {
            ActionButton(if (busy) "Melde an …" else "Anmelden") {
                if (busy || server.isBlank() || user.isBlank() || pass.isEmpty()) return@ActionButton
                busy = true; error = null
                vm.login(server, user, pass) { err -> busy = false; if (err == null) onDismiss() else error = err }
            }
            ActionButton("Abbrechen", primary = false, onClick = onDismiss)
        }
    }
}

@Composable
fun Field(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    keyboard: KeyboardType = KeyboardType.Text,
    hidden: Boolean = false,
    ime: ImeAction = ImeAction.Next,
    trailing: (@Composable () -> Unit)? = null,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value, onValueChange = onChange, singleLine = true,
        label = { M3Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = ime),
        visualTransformation = if (hidden) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon = trailing,
        shape = RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Palette.Accent, unfocusedBorderColor = Palette.Line,
            focusedLabelColor = Palette.Accent, cursorColor = Palette.Accent,
            focusedTextColor = Palette.Text, unfocusedTextColor = Palette.Text,
        ),
        modifier = modifier.fillMaxWidth().padding(vertical = 4.dp).dpadLeavesField(),
    )
}

// ================================================================ Jugendschutz

/** Wie lange Erwachsenen-Inhalte nach der PIN frei bleiben (null = dauerhaft, d. h. Ausblenden aus). */
val UNLOCK_TIMES: List<Pair<String, Long?>> = listOf(
    "1 Stunde" to 3_600_000L,
    "4 Stunden" to 4 * 3_600_000L,
    "24 Stunden" to 24 * 3_600_000L,
    "Dauerhaft auf diesem Gerät (bis wieder gesperrt)" to null,
)

/** Erwachsenen-Inhalte (Kategorien und Erwachsenen-Gruppen) freischalten – mit PIN, falls festgelegt. */
@Composable
fun UnlockAdultDialog(s: UiState, vm: AppViewModel, onDismiss: () -> Unit) {
    var pin by remember { mutableStateOf("") }
    var choice by remember { mutableStateOf(0) }
    DialogFrame("Erwachsenen-Inhalte freischalten", onDismiss) {
        val fr = remember { FocusRequester() }
        if (s.parentalPin != null) {
            Field("PIN", pin, modifier = Modifier.focusRequester(fr), keyboard = KeyboardType.NumberPassword, hidden = true, ime = ImeAction.Done) {
                pin = it.filter(Char::isDigit).take(8)
            }
            LaunchedEffect(Unit) { delay(80); runCatching { fr.requestFocus() } }
        } else {
            Hint("Ohne PIN kann jeder freischalten – eine PIN legst du unter Einstellungen → Jugendschutz-PIN fest.")
        }
        Spacer(Modifier.height(12.dp))
        Hint("Wie lange auf diesem Gerät?")
        UNLOCK_TIMES.forEachIndexed { i, (label, _) ->
            FocusItem(onClick = { choice = i }, selected = choice == i) { Text(label, fontSize = 16.sp) }
        }
        Spacer(Modifier.height(16.dp))
        Buttons {
            ActionButton("Freischalten") { if (vm.unlockAdult(pin, UNLOCK_TIMES[choice].second)) onDismiss() else pin = "" }
            ActionButton("Abbrechen", primary = false, onClick = onDismiss)
        }
    }
}

/** PIN abfragen; [onPin] gibt true zurück, wenn sie gestimmt hat (dann schließt der Dialog). */
@Composable
fun PinDialog(title: String, text: String? = null, onDismiss: () -> Unit, onPin: (String) -> Boolean) {
    var pin by remember { mutableStateOf("") }
    DialogFrame(title, onDismiss) {
        val fr = remember { FocusRequester() }
        text?.let { Hint(it); Spacer(Modifier.height(8.dp)) }
        Field("PIN", pin, modifier = Modifier.focusRequester(fr), keyboard = KeyboardType.NumberPassword, hidden = true, ime = ImeAction.Done) {
            pin = it.filter(Char::isDigit).take(8)
        }
        Spacer(Modifier.height(16.dp))
        Buttons {
            ActionButton("OK") { if (onPin(pin)) onDismiss() else pin = "" }
            ActionButton("Abbrechen", primary = false, onClick = onDismiss)
        }
        LaunchedEffect(Unit) { delay(80); runCatching { fr.requestFocus() } }
    }
}

/** Jugendschutz-PIN festlegen, ändern oder entfernen (gilt für das ganze Konto). */
@Composable
fun PinSetupDialog(s: UiState, vm: AppViewModel, onDismiss: () -> Unit) {
    val has = s.parentalPin != null
    var old by remember { mutableStateOf("") }
    var new1 by remember { mutableStateOf("") }
    var new2 by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    fun digits(v: String) = v.filter(Char::isDigit).take(8)
    DialogFrame(if (has) "Jugendschutz-PIN ändern" else "Jugendschutz-PIN festlegen", onDismiss) {
        Hint(
            "Mit PIN sind Erwachsenen-Kategorien und als „Erwachsene“ markierte Favoriten-Gruppen nur nach Eingabe sichtbar – " +
                "wahlweise für eine Zeit lang. Die PIN gilt auf allen Geräten des Kontos.",
        )
        Spacer(Modifier.height(10.dp))
        if (has) Field("Bisherige PIN", old, keyboard = KeyboardType.NumberPassword, hidden = true) { old = digits(it) }
        Field(if (has) "Neue PIN (4–8 Ziffern)" else "PIN (4–8 Ziffern)", new1, keyboard = KeyboardType.NumberPassword, hidden = true) { new1 = digits(it) }
        Field("PIN wiederholen", new2, keyboard = KeyboardType.NumberPassword, hidden = true, ime = ImeAction.Done) { new2 = digits(it) }
        error?.let { Text(it, color = Palette.Error, fontSize = 14.sp) }
        Spacer(Modifier.height(16.dp))
        Buttons {
            ActionButton("Speichern") {
                error = when {
                    new1.length < 4 -> "Die PIN braucht 4 bis 8 Ziffern"
                    new1 != new2 -> "Die beiden Eingaben stimmen nicht überein"
                    !vm.setPin(old.takeIf { has }, new1) -> "Bisherige PIN stimmt nicht"
                    else -> null
                }
                if (error == null) onDismiss()
            }
            if (has) ActionButton("PIN entfernen", primary = false, danger = true) {
                if (vm.setPin(old, null)) onDismiss() else error = "Zum Entfernen die bisherige PIN eingeben"
            }
            ActionButton("Abbrechen", primary = false, onClick = onDismiss)
        }
    }
}

/** Eigenes Konto-Passwort ändern (das erste Passwort erzeugt die Verwaltung). */
@Composable
fun ChangePasswordDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    var old by remember { mutableStateOf("") }
    var new1 by remember { mutableStateOf("") }
    var new2 by remember { mutableStateOf("") }
    var logoutOthers by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf(false) }
    DialogFrame("Passwort ändern", onDismiss) {
        if (done) {
            Hint("Passwort geändert." + if (logoutOthers) " Die anderen Geräte sind abgemeldet." else " Andere Geräte bleiben angemeldet.")
            Spacer(Modifier.height(16.dp))
            ActionButton("Fertig", onClick = onDismiss)
            return@DialogFrame
        }
        Hint("Gilt für die Anmeldung auf allen Geräten. Vergessen? Die Verwaltung kann es zurücksetzen.")
        Spacer(Modifier.height(10.dp))
        Field("Bisheriges Passwort", old, hidden = true) { old = it }
        Field("Neues Passwort (mind. 6 Zeichen)", new1, hidden = true) { new1 = it }
        Field("Neues Passwort wiederholen", new2, hidden = true, ime = ImeAction.Done) { new2 = it }
        FocusItem(onClick = { logoutOthers = !logoutOthers }, selected = logoutOthers) {
            Text((if (logoutOthers) "✓ " else "") + "Andere Geräte abmelden", fontSize = 16.sp)
        }
        error?.let { Text(it, color = Palette.Error, fontSize = 14.sp) }
        Spacer(Modifier.height(16.dp))
        Buttons {
            ActionButton(if (busy) "Speichere …" else "Speichern") {
                if (busy) return@ActionButton
                error = when {
                    old.isEmpty() -> "Bitte das bisherige Passwort eingeben"
                    new1.length < 6 -> "Das neue Passwort braucht mindestens 6 Zeichen"
                    new1 != new2 -> "Die beiden Eingaben stimmen nicht überein"
                    else -> null
                }
                if (error != null) return@ActionButton
                busy = true
                vm.changePassword(old, new1, logoutOthers) { e ->
                    busy = false
                    if (e == null) done = true else error = e
                }
            }
            ActionButton("Abbrechen", primary = false, onClick = onDismiss)
        }
    }
}
