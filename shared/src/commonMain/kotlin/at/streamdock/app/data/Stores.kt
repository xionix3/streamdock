package at.streamdock.app.data

import at.streamdock.core.Channel
import at.streamdock.core.Favorite
import at.streamdock.core.Interner
import at.streamdock.core.MediaKind
import at.streamdock.core.NameNormalizer
import at.streamdock.core.Quality
import at.streamdock.core.SmartList
import at.streamdock.app.sys.fileSystem
import at.streamdock.json.JSONArray
import at.streamdock.json.JSONObject
import okio.Path

/** Zwischenspeicher der Senderliste (schnelles TSV statt JSON – startet auch bei 100k Einträgen flott). */
class CatalogStore(private val dir: Path) {

    private fun file(id: String) = dir / "catalog_$id.tsv"

    fun save(id: String, channels: List<Channel>) {
        SafeFile.write(file(id)) {
            writeUtf8(VERSION); writeUtf8("\n")
            for (c in channels) {
                val fields = arrayOf(
                    c.kind.ordinal.toString(), c.streamId, c.name, c.categoryId, c.categoryName,
                    c.epgId, c.logo, c.number?.toString(), c.url, c.extension, if (c.archive > 0) c.archive.toString() else null, c.catchup,
                )
                fields.forEachIndexed { i, f -> if (i > 0) writeUtf8("\t"); writeUtf8(esc(f)) }
                writeUtf8("\n")
            }
        }
    }

    /** [source]: Kennung der Quelle gleich mit eintragen (spart eine Kopie jedes Eintrags). */
    fun load(id: String, source: String? = null): List<Channel>? {
        val f = file(id)
        if (!fileSystem.exists(f)) return null
        return runCatching {
            fileSystem.read(f) {
                val version = readUtf8Line()
                if (version != VERSION && version != OLD) return@read null
                outdated = version == OLD
                val out = ArrayList<Channel>()
                val kinds = MediaKind.values()
                val strings = Interner(1024)   // Kategorien und Dateiendungen wiederholen sich tausendfach
                while (true) {
                    val line = readUtf8Line() ?: break
                    val p = line.split('\t')
                    if (p.size < 10) continue
                    out += Channel(
                        streamId = unesc(p[1]) ?: continue,
                        name = unesc(p[2]).orEmpty(),
                        kind = kinds.getOrElse(p[0].toIntOrNull() ?: 0) { MediaKind.LIVE },
                        categoryId = strings.ofOrNull(unesc(p[3])),
                        categoryName = strings.ofOrNull(unesc(p[4])),
                        epgId = unesc(p[5]),
                        logo = unesc(p[6]),
                        number = unesc(p[7])?.toIntOrNull(),
                        url = unesc(p[8]),
                        extension = strings.ofOrNull(unesc(p[9])),
                        source = source,
                        archive = p.getOrNull(10)?.toIntOrNull() ?: 0,
                        catchup = strings.ofOrNull(p.getOrNull(11)?.let { unesc(it) }),
                    )
                }
                out
            }
        }.getOrNull()
    }

    /** Die zuletzt gelesene Liste stammt von einer früheren Fassung, die sich noch nicht alles gemerkt hat. */
    var outdated = false
        private set

    fun delete(id: String) { runCatching { fileSystem.delete(file(id)) } }

    private fun esc(s: String?): String {
        if (s == null) return ""
        if (s.none { it == '\\' || it == '\t' || it == '\n' || it == '\r' }) return s
        val b = StringBuilder(s.length + 8)
        for (ch in s) when (ch) {
            '\\' -> b.append("\\\\"); '\t' -> b.append("\\t"); '\n' -> b.append("\\n"); '\r' -> {}
            else -> b.append(ch)
        }
        return b.toString()
    }

    private fun unesc(s: String): String? {
        if (s.isEmpty()) return null
        if ('\\' !in s) return s
        val b = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch == '\\' && i + 1 < s.length) {
                when (s[i + 1]) { 't' -> b.append('\t'); 'n' -> b.append('\n'); else -> b.append(s[i + 1]) }
                i += 2
            } else { b.append(ch); i++ }
        }
        return b.toString()
    }

    private companion object {
        const val VERSION = "streamdock-catalog-v2"
        /** Noch ohne die gespeicherten Sendungen (Archiv). */
        const val OLD = "streamdock-catalog-v1"
    }
}

data class FavoritesData(
    val favorites: List<Favorite> = emptyList(),
    val groups: List<String> = listOf(Favorite.DEFAULT_GROUP),
    val smartLists: List<SmartList> = emptyList(),
    /** Gruppen mit eigener Reihenfolge (selbst sortiert); alle anderen werden A–Z angezeigt. */
    val customOrder: Set<String> = emptySet(),
    /** Ausgeblendete Gruppen (nicht in Live-TV, Programm, Player – nur unter Favoriten zum Wieder-Einblenden). */
    val hiddenGroups: Set<String> = emptySet(),
    /** Erwachsenen-Gruppen: nur sichtbar, wenn Erwachsenen-Inhalte gezeigt bzw. mit PIN freigeschaltet sind. */
    val adultGroups: Set<String> = emptySet(),
    /** Jugendschutz-PIN (nur Hash, siehe [Pin]); null = keine. */
    val parentalPin: String? = null,
)

/**
 * Favoriten sind NICHT an eine Playlist gebunden: sie merken sich den Sender (bereinigter Name,
 * EPG-ID, Platz …) und werden gegen die jeweils aktive Senderliste neu zugeordnet.
 */
class FavoriteStore(private val file: Path) {

    fun load(): FavoritesData = loadOrNull() ?: FavoritesData()

    /** null = Datei fehlt bzw. unlesbar (und der vorige Stand auch). */
    fun loadOrNull(): FavoritesData? = SafeFile.read(file) { fromJson(JSONObject(it)) }

    fun save(d: FavoritesData) = SafeFile.write(file, keep = true) { writeUtf8(toJson(d).toString()) }

    fun delete() = SafeFile.delete(file)

    /** Gleiches Format lokal und auf dem Sync-Server. */
    fun toJson(d: FavoritesData): JSONObject = JSONObject()
        .put("version", 1)
        .put("groups", JSONArray(d.groups))
        .put("favorites", JSONArray().apply { d.favorites.forEach { put(json(it)) } })
        .put("smartLists", JSONArray().apply { d.smartLists.forEach { put(json(it)) } })
        .put("customOrder", JSONArray(d.customOrder.filter { it in d.groups }.sorted()))
        .put("hiddenGroups", JSONArray(d.hiddenGroups.filter { it in d.groups }.sorted()))
        .put("adultGroups", JSONArray(d.adultGroups.filter { it in d.groups }.sorted()))
        .put("parentalPin", d.parentalPin ?: JSONObject.NULL)

    fun fromJson(o: JSONObject): FavoritesData {
        // Ein unbrauchbarer Eintrag darf nicht alle anderen mitnehmen, und doppelte Kennungen brächten die Listen zum Absturz
        val favs = o.optJSONArray("favorites").objects().mapNotNull { runCatching { fav(it) }.getOrNull() }.distinctBy { it.id }
        val groups = o.optJSONArray("groups").strings().distinct().toMutableList()
        for (f in favs) if (f.group !in groups) groups += f.group
        if (groups.isEmpty()) groups += Favorite.DEFAULT_GROUP
        val smart = o.optJSONArray("smartLists").objects().mapNotNull { runCatching { smart(it) }.getOrNull() }.distinctBy { it.id }
        val custom = o.optJSONArray("customOrder").strings().filter { it in groups }.toSet()
        val hidden = o.optJSONArray("hiddenGroups").strings().filter { it in groups }.toSet()
        val adult = o.optJSONArray("adultGroups").strings().filter { it in groups }.toSet()
        val pin = o.optString("parentalPin").takeIf { it.startsWith("s1:") }
        return FavoritesData(favs, groups, smart, custom, hidden, adult, pin)
    }

    private fun json(f: Favorite) = JSONObject()
        .put("id", f.id).put("kind", f.kind.name).put("label", f.label)
        .put("anchorKey", f.anchorKey).put("slotKey", f.slotKey).put("epgId", f.epgId)
        .put("categoryKey", f.categoryKey).put("quality", f.quality.name)
        .put("lastStreamId", f.lastStreamId).put("position", f.position)
        .put("group", f.group).put("presetId", f.presetId).put("lastSource", f.lastSource)

    private fun fav(o: JSONObject): Favorite {
        val label = o.optString("label")
        val anchor = o.optStringOrNull("anchorKey").orEmpty()
        // In der Verwaltung per Name angelegt: Schlüssel/Qualität aus dem Namen ableiten, Sender sucht der Resolver
        val n = if (anchor.isBlank()) NameNormalizer.normalize(label) else null
        val quality = runCatching { Quality.valueOf(o.optString("quality")) }.getOrDefault(Quality.UNKNOWN)
        return Favorite(
        id = o.getString("id"),
        kind = runCatching { MediaKind.valueOf(o.optString("kind")) }.getOrDefault(MediaKind.LIVE),
        label = label,
        anchorKey = n?.key ?: anchor,
        slotKey = o.optStringOrNull("slotKey") ?: n?.slotKey,
        epgId = o.optStringOrNull("epgId"),
        categoryKey = o.optStringOrNull("categoryKey"),
        quality = if (quality == Quality.UNKNOWN && n != null) n.quality else quality,
        lastStreamId = o.optStringOrNull("lastStreamId"),
        position = o.optInt("position"),
        group = o.optString("group").ifBlank { Favorite.DEFAULT_GROUP },
        presetId = o.optStringOrNull("presetId"),
        lastSource = o.optStringOrNull("lastSource"),
    )
    }

    private fun json(s: SmartList) = JSONObject()
        .put("id", s.id).put("title", s.title).put("query", s.query)
        .put("kinds", JSONArray(s.kinds.map { it.name }))
        .put("categoryKeys", JSONArray(s.categoryKeys.toList()))
        .put("excludeQuery", s.excludeQuery)

    private fun smart(o: JSONObject) = SmartList(
        id = o.getString("id"),
        title = o.optString("title"),
        query = o.optString("query"),
        kinds = o.optJSONArray("kinds").strings()
            .mapNotNull { runCatching { MediaKind.valueOf(it) }.getOrNull() }.toSet()
            .ifEmpty { setOf(MediaKind.LIVE) },
        categoryKeys = o.optJSONArray("categoryKeys").strings().toSet(),
        excludeQuery = o.optStringOrNull("excludeQuery"),
    )
}

private fun JSONObject.optStringOrNull(k: String): String? =
    if (isNull(k)) null else optString(k).takeIf { it.isNotEmpty() }

private fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

private fun JSONArray?.strings(): List<String> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { if (isNull(it)) null else optString(it).takeIf { s -> s.isNotEmpty() } }
