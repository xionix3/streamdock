package at.streamdock.core

/**
 * Erkennt die Sprache eines Films/einer Serie an Kategorie oder Titel-Präfix
 * ("DE | Action", "|EN| Drama", "Deutsche Filme", "TR: Film …").
 * Liefert einen Code (de, en, tr, …) oder null, wenn nichts erkennbar ist.
 */
object Languages {

    /** Anzeige-Namen für die Auswahl in der App (Reihenfolge = Reihenfolge in der Auswahl). */
    val NAMES = linkedMapOf(
        "de" to "Deutsch", "en" to "Englisch", "tr" to "Türkisch", "exyu" to "Ex-YU / Balkan", "fr" to "Französisch",
        "it" to "Italienisch", "es" to "Spanisch", "pl" to "Polnisch", "nl" to "Niederländisch", "pt" to "Portugiesisch",
        "ar" to "Arabisch", "ru" to "Russisch", "ro" to "Rumänisch", "hu" to "Ungarisch", "cs" to "Tschechisch",
        "el" to "Griechisch", "sq" to "Albanisch", "nordic" to "Skandinavisch", "hi" to "Indisch",
    )

    /** Eindeutige Wörter – zählen überall in der Kategorie. */
    private val WORDS = mapOf(
        "german" to "de", "deutsch" to "de", "deutsche" to "de", "deutscher" to "de", "germany" to "de", "deutschland" to "de",
        "austria" to "de", "osterreich" to "de", "oesterreich" to "de",
        "english" to "en", "usa" to "en", "british" to "en",
        "turkish" to "tr", "turk" to "tr", "turkce" to "tr", "turkiye" to "tr",
        "french" to "fr", "francais" to "fr", "france" to "fr",
        "italian" to "it", "italiano" to "it", "italia" to "it",
        "spanish" to "es", "espanol" to "es", "latino" to "es",
        "polish" to "pl", "polski" to "pl", "polska" to "pl",
        "dutch" to "nl", "nederlands" to "nl",
        "portuguese" to "pt", "portugues" to "pt", "brasil" to "pt", "brazil" to "pt",
        "arabic" to "ar", "arab" to "ar",
        "russian" to "ru", "russia" to "ru",
        "romanian" to "ro", "romania" to "ro",
        "hungarian" to "hu", "magyar" to "hu",
        "czech" to "cs", "cesky" to "cs",
        "greek" to "el", "greece" to "el",
        "albanian" to "sq", "shqip" to "sq",
        "exyu" to "exyu", "balkan" to "exyu", "yugoslavia" to "exyu", "croatian" to "exyu", "serbian" to "exyu", "bosnian" to "exyu",
        "swedish" to "nordic", "danish" to "nordic", "norwegian" to "nordic", "finnish" to "nordic", "nordic" to "nordic", "scandinavian" to "nordic",
        "hindi" to "hi", "bollywood" to "hi", "indian" to "hi",
    )

    /** Kurzcodes – nur am Anfang/Ende der Kategorie oder als Titel-Präfix mit Trennzeichen (sonst Verwechslung mit Wörtern wie "it", "no"). */
    private val CODES = mapOf(
        "de" to "de", "ger" to "de", "deu" to "de", "dt" to "de", "at" to "de", "ch" to "de",
        "en" to "en", "eng" to "en", "uk" to "en", "us" to "en", "gb" to "en",
        "tr" to "tr", "tur" to "tr",
        "fr" to "fr", "fra" to "fr", "fre" to "fr",
        "it" to "it", "ita" to "it",
        "es" to "es", "esp" to "es", "spa" to "es",
        "pl" to "pl", "pol" to "pl",
        "nl" to "nl", "nld" to "nl",
        "pt" to "pt", "por" to "pt", "br" to "pt",
        "ar" to "ar", "ara" to "ar",
        "ru" to "ru", "rus" to "ru",
        "ro" to "ro", "rom" to "ro",
        "hu" to "hu", "hun" to "hu",
        "cz" to "cs", "cs" to "cs",
        "gr" to "el",
        "al" to "sq", "alb" to "sq",
        "yu" to "exyu", "hr" to "exyu", "rs" to "exyu", "ba" to "exyu", "srb" to "exyu",
        "se" to "nordic", "dk" to "nordic", "no" to "nordic", "fi" to "nordic", "swe" to "nordic",
        "in" to "hi", "ind" to "hi",
    )

    private val PREFIX = Regex("^\\s*[\\[(|]?\\s*([a-z]{2,3})\\s*[\\])|:\\-–]")

    fun detect(categoryName: String?, title: String): String? {
        if (categoryName != null) {
            val t = NameNormalizer.rawTokens(categoryName)
            t.firstNotNullOfOrNull { WORDS[it] }?.let { return it }
            // zusammengesetzt geschrieben: "EX-YU" -> "exyu"
            (0 until t.size - 1).firstNotNullOfOrNull { WORDS[t[it] + t[it + 1]] }?.let { return it }
            if (t.isNotEmpty()) {
                CODES[t.first()]?.let { return it }
                if (t.size > 1) CODES[t.last()]?.let { return it }
            }
            // "DE-Filme", "EN_Movies": Präfix direkt im (nicht zerlegten) Kategorienamen
            PREFIX.find(NameNormalizer.fold(categoryName))?.let { m -> CODES[m.groupValues[1]]?.let { return it } }
        }
        PREFIX.find(NameNormalizer.fold(title))?.let { m -> CODES[m.groupValues[1]]?.let { return it } }
        return null
    }
}
