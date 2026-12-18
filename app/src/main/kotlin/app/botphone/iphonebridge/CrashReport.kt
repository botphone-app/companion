package app.botphone.iphonebridge

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Test aid: keeps a small breadcrumb and crash log in private storage and sends it to the paired control plane (with the
 * device credential) at app start, when the accessibility service connects, and when the owner opens the app. Reports hold
 * stack traces, lifecycle events and Android's own process-exit reasons only: never screen content.
 */
object CrashReport {
    private const val FILE = "diagnostics.log"
    private const val MAX = 40_000
    @Volatile private var ctx: Context? = null

    fun install(app: Context) {
        ctx = app.applicationContext
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { note("CRASH in thread ${t.name}: " + android.util.Log.getStackTraceString(e)) }
            old?.uncaughtException(t, e)
        }
        note("process start, pid ${android.os.Process.myPid()}, Android ${Build.VERSION.RELEASE} (sdk ${Build.VERSION.SDK_INT}), " +
            "${Build.MANUFACTURER} ${Build.MODEL}, app ${BuildInfo.VERSION}")
        exitReasons(app)
        runCatching { watchSettings(app.applicationContext) }
        note("snapshot at start: " + snapshot(app))
    }

    @Volatile var foreground = ""

    /** One line describing who is enabled in Android's accessibility settings and what the phone is doing right now. */
    fun snapshot(c: Context): String = runCatching {
        val r = c.contentResolver
        val enabled = android.provider.Settings.Secure.getString(r, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        val on = android.provider.Settings.Secure.getInt(r, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, -1)
        val pm = c.getSystemService(android.os.PowerManager::class.java)
        val ours = enabled?.contains(c.packageName) == true
        "enabled_services=[$enabled] a11y_enabled=$on ours_listed=$ours fg=$foreground screen_interactive=${pm.isInteractive} " +
            "battery_unrestricted=${pm.isIgnoringBatteryOptimizations(c.packageName)}"
    }.getOrElse { "snapshot failed: $it" }

    fun watchSettings(app: Context) {
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        val obs = object : android.database.ContentObserver(h) {
            override fun onChange(selfChange: Boolean, uri: android.net.Uri?) { note("settings changed ${uri?.lastPathSegment}: " + snapshot(app)) }
        }
        for (k in listOf(android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED))
            app.contentResolver.registerContentObserver(android.provider.Settings.Secure.getUriFor(k), false, obs)
    }

    private fun file() = ctx?.let { File(it.filesDir, FILE) }

    @Synchronized fun note(msg: String) {
        android.util.Log.i("BotPhoneDiag", msg)
        runCatching {
            val f = file() ?: return
            val line = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date()) + " " + msg + "\n"
            f.appendText(line)
            if (f.length() > MAX) f.writeText(f.readText().takeLast(MAX / 2))
        }
    }

    fun error(where: String, e: Throwable) = note("ERROR in $where: " + android.util.Log.getStackTraceString(e))

    private fun exitReasons(c: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        runCatching {
            val am = c.getSystemService(ActivityManager::class.java)
            for (r in am.getHistoricalProcessExitReasons(c.packageName, 0, 5))
                note("previous process exit: reason=${r.reason} (${reasonName(r.reason)}) status=${r.status} importance=${r.importance} " +
                    "desc=${r.description} at ${Date(r.timestamp)}")
        }
    }

    private fun reasonName(r: Int) = when (r) {
        1 -> "EXIT_SELF"; 2 -> "SIGNALED"; 3 -> "LOW_MEMORY"; 4 -> "CRASH"; 5 -> "CRASH_NATIVE"; 6 -> "ANR"
        7 -> "INITIALIZATION_FAILURE"; 8 -> "PERMISSION_CHANGE"; 9 -> "EXCESSIVE_RESOURCE_USAGE"; 10 -> "USER_REQUESTED"
        11 -> "USER_STOPPED"; 12 -> "DEPENDENCY_DIED"; 13 -> "OTHER"; else -> "?"
    }

    /** Sends the log (best effort, background thread). Keeps the file so a later report still has the history. */
    fun send(reason: String) {
        val c = ctx ?: return
        Thread {
            runCatching {
                val st = ByopSettings(c)
                val cred = st.credential ?: return@Thread
                val body = "report ($reason)\n" + (file()?.takeIf { it.exists() }?.readText().orEmpty())
                val u = URL(Pairing.apiBase(st.server) + "/api/v1/devices/self/report")
                val h = u.openConnection() as HttpURLConnection
                h.requestMethod = "POST"; h.connectTimeout = 8_000; h.readTimeout = 8_000; h.doOutput = true
                h.setRequestProperty("Authorization", "Bearer $cred")
                h.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
                h.outputStream.use { it.write(body.toByteArray()) }
                h.responseCode
            }
        }.start()
    }
}

object BuildInfo { val VERSION: String = BuildConfig.VERSION_NAME; val CODE: Int = BuildConfig.VERSION_CODE }
