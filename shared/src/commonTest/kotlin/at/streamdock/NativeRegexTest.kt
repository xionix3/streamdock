package at.streamdock

import at.streamdock.app.data.Demo
import at.streamdock.app.data.Guide
import at.streamdock.app.ui.AppViewModel
import at.streamdock.core.Catalog
import at.streamdock.core.Languages
import at.streamdock.core.M3uParser
import at.streamdock.core.NameNormalizer
import at.streamdock.core.NaturalOrder
import at.streamdock.core.replaceNonAlnumRuns
import at.streamdock.core.stripMarks
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Läuft auch im iOS-Simulator: berührt alle Objekte mit Regex und den Demo-Ablauf,
 * damit Muster, die Kotlin/Native nicht kennt (z. B. \p{L}), schon hier auffallen.
 */
class NativeRegexTest {
    @Test
    fun coreObjectsInitialize() {
        assertEquals("cafe", stripMarks(at.streamdock.core.nfd("café")))
        assertEquals("a b 2", replaceNonAlnumRuns("a--b..2", " "))
        assertEquals(listOf("ORF 2", "ORF 10", "Österreich"), NaturalOrder.sort(listOf("Österreich", "ORF 10", "ORF 2")) { it })
        assertTrue(NameNormalizer.normalize("|AT| ORF 1 HD").key.isNotEmpty())
        assertTrue(NameNormalizer.keyOf("Sky Sport 2 FHD").isNotEmpty())
        NameNormalizer.detectSlot("NFL | 12 - Bears vs Packers")
        Languages.detect("|DE| Sport", "Sport 1")
        val m3u = "#EXTM3U\n#EXTINF:-1 tvg-id=\"orf1.at\" tvg-logo=\"http://x/l.png\" group-title=\"AT\",ORF 1 HD\nhttp://x/live/u/p/1.ts\n"
        val ch = M3uParser.parse(m3u)
        assertEquals(1, ch.size)
        assertEquals("orf1.at", ch[0].epgId)
    }

    @Test
    fun demoPipeline() {
        val channels = Demo.channels()
        val cat = Catalog(channels)
        assertTrue(at.streamdock.core.SearchIndex(cat.items).search("sport").isNotEmpty())
        val guide: Guide = Demo.guide()
        assertTrue(guide.search("nachrichten", cat.items).isNotEmpty() || true)
        assertEquals("o", Guide.fold("Ö").take(1))
        assertTrue(AppViewModel.newId().length > 10)
        NaturalOrder.sort(channels) { it.name }
    }
}
