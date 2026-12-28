@file:OptIn(ExperimentalTvMaterial3Api::class)

package at.streamdock.app.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import at.streamdock.app.data.Guide
import at.streamdock.app.data.XtreamClient.EpgEntry
import at.streamdock.core.IndexedChannel
import at.streamdock.core.MediaKind
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import androidx.compose.material3.Text as M3Text

private const val HOURS = 36

/** TV-Programm: Raster (Sender × Zeit), scrollbar, plus Suche über alle Sendungen. */
@Composable
fun GuideScreen(s: UiState, vm: AppViewModel) {
    val ui = LocalUi.current
    val guide by vm.guide.collectAsStateWithLifecycle()
    val loading by vm.guideLoading.collectAsStateWithLifecycle()
    val keyboard = LocalSoftwareKeyboardController.current
    var query by rememberSaveable { mutableStateOf("") }
    val groups = remember(s.favorites, s.groups) { vm.liveFavoriteGroups() }
    var chosen by rememberSaveable { mutableStateOf(groups.firstOrNull()?.let { "g:$it" } ?: "all") }
    val selection = if (chosen.startsWith("g:") && chosen.removePrefix("g:") !in groups) "all" else chosen
    var pickCategory by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<Pair<IndexedChannel, EpgEntry>?>(null) }
    var channelFor by remember { mutableStateOf<IndexedChannel?>(null) }
    val channels = remember(guide, s.catalog, s.resolutions, selection) { vm.guideChannelsFor(selection) }
    val liveCats = s.categories[MediaKind.LIVE].orEmpty().filter { it.key != "*" }

    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            placeholder = { M3Text("Sender oder Sendung suchen …") },
            leadingIcon = { SdIcon(Icons.Rounded.Search, tint = Palette.Muted) },
            trailingIcon = if (query.isNotEmpty()) ({ IconAction(Icons.Rounded.Close, onClick = { query = "" }) }) else null,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
            shape = RoundedCornerShape(16.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Palette.Accent, unfocusedBorderColor = Palette.Line,
                focusedContainerColor = Palette.Panel, unfocusedContainerColor = Palette.Panel,
                focusedTextColor = Palette.Text, unfocusedTextColor = Palette.Text, cursorColor = Palette.Accent,
            ),
            modifier = Modifier.fillMaxWidth().dpadLeavesField(),
        )
        Spacer(Modifier.height(8.dp))
        if (query.isBlank()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            groups.forEach { g -> FocusChip(g, selection == "g:$g", icon = Icons.Rounded.Star) { chosen = "g:$g" } }
            FocusChip("Alle Sender", selection == "all") { chosen = "all" }
            val cat = liveCats.firstOrNull { "c:${it.key}" == selection }
            FocusChip(cat?.name ?: "Kategorie …", cat != null, icon = Icons.Rounded.Folder) { pickCategory = true }
            if (s.account != null) FocusChip(if (loading) "Lädt …" else "Neu laden", false, icon = Icons.Rounded.Refresh) { vm.refreshGuideNow() }
        }
        val g = guide
        when {
            g == null && s.account == null -> EmptyState(
                Icons.Rounded.CalendarMonth, "Programm kommt vom StreamDock-Server",
                "Melde dich in den Einstellungen an deinem Server an – er sammelt das Programm aller Sender automatisch.",
            )
            g == null -> EmptyState(
                Icons.Rounded.CalendarMonth, if (loading) "Programm wird geladen …" else "Noch kein Programm",
                "Der Server holt das Programm automatisch. Beim ersten Mal kann das ein paar Minuten dauern.",
            )
            query.isNotBlank() -> GuideSearch(vm, g, query, onChannel = { channelFor = it }) { c, e -> detail = c to e }
            channels.isEmpty() -> EmptyState(Icons.Rounded.CalendarMonth, "Keine Sender", "In dieser Auswahl ist kein Live-Sender.")
            else -> GuideGrid(vm, channels, g, nameWidth = if (ui.phone) 92.dp else 200.dp, dpPerMin = if (ui.phone) 3f else 4f) { c, e -> detail = c to e }
        }
    }
    if (pickCategory) {
        ActionDialog("Kategorie wählen", liveCats.map { c -> c.name to { chosen = "c:${c.key}" } }) { pickCategory = false }
    }
    channelFor?.let { c -> guide?.let { g -> ChannelProgrammeDialog(vm, g, c, onPick = { e -> detail = c to e }) { channelFor = null } } }
    detail?.let { (c, e) -> ProgrammeDetail(s, vm, c, e) { detail = null } }
}

/** Programm eines Senders (aus der Suche). */
@Composable
private fun ChannelProgrammeDialog(vm: AppViewModel, guide: Guide, c: IndexedChannel, onPick: (EpgEntry) -> Unit, onDismiss: () -> Unit) {
    val now = System.currentTimeMillis() / 1000
    val list = guide.forChannel(c.channel.uid).filter { it.end == 0L || it.end > now }
    DialogFrame(c.channel.name, onDismiss) {
        ActionButton("Jetzt ansehen") { onDismiss(); vm.play(listOf(c), 0) }
        Spacer(Modifier.height(10.dp))
        if (list.isEmpty()) Hint("Für diesen Sender gibt es kein Programm.")
        var lastDay = ""
        list.forEach { e ->
            val day = Guide.dayLabel(e.start)
            if (day != lastDay) {
                lastDay = day
                Text(day, fontSize = 13.sp, color = Palette.Accent, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
            }
            val running = e.start <= now && now < e.end
            FocusItem(onClick = { onPick(e) }) {
                Text("${hm(e.start)}–${hm(e.end)}", fontSize = 13.sp, color = if (running) accentOrContent() else LocalMuted(), modifier = Modifier.width(92.dp))
                Text(e.title, fontSize = 14.sp, fontWeight = if (running) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (running) Badge("läuft", Palette.Ok)
            }
        }
    }
}

@Composable
private fun GuideGrid(
    vm: AppViewModel, channels: List<IndexedChannel>, guide: Guide, nameWidth: Dp, dpPerMin: Float,
    onPick: (IndexedChannel, EpgEntry) -> Unit,
) {
    val ui = LocalUi.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    var start by remember { mutableLongStateOf(Guide.gridStart()) }
    val end = start + HOURS * 3600L
    val h = rememberScrollState()
    val scope = rememberCoroutineScope()
    val pxPerSec = with(LocalDensity.current) { dpPerMin.dp.toPx() } / 60f
    fun xOf(t: Long): Dp = ((t - start) / 60f * dpPerMin).dp
    /** So weit gescrollt steht [t] knapp nach dem linken Rand. */
    fun scrollFor(t: Long): Int = ((t - start - 1200) * pxPerSec).toInt().coerceAtLeast(0)
    val total = xOf(end)
    LaunchedEffect(pxPerSec) {
        h.scrollTo(scrollFor(now))
        while (true) {
            delay(30_000)
            now = System.currentTimeMillis() / 1000
            // Stundenlang offen geblieben (Fernseher im Standby): wieder bei jetzt beginnen
            if (now - start > 4 * 3600) { start = Guide.gridStart(); h.scrollTo(scrollFor(now)) }
        }
    }
    // Nur Sendungen rund um den Ausschnitt aufbauen – 36 Stunden wären über 50 Felder je Zeile, zäh auf schwachen TV-Sticks
    val page by remember { derivedStateOf { if (h.viewportSize > 0) h.value / h.viewportSize else 0 } }
    val pageSec = (if (h.viewportSize > 0) h.viewportSize else 2_000) / pxPerSec
    val from = start + ((page - 0.5f) * pageSec).toLong()
    val to = start + ((page + 2.5f) * pageSec).toLong()

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.width(nameWidth)) {
                val today = Guide.evening()
                val evening = if (today > now) today else Guide.evening(1)
                // Am Handy ist nur für einen Knopf Platz: bei jetzt zum Hauptabend, sonst zurück
                val atNow by remember(pxPerSec) { derivedStateOf { abs(h.value - scrollFor(now)) < h.viewportSize / 3 } }
                if (!ui.phone || !atNow) FocusChip("Jetzt", false) { scope.launch { h.animateScrollTo(scrollFor(now)) } }
                if (!ui.phone || atNow) FocusChip(if (evening == today) "20:15" else "Morgen", false) { scope.launch { h.animateScrollTo(scrollFor(evening)) } }
            }
            Box(Modifier.weight(1f)) {
                // Andere Tage: links steht, welcher
                val day by remember(pxPerSec) { derivedStateOf { Guide.dayLabel(start + (h.value / pxPerSec).toLong()) } }
                var dayWidth by remember { mutableIntStateOf(0) }
                val covered = if (day == "Heute") 0 else dayWidth
                Box(Modifier.fillMaxWidth().horizontalScroll(h)) {
                    Box(Modifier.width(total).height(26.dp)) {
                        for (t in start until end step 1800) if (t in from..to) key(t) {
                            Text(if (hm(t) == "00:00") Guide.dayLabel(t) else hm(t), color = Palette.Muted, fontSize = 12.sp, maxLines = 1,
                                // Angeschnitten läse man „7:00“ statt „17:00“ – dann lieber gar nicht
                                modifier = Modifier.offset(x = xOf(t) + 4.dp).padding(top = 5.dp)
                                    .graphicsLayer { alpha = if ((t - start) * pxPerSec + 4.dp.toPx() < h.value + covered) 0f else 1f })
                        }
                        Box(Modifier.offset(x = xOf(now)).width(2.dp).fillMaxHeight().background(Palette.Accent))
                    }
                }
                if (day != "Heute") Text(day, color = Palette.Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    modifier = Modifier.onSizeChanged { dayWidth = it.width }.padding(top = 5.dp, end = 8.dp))
            }
        }
        val guideState = androidx.compose.foundation.lazy.rememberLazyListState()
        val guideWrap = rememberWrapNav(guideState)
        LazyColumn(Modifier.fillMaxSize(), state = guideState, contentPadding = ContentPadding) {
            itemsIndexed(channels, key = { _, c -> c.channel.uid }) { gi, c ->
                val entries = guide.forChannel(c.channel.uid)
                Row(Modifier.fillMaxWidth().height(if (ui.phone) 66.dp else 60.dp).padding(vertical = 2.dp)) {
                    Pressable(
                        onClick = { vm.play(listOf(c), 0) },
                        modifier = Modifier.width(nameWidth).fillMaxHeight().wrapNav(guideWrap, gi, channels.size),
                        shape = RoundedCornerShape(8.dp), container = Palette.Panel, focusScale = 1f,
                    ) {
                        Row(Modifier.fillMaxSize().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (ui.phone) {
                                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Logo(c.channel.logo, c.channel.name)
                                    Text(c.channel.name, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            } else {
                                Logo(c.channel.logo, c.channel.name)
                                Spacer(Modifier.width(8.dp))
                                Text(c.channel.name, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    Box(Modifier.weight(1f).fillMaxHeight().horizontalScroll(h)) {
                        Box(Modifier.width(total).fillMaxHeight()) {
                            for (i in Guide.window(entries, from, to)) {
                                val e = entries[i]
                                val s0 = maxOf(e.start, start)
                                val e0 = minOf(if (e.end > 0) e.end else e.start + 1800, end)
                                if (e0 <= s0) continue
                                val running = e.start <= now && now < e.end
                                val past = e.end in 1..now
                                key(e.start) { Pressable(
                                    onClick = { onPick(c, e) },
                                    modifier = Modifier.offset(x = xOf(s0)).width(xOf(e0) - xOf(s0)).fillMaxHeight().padding(horizontal = 1.dp),
                                    shape = RoundedCornerShape(6.dp), focusScale = 1f,
                                    container = when {
                                        running -> Palette.Accent.copy(alpha = 0.20f)
                                        past -> Palette.Panel
                                        else -> Palette.PanelHigh
                                    },
                                    contentColor = if (past) Palette.Muted else Palette.Text,
                                ) {
                                    val visible = Modifier.keepVisible(h, ((s0 - start) * pxPerSec).toInt(), ((e0 - s0) * pxPerSec).toInt())
                                    Column(Modifier.fillMaxSize().then(visible).padding(horizontal = 8.dp, vertical = 5.dp)) {
                                        Text(e.title, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            fontWeight = if (running) FontWeight.SemiBold else FontWeight.Normal)
                                        Text(hm(e.start), fontSize = 11.sp, maxLines = 1, color = LocalMuted(), modifier = Modifier.onlyWhole())
                                    }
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
        delay(200)
        chans = vm.searchChannels(query, 8)
        hits = vm.searchGuide(query)
    }
    val list = hits
    val now = System.currentTimeMillis() / 1000
    LazyColumn(contentPadding = ContentPadding) {
        if (chans.isNotEmpty()) {
            item { Hint("Sender") }
            items(chans) { c ->
                val cur = guide.forChannel(c.channel.uid).firstOrNull { it.start <= now && now < it.end }
                FocusItem(onClick = { onChannel(c) }, onLongClick = { vm.play(listOf(c), 0) }) {
                    Logo(c.channel.logo, c.channel.name)
                    Spacer(Modifier.width(10.dp))
                    TwoLines(c.channel.name, cur?.let { "Jetzt: ${it.title}" } ?: c.channel.categoryName.orEmpty())
                }
            }
            item { Spacer(Modifier.height(10.dp)) }
        }
        item {
            Hint(when {
                list == null -> "Sendungen: Suche …"
                list.isEmpty() -> "Keine Sendung gefunden."
                else -> "Sendungen (${list.size})"
            })
        }
        items(list.orEmpty()) { hit ->
            val e = hit.entry
            val running = e.start <= now && now < e.end
            FocusItem(onClick = { onPick(hit.channel, e) }) {
                Column(Modifier.width(86.dp)) {
                    Text(Guide.dayLabel(e.start), fontSize = 12.sp, color = if (running) accentOrContent() else LocalMuted())
                    Text("${hm(e.start)}–${hm(e.end)}", fontSize = 13.sp)
                }
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(e.title, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(listOf(hit.channel.channel.name, e.desc).filter { it.isNotBlank() }.joinToString(" · "),
                        fontSize = 13.sp, color = LocalMuted(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (running) Badge("läuft", Palette.Ok)
            }
        }
    }
}

@Composable
private fun ProgrammeDetail(s: UiState, vm: AppViewModel, c: IndexedChannel, e: EpgEntry, onDismiss: () -> Unit) {
    val now = System.currentTimeMillis() / 1000
    val running = e.start <= now && now < e.end
    val id = "${c.channel.uid}@${e.start}"
    val has = s.reminders.any { it.id == id }
    var desc by remember(e) { mutableStateOf(e.desc) }
    LaunchedEffect(e) { if (desc.isBlank()) desc = vm.programmeDescription(c, e) }
    val remind = rememberReminderSetter(vm, c, c.channel.name, onDismiss)
    val ctx = LocalContext.current
    val tv = remember { isTvDevice(ctx) }
    DialogFrame(e.title, onDismiss) {
        Text(
            "${c.channel.name} · ${Guide.dayLabel(e.start)}, ${hm(e.start)}–${hm(e.end)}" + if (running) " · läuft" else "",
            fontSize = 14.sp, color = if (running) Palette.Ok else Palette.Muted,
        )
        if (running && e.end > e.start) {
            val f = ((now - e.start).toFloat() / (e.end - e.start)).coerceIn(0f, 1f)
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Palette.Line)) {
                Box(Modifier.fillMaxWidth(f).fillMaxHeight().background(accentOrContent()))
            }
        }
        if (desc.isNotBlank()) {
            Spacer(Modifier.height(12.dp))
            Text(desc, fontSize = 14.sp, color = Palette.Text, lineHeight = 21.sp)
        }
        if (tv && !has && e.start > now) {
            Spacer(Modifier.height(12.dp))
            Hint("Erinnern und Umschalten funktionieren am Fernseher, solange StreamDock offen ist.")
        }
        Spacer(Modifier.height(18.dp))
        Buttons {
            when {
                running -> ActionButton("Jetzt ansehen") { onDismiss(); vm.play(listOf(c), 0) }
                e.start > now && has -> ActionButton("Erinnerung entfernen") { vm.removeReminder(id); onDismiss() }
                e.start > now -> {
                    ActionButton("Erinnern") { remind(e, false) }
                    ActionButton("Umschalten", primary = false) { remind(e, true) }
                }
                else -> {}
            }
            ActionButton("Schließen", primary = false) { onDismiss() }
        }
    }
}
