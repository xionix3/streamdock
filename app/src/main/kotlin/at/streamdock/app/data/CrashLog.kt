package at.streamdock.app.data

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
