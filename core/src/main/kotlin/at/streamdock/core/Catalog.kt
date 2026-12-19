package at.streamdock.core

/** Alle Einträge einer Senderliste mit Nachschlage-Tabellen für die Favoriten-Zuordnung. */
class Catalog private constructor(val items: List<IndexedChannel>, @Suppress("UNUSED_PARAMETER") marker: Unit) {

    constructor(channels: List<Channel>) : this(channels.map { index(it) }, Unit)

    companion object {
        /** Aufbereitung eines Eintrags – kann parallel für Teillisten laufen (siehe [fromIndexed]). */
        fun index(c: Channel) = IndexedChannel(c, NameNormalizer.normalize(c.name), NameNormalizer.categoryKey(c.categoryName))

        fun fromIndexed(items: List<IndexedChannel>) = Catalog(items, Unit)
    }

    private val byId = HashMap<String, IndexedChannel>(items.size * 2)
    private val byKey = HashMap<String, MutableList<IndexedChannel>>()
    private val bySlot = HashMap<String, MutableList<IndexedChannel>>()
    private val byEpg = HashMap<String, MutableList<IndexedChannel>>()
    private val byCategory = HashMap<String?, MutableList<IndexedChannel>>()
    private val byCore = HashMap<String, MutableList<IndexedChannel>>()

    init {
        for (c in items) {
            byId[idKey(c.channel.kind, c.channel.source, c.channel.streamId)] = c
            byKey.getOrPut(kindKey(c.channel.kind, c.norm.key)) { ArrayList(1) } += c
            c.norm.slotKey?.let { bySlot.getOrPut(kindKey(c.channel.kind, it)) { ArrayList(1) } += c }
            c.channel.epgId?.takeIf { it.isNotBlank() }?.let {
                byEpg.getOrPut(kindKey(c.channel.kind, it.lowercase())) { ArrayList(1) } += c
            }
            byCategory.getOrPut(c.categoryKey) { ArrayList() } += c
            byCore.getOrPut(kindKey(c.channel.kind, compact(NameNormalizer.coreKey(c.norm.tokens, c.norm.key)))) { ArrayList(1) } += c
        }
    }

    fun byId(kind: MediaKind, id: String?, source: String? = null) = id?.let { byId[idKey(kind, source, it)] }
    fun byKey(kind: MediaKind, key: String): List<IndexedChannel> = byKey[kindKey(kind, key)].orEmpty()
    fun bySlot(kind: MediaKind, slot: String): List<IndexedChannel> = bySlot[kindKey(kind, slot)].orEmpty()
    fun byEpg(kind: MediaKind, epg: String): List<IndexedChannel> = byEpg[kindKey(kind, epg.lowercase())].orEmpty()
    fun inCategory(categoryKey: String?): List<IndexedChannel> = byCategory[categoryKey].orEmpty()
    /** Name ohne Länderkürzel; Leerzeichen zählen nicht ("ServusTV" = "Servus TV"). */
    fun byCoreKey(kind: MediaKind, core: String): List<IndexedChannel> = byCore[kindKey(kind, compact(core))].orEmpty()

    private fun compact(s: String) = s.replace(" ", "")

    private fun idKey(k: MediaKind, source: String?, id: String) = "${k.ordinal}:${source.orEmpty()}:$id"
    private fun kindKey(k: MediaKind, s: String) = "${k.ordinal}:$s"
}
