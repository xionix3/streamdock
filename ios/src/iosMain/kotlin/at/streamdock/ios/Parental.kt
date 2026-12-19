package at.streamdock.ios

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import at.streamdock.app.ui.AppViewModel
import at.streamdock.app.ui.UiState

/** Wie lange Erwachsenen-Inhalte nach der PIN frei bleiben (null = dauerhaft, d. h. Ausblenden aus). */
internal val UNLOCK_TIMES: List<Pair<String, Long?>> = listOf(
    "1 Stunde" to 3_600_000L,
    "4 Stunden" to 4 * 3_600_000L,
    "24 Stunden" to 24 * 3_600_000L,
    "Dauerhaft auf diesem Gerät (bis wieder gesperrt)" to null,
)

private fun digits(v: String) = v.filter(Char::isDigit).take(8)

/** Erwachsenen-Inhalte (Kategorien und Erwachsenen-Gruppen) freischalten – mit PIN, falls festgelegt. */
@Composable
internal fun UnlockAdultDialog(s: UiState, vm: AppViewModel, onDismiss: () -> Unit) {
    var pin by remember { mutableStateOf("") }
    var choice by remember { mutableStateOf(0) }
    SimpleDialog(
        "Erwachsenen-Inhalte freischalten", onDismiss,
        confirm = { TextButton(onClick = { if (vm.unlockAdult(pin, UNLOCK_TIMES[choice].second)) onDismiss() else pin = "" }) { Text("Freischalten") } },
    ) {
        if (s.parentalPin != null) Field(pin, { pin = digits(it) }, "PIN", password = true)
        else Hint("Ohne PIN kann jeder freischalten – eine PIN legst du unter Einstellungen → Jugendschutz-PIN fest.")
        Spacer(Modifier.height(8.dp))
        Hint("Wie lange auf diesem Gerät?")
        UNLOCK_TIMES.forEachIndexed { i, (label, _) ->
            ListRow(onClick = { choice = i }) {
                RadioButton(selected = choice == i, onClick = { choice = i })
                Spacer(Modifier.width(6.dp))
                Text(label, color = Palette.Text, fontSize = 14.sp)
            }
        }
    }
}

/** PIN abfragen; [onPin] gibt true zurück, wenn sie gestimmt hat (dann schließt der Dialog). */
@Composable
internal fun PinDialog(title: String, text: String? = null, onDismiss: () -> Unit, onPin: (String) -> Boolean) {
    var pin by remember { mutableStateOf("") }
    SimpleDialog(title, onDismiss, confirm = { TextButton(onClick = { if (onPin(pin)) onDismiss() else pin = "" }) { Text("OK") } }) {
        text?.let { Hint(it); Spacer(Modifier.height(8.dp)) }
        Field(pin, { pin = digits(it) }, "PIN", password = true)
    }
}

/** Jugendschutz-PIN festlegen, ändern oder entfernen (gilt für das ganze Konto). */
@Composable
internal fun PinSetupDialog(s: UiState, vm: AppViewModel, onDismiss: () -> Unit) {
    val has = s.parentalPin != null
    var old by remember { mutableStateOf("") }
    var new1 by remember { mutableStateOf("") }
    var new2 by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    SimpleDialog(
        if (has) "Jugendschutz-PIN ändern" else "Jugendschutz-PIN festlegen", onDismiss,
        confirm = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (has) TextButton(onClick = {
                    if (vm.setPin(old, null)) onDismiss() else error = "Zum Entfernen die bisherige PIN eingeben"
                }) { Text("PIN entfernen", color = Palette.Error) }
                TextButton(onClick = {
                    error = when {
                        new1.length < 4 -> "Die PIN braucht 4 bis 8 Ziffern"
                        new1 != new2 -> "Die beiden Eingaben stimmen nicht überein"
                        !vm.setPin(old.takeIf { has }, new1) -> "Bisherige PIN stimmt nicht"
                        else -> null
                    }
                    if (error == null) onDismiss()
                }) { Text("Speichern") }
            }
        },
    ) {
        Hint(
            "Mit PIN sind Erwachsenen-Kategorien und als „Erwachsene“ markierte Favoriten-Gruppen nur nach Eingabe sichtbar – " +
                "wahlweise für eine Zeit lang. Die PIN gilt auf allen Geräten des Kontos.",
        )
        Spacer(Modifier.height(10.dp))
        if (has) Field(old, { old = digits(it) }, "Bisherige PIN", password = true)
        Field(new1, { new1 = digits(it) }, if (has) "Neue PIN (4–8 Ziffern)" else "PIN (4–8 Ziffern)", password = true)
        Field(new2, { new2 = digits(it) }, "PIN wiederholen", password = true)
        error?.let { Text(it, color = Palette.Error, fontSize = 13.sp) }
    }
}
