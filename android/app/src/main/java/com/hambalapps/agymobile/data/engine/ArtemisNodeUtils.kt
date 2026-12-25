package com.hambalapps.agymobile.data.engine

import org.json.JSONObject
import kotlin.math.roundToInt

data class ArtemisBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2

    fun isValid(): Boolean = right > left && bottom > top
}

data class ArtemisUiNode(
    val index: Int,
    val id: String?,
    val text: String?,
    val contentDesc: String?,
    val className: String,
    val packageName: String?,
    val clickable: Boolean,
    val scrollable: Boolean,
    val editable: Boolean,
    val checkable: Boolean,
    val checked: Boolean?,
    val focused: Boolean,
    val enabled: Boolean,
    val bounds: ArtemisBounds
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("index", index)
        if (!id.isNullOrBlank()) put("id", id)
        if (!text.isNullOrBlank()) put("text", text)
        if (!contentDesc.isNullOrBlank()) put("contentDesc", contentDesc)
        put("className", className)
        if (!packageName.isNullOrBlank()) put("packageName", packageName)
        put("clickable", clickable)
        put("scrollable", scrollable)
        put("editable", editable)
        if (checkable && checked != null) put("checked", checked)
        if (focused) put("focused", true)
        put("enabled", enabled)
        put(
            "bounds",
            JSONObject().apply {
                put("left", bounds.left)
                put("top", bounds.top)
                put("right", bounds.right)
                put("bottom", bounds.bottom)
            }
        )
        put(
            "center",
            JSONObject().apply {
                put("x", bounds.centerX)
                put("y", bounds.centerY)
            }
        )
    }
}

fun computeScaledDimensions(srcW: Int, srcH: Int, maxWidth: Int): Pair<Int, Int> {
    if (srcW <= 0 || srcH <= 0) return 0 to 0
    if (maxWidth <= 0 || srcW <= maxWidth) return srcW to srcH
    val ratio = maxWidth.toFloat() / srcW.toFloat()
    val dstH = (srcH * ratio).roundToInt().coerceAtLeast(1)
    return maxWidth to dstH
}

fun scaleRect(bounds: ArtemisBounds, srcW: Int, srcH: Int, dstW: Int, dstH: Int): ArtemisBounds {
    if (srcW <= 0 || srcH <= 0 || dstW <= 0 || dstH <= 0) return bounds
    val sx = dstW.toFloat() / srcW.toFloat()
    val sy = dstH.toFloat() / srcH.toFloat()
    return ArtemisBounds(
        left = (bounds.left * sx).roundToInt().coerceIn(0, dstW),
        top = (bounds.top * sy).roundToInt().coerceIn(0, dstH),
        right = (bounds.right * sx).roundToInt().coerceIn(0, dstW),
        bottom = (bounds.bottom * sy).roundToInt().coerceIn(0, dstH)
    )
}

fun shouldIncludeNode(
    text: String?,
    contentDesc: String?,
    resourceId: String?,
    clickable: Boolean,
    scrollable: Boolean,
    editable: Boolean,
    checkable: Boolean,
    bounds: ArtemisBounds,
    screenW: Int,
    screenH: Int
): Boolean {
    if (!bounds.isValid()) return false
    if (screenW > 0 && screenH > 0) {
        val visLeft = maxOf(0, bounds.left)
        val visTop = maxOf(0, bounds.top)
        val visRight = minOf(screenW, bounds.right)
        val visBottom = minOf(screenH, bounds.bottom)
        if (visRight <= visLeft || visBottom <= visTop) return false
    }
    return !text.isNullOrBlank() ||
        !contentDesc.isNullOrBlank() ||
        !resourceId.isNullOrBlank() ||
        clickable ||
        scrollable ||
        editable ||
        checkable
}
