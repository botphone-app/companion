package app.botphone.iphonebridge

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.net.NetworkInterface

class MainActivity : Activity() {
    private lateinit var settings: Settings
    private lateinit var statusView: TextView
    private lateinit var infoView: TextView
    private lateinit var linkView: TextView
    private var linkNote = ""
    private lateinit var devices: LinearLayout
    private val ui = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() { render(); ui.postDelayed(this, 1000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 48, 32, 32) }
        fun text(t: String) = TextView(this).apply { text = t; textSize = 15f; setPadding(0, 12, 0, 12) }
        fun button(t: String, f: () -> Unit) = Button(this).apply { text = t; setOnClickListener { f() } }

        root.addView(text("Bot Phone iPhone bridge (prototype)").apply { textSize = 20f })
        statusView = text("")
        infoView = text("")
        root.addView(statusView)
        root.addView(infoView)

        linkView = text("")
        root.addView(linkView)
        val code = EditText(this).apply { hint = "Bot Phone pairing code (from botphone.app)"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS }
        root.addView(code)
        root.addView(button("Link to Bot Phone (Drive my iPhone)") {
            val c = code.text.toString().trim()
            if (c.isNotEmpty()) Thread {
                val msg = try {
                    settings.linkCredential = Pairing.pair(settings.linkServer, c, "iPhone bridge", "iphone_bridge").credential
                    "Linked. Stop and Start the bridge to connect."
                } catch (e: Exception) { e.message ?: "Could not link." }
                runOnUiThread { linkNote = msg; render() }
            }.start()
        })
        root.addView(button("Unlink from Bot Phone") {
            val cred = settings.linkCredential
            settings.linkCredential = null
            BridgeService.Runtime.stopLink?.invoke()
            if (cred != null) Thread { Pairing.unlink(settings.linkServer, cred) }.start()
            linkNote = "Unlinked."; render()
        })

        root.addView(button("1. Grant Bluetooth permission") { requestPerms() })
        root.addView(button("2. Start bridge") {
            if (!hasPerms()) requestPerms() else startForegroundService(Intent(this, BridgeService::class.java))
        })
        root.addView(button("3. Make discoverable (2 min) and pair from the iPhone") {
            startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120))
        })
        root.addView(text("Already paired? Tap the iPhone below to connect:"))
        devices = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(devices)
        root.addView(button("Stop bridge") {
            startService(Intent(this, BridgeService::class.java).setAction(BridgeService.ACTION_STOP))
        })

        root.addView(CheckBox(this).apply {
            text = "Experimental absolute-pointer report (needs Stop, Start, then forget and re-pair on iPhone)"
            isChecked = settings.absolute
            setOnCheckedChangeListener { _, v -> settings.absolute = v }
        })

        val w = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText(settings.calibration.screen.width.toString()) }
        val h = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText(settings.calibration.screen.height.toString()) }
        root.addView(text("iPhone screen size in points (e.g. 390 x 844). Applies at next Start."))
        root.addView(w)
        root.addView(h)
        root.addView(button("Save screen size") {
            val sw = w.text.toString().toIntOrNull(); val sh = h.text.toString().toIntOrNull()
            if (sw != null && sh != null && sw > 0 && sh > 0) settings.calibration = settings.calibration.withScreen(ScreenSize(sw, sh))
        })
        root.addView(button("New API token") { settings.regenerateToken(); render() })

        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() { super.onResume(); ui.post(refresh) }
    override fun onPause() { ui.removeCallbacks(refresh); super.onPause() }

    private fun hasPerms() = Build.VERSION.SDK_INT < 31 ||
        checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun requestPerms() {
        val p = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 31) { p += Manifest.permission.BLUETOOTH_CONNECT; p += Manifest.permission.BLUETOOTH_ADVERTISE }
        if (Build.VERSION.SDK_INT >= 33) p += Manifest.permission.POST_NOTIFICATIONS
        if (p.isNotEmpty()) requestPermissions(p.toTypedArray(), 1)
    }

    private fun lanAddresses(): String = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }.filter { it.address.size == 4 }.joinToString(", ") { it.hostAddress ?: "" }
    }.getOrDefault("")

    private fun render() {
        val rt = BridgeService.Runtime
        statusView.text = "Status: ${rt.status}\nBridge running: ${rt.running}\nHost connected: ${rt.bridge?.host != null}"
        linkView.text = "Bot Phone link: " + (if (settings.linkCredential == null) "not linked" else rt.linkState) + (if (linkNote.isEmpty()) "" else "\n$linkNote")
        infoView.text = "API: http://${lanAddresses().ifEmpty { "<phone ip>" }}:${settings.port}/v1/status\nToken: ${settings.token}\n" +
            "(or: adb forward tcp:${settings.port} tcp:${settings.port})"
        devices.removeAllViews()
        if (hasPerms()) {
            val b = rt.bridge
            b?.bondedDevices()?.forEach { d ->
                devices.addView(Button(this).apply {
                    @Suppress("MissingPermission")
                    text = d.name ?: d.address
                    setOnClickListener { b.connect(d) }
                })
            }
        }
        devices.visibility = if (devices.childCount > 0) View.VISIBLE else View.GONE
    }
}
