package app.botphone.iphonebridge

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts and decrypts the stored PIN. The key never leaves the Android Keystore (or, in tests, a fake). */
interface PinCipher {
    fun encrypt(plain: ByteArray): String
    fun decrypt(blob: String): ByteArray
    /** Throws the key away: the stored blob can no longer be read. */
    fun destroy()
}

/** Small key-value store (private SharedPreferences on the phone, a map in tests). */
interface PinKv {
    fun get(key: String): String?
    fun put(key: String, value: String)
    fun remove(key: String)
}

class PrefsPinKv(context: Context) : PinKv {
    private val p = context.getSharedPreferences("pin_unlock", Context.MODE_PRIVATE)
    override fun get(key: String) = p.getString(key, null)
    override fun put(key: String, value: String) { p.edit().putString(key, value).apply() }
    override fun remove(key: String) { p.edit().remove(key).apply() }
}

/** AES-256-GCM with a Keystore key that does not need the screen to be unlocked (the whole point is unlocking it). */
class KeystorePinCipher : PinCipher {
    private fun key(create: Boolean): SecretKey? {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        if (!create) return null
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        return gen.generateKey()
    }

    override fun encrypt(plain: ByteArray): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key(true)) }
        return Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(c.doFinal(plain), Base64.NO_WRAP)
    }

    override fun decrypt(blob: String): ByteArray {
        val (iv, ct) = blob.split(":").also { require(it.size == 2) }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key(false) ?: throw IllegalStateException("no key"), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        }
        return c.doFinal(Base64.decode(ct, Base64.NO_WRAP))
    }

    override fun destroy() { runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) } }

    companion object { const val ALIAS = "botphone_pin_unlock_v1" }
}

/**
 * The "unlock a linked phone after a remote wake" PIN. Opt-in, off by default. The
 * person turns it on and types the PIN in this app on the phone; it is stored only here, encrypted with a Keystore key, and
 * is handed out only to [beginAttempt]. It is never logged, never part of a response, and has no read-back for any remote caller.
 * Three tries in a row at most: after the third wrong PIN it is switched off and wiped, and only the person can turn it on again.
 */
class PinVault(private val kv: PinKv, private val cipher: PinCipher, private val clock: () -> Long = System::currentTimeMillis,
               private val onChange: () -> Unit = {}) {
    val enabled: Boolean get() { tick(); return kv.get(K_ENABLED) == "1" && kv.get(K_BLOB) != null }
    val hasPin: Boolean get() = kv.get(K_BLOB) != null
    /** The person turned it off or wiped it, versus it being switched off after too many wrong PINs. */
    val lockedOut: Boolean get() = kv.get(K_LOCKED_OUT) == "1"
    val attemptsLeft: Int get() = (maxAttempts() - used()).coerceAtLeast(0)

    /** The try cap now: [MAX_ATTEMPTS], or [OVERRIDE_MAX_ATTEMPTS] while a time-limited raise is on (see [raiseCap]). */
    fun maxAttempts(): Int { tick(); return if (kv.get(K_CAP_UNTIL) != null) OVERRIDE_MAX_ATTEMPTS else MAX_ATTEMPTS }

    /** Seconds the raised cap still has to run, 0 when it is not on. */
    fun capRemainingS(): Long { tick(); val u = kv.get(K_CAP_UNTIL)?.toLongOrNull() ?: return 0; return ((u - clock()) / 1000).coerceAtLeast(0) }

    /**
     * A temporary, owner-requested raise of the try cap (the control plane only sends it for a signed-in owner's own click on the phone's page). It lasts
     * [minutes] (1 to [OVERRIDE_MAX_MINUTES]) from now by this phone's own clock and ends by itself: on the first use after it ends the cap is [MAX_ATTEMPTS]
     * again, and if more than that many wrong tries were counted meanwhile the PIN is wiped as three wrong tries would have. It only exists while a PIN is stored
     * and on; wiping or a lock-out ends it. Nothing else changes: wrong_pin stops at once, a wrong PIN is never retried, a try is refunded only before the first digit.
     */
    fun raiseCap(minutes: Int): Boolean {
        tick()
        if (!enabled || minutes !in 1..OVERRIDE_MAX_MINUTES) return false
        val now = clock()
        kv.put(K_CAP_SET, now.toString()); kv.put(K_CAP_UNTIL, (now + minutes * 60_000L).toString())
        onChange()
        return true
    }

    /** Ends a raise now (the same wipe rule as when it runs out). */
    fun endCap() {
        if (kv.get(K_CAP_UNTIL) == null) return
        kv.remove(K_CAP_UNTIL); kv.remove(K_CAP_SET)
        if (kv.get(K_BLOB) != null && used() >= MAX_ATTEMPTS) clear(lockedOut = true)
        onChange()
    }

    /** Ends a raise that ran out, was set for more than a day, or was set in the future of this phone's clock (the clock went back). */
    private fun tick() {
        val until = kv.get(K_CAP_UNTIL)?.toLongOrNull() ?: run { if (kv.get(K_CAP_UNTIL) != null) endCap(); return }
        val now = clock()
        val set = kv.get(K_CAP_SET)?.toLongOrNull() ?: 0L
        if (now >= until || until - now > OVERRIDE_MAX_MINUTES * 60_000L + 60_000L || now < set - 60_000L) endCap()
    }

    /** Person-only (the Companion's own screen): stores the PIN, turns the feature on and resets the attempts. */
    fun enable(pin: String) {
        require(validPin(pin)) { "the PIN must be 4 to 16 digits" }
        kv.put(K_BLOB, cipher.encrypt(pin.toByteArray(Charsets.US_ASCII)))
        kv.remove(K_CAP_UNTIL); kv.remove(K_CAP_SET)
        kv.put(K_USED, "0"); kv.remove(K_LOCKED_OUT); kv.put(K_ENABLED, "1")
        onChange()
    }

    /** Turns it off and removes the PIN and its key. Safe to call at any time, also from the control plane's wipe op. */
    fun wipe() { clear(lockedOut = false); onChange() }

    /**
     * Counts one attempt, then hands out the PIN to type; null when it must not be typed (off, nothing stored, no tries left, or
     * the stored value cannot be read, which also wipes it). The attempt is counted before typing so a crash cannot give free tries.
     */
    fun beginAttempt(): String? {
        if (!enabled || used() >= maxAttempts()) return null
        val pin = try { String(cipher.decrypt(kv.get(K_BLOB)!!), Charsets.US_ASCII) } catch (e: Exception) { wipe(); return null }
        kv.put(K_USED, (used() + 1).toString())
        return pin
    }

    /** The phone unlocked: the tries start again. */
    fun succeeded() { kv.put(K_USED, "0") }

    /** The attempt was never typed (no keypad found): it does not count. */
    fun refund() { kv.put(K_USED, (used() - 1).coerceAtLeast(0).toString()) }

    /** The PIN was typed and the phone stayed locked. Returns true when no tries are left and the feature is now off and wiped. */
    fun failed(): Boolean {
        if (used() < maxAttempts()) return false
        clear(lockedOut = true); onChange()
        return true
    }

    override fun toString() = "PinVault(enabled=$enabled)"

    private fun used() = kv.get(K_USED)?.toIntOrNull() ?: 0
    private fun clear(lockedOut: Boolean) {
        kv.remove(K_BLOB); kv.remove(K_ENABLED); kv.remove(K_USED); kv.remove(K_CAP_UNTIL); kv.remove(K_CAP_SET)
        if (lockedOut) kv.put(K_LOCKED_OUT, "1") else kv.remove(K_LOCKED_OUT)
        cipher.destroy()
    }

    companion object {
        const val MAX_ATTEMPTS = 3
        /** The cap while an owner's time-limited raise is on: bounded, never unlimited (Android's own lock-out grows after five wrong tries). */
        const val OVERRIDE_MAX_ATTEMPTS = 6
        const val OVERRIDE_MAX_MINUTES = 24 * 60
        private const val K_CAP_UNTIL = "cap_until"; private const val K_CAP_SET = "cap_set"
        private const val K_ENABLED = "enabled"; private const val K_BLOB = "blob"; private const val K_USED = "used"; private const val K_LOCKED_OUT = "locked_out"
        fun validPin(p: String) = p.length in 4..16 && p.all { it in '0'..'9' }
        fun forContext(c: Context) = PinVault(PrefsPinKv(c), KeystorePinCipher(), onChange = { ByopService.Runtime.refreshCaps?.invoke() })
    }
}
