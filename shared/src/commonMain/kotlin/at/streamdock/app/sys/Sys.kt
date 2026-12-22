package at.streamdock.app.sys

import at.streamdock.json.CharInput
import kotlinx.coroutines.CoroutineDispatcher
import okio.BufferedSource
import okio.FileSystem

/** Was je Laufzeit (JVM: Android/Desktop, iOS) anders umgesetzt ist. */
expect fun currentTimeMillis(): Long

/** Bestandteile der Ortszeit des Geräts (gregorianisch). [dayOfWeek]: 1 = Montag … 7 = Sonntag. */
class LocalTime(
    val year: Int, val month: Int, val day: Int, val dayOfWeek: Int, val dayOfYear: Int, val hour: Int, val minute: Int,
)

expect fun localTime(epochMillis: Long): LocalTime

/** Ortszeit -> Unix-Millisekunden (gregorianisch, Zeitzone des Geräts). */
expect fun localMillis(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long

/** "20:15" */
fun hhmm(epochMillis: Long): String = localTime(epochMillis).let { "${pad2(it.hour)}:${pad2(it.minute)}" }

fun pad2(n: Int): String = n.toString().padStart(2, '0')

/** Kryptographisch sichere Zufallsbytes. */
expect fun secureRandomBytes(n: Int): ByteArray

/** Anzahl der Prozessorkerne (für paralleles Aufbereiten großer Listen). */
expect fun availableProcessors(): Int

/** Obergrenze für den App-Speicher (JVM/Android: Java-Heap, z. B. 384 MB auf TV-Sticks); iOS: Long.MAX_VALUE. */
expect fun maxHeapBytes(): Long

/** Für blockierende Datei- und Netzzugriffe. */
expect val ioDispatcher: CoroutineDispatcher

expect val fileSystem: FileSystem

/** UTF-8-Text aus [source] als Zeichenquelle für den JsonReader (JVM: InputStreamReader). */
expect fun utf8Chars(source: BufferedSource): CharInput

/** Einfache Sperre für kurze, nicht-suspendierende Abschnitte. */
expect class SyncLock()

expect inline fun <T> SyncLock.locked(block: () -> T): T

/** UTF-8-Dekodierung über okio (überall lauffähig). */
class Utf8CodePointInput(private val source: BufferedSource) : CharInput, AutoCloseable {
    private var pendingLow = -1

    override fun read(buf: CharArray, off: Int, len: Int): Int {
        var n = 0
        while (n < len) {
            if (pendingLow >= 0) {
                buf[off + n++] = pendingLow.toChar()
                pendingLow = -1
                continue
            }
            // nicht auf weitere Daten warten, wenn schon Zeichen da sind
            if (n > 0 && source.buffer.size == 0L) break
            if (source.exhausted()) break
            val cp = source.readUtf8CodePoint()
            if (cp < 0x10000) {
                buf[off + n++] = cp.toChar()
            } else {
                val v = cp - 0x10000
                buf[off + n++] = (0xD800 + (v shr 10)).toChar()
                pendingLow = 0xDC00 + (v and 0x3FF)
            }
        }
        return if (n == 0) -1 else n
    }

    override fun close() = source.close()
}
