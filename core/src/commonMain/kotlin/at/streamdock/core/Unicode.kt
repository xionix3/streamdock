package at.streamdock.core

/** Unicode-Zerlegung NFKD (ᴴᴰ → HD, ¹ → 1, é → e + ´) – JVM: java.text.Normalizer, iOS: Foundation. */
internal expect fun nfkd(s: String): String

/** Unicode-Zerlegung NFD (é → e + ´). */
internal expect fun nfd(s: String): String
