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
        .replace(Regex("[*_~>#]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
    if (cleaned.length <= maxChars) return cleaned
    val cut = cleaned.take(maxChars)
    val lastSpace = cut.lastIndexOf(' ')
    return (if (lastSpace > maxChars / 2) cut.take(lastSpace) else cut).trimEnd('.', ',', ';') + "…"
}
