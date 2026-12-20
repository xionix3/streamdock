package at.streamdock.core

import org.junit.Test
import kotlin.random.Random

/** Misst den Speicher für eine große Senderliste (wie bei großen Anbietern mit 100.000+ Filmen). */
class MemoryTest {
    private val words = ("der die das und mit von im am zum the of and a in on to love night day man woman house war " +
        "king queen dark light last first secret story world life death city road girl boy home time dead lost " +
        "black white red blue star moon sun fire ice water blood heart dream game power money family friend").split(" ")

    /** Wie aus dem Zwischenspeicher geladen: jede Zeile eigene Texte (neue String-Objekte). */
    private fun fresh(s: String) = String(s.toCharArray())

    private fun make(s: String) = SHARED.of(s)

    private fun generate(n: Int): List<Channel> {
        val rnd = Random(42)
        val cats = (1..400).map { "DE| " + words[rnd.nextInt(words.size)].replaceFirstChar { c -> c.uppercase() } + " " + it + (if (it % 3 == 0) " 4K" else "") }
        val out = ArrayList<Channel>(n)
        for (i in 0 until n) {
            val kind = when { i % 15 == 0 -> MediaKind.LIVE; i % 4 == 0 -> MediaKind.SERIES; else -> MediaKind.MOVIE }
            val len = 2 + rnd.nextInt(4)
            val title = (0 until len).joinToString(" ") { words[rnd.nextInt(words.size)].replaceFirstChar { c -> c.uppercase() } }
            val name = when (kind) {
                MediaKind.LIVE -> "DE: $title ${if (rnd.nextBoolean()) "HD" else "FHD"}"
                MediaKind.MOVIE -> "DE - $title (${1970 + rnd.nextInt(55)})" + (if (rnd.nextInt(5) == 0) " [4K]" else "")
                MediaKind.SERIES -> "DE - $title"
            }
            val cat = (i * 7919) % cats.size
            out += Channel(
                streamId = (100000 + i).toString(), name = fresh(name), kind = kind,
                categoryId = make(cat.toString()), categoryName = make(cats[cat]),
                epgId = if (kind == MediaKind.LIVE) fresh("${title.lowercase().replace(" ", "")}.de") else null,
                logo = fresh("http://img.provider.tv:8080/images/" + (1..32).map { "0123456789abcdef"[rnd.nextInt(16)] }.joinToString("") + ".jpg"),
                extension = if (kind == MediaKind.MOVIE) make(if (i % 3 == 0) "mp4" else "mkv") else null,
                source = SOURCE,
            )
        }
        return out
    }

    private fun used(): Long {
        repeat(5) { System.gc(); Thread.sleep(150) }
        val r = Runtime.getRuntime()
        return r.totalMemory() - r.freeMemory()
    }

    @Test
    fun bigCatalog() {
        val n = 100_000
        val base = used()
        val channels = generate(n)
        val afterLoad = used()
        val cat = build(channels)
        val index = SearchIndex(cat.items)
        val afterAll = used()
        val load = (afterLoad - base)
        val total = (afterAll - base)
        println("SPEICHER ($MODE): $n Einträge – geladen ${load / 1_000_000} MB (${load / n} B/Eintrag), " +
            "mit Katalog und Suche ${total / 1_000_000} MB (${total / n} B/Eintrag)")
        // Verweise bis hier am Leben halten
        check(index.search("love", limit = 1).isNotEmpty() && channels.size == n && cat.items.size == n)
        check(total / n < LIMIT) { "zu viel Speicher: ${total / n} B/Eintrag" }
    }
}

private const val MODE = "neu"
private const val SOURCE = "quelle-1"
/** Obergrenze je Eintrag (Katalog + Suche); bei großen Anbietern zählt jedes Byte. */
private const val LIMIT = 2_000L
/** Wie der Zwischenspeicher beim Laden: gleiche Kategorien/Endungen nur einmal. */
private val SHARED = Interner()
private fun build(channels: List<Channel>) = Catalog(channels)
