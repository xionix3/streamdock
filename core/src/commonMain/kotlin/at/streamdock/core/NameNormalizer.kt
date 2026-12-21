package at.streamdock.core


data class NormalizedName(
    val raw: String,
    /** Stabiler Vergleichsschlüssel ohne Qualitäts-/Technik-Zusätze, z. B. "de sky sport 1". */
    val key: String,
    /** Tokens des Schlüssels. */
    val tokens: List<String>,
    /** Entfernte Zusätze (Qualität/Technik) – bleiben suchbar, damit "4k" oder "raw" gefunden wird. */
    val extraSearchTokens: List<String>,
    val quality: Quality,
    /** Stabiler Teil von Event-/Platz-Kanälen, z. B. "nfl#1" für "NFL | 01 - TNF ...". */
    val slotKey: String?,
    /** Wechselnder Teil von Event-Kanälen, z. B. "tnf bills @ jets". */
    val eventText: String?,
)

/**
 * Bereinigt Sendernamen so, dass Varianten desselben Senders denselben Schlüssel bekommen:
 *  "DE: SKY SPORT 1 HD", "|DE| Sky Sport 1 ᴴᴰ", "DE ▎SKY SPORT¹ FHD" -> "de sky sport 1"
 *
 * Die Regeln müssen identisch in Kotlin (Android), Python (Enigma2) und JS (TV) sein.
 * Gemeinsame Testvektoren: spec/normalization.tsv
 */
object NameNormalizer {

    private val QUALITY = mapOf(
        "sd" to Quality.SD, "480p" to Quality.SD, "576p" to Quality.SD, "lq" to Quality.SD,
        "hd" to Quality.HD, "720p" to Quality.HD, "hq" to Quality.HD,
        "fhd" to Quality.FHD, "1080p" to Quality.FHD, "1080i" to Quality.FHD,
        "uhd" to Quality.UHD, "4k" to Quality.UHD, "2160p" to Quality.UHD, "8k" to Quality.UHD,
    )

    /** Technische Zusätze ohne Bedeutung für die Identität des Senders. */
    private val NOISE = setOf(
        "hevc", "h265", "h264", "x265", "x264", "avc",
        "raw", "backup", "bkp", "bk", "alt", "test", "new", "neu",
        "50fps", "60fps", "25fps", "fps",
        "vip", "premium", "prem",
        "multi", "multiaudio", "multisub", "sub", "subs",
        "ac3", "eac3", "dd", "dolby", "atmos",
        "geo", "geoblocked", "only",
    )

    /** "Kabel Eins" = "Kabel 1", "BBC One" = "BBC 1". */
    private val NUMBER_WORDS = mapOf(
        "eins" to "1", "zwei" to "2", "drei" to "3", "vier" to "4",
        "one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5",
    )

    // Früher Regex("[^a-z0-9+]+") und Regex("(?<=[a-z])(?=[0-9])|(?<=[0-9])(?=[a-z])") – jetzt Zeichenschleifen
    // (laufen für jeden Namen, siehe [Rx]).
    private fun isAz(c: Char) = c in 'a'..'z'
    private fun isDigit09(c: Char) = c in '0'..'9'

    // Event-/Platz-Kanäle: fester Teil (Platz) + Event-Text, den der Anbieter laufend tauscht. Gleiche Regeln wie
    // detect_slot in server/app/sdcore.py (Testvektoren: spec/normalization.tsv). Reihenfolge wichtig; Schlüssel:
    // A/A2 "präfix#nummer", sonst "fester teil#".
    private const val CC = "(?:[a-z]{2,3}(?:/[a-z]{2,3})?\\s*[|:]\\s*)?"
    /** E: "Event @ Datum :Dienst LAND  12" bzw. leer ":Viaplay SE  19" – fester Teil hinten. */
    private val SLOT_E = Rx("^(.*):\\s*([^:|]*?[a-z][^:|]*?)\\s+([0-9]{1,3})\\s*$")
    /** D: "NEXT | Spiel | Datum | 8K EXCLUSIVE | DE: DAZN PPV 12". */
    private val SLOT_D = Rx("^(.*)\\|\\s*([a-z]{2,3}(?:/[a-z]{2,3})?\\s*:\\s*[^|]*?[a-z][^|]*?\\s[0-9]{1,3})\\s*$")
    /** A: "NFL | 15 - Spiel", "PPV: 05 | UFC 310", "NHL | 4K -" (":" direkt vor Ziffern = Uhrzeit, kein Trenner). */
    private val SLOT_A = Rx("^\\s*(" + CC + "[^|:]+?)\\s*[|:]\\s*([0-9]{1,3}|4k|uhd|fhd)\\s*(?:(?:[-–—|]|:(?![0-9]))\\s*(.*?))?\\s*$")
    /** A2: "UEFA - 19 Spiel". */
    private val SLOT_A2 = Rx("^\\s*([^|:0-9]*?[a-z][^|:0-9]*?)\\s+[-–—]\\s+([0-9]{1,3})(?:\\s+(.*?))?\\s*$")
    /** B: fester Teil, der mit einer Nummer endet, vor dem ersten Trenner ("DAZN 2 | …", "PDC Board 03 :", "(MX) (VIX 01) | …"). */
    private val SLOT_B = Rx("^\\s*(" + CC + "[^|:]*?[a-z]{2}[^|:]*?(?<![/0-9])[0-9]+[)\\]]?)\\s*([|:]|\\s[-–—]\\s)\\s*(.*?)\\s*$")
    /** " - " trennt nur bei Event-Text ("SPECTRUM NEWS 1 - DAYTON" nicht). */
    private val EVENTISH = Rx("no event|\\bvs?\\b|@|\\||[0-9]{1,2}[:.][0-9]{2}|[0-9]{1,2} ?[ap]m\\b")
    /** G: "Setanta | Event 16", "UK: LIGUE 1 PPV | MATCH 6". */
    private val SLOT_G = Rx("^\\s*(" + CC + "[^|:]+?)\\s*\\|\\s*((?:event|match|board|court|game)\\s+[0-9]{1,3})\\b\\s*(.*?)\\s*$")
    /** T: nur Name mit Nummer am Ende ("PPV EVENT 36") – gleicher Schlüssel wie später mit Event-Text. */
    private val SLOT_T = Rx("^\\s*(.*?[a-z].*?\\s[0-9]{1,3})\\s*$")
    private val SLOT_AA by lazy { listOf(SLOT_A, SLOT_A2) }
    private val TWO_LETTERS = Rx("^[a-z]{2}$")

    fun fold(s: String): String {
        var t = nfkd(s) // ᴴᴰ -> HD, ¹ -> 1, é -> e + ´
        t = stripMarks(t)
        t = t.replace("ß", "ss").replace("ø", "o").replace("Ø", "o")
            .replace("æ", "ae").replace("œ", "oe").replace("ł", "l").replace("đ", "d")
        return t.lowercase()
    }

    /** Zerlegt in Tokens; Qualität/Lärm werden NICHT entfernt (für Suchanfragen). */
    fun rawTokens(s: String): List<String> {
        val folded = fold(s).replace("+", " plus ")
        val out = ArrayList<String>()
        var i = 0
        val n = folded.length
        while (i < n) {
            // Teil = Folge aus a–z, 0–9 und „+“; alles andere trennt
            while (i < n && !isPart(folded[i])) i++
            val start = i
            while (i < n && isPart(folded[i])) i++
            if (i > start) addPart(folded.substring(start, i), out)
        }
        return out
    }

    private fun isPart(c: Char) = isAz(c) || isDigit09(c) || c == '+'

    private fun addPart(part: String, out: MutableList<String>) {
        if (part in QUALITY || part in NOISE) { out += part; return }
        val numberWord = NUMBER_WORDS[part]
        if (numberWord != null) { out += numberWord; return }
        // zwischen Buchstabe und Ziffer trennen: "sport1" -> "sport", "1"
        var start = 0
        for (j in 1..part.length) {
            if (j == part.length || (isAz(part[j - 1]) && isDigit09(part[j])) || (isDigit09(part[j - 1]) && isAz(part[j]))) {
                val p = part.substring(start, j)
                out += if (p.all { it.isDigit() }) stripZeros(p) else p
                start = j
            }
        }
    }

    fun normalize(raw: String): NormalizedName {
        val all = rawTokens(raw)
        var quality = Quality.UNKNOWN
        val keyTokens = ArrayList<String>(all.size)
        val qualityTokens = ArrayList<String>()
        for (t in all) {
            val q = QUALITY[t]
            when {
                q != null -> { if (q.rank > quality.rank) quality = q; qualityTokens += t }
                t in NOISE -> qualityTokens += t
                else -> keyTokens += t
            }
        }
        // Falls der Name NUR aus Zusätzen besteht (z. B. "4K"), nicht leer werden lassen.
        if (keyTokens.isEmpty()) keyTokens += all

        val (slotKey, eventText) = detectSlot(raw)
        return NormalizedName(
            raw = raw,
            key = keyTokens.joinToString(" "),
            tokens = keyTokens,
            extraSearchTokens = if (qualityTokens.isEmpty()) emptyList() else qualityTokens,
            quality = quality,
            slotKey = slotKey,
            eventText = eventText,
        )
    }

    fun detectSlot(raw: String): Pair<String?, String?> {
        val f = fold(raw)
        fun stable(text: String, ev: String?): Pair<String?, String?> {
            val k = keyOf(text)
            return if (k.isEmpty()) null to null else "$k#" to ev?.trim()?.ifEmpty { null }
        }
        SLOT_E.matchEntire(f)?.let { m ->
            val before = m[1]
            if (before.isBlank() || '@' in before) return stable(m[2] + " " + m[3], before)
        }
        SLOT_D.matchEntire(f)?.let { m -> return stable(m[2], m[1]) }
        for (rx in SLOT_AA) {
            val m = rx.matchEntire(f) ?: continue
            val prefix = keyOf(m[1])
            if (prefix.isNotEmpty() && !TWO_LETTERS.matches(prefix)) {   // "US: 007: Titel" – nur Länderkürzel
                val slot = m[2].let { if (it.all(Char::isDigit)) stripZeros(it) else it }
                return "$prefix#$slot" to m[3].trim().ifEmpty { null }
            }
        }
        SLOT_B.matchEntire(f)?.let { m ->
            if (m[2] == "|" || m[2] == ":" || EVENTISH.containsMatchIn(m[3])) {
                return stable(m[1], m[3])
            }
        }
        SLOT_G.matchEntire(f)?.let { m -> return stable(m[1] + " " + m[2], m[3]) }
        SLOT_T.matchEntire(f)?.let { m -> return stable(m[1], null) }
        return null to null
    }

    /** Kurzform: nur der Schlüssel. */
    fun keyOf(raw: String): String {
        val all = rawTokens(raw)
        val kept = all.filter { it !in QUALITY && it !in NOISE }
        return (kept.ifEmpty { all }).joinToString(" ")
    }

    fun categoryKey(name: String?): String? = name?.let { keyOf(it) }?.takeIf { it.isNotEmpty() }

    /** Länderkürzel am Namensanfang ("DE:", "|AT|", "Germany"). */
    val COUNTRY_TOKENS = mapOf(
        "de" to "de", "ger" to "de", "deu" to "de", "germany" to "de", "deutschland" to "de", "deutsch" to "de",
        "at" to "at", "aut" to "at", "austria" to "at", "osterreich" to "at", "oesterreich" to "at",
        "ch" to "ch", "uk" to "uk", "us" to "us", "dach" to "dach",
    )

    /** Schlüssel ohne führendes Länderkürzel: "de sky sport 1" -> "sky sport 1". */
    fun coreKey(tokens: List<String>, key: String): String =
        if (tokens.size > 1 && tokens[0] in COUNTRY_TOKENS) tokens.drop(1).joinToString(" ") else key

    private fun stripZeros(d: String): String = d.trimStart('0').ifEmpty { "0" }
}
