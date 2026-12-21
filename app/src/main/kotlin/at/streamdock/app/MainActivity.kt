package at.streamdock.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import at.streamdock.app.data.PlayItem
import at.streamdock.app.data.PlaybackQueue
import at.streamdock.app.data.PlayerActions
import at.streamdock.app.reminders.Reminders
import at.streamdock.app.ui.AppRoot
import at.streamdock.app.ui.AppViewModel
import at.streamdock.app.ui.StreamDockTheme
import at.streamdock.app.ui.editableGroups

class MainActivity : ComponentActivity() {

    private val holder: MainViewModel by viewModels()
    private val vm: AppViewModel get() = holder.vm

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        handleShotIntent(intent)
        handlePlayIntent(intent)
        handlePairIntent(intent)
        // Der Player (eigenes Fenster) kann so Sender zu Favoriten hinzufügen
        PlaybackQueue.actions = object : PlayerActions {
            override fun favoriteGroups(): List<String> = vm.state.value.editableGroups()
            override fun addToFavorites(item: PlayItem, group: String): String = vm.addPlayingToFavorites(item, group)
        }
        setContent {
            StreamDockTheme {
                AppRoot(vm)
            }
        }
    }

    /** Wieder vorne (z. B. nach dem Entsperren): Favoriten anderer Geräte holen bzw. eigene hochladen. */
    override fun onStart() {
        super.onStart()
        vm.onForeground()
    }

    override fun onStop() {
        super.onStop()
        vm.onBackground()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShotIntent(intent)
        handlePlayIntent(intent)
        handlePairIntent(intent)
    }

    /** Nur Debug-Build: Demo starten und Bereich wählen, für automatische Store-Bilder (adb am Emulator). */
    private fun handleShotIntent(intent: Intent?) {
        if (!BuildConfig.DEBUG || intent == null) return
        if (intent.getBooleanExtra("sd_demo", false) && vm.state.value.playlists.isEmpty()) vm.startDemo()
        // Test am Emulator: Xtream-Anbieter „Adresse|Benutzer|Passwort“ eintragen bzw. Senderliste neu laden
        intent.getStringExtra("sd_xtream")?.split('|')?.takeIf { it.size == 3 }?.let { (url, user, pass) ->
            if (vm.state.value.playlists.none { it.server == url }) vm.savePlaylist(
                at.streamdock.app.data.PlaylistConfig(
                    id = "testanbieter", name = "Testanbieter", type = at.streamdock.app.data.PlaylistConfig.Type.XTREAM,
                    server = url, username = user, password = pass,
                ),
            )
        }
        if (intent.getBooleanExtra("sd_refresh", false)) vm.load(force = true)
        intent.getStringExtra("sd_query")?.let { at.streamdock.app.ui.ShotControl.query.value = it }
        intent.getStringExtra("sd_screen")?.let { name ->
            vm.dismissNotice()
            at.streamdock.app.ui.ShotControl.screen.value = runCatching { at.streamdock.app.ui.Screen.valueOf(name) }.getOrNull()
        }
        // Speicher-Probe (nur Test am Emulator): eine Operation 300.000-mal, danach misst das Skript den Speicher
        intent.getStringExtra("sd_probe")?.let { kind -> memProbe(kind) }
        intent.removeExtra("sd_probe")
        intent.removeExtra("sd_xtream")
        intent.removeExtra("sd_refresh")
        intent.removeExtra("sd_demo")
        intent.removeExtra("sd_query")
        intent.removeExtra("sd_screen")
    }

    private fun memProbe(kind: String) {
        Thread {
            val sup = arrayOf("ᴴᴰ", "ᴿᴬᵂ", "ᵁᴴᴰ ³⁸⁴⁰ᴾ", "HD", "")
            val nonAlnum = Regex("[^a-z0-9+]+")
            val letterDigit = Regex("(?<=[a-z])(?=[0-9])|(?<=[0-9])(?=[a-z])")
            var sink = 0L
            for (i in 0 until 300_000) {
                val name = "DE: SKY SPORT ${i % 997} ${sup[i % sup.size]} | Bundesliga ${i % 17} vs ${i % 23} @ Dec ${i % 30} 18:30 :Sportsnet+  ${i % 99}"
                sink += when (kind) {
                    "regex" -> nonAlnum.split(name.lowercase()).size + letterDigit.replace(name.lowercase(), " ").length
                    "nfkd" -> java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFKD).length
                    "lower" -> name.lowercase().length
                    "norm" -> at.streamdock.core.NameNormalizer.normalize(name).key.length
                    "slot" -> (at.streamdock.core.NameNormalizer.detectSlot(name).first?.length ?: 0)
                    else -> 0
                }
            }
            android.util.Log.i("SdProbe", "PROBE DONE $kind $sink")
        }.start()
    }

    /** streamdock://pair?u=<Adresse des neuen Geräts> – von dessen Seite (Handy-Kamera → „Mit der StreamDock-App übernehmen“). */
    private fun handlePairIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme != "streamdock" || data.host != "pair") return
        vm.requestPair(data.getQueryParameter("u"))
        intent.data = null
    }

    /** Aus einer Erinnerung geöffnet: Sender abspielen, sobald die Senderliste geladen ist. */
    private fun handlePlayIntent(intent: Intent?) {
        val stream = intent?.getStringExtra(Reminders.EXTRA_STREAM) ?: return
        vm.requestPlay(intent.getStringExtra(Reminders.EXTRA_SOURCE), stream)
        intent.removeExtra(Reminders.EXTRA_STREAM)
    }
}
