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
        /** Abbrechen (z. B. weitergetippt): dann kommt eine leere Liste zurück. */
        cancelled: () -> Boolean = { false },
    ): List<Hit> {
        val q = NameNormalizer.rawTokens(query)
        if (q.isEmpty() || limit <= 0) return emptyList()
        val n = items.size
        val total = FloatArray(n)
        val matched = ByteArray(n)
        val tmp = FloatArray(n)
        val touched = IntList()

        for ((qi, t) in q.withIndex()) {
            val isLast = qi == q.lastIndex
            val numeric = t[0].isDigit()
            touched.clear()
            if (cancelled()) return emptyList()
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
        // Nur die besten [limit] behalten (kurze Suchwörter treffen sonst Zehntausende Einträge – Speicher!)
        val top = TopK(limit)
        for (d in 0 until n) {
            if ((d and 8191) == 0 && cancelled()) return emptyList()
            if (matched[d] < need) continue
            val c = items[d]
            if (kinds != null && c.channel.kind !in kinds) continue
            if (categoryKey != null && c.categoryKey != categoryKey) continue
            var s = total[d].toDouble()
            if (c.norm.key == qKey) s += 3.0
            else if (c.norm.key.startsWith(qKey)) s += 2.0
            s -= 0.05 * c.norm.tokens.size
            s += boost(c)
            if (!top.wouldTake(s, c.channel.name)) continue
            if (exclude(c)) continue
            top.offer(d, s, c.channel.name)
        }
        return top.sorted().map { Hit(items[it.first], it.second) }
    }

    /** Die besten k Treffer (höchste Punktzahl, bei Gleichstand Name A–Z) – Min-Heap über Indizes. */
    private class TopK(private val k: Int) {
        private val idx = IntArray(k)
        private val score = DoubleArray(k)
        private val name = arrayOfNulls<String>(k)
        private var size = 0

        /** a ist schlechter als b? */
        private fun worse(sa: Double, na: String, sb: Double, nb: String) = sa < sb || (sa == sb && na > nb)

        fun wouldTake(s: Double, n: String) = size < k || worse(score[0], name[0]!!, s, n)

        fun offer(d: Int, s: Double, n: String) {
            if (size < k) {
                var i = size++
                idx[i] = d; score[i] = s; name[i] = n
                while (i > 0) {
                    val p = (i - 1) / 2
                    if (!worse(score[i], name[i]!!, score[p], name[p]!!)) break
                    swap(i, p); i = p
                }
            } else if (worse(score[0], name[0]!!, s, n)) {
                idx[0] = d; score[0] = s; name[0] = n
                var i = 0
                while (true) {
                    val l = 2 * i + 1
                    val r = l + 1
                    var m = i
                    if (l < size && worse(score[l], name[l]!!, score[m], name[m]!!)) m = l
                    if (r < size && worse(score[r], name[r]!!, score[m], name[m]!!)) m = r
                    if (m == i) break
                    swap(i, m); i = m
                }
            }
        }

        private fun swap(a: Int, b: Int) {
            val ti = idx[a]; idx[a] = idx[b]; idx[b] = ti
            val ts = score[a]; score[a] = score[b]; score[b] = ts
            val tn = name[a]; name[a] = name[b]; name[b] = tn
        }

        fun sorted(): List<Pair<Int, Double>> =
            (0 until size).sortedWith(compareByDescending<Int> { score[it] }.thenBy { name[it] }).map { idx[it] to score[it] }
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
