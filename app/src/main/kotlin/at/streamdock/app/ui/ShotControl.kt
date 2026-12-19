package at.streamdock.app.ui

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Nur für automatische Store-Bilder (Debug-Build, siehe .github/workflows/store-bilder.yml):
 * per Intent-Extra „sd_screen“ gewählter Bereich.
 */
object ShotControl {
    val screen = MutableStateFlow<Screen?>(null)
    val query = MutableStateFlow<String?>(null)
}
