package app.botphone.iphonebridge

import org.json.JSONException
import org.json.JSONObject

/**
 * One request/response exchange of the control-plane websocket, free of any socket so it is unit tested: the control plane sends
 * {"id":n,"op":"tap","args":{...}}; the reply is {"id":n,"ok":true,"result":{...}} or {"id":n,"ok":false,"error":{"code","msg"}}.
 * Anything else (pong, junk, unknown shapes) gets no reply.
 */
class LinkSession(private val handler: OpRunner) {
    fun reply(text: String): String? {
        val m = try { JSONObject(text) } catch (e: JSONException) { return null }
        if (!m.has("id") || !m.has("op")) return null
        val id = m.optInt("id", -1)
        if (id < 0) return null
        return try {
            val res = handler.handle(m.optString("op"), m.optJSONObject("args") ?: JSONObject())
            JSONObject().put("id", id).put("ok", true).put("result", res).toString()
        } catch (e: OpError) {
            error(id, e.code, e.message ?: "")
        } catch (e: Exception) {
            error(id, "device_error", e.javaClass.simpleName)
        }
    }

    private fun error(id: Int, code: String, msg: String) =
        JSONObject().put("id", id).put("ok", false).put("error", JSONObject().put("code", code).put("msg", msg.take(300))).toString()

    companion object {
        /** The hello of "Drive my iPhone": this phone relays input. The hid_* caps are listed only while an iPhone is connected over Bluetooth HID, so the control plane can tell "paired" from "ready". */
        fun helloBridge(android: String, w: Int, h: Int, hidConnected: Boolean): String = JSONObject().put("type", "hello").put("platform", "android")
            .put("mode", "iphone_bridge").put("android", android).put("app", "companion-" + BuildInfo.VERSION).put("vc", BuildInfo.CODE)
            .put("screen", JSONObject().put("w", w).put("h", h))
            .put("caps", org.json.JSONArray(listOf("hid_status") + (if (hidConnected) BridgeOps.CAPS else emptyList()))).toString()

        /** [vaultFill]: advertise "vault_fill" only while the Companion is the phone's selected autofill service (VaultSetup). [unlock]: "unlock" only while the person has the PIN unlock on. [lock]: "lock" while the accessibility service can lock the screen (always, on Android 9+). */
        fun hello(android: String, w: Int, h: Int, vaultFill: Boolean = false, unlock: Boolean = false, lock: Boolean = false, grantPrompt: Boolean = true): String = JSONObject().put("type", "hello").put("platform", "android")
            .put("mode", "use_this_phone").put("android", android).put("app", "companion-" + BuildInfo.VERSION).put("vc", BuildInfo.CODE)
            .put("screen", JSONObject().put("w", w).put("h", h))
            .put("caps", org.json.JSONArray(listOf("screenshot", "ui", "tap", "swipe", "key", "type", "launch", "notifications", "wake", "screenshot_scaled") + (if (vaultFill) listOf("vault_fill") else emptyList()) + (if (unlock) listOf("unlock") else emptyList()) + (if (lock) listOf("lock") else emptyList()) + (if (grantPrompt) listOf("grant_prompt") else emptyList()))).toString()
    }
}
