package app.botphone.iphonebridge

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Log

/**
 * Starts the link from adb, for the deploy's post-install smoke test, so nobody has to tap Start:
 *
 *     adb shell am start -n app.botphone.iphonebridge/.SmokeStartActivity --es nonce <1-32 letters or digits>
 *     adb logcat -d -s BPSmokeStart:I        ->  "smoke start nonce=<nonce> result=<code>"
 *
 * Why an activity: Android refuses startForegroundService from a background broadcast receiver (a bound accessibility service is
 * no exemption), but an activity that is on screen may start one. This one has no UI (translucent, no history, not in recents)
 * and finishes at once.
 *
 * Who can trigger it: it is protected by android.permission.DUMP, which the adb shell holds and an installed app cannot be
 * granted (signature|privileged|development). That permission is the only guard; the caller's uid is not checked. It has no
 * input but the logging nonce and starts only the link this phone already has stored credentials for; it never links a phone.
 * An explicit Stop by the person is respected: the result is STOPPED_BY_PERSON and nothing starts. A link left stopped only by
 * the upgrade default (no Start or Stop since) is started, and then counts as started, so a reboot brings it back.
 * No UI is read or tapped.
 */
object SmokeStart {
    const val TAG = "BPSmokeStart"
    const val PERMISSION = "android.permission.DUMP"
    const val EXTRA_NONCE = "nonce"

    const val STARTED = 1
    const val NO_CREDENTIAL = 3
    const val STOPPED_BY_PERSON = 4
    const val COULD_NOT_START = 6

    private val NONCE = Regex("^[A-Za-z0-9]{1,32}$")

    fun cleanNonce(raw: String?): String = if (raw != null && NONCE.matches(raw)) raw else "none"

    fun decide(hasCredential: Boolean, stoppedByPerson: Boolean): Int = when {
        !hasCredential -> NO_CREDENTIAL
        stoppedByPerson -> STOPPED_BY_PERSON
        else -> STARTED
    }

    fun logLine(nonce: String, code: Int) = "smoke start nonce=$nonce result=$code"
}

class SmokeStartActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val nonce = SmokeStart.cleanNonce(intent?.getStringExtra(SmokeStart.EXTRA_NONCE))
        val st = ByopSettings(this)
        var code = SmokeStart.decide(st.credential != null, st.stoppedByPerson)
        if (code == SmokeStart.STARTED) {
            val was = st.stopped
            try {
                st.stopped = false
                startForegroundService(Intent(this, ByopService::class.java).setAction(ByopService.ACTION_AUTOSTART))
                CrashReport.note("smoke start from adb")
            } catch (e: Throwable) {
                st.stopped = was
                code = SmokeStart.COULD_NOT_START
                CrashReport.error("smoke start", e)
            }
        }
        Log.i(SmokeStart.TAG, SmokeStart.logLine(nonce, code))
        finish()
    }
}
