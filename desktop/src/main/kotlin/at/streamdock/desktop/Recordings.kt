package at.streamdock.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import at.streamdock.app.data.KeyValueStore
import at.streamdock.app.data.PlayItem
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Ordner mit den Aufnahmen. Alles Wissenswerte steht im Dateinamen: „Tatort – ORF 2 – 2026-12-29 20.15.ts“, nach einer
 * Unterbrechung dazu „… 20.15 (Teil 2).ts“. So bleiben die Dateien auch ohne StreamDock verständlich.
 */
class Recordings(private val kv: KeyValueStore) {

    /** Eine Aufnahme mit allen Teilen; [at] = Beginn. */
    class Entry(val title: String, val channel: String, val at: LocalDateTime?, val parts: List<File>) {
        val bytes: Long get() = parts.sumOf { it.length() }
        val key: String get() = parts.first().name
    }

    var folder by mutableStateOf(kv.getString("recordFolder", null)?.let { File(it) } ?: File(videos(), "StreamDock"))
        private set

    /** Warum sich im Ordner nichts speichern lässt, null = geht. */
    fun problem(to: File = folder): String? = when {
        !to.isDirectory && !to.mkdirs() -> "Den Ordner ${to.path} gibt es nicht."
        runCatching { File.createTempFile("streamdock", ".tmp", to).delete() }.getOrDefault(false) -> null
        else -> "Im Ordner ${to.path} darf StreamDock nichts speichern."
    }

    /** -> Fehlertext */
    fun changeFolder(to: File): String? = problem(to) ?: run { folder = to; kv.putString("recordFolder", to.path); null }

    /** Neue Datei für den [part]. Teil einer Aufnahme; gibt es sie schon, eine Minute später im Namen. */
    fun newFile(title: String, channel: String, since: Long, part: Int, ext: String): File {
        val name = listOf(clean(title), clean(channel.replace(DASH, "-"))).filter { it.isNotEmpty() }.distinct().joinToString(DASH) + DASH +
            LocalDateTime.ofInstant(Instant.ofEpochSecond(since), ZoneId.systemDefault()).format(STAMP)
        val file = File(folder, name + (if (part > 1) " (Teil $part)" else "") + "." + ext)
        return if (file.exists()) newFile(title, channel, since + 60, part, ext) else file
    }

    /** Leere Teile weg (dort kam nichts mehr an) -> so viel ist es insgesamt */
    fun tidy(parts: List<File>): Long {
        parts.filter { it.exists() && it.length() == 0L }.forEach { it.delete() }
        return parts.sumOf { it.length() }
    }

    /** Neueste zuerst. */
    fun list(): List<Entry> {
        val files = folder.listFiles { f -> f.isFile && f.extension.lowercase() in EXT && f.length() > 0 }.orEmpty()
        return files.groupBy { PART.replace(it.nameWithoutExtension, "") }.map { (name, parts) ->
            val m = NAME.matchEntire(name)
            val at = m?.let { runCatching { LocalDateTime.parse(it.groupValues[2], STAMP) }.getOrNull() }
            val texts = (if (at != null) m.groupValues[1] else name)
            Entry(texts.substringBeforeLast(DASH), texts.substringAfterLast(DASH, "").takeIf { at != null }.orEmpty(), at, parts.sortedBy { number(it) })
        }.sortedByDescending { it.at ?: LocalDateTime.ofInstant(Instant.ofEpochMilli(it.parts.first().lastModified()), ZoneId.systemDefault()) }
    }

    fun items(e: Entry): List<PlayItem> = e.parts.mapIndexed { i, f ->
        PlayItem(e.title + if (e.parts.size > 1) " (Teil ${i + 1})" else "", f.absolutePath, live = false, key = "r|" + f.name)
    }

    fun delete(e: Entry): Boolean = e.parts.map { it.delete() }.all { it }

    private fun number(f: File): Int = PART.find(f.nameWithoutExtension)?.groupValues?.get(1)?.toIntOrNull() ?: 1

    companion object {
        private const val DASH = " – "
        private val EXT = setOf("ts", "mkv")
        private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm")
        private val NAME = Regex("(.+)$DASH(\\d{4}-\\d{2}-\\d{2} \\d{2}\\.\\d{2})")
        private val PART = Regex(" \\(Teil (\\d+)\\)$")

        /** Im Mac App Store darf StreamDock nur in seinen eigenen, versteckten Ordner schreiben – dort gibt es das Aufnehmen nicht. */
        val available: Boolean = System.getenv("APP_SANDBOX_CONTAINER_ID") == null

        /** Was Windows in Dateinamen nicht erlaubt, und alles Unsichtbare, raus. */
        internal fun clean(s: String): String = s.map { if (it in "\\/:*?\"<>|" || it < ' ') ' ' else it }.joinToString("")
            .replace(Regex("\\s+"), " ").trim().trimEnd('.').take(90).trim()

        fun size(bytes: Long): String = when {
            bytes >= 1L shl 30 -> "%.1f GB".format(java.util.Locale.GERMANY, bytes / 1073741824.0)
            else -> "${bytes / 1048576} MB"
        }

        private interface Shell32 : Library { fun SHGetKnownFolderPath(id: Pointer, flags: Int, token: Pointer?, path: PointerByReference): Int }
        private interface Ole32 : Library { fun CoTaskMemFree(p: Pointer) }

        /** Ordner „Videos“ des Benutzers – unter Windows darf er auf einem anderen Laufwerk liegen, unter Linux anders heißen. */
        private fun videos(): File {
            val home = File(System.getProperty("user.home"))
            val own = runCatching {
                when {
                    Platform.isWindows() -> {
                        val id = Memory(16)                      // FOLDERID_Videos {18989B1D-99B5-455B-841C-AB7C74E4DDFC}
                        id.setInt(0, 0x18989B1D); id.setShort(4, 0x99B5.toShort()); id.setShort(6, 0x455B)
                        intArrayOf(0x84, 0x1C, 0xAB, 0x7C, 0x74, 0xE4, 0xDD, 0xFC).forEachIndexed { i, b -> id.setByte(8L + i, b.toByte()) }
                        val out = PointerByReference()
                        if (Native.load("shell32", Shell32::class.java).SHGetKnownFolderPath(id, 0, null, out) != 0) null
                        else out.value.getWideString(0).also { Native.load("ole32", Ole32::class.java).CoTaskMemFree(out.value) }
                    }
                    Platform.isMac() -> File(home, "Movies").path
                    else -> File(System.getenv("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() } ?: File(home, ".config").path, "user-dirs.dirs").readLines()
                        .firstOrNull { it.startsWith("XDG_VIDEOS_DIR=") }?.substringAfter('=')?.trim('"')?.replace("\$HOME", home.path)
                }
            }.getOrNull()
            return own?.let { File(it) }?.takeIf { it.path.isNotBlank() && it != home } ?: File(home, "Videos")
        }
    }
}
