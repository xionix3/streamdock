package at.streamdock.core

import java.text.Normalizer
import java.util.Locale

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

    private val NON_ALNUM = Regex("[^a-z0-9+]+")
    private val LETTER_DIGIT = Regex("(?<=[a-z])(?=[0-9])|(?<=[0-9])(?=[a-z])")
    private val COMBINING = Regex("\\p{M}+")

    /** Platz-Kanäle: "NFL | 01 - TNF ...", "NFL | 4k - ...", "PPV: 05 | UFC". */
    private val SLOT_A = Regex("^\\s*(.+?)\\s*[|:]\\s*(\\d{1,3}|4k|uhd|fhd)\\s*(?:[-–—:|]\\s*(.*?))?\\s*$")
    /** Event an Kanal mit Nummer: "DAZN 2 | Bayern - BVB". */
    private val SLOT_B = Regex("^\\s*(.*?[a-z].*?\\d)\\s*\\|\\s*(.+?)\\s*$")

    fun fold(s: String): String {
        var t = Normalizer.normalize(s, Normalizer.Form.NFKD) // ᴴᴰ -> HD, ¹ -> 1, é -> e + ´
        t = COMBINING.replace(t, "")
        t = t.replace("ß", "ss").replace("ø", "o").replace("Ø", "o")
            .replace("æ", "ae").replace("œ", "oe").replace("ł", "l").replace("đ", "d")
        return t.lowercase(Locale.ROOT)
    }

    /** Zerlegt in Tokens; Qualität/Lärm werden NICHT entfernt (für Suchanfragen). */
    fun rawTokens(s: String): List<String> {
        val folded = fold(s).replace("+", " plus ")
        val out = ArrayList<String>()
        for (part in NON_ALNUM.split(folded)) {
            if (part.isEmpty()) continue
            if (part in QUALITY || part in NOISE) { out += part; continue }
            val numberWord = NUMBER_WORDS[part]
            if (numberWord != null) { out += numberWord; continue }
            for (p in LETTER_DIGIT.split(part)) {
                if (p.isEmpty()) continue
                out += if (p.all { it.isDigit() }) stripZeros(p) else p
            }
        }
        return out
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
        SLOT_A.matchEntire(f)?.let { m ->
            val prefix = keyOf(m.groupValues[1])
            if (prefix.isNotEmpty()) {
                val slot = m.groupValues[2].let { if (it.all(Char::isDigit)) stripZeros(it) else it }
                return "$prefix#$slot" to m.groupValues[3].trim().ifEmpty { null }
            }
        }
        SLOT_B.matchEntire(f)?.let { m ->
            val stable = keyOf(m.groupValues[1])
            if (stable.isNotEmpty()) return "$stable#" to m.groupValues[2].trim().ifEmpty { null }
        }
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
