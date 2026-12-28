package at.streamdock.app.reminders

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import at.streamdock.app.MainActivity
import at.streamdock.app.R
import at.streamdock.app.StreamDockApp
import at.streamdock.json.JSONArray
import at.streamdock.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Reminders {

    const val CHANNEL_ID = "reminders"
    const val EXTRA_SOURCE = "play_source"
    const val EXTRA_STREAM = "play_stream"
    const val EXTRA_TITLE = "play_title"
    private const val ACTION_FIRE = "at.streamdock.app.REMINDER"
    private const val LEAD_SECONDS = 60L          // eine Minute vor Beginn erinnern

    private val time = SimpleDateFormat("HH:mm", Locale.GERMANY)

    /** Hauptfenster, die selbst auf fällige Erinnerungen achten (auch unter dem Player); 0 = Android hat es abgebaut. */
    @Volatile var watchers = 0

    // ------------------------------------------------------------ Speicher

    fun all(ctx: Context): List<Reminder> {
        val raw = ctx.getSharedPreferences("reminders", Context.MODE_PRIVATE).getString("list", "[]")
        return runCatching {
            val a = JSONArray(raw ?: "[]")
            (0 until a.length()).map { Reminder.fromJson(a.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    private fun save(ctx: Context, list: List<Reminder>) {
        val a = JSONArray()
        list.forEach { a.put(it.toJson()) }
        ctx.getSharedPreferences("reminders", Context.MODE_PRIVATE).edit().putString("list", a.toString()).apply()
    }

    /** Abgelaufene entfernen und zurückgeben, was noch kommt. */
    fun upcoming(ctx: Context): List<Reminder> {
        val now = System.currentTimeMillis() / 1000
        val list = all(ctx)
        val keep = list.filter { it.end > now || it.start > now }
        if (keep.size != list.size) save(ctx, keep)
        return keep.sortedBy { it.start }
    }

    fun add(ctx: Context, r: Reminder) {
        save(ctx, all(ctx).filterNot { it.id == r.id } + r)
        schedule(ctx, r)
    }

    fun remove(ctx: Context, id: String) {
        all(ctx).firstOrNull { it.id == id }?.let { cancel(ctx, it) }
        save(ctx, all(ctx).filterNot { it.id == id })
    }

    // ------------------------------------------------------------ Planen

    private fun firePending(ctx: Context, r: Reminder): PendingIntent {
        val i = Intent(ctx, ReminderReceiver::class.java).setAction(ACTION_FIRE).putExtra("id", r.id)
        return PendingIntent.getBroadcast(ctx, r.id.hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    fun schedule(ctx: Context, r: Reminder) {
        val at = (r.start - LEAD_SECONDS) * 1000
        if (at < System.currentTimeMillis() - 60_000) return
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = firePending(ctx, r)
        val exactAllowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        try {
            // Android 5 kennt weder den Schlafmodus noch den Aufruf dafür
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) am.setExact(AlarmManager.RTC_WAKEUP, at, pi)
            else if (exactAllowed) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else am.setWindow(AlarmManager.RTC_WAKEUP, at - 90_000, 90_000, pi)   // höchstens 1,5 Min. früher, nie zu spät
        } catch (e: SecurityException) {
            am.setWindow(AlarmManager.RTC_WAKEUP, at - 90_000, 90_000, pi)
        }
    }

    private fun cancel(ctx: Context, r: Reminder) {
        (ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(firePending(ctx, r))
    }

    fun rescheduleAll(ctx: Context) = upcoming(ctx).forEach { schedule(ctx, it) }

    // ------------------------------------------------------------ Benachrichtigung

    fun createChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "Erinnerungen an Sendungen", NotificationManager.IMPORTANCE_HIGH)
            ch.description = "Kurz bevor eine vorgemerkte Sendung beginnt"
            (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(ch)
        }
    }

    fun playIntent(ctx: Context, r: Reminder): Intent = Intent(ctx, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(EXTRA_SOURCE, r.source).putExtra(EXTRA_STREAM, r.streamId).putExtra(EXTRA_TITLE, r.channel)

    /** Fragt bzw. schaltet die App gerade selbst (sie ist vorne und passt auf)? */
    fun appWatches(): Boolean = watchers > 0 && StreamDockApp.visibleActivities > 0

    fun notify(ctx: Context, r: Reminder) {
        val pi = PendingIntent.getActivity(ctx, r.id.hashCode(), playIntent(ctx, r), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val b = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (r.switch) "Umschalten: ${r.title}" else "Gleich: ${r.title}")
            .setContentText("${time.format(Date(r.start * 1000))} auf ${r.channel} – tippen zum " + if (r.switch) "Umschalten" else "Ansehen")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(pi)
            .setAutoCancel(true)
            // Fragt die App ohnehin, nur still in die Leiste. Nach der Sendung verschwindet der Hinweis von selbst.
            .setSilent(appWatches() && StreamDockApp.frontActivities > 0)
            .setTimeoutAfter((maxOf(r.end, r.start + 1800) * 1000 - System.currentTimeMillis()).coerceAtLeast(60_000))
        // Von selbst nach vorne kommt die App nur zum Umschalten. Bei „Erinnern“ startete am gesperrten Handy sonst gleich der
        // Sender, und wer das Handy gerade benutzt, bekäme den Hinweis nicht mehr vom Bild, bis er ihn wegwischt.
        if (r.switch) b.setFullScreenIntent(pi, true)
        runCatching { NotificationManagerCompat.from(ctx).notify(r.id.hashCode(), b.build()) }
    }

    /** In der App beantwortet: Der Hinweis in der Leiste ist überholt (bzw. kommt gar nicht mehr). */
    fun clear(ctx: Context, r: Reminder) {
        cancel(ctx, r)
        NotificationManagerCompat.from(ctx).cancel(r.id.hashCode())
    }

    fun format(r: Reminder): String = r.label + if (r.switch) " · Umschalten" else ""
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> Reminders.rescheduleAll(ctx)
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                Reminders.rescheduleAll(ctx)
                at.streamdock.app.UpdateInstaller.afterUpdate(ctx)
            }
            else -> {
                val id = intent.getStringExtra("id") ?: return
                val r = Reminders.all(ctx).firstOrNull { it.id == id } ?: return
                if (!r.switch) { Reminders.notify(ctx, r); return }
                if (Reminders.appWatches()) return                        // schaltet selbst um
                // Direkt öffnen. Lässt Android das aus dem Hintergrund nicht zu, holt die Benachrichtigung die App nach vorne.
                runCatching { ctx.startActivity(Reminders.playIntent(ctx, r)) }
                val wait = goAsync()
                Handler(Looper.getMainLooper()).postDelayed({
                    if (StreamDockApp.visibleActivities == 0) Reminders.notify(ctx, r)
                    wait.finish()
                }, 3_000)
            }
        }
    }
}
