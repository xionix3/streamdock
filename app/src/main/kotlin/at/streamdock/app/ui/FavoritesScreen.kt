@file:OptIn(ExperimentalTvMaterial3Api::class)

package at.streamdock.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextAlign
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import at.streamdock.core.Favorite
import at.streamdock.core.IndexedChannel
import at.streamdock.core.MatchMethod
import at.streamdock.core.Quality
import at.streamdock.core.Resolution
import at.streamdock.core.SmartLists

@Composable
fun FavoritesScreen(s: UiState, vm: AppViewModel) {
    val ui = LocalUi.current
    var selected by rememberSaveable { mutableStateOf("") }
    var favMenu by remember { mutableStateOf<Favorite?>(null) }
    var groupMenu by remember { mutableStateOf<String?>(null) }
    var altFor by remember { mutableStateOf<Favorite?>(null) }
    var moveFor by remember { mutableStateOf<Favorite?>(null) }
    var copyFor by remember { mutableStateOf<Favorite?>(null) }
    var renameGroup by remember { mutableStateOf<String?>(null) }
    var deleteGroup by remember { mutableStateOf<String?>(null) }
    var newGroup by remember { mutableStateOf(false) }
    var programmeFor by remember { mutableStateOf<Pair<IndexedChannel, String>?>(null) }
    var infoFor by remember { mutableStateOf<IndexedChannel?>(null) }
    var pastFor by remember { mutableStateOf<Pair<IndexedChannel, String>?>(null) }
    var showHidden by rememberSaveable { mutableStateOf(false) }
    var unlock by remember { mutableStateOf(false) }
    var unmarkAdult by remember { mutableStateOf<String?>(null) }

    // Ausgeblendete Gruppen nur auf Wunsch (zum Wieder-Einblenden), gesperrte Erwachsenen-Gruppen gar nicht
    val editable = s.editableGroups()
    val hiddenCount = editable.count { it in s.hiddenGroups }
    val locked = s.lockedGroups()
    val listGroups = editable.filter { showHidden || it !in s.hiddenGroups }
    fun label(g: String) = buildString {
        append(g)
        if (g in s.adultGroups) append(" · 18+")
        if (g in s.hiddenGroups) append(" · ausgeblendet")
    }

    // Ohne Auswahl die erste Gruppe mit Inhalt zeigen (nicht die leere Standardgruppe)
    val validKeys = listGroups.map { "g:$it" } + s.smartLists.map { "s:${it.id}" }
    val firstFilled = listGroups.firstOrNull { g -> s.favorites.any { it.group == g } }?.let { "g:$it" }
    val current = when {
        selected in validKeys -> selected
        firstFilled != null -> firstFilled
        else -> validKeys.firstOrNull() ?: "g:${Favorite.DEFAULT_GROUP}"
    }

    if (s.favorites.isEmpty() && s.smartLists.isEmpty()) {
        EmptyState(
            Icons.Rounded.StarBorder, "Noch keine Favoriten",
            "Favoriten merken sich den Sender selbst – nicht nur die Stream-Nummer. Wenn dein Anbieter die Liste umbaut " +
                "(HD → FHD, neue IDs, andere Präfixe, neue Event-Namen), werden sie automatisch neu zugeordnet.",
        ) {
            ActionButton("Österreich & Deutschland einrichten", icon = Icons.Rounded.AutoAwesome) { vm.setupDachPreset() }
            Spacer(Modifier.height(10.dp))
            Hint("ORF, ServusTV, ATV, PULS 4, ARD/ZDF, Private, Sky, DAZN, Eurosport … – was dein Anbieter davon hat.", textAlign = TextAlign.Center)
            Spacer(Modifier.height(6.dp))
            Hint("Oder in Live-TV / Suche einen Sender lange drücken → „Zu Favoriten“.", textAlign = TextAlign.Center)
        }
    } else if (ui.phone) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 10.dp)) {
                listGroups.forEach { g ->
                    val n = s.favorites.count { it.group == g }
                    FocusChip("${label(g)}  $n", current == "g:$g", onLongClick = { groupMenu = "g:$g" }) { selected = "g:$g" }
                }
                s.smartLists.forEach { sl ->
                    FocusChip(sl.title, current == "s:${sl.id}", icon = Icons.Rounded.Bolt, onLongClick = { groupMenu = "s:${sl.id}" }) {
                        selected = "s:${sl.id}"
                    }
                }
                FocusChip("Neu", false, icon = Icons.Rounded.Add) { newGroup = true }
                if (hiddenCount > 0) FocusChip("Ausgeblendete ($hiddenCount)", showHidden, icon = Icons.Rounded.VisibilityOff) { showHidden = !showHidden }
                if (locked > 0) FocusChip("Gesperrt ($locked)", false, icon = Icons.Rounded.Lock) { unlock = true }
            }
            GroupOrSmart(s, vm, current) { favMenu = it }
        }
    } else {
        Row(Modifier.fillMaxSize()) {
            val groupState = androidx.compose.foundation.lazy.rememberLazyListState()
            val groupWrap = rememberWrapNav(groupState)
            // rundherum über die ganze Spalte: Gruppen, Smart-Listen, „Neue Gruppe“, Ausgeblendete, Gesperrt
            val nG = listGroups.size
            val nS = s.smartLists.size
            val iHidden = nG + nS + 1
            val iLocked = iHidden + (if (hiddenCount > 0) 1 else 0)
            val total = iLocked + (if (locked > 0) 1 else 0)
            LazyColumn(Modifier.width(if (ui.tv) 280.dp else 240.dp).fillMaxHeight(), state = groupState, contentPadding = ContentPadding) {
                itemsIndexed(listGroups, key = { _, g -> "g:$g" }) { gi, g ->
                    val count = s.favorites.count { it.group == g }
                    FocusItem(onClick = { selected = "g:$g" }, onLongClick = { groupMenu = "g:$g" }, selected = current == "g:$g",
                        modifier = Modifier.wrapNav(groupWrap, gi, total)) {
                        SdIcon(
                            when {
                                g in s.hiddenGroups -> Icons.Rounded.VisibilityOff
                                g in s.adultGroups -> Icons.Rounded.Lock
                                g == "Österreich" || g == "Deutschland" -> Icons.Rounded.Public
                                else -> Icons.Rounded.Folder
                            },
                            size = 20.dp, tint = LocalMuted(),
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(if (g in s.adultGroups) "$g · 18+" else g, Modifier.weight(1f), maxLines = 1)
                        Text("$count", color = LocalMuted(), fontSize = 14.sp)
                    }
                }
                itemsIndexed(s.smartLists, key = { _, sl -> "s:${sl.id}" }) { si, sl ->
                    FocusItem(onClick = { selected = "s:${sl.id}" }, onLongClick = { groupMenu = "s:${sl.id}" }, selected = current == "s:${sl.id}",
                        modifier = Modifier.wrapNav(groupWrap, nG + si, total)) {
                        SdIcon(Icons.Rounded.Bolt, size = 20.dp, tint = Palette.Warn)
                        Spacer(Modifier.width(12.dp))
                        Text(sl.title, Modifier.weight(1f), maxLines = 1)
                    }
                }
                item {
                    FocusItem(onClick = { newGroup = true }, modifier = Modifier.wrapNav(groupWrap, nG + nS, total)) {
                        SdIcon(Icons.Rounded.Add, size = 20.dp, tint = LocalMuted())
                        Spacer(Modifier.width(12.dp))
                        Text("Neue Gruppe", color = LocalMuted())
                    }
                }
                if (hiddenCount > 0) item {
                    FocusItem(onClick = { showHidden = !showHidden }, selected = showHidden, modifier = Modifier.wrapNav(groupWrap, iHidden, total)) {
                        SdIcon(Icons.Rounded.VisibilityOff, size = 20.dp, tint = LocalMuted())
                        Spacer(Modifier.width(12.dp))
                        Text(if (showHidden) "Ausgeblendete verbergen" else "Ausgeblendete zeigen ($hiddenCount)", color = LocalMuted())
                    }
                }
                if (locked > 0) item {
                    FocusItem(onClick = { unlock = true }, modifier = Modifier.wrapNav(groupWrap, iLocked, total)) {
                        SdIcon(Icons.Rounded.Lock, size = 20.dp, tint = LocalMuted())
                        Spacer(Modifier.width(12.dp))
                        Text("Gesperrt ($locked) – freischalten", color = LocalMuted())
                    }
                }
            }
            Spacer(Modifier.width(20.dp))
            Column(Modifier.weight(1f)) { GroupOrSmart(s, vm, current) { favMenu = it } }
        }
    }

    favMenu?.let { f ->
        val r = s.resolutions[f.id]
        val ch = r?.channel
        val actions = buildList<Pair<String, () -> Unit>> {
            if (ch != null && ch.channel.kind == at.streamdock.core.MediaKind.LIVE) add("Programm & Erinnerungen …" to { programmeFor = ch to f.label })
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
        ActionDialog(f.label, actions) { favMenu = null }
    }
    altFor?.let { f -> AlternativesDialog(s, vm, f) { altFor = null } }
    programmeFor?.let { (c, label) -> ProgrammeDialog(s, vm, c, label) { programmeFor = null } }
    infoFor?.let { c -> FilmInfoDialog(vm, c) { infoFor = null } }
    pastFor?.let { (c, label) -> ArchiveDialog(vm, c, label) { pastFor = null } }
    moveFor?.let { f ->
        ChooseGroupDialog("„${f.label}“ verschieben nach", editable.filter { it != f.group }, onDismiss = { moveFor = null }) { g ->
            vm.changeGroup(f, g)
        }
    }
    copyFor?.let { f ->
        ChooseGroupDialog("„${f.label}“ kopieren nach", editable.filter { it != f.group }, onDismiss = { copyFor = null }) { g ->
            vm.copyToGroup(f, g)
        }
    }
    groupMenu?.let { key ->
        if (key.startsWith("s:")) {
            val id = key.removePrefix("s:")
            ActionDialog("Smart-Liste", listOf("Smart-Liste löschen" to { vm.deleteSmartList(id) })) { groupMenu = null }
        } else {
            val g = key.removePrefix("g:")
            ActionDialog(
                g,
                listOfNotNull(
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
            ) { groupMenu = null }
        }
    }
    if (unlock) UnlockAdultDialog(s, vm) { unlock = false }
    unmarkAdult?.let { g ->
        PinDialog("„$g“ für alle freigeben", "Die Gruppe ist dann auch ohne Freischalten sichtbar.", onDismiss = { unmarkAdult = null }) { pin ->
            vm.setGroupAdult(g, false, pin)
        }
    }
    deleteGroup?.let { g ->
        ConfirmDialog("„$g“ löschen?", groupDeleteText(s, g), "Löschen", onDismiss = { deleteGroup = null }) { vm.deleteGroup(g) }
    }
    renameGroup?.let { g ->
        TextInputDialog("Gruppe umbenennen", "Name", initial = g, onDismiss = { renameGroup = null }) { n ->
            vm.renameGroup(g, n)
            selected = "g:${n.trim()}"
        }
    }
    if (newGroup) {
        TextInputDialog("Neue Gruppe", "Name", onDismiss = { newGroup = false }) {
            vm.addGroup(it)
            selected = "g:${it.trim()}"
        }
    }
}

@Composable
private fun GroupOrSmart(s: UiState, vm: AppViewModel, key: String, onMenu: (Favorite) -> Unit) {
    if (key.startsWith("s:")) SmartListContent(s, vm, key.removePrefix("s:"))
    else GroupContent(s, vm, key.removePrefix("g:"), onMenu)
}

@Composable
private fun GroupContent(s: UiState, vm: AppViewModel, group: String, onMenu: (Favorite) -> Unit) {
    val ctx = LocalContext.current
    val ui = LocalUi.current
    val favs = s.groupFavorites(group)
    if (!ui.phone) Title(group)
    if (favs.isEmpty()) {
        Hint("Noch leer. In Live-TV, Filme oder Suche einen Eintrag lange drücken → „Zu Favoriten“.")
        return
    }
    // Sortieren per Finger (Handy/Tablet): am Griff ≡ rechts ziehen. Am TV über das Menü („Nach oben/unten“).
    val touch = !ui.tv
    Hint(
        if (group in s.customOrder) "Eigene Reihenfolge · wieder A–Z über das Menü der Gruppe"
        else if (touch) "A–Z sortiert · am Griff ≡ ziehen = eigene Reihenfolge"
        else "A–Z sortiert · Eintrag → Menü → Nach oben/unten = eigene Reihenfolge",
    )
    val listState = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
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
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
    val shown = order.mapNotNull { byId[it] } + favs.filter { it.id !in order }

    val wrap = rememberWrapNav(listState)
    LazyColumn(state = listState, contentPadding = ContentPadding) {
        itemsIndexed(shown, key = { _, f -> f.id }) { fi, f ->
            val r = s.resolutions[f.id]
            val ch = r?.channel
            ReorderableItem(reorder, key = f.id, enabled = touch) { isDragging ->
                val item = this
                FocusItem(
                    modifier = (if (isDragging) Modifier.background(Palette.PanelHigh, RoundedCornerShape(12.dp)) else Modifier)
                        .wrapNav(wrap, fi, shown.size),
                    onClick = {
                        val pairs = favs.mapNotNull { fv -> s.resolutions[fv.id]?.channel?.let { fv to it } }
                        val idx = pairs.indexOfFirst { it.first.id == f.id }
                        if (idx >= 0) vm.play(pairs.map { it.second }, idx, pairs.map { it.first }) else onMenu(f)
                    },
                    onLongClick = { onMenu(f) },
                ) {
                    val sub = listOfNotNull(
                        ch?.channel?.name?.takeIf { it != f.label },
                        if (s.multiSource) s.sourceName(ch?.channel?.source) else null,
                    ).joinToString(" · ")
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        if (ch != null && ch.channel.kind == at.streamdock.core.MediaKind.LIVE) {
                            LiveRowContent(vm, ch, f.label, sub, favorite = false) { StatusBadge(r) }
                        } else {
                            Logo(ch?.channel?.logo, f.label)
                            TwoLines(f.label, sub)
                            StatusBadge(r)
                        }
                    }
                    if (touch) {
                        SdIcon(
                            Icons.Rounded.DragHandle, size = 28.dp, tint = LocalMuted(),
                            modifier = with(item) { Modifier.padding(start = 4.dp).draggableHandle(
                                onDragStarted = {
                                    dragging = true
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                },
                                onDragStopped = {
                                    dragging = false
                                    vm.reorderGroup(group, order)
                                },
                            ).padding(6.dp) },
                        )
                    }
                }
            }
        }
    }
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

@Composable
private fun SmartListContent(s: UiState, vm: AppViewModel, id: String) {
    val ctx = LocalContext.current
    val sl = s.smartLists.firstOrNull { it.id == id } ?: return
    val index = s.index
    var items by remember(sl, index) { mutableStateOf<List<IndexedChannel>>(emptyList()) }
    LaunchedEffect(sl, index) {
        items = if (index != null) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { SmartLists.resolve(sl, index) } else emptyList()
    }
    if (!LocalUi.current.phone) Title(sl.title)
    Hint("Füllt sich automatisch mit allem, was zu „${sl.query}“ passt (${items.size}).")
    Spacer(Modifier.height(8.dp))
    val smartState = androidx.compose.foundation.lazy.rememberLazyListState()
    val smartWrap = rememberWrapNav(smartState)
    LazyColumn(state = smartState, contentPadding = ContentPadding) {
        itemsIndexed(items) { i, c ->
            FocusItem(onClick = { vm.play(items, i) }, modifier = Modifier.wrapNav(smartWrap, i, items.size)) {
                if (c.channel.kind == at.streamdock.core.MediaKind.LIVE) LiveRowContent(vm, c, c.channel.name, c.channel.categoryName, favorite = false)
                else { Logo(c.channel.logo, c.channel.name); TwoLines(c.channel.name, c.channel.categoryName) }
            }
        }
    }
}

/** Andere Quellen desselben Senders (auch bei anderen Anbietern) + ähnliche Treffer. */
@Composable
private fun AlternativesDialog(s: UiState, vm: AppViewModel, f: Favorite, onDismiss: () -> Unit) {
    var options by remember(f, s.catalog) { mutableStateOf<List<IndexedChannel>?>(null) }
    LaunchedEffect(f, s.catalog) {
        options = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val alts = vm.alternatives(f)
            val hits = s.index?.search(f.label, limit = 25, kinds = setOf(f.kind))?.map { it.item }.orEmpty()
            (alts + hits).distinctBy { it.channel.uid }.take(40)
        }
    }
    val current = s.resolutions[f.id]?.channel?.channel?.uid
    val opts = options
    if (opts == null) {
        DialogFrame("Quelle für „${f.label}“", onDismiss) { Hint("Suche Alternativen …") }
        return
    }
    if (opts.isEmpty()) {
        ActionDialog("Keine Alternativen gefunden", listOf("OK" to {})) { onDismiss() }
        return
    }
    DialogFrame("Quelle für „${f.label}“", onDismiss) {
        LazyColumn(Modifier.heightIn(max = 460.dp)) {
            items(opts, key = { it.channel.uid }) { c ->
                FocusItem(
                    onClick = { vm.relink(f, c, takeOverAnchor = c.norm.key != f.anchorKey); onDismiss() },
                    selected = c.channel.uid == current,
                ) {
                    TwoLines(c.channel.name, listOfNotNull(c.channel.categoryName, s.sourceName(c.channel.source)).joinToString(" · "))
                    if (c.norm.quality != Quality.UNKNOWN) Badge(c.norm.quality.name, Palette.Accent)
                }
            }
        }
    }
}
