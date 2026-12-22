package app.botphone.iphonebridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** When the link service comes back by itself. Pure Kotlin, unit tested. */
object AutoStart {
    const val BOOT = "android.intent.action.BOOT_COMPLETED"
    const val REPLACED = "android.intent.action.MY_PACKAGE_REPLACED"

    /** What "stopped" reads as before any Start has written it: the link is never restarted on a guess. */
    const val STOPPED_DEFAULT = true

    /**
     * After a reboot or an update (which kills the app) the link restarts only if this phone is still linked and the person has
     * not pressed Stop since they last started it. Anything else (a stray action, no credential) does nothing.
     */
    fun shouldStart(action: String?, hasCredential: Boolean, stopped: Boolean): Boolean =
        (action == BOOT || action == REPLACED) && hasCredential && !stopped
}

/**
 * BOOT_COMPLETED and MY_PACKAGE_REPLACED are on Android's exemption list for starting a foreground service from the background
 * (also on Android 14 for the specialUse type), so the service is started the normal way. If a phone's own background rules
 * (vivo/OriginOS auto-start) still refuse it, the reason is kept for the app's status line and the diagnostic report.
 */
class AutoStartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val st = ByopSettings(context)
        val action = intent?.action
        if (!AutoStart.shouldStart(action, st.credential != null, st.stopped)) return
        try {
            context.startForegroundService(Intent(context, ByopService::class.java).setAction(ByopService.ACTION_AUTOSTART))
            CrashReport.note("autostart on $action")
        } catch (e: Throwable) {
            ByopService.Runtime.state = "Could not restart after ${if (action == AutoStart.REPLACED) "the update" else "boot"}: open the app and tap Start connection" +
                " (vivo/iQOO: allow auto-start for Bot Phone Companion)"
            CrashReport.error("autostart on $action", e)
        }
    }
}
