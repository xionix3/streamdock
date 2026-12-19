package at.streamdock.core

import java.text.Normalizer

internal actual fun nfkd(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFKD)

internal actual fun nfd(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD)
