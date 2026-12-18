package app.botphone.iphonebridge

import android.app.Activity
import android.app.KeyguardManager
import android.os.Bundle
import android.view.WindowManager

/**
 * Invisible: asks Android to take away a keyguard that needs no credential (the swipe screen) after an unlock or a trusted-unlocked wake,
 * or, in hold mode, to bring up the PIN bouncer and keep the screen on while an unlock attempt types. It cannot get past a PIN, pattern or
 * password; Android shows that bouncer instead. In hold mode (Dec 18 2026, vivo: the lock screen times out about 7.6 s after a wake and an
 * app's screen wakelock does not stop that) it stays up with FLAG_KEEP_SCREEN_ON, show-when-locked and turn-screen-on until
 * [release] (or [HOLD_MAX_MS]), and [poke] asks for the bouncer again.
 */
class DismissKeyguardActivity : Activity() {
    private var hold = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hold = intent?.getBooleanExtra(EXTRA_HOLD, false) == true
        setShowWhenLocked(true)
        if (hold) {
            setTurnScreenOn(true)
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            current = this
        }
        requestDismiss()
        window.decorView.postDelayed({ if (!isFinishing) finish() }, if (hold) HOLD_MAX_MS else 3000)
    }

    override fun onDestroy() {
        if (current === this) current = null
        super.onDestroy()
    }

    private fun requestDismiss() {
        val km = getSystemService(KeyguardManager::class.java)
        val done = object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() { finish() }
            override fun onDismissCancelled() { if (!hold) finish() }
            override fun onDismissError() { if (!hold) finish() }
        }
        km.requestDismissKeyguard(this, done)
    }

    companion object {
        const val EXTRA_HOLD = "hold"
        const val HOLD_MAX_MS = 30_000L
        @Volatile private var current: DismissKeyguardActivity? = null

        /** Asks the held window (if any) for the bouncer again; false when none is up. */
        fun poke(): Boolean {
            val a = current ?: return false
            a.runOnUiThread { if (!a.isFinishing && !a.isDestroyed) a.requestDismiss() }
            return true
        }

        fun release() { current?.let { a -> a.runOnUiThread { if (!a.isFinishing) a.finish() } } }
    }
}
