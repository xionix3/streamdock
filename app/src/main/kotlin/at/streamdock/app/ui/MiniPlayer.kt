package at.streamdock.app.ui

import android.content.Context
import android.content.Intent
import android.view.LayoutInflater
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import at.streamdock.app.R
import at.streamdock.app.player.Playback
import at.streamdock.app.player.PlayerActivity

/** Kleines Bild wieder groß machen (gleicher Sender, ohne neu zu verbinden). */
private fun openFull(ctx: Context) {
    Playback.opening = true
    ctx.startActivity(
        Intent(ctx, PlayerActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(PlayerActivity.EXTRA_RESUME, true),
    )
}

/**
 * Live-TV läuft nach Zurück aus dem Player klein mit Ton weiter, während man einen anderen Sender sucht.
 * OK/Tippen: wieder groß · lange OK / ✕: beenden · anderen Sender wählen: der läuft dann groß.
 * Am Fernseher beendet außerdem Zurück auf der Favoriten-Seite das kleine Bild (siehe AppRoot).
 */
@OptIn(UnstableApi::class, ExperimentalTvMaterial3Api::class)
@Composable
fun BoxScope.MiniPlayer(ui: UiInfo) {
    val ctx = LocalContext.current
    val player = Playback.player
    if (player == null) {
        LaunchedEffect(Unit) { Playback.mini = false }
        return
    }
    val title = Playback.current()?.title.orEmpty()
    val width = when (ui.kind) { UiKind.TV -> 360.dp; UiKind.TABLET -> 300.dp; UiKind.PHONE -> 210.dp }
    Pressable(
        onClick = { openFull(ctx) },
        onLongClick = { Playback.stop(ctx) },
        modifier = Modifier
            .align(Alignment.BottomEnd)
            // Handy: über der unteren Leiste bleiben
            .padding(end = ui.edge, bottom = if (ui.phone) 76.dp else ui.edge)
            .width(width),
        shape = RoundedCornerShape(12.dp),
        container = Color.Black,
        focusScale = 1f,
    ) {
        Column(Modifier.fillMaxWidth().padding(3.dp)) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(9.dp)).background(Color.Black)) {
                AndroidView(
                    factory = { c ->
                        (LayoutInflater.from(c).inflate(R.layout.mini_player, null) as PlayerView).also { it.player = player }
                    },
                    update = { v -> if (v.player !== Playback.player) v.player = Playback.player },
                    onRelease = { v -> v.player = null },
                    modifier = Modifier.fillMaxSize(),
                )
                if (!ui.tv) {
                    Box(
                        Modifier.align(Alignment.TopEnd).padding(4.dp).size(28.dp).clip(CircleShape)
                            .background(Color(0xAA000000)).clickable { Playback.stop(ctx) },
                        contentAlignment = Alignment.Center,
                    ) { SdIcon(Icons.Rounded.Close, size = 18.dp, tint = Color.White) }
                }
            }
            Text(
                if (ui.tv) "OK = groß  ·  $title" else title,
                maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
            )
        }
    }
}
