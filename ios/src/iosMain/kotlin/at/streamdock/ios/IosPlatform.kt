package at.streamdock.ios

import at.streamdock.app.data.PlayItem
import at.streamdock.app.data.PlaylistConfig
import at.streamdock.app.data.SafeFile
import at.streamdock.app.data.Settings
import at.streamdock.app.reminders.Reminder
import at.streamdock.app.sys.currentTimeMillis
import at.streamdock.app.sys.fileSystem
import at.streamdock.app.ui.Platform
import at.streamdock.json.JSONArray
import okio.Path.Companion.toPath
import platform.Foundation.NSBundle
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSUserDomainMask

internal object IosInfo {
    val version: String
        get() = (NSBundle.mainBundle.infoDictionary?.get("CFBundleShortVersionString") as? String ?: "dev") +
            " (" + (NSBundle.mainBundle.infoDictionary?.get("CFBundleVersion") as? String ?: "0") + ")"
}

internal object IosFiles {
    /** Application Support/StreamDock – wird nicht in „Dateien“ angezeigt, aber gesichert. */
    fun appDir(): String {
        val base = NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).firstOrNull() as? String
            ?: NSTemporaryDirectory()
        val dir = "$base/StreamDock"
        runCatching { fileSystem.createDirectories(dir.toPath()) }
        return dir
    }
}

internal class IosPlatform(private val dir: String, private val settings: Settings) : Platform {
    private val crashFile = "$dir/crash-last.txt".toPath()
    private val reminderFile = "$dir/reminders.json".toPath()

    override val versionName: String get() = IosInfo.version

    override fun writeCrash(title: String, e: Throwable) {
        val text = "$title\n${IosInfo.version}\n\n${e.stackTraceToString().take(12_000)}"
        runCatching { fileSystem.write(crashFile) { writeUtf8(text) } }
    }

    override fun readCrash(): String? = runCatching { fileSystem.read(crashFile) { readUtf8() } }.getOrNull()

    override fun clearCrash() { runCatching { fileSystem.delete(crashFile) } }

    private fun all(): List<Reminder> = runCatching {
        val a = SafeFile.read(reminderFile) { JSONArray(it) } ?: JSONArray()
        (0 until a.length()).map { Reminder.fromJson(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    private fun save(list: List<Reminder>) {
        val a = JSONArray()
        list.forEach { a.put(it.toJson()) }
        runCatching { SafeFile.write(reminderFile, keep = true) { writeUtf8(a.toString()) } }
    }

    override fun addReminder(r: Reminder) {
        save(all().filterNot { it.id == r.id } + r)
        IosNotifications.schedule(r)
    }

    override fun removeReminder(id: String) {
        save(all().filterNot { it.id == id })
        IosNotifications.cancel(id)
    }

    override fun upcomingReminders(): List<Reminder> {
        val now = currentTimeMillis() / 1000
        val list = all()
        val keep = list.filter { it.end > now || it.start > now }        // manche Programme nennen kein Ende
        if (keep.size != list.size) save(keep)
        return keep.sortedBy { it.start }
    }

    override val store: String get() = "den App Store"
    override val canRefresh: Boolean get() = IosPlayer.session == null

    override fun startPlayer(items: List<PlayItem>, index: Int, playlists: Map<String, PlaylistConfig>) {
        IosPlayer.play(items, index, settings.userAgent.takeIf { it.isNotBlank() })
    }
}
