package at.streamdock.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.LocalContextMenuRepresentation
import androidx.compose.foundation.DefaultContextMenuRepresentation
import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Palette {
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

private val HM = SimpleDateFormat("HH:mm", Locale.GERMANY)
fun hm(epochSeconds: Long): String = synchronized(HM) { HM.format(Date(epochSeconds * 1000)) }

@Composable
fun StreamDockTheme(content: @Composable () -> Unit) {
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
    ) {
        // Rechtsklick-Menüs sind sonst weiß, mitten in der dunklen App
        CompositionLocalProvider(
            LocalContextMenuRepresentation provides DefaultContextMenuRepresentation(Palette.PanelHigh, Palette.Text, Palette.Accent.copy(alpha = 0.25f)),
            content = content,
        )
    }
}

/** Menüeintrag: (Text, Aktion). */
typealias MenuAction = Pair<String, () -> Unit>

/** Listenzeile: Klick = Aktion, Rechtsklick oder ⋮ = Menü. */
@Composable
fun ListRow(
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
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            leading?.invoke()
            content()
            if (menu.isNotEmpty()) {
                Box {
                    IconButton(onClick = { open = true }, modifier = Modifier.size(32.dp)) {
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
    if (menu.isEmpty()) row()
    else ContextMenuArea(items = { menu.map { (label, action) -> ContextMenuItem(label, action) } }) { row() }
}

@Composable
fun Logo(url: String?, name: String, size: Dp = 44.dp) {
    Box(
        Modifier.size(size).clip(RoundedCornerShape(8.dp)).background(Palette.PanelHigh),
        contentAlignment = Alignment.Center,
    ) {
        Text(initials(name), color = Palette.Muted, fontSize = (size.value * 0.32f).sp, fontWeight = FontWeight.SemiBold)
        if (!url.isNullOrBlank()) {
            AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(4.dp))
        }
    }
}

fun initials(name: String): String =
    name.split(' ', '-', '|', ':').filter { it.isNotBlank() && it[0].isLetterOrDigit() }.take(2)
        .joinToString("") { it.take(1).uppercase() }.ifEmpty { "?" }

@Composable
fun Poster(url: String?, name: String, modifier: Modifier = Modifier) {
    Box(modifier.clip(RoundedCornerShape(10.dp)).background(Palette.PanelHigh), contentAlignment = Alignment.Center) {
        Text(name, color = Palette.Muted, fontSize = 13.sp, textAlign = TextAlign.Center, maxLines = 4, modifier = Modifier.padding(8.dp))
        if (!url.isNullOrBlank()) {
            AsyncImage(model = url, contentDescription = name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}

@Composable
fun TwoLines(title: String, sub: String?, modifier: Modifier = Modifier, lines: Int = 1) {       // lines > 1: Erklärungen in den Einstellungen
    Column(modifier) {
        Text(title, color = Palette.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = minOf(lines, 2), overflow = TextOverflow.Ellipsis)
        if (!sub.isNullOrBlank()) Text(sub, color = Palette.Muted, fontSize = 13.sp, maxLines = lines, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun Badge(text: String, color: Color) {
    Box(
        Modifier.padding(start = 6.dp).clip(RoundedCornerShape(6.dp)).background(color.copy(alpha = 0.16f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) { Text(text, color = color, fontSize = 12.sp, fontWeight = FontWeight.Medium) }
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier, color: Color = Palette.Muted) {
    Text(text, color = color, fontSize = 14.sp, lineHeight = 20.sp, modifier = modifier)
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, color = Palette.Text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, modifier = modifier.padding(bottom = 12.dp))
}

@Composable
fun Chip(text: String, selected: Boolean, icon: ImageVector? = null, onClick: () -> Unit) {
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
fun PrimaryButton(text: String, icon: ImageVector? = null, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)) {
        if (icon != null) { Icon(icon, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)) }
        Text(text)
    }
}

@Composable
fun SecondaryButton(text: String, icon: ImageVector? = null, danger: Boolean = false, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = if (danger) Palette.Error else Palette.Text),
    ) {
        if (icon != null) { Icon(icon, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)) }
        Text(text)
    }
}

@Composable
fun EmptyState(icon: ImageVector, title: String, text: String, actions: @Composable ColumnScope.() -> Unit = {}) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 560.dp).verticalScroll(rememberScrollState()).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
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
fun SimpleDialog(title: String, onDismiss: () -> Unit, confirm: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, maxLines = 3, overflow = TextOverflow.Ellipsis) },
        text = { Column(Modifier.widthIn(min = 360.dp, max = 560.dp)) { content() } },
        confirmButton = { confirm?.invoke() ?: TextButton(onClick = onDismiss) { Text("Schließen") } },
        dismissButton = if (confirm != null) ({ TextButton(onClick = onDismiss) { Text("Abbrechen") } }) else null,
        containerColor = Palette.Panel,
    )
}

/** Auswahl aus einer Liste von Aktionen. */
@Composable
fun ActionDialog(title: String, actions: List<MenuAction>, onDismiss: () -> Unit) {
    SimpleDialog(title, onDismiss) {
        LazyColumn(Modifier.heightIn(max = 420.dp)) {
            items(actions) { (label, action) ->
                ListRow(onClick = { action(); onDismiss() }) { Text(label, color = Palette.Text, fontSize = 15.sp) }
            }
        }
    }
}

@Composable
fun TextInputDialog(title: String, label: String, initial: String = "", onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var v by remember { mutableStateOf(initial) }
    SimpleDialog(
        title, onDismiss,
        confirm = { TextButton(onClick = { if (v.isNotBlank()) { onOk(v.trim()); onDismiss() } }) { Text("OK") } },
    ) {
        OutlinedTextField(v, { v = it }, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
fun ChooseGroupDialog(title: String, groups: List<String>, onDismiss: () -> Unit, onChoose: (String) -> Unit) {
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
fun Field(value: String, onChange: (String) -> Unit, label: String, password: Boolean = false, placeholder: String? = null) {
    OutlinedTextField(
        value, onChange, label = { Text(label) }, singleLine = true,
        placeholder = placeholder?.let { { Text(it, color = Palette.Muted) } },
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
    )
}

@Composable
fun Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().padding(bottom = 16.dp).clip(RoundedCornerShape(14.dp)).background(Palette.Panel).padding(18.dp),
        content = content,
    )
}

@Composable
fun ScrollColumn(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()), content = content)
}

@Composable
fun SideList(width: Dp = 260.dp, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.width(width).fillMaxHeight().padding(end = 16.dp), verticalArrangement = Arrangement.Top, content = content)
}
