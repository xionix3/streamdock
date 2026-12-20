package at.streamdock.ios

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
import at.streamdock.app.data.Pairing
import at.streamdock.app.ui.AppViewModel

/** Anderes Gerät mit diesem Konto anmelden: Code vom Fernseher-Browser (/tv) eingeben. */
@Composable
internal fun AddDeviceDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    SimpleDialog(
        "Gerät hinzufügen", onDismiss,
        confirm = {
            TextButton(enabled = !busy && code.isNotBlank(), onClick = {
                if (Pairing.codeOf(code) == null) { result = false to "Der Code hat 6 Zeichen (Buchstaben und Ziffern)"; return@TextButton }
                busy = true; result = null
                vm.pairDevice(code) { ok, msg -> busy = false; result = ok to msg; if (ok) code = "" }
            }) { Text(if (busy) "Melde an …" else "Freigeben") }
        },
    ) {
        Hint("Fernseher, Box oder PC mit StreamDock: dort „Mit Handy anmelden“ wählen und den QR-Code hier scannen.\n" +
            "Fernseher-Browser (/tv): QR-Code scannen oder den angezeigten Code eingeben.")
        Spacer(Modifier.height(10.dp))
        IosBridge.host?.let { host ->
            PrimaryButton(if (busy) "Melde an …" else "QR-Code scannen", enabled = !busy) {
                result = null
                host.scanQr(object : ScanCallback {
                    override fun onScanned(text: String?) {
                        if (text.isNullOrBlank()) return
                        busy = true
                        vm.pairDevice(text) { ok, msg -> busy = false; result = ok to msg }
                    }
                    override fun onError(message: String) { result = false to message }
                })
            }
            Spacer(Modifier.height(10.dp))
        }
        Field(code, { code = it }, "Code, z. B. K7Q 4MZ")
        result?.let { (ok, msg) -> Hint(msg, color = if (ok) Palette.Accent else Palette.Error) }
    }
}
