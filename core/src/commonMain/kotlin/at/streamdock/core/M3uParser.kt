package at.streamdock.core

/** Liest M3U/M3U8-Playlists (#EXTM3U mit tvg-id, tvg-logo, group-title …). */
object M3uParser {

    private val ATTR = Rx("([A-Za-z0-9_-]+)=\"([^\"]*)\"")

    fun parse(lines: Sequence<String>): List<Channel> {
        val out = ArrayList<Channel>()
        val strings = Interner()   // Gruppen wiederholen sich tausendfach
        var pendingInfo: String? = null
        var pendingGroup: String? = null
        /** Angaben zu gespeicherten Sendungen im Kopf der Liste – gelten für alle Sender, die nichts anderes sagen. */
        var common = emptyMap<String, String>()
        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXTM3U", ignoreCase = true) -> common = attributes(line).filterKeys { it.startsWith("catchup") }
                line.startsWith("#EXTINF", ignoreCase = true) -> pendingInfo = line
                line.startsWith("#EXTGRP:", ignoreCase = true) -> pendingGroup = line.substring(8).trim()
                line.startsWith("#") -> {}
                pendingInfo != null -> {
                    out += toChannel(pendingInfo, pendingGroup, line, out.size, strings, common)
                    pendingInfo = null; pendingGroup = null
                }
            }
        }
        return out
    }

    fun parse(text: String): List<Channel> = parse(text.lineSequence())

    private fun attributes(line: String) = HashMap<String, String>().also { ATTR.forEachMatch(line) { g -> it[g[1].lowercase()] = g[2] } }

    private fun toChannel(info: String, extGrp: String?, url: String, index: Int, strings: Interner, common: Map<String, String>): Channel {
        val attrs = attributes(info)
        // Name = Text nach dem ersten Komma AUSSERHALB von Anführungszeichen (Titel darf Kommas enthalten)
        var inQuote = false
        var comma = -1
        for ((i, ch) in info.withIndex()) {
            if (ch == '"') inQuote = !inQuote
            else if (ch == ',' && !inQuote) { comma = i; break }
        }
        val title = (if (comma >= 0) info.substring(comma + 1) else "").trim().take(300)
        val name = title.ifEmpty { attrs["tvg-name"].orEmpty() }.ifEmpty { "Kanal ${index + 1}" }
        val kind = when {
            url.contains("/movie/") -> MediaKind.MOVIE
            url.contains("/series/") -> MediaKind.SERIES
            else -> MediaKind.LIVE
        }
        val group = strings.ofOrNull(attrs["group-title"]?.takeIf { it.isNotBlank() } ?: extGrp)
        val (days, how) =
            if (kind != MediaKind.LIVE || common.isEmpty() && attrs.keys.none { it.startsWith("catchup") }) 0 to null
            else Catchup.read(common + attrs + listOfNotNull((attrs["catchup-days"] ?: attrs["tvg-rec"])?.let { "catchup-days" to it }))
        return Channel(
            streamId = streamIdFromUrl(url) ?: "m3u-$index",
            name = name,
            kind = kind,
            categoryId = group,
            categoryName = group,
            epgId = attrs["tvg-id"]?.takeIf { it.isNotBlank() },
            logo = attrs["tvg-logo"]?.takeIf { it.isNotBlank() },
            number = attrs["tvg-chno"]?.toIntOrNull(),
            url = url,
            archive = days,
            catchup = strings.ofOrNull(how.takeIf { days > 0 }),
        )
    }

    /** Xtream-URLs: http://host/live/user/pass/12345.ts -> "12345". */
    fun streamIdFromUrl(url: String): String? {
        val last = url.substringBefore('?').trimEnd('/').substringAfterLast('/')
        val id = last.substringBefore('.')
        return id.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
    }
}
