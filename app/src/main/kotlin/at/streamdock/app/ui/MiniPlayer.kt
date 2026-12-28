package at.streamdock.app.ui

import android.content.Context
import android.content.Intent
import android.view.LayoutInflater
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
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
 * Eigene Leiste unter dem Inhalt (nicht darüber): So bleibt die Liste bis zum letzten Eintrag sichtbar – als das Bild
 * noch über der Liste lag, verdeckte es am Fernseher genau die Sender, die man gerade durchging. Außerdem darf nichts über
 * dem Bild liegen und es nicht durchscheinen: Es läuft als SurfaceView hinter dem Fenster (Grund in mini_player.xml).
 *
 * OK/Tippen: wieder groß · lange OK bzw. ✕: beenden · denselben Sender wählen: groß · anderen Sender wählen: der läuft groß.
 * Zurück auf der Favoriten-Seite beendet das kleine Bild ebenfalls (siehe AppRoot).
 *
 * [compact]: wenig Höhe (Tastatur offen, Handy quer) – dann nur ein ganz kleines Bild.
 */
@OptIn(UnstableApi::class, ExperimentalTvMaterial3Api::class)
@Composable
fun MiniPlayer(ui: UiInfo, compact: Boolean) {
    val ctx = LocalContext.current
    val player = Playback.player
    if (player == null) {
        LaunchedEffect(Unit) { Playback.hideMini() }
        return
    }
    val videoHeight = when {
        compact -> 54.dp
        ui.tv -> 108.dp
        ui.phone -> 80.dp
        else -> 100.dp
    }
    Pressable(
        onClick = { openFull(ctx) },
        onLongClick = { Playback.stop(ctx) },
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = if (ui.tv) 20.dp else 8.dp),
        shape = RoundedCornerShape(14.dp),
        container = Palette.Panel,
        focusScale = 1f,
    ) {
        Row(Modifier.fillMaxWidth().padding(5.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.height(videoHeight).aspectRatio(16f / 9f, matchHeightConstraintsFirst = true).clip(RoundedCornerShape(10.dp)).background(Color.Black)) {
                // Jedes Mal eine neue Ansicht: Der große Player hat dem alten kleinen Bild die Ausgabe weggenommen
                key(Playback.miniSeq) {
                    AndroidView(
                        factory = { c ->
                            (LayoutInflater.from(c).inflate(R.layout.mini_player, null) as PlayerView).also {
                                it.keepScreenOn = true       // es läuft ein Bild: weder Bildschirmschoner noch Abdunkeln
                                it.player = player
                            }
                        },
                        update = { v -> if (v.player !== Playback.player) v.player = Playback.player },
                        onRelease = { v -> v.player = null },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    Playback.nowPlaying, maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis,
                    fontSize = if (ui.tv) 17.sp else 15.sp, fontWeight = FontWeight.SemiBold,
                )
                Text(
                    Playback.trouble ?: Playback.limit ?: if (ui.tv) "OK: groß  ·  lange OK: beenden" else "Tippen: groß",
                    maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis, fontSize = 12.sp, color = LocalMuted(),
                )
            }
            if (!ui.tv) IconAction(Icons.Rounded.Close, "Kleines Bild beenden", onClick = { Playback.stop(ctx) })
        }
    }
}
