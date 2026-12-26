package com.hambalapps.agymobile.data.engine

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class UiSnapshot(
    val foregroundPackage: String,
    val screenWidth: Int,
    val screenHeight: Int,
    val nodes: List<ArtemisUiNode>,
    val keyboardOpen: Boolean = false
)

data class ArtemisScreenshotResult(
    val base64: String,
    val mimeType: String,
    val width: Int,
    val height: Int
)

data class ArtemisActionOutcome(
    val ok: Boolean,
    val message: String,
    val method: String? = null
)

/**
 * Native, rootless ARTEMIS-inspired AccessibilityService enabling fast UI hierarchy capture,
 * Set-of-Mark screenshot overlays, semantic-first actions, Unicode text input, and subtle
 * visual tap ripple feedback.
 */
data class RawAnnotationSpec(
    val type: String,
    val elementIndex: Int? = null,
    val bounds: ArtemisBounds? = null,
    val x: Float? = null,
    val y: Float? = null,
    val fromX: Float? = null,
    val fromY: Float? = null,
    val label: String? = null,
    val color: String? = null,
    val durationMs: Long = 6000L
)

class ArtemisAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val activeOverlays = mutableListOf<View>()
    private var annotationOverlay: ScreenAnnotationOverlay? = null
    private var hudController: FloatingHudController? = null

    @Volatile
    private var lastSnapshot: List<ArtemisUiNode> = emptyList()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isConnected.value = true
        annotationOverlay = ScreenAnnotationOverlay(this).also { it.attach() }
        hudController = FloatingHudController(this).also { it.attach() }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        lastUiChangeMs = System.currentTimeMillis()
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg.isNotBlank() &&
            pkg != packageName &&
            pkg != "com.android.systemui" &&
            !isLikelyImePackage(pkg)
        ) {
            foregroundPackage = pkg
            OverlayControlBus.setForegroundApp(pkg)
        }
    }

    override fun onInterrupt() {
        // No continuous feedback to interrupt.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        clearOverlays()
        annotationOverlay?.detach()
        annotationOverlay = null
        hudController?.detach()
        hudController = null
        if (instance === this) {
            instance = null
            _isConnected.value = false
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clearOverlays()
        annotationOverlay?.detach()
        annotationOverlay = null
        hudController?.detach()
        hudController = null
        if (instance === this) {
            instance = null
            _isConnected.value = false
        }
        super.onDestroy()
    }

    fun getScreenSize(): Pair<Int, Int> {
        val dm = resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    fun captureUiTree(maxNodes: Int = 250, includeIme: Boolean = false): UiSnapshot {
        val (screenW, screenH) = getScreenSize()
        val nodes = ArrayList<ArtemisUiNode>()
        val seenKeys = HashSet<String>()

        val (roots, resolvedPkg, keyboardOpen) = collectCandidateRoots(includeIme)
        val detectedPkg = resolvedPkg.ifBlank { foregroundPackage }
        if (detectedPkg.isNotBlank() && detectedPkg != foregroundPackage && !isLikelyImePackage(detectedPkg)) {
            foregroundPackage = detectedPkg
            OverlayControlBus.setForegroundApp(detectedPkg)
        }

        for (root in roots) {
            traverseNode(
                node = root,
                screenW = screenW,
                screenH = screenH,
                maxNodes = maxNodes,
                out = nodes,
                seenKeys = seenKeys,
                isRoot = true
            )
            if (nodes.size >= maxNodes) break
        }

        lastSnapshot = nodes
        return UiSnapshot(
            foregroundPackage = detectedPkg,
            screenWidth = screenW,
            screenHeight = screenH,
            nodes = nodes,
            keyboardOpen = keyboardOpen
        )
    }

    private data class CandidateRootsResult(
        val roots: List<AccessibilityNodeInfo>,
        val resolvedPackage: String,
        val keyboardOpen: Boolean
    )

    private fun collectCandidateRoots(includeIme: Boolean): CandidateRootsResult {
        val appWindows = ArrayList<Pair<Int, AccessibilityNodeInfo>>()
        val imeRoots = ArrayList<AccessibilityNodeInfo>()
        var keyboardOpen = false

        runCatching {
            val activeWindows = windows
            if (!activeWindows.isNullOrEmpty()) {
                for (w in activeWindows) {
                    when (w.type) {
                        AccessibilityWindowInfo.TYPE_INPUT_METHOD -> {
                            val r = Rect()
                            w.getBoundsInScreen(r)
                            if (r.width() > 0 && r.height() > 0) {
                                keyboardOpen = true
                            }
                            if (includeIme) {
                                w.root?.let { imeRoots.add(it) }
                            }
                        }
                        AccessibilityWindowInfo.TYPE_APPLICATION -> {
                            val root = w.root ?: continue
                            val pkg = root.packageName?.toString().orEmpty()
                            if (pkg == packageName || pkg == "com.android.systemui" || isLikelyImePackage(pkg)) {
                                safeRecycle(root)
                                continue
                            }
                            appWindows.add(w.layer to root)
                        }
                    }
                }
            }
        }

        // Prefer non-launcher topmost application window over background launcher windows
        appWindows.sortByDescending { it.first }
        val nonLauncher = appWindows.filter { (_, r) ->
            !isLikelyLauncherPackage(r.packageName?.toString().orEmpty())
        }
        val chosenApps = if (nonLauncher.isNotEmpty()) nonLauncher else appWindows
        val result = ArrayList<AccessibilityNodeInfo>()
        val seenWindowIds = HashSet<Int>()

        var resolvedPkg = ""
        for ((_, r) in chosenApps) {
            val pkg = r.packageName?.toString().orEmpty()
            if (resolvedPkg.isEmpty() && pkg.isNotBlank()) {
                resolvedPkg = pkg
            }
            if (seenWindowIds.add(r.windowId)) {
                result.add(r)
            } else {
                safeRecycle(r)
            }
        }
        // Recycle skipped launcher windows
        if (nonLauncher.isNotEmpty()) {
            for ((_, r) in appWindows) {
                if (isLikelyLauncherPackage(r.packageName?.toString().orEmpty())) {
                    safeRecycle(r)
                }
            }
        }

        // Fallback to rootInActiveWindow when windows list yielded nothing
        if (result.isEmpty()) {
            rootInActiveWindow?.let { root ->
                val pkg = root.packageName?.toString().orEmpty()
                if (!isLikelyImePackage(pkg) && pkg != "com.android.systemui") {
                    if (pkg.isNotBlank() && pkg != packageName) resolvedPkg = pkg
                    result.add(root)
                } else {
                    safeRecycle(root)
                }
            }
        }

        if (includeIme) {
            for (r in imeRoots) {
                if (seenWindowIds.add(r.windowId)) result.add(r) else safeRecycle(r)
            }
        }

        return CandidateRootsResult(result, resolvedPkg, keyboardOpen)
    }

    private fun traverseNode(
        node: AccessibilityNodeInfo,
        screenW: Int,
        screenH: Int,
        maxNodes: Int,
        out: MutableList<ArtemisUiNode>,
        seenKeys: MutableSet<String>,
        isRoot: Boolean = false
    ) {
        if (out.size >= maxNodes) return
        try {
            if (!node.isVisibleToUser) return

            val rect = Rect()
            node.getBoundsInScreen(rect)
            val bounds = ArtemisBounds(rect.left, rect.top, rect.right, rect.bottom)

            val text = node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val contentDesc = node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val resourceId = node.viewIdResourceName?.trim()?.takeIf { it.isNotEmpty() }
            val clickable = node.isClickable
            val scrollable = node.isScrollable
            val editable = node.isEditable
            val checkable = node.isCheckable

            if (shouldIncludeNode(
                    text = text,
                    contentDesc = contentDesc,
                    resourceId = resourceId,
                    clickable = clickable,
                    scrollable = scrollable,
                    editable = editable,
                    checkable = checkable,
                    bounds = bounds,
                    screenW = screenW,
                    screenH = screenH
                )
            ) {
                val dedupKey = "${bounds.left},${bounds.top},${bounds.right},${bounds.bottom}|${text.orEmpty()}|${contentDesc.orEmpty()}|${resourceId.orEmpty()}"
                if (seenKeys.add(dedupKey)) {
                    val shortClass = node.className?.toString()?.substringAfterLast('.') ?: "View"
                    out.add(
                        ArtemisUiNode(
                            index = out.size,
                            id = resourceId,
                            text = text,
                            contentDesc = contentDesc,
                            className = shortClass,
                            packageName = node.packageName?.toString(),
                            clickable = clickable,
                            scrollable = scrollable,
                            editable = editable,
                            checkable = checkable,
                            checked = if (checkable) node.isChecked else null,
                            focused = node.isFocused,
                            enabled = node.isEnabled,
                            bounds = bounds
                        )
                    )
                }
            }

            val count = node.childCount
            for (i in 0 until count) {
                if (out.size >= maxNodes) break
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                try {
                    traverseNode(child, screenW, screenH, maxNodes, out, seenKeys, isRoot = false)
                } finally {
                    safeRecycle(child)
                }
            }
        } finally {
            if (!isRoot) {
                // Child recycled by caller's finally block; root is recycled when caller finishes.
            }
        }
    }

    fun captureScreenshot(
        annotateSom: Boolean,
        nodes: List<ArtemisUiNode>,
        maxWidth: Int = 720,
        quality: Int = 75
    ): Pair<ArtemisScreenshotResult?, String?> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return null to "Accessibility takeScreenshot requires Android 11 (API 30+)"
        }

        val latch = CountDownLatch(1)
        val bitmapRef = AtomicReference<Bitmap?>(null)
        val errorRef = AtomicReference<String?>(null)

        val hidOverlay = annotationOverlay?.setHiddenForScreenshot(true) == true
        val hidHud = hudController?.setHiddenForScreenshot(true) == true
        if (hidOverlay || hidHud) {
            runCatching { Thread.sleep(35L) }
        }

        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        runCatching {
                            val hb = screenshot.hardwareBuffer
                            val colorSpace = screenshot.colorSpace
                            hb.use { buffer ->
                                val hwBitmap = Bitmap.wrapHardwareBuffer(buffer, colorSpace)
                                if (hwBitmap != null) {
                                    val soft = hwBitmap.copy(Bitmap.Config.ARGB_8888, true)
                                    hwBitmap.recycle()
                                    bitmapRef.set(soft)
                                } else {
                                    errorRef.set("wrapHardwareBuffer returned null")
                                }
                            }
                        }.onFailure { err ->
                            errorRef.set(err.message ?: "Failed to decode screenshot buffer")
                        }
                        latch.countDown()
                    }

                    override fun onFailure(errorCode: Int) {
                        errorRef.set("takeScreenshot failed with errorCode=$errorCode")
                        latch.countDown()
                    }
                }
            )
        } catch (t: Throwable) {
            return null to (t.message ?: "takeScreenshot threw exception")
        } finally {
            if (hidOverlay) annotationOverlay?.setHiddenForScreenshot(false)
            if (hidHud) hudController?.setHiddenForScreenshot(false)
        }

        val completed = latch.await(5, TimeUnit.SECONDS)
        if (!completed) {
            return null to "takeScreenshot timed out"
        }

        val rawBitmap = bitmapRef.get() ?: return null to (errorRef.get() ?: "No screenshot bitmap")
        return try {
            val srcW = rawBitmap.width
            val srcH = rawBitmap.height
            val (dstW, dstH) = computeScaledDimensions(srcW, srcH, maxWidth)
            val workingBitmap = if (dstW > 0 && dstH > 0 && (dstW != srcW || dstH != srcH)) {
                val scaled = Bitmap.createScaledBitmap(rawBitmap, dstW, dstH, true)
                rawBitmap.recycle()
                if (scaled.isMutable) scaled else scaled.copy(Bitmap.Config.ARGB_8888, true).also {
                    scaled.recycle()
                }
            } else {
                rawBitmap
            }

            try {
                if (annotateSom && nodes.isNotEmpty()) {
                    drawSomOverlay(workingBitmap, nodes, srcW, srcH)
                }
                val out = ByteArrayOutputStream()
                val safeQuality = quality.coerceIn(30, 95)
                workingBitmap.compress(Bitmap.CompressFormat.JPEG, safeQuality, out)
                val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                ArtemisScreenshotResult(
                    base64 = b64,
                    mimeType = "image/jpeg",
                    width = workingBitmap.width,
                    height = workingBitmap.height
                ) to null
            } finally {
                workingBitmap.recycle()
            }
        } catch (t: Throwable) {
            runCatching { rawBitmap.recycle() }
            null to (t.message ?: "Screenshot processing failed")
        }
    }

    private fun drawSomOverlay(
        bitmap: Bitmap,
        nodes: List<ArtemisUiNode>,
        srcW: Int,
        srcH: Int
    ) {
        val canvas = Canvas(bitmap)
        val dstW = bitmap.width
        val dstH = bitmap.height

        val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = (dstW / 42f).coerceIn(14f, 22f)
            typeface = Typeface.DEFAULT_BOLD
        }
        val fm = textPaint.fontMetrics
        val textHeight = fm.descent - fm.ascent

        for (node in nodes) {
            val scaled = scaleRect(node.bounds, srcW, srcH, dstW, dstH)
            if (!scaled.isValid()) continue

            val color = if (node.clickable || node.editable || node.checkable) {
                SOM_PALETTE[node.index % SOM_PALETTE.size]
            } else if (node.scrollable) {
                Color.argb(200, 255, 193, 7)
            } else {
                Color.argb(170, 0, 188, 212)
            }

            boxPaint.color = color
            canvas.drawRect(
                scaled.left.toFloat(),
                scaled.top.toFloat(),
                scaled.right.toFloat(),
                scaled.bottom.toFloat(),
                boxPaint
            )

            // Draw compact numbered badge pill clamped inside canvas bounds
            val label = node.index.toString()
            val textW = textPaint.measureText(label)
            val padX = 5f
            val padY = 2f
            val pillW = textW + padX * 2
            val pillH = textHeight + padY * 2

            val pillLeft = scaled.left.toFloat().coerceIn(0f, (dstW - pillW).coerceAtLeast(0f))
            val pillTop = scaled.top.toFloat().coerceIn(0f, (dstH - pillH).coerceAtLeast(0f))

            pillPaint.color = color
            canvas.drawRoundRect(
                RectF(pillLeft, pillTop, pillLeft + pillW, pillTop + pillH),
                4f,
                4f,
                pillPaint
            )
            canvas.drawText(
                label,
                pillLeft + padX,
                pillTop + padY - fm.ascent,
                textPaint
            )
        }
    }

    fun resolveAndSetAnnotations(specs: List<RawAnnotationSpec>, clearPrevious: Boolean = true): Int {
        val snapshot = lastSnapshot
        val resolved = specs.mapNotNull { spec ->
            val kind = when (spec.type.trim().lowercase()) {
                "box", "highlight", "rect" -> AnnotationKind.BOX
                "arrow", "pointer" -> AnnotationKind.ARROW
                "callout", "tooltip", "text" -> AnnotationKind.CALLOUT
                "pulse", "ring", "target" -> AnnotationKind.PULSE
                else -> return@mapNotNull null
            }
            val matchedBounds = spec.bounds ?: spec.elementIndex?.let { snapshot.getOrNull(it)?.bounds }
            val resolvedX = spec.x ?: matchedBounds?.centerX?.toFloat()
            val resolvedY = spec.y ?: matchedBounds?.centerY?.toFloat()
            if (kind == AnnotationKind.BOX && matchedBounds == null) return@mapNotNull null
            if (kind != AnnotationKind.BOX && (resolvedX == null || resolvedY == null)) return@mapNotNull null

            ScreenAnnotation(
                kind = kind,
                bounds = matchedBounds,
                x = resolvedX,
                y = resolvedY,
                fromX = spec.fromX,
                fromY = spec.fromY,
                label = spec.label?.takeIf { it.isNotBlank() },
                colorArgb = parseHexColorArgb(spec.color),
                durationMs = spec.durationMs
            )
        }
        OverlayControlBus.setAnnotations(resolved, clearPrevious = clearPrevious)
        return resolved.size
    }

    fun showDemoPreview() {
        val (w, h) = getScreenSize()
        val cx = w / 2f
        val cy = h * 0.44f
        val box = ArtemisBounds(
            left = (w * 0.16f).toInt(),
            top = (h * 0.38f).toInt(),
            right = (w * 0.84f).toInt(),
            bottom = (h * 0.50f).toInt()
        )
        OverlayControlBus.showHud(caption = "Overlay preview active", expanded = false)
        OverlayControlBus.updateStep(OverlayHudPhase.OBSERVING, "Previewing screen overlay", recordHistory = true)
        OverlayControlBus.setAnnotations(
            listOf(
                ScreenAnnotation(
                    kind = AnnotationKind.BOX,
                    bounds = box,
                    label = "Highlighted Element",
                    durationMs = 4500L
                ),
                ScreenAnnotation(
                    kind = AnnotationKind.PULSE,
                    x = cx,
                    y = cy,
                    durationMs = 4500L
                ),
                ScreenAnnotation(
                    kind = AnnotationKind.CALLOUT,
                    x = cx,
                    y = box.bottom.toFloat() + 60f,
                    label = "Tap the pill to expand quick controls, or hold to dock.",
                    durationMs = 4500L
                )
            ),
            clearPrevious = true
        )
    }

    fun showTapIndicator(x: Float, y: Float, label: String? = null) {
        if (!OverlayControlBus.state.value.tapRippleEnabled) return
        mainHandler.post {
            runCatching {
                val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return@runCatching
                val sizePx = (96 * resources.displayMetrics.density).toInt().coerceAtLeast(120)
                val indicator = TapRippleView(this, label)
                val lp = WindowManager.LayoutParams(
                    sizePx,
                    sizePx,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    this.x = (x - sizePx / 2f).toInt()
                    this.y = (y - sizePx / 2f).toInt()
                }
                wm.addView(indicator, lp)
                activeOverlays.add(indicator)
                indicator.start {
                    activeOverlays.remove(indicator)
                    runCatching { wm.removeViewImmediate(indicator) }
                }
            }
        }
    }

    private fun clearOverlays() {
        mainHandler.post {
            val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return@post
            val copy = activeOverlays.toList()
            activeOverlays.clear()
            for (v in copy) {
                runCatching { wm.removeViewImmediate(v) }
            }
        }
    }

    fun tapElement(index: Int, waitSettleMs: Long = 600L): ArtemisActionOutcome {
        val target = lastSnapshot.getOrNull(index)
            ?: return ArtemisActionOutcome(
                ok = false,
                message = "Element index $index not found in latest UI snapshot (count=${lastSnapshot.size}). Call android_observe first."
            )
        val liveNode = findLiveNodeMatching(target)
        val clicked = if (liveNode != null) {
            try {
                trySemanticClick(liveNode)
            } finally {
                safeRecycle(liveNode)
            }
        } else {
            false
        }

        val cx = target.bounds.centerX
        val cy = target.bounds.centerY
        showTapIndicator(cx.toFloat(), cy.toFloat(), "#$index")

        if (clicked) {
            if (waitSettleMs > 0) waitForUiSettle(waitSettleMs)
            return ArtemisActionOutcome(ok = true, message = "Tapped element #$index (${target.text ?: target.contentDesc ?: target.id ?: target.className})", method = "ACTION_CLICK")
        }

        val gestured = dispatchTapGesture(cx.toFloat(), cy.toFloat())
        if (waitSettleMs > 0 && gestured) waitForUiSettle(waitSettleMs)
        return ArtemisActionOutcome(
            ok = gestured,
            message = if (gestured) "Gesture-tapped element #$index at ($cx, $cy)" else "Failed to tap element #$index at ($cx, $cy)",
            method = "dispatchGesture"
        )
    }

    fun tapText(query: String, exact: Boolean = false, waitSettleMs: Long = 600L): ArtemisActionOutcome {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return ArtemisActionOutcome(false, "query text is empty")

        val root = rootInActiveWindow
            ?: return ArtemisActionOutcome(false, "No active window available")

        // Prefer contentDescription/text DFS match so both TextView text and icon labels work.
        val found = findNodeByPredicate(root) { node ->
            val t = node.text?.toString()?.trim().orEmpty()
            val d = node.contentDescription?.toString()?.trim().orEmpty()
            if (exact) {
                t.equals(trimmed, ignoreCase = true) || d.equals(trimmed, ignoreCase = true)
            } else {
                t.contains(trimmed, ignoreCase = true) || d.contains(trimmed, ignoreCase = true)
            }
        } ?: return ArtemisActionOutcome(false, "No visible element matching text \"$trimmed\"")

        return try {
            val rect = Rect().also { found.getBoundsInScreen(it) }
            val clicked = trySemanticClick(found)
            showTapIndicator(rect.exactCenterX(), rect.exactCenterY(), trimmed.take(12))
            if (clicked) {
                if (waitSettleMs > 0) waitForUiSettle(waitSettleMs)
                ArtemisActionOutcome(true, "Clicked text \"$trimmed\"", method = "ACTION_CLICK")
            } else {
                val ok = dispatchTapGesture(rect.exactCenterX(), rect.exactCenterY())
                if (ok && waitSettleMs > 0) waitForUiSettle(waitSettleMs)
                ArtemisActionOutcome(ok, if (ok) "Gesture-tapped text \"$trimmed\" at (${rect.centerX()}, ${rect.centerY()})" else "Gesture tap failed for \"$trimmed\"", method = "dispatchGesture")
            }
        } finally {
            safeRecycle(found)
        }
    }

    fun tapId(resourceId: String, waitSettleMs: Long = 600L): ArtemisActionOutcome {
        val trimmed = resourceId.trim()
        if (trimmed.isEmpty()) return ArtemisActionOutcome(false, "resourceId is empty")
        val root = rootInActiveWindow
            ?: return ArtemisActionOutcome(false, "No active window available")

        val byViewId = runCatching { root.findAccessibilityNodeInfosByViewId(trimmed) }.getOrNull().orEmpty()
        val match = byViewId.firstOrNull { it.isVisibleToUser } ?: findNodeByPredicate(root) { node ->
            val id = node.viewIdResourceName.orEmpty()
            id == trimmed || id.endsWith(":id/$trimmed") || id.endsWith("/$trimmed")
        }

        // Recycle any unused nodes from findAccessibilityNodeInfosByViewId
        for (n in byViewId) {
            if (n !== match) safeRecycle(n)
        }

        if (match == null) {
            return ArtemisActionOutcome(false, "No visible element with resourceId \"$trimmed\"")
        }

        return try {
            val rect = Rect().also { match.getBoundsInScreen(it) }
            val clicked = trySemanticClick(match)
            showTapIndicator(rect.exactCenterX(), rect.exactCenterY(), trimmed.substringAfterLast('/'))
            if (clicked) {
                if (waitSettleMs > 0) waitForUiSettle(waitSettleMs)
                ArtemisActionOutcome(true, "Clicked id \"$trimmed\"", method = "ACTION_CLICK")
            } else {
                val ok = dispatchTapGesture(rect.exactCenterX(), rect.exactCenterY())
                if (ok && waitSettleMs > 0) waitForUiSettle(waitSettleMs)
                ArtemisActionOutcome(ok, if (ok) "Gesture-tapped id \"$trimmed\"" else "Gesture tap failed for id \"$trimmed\"", method = "dispatchGesture")
            }
        } finally {
            safeRecycle(match)
        }
    }

    fun tapCoords(x: Int, y: Int, waitSettleMs: Long = 400L): ArtemisActionOutcome {
        showTapIndicator(x.toFloat(), y.toFloat())
        val ok = dispatchTapGesture(x.toFloat(), y.toFloat())
        if (ok && waitSettleMs > 0) waitForUiSettle(waitSettleMs)
        return ArtemisActionOutcome(ok, if (ok) "Tapped ($x, $y)" else "Failed to tap ($x, $y)", method = "dispatchGesture")
    }

    fun longPressCoords(x: Int, y: Int, durationMs: Long = 650L, waitSettleMs: Long = 400L): ArtemisActionOutcome {
        showTapIndicator(x.toFloat(), y.toFloat())
        val ok = dispatchTapGesture(x.toFloat(), y.toFloat(), durationMs.coerceIn(400L, 4000L))
        if (ok && waitSettleMs > 0) waitForUiSettle(waitSettleMs)
        return ArtemisActionOutcome(ok, if (ok) "Long-pressed ($x, $y) for ${durationMs}ms" else "Failed to long-press ($x, $y)", method = "dispatchGesture")
    }

    fun swipe(
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Long = 300L,
        waitSettleMs: Long = 400L
    ): ArtemisActionOutcome {
        showTapIndicator(x1.toFloat(), y1.toFloat())
        val path = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(50L, 5000L))
        val ok = dispatchGestureSync(GestureDescription.Builder().addStroke(stroke).build())
        if (ok && waitSettleMs > 0) waitForUiSettle(waitSettleMs)
        return ArtemisActionOutcome(ok, if (ok) "Swiped ($x1,$y1) -> ($x2,$y2)" else "Swipe failed", method = "dispatchGesture")
    }

    fun gesturePath(
        points: List<Pair<Float, Float>>,
        durationMs: Long = 500L,
        waitSettleMs: Long = 400L
    ): ArtemisActionOutcome {
        if (points.size < 2) {
            return ArtemisActionOutcome(false, "gesturePath requires at least 2 points")
        }
        val first = points.first()
        showTapIndicator(first.first, first.second)
        val path = Path().apply {
            moveTo(first.first, first.second)
            for (i in 1 until points.size) {
                val p = points[i]
                lineTo(p.first, p.second)
            }
        }
        val safeDuration = durationMs.coerceIn(80L, 6000L)
        val stroke = GestureDescription.StrokeDescription(path, 0L, safeDuration)
        val ok = dispatchGestureSync(GestureDescription.Builder().addStroke(stroke).build())
        if (ok && waitSettleMs > 0) waitForUiSettle(waitSettleMs)
        return ArtemisActionOutcome(
            ok = ok,
            message = if (ok) "Traced gesture path (${points.size} points, ${safeDuration}ms)" else "Gesture path failed",
            method = "dispatchGesture"
        )
    }

    fun scroll(direction: String, waitSettleMs: Long = 600L, elementIndex: Int? = null): ArtemisActionOutcome {
        val dir = direction.trim().lowercase()
        val (w, h) = getScreenSize()
        var cx = w / 2
        var cy = h / 2
        var areaLeft = 0
        var areaTop = 0
        var areaRight = w
        var areaBottom = h

        if (elementIndex != null) {
            val targetSnap = lastSnapshot.getOrNull(elementIndex)
            if (targetSnap != null && targetSnap.bounds.isValid()) {
                areaLeft = targetSnap.bounds.left.coerceIn(0, w)
                areaTop = targetSnap.bounds.top.coerceIn(0, h)
                areaRight = targetSnap.bounds.right.coerceIn(areaLeft + 1, w)
                areaBottom = targetSnap.bounds.bottom.coerceIn(areaTop + 1, h)
                cx = (areaLeft + areaRight) / 2
                cy = (areaTop + areaBottom) / 2
                if (dir == "down" || dir == "up") {
                    val live = findLiveNodeMatching(targetSnap)
                    if (live != null) {
                        val action = if (dir == "down") {
                            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        } else {
                            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                        }
                        val didScroll = try {
                            live.performAction(action)
                        } finally {
                            safeRecycle(live)
                        }
                        if (didScroll) {
                            if (waitSettleMs > 0) waitForUiSettle(waitSettleMs)
                            return ArtemisActionOutcome(true, "Scrolled element #$elementIndex $dir", method = "ACTION_SCROLL")
                        }
                    }
                }
            }
        }

        if (elementIndex == null && (dir == "down" || dir == "up")) {
            val root = rootInActiveWindow
            val scrollable = root?.let { findNodeByPredicate(it) { n -> n.isScrollable } }
            if (scrollable != null) {
                val action = if (dir == "down") {
                    AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                } else {
                    AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                }
                val didScroll = try {
                    scrollable.performAction(action)
                } finally {
                    safeRecycle(scrollable)
                }
                if (didScroll) {
                    if (waitSettleMs > 0) waitForUiSettle(waitSettleMs)
                    return ArtemisActionOutcome(true, "Scrolled $dir", method = "ACTION_SCROLL")
                }
            }
        }

        val spanH = (areaBottom - areaTop).coerceAtLeast(1)
        val spanW = (areaRight - areaLeft).coerceAtLeast(1)
        return when (dir) {
            "down" -> swipe(cx, areaTop + (spanH * 0.75f).toInt(), cx, areaTop + (spanH * 0.25f).toInt(), 350L, waitSettleMs)
            "up" -> swipe(cx, areaTop + (spanH * 0.25f).toInt(), cx, areaTop + (spanH * 0.75f).toInt(), 350L, waitSettleMs)
            "left" -> swipe(areaLeft + (spanW * 0.8f).toInt(), cy, areaLeft + (spanW * 0.2f).toInt(), cy, 350L, waitSettleMs)
            "right" -> swipe(areaLeft + (spanW * 0.2f).toInt(), cy, areaLeft + (spanW * 0.8f).toInt(), cy, 350L, waitSettleMs)
            else -> ArtemisActionOutcome(false, "Unknown scroll direction: $direction (use up|down|left|right)")
        }
    }

    fun typeText(
        text: String,
        index: Int? = null,
        clearFirst: Boolean = true,
        pressEnter: Boolean = false,
        waitSettleMs: Long = 300L
    ): ArtemisActionOutcome {
        val root = rootInActiveWindow
            ?: return ArtemisActionOutcome(false, "No active window available")

        val target: AccessibilityNodeInfo? = when {
            index != null -> {
                val snap = lastSnapshot.getOrNull(index)
                if (snap != null) {
                    val live = findLiveNodeMatching(snap)
                    if (live != null) {
                        val rect = Rect().also { live.getBoundsInScreen(it) }
                        showTapIndicator(rect.exactCenterX(), rect.exactCenterY(), "#$index")
                        live.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                        live.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    }
                    live
                } else {
                    null
                }
            }
            else -> root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: findNodeByPredicate(root) { it.isEditable }
        }

        if (target == null) {
            return ArtemisActionOutcome(false, "No editable/focused input field found")
        }

        return try {
            val newText = if (!clearFirst && !target.text.isNullOrEmpty()) {
                "${target.text}$text"
            } else {
                text
            }
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newText)
            }
            val ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            var enterSent = false
            if (ok && pressEnter && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                enterSent = target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }
            if (ok && waitSettleMs > 0) waitForUiSettle(waitSettleMs)
            val suffix = if (pressEnter) {
                if (enterSent) " + IME enter" else " (IME enter unavailable)"
            } else ""
            ArtemisActionOutcome(
                ok = ok,
                message = if (ok) "Typed ${text.length} chars via ACTION_SET_TEXT$suffix" else "ACTION_SET_TEXT returned false",
                method = "ACTION_SET_TEXT"
            )
        } finally {
            safeRecycle(target)
        }
    }

    fun globalAction(action: String, waitSettleMs: Long = 400L): ArtemisActionOutcome {
        val code = when (action.trim().lowercase()) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            "lock_screen" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                GLOBAL_ACTION_LOCK_SCREEN
            } else {
                return ArtemisActionOutcome(false, "lock_screen requires Android 9 (API 28+)")
            }
            else -> return ArtemisActionOutcome(false, "Unknown global action: $action")
        }
        val ok = performGlobalAction(code)
        if (ok && waitSettleMs > 0) waitForUiSettle(waitSettleMs)
        return ArtemisActionOutcome(ok, if (ok) "Performed global action: $action" else "Global action failed: $action", method = "performGlobalAction")
    }

    fun launchApp(packageName: String, waitSettleMs: Long = 800L): ArtemisActionOutcome {
        val intent = packageManager.getLaunchIntentForPackage(packageName)
            ?: return ArtemisActionOutcome(false, "No launch intent found for package: $packageName")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            startActivity(intent)
            if (waitSettleMs > 0) waitForUiSettle(waitSettleMs)
            ArtemisActionOutcome(true, "Launched $packageName", method = "startActivity")
        }.getOrElse { err ->
            ArtemisActionOutcome(false, err.message ?: "Failed to launch $packageName")
        }
    }

    fun openAppByName(query: String, waitSettleMs: Long = 900L): ArtemisActionOutcome {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return ArtemisActionOutcome(false, "App name query is empty")

        // Direct package match fast path
        if (trimmed.contains('.') && packageManager.getLaunchIntentForPackage(trimmed) != null) {
            return launchApp(trimmed, waitSettleMs)
        }

        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = runCatching {
            packageManager.queryIntentActivities(launcherIntent, 0).mapNotNull { ri ->
                val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                val label = ri.loadLabel(packageManager)?.toString()?.trim().orEmpty()
                if (label.isEmpty() && pkg.isEmpty()) null else InstalledAppEntry(label, pkg)
            }
        }.getOrDefault(emptyList())

        val match = findBestMatchingApp(trimmed, apps)
            ?: return ArtemisActionOutcome(false, "No installed launcher app matching \"$trimmed\"")

        val res = launchApp(match.packageName, waitSettleMs)
        return if (res.ok) {
            ArtemisActionOutcome(true, "Opened ${match.label} (${match.packageName})", method = "openAppByName")
        } else {
            res
        }
    }

    fun scrollToText(
        query: String,
        direction: String = "down",
        maxScrolls: Int = 12,
        tapWhenFound: Boolean = false,
        exact: Boolean = false
    ): ArtemisActionOutcome {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return ArtemisActionOutcome(false, "Search text is empty")
        val limit = maxScrolls.coerceIn(1, 30)
        var prevSignature = ""
        var unchangedScrolls = 0

        for (step in 0..limit) {
            if (OverlayControlBus.state.value.isPausedByUser) {
                return ArtemisActionOutcome(
                    ok = false,
                    message = "Paused — user took over control during scrollToText.",
                    method = "paused_gate"
                )
            }
            val snap = captureUiTree()
            val match = snap.nodes.firstOrNull { node ->
                val t = node.text?.trim().orEmpty()
                val d = node.contentDesc?.trim().orEmpty()
                if (exact) {
                    t.equals(trimmed, ignoreCase = true) || d.equals(trimmed, ignoreCase = true)
                } else {
                    t.contains(trimmed, ignoreCase = true) || d.contains(trimmed, ignoreCase = true)
                }
            }
            if (match != null) {
                val foundLabel = match.text ?: match.contentDesc ?: trimmed
                if (tapWhenFound) {
                    val tapRes = tapElement(match.index, waitSettleMs = 450L)
                    return ArtemisActionOutcome(
                        ok = tapRes.ok,
                        message = if (tapRes.ok) {
                            "Found and tapped \"$foundLabel\" (#${match.index}) after $step scroll${if (step == 1) "" else "s"}"
                        } else {
                            "Found \"$foundLabel\" (#${match.index}), but tap failed: ${tapRes.message}"
                        },
                        method = "scrollToText+tap"
                    )
                } else {
                    OverlayControlBus.setAnnotations(
                        listOf(
                            ScreenAnnotation(
                                kind = AnnotationKind.BOX,
                                bounds = match.bounds,
                                label = foundLabel.take(24),
                                durationMs = 3500L
                            )
                        ),
                        clearPrevious = true
                    )
                    return ArtemisActionOutcome(
                        ok = true,
                        message = "Found \"$foundLabel\" at element #${match.index} after $step scroll${if (step == 1) "" else "s"}",
                        method = "scrollToText"
                    )
                }
            }

            val sig = computeUiTreeSignature(
                nodes = snap.nodes,
                foregroundPackage = snap.foregroundPackage,
                keyboardOpen = snap.keyboardOpen
            )
            if (step > 0 && sig == prevSignature) {
                unchangedScrolls++
                if (unchangedScrolls >= 2) {
                    return ArtemisActionOutcome(
                        ok = false,
                        message = "Reached end of list after $step scroll${if (step == 1) "" else "s"}; \"$trimmed\" not found.",
                        method = "scrollToText"
                    )
                }
            } else {
                unchangedScrolls = 0
            }
            prevSignature = sig

            if (step < limit) {
                OverlayControlBus.updateStep(
                    phase = OverlayHudPhase.ACTING,
                    caption = "Finding \"${trimmed.take(18)}\" (${step + 1}/$limit)…",
                    recordHistory = false,
                    autoShowIfEnabled = true
                )
                scroll(direction, waitSettleMs = 380L)
            }
        }

        return ArtemisActionOutcome(
            ok = false,
            message = "Scrolled $limit times; \"$trimmed\" not found.",
            method = "scrollToText"
        )
    }

    fun waitForUiSettle(timeoutMs: Long = 1500L, quietWindowMs: Long = 250L) {
        val deadline = System.currentTimeMillis() + timeoutMs.coerceIn(100L, 10_000L)
        while (System.currentTimeMillis() < deadline) {
            if (System.currentTimeMillis() - lastUiChangeMs >= quietWindowMs) {
                return
            }
            try {
                Thread.sleep(50L)
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    private fun trySemanticClick(node: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = node
        var owned = false
        var depth = 0
        try {
            while (cur != null && depth < 6) {
                if (cur.isClickable && cur.isEnabled) {
                    if (cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        return true
                    }
                }
                val parent = runCatching { cur.parent }.getOrNull()
                if (owned) safeRecycle(cur)
                cur = parent
                owned = true
                depth++
            }
            return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } finally {
            if (owned && cur != null) safeRecycle(cur)
        }
    }

    private fun findLiveNodeMatching(target: ArtemisUiNode): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null
        return findNodeByPredicate(root) { node ->
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val boundsMatch = kotlin.math.abs(rect.left - target.bounds.left) <= 4 &&
                kotlin.math.abs(rect.top - target.bounds.top) <= 4 &&
                kotlin.math.abs(rect.right - target.bounds.right) <= 4 &&
                kotlin.math.abs(rect.bottom - target.bounds.bottom) <= 4
            if (!boundsMatch) return@findNodeByPredicate false
            val idMatch = target.id == null || node.viewIdResourceName == target.id
            val textMatch = target.text == null || node.text?.toString()?.trim() == target.text
            val descMatch = target.contentDesc == null || node.contentDescription?.toString()?.trim() == target.contentDesc
            idMatch && textMatch && descMatch
        }
    }

    private fun findNodeByPredicate(
        node: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        if (node.isVisibleToUser && predicate(node)) {
            return node
        }
        val count = node.childCount
        for (i in 0 until count) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            val match = findNodeByPredicate(child, predicate)
            if (match != null) {
                if (match !== child) safeRecycle(child)
                return match
            }
            safeRecycle(child)
        }
        return null
    }

    private fun dispatchTapGesture(x: Float, y: Float, durationMs: Long = 60L): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        return dispatchGestureSync(GestureDescription.Builder().addStroke(stroke).build())
    }

    private fun dispatchGestureSync(gesture: GestureDescription): Boolean {
        val latch = CountDownLatch(1)
        val result = AtomicBoolean(false)
        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    result.set(true)
                    latch.countDown()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    result.set(false)
                    latch.countDown()
                }
            },
            mainHandler
        )
        if (!dispatched) return false
        latch.await(5, TimeUnit.SECONDS)
        return result.get()
    }

    private fun safeRecycle(node: AccessibilityNodeInfo?) {
        if (node != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching {
                @Suppress("DEPRECATION")
                node.recycle()
            }
        }
    }

    private class TapRippleView(
        context: Context,
        private val label: String?
    ) : View(context) {
        private var progress = 0f
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 5f
            color = Color.rgb(66, 133, 244)
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.rgb(66, 133, 244)
        }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
            setShadowLayer(4f, 0f, 1f, Color.BLACK)
        }

        fun start(onEnd: () -> Unit) {
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 450L
                addUpdateListener { anim ->
                    progress = anim.animatedValue as Float
                    invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        onEnd()
                    }
                })
                start()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val alpha = ((1f - progress) * 230).toInt().coerceIn(0, 255)
            val maxR = minOf(cx, cy) * 0.85f
            val radius = maxR * (0.25f + 0.75f * progress)

            ringPaint.alpha = alpha
            canvas.drawCircle(cx, cy, radius, ringPaint)

            dotPaint.alpha = ((1f - progress) * 190).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, 10f * (1f - progress * 0.4f), dotPaint)

            if (!label.isNullOrBlank()) {
                labelPaint.alpha = alpha
                canvas.drawText(label, cx, cy - 18f - progress * 12f, labelPaint)
            }
        }
    }

    companion object {
        @Volatile
        var instance: ArtemisAccessibilityService? = null
            private set

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        @Volatile
        var lastUiChangeMs: Long = 0L

        @Volatile
        var foregroundPackage: String = ""

        private val SOM_PALETTE = intArrayOf(
            Color.argb(230, 239, 83, 80),   // Red
            Color.argb(230, 66, 165, 245),  // Blue
            Color.argb(230, 102, 187, 106), // Green
            Color.argb(230, 255, 167, 38),  // Orange
            Color.argb(230, 171, 71, 188),  // Purple
            Color.argb(230, 38, 198, 218),  // Cyan
            Color.argb(230, 236, 64, 122)   // Pink
        )

        internal fun isLikelyImePackage(pkg: String): Boolean {
            val p = pkg.lowercase()
            return p.contains("inputmethod") ||
                p.contains("honeyboard") ||
                p.contains("gboard") ||
                p.contains("swiftkey") ||
                p.contains(".latin") ||
                p.endsWith(".ime") ||
                p.contains(".ime.")
        }

        internal fun isLikelyLauncherPackage(pkg: String): Boolean {
            val p = pkg.lowercase()
            return p.contains("launcher") ||
                p.contains("trebuchet") ||
                p == "com.miui.home" ||
                p == "com.sec.android.app.launcher"
        }
    }
}
