package com.hambalapps.agymobile.data.engine

import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class McpTelemetry(
    val connected: Boolean = false,
    val toolCallCount: Int = 0,
    val lastToolName: String = ""
)

data class McpHttpReply(
    val statusCode: Int,
    val reason: String,
    val body: String,
    val sessionId: String? = null
)

/**
 * Native Kotlin MCP Streamable HTTP (`POST /mcp`) handler embedded inside [ArtemisBridgeServer].
 * Eliminates the fragile Node.js / `node_modules` stdio middleman so `agy` gets all 17
 * `android_*` tools immediately with zero extra toolchain installation.
 */
object ArtemisMcpHandler {
    private const val PROTOCOL_VERSION_DEFAULT = "2025-03-26"
    private val sessionId: String = "artemis-${UUID.randomUUID()}"

    private val _telemetry = MutableStateFlow(McpTelemetry())
    val telemetry: StateFlow<McpTelemetry> = _telemetry.asStateFlow()

    private val keyeventToGlobal = mapOf(
        "KEYCODE_BACK" to "back",
        "KEYCODE_HOME" to "home",
        "KEYCODE_APP_SWITCH" to "recents",
        "KEYCODE_NOTIFICATION" to "notifications"
    )

    fun handleJsonRpc(rawBody: String): McpHttpReply {
        val req = runCatching { JSONObject(rawBody) }.getOrNull()
            ?: return McpHttpReply(
                statusCode = 200,
                reason = "OK",
                body = errorResponse(JSONObject.NULL, -32700, "Parse error").toString(),
                sessionId = sessionId
            )

        val hasId = req.has("id") && !req.isNull("id")
        val id: Any = if (hasId) req.opt("id") ?: JSONObject.NULL else JSONObject.NULL
        val method = req.optString("method")
        val params = req.optJSONObject("params") ?: JSONObject()

        if (!hasId) {
            if (method == "notifications/initialized") {
                _telemetry.update { it.copy(connected = true) }
            }
            return McpHttpReply(
                statusCode = 202,
                reason = "Accepted",
                body = "",
                sessionId = sessionId
            )
        }

        val replyObj = when (method) {
            "initialize" -> {
                _telemetry.update { it.copy(connected = true) }
                val negotiated = params.optString("protocolVersion").ifBlank { PROTOCOL_VERSION_DEFAULT }
                successResponse(
                    id = id,
                    result = JSONObject().apply {
                        put("protocolVersion", negotiated)
                        put(
                            "capabilities",
                            JSONObject().put("tools", JSONObject().put("listChanged", false))
                        )
                        put(
                            "serverInfo",
                            JSONObject()
                                .put("name", "android-control")
                                .put("version", "2.1.0")
                        )
                    }
                )
            }

            "ping" -> successResponse(id, JSONObject())

            "tools/list" -> {
                _telemetry.update { it.copy(connected = true) }
                successResponse(id, JSONObject().put("tools", buildToolDefinitions()))
            }

            "tools/call" -> {
                val toolName = params.optString("name")
                val args = params.optJSONObject("arguments") ?: JSONObject()
                _telemetry.update {
                    it.copy(
                        connected = true,
                        toolCallCount = it.toolCallCount + 1,
                        lastToolName = toolName
                    )
                }
                val result = executeTool(toolName, args)
                successResponse(id, result)
            }

            else -> errorResponse(id, -32601, "Method not found: $method")
        }

        return McpHttpReply(
            statusCode = 200,
            reason = "OK",
            body = replyObj.toString(),
            sessionId = sessionId
        )
    }

    private fun executeTool(name: String, args: JSONObject): JSONObject {
        val svc = ArtemisAccessibilityService.instance

        if (name == "android_status") {
            val hud = OverlayControlBus.state.value
            val status = JSONObject().apply {
                put("accessibilityEnabled", svc != null)
                put("apiLevel", Build.VERSION.SDK_INT)
                put("canTakeScreenshot", Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                put("foregroundPackage", ArtemisAccessibilityService.foregroundPackage)
                put("hudVisible", hud.visible)
                put("pausedByUser", hud.isPausedByUser)
                put("mcpConnected", _telemetry.value.connected)
                put("mcpToolCallCount", _telemetry.value.toolCallCount)
            }
            return textResult(status.toString(2), isError = false)
        }

        if (name == "android_clear_annotations") {
            OverlayControlBus.clearAnnotations()
            return textResult(JSONObject().put("ok", true).toString(2), isError = false)
        }

        if (name == "android_hud_status") {
            val hudPayload = ArtemisBridgeServer.executeHudJson(args)
            return textResult(hudPayload.toString(2), isError = false)
        }

        if (svc == null) {
            return textResult(
                "Antigravity ARTEMIS Control Accessibility Service is not enabled. Ask the user to enable it in Android Accessibility Settings (Customizations → MCP & CLI).",
                isError = true
            )
        }

        return when (name) {
            "android_ui_tree" -> {
                val snap = svc.captureUiTree()
                val summary = formatCompactUiTreeForPrompt(snap.foregroundPackage, snap.nodes, maxNodes = 80)
                val nodesArr = JSONArray()
                snap.nodes.forEach { nodesArr.put(it.toJson()) }
                val meta = JSONObject().apply {
                    put("backend", "artemis_accessibility")
                    put("foregroundPackage", snap.foregroundPackage)
                    put("screenWidth", snap.screenWidth)
                    put("screenHeight", snap.screenHeight)
                    put("nodeCount", snap.nodes.size)
                    put("screenSummary", summary)
                    put("nodes", nodesArr)
                }
                textResult(meta.toString(2), isError = false)
            }

            "android_observe" -> {
                val annotateSom = args.optBoolean("annotateSom", true)
                val includeScreenshot = args.optBoolean("includeScreenshot", true)
                val maxWidth = args.optInt("maxWidth", 720).coerceIn(320, 1440)
                val snap = svc.captureUiTree()
                val appLabel = snap.foregroundPackage.substringAfterLast('.').ifBlank { "screen" }
                OverlayControlBus.updateStep(
                    phase = OverlayHudPhase.OBSERVING,
                    caption = "Observing $appLabel…",
                    recordHistory = true,
                    autoShowIfEnabled = true
                )

                val content = JSONArray()
                var shotError: String? = null
                if (includeScreenshot) {
                    val (shot, err) = svc.captureScreenshot(
                        annotateSom = annotateSom,
                        nodes = snap.nodes,
                        maxWidth = maxWidth,
                        quality = 75
                    )
                    if (shot != null) {
                        content.put(
                            JSONObject()
                                .put("type", "image")
                                .put("data", shot.base64)
                                .put("mimeType", shot.mimeType)
                        )
                    } else {
                        shotError = err
                    }
                }

                val nodesArr = JSONArray()
                snap.nodes.forEach { nodesArr.put(it.toJson()) }
                val meta = JSONObject().apply {
                    put("backend", "artemis_accessibility")
                    put("foregroundPackage", snap.foregroundPackage)
                    put("screenWidth", snap.screenWidth)
                    put("screenHeight", snap.screenHeight)
                    put("nodeCount", snap.nodes.size)
                    put("screenSummary", formatCompactUiTreeForPrompt(snap.foregroundPackage, snap.nodes, maxNodes = 80))
                    if (!shotError.isNullOrBlank()) put("screenshotNote", shotError)
                    put("nodes", nodesArr)
                }
                content.put(JSONObject().put("type", "text").put("text", meta.toString(2)))
                JSONObject().put("content", content).put("isError", false)
            }

            "android_open_app" -> {
                val req = JSONObject()
                    .put("action", "open_app")
                    .put("query", args.optString("query"))
                val res = ArtemisBridgeServer.executeActionJson(svc, req)
                textResult(res.toString(2), isError = !res.optBoolean("ok", false))
            }

            "android_scroll_to_text" -> {
                val req = JSONObject()
                    .put("action", "scroll_to_text")
                    .put("text", args.optString("text"))
                    .put("direction", args.optString("direction", "down"))
                    .put("maxScrolls", args.optInt("maxScrolls", 12))
                    .put("tapWhenFound", args.optBoolean("tapWhenFound", false))
                    .put("exact", args.optBoolean("exact", false))
                val res = ArtemisBridgeServer.executeActionJson(svc, req)
                textResult(res.toString(2), isError = !res.optBoolean("ok", false))
            }

            "android_tap_element" -> {
                val req = JSONObject()
                    .put("action", "tap_element")
                    .put("index", args.optInt("index", -1))
                    .put("waitSettleMs", args.optLong("waitSettleMs", 500L))
                val res = ArtemisBridgeServer.executeActionJson(svc, req)
                textResult(res.toString(2), isError = !res.optBoolean("ok", false))
            }

            "android_tap_text" -> {
                val req = JSONObject()
                    .put("action", "tap_text")
                    .put("text", args.optString("text"))
                    .put("exact", args.optBoolean("exact", false))
                    .put("waitSettleMs", args.optLong("waitSettleMs", 500L))
                val res = ArtemisBridgeServer.executeActionJson(svc, req)
                textResult(res.toString(2), isError = !res.optBoolean("ok", false))
            }

            "android_tap_id" -> {
                val req = JSONObject()
                    .put("action", "tap_id")
                    .put("resourceId", args.optString("resourceId"))
                    .put("waitSettleMs", args.optLong("waitSettleMs", 500L))
                val res = ArtemisBridgeServer.executeActionJson(svc, req)
                textResult(res.toString(2), isError = !res.optBoolean("ok", false))
            }

            "android_tap" -> {
                val req = JSONObject()
                    .put("action", "tap")
                    .put("x", args.optInt("x"))
                    .put("y", args.optInt("y"))
                    .put("waitSettleMs", args.optLong("waitSettleMs", 400L))
                val res = ArtemisBridgeServer.executeActionJson(svc, req)
                textResult(res.toString(2), isError = !res.optBoolean("ok", false))
            }

            "android_long_press" -> {
                val req = JSONObject()
                    .put("action", "long_press")
                    .put("x", args.optInt("x"))
                    .put("y", args.optInt("y"))
                    .put("durationMs", args.optLong("durationMs", 650L))
                val res = ArtemisBridgeServer.executeActionJson(svc, req)
                textResult(res.toString(2), isError = !res.optBoolean("ok", false))
            }

            "android_swipe" -> {
                val req = JSONObject()
                    .put("action", "swipe")
                    .put("x1", args.optInt("x1"))
                    .put("y1", args.optInt("y1"))
                    .put("x2", args.optInt("x2"))
                    .put("y2", args.optInt("y2"))
                    .put("durationMs", args.optLong("durationMs", 300L))
                val res = ArtemisBridgeServer.executeActionJson(svc, req)
                textResult(res.toString(2), isError = !res.optBoolean("ok", false))
            }

            "android_scroll" -> {
                val req = JSONObject()
                    .put("action", "scroll")
                    .put("direction", args.optString("direction", "down"))
                    .put("waitSettleMs", args.optLong("waitSettleMs", 450L))
                val res = ArtemisBridgeServer.executeActionJson(svc, req)
                textResult(res.toString(2), isError = !res.optBoolean("ok", false))
            }

            "android_type" -> {
                val req = JSONObject()
                    .put("action", "type")
                    .put("text", args.optString("text"))
                    .put("clearFirst", args.optBoolean("clearFirst", true))
                if (args.has("index") && !args.isNull("index")) {
                    req.put("index", args.optInt("index"))
                }
                val res = ArtemisBridgeServer.executeActionJson(svc, req)
                textResult(res.toString(2), isError = !res.optBoolean("ok", false))
            }

            "android_keyevent" -> {
                val keycode = args.optString("keycode").trim().uppercase()
                val globalName = keyeventToGlobal[keycode]
                    ?: return textResult(
                        "Unsupported rootless keyevent \"$keycode\". Supported: KEYCODE_HOME, KEYCODE_BACK, KEYCODE_APP_SWITCH, KEYCODE_NOTIFICATION.",
                        isError = true
                    )
                val req = JSONObject()
                    .put("action", "global")
                    .put("name", globalName)
                    .put("waitSettleMs", 350L)
                val res = ArtemisBridgeServer.executeActionJson(svc, req)
                textResult(res.toString(2), isError = !res.optBoolean("ok", false))
            }

            "android_annotate" -> {
                val res = ArtemisBridgeServer.executeAnnotateJson(svc, args)
                textResult(res.toString(2), isError = !res.optBoolean("ok", false))
            }

            else -> textResult("Unknown tool: $name", isError = true)
        }
    }

    private fun successResponse(id: Any, result: JSONObject): JSONObject =
        JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", id)
            .put("result", result)

    private fun errorResponse(id: Any, code: Int, message: String): JSONObject =
        JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", id)
            .put("error", JSONObject().put("code", code).put("message", message))

    private fun textResult(text: String, isError: Boolean): JSONObject =
        JSONObject()
            .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text)))
            .put("isError", isError)

    private fun prop(type: String, desc: String): JSONObject =
        JSONObject().put("type", type).put("description", desc)

    private fun toolDef(
        name: String,
        description: String,
        properties: JSONObject = JSONObject(),
        required: List<String> = emptyList()
    ): JSONObject {
        val schema = JSONObject()
            .put("type", "object")
            .put("properties", properties)
        if (required.isNotEmpty()) {
            schema.put("required", JSONArray(required))
        }
        return JSONObject()
            .put("name", name)
            .put("description", description)
            .put("inputSchema", schema)
    }

    private fun buildToolDefinitions(): JSONArray = JSONArray().apply {
        put(
            toolDef(
                "android_status",
                "Get active ARTEMIS Accessibility status, foreground package, HUD visibility, pause state, and MCP call count."
            )
        )
        put(
            toolDef(
                "android_ui_tree",
                "Fastest (~30ms) way to inspect native Android screens: returns compact indexed UI nodes and screenSummary. Prefer over android_observe for native apps."
            )
        )
        put(
            toolDef(
                "android_observe",
                "Multimodal observation returning a Set-of-Mark annotated screenshot (numbered boxes [0], [1], ...) plus indexed UI nodes. Use when visual/image grounding is needed.",
                JSONObject()
                    .put("annotateSom", prop("boolean", "Overlay numbered Set-of-Mark badges (default true)"))
                    .put("includeScreenshot", prop("boolean", "Include JPEG screenshot (default true)"))
                    .put("maxWidth", prop("integer", "Max screenshot width in px (320-1440, default 720)"))
            )
        )
        put(
            toolDef(
                "android_open_app",
                "Open any installed Android app by human name (e.g. 'Contacts', 'WhatsApp', 'Settings', 'YouTube') or exact package name. Returns updated screenSummary.",
                JSONObject().put("query", prop("string", "App label or package name")),
                listOf("query")
            )
        )
        put(
            toolDef(
                "android_scroll_to_text",
                "Fast compound search: scrolls a list locally on-device in ONE call until text/contentDesc appears or end-of-list is reached. Optionally taps the match.",
                JSONObject()
                    .put("text", prop("string", "Text or content description to find"))
                    .put("direction", prop("string", "Scroll direction: down, up, left, or right (default down)"))
                    .put("maxScrolls", prop("integer", "Max scroll attempts (1-30, default 12)"))
                    .put("tapWhenFound", prop("boolean", "Tap immediately when found (default false)"))
                    .put("exact", prop("boolean", "Require exact match (default false)")),
                listOf("text")
            )
        )
        put(
            toolDef(
                "android_tap_element",
                "Semantically tap a UI element by its index from android_ui_tree / android_observe / screenSummary. Returns updated screenSummary.",
                JSONObject()
                    .put("index", prop("integer", "Element index"))
                    .put("waitSettleMs", prop("integer", "Wait after tap for UI settle (default 500)")),
                listOf("index")
            )
        )
        put(
            toolDef(
                "android_tap_text",
                "Semantically find and tap a visible element by its text or contentDescription. Returns updated screenSummary.",
                JSONObject()
                    .put("text", prop("string", "Visible text or description"))
                    .put("exact", prop("boolean", "Exact match (default false)"))
                    .put("waitSettleMs", prop("integer", "Wait after tap (default 500)")),
                listOf("text")
            )
        )
        put(
            toolDef(
                "android_tap_id",
                "Semantically find and tap a visible element by Android view resource-id (full or short suffix).",
                JSONObject()
                    .put("resourceId", prop("string", "View resource-id"))
                    .put("waitSettleMs", prop("integer", "Wait after tap (default 500)")),
                listOf("resourceId")
            )
        )
        put(
            toolDef(
                "android_tap",
                "Tap screen coordinates (x, y) using Accessibility gesture dispatch.",
                JSONObject()
                    .put("x", prop("integer", "X pixel coordinate"))
                    .put("y", prop("integer", "Y pixel coordinate")),
                listOf("x", "y")
            )
        )
        put(
            toolDef(
                "android_long_press",
                "Long-press screen coordinates (x, y).",
                JSONObject()
                    .put("x", prop("integer", "X pixel coordinate"))
                    .put("y", prop("integer", "Y pixel coordinate"))
                    .put("durationMs", prop("integer", "Hold duration in ms (default 650)")),
                listOf("x", "y")
            )
        )
        put(
            toolDef(
                "android_swipe",
                "Swipe from (x1, y1) to (x2, y2).",
                JSONObject()
                    .put("x1", prop("integer", "Start X"))
                    .put("y1", prop("integer", "Start Y"))
                    .put("x2", prop("integer", "End X"))
                    .put("y2", prop("integer", "End Y"))
                    .put("durationMs", prop("integer", "Swipe duration in ms (default 300)")),
                listOf("x1", "y1", "x2", "y2")
            )
        )
        put(
            toolDef(
                "android_scroll",
                "Scroll screen up, down, left, or right. Returns updated screenSummary.",
                JSONObject()
                    .put("direction", prop("string", "up, down, left, or right"))
                    .put("waitSettleMs", prop("integer", "Wait after scroll (default 450)")),
                listOf("direction")
            )
        )
        put(
            toolDef(
                "android_type",
                "Type full Unicode/emoji/multiline text via ACTION_SET_TEXT into the focused field or element index.",
                JSONObject()
                    .put("text", prop("string", "Text to enter"))
                    .put("index", prop("integer", "Optional editable element index"))
                    .put("clearFirst", prop("boolean", "Replace existing text (default true)")),
                listOf("text")
            )
        )
        put(
            toolDef(
                "android_keyevent",
                "Trigger a global Android navigation action: KEYCODE_HOME, KEYCODE_BACK, KEYCODE_APP_SWITCH, KEYCODE_NOTIFICATION.",
                JSONObject().put("keycode", prop("string", "Keycode name")),
                listOf("keycode")
            )
        )
        put(
            toolDef(
                "android_annotate",
                "Draw non-blocking visual overlays (box, arrow, callout, pulse) on screen to highlight elements or guide the user.",
                JSONObject()
                    .put(
                        "annotations",
                        JSONObject()
                            .put("type", "array")
                            .put("description", "Array of {type, elementIndex?, bounds?, x?, y?, fromX?, fromY?, label?, color?, durationMs?}")
                    )
                    .put("clearPrevious", prop("boolean", "Replace previous drawings (default true)")),
                listOf("annotations")
            )
        )
        put(
            toolDef(
                "android_clear_annotations",
                "Clear all active on-screen visual annotations."
            )
        )
        put(
            toolDef(
                "android_hud_status",
                "Show/hide the Floating HUD, update its caption, or check pausedByUser.",
                JSONObject()
                    .put("visible", prop("boolean", "Show or hide HUD"))
                    .put("caption", prop("string", "Status text for HUD pill"))
                    .put("phase", prop("string", "IDLE, OBSERVING, ACTING, LISTENING, SPEAKING, PAUSED, or ERROR"))
            )
        )
    }
}
