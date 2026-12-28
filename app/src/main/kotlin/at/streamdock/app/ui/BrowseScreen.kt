@file:OptIn(ExperimentalTvMaterial3Api::class)

package at.streamdock.app.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Close
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.runtime.mutableStateMapOf
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import at.streamdock.app.data.XtreamClient
import at.streamdock.core.IndexedChannel
import at.streamdock.core.MediaKind
import at.streamdock.core.NameNormalizer

@Composable
fun BrowseScreen(s: UiState, vm: AppViewModel, kind: MediaKind) {
    val ctx = LocalContext.current
    val ui = LocalUi.current
    val all = s.categories[kind].orEmpty()
    // Angefangene Filme/Serien als eigene Kategorie gleich nach „Alle“
    val known by vm.positions.collectAsStateWithLifecycle()
    val resume = remember(known, s.catalog, s.adultHidden, s.sourceFilter, kind) {
        if (kind == MediaKind.LIVE) emptyList() else vm.resumeItems(kind, known).filter { s.sourceFilter == null || it.channel.source == s.sourceFilter }
    }
    // Anbieter-Filter: nur Kategorien dieses Anbieters, "Alle" entsprechend eingeschränkt
    val cats = remember(all, s.sourceFilter, resume) {
        val f = s.sourceFilter
        val shown = if (f == null) all
        else {
            val own = all.filter { it.source == f }
            if (own.size > 1) listOf(CategoryGroup("*", "Alle", null, own.flatMap { it.items })) + own else own
        }
        if (resume.isEmpty() || shown.isEmpty()) shown else shown.take(1) + CategoryGroup("~weiter", "Weiterschauen", null, resume) + shown.drop(1)
    }
    var selectedKey by rememberSaveable(kind) { mutableStateOf<String?>(null) }
    var menuFor by remember { mutableStateOf<IndexedChannel?>(null) }
    var addFor by remember { mutableStateOf<IndexedChannel?>(null) }
    var seriesFor by remember { mutableStateOf<IndexedChannel?>(null) }
    var picking by remember { mutableStateOf(false) }
    var programmeFor by remember { mutableStateOf<IndexedChannel?>(null) }
    // Mehrfachauswahl: mehrere Sender/Filme auf einmal zu Favoriten
    var selecting by remember(kind) { mutableStateOf(false) }
    val chosen = remember(kind) { mutableStateMapOf<String, IndexedChannel>() }
    var addMany by remember { mutableStateOf(false) }
    BackHandler(enabled = selecting) { selecting = false; chosen.clear() }
    // Schnellsuche innerhalb von Live-TV / Filme / Serien (über alle Kategorien)
    var query by rememberSaveable(kind) { mutableStateOf("") }
    var results by remember(kind) { mutableStateOf<List<IndexedChannel>?>(null) }          // null = (noch) nichts gesucht
    LaunchedEffect(query, s.index, s.sourceFilter, kind) {
        val index = s.index
        if (query.trim().length < 2 || index == null) { results = null; return@LaunchedEffect }
        delay(250)                                    // erst suchen, wenn kurz nichts getippt wird
        val src = s.sourceFilter
        results = try {
            withContext(Dispatchers.Default) {
                index.search(query, limit = 200, kinds = setOf(kind), cancelled = { !isActive },
                    exclude = { (s.adultHidden && vm.isAdult(it)) || (src != null && it.channel.source != src) }).map { it.item }
                    .let { list -> at.streamdock.core.NaturalOrder.sort(list) { it.channel.name } }
            }
        } catch (e: OutOfMemoryError) {
            emptyList()
        }
    }
    val searchLabel = when (kind) { MediaKind.LIVE -> "Sender suchen …"; MediaKind.MOVIE -> "Film suchen …"; MediaKind.SERIES -> "Serie suchen …" }

    if (cats.isEmpty()) {
        Column {
            SourceFilterRow(s, vm)
            EmptyState(Icons.Rounded.LiveTv, if (s.busy) "Wird geladen …" else "Nichts da",
                if (s.busy) "Die Senderliste wird gerade vom Anbieter geholt." else "Für diese Auswahl liefert der Anbieter keine Einträge.")
        }
        return
    }
    val category = cats.firstOrNull { it.key == selectedKey } ?: cats.first()
    // Beim ersten Buchstaben bleibt die Liste stehen – gesucht wird ab zwei
    val selected = results?.takeIf { query.isNotBlank() }?.let { CategoryGroup("?", "Treffer für „$query“", null, it) } ?: category
    val play: (Int) -> Unit = { i ->
        val c = selected.items[i]
        if (selecting) { if (chosen.remove(c.channel.uid) == null) chosen[c.channel.uid] = c }
        else if (kind == MediaKind.SERIES) seriesFor = c else vm.play(selected.items, i)
    }
    val bar: @Composable () -> Unit = {
        if (selecting) SelectionBar(chosen.size, onAdd = { if (chosen.isNotEmpty()) addMany = true },
            onAll = { selected.items.forEach { chosen[it.channel.uid] = it } }, onDone = { selecting = false; chosen.clear() },
            everything = selected.items.isNotEmpty() && selected.items.all { it.channel.uid in chosen },
            onNone = { selected.items.forEach { chosen.remove(it.channel.uid) } })
        if (selected !== category && selected.items.isEmpty()) Hint("Nichts gefunden – anders schreiben oder kürzer suchen.")
    }
    val marks: Map<String, IndexedChannel>? = if (selecting) chosen else null

    if (ui.phone) {
        Column(Modifier.fillMaxSize()) {
            SourceFilterRow(s, vm)
            Pressable(
                onClick = { picking = true }, container = Palette.Panel, shape = RoundedCornerShape(14.dp),
                activeContainer = Palette.PanelHigh, activeContent = Palette.Accent, modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Kategorie", fontSize = 12.sp, color = LocalMuted())
                        Text(selected.name, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                    }
                    Text("${selected.items.size}", fontSize = 13.sp, color = LocalMuted())
                    Spacer(Modifier.width(6.dp))
                    SdIcon(Icons.Rounded.ExpandMore)
                }
            }
            Spacer(Modifier.height(8.dp))
            QuickFilter(query, searchLabel) { query = it }
            Spacer(Modifier.height(8.dp))
            bar()
            Items(s, vm, kind, selected, play, marks) { menuFor = it }
        }
    } else {
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.width(if (ui.tv) 300.dp else 260.dp).fillMaxHeight()) {
                SourceFilterRow(s, vm)
                val catState = rememberLazyListState()
                val catWrap = rememberWrapNav(catState)
                LazyColumn(state = catState, contentPadding = ContentPadding) {
                    itemsIndexed(cats, key = { _, c -> c.key }) { ci, c ->
                        FocusItem(onClick = { selectedKey = c.key; query = "" }, selected = c.key == selected.key,
                            modifier = Modifier.wrapNav(catWrap, ci, cats.size)) {
                            TwoLines(c.name, if (s.multiSource && s.sourceFilter == null) s.sourceName(c.source) else null)
                            Text("${c.items.size}", color = LocalMuted(), fontSize = 13.sp)
                        }
                    }
                }
            }
            Spacer(Modifier.width(20.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Title(selected.name, Modifier.weight(1f))
                    Box(Modifier.width(if (ui.tv) 360.dp else 300.dp)) { QuickFilter(query, searchLabel) { query = it } }
                }
                bar()
                Items(s, vm, kind, selected, play, marks) { menuFor = it }
            }
        }
    }

    if (picking) {
        CategoryPicker(s, cats, category.key, onDismiss = { picking = false }) { selectedKey = it; query = "" }
    }
    menuFor?.let { c ->
        ActionDialog(
            c.channel.name,
            buildList<Pair<String, () -> Unit>> {
                add((if (kind == MediaKind.SERIES) "Episoden anzeigen" else "Abspielen") to {
                    if (kind == MediaKind.SERIES) seriesFor = c else vm.play(selected.items, selected.items.indexOf(c))
                })
                if (kind == MediaKind.LIVE) add("Programm & Erinnerungen …" to { programmeFor = c })
                if (kind == MediaKind.MOVIE && known[vm.resumeKey(c)]?.done == false) add("Von vorn abspielen" to { vm.forgetPosition(c); vm.play(listOf(c), 0) })
                add("Zu Favoriten …" to { addFor = c })
                if (kind != MediaKind.LIVE && vm.hasPosition(c, known)) add("Als nicht angesehen markieren" to { vm.forgetPosition(c) })
                add("Mehrere auswählen …" to { selecting = true; chosen.clear(); chosen[c.channel.uid] = c })
            },
        ) { menuFor = null }
    }
    if (addMany) {
        ChooseGroupDialog("${chosen.size} zu Favoriten", s.editableGroups(), onDismiss = { addMany = false }) { g ->
            vm.addFavorites(chosen.values.toList(), g)
            selecting = false
            chosen.clear()
        }
    }
    programmeFor?.let { c -> ProgrammeDialog(s, vm, c, c.channel.name) { programmeFor = null } }
    addFor?.let { c -> AddToFavoritesDialog(s, vm, c) { addFor = null } }
    seriesFor?.let { c -> EpisodesDialog(vm, c) { seriesFor = null } }
}

/** Leiste im Auswahl-Modus: Anzahl, alle, zu Favoriten, fertig. */
@Composable
fun SelectionBar(count: Int, onAdd: () -> Unit, onAll: () -> Unit, onDone: () -> Unit, everything: Boolean = false, onNone: () -> Unit = {}) {
    val text: @Composable (Modifier) -> Unit = { m -> Text("$count ausgewählt", fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = m) }
    val buttons: @Composable () -> Unit = {
        Buttons {
            ActionButton(if (everything) "Keine" else "Alle", primary = false, onClick = if (everything) onNone else onAll)
            ActionButton("Zu Favoriten", onClick = onAdd)
            ActionButton("Fertig", primary = false, onClick = onDone)
        }
    }
    // Neben der Kategorienliste ist auch am Fernseher zu wenig Platz für alles in einer Zeile
    BoxWithConstraints { if (maxWidth < 560.dp) Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        text(Modifier.padding(bottom = 6.dp))
        buttons()
    } else Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        text(Modifier.weight(1f))
        buttons()
    } }
}

@Composable
private fun Items(
    s: UiState, vm: AppViewModel, kind: MediaKind, cat: CategoryGroup, play: (Int) -> Unit,
    marks: Map<String, IndexedChannel>?, onMenu: (IndexedChannel) -> Unit,
) {
    val ui = LocalUi.current
    if (kind == MediaKind.LIVE) {
        val state = rememberLazyListState()
        LaunchedEffect(cat.key) { state.scrollToItem(0) }
        val wrap = rememberWrapNav(state)
        LazyColumn(state = state, contentPadding = ContentPadding) {
            itemsIndexed(cat.items) { i, c ->
                FocusItem(onClick = { play(i) }, onLongClick = { onMenu(c) }, selected = marks?.containsKey(c.channel.uid) == true,
                    modifier = Modifier.wrapNav(if (marks == null) wrap else null, i, cat.items.size)) {
                    if (marks != null) {
                        SdIcon(if (c.channel.uid in marks) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                            tint = if (c.channel.uid in marks) accentOrContent() else LocalMuted())
                        Spacer(Modifier.width(10.dp))
                    }
                    val sub = listOfNotNull(
                        c.channel.number?.let { "Nr. $it" },
                        if (cat.key == "*") c.channel.categoryName else null,
                        if (s.multiSource && s.sourceFilter == null) s.sourceName(c.channel.source) else null,
                    ).joinToString(" · ")
                    LiveRowContent(vm, c, c.channel.name, sub, vm.isFavorite(c))
                }
            }
        }
    } else {
        val state = rememberLazyGridState()
        val known by vm.positions.collectAsStateWithLifecycle()
        LaunchedEffect(cat.key) { state.scrollToItem(0) }
        val wrap = rememberWrapNav(state)
        BoxWithConstraints { LazyVerticalGrid(
            columns = GridCells.Fixed(posterColumns(maxWidth, maxHeight, ui.posterMin)), state = state, contentPadding = ContentPadding,
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(cat.items) { i, c ->
                val mark = when { marks == null -> ""; c.channel.uid in marks -> "✓ "; else -> "○ " }
                PosterCard(mark + c.channel.name, c.channel.logo, vm.isFavorite(c), onClick = { play(i) }, onLongClick = { onMenu(c) },
                    modifier = Modifier.wrapNav(if (marks == null) wrap else null, i, cat.items.size),
                    seen = if (kind == MediaKind.MOVIE) known[vm.resumeKey(c)] else null)
            }
        } }
    }
}

/** Spalten für Plakate: [min] breit oder breiter, aber so schmal, dass eines samt Titel ganz in die Höhe passt (kleines Bild, Handy quer). */
private fun posterColumns(width: Dp, height: Dp, min: Dp): Int {
    val fits = ((height - 56.dp) / 1.5f).coerceAtLeast(96.dp)
    return maxOf(((width + 8.dp) / (min + 8.dp)).toInt(), ceil(width / fits).toInt(), 1)
}

/** Kategorie wählen (Handy) – mit Filterfeld, weil Anbieter oft hunderte Kategorien haben. */
@Composable
private fun CategoryPicker(s: UiState, cats: List<CategoryGroup>, current: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var filter by remember { mutableStateOf("") }
    val shown = remember(cats, filter) {
        val q = NameNormalizer.keyOf(filter)
        if (q.isBlank()) cats else cats.filter { NameNormalizer.keyOf(it.name).contains(q) }
    }
    DialogFrame("Kategorie", onDismiss) {
        Field("Filtern …", filter) { filter = it }
        Spacer(Modifier.height(6.dp))
        LazyColumn(Modifier.heightIn(max = 460.dp)) {
            items(shown, key = { it.key }) { c ->
                FocusItem(onClick = { onPick(c.key); onDismiss() }, selected = c.key == current) {
                    TwoLines(c.name, if (s.multiSource && s.sourceFilter == null) s.sourceName(c.source) else null)
                    Text("${c.items.size}", color = LocalMuted(), fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
fun AddToFavoritesDialog(s: UiState, vm: AppViewModel, c: IndexedChannel, onDismiss: () -> Unit) {
    ChooseGroupDialog("„${c.channel.name}“ zu Favoriten", s.editableGroups(), onDismiss = onDismiss) { g -> vm.addFavorite(c, g) }
}

@Composable
fun EpisodesDialog(vm: AppViewModel, series: IndexedChannel, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var episodes by remember { mutableStateOf<List<XtreamClient.Episode>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val known by vm.positions.collectAsStateWithLifecycle()
    LaunchedEffect(series.channel.uid) {
        try {
            episodes = vm.loadEpisodes(series.channel)
        } catch (e: Exception) {
            error = e.message ?: "Fehler beim Laden"
        }
    }
    DialogFrame(series.channel.name, onDismiss) {
        val list = episodes
        when {
            error != null -> Hint(error ?: "", color = Palette.Error)
            list == null -> Hint("Episoden werden geladen …")
            list.isEmpty() -> Hint("Keine Episoden gefunden.")
            else -> {
                // Dort anfangen, wo man aufgehört hat: letzte Folge bzw. (ist die fertig) die nächste
                val next = remember(list) { vm.nextEpisode(series.channel, list) }
                val fr = remember { FocusRequester() }
                LazyColumn(Modifier.heightIn(max = 480.dp), state = rememberLazyListState((next - 2).coerceAtLeast(0))) {
                    itemsIndexed(list) { i, e ->
                        val seen = known[vm.episodeKey(series.channel, e)]
                        FocusItem(
                            onClick = { onDismiss(); vm.playEpisodes(series.channel, list, i) }, selected = i == next && known.values.any { it.parent == series.channel.uid },
                            modifier = if (i == next) Modifier.focusRequester(fr) else Modifier,
                        ) {
                            TwoLines("S${e.season} · E${e.number}", e.title)
                            if (seen?.done == true) SdIcon(Icons.Rounded.CheckCircle, size = 18.dp, tint = accentOrContent(Palette.Ok))
                            else seen?.left?.let { Text(it, fontSize = 13.sp, color = LocalMuted()) }
                        }
                    }
                }
                LaunchedEffect(Unit) { delay(80); runCatching { fr.requestFocus() } }
            }
        }
    }
}

fun MediaKind.label() = when (this) {
    MediaKind.LIVE -> "Live-TV"
    MediaKind.MOVIE -> "Filme"
    MediaKind.SERIES -> "Serien"
}

@Composable
private fun QuickFilter(query: String, label: String, onChange: (String) -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    androidx.compose.material3.OutlinedTextField(
        value = query, onValueChange = onChange, singleLine = true,
        placeholder = { androidx.compose.material3.Text(label) },
        leadingIcon = { SdIcon(Icons.Rounded.Search, tint = Palette.Muted) },
        trailingIcon = if (query.isNotEmpty()) ({ IconAction(Icons.Rounded.Close, onClick = { onChange("") }) }) else null,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
        shape = RoundedCornerShape(14.dp),
        colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Palette.Accent, unfocusedBorderColor = Palette.Line,
            focusedContainerColor = Palette.Panel, unfocusedContainerColor = Palette.Panel,
            focusedTextColor = Palette.Text, unfocusedTextColor = Palette.Text, cursorColor = Palette.Accent,
        ),
        modifier = Modifier.fillMaxWidth().dpadLeavesField(),
    )
}
