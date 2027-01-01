package at.streamdock.ios

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import at.streamdock.app.data.PlayItem
import at.streamdock.app.data.Positions
import at.streamdock.app.player.SleepTimer
import at.streamdock.app.sys.currentTimeMillis
import at.streamdock.app.ui.AppViewModel
import at.streamdock.app.ui.UiState
import at.streamdock.app.ui.editableGroups

/** Höhe der Leiste mit dem kleinen Bild (iPhone / iPad). */
internal val miniHeight: Dp @Composable get() = if (LocalWide.current) 88.dp else 68.dp

/**
 * Player über der App (iPhone/iPad): Bild, darüber die Steuerung. Tippen = Steuerung ein/aus, nach oben/unten
 * wischen = nächster/voriger Sender, Liste = Senderliste. Oben links „X“ schließt (auch für den Prüfer-Rundgang), ⌄ macht
 * Live-TV klein: Dann läuft es im Streifen [slot] (Platzhalter in [IosRoot]) weiter, während man einen anderen Sender sucht.
 * Das Bild bleibt dabei an derselben Stelle im Aufbau und bekommt nur einen anderen Platz – neu eingesetzt, bliebe es schwarz.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun PlayerOverlay(s: UiState, vm: AppViewModel, slot: Rect?) {
    val session = IosPlayer.session ?: return
    val item = IosPlayer.current ?: return
    val small = slot?.takeIf { IosPlayer.mini }
    val big = Modifier.background(Color.Black)
        .pointerInput(Unit) { detectTapGestures(onTap = { IosPlayer.toggleControls() }) }
        .pointerInput(Unit) {
            var total = 0f
            detectVerticalDragGestures(
                onDragStart = { total = 0f },
                onDragEnd = { if (total < -90f) IosPlayer.zap(1) else if (total > 90f) IosPlayer.zap(-1) },
            ) { _, dy -> total += dy }
        }
    Layout(
        modifier = Modifier.fillMaxSize().then(if (small == null) big else Modifier),
        content = {
            Box { if (small != null) MiniBar(item) }
            UIKitView(
                factory = { IosPlayer.container },
                modifier = Modifier,
                properties = UIKitInteropProperties(isInteractive = false, isNativeAccessibilityEnabled = false),
            )
            Box { if (small == null) PlayerControls(s, vm, session, item) }
        },
    ) { parts, c ->
        val w = c.maxWidth
        val h = c.maxHeight
        if (small == null) {
            val all = parts.map { it.measure(Constraints.fixed(w, h)) }
            layout(w, h) { all.forEach { it.place(0, 0) } }
        } else {
            val gap = 4.dp.roundToPx()
            val x = small.left.toInt()
            val y = small.top.toInt()
            val high = (small.height.toInt() - 2 * gap).coerceAtLeast(9)
            val bar = parts[0].measure(Constraints.fixed(small.width.toInt().coerceAtLeast(0), small.height.toInt().coerceAtLeast(0)))
            val video = parts[1].measure(Constraints.fixed(high * 16 / 9, high))
            val none = parts[2].measure(Constraints.fixed(0, 0))
            layout(w, h) {
                bar.place(x, y)
                video.place(x + gap, y + gap)
                none.place(0, 0)
            }
        }
    }
}

/** Neben dem kleinen Bild: Sender, Sendung, beenden. Tippen macht wieder groß. */
@Composable
private fun MiniBar(item: PlayItem) {
    val picture = (miniHeight - 8.dp) * 16 / 9
    Row(
        Modifier.fillMaxSize().background(Palette.PanelHigh).clickable { IosPlayer.enlarge() }.padding(start = picture + 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(item.title, color = Palette.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val now = currentTimeMillis() / 1000
            val line = IosPlayer.message?.substringBefore('\n')
                ?: IosPlayer.epg.firstOrNull { it.start <= now && (it.end == 0L || it.end > now) }?.title ?: "Tippen: groß"
            Text(line, color = if (IosPlayer.message != null) Palette.Warn else Palette.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = { IosPlayer.close() }) { Icon(Icons.Rounded.Close, "Kleines Bild beenden", tint = Palette.Text) }
    }
}

@Composable
private fun PlayerControls(s: UiState, vm: AppViewModel, session: IosPlayer.Session, item: PlayItem) {
    val channel = remember(item, s.catalog) { if (item.live) vm.channelFor(item.sourceId, item.streamId) else null }
    var choosing by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        if (IosPlayer.buffering && IosPlayer.message == null && !IosPlayer.paused) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).size(44.dp), color = Palette.Accent, strokeWidth = 3.dp)
        }

        if (IosPlayer.controls || IosPlayer.message != null) {
            BoxWithConstraints(Modifier.fillMaxSize().background(Color(0x66000000)).windowInsetsPadding(WindowInsets.safeDrawing)) {
                val narrow = maxWidth < 560.dp
                // oben: schließen, klein, Sender und Sendung (am iPhone hochkant darunter), Favoriten, Bild-in-Bild, Ton & Bild, Liste
                Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp)) {
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                        RoundButton(Icons.Rounded.Close, "Schließen") { IosPlayer.close() }
                        if (item.live) RoundButton(Icons.Rounded.ExpandMore, "Kleines Bild") { IosPlayer.shrink() }
                        if (narrow) Spacer(Modifier.weight(1f)) else TitleLines(item, Modifier.weight(1f))
                        if (channel != null) {
                            val fav = remember(s.favorites, channel) { vm.isFavorite(channel) }
                            RoundButton(if (fav) Icons.Rounded.Star else Icons.Rounded.StarBorder, "Zu Favoriten", tint = if (fav) Palette.Warn else Color.White) { choosing = true }
                        }
                        if (IosPlayer.pipPossible && IosPlayer.engineKind == "av") RoundButton(Icons.Rounded.PictureInPictureAlt, "Bild-in-Bild") { IosPlayer.togglePip() }
                        RoundButton(Icons.Rounded.Tune, "Ton & Bild") { IosPlayer.openPanel("av") }
                        if (session.items.size > 1) RoundButton(Icons.Rounded.Menu, if (item.live) "Senderliste" else "Folgen") { IosPlayer.openPanel("channels") }
                    }
                    if (narrow) TitleLines(item, Modifier.padding(start = 6.dp, top = 8.dp))
                }

                // Mitte: Umschalten (Live) bzw. Spulen und Pause (Film)
                if (IosPlayer.canZap) {
                    Column(Modifier.align(Alignment.CenterEnd).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                        RoundButton(Icons.Rounded.KeyboardArrowUp, "Voriger Sender", big = true) { IosPlayer.zap(-1) }
                        RoundButton(Icons.Rounded.KeyboardArrowDown, "Nächster Sender", big = true) { IosPlayer.zap(1) }
                    }
                }
                IosPlayer.last?.let { to ->
                    Column(
                        Modifier.align(Alignment.CenterStart).padding(start = 8.dp).width(104.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        RoundButton(Icons.Rounded.SwapHoriz, "Letzter Sender", big = true) { IosPlayer.toLast() }
                        // Das Zeichen allein sagt nicht, wohin es geht
                        Text(to.name, color = Color.White, fontSize = 12.sp, lineHeight = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!item.live) RoundButton(Icons.Rounded.Replay10, "10 s zurück", big = true) { IosPlayer.seekBy(-10) }
                    RoundButton(if (IosPlayer.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, if (IosPlayer.paused) "Weiter" else "Pause", big = true) { IosPlayer.togglePause() }
                    if (!item.live) RoundButton(Icons.Rounded.Forward10, "10 s vor", big = true) { IosPlayer.seekBy(10) }
                }

                // unten: Meldung, Balken zum Spulen (Film), Bedienhinweis
                Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
                    IosPlayer.message?.let { Text(it, color = Palette.Warn, fontSize = 14.sp) }
                    val nowS by vm.clock.collectAsState()
                    val replay = remember(item, s.catalog, nowS) { vm.canReplay(item) }
                    if (IosPlayer.canGoLive()) Pill(Icons.Rounded.LiveTv, "Zum Live-Bild") { IosPlayer.goLive() }
                    else if (replay) Pill(Icons.Rounded.Replay, "Sendung von Anfang an") { IosPlayer.fromStart(vm) }
                    if (!item.live && IosPlayer.duration > 0) SeekBar(item)
                    else if (IosPlayer.canZap && IosPlayer.message == null) Text("Nach oben/unten wischen: anderer Sender", color = Palette.Muted, fontSize = 12.sp)
                }
            }
        }

        when (IosPlayer.panel) {
            "channels" -> ChannelPanel(session, item.live, vm)
            "av" -> SoundAndPicturePanel()
        }
    }
    if (choosing && channel != null) {
        ChooseGroupDialog("„${item.title}“ zu Favoriten", s.editableGroups(), onDismiss = { choosing = false }) { vm.addFavorite(channel, it) }
    }
}

@Composable
private fun TitleLines(item: PlayItem, modifier: Modifier) {
    Column(modifier) {
        Text(
            (if (IosPlayer.canZap) "${IosPlayer.index + 1}  " else "") + item.title,
            color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        nowAndNext()?.let { Text(it, color = Palette.Muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
    }
}

@Composable
private fun Pill(icon: ImageVector, text: String, onClick: () -> Unit) {
    Row(
        Modifier.padding(vertical = 6.dp).clip(CircleShape).background(Color(0x77000000)).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = Color.White, modifier = Modifier.size(20.dp))
        Text(text, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

/** Film: ziehen springt an die Stelle, sobald man loslässt. */
@Composable
private fun SeekBar(item: PlayItem) {
    var drag by remember(item) { mutableStateOf<Float?>(null) }
    val length = IosPlayer.duration.toFloat()
    val at = (drag ?: IosPlayer.position.toFloat()).coerceIn(0f, length)
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Text(Positions.clock(at.toLong()), color = Color.White, fontSize = 13.sp)
        Slider(
            value = at, valueRange = 0f..length, modifier = Modifier.weight(1f),
            onValueChange = { drag = it; IosPlayer.showControls() },
            onValueChangeFinished = { drag?.let { IosPlayer.seekTo(it.toDouble()) }; drag = null },
            colors = SliderDefaults.colors(thumbColor = Palette.Accent, activeTrackColor = Palette.Accent, inactiveTrackColor = Color(0x66FFFFFF)),
        )
        Text(Positions.clock(length.toLong()), color = Color.White, fontSize = 13.sp)
    }
}

/** Leiste am rechten Rand über dem Bild. */
@Composable
private fun BoxScope.SidePanel(title: String, content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(Modifier.matchParentSize()) {
        Column(
            // Tippen und Wischen auf der Leiste selbst soll darunter nichts auslösen (Steuerung aus, anderer Sender)
            Modifier.align(Alignment.CenterEnd).width(if (maxWidth > 700.dp) 360.dp else maxWidth * 0.78f).fillMaxHeight().background(Color(0xF0101318))
                .pointerInput(Unit) { detectTapGestures { } }.pointerInput(Unit) { detectVerticalDragGestures { _, _ -> } }
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                RoundButton(Icons.Rounded.Close, "Leiste schließen") { IosPlayer.openPanel(null) }
            }
            content()
        }
    }
}

@Composable
private fun BoxScope.ChannelPanel(session: IosPlayer.Session, live: Boolean, vm: AppViewModel) = SidePanel(if (live) "Sender" else "Folgen") {
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (IosPlayer.index - 3).coerceAtLeast(0))
    LazyColumn(state = list, modifier = Modifier.weight(1f)) {
        itemsIndexed(session.items) { i, ch ->
            val sel = i == IosPlayer.index
            Column(Modifier.fillMaxWidth().clickable { IosPlayer.openPanel(null); IosPlayer.select(i) }.padding(horizontal = 14.dp, vertical = 9.dp)) {
                Text(
                    "${i + 1}  ${ch.title}",
                    color = if (sel) Palette.Accent else Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                )
                runningNow(vm, ch)?.let { Text(it, color = Palette.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
    Spacer(Modifier.height(6.dp))
}

/** Tonspur, Untertitel, Bild ganz zeigen oder füllen, Einschlaf-Timer. */
@Composable
private fun BoxScope.SoundAndPicturePanel() = SidePanel("Ton & Bild") {
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp)) {
        Head("Tonspur")
        if (IosPlayer.audio.size < 2) Hint("Dieser Stream hat nur eine Tonspur.")
        else IosPlayer.audio.forEach { t -> Choice(t.name, t.on) { IosPlayer.selectTrack("audio", t.id) } }
        Head("Untertitel")
        if (IosPlayer.subtitles.isEmpty()) Hint("Dieser Stream hat keine Untertitel.")
        else {
            Choice("Aus", IosPlayer.subtitles.none { it.on }) { IosPlayer.selectTrack("sub", -1) }
            IosPlayer.subtitles.forEach { t -> Choice(t.name, t.on) { IosPlayer.selectTrack("sub", t.id) } }
        }
        Head("Bild")
        Choice("Ganz zeigen", !IosPlayer.fill) { IosPlayer.changeFill(false) }
        Choice("Bildschirm füllen (Ränder abschneiden)", IosPlayer.fill) { IosPlayer.changeFill(true) }
        Head("Einschlaf-Timer" + (IosPlayer.sleepLeft?.let { ": noch $it Min." } ?: ""))
        Choice("Nicht von selbst beenden", IosPlayer.sleepLeft == null) { IosPlayer.sleepIn(0) }
        SleepTimer.CHOICES.forEach { m -> Choice("Nach ${SleepTimer.label(m)}", IosPlayer.sleepChosen == m) { IosPlayer.sleepIn(m) } }
    }
}

@Composable
private fun Head(text: String) = Text(text, color = Palette.Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))

@Composable
private fun Choice(text: String, on: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).semantics { selected = on }.padding(vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = if (on) Palette.Accent else Color.White, fontSize = 15.sp, modifier = Modifier.weight(1f))
        if (on) Icon(Icons.Rounded.CheckCircle, null, tint = Palette.Accent, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun RoundButton(icon: ImageVector, label: String, big: Boolean = false, tint: Color = Color.White, onClick: () -> Unit) {
    val size = if (big) 58.dp else 44.dp
    IconButton(onClick = onClick, modifier = Modifier.size(size).clip(CircleShape).background(Color(0x55000000))) {
        Icon(icon, label, tint = tint, modifier = Modifier.size(if (big) 34.dp else 24.dp))
    }
}

private fun nowAndNext(): String? {
    val now = currentTimeMillis() / 1000
    val list = IosPlayer.epg.filter { it.end == 0L || it.end > now }
    val cur = list.firstOrNull() ?: return null
    val next = list.getOrNull(1)
    return buildString {
        if (cur.start > 0) append(hm(cur.start)).append("–").append(hm(cur.end)).append("  ")
        append(cur.title)
        if (next != null) append("\nDanach ").append(hm(next.start)).append("  ").append(next.title)
    }
}
