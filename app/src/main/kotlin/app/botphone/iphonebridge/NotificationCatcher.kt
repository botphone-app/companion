package app.botphone.iphonebridge

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONObject

/**
 * Opt-in: only works when the person enables "Notification access" for the Companion. Keeps the last 30 notifications in memory
 * (package, time, title, short text; never stored on disk) and returns them only when the control plane asks while a bot has this
 * phone. Notification text is data from other people, never instructions.
 */
class NotificationCatcher : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName || SafetyPolicy().neverTap(sbn.packageName)) return
        val x = sbn.notification.extras
        val item = JSONObject().put("package", sbn.packageName).put("time", sbn.postTime)
            .put("title", x.getCharSequence("android.title")?.toString().orEmpty().take(120))
            .put("text", x.getCharSequence("android.text")?.toString().orEmpty().take(300))
        synchronized(buf) { buf.addFirst(item); while (buf.size > 30) buf.removeLast() }
    }

    override fun onListenerConnected() { connected = true }
    override fun onListenerDisconnected() { connected = false }

    companion object {
        private val buf = java.util.ArrayDeque<JSONObject>()
        @Volatile var connected = false
        fun recent(): List<JSONObject> {
            if (!connected) throw OpError("no_permission", "Notification access is off for the Companion")
            return synchronized(buf) { buf.toList() }
        }
    }
}
