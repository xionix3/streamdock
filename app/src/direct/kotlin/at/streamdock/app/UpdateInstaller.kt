package at.streamdock.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.app.NotificationCompat
import java.io.File

/**
 * App-Update direkt über den PackageInstaller statt über den Installations-Dialog.
 * Ab Android 12 braucht ein Update, mit dem sich StreamDock selbst aktualisiert, keine Bestätigung
 * (UPDATE_PACKAGES_WITHOUT_USER_ACTION + USER_ACTION_NOT_REQUIRED) – kein Installer-Fenster, kein „App wird gescannt …“.
 * Play Protect prüft im Hintergrund weiter. Danach wird die App beendet; eine Benachrichtigung öffnet sie wieder.
 */
object UpdateInstaller {
    /** Diese Variante (direkt verteilt) aktualisiert sich selbst über den Sync-Server; die Play-Variante nicht. */
    const val SUPPORTED = true
    private const val CHANNEL = "updates"

    /** Update-APK installieren. Rückgabe: null = läuft, sonst Hinweis für den Benutzer. */
    fun installApk(app: Context, file: File): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !app.packageManager.canRequestPackageInstalls()) {
            app.startActivity(
                Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:${app.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return "Bitte StreamDock das Installieren von Apps erlauben und dann nochmal auf „Installieren“ tippen."
        }
        // Direkt über den PackageInstaller (ab Android 12 ohne Dialog/Scan-Fenster), sonst klassisch
        if (runCatching { install(app, file) }.isSuccess) return null
        val uri = androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.files", file)
        app.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        return null
    }
    private const val PREFS = "update"

    /** Startet die Installation. Wirft bei Problemen (dann klassisch über den Installations-Dialog). */
    fun install(ctx: Context, file: File) {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = pi.createSession(params)
        try {
            pi.openSession(id).use { s ->
                s.openWrite("StreamDock.apk", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    s.fsync(out)
                }
                ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("pending", true).apply()
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
                val done = PendingIntent.getBroadcast(ctx, id, Intent(ctx, UpdateResultReceiver::class.java), flags)
                s.commit(done.intentSender)
            }
        } catch (e: Exception) {
            runCatching { pi.abandonSession(id) }
            throw e
        }
    }

    /** Nach dem Update (MY_PACKAGE_REPLACED): Hinweis zum Öffnen, weil Android die App beim Aktualisieren beendet. */
    fun afterUpdate(ctx: Context) {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean("pending", false)) return
        prefs.edit().putBoolean("pending", false).apply()
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "App-Updates", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val open = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return
        val pi = PendingIntent.getActivity(ctx, 7, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("StreamDock aktualisiert")
            .setContentText("Build ${BuildConfig.VERSION_CODE} ist installiert – antippen zum Öffnen")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(4711, n) }
    }
}

/** Rückmeldung des PackageInstallers: Bestätigung nötig (erstes Mal) bzw. Fehler. */
class UpdateResultReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let { runCatching { ctx.startActivity(it) } }
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> {
                ctx.getSharedPreferences("update", Context.MODE_PRIVATE).edit().putBoolean("pending", false).apply()
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "unbekannter Fehler"
                android.widget.Toast.makeText(ctx, "Update nicht installiert: $msg", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }
}
