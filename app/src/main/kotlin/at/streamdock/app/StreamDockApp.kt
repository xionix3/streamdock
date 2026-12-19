package at.streamdock.app

import android.app.Activity
import android.app.Application
import android.os.Bundle
import at.streamdock.app.data.CrashLog
import at.streamdock.app.data.Repository
import at.streamdock.app.reminders.Reminders

class StreamDockApp : Application() {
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

    companion object {
        /** Ist gerade ein Fenster der App sichtbar? (Umschalt-Erinnerungen erledigt dann die App selbst) */
        @Volatile var visibleActivities = 0
    }
}
