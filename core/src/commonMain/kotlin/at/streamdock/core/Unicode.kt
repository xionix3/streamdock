package at.streamdock.core

/** Unicode-Zerlegung NFKD (ᴴᴰ → HD, ¹ → 1, é → e + ´) – JVM: java.text.Normalizer, iOS: Foundation. */
expect fun nfkd(s: String): String

/** Unicode-Zerlegung NFD (é → e + ´). */
expect fun nfd(s: String): String
