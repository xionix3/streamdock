@file:OptIn(ExperimentalTvMaterial3Api::class)

package at.streamdock.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import at.streamdock.app.data.Guide
import at.streamdock.app.data.PastShow
import at.streamdock.core.IndexedChannel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** Was der Anbieter von diesem Sender gespeichert hat: nach Tagen, die laufende Sendung zuoberst. Tippen bzw. OK spielt ab. */
@Composable
fun ArchiveDialog(vm: AppViewModel, c: IndexedChannel, label: String, onDismiss: () -> Unit) {
    var list by remember { mutableStateOf<List<PastShow>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var day by remember { mutableStateOf<String?>(null) }
    val known by vm.positions.collectAsStateWithLifecycle()
    LaunchedEffect(c.channel.uid) {
        try { list = vm.pastShows(c) } catch (e: CancellationException) { throw e } catch (e: Exception) { error = e.message ?: "Das Archiv ist nicht erreichbar." }
    }
    DialogFrame("$label: vergangene Sendungen", onDismiss) {
        val l = list
        when {
            error != null -> Hint(error ?: "", color = Palette.Error)
            l == null -> Hint("Sendungen werden geladen …")
            l.isEmpty() -> Hint("Dein Anbieter hat für diesen Sender gerade nichts gespeichert.")
            else -> {
                val days = remember(l) { l.map { Guide.dayLabel(it.start) }.distinct() }
                val shown = day ?: days.first()
                if (days.size > 1) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(days) { d -> FocusChip(d, d == shown) { day = d } }
                }
                Spacer(Modifier.height(8.dp))
                val fr = remember { FocusRequester() }
                LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    itemsIndexed(l.filter { Guide.dayLabel(it.start) == shown }, key = { _, e -> e.start }) { i, e ->
                        val running = e.running()
                        val seen = known[vm.pastKey(c, e.start)]
                        FocusItem(onClick = { onDismiss(); vm.playPast(c, e) }, modifier = if (i == 0) Modifier.focusRequester(fr) else Modifier) {
                            Text(hm(e.start), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = if (running) accentOrContent() else LocalMuted(), modifier = Modifier.width(52.dp))
                            Column(Modifier.weight(1f)) {
                                Text(e.title, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                val about = if (running) "läuft gerade – von Anfang an ansehen" else e.desc
                                if (about.isNotBlank()) Text(about, fontSize = 12.sp, color = LocalMuted(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (seen?.done == true) SdIcon(Icons.Rounded.CheckCircle, size = 18.dp, tint = accentOrContent(Palette.Ok), label = "Angesehen")
                            else seen?.left?.let { Text(it, fontSize = 13.sp, color = LocalMuted()) }
                        }
                    }
                }
                LaunchedEffect(Unit) { delay(80); runCatching { fr.requestFocus() } }
            }
        }
    }
}
