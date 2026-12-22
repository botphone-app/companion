package app.botphone.iphonebridge

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class Credentials(val deviceId: String, val credential: String, val phoneName: String)

/** Linking (browser sign-in) and unlinking over plain HTTPS to the control plane (the credential then opens the websocket). */
object Pairing {
    fun apiBase(server: String) = server.trim().trimEnd('/').let { if (it.contains("://")) it else "https://$it" }

    fun wsUrl(server: String): String {
        val b = apiBase(server)
        return (if (b.startsWith("https://")) "wss://" + b.removePrefix("https://") else "ws://" + b.removePrefix("http://")) + "/device"
    }

    fun parseCredentials(json: String): Credentials {
        val j = JSONObject(json)
        return Credentials(j.getString("device_id"), j.getString("credential"), j.getString("phone_name"))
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
    fun startLink(server: String, challenge: String, label: String, mode: String = LinkSignIn.MODE_USE_THIS_PHONE): Pair<String, String> {
        val (code, body) = post(apiBase(server) + "/api/v1/devices/link-requests", LinkSignIn.startBody(challenge, label, DeviceIdentity.get(), mode))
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
