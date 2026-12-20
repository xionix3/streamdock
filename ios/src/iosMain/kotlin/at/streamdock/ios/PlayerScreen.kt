package at.streamdock.ios

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import at.streamdock.app.sys.currentTimeMillis

/**
 * Player über der App (iPhone/iPad): Bild, darüber die Steuerung. Tippen = Steuerung ein/aus, nach oben/unten
 * wischen = nächster/voriger Sender, Liste = Senderliste. Oben links „X“ schließt (auch für den Prüfer-Rundgang).
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun PlayerOverlay() {
    val session = IosPlayer.session ?: return
    val item = IosPlayer.current ?: return

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .pointerInput(Unit) { detectTapGestures(onTap = { IosPlayer.toggleControls() }) }
            .pointerInput(Unit) {
                var total = 0f
                detectVerticalDragGestures(
                    onDragStart = { total = 0f },
                    onDragEnd = { if (total < -90f) IosPlayer.zap(1) else if (total > 90f) IosPlayer.zap(-1) },
                ) { _, dy -> total += dy }
            },
    ) {
        UIKitView(
            factory = { IosPlayer.container },
            modifier = Modifier.fillMaxSize(),
            properties = UIKitInteropProperties(isInteractive = false, isNativeAccessibilityEnabled = false),
        )

        if (IosPlayer.buffering && IosPlayer.message == null && !IosPlayer.paused) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).size(44.dp), color = Palette.Accent, strokeWidth = 3.dp)
        }

        if (IosPlayer.controls || IosPlayer.message != null) {
            Box(Modifier.fillMaxSize().background(Color(0x66000000)).windowInsetsPadding(WindowInsets.safeDrawing)) {
                // oben: schließen, Sender und Sendung, Bild-in-Bild, Liste
                Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    RoundButton(Icons.Rounded.Close, "Schließen") { IosPlayer.close() }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            (if (IosPlayer.canZap) "${IosPlayer.index + 1}  " else "") + item.title,
                            color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        val now = nowAndNext()
                        if (now != null) Text(now, color = Palette.Muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (IosPlayer.pipPossible && IosPlayer.engineKind == "av") RoundButton(Icons.Rounded.PictureInPictureAlt, "Bild-in-Bild") { IosPlayer.togglePip() }
                    if (session.items.size > 1) RoundButton(Icons.Rounded.Menu, "Senderliste") { IosPlayer.showList = !IosPlayer.showList; IosPlayer.showControls() }
                }

                // Mitte: Umschalten (Live) bzw. Spulen und Pause (Film)
                if (IosPlayer.canZap) {
                    Column(Modifier.align(Alignment.CenterEnd).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                        RoundButton(Icons.Rounded.KeyboardArrowUp, "Voriger Sender", big = true) { IosPlayer.zap(-1) }
                        RoundButton(Icons.Rounded.KeyboardArrowDown, "Nächster Sender", big = true) { IosPlayer.zap(1) }
                    }
                }
                Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!item.live) RoundButton(Icons.Rounded.Replay10, "10 s zurück", big = true) { IosPlayer.seekBy(-10) }
                    RoundButton(if (IosPlayer.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, if (IosPlayer.paused) "Weiter" else "Pause", big = true) { IosPlayer.togglePause() }
                    if (!item.live) RoundButton(Icons.Rounded.Forward10, "10 s vor", big = true) { IosPlayer.seekBy(10) }
                }

                // unten: Meldung, Fortschritt (Film), Bedienhinweis
                Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(14.dp)) {
                    IosPlayer.message?.let { Text(it, color = Palette.Warn, fontSize = 14.sp) }
                    if (!item.live && IosPlayer.duration > 0) {
                        Text("${clock(IosPlayer.position)} / ${clock(IosPlayer.duration)}", color = Color.White, fontSize = 13.sp)
                    } else if (IosPlayer.canZap && IosPlayer.message == null) {
                        Text("Nach oben/unten wischen: anderer Sender", color = Palette.Muted, fontSize = 12.sp)
                    }
                }
            }
        }

        if (IosPlayer.showList) ChannelPanel(session)
    }
}

@Composable
private fun ChannelPanel(session: IosPlayer.Session) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = if (maxWidth > 700.dp) 360.dp else maxWidth * 0.72f
        val list = rememberLazyListState(initialFirstVisibleItemIndex = (IosPlayer.index - 3).coerceAtLeast(0))
        Column(
            Modifier.align(Alignment.CenterEnd).width(w).fillMaxHeight().background(Color(0xF0101318))
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Sender", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                RoundButton(Icons.Rounded.Close, "Liste schließen") { IosPlayer.showList = false; IosPlayer.showControls() }
            }
            LazyColumn(state = list, modifier = Modifier.weight(1f)) {
                itemsIndexed(session.items) { i, ch ->
                    val sel = i == IosPlayer.index
                    Text(
                        "${i + 1}  ${ch.title}",
                        color = if (sel) Palette.Accent else Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.fillMaxWidth().clickable { IosPlayer.select(i); IosPlayer.showList = false; IosPlayer.showControls() }
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun RoundButton(icon: ImageVector, label: String, big: Boolean = false, onClick: () -> Unit) {
    val size = if (big) 58.dp else 44.dp
    IconButton(onClick = onClick, modifier = Modifier.size(size).clip(CircleShape).background(Color(0x55000000))) {
        Icon(icon, label, tint = Color.White, modifier = Modifier.size(if (big) 34.dp else 24.dp))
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

private fun clock(seconds: Double): String {
    val s = seconds.toLong()
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    fun two(v: Long) = if (v < 10) "0$v" else "$v"
    return if (h > 0) "$h:${two(m)}:${two(sec)}" else "$m:${two(sec)}"
}
