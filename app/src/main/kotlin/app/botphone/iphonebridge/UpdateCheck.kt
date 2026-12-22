package app.botphone.iphonebridge

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** "Check for updates": ask the control plane for the newest published Companion and compare versionCodes. Nothing is installed silently: a newer build opens its download link and Android's own install prompt does the rest. */
object UpdateCheck {
    data class Latest(val versionCode: Int, val versionName: String, val path: String)

    sealed class Result {
        data class Newer(val latest: Latest, val url: String) : Result()
        object UpToDate : Result()
        data class Failed(val message: String) : Result()
    }

    const val DOWNLOAD_PREFIX = "/api/v1/companion/"

    fun versionLine(name: String = BuildInfo.VERSION, code: Int = BuildInfo.CODE) = "Version $name ($code)"

    /** Null when the answer is not a usable release (missing numbers, or a download path outside the companion routes). */
    fun parse(json: String): Latest? = try {
        val j = JSONObject(json)
        val vc = j.getInt("version_code")
        val path = j.optString("url")
        if (vc <= 0 || !path.startsWith(DOWNLOAD_PREFIX) || path.contains("..") || path.contains("://")) null
        else Latest(vc, j.optString("version_name"), path)
    } catch (_: Exception) { null }

    fun decide(currentCode: Int, latest: Latest, server: String): Result =
        if (latest.versionCode > currentCode) Result.Newer(latest, Pairing.apiBase(server) + latest.path) else Result.UpToDate

    fun message(r: Result): String = when (r) {
        is Result.UpToDate -> "You're up to date."
        is Result.Newer -> "Version ${r.latest.versionName.ifEmpty { r.latest.versionCode.toString() }} (${r.latest.versionCode}) is available."
        is Result.Failed -> r.message
    }

    /** Pure part of [check]: status code and body to a result. */
    fun fromResponse(status: Int, body: String, currentCode: Int, server: String): Result = when {
        status == 404 -> Result.Failed("No update has been published yet.")
        status != 200 -> Result.Failed("Could not check for updates ($status). Try again later.")
        else -> parse(body)?.let { decide(currentCode, it, server) } ?: Result.Failed("The update information was not understood.")
    }

    /** Call from a background thread. Never throws: a network problem is a Failed result. */
    fun check(server: String, currentCode: Int = BuildInfo.CODE): Result = try {
        val c = URL(Pairing.apiBase(server) + "/api/v1/companion/latest").openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 15_000
        val code = c.responseCode
        fromResponse(code, (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty(), currentCode, server)
    } catch (_: Exception) { Result.Failed("Could not reach the server. Check your connection and try again.") }
}
