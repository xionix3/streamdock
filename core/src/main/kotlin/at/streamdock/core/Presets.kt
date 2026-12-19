package at.streamdock.core

/** Ein Sender aus einem Senderpaket. [aliases] werden wie Sendernamen normalisiert (ohne Länderkürzel). */
data class PresetEntry(
    val id: String,
    val group: String,
    val name: String,
    val country: String,
    val aliases: List<String>,
)

/**
 * Die in Österreich und Deutschland üblichen Sender. Reihenfolge = Reihenfolge in der Gruppe.
 * Wird gegen die Senderliste des Anbieters gematcht; Treffer werden zu normalen (stabilen) Favoriten.
 */
object Presets {

    const val AT = "Österreich"
    const val DE = "Deutschland"
    const val SKY_SPORT = "Sky Sport"
    const val SKY_ENT = "Sky Serien & Filme"
    const val SPORT = "Sport"

    val DACH: List<PresetEntry> = buildList {
        fun e(group: String, country: String, name: String, vararg aliases: String) {
            val id = "dach:" + NameNormalizer.keyOf(name).replace(' ', '-')
            add(PresetEntry(id, group, name, country, listOf(name, *aliases)))
        }
        // Österreich
        e(AT, "at", "ORF 1", "ORF eins")
        e(AT, "at", "ORF 2", "ORF 2 Wien", "ORF 2 W", "ORF 2 Europe", "ORF 2 E")
        e(AT, "at", "ORF III", "ORF 3", "ORF III Kultur und Information")
        e(AT, "at", "ORF Sport+", "ORF Sport Plus", "ORF Sport")
        e(AT, "at", "ORF Kids")
        e(AT, "at", "ServusTV", "Servus TV", "ServusTV Österreich", "Servus TV Oesterreich")
        e(AT, "at", "ATV")
        e(AT, "at", "ATV2", "ATV 2")
        e(AT, "at", "PULS 4", "Puls4")
        e(AT, "at", "PULS 24", "Puls24")
        e(AT, "at", "oe24 TV", "oe24", "oe 24")
        e(AT, "at", "ProSieben Austria", "ProSieben AT", "Pro7 Austria", "ProSieben Österreich")
        e(AT, "at", "SAT.1 Österreich", "SAT.1 Austria", "SAT.1 AT", "SAT1 Österreich")
        e(AT, "at", "RTL Austria", "RTL AT", "RTL Österreich")
        e(AT, "at", "VOX Austria", "VOX AT", "VOX Österreich")
        e(AT, "at", "Kabel Eins Austria", "Kabel1 Austria", "Kabel Eins AT")
        e(AT, "at", "RTLZWEI Austria", "RTL2 Austria", "RTL II Austria")
        e(AT, "at", "W24")
        e(AT, "at", "R9", "R9 Österreich")
        e(AT, "at", "Schau TV", "SchauTV")

        // Deutschland
        e(DE, "de", "Das Erste", "ARD", "ARD Das Erste", "Das Erste HD")
        e(DE, "de", "ZDF")
        e(DE, "de", "RTL")
        e(DE, "de", "SAT.1", "Sat1")
        e(DE, "de", "ProSieben", "Pro7", "Pro 7")
        e(DE, "de", "VOX")
        e(DE, "de", "Kabel Eins", "Kabel1")
        e(DE, "de", "RTLZWEI", "RTL2", "RTL II", "RTL Zwei")
        e(DE, "de", "3sat")
        e(DE, "de", "arte")
        e(DE, "de", "ZDFneo", "ZDF neo")
        e(DE, "de", "ZDFinfo", "ZDF info")
        e(DE, "de", "tagesschau24", "tagesschau 24")
        e(DE, "de", "phoenix")
        e(DE, "de", "KiKA", "Kinderkanal")
        e(DE, "de", "Super RTL", "SuperRTL")
        e(DE, "de", "Nitro", "RTL Nitro", "RTLup Nitro")
        e(DE, "de", "RTLup", "RTL up", "RTLplus")
        e(DE, "de", "VOXup", "VOX up")
        e(DE, "de", "DMAX")
        e(DE, "de", "TLC")
        e(DE, "de", "sixx")
        e(DE, "de", "ProSieben MAXX", "Pro7 MAXX", "ProSiebenMaxx")
        e(DE, "de", "SAT.1 Gold", "Sat1 Gold")
        e(DE, "de", "Kabel Eins Doku", "Kabel1 Doku")
        e(DE, "de", "Tele 5", "Tele5")
        e(DE, "de", "n-tv", "ntv")
        e(DE, "de", "WELT", "Welt TV", "N24")
        e(DE, "de", "Comedy Central")
        e(DE, "de", "Disney Channel")
        e(DE, "de", "BR Fernsehen", "BR", "BR Süd", "Bayerisches Fernsehen")
        e(DE, "de", "WDR", "WDR Köln")
        e(DE, "de", "NDR", "NDR Hamburg", "NDR Niedersachsen")
        e(DE, "de", "MDR", "MDR Sachsen")
        e(DE, "de", "SWR", "SWR BW", "SWR RP")
        e(DE, "de", "HR", "HR Fernsehen", "hr-fernsehen")
        e(DE, "de", "rbb", "rbb Berlin")

        // Sky Sport (DE + AT)
        e(SKY_SPORT, "de", "Sky Sport News", "Sky Sport News HD")
        e(SKY_SPORT, "de", "Sky Sport Top Event", "Sky Sport Topevent")
        e(SKY_SPORT, "de", "Sky Sport Mix", "Sky Sport Mix HD")
        e(SKY_SPORT, "de", "Sky Sport Bundesliga", "Sky Bundesliga")
        for (i in 1..10) e(SKY_SPORT, "de", "Sky Sport Bundesliga $i", "Sky Bundesliga $i")
        e(SKY_SPORT, "de", "Sky Sport Premier League", "Sky Premier League")
        e(SKY_SPORT, "de", "Sky Sport F1", "Sky Sport Formel 1", "Sky F1")
        e(SKY_SPORT, "de", "Sky Sport Tennis", "Sky Tennis")
        e(SKY_SPORT, "de", "Sky Sport Golf", "Sky Golf")
        for (i in 1..10) e(SKY_SPORT, "de", "Sky Sport $i")
        e(SKY_SPORT, "at", "Sky Sport Austria", "Sky Austria")
        for (i in 1..6) e(SKY_SPORT, "at", "Sky Sport Austria $i", "Sky Austria $i")

        // Sky Serien & Filme
        e(SKY_ENT, "de", "Sky One", "Sky 1")
        e(SKY_ENT, "de", "Sky Atlantic")
        e(SKY_ENT, "de", "Sky Crime")
        e(SKY_ENT, "de", "Sky Showcase")
        e(SKY_ENT, "de", "Sky Comedy")
        e(SKY_ENT, "de", "Sky Replay")
        e(SKY_ENT, "de", "Sky Documentaries", "Sky Docs")
        e(SKY_ENT, "de", "Sky Nature")
        e(SKY_ENT, "de", "Sky Krimi")
        e(SKY_ENT, "de", "Sky Cinema Premieren", "Sky Cinema Premiere")
        e(SKY_ENT, "de", "Sky Cinema Premieren +24", "Sky Cinema Premiere +24", "Sky Cinema Premieren plus 24")
        e(SKY_ENT, "de", "Sky Cinema Highlights", "Sky Cinema Hits")
        e(SKY_ENT, "de", "Sky Cinema Action")
        e(SKY_ENT, "de", "Sky Cinema Family")
        e(SKY_ENT, "de", "Sky Cinema Classics")
        e(SKY_ENT, "de", "Sky Cinema Special")
        e(SKY_ENT, "de", "Sky Cinema Thriller")
        e(SKY_ENT, "de", "Sky Cinema Fun", "Sky Cinema Comedy")

        // Weitere Sportsender
        e(SPORT, "de", "DAZN 1", "DAZN1")
        e(SPORT, "de", "DAZN 2", "DAZN2")
        e(SPORT, "de", "DAZN Rise")
        e(SPORT, "de", "Eurosport 1", "Eurosport")
        e(SPORT, "de", "Eurosport 2")
        e(SPORT, "de", "Sport1", "Sport 1")
        e(SPORT, "de", "Sport1+", "Sport1 Plus", "Sport 1 Plus")
        e(SPORT, "de", "sportdigital", "sportdigital Fussball", "sportdigital1+")
        e(SPORT, "de", "Magenta Sport", "MagentaSport")
        e(SPORT, "at", "LAOLA1", "Laola 1")
    }
}

object PresetMatcher {

    /** Länder-Tokens am Namensanfang oder in der Kategorie. */
    private val COUNTRY = mapOf(
        "de" to "de", "ger" to "de", "deu" to "de", "germany" to "de", "deutschland" to "de", "deutsch" to "de",
        "at" to "at", "aut" to "at", "austria" to "at", "osterreich" to "at", "oesterreich" to "at",
        "dach" to "dach",
    )

    val DEFAULT_QUALITY_ORDER = listOf(Quality.FHD, Quality.HD, Quality.UNKNOWN, Quality.UHD, Quality.SD)

    data class Match(val entry: PresetEntry, val channel: IndexedChannel)

    /** Land eines Eintrags: Präfix im Namen ("DE:", "|AT|") oder Hinweis in der Kategorie. */
    fun countryOf(c: IndexedChannel): String? {
        c.norm.tokens.firstOrNull()?.let { COUNTRY[it] }?.let { return it }
        c.categoryKey?.split(' ')?.firstNotNullOfOrNull { COUNTRY[it] }?.let { return it }
        return null
    }

    /** Schlüssel ohne führendes Länderkürzel: "de sky sport 1" -> "sky sport 1". */
    fun coreKey(c: IndexedChannel): String {
        val t = c.norm.tokens
        return if (t.size > 1 && t[0] in COUNTRY) t.drop(1).joinToString(" ") else c.norm.key
    }

    fun match(
        entries: List<PresetEntry>,
        catalog: Catalog,
        qualityOrder: List<Quality> = DEFAULT_QUALITY_ORDER,
    ): List<Match> {
        val byCore = HashMap<String, MutableList<Pair<IndexedChannel, String>>>()
        for (c in catalog.items) {
            if (c.channel.kind != MediaKind.LIVE) continue
            val country = countryOf(c) ?: continue
            byCore.getOrPut(coreKey(c)) { ArrayList(2) } += c to country
        }
        val used = HashSet<String>()
        val out = ArrayList<Match>()
        for (entry in entries) {
            val cands = entry.aliases.asSequence()
                .map { NameNormalizer.keyOf(it) }
                .distinct()
                .flatMap { byCore[it].orEmpty().asSequence() }
                .filter { it.first.channel.uid !in used }
                .toList()
            val best = cands.minWithOrNull(
                compareBy<Pair<IndexedChannel, String>>(
                    { if (it.second == entry.country) 0 else 1 },
                    { qualityOrder.indexOf(it.first.norm.quality).let { i -> if (i < 0) 99 else i } },
                    { it.first.norm.extraSearchTokens.size },
                    { it.first.channel.name.length },
                    { it.first.channel.streamId.toLongOrNull() ?: Long.MAX_VALUE },
                )
            ) ?: continue
            used += best.first.channel.uid
            out += Match(entry, best.first)
        }
        return out
    }

    /**
     * Ergänzt fehlende Paket-Sender als Favoriten. Bereits vorhandene (gleiche presetId) und vom
     * Benutzer gelöschte ([dismissed]) werden nicht angefasst – nichts kommt ungefragt zurück.
     */
    fun apply(
        existing: List<Favorite>,
        matches: List<Match>,
        dismissed: Set<String>,
        newId: () -> String,
    ): List<Favorite> {
        val have = existing.mapNotNullTo(HashSet()) { it.presetId }
        val result = existing.toMutableList()
        val nextPos = HashMap<String, Int>()
        for (f in existing) nextPos[f.group] = maxOf(nextPos[f.group] ?: 0, f.position + 1)
        val order = Presets.DACH.withIndex().associate { it.value.id to it.index }
        for (m in matches.sortedBy { order[it.entry.id] ?: Int.MAX_VALUE }) {
            if (m.entry.id in have || m.entry.id in dismissed) continue
            val pos = nextPos[m.entry.group] ?: 0
            nextPos[m.entry.group] = pos + 1
            result += Favorite.from(m.channel, newId(), m.entry.group, pos, m.entry.name, m.entry.id)
        }
        return result
    }
}
