package app.botphone.iphonebridge

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class Credentials(val deviceId: String, val credential: String, val phoneName: String)

/** Pairing and unpairing over plain HTTPS to the control plane (the same credential then opens the websocket). */
object Pairing {
    fun apiBase(server: String) = server.trim().trimEnd('/').let { if (it.contains("://")) it else "https://$it" }

    fun wsUrl(server: String): String {
        val b = apiBase(server)
        return (if (b.startsWith("https://")) "wss://" + b.removePrefix("https://") else "ws://" + b.removePrefix("http://")) + "/device"
    }

    fun pairBody(code: String, label: String, identity: IdentityKey? = null, mode: String = "use_this_phone") =
        JSONObject().put("code", code.trim()).put("label", label.trim().ifEmpty { "My phone" }.take(40))
            .put("platform", "android").put("mode", mode).also { j ->
                if (identity != null) j.put("device_key", identity.publicKeyB64()).put("key_proof", identity.sign(DeviceIdentity.pairMessage(code)))
            }.toString()

    fun parseCredentials(json: String): Credentials {
        val j = JSONObject(json)
        return Credentials(j.getString("device_id"), j.getString("credential"), j.getString("phone_name"))
    }

    /** Throws IllegalStateException with a short message on a refusal. Call from a background thread. */
    fun pair(server: String, code: String, label: String, mode: String = "use_this_phone"): Credentials {
        val c = URL(apiBase(server) + "/api/v1/devices/pair").openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.connectTimeout = 10_000; c.readTimeout = 15_000; c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(pairBody(code, label, DeviceIdentity.get(), mode).toByteArray()) }
        val ok = c.responseCode == 200
        val body = (if (ok) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
        if (!ok) throw IllegalStateException(if (c.responseCode == 403) "That code is wrong, used or expired." else "Pairing failed (${c.responseCode}).")
        return parseCredentials(body)
    }

    private fun post(url: String, body: String): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.connectTimeout = 10_000; c.readTimeout = 15_000; c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(body.toByteArray()) }
        val code = c.responseCode
        return code to ((if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty())
    }

    /** Browser sign-in, step 1: ask for a link request; returns its id. Throws IllegalStateException with a short message. */
    fun startLink(server: String, challenge: String, label: String): Pair<String, String> {
        val (code, body) = post(apiBase(server) + "/api/v1/devices/link-requests", LinkSignIn.startBody(challenge, label, DeviceIdentity.get()))
        if (code == 429) throw IllegalStateException("Too many tries. Wait a minute and tap Sign in again.")
        if (code != 200) throw IllegalStateException("Could not start sign-in ($code).")
        return LinkSignIn.parseRequestId(body) to LinkSignIn.parseMatchCode(body)
    }

    /** Browser sign-in, step 2 (poll or deep-link return): collect the credential once the person approved. */
    fun claimLink(server: String, requestId: String, verifier: String): LinkSignIn.Claim {
        val (code, body) = post(apiBase(server) + "/api/v1/devices/link-requests/" + requestId + "/claim", LinkSignIn.claimBody(verifier, requestId, DeviceIdentity.get()))
        return LinkSignIn.classify(code, body)
    }

    /** Tells the control plane to forget this phone (best effort: the credential is deleted locally either way). */
    fun unlink(server: String, credential: String): Boolean = try {
        val c = URL(apiBase(server) + "/api/v1/devices/self").openConnection() as HttpURLConnection
        c.requestMethod = "DELETE"; c.connectTimeout = 8_000; c.readTimeout = 8_000
        c.setRequestProperty("Authorization", "Bearer $credential")
        c.responseCode == 200
    } catch (e: Exception) { false }
}
