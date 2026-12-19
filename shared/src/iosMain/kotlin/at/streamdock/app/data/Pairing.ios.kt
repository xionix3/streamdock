package at.streamdock.app.data

/** Auf iPhone/iPad wird nur gescannt, kein Empfänger im Heimnetz. */
actual fun createPairServer(deviceName: String, onPayload: (PairPayload) -> String?): PairServer? = null
