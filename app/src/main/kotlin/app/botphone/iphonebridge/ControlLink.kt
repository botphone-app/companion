package app.botphone.iphonebridge

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The one outbound websocket to the control plane (no inbound port): connects with the device credential, says hello, answers
 * requests one at a time through LinkSession, pings every 25 s, and reconnects with backoff. Close codes 4401 (unknown credential)
 * and 4403 (revoked) end it for good and call onRevoked, so the app forgets the credential.
 */
class ControlLink(
    private val url: String,
    private val credential: String,
    private val session: LinkSession,
    private val hello: () -> String,
    private val onState: (String) -> Unit,
    private val onRevoked: () -> Unit,
) {
    private val http = OkHttpClient.Builder().pingInterval(25, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS).build()
    private val worker = Executors.newSingleThreadExecutor()
    private val timer = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var ws: WebSocket? = null
    @Volatile private var stopped = false
    private var backoffS = 2L

    fun start() { stopped = false; connect() }

    /** Says hello again on the open socket (the caps changed); the control plane replaces the stored hello. */
    fun resendHello() { ws?.send(hello()) }

    /** One text frame on the open socket (the person's answer to a grant prompt); false when it is not connected. */
    fun send(text: String): Boolean = ws?.send(text) == true

    fun stop() {
        stopped = true
        ws?.close(1000, "stopped"); ws = null
        timer.shutdownNow(); worker.shutdownNow()
        http.dispatcher.executorService.shutdown()
        onState("Stopped")
    }

    private fun connect() {
        if (stopped) return
        onState("Connecting")
        ws = http.newWebSocket(Request.Builder().url(url).header("Authorization", "Bearer $credential").build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                backoffS = 2
                webSocket.send(hello())
                onState("Connected")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                worker.execute { session.reply(text)?.let { webSocket.send(it) } }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, reason) }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = ended(code)

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                // a refused handshake (bad credential) arrives as an HTTP 403 failure before any close frame
                ended(if (response?.code == 403 || response?.code == 401) 4401 else -1)
            }
        })
    }

    private fun ended(code: Int) {
        if (stopped) return
        if (code == 4401 || code == 4403) { stopped = true; onState("Unlinked"); onRevoked(); return }
        if (code == 4409) { stopped = true; onState("Another connection took over this phone"); return }
        onState("Offline, retrying")
        val wait = backoffS
        backoffS = (backoffS * 2).coerceAtMost(60)
        timer.schedule({ connect() }, wait, TimeUnit.SECONDS)
    }
}
