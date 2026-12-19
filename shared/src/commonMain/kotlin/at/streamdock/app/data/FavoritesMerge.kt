package at.streamdock.app.data

import at.streamdock.core.Favorite

/**
 * Drei-Wege-Abgleich der Favoriten: Was dieses Gerät seit dem letzten Abgleich ([base]) geändert hat
 * (neu, gelöscht, verschoben, umsortiert, umbenannt), wird auf den Server-Stand ([remote]) gelegt –
 * Änderungen anderer Geräte bleiben dabei erhalten. Vorher gewann bei gleichen Einträgen immer der Server,
 * und hier Gelöschtes kam zurück.
 */
object FavoritesMerge {

    fun merge3(base: FavoritesData, local: FavoritesData, remote: FavoritesData): FavoritesData {
        val favs = byId(base.favorites, local.favorites, remote.favorites) { it.id }
        val groups = (list(base.groups, local.groups, remote.groups) + favs.map { it.group }).distinct()
        val smart = byId(base.smartLists, local.smartLists, remote.smartLists) { it.id }
        return FavoritesData(
            favorites = favs,
            groups = groups.ifEmpty { listOf(Favorite.DEFAULT_GROUP) },
            smartLists = smart,
            customOrder = set(base.customOrder, local.customOrder, remote.customOrder).filter { it in groups }.toSet(),
            hiddenGroups = set(base.hiddenGroups, local.hiddenGroups, remote.hiddenGroups).filter { it in groups }.toSet(),
            adultGroups = set(base.adultGroups, local.adultGroups, remote.adultGroups).filter { it in groups }.toSet(),
            parentalPin = if (local.parentalPin != base.parentalPin) local.parentalPin else remote.parentalPin,
        )
    }

    /** Einträge mit Kennung: hier geändert -> hier gewinnt, hier gelöscht -> weg, hier neu -> dazu, sonst Server. */
    private fun <T> byId(base: List<T>, local: List<T>, remote: List<T>, id: (T) -> String): List<T> {
        val b = base.associateBy(id)
        val l = local.associateBy(id)
        val out = LinkedHashMap<String, T>()
        for (x in remote) {
            val k = id(x)
            val mine = l[k]
            if (k in b && mine == null) continue                 // hier gelöscht
            out[k] = if (mine != null && mine != b[k]) mine else x
        }
        for (x in local) {
            val k = id(x)
            if (k !in out && k !in b) out[k] = x                  // hier neu
        }
        return out.values.toList()
    }

    /** Liste (Gruppen-Reihenfolge): hier umsortiert -> hier gewinnt; hier Neues/Gelöschtes wird übernommen. */
    private fun list(base: List<String>, local: List<String>, remote: List<String>): List<String> {
        val added = local.filter { it !in base }
        val removed = base.filter { it !in local }.toSet()
        val reordered = local.filter { it in base } != base.filter { it in local }
        val start = if (reordered) local.filter { it in base } + remote.filter { it !in base } else remote
        return (start.filter { it !in removed } + added).distinct()
    }

    private fun set(base: Set<String>, local: Set<String>, remote: Set<String>): Set<String> =
        remote + (local - base) - (base - local)
}
