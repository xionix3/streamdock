package at.streamdock.app.sys

import at.streamdock.json.CharInput
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import okio.BufferedSource
import okio.FileSystem
import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarIdentifierGregorian
import platform.Foundation.NSCalendarUnitDay
import platform.Foundation.NSCalendarUnitHour
import platform.Foundation.NSCalendarUnitMinute
import platform.Foundation.NSCalendarUnitMonth
import platform.Foundation.NSCalendarUnitWeekday
import platform.Foundation.NSCalendarUnitYear
import platform.Foundation.NSDate
import platform.Foundation.NSDateComponents
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSRecursiveLock
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.timeIntervalSince1970
import platform.Security.SecRandomCopyBytes
import platform.Security.kSecRandomDefault

actual fun currentTimeMillis(): Long = (NSDate().timeIntervalSince1970 * 1000.0).toLong()

actual fun localTime(epochMillis: Long): LocalTime {
    val date = NSDate.dateWithTimeIntervalSince1970(epochMillis / 1000.0)
    val cal = NSCalendar(calendarIdentifier = NSCalendarIdentifierGregorian)
    val units = NSCalendarUnitYear or NSCalendarUnitMonth or NSCalendarUnitDay or NSCalendarUnitWeekday or
        NSCalendarUnitHour or NSCalendarUnitMinute
    val c = cal.components(units, fromDate = date)
    val doy = cal.ordinalityOfUnit(NSCalendarUnitDay, inUnit = NSCalendarUnitYear, forDate = date).toInt()
    return LocalTime(
        year = c.year.toInt(),
        month = c.month.toInt(),
        day = c.day.toInt(),
        dayOfWeek = (c.weekday.toInt() + 5) % 7 + 1,
        dayOfYear = doy,
        hour = c.hour.toInt(),
        minute = c.minute.toInt(),
    )
}

actual fun localMillis(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long {
    val cal = NSCalendar(calendarIdentifier = NSCalendarIdentifierGregorian)
    val c = NSDateComponents()
    c.year = year.toLong()
    c.month = month.toLong()
    c.day = day.toLong()
    c.hour = hour.toLong()
    c.minute = minute.toLong()
    val d = cal.dateFromComponents(c) ?: return 0L
    return (d.timeIntervalSince1970 * 1000.0).toLong()
}

@OptIn(ExperimentalForeignApi::class)
actual fun secureRandomBytes(n: Int): ByteArray {
    val out = ByteArray(n)
    if (n > 0) out.usePinned { SecRandomCopyBytes(kSecRandomDefault, n.toULong(), it.addressOf(0)) }
    return out
}

actual fun availableProcessors(): Int = NSProcessInfo.processInfo.activeProcessorCount.toInt().coerceAtLeast(1)

actual fun maxHeapBytes(): Long = Long.MAX_VALUE

actual val ioDispatcher: CoroutineDispatcher get() = Dispatchers.IO

actual val fileSystem: FileSystem get() = FileSystem.SYSTEM

actual fun utf8Chars(source: BufferedSource): CharInput = Utf8CodePointInput(source)

actual class SyncLock actual constructor() {
    @PublishedApi internal val lock = NSRecursiveLock()
}

actual inline fun <T> SyncLock.locked(block: () -> T): T {
    lock.lock()
    try {
        return block()
    } finally {
        lock.unlock()
    }
}
