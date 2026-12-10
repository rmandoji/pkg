package app.pkg.graph

import android.util.Log
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/** A request as the app's routes see it. */
class Request(val method: String, val path: String, val query: String, val body: ByteArray) {
    fun text() = String(body, Charsets.UTF_8)
}

class Response(val status: Int, val contentType: String, val body: ByteArray) {
    companion object {
        fun json(status: Int, text: String) = Response(status, "application/json", text.toByteArray())
        fun error(status: Int, msg: String) =
            json(status, org.json.JSONObject().put("error", msg).toString())
        fun notFound() = error(404, "not found")
    }
}

/**
 * Minimal HTTP/1.1 server on 127.0.0.1 only (one request per connection), standing in for server.py.
 * The WebView loads the page from it, so index.html's relative fetch() calls work unchanged.
 */
class HttpServer(private val port: Int, private val handler: (Request) -> Response) {
    private val pool = Executors.newCachedThreadPool()
    private var socket: ServerSocket? = null

    fun start() {
        val s = ServerSocket(port, 50, InetAddress.getByName("127.0.0.1"))
        socket = s
        Thread({
            while (!s.isClosed) {
                try {
                    val c = s.accept()
                    pool.execute { serve(c) }
                } catch (e: Exception) {
                    if (!s.isClosed) Log.w(TAG, "accept failed", e)
                }
            }
        }, "http-accept").start()
    }

    fun stop() { socket?.close() }

    private fun serve(c: Socket) {
        c.use { sock ->
            try {
                sock.soTimeout = 30 * 60 * 1000
                val input = BufferedInputStream(sock.getInputStream())
                val requestLine = readLine(input) ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val headers = HashMap<String, String>()
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    val i = line.indexOf(':')
                    if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
                }
                val len = headers["content-length"]?.toIntOrNull() ?: 0
                val body = ByteArray(len)
                var read = 0
                while (read < len) {
                    val n = input.read(body, read, len - read)
                    if (n < 0) break
                    read += n
                }
                val target = parts[1]
                val q = target.indexOf('?')
                val path = java.net.URLDecoder.decode(if (q >= 0) target.substring(0, q) else target, "UTF-8")
                val query = if (q >= 0) target.substring(q + 1) else ""
                val resp = try {
                    handler(Request(parts[0], path, query, body))
                } catch (e: Exception) {
                    Log.e(TAG, "handler failed for $path", e)
                    Response.error(500, e.message ?: e.toString())
                }
                write(sock.getOutputStream(), resp)
            } catch (e: Exception) {
                Log.w(TAG, "connection failed", e)
            }
        }
    }

    private fun write(out: OutputStream, r: Response) {
        val head = "HTTP/1.1 ${r.status} ${reason(r.status)}\r\n" +
            "Content-Type: ${r.contentType}\r\n" +
            "Content-Length: ${r.body.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        out.write(head.toByteArray())
        out.write(r.body)
        out.flush()
    }

    private fun readLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (buf.size() == 0) null else buf.toString("UTF-8")
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
        }
        return buf.toString("UTF-8")
    }

    private fun reason(s: Int) = when (s) {
        200 -> "OK"; 400 -> "Bad Request"; 404 -> "Not Found"; 500 -> "Internal Server Error"
        502 -> "Bad Gateway"; 503 -> "Service Unavailable"; else -> "Status"
    }

    companion object { const val TAG = "HttpServer" }
}
