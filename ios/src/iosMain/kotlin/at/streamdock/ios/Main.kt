package at.streamdock.ios

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.ExperimentalComposeApi
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.AccessibilitySyncOptions
import androidx.compose.ui.window.ComposeUIViewController
import at.streamdock.app.data.Repository
import at.streamdock.app.data.Settings
import at.streamdock.app.ui.AppViewModel
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.compose.setSingletonImageLoaderFactory
import coil3.network.ktor3.KtorNetworkFetcherFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIDevice
import platform.UIKit.UIViewController

/** Wird einmal pro App-Start angelegt (die Oberfläche kann neu erzeugt werden, die Logik bleibt). */
internal object IosApp {
    val dir: String by lazy { IosFiles.appDir() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    val vm: AppViewModel by lazy {
        val settings = Settings(UserDefaultsKv(), deviceName())
        val repo = Repository(dir, settings)
        IosPlayer.positions = repo.positions
        IosPlayer.recents = repo.recents
        val platform = IosPlatform(dir, settings)
        if (IosShots.active) platform.clearCrash()
        AppViewModel(scope, repo, platform).also { vm ->
            val center = NSNotificationCenter.defaultCenter
            center.addObserverForName(UIApplicationDidBecomeActiveNotification, null, NSOperationQueue.mainQueue) { _ -> vm.onForeground(); IosPlayer.onForeground() }
            center.addObserverForName(UIApplicationDidEnterBackgroundNotification, null, NSOperationQueue.mainQueue) { _ -> vm.onBackground(); IosPlayer.onBackground() }
            if (IosShots.active) vm.startDemo()
            IosShots.xtream?.let { (url, user, pass) ->
                if (vm.state.value.playlists.none { it.server == url }) vm.savePlaylist(
                    at.streamdock.app.data.PlaylistConfig(
                        id = "testanbieter", name = "Testanbieter", type = at.streamdock.app.data.PlaylistConfig.Type.XTREAM,
                        server = url, username = user, password = pass,
                    ),
                )
            }
            if (IosShots.refresh) vm.load(force = true)
            IosShots.login?.let { (url, user, pass) ->
                if (vm.state.value.account == null) vm.login(url, user, pass) { e -> if (e != null) vm.showError(e) else vm.chooseSettingsSync("off") }
            }
        }
    }

    private fun deviceName(): String {
        val d = UIDevice.currentDevice
        return "${d.model} – ${d.name}".take(60)
    }
}

/** Einstieg für SwiftUI (iosApp/StreamDockApp.swift). */
@Suppress("FunctionName", "unused")
@OptIn(ExperimentalComposeApi::class, ExperimentalComposeUiApi::class)
fun MainViewController(): UIViewController = ComposeUIViewController(
    configure = { if (IosShots.uiTest) accessibilitySyncOptions = AccessibilitySyncOptions.Always(debugLogger = null) },
) {
    App()
}

@Composable
private fun App() {
    setSingletonImageLoaderFactory { ctx: PlatformContext ->
        ImageLoader.Builder(ctx).components { add(KtorNetworkFetcherFactory()) }.build()
    }
    val vm = remember { IosApp.vm }
    StreamDockTheme { IosRoot(vm) }
}
