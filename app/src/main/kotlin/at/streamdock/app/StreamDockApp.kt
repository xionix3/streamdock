package at.streamdock.app

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.memory.MemoryCache
import at.streamdock.app.data.CrashLog
import at.streamdock.app.data.Repository
import at.streamdock.app.reminders.Reminders

class StreamDockApp : Application(), ImageLoaderFactory {
    lateinit var repo: Repository
        private set

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        repo = androidRepository(this)
        Reminders.createChannel(this)
        registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) { visibleActivities++ }
            override fun onActivityStopped(a: Activity) { visibleActivities = (visibleActivities - 1).coerceAtLeast(0) }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }

    /**
     * Bilder (Senderlogos, Filmplakate): bis Android 7 liegen Bitmaps im Java-Speicher – dort den Zwischenspeicher
     * klein halten (10 % statt 25 %), damit er großen Senderlisten auf billigen TV-Boxen nicht den Platz nimmt.
     */
    override fun newImageLoader(): ImageLoader {
        val b = ImageLoader.Builder(this)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) b.memoryCache { MemoryCache.Builder(this).maxSizePercent(0.10).build() }
        return b.build()
    }

    companion object {
        /** Ist gerade ein Fenster der App sichtbar? (Umschalt-Erinnerungen erledigt dann die App selbst) */
        @Volatile var visibleActivities = 0
    }
}
