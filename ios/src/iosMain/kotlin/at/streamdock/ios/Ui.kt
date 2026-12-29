package at.streamdock.ios

import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.geometry.Offset
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import at.streamdock.app.sys.hhmm
import at.streamdock.app.sys.localTime
import at.streamdock.app.sys.pad2

internal object Palette {
    val Background = Color(0xFF0B0D10)
    val Panel = Color(0xFF14171C)
    val PanelHigh = Color(0xFF1D2229)
    val Line = Color(0xFF262C35)
    val Accent = Color(0xFF4FC3F7)
    val OnAccent = Color(0xFF061018)
    val Text = Color(0xFFE8EAED)
    val Muted = Color(0xFF8E98A3)
    val Warn = Color(0xFFFFB74D)
    val Error = Color(0xFFEF5350)
    val Ok = Color(0xFF81C784)
}

internal fun hm(epochSeconds: Long): String = hhmm(epochSeconds * 1000)

/** "21.11. 20:15" */
internal fun dayTime(epochMillis: Long): String = localTime(epochMillis).let { "${pad2(it.day)}.${pad2(it.month)}. ${pad2(it.hour)}:${pad2(it.minute)}" }

@Composable
internal fun StreamDockTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Palette.Accent, onPrimary = Palette.OnAccent,
            secondary = Palette.Accent, onSecondary = Palette.OnAccent,
            background = Palette.Background, onBackground = Palette.Text,
            surface = Palette.Panel, onSurface = Palette.Text,
            surfaceVariant = Palette.PanelHigh, onSurfaceVariant = Palette.Muted,
            surfaceContainer = Palette.Panel, surfaceContainerHigh = Palette.PanelHigh,
            surfaceContainerHighest = Palette.PanelHigh, surfaceContainerLow = Palette.Panel,
            outline = Palette.Line, outlineVariant = Palette.Line, error = Palette.Error,
        ),
        content = content,
    )
}

/** Menüeintrag: (Text, Aktion). */
internal typealias MenuAction = Pair<String, () -> Unit>

/** Listenzeile: Tippen = Aktion, lange drücken oder ⋮ = Menü. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ListRow(
    onClick: () -> Unit,
    menu: List<MenuAction> = emptyList(),
    selected: Boolean = false,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    var open by remember { mutableStateOf(false) }
    val typing = LocalFocusManager.current                // Tastatur eines Suchfelds zu: Sie läge sonst über Bild, Menü und Dialog
    val showMenu = { typing.clearFocus(); open = true }
    val row = @Composable {
        Row(
            modifier.fillMaxWidth().padding(vertical = 1.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(
                    when {
                        selected -> Palette.Accent.copy(alpha = 0.16f)
                        hovered -> Palette.PanelHigh
                        else -> Color.Transparent
                    },
                )
                .hoverable(hover)
                .combinedClickable(onClick = { typing.clearFocus(); onClick() }, onLongClick = if (menu.isNotEmpty()) showMenu else null)
                .semantics { if (selected) this.selected = true }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            leading?.invoke()
            content()
            if (menu.isNotEmpty()) {
                Box {
                    IconButton(onClick = showMenu, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Rounded.MoreVert, "Menü", tint = if (hovered || open) Palette.Text else Palette.Muted.copy(alpha = 0.5f))
                    }
                    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                        menu.forEach { (label, action) ->
                            DropdownMenuItem(text = { Text(label) }, onClick = { open = false; action() })
                        }
                    }
                }
            }
        }
    }
    row()
}

@Composable
internal fun Logo(url: String?, name: String, size: Dp = 44.dp) {
    Box(
        Modifier.size(size).clip(RoundedCornerShape(8.dp)).background(Palette.PanelHigh),
        contentAlignment = Alignment.Center,
    ) {
        // Anfangsbuchstaben bzw. Titel im leeren Bild nicht vorlesen – der Name steht daneben
        Text(initials(name), color = Palette.Muted, fontSize = (size.value * 0.32f).sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.clearAndSetSemantics { })
        if (!url.isNullOrBlank()) {
            AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(4.dp))
        }
    }
}

internal fun initials(name: String): String =
    name.split(' ', '-', '|', ':').filter { it.isNotBlank() && it[0].isLetterOrDigit() }.take(2)
        .joinToString("") { it.take(1).uppercase() }.ifEmpty { "?" }

@Composable
internal fun Poster(url: String?, name: String, modifier: Modifier = Modifier) {
    Box(modifier.clip(RoundedCornerShape(10.dp)).background(Palette.PanelHigh), contentAlignment = Alignment.Center) {
        Text(name, color = Palette.Muted, fontSize = 13.sp, textAlign = TextAlign.Center, maxLines = 4, modifier = Modifier.padding(8.dp).clearAndSetSemantics { })
        if (!url.isNullOrBlank()) {
            AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}

@Composable
internal fun TwoLines(title: String, sub: String?, modifier: Modifier = Modifier, lines: Int = 1) {       // lines > 1: Erklärungen in den Einstellungen
    Column(modifier) {
        Text(title, color = Palette.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = minOf(lines, 2), overflow = TextOverflow.Ellipsis)
        if (!sub.isNullOrBlank()) Text(sub, color = Palette.Muted, fontSize = 13.sp, maxLines = lines, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun Badge(text: String, color: Color) {
    Box(
        Modifier.padding(start = 6.dp).clip(RoundedCornerShape(6.dp)).background(color.copy(alpha = 0.16f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) { Text(text, color = color, fontSize = 12.sp, fontWeight = FontWeight.Medium) }
}

@Composable
internal fun Hint(text: String, modifier: Modifier = Modifier, color: Color = Palette.Muted) {
    Text(text, color = color, fontSize = 14.sp, lineHeight = 20.sp, modifier = modifier)
}

@Composable
internal fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, color = Palette.Text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, modifier = modifier.padding(bottom = 12.dp))
}

@Composable
internal fun Chip(text: String, selected: Boolean, icon: ImageVector? = null, onClick: () -> Unit) {
    Row(
        Modifier.padding(end = 6.dp, bottom = 6.dp).clip(RoundedCornerShape(50))
            .background(if (selected) Palette.Accent.copy(alpha = 0.18f) else Palette.PanelHigh)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { Icon(icon, null, Modifier.size(16.dp), tint = if (selected) Palette.Accent else Palette.Muted); Spacer(Modifier.width(6.dp)) }
        Text(text, color = if (selected) Palette.Accent else Palette.Text, fontSize = 13.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
    }
}

@Composable
internal fun PrimaryButton(text: String, icon: ImageVector? = null, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)) {
        if (icon != null) { Icon(icon, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)) }
        Text(text)
    }
}

@Composable
internal fun SecondaryButton(text: String, icon: ImageVector? = null, danger: Boolean = false, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = if (danger) Palette.Error else Palette.Text),
    ) {
        if (icon != null) { Icon(icon, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)) }
        Text(text)
    }
}

@Composable
internal fun EmptyState(icon: ImageVector, title: String, text: String, actions: @Composable ColumnScope.() -> Unit = {}) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        // iPhone quer: höher als der Platz – dann scrollen statt die Knöpfe abzuschneiden
        Column(Modifier.widthIn(max = 520.dp).verticalScroll(rememberScrollState()).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null, Modifier.size(56.dp), tint = Palette.Accent)
            Spacer(Modifier.height(16.dp))
            Text(title, color = Palette.Text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Text(text, color = Palette.Muted, fontSize = 15.sp, lineHeight = 22.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(20.dp))
            actions()
        }
    }
}

/** Einfacher Dialog mit Inhalt und Schließen. */
@Composable
internal fun SimpleDialog(title: String, onDismiss: () -> Unit, confirm: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, maxLines = 3, overflow = TextOverflow.Ellipsis) },
        text = { Column(Modifier.widthIn(max = 560.dp).closesKeyboard()) { content() } },
        confirmButton = { confirm?.invoke() ?: TextButton(onClick = onDismiss) { Text("Schließen") } },
        dismissButton = if (confirm != null) ({ TextButton(onClick = onDismiss) { Text("Abbrechen") } }) else null,
        containerColor = Palette.Panel,
    )
}

/** Auswahl aus einer Liste von Aktionen. */
@Composable
internal fun ActionDialog(title: String, actions: List<MenuAction>, onDismiss: () -> Unit) {
    SimpleDialog(title, onDismiss) {
        LazyColumn(Modifier.heightIn(max = 420.dp)) {
            items(actions) { (label, action) ->
                ListRow(onClick = { action(); onDismiss() }) { Text(label, color = Palette.Text, fontSize = 15.sp) }
            }
        }
    }
}

@Composable
internal fun TextInputDialog(title: String, label: String, initial: String = "", onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var v by remember { mutableStateOf(initial) }
    SimpleDialog(
        title, onDismiss,
        confirm = { TextButton(onClick = { if (v.isNotBlank()) { onOk(v.trim()); onDismiss() } }) { Text("OK") } },
    ) {
        OutlinedTextField(v, { v = it }, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
internal fun ChooseGroupDialog(title: String, groups: List<String>, onDismiss: () -> Unit, onChoose: (String) -> Unit) {
    var creating by remember { mutableStateOf(false) }
    if (creating) {
        TextInputDialog("Neue Gruppe", "Name der Gruppe", onDismiss = onDismiss) { onChoose(it) }
        return
    }
    ActionDialog(title, groups.map { g -> g to { onChoose(g) } } + ("+ Neue Gruppe …" to { creating = true }), onDismiss = {
        if (!creating) onDismiss()
    })
}

@Composable
internal fun Field(value: String, onChange: (String) -> Unit, label: String, password: Boolean = false, placeholder: String? = null) {
    OutlinedTextField(
        value, onChange, label = { Text(label) }, singleLine = true,
        placeholder = placeholder?.let { { Text(it, color = Palette.Muted) } },
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
    )
}

@Composable
internal fun Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().padding(bottom = 16.dp).clip(RoundedCornerShape(14.dp)).background(Palette.Panel).padding(18.dp),
        content = content,
    )
}

@Composable
internal fun ScrollColumn(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()), content = content)
}

@Composable
internal fun SideList(width: Dp = 260.dp, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.width(width).fillMaxHeight().padding(end = 16.dp), verticalArrangement = Arrangement.Top, content = content)
}

/** true = breiter Bildschirm (iPad quer): Listen nebeneinander; sonst übereinander mit Auswahl-Knopf. */
internal val LocalWide = compositionLocalOf { true }

/**
 * Liste + Inhalt: breit nebeneinander, schmal (iPhone) übereinander – oben ein Knopf mit der aktuellen Auswahl,
 * der die Liste aufklappt; nach einer Auswahl ([selectionKey] ändert sich) klappt sie wieder zu.
 */
@Composable
internal fun SplitPane(
    selectionKey: Any?,
    label: String,
    sideWidth: Dp = 260.dp,
    side: @Composable ColumnScope.() -> Unit,
    main: @Composable () -> Unit,
) {
    if (LocalWide.current) {
        Row(Modifier.fillMaxSize()) {
            SideList(sideWidth, side)
            Box(Modifier.weight(1f).fillMaxHeight()) { main() }
        }
        return
    }
    var open by remember { mutableStateOf(false) }
    LaunchedEffect(selectionKey) { open = false }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(10.dp)).background(Palette.PanelHigh)
                .clickable { open = !open }.semantics { stateDescription = if (open) "offen" else "zu" }.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.AutoMirrored.Rounded.List, null, Modifier.size(18.dp), tint = Palette.Accent)
            Spacer(Modifier.width(10.dp))
            Text(label.ifBlank { "Auswählen" }, color = Palette.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = Palette.Muted)
        }
        if (open) Column(Modifier.fillMaxWidth().weight(1f), content = side)
        else Box(Modifier.fillMaxWidth().weight(1f)) { main() }
    }
}

/** Suchfelder: Taste „Suchen“ schließt die Tastatur (am iPhone verdeckt sie sonst die untere Leiste). */
internal val SearchKeyboard = KeyboardOptions(imeAction = ImeAction.Search)

@Composable
internal fun searchActions(): KeyboardActions {
    val focus = LocalFocusManager.current
    return KeyboardActions(onSearch = { focus.clearFocus() }, onDone = { focus.clearFocus() })
}

/**
 * Wie in iOS üblich: Scrollen oder ein Tipp daneben schließt die Tastatur. Sonst lägen die untere Leiste, das kleine Bild und
 * die letzten Treffer dahinter, bis man die Taste „Suchen“ findet.
 */
@Composable
internal fun Modifier.closesKeyboard(): Modifier {
    val focus = LocalFocusManager.current
    val scroll = remember(focus) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) focus.clearFocus()
                return Offset.Zero
            }
        }
    }
    return nestedScroll(scroll).pointerInput(focus) { detectTapGestures { focus.clearFocus() } }
}
