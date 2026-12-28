package at.streamdock.app

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.os.Build
import android.os.Bundle
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.memory.MemoryCache
import at.streamdock.app.data.CrashLog
import at.streamdock.app.data.PlayItem
import at.streamdock.app.data.PlaybackQueue
import at.streamdock.app.data.PlayerActions
import at.streamdock.app.data.Repository
import at.streamdock.app.reminders.Reminders
import at.streamdock.app.ui.AppViewModel
import at.streamdock.app.ui.editableGroups
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient

class StreamDockApp : Application(), ImageLoaderFactory {
    lateinit var repo: Repository
        private set
    /** Nur bis Android 7.0, siehe [OldAndroidTls]. */
    private var pictures: OkHttpClient? = null

    /**
     * Die App-Logik gehört zum Prozess, nicht zum Hauptfenster: Wird der Speicher knapp, baut Android das Hauptfenster ab,
     * während der Player läuft. Mit ihm war bisher auch die Logik weg – „zu Favoriten“ im Vollbild meldete dann Erfolg,
     * gespeichert wurde nichts, und beim Zurückgehen lud die ganze Senderliste neu.
     */
    val vm: AppViewModel by lazy(LazyThreadSafetyMode.NONE) {
        AppViewModel(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), repo, AndroidPlatform(this)).also { vm ->
            // Der Player (eigenes Fenster) kann so Sender zu Favoriten hinzufügen
            PlaybackQueue.actions = object : PlayerActions {
                override fun nowOn(item: PlayItem): String? = vm.nowOn(item)
                override fun favoriteGroups(): List<String> = vm.state.value.editableGroups()
                override fun addToFavorites(item: PlayItem, group: String): String = vm.addPlayingToFavorites(item, group)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        repo = androidRepository(this, OldAndroidTls.http(this) { pictures = it })
        Reminders.createChannel(this)
        registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) { visibleActivities++ }
            override fun onActivityStopped(a: Activity) { visibleActivities = (visibleActivities - 1).coerceAtLeast(0) }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityResumed(a: Activity) { frontActivities++ }
            override fun onActivityPaused(a: Activity) { frontActivities = (frontActivities - 1).coerceAtLeast(0) }
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }

    /**
     * Bilder (Senderlogos, Filmplakate): bis Android 7 liegen Bitmaps im Java-Speicher – dort den Zwischenspeicher
     * klein halten (10 % statt 25 %), damit er großen Senderlisten auf billigen TV-Boxen nicht den Platz nimmt.
     * Ab Android 8 liegen sie im Grafikspeicher. Auf Sticks mit 2 GB teilen sich den App, 4K-Decoder und Oberfläche (dort
     * war er schon einmal aus: EGL_BAD_ALLOC) – 32 MB statt rund 77 MB reichen für gut hundert Plakate.
     */
    override fun newImageLoader(): ImageLoader {
        val b = ImageLoader.Builder(this)
        pictures?.let { b.okHttpClient(it) }
        val ram = ActivityManager.MemoryInfo().also { (getSystemService(ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(it) }.totalMem
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) b.memoryCache { MemoryCache.Builder(this).maxSizePercent(0.10).build() }
        else if (ram in 1 until 3_000_000_000L) b.memoryCache { MemoryCache.Builder(this).maxSizeBytes(32 * 1024 * 1024).build() }
        return b.build()
    }

    companion object {
        /** Ist gerade ein Fenster der App sichtbar? (Umschalt-Erinnerungen erledigt dann die App selbst) */
        @Volatile var visibleActivities = 0
        /** Liegt eines ganz vorne? (nicht nur als kleines Fenster über einer anderen App) */
        @Volatile var frontActivities = 0
    }
}
