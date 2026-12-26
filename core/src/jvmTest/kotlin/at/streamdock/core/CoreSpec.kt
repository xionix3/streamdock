package at.streamdock.core

import java.io.File

/**
 * Läuft ohne Test-Framework (lokal per kotlinc) und wird in Gradle von [CoreSpecTest] aufgerufen.
 * Liest die gemeinsamen Testvektoren aus spec/.
 */
object CoreSpec {

    fun run(specDir: File): List<String> {
        val failures = ArrayList<String>()
        normalization(File(specDir, "normalization.tsv"), failures)
        resolver(File(specDir, "resolver-scenarios.tsv"), failures)
        search(failures)
        m3u(failures)
        tokenizer(failures)
        ordering(failures)
        smartList(failures)
        presets(failures)
        presetFile(File(specDir, "presets-dach.tsv"), failures)
        multiSource(failures)
        languages(failures)
        naturalOrder(failures)
        return failures
    }

    private fun naturalOrder(out: MutableList<String>) {
        val got = NaturalOrder.sort(listOf("ORF 10", "|AT| ORF 2", "Österreich TV", "orf 1", "ARD", "Zdf", "3sat", "Arte")) { it }
        val exp = listOf("3sat", "ARD", "Arte", "|AT| ORF 2", "orf 1", "ORF 10", "Österreich TV", "Zdf")
        if (got != exp) out += "Alphabetisch: erwartet $exp, bekommen $got"
    }

    private fun languages(out: MutableList<String>) {
        val cases = listOf(
            Triple("DE | Action", "John Wick", "de"),
            Triple("|EN| Drama", "Oppenheimer", "en"),
            Triple("Deutsche Filme 2024", "Irgendwas", "de"),
            Triple("TÜRK FILMLERI", "Ayla", "tr"),
            Triple("TR: Aksiyon", "Film", "tr"),
            Triple("4K UHD Movies", "DE - Der Schuh des Manitu", "de"),
            Triple("Action", "It Follows", "-"),
            Triple("NETFLIX SERIEN [DE]", "Dark", "de"),
            Triple("EX-YU FILMOVI", "Film", "exyu"),
            Triple("Movies EN", "Title", "en"),
            Triple("Make It Big", "Some Movie", "-"),
            Triple("FR - Films", "Amélie", "fr"),
        )
        for ((cat, title, exp) in cases) {
            val got = Languages.detect(cat, title) ?: "-"
            if (got != exp) out += "Sprache('$cat', '$title'): erwartet $exp, bekommen $got"
        }
        val par = Catalog.fromIndexed(listOf(Channel("1", "DE: ZDF HD")).map { Catalog.index(it) })
        if (par.byKey(MediaKind.LIVE, "de zdf").size != 1) out += "Catalog.fromIndexed findet Eintrag nicht"
    }

    /** Mehrere Anbieter gleichzeitig: gleiche Stream-IDs kollidieren nicht, Ausfall eines Anbieters fällt auf den anderen zurück. */
    private fun multiSource(out: MutableList<String>) {
        val a = Channel("100", "DE: SKY SPORT 1 HD", categoryName = "DE Sport", source = "A")
        val b = Channel("100", "|DE| Sky Sport 1 FHD", categoryName = "Sport DE", source = "B")
        val both = Catalog(listOf(a, b))
        val favB = Favorite.from(both.items[1], "f")
        val r = FavoriteResolver.resolve(favB, both)
        if (r.channel?.channel?.source != "B" || r.method != MatchMethod.SAME_ID) out += "Mehrere Quellen: Favorit von B landet bei ${r.channel?.channel?.source} ${r.method}"
        val onlyA = Catalog(listOf(a))
        val r2 = FavoriteResolver.resolve(favB, onlyA)
        if (r2.channel?.channel?.source != "A" || r2.method != MatchMethod.SAME_KEY) out += "Quelle B weg: erwartet Rückfall auf A, bekommen ${r2.channel?.channel?.source} ${r2.method}"
        val alts = FavoriteResolver.alternatives(favB, both).map { it.channel.uid }
        if (alts.toSet() != setOf("A|100", "B|100")) out += "Alternativen über Quellen: $alts"
    }

    /** spec/presets-dach.tsv (für Python/JS) muss exakt der Kotlin-Liste entsprechen. */
    private fun presetFile(f: File, out: MutableList<String>) {
        val fromFile = f.readLines().filter { it.isNotBlank() && !it.startsWith("#") }
        val fromCode = Presets.DACH.map { e -> (listOf(e.id, e.group, e.country) + e.aliases).joinToString("\t") }
        if (fromFile != fromCode) out += "spec/presets-dach.tsv ist veraltet – neu exportieren (Presets.kt geändert?)"
    }

    private fun presets(out: MutableList<String>) {
        val ids = Presets.DACH.map { it.id }
        val dup = ids.groupBy { it }.filter { it.value.size > 1 }.keys
        if (dup.isNotEmpty()) out += "Senderpaket: doppelte IDs $dup"

        val cat = Catalog(
            listOf(
                Channel("1", "AT: ORF 1 HD", categoryName = "AT| Österreich"),
                Channel("2", "AT: ORF 1 SD", categoryName = "AT| Österreich"),
                Channel("3", "ORF2 W FHD", categoryName = "ÖSTERREICH"),
                Channel("4", "|DE| SKY SPORT 1 HD", categoryName = "DE| Sky Sport"),
                Channel("5", "|DE| SKY SPORT 1 FHD", categoryName = "DE| Sky Sport"),
                Channel("6", "|DE| SKY SPORT 1 RAW FHD", categoryName = "DE| Sky Sport"),
                Channel("7", "UK: Sky Sports 1 HD", categoryName = "UK Sports"),
                Channel("8", "Sky Sport 1 HD", categoryName = "UK"),               // kein DACH-Hinweis -> ignorieren
                Channel("9", "DE: Sport1 HD", categoryName = "DE Sport"),
                Channel("10", "DE: DAZN 1 HD", categoryName = "DE Sport"),
                Channel("11", "DE: Das Erste HD", categoryName = "DE Vollprogramm"),
                Channel("12", "DE: ZDF HD", categoryName = "DE Vollprogramm"),
                Channel("13", "DE: ZDFneo HD", categoryName = "DE Vollprogramm"),
                Channel("14", "DE: Kabel1 HD", categoryName = "DE Vollprogramm"),
            )
        )
        val m = PresetMatcher.match(Presets.DACH, cat).associate { it.entry.name to it.channel.channel.streamId }
        val expected = mapOf(
            "ORF 1" to "1", "ORF 2" to "3", "Sky Sport 1" to "5", "Sport1" to "9", "DAZN 1" to "10",
            "Das Erste" to "11", "ZDF" to "12", "ZDFneo" to "13", "Kabel Eins" to "14",
        )
        if (m != expected) out += "Senderpaket-Zuordnung: erwartet $expected, bekommen $m"

        // apply: vorhandene bleiben, gelöschte kommen nicht zurück
        var n = 0
        val matches = PresetMatcher.match(Presets.DACH, cat)
        val first = PresetMatcher.apply(emptyList(), matches, emptySet()) { "id${n++}" }
        val again = PresetMatcher.apply(first, matches, emptySet()) { "id${n++}" }
        if (again.size != first.size) out += "Senderpaket: zweites Anwenden dupliziert (${first.size} -> ${again.size})"
        val without = first.filterNot { it.presetId == "dach:zdf" }
        val re = PresetMatcher.apply(without, matches, setOf("dach:zdf")) { "id${n++}" }
        if (re.any { it.presetId == "dach:zdf" }) out += "Senderpaket: gelöschter Sender kam zurück"
        val orf = first.firstOrNull { it.presetId == "dach:orf-1" }
        if (orf?.group != Presets.AT || orf.label != "ORF 1") out += "Senderpaket: ORF 1 falsch angelegt: $orf"

        // Paket-Favorit überlebt Umbenennung beim Anbieter
        val renamed = Catalog(listOf(Channel("99", "|AT| ORF 1 ᴴᴰ", categoryName = "AT| Österreich")))
        val r = FavoriteResolver.resolve(orf!!, renamed)
        if (r.channel?.channel?.streamId != "99") out += "Senderpaket-Favorit nach Umbenennung verloren: ${r.method}"
    }

    private fun normalization(f: File, out: MutableList<String>) {
        for (line in f.readLines()) {
            if (line.isBlank() || line.startsWith("#")) continue
            val (input, key, slot, quality) = line.split('\t')
            val n = NameNormalizer.normalize(input)
            val gotSlot = n.slotKey ?: "-"
            if (n.key != key || gotSlot != slot || n.quality.name != quality)
                out += "normalize('$input'): erwartet [$key | $slot | $quality], bekommen [${n.key} | $gotSlot | ${n.quality}]"
        }
    }

    private fun resolver(f: File, out: MutableList<String>) {
        var title = ""
        val old = ArrayList<Channel>(); val new = ArrayList<Channel>()
        var fav = ""
        fun ch(p: List<String>) = Channel(p[1], p[2], MediaKind.LIVE, p[3], p[3], p.getOrNull(4)?.ifBlank { null })
        for (line in f.readLines()) {
            if (line.isBlank() || line.startsWith("#")) continue
            val p = line.split('\t')
            when (p[0]) {
                "title" -> { title = p[1]; old.clear(); new.clear() }
                "old" -> old += ch(p)
                "new" -> new += ch(p)
                "fav" -> fav = p[1]
                "expect" -> {
                    val before = Catalog(old)
                    val source = before.byId(MediaKind.LIVE, fav)!!
                    val favorite = Favorite.from(source, "f1")
                    val r = FavoriteResolver.resolve(favorite, Catalog(new))
                    val gotId = r.channel?.channel?.streamId ?: "-"
                    if (gotId != p[1] || r.method.name != p[2])
                        out += "Szenario '$title': erwartet ${p[1]} ${p[2]}, bekommen $gotId ${r.method} (score ${"%.2f".format(r.score)})"
                }
            }
        }
    }

    private val searchCatalog = Catalog(
        listOf(
            Channel("1", "DE: SKY SPORT 1 HD", categoryName = "DE Sport"),
            Channel("2", "DE: SKY SPORT 10 HD", categoryName = "DE Sport"),
            Channel("3", "DE: SKY SPORT 2 FHD", categoryName = "DE Sport"),
            Channel("4", "AT: ORF 1 HD", categoryName = "AT"),
            Channel("5", "NFL  | 01 - TNF Bills @ Jets", categoryName = "NFL"),
            Channel("6", "NFL  | 4k - TNF Bills @ Jets", categoryName = "NFL"),
            Channel("7", "US: NFL NETWORK", categoryName = "US Sport"),
            Channel("8", "DE: Sky Sport Bundesliga 1 HD", categoryName = "DE Sport"),
            Channel("9", "The Sky Is Pink", MediaKind.MOVIE, categoryName = "Filme"),
            Channel("10", "DE: ProSieben", categoryName = "DE"),
        )
    )

    private fun search(out: MutableList<String>) {
        val idx = SearchIndex(searchCatalog.items)
        fun top(q: String, kinds: Set<MediaKind>? = null) = idx.search(q, kinds = kinds).map { it.item.channel.streamId }
        fun expectFirst(q: String, id: String) {
            val r = top(q); if (r.firstOrNull() != id) out += "Suche '$q': erwartet zuerst $id, bekommen $r"
        }
        fun expectContains(q: String, id: String) {
            val r = top(q); if (id !in r) out += "Suche '$q': erwartet $id in $r"
        }
        fun expectMissing(q: String, id: String) {
            val r = top(q); if (id in r) out += "Suche '$q': $id sollte NICHT in $r sein"
        }
        expectFirst("sky sport 1", "1")
        expectFirst("sky spo 1", "1")
        expectFirst("Sky-Sport 1", "1")
        expectFirst("skysport 1", "1")
        expectFirst("sky sprot 1", "1")
        expectFirst("orf1", "4")
        expectFirst("orf eins", "4")
        expectContains("sky sport 1", "2")      // "10" während des Tippens ok, aber dahinter
        expectMissing("sky sport 2 hd", "1")
        expectFirst("nfl 01", "5")
        expectContains("4k", "6")
        expectContains("nfl", "7")
        expectFirst("prosieben", "10")
        val movies = top("sky", setOf(MediaKind.MOVIE))
        if (movies != listOf("9")) out += "Suche 'sky' nur Filme: erwartet [9], bekommen $movies"
        // nur die besten k behalten: gleiche Reihenfolge wie die ganze Liste
        for (q in listOf("sky", "s", "de", "sport 1")) {
            val all = idx.search(q, limit = 1000).map { it.item.channel.streamId to it.score }
            for (k in 1..4) {
                val part = idx.search(q, limit = k).map { it.item.channel.streamId to it.score }
                if (part != all.take(k)) out += "Suche '$q' limit $k: $part statt ${all.take(k)}"
            }
        }
        val excl = idx.search("sky", limit = 2, exclude = { it.channel.streamId == "1" }).map { it.item.channel.streamId }
        if ("1" in excl || excl.size != 2) out += "Suche mit Ausschluss: $excl"
        if (idx.search("sky", cancelled = { true }).isNotEmpty()) out += "Abgebrochene Suche liefert trotzdem Treffer"
    }

    private fun m3u(out: MutableList<String>) {
        val text = """
            #EXTM3U
            #EXTINF:-1 tvg-id="sky1.de" tvg-name="DE: SKY SPORT 1 HD" tvg-logo="http://x/l.png" group-title="DE | Sport, Live",DE: SKY SPORT 1 HD
            http://host:8080/live/user/pass/12345.ts
            #EXTINF:-1 group-title="Filme",Ein Film, mit Komma (2024)
            http://host:8080/movie/user/pass/999.mkv
        """.trimIndent()
        val list = M3uParser.parse(text)
        val a = list.getOrNull(0); val b = list.getOrNull(1)
        if (list.size != 2) { out += "M3U: erwartet 2 Einträge, bekommen ${list.size}"; return }
        if (a!!.streamId != "12345" || a.epgId != "sky1.de" || a.categoryName != "DE | Sport, Live" || a.name != "DE: SKY SPORT 1 HD")
            out += "M3U Eintrag 1 falsch: $a"
        if (b!!.kind != MediaKind.MOVIE || b.streamId != "999" || b.name != "Ein Film, mit Komma (2024)")
            out += "M3U Eintrag 2 falsch: $b"
    }

    private fun smartList(out: MutableList<String>) {
        val cat = Catalog((1..12).map { Channel("${100 + it}", "NFL  | ${"%02d".format(it)} - Event $it", categoryName = "NFL") } +
            Channel("200", "US: NFL NETWORK", categoryName = "US Sport"))
        val list = SmartList("s1", "NFL Events", "nfl", categoryKeys = setOf("nfl"))
        val ids = SmartLists.resolve(list, SearchIndex(cat.items)).map { it.channel.streamId }
        val expected = (1..12).map { "${100 + it}" }
        if (ids != expected) out += "SmartList NFL: erwartet $expected, bekommen $ids"
    }

    /** Zeichenschleifen in [NameNormalizer.rawTokens] = frühere Regex-Zerlegung; [Rx] = [Regex]. */
    private fun tokenizer(out: MutableList<String>) {
        val nonAlnum = Regex("[^a-z0-9+]+")
        val letterDigit = Regex("(?<=[a-z])(?=[0-9])|(?<=[0-9])(?=[a-z])")
        // wie QUALITY/NOISE/NUMBER_WORDS in NameNormalizer
        val keep = setOf("sd", "480p", "576p", "lq", "hd", "720p", "hq", "fhd", "1080p", "1080i", "uhd", "4k", "2160p", "8k",
            "hevc", "h265", "h264", "x265", "x264", "avc", "raw", "backup", "bkp", "bk", "alt", "test", "new", "neu",
            "50fps", "60fps", "25fps", "fps", "vip", "premium", "prem", "multi", "multiaudio", "multisub", "sub", "subs",
            "ac3", "eac3", "dd", "dolby", "atmos", "geo", "geoblocked", "only")
        val words = mapOf("eins" to "1", "zwei" to "2", "drei" to "3", "vier" to "4", "one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5")
        fun old(s: String): List<String> {
            val folded = NameNormalizer.fold(s).replace("+", " plus ")
            val r = ArrayList<String>()
            for (part in nonAlnum.split(folded)) {
                if (part.isEmpty()) continue
                if (part in keep) { r += part; continue }
                val w = words[part]
                if (w != null) { r += w; continue }
                for (p in letterDigit.split(part)) if (p.isNotEmpty()) r += if (p.all { it.isDigit() }) (p.trimStart('0').ifEmpty { "0" }) else p
            }
            return r
        }
        val rnd = kotlin.random.Random(7)
        val alphabet = "abcXYZ019 |:-+_./()[]#@&ßéᴴᴰ¹²³ ▎★ДЖعربي".toCharArray()
        val samples = ArrayList(listOf(
            "DE: SKY SPORT 1 HD", "|DE| Sky Sport 1 ᴴᴰ", "DE ▎SKY SPORT¹ FHD", "NFL | 01 - TNF Bills @ Jets", "PDC: Board 3 - Darts 18:30",
            "ProSieben+1", "sport1+", "a1b2c3", "007", "Sat.1 Gold", "RTL+ Crime", "", "   ", "+++", "4K UHD 2160p", "x265 HEVC 50fps", "Kabel Eins", "BBC One HD", "eins2", "2eins",
        ))
        repeat(20000) { samples += String(CharArray(rnd.nextInt(0, 40)) { alphabet[rnd.nextInt(alphabet.size)] }) }
        for (s in samples) {
            val a = NameNormalizer.rawTokens(s)
            val b = old(s)
            if (a != b) { out += "Zerlegung \"$s\": neu $a, alt $b"; break }
        }
        val nums = listOf("0", "-1", "+2", "1.5", ".5", "5.", "-.5", "1e5", "1E-5", "2.5e+3", "1e", "e5", ".", "-", "+", "", " 1", "1 ",
            "NaN", "-Infinity", "0x1p3", "1.5f", "2d", "N/A", "6.5", "007", "1.2.3", "1e5x", "١٢", "12345678901234567890", "--1")
        for (x in nums + samples.take(3000)) {
            val a = x.toDoubleFast(); val b = x.toDoubleOrNull()
            if (a != b && !(a != null && b != null && a.isNaN() && b.isNaN())) { out += "toDoubleFast(\"$x\") = $a, erwartet $b"; break }
        }
        val pats = listOf("^(.*):\\s*([^:|]*?[a-z][^:|]*?)\\s+([0-9]{1,3})\\s*$", "no event|\\bvs?\\b|@|\\||[0-9]{1,2}[:.][0-9]{2}",
            "([A-Za-z0-9_-]+)=\"([^\"]*)\"", "^[a-z]{2}$", "(?i)(xxx|adult|porn|erotik|\\b18\\+)")
        for (pat in pats) {
            val r = Regex(pat); val x = Rx(pat)
            for (s in samples.take(3000) + listOf("de: sky sport 12", "bills vs jets 18:30", "tvg-id=\"a\" group-title=\"B C\"", "de", "XXX 18+")) {
                val ok = r.matchEntire(s)?.groupValues == x.matchEntire(s) && r.find(s)?.groupValues == x.find(s) &&
                    r.containsMatchIn(s) == x.containsMatchIn(s) && r.matches(s) == x.matches(s) &&
                    r.findAll(s).map { it.groupValues }.toList() == ArrayList<List<String>>().also { l -> x.forEachMatch(s) { l += it } }
                if (!ok) { out += "Rx \"$pat\" weicht ab bei \"$s\""; break }
            }
        }
    }

    /** Sortierungen müssen eine echte Ordnung sein (sonst TimSort: „Comparison method violates its general contract!“). */
    private fun ordering(out: MutableList<String>) {
        val rnd = kotlin.random.Random(11)
        val chars = "0123456789ab :xz\u0661\u0662\u0663\uFF11".toCharArray()   // auch arabische und breite Ziffern
        val keys = List(400) { String(CharArray(rnd.nextInt(0, 7)) { chars[rnd.nextInt(chars.size)] }) }
        fun sgn(x: Int) = x.coerceIn(-1, 1)
        val c = NaturalOrder::compareKeys
        loop@ for (a in keys) for (b in keys) {
            if (sgn(c(a, b)) != -sgn(c(b, a))) { out += "NaturalOrder nicht antisymmetrisch: \"$a\" / \"$b\""; break@loop }
        }
        repeat(200_000) {
            val a = keys[rnd.nextInt(keys.size)]; val b = keys[rnd.nextInt(keys.size)]; val d = keys[rnd.nextInt(keys.size)]
            if (c(a, b) < 0 && c(b, d) < 0 && c(a, d) >= 0) { out += "NaturalOrder nicht transitiv: \"$a\" < \"$b\" < \"$d\""; return@repeat }
        }
        // Wort-Ordnung der selbstaktualisierenden Listen
        val words = listOf("4k", "5", "3", "10", "z", "a", "m", "2160p", "007", "7", "h265", "x")
        val items = List(300) { i ->
            val name = List(rnd.nextInt(1, 4)) { words[rnd.nextInt(words.size)] }.joinToString(" ")
            Catalog.Indexer().index(Channel(streamId = "$i", name = name, kind = MediaKind.LIVE))
        }
        val o = SmartLists.NaturalOrder
        repeat(100_000) {
            val a = items[rnd.nextInt(items.size)]; val b = items[rnd.nextInt(items.size)]; val d = items[rnd.nextInt(items.size)]
            if (o.compare(a, b) < 0 && o.compare(b, d) < 0 && o.compare(a, d) >= 0) {
                out += "SmartLists.NaturalOrder nicht transitiv: ${a.norm.tokens} < ${b.norm.tokens} < ${d.norm.tokens}"; return@repeat
            }
        }
        runCatching { (keys + keys.reversed() + keys.shuffled(rnd)).sortedWith(Comparator(c)) }.onFailure { out += "Sortieren: ${it.message}" }
        // Filmliste wie bei großen Anbietern: arabische Ziffern, ASCII-Zahlen, lateinische und arabische Wörter gemischt
        // (mit der alten Ordnung bricht das Sortieren hier sicher ab)
        val ar = "\u0660\u0661\u0662\u0663\u0664\u0665\u0666\u0667\u0668\u0669"
        val vocab = listOf("love", "man", "night", "\u0628\u064A\u062A", "\u062D\u0628")
        val mix = List(20000) {
            when (rnd.nextInt(3)) {
                0 -> "AR - " + ar[rnd.nextInt(10)] + " " + vocab[rnd.nextInt(vocab.size)]
                1 -> "AR - " + (10 + rnd.nextInt(990)) + " " + vocab[rnd.nextInt(vocab.size)]
                else -> "AR - " + vocab[rnd.nextInt(vocab.size)] + " " + rnd.nextInt(99)
            }
        }
        runCatching { NaturalOrder.sort(mix) { it } }.onFailure { out += "Filmliste sortieren: ${it.message}" }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val dir = File(args.firstOrNull() ?: "spec")
        val f = run(dir)
        if (f.isEmpty()) println("OK – alle Tests bestanden") else { f.forEach { println("FEHLER: $it") }; kotlin.system.exitProcess(1) }
    }
}
