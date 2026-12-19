package at.streamdock.core

/**
 * Schneller Suchindex über ALLE Einträge (Live, Filme, Serien), unabhängig von der Kategorie.
 *  - Groß/Kleinschreibung, Akzente, Sonderzeichen egal ("sky-sport" = "Sky Sport")
 *  - Wortanfänge reichen ("sky spo 1")
 *  - 1 Tippfehler pro Wort ab 4 Buchstaben ("sky sprot")
 *  - Zusammengeschrieben geht auch ("skysport")
 *  - Zahlen müssen exakt passen (außer beim gerade getippten letzten Wort)
 */
class SearchIndex(val items: List<IndexedChannel>) {

    data class Hit(val item: IndexedChannel, val score: Double)

    private val vocab: Array<String>
    private val postings: Array<IntArray>
    private val pairVocab: Array<String>
    private val pairPostings: Array<IntArray>

    init {
        val map = HashMap<String, IntList>()
        val pairs = HashMap<String, IntList>()
        items.forEachIndexed { i, c ->
            for (t in c.norm.tokens) map.getOrPut(t) { IntList() }.addUnique(i)
            for (t in c.norm.extraSearchTokens) map.getOrPut(t) { IntList() }.addUnique(i)
            // Zusammengeschriebene Paare ("skysport") nur für Live-Sender – spart bei 100.000 Filmen viel Speicher
            val tk = if (c.channel.kind == MediaKind.LIVE) c.norm.tokens else emptyList()
            for (j in 0 until tk.size - 1) {
                if (tk[j][0].isDigit() && tk[j + 1][0].isDigit()) continue
                pairs.getOrPut(tk[j] + tk[j + 1]) { IntList() }.addUnique(i)
            }
        }
        vocab = map.keys.sorted().toTypedArray()
        postings = Array(vocab.size) { map[vocab[it]]!!.toArray() }
        pairVocab = pairs.keys.sorted().toTypedArray()
        pairPostings = Array(pairVocab.size) { pairs[pairVocab[it]]!!.toArray() }
    }

    fun search(
        query: String,
        limit: Int = 200,
        kinds: Set<MediaKind>? = null,
        categoryKey: String? = null,
        exclude: (IndexedChannel) -> Boolean = { false },
        boost: (IndexedChannel) -> Double = { 0.0 },
    ): List<Hit> {
        val q = NameNormalizer.rawTokens(query)
        if (q.isEmpty()) return emptyList()
        val n = items.size
        val total = FloatArray(n)
        val matched = ByteArray(n)
        val tmp = FloatArray(n)
        val touched = IntList()

        for ((qi, t) in q.withIndex()) {
            val isLast = qi == q.lastIndex
            val numeric = t[0].isDigit()
            touched.clear()
            fun hit(post: IntArray, s: Float) {
                for (d in post) {
                    if (tmp[d] == 0f) touched.add(d)
                    if (s > tmp[d]) tmp[d] = s
                }
            }
            // exakt
            val ex = lowerBound(vocab, t).let { if (it < vocab.size && vocab[it] == t) it else -it - 1 }
            if (ex >= 0) hit(postings[ex], 3f)
            // Wortanfang
            if (!numeric || isLast) {
                var k = if (ex >= 0) ex + 1 else -ex - 1
                while (k < vocab.size && vocab[k].startsWith(t)) { hit(postings[k], 2f); k++ }
            }
            // Tippfehler (gleicher Anfangsbuchstabe, Länge ±1)
            if (!numeric && t.length >= 4) {
                var k = lowerBound(vocab, t.substring(0, 1))
                while (k < vocab.size && vocab[k][0] == t[0]) {
                    val v = vocab[k]
                    if (v != t && kotlin.math.abs(v.length - t.length) <= 1 &&
                        Similarity.levenshtein(v, t, 1) <= 1
                    ) hit(postings[k], 1.2f)
                    k++
                }
            }
            // zusammengeschrieben ("skysport")
            if (!numeric && t.length >= 4) {
                var k = lowerBound(pairVocab, t)
                while (k < pairVocab.size && pairVocab[k].startsWith(t)) {
                    hit(pairPostings[k], if (pairVocab[k] == t) 2.5f else 1.8f); k++
                }
            }
            for (i in 0 until touched.size) {
                val d = touched[i]
                total[d] += tmp[d]; matched[d]++; tmp[d] = 0f
            }
        }

        val need = q.size.toByte()
        val qKey = q.joinToString(" ")
        val hits = ArrayList<Hit>()
        for (d in 0 until n) {
            if (matched[d] < need) continue
            val c = items[d]
            if (kinds != null && c.channel.kind !in kinds) continue
            if (categoryKey != null && c.categoryKey != categoryKey) continue
            if (exclude(c)) continue
            var s = total[d].toDouble()
            if (c.norm.key == qKey) s += 3.0
            else if (c.norm.key.startsWith(qKey)) s += 2.0
            s -= 0.05 * c.norm.tokens.size
            s += boost(c)
            hits += Hit(c, s)
        }
        hits.sortWith(compareByDescending<Hit> { it.score }.thenBy { it.item.channel.name })
        return if (hits.size > limit) hits.subList(0, limit) else hits
    }

    private fun lowerBound(arr: Array<String>, key: String): Int {
        var lo = 0; var hi = arr.size
        while (lo < hi) { val m = (lo + hi) ushr 1; if (arr[m] < key) lo = m + 1 else hi = m }
        return lo
    }
}

/** Minimalistische Int-Liste ohne Boxing. */
internal class IntList {
    private var a = IntArray(4)
    var size = 0; private set
    fun add(v: Int) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
    fun addUnique(v: Int) { if (size == 0 || a[size - 1] != v) add(v) }
    operator fun get(i: Int) = a[i]
    fun clear() { size = 0 }
    fun toArray(): IntArray = a.copyOf(size)
}
