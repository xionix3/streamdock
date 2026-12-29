@file:OptIn(ExperimentalTvMaterial3Api::class)

package at.streamdock.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import at.streamdock.app.data.MediaInfo
import at.streamdock.core.IndexedChannel
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** Was der Anbieter über einen Film weiß: Handlung, Jahr, Dauer, Mitwirkende. Abspielen geht gleich von hier, auch während es noch lädt. */
@Composable
fun FilmInfoDialog(vm: AppViewModel, c: IndexedChannel, onDismiss: () -> Unit) {
    val ui = LocalUi.current
    var info by remember { mutableStateOf<MediaInfo?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val known by vm.positions.collectAsStateWithLifecycle()
    val started = known[vm.resumeKey(c)]?.takeIf { !it.done }
    LaunchedEffect(c.channel.uid) {
        try { info = vm.filmInfo(c) } catch (e: CancellationException) { throw e } catch (e: Exception) { error = e.message ?: "Infos nicht verfügbar" }
    }
    DialogFrame(c.channel.name, onDismiss) {
        val play = remember { FocusRequester() }
        val i = info
        Row {
            Box(Modifier.width(if (ui.phone) 84.dp else 104.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)).background(Palette.PanelHigh)) {
                if (!c.channel.logo.isNullOrBlank()) AsyncImage(model = c.channel.logo, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                when {
                    error != null -> Hint(error ?: "", color = Palette.Error)
                    i == null -> Hint("Infos werden geladen …")
                    i.isEmpty -> Hint("Der Anbieter liefert zu diesem Film keine Infos.")
                    i.facts.isNotEmpty() -> Text(i.facts, fontSize = 14.sp, color = Palette.Accent)
                }
                Spacer(Modifier.height(12.dp))
                Buttons {
                    ActionButton(if (started != null) "Weiterschauen" else "Abspielen", Modifier.focusRequester(play)) { onDismiss(); vm.play(listOf(c), 0) }
                    if (started != null) ActionButton("Von vorn", primary = false) { onDismiss(); vm.forgetPosition(c); vm.play(listOf(c), 0) }
                }
            }
        }
        LaunchedEffect(Unit) { delay(80); runCatching { play.requestFocus() } }
        if (i != null) MediaText(i, lines = if (ui.tv) 9 else Int.MAX_VALUE)
    }
}

/** Handlung und Mitwirkende. [lines]: Am Fernseher kann man in einem Text nicht blättern – dort lieber kürzen als abschneiden. */
@Composable
private fun MediaText(i: MediaInfo, lines: Int) {
    if (i.plot.isNotEmpty()) {
        Spacer(Modifier.height(14.dp))
        Text(i.plot, fontSize = 14.sp, lineHeight = 20.sp, color = Palette.Text, maxLines = lines, overflow = TextOverflow.Ellipsis)
    }
    val people = listOfNotNull(i.cast.ifEmpty { null }?.let { "Mit $it" }, i.director.ifEmpty { null }?.let { "Regie: $it" })
    if (people.isNotEmpty()) {
        Spacer(Modifier.height(10.dp))
        people.forEach { Text(it, fontSize = 13.sp, color = Palette.Muted, maxLines = 2, overflow = TextOverflow.Ellipsis) }
    }
}
