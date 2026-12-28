package at.streamdock.core

/**
 * Alle Einträge einer Senderliste mit Nachschlage-Tabellen für die Favoriten-Zuordnung.
 *
 * Speicher: Bei großen Anbietern (100.000+ Filme) zählt jedes Byte pro Eintrag. Deshalb je Art (Live/Film/Serie)
 * eigene Tabellen mit den vorhandenen Texten als Schlüssel (keine zusammengesetzten Schlüssel-Strings) und für
 * eindeutige Schlüssel kein eigenes Listen-Objekt.
 */
class Catalog private constructor(val items: List<IndexedChannel>, @Suppress("UNUSED_PARAMETER") marker: Unit) {

    constructor(channels: List<Channel>) : this(Indexer().let { ix -> channels.map { ix.index(it) } }, Unit)

    /**
     * Bereitet Einträge auf; teilt dabei gleiche Texte (Kategorie-Schlüssel, Namens-Bausteine).
     * Nicht threadsicher – für parallele Teillisten je Teilliste einen eigenen Indexer verwenden.
     */
    class Indexer {
        private val strings = Interner(4096)
        private val categoryKeys = HashMap<String, String>()

        fun index(c: Channel): IndexedChannel {
            val n = NameNormalizer.normalize(c.name)
            val norm = n.copy(
                key = strings.of(n.key),
                tokens = n.tokens.map { strings.of(it) },
                extraSearchTokens = if (n.extraSearchTokens.isEmpty()) emptyList() else n.extraSearchTokens.map { strings.of(it) },
                slotKey = strings.ofOrNull(n.slotKey),
            )
            val cat = c.categoryName?.let { name ->
                categoryKeys[name] ?: NameNormalizer.categoryKey(name)?.also { categoryKeys[name] = it }
            }
            return IndexedChannel(c, norm, cat)
        }
    }

    companion object {
        /** Aufbereitung eines einzelnen Eintrags (ohne gemeinsame Texte); für viele Einträge [Indexer] nehmen. */
        fun index(c: Channel) = Indexer().index(c)

        fun fromIndexed(items: List<IndexedChannel>) = Catalog(items, Unit)
    }

    /** Kennzeichen dieses Stands der Senderliste (ohne ihn festzuhalten – eine alte Liste soll aus dem Speicher dürfen). */
    val token: Long = kotlin.random.Random.nextLong()

    private val kinds = MediaKind.values()
    private val byCategory = HashMap<String?, MutableList<IndexedChannel>>()

    init {
        for (c in items) byCategory.getOrPut(c.categoryKey) { ArrayList() } += c
    }

    /**
     * Nachschlage-Tabellen je Art erst bei der ersten Anfrage für diese Art bauen: Favoriten sind fast immer
     * Live-Sender, die Tabellen für 100.000+ Filme und Serien kosteten sonst ~200 B je Eintrag – auf TV-Sticks
     * (384 MB Java-Speicher) war das der Unterschied zwischen „läuft“ und OutOfMemory.
     */
    private class Lookup {
        val byKey = HashMap<String, Any>()
        val bySlot = HashMap<String, Any>()
        val byEpg = HashMap<String, Any>()
        val byCore = HashMap<String, Any>()
    }

    private val lookups = Array(kinds.size) { k ->
        lazy {
            val t = Lookup()
            for (c in items) {
                if (c.channel.kind.ordinal != k) continue
                add(t.byKey, c.norm.key, c)
                c.norm.slotKey?.let { add(t.bySlot, it, c) }
                c.channel.epgId?.takeIf { it.isNotBlank() }?.let { add(t.byEpg, it.lowercase(), c) }
                val core = NameNormalizer.coreKey(c.norm.tokens, c.norm.key)
                add(t.byCore, if (' ' in core) compact(core) else core, c)
            }
            t
        }
    }

    /** Je Art: Quelle -> Stream-ID -> Eintrag (eigene Tabelle: auch beim Aktualisieren für alle Arten gebraucht). */
    private val ids = Array(kinds.size) { k ->
        lazy {
            val t = HashMap<String, HashMap<String, IndexedChannel>>()
            for (c in items) if (c.channel.kind.ordinal == k) t.getOrPut(c.channel.source.orEmpty()) { HashMap() }[c.channel.streamId] = c
            t
        }
    }

    fun byId(kind: MediaKind, id: String?, source: String? = null): IndexedChannel? =
        id?.let { ids[kind.ordinal].value[source.orEmpty()]?.get(it) }
    fun byKey(kind: MediaKind, key: String): List<IndexedChannel> = get(lookups[kind.ordinal].value.byKey, key)
    fun bySlot(kind: MediaKind, slot: String): List<IndexedChannel> = get(lookups[kind.ordinal].value.bySlot, slot)
    fun byEpg(kind: MediaKind, epg: String): List<IndexedChannel> = get(lookups[kind.ordinal].value.byEpg, epg.lowercase())
    fun inCategory(categoryKey: String?): List<IndexedChannel> = byCategory[categoryKey].orEmpty()
    /** Name ohne Länderkürzel; Leerzeichen zählen nicht ("ServusTV" = "Servus TV"). */
    fun byCoreKey(kind: MediaKind, core: String): List<IndexedChannel> = get(lookups[kind.ordinal].value.byCore, compact(core))

    private fun compact(s: String) = s.replace(" ", "")

    /** Wert ist ein einzelner Eintrag oder – bei mehreren mit gleichem Schlüssel – eine Liste. */
    @Suppress("UNCHECKED_CAST")
    private fun add(map: HashMap<String, Any>, key: String, c: IndexedChannel) {
        when (val v = map[key]) {
            null -> map[key] = c
            is IndexedChannel -> map[key] = arrayListOf(v, c)
            else -> (v as MutableList<IndexedChannel>) += c
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun get(map: HashMap<String, Any>, key: String): List<IndexedChannel> = when (val v = map[key]) {
        null -> emptyList()
        is IndexedChannel -> listOf(v)
        else -> v as List<IndexedChannel>
    }
}
