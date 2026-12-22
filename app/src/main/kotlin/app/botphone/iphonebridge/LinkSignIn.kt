package app.botphone.iphonebridge

import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.Base64

/**
 * Browser sign-in for linking this phone (the server's "link-requests" endpoint). The app makes a random verifier that stays in
 * private app storage and is only ever sent in the body of the claim call; the server gets its SHA-256 (the challenge) first.
 * The URL the person opens contains the request id only, so nothing secret is in any URL or deep link.
 */
object LinkSignIn {
    const val RETURN_SCHEME = "botphone-companion"
    const val RETURN_HOST = "linked"
    const val MODE_USE_THIS_PHONE = "use_this_phone"
    const val MODE_IPHONE_BRIDGE = "iphone_bridge"

    fun newVerifier(rnd: SecureRandom = SecureRandom()): String {
        val b = ByteArray(48); rnd.nextBytes(b)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }

    fun challenge(verifier: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))

    fun startBody(challenge: String, label: String, identity: IdentityKey? = null, mode: String = MODE_USE_THIS_PHONE) =
        JSONObject().put("challenge", challenge).put("label", label.trim().ifEmpty { "My phone" }.take(40))
            .put("platform", "android").put("mode", mode)
            .also { if (identity != null) it.put("device_key", identity.publicKeyB64()) }.toString()

    /** The claim carries the verifier and, with an identity key, a signature over the request id: the same phone linked again is recognised by it. */
    fun claimBody(verifier: String, requestId: String = "", identity: IdentityKey? = null) =
        JSONObject().put("verifier", verifier)
            .also { if (identity != null && requestId.isNotEmpty()) it.put("key_proof", identity.sign(DeviceIdentity.linkMessage(requestId))) }.toString()

    fun approveUrl(server: String, requestId: String) = Pairing.apiBase(server) + "/link-phone/" + requestId

    fun parseRequestId(json: String): String = JSONObject(json).getString("request_id")

    /** The short match code (3 digits) the person must pick on the approve page; "" from a server that sends none. */
    fun parseMatchCode(json: String): String = JSONObject(json).optString("match_code", "")

    /** The request id in a return link `botphone-companion://linked?request=<id>`, or null for any other link. */
    fun requestFromLink(scheme: String?, host: String?, requestId: String?): String? =
        if (scheme == RETURN_SCHEME && host == RETURN_HOST && requestId != null && Regex("^lr_[A-Za-z0-9_-]{20,40}$").matches(requestId)) requestId else null

    sealed class Claim {
        data class Linked(val credentials: Credentials) : Claim()
        object Pending : Claim()
        object Denied : Claim()
        object Expired : Claim()
        object Used : Claim()
        data class Failed(val message: String) : Claim()
    }

    /** What the claim answer means. 200 = approved and the credential is in the body (once); 202 = still waiting for the person. */
    fun classify(status: Int, body: String): Claim = when (status) {
        200 -> try { Claim.Linked(Pairing.parseCredentials(body)) } catch (e: Exception) { Claim.Failed("Bot Phone sent an answer this app does not understand.") }
        202 -> Claim.Pending
        403 -> if (body.contains("\"denied\"")) Claim.Denied else Claim.Failed("This sign-in request is not valid. Tap Sign in again.")
        410 -> Claim.Expired
        409 -> Claim.Used
        429 -> Claim.Pending
        else -> Claim.Failed("Sign-in failed ($status).")
    }

    fun message(c: Claim): String = when (c) {
        is Claim.Denied -> "You said no on Bot Phone, so nothing was linked."
        is Claim.Expired -> "That sign-in expired (10 minutes). Tap Sign in again."
        is Claim.Used -> "That sign-in was already used. Tap Sign in again."
        is Claim.Failed -> c.message
        else -> ""
    }

    const val TTL_MS = 10 * 60 * 1000L
}

/**
 * One claim call at a time. The claim works once: a second call that runs while the first is in flight (the 2 s poll and the
 * return link arriving together) can be answered "used" after the first already linked the phone. A caller that does not get the
 * gate skips; the in-flight claim's answer, or the next poll, covers it.
 */
class ClaimGate {
    private val inFlight = AtomicBoolean(false)
    val busy: Boolean get() = inFlight.get()
    fun tryStart(): Boolean = inFlight.compareAndSet(false, true)
    fun finish() = inFlight.set(false)
}
