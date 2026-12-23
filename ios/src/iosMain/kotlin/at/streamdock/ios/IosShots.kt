package at.streamdock.ios

import platform.Foundation.NSUserDefaults

/**
 * Store-Bilder im Simulator (.github/workflows/store-bilder.yml): Start mit
 * `-sdShotScreen favorites|guide|live|movies|series|search|settings` [-sdShotQuery sport]
 * öffnet die Demo und gleich diesen Bereich. Startargumente landen in NSUserDefaults.
 */
internal object IosShots {
    private val d = NSUserDefaults.standardUserDefaults
    val screen: Screen? = d.stringForKey("sdShotScreen")?.let { n ->
        when (n.lowercase()) {
            "favorites" -> Screen.FAVORITES
            "live" -> Screen.LIVE
            "guide" -> Screen.GUIDE
            "movies" -> Screen.MOVIES
            "series" -> Screen.SERIES
            "search" -> Screen.SEARCH
            "settings" -> Screen.SETTINGS
            else -> null
        }
    }
    val query: String? = d.stringForKey("sdShotQuery")?.takeIf { it.isNotBlank() }
    /** CI-Prüfung im Simulator (`-sdShotPlay YES`): gleich den ersten Demo-Sender im Player starten. */
    val play: Boolean = d.boolForKey("sdShotPlay")
    val active: Boolean get() = screen != null

    /** UI-Test (Review-Video, `-sdUiTest YES`): Bedienungshilfen-Baum immer aufbauen, damit XCTest die Elemente findet. */
    val uiTest: Boolean = d.boolForKey("sdUiTest")

    /** Speichertest im Simulator (.github/workflows/ios-memtest.yml): `-sdXtream "url|user|pass"` trägt einen Anbieter ein
     *  (wie sd_xtream auf Android), `-sdRefresh YES` lädt die Senderliste neu. */
    val xtream: List<String>? = d.stringForKey("sdXtream")?.split('|')?.takeIf { it.size == 3 }
    val refresh: Boolean = d.boolForKey("sdRefresh")
}
