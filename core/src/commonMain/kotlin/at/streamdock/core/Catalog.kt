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

    private val kinds = MediaKind.values()
    /** Je Art: Quelle -> Stream-ID -> Eintrag. */
    private val byId = Array(kinds.size) { HashMap<String, HashMap<String, IndexedChannel>>() }
    private val byKey = Array(kinds.size) { HashMap<String, Any>() }
    private val bySlot = Array(kinds.size) { HashMap<String, Any>() }
    private val byEpg = Array(kinds.size) { HashMap<String, Any>() }
    private val byCore = Array(kinds.size) { HashMap<String, Any>() }
    private val byCategory = HashMap<String?, MutableList<IndexedChannel>>()

    init {
        for (c in items) {
            val k = c.channel.kind.ordinal
            byId[k].getOrPut(c.channel.source.orEmpty()) { HashMap() }[c.channel.streamId] = c
            add(byKey[k], c.norm.key, c)
            c.norm.slotKey?.let { add(bySlot[k], it, c) }
            c.channel.epgId?.takeIf { it.isNotBlank() }?.let { add(byEpg[k], it.lowercase(), c) }
            byCategory.getOrPut(c.categoryKey) { ArrayList() } += c
            val core = NameNormalizer.coreKey(c.norm.tokens, c.norm.key)
            add(byCore[k], if (' ' in core) compact(core) else core, c)
        }
    }

    fun byId(kind: MediaKind, id: String?, source: String? = null): IndexedChannel? =
        id?.let { byId[kind.ordinal][source.orEmpty()]?.get(it) }
    fun byKey(kind: MediaKind, key: String): List<IndexedChannel> = get(byKey[kind.ordinal], key)
    fun bySlot(kind: MediaKind, slot: String): List<IndexedChannel> = get(bySlot[kind.ordinal], slot)
    fun byEpg(kind: MediaKind, epg: String): List<IndexedChannel> = get(byEpg[kind.ordinal], epg.lowercase())
    fun inCategory(categoryKey: String?): List<IndexedChannel> = byCategory[categoryKey].orEmpty()
    /** Name ohne Länderkürzel; Leerzeichen zählen nicht ("ServusTV" = "Servus TV"). */
    fun byCoreKey(kind: MediaKind, core: String): List<IndexedChannel> = get(byCore[kind.ordinal], compact(core))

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
