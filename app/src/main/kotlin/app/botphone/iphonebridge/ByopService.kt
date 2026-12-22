package app.botphone.iphonebridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * "Use this phone": a foreground service that keeps the outbound link to the control plane while the person wants it. The
 * ongoing notification (low importance: no sound, no audio focus, no overlay) is the visible indicator, with Stop.
 */
class ByopService : Service() {
    private var link: ControlLink? = null
    private var watcher: CapsWatcher? = null
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private val safety = SafetyPolicy()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val st = ByopSettings(this)
        when (intent?.action) {
            ACTION_STOP -> { st.stopped = true; shutdown(); stopSelf(); return START_NOT_STICKY }
            ACTION_AUTOSTART -> if (st.stopped || st.credential == null) {
                // the person stopped it (or unlinked) between the broadcast and now; a foreground start must still show its notification
                try { startForeground(2, notification(), if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0) } catch (_: Throwable) {}
                stopSelf(); return START_NOT_STICKY
            }
            else -> st.stopped = false  // a Start from the app
        }
        st.dropLegacyPause()
        safety.indicatorShown = { indicatorVisible() }
        try {
            startForeground(2, notification(), if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
            CrashReport.note("ByopService foreground started; indicator visible=${indicatorVisible()}")
            if (link == null) startLink(st)
        } catch (e: Throwable) {
            CrashReport.error("ByopService start", e)
            Runtime.state = "Could not start: " + (e.message ?: e.javaClass.simpleName)
            CrashReport.send("service start failed")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startLink(st: ByopSettings) {
        val cred = st.credential ?: run { Runtime.state = "Not paired"; stopSelf(); return }
        val pins = PinVault.forContext(this)
        safety.promptOpen = { GrantPrompts.shared.isOpen() }
        val handler = OpHandler(ServiceActions, safety, pins, secureLink = Pairing.wsUrl(st.server).startsWith("wss://"),
            prompts = GrantPrompts.shared, promptHost = ServicePromptHost)
        val l = ControlLink(Pairing.wsUrl(st.server), cred, LinkSession(handler),
            hello = {
                val (w, h) = runCatching { ServiceActions.screenSize() }.getOrDefault(0 to 0)
                LinkSession.hello(Build.VERSION.RELEASE, w, h, vaultFill = VaultSetup.selected(this), unlock = pins.enabled, lock = true)
            },
            onState = { Runtime.state = it },
            onRevoked = { st.clear(); Runtime.state = "Unlinked by the owner"; stopSelf() })
        Runtime.running = true
        Runtime.refreshCaps = { l.resendHello() }
        GrantPrompts.shared.sender = { l.send(it) }
        l.start()
        link = l
        watcher = CapsWatcher({ VaultSetup.selected(this) }) { l.resendHello() }
        ui.postDelayed(object : Runnable { override fun run() { if (link === l) { watcher?.poll(); ui.postDelayed(this, 4000) } } }, 4000)
    }

    private fun shutdown() {
        link?.stop(); link = null
        GrantPrompts.shared.sender = null
        GrantPrompts.shared.clear()
        Runtime.refreshCaps = null
        Runtime.running = false
        Runtime.state = "Stopped"
    }

    override fun onDestroy() { CrashReport.note("ByopService onDestroy"); shutdown(); super.onDestroy() }

    private fun indicatorVisible(): Boolean = runCatching {
        val nm = getSystemService(NotificationManager::class.java)
        nm.areNotificationsEnabled() && (nm.getNotificationChannel(CHANNEL)?.importance ?: NotificationManager.IMPORTANCE_LOW) != NotificationManager.IMPORTANCE_NONE
    }.getOrDefault(false)

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.deleteNotificationChannel("byop")
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Bot Phone control", NotificationManager.IMPORTANCE_DEFAULT).apply {
            setSound(null, null); enableVibration(false); enableLights(false); setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        })
        fun action(a: String, req: Int) = PendingIntent.getService(this, req, Intent(this, ByopService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 3, Intent(this, UseThisPhoneActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val title = "Bot Phone is controlling this phone"
        // vivo/OriginOS collapses notifications and hides action buttons behind a chevron, so Stop is also in the collapsed view.
        val rv = android.widget.RemoteViews(packageName, R.layout.notif_byop).apply {
            setTextViewText(R.id.byop_title, title)
            setOnClickPendingIntent(R.id.byop_stop, action(ACTION_STOP, 12))
        }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentTitle(title)
            .setContentText("Tap Stop connection to end it at any time")
            .setStyle(Notification.DecoratedCustomViewStyle())
            .setCustomContentView(rv).setCustomBigContentView(rv)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop connection", action(ACTION_STOP, 2)).build())
            .apply { if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .build()
    }

    object Runtime {
        @Volatile var state = "Stopped"
        @Volatile var running = false
        /** Re-sends the hello so the control plane learns the caps changed (the person turned the PIN unlock on or off). */
        @Volatile var refreshCaps: (() -> Unit)? = null
    }

    companion object {
        const val CHANNEL = "byop_control"
        const val ACTION_STOP = "app.botphone.iphonebridge.BYOP_STOP"
        const val ACTION_AUTOSTART = "app.botphone.iphonebridge.BYOP_AUTOSTART"
    }
}
