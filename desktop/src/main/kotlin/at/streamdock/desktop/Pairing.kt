package at.streamdock.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import at.streamdock.app.data.PairReceiver
import at.streamdock.app.data.Qr
import at.streamdock.app.ui.AppViewModel

@Composable
fun QrImage(text: String, sizeDp: Int = 240) {
    val m = remember(text) { runCatching { Qr.matrix(text) }.getOrNull() } ?: return
    Box(Modifier.size(sizeDp.dp).clip(RoundedCornerShape(10.dp)).background(Color.White), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(sizeDp.dp)) {
            val cell = size.width / m.size
            for (y in m.indices) for (x in m[y].indices) {
                if (m[y][x]) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
            }
        }
    }
}

/** Diesen PC per Handy anmelden: QR-Code mit der Adresse dieses PCs im Heimnetz. */
@Composable
fun PairQrDialog(vm: AppViewModel, onDismiss: () -> Unit, onDone: () -> Unit) {
    var url by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { vm.startPairing(onUrl = { u, e -> url = u; error = e }, onDone = onDone) }
    DisposableEffect(Unit) { onDispose { vm.stopPairing() } }
    SimpleDialog("Mit Handy anmelden", onDismiss) {
        val u = url
        when {
            error != null -> Hint(error ?: "", color = Palette.Error)
            u == null -> Hint("Bereite vor …")
            else -> {
                Hint("Am Handy in der StreamDock-App: Einstellungen → Konto → „Gerät hinzufügen“ und diesen QR-Code scannen. " +
                    "Ohne App: mit der Handy-Kamera scannen und dort Server und Zugang eingeben.")
                Spacer(Modifier.height(14.dp))
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { QrImage(u) }
                Spacer(Modifier.height(10.dp))
                Hint("Handy und PC müssen im selben Netz sein. Fragt Windows nach der Firewall: „Zugriff zulassen“ (privates Netzwerk).")
            }
        }
    }
}

/** Anderes Gerät mit diesem Konto anmelden: Code vom Fernseher-Browser (/tv) eingeben. */
@Composable
fun AddDeviceDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    SimpleDialog(
        "Gerät hinzufügen", onDismiss,
        confirm = {
            TextButton(enabled = !busy && code.isNotBlank(), onClick = {
                if (PairReceiver.codeOf(code) == null) { result = false to "Der Code hat 6 Zeichen (Buchstaben und Ziffern)"; return@TextButton }
                busy = true; result = null
                vm.pairDevice(code) { ok, msg -> busy = false; result = ok to msg; if (ok) code = "" }
            }) { Text(if (busy) "Melde an …" else "Freigeben") }
        },
    ) {
        Hint("Fernseher, Box und Handy mit der StreamDock-App: dort „Mit Handy anmelden“ wählen und den QR-Code mit der " +
            "StreamDock-App am Handy scannen.\nFernseher-Browser (/tv): den dort angezeigten Code hier eingeben.")
        Spacer(Modifier.height(10.dp))
        Field(code, { code = it }, "Code, z. B. K7Q 4MZ")
        result?.let { (ok, msg) -> Hint(msg, color = if (ok) Palette.Accent else Palette.Error) }
    }
}
