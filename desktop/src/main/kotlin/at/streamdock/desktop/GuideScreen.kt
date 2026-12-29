package at.streamdock.desktop

import androidx.compose.foundation.HorizontalScrollbar
import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import at.streamdock.app.data.Guide
import at.streamdock.app.data.XtreamClient.EpgEntry
import at.streamdock.app.ui.AppViewModel
import at.streamdock.app.ui.UiState
import at.streamdock.core.IndexedChannel
import at.streamdock.core.MediaKind
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val DP_PER_MIN = 4f
private const val HOURS = 36

/** TV-Programm: Raster (Sender × Zeit) und Suche über Sender und Sendungen. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GuideScreen(s: UiState, vm: AppViewModel, player: PlayerController) {
    val guide by vm.guide.collectAsState()
    val loading by vm.guideLoading.collectAsState()
    var query by remember { mutableStateOf("") }
    val groups = remember(s.favorites, s.groups) { vm.liveFavoriteGroups() }
    var chosen by remember { mutableStateOf(groups.firstOrNull()?.let { "g:$it" } ?: "all") }
    val selection = if (chosen.startsWith("g:") && chosen.removePrefix("g:") !in groups) "all" else chosen
    var pickCategory by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<Pair<IndexedChannel, EpgEntry>?>(null) }
    var channelFor by remember { mutableStateOf<IndexedChannel?>(null) }
    val channels = remember(guide, s.catalog, s.resolutions, selection) { vm.guideChannelsFor(selection) }
    val liveCats = s.categories[MediaKind.LIVE].orEmpty().filter { it.key != "*" }

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                query, { query = it }, singleLine = true, leadingIcon = { Icon(Icons.Rounded.Search, null) },
                trailingIcon = if (query.isNotEmpty()) ({ IconButton(onClick = { query = "" }) { Icon(Icons.Rounded.Close, "Leeren") } }) else null,
                placeholder = { Text("Sender oder Sendung suchen – z. B. Nachrichten, Krimi, Fußball", color = Palette.Muted) },
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { vm.refreshGuideNow() }, enabled = !loading && s.account != null) {
                Icon(Icons.Rounded.Refresh, "Programm neu laden", tint = Palette.Muted)
            }
        }
        Spacer(Modifier.height(8.dp))
        if (query.isBlank()) {
            FlowRow {
                groups.forEach { g -> Chip(g, selection == "g:$g", Icons.Rounded.Star) { chosen = "g:$g" } }
                Chip("Alle Sender", selection == "all") { chosen = "all" }
                val cat = liveCats.firstOrNull { "c:${it.key}" == selection }
                Chip(cat?.let { "Kategorie: ${it.name}" } ?: "Kategorie …", cat != null) { pickCategory = true }
            }
            Spacer(Modifier.height(4.dp))
        }
        val g = guide
        when {
            g == null && s.account == null -> EmptyState(
                Icons.Rounded.CalendarMonth, "Programm kommt vom StreamDock-Server",
                "Melde dich in den Einstellungen an deinem Server an – er sammelt das Programm aller Sender automatisch.",
            )
            g == null -> EmptyState(
                Icons.Rounded.CalendarMonth, if (loading) "Programm wird geladen …" else "Noch kein Programm",
                "Der Server holt das Programm automatisch (Verwaltung → TV-Programm). Das kann beim ersten Mal ein paar Minuten dauern.",
            )
            query.isNotBlank() -> GuideSearch(vm, g, query, onChannel = { channelFor = it }) { c, e -> detail = c to e }
            channels.isEmpty() -> EmptyState(Icons.Rounded.CalendarMonth, "Keine Sender", "In dieser Auswahl ist kein Live-Sender.")
            else -> GuideGrid(vm, channels, g) { c, e -> detail = c to e }
        }
    }
    if (pickCategory) {
        ActionDialog("Kategorie wählen", liveCats.map { c -> c.name to { chosen = "c:${c.key}" } }) { pickCategory = false }
    }
    channelFor?.let { c -> guide?.let { g -> ChannelProgrammeDialog(vm, g, c, onPick = { e -> detail = c to e }) { channelFor = null } } }
    detail?.let { (c, e) -> ProgrammeDetail(s, vm, player, c, e) { detail = null } }
}

/** Programm eines Senders (aus der Suche). */
@Composable
private fun ChannelProgrammeDialog(vm: AppViewModel, guide: Guide, c: IndexedChannel, onPick: (EpgEntry) -> Unit, onDismiss: () -> Unit) {
    val now = System.currentTimeMillis() / 1000
    val list = guide.forChannel(c.channel.uid).filter { it.end == 0L || it.end > now }
    var past by remember { mutableStateOf(false) }
    if (past) { ArchiveDialog(vm, c, c.channel.name, onDismiss); return }
    SimpleDialog(
        c.channel.name, onDismiss,
        confirm = { TextButton(onClick = { onDismiss(); vm.play(listOf(c), 0) }) { Text("Ansehen") } },
    ) {
        if (vm.hasArchive(c)) { Chip("Vergangene Sendungen", false, Icons.Rounded.History) { past = true }; Spacer(Modifier.height(4.dp)) }
        if (list.isEmpty()) Hint("Für diesen Sender gibt es kein Programm.")
        else LazyColumn(Modifier.heightIn(max = 480.dp)) {
            var lastDay = ""
            list.forEach { e ->
                val day = Guide.dayLabel(e.start)
                if (day != lastDay) {
                    lastDay = day
                    item { Text(day, color = Palette.Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp)) }
                }
                item {
                    val running = e.start <= now && now < e.end
                    ListRow(onClick = { onPick(e) }) {
                        Text("${hm(e.start)}–${hm(e.end)}", color = if (running) Palette.Accent else Palette.Muted, fontSize = 13.sp, modifier = Modifier.width(96.dp))
                        Text(e.title, color = Palette.Text, fontSize = 14.sp, fontWeight = if (running) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (running) Badge("läuft", Palette.Ok)
                    }
                }
            }
        }
    }
}

@Composable
private fun GuideGrid(vm: AppViewModel, channels: List<IndexedChannel>, guide: Guide, onPick: (IndexedChannel, EpgEntry) -> Unit) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    var start by remember { mutableLongStateOf(Guide.gridStart()) }
    val end = start + HOURS * 3600L
    val h = rememberScrollState()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val pxPerSec = with(density) { DP_PER_MIN.dp.toPx() } / 60f
    fun xOf(t: Long): Dp = ((t - start) / 60f * DP_PER_MIN).dp
    val total = xOf(end)
    val nameWidth = 210.dp
    /** So weit gescrollt steht [t] knapp nach dem linken Rand. */
    fun scrollFor(t: Long): Int = ((t - start - 1200) * pxPerSec).toInt().coerceAtLeast(0)
    val go = { t: Long -> scope.launch { h.animateScrollTo(scrollFor(t)) }; Unit }
    LaunchedEffect(Unit) {
        h.scrollTo(scrollFor(now))
        while (true) {
            delay(30_000)
            now = System.currentTimeMillis() / 1000
            // Stundenlang offen geblieben: wieder bei jetzt beginnen
            if (now - start > 4 * 3600) { start = Guide.gridStart(); h.scrollTo(scrollFor(now)) }
        }
    }
    // Nur Sendungen rund um den Ausschnitt aufbauen – 36 Stunden wären über 50 Felder je Zeile
    val page by remember { derivedStateOf { if (h.viewportSize > 0) h.value / h.viewportSize else 0 } }
    val pageSec = (if (h.viewportSize > 0) h.viewportSize else 2_000) / pxPerSec
    val from = start + ((page - 0.5f) * pageSec).toLong()
    val to = start + ((page + 2.5f) * pageSec).toLong()

    Column(Modifier.fillMaxSize()) {
        // Bedienung (eigene Zeile, damit Zeitleiste und Raster exakt übereinander liegen)
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { scope.launch { h.animateScrollTo((h.value - (2 * 3600 * pxPerSec).toInt()).coerceAtLeast(0)) } }) {
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "2 Stunden zurück", tint = Palette.Text)
            }
            TextButton(onClick = { go(now) }) { Text("Jetzt") }
            if (Guide.evening() > now) TextButton(onClick = { go(Guide.evening()) }) { Text("20:15") }
            TextButton(onClick = { go(Guide.evening(1)) }) { Text("Morgen 20:15") }
            IconButton(onClick = { scope.launch { h.animateScrollTo(h.value + (2 * 3600 * pxPerSec).toInt()) } }) {
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "2 Stunden vor", tint = Palette.Text)
            }
            Hint("  Ziehen mit der Maus oder Umschalt + Mausrad verschiebt die Zeit", color = Palette.Muted.copy(alpha = 0.7f))
        }
        // Zeitleiste – beginnt genau dort, wo das Raster beginnt
        Row(verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.width(nameWidth))
            Box(Modifier.weight(1f)) {
                // Andere Tage: links steht, welcher
                val day by remember { derivedStateOf { Guide.dayLabel(start + (h.value / pxPerSec).toLong()) } }
                var dayWidth by remember { mutableIntStateOf(0) }
                val covered = if (day == "Heute") 0 else dayWidth
                Box(Modifier.fillMaxWidth().horizontalScroll(h)) {
                    Box(Modifier.width(total).height(28.dp)) {
                        for (t in start until end step 1800) if (t in from..to) key(t) {
                            Text(if (hm(t) == "00:00") Guide.dayLabel(t) else hm(t), color = Palette.Muted, fontSize = 12.sp, maxLines = 1,
                                // Angeschnitten läse man „7:00“ statt „17:00“ – dann lieber gar nicht
                                modifier = Modifier.offset(x = xOf(t) + 4.dp).padding(top = 6.dp)
                                    .graphicsLayer { alpha = if ((t - start) * pxPerSec + 4.dp.toPx() < h.value + covered) 0f else 1f })
                        }
                        Box(Modifier.offset(x = xOf(now)).width(2.dp).fillMaxHeight().background(Palette.Accent))
                    }
                }
                if (day != "Heute") Text(day, color = Palette.Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    modifier = Modifier.onSizeChanged { dayWidth = it.width }.padding(top = 6.dp, end = 8.dp))
            }
        }
        Row {
            Spacer(Modifier.width(nameWidth))
            HorizontalScrollbar(
                rememberScrollbarAdapter(h), Modifier.weight(1f).padding(vertical = 3.dp),
                style = ScrollbarStyle(
                    minimalHeight = 24.dp, thickness = 10.dp, shape = RoundedCornerShape(5.dp), hoverDurationMillis = 200,
                    unhoverColor = Palette.Muted.copy(alpha = 0.45f), hoverColor = Palette.Accent,
                ),
            )
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(channels, key = { it.channel.uid }) { c ->
                val entries = guide.forChannel(c.channel.uid)
                Row(Modifier.fillMaxWidth().height(58.dp).padding(vertical = 2.dp)) {
                    Row(
                        Modifier.width(nameWidth).fillMaxHeight().clip(RoundedCornerShape(8.dp)).background(Palette.Panel)
                            .clickable { vm.play(listOf(c), 0) }.padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Logo(c.channel.logo, c.channel.name, 38.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(c.channel.name, color = Palette.Text, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Box(
                        Modifier.weight(1f).fillMaxHeight()
                            .pointerInput(Unit) { detectHorizontalDragGestures { change, dx -> change.consume(); h.dispatchRawDelta(-dx) } }
                            .horizontalScroll(h),
                    ) {
                        Box(Modifier.width(total).fillMaxHeight()) {
                            for (i in Guide.window(entries, from, to)) {
                                val e = entries[i]
                                val s0 = maxOf(e.start, start)
                                val e0 = minOf(if (e.end > 0) e.end else e.start + 1800, end)
                                if (e0 <= s0) continue
                                val running = e.start <= now && now < e.end
                                val past = e.end in 1..now
                                key(e.start) { Column(
                                    Modifier.offset(x = xOf(s0)).width(xOf(e0) - xOf(s0)).fillMaxHeight().padding(horizontal = 1.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(
                                            when {
                                                running -> Palette.Accent.copy(alpha = 0.20f)
                                                past -> Palette.Panel
                                                else -> Palette.PanelHigh
                                            },
                                        )
                                        .clickable { onPick(c, e) }
                                        .keepVisible(h, ((s0 - start) * pxPerSec).toInt(), ((e0 - s0) * pxPerSec).toInt())
                                        .padding(horizontal = 8.dp, vertical = 5.dp),
                                ) {
                                    Text(e.title, color = if (past) Palette.Muted else Palette.Text, fontSize = 13.sp, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis, fontWeight = if (running) FontWeight.SemiBold else FontWeight.Normal)
                                    Text(hm(e.start), color = Palette.Muted, fontSize = 11.sp, maxLines = 1, modifier = Modifier.onlyWhole())
                                } }
                            }
                            Box(Modifier.offset(x = xOf(now)).width(2.dp).fillMaxHeight().background(Palette.Accent.copy(alpha = 0.8f)))
                        }
                    }
                }
            }
        }
    }
}

/** Titel lesbar halten, wenn der Anfang der Sendung ([x] Pixel ab Beginn des Rasters) schon links aus dem Bild gelaufen ist. */
@Composable
private fun Modifier.keepVisible(h: ScrollState, x: Int, width: Int): Modifier {
    val cut by remember(h, x, width) { derivedStateOf { (h.value - x).coerceIn(0, width) } }
    return layout { content, c ->
        val shift = minOf(cut, c.maxWidth - 48.dp.roundToPx()).coerceAtLeast(0)
        val p = content.measure(c.copy(minWidth = 0, maxWidth = c.maxWidth - shift))
        layout(c.maxWidth, p.height) { p.place(shift, 0) }
    }
}

/** Uhrzeit nur zeigen, wenn sie ganz in die Zelle passt (der rechte Rand zählt mit) – „10:3“ statt „10:30“ wäre falsch. */
private fun Modifier.onlyWhole() = layout { content, c ->
    val p = content.measure(Constraints())
    layout(minOf(p.width, c.maxWidth), p.height) { if (p.width <= c.maxWidth + 6.dp.roundToPx()) p.place(0, 0) }
}

@Composable
private fun GuideSearch(vm: AppViewModel, guide: Guide, query: String, onChannel: (IndexedChannel) -> Unit, onPick: (IndexedChannel, EpgEntry) -> Unit) {
    var hits by remember { mutableStateOf<List<Guide.Hit>?>(null) }
    var chans by remember { mutableStateOf<List<IndexedChannel>>(emptyList()) }
    LaunchedEffect(query) {
        delay(180)
        chans = vm.searchChannels(query, 8)
        hits = vm.searchGuide(query)
    }
    val list = hits
    val now by vm.clock.collectAsState()
    LazyColumn(Modifier.fillMaxSize()) {
        if (chans.isNotEmpty()) {
            item { Text("Sender", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.padding(bottom = 4.dp)) }
            items(chans) { c ->
                val cur = guide.forChannel(c.channel.uid).firstOrNull { it.start <= now && now < it.end }
                ListRow(onClick = { onChannel(c) }) {
                    Logo(c.channel.logo, c.channel.name, 36.dp)
                    Spacer(Modifier.width(10.dp))
                    TwoLines(c.channel.name, cur?.let { "Jetzt: ${it.title}" } ?: c.channel.categoryName, Modifier.weight(1f))
                    TextButton(onClick = { vm.play(listOf(c), 0) }) { Text("Ansehen") }
                }
            }
            item { Spacer(Modifier.height(12.dp)) }
        }
        item {
            Text(
                when {
                    list == null -> "Sendungen: Suche …"
                    list.isEmpty() -> "Keine Sendung gefunden."
                    else -> "Sendungen (${list.size})"
                },
                color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.padding(bottom = 4.dp),
            )
        }
        items(list.orEmpty()) { hit ->
            val e = hit.entry
            val running = e.start <= now && now < e.end
            ListRow(onClick = { onPick(hit.channel, e) }) {
                Column(Modifier.width(120.dp)) {
                    Text(Guide.dayLabel(e.start), color = if (running) Palette.Accent else Palette.Muted, fontSize = 12.sp)
                    Text("${hm(e.start)}–${hm(e.end)}", color = Palette.Text, fontSize = 14.sp)
                }
                Logo(hit.channel.channel.logo, hit.channel.channel.name, 36.dp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(e.title, color = Palette.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(listOf(hit.channel.channel.name, e.desc).filter { it.isNotBlank() }.joinToString(" · "),
                        color = Palette.Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (running) Badge("läuft", Palette.Ok)
            }
        }
    }
}

@Composable
fun ProgrammeDetail(s: UiState, vm: AppViewModel, player: PlayerController, c: IndexedChannel, e: EpgEntry, onDismiss: () -> Unit) {
    val now = System.currentTimeMillis() / 1000
    val running = e.start <= now && now < e.end
    val id = "${c.channel.uid}@${e.start}"
    val has = s.reminders.any { it.id == id }
    var desc by remember(e) { mutableStateOf(e.desc) }
    LaunchedEffect(e) { if (desc.isBlank()) desc = vm.programmeDescription(c, e) }
    SimpleDialog(
        e.title, onDismiss,
        confirm = {
            when {
                running -> Row {
                    if (Recordings.available) TextButton(onClick = { onDismiss(); player.recordShow(vm, c, e) }) { Text("Aufnehmen") }
                    if (vm.canReplay(c, e)) TextButton(onClick = { onDismiss(); vm.playPast(c, e) }) { Text("Von Anfang an") }
                    TextButton(onClick = { onDismiss(); vm.play(listOf(c), 0) }) { Text("Jetzt ansehen") }
                }
                e.start > now && has -> TextButton(onClick = { vm.removeReminder(id); onDismiss() }) { Text(s.reminders.first { it.id == id }.removeText) }
                e.start > now -> Row {
                    TextButton(onClick = { vm.addReminder(c, e, c.channel.name); onDismiss() }) { Text("Erinnern") }
                    TextButton(onClick = { vm.addReminder(c, e, c.channel.name, switch = true); onDismiss() }) { Text("Umschalten") }
                    if (Recordings.available) TextButton(onClick = { vm.addReminder(c, e, c.channel.name, record = true); onDismiss() }) { Text("Aufnehmen") }
                }
                vm.canReplay(c, e) -> TextButton(onClick = { onDismiss(); vm.playPast(c, e) }) { Text("Ansehen") }
                else -> TextButton(onClick = onDismiss) { Text("Schließen") }
            }
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Logo(c.channel.logo, c.channel.name, 36.dp)
            Spacer(Modifier.width(10.dp))
            Column {
                Text(c.channel.name, color = Palette.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text("${Guide.dayLabel(e.start)}, ${hm(e.start)}–${hm(e.end)}" + if (running) " · läuft" else "",
                    color = if (running) Palette.Ok else Palette.Muted, fontSize = 13.sp)
            }
        }
        if (running && e.end > e.start) {
            val f = ((now - e.start).toFloat() / (e.end - e.start)).coerceIn(0f, 1f)
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Palette.Line)) {
                Box(Modifier.fillMaxWidth(f).fillMaxHeight().background(Palette.Accent))
            }
        }
        if (desc.isNotBlank()) {
            Spacer(Modifier.height(12.dp))
            SelectionContainer {
                Text(desc, color = Palette.Text, fontSize = 14.sp, lineHeight = 21.sp,
                    modifier = Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()))
            }
        }
        if (!has && e.start > now) {
            Spacer(Modifier.height(12.dp))
            Hint(if (Recordings.available) "Erinnern, Umschalten und Aufnehmen funktionieren, solange StreamDock läuft – auch, wenn das Fenster verkleinert ist." else REMINDERS_NEED_APP)
        }
    }
}
