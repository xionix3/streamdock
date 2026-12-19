package at.streamdock.core

import java.text.Normalizer

actual fun nfkd(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFKD)

actual fun nfd(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD)
