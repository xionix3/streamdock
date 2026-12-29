package at.streamdock.app

import android.content.Intent
import android.graphics.PixelFormat
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import at.streamdock.app.player.Playback
import at.streamdock.app.player.PlayerPrefs
import at.streamdock.app.reminders.Reminders
import at.streamdock.app.ui.AppRoot
import at.streamdock.app.ui.AppViewModel
import at.streamdock.app.ui.StreamDockTheme

class MainActivity : ComponentActivity() {

    private val vm: AppViewModel get() = (application as StreamDockApp).vm

    override fun onCreate(savedInstanceState: Bundle?) {
        // Die App ist immer dunkel: helle Uhr/Akku-Symbole, auch wenn das Handy auf „hell“ steht (sonst schwarz auf schwarz)
        val dark = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = dark, navigationBarStyle = dark)
        super.onCreate(savedInstanceState)
        // Fürs kleine Bild (SurfaceView): Sonst stellt Android das Fenster erst beim ersten Einblenden um, und es wird kurz schwarz
        window.setFormat(PixelFormat.TRANSLUCENT)
        // Von Android wieder aufgebaut oder aus „Letzte Apps“ geholt: Dann steckt hier noch die Absicht von damals. Der Sender
        // einer längst erledigten Erinnerung startete sonst noch einmal, ebenso die Frage nach einem übernommenen Gerät.
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) {
            handleShotIntent(intent)
            handlePlayIntent(intent)
            handlePairIntent(intent)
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
        // App verlassen (nicht in den Player gewechselt), während das kleine Bild läuft: ohne Ton im Hintergrund beenden
        if (Playback.mini && !Playback.opening && !isChangingConfigurations && !PlayerPrefs.backgroundAllowed(this)) Playback.stop(this)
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
        intent.getIntExtra("sd_sleep", 0).takeIf { it > 0 }?.let { Playback.sleep.startSeconds(it.toLong()) }         // Einschlaf-Timer in Sekunden
        intent.getStringExtra("sd_query")?.let { at.streamdock.app.ui.ShotControl.query.value = it }
        intent.getStringExtra("sd_screen")?.let { name ->
            vm.dismissNotice()
            at.streamdock.app.ui.ShotControl.screen.value = runCatching { at.streamdock.app.ui.Screen.valueOf(name) }.getOrNull()
        }
        intent.removeExtra("sd_xtream")
        if (intent.hasExtra("sd_hold")) Playback.holdControls = intent.getBooleanExtra("sd_hold", false)
        intent.removeExtra("sd_refresh")
        intent.removeExtra("sd_sleep")
        intent.removeExtra("sd_hold")
        intent.removeExtra("sd_demo")
        intent.removeExtra("sd_query")
        intent.removeExtra("sd_screen")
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
