package at.streamdock.app.player

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import at.streamdock.app.R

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
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(R.drawable.ic_notification) })
        session = MediaSession.Builder(this, SkipPlayer(player)).setSessionActivity(open).build().also { addSession(it) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (session == null || Playback.player == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        return super.onStartCommand(intent, flags, startId)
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
}
