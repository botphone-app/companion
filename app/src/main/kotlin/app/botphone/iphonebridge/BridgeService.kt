package app.botphone.iphonebridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder

class BridgeService : Service() {
    private var hid: HidBridge? = null
    private var server: ControlServer? = null
    private var link: ControlLink? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown()
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        if (hid == null) startBridge()
        return START_NOT_STICKY
    }

    private fun startBridge() {
        val settings = Settings(this)
        val bridge = HidBridge(this, settings.absolute) { Runtime.status = it }
        val controller = Controller(bridge, calibration = settings.calibration, absoluteMode = settings.absolute)
        val api = Api(controller, settings.token, { bridge.host != null }) { settings.calibration = it }
        val srv = ControlServer(settings.port, api)
        Runtime.status = "Starting"
        Runtime.running = true
        try {
            srv.start()
            Runtime.status = "Control API on port ${settings.port}"
        } catch (e: Exception) {
            Runtime.status = "Control API failed: ${e.message}"
        }
        if (!bridge.start()) Runtime.status = "Bluetooth HID could not start"
        hid = bridge
        server = srv
        Runtime.bridge = bridge
        startLink(settings, bridge, controller)
    }

    /** "Drive my iPhone" linked to Bot Phone: the control plane relays taps, swipes and typing here, and they leave as Bluetooth HID. */
    private fun startLink(settings: Settings, bridge: HidBridge, controller: Controller) {
        val cred = settings.linkCredential ?: return
        val url = Pairing.wsUrl(settings.linkServer)
        val l = ControlLink(url, cred, LinkSession(BridgeOps(controller, connected = { bridge.host != null })),
            hello = {
                val s = controller.calibration.screen
                LinkSession.helloBridge(android.os.Build.VERSION.RELEASE, s.width, s.height, bridge.host != null)
            },
            onState = { Runtime.linkState = it },
            onRevoked = { settings.linkCredential = null; stopLink(); Runtime.linkState = "Unlinked by the owner" })
        bridge.onHostChanged = { l.resendHello() }
        l.start()
        link = l
        Runtime.stopLink = { stopLink() }
    }

    /** Ends the running link at once (the person unlinked), so no relayed input arrives after Unlink without stopping the bridge. */
    @Synchronized
    private fun stopLink() {
        hid?.onHostChanged = null
        link?.stop(); link = null
        Runtime.stopLink = null
        Runtime.linkState = "Not linked"
    }

    private fun shutdown() {
        stopLink()
        server?.stop(); server = null
        hid?.stop(); hid = null
        Runtime.running = false
        Runtime.bridge = null
        Runtime.status = "Stopped"
    }

    override fun onDestroy() {
        shutdown()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("bridge", "iPhone bridge", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(
            this, 0, Intent(this, BridgeService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "bridge")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Bot Phone is controlling an iPhone")
            .setContentText("Bluetooth mouse and keyboard bridge is on")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    /** Process-wide state the activity reads. */
    object Runtime {
        @Volatile var status = "Stopped"
        @Volatile var linkState = "Not linked"
        @Volatile var stopLink: (() -> Unit)? = null
        @Volatile var running = false
        @Volatile var bridge: HidBridge? = null
    }

    companion object { const val ACTION_STOP = "app.botphone.iphonebridge.STOP" }
}
