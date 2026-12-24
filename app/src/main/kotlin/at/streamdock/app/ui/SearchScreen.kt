@file:OptIn(ExperimentalTvMaterial3Api::class)

package at.streamdock.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import at.streamdock.core.IndexedChannel
import at.streamdock.core.MediaKind
import at.streamdock.core.SearchIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import androidx.compose.material3.Text as M3Text

@Composable
fun SearchScreen(s: UiState, vm: AppViewModel) {
    val ctx = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    var query by rememberSaveable { mutableStateOf("") }
    val shotQuery by ShotControl.query.collectAsStateWithLifecycle()
    LaunchedEffect(shotQuery) { shotQuery?.let { query = it; ShotControl.query.value = null } }
    var filterName by rememberSaveable { mutableStateOf<String?>(null) }
    val filter = filterName?.let { MediaKind.valueOf(it) }
    var results by remember { mutableStateOf<List<SearchIndex.Hit>>(emptyList()) }
    var tookMs by remember { mutableStateOf(0L) }
    var tooLittleMemory by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<IndexedChannel?>(null) }
    var addFor by remember { mutableStateOf<IndexedChannel?>(null) }
    var seriesFor by remember { mutableStateOf<IndexedChannel?>(null) }
    var saveSmart by remember { mutableStateOf(false) }
    var programmeFor by remember { mutableStateOf<IndexedChannel?>(null) }
    var selecting by remember { mutableStateOf(false) }
    val chosen = remember { mutableStateMapOf<String, IndexedChannel>() }
    var addMany by remember { mutableStateOf(false) }
    BackHandler(enabled = selecting) { selecting = false; chosen.clear() }

    val index = s.index
    LaunchedEffect(query, filterName, index, s.sourceFilter) {
        tooLittleMemory = false
        if (index == null || query.trim().length < 2) { results = emptyList(); return@LaunchedEffect }
        delay(250)                                    // erst suchen, wenn kurz nichts getippt wird (schwache TV-Sticks)
        val favKeys = s.favorites.map { it.anchorKey }.toHashSet()
        val src = s.sourceFilter
        val t0 = System.currentTimeMillis()
        results = try {
            withContext(Dispatchers.Default) {
                index.search(
                    query, limit = 300,
                    kinds = filter?.let { setOf(it) },
                    exclude = { (s.adultHidden && vm.isAdult(it)) || (src != null && it.channel.source != src) },
                    boost = { if (it.norm.key in favKeys) 1.5 else if (it.channel.kind == MediaKind.LIVE) 0.3 else 0.0 },
                    cancelled = { !isActive },            // weitergetippt: alte Suche sofort aufgeben
                ).let { hits -> at.streamdock.core.NaturalOrder.sort(hits) { it.item.channel.name } }
            }
        } catch (e: OutOfMemoryError) {
            tooLittleMemory = true
            emptyList()
        }
        tookMs = System.currentTimeMillis() - t0
    }

    Column {
        OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            placeholder = { M3Text("Sender, Film oder Serie …") },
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
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp)) {
            FocusChip("Alles", filter == null) { filterName = null }
            FocusChip("Live-TV", filter == MediaKind.LIVE) { filterName = MediaKind.LIVE.name }
            FocusChip("Filme", filter == MediaKind.MOVIE) { filterName = MediaKind.MOVIE.name }
            FocusChip("Serien", filter == MediaKind.SERIES) { filterName = MediaKind.SERIES.name }
            if (query.isNotBlank()) FocusChip("Als Smart-Liste", false, icon = Icons.Rounded.Bolt) { saveSmart = true }
        }
        SourceFilterRow(s, vm)
        if (query.isBlank()) {
            Hint("Tippfehler, Bindestriche und Abkürzungen sind egal: „sprot eins“, „sport1“, „sport-eins“ finden alle den richtigen Sender.")
        } else if (query.trim().length < 2) {
            Hint("Mindestens 2 Zeichen eingeben …")
        } else if (tooLittleMemory) {
            Hint("Zu wenig Speicher auf diesem Gerät für diese Suche – genauer suchen oder unter Einstellungen → Inhalte Filme/Serien abwählen.")
        } else {
            Hint("${results.size} Treffer · $tookMs ms")
        }
        Spacer(Modifier.height(6.dp))
        if (selecting) SelectionBar(chosen.size, onAdd = { if (chosen.isNotEmpty()) addMany = true },
            onAll = { results.forEach { chosen[it.item.channel.uid] = it.item } }, onDone = { selecting = false; chosen.clear() },
            everything = results.isNotEmpty() && results.all { it.item.channel.uid in chosen },
            onNone = { results.forEach { chosen.remove(it.item.channel.uid) } })
        val listState = androidx.compose.foundation.lazy.rememberLazyListState()
        val wrap = rememberWrapNav(listState)
        LazyColumn(state = listState, contentPadding = ContentPadding) {
            itemsIndexed(results) { ri, hit ->
                val c = hit.item
                FocusItem(
                    modifier = Modifier.wrapNav(if (selecting) null else wrap, ri, results.size),
                    selected = selecting && c.channel.uid in chosen,
                    onClick = {
                        if (selecting) { if (chosen.remove(c.channel.uid) == null) chosen[c.channel.uid] = c }
                        else if (c.channel.kind == MediaKind.SERIES) seriesFor = c
                        else {
                            val sameKind = results.map { it.item }.filter { it.channel.kind == c.channel.kind }
                            vm.play(sameKind, sameKind.indexOf(c))
                        }
                    },
                    onLongClick = { menuFor = c },
                ) {
                    if (selecting) {
                        SdIcon(if (c.channel.uid in chosen) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                            tint = if (c.channel.uid in chosen) accentOrContent() else LocalMuted())
                        Spacer(Modifier.width(10.dp))
                    }
                    val sub = listOfNotNull(
                        c.channel.kind.label(), c.channel.categoryName,
                        if (s.multiSource && s.sourceFilter == null) s.sourceName(c.channel.source) else null,
                    ).joinToString(" · ")
                    if (c.channel.kind == MediaKind.LIVE) LiveRowContent(vm, c, c.channel.name, sub, vm.isFavorite(c))
                    else {
                        Logo(c.channel.logo, c.channel.name)
                        TwoLines(c.channel.name, sub)
                        if (vm.isFavorite(c)) SdIcon(Icons.Rounded.Star, size = 18.dp, tint = Palette.Warn)
                    }
                }
            }
        }
    }

    menuFor?.let { c ->
        ActionDialog(
            c.channel.name,
            buildList<Pair<String, () -> Unit>> {
                add((if (c.channel.kind == MediaKind.SERIES) "Episoden anzeigen" else "Abspielen") to {
                    if (c.channel.kind == MediaKind.SERIES) seriesFor = c else vm.play(listOf(c), 0)
                })
                if (c.channel.kind == MediaKind.LIVE) add("Programm & Erinnerungen …" to { programmeFor = c })
                add("Zu Favoriten …" to { addFor = c })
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
    if (saveSmart) {
        TextInputDialog("Smart-Liste", "Name der Liste", initial = query, confirm = "Speichern", onDismiss = { saveSmart = false }) { title ->
            vm.addSmartList(title, query, filter?.let { setOf(it) } ?: setOf(MediaKind.LIVE))
        }
    }
}
