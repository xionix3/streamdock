package at.streamdock.app.sys

import at.streamdock.json.CharInput
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import okio.BufferedSource
import okio.FileSystem
import java.io.InputStreamReader
import java.security.SecureRandom
import java.util.Calendar

actual fun currentTimeMillis(): Long = System.currentTimeMillis()

actual fun localTime(epochMillis: Long): LocalTime {
    val c = Calendar.getInstance().apply { timeInMillis = epochMillis }
    return LocalTime(
        year = c.get(Calendar.YEAR),
        month = c.get(Calendar.MONTH) + 1,
        day = c.get(Calendar.DAY_OF_MONTH),
        dayOfWeek = (c.get(Calendar.DAY_OF_WEEK) + 5) % 7 + 1,
        dayOfYear = c.get(Calendar.DAY_OF_YEAR),
        hour = c.get(Calendar.HOUR_OF_DAY),
        minute = c.get(Calendar.MINUTE),
    )
}

actual fun localMillis(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
    Calendar.getInstance().apply {
        clear()
        set(year, month - 1, day, hour, minute, 0)
    }.timeInMillis

private val random by lazy { SecureRandom() }

actual fun secureRandomBytes(n: Int): ByteArray = ByteArray(n).also { random.nextBytes(it) }

actual fun availableProcessors(): Int = Runtime.getRuntime().availableProcessors()

actual fun maxHeapBytes(): Long = Runtime.getRuntime().maxMemory()

actual val ioDispatcher: CoroutineDispatcher get() = Dispatchers.IO

actual val fileSystem: FileSystem get() = FileSystem.SYSTEM

actual fun utf8Chars(source: BufferedSource): CharInput {
    val r = InputStreamReader(source.inputStream(), Charsets.UTF_8)
    return object : CharInput, AutoCloseable {
        override fun read(buf: CharArray, off: Int, len: Int): Int = r.read(buf, off, len)
        override fun close() = r.close()
    }
}

actual class SyncLock actual constructor()

actual inline fun <T> SyncLock.locked(block: () -> T): T = synchronized(this) { block() }
