package at.streamdock.app.data

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import at.streamdock.app.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Hält Abstürze fest, damit sie beim nächsten Start angezeigt und (mit Konto) an den
 * eigenen Sync-Server geschickt werden können – dort sieht man sie in der Verwaltung.
 */
object CrashLog {

    private const val FILE = "crash-last.txt"

    fun install(ctx: Context) {
        val app = ctx.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching { write(app, "Absturz in Thread ${thread.name}", e) }
            previous?.uncaughtException(thread, e)
        }
        if (Build.VERSION.SDK_INT >= 30) runCatching { checkExitReasons(app) }
    }

    /**
     * Android 11+: Wurde die App zuletzt vom System beendet, während man sie benutzt hat (Speichermangel,
     * „App reagiert nicht“, Absturz im System-Code)? Das fängt kein Java-Fehlerbehandler – also hier nachtragen,
     * damit es wie ein Absturz beim eigenen Server landet.
     */
    @androidx.annotation.RequiresApi(30)
    private fun checkExitReasons(ctx: Context) {
        val prefs = ctx.getSharedPreferences("crashlog", Context.MODE_PRIVATE)
        val since = prefs.getLong("exitChecked", System.currentTimeMillis() - 24 * 3600_000L)
        val am = ctx.getSystemService(ActivityManager::class.java) ?: return
        val exits = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 8).filter { it.timestamp > since }
        prefs.edit().putLong("exitChecked", System.currentTimeMillis()).apply()
        val visible = ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
        val bad = exits.filter { e ->
            when (e.reason) {
                ApplicationExitInfo.REASON_ANR, ApplicationExitInfo.REASON_CRASH_NATIVE,
                ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> true
                // Speichermangel/Signal nur, wenn man die App gerade benutzt hat (im Hintergrund beendet ist normal)
                ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_SIGNALED,
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> e.importance <= visible
                else -> false
            }
        }.sortedByDescending { it.timestamp }
        val e = bad.firstOrNull() ?: return
        val what = when (e.reason) {
            ApplicationExitInfo.REASON_ANR -> "App reagierte nicht (ANR) – vom System beendet"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "Absturz im System-Code (nativ)"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "Vom System beendet: zu wenig Arbeitsspeicher am Gerät"
            ApplicationExitInfo.REASON_SIGNALED -> "Vom System beendet (Signal ${e.status})"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "Vom System beendet: zu viel Rechenzeit/Speicher"
            else -> "Startfehler"
        }
        val trace = if (e.reason == ApplicationExitInfo.REASON_ANR || e.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) {
            runCatching { e.traceInputStream?.bufferedReader()?.use { r -> CharArray(10_000).let { b -> String(b, 0, maxOf(0, r.read(b))) } } }.getOrNull()
        } else null
        val am2 = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val mb = { b: Long -> b / (1024 * 1024) }
        val text = buildString {
            appendLine(what)
            appendLine("Zeit: " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.GERMANY).format(Date(e.timestamp)))
            appendLine("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Gerät: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Speicher der App beim Beenden: PSS ${e.pss / 1024} MB, RSS ${e.rss / 1024} MB · Java-Grenze ${mb(Runtime.getRuntime().maxMemory())} MB " +
                "(${am.memoryClass}/${am.largeMemoryClass} MB) · Gerät ${mb(am2.totalMem)} MB" + if (am.isLowRamDevice) " (Low-RAM-Gerät)" else "")
            appendLine("Grund: ${e.reason} · Wichtigkeit ${e.importance} · ${e.description.orEmpty()}")
            if (bad.size > 1) appendLine("Weitere: " + bad.drop(1).joinToString { "${it.reason}@${SimpleDateFormat("HH:mm", Locale.GERMANY).format(Date(it.timestamp))}" })
            if (!trace.isNullOrBlank()) { appendLine(); append(trace) }
        }
        // Ein noch nicht gemeldeter Java-Absturz bleibt vorn, das Beenden kommt dazu
        val f = File(ctx.filesDir, FILE)
        val old = f.takeIf { it.exists() }?.readText()
        f.writeText(if (old != null) old.take(14_000) + "\n\n----\n" + text else text)
    }

    fun write(ctx: Context, title: String, e: Throwable) {
        val rt = Runtime.getRuntime()
        val mb = { b: Long -> b / (1024 * 1024) }
        val text = buildString {
            appendLine(title)
            appendLine("Zeit: " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.GERMANY).format(Date()))
            appendLine("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Gerät: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Speicher: ${mb(rt.totalMemory() - rt.freeMemory())} / ${mb(rt.maxMemory())} MB")
            appendLine()
            append(Log.getStackTraceString(e).take(12_000))
        }
        File(ctx.filesDir, FILE).writeText(text)
    }

    fun read(ctx: Context): String? = File(ctx.filesDir, FILE).takeIf { it.exists() }?.readText()

    fun clear(ctx: Context) { File(ctx.filesDir, FILE).delete() }
}
