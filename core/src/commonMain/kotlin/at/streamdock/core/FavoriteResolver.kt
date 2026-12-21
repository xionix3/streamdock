package at.streamdock.core

import kotlin.math.abs

/**
 * Ordnet gespeicherte Favoriten nach jeder Aktualisierung der Senderliste neu zu.
 * Reihenfolge = von "sicher" nach "unsicher". Ein Favorit wird NIE gelöscht:
 * findet sich nichts, bleibt er als "derzeit nicht verfügbar" stehen.
 */
object FavoriteResolver {

    const val EPG_MIN = 0.60
    const val RENAME_MIN = 0.80
    const val FUZZY_MIN_CATEGORY = 0.90
    const val FUZZY_MIN_GLOBAL = 0.93

    fun resolveAll(favorites: List<Favorite>, catalog: Catalog): List<Resolution> =
        favorites.map { resolve(it, catalog) }

    /** Platz des Favoriten; ältere Favoriten (vor neuen Platz-Mustern angelegt) aus dem gemerkten Namen. */
    fun slotOf(f: Favorite): String? = f.slotKey ?: NameNormalizer.detectSlot(f.label).first

    fun resolve(f: Favorite, cat: Catalog): Resolution {
        val anchor = anchorOf(f)
        val slot = slotOf(f)
        val previous = cat.byId(f.kind, f.lastStreamId, f.lastSource)

        // 1) Alte Stream-ID gibt es noch und sie zeigt auf denselben Sender
        if (previous != null &&
            (previous.norm.key == f.anchorKey || (slot != null && previous.norm.slotKey == slot))
        ) return Resolution(f, previous, MatchMethod.SAME_ID, 1.0)

        // 2) Gleicher bereinigter Name (HD/FHD/ᴿᴬᵂ/"DE:"/"|DE|" egal)
        pick(cat.byKey(f.kind, f.anchorKey), f)?.let { return Resolution(f, it, MatchMethod.SAME_KEY, 1.0) }

        // 2b) Gleicher Name ohne Länderkürzel ("ORF 1" = "AT: ORF 1"), bevorzugt gleiches Land
        run {
            val core = NameNormalizer.coreKey(anchor.tokens, anchor.key)
            val cands = cat.byCoreKey(f.kind, core)
            if (cands.isNotEmpty()) {
                val country = anchor.tokens.firstOrNull()?.let { NameNormalizer.COUNTRY_TOKENS[it] }
                val pool = if (country != null) cands.filter { it.norm.tokens.firstOrNull()?.let { t -> NameNormalizer.COUNTRY_TOKENS[t] } == country }.ifEmpty { cands } else cands
                pick(pool, f)?.let { return Resolution(f, it, MatchMethod.NAME, 0.97) }
            }
        }

        // 3) Event-/Platz-Kanal: gleicher Platz, Event-Text darf sich ändern
        if (slot != null) {
            val all = cat.bySlot(f.kind, slot)
            val sameCategory = all.filter { it.categoryKey == f.categoryKey }
            val pool = sameCategory.ifEmpty { if (all.size == 1) all else emptyList() }
            pick(pool, f)?.let { return Resolution(f, it, MatchMethod.SLOT, 0.95) }
        }

        // 4) Gleiche EPG-ID und halbwegs ähnlicher Name
        if (f.epgId != null) {
            cat.byEpg(f.kind, f.epgId)
                .map { it to Similarity.score(anchor, it.norm) }
                .filter { it.second >= EPG_MIN }
                .maxByOrNull { it.second }
                ?.let { return Resolution(f, it.first, MatchMethod.EPG_ID, it.second) }
        }

        // 5) Gleiche Stream-ID, Name leicht verändert
        if (previous != null) {
            val s = Similarity.score(anchor, previous.norm)
            if (s >= RENAME_MIN) return Resolution(f, previous, MatchMethod.RENAMED_SAME_ID, s)
        }

        // 6) Ähnlicher Name: erst in derselben Kategorie, dann überall (strengere Schwelle)
        bestFuzzy(anchor, cat.inCategory(f.categoryKey).filter { it.channel.kind == f.kind }, FUZZY_MIN_CATEGORY)
            ?.let { return Resolution(f, it.first, MatchMethod.FUZZY, it.second) }
        bestFuzzy(anchor, cat.items.filter { it.channel.kind == f.kind }, FUZZY_MIN_GLOBAL)
            ?.let { return Resolution(f, it.first, MatchMethod.FUZZY, it.second) }

        return Resolution(f, null, MatchMethod.NONE, 0.0)
    }

    /** Favorit nach erfolgreicher Zuordnung nachführen – der Anker bleibt unverändert. */
    fun updated(r: Resolution): Favorite =
        if (r.channel == null) r.favorite
        else r.favorite.copy(lastStreamId = r.channel.channel.streamId, lastSource = r.channel.channel.source)

    /** Andere Quellen desselben Senders (für "Quelle wechseln", wenn ein Stream hängt). */
    fun alternatives(f: Favorite, cat: Catalog): List<IndexedChannel> {
        val set = LinkedHashSet<IndexedChannel>()
        set += cat.byKey(f.kind, f.anchorKey)
        slotOf(f)?.let { set += cat.bySlot(f.kind, it).filter { c -> c.categoryKey == f.categoryKey } }
        return set.sortedWith(order(f))
    }

    private fun anchorOf(f: Favorite): NormalizedName {
        val tokens = f.anchorKey.split(' ').filter { it.isNotEmpty() }
        return NormalizedName(f.label, f.anchorKey, tokens, emptyList(), f.quality, f.slotKey, null)
    }

    private fun bestFuzzy(anchor: NormalizedName, pool: List<IndexedChannel>, min: Double): Pair<IndexedChannel, Double>? {
        var best: IndexedChannel? = null
        var bestScore = 0.0
        val first = anchor.tokens.firstOrNull()
        for (c in pool) {
            // Grobfilter: mindestens ein gemeinsames Token-Präfix, sonst gar nicht erst rechnen
            if (first != null && c.norm.tokens.none { it.take(3) == first.take(3) } &&
                anchor.tokens.none { t -> c.norm.tokens.any { it.take(3) == t.take(3) } }
            ) continue
            val s = Similarity.score(anchor, c.norm)
            if (s > bestScore) { bestScore = s; best = c }
        }
        return if (best != null && bestScore >= min) best to bestScore else null
    }

    private fun pick(cands: List<IndexedChannel>, f: Favorite): IndexedChannel? =
        cands.minWithOrNull(order(f))

    private fun order(f: Favorite): Comparator<IndexedChannel> = compareBy<IndexedChannel>(
        { if (it.channel.streamId == f.lastStreamId && it.channel.source == f.lastSource) 0 else 1 },
        { if (it.channel.source == f.lastSource) 0 else 1 },
        { if (it.categoryKey == f.categoryKey) 0 else 1 },
        // Favorit ohne bekannte Qualität (z. B. in der Verwaltung angelegt): Full HD anpeilen
        { abs(it.norm.quality.rank - (if (f.quality == Quality.UNKNOWN) Quality.FHD.rank else f.quality.rank)) },
        { -it.norm.quality.rank },
        { it.channel.name.length },
        { it.channel.uid },
    )
}
