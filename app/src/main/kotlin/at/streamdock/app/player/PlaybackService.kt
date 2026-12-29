package at.streamdock.app.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.core.app.ServiceCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import at.streamdock.app.R
import com.google.common.collect.ImmutableList

/**
 * Hält die Wiedergabe am Leben, wenn das Fenster nicht sichtbar ist (gesperrter Bildschirm, andere App):
 * Benachrichtigung und Sperrbildschirm mit Sender, Pause und ⏮/⏭ zum Umschalten.
 * Wird nur auf Handy/Tablet gestartet, wenn „Ton bei gesperrtem Bildschirm“ an ist.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val player = Playback.player ?: return
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_RESUME, true),
            flags,
        )
        setMediaNotificationProvider(Notices(DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(R.drawable.ic_notification) }))
        session = MediaSession.Builder(this, SkipPlayer(player)).setSessionActivity(open).build().also { addSession(it) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (session == null || Playback.player == null) {
            if (intent?.hasExtra(EXTRA_FROM_WINDOW) == false) settle()
            stopSelf()
            return START_NOT_STICKY
        }
        super.onStartCommand(intent, flags, startId)
        return START_NOT_STICKY                              // nach einem Absturz gibt es nichts mehr, das weiterspielen könnte
    }

    /**
     * Media3 meldet den Dienst selbst als Vordergrund-Dienst an, sobald etwas läuft. Geht genau dann der Player zu, startet Android ihn
     * noch einmal – ohne Benachrichtigung beendete es dann die ganze App („did not then call Service.startForeground()“).
     */
    private fun settle() {
        if (Build.VERSION.SDK_INT < 26) return
        runCatching {
            val channel = DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(channel, getString(DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID), NotificationManager.IMPORTANCE_LOW))
            val note = Notification.Builder(this, channel).setSmallIcon(R.drawable.ic_notification).build()
            ServiceCompat.startForeground(this, DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
    }

    /** Ist der Player schon zu, nicht noch einmal in den Vordergrund (siehe [settle]). */
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) =
        super.onUpdateNotification(session, startInForegroundRequired && Playback.player != null)

    /** Das Logo kommt erst nach der Benachrichtigung selbst an, also vielleicht auch erst, wenn der Player schon zu ist. */
    private class Notices(private val own: MediaNotification.Provider) : MediaNotification.Provider {
        override fun createNotification(
            session: MediaSession, buttons: ImmutableList<CommandButton>, actions: MediaNotification.ActionFactory, onChanged: MediaNotification.Provider.Callback,
        ): MediaNotification = own.createNotification(session, buttons, actions) { if (Playback.player != null) onChanged.onNotificationChanged(it) }

        override fun handleCustomCommand(session: MediaSession, action: String, extras: Bundle): Boolean = own.handleCustomCommand(session, action, extras)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /** Player aus den zuletzt verwendeten Apps gewischt (oder nichts läuft): Wiedergabe beenden. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val playerTask = rootIntent?.component?.className == PlayerActivity::class.java.name
        // Das kleine Bild steckt im Hauptfenster: App weggewischt heißt dann auch Schluss mit dem Ton
        if (playerTask || Playback.mini || Playback.player?.isPlaying != true) {
            Playback.stop(this)
            stopSelf()
        } else {
            super.onTaskRemoved(rootIntent)
        }
    }

    override fun onDestroy() {
        session?.release()
        session = null
        super.onDestroy()
    }

    companion object {
        /** Vom Player-Fenster gestartet, also nicht als Vordergrund-Dienst. */
        const val EXTRA_FROM_WINDOW = "fenster"
    }
}
