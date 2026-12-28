package at.streamdock.app.ui

import android.view.KeyEvent
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * Suchfeld. Am Fernseher geht die Tastatur erst mit OK auf: Sonst käme sie schon, wenn man auf dem Weg zur Liste nur über
 * das Feld fährt, und nähme alle Pfeiltasten an sich. [direct]: Seite, auf der man ohnehin tippen will („Suche“).
 */
@Composable
fun SearchField(query: String, label: String, direct: Boolean = false, onChange: (String) -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    val onOk = LocalUi.current.tv && !direct
    var typing by remember { mutableStateOf(!onOk) }
    var field by remember { mutableStateOf(false) }                       // Fokus im Feld selbst, nicht am ✕
    val touch = remember { MutableInteractionSource() }
    if (onOk) {
        LaunchedEffect(touch) { touch.interactions.collect { if (it is PressInteraction.Press) typing = true } }     // Maus
        LaunchedEffect(typing) { if (typing) { delay(150); keyboard?.show() } }
    }
    OutlinedTextField(
        value = query, onValueChange = onChange, singleLine = true, readOnly = !typing, interactionSource = touch,
        placeholder = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { SdIcon(Icons.Rounded.Search, tint = Palette.Muted) },
        trailingIcon = if (query.isNotEmpty()) ({ IconAction(Icons.Rounded.Close, "Suche leeren", onClick = { onChange("") }) }) else null,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
        shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Palette.Accent, unfocusedBorderColor = Palette.Line,
            focusedContainerColor = Palette.Panel, unfocusedContainerColor = Palette.Panel,
            focusedTextColor = Palette.Text, unfocusedTextColor = Palette.Text, cursorColor = Palette.Accent,
        ),
        modifier = Modifier.fillMaxWidth()
            .onFocusChanged { field = it.isFocused; if (onOk && !it.hasFocus) typing = false }
            .onPreviewKeyEvent { ev ->
                val k = ev.nativeKeyEvent
                val enter = k.keyCode == KeyEvent.KEYCODE_ENTER || k.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                if (!onOk || !field || !(k.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || (enter && !typing))) return@onPreviewKeyEvent false
                if (k.action == KeyEvent.ACTION_DOWN && k.repeatCount == 0) { if (typing) keyboard?.show() else typing = true }
                true
            }
            .dpadLeavesField(),
    )
}
