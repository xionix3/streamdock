@file:OptIn(ExperimentalTvMaterial3Api::class)

package at.streamdock.app.ui

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.view.KeyEvent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag as dragPointer
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.onClick as semanticsClick
import androidx.compose.ui.semantics.onLongClick as semanticsLongClick
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.tv.material3.darkColorScheme
import at.streamdock.app.data.Positions
import coil.compose.AsyncImage
import androidx.compose.material3.MaterialTheme as M3Theme
import androidx.compose.material3.darkColorScheme as m3Dark
import kotlin.math.abs

object Palette {
    val Background = Color(0xFF0B0D10)
    val Panel = Color(0xFF14171C)
    val PanelHigh = Color(0xFF1D2229)
    val Line = Color(0xFF262C35)
    val Accent = Color(0xFF4FC3F7)
    val AccentDeep = Color(0xFF1E88E5)
    val OnAccent = Color(0xFF061018)
    /** Markierte Zeile/Kachel: kräftiges Blau mit weißer Schrift – auf Fernsehern besser lesbar als Schwarz auf Hellblau. */
    val Focus = Color(0xFF1565C0)
    val OnFocus = Color(0xFFFFFFFF)
    val Text = Color(0xFFE8EAED)
    val Muted = Color(0xFF8E98A3)
    val Warn = Color(0xFFFFB74D)
    val Error = Color(0xFFEF5350)
    val Ok = Color(0xFF81C784)
}

// ------------------------------------------------------------------ Gerätetyp / Layout

enum class UiKind { PHONE, TABLET, TV }

data class UiInfo(val kind: UiKind) {
    val phone get() = kind == UiKind.PHONE
    val tv get() = kind == UiKind.TV
    /** Abstand vom Bildschirmrand (TV: Overscan-Sicherheitszone). */
    val edge: Dp get() = when (kind) { UiKind.PHONE -> 12.dp; UiKind.TABLET -> 20.dp; UiKind.TV -> 32.dp }
    val posterMin: Dp get() = when (kind) { UiKind.PHONE -> 104.dp; UiKind.TABLET -> 136.dp; UiKind.TV -> 118.dp }
}

val LocalUi = staticCompositionLocalOf { UiInfo(UiKind.PHONE) }

fun isTvDevice(ctx: Context): Boolean {
    // Über die App und nicht über das Fenster fragen: Die ersten Ausgaben von Android 14 geben ein Fenster, das hier fragt, nie wieder
    // frei (Fehler im System, 3–4 MB je Öffnen des Players)
    val ui = ctx.applicationContext.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
    return ui?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
        ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) || ctx.packageManager.hasSystemFeature("amazon.hardware.fire_tv")
}

@Composable
fun StreamDockTheme(content: @Composable () -> Unit) {
    M3Theme(colorScheme = m3Dark(primary = Palette.Accent, background = Palette.Background, surface = Palette.Panel)) {
        MaterialTheme(
            colorScheme = darkColorScheme(
                primary = Palette.Accent, onPrimary = Palette.OnAccent, background = Palette.Background,
                surface = Palette.Panel, onSurface = Palette.Text,
            ),
        ) {
            CompositionLocalProvider(LocalContentColor provides Palette.Text, content = content)
        }
    }
}

// ------------------------------------------------------------------ Bedienbasis (Touch + Fernbedienung)

/**
 * Basis aller Bedienelemente: Tippen / lange tippen UND OK / lange OK auf der Fernbedienung.
 * Fokus (Fernbedienung) und Druck (Touch) werden farblich hervorgehoben.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Pressable(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    shape: Shape = RoundedCornerShape(12.dp),
    container: Color = Color.Transparent,
    contentColor: Color = Palette.Text,
    activeContainer: Color = Palette.Focus,
    activeContent: Color = Palette.OnFocus,
    focusScale: Float = 1.02f,
    drag: DragHandler? = null,
    body: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val clickNow by rememberUpdatedState(onClick)
    val longNow by rememberUpdatedState(onLongClick)
    val dragNow by rememberUpdatedState(drag)
    val focused by interaction.collectIsFocusedAsState()
    val pressed by interaction.collectIsPressedAsState()
    val active = focused || pressed
    val scale by animateFloatAsState(if (focused) focusScale else 1f, label = "focusScale")
    val keyDown = remember { mutableStateOf(false) }
    val longFired = remember { mutableStateOf(false) }
    Box(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(if (active) activeContainer else container)
            .onPreviewKeyEvent { ev ->
                val k = ev.nativeKeyEvent
                // ☰ (Fire TV) bzw. INFO: dasselbe Menü wie bei langem OK. Beim Loslassen – sonst bekäme der Dialog das noch ab
                if ((k.keyCode == KeyEvent.KEYCODE_MENU || k.keyCode == KeyEvent.KEYCODE_INFO) && onLongClick != null) {
                    if (k.action == KeyEvent.ACTION_UP) onLongClick()
                    return@onPreviewKeyEvent true
                }
                if (k.keyCode != KeyEvent.KEYCODE_DPAD_CENTER && k.keyCode != KeyEvent.KEYCODE_ENTER &&
                    k.keyCode != KeyEvent.KEYCODE_NUMPAD_ENTER
                ) return@onPreviewKeyEvent false
                when (k.action) {
                    KeyEvent.ACTION_DOWN -> {
                        if (k.repeatCount == 0) { keyDown.value = true; longFired.value = false }
                        else if (onLongClick != null && !longFired.value) { longFired.value = true; onLongClick() }
                        true
                    }
                    KeyEvent.ACTION_UP -> {
                        if (keyDown.value && !longFired.value) onClick()
                        keyDown.value = false; longFired.value = false
                        true
                    }
                    else -> true
                }
            }
            .then(
                if (drag == null) {
                    Modifier.combinedClickable(interactionSource = interaction, indication = null, onLongClick = onLongClick, onClick = onClick)
                } else {
                    // Touch mit Sortieren: Tippen = Klick, Halten = Menü, Halten + Ziehen = verschieben
                    Modifier
                        .semantics {
                            semanticsClick { clickNow(); true }
                            semanticsLongClick { longNow?.invoke(); true }
                        }
                        .focusable(interactionSource = interaction)
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                var outcome = awaitRelease(100)
                                var press: PressInteraction.Press? = null
                                if (outcome == PressOutcome.HELD) {
                                    press = PressInteraction.Press(down.position).also { interaction.tryEmit(it) }
                                    outcome = awaitRelease(viewConfiguration.longPressTimeoutMillis - 100)
                                }
                                press?.let { interaction.tryEmit(if (outcome == PressOutcome.CANCEL) PressInteraction.Cancel(it) else PressInteraction.Release(it)) }
                                when (outcome) {
                                    PressOutcome.UP -> clickNow()
                                    PressOutcome.CANCEL -> {}
                                    PressOutcome.HELD -> {
                                        val h = dragNow ?: return@awaitEachGesture
                                        h.onStart()
                                        var moved = 0f
                                        val lifted = dragPointer(down.id) { ch ->
                                            val d = ch.positionChange()
                                            moved += abs(d.y)
                                            h.onMove(d.y)
                                            ch.consume()
                                        }
                                        when {
                                            !lifted -> h.onCancel()
                                            moved < viewConfiguration.touchSlop -> { h.onCancel(); longNow?.invoke() }
                                            else -> h.onEnd()
                                        }
                                    }
                                }
                            }
                        }
                },
            ),
    ) {
        CompositionLocalProvider(
            LocalContentColor provides if (active) activeContent else contentColor,
            LocalActive provides active,
        ) { body() }
    }
}

/** Rückmeldungen beim Sortieren per Finger (lange drücken und ziehen). */
class DragHandler(
    val onStart: () -> Unit,
    val onMove: (dy: Float) -> Unit,
    val onEnd: () -> Unit,
    val onCancel: () -> Unit,
)

private enum class PressOutcome { UP, CANCEL, HELD }

/** Wartet bis zu [ms] auf Loslassen; CANCEL = Geste wurde z. B. vom Scrollen übernommen. */
private suspend fun AwaitPointerEventScope.awaitRelease(ms: Long): PressOutcome {
    var outcome = PressOutcome.HELD
    withTimeoutOrNull(ms) {
        val up = waitForUpOrCancellation()
        outcome = if (up == null) PressOutcome.CANCEL else { up.consume(); PressOutcome.UP }
    }
    return outcome
}

/** [label]: was das Symbol bedeutet – für die Sprachausgabe, wenn es nicht ohnehin daneben steht. */
@Composable
fun SdIcon(icon: ImageVector, modifier: Modifier = Modifier, size: Dp = 22.dp, tint: Color = LocalContentColor.current, label: String? = null) {
    Icon(icon, contentDescription = label, modifier = modifier.size(size), tint = tint)
}

/** Sprachausgabe: gewählter Eintrag (sonst nur an der Farbe zu erkennen). */
fun Modifier.markSelected(on: Boolean): Modifier = semantics { if (on) selected = true }

/** Listenzeile. */
@Composable
fun FocusItem(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    selected: Boolean = false,
    drag: DragHandler? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val ui = LocalUi.current
    Pressable(
        onClick = onClick, onLongClick = onLongClick, drag = drag,
        modifier = modifier.fillMaxWidth().padding(vertical = 2.dp).markSelected(selected),
        container = if (selected) Palette.PanelHigh else Color.Transparent,
        contentColor = if (selected) Palette.Accent else Palette.Text,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = if (ui.phone) 11.dp else 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

@Composable
fun FocusChip(text: String, selected: Boolean, icon: ImageVector? = null, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    Pressable(
        onClick = onClick, onLongClick = onLongClick,
        shape = RoundedCornerShape(50),
        container = if (selected) Palette.Accent.copy(alpha = 0.16f) else Palette.Panel,
        contentColor = if (selected) Palette.Accent else Palette.Text,
        modifier = Modifier.padding(end = 6.dp).markSelected(selected),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) { SdIcon(icon, size = 18.dp); Spacer(Modifier.width(6.dp)) }
            Text(text, maxLines = 1, fontSize = 14.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
        }
    }
}

@Composable
fun ActionButton(
    text: String, modifier: Modifier = Modifier, primary: Boolean = true, icon: ImageVector? = null, danger: Boolean = false,
    onClick: () -> Unit,
) {
    Pressable(
        onClick = onClick, modifier = modifier, shape = RoundedCornerShape(50),
        container = when { danger -> Palette.Error.copy(alpha = 0.14f); primary -> Palette.Accent; else -> Palette.PanelHigh },
        contentColor = when { danger -> Palette.Error; primary -> Palette.OnAccent; else -> Palette.Text },
        activeContainer = if (danger) Palette.Error else Palette.Text,
        activeContent = Palette.OnAccent,
    ) {
        Row(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) { SdIcon(icon, size = 20.dp); Spacer(Modifier.width(8.dp)) }
            Text(text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 2)
        }
    }
}

/** Knöpfe nebeneinander. Auf schmalen Handys rutscht der letzte in die nächste Zeile, statt mitten im Wort umzubrechen. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun Buttons(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    androidx.compose.foundation.layout.FlowRow(
        modifier, horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
    ) { content() }
}

@Composable
fun IconAction(icon: ImageVector, label: String, onClick: () -> Unit, tint: Color = Palette.Text) {
    Pressable(onClick = onClick, modifier = Modifier.semantics { contentDescription = label }, shape = CircleShape, contentColor = tint, focusScale = 1.08f) {
        Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) { SdIcon(icon) }
    }
}

// ------------------------------------------------------------------ Texte & Kleinteile

@Composable
fun Title(text: String, modifier: Modifier = Modifier) {
    Text(
        text, modifier = modifier.padding(bottom = 10.dp), color = Palette.Text,
        fontSize = if (LocalUi.current.phone) 20.sp else 24.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier, color: Color = Palette.Muted, textAlign: TextAlign? = null) {
    Text(text, modifier = modifier, fontSize = 14.sp, color = color, lineHeight = 20.sp, textAlign = textAlign)
}

/**
 * Schriftgröße für Beschriftungen mit festem Platz (Leisten): wächst mit der am Gerät eingestellten Schriftgröße nur ein
 * Stück mit – sonst wird aus „Programm“ mit großer Schrift „Program“.
 */
@Composable
fun barText(size: Int): TextUnit = with(LocalDensity.current) { (size * fontScale.coerceIn(1f, 1.1f)).dp.toSp() }

@Composable
fun Badge(text: String, colorIn: Color) {
    val color = accentOrContent(colorIn)
    Box(
        Modifier.padding(start = 6.dp).clip(RoundedCornerShape(6.dp)).background(color.copy(alpha = 0.16f))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) { Text(text, color = color, fontSize = 12.sp, maxLines = 1) }
}

@Composable
fun RowScope.TwoLines(title: String, subtitle: String?, titleLines: Int = 1, subtitleLines: Int = 1) {
    Column(Modifier.weight(1f)) {
        Text(
            title, maxLines = titleLines, overflow = TextOverflow.Ellipsis, fontSize = 16.sp, fontWeight = FontWeight.Medium,
            modifier = if (titleLines == 1) runningTitle() else Modifier,
        )
        if (!subtitle.isNullOrBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(subtitle, maxLines = subtitleLines, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, color = LocalMuted())
        }
    }
}

/** true im markierten (fokussierten) Element: Akzentfarben weichen dann der Schriftfarbe (sonst Blau auf Blau). */
val LocalActive = staticCompositionLocalOf { false }

/** Fernseher: Der zu lange Name der markierten Zeile läuft durch – bei Event-Sendern steht das Spiel erst ganz hinten. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun runningTitle(): Modifier = if (LocalActive.current && LocalUi.current.tv) Modifier.basicMarquee(iterations = 5, velocity = 45.dp) else Modifier

@Composable
fun LocalMuted(): Color = LocalContentColor.current.copy(alpha = if (LocalActive.current) 0.85f else 0.65f)

/** Akzentfarbe, im markierten Element die Schriftfarbe. */
@Composable
fun accentOrContent(c: Color = Palette.Accent): Color = if (LocalActive.current) LocalContentColor.current else c

/** Senderlogo in einer ruhigen Kachel (Logos haben oft transparente/weiße Hintergründe). */
@Composable
fun Logo(url: String?, fallback: String = "") {
    Box(
        Modifier.size(width = 60.dp, height = 40.dp).clip(RoundedCornerShape(8.dp)).background(Palette.PanelHigh),
        contentAlignment = Alignment.Center,
    ) {
        if (!url.isNullOrBlank()) {
            AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.padding(4.dp).fillMaxSize())
        } else if (fallback.isNotBlank()) {
            Text(initials(fallback), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Palette.Muted, modifier = Modifier.clearAndSetSemantics { })
        }
    }
    Spacer(Modifier.width(12.dp))
}

private val INITIALS_PREFIX = at.streamdock.core.Rx("^([A-Z]{2,3}\\s*[:|]\\s*)")

/** Läuft für jede sichtbare Zeile: ohne neuen Regex je Aufruf (nativer Speicher, siehe Rx). */
fun initials(name: String): String {
    val rest = INITIALS_PREFIX.find(name)?.let { name.substring(it[1].length) } ?: name
    val words = rest.split(' ', '\t', '\n', '\r', '\u000B', '\u000C', '|', ':', '_', '-').filter { it.isNotBlank() }
    return words.take(2).joinToString("") { it.take(1).uppercase() }.ifEmpty { "?" }
}

/** Kachel für Filme/Serien (Hochformat). [seen]: wie weit angesehen – Balken bzw. Häkchen, wenn fertig. */
@Composable
fun PosterCard(
    title: String, image: String?, favorite: Boolean, onClick: () -> Unit, onLongClick: () -> Unit, modifier: Modifier = Modifier,
    seen: Positions.Entry? = null,
) {
    Pressable(
        onClick = onClick, onLongClick = onLongClick, shape = RoundedCornerShape(12.dp), modifier = modifier,
        activeContainer = Palette.Accent, activeContent = Palette.OnAccent, focusScale = 1.05f,
    ) {
        Column(Modifier.fillMaxWidth().padding(4.dp)) {
            Box(
                Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp))
                    .background(Brush.verticalGradient(listOf(Palette.PanelHigh, Palette.Panel))),
                contentAlignment = Alignment.Center,
            ) {
                Text(initials(title), fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Palette.Muted, modifier = Modifier.clearAndSetSemantics { })
                if (!image.isNullOrBlank()) {
                    AsyncImage(model = image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
                if (favorite) {
                    Box(Modifier.align(Alignment.TopEnd).padding(6.dp).clip(CircleShape).background(Color(0xAA000000)).padding(4.dp)) {
                        SdIcon(Icons.Rounded.Star, size = 16.dp, tint = Palette.Warn, label = "Favorit")
                    }
                }
                if (seen?.done == true) {
                    Box(Modifier.align(Alignment.TopStart).padding(6.dp).clip(CircleShape).background(Color(0xAA000000)).padding(4.dp)) {
                        SdIcon(Icons.Rounded.CheckCircle, size = 16.dp, tint = Palette.Ok, label = "Angesehen")
                    }
                } else if (seen != null && seen.share > 0f) {
                    Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(5.dp).background(Color(0xAA000000))) {
                        Box(Modifier.fillMaxWidth(seen.share).fillMaxHeight().background(Palette.Accent))
                    }
                }
            }
            Text(
                title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, lineHeight = 17.sp,
                modifier = Modifier.padding(start = 2.dp, end = 2.dp, top = 6.dp, bottom = 2.dp),
            )
        }
    }
}

/** Kasten für Einstellungen. */
@Composable
fun SectionCard(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().padding(bottom = 16.dp).clip(RoundedCornerShape(16.dp)).background(Palette.Panel)
            .border(1.dp, Palette.Line, RoundedCornerShape(16.dp)).padding(horizontal = 8.dp, vertical = 10.dp),
    ) {
        Text(
            title.uppercase(), color = Palette.Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.sp, modifier = Modifier.padding(start = 14.dp, top = 4.dp, bottom = 6.dp),
        )
        content()
    }
}

@Composable
fun SettingRow(title: String, subtitle: String? = null, value: String? = null, icon: ImageVector? = null, onClick: () -> Unit) {
    FocusItem(onClick = onClick) {
        if (icon != null) { SdIcon(icon, tint = LocalMuted()); Spacer(Modifier.width(14.dp)) }
        TwoLines(title, subtitle, titleLines = 2, subtitleLines = 3)
        if (value != null) Text(value, fontSize = 14.sp, color = LocalMuted(), modifier = Modifier.padding(start = 12.dp))
    }
}

@Composable
fun EmptyState(icon: ImageVector, title: String, text: String, actions: @Composable ColumnScope.() -> Unit = {}) {
    // Handy quer: höher als der Platz – dann scrollen statt die Knöpfe unten abzuschneiden
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(vertical = if (LocalConfiguration.current.screenHeightDp < 500) 12.dp else 40.dp, horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(72.dp).clip(CircleShape).background(Palette.Accent.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
            SdIcon(icon, size = 34.dp, tint = Palette.Accent)
        }
        Spacer(Modifier.height(16.dp))
        Text(title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(text, fontSize = 14.sp, color = Palette.Muted, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 520.dp), lineHeight = 20.sp)
        Spacer(Modifier.height(20.dp))
        actions()
    }
}

/** Anbieter-Filter (nur sichtbar, wenn mehrere Anbieter aktiv sind). */
@Composable
fun SourceFilterRow(s: UiState, vm: AppViewModel) {
    if (!s.multiSource) return
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp)) {
        FocusChip("Alle Anbieter", s.sourceFilter == null) { vm.setSourceFilter(null) }
        s.active.forEach { p -> FocusChip(p.name, s.sourceFilter == p.id) { vm.setSourceFilter(p.id) } }
    }
}

val ContentPadding = PaddingValues(bottom = 24.dp)
val ListGap = Arrangement.spacedBy(0.dp)
