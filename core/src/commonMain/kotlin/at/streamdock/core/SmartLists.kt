package at.streamdock.core

object SmartLists {

    /** Löst eine selbstaktualisierende Liste gegen den aktuellen Suchindex auf. */
    fun resolve(list: SmartList, index: SearchIndex, limit: Int = 2000): List<IndexedChannel> {
        val excluded: Set<IndexedChannel> = list.excludeQuery
            ?.takeIf { it.isNotBlank() }
            ?.let { q -> index.search(q, limit = Int.MAX_VALUE, kinds = list.kinds).mapTo(HashSet()) { it.item } }
            ?: emptySet()
        return index.search(
            list.query, limit = limit, kinds = list.kinds,
            exclude = { it in excluded || (list.categoryKeys.isNotEmpty() && it.categoryKey !in list.categoryKeys) },
        ).map { it.item }.sortedWith(NaturalOrder)
    }

    /** "NFL | 2" vor "NFL | 10" (Zahlen numerisch sortieren). */
    object NaturalOrder : Comparator<IndexedChannel> {
        override fun compare(a: IndexedChannel, b: IndexedChannel): Int {
            val x = a.norm.tokens; val y = b.norm.tokens
            // Jedes Wort mit derselben natürlichen Ordnung vergleichen. Früher wurden „4k“ und „5“ als gleich
            // übersprungen, Zahlen numerisch, der Rest als Text – das ergab Kreise (4k < z, z < 5, 5 < 4k).
            for (i in 0 until minOf(x.size, y.size)) {
                val c = at.streamdock.core.NaturalOrder.compareKeys(x[i], y[i])
                if (c != 0) return c
            }
            return x.size.compareTo(y.size)
        }
    }
}
