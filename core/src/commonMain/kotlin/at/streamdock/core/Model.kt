package at.streamdock.core

enum class MediaKind { LIVE, MOVIE, SERIES }

enum class Quality(val rank: Int) { UNKNOWN(0), SD(1), HD(2), FHD(3), UHD(4) }

/** Ein Eintrag aus der Senderliste des Anbieters (Xtream oder M3U). */
data class Channel(
    val streamId: String,
    val name: String,
    val kind: MediaKind = MediaKind.LIVE,
    val categoryId: String? = null,
    val categoryName: String? = null,
    val epgId: String? = null,
    val logo: String? = null,
    val number: Int? = null,
    /** Nur bei M3U gesetzt; bei Xtream wird die URL aus Server/User/Passwort gebaut. */
    val url: String? = null,
    /** Dateiendung bei Filmen/Episoden (mkv, mp4 …). */
    val extension: String? = null,
    /** Kennung der Quelle (Anbieter), wenn mehrere gleichzeitig geladen sind. */
    val source: String? = null,
    /** So viele Tage zurück hat der Anbieter die Sendungen dieses Senders gespeichert (0 = gar nicht). */
    val archive: Int = 0,
    /** Nur M3U: wie man an die gespeicherten Sendungen kommt (siehe [Catchup]). */
    val catchup: String? = null,
) {
    /** Eindeutig über alle Quellen hinweg. */
    val uid: String get() = if (source == null) streamId else "$source|$streamId"
}

/** Kanal plus vorberechnete Vergleichsdaten. */
data class IndexedChannel(
    val channel: Channel,
    val norm: NormalizedName,
    val categoryKey: String?,
)

/**
 * Ein Favorit merkt sich NICHT nur die Stream-ID, sondern mehrere Merkmale.
 * [anchorKey] bleibt für immer gleich (kein schleichendes Abdriften durch Fuzzy-Treffer),
 * nur [lastStreamId] wird bei jeder Aktualisierung nachgeführt.
 */
data class Favorite(
    val id: String,
    val kind: MediaKind,
    val label: String,
    val anchorKey: String,
    val slotKey: String?,
    val epgId: String?,
    val categoryKey: String?,
    val quality: Quality,
    val lastStreamId: String?,
    val position: Int = 0,
    val group: String = DEFAULT_GROUP,
    /** Gesetzt, wenn der Favorit aus einem Senderpaket (z. B. AT/DE) stammt. */
    val presetId: String? = null,
    /** Quelle der zuletzt zugeordneten Stream-ID. */
    val lastSource: String? = null,
) {
    companion object {
        const val DEFAULT_GROUP = "Favoriten"

        fun from(
            c: IndexedChannel, id: String, group: String = DEFAULT_GROUP, position: Int = 0,
            label: String = c.channel.name, presetId: String? = null,
        ) = Favorite(
            id = id,
            kind = c.channel.kind,
            label = label,
            anchorKey = c.norm.key,
            slotKey = c.norm.slotKey,
            epgId = c.channel.epgId?.takeIf { it.isNotBlank() },
            categoryKey = c.categoryKey,
            quality = c.norm.quality,
            lastStreamId = c.channel.streamId,
            position = position,
            group = group,
            presetId = presetId,
            lastSource = c.channel.source,
        )
    }
}

enum class MatchMethod(val certain: Boolean) {
    SAME_ID(true),          // Stream-ID existiert noch und Name passt
    SAME_KEY(true),         // gleicher bereinigter Name (z. B. HD -> FHD, "DE:" -> "|DE|")
    NAME(true),             // gleicher Name ohne Länderkürzel (z. B. in der Verwaltung als "ORF 1" angelegt)
    SLOT(true),             // Event-Kanal, gleicher Platz ("NFL | 01 - ...")
    EPG_ID(true),           // gleiche EPG-ID (tvg-id) und ähnlicher Name
    RENAMED_SAME_ID(false), // gleiche Stream-ID, Name hat sich leicht geändert
    FUZZY(false),           // ähnlicher Name – in der App als "bitte prüfen" markiert
    NONE(false),            // derzeit nicht im Angebot – Favorit bleibt trotzdem erhalten
}

data class Resolution(
    val favorite: Favorite,
    val channel: IndexedChannel?,
    val method: MatchMethod,
    val score: Double,
)

/** Selbstaktualisierende Liste: z. B. "alle NFL-Event-Kanäle" oder "alles mit 'Sky Sport'". */
data class SmartList(
    val id: String,
    val title: String,
    val query: String,
    val kinds: Set<MediaKind> = setOf(MediaKind.LIVE),
    val categoryKeys: Set<String> = emptySet(),
    val excludeQuery: String? = null,
)
