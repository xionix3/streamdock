package at.streamdock.app.data

import at.streamdock.app.sys.currentTimeMillis
import at.streamdock.core.Channel
import at.streamdock.core.MediaKind

/**
 * Demo ohne eigenen Anbieter: erfundene Sender mit frei verfügbaren Teststreams (Open-Movie-Projekte der Blender
 * Foundation unter CC BY, Testsignale von Apple und Akamai) und einem erzeugten Programm.
 * Erreichbarkeit prüft der Workflow „Store-Bilder“ (Schritt „Teststreams der Demo erreichbar?“).
 * Für Store-Prüfer, Store-Bilder und zum Ausprobieren. Wird nie mit einem Sync-Server abgeglichen.
 */
object Demo {
    const val URL = "demo:streamdock"
    const val ID = "demo"
    /** Favoriten-Gruppen der Demo – werden bei der Anmeldung an einem Konto wieder entfernt. */
    const val GROUP_PREFIX = "Demo · "

    fun isDemo(p: PlaylistConfig?): Boolean = p != null && p.type == PlaylistConfig.Type.M3U && p.m3uUrl == URL

    fun config(): PlaylistConfig = PlaylistConfig(ID, "Demo", PlaylistConfig.Type.M3U, m3uUrl = URL)

    // Blender Foundation, CC BY 3.0 (Big Buck Bunny, Tears of Steel)
    private const val BUNNY = "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8"
    // als HLS: spielt auf allen Geräten (AVPlayer am iPhone kann weder AVI noch große .mov ohne Index am Anfang)
    private const val TEARS = "https://test-streams.mux.dev/tos_ismc/main.m3u8"
    // Testsignale (HLS)
    private const val BIPBOP = "https://devstreaming-cdn.apple.com/videos/streaming/examples/bipbop_16x9/bipbop_16x9_variant.m3u8"
    private const val BIPBOP_ADV = "https://devstreaming-cdn.apple.com/videos/streaming/examples/img_bipbop_adv_example_ts/master.m3u8"
    // Apples HLS-Beispiel (fMP4) – der frühere Akamai-Teststream antwortet nicht überall (404)
    private const val LIVE = "https://devstreaming-cdn.apple.com/videos/streaming/examples/img_bipbop_adv_example_fmp4/master.m3u8"

    /** Sender mit einem Teststream, der Anfang und Ende hat: Dort gibt es auch vergangene Sendungen. */
    private val FILMS = setOf(BUNNY, TEARS)

    private data class Def(val id: String, val name: String, val category: String, val url: String, val theme: Theme)

    private enum class Theme(val shows: List<Pair<String, String>>, val minutes: Int) {
        NEWS(listOf(
            "Nachrichten" to "Aktuelles aus dem In- und Ausland.",
            "Wetter" to "Die Aussichten für die nächsten Tage.",
            "Wirtschaft kompakt" to "Märkte, Unternehmen und Verbraucherthemen.",
            "Das Gespräch" to "Ein Gast, eine halbe Stunde, viele Fragen.",
        ), 30),
        SPORT(listOf(
            "Sport am Abend" to "Ergebnisse, Tore und Stimmen des Tages.",
            "Fußball – Ligaspiel" to "Live-Übertragung mit Vor- und Nachbericht.",
            "Ski alpin – Weltcup" to "Riesentorlauf, zweiter Durchgang.",
            "Tennis – Turnier" to "Viertelfinale.",
        ), 60),
        MOVIES(listOf(
            "Big Buck Bunny" to "Ein großer Hase nimmt es mit drei Störenfrieden auf. Blender Foundation, CC BY 3.0.",
            "Tears of Steel" to "Science-Fiction in Amsterdam. Blender Foundation, CC BY 3.0.",
        ), 90),
        DOCS(listOf(
            "Natur pur" to "Tiere und Landschaften der Alpen.",
            "Wissen heute" to "Wie funktioniert eigentlich …?",
            "Reisen" to "Unterwegs zwischen Donau und Adria.",
            "Technik im Alltag" to "Was hinter den Dingen steckt.",
        ), 45),
        KIDS(listOf(
            "Zeichentrick" to "Kurze Geschichten für die Kleinen.",
            "Basteln mit Anna" to "Heute: Laternen.",
            "Tiergeschichten" to "Vom Bauernhof.",
        ), 30),
        MUSIC(listOf(
            "Hits am Morgen" to "Die Musik des Tages.",
            "Konzert" to "Live aus der Halle.",
            "Charts" to "Die Top 20 der Woche.",
        ), 60),
    }

    private val defs = listOf(
        Def("d1", "Demo Eins HD", "Allgemein", LIVE, Theme.NEWS),
        Def("d2", "Demo Zwei HD", "Allgemein", BIPBOP, Theme.DOCS),
        Def("d3", "Nachrichten 24", "Allgemein", LIVE, Theme.NEWS),
        Def("d4", "Doku Welt", "Allgemein", BIPBOP_ADV, Theme.DOCS),
        Def("d5", "Kinder TV", "Allgemein", BUNNY, Theme.KIDS),
        Def("d6", "Musik Live", "Allgemein", BIPBOP, Theme.MUSIC),
        Def("s1", "Sport Eins HD", "Sport", LIVE, Theme.SPORT),
        Def("s2", "Sport Zwei HD", "Sport", BIPBOP, Theme.SPORT),
        Def("s3", "Sport Extra", "Sport", LIVE, Theme.SPORT),
        Def("s4", "Event 01", "Sport-Events", LIVE, Theme.SPORT),
        Def("s5", "Event 02", "Sport-Events", BIPBOP, Theme.SPORT),
        Def("k1", "Kino Klassik", "Film", TEARS, Theme.MOVIES),
        Def("k2", "Kino Neu HD", "Film", BUNNY, Theme.MOVIES),
        Def("k3", "Familienkino", "Film", TEARS, Theme.MOVIES),
    )

    private val movies = listOf(
        Triple("m1", "Big Buck Bunny", BUNNY),
        Triple("m3", "Tears of Steel", TEARS),
    )

    /** Senderliste der Demo (Live-Sender und einige Filme). */
    fun channels(): List<Channel> =
        defs.mapIndexed { i, d ->
            Channel(streamId = d.id, name = d.name, kind = MediaKind.LIVE, categoryId = d.category, categoryName = d.category,
                epgId = "demo." + d.id, number = i + 1, url = d.url, archive = if (d.url in FILMS) 2 else 0)
        } + movies.map { (id, name, url) ->
            Channel(streamId = id, name = name, kind = MediaKind.MOVIE, categoryId = "Open Movies", categoryName = "Open Movies (CC BY)",
                url = url, extension = url.substringAfterLast('.').takeIf { it.length <= 4 } ?: "m3u8")
        }

    /** Sender, die beim ersten Start der Demo als Favoriten-Gruppen angelegt werden. */
    val starterGroups: List<Pair<String, List<String>>> = listOf(
        GROUP_PREFIX + "Meine Sender" to listOf("d1", "d2", "d3", "d4", "k1", "d5"),
        GROUP_PREFIX + "Sport" to listOf("s1", "s2", "s3", "s4", "s5"),
    )

    /** Programm aller Demo-Sender (2 h zurück bis 36 h voraus) als Ersatz für das Programm vom Sync-Server. */
    fun guide(nowSeconds: Long = currentTimeMillis() / 1000): Guide {
        val from = nowSeconds - 2 * 3600
        val byUid = defs.associate { d ->
            "$ID|${d.id}" to epg(d.id, (38 * 60) / d.theme.minutes + 2, from)
        }
        return Guide(nowSeconds, byUid)
    }

    /** Vergangene Sendungen eines Senders, neueste zuerst. */
    fun past(streamId: String, days: Int, nowSeconds: Long = currentTimeMillis() / 1000): List<PastShow> {
        val from = nowSeconds - days * 86_400L
        val len = (defs.firstOrNull { it.id == streamId } ?: return emptyList()).theme.minutes * 60L
        return Archive.usable(epg(streamId, (days * 86_400L / len).toInt() + 1, from).map { PastShow(it.title, it.start, it.end, it.desc) }, days, nowSeconds)
    }

    /** Erzeugtes Programm: [count] Sendungen ab der laufenden, für jeden Tag gleich und ohne Netz. */
    fun epg(streamId: String, count: Int, nowSeconds: Long = currentTimeMillis() / 1000): List<XtreamClient.EpgEntry> {
        val d = defs.firstOrNull { it.id == streamId } ?: return emptyList()
        val len = d.theme.minutes * 60L
        val offset = (d.id.hashCode().toLong() and 0x7fff) % 4 * 900L      // Sender beginnen nicht alle zur vollen Stunde
        var start = ((nowSeconds - offset) / len) * len + offset
        val out = ArrayList<XtreamClient.EpgEntry>(count)
        repeat(count) {
            val slot = ((start / len) + d.id.hashCode()).let { if (it < 0) -it else it }
            val (title, desc) = d.theme.shows[(slot % d.theme.shows.size).toInt()]
            out += XtreamClient.EpgEntry(title, start, start + len, desc)
            start += len
        }
        return out
    }
}
