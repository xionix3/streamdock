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
            for (i in 0 until minOf(x.size, y.size)) {
                val p = x[i]; val q = y[i]
                val c = if (p[0].isDigit() && q[0].isDigit()) {
                    if (!p.all { it.isDigit() } || !q.all { it.isDigit() }) continue
                    // beliebig lange Zahlen ohne BigInteger: führende Nullen weg, dann Länge, dann Ziffern
                    val a = p.trimStart('0'); val b = q.trimStart('0')
                    if (a.length != b.length) a.length.compareTo(b.length) else a.compareTo(b)
                } else p.compareTo(q)
                if (c != 0) return c
            }
            return x.size.compareTo(y.size)
        }
    }
}
