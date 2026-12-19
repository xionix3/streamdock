package at.streamdock.app.data

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Jugendschutz-PIN: gespeichert wird nur „s1:<salt>:<sha256(salt:pin)>“ (im Favoriten-Stand des Kontos,
 * damit sie auf allen Geräten gilt). Gleiches Verfahren in Python (`sdcore.pin_matches`).
 */
object Pin {
    private fun sha256(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    fun hash(pin: String): String {
        val salt = ByteArray(8).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        return "s1:$salt:" + sha256("$salt:${pin.trim()}")
    }

    fun matches(stored: String?, pin: String): Boolean {
        val parts = stored?.split(":") ?: return false
        if (parts.size != 3 || parts[0] != "s1") return false
        return MessageDigest.isEqual(sha256("${parts[1]}:${pin.trim()}").toByteArray(), parts[2].toByteArray())
    }

    /** 4–8 Ziffern. */
    fun valid(pin: String): Boolean = pin.trim().length in 4..8 && pin.trim().all { it.isDigit() }
}
