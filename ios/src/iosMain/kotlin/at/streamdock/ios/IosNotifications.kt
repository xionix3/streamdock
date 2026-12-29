package at.streamdock.ios

import at.streamdock.app.reminders.Reminder
import at.streamdock.app.sys.currentTimeMillis
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationSound
import platform.UserNotifications.UNTimeIntervalNotificationTrigger
import platform.UserNotifications.UNUserNotificationCenter

/** Erinnerungen an Sendungen als Mitteilung (auch wenn die App geschlossen ist). */
internal object IosNotifications {
    private val center get() = UNUserNotificationCenter.currentNotificationCenter()
    private var asked = false

    fun requestPermission() {
        if (asked) return
        asked = true
        center.requestAuthorizationWithOptions(UNAuthorizationOptionAlert or UNAuthorizationOptionSound) { _, _ -> }
    }

    fun schedule(r: Reminder) {
        requestPermission()
        val inSeconds = r.start - Reminder.LEAD_SECONDS - currentTimeMillis() / 1000
        if (inSeconds <= 0) return
        val content = UNMutableNotificationContent()
        content.setTitle("Gleich: ${r.title}")
        content.setBody(r.short)
        content.setSound(UNNotificationSound.defaultSound)
        val trigger = UNTimeIntervalNotificationTrigger.triggerWithTimeInterval(inSeconds.toDouble(), repeats = false)
        center.addNotificationRequest(UNNotificationRequest.requestWithIdentifier(r.id, content, trigger), null)
    }

    fun cancel(id: String) {
        center.removePendingNotificationRequestsWithIdentifiers(listOf(id))
        center.removeDeliveredNotificationsWithIdentifiers(listOf(id))
    }
}
