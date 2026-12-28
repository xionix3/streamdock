package at.streamdock.app

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import at.streamdock.app.data.CrashLog
import at.streamdock.app.data.KeyValueStore
import at.streamdock.app.data.PlayItem
import at.streamdock.app.data.PlaybackQueue
import at.streamdock.app.data.PlaylistConfig
import at.streamdock.app.data.Repository
import at.streamdock.app.data.Settings
import at.streamdock.app.player.PlayerActivity
import at.streamdock.app.reminders.Reminder
import at.streamdock.app.reminders.Reminders
import at.streamdock.app.ui.AppViewModel
import at.streamdock.app.ui.Platform

/** SharedPreferences als Speicher für die gemeinsamen Einstellungen. */
class AndroidKv(private val p: SharedPreferences) : KeyValueStore {
    override fun getString(key: String, def: String?): String? = p.getString(key, def)
    override fun putString(key: String, value: String?) = p.edit().putString(key, value).apply()
    override fun getStringSet(key: String): Set<String>? = p.getStringSet(key, null)
    override fun putStringSet(key: String, value: Set<String>) = p.edit().putStringSet(key, HashSet(value)).apply()
    override fun getInt(key: String, def: Int): Int = p.getInt(key, def)
    override fun putInt(key: String, value: Int) = p.edit().putInt(key, value).apply()
    override fun getLong(key: String, def: Long): Long = p.getLong(key, def)
    override fun putLong(key: String, value: Long) = p.edit().putLong(key, value).apply()
    override fun getBoolean(key: String, def: Boolean): Boolean = p.getBoolean(key, def)
    override fun putBoolean(key: String, value: Boolean) = p.edit().putBoolean(key, value).apply()
    override fun clear() = p.edit().clear().apply()
}

fun androidRepository(ctx: Context): Repository {
    val prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    val device = listOf(Build.MANUFACTURER, Build.MODEL).joinToString(" ").trim().take(60)
    return Repository(ctx.filesDir.path, Settings(AndroidKv(prefs), device))
}

class AndroidPlatform(private val app: Application) : Platform {
    override val versionName: String get() = BuildConfig.VERSION_NAME
    override fun writeCrash(title: String, e: Throwable) = CrashLog.write(app, title, e)
    override fun readCrash(): String? = CrashLog.read(app)
    override fun clearCrash() = CrashLog.clear(app)
    override fun addReminder(r: Reminder) = Reminders.add(app, r)
    override fun removeReminder(id: String) = Reminders.remove(app, id)
    override fun upcomingReminders(): List<Reminder> = Reminders.upcoming(app)

    // ------------------------------------------------ App-Updates über den eigenen Server
    // Play-Variante: keine eigenen Updates (null), die kommen über Google Play
    override val updatePlatform: String? get() = if (UpdateInstaller.SUPPORTED) "android" else null
    override val buildNumber: Int get() = BuildConfig.VERSION_CODE
    override fun updateFile(build: Int): String = java.io.File(app.cacheDir, "updates/StreamDock-$build.apk").path

    override fun installUpdate(file: String): String? = UpdateInstaller.installApk(app, java.io.File(file))
    override val store: String? get() = if (UpdateInstaller.SUPPORTED) null else "Google Play"

    /** Läuft das kleine Bild und ist der Speicher knapp (TV-Sticks), bleibt es dabei – sonst könnte die Wiedergabe abreißen. */
    override val canRefresh: Boolean
        get() {
            val rt = Runtime.getRuntime()
            val free = rt.maxMemory() - (rt.totalMemory() - rt.freeMemory())
            return at.streamdock.app.player.Playback.player == null || free > 170L * 1024 * 1024
        }

    override fun startPlayer(items: List<PlayItem>, index: Int, playlists: Map<String, PlaylistConfig>) {
        // Läuft genau dieser Sender schon im kleinen Bild: nur groß machen, nicht neu verbinden (außer er ist gestört)
        val same = at.streamdock.app.player.Playback.mini && at.streamdock.app.player.Playback.healthy() &&
            items.getOrNull(index)?.let { it.url == at.streamdock.app.player.Playback.current()?.url } == true
        PlaybackQueue.items = items
        PlaybackQueue.index = index
        PlaybackQueue.playlists = playlists
        at.streamdock.app.player.Playback.opening = true
        app.startActivity(
            Intent(app, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(PlayerActivity.EXTRA_RESUME, same),
        )
    }
}

/** Hält die gemeinsame App-Logik über Bildschirmdrehungen hinweg. */
class MainViewModel(app: Application) : AndroidViewModel(app) {
    val vm = AppViewModel(viewModelScope, (app as StreamDockApp).repo, AndroidPlatform(app))
}
