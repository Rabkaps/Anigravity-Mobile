package com.hambalapps.agymobile.data.engine

import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors

/**
 * Localhost-only HTTP bridge (`127.0.0.1`) exposing [ArtemisAccessibilityService] to
 * `android-control-mcp.js`, protected by a per-process 32-byte `X-Agy-Token`.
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

    private fun handleClient(socket: Socket) {
        socket.use { sock ->
            sock.soTimeout = 15_000
            val inp = BufferedInputStream(sock.getInputStream())
            val headerBytes = readHttpHeaderBytes(inp) ?: return
            val headerText = String(headerBytes, Charsets.US_ASCII)
            val lines = headerText.split("\r\n")
            val requestLine = lines.firstOrNull() ?: return
            val (method, path) = parseHttpRequestLine(requestLine)

            var contentLength = 0
            var providedToken = ""
            for (line in lines.drop(1)) {
                val colon = line.indexOf(':')
                if (colon <= 0) continue
                val key = line.substring(0, colon).trim()
                val value = line.substring(colon + 1).trim()
                when {
                    key.equals("Content-Length", ignoreCase = true) -> {
                        contentLength = value.toIntOrNull() ?: 0
                    }
                    key.equals("X-Agy-Token", ignoreCase = true) -> {
                        providedToken = value
                    }
                }
            }

            if (!isValidToken(providedToken, localToken)) {
                sendJson(sock, 403, "Forbidden", JSONObject().put("ok", false).put("error", "Forbidden"))
                return
            }

            val bodyBytes = readExactBytes(inp, contentLength.coerceIn(0, 2 * 1024 * 1024))
            val bodyText = String(bodyBytes, Charsets.UTF_8)

            when {
                method == "GET" && path == "/status" -> {
                    val svc = ArtemisAccessibilityService.instance
                    val payload = JSONObject().apply {
                        put("connected", svc != null)
                        put("apiLevel", Build.VERSION.SDK_INT)
                        put("canTakeScreenshot", Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                        put("foregroundPackage", ArtemisAccessibilityService.foregroundPackage)
                        put("lastUiChangeMs", ArtemisAccessibilityService.lastUiChangeMs)
                        val hudState = OverlayControlBus.state.value
                        put("hudVisible", hudState.visible)
                        put("pausedByUser", hudState.isPausedByUser)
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
                    val outcome = dispatchAction(svc, req)
                    val payload = JSONObject().apply {
                        put("ok", outcome.ok)
                        put("message", outcome.message)
                        outcome.method?.let { put("method", it) }
                        if (OverlayControlBus.state.value.isPausedByUser && outcome.method == "paused_gate") {
                            put("paused", true)
                        }
                        if (outcome.ok && req.optBoolean("returnState", true)) {
                            val postSnap = svc.captureUiTree()
                            put("foregroundPackage", postSnap.foregroundPackage)
                            put("nodeCount", postSnap.nodes.size)
                            put(
                                "screenSummary",
                                formatCompactUiTreeForPrompt(
                                    postSnap.foregroundPackage,
                                    postSnap.nodes,
                                    maxNodes = 60
                                )
                            )
                        }
                    }
                    sendJson(
                        sock,
                        if (outcome.ok || outcome.method == "paused_gate") 200 else 400,
                        if (outcome.ok || outcome.method == "paused_gate") "OK" else "Bad Request",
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
                    sendJson(sock, 200, "OK", JSONObject().put("ok", true).put("count", count))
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
                    sendJson(
                        sock,
                        200,
                        "OK",
                        JSONObject()
                            .put("ok", true)
                            .put("visible", hudState.visible)
                            .put("pausedByUser", hudState.isPausedByUser)
                            .put("caption", hudState.caption)
                    )
                }

                else -> {
                    sendJson(sock, 404, "Not Found", JSONObject().put("ok", false).put("error", "Not found"))
                }
            }
        }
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
            "scroll" -> svc.scroll(req.optString("direction", "down"), waitSettleMs)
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
        val bytes = body.toString().toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 $code $reason\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        sock.getOutputStream().write(header.toByteArray(Charsets.US_ASCII))
        sock.getOutputStream().write(bytes)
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
}
