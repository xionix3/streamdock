package at.streamdock.ios

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import kotlinx.coroutines.CancellationException
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import at.streamdock.app.sys.currentTimeMillis
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import at.streamdock.app.data.MediaInfo
import at.streamdock.app.data.PlayItem
import at.streamdock.app.data.XtreamClient
import at.streamdock.app.ui.AppViewModel
import at.streamdock.app.ui.UiState
import at.streamdock.app.ui.groupDeleteText
import at.streamdock.app.ui.groupFavorites
import at.streamdock.app.ui.editableGroups
import at.streamdock.app.ui.lockedGroups
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.VisibilityOff
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import at.streamdock.core.Favorite
import at.streamdock.core.IndexedChannel
import at.streamdock.core.MatchMethod
import at.streamdock.core.MediaKind
import at.streamdock.core.Quality
import at.streamdock.core.Resolution
import at.streamdock.core.SmartLists
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.ceil

// ====================================================================== Gemeinsame Zeilen

/** Live-Sender mit Logo, Jetzt/Danach und Fortschritt. */
@Composable
internal fun RowScope.LiveRowContent(vm: AppViewModel, c: IndexedChannel, title: String, fallback: String?, favorite: Boolean = false) {
    val epgMap by vm.epg.collectAsState()
    val nowS by vm.clock.collectAsState()
    LaunchedEffect(c.channel.uid, nowS) { vm.requestEpg(c) }          // Sendung zu Ende: die nächsten holen
    val list = epgMap[c.channel.uid].orEmpty()
    val now = list.firstOrNull { it.start <= nowS && (it.end == 0L || it.end > nowS) }
    val next = list.firstOrNull { it.start > nowS }
    Logo(c.channel.logo, title)
    Spacer(Modifier.width(12.dp))
    Column(Modifier.weight(1f)) {
        Text(title, color = Palette.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val line = when {
            now != null -> "Jetzt: ${now.title}" + (next?.let { "  ·  ${hm(it.start)} ${it.title}" } ?: "")
            next != null -> "${hm(next.start)} ${next.title}"
            else -> fallback
        }
        if (!line.isNullOrBlank()) Text(line, color = Palette.Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (now != null && now.end > now.start) {
            val f = ((nowS - now.start).toFloat() / (now.end - now.start)).coerceIn(0f, 1f)
            Spacer(Modifier.height(5.dp))
            Box(Modifier.width(220.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(Palette.Line)) {
                Box(Modifier.fillMaxWidth(f).fillMaxHeight().background(Palette.Accent))
            }
        }
    }
    // Als Zustand statt als Beschreibung: Die ersetzte bei VoiceOver den Namen des Senders
    if (vm.hasArchive(c)) Icon(Icons.Rounded.History, null, Modifier.semantics { stateDescription = "vergangene Sendungen abrufbar" }
        .padding(end = if (favorite) 6.dp else 0.dp).size(18.dp), tint = Palette.Muted)
    if (favorite) Icon(Icons.Rounded.Star, null, Modifier.size(18.dp), tint = Palette.Warn)
}

/** Laufende Sendung eines Senders aus der Wiedergabeliste (null = unbekannt). */
@Composable
internal fun runningNow(vm: AppViewModel, item: PlayItem): String? {
    if (!item.live) return null
    val st by vm.state.collectAsState()
    val c = remember(item, st.catalog) { vm.channelFor(item.sourceId, item.streamId) } ?: return null
    val epgMap by vm.epg.collectAsState()
    val nowS by vm.clock.collectAsState()
    LaunchedEffect(c.channel.uid, nowS) { vm.requestEpg(c) }
    return epgMap[c.channel.uid]?.firstOrNull { it.start <= nowS && (it.end == 0L || it.end > nowS) }?.title
}

@Composable
private fun StatusBadge(r: Resolution?) {
    when {
        r == null -> {}
        r.method == MatchMethod.NONE -> Badge("nicht verfügbar", Palette.Error)
        !r.method.certain -> Badge("bitte prüfen", Palette.Warn)
        else -> {}
    }
}

// ====================================================================== Favoriten

@Composable
internal fun FavoritesScreen(s: UiState, vm: AppViewModel) {
    var selected by remember { mutableStateOf("") }
    var renameGroup by remember { mutableStateOf<String?>(null) }
    var deleteGroup by remember { mutableStateOf<String?>(null) }
    var newGroup by remember { mutableStateOf(false) }
    var altFor by remember { mutableStateOf<Favorite?>(null) }
    var moveFor by remember { mutableStateOf<Favorite?>(null) }
    var copyFor by remember { mutableStateOf<Favorite?>(null) }
    var programmeFor by remember { mutableStateOf<Pair<IndexedChannel, String>?>(null) }
    var pastFor by remember { mutableStateOf<Pair<IndexedChannel, String>?>(null) }
    var infoFor by remember { mutableStateOf<IndexedChannel?>(null) }
    var showHidden by remember { mutableStateOf(false) }
    var unlock by remember { mutableStateOf(false) }
    var unmarkAdult by remember { mutableStateOf<String?>(null) }

    if (s.favorites.isEmpty() && s.smartLists.isEmpty()) {
        EmptyState(
            Icons.Rounded.StarBorder, "Noch keine Favoriten",
            "Favoriten merken sich den Sender selbst – nicht nur die Stream-Nummer. Benennt dein Anbieter um " +
                "(HD → FHD, neue IDs, andere Präfixe), werden sie automatisch neu zugeordnet.",
        ) {
            PrimaryButton("Österreich & Deutschland einrichten", Icons.Rounded.AutoAwesome) { vm.setupDachPreset() }
            Spacer(Modifier.height(10.dp))
            Hint("Oder in Live-TV / Suche lange drücken → „Zu Favoriten“.")
        }
        return
    }

    // Ausgeblendete Gruppen nur auf Wunsch (zum Wieder-Einblenden), gesperrte Erwachsenen-Gruppen gar nicht
    val editable = s.editableGroups()
    val hiddenCount = editable.count { it in s.hiddenGroups }
    val locked = s.lockedGroups()
    val listGroups = editable.filter { showHidden || it !in s.hiddenGroups }
    val keys = listGroups.map { "g:$it" } + s.smartLists.map { "s:${it.id}" }
    val firstFilled = listGroups.firstOrNull { g -> s.favorites.any { it.group == g } }?.let { "g:$it" }
    val current = when {
        selected in keys -> selected
        firstFilled != null -> firstFilled
        else -> keys.firstOrNull() ?: "g:${Favorite.DEFAULT_GROUP}"
    }

    val currentLabel = if (current.startsWith("s:")) s.smartLists.firstOrNull { "s:${it.id}" == current }?.title.orEmpty() else current.removePrefix("g:")
    SplitPane(current, currentLabel, side = {
            LazyColumn(Modifier.weight(1f)) {
                items(listGroups, key = { "g:$it" }) { g ->
                    val n = s.favorites.count { it.group == g }
                    ListRow(
                        onClick = { selected = "g:$g" }, selected = current == "g:$g",
                        menu = listOfNotNull(
                            "Umbenennen …" to { renameGroup = g },
                            if (g in s.customOrder) "Wieder A–Z sortieren" to { vm.sortGroupAz(g) } else null,
                            if (g in s.hiddenGroups) "Einblenden (in Live-TV, Programm, Player)" to { vm.setGroupHidden(g, false) }
                            else "Ausblenden (nur hier unter Favoriten sichtbar)" to { vm.setGroupHidden(g, true); showHidden = false },
                            if (g in s.adultGroups) "Erwachsenen-Markierung entfernen" to {
                                if (s.parentalPin != null) unmarkAdult = g else vm.setGroupAdult(g, false)
                            } else "Als Erwachsene markieren (nur freigeschaltet sichtbar)" to { vm.setGroupAdult(g, true) },
                            "Nach oben" to { vm.moveGroup(g, -1) },
                            "Nach unten" to { vm.moveGroup(g, +1) },
                            "Gruppe samt Favoriten löschen …" to { deleteGroup = g },
                        ),
                    ) {
                        Icon(
                            when {
                                g in s.hiddenGroups -> Icons.Rounded.VisibilityOff
                                g in s.adultGroups -> Icons.Rounded.Lock
                                g == "Österreich" || g == "Deutschland" -> Icons.Rounded.Public
                                else -> Icons.Rounded.Folder
                            },
                            null, Modifier.size(18.dp), tint = Palette.Muted,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            if (g in s.adultGroups) "$g · 18+" else g, color = if (g in s.hiddenGroups) Palette.Muted else Palette.Text,
                            fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                        )
                        Text("$n", color = Palette.Muted, fontSize = 13.sp)
                    }
                }
                items(s.smartLists, key = { "s:${it.id}" }) { sl ->
                    ListRow(
                        onClick = { selected = "s:${sl.id}" }, selected = current == "s:${sl.id}",
                        menu = listOf("Smart-Liste löschen" to { vm.deleteSmartList(sl.id) }),
                    ) {
                        Icon(Icons.Rounded.Bolt, null, Modifier.size(18.dp), tint = Palette.Warn)
                        Spacer(Modifier.width(10.dp))
                        Text(sl.title, color = Palette.Text, fontSize = 14.sp, maxLines = 1, modifier = Modifier.weight(1f))
                    }
                }
                item {
                    ListRow(onClick = { newGroup = true }) {
                        Icon(Icons.Rounded.Add, null, Modifier.size(18.dp), tint = Palette.Muted)
                        Spacer(Modifier.width(10.dp))
                        Text("Neue Gruppe", color = Palette.Muted, fontSize = 14.sp)
                    }
                }
                if (hiddenCount > 0) item {
                    ListRow(onClick = { showHidden = !showHidden }, selected = showHidden) {
                        Icon(Icons.Rounded.VisibilityOff, null, Modifier.size(18.dp), tint = Palette.Muted)
                        Spacer(Modifier.width(10.dp))
                        Text(if (showHidden) "Ausgeblendete verbergen" else "Ausgeblendete zeigen ($hiddenCount)", color = Palette.Muted, fontSize = 14.sp)
                    }
                }
                if (locked > 0) item {
                    ListRow(onClick = { unlock = true }) {
                        Icon(Icons.Rounded.Lock, null, Modifier.size(18.dp), tint = Palette.Muted)
                        Spacer(Modifier.width(10.dp))
                        Text("Gesperrt ($locked) – freischalten", color = Palette.Muted, fontSize = 14.sp)
                    }
                }
            }
    }) {
            if (current.startsWith("s:")) SmartListContent(s, vm, current.removePrefix("s:"))
            else GroupContent(
                s, vm, current.removePrefix("g:"),
                menuFor = { f ->
                    val r = s.resolutions[f.id]
                    val ch = r?.channel
                    buildList {
                        if (ch != null && ch.channel.kind == MediaKind.LIVE) add("Programm & Erinnerungen …" to { programmeFor = ch to f.label })
                        if (ch != null && vm.hasArchive(ch)) add("Vergangene Sendungen …" to { pastFor = ch to f.label })
                        if (ch != null && vm.hasInfo(ch)) add("Infos zum Film" to { infoFor = ch })
                        if (r != null && ch != null && !r.method.certain) add("Zuordnung bestätigen (${ch.channel.name})" to { vm.relink(f, ch, true) })
                        add("Andere Quelle wählen …" to { altFor = f })
                        add("Nach oben" to { vm.moveFavorite(f, -1) })
                        add("Nach unten" to { vm.moveFavorite(f, +1) })
                        add("In andere Gruppe verschieben …" to { moveFor = f })
                        add("In andere Gruppe kopieren …" to { copyFor = f })
                        add("Entfernen" to { vm.removeFavorite(f) })
                    }
                },
            )
    }

    altFor?.let { f -> AlternativesDialog(s, vm, f) { altFor = null } }
    programmeFor?.let { (c, label) -> ProgrammeDialog(vm, c, label) { programmeFor = null } }
    pastFor?.let { (c, label) -> ArchiveDialog(vm, c, label) { pastFor = null } }
    infoFor?.let { c -> FilmInfoDialog(vm, c) { infoFor = null } }
    moveFor?.let { f ->
        ChooseGroupDialog("„${f.label}“ verschieben nach", editable.filter { it != f.group }, onDismiss = { moveFor = null }) { vm.changeGroup(f, it) }
    }
    copyFor?.let { f ->
        ChooseGroupDialog("„${f.label}“ kopieren nach", editable.filter { it != f.group }, onDismiss = { copyFor = null }) { vm.copyToGroup(f, it) }
    }
    deleteGroup?.let { g ->
        ConfirmDialog("„$g“ löschen?", groupDeleteText(s, g), "Löschen", { deleteGroup = null }) { vm.deleteGroup(g) }
    }
    renameGroup?.let { g ->
        TextInputDialog("Gruppe umbenennen", "Name", initial = g, onDismiss = { renameGroup = null }) { n -> vm.renameGroup(g, n); selected = "g:$n" }
    }
    if (newGroup) TextInputDialog("Neue Gruppe", "Name", onDismiss = { newGroup = false }) { vm.addGroup(it); selected = "g:$it" }
    if (unlock) UnlockAdultDialog(s, vm) { unlock = false }
    unmarkAdult?.let { g ->
        PinDialog("„$g“ für alle freigeben", "Die Gruppe ist dann auch ohne Freischalten sichtbar.", onDismiss = { unmarkAdult = null }) { pin ->
            vm.setGroupAdult(g, false, pin)
        }
    }
}

@Composable
private fun GroupContent(s: UiState, vm: AppViewModel, group: String, menuFor: (Favorite) -> List<MenuAction>) {
    val favs = s.groupFavorites(group)
    if (favs.isEmpty()) {
        Hint("Noch leer. In Live-TV, Filme oder Suche lange drücken → „Zu Favoriten“.")
        return
    }
    // Sortieren: am Griff ziehen (danach eigene Reihenfolge, sonst A–Z)
    val listState = rememberLazyListState()
    val ids = favs.map { it.id }
    val byId = favs.associateBy { it.id }
    var order by remember(group) { mutableStateOf(ids) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(ids) { if (!dragging) order = ids }
    val reorder = rememberReorderableLazyListState(listState) { from, to ->
        val a = from.key as? String
        val b = to.key as? String
        if (a != null && b != null) {
            val i = order.indexOf(a)
            val j = order.indexOf(b)
            if (i >= 0 && j >= 0) order = order.toMutableList().apply { add(j, removeAt(i)) }
        }
    }
    val shown = order.mapNotNull { byId[it] } + favs.filter { it.id !in order }

    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
        item(key = "order-hint") {
            Hint(
                if (group in s.customOrder) "Eigene Reihenfolge · wieder A–Z: Gruppe lange drücken"
                else "A–Z sortiert · am Griff ⋮⋮ ziehen = eigene Reihenfolge",
                Modifier.padding(bottom = 8.dp),
            )
        }
        items(shown, key = { it.id }) { f ->
            val r = s.resolutions[f.id]
            val ch = r?.channel
            ReorderableItem(reorder, key = f.id) { isDragging ->
            val item = this
            ListRow(
                modifier = if (isDragging) Modifier.background(Palette.PanelHigh, RoundedCornerShape(10.dp)) else Modifier,
                onClick = {
                    val pairs = favs.mapNotNull { fv -> s.resolutions[fv.id]?.channel?.let { fv to it } }
                    val idx = pairs.indexOfFirst { it.first.id == f.id }
                    if (idx >= 0) vm.play(pairs.map { it.second }, idx, pairs.map { it.first })
                },
                menu = menuFor(f),
                leading = {
                    Icon(
                        Icons.Rounded.DragIndicator, null, tint = Palette.Muted.copy(alpha = 0.7f),
                        modifier = with(item) {
                            Modifier.draggableHandle(
                                onDragStarted = { dragging = true },
                                onDragStopped = { dragging = false; vm.reorderGroup(group, order) },
                            ).size(22.dp)
                        },
                    )
                    Spacer(Modifier.width(8.dp))
                },
            ) {
                val sub = listOfNotNull(
                    ch?.channel?.name?.takeIf { it != f.label },
                    if (s.multiSource) s.sourceName(ch?.channel?.source) else null,
                ).joinToString(" · ")
                if (ch != null && ch.channel.kind == MediaKind.LIVE) {
                    LiveRowContent(vm, ch, f.label, sub)
                } else {
                    Logo(ch?.channel?.logo, f.label)
                    Spacer(Modifier.width(12.dp))
                    TwoLines(f.label, sub, Modifier.weight(1f))
                }
                StatusBadge(r)
            }
            }
        }
    }
}

@Composable
private fun SmartListContent(s: UiState, vm: AppViewModel, id: String) {
    val sl = s.smartLists.firstOrNull { it.id == id } ?: return
    val index = s.index
    var items by remember(sl, index) { mutableStateOf<List<IndexedChannel>>(emptyList()) }
    LaunchedEffect(sl, index) {
        items = if (index != null) withContext(Dispatchers.Default) { SmartLists.resolve(sl, index) } else emptyList()
    }
    Column {
        Hint("Füllt sich automatisch mit allem, was zu „${sl.query}“ passt (${items.size}).")
        Spacer(Modifier.height(8.dp))
        LazyColumn {
            itemsIndexed(items) { i, c ->
                ListRow(onClick = { vm.play(items, i) }) {
                    if (c.channel.kind == MediaKind.LIVE) LiveRowContent(vm, c, c.channel.name, c.channel.categoryName)
                    else { Logo(c.channel.logo, c.channel.name); Spacer(Modifier.width(12.dp)); TwoLines(c.channel.name, c.channel.categoryName, Modifier.weight(1f)) }
                }
            }
        }
    }
}

// ====================================================================== Live / Filme / Serien

/** Mehrfachauswahl in Listen (mehrere Sender/Filme auf einmal zu Favoriten). */
internal class Selection {
    var active by mutableStateOf(false)
    val items = mutableStateMapOf<String, IndexedChannel>()
    operator fun contains(c: IndexedChannel) = c.channel.uid in items
    fun toggle(c: IndexedChannel) { if (items.remove(c.channel.uid) == null) items[c.channel.uid] = c }
    fun start(c: IndexedChannel? = null) { active = true; items.clear(); c?.let { items[it.channel.uid] = it } }
    fun end() { active = false; items.clear() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SelectionBar(sel: Selection, all: List<IndexedChannel>, onAdd: () -> Unit) {
    if (!sel.active) return
    val everything = all.isNotEmpty() && all.all { it.channel.uid in sel.items }
    val buttons: @Composable () -> Unit = {
        SecondaryButton(if (everything) "Keine" else "Alle") {
            if (everything) all.forEach { sel.items.remove(it.channel.uid) } else all.forEach { sel.items[it.channel.uid] = it }
        }
        PrimaryButton("Zu Favoriten …", Icons.Rounded.Star, enabled = sel.items.isNotEmpty()) { onAdd() }
        SecondaryButton("Fertig") { sel.end() }
    }
    val frame = Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(10.dp)).background(Palette.Accent.copy(alpha = 0.12f))
        .padding(horizontal = 12.dp, vertical = 6.dp)
    if (LocalWide.current) {
        Row(frame, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Text("${sel.items.size} ausgewählt · Tippen = an/aus", color = Palette.Text, fontSize = 14.sp, modifier = Modifier.weight(1f))
            buttons()
        }
    } else {
        // iPhone hochkant: In einer Zeile bliebe für den Text kein Platz
        Column(frame) {
            Text("${sel.items.size} ausgewählt · Tippen = an/aus", color = Palette.Text, fontSize = 14.sp, modifier = Modifier.padding(vertical = 4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { buttons() }
        }
    }
}

@Composable
internal fun SelectMark(sel: Selection, c: IndexedChannel) {
    if (!sel.active) return
    Icon(if (c in sel) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, null,
        tint = if (c in sel) Palette.Accent else Palette.Muted, modifier = Modifier.padding(end = 10.dp).size(22.dp))
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun BrowseScreen(s: UiState, vm: AppViewModel, kind: MediaKind) {
    val typing = LocalFocusManager.current
    // Angefangene Filme/Serien bzw. zuletzt gesehene Sender als eigene Kategorie gleich nach „Alle“
    val known by vm.positions.collectAsState()
    val seen by vm.recents.collectAsState()
    val again = remember(if (kind == MediaKind.LIVE) seen else known, s.catalog, s.adultHidden, s.sourceFilter, kind) { vm.againCategory(kind, known, seen, s.sourceFilter) }
    val all = s.categories[kind].orEmpty().filter { s.sourceFilter == null || it.source == null || it.source == s.sourceFilter }
        .let { if (again == null || it.isEmpty()) it else it.take(1) + again + it.drop(1) }
    var menuFor by remember(kind) { mutableStateOf<IndexedChannel?>(null) }
    var catKey by remember(kind) { mutableStateOf<String?>(null) }
    var catFilter by remember(kind) { mutableStateOf("") }
    var favFor by remember { mutableStateOf<IndexedChannel?>(null) }
    var seriesFor by remember { mutableStateOf<IndexedChannel?>(null) }
    var programmeFor by remember { mutableStateOf<IndexedChannel?>(null) }
    var pastFor by remember { mutableStateOf<IndexedChannel?>(null) }
    var infoFor by remember { mutableStateOf<IndexedChannel?>(null) }
    val sel = remember(kind) { Selection() }
    var addMany by remember { mutableStateOf(false) }
    var query by remember(kind) { mutableStateOf("") }
    var results by remember(kind) { mutableStateOf<List<IndexedChannel>?>(null) }          // null = (noch) nichts gesucht
    LaunchedEffect(query, s.index, s.sourceFilter, kind) {
        val index = s.index
        if (query.trim().length < 2 || index == null) { results = null; return@LaunchedEffect }
        delay(100)
        val src = s.sourceFilter
        results = withContext(Dispatchers.Default) {
            index.search(query, limit = 300, kinds = setOf(kind), cancelled = { !isActive },
                exclude = { (s.adultHidden && vm.isAdult(it)) || (src != null && it.channel.source != src) }).map { it.item }
                .let { list -> at.streamdock.core.NaturalOrder.sort(list) { it.channel.name } }
        }
    }

    if (all.isEmpty()) {
        EmptyState(
            when (kind) { MediaKind.LIVE -> Icons.Rounded.Star; else -> Icons.Rounded.Search },
            if (s.busy) "Wird geladen …" else "Nichts gefunden",
            if (s.busy) (s.status ?: "") else "Für diese Auswahl gibt es keine Einträge. Prüfe in den Einstellungen Anbieter, Inhalte und Sprachen.",
        )
        return
    }
    val selected = all.firstOrNull { it.key == catKey } ?: all.first()
    // Beim ersten Buchstaben bleibt die Liste stehen – gesucht wird ab zwei
    val found = results?.takeIf { query.isNotBlank() }
    val items = found ?: selected.items.filter { s.sourceFilter == null || it.channel.source == s.sourceFilter }

    Column(Modifier.fillMaxSize()) {
        if (s.multiSource) {
            FlowRow(Modifier.padding(bottom = 6.dp)) {
                Chip("Alle Anbieter", s.sourceFilter == null) { vm.setSourceFilter(null) }
                s.active.forEach { p -> Chip(p.name, s.sourceFilter == p.id) { vm.setSourceFilter(p.id) } }
            }
        }
        SplitPane(if (found != null) "q" else selected.key, if (found != null) "Suche: $query" else selected.name, sideWidth = 280.dp, side = {
                OutlinedTextField(
                    catFilter, { catFilter = it }, singleLine = true, keyboardOptions = SearchKeyboard, keyboardActions = searchActions(), placeholder = { Text("Kategorie filtern", color = Palette.Muted) },
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                )
                val cats = if (catFilter.isBlank()) all else all.filter { it.name.contains(catFilter.trim(), ignoreCase = true) || it.key == "*" }
                LazyColumn(Modifier.weight(1f)) {
                    items(cats, key = { it.key }) { g ->
                        ListRow(onClick = { catKey = g.key; query = "" }, selected = found == null && g.key == selected.key) {
                            Text(g.name, color = Palette.Text, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            if (s.multiSource && g.source != null) Text(s.sourceName(g.source).orEmpty(), color = Palette.Muted, fontSize = 11.sp, maxLines = 1)
                            Spacer(Modifier.width(6.dp))
                            Text("${g.items.size}", color = Palette.Muted, fontSize = 12.sp)
                        }
                    }
                }
        }) {
            Column(Modifier.fillMaxSize()) {
              Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    query, { query = it }, singleLine = true, keyboardOptions = SearchKeyboard, keyboardActions = searchActions(), leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    placeholder = { Text(when (kind) { MediaKind.LIVE -> "Sender suchen"; MediaKind.MOVIE -> "Film suchen"; MediaKind.SERIES -> "Serie suchen" } + if (LocalWide.current) " (alle Kategorien)" else " …",
                        color = Palette.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.weight(1f).padding(bottom = 8.dp),
                )
                IconButton(onClick = { if (sel.active) sel.end() else sel.start() }) {
                    Icon(Icons.Rounded.Checklist, "Mehrere auswählen", tint = if (sel.active) Palette.Accent else Palette.Muted)
                }
              }
              SelectionBar(sel, items) { addMany = true }
              if (found?.isEmpty() == true) Hint("Nichts gefunden – anders schreiben oder kürzer suchen.")
              Box(Modifier.weight(1f).fillMaxWidth()) {
                val open = { i: Int, c: IndexedChannel ->
                    if (sel.active) sel.toggle(c) else if (kind == MediaKind.SERIES) seriesFor = c else vm.play(items, i)
                }
                if (kind == MediaKind.LIVE) {
                    LazyColumn(Modifier.fillMaxSize()) {
                        itemsIndexed(items) { i, c ->
                            ListRow(
                                onClick = { open(i, c) },
                                selected = sel.active && c in sel,
                                leading = if (sel.active) ({ SelectMark(sel, c) }) else null,
                                menu = listOfNotNull(
                                    "Zu Favoriten …" to { favFor = c },
                                    "Mehrere auswählen" to { sel.start(c) },
                                    "Programm & Erinnerungen …" to { programmeFor = c },
                                    if (vm.hasArchive(c)) "Vergangene Sendungen …" to { pastFor = c } else null,
                                    if (found == null && selected.key == "~zuletzt") "Aus dieser Liste entfernen" to { vm.forgetRecent(c) } else null,
                                ),
                            ) { LiveRowContent(vm, c, c.channel.name, c.channel.categoryName, favorite = vm.isFavorite(c)) }
                        }
                    }
                } else BoxWithConstraints {
                    LazyVerticalGrid(GridCells.Fixed(posterColumns(maxWidth, maxHeight)), Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        itemsIndexed(items) { i, c ->
                            val seen = if (kind == MediaKind.MOVIE) known[vm.resumeKey(c)] else null
                            Column(Modifier.clip(RoundedCornerShape(10.dp))
                                .background(if (sel.active && c in sel) Palette.Accent.copy(alpha = 0.18f) else androidx.compose.ui.graphics.Color.Transparent)
                                .combinedClickable(onClick = { typing.clearFocus(); open(i, c) }, onLongClick = { typing.clearFocus(); menuFor = c })
                                // Eigene Beschreibungen im Bild würden statt des Titels vorgelesen
                                .semantics { if (seen?.done == true) stateDescription = "angesehen" }) {
                                Box {
                                    Poster(c.channel.logo, c.channel.name, Modifier.fillMaxWidth().aspectRatio(2f / 3f))
                                    if (vm.isFavorite(c)) Icon(Icons.Rounded.Star, null, Modifier.padding(6.dp).size(20.dp).align(Alignment.TopEnd), tint = Palette.Warn)
                                    if (sel.active) Box(Modifier.padding(6.dp).align(Alignment.TopStart)) { SelectMark(sel, c) }
                                    else if (seen?.done == true) Icon(Icons.Rounded.CheckCircle, null, Modifier.padding(6.dp).size(20.dp).align(Alignment.TopStart), tint = Palette.Ok)
                                    if (seen != null && !seen.done && seen.share > 0f) {
                                        Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(androidx.compose.ui.graphics.Color(0xAA000000))) {
                                            Box(Modifier.fillMaxWidth(seen.share).fillMaxHeight().background(Palette.Accent))
                                        }
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(c.channel.name, color = Palette.Text, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f).padding(top = 6.dp, start = 2.dp))
                                    IconButton(onClick = { favFor = c }, modifier = Modifier.size(30.dp)) {
                                        Icon(Icons.Rounded.StarBorder, "Zu Favoriten", tint = Palette.Muted, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }
              }
            }
        }
    }
    favFor?.let { c -> ChooseGroupDialog("„${c.channel.name}“ zu Favoriten", s.editableGroups(), onDismiss = { favFor = null }) { vm.addFavorite(c, it) } }
    if (addMany) ChooseGroupDialog("${sel.items.size} zu Favoriten", s.editableGroups(), onDismiss = { addMany = false }) {
        vm.addFavorites(sel.items.values.toList(), it)
        sel.end()
    }
    menuFor?.let { c ->
        ActionDialog(c.channel.name, buildList<MenuAction> {
            val seen = if (kind == MediaKind.MOVIE) known[vm.resumeKey(c)] else null
            add((if (kind == MediaKind.SERIES) "Folgen anzeigen" else if (seen?.done == false) "Weiterschauen" else "Abspielen") to { if (kind == MediaKind.SERIES) seriesFor = c else vm.play(listOf(c), 0) })
            if (vm.hasInfo(c)) add("Infos zum Film" to { infoFor = c })
            if (seen?.done == false) add("Von vorn abspielen" to { vm.forgetPosition(c); vm.play(listOf(c), 0) })
            add("Zu Favoriten …" to { favFor = c })
            add("Mehrere auswählen" to { sel.start(c) })
            if (vm.hasPosition(c, known)) add("Als nicht angesehen markieren" to { vm.forgetPosition(c) })
        }) { menuFor = null }
    }
    seriesFor?.let { c -> EpisodesDialog(vm, c) { seriesFor = null } }
    programmeFor?.let { c -> ProgrammeDialog(vm, c, c.channel.name) { programmeFor = null } }
    pastFor?.let { c -> ArchiveDialog(vm, c, c.channel.name) { pastFor = null } }
    infoFor?.let { c -> FilmInfoDialog(vm, c) { infoFor = null } }
}

/** Spalten für Plakate: mindestens 160 dp breit, aber so schmal, dass eines samt Titel ganz in die Höhe passt (kleines Bild, iPhone quer). */
private fun posterColumns(width: Dp, height: Dp): Int {
    val fits = ((height - 50.dp) / 1.5f).coerceAtLeast(110.dp)
    return maxOf(((width + 14.dp) / 174.dp).toInt(), ceil(width / fits).toInt(), 1)
}

// ====================================================================== Suche

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SearchScreen(s: UiState, vm: AppViewModel) {
    var q by remember { mutableStateOf(IosShots.query.orEmpty()) }
    val enabled = buildList {
        if (s.prefs.loadLive) add(MediaKind.LIVE)
        if (s.prefs.loadMovies) add(MediaKind.MOVIE)
        if (s.prefs.loadSeries) add(MediaKind.SERIES)
    }
    var kind by remember { mutableStateOf<MediaKind?>(null) }
    var found by remember { mutableStateOf<List<IndexedChannel>?>(null) }                  // null = (noch) nichts gesucht
    val results = found.orEmpty()
    var favFor by remember { mutableStateOf<IndexedChannel?>(null) }
    var seriesFor by remember { mutableStateOf<IndexedChannel?>(null) }
    var programmeFor by remember { mutableStateOf<IndexedChannel?>(null) }
    var pastFor by remember { mutableStateOf<IndexedChannel?>(null) }
    var infoFor by remember { mutableStateOf<IndexedChannel?>(null) }
    val sel = remember { Selection() }
    var addMany by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    // Tastatur nicht für Store-Bilder öffnen
    LaunchedEffect(Unit) { if (!IosShots.active) runCatching { focus.requestFocus() } }
    LaunchedEffect(q, kind, s.index) {
        val index = s.index
        if (q.trim().length < 2 || index == null) { found = null; return@LaunchedEffect }
        delay(120)
        val kinds = kind?.let { setOf(it) } ?: enabled.toSet()
        found = withContext(Dispatchers.Default) {
            val hits = index.search(q, limit = 300, kinds = kinds, cancelled = { !isActive }, exclude = { s.adultHidden && vm.isAdult(it) })
            at.streamdock.core.NaturalOrder.sort(hits.map { it.item }) { it.channel.name }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                q, { q = it }, singleLine = true, keyboardOptions = SearchKeyboard, keyboardActions = searchActions(), leadingIcon = { Icon(Icons.Rounded.Search, null) },
                placeholder = { Text("Sender, Film oder Serie" + if (LocalWide.current) " – Tippfehler sind egal" else " …", color = Palette.Muted, maxLines = 1) },
                modifier = Modifier.weight(1f).focusRequester(focus),
            )
            IconButton(onClick = { if (sel.active) sel.end() else sel.start() }) {
                Icon(Icons.Rounded.Checklist, "Mehrere auswählen", tint = if (sel.active) Palette.Accent else Palette.Muted)
            }
        }
        Spacer(Modifier.height(8.dp))
        if (enabled.size > 1) {
            FlowRow {
                Chip("Alles", kind == null) { kind = null }
                enabled.forEach { k -> Chip(kindLabel(k), kind == k) { kind = k } }
            }
        }
        if (q.trim().length == 1) Hint("Mindestens 2 Zeichen eingeben …", Modifier.padding(top = 12.dp))
        else if (found?.isEmpty() == true) Hint("Nichts gefunden – anders schreiben oder kürzer suchen.", Modifier.padding(top = 12.dp))
        Spacer(Modifier.height(6.dp))
        SelectionBar(sel, results) { addMany = true }
        LazyColumn(Modifier.fillMaxSize()) {
            itemsIndexed(results) { i, c ->
                val menu = buildList<MenuAction> {
                    add("Zu Favoriten …" to { favFor = c })
                    add("Mehrere auswählen" to { sel.start(c) })
                    if (c.channel.kind == MediaKind.LIVE) add("Programm & Erinnerungen …" to { programmeFor = c })
                    if (vm.hasArchive(c)) add("Vergangene Sendungen …" to { pastFor = c })
                    if (vm.hasInfo(c)) add("Infos zum Film" to { infoFor = c })
                }
                ListRow(
                    selected = sel.active && c in sel,
                    leading = if (sel.active) ({ SelectMark(sel, c) }) else null,
                    onClick = {
                        if (sel.active) sel.toggle(c)
                        else when (c.channel.kind) {
                            MediaKind.SERIES -> seriesFor = c
                            MediaKind.LIVE -> { val same = results.filter { it.channel.kind == MediaKind.LIVE }; vm.play(same, same.indexOf(c)) }
                            MediaKind.MOVIE -> vm.play(listOf(c), 0)
                        }
                    },
                    menu = menu,
                ) {
                    val sub = listOfNotNull(kindLabel(c.channel.kind), c.channel.categoryName, if (s.multiSource) s.sourceName(c.channel.source) else null).joinToString(" · ")
                    if (c.channel.kind == MediaKind.LIVE) LiveRowContent(vm, c, c.channel.name, sub, favorite = vm.isFavorite(c))
                    else {
                        Poster(c.channel.logo, "", Modifier.size(width = 36.dp, height = 52.dp))
                        Spacer(Modifier.width(12.dp))
                        TwoLines(c.channel.name, sub, Modifier.weight(1f))
                    }
                }
            }
        }
    }
    favFor?.let { c -> ChooseGroupDialog("„${c.channel.name}“ zu Favoriten", s.editableGroups(), onDismiss = { favFor = null }) { vm.addFavorite(c, it) } }
    if (addMany) ChooseGroupDialog("${sel.items.size} zu Favoriten", s.editableGroups(), onDismiss = { addMany = false }) {
        vm.addFavorites(sel.items.values.toList(), it)
        sel.end()
    }
    seriesFor?.let { c -> EpisodesDialog(vm, c) { seriesFor = null } }
    programmeFor?.let { c -> ProgrammeDialog(vm, c, c.channel.name) { programmeFor = null } }
    pastFor?.let { c -> ArchiveDialog(vm, c, c.channel.name) { pastFor = null } }
    infoFor?.let { c -> FilmInfoDialog(vm, c) { infoFor = null } }
}

internal fun kindLabel(k: MediaKind) = when (k) { MediaKind.LIVE -> "Live"; MediaKind.MOVIE -> "Film"; MediaKind.SERIES -> "Serie" }

// ====================================================================== Dialoge

@Composable
internal fun ProgrammeDialog(vm: AppViewModel, c: IndexedChannel, label: String, onDismiss: () -> Unit) {
    val s by vm.state.collectAsState()
    var list by remember { mutableStateOf<List<XtreamClient.EpgEntry>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(c.channel.uid) {
        try { list = vm.programme(c) } catch (e: Exception) { error = e.message ?: "Programm nicht verfügbar" }
    }
    var past by remember { mutableStateOf(false) }
    if (past) { ArchiveDialog(vm, c, label, onDismiss); return }
    SimpleDialog(label, onDismiss) {
        val l = list
        val nowS = currentTimeMillis() / 1000
        if (vm.hasArchive(c)) { Chip("Vergangene Sendungen", false, Icons.Rounded.History) { past = true }; Spacer(Modifier.height(4.dp)) }
        when {
            error != null -> Hint(error!!, color = Palette.Error)
            l == null -> Hint("Programm wird geladen …")
            l.isEmpty() -> Hint("Für diesen Sender liefert der Anbieter kein Programm.")
            else -> LazyColumn(Modifier.heightIn(max = 460.dp)) {
                items(l) { e ->
                    val running = e.start <= nowS && (e.end == 0L || e.end > nowS)
                    ListRow(onClick = { if (running) { onDismiss(); vm.play(listOf(c), 0) } }) {
                        Text("${hm(e.start)}–${hm(e.end)}", color = if (running) Palette.Accent else Palette.Muted, fontSize = 13.sp, modifier = Modifier.width(96.dp))
                        Text(e.title, color = Palette.Text, fontSize = 14.sp, fontWeight = if (running) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (running && vm.canReplay(c, e)) TextButton(onClick = { onDismiss(); vm.playPast(c, e) }) { Text("Von Anfang an") }
                        else if (running) Badge("läuft", Palette.Ok)
                        else ReminderButtons(s, vm, c, e, label)
                    }
                }
            }
        }
    }
}

/**
 * Erinnern (Glocke) oder Umschalten (TV) für eine kommende Sendung; ist schon etwas gesetzt,
 * zeigt ein Symbol den Modus und ein Klick entfernt es.
 */
@Composable
internal fun ReminderButtons(s: UiState, vm: AppViewModel, c: IndexedChannel, e: XtreamClient.EpgEntry, label: String = c.channel.name) {
    val r = s.reminders.firstOrNull { it.id == "${c.channel.uid}@${e.start}" }
    if (r != null) {
        IconButton(onClick = { vm.removeReminder(r.id) }) {
            Icon(if (r.switch) Icons.Rounded.LiveTv else Icons.Rounded.Notifications,
                if (r.switch) "Umschalten entfernen" else "Erinnerung entfernen", tint = Palette.Warn)
        }
    } else {
        IconButton(onClick = { vm.addReminder(c, e, label) }) {
            Icon(Icons.Rounded.NotificationsNone, "Erinnern", tint = Palette.Muted)
        }
        IconButton(onClick = { vm.addReminder(c, e, label, switch = true) }) {
            Icon(Icons.Rounded.LiveTv, "Umschalten", tint = Palette.Muted)
        }
    }
}

@Composable
internal fun AlternativesDialog(s: UiState, vm: AppViewModel, f: Favorite, onDismiss: () -> Unit) {
    var options by remember(f) { mutableStateOf<List<IndexedChannel>?>(null) }
    LaunchedEffect(f, s.catalog) {
        options = withContext(Dispatchers.Default) {
            val alts = vm.alternatives(f)
            val hits = s.index?.search(f.label, limit = 25, kinds = setOf(f.kind))?.map { it.item }.orEmpty()
            (alts + hits).distinctBy { it.channel.uid }.take(40)
        }
    }
    val current = s.resolutions[f.id]?.channel?.channel?.uid
    SimpleDialog("Quelle für „${f.label}“", onDismiss) {
        val opts = options
        when {
            opts == null -> Hint("Suche Alternativen …")
            opts.isEmpty() -> Hint("Keine Alternativen gefunden.")
            else -> LazyColumn(Modifier.heightIn(max = 460.dp)) {
                items(opts, key = { it.channel.uid }) { c ->
                    ListRow(onClick = { vm.relink(f, c, takeOverAnchor = c.norm.key != f.anchorKey); onDismiss() }, selected = c.channel.uid == current) {
                        TwoLines(c.channel.name, listOfNotNull(c.channel.categoryName, s.sourceName(c.channel.source)).joinToString(" · "), Modifier.weight(1f))
                        if (c.norm.quality != Quality.UNKNOWN) Badge(c.norm.quality.name, Palette.Accent)
                    }
                }
            }
        }
    }
}

/** Was der Anbieter über einen Film weiß: Handlung, Jahr, Dauer, Mitwirkende. Abspielen geht gleich von hier, auch während es noch lädt. */
@Composable
internal fun FilmInfoDialog(vm: AppViewModel, c: IndexedChannel, onDismiss: () -> Unit) {
    var info by remember { mutableStateOf<MediaInfo?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val known by vm.positions.collectAsState()
    val started = known[vm.resumeKey(c)]?.takeIf { !it.done }
    LaunchedEffect(c.channel.uid) {
        try { info = vm.filmInfo(c) } catch (e: CancellationException) { throw e } catch (e: Exception) { error = e.message ?: "Infos nicht verfügbar" }
    }
    SimpleDialog(c.channel.name, onDismiss) {
        val i = info
        Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
            Row {
                Poster(c.channel.logo, "", Modifier.width(110.dp).aspectRatio(2f / 3f))
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    when {
                        error != null -> Hint(error!!, color = Palette.Error)
                        i == null -> Hint("Infos werden geladen …")
                        i.isEmpty -> Hint("Der Anbieter liefert zu diesem Film keine Infos.")
                        i.facts.isNotEmpty() -> Text(i.facts, color = Palette.Accent, fontSize = 14.sp)
                    }
                    Spacer(Modifier.height(12.dp))
                    PrimaryButton(if (started != null) "Weiterschauen" else "Abspielen") { onDismiss(); vm.play(listOf(c), 0) }
                    if (started != null) {
                        Spacer(Modifier.height(8.dp))
                        SecondaryButton("Von vorn") { onDismiss(); vm.forgetPosition(c); vm.play(listOf(c), 0) }
                    }
                }
            }
            if (i != null) {
                if (i.plot.isNotEmpty()) { Spacer(Modifier.height(14.dp)); Text(i.plot, color = Palette.Text, fontSize = 14.sp) }
                if (i.cast.isNotEmpty()) { Spacer(Modifier.height(10.dp)); Text("Mit ${i.cast}", color = Palette.Muted, fontSize = 13.sp) }
                if (i.director.isNotEmpty()) Text("Regie: ${i.director}", color = Palette.Muted, fontSize = 13.sp)
            }
        }
    }
}

@Composable
internal fun EpisodesDialog(vm: AppViewModel, series: IndexedChannel, onDismiss: () -> Unit) {
    var list by remember { mutableStateOf<List<XtreamClient.Episode>?>(null) }
    var info by remember { mutableStateOf<MediaInfo?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val known by vm.positions.collectAsState()
    LaunchedEffect(series.channel.uid) {
        try { list = vm.loadEpisodes(series.channel) { info = it } } catch (e: Exception) { error = e.message ?: "Folgen nicht verfügbar" }
    }
    SimpleDialog(series.channel.name, onDismiss) {
        val l = list
        when {
            error != null -> Hint(error!!, color = Palette.Error)
            l == null -> Hint("Folgen werden geladen …")
            l.isEmpty() -> Hint("Keine Folgen gefunden.")
            else -> {
                // Dort anfangen, wo man aufgehört hat: letzte Folge bzw. (ist die fertig) die nächste
                val next = remember(l) { vm.nextEpisode(series.channel, l) }
                val about = info?.takeIf { !it.isEmpty }
                if (about != null) {
                    if (about.facts.isNotEmpty()) Text(about.facts, color = Palette.Accent, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (about.plot.isNotEmpty()) Text(about.plot, color = Palette.Muted, fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(10.dp))
                }
                LazyColumn(Modifier.heightIn(max = if (about != null) 380.dp else 480.dp), state = rememberLazyListState((next - 2).coerceAtLeast(0))) {
                    itemsIndexed(l) { i, e ->
                        val seen = known[vm.episodeKey(series.channel, e)]
                        ListRow(onClick = { onDismiss(); vm.playEpisodes(series.channel, l, i) }, selected = i == next && vm.hasPosition(series, known),
                            modifier = Modifier.semantics { if (seen?.done == true) stateDescription = "angesehen" }) {
                            Text("S${e.season} E${e.number}", color = Palette.Accent, fontSize = 13.sp, modifier = Modifier.width(66.dp))
                            Text(e.title, color = Palette.Text, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            if (seen?.done == true) Icon(Icons.Rounded.CheckCircle, null, Modifier.size(18.dp), tint = Palette.Ok)
                            else seen?.left?.let { Text(it, color = Palette.Muted, fontSize = 13.sp) }
                        }
                    }
                }
            }
        }
    }
}
