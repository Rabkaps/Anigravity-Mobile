package com.hambalapps.agymobile.data.engine

import kotlin.math.roundToInt

data class CalloutBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
)

/**
 * Places a floating callout tooltip near (anchorX, anchorY), preferring above the anchor
 * and flipping below when top space is tight, while clamping strictly within screen bounds.
 */
fun clampCalloutPosition(
    anchorX: Float,
    anchorY: Float,
    boxW: Float,
    boxH: Float,
    screenW: Int,
    screenH: Int,
    marginPx: Float = 16f,
    gapPx: Float = 14f,
    preferAbove: Boolean = true
): CalloutBox {
    val safeW = boxW.coerceAtLeast(1f)
    val safeH = boxH.coerceAtLeast(1f)
    val maxLeft = (screenW - safeW - marginPx).coerceAtLeast(marginPx)
    val maxTop = (screenH - safeH - marginPx).coerceAtLeast(marginPx)

    val left = (anchorX - safeW / 2f).coerceIn(marginPx, maxLeft)
    val aboveTop = anchorY - safeH - gapPx
    val belowTop = anchorY + gapPx

    val desiredTop = if (preferAbove) {
        if (aboveTop >= marginPx) aboveTop else belowTop
    } else {
        if (belowTop + safeH <= screenH - marginPx) belowTop else aboveTop
    }
    val top = desiredTop.coerceIn(marginPx, maxTop)

    return CalloutBox(
        left = left,
        top = top,
        right = left + safeW,
        bottom = top + safeH
    )
}

/**
 * Resolves the starting point of an annotation arrow. If explicit coordinates are omitted,
 * picks a clean diagonal offset pointing inward from the side with more free screen space.
 */
fun computeArrowStart(
    targetX: Float,
    targetY: Float,
    explicitFromX: Float?,
    explicitFromY: Float?,
    screenW: Int,
    screenH: Int,
    offsetPx: Float = 140f,
    marginPx: Float = 24f
): Pair<Float, Float> {
    if (explicitFromX != null && explicitFromY != null) {
        return explicitFromX to explicitFromY
    }
    val dx = if (targetX > screenW * 0.5f) -offsetPx else offsetPx
    val dy = if (targetY > screenH * 0.5f) -offsetPx * 0.75f else offsetPx * 0.75f
    val maxX = (screenW - marginPx).coerceAtLeast(marginPx)
    val maxY = (screenH - marginPx).coerceAtLeast(marginPx)
    return (targetX + dx).coerceIn(marginPx, maxX) to (targetY + dy).coerceIn(marginPx, maxY)
}

/**
 * Annotations with durationMs <= 0 persist until explicitly cleared.
 */
fun isAnnotationExpired(
    createdAtMs: Long,
    durationMs: Long,
    nowMs: Long
): Boolean = durationMs > 0L && (nowMs - createdAtMs) >= durationMs

/**
 * Snaps a floating orb horizontally to either the left or right screen edge.
 */
fun snapOrbToHorizontalEdge(
    currentX: Float,
    orbWidth: Int,
    screenW: Int,
    edgeMarginPx: Int
): Int {
    val centerX = currentX + orbWidth / 2f
    val rightX = (screenW - orbWidth - edgeMarginPx).coerceAtLeast(edgeMarginPx)
    return if (centerX < screenW / 2f) edgeMarginPx else rightX
}

fun parseHexColorArgb(raw: String?): Int? {
    val s = raw?.trim()?.removePrefix("#") ?: return null
    if (s.length != 6 && s.length != 8) return null
    val parsed = s.toLongOrNull(16) ?: return null
    return if (s.length == 6) {
        (0xFF000000L or parsed).toInt()
    } else {
        parsed.toInt()
    }
}

fun stripMarkdownForSpeech(raw: String, maxChars: Int = 280): String {
    val cleaned = raw
        .replace(Regex("```[\\s\\S]*?```"), " code block omitted. ")
        .replace(Regex("`([^`]+)`"), "$1")
        .replace(Regex("\\[([^\\]]+)]\\([^)]+\\)"), "$1")
        .replace(Regex("https?://\\S+"), "link")
        .replace(Regex("/[A-Za-z0-9._/-]{20,}")) { match ->
            match.value.substringAfterLast('/').ifBlank { "file" }
        }
        .replace(Regex("[*_~>#]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
    if (cleaned.length <= maxChars) return cleaned
    val cut = cleaned.take(maxChars)
    val lastSpace = cut.lastIndexOf(' ')
    return (if (lastSpace > maxChars / 2) cut.take(lastSpace) else cut).trimEnd('.', ',', ';') + "…"
}

sealed interface FastOverlayCommand {
    data class GlobalAction(val name: String, val label: String) : FastOverlayCommand
    data class Scroll(val direction: String, val label: String) : FastOverlayCommand
    data object ClearAnnotations : FastOverlayCommand
    data object Pause : FastOverlayCommand
    data object Resume : FastOverlayCommand
}

/**
 * Matches standalone single-intent navigation/control commands spoken or typed from the
 * Floating HUD so they execute immediately (<50ms) without an LLM round-trip.
 * Multi-step commands (e.g. "go home and open YouTube") return null and go to `agy`.
 */
fun matchFastOverlayCommand(rawText: String): FastOverlayCommand? {
    var normalized = rawText
        .lowercase()
        .trim()
        .trim('.', ',', '!', '?')
        .replace(Regex("\\s+"), " ")
    if (normalized.isEmpty()) return null

    val prefixes = listOf(
        "hey antigravity ",
        "hey agy ",
        "antigravity ",
        "agy ",
        "could you please ",
        "can you please ",
        "could you ",
        "can you ",
        "please "
    )
    for (p in prefixes) {
        if (normalized.startsWith(p)) {
            normalized = normalized.removePrefix(p).trim()
            break
        }
    }
    val suffixes = listOf(" please", " now")
    for (s in suffixes) {
        if (normalized.endsWith(s)) {
            normalized = normalized.removeSuffix(s).trim()
            break
        }
    }

    return when (normalized) {
        "home", "go home", "home screen", "go to home", "go to home screen", "take me home", "press home" ->
            FastOverlayCommand.GlobalAction("home", "Home")
        "back", "go back", "navigate back", "press back" ->
            FastOverlayCommand.GlobalAction("back", "Back")
        "recents", "recent apps", "open recents", "app switcher", "overview" ->
            FastOverlayCommand.GlobalAction("recents", "Recents")
        "notifications", "open notifications", "pull down notifications", "show notifications" ->
            FastOverlayCommand.GlobalAction("notifications", "Notifications")
        "quick settings", "open quick settings" ->
            FastOverlayCommand.GlobalAction("quick_settings", "Quick Settings")
        "scroll down", "swipe down" ->
            FastOverlayCommand.Scroll("down", "Scrolled down")
        "scroll up", "swipe up" ->
            FastOverlayCommand.Scroll("up", "Scrolled up")
        "scroll left" ->
            FastOverlayCommand.Scroll("left", "Scrolled left")
        "scroll right" ->
            FastOverlayCommand.Scroll("right", "Scrolled right")
        "clear drawings", "clear annotations", "clear screen", "clear highlights", "clear overlay" ->
            FastOverlayCommand.ClearAnnotations
        "pause", "take over", "stop controlling" ->
            FastOverlayCommand.Pause
        "resume", "continue controlling" ->
            FastOverlayCommand.Resume
        else -> null
    }
}

data class InstalledAppEntry(
    val label: String,
    val packageName: String
)

/**
 * Formats a compact, token-efficient summary of visible/actionable UI nodes
 * so the model knows what is on screen immediately without taking a full screenshot.
 */
fun formatCompactUiTreeForPrompt(
    foregroundPackage: String,
    nodes: List<ArtemisUiNode>,
    maxNodes: Int = 60,
    keyboardOpen: Boolean = false
): String {
    val appName = foregroundPackage.substringAfterLast('.').ifBlank { "unknown" }
    val kbSuffix = if (keyboardOpen) "\n[Keyboard open]" else ""
    if (nodes.isEmpty()) {
        return "[Screen: $appName | 0 visible nodes (sparse/canvas UI — rely on attached screenshot or android_observe for coordinates)]$kbSuffix"
    }
    val sb = StringBuilder()
    val shown = nodes.take(maxNodes.coerceAtLeast(1))
    sb.append("[Screen: ").append(appName).append(" | ").append(nodes.size).append(" nodes")
    if (nodes.size > shown.size) sb.append(" (showing first ").append(shown.size).append(")")
    if (nodes.size <= 5) {
        sb.append(" (sparse/canvas UI — rely on attached screenshot or android_observe for coordinates)")
    }
    sb.append("]")

    for (n in shown) {
        val flags = buildList {
            if (n.clickable) add("clickable")
            if (n.editable) add("editable")
            if (n.scrollable) add("scrollable")
            if (n.checked == true) add("checked")
            if (n.focused) add("focused")
        }
        val flagStr = if (flags.isNotEmpty()) ", ${flags.joinToString(",")}" else ""
        val text = n.text?.replace('\n', ' ')?.trim()?.take(60)
        val desc = n.contentDesc?.replace('\n', ' ')?.trim()?.take(50)
        sb.append("\n#").append(n.index).append(" [").append(n.className).append(flagStr).append("]")
        if (!text.isNullOrEmpty()) sb.append(" \"").append(text).append("\"")
        if (!desc.isNullOrEmpty() && desc != text) sb.append(" desc=\"").append(desc).append("\"")
    }
    if (keyboardOpen) sb.append("\n[Keyboard open]")
    return sb.toString()
}

/**
 * Lightweight fingerprint of visible nodes used to detect end-of-list during `scrollToText`.
 */
fun computeUiTreeSignature(
    nodes: List<ArtemisUiNode>,
    foregroundPackage: String = "",
    keyboardOpen: Boolean = false
): String {
    val header = "$foregroundPackage|kb=${if (keyboardOpen) 1 else 0}"
    if (nodes.isEmpty()) return "$header|empty"
    val body = nodes.take(80).joinToString("|") { n ->
        "${n.text.orEmpty()}:${n.contentDesc.orEmpty()}:${n.bounds.left},${n.bounds.top}:${n.checked ?: ""}:${if (n.focused) 1 else 0}"
    }
    return "$header|$body"
}

/**
 * Fuzzy-matches a spoken or typed app name (e.g. "Contacts", "WhatsApp", "Settings")
 * against installed launcher apps.
 */
fun findBestMatchingApp(
    query: String,
    apps: List<InstalledAppEntry>
): InstalledAppEntry? {
    val q = query.trim().lowercase().replace(Regex("\\s+"), " ")
    if (q.isEmpty() || apps.isEmpty()) return null

    var best: InstalledAppEntry? = null
    var bestScore = 0

    val qTokens = q.split(' ').filter { it.isNotBlank() }

    for (app in apps) {
        val label = app.label.trim().lowercase()
        val pkg = app.packageName.trim().lowercase()
        val score = when {
            label == q -> 100
            pkg == q -> 95
            label.startsWith(q) -> 85
            label.contains(q) -> 75
            pkg.endsWith(".$q") -> 70
            pkg.contains(q) -> 60
            qTokens.isNotEmpty() && qTokens.all { label.contains(it) } -> 55
            qTokens.isNotEmpty() && qTokens.any { it.length >= 3 && (label.contains(it) || pkg.contains(it)) } -> 30
            else -> 0
        }
        if (score > bestScore) {
            bestScore = score
            best = app
        }
    }
    return if (bestScore > 0) best else null
}

/**
 * Picks the fastest low-latency model value from ACP `(value, displayName)` choices,
 * preferring Helium / standard Flash for sharper visual grounding over Hydrogen / Flash-Lite.
 */
fun pickFastestModelChoice(availableChoices: List<Pair<String, String>>): String? {
    if (availableChoices.isEmpty()) return null
    var bestValue: String? = null
    var bestScore = Int.MIN_VALUE

    for ((value, name) in availableChoices) {
        val hay = "$value $name".lowercase()
        val isFlashLite = hay.contains("flash-lite") || hay.contains("flash_lite") || hay.contains("flash lite")
        var score = 0
        if (hay.contains("helium")) score += 95
        else if (hay.contains("flash") && !isFlashLite) score += 90
        else if (hay.contains("hydrogen")) score += 70
        else if (isFlashLite) score += 70
        else if (hay.contains("mini") || hay.contains("haiku")) score += 60

        if (hay.contains("low")) score += 15
        if (hay.contains("minimal")) score += 20
        if (hay.contains("orchestrator")) score -= 80
        if (hay.contains("opus") || hay.contains("ultra")) score -= 70
        if (hay.contains("pro") || hay.contains("carbon")) score -= 40
        if (hay.contains("xhigh") || hay.contains("high")) score -= 25

        if (score > bestScore) {
            bestScore = score
            bestValue = value
        }
    }
    return if (bestScore > 0) bestValue else null
}

/**
 * Picks the lowest thinking effort level available for snappy HUD responses.
 */
fun pickLowestEffortChoice(availableValues: List<String>): String? {
    val preferred = listOf("minimal", "none", "low", "medium")
    for (target in preferred) {
        availableValues.firstOrNull { it.equals(target, ignoreCase = true) }?.let { return it }
    }
    return null
}

data class LiveStepDecision(
    val shouldContinue: Boolean,
    val summary: String
)

/**
 * Parses a Live Step Loop reply ending/starting with `CONTINUE: <status>` or `DONE: <summary>`.
 * Defaults safely to stopping (`shouldContinue = false`) when neither directive is present.
 */
fun parseLiveStepDirective(reply: String): LiveStepDecision {
    val lines = reply.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    if (lines.isEmpty()) return LiveStepDecision(false, "Done")

    var continueLine: String? = null
    for (line in lines) {
        if (line.startsWith("DONE:", ignoreCase = true)) {
            val rest = line.substringAfter(':').trim()
            return LiveStepDecision(false, rest.ifBlank { "Done" })
        }
        if (continueLine == null && line.startsWith("CONTINUE:", ignoreCase = true)) {
            continueLine = line.substringAfter(':').trim()
        }
    }
    if (continueLine != null) {
        return LiveStepDecision(true, continueLine.ifBlank { "Next step…" })
    }
    return LiveStepDecision(false, lines.first().take(44))
}

/**
 * Computes a collision-resistant fingerprint for stall detection during Live Step Loop.
 * Uses SHA-256 of the screenshot base64 when present; falls back to the UI tree signature.
 */
fun computeFrameFingerprint(screenshotBase64: String?, uiTreeSignature: String): String {
    if (!screenshotBase64.isNullOrBlank()) {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(screenshotBase64.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        return "img:$hex"
    }
    return "ui:$uiTreeSignature"
}
