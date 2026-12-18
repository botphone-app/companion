package app.botphone.iphonebridge

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/** A key that proves it is the same phone: its public key (X.509, base64) and a signature (DER ECDSA over SHA-256, base64). */
interface IdentityKey {
    fun publicKeyB64(): String
    fun sign(message: ByteArray): String
}

/**
 * The phone's identity for the control plane (Dec 17 2026): an EC P-256 key made once in the Android Keystore. Unlinking clears the
 * link settings but not this key, so when the same phone is linked again within 7 days the control plane can tell it is the same
 * device (it checks a signature, not a name) and carry the old record's label, app opens, safe marks and bot access over.
 * The private key never leaves the Keystore; only the public key and signatures go out. If the Keystore refuses, the app links
 * as before and nothing is carried.
 */
object DeviceIdentity {
    const val ALIAS = "botphone_device_identity"

    fun linkMessage(requestId: String) = "botphone-link-v1:$requestId".toByteArray()

    /** The pairing code as the control plane reads it: trimmed, upper case, without dashes or spaces. */
    fun pairMessage(code: String) = ("botphone-pair-v1:" + code.trim().uppercase().replace("-", "").replace(" ", "")).toByteArray()

    fun get(): IdentityKey? = try { KeystoreIdentity() } catch (e: Exception) { null }
}

internal class KeystoreIdentity : IdentityKey {
    private val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    init {
        if (!ks.containsAlias(DeviceIdentity.ALIAS)) {
            val gen = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
            gen.initialize(KeyGenParameterSpec.Builder(DeviceIdentity.ALIAS, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1")).setDigests(KeyProperties.DIGEST_SHA256).build())
            gen.generateKeyPair()
        }
    }

    override fun publicKeyB64(): String = Base64.getEncoder().encodeToString(ks.getCertificate(DeviceIdentity.ALIAS).publicKey.encoded)

    override fun sign(message: ByteArray): String {
        val s = Signature.getInstance("SHA256withECDSA")
        s.initSign(ks.getKey(DeviceIdentity.ALIAS, null) as java.security.PrivateKey)
        s.update(message)
        return Base64.getEncoder().encodeToString(s.sign())
    }
}

/** What the "Unlink this phone" confirmation says, and the rule that the link sits well away from the unlock-settings link. */
object UnlinkConfirm {
    const val TITLE = "Unlink this phone?"
    const val MESSAGE = "This disconnects the phone from Bot Phone right now: bots lose access at once and this app stops running. " +
        "It does not delete your saved PIN for unlock after a remote wake (turn that off in its own settings). " +
        "If you link this same phone again within 7 days with the same account, its name, settings and bot access come back."
    const val YES = "Unlink"
    const val NO = "Cancel"
    /** Blank space (dp) between the last everyday control and the Unlink link. */
    const val GAP_DP = 220
}
