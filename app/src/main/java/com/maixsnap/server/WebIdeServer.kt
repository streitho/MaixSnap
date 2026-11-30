package com.maixsnap.server

import android.content.Context
import android.util.Log
import com.maixsnap.camera.MaixCameraController
import com.maixsnap.comm.MaixUartManager
import com.maixsnap.comm.NetworkUtil
import com.maixsnap.display.MaixDisplayBridge
import com.maixsnap.npu.MaixNnEngine
import com.maixsnap.python.PythonRunner
import com.maixsnap.vision.VirtualFs
import org.java_websocket.WebSocket
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.WebSocketServer
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Embedded MaixVision-style Web IDE HTTP Server (port 8080) + Live WebSocket Server (port 8081).
 * Works over local Wi-Fi or USB (`adb forward tcp:8080 tcp:8080 && adb forward tcp:8081 tcp:8081`).
 */
object WebIdeServer {
    private const val TAG = "WebIdeServer"
    const val HTTP_PORT = 8080
    const val WS_PORT = 8081

    private val running = AtomicBoolean(false)
    private var httpServerSocket: ServerSocket? = null
    private var wsServer: IdeWsServer? = null
    private val mjpegClients = CopyOnWriteArrayList<OutputStream>()

    @Volatile private var webIdeHtml: ByteArray = "<h1>MaixSnap Web IDE</h1>".toByteArray()
    @Volatile private var lastWsFramePushMs = 0L

    private val logListener: (String) -> Unit = { line ->
        val json = JSONObject().apply {
            put("type", "log")
            put("line", line)
        }.toString()
        wsServer?.broadcastText(json)
    }

    fun start(context: Context) {
        if (!running.compareAndSet(false, true)) return
        try {
            webIdeHtml = context.assets.open("webide/index.html").use { it.readBytes() }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load webide/index.html asset: ${e.message}")
        }

        PythonRunner.addLogListener(logListener)

        MaixDisplayBridge.onFrameJpegListener = { jpeg ->
            pushMjpegFrame(jpeg)
            val now = System.currentTimeMillis()
            if (now - lastWsFramePushMs >= 45L) { // ~22 FPS smooth WebSocket preview
                lastWsFramePushMs = now
                wsServer?.broadcastBinary(jpeg)
            }
        }

        // Start WebSocket server
        try {
            wsServer = IdeWsServer(InetSocketAddress(WS_PORT)).apply {
                isReuseAddr = true
                start()
            }
            Log.i(TAG, "WebSocket server started on :$WS_PORT")
        } catch (e: Exception) {
            Log.e(TAG, "WebSocket server failed: ${e.message}")
        }

        // Start HTTP server
        Thread({
            try {
                val ss = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(HTTP_PORT))
                }
                httpServerSocket = ss
                Log.i(TAG, "HTTP Web IDE listening on http://${NetworkUtil.getLocalIpAddress()}:$HTTP_PORT")
                while (running.get()) {
                    val sock = try { ss.accept() } catch (_: Exception) { break }
                    Thread({ handleHttpClient(sock) }, "IdeHttpClient").start()
                }
            } catch (e: Exception) {
                Log.e(TAG, "HTTP server error: ${e.message}")
            }
        }, "IdeHttpServer").start()
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        PythonRunner.removeLogListener(logListener)
        MaixDisplayBridge.onFrameJpegListener = null
        try { httpServerSocket?.close() } catch (_: Exception) {}
        httpServerSocket = null
        try { wsServer?.stop(500) } catch (_: Exception) {}
        wsServer = null
        for (os in mjpegClients) {
            try { os.close() } catch (_: Exception) {}
        }
        mjpegClients.clear()
    }

    private fun pushMjpegFrame(jpeg: ByteArray) {
        if (mjpegClients.isEmpty() || jpeg.isEmpty()) return
        val hdr = "--maixsnap\r\nContent-Type: image/jpeg\r\nContent-Length: ${jpeg.size}\r\n\r\n".toByteArray()
        val tail = "\r\n".toByteArray()
        for (os in mjpegClients) {
            try {
                os.write(hdr)
                os.write(jpeg)
                os.write(tail)
                os.flush()
            } catch (_: Exception) {
                mjpegClients.remove(os)
                try { os.close() } catch (_: Exception) {}
            }
        }
    }

    private fun handleHttpClient(sock: Socket) {
        try {
            sock.soTimeout = 30_000
            val ins = BufferedInputStream(sock.getInputStream())
            val out = sock.getOutputStream()

            val reqLine = readLine(ins) ?: run { sock.close(); return }
            val parts = reqLine.split(" ")
            if (parts.size < 2) { sock.close(); return }
            val method = parts[0].uppercase()
            val fullTarget = parts[1]
            val path = fullTarget.substringBefore("?")
            val queryStr = fullTarget.substringAfter("?", "")
            val query = parseQuery(queryStr)

            val headers = hashMapOf<String, String>()
            while (true) {
                val h = readLine(ins) ?: break
                if (h.isEmpty()) break
                val idx = h.indexOf(':')
                if (idx > 0) {
                    headers[h.substring(0, idx).trim().lowercase()] = h.substring(idx + 1).trim()
                }
            }
            val contentLength = headers["content-length"]?.toLongOrNull() ?: 0L

            if (method == "OPTIONS") {
                sendResponse(out, 204, "text/plain", ByteArray(0))
                sock.close()
                return
            }

            when {
                method == "GET" && (path == "/" || path == "/index.html") -> {
                    sendResponse(out, 200, "text/html; charset=utf-8", webIdeHtml)
                    sock.close()
                }
                method == "GET" && path == "/stream" -> {
                    val hdr = (
                        "HTTP/1.1 200 OK\r\n" +
                            "Access-Control-Allow-Origin: *\r\n" +
                            "Cache-Control: no-cache\r\n" +
                            "Content-Type: multipart/x-mixed-replace; boundary=maixsnap\r\n\r\n"
                        ).toByteArray()
                    out.write(hdr)
                    out.flush()
                    mjpegClients.add(out)
                    // Keep socket open for MJPEG streaming
                }
                method == "GET" && path == "/api/status" -> {
                    sendJson(out, 200, buildStatusJson())
                    sock.close()
                }
                method == "GET" && path == "/api/files" -> {
                    val dirName = query["dir"] ?: "scripts"
                    val dir = resolveTargetDir(dirName)
                    val arr = JSONArray()
                    dir.listFiles()?.sortedBy { it.name }?.forEach { f ->
                        if (f.isFile) {
                            arr.put(JSONObject().apply {
                                put("name", f.name)
                                put("size", f.length())
                                put("modified", f.lastModified())
                            })
                        }
                    }
                    sendJson(out, 200, JSONObject().apply {
                        put("dir", dirName)
                        put("files", arr)
                    })
                    sock.close()
                }
                method == "GET" && path == "/api/file" -> {
                    val dir = resolveTargetDir(query["dir"] ?: "scripts")
                    val name = sanitizeFileName(query["name"] ?: "")
                    val file = File(dir, name)
                    if (name.isEmpty() || !file.exists()) {
                        sendJson(out, 404, JSONObject().put("error", "File not found"))
                    } else {
                        sendResponse(out, 200, "text/plain; charset=utf-8", file.readBytes())
                    }
                    sock.close()
                }
                method == "POST" && path == "/api/file" -> {
                    val dir = resolveTargetDir(query["dir"] ?: "scripts")
                    val name = sanitizeFileName(query["name"] ?: "")
                    if (name.isEmpty()) {
                        sendJson(out, 400, JSONObject().put("error", "Missing filename"))
                    } else {
                        val dest = File(dir, name)
                        dest.parentFile?.mkdirs()
                        FileOutputStream(dest).use { fos ->
                            copyExact(ins, fos, contentLength)
                        }
                        sendJson(out, 200, JSONObject().apply {
                            put("ok", true)
                            put("name", dest.name)
                            put("size", dest.length())
                        })
                    }
                    sock.close()
                }
                method == "DELETE" && path == "/api/file" -> {
                    val dir = resolveTargetDir(query["dir"] ?: "scripts")
                    val name = sanitizeFileName(query["name"] ?: "")
                    val file = File(dir, name)
                    val deleted = name.isNotEmpty() && file.exists() && file.delete()
                    sendJson(out, 200, JSONObject().put("deleted", deleted))
                    sock.close()
                }
                method == "POST" && path == "/api/run" -> {
                    val body = readExactBytes(ins, contentLength.toInt().coerceIn(0, 2_000_000))
                    val code = String(body, Charsets.UTF_8)
                    val scriptName = headers["x-script-name"] ?: query["name"] ?: "main.py"
                    PythonRunner.runScript(code, scriptName)
                    sendJson(out, 200, JSONObject().put("ok", true).put("script", scriptName))
                    sock.close()
                }
                method == "POST" && path == "/api/stop" -> {
                    PythonRunner.stopScript()
                    sendJson(out, 200, JSONObject().put("ok", true))
                    sock.close()
                }
                method == "POST" && path == "/api/touch" -> {
                    val body = String(readExactBytes(ins, contentLength.toInt().coerceIn(0, 4096)), Charsets.UTF_8)
                    val js = JSONObject(body)
                    MaixDisplayBridge.updateTouch(
                        js.optDouble("nx", 0.0).toFloat(),
                        js.optDouble("ny", 0.0).toFloat(),
                        js.optBoolean("pressed", false)
                    )
                    sendJson(out, 200, JSONObject().put("ok", true))
                    sock.close()
                }
                method == "POST" && path == "/api/backend" -> {
                    val body = String(readExactBytes(ins, contentLength.toInt().coerceIn(0, 1024)), Charsets.UTF_8)
                    val js = JSONObject(body)
                    val b = js.optString("backend", "qnn_htp")
                    MaixNnEngine.preferredBackend = b
                    sendJson(out, 200, JSONObject().put("ok", true).put("backend", b))
                    sock.close()
                }
                else -> {
                    sendJson(out, 404, JSONObject().put("error", "Not found: $path"))
                    sock.close()
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "HTTP client closed: ${e.message}")
            try { sock.close() } catch (_: Exception) {}
        }
    }

    private fun buildStatusJson(): JSONObject {
        val npu = MaixNnEngine.getDeviceNpuInfo()
        return JSONObject().apply {
            put("app", "MaixSnap")
            put("version", "1.0.0")
            put("ip", NetworkUtil.getLocalIpAddress())
            put("httpPort", HTTP_PORT)
            put("wsPort", WS_PORT)
            put("running", PythonRunner.isRunning.value)
            put("currentScript", PythonRunner.currentScriptName.value)
            put("fps", MaixDisplayBridge.displayFps.value.toDouble())
            put("socModel", npu.socModel)
            put("socManufacturer", npu.socManufacturer)
            put("snapdragon8Gen3Plus", npu.isSnapdragon8Gen3Plus)
            put("qnnAvailable", npu.qnnAvailable)
            put("preferredBackend", MaixNnEngine.preferredBackend)
            put("activeBackend", npu.activeBackend)
            put("lastInferenceMs", npu.lastInferenceMs.toDouble())
            put("totalInferences", npu.totalInferences)
            put("cameras", JSONArray(MaixCameraController.listDevices().toList()))
            put("uartDevices", JSONArray(MaixUartManager.listDevices().toList()))
        }
    }

    private fun resolveTargetDir(dir: String): File = when (dir.lowercase()) {
        "models" -> VirtualFs.modelsDir()
        "data" -> File(VirtualFs.rootDir, "data").apply { mkdirs() }
        else -> VirtualFs.scriptsDir()
    }

    private fun sanitizeFileName(raw: String): String {
        return raw.replace("\\", "/").substringAfterLast("/").replace("..", "").trim()
    }

    private fun parseQuery(q: String): Map<String, String> {
        if (q.isBlank()) return emptyMap()
        val map = hashMapOf<String, String>()
        for (pair in q.split('&')) {
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val k = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
                val v = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                map[k] = v
            }
        }
        return map
    }

    private fun readLine(ins: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream()
        var b = ins.read()
        if (b == -1) return null
        while (b != -1) {
            if (b == '\n'.code) break
            if (b != '\r'.code) baos.write(b)
            b = ins.read()
        }
        return baos.toString("UTF-8")
    }

    private fun readExactBytes(ins: BufferedInputStream, length: Int): ByteArray {
        val out = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val n = ins.read(out, offset, length - offset)
            if (n <= 0) break
            offset += n
        }
        return if (offset == length) out else out.copyOf(offset)
    }

    private fun copyExact(ins: BufferedInputStream, fos: OutputStream, length: Long) {
        val buf = ByteArray(16384)
        var remaining = length
        while (remaining > 0) {
            val toRead = minOf(buf.size.toLong(), remaining).toInt()
            val n = ins.read(buf, 0, toRead)
            if (n <= 0) break
            fos.write(buf, 0, n)
            remaining -= n
        }
    }

    private fun sendJson(out: OutputStream, code: Int, json: JSONObject) {
        sendResponse(out, code, "application/json; charset=utf-8", json.toString().toByteArray(Charsets.UTF_8))
    }

    private fun sendResponse(out: OutputStream, code: Int, contentType: String, body: ByteArray) {
        val statusText = when (code) {
            200 -> "OK"
            204 -> "No Content"
            400 -> "Bad Request"
            404 -> "Not Found"
            else -> "Error"
        }
        val headers = "HTTP/1.1 $code $statusText\r\n" +
            "Access-Control-Allow-Origin: *\r\n" +
            "Access-Control-Allow-Methods: GET, POST, DELETE, OPTIONS\r\n" +
            "Access-Control-Allow-Headers: Content-Type, X-Script-Name\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Connection: close\r\n\r\n"
        out.write(headers.toByteArray(Charsets.US_ASCII))
        if (body.isNotEmpty()) out.write(body)
        out.flush()
    }

    private class IdeWsServer(address: InetSocketAddress) : WebSocketServer(address) {
        override fun onOpen(conn: WebSocket, handshake: ClientHandshake) {
            // Send recent console backlog
            val backlog = PythonRunner.consoleLogs.value.takeLast(40)
            for (line in backlog) {
                conn.send(JSONObject().put("type", "log").put("line", line).toString())
            }
        }

        override fun onClose(conn: WebSocket, code: Int, reason: String?, remote: Boolean) {}

        override fun onMessage(conn: WebSocket, message: String) {
            try {
                val js = JSONObject(message)
                when (js.optString("type")) {
                    "touch" -> MaixDisplayBridge.updateTouch(
                        js.optDouble("nx", 0.0).toFloat(),
                        js.optDouble("ny", 0.0).toFloat(),
                        js.optBoolean("pressed", false)
                    )
                    "stop" -> PythonRunner.stopScript()
                }
            } catch (_: Exception) {}
        }

        override fun onError(conn: WebSocket?, ex: Exception) {
            Log.w(TAG, "WS error: ${ex.message}")
        }

        override fun onStart() {}

        fun broadcastText(text: String) {
            for (c in connections) {
                if (c.isOpen) try { c.send(text) } catch (_: Exception) {}
            }
        }

        fun broadcastBinary(bytes: ByteArray) {
            val buf = ByteBuffer.wrap(bytes)
            for (c in connections) {
                if (c.isOpen) try { c.send(buf.duplicate()) } catch (_: Exception) {}
            }
        }
    }
}
