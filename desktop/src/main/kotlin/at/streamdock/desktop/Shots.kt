package at.streamdock.desktop

import at.streamdock.app.ui.AppViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import java.awt.Rectangle
import java.awt.Robot
import java.io.File
import javax.imageio.ImageIO

/**
 * Store-Bilder der Desktop-App (CI unter Xvfb, siehe .github/workflows/store-bilder.yml):
 *   STREAMDOCK_SHOTS=<Zielordner>  -> Demo starten, Bereiche nacheinander öffnen, Fenster fotografieren, beenden.
 */
object Shots {
    val dir: File? = System.getenv("STREAMDOCK_SHOTS")?.takeIf { it.isNotBlank() }?.let { File(it) }
    val active: Boolean get() = dir != null
    /** Dateinamen-Anfang (z. B. „mac“ für den Mac App Store). */
    val prefix: String = System.getenv("STREAMDOCK_SHOTS_PREFIX")?.takeIf { it.isNotBlank() } ?: "desktop"
    /** Fenstergröße, z. B. 1440x900 (Mac App Store). */
    val size: Pair<Int, Int> = System.getenv("STREAMDOCK_SHOTS_SIZE")?.split("x")?.mapNotNull { it.trim().toIntOrNull() }
        ?.takeIf { it.size == 2 }?.let { it[0] to it[1] } ?: (1920 to 1080)
    val screen = MutableStateFlow<Screen?>(null)
    val query = MutableStateFlow<String?>(null)

    suspend fun run(vm: AppViewModel, window: java.awt.Window, exit: () -> Unit) {
        val out = dir ?: return
        out.mkdirs()
        vm.startDemo()
        delay(15_000)
        val steps = listOf(
            Triple(Screen.FAVORITES, null, "1-favoriten"),
            Triple(Screen.GUIDE, null, "2-programm"),
            Triple(Screen.LIVE, null, "3-live"),
            Triple(Screen.MOVIES, null, "4-filme"),
            Triple(Screen.SEARCH, "sport", "5-suche"),
            Triple(Screen.SETTINGS, null, "6-einstellungen"),
        )
        val robot = Robot()
        for ((s, q, name) in steps) {
            vm.dismissNotice()
            query.value = q
            screen.value = s
            delay(4_000)
            val b = window.bounds
            val img = robot.createScreenCapture(Rectangle(b.x, b.y, b.width, b.height))
            ImageIO.write(img, "png", File(out, "$prefix-$name.png"))
            println("Bild: $prefix-$name.png (${b.width}×${b.height})")
        }
        exit()
    }
}
