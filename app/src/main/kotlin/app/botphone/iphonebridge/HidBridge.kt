package app.botphone.iphonebridge

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import java.util.concurrent.Executors

/** Registers this phone as a Bluetooth HID combo device (keyboard + mouse + consumer, optional absolute pointer). */
@SuppressLint("MissingPermission")
class HidBridge(
    private val context: Context,
    private val absolute: Boolean,
    private val onState: (String) -> Unit,
) : ReportSink {
    private val executor = Executors.newSingleThreadExecutor()
    private var hid: BluetoothHidDevice? = null
    @Volatile var registered = false
        private set
    @Volatile var host: BluetoothDevice? = null
        private set
    /** Called when the iPhone connects or disconnects, so the control plane link can say whether input is possible. */
    @Volatile var onHostChanged: (() -> Unit)? = null

    private val callback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            this@HidBridge.registered = registered
            onState(if (registered) "HID registered" else "HID unregistered")
        }

        override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> { host = device; onState("Connected to ${device.name ?: device.address}") }
                BluetoothProfile.STATE_DISCONNECTED -> { if (host == device) host = null; onState("Disconnected") }
                else -> Unit
            }
            onHostChanged?.invoke()
        }
    }

    fun start(): Boolean {
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter ?: return false
        if (!adapter.isEnabled) { onState("Bluetooth is off"); return false }
        return adapter.getProfileProxy(context, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                val dev = proxy as BluetoothHidDevice
                hid = dev
                val sdp = BluetoothHidDeviceAppSdpSettings(
                    "Bot Phone Bridge", "Bot Phone iPhone bridge", "Bot Phone",
                    BluetoothHidDevice.SUBCLASS1_COMBO, HidReports.descriptor(absolute),
                )
                val ok = dev.registerApp(sdp, null, null, executor, callback)
                if (!ok) onState("registerApp refused (this phone may not support the HID device profile)")
            }

            override fun onServiceDisconnected(profile: Int) { hid = null; registered = false; onState("HID service lost") }
        }, BluetoothProfile.HID_DEVICE)
    }

    fun bondedDevices(): List<BluetoothDevice> =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter?.bondedDevices?.toList().orEmpty()

    fun connect(device: BluetoothDevice): Boolean = hid?.connect(device) ?: false

    override fun send(reportId: Int, data: ByteArray): Boolean {
        val h = hid ?: return false
        val d = host ?: return false
        return h.sendReport(d, reportId, data)
    }

    fun stop() {
        hid?.let { h ->
            host?.let { h.disconnect(it) }
            h.unregisterApp()
            (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
                ?.closeProfileProxy(BluetoothProfile.HID_DEVICE, h)
        }
        hid = null; host = null; registered = false
        executor.shutdown()
    }
}
