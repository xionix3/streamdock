package at.streamdock.ios

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import at.streamdock.app.data.Guide
import at.streamdock.app.data.PastShow
import at.streamdock.app.ui.AppViewModel
import at.streamdock.core.IndexedChannel
import kotlinx.coroutines.CancellationException

/** Was der Anbieter von diesem Sender gespeichert hat: nach Tagen, die laufende Sendung zuoberst. Ein Klick spielt ab. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ArchiveDialog(vm: AppViewModel, c: IndexedChannel, label: String, onDismiss: () -> Unit) {
    var list by remember { mutableStateOf<List<PastShow>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var day by remember { mutableStateOf<String?>(null) }
    val known by vm.positions.collectAsState()
    LaunchedEffect(c.channel.uid) {
        try { list = vm.pastShows(c) } catch (e: CancellationException) { throw e } catch (e: Exception) { error = e.message ?: "Das Archiv ist nicht erreichbar." }
    }
    SimpleDialog("$label: vergangene Sendungen", onDismiss) {
        val l = list
        when {
            error != null -> Hint(error!!, color = Palette.Error)
            l == null -> Hint("Sendungen werden geladen …")
            l.isEmpty() -> Hint("Dein Anbieter hat für diesen Sender gerade nichts gespeichert.")
            else -> {
                val days = remember(l) { l.map { Guide.dayLabel(it.start) }.distinct() }
                val shown = day ?: days.first()
                if (days.size > 1) FlowRow { days.forEach { d -> Chip(d, d == shown) { day = d } } }
                Spacer(Modifier.height(6.dp))
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(l.filter { Guide.dayLabel(it.start) == shown }, key = { it.start }) { e ->
                        val running = e.running()
                        val seen = known[vm.pastKey(c, e.start)]
                        ListRow(onClick = { onDismiss(); vm.playPast(c, e) }) {
                            Text(hm(e.start), color = if (running) Palette.Accent else Palette.Muted, fontSize = 14.sp, modifier = Modifier.width(52.dp))
                            Column(Modifier.weight(1f)) {
                                Text(e.title, color = Palette.Text, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                val about = if (running) "läuft gerade – von Anfang an ansehen" else e.desc
                                if (about.isNotBlank()) Text(about, color = if (running) Palette.Ok else Palette.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (seen?.done == true) Icon(Icons.Rounded.CheckCircle, null, Modifier.semantics { stateDescription = "angesehen" }.size(18.dp), tint = Palette.Ok)
                            else seen?.left?.let { Text(it, color = Palette.Muted, fontSize = 13.sp) }
                        }
                    }
                }
            }
        }
    }
}
