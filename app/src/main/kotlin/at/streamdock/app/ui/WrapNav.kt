package at.streamdock.app.ui

import android.view.KeyEvent
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalFocusManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Listen „rundherum“ mit der Fernbedienung: ganz oben + ▲ springt zum letzten Eintrag, ganz unten + ▼ zum ersten
 * (im Raster in derselben Spalte). Nur beim ersten Druck – wer ▲ gedrückt hält, bleibt oben stehen.
 */
@Stable
class WrapNav internal constructor(
    private val scope: CoroutineScope,
    private val scrollTo: suspend (Int) -> Unit,
    internal val columns: () -> Int,
) {
    internal var target by mutableIntStateOf(-1)

    internal fun jump(to: Int) {
        scope.launch {
            runCatching { scrollTo(to) }
            target = to
        }
    }
}

@Composable
fun rememberWrapNav(state: LazyListState): WrapNav {
    val scope = rememberCoroutineScope()
    return remember(state) { WrapNav(scope, { state.scrollToItem(it) }, { 1 }) }
}

@Composable
fun rememberWrapNav(state: LazyGridState): WrapNav {
    val scope = rememberCoroutineScope()
    return remember(state) {
        WrapNav(scope, { state.scrollToItem(it) }, {
            (state.layoutInfo.visibleItemsInfo.maxOfOrNull { it.column } ?: 0) + 1
        })
    }
}

/** An jeden Eintrag der Liste hängen (index = Position, count = Anzahl Einträge). */
fun Modifier.wrapNav(nav: WrapNav?, index: Int, count: Int): Modifier = if (nav == null) this else composed {
    val focus = remember { FocusRequester() }
    val t = nav.target
    LaunchedEffect(t) {
        if (t != index) return@LaunchedEffect
        // Eintrag ist gerade erst ins Bild gescrollt: fokussieren, sobald er angehängt ist
        repeat(4) {
            if (runCatching { focus.requestFocus() }.isSuccess) { nav.target = -1; return@LaunchedEffect }
            withFrameNanos { }
        }
        nav.target = -1
    }
    focusRequester(focus).onPreviewKeyEvent { ev ->
        val k = ev.nativeKeyEvent
        if (k.action != KeyEvent.ACTION_DOWN || k.repeatCount != 0 || count < 2) return@onPreviewKeyEvent false
        val cols = nav.columns().coerceAtLeast(1)
        val col = index % cols
        when (k.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> if (index < cols) {
                // unterster Eintrag derselben Spalte
                nav.jump(col + ((count - 1 - col).coerceAtLeast(0) / cols) * cols)
                true
            } else false
            KeyEvent.KEYCODE_DPAD_DOWN -> if (index + cols > count - 1) {
                nav.jump(minOf(col, count - 1))
                true
            } else false
            else -> false
        }
    }
}

/**
 * Fernbedienung bzw. Tastatur: ▲/▼ verlassen ein einzeiliges Eingabefeld. Sonst schluckt das Feld die Tasten
 * (Cursor an Anfang/Ende) und man kommt am Fernseher nicht mehr in die Liste darunter.
 */
fun Modifier.dpadLeavesField(): Modifier = composed {
    val focus = LocalFocusManager.current
    onPreviewKeyEvent { ev ->
        val k = ev.nativeKeyEvent
        if (k.action != KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
        when (k.keyCode) {
            KeyEvent.KEYCODE_DPAD_DOWN -> focus.moveFocus(FocusDirection.Down)
            KeyEvent.KEYCODE_DPAD_UP -> focus.moveFocus(FocusDirection.Up)
            else -> false
        }
    }
}
