package at.streamdock.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import at.streamdock.app.data.PairReceiver
import at.streamdock.app.data.Qr
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

/** QR-Code (schwarz auf weiß, mit Rand). */
@Composable
fun QrImage(text: String, sizeDp: Int = 260) {
    val m = remember(text) { runCatching { Qr.matrix(text) }.getOrNull() } ?: return
    Box(Modifier.size(sizeDp.dp).clip(RoundedCornerShape(12.dp)).background(Color.White), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(sizeDp.dp)) {
            val cell = size.width / m.size
            for (y in m.indices) for (x in m[y].indices) {
                if (m[y][x]) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
            }
        }
    }
}

/**
 * Dieses Gerät per Handy anmelden: zeigt einen QR-Code mit der Adresse dieses Geräts im Heimnetz.
 * Das Handy (StreamDock-App → Einstellungen → Gerät hinzufügen) schickt Server-Adresse und Zugang – nichts eintippen.
 */
@Composable
fun PairQrDialog(vm: AppViewModel, onDismiss: () -> Unit, onDone: () -> Unit) {
    var url by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        vm.startPairing(onUrl = { u, e -> url = u; error = e }, onDone = { done = true; onDone() })
    }
    DisposableEffect(Unit) { onDispose { vm.stopPairing() } }
    DialogFrame("Mit Handy anmelden", onDismiss) {
        when {
            done -> Hint("✓ Angemeldet – Anbieter und Favoriten werden geladen …", color = Palette.Accent)
            error != null -> Hint(error!!, color = Palette.Error)
            url == null -> Hint("Bereite vor …")
            else -> {
                Hint("1. Am Handy die StreamDock-App öffnen: Einstellungen → Konto → „Gerät hinzufügen“.\n" +
                    "2. Diesen QR-Code scannen – fertig.\nOhne App: mit der Handy-Kamera scannen, dort Server und Zugang eingeben.")
                Spacer(Modifier.height(14.dp))
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { QrImage(url!!) }
                Spacer(Modifier.height(10.dp))
                Hint("Handy und dieses Gerät müssen im selben WLAN sein.", modifier = Modifier.padding(top = 2.dp))
            }
        }
        Spacer(Modifier.height(16.dp))
        ActionButton(if (done) "Fertig" else "Abbrechen", primary = done, onClick = onDismiss)
    }
}

private fun Context.activity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/**
 * Anderes Gerät mit diesem Konto anmelden: QR-Code scannen (Handy/Tablet) oder den Code vom Fernseher-Browser eintippen.
 * [initial] = Adresse aus einem geöffneten Link (Handy-Kamera → Seite des Geräts → „Mit der StreamDock-App übernehmen“).
 */
@Composable
fun AddDeviceDialog(vm: AppViewModel, initial: String? = null, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val tv = remember { isTvDevice(ctx) }
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    fun run(text: String) {
        if (busy) return
        busy = true
        result = null
        vm.pairDevice(text) { ok, msg -> busy = false; result = ok to msg }
    }
    DialogFrame("Gerät hinzufügen", onDismiss) {
        val r = result
        if (r != null) {
            Hint(r.second, color = if (r.first) Palette.Accent else Palette.Error)
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ActionButton("Fertig", onClick = onDismiss)
                if (!r.first) ActionButton("Nochmal", primary = false) { result = null }
            }
            return@DialogFrame
        }
        if (initial != null) {
            val host = runCatching { java.net.URI(initial).host }.getOrNull() ?: "dem Gerät"
            Hint("Das Gerät unter $host mit deinem StreamDock-Konto anmelden? Es bekommt dieselben Anbieter und Favoriten.")
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ActionButton(if (busy) "Melde an …" else "Anmelden") { run(initial) }
                ActionButton("Abbrechen", primary = false, onClick = onDismiss)
            }
            return@DialogFrame
        }
        Hint("Am neuen Gerät (Fernseher, Box, PC, Handy) „Mit Handy anmelden“ wählen – es zeigt einen QR-Code. " +
            "Diesen hier scannen: das Gerät übernimmt die Anmeldung von diesem Gerät.")
        if (!tv) {
            Spacer(Modifier.height(14.dp))
            ActionButton(if (busy) "Melde an …" else "QR-Code scannen") {
                val act = ctx.activity() ?: return@ActionButton
                val opts = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
                GmsBarcodeScanning.getClient(act, opts).startScan()
                    .addOnSuccessListener { b -> b.rawValue?.let { run(it) } }
                    .addOnFailureListener { e -> result = false to ("Scannen nicht möglich: " + (e.message ?: "Kamera/Google-Dienste fehlen")) }
            }
        }
        Spacer(Modifier.height(18.dp))
        Text("Fernseher-Browser (/tv): Code eingeben", fontSize = 15.sp, color = Palette.Text)
        Spacer(Modifier.height(6.dp))
        Field("Code, z. B. K7Q 4MZ", code, ime = ImeAction.Done) { code = it }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ActionButton(if (busy) "Melde an …" else "Freigeben", primary = tv) {
                if (PairReceiver.codeOf(code) == null) result = false to "Der Code hat 6 Zeichen (Buchstaben und Ziffern)" else run(code)
            }
            ActionButton("Schließen", primary = false, onClick = onDismiss)
        }
    }
}
