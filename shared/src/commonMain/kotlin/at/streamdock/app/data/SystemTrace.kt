package at.streamdock.app.data

/**
 * Berichte, die Android selbst über das Ende der App führt, als lesbarer Text für die Fehlerberichte.
 *
 * Abstürze außerhalb von Java (Grafiktreiber, Decoder …) liefert Android 12+ als „Tombstone“ im Protobuf-Format. Roh angehängt
 * war das Zeichensalat, und der abgestürzte Thread stand oft erst hinter der Längengrenze. Hier bleiben: Signal und Meldung,
 * Aufrufliste des abgestürzten Threads und des Hauptthreads, dazu was auf Mangel hindeutet (Threads, offene Dateien, belegter
 * Adressraum). Registerinhalte, Speicherauszüge und Systemprotokoll fallen weg: viel, selten hilfreich, und es könnten
 * Zugangsdaten darin stehen.
 *
 * Feldnummern: system/core/debuggerd/proto/tombstone.proto (AOSP).
 */
object SystemTrace {

    /** null, wenn nichts Brauchbares drinsteht. Abgeschnittene Daten sind in Ordnung: Es zählt, was bis dahin zu lesen war. */
    fun nativeCrash(data: ByteArray, maxChars: Int = 12_000): String? {
        val r = Report()
        runCatching { r.read(Proto(data)) }
        return if (r.signal.isEmpty() && r.threads.isEmpty()) null else r.text().take(maxChars)
    }

    /** „App reagiert nicht“: den Hauptthread voran – er steht sonst hinter seitenlanger Speicherstatistik –, dann der Anfang. */
    fun anr(full: String): String {
        val i = full.indexOf("\n\"main\" ")
        if (i < 0) return full.take(10_000)
        val end = full.indexOf("\n\n", i + 1).let { if (it < 0) full.length else it }
        return full.substring(i + 1, end).take(6_000) + "\n\n" + full.take(5_000)
    }

    private class Frame(val function: String, val file: String, val pc: Long)
    private class Thr(val id: Int, val name: String, val frames: List<Frame>)
    private class Group(var count: Int = 0, var bytes: Long = 0)

    private class Report {
        var signal = ""
        val threads = ArrayList<Thr>()
        private var arch = 0
        private var pid = 0
        private var tid = 0
        private var message = ""
        private var uptime = 0L
        private val causes = ArrayList<String>()
        private val files = HashMap<String, Group>()
        private val maps = HashMap<String, Group>()
        private var mapped = 0L
        private var mappedEnd = 0L
        private var gap = 0L

        fun read(p: Proto) {
            while (p.next()) when (p.field) {
                1 -> arch = p.long().toInt()
                5 -> pid = p.long().toInt()
                6 -> tid = p.long().toInt()
                10 -> signal(p.message())
                14 -> message = p.string()
                15 -> p.message().let { c -> while (c.next()) if (c.field == 1) causes += c.string() else c.skip() }
                16 -> p.message().let { e -> while (e.next()) if (e.field == 2) thread(e.message()) else e.skip() }
                17 -> mapping(p.message())
                19 -> p.message().let { f -> while (f.next()) if (f.field == 2) add(files, label(f.string()), 0) else f.skip() }
                20 -> uptime = p.long()
                else -> p.skip()
            }
        }

        private fun signal(p: Proto) {
            var name = ""
            var code = ""
            var address: Long? = null
            while (p.next()) when (p.field) {
                2 -> name = p.string()
                4 -> code = p.string()
                9 -> address = p.long()
                else -> p.skip()
            }
            signal = name + (if (code.isEmpty()) "" else " ($code)") + (address?.let { ", Adresse 0x" + it.toULong().toString(16) } ?: "")
        }

        private fun thread(p: Proto) {
            var id = 0
            var name = ""
            val frames = ArrayList<Frame>()
            while (p.next()) when (p.field) {
                1 -> id = p.long().toInt()
                2 -> name = p.string()
                4 -> frames += frame(p.message())
                else -> p.skip()
            }
            threads += Thr(id, name, frames)
        }

        private fun frame(p: Proto): Frame {
            var pc = 0L
            var function = ""
            var file = ""
            while (p.next()) when (p.field) {
                1 -> pc = p.long()
                4 -> function = p.string()
                6 -> file = p.string()
                else -> p.skip()
            }
            return Frame(function, file.substringAfterLast('/'), pc)
        }

        private fun mapping(p: Proto) {
            var begin = 0L
            var end = 0L
            var name = ""
            while (p.next()) when (p.field) {
                1 -> begin = p.long()
                2 -> end = p.long()
                7 -> name = p.string()
                else -> p.skip()
            }
            if (end <= begin) return
            if (mappedEnd > 0) gap = maxOf(gap, begin - mappedEnd)
            mappedEnd = end
            mapped += end - begin
            add(maps, label(name), end - begin)
        }

        private fun add(to: HashMap<String, Group>, key: String, bytes: Long) {
            val g = to.getOrPut(key) { Group() }
            g.count++
            g.bytes += bytes
        }

        fun text() = buildString {
            if (signal.isNotEmpty()) appendLine("Signal: $signal")
            if (message.isNotBlank()) appendLine("Meldung: " + message.trim().replace('\n', ' ').take(500))
            causes.forEach { appendLine("Ursache: " + it.replace('\n', ' ').take(300)) }
            if (uptime > 0) appendLine("App lief seit ${uptime / 60} min ${uptime % 60} s")
            val crashed = threads.firstOrNull { it.id == tid }
            val main = threads.firstOrNull { it.id == pid }
            appendLine()
            if (crashed != null) stack("Abgestürzt in", crashed, 40) else appendLine("Abgestürzter Thread ($tid) fehlt im Bericht")
            if (main != null && main !== crashed) stack("Hauptthread", main, 25)
            threads.firstOrNull { it.name == "RenderThread" && it !== crashed }?.let { stack("Grafik", it, 15) }

            val names = HashMap<String, Group>()
            threads.forEach { add(names, numbered(it.name), 0) }
            if (threads.isNotEmpty()) appendLine("Threads: ${threads.size} – " + byCount(names, 14))
            if (files.isNotEmpty()) appendLine("Offene Dateien: ${files.values.sumOf { it.count }} – " + byCount(files, 10))
            if (mapped > 0) {
                val of = if (arch == 0 || arch == 2) " von höchstens 4096 MB (32 Bit), größte Lücke ${gap shr 20} MB" else ""      // ARM32, x86
                appendLine("Adressraum: ${mapped shr 20} MB$of – " + maps.entries.sortedByDescending { it.value.bytes }.take(10)
                    .joinToString { "${it.key} ${it.value.bytes shr 20} MB" + if (it.value.count > 1) " (${it.value.count}×)" else "" })
            }
        }

        private fun StringBuilder.stack(title: String, t: Thr, max: Int) {
            appendLine("$title: ${t.name} (${t.id})")
            t.frames.take(max).forEachIndexed { i, f ->
                appendLine("  #${i.toString().padStart(2, '0')} " + f.function.ifEmpty { "pc 0x" + f.pc.toULong().toString(16) }.take(180) +
                    if (f.file.isEmpty()) "" else " (${f.file})")
            }
            if (t.frames.size > max) appendLine("  … ${t.frames.size - max} weitere")
            appendLine()
        }

        private fun byCount(groups: Map<String, Group>, max: Int) = groups.entries.sortedWith(compareBy({ -it.value.count }, { it.key })).take(max)
            .joinToString { it.key + if (it.value.count > 1) " ×${it.value.count}" else "" }
    }

    /** Gleichartiges zusammenfassen: „socket:[4711]“ → „socket:[#]“, „/system/lib/libhwui.so“ → „libhwui.so“. */
    private fun label(raw: String): String {
        val s = raw.removeSuffix("(deleted)").trim()
        return when {
            s.isEmpty() -> "ohne Namen"
            s.startsWith("[anon:") -> numbered(s.substring(6).removeSuffix("]"))
            s.startsWith("/dev/") || s.startsWith("/dmabuf") || s.startsWith("/memfd") -> numbered(s)
            s.startsWith("/") -> s.substringAfterLast('/')
            else -> numbered(s)
        }.take(60)
    }

    private fun numbered(s: String) = buildString { for (c in s) if (c !in '0'..'9') append(c) else if (!endsWith('#')) append('#') }

    /** Das Nötigste, um Protobuf zu lesen. Passt die Art eines Felds nicht, wird es übersprungen. */
    private class Proto(private val b: ByteArray, private var pos: Int = 0, private val end: Int = b.size) {
        var field = 0
            private set
        private var type = 0

        fun next(): Boolean {
            if (pos >= end) return false
            val key = varint().toInt()
            field = key ushr 3
            type = key and 7
            return true
        }

        fun long(): Long = if (type == 0) varint() else { skip(); 0 }

        fun string(): String {
            if (type != 2) { skip(); return "" }
            val n = length()
            return b.decodeToString(pos, pos + n).also { pos += n }
        }

        fun message(): Proto {
            if (type != 2) { skip(); return Proto(b, end, end) }
            val n = length()
            return Proto(b, pos, pos + n).also { pos += n }
        }

        fun skip() {
            val n = when (type) { 0 -> { varint(); 0 }; 1 -> 8; 2 -> length(); 5 -> 4; else -> throw IllegalArgumentException("Feldart $type") }
            require(n <= end - pos)
            pos += n
        }

        private fun length(): Int {
            val n = varint()
            require(n >= 0 && n <= end - pos)
            return n.toInt()
        }

        private fun varint(): Long {
            var r = 0L
            var shift = 0
            while (true) {
                require(pos < end && shift < 70)
                val x = b[pos++].toInt()
                if (shift < 64) r = r or ((x and 0x7f).toLong() shl shift)
                if (x >= 0) return r
                shift += 7
            }
        }
    }
}
