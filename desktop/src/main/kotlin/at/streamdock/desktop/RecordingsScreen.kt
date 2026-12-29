package at.streamdock.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import at.streamdock.app.data.Guide
import at.streamdock.app.ui.AppViewModel
import at.streamdock.app.ui.UiState
import com.sun.jna.Platform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.time.ZoneId
import javax.swing.JFileChooser

/** Vorgemerkte und fertige Aufnahmen – und die, die gerade läuft. */
@Composable
fun RecordingsScreen(s: UiState, vm: AppViewModel, player: PlayerController) {
    val recorder = player.recorder
    val files = recorder.files
    var list by remember { mutableStateOf<List<Recordings.Entry>?>(null) }
    var free by remember { mutableLongStateOf(0L) }
    var again by remember { mutableIntStateOf(0) }
    var delete by remember { mutableStateOf<Recordings.Entry?>(null) }
    val known by vm.positions.collectAsState()
    LaunchedEffect(files.folder, again) {
        while (true) {
            withContext(Dispatchers.IO) { files.list() to files.folder.usableSpace }.let { list = it.first; free = it.second }
            delay(3_000)
        }
    }
    val planned = s.reminders.filter { it.record }
    val take = recorder.take
    LazyColumn(Modifier.fillMaxSize()) {
        if (take != null) item(key = "jetzt") { Column(Modifier.padding(bottom = 14.dp).clip(RoundedCornerShape(12.dp))) { RecordStrip(recorder, take) } }
        if (planned.isNotEmpty()) {
            item(key = "vorgemerkt") { SectionTitle("Vorgemerkt") }
            items(planned, key = { "p" + it.id }) { r ->
                ListRow(onClick = {}, menu = listOf("Entfernen" to { vm.removeReminder(r.id) })) {
                    Icon(Icons.Rounded.Schedule, null, Modifier.size(22.dp), tint = Palette.Warn)
                    Spacer(Modifier.width(12.dp))
                    TwoLines(r.title, "${Guide.dayLabel(r.start)}, ${hm(r.start)}–${hm(r.until)} · ${r.channel}", Modifier.weight(1f))
                    TextButton(onClick = { vm.removeReminder(r.id) }) { Text("Entfernen") }
                }
            }
            item(key = "hinweis") { Hint(RECORDINGS_NEED_APP, Modifier.padding(start = 12.dp, top = 4.dp, bottom = 16.dp)) }
        }
        item(key = "ordner") {
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Folder, null, Modifier.size(20.dp), tint = Palette.Muted)
                Spacer(Modifier.width(10.dp))
                Text(files.folder.path + if (free > 0) "  ·  noch ${Recordings.size(free)} frei" else "", color = Palette.Muted, fontSize = 13.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                TextButton(onClick = { show(files.folder) }) { Text("Öffnen") }
                TextButton(onClick = { chooseFolder(files.folder)?.let { to -> files.changeFolder(to)?.let { vm.tell(it) }; again++ } }) { Text("Ändern …") }
            }
        }
        val l = list?.filter { e -> take == null || e.parts.none { it in take.parts } }        // die laufende steht schon oben
        if (l != null && l.isEmpty() && take == null) item(key = "leer") {
            Column(Modifier.fillMaxWidth().padding(top = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Rounded.FiberManualRecord, null, Modifier.size(56.dp), tint = Palette.Error)
                Spacer(Modifier.height(16.dp))
                Text("Noch keine Aufnahmen", color = Palette.Text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Hint("Aufnehmen, was gerade läuft: im Player auf ● drücken oder die Taste R.")
                Hint("Später aufnehmen: im TV-Programm eine Sendung anklicken und „Aufnehmen“ wählen.")
            }
        }
        items(l.orEmpty(), key = { it.key }) { e ->
            val seen = known["r|" + e.key]
            ListRow(
                onClick = { player.open(files.items(e), 0, emptyMap()) },
                menu = listOf("Abspielen" to { player.open(files.items(e), 0, emptyMap()) }, "Im Ordner zeigen" to { show(e.parts.first()) }, "Löschen …" to { delete = e }),
            ) {
                Icon(Icons.Rounded.Movie, null, Modifier.size(22.dp), tint = Palette.Accent)
                Spacer(Modifier.width(12.dp))
                val day = e.at?.let { it.atZone(ZoneId.systemDefault()).toEpochSecond() }?.let { "${Guide.dayLabel(it)}, ${hm(it)}" }
                TwoLines(e.title, listOfNotNull(e.channel.ifBlank { null }, day, Recordings.size(e.bytes), if (e.parts.size > 1) "${e.parts.size} Teile" else null).joinToString(" · "), Modifier.weight(1f))
                if (seen?.done == true) Icon(Icons.Rounded.CheckCircle, "Angesehen", Modifier.size(18.dp), tint = Palette.Ok)
                else seen?.left?.let { Text(it, color = Palette.Muted, fontSize = 13.sp) }
            }
        }
    }
    delete?.let { e ->
        ConfirmDialog("„${e.title}“ löschen?", "Die Aufnahme (${Recordings.size(e.bytes)}) wird vom Computer gelöscht.", "Löschen", { delete = null }) {
            if (player.session?.items?.any { i -> e.parts.any { it.absolutePath == i.url } } == true) player.close()
            if (!files.delete(e)) vm.tell("Ließ sich nicht löschen – die Datei ist noch geöffnet.")
            again++
        }
    }
}

/** Läuft gerade: was, wie lange, bis wann – und Stopp. */
@Composable
fun RecordStrip(r: Recorder, t: Recorder.Take) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(t) { while (true) { now = System.currentTimeMillis() / 1000; delay(1_000) } }
    Row(Modifier.fillMaxWidth().background(Palette.Panel).padding(start = 16.dp, end = 10.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.FiberManualRecord, null, Modifier.size(18.dp), tint = Palette.Error.copy(alpha = if (now % 2 == 0L) 1f else 0.45f))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("Aufnahme: ${t.title}", color = Palette.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(r.trouble ?: listOfNotNull(t.item.title.takeIf { it != t.title }, "seit ${hm(t.since)}", Recordings.size(r.bytes), if (r.background) "im Hintergrund" else null).joinToString(" · "),
                color = if (r.trouble != null) Palette.Warn else Palette.Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(Modifier.padding(top = 6.dp)) {                                 // Chip hat unten schon so viel Rand
            val end = t.showEnd
            if (end != null && end + Recorder.RESERVE > now) Chip("bis ${hm(end + Recorder.RESERVE)} (Ende der Sendung)", t.until == end + Recorder.RESERVE) { t.until = end + Recorder.RESERVE }
            else t.until?.let { Chip("bis ${hm(it)}", true) {} } ?: Chip("noch 1 Stunde", false) { t.until = now + 3600 }
            Chip("bis ich stoppe", t.until == null) { t.until = null }
        }
        Spacer(Modifier.width(6.dp))
        SecondaryButton("Stopp", Icons.Rounded.StopCircle, danger = true) { r.stop() }
    }
}

/** Am PC gibt es keinen Dienst im Hintergrund: Ohne StreamDock wird nichts aufgenommen. */
const val RECORDINGS_NEED_APP = "Damit es klappt, muss StreamDock laufen (auch verkleinert) und der Computer eingeschaltet sein."

/** Ordner öffnen bzw. Datei in ihrem Ordner zeigen. */
private fun show(f: File) {
    val cmd = when {
        Platform.isWindows() && f.isFile -> listOf("explorer.exe", "/select,", f.path)
        Platform.isWindows() -> listOf("explorer.exe", f.path)
        Platform.isMac() -> if (f.isFile) listOf("open", "-R", f.path) else listOf("open", f.path)
        else -> listOf("xdg-open", if (f.isFile) f.parent else f.path)
    }
    if (f.isDirectory || f.isFile) runCatching { ProcessBuilder(cmd).redirectErrorStream(true).start() }
}

private fun chooseFolder(now: File): File? {
    val title = "Ordner für die Aufnahmen"
    if (Platform.isMac()) {
        System.setProperty("apple.awt.fileDialogForDirectories", "true")
        try {
            val d = java.awt.FileDialog(null as java.awt.Frame?, title)
            d.directory = now.path
            d.isVisible = true
            return d.file?.let { File(d.directory, it) }
        } finally {
            System.setProperty("apple.awt.fileDialogForDirectories", "false")
        }
    }
    if (Platform.isWindows()) runCatching { javax.swing.UIManager.setLookAndFeel(javax.swing.UIManager.getSystemLookAndFeelClassName()) }
    val c = JFileChooser(if (now.isDirectory) now else now.parentFile)
    c.fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
    c.dialogTitle = title
    return if (c.showDialog(null, "Diesen Ordner nehmen") == JFileChooser.APPROVE_OPTION) c.selectedFile else null
}
