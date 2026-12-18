package app.botphone.iphonebridge

import org.json.JSONException
import org.json.JSONObject
import java.security.MessageDigest

data class ApiResponse(val status: Int, val body: JSONObject)

/**
 * Transport-independent control API. Every route needs `Authorization: Bearer <token>`.
 *
 *   GET  /v1/status
 *   POST /v1/park                       {}
 *   POST /v1/move                       {"dx":pts,"dy":pts}            calibrated, points
 *   POST /v1/move_counts                {"dx":counts,"dy":counts}      raw HID counts
 *   POST /v1/click                      {"button":"left|right|middle"}
 *   POST /v1/tap                        {"x":pts,"y":pts}
 *   POST /v1/swipe                      {"x1","y1","x2","y2","durationMs"}
 *   POST /v1/scroll                     {"clicks":int}
 *   POST /v1/type                       {"text":"..."}                 ASCII only
 *   POST /v1/home                       {"method":"consumer|cmdh"}
 *   POST /v1/pointer                    {"x":pts,"y":pts}              externally observed pointer position
 *   GET  /v1/calibration
 *   POST /v1/calibration                {"screenWidth","screenHeight","coarseStep","fineStep","spacingMs","gains":{"32":0.9},"samples":[...]}
 */
class Api(
    private val controller: Controller,
    private val token: String,
    private val connected: () -> Boolean,
    private val onCalibrationChanged: (Calibration) -> Unit = {},
) {
    fun handle(method: String, path: String, body: String, authorization: String?): ApiResponse {
        if (!authorized(authorization)) return error(401, "unauthorized")
        return try {
            val json = if (body.isBlank()) JSONObject() else JSONObject(body)
            synchronized(controller) { route(method, path.substringBefore('?'), json) }
        } catch (e: NotConnectedException) {
            error(409, e.message ?: "not connected")
        } catch (e: JSONException) {
            error(400, "bad json: ${e.message}")
        } catch (e: IllegalArgumentException) {
            error(400, e.message ?: "bad request")
        }
    }

    private fun authorized(header: String?): Boolean {
        val given = header?.removePrefix("Bearer ")?.takeIf { header.startsWith("Bearer ") } ?: return false
        return MessageDigest.isEqual(given.toByteArray(), token.toByteArray())
    }

    private fun route(method: String, path: String, j: JSONObject): ApiResponse {
        val get = method == "GET"
        val post = method == "POST"
        return when {
            get && path == "/v1/status" -> ok(status())
            get && path == "/v1/calibration" -> ok(calibrationJson(controller.calibration))
            post && path == "/v1/calibration" -> { setCalibration(j); ok(calibrationJson(controller.calibration)) }
            post && path == "/v1/park" -> { controller.park(); ok(status()) }
            post && path == "/v1/move" -> { controller.moveBy(j.getDouble("dx"), j.getDouble("dy")); ok(status()) }
            post && path == "/v1/move_counts" -> { controller.moveCounts(j.getInt("dx"), j.getInt("dy")); ok(status()) }
            post && path == "/v1/click" -> { controller.click(button(j.optString("button", "left"))); ok(status()) }
            post && path == "/v1/tap" -> { controller.tapAt(j.getDouble("x"), j.getDouble("y")); ok(status()) }
            post && path == "/v1/swipe" -> {
                controller.swipe(j.getDouble("x1"), j.getDouble("y1"), j.getDouble("x2"), j.getDouble("y2"), j.optLong("durationMs", 300))
                ok(status())
            }
            post && path == "/v1/scroll" -> { controller.scroll(j.getInt("clicks")); ok(status()) }
            post && path == "/v1/type" -> {
                val skipped = controller.type(j.getString("text"))
                ok(status().put("skipped", skipped))
            }
            post && path == "/v1/home" -> { controller.home(j.optString("method", "consumer")); ok(status()) }
            post && path == "/v1/pointer" -> { controller.pointer.set(j.getDouble("x"), j.getDouble("y")); ok(status()) }
            else -> error(404, "no such route")
        }
    }

    private fun button(name: String) = when (name) {
        "left" -> HidReports.BTN_LEFT
        "right" -> HidReports.BTN_RIGHT
        "middle" -> HidReports.BTN_MIDDLE
        else -> throw IllegalArgumentException("unknown button: $name")
    }

    private fun status() = JSONObject()
        .put("ok", true)
        .put("connected", connected())
        .put("absoluteMode", controller.absoluteMode)
        .put("pointer", JSONObject().put("known", controller.pointer.known).put("x", controller.pointer.x).put("y", controller.pointer.y))
        .put("screen", JSONObject().put("width", controller.calibration.screen.width).put("height", controller.calibration.screen.height))

    private fun setCalibration(j: JSONObject) {
        val cur = controller.calibration
        var gains = cur.gains
        j.optJSONObject("gains")?.let { g ->
            val map = HashMap<Int, Double>()
            g.keys().forEach { k -> map[k.toInt()] = g.getDouble(k) }
            gains = GainTable(map)
        }
        j.optJSONArray("samples")?.let { arr ->
            val samples = (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                GainSample(o.getInt("step"), o.getInt("reports"), o.getDouble("pointsMoved"))
            }
            gains = GainTable.fit(samples, gains)
        }
        val screen = ScreenSize(j.optInt("screenWidth", cur.screen.width), j.optInt("screenHeight", cur.screen.height))
        val next = Calibration(
            gains, screen,
            j.optInt("coarseStep", cur.coarseStep), j.optInt("fineStep", cur.fineStep), j.optLong("spacingMs", cur.spacingMs),
        )
        controller.setCalibration(next)
        onCalibrationChanged(next)
    }

    private fun ok(b: JSONObject) = ApiResponse(200, b)
    private fun error(code: Int, msg: String) = ApiResponse(code, JSONObject().put("ok", false).put("error", msg))

    companion object {
        fun calibrationJson(c: Calibration): JSONObject {
            val g = JSONObject()
            c.gains.entries.forEach { (k, v) -> g.put(k.toString(), v) }
            return JSONObject()
                .put("screenWidth", c.screen.width).put("screenHeight", c.screen.height)
                .put("coarseStep", c.coarseStep).put("fineStep", c.fineStep).put("spacingMs", c.spacingMs)
                .put("gains", g)
        }

        fun calibrationFromJson(s: String): Calibration {
            val j = JSONObject(s)
            val g = j.getJSONObject("gains")
            val map = HashMap<Int, Double>()
            g.keys().forEach { k -> map[k.toInt()] = g.getDouble(k) }
            return Calibration(
                GainTable(map), ScreenSize(j.getInt("screenWidth"), j.getInt("screenHeight")),
                j.getInt("coarseStep"), j.getInt("fineStep"), j.getLong("spacingMs"),
            )
        }

    }
}
