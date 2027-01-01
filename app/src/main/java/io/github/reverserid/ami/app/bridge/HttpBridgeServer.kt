package io.github.reverserid.ami.app.bridge

import android.util.Log
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Minimal dependency-free HTTP/1.1 server (PROTOCOL.md §5).
 *
 * Binds 127.0.0.1 only by default; with [bindAll] it binds 0.0.0.0 so hosts on the same
 * network can connect directly (token auth still applies per settings).
 *
 * java.net.ServerSocket + accept thread + fixed worker pool (4). Content-Length request
 * bodies up to 8 MiB are supported; every response is JSON with `Connection: close`.
 * A malformed request can never kill the accept loop: per-connection work is fully guarded.
 */
internal class HttpBridgeServer(
    private val port: Int,
    private val handler: (Request) -> Response,
    /** Bind to 0.0.0.0 (all interfaces) instead of 127.0.0.1. Token auth still applies per settings. */
    private val bindAll: Boolean = false,
) {
    companion object {
        private const val TAG = "DxHttpBridge"
        private const val MAX_BODY_BYTES = 8 * 1024 * 1024
        private const val MAX_LINE_BYTES = 8 * 1024
        private const val MAX_HEADERS = 100
        private const val SOCKET_TIMEOUT_MS = 30_000
        private const val BACKLOG = 16
    }

    class Request(
        val method: String,
        /** Path without query string, URL-decoded. */
        val path: String,
        /** Query parameters, URL-decoded; first occurrence wins. Keys lower-cased. */
        private val query: Map<String, String>,
        /** Request headers; keys lower-cased. */
        private val headers: Map<String, String>,
        private val body: ByteArray,
    ) {
        fun header(name: String): String? = headers[name.lowercase(Locale.ROOT)]

        fun queryParam(name: String): String? = query[name.lowercase(Locale.ROOT)]

        fun bodyJson(): org.json.JSONObject? {
            if (body.isEmpty()) return null
            return try {
                org.json.JSONObject(String(body, Charsets.UTF_8))
            } catch (t: Throwable) {
                null
            }
        }
    }

    class Response(val status: Int, val jsonBody: String) {
        companion object {
            fun json(status: Int, body: org.json.JSONObject): Response = Response(status, body.toString())
            fun error(status: Int, message: String): Response =
                Response(status, org.json.JSONObject().put("error", message).toString())
        }
    }

    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var running = false
    private var acceptThread: Thread? = null
    private val workerIndex = AtomicInteger(0)
    private var workers: ExecutorService? = null

    val isRunning: Boolean get() = running

    /** Binds (127.0.0.1 or 0.0.0.0 per [bindAll]):port and starts accepting. Throws IOException when the port is taken. */
    @Throws(IOException::class)
    fun start() {
        if (running) return
        val socket = ServerSocket()
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(InetAddress.getByName(if (bindAll) "0.0.0.0" else "127.0.0.1"), port), BACKLOG)
        serverSocket = socket
        running = true
        workers = Executors.newFixedThreadPool(4) { r ->
            Thread(r, "dx-bridge-http-${workerIndex.incrementAndGet()}").apply { isDaemon = true }
        }
        acceptThread = Thread({
            acceptLoop(socket)
        }, "dx-bridge-http-accept").apply {
            isDaemon = true
            start()
        }
    }

    /** Stops accepting and closes the listening socket. Safe to call repeatedly. */
    fun stop() {
        running = false
        try {
            serverSocket?.close()
        } catch (t: Throwable) {
            Log.w(TAG, "close: ${t.message}")
        }
        serverSocket = null
        acceptThread?.let { t ->
            try {
                t.join(1_000)
            } catch (ie: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        acceptThread = null
        workers?.shutdownNow()
        workers = null
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running) {
            val client = try {
                socket.accept()
            } catch (se: SocketException) {
                if (running) Log.w(TAG, "accept: ${se.message}")
                break
            } catch (t: Throwable) {
                if (running) Log.w(TAG, "accept: ${t.message}")
                continue
            }
            try {
                client.soTimeout = SOCKET_TIMEOUT_MS
                workers?.execute { handleConnection(client) } ?: client.close()
            } catch (t: Throwable) {
                Log.w(TAG, "dispatch: ${t.message}")
                try {
                    client.close()
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun handleConnection(client: Socket) {
        try {
            client.use { sock ->
                val input = BufferedInputStream(sock.getInputStream())
                val output = sock.getOutputStream()
                val request = try {
                    readRequest(input)
                } catch (t: Throwable) {
                    writeResponse(output, Response.error(400, "bad request: ${t.message ?: t.javaClass.simpleName}"))
                    return
                } ?: return // peer closed before sending anything

                val response = try {
                    handler(request)
                } catch (t: Throwable) {
                    Log.e(TAG, "handler ${request.method} ${request.path}: ${t.message}", t)
                    Response.error(500, "internal error: ${t.message ?: t.javaClass.simpleName}")
                }
                writeResponse(output, response)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "connection: ${t.message}")
        }
    }

    /** Parses one HTTP/1.1 request; null when the peer closed the connection without sending a line. */
    private fun readRequest(input: InputStream): Request? {
        val requestLine = readLine(input) ?: return null
        if (requestLine.isEmpty()) return null
        val parts = requestLine.split(' ')
        if (parts.size < 3) throw IOException("malformed request line")
        val method = parts[0].uppercase(Locale.ROOT)
        val rawTarget = parts[1]

        val path: String
        val query = LinkedHashMap<String, String>()
        val qIdx = rawTarget.indexOf('?')
        if (qIdx >= 0) {
            path = urlDecode(rawTarget.substring(0, qIdx))
            parseQuery(rawTarget.substring(qIdx + 1), query)
        } else {
            path = urlDecode(rawTarget)
        }

        val headers = LinkedHashMap<String, String>()
        var headerCount = 0
        while (true) {
            val line = readLine(input) ?: throw IOException("connection closed in headers")
            if (line.isEmpty()) break
            if (++headerCount > MAX_HEADERS) throw IOException("too many headers")
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val name = line.substring(0, colon).trim().lowercase(Locale.ROOT)
            val value = line.substring(colon + 1).trim()
            if (name.isNotEmpty() && !headers.containsKey(name)) headers[name] = value
        }

        var body = ByteArray(0)
        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
        if (contentLength > MAX_BODY_BYTES) throw IOException("body too large")
        if (contentLength > 0) {
            body = readExactly(input, contentLength)
        } else if (headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true) {
            body = readChunked(input)
        }
        return Request(method, path, query, headers, body)
    }

    private fun parseQuery(raw: String, into: MutableMap<String, String>) {
        if (raw.isEmpty()) return
        for (pair in raw.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val key: String
            val value: String
            if (eq >= 0) {
                key = urlDecode(pair.substring(0, eq)).lowercase(Locale.ROOT)
                value = urlDecode(pair.substring(eq + 1))
            } else {
                key = urlDecode(pair).lowercase(Locale.ROOT)
                value = ""
            }
            if (key.isNotEmpty() && !into.containsKey(key)) into[key] = value
        }
    }

    private fun urlDecode(s: String): String = try {
        URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
    } catch (t: Throwable) {
        s
    }

    /** Reads one CRLF/LF-terminated ASCII line without consuming past it; null on immediate EOF. */
    private fun readLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream(128)
        var prev = -1
        var first = true
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (first) null else String(buf.toByteArray(), Charsets.UTF_8)
            }
            first = false
            if (b == '\n'.code) {
                val bytes = buf.toByteArray()
                val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, Charsets.UTF_8)
            }
            buf.write(b)
            if (buf.size() > MAX_LINE_BYTES) throw IOException("line too long")
            prev = b
        }
    }

    private fun readExactly(input: InputStream, length: Int): ByteArray {
        val out = ByteArray(length)
        var off = 0
        while (off < length) {
            val n = input.read(out, off, length - off)
            if (n == -1) throw IOException("connection closed in body")
            off += n
        }
        return out
    }

    private fun readChunked(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = (readLine(input) ?: throw IOException("connection closed in chunked body")).trim()
            val size = sizeLine.substringBefore(';').trim().toIntOrNull(16)
                ?: throw IOException("bad chunk size")
            if (size == 0) {
                // Consume trailing headers (usually none) until blank line.
                while (true) {
                    val trailer = readLine(input) ?: break
                    if (trailer.isEmpty()) break
                }
                break
            }
            if (out.size() + size > MAX_BODY_BYTES) throw IOException("body too large")
            out.write(readExactly(input, size))
            readLine(input) // CRLF after chunk payload
        }
        return out.toByteArray()
    }

    private fun writeResponse(output: OutputStream, response: Response) {
        val bodyBytes = response.jsonBody.toByteArray(Charsets.UTF_8)
        val statusText = when (response.status) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            413 -> "Payload Too Large"
            500 -> "Internal Server Error"
            503 -> "Service Unavailable"
            else -> "Status"
        }
        val head = "HTTP/1.1 ${response.status} $statusText\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bodyBytes.size}\r\n" +
            "Connection: close\r\n" +
            "\r\n"
        output.write(head.toByteArray(Charsets.UTF_8))
        output.write(bodyBytes)
        output.flush()
    }
}
