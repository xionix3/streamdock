package at.streamdock.app.data

import at.streamdock.app.sys.secureRandomBytes
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString

/**
 * Jugendschutz-PIN: gespeichert wird nur „s1:<salt>:<sha256(salt:pin)>“ (im Favoriten-Stand des Kontos,
 * damit sie auf allen Geräten gilt). Gleiches Verfahren in Python (`sdcore.pin_matches`).
 */
object Pin {
    private fun sha256(s: String): String = s.encodeUtf8().sha256().hex()

    fun hash(pin: String): String {
        val salt = secureRandomBytes(8).toByteString().hex()
        return "s1:$salt:" + sha256("$salt:${pin.trim()}")
    }

    fun matches(stored: String?, pin: String): Boolean {
        val parts = stored?.split(":") ?: return false
        if (parts.size != 3 || parts[0] != "s1") return false
        return constantTimeEquals(sha256("${parts[1]}:${pin.trim()}"), parts[2])
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
        return diff == 0
    }

    /** 4–8 Ziffern. */
    fun valid(pin: String): Boolean = pin.trim().length in 4..8 && pin.trim().all { it.isDigit() }
}
