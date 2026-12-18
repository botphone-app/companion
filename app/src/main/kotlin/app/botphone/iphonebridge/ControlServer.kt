package app.botphone.iphonebridge

import java.io.BufferedInputStream
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/** Minimal HTTP/1.1 server (one request per connection) in front of Api. LAN or `adb forward`. */
class ControlServer(private val port: Int, private val api: Api) {
    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()

    fun start() {
        val s = ServerSocket(port)
        server = s
        pool.execute {
            while (!s.isClosed) {
                try { val c = s.accept(); pool.execute { serve(c) } } catch (_: IOException) { break }
            }
        }
    }

    fun stop() {
        server?.close()
        pool.shutdownNow()
    }

    private fun serve(socket: Socket) = socket.use { sock ->
        try {
            sock.soTimeout = 10_000
            val input = BufferedInputStream(sock.getInputStream())
            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) return
            var contentLength = 0
            var auth: String? = null
            while (true) {
                val line = readLine(input) ?: return
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx < 0) continue
                val name = line.substring(0, idx).trim().lowercase()
                val value = line.substring(idx + 1).trim()
                if (name == "content-length") contentLength = value.toIntOrNull() ?: 0
                if (name == "authorization") auth = value
            }
            if (contentLength > MAX_BODY) { write(sock, ApiResponse(413, org.json.JSONObject().put("ok", false).put("error", "body too large"))); return }
            val body = ByteArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val n = input.read(body, read, contentLength - read)
                if (n < 0) break
                read += n
            }
            write(sock, api.handle(parts[0], parts[1], String(body, 0, read, Charsets.UTF_8), auth))
        } catch (_: IOException) {
        }
    }

    private fun readLine(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        while (sb.length < 8192) {
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
        }
        return null
    }

    private fun write(sock: Socket, r: ApiResponse) {
        val payload = r.body.toString().toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 ${r.status} ${if (r.status == 200) "OK" else "Error"}\r\nContent-Type: application/json\r\n" +
            "Content-Length: ${payload.size}\r\nConnection: close\r\n\r\n"
        sock.getOutputStream().apply { write(head.toByteArray()); write(payload); flush() }
    }

    companion object { const val MAX_BODY = 64 * 1024 }
}
