package com.hambalapps.agymobile.data.engine

import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors

/**
 * Localhost-only HTTP & native MCP Streamable HTTP bridge (`127.0.0.1`) exposing
 * [ArtemisAccessibilityService] directly to `agy` (`POST /mcp`) and legacy REST clients,
 * protected by a per-process 32-byte `X-Agy-Token`.
 */
object ArtemisBridgeServer {
    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    var localPort: Int = 0
        private set

    val localToken: String by lazy {
        ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    }

    private val executor = Executors.newCachedThreadPool { r ->
        Thread(r, "ArtemisBridgeServer").apply { isDaemon = true }
    }

    fun start(): Int {
        if (localPort > 0 && serverSocket?.isClosed == false) return localPort
        synchronized(this) {
            if (localPort > 0 && serverSocket?.isClosed == false) return localPort
            return runCatching {
                val ss = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
                serverSocket = ss
                localPort = ss.localPort
                executor.execute {
                    runCatching {
                        while (!ss.isClosed) {
                            val client = runCatching { ss.accept() }.getOrNull() ?: break
                            executor.execute { runCatching { handleClient(client) } }
                        }
                    }
                }
                localPort
            }.getOrDefault(0)
        }
    }

    internal fun isValidToken(provided: String, expected: String): Boolean {
        if (provided.isEmpty() || expected.isEmpty()) return false
        return MessageDigest.isEqual(
            provided.toByteArray(Charsets.UTF_8),
            expected.toByteArray(Charsets.UTF_8)
        )
    }

    internal fun parseHttpRequestLine(line: String): Pair<String, String> {
        val parts = line.trim().split(" ")
        val method = parts.getOrNull(0)?.uppercase().orEmpty()
        val path = parts.getOrNull(1)?.substringBefore('?').orEmpty()
        return method to path
    }

    private fun extractQueryToken(rawTarget: String): String {
        val qIdx = rawTarget.indexOf('?')
        if (qIdx < 0) return ""
        val query = rawTarget.substring(qIdx + 1)
        for (pair in query.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val k = pair.substring(0, eq)
            if (k == "token") {
                return runCatching { URLDecoder.decode(pair.substring(eq + 1), "UTF-8") }.getOrDefault("")
            }
        }
        return ""
    }

    private fun handleClient(socket: Socket) {
        socket.use { sock ->
            sock.soTimeout = 35_000
            val inp = BufferedInputStream(sock.getInputStream())
            val headerBytes = readHttpHeaderBytes(inp) ?: return
            val headerText = String(headerBytes, Charsets.US_ASCII)
            val lines = headerText.split("\r\n")
            val requestLine = lines.firstOrNull() ?: return
            val rawTarget = requestLine.trim().split(" ").getOrNull(1).orEmpty()
            val (method, path) = parseHttpRequestLine(requestLine)

            var contentLength = -1
            var isChunked = false
            var providedToken = ""
            for (line in lines.drop(1)) {
                val colon = line.indexOf(':')
                if (colon <= 0) continue
                val key = line.substring(0, colon).trim()
                val value = line.substring(colon + 1).trim()
                when {
                    key.equals("Content-Length", ignoreCase = true) -> {
                        contentLength = value.toIntOrNull() ?: -1
                    }
                    key.equals("Transfer-Encoding", ignoreCase = true) -> {
                        if (value.contains("chunked", ignoreCase = true)) {
                            isChunked = true
                        }
                    }
                    key.equals("X-Agy-Token", ignoreCase = true) -> {
                        providedToken = value
                    }
                }
            }

            if (providedToken.isEmpty()) {
                providedToken = extractQueryToken(rawTarget)
            }

            if (!isValidToken(providedToken, localToken)) {
                sendJson(sock, 403, "Forbidden", JSONObject().put("ok", false).put("error", "Forbidden"))
                return
            }

            val bodyBytes = when {
                isChunked -> readChunkedBody(inp, maxBytes = 2 * 1024 * 1024)
                contentLength > 0 -> readExactBytes(inp, contentLength.coerceAtMost(2 * 1024 * 1024))
                else -> ByteArray(0)
            }
            val bodyText = String(bodyBytes, Charsets.UTF_8)

            when {
                path == "/mcp" && method == "POST" -> {
                    val reply = ArtemisMcpHandler.handleJsonRpc(bodyText)
                    sendRaw(
                        sock = sock,
                        code = reply.statusCode,
                        reason = reply.reason,
                        contentType = if (reply.body.isEmpty()) null else "application/json; charset=utf-8",
                        body = reply.body.toByteArray(Charsets.UTF_8),
                        extraHeaders = reply.sessionId?.let { mapOf("Mcp-Session-Id" to it) }.orEmpty()
                    )
                }

                path == "/mcp" && method == "GET" -> {
                    sendRaw(
                        sock = sock,
                        code = 405,
                        reason = "Method Not Allowed",
                        contentType = "application/json; charset=utf-8",
                        body = "{\"error\":\"Use POST for MCP Streamable HTTP\"}".toByteArray(Charsets.UTF_8),
                        extraHeaders = mapOf("Allow" to "POST, DELETE")
                    )
                }

                path == "/mcp" && method == "DELETE" -> {
                    sendJson(sock, 200, "OK", JSONObject().put("ok", true))
                }

                method == "GET" && path == "/status" -> {
                    val svc = ArtemisAccessibilityService.instance
                    val hudState = OverlayControlBus.state.value
                    val mcpTel = ArtemisMcpHandler.telemetry.value
                    val payload = JSONObject().apply {
                        put("connected", svc != null)
                        put("apiLevel", Build.VERSION.SDK_INT)
                        put("canTakeScreenshot", Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                        put("foregroundPackage", ArtemisAccessibilityService.foregroundPackage)
                        put("lastUiChangeMs", ArtemisAccessibilityService.lastUiChangeMs)
                        put("hudVisible", hudState.visible)
                        put("pausedByUser", hudState.isPausedByUser)
                        put("mcpConnected", mcpTel.connected)
                        put("mcpToolCallCount", mcpTel.toolCallCount)
                    }
                    sendJson(sock, 200, "OK", payload)
                }

                method == "POST" && path == "/observe" -> {
                    val svc = ArtemisAccessibilityService.instance
                    if (svc == null) {
                        sendJson(
                            sock,
                            503,
                            "Service Unavailable",
                            JSONObject().put("ok", false).put("error", "Accessibility service not enabled")
                        )
                        return
                    }
                    val req = if (bodyText.isNotBlank()) {
                        runCatching { JSONObject(bodyText) }.getOrDefault(JSONObject())
                    } else {
                        JSONObject()
                    }
                    val annotateSom = req.optBoolean("annotateSom", true)
                    val includeScreenshot = req.optBoolean("includeScreenshot", true)
                    val maxWidth = req.optInt("maxWidth", 720)
                    val quality = req.optInt("quality", 75)

                    val snapshot = svc.captureUiTree()
                    val appLabel = snapshot.foregroundPackage.substringAfterLast('.').ifBlank { "screen" }
                    OverlayControlBus.updateStep(
                        phase = OverlayHudPhase.OBSERVING,
                        caption = "Observing $appLabel…",
                        recordHistory = true,
                        autoShowIfEnabled = true
                    )
                    val nodeArray = JSONArray()
                    snapshot.nodes.forEach { nodeArray.put(it.toJson()) }

                    val payload = JSONObject().apply {
                        put("ok", true)
                        put("foregroundPackage", snapshot.foregroundPackage)
                        put("screenWidth", snapshot.screenWidth)
                        put("screenHeight", snapshot.screenHeight)
                        put("nodeCount", snapshot.nodes.size)
                        put("nodes", nodeArray)
                    }

                    if (includeScreenshot) {
                        val (shot, shotErr) = svc.captureScreenshot(
                            annotateSom = annotateSom,
                            nodes = snapshot.nodes,
                            maxWidth = maxWidth,
                            quality = quality
                        )
                        if (shot != null) {
                            payload.put("screenshotBase64", shot.base64)
                            payload.put("mimeType", shot.mimeType)
                            payload.put("screenshotWidth", shot.width)
                            payload.put("screenshotHeight", shot.height)
                        } else if (!shotErr.isNullOrBlank()) {
                            payload.put("screenshotError", shotErr)
                        }
                    }

                    sendJson(sock, 200, "OK", payload)
                }

                method == "POST" && path == "/action" -> {
                    val svc = ArtemisAccessibilityService.instance
                    if (svc == null) {
                        sendJson(
                            sock,
                            503,
                            "Service Unavailable",
                            JSONObject().put("ok", false).put("error", "Accessibility service not enabled")
                        )
                        return
                    }
                    val req = runCatching { JSONObject(bodyText) }.getOrNull()
                    if (req == null) {
                        sendJson(sock, 400, "Bad Request", JSONObject().put("ok", false).put("error", "Invalid JSON body"))
                        return
                    }
                    val payload = executeActionJson(svc, req)
                    val isOkOrPaused = payload.optBoolean("ok", false) || payload.optBoolean("paused", false)
                    sendJson(
                        sock,
                        if (isOkOrPaused) 200 else 400,
                        if (isOkOrPaused) "OK" else "Bad Request",
                        payload
                    )
                }

                method == "POST" && path == "/annotate" -> {
                    val svc = ArtemisAccessibilityService.instance
                    if (svc == null) {
                        sendJson(
                            sock,
                            503,
                            "Service Unavailable",
                            JSONObject().put("ok", false).put("error", "Accessibility service not enabled")
                        )
                        return
                    }
                    val req = runCatching { JSONObject(bodyText) }.getOrNull()
                    if (req == null) {
                        sendJson(sock, 400, "Bad Request", JSONObject().put("ok", false).put("error", "Invalid JSON body"))
                        return
                    }
                    sendJson(sock, 200, "OK", executeAnnotateJson(svc, req))
                }

                method == "POST" && path == "/annotate/clear" -> {
                    OverlayControlBus.clearAnnotations()
                    sendJson(sock, 200, "OK", JSONObject().put("ok", true))
                }

                method == "POST" && path == "/hud" -> {
                    val req = if (bodyText.isNotBlank()) {
                        runCatching { JSONObject(bodyText) }.getOrDefault(JSONObject())
                    } else {
                        JSONObject()
                    }
                    sendJson(sock, 200, "OK", executeHudJson(req))
                }

                else -> {
                    sendJson(sock, 404, "Not Found", JSONObject().put("ok", false).put("error", "Not found"))
                }
            }
        }
    }

    internal fun executeActionJson(svc: ArtemisAccessibilityService, req: JSONObject): JSONObject {
        val action = req.optString("action").trim().lowercase()
        val outcome = dispatchAction(svc, req)
        return JSONObject().apply {
            put("ok", outcome.ok)
            put("message", outcome.message)
            outcome.method?.let { put("method", it) }
            if (OverlayControlBus.state.value.isPausedByUser && outcome.method == "paused_gate") {
                put("paused", true)
            }
            var postPkg = ArtemisAccessibilityService.foregroundPackage
            if (outcome.ok && req.optBoolean("returnState", true)) {
                val postSnap = svc.captureUiTree()
                postPkg = postSnap.foregroundPackage.ifBlank { postPkg }
                put("foregroundPackage", postSnap.foregroundPackage)
                put("nodeCount", postSnap.nodes.size)
                put("keyboardOpen", postSnap.keyboardOpen)
                put(
                    "screenSummary",
                    formatCompactUiTreeForPrompt(
                        foregroundPackage = postSnap.foregroundPackage,
                        nodes = postSnap.nodes,
                        maxNodes = 60,
                        keyboardOpen = postSnap.keyboardOpen
                    )
                )
            }
            if (action != "wait_settle") {
                HudMemoryStore.recordAction(
                    action = action,
                    ok = outcome.ok,
                    summary = outcome.message,
                    packageName = postPkg
                )
            }
        }
    }

    internal fun executeAnnotateJson(svc: ArtemisAccessibilityService, req: JSONObject): JSONObject {
        val clearPrevious = req.optBoolean("clearPrevious", true)
        val arr = req.optJSONArray("annotations") ?: JSONArray()
        val specs = ArrayList<RawAnnotationSpec>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val boundsObj = obj.optJSONObject("bounds")
            val bounds = boundsObj?.let {
                ArtemisBounds(
                    left = it.optInt("left"),
                    top = it.optInt("top"),
                    right = it.optInt("right"),
                    bottom = it.optInt("bottom")
                )
            }
            specs.add(
                RawAnnotationSpec(
                    type = obj.optString("type", "box"),
                    elementIndex = if (obj.has("elementIndex") && !obj.isNull("elementIndex")) obj.optInt("elementIndex") else null,
                    bounds = bounds,
                    x = if (obj.has("x") && !obj.isNull("x")) obj.optDouble("x").toFloat() else null,
                    y = if (obj.has("y") && !obj.isNull("y")) obj.optDouble("y").toFloat() else null,
                    fromX = if (obj.has("fromX") && !obj.isNull("fromX")) obj.optDouble("fromX").toFloat() else null,
                    fromY = if (obj.has("fromY") && !obj.isNull("fromY")) obj.optDouble("fromY").toFloat() else null,
                    label = obj.optString("label").takeIf { it.isNotBlank() },
                    color = obj.optString("color").takeIf { it.isNotBlank() },
                    durationMs = obj.optLong("durationMs", 6000L)
                )
            )
        }
        val count = svc.resolveAndSetAnnotations(specs, clearPrevious = clearPrevious)
        val firstLabel = specs.firstOrNull { !it.label.isNullOrBlank() }?.label
        OverlayControlBus.updateStep(
            phase = OverlayHudPhase.ACTING,
            caption = firstLabel?.take(36) ?: "Highlighted $count item${if (count == 1) "" else "s"}",
            recordHistory = true,
            autoShowIfEnabled = true
        )
        return JSONObject().put("ok", true).put("count", count)
    }

    internal fun executeHudJson(req: JSONObject): JSONObject {
        if (req.has("visible") && !req.isNull("visible")) {
            if (req.optBoolean("visible")) {
                OverlayControlBus.showHud(req.optString("caption").takeIf { it.isNotBlank() })
            } else {
                OverlayControlBus.hideHud()
            }
        }
        val caption = req.optString("caption").takeIf { it.isNotBlank() }
        val phaseStr = req.optString("phase").trim().uppercase()
        val phase = runCatching { OverlayHudPhase.valueOf(phaseStr) }.getOrNull()
        if (caption != null) {
            OverlayControlBus.updateStep(
                phase = phase ?: OverlayControlBus.state.value.phase,
                caption = caption,
                recordHistory = true,
                autoShowIfEnabled = false
            )
        }
        val hudState = OverlayControlBus.state.value
        return JSONObject()
            .put("ok", true)
            .put("visible", hudState.visible)
            .put("pausedByUser", hudState.isPausedByUser)
            .put("caption", hudState.caption)
    }

    private fun dispatchAction(svc: ArtemisAccessibilityService, req: JSONObject): ArtemisActionOutcome {
        val action = req.optString("action").trim().lowercase()
        val waitSettleMs = req.optLong("waitSettleMs", 600L)

        // Enforce human-in-the-loop Pause / Take Over safety gate on mutating actions
        if (action != "wait_settle" && OverlayControlBus.state.value.isPausedByUser) {
            OverlayControlBus.updateStep(
                phase = OverlayHudPhase.PAUSED,
                caption = "Paused — user took over",
                recordHistory = false
            )
            return ArtemisActionOutcome(
                ok = false,
                message = "Paused — user took over control from the Floating HUD. Wait for the user to resume or ask before acting.",
                method = "paused_gate"
            )
        }

        val stepCaption = when (action) {
            "tap_element" -> "Tapping #${req.optInt("index", -1)}"
            "tap_text" -> "Tapping \"${req.optString("text").take(22)}\""
            "tap_id" -> "Tapping ${req.optString("resourceId").substringAfterLast('/')}"
            "tap" -> "Tapping (${req.optInt("x")}, ${req.optInt("y")})"
            "long_press" -> "Long-pressing screen"
            "swipe" -> "Swiping screen"
            "gesture_path" -> "Tracing gesture path"
            "scroll" -> "Scrolling ${req.optString("direction", "down")}"
            "scroll_to_text" -> "Finding \"${req.optString("text").take(20)}\""
            "type" -> "Typing text…"
            "global" -> "Pressing ${req.optString("name")}"
            "launch_app" -> "Opening ${req.optString("packageName").substringAfterLast('.')}"
            "open_app" -> "Opening ${req.optString("query").take(20)}"
            else -> null
        }
        if (stepCaption != null) {
            OverlayControlBus.updateStep(
                phase = OverlayHudPhase.ACTING,
                caption = stepCaption,
                recordHistory = true,
                autoShowIfEnabled = true
            )
        }

        return when (action) {
            "tap_element" -> {
                if (!req.has("index")) ArtemisActionOutcome(false, "Missing index")
                else svc.tapElement(req.optInt("index", -1), waitSettleMs)
            }
            "tap_text" -> svc.tapText(
                query = req.optString("text"),
                exact = req.optBoolean("exact", false),
                waitSettleMs = waitSettleMs
            )
            "tap_id" -> svc.tapId(
                resourceId = req.optString("resourceId"),
                waitSettleMs = waitSettleMs
            )
            "tap" -> svc.tapCoords(req.optInt("x"), req.optInt("y"), waitSettleMs)
            "long_press" -> svc.longPressCoords(
                req.optInt("x"),
                req.optInt("y"),
                req.optLong("durationMs", 650L),
                waitSettleMs
            )
            "swipe" -> svc.swipe(
                req.optInt("x1"),
                req.optInt("y1"),
                req.optInt("x2"),
                req.optInt("y2"),
                req.optLong("durationMs", 300L),
                waitSettleMs
            )
            "gesture_path" -> {
                val arr = req.optJSONArray("points")
                val points = if (arr != null) {
                    buildList {
                        for (i in 0 until arr.length()) {
                            val pt = arr.optJSONObject(i) ?: continue
                            if (pt.has("x") && pt.has("y")) {
                                add(pt.optDouble("x").toFloat() to pt.optDouble("y").toFloat())
                            }
                        }
                    }
                } else {
                    emptyList()
                }
                svc.gesturePath(
                    points = points,
                    durationMs = req.optLong("durationMs", 500L),
                    waitSettleMs = waitSettleMs
                )
            }
            "scroll" -> svc.scroll(
                direction = req.optString("direction", "down"),
                waitSettleMs = waitSettleMs,
                elementIndex = if (req.has("index") && !req.isNull("index")) req.optInt("index") else null
            )
            "scroll_to_text" -> svc.scrollToText(
                query = req.optString("text"),
                direction = req.optString("direction", "down"),
                maxScrolls = req.optInt("maxScrolls", 12),
                tapWhenFound = req.optBoolean("tapWhenFound", false),
                exact = req.optBoolean("exact", false)
            )
            "type" -> svc.typeText(
                text = req.optString("text"),
                index = if (req.has("index") && !req.isNull("index")) req.optInt("index") else null,
                clearFirst = req.optBoolean("clearFirst", true),
                pressEnter = req.optBoolean("pressEnter", false),
                waitSettleMs = waitSettleMs
            )
            "global" -> svc.globalAction(req.optString("name"), waitSettleMs)
            "wait_settle" -> {
                svc.waitForUiSettle(
                    timeoutMs = req.optLong("timeoutMs", 1500L),
                    quietWindowMs = req.optLong("quietWindowMs", 250L)
                )
                ArtemisActionOutcome(true, "UI settled", method = "waitForUiSettle")
            }
            "launch_app" -> svc.launchApp(req.optString("packageName"), waitSettleMs)
            "open_app" -> svc.openAppByName(req.optString("query"), waitSettleMs.coerceAtLeast(800L))
            else -> ArtemisActionOutcome(false, "Unknown action: $action")
        }
    }

    private fun sendJson(sock: Socket, code: Int, reason: String, body: JSONObject) {
        sendRaw(
            sock = sock,
            code = code,
            reason = reason,
            contentType = "application/json; charset=utf-8",
            body = body.toString().toByteArray(Charsets.UTF_8)
        )
    }

    private fun sendRaw(
        sock: Socket,
        code: Int,
        reason: String,
        contentType: String?,
        body: ByteArray,
        extraHeaders: Map<String, String> = emptyMap()
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
        if (contentType != null) {
            sb.append("Content-Type: ").append(contentType).append("\r\n")
        }
        extraHeaders.forEach { (k, v) ->
            sb.append(k).append(": ").append(v).append("\r\n")
        }
        sb.append("Content-Length: ").append(body.size).append("\r\n")
        sb.append("Connection: close\r\n\r\n")
        sock.getOutputStream().write(sb.toString().toByteArray(Charsets.US_ASCII))
        if (body.isNotEmpty()) {
            sock.getOutputStream().write(body)
        }
        sock.getOutputStream().flush()
    }

    private fun readHttpHeaderBytes(inp: BufferedInputStream): ByteArray? {
        val out = ByteArrayOutputStream(512)
        var state = 0
        while (out.size() < 32_768) {
            val b = inp.read()
            if (b == -1) return null
            out.write(b)
            state = when (state) {
                0 -> if (b == '\r'.code) 1 else 0
                1 -> if (b == '\n'.code) 2 else if (b == '\r'.code) 1 else 0
                2 -> if (b == '\r'.code) 3 else 0
                3 -> if (b == '\n'.code) return out.toByteArray() else if (b == '\r'.code) 1 else 0
                else -> 0
            }
        }
        return null
    }

    private fun readExactBytes(inp: BufferedInputStream, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        val buf = ByteArray(length)
        var off = 0
        while (off < length) {
            val n = inp.read(buf, off, length - off)
            if (n <= 0) break
            off += n
        }
        return if (off == length) buf else buf.copyOf(off)
    }

    private fun readChunkedBody(inp: BufferedInputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        while (out.size() < maxBytes) {
            val sizeLine = readLineCrlf(inp) ?: break
            val chunkSize = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: break
            if (chunkSize <= 0) {
                // Consume trailing CRLF after 0-length terminator
                readLineCrlf(inp)
                break
            }
            val safeSize = chunkSize.coerceAtMost(maxBytes - out.size())
            val chunk = readExactBytes(inp, safeSize)
            out.write(chunk)
            // Skip remaining chunk bytes if truncated and trailing CRLF
            if (chunkSize > safeSize) {
                readExactBytes(inp, chunkSize - safeSize)
            }
            readLineCrlf(inp)
        }
        return out.toByteArray()
    }

    private fun readLineCrlf(inp: BufferedInputStream): String? {
        val sb = StringBuilder()
        var prev = -1
        while (sb.length < 4096) {
            val b = inp.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) {
                return if (prev == '\r'.code && sb.isNotEmpty()) sb.substring(0, sb.length - 1) else sb.toString()
            }
            sb.append(b.toChar())
            prev = b
        }
        return sb.toString()
    }
}
