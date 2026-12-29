package at.streamdock.core

/** Liest M3U/M3U8-Playlists (#EXTM3U mit tvg-id, tvg-logo, group-title …). */
object M3uParser {

    private val ATTR = Rx("([A-Za-z0-9_-]+)=\"([^\"]*)\"")

    fun parse(lines: Sequence<String>): List<Channel> {
        val out = ArrayList<Channel>()
        val strings = Interner()   // Gruppen wiederholen sich tausendfach
        var pendingInfo: String? = null
        var pendingGroup: String? = null
        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXTINF", ignoreCase = true) -> pendingInfo = line
                line.startsWith("#EXTGRP:", ignoreCase = true) -> pendingGroup = line.substring(8).trim()
                line.startsWith("#") -> {}
                pendingInfo != null -> {
                    out += toChannel(pendingInfo, pendingGroup, line, out.size, strings)
                    pendingInfo = null; pendingGroup = null
                }
            }
        }
        return out
    }

    fun parse(text: String): List<Channel> = parse(text.lineSequence())

    private fun toChannel(info: String, extGrp: String?, url: String, index: Int, strings: Interner): Channel {
        val attrs = HashMap<String, String>()
        ATTR.forEachMatch(info) { g -> attrs[g[1].lowercase()] = g[2] }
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
        )
    }

    /** Xtream-URLs: http://host/live/user/pass/12345.ts -> "12345". */
    fun streamIdFromUrl(url: String): String? {
        val last = url.substringBefore('?').trimEnd('/').substringAfterLast('/')
        val id = last.substringBefore('.')
        return id.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
    }
}
