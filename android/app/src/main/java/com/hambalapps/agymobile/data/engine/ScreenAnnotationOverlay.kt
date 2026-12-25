package com.hambalapps.agymobile.data.engine

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Full-screen non-touchable `TYPE_ACCESSIBILITY_OVERLAY` rendering:
 * 1. A subtle animated screen-edge aura while the agent is observing, acting, listening, speaking, or paused.
 * 2. Rich `android_annotate` drawings (`BOX`, `ARROW`, `PULSE`, `CALLOUT`).
 */
class ScreenAnnotationOverlay(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var overlayView: AnnotationCanvasView? = null
    private var collectJob: Job? = null
    private var pruneRunnable: Runnable? = null

    fun attach() {
        mainHandler.post {
            if (overlayView != null) return@post
            val view = AnnotationCanvasView(context)
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    fitInsetsTypes = 0
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            runCatching {
                windowManager.addView(view, lp)
                overlayView = view
            }

            collectJob = scope.launch {
                OverlayControlBus.state.collectLatest { state ->
                    view.applyState(state)
                    schedulePrune(state)
                }
            }
        }
    }

    fun detach() {
        collectJob?.cancel()
        collectJob = null
        scope.cancel()
        mainHandler.post {
            pruneRunnable?.let { mainHandler.removeCallbacks(it) }
            pruneRunnable = null
            overlayView?.let { v ->
                v.stopAnimation()
                runCatching { windowManager.removeViewImmediate(v) }
            }
            overlayView = null
        }
    }

    fun setHiddenForScreenshot(hidden: Boolean): Boolean {
        val v = overlayView ?: return false
        val wasVisible = v.visibility == View.VISIBLE && v.hasVisibleContent()
        if (wasVisible || !hidden) {
            mainHandler.post {
                v.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
            }
        }
        return wasVisible
    }

    private fun schedulePrune(state: OverlayHudState) {
        pruneRunnable?.let { mainHandler.removeCallbacks(it) }
        pruneRunnable = null
        val timed = state.annotations.filter { it.durationMs > 0L }
        if (timed.isEmpty()) return
        val now = System.currentTimeMillis()
        val nextExpiryMs = timed.minOf { (it.createdAtMs + it.durationMs) - now }.coerceAtLeast(100L)
        val runnable = Runnable {
            OverlayControlBus.pruneExpiredAnnotations()
        }
        pruneRunnable = runnable
        mainHandler.postDelayed(runnable, nextExpiryMs + 40L)
    }

    private class AnnotationCanvasView(context: Context) : View(context) {
        private val density = context.resources.displayMetrics.density
        private var hudState: OverlayHudState = OverlayHudState()
        private var animProgress: Float = 0f
        private var animator: ValueAnimator? = null

        private val auraGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val auraLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val boxFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val boxStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.8f * density
        }
        private val arrowStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.2f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val arrowHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val pulseRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.8f * density
        }
        private val pulseDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val badgeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1f * density
        }
        private val badgeTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 12.5f * density
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        private val calloutTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 13.5f * density
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }

        fun hasVisibleContent(): Boolean {
            return shouldDrawAura() || hudState.annotations.isNotEmpty()
        }

        private fun shouldDrawAura(): Boolean {
            return hudState.visible && hudState.edgeAuraEnabled && hudState.phase in setOf(
                OverlayHudPhase.OBSERVING,
                OverlayHudPhase.ACTING,
                OverlayHudPhase.LISTENING,
                OverlayHudPhase.SPEAKING,
                OverlayHudPhase.PAUSED
            )
        }

        fun applyState(state: OverlayHudState) {
            hudState = state
            val needsAnim = shouldDrawAura() || state.annotations.any { it.kind == AnnotationKind.PULSE }
            if (needsAnim) {
                startAnimationIfNeeded()
            } else {
                stopAnimation()
            }
            invalidate()
        }

        private fun startAnimationIfNeeded() {
            if (animator?.isRunning == true) return
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1800L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    animProgress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        fun stopAnimation() {
            animator?.cancel()
            animator = null
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width
            val h = height
            if (w <= 0 || h <= 0) return

            if (shouldDrawAura()) {
                drawEdgeAura(canvas, w.toFloat(), h.toFloat())
            }
            if (hudState.annotations.isNotEmpty()) {
                for (ann in hudState.annotations) {
                    drawAnnotation(canvas, ann, w, h)
                }
            }
        }

        private fun drawEdgeAura(canvas: Canvas, w: Float, h: Float) {
            val theme = hudState.theme
            val baseColor = when (hudState.phase) {
                OverlayHudPhase.PAUSED -> theme.amberArgb
                OverlayHudPhase.LISTENING, OverlayHudPhase.SPEAKING -> theme.tertiaryArgb
                OverlayHudPhase.ERROR -> theme.errorArgb
                else -> theme.primaryArgb
            }
            val wave = 0.5f + 0.5f * sin(animProgress * Math.PI * 2.0).toFloat()
            val corner = 28f * density

            // Outer soft glow pass
            auraGlowPaint.color = withAlpha(baseColor, (48 + 38 * wave).toInt())
            auraGlowPaint.strokeWidth = (10f + 4f * wave) * density
            canvas.drawRoundRect(RectF(0f, 0f, w, h), corner, corner, auraGlowPaint)

            // Crisp hairline perimeter stroke
            val inset = 1.5f * density
            auraLinePaint.color = withAlpha(baseColor, (150 + 70 * wave).toInt())
            auraLinePaint.strokeWidth = 2.5f * density
            canvas.drawRoundRect(RectF(inset, inset, w - inset, h - inset), corner, corner, auraLinePaint)
        }

        private fun drawAnnotation(canvas: Canvas, ann: ScreenAnnotation, screenW: Int, screenH: Int) {
            val accent = ann.colorArgb ?: hudState.theme.primaryArgb
            when (ann.kind) {
                AnnotationKind.BOX -> drawBox(canvas, ann, accent, screenW, screenH)
                AnnotationKind.ARROW -> drawArrow(canvas, ann, accent, screenW, screenH)
                AnnotationKind.PULSE -> drawPulse(canvas, ann, accent, screenW, screenH)
                AnnotationKind.CALLOUT -> {
                    val ax = ann.x ?: ann.bounds?.centerX?.toFloat() ?: (screenW / 2f)
                    val ay = ann.y ?: ann.bounds?.top?.toFloat() ?: (screenH / 2f)
                    val label = ann.label?.takeIf { it.isNotBlank() } ?: return
                    drawCallout(canvas, ax, ay, label, accent, screenW, screenH)
                }
            }
        }

        private fun drawBox(canvas: Canvas, ann: ScreenAnnotation, accent: Int, screenW: Int, screenH: Int) {
            val b = ann.bounds ?: return
            if (!b.isValid()) return
            val pad = 3f * density
            val rect = RectF(
                (b.left - pad).coerceAtLeast(1f),
                (b.top - pad).coerceAtLeast(1f),
                (b.right + pad).coerceAtMost(screenW - 1f),
                (b.bottom + pad).coerceAtMost(screenH - 1f)
            )
            val radius = 12f * density

            // Subtle translucent fill + crisp glowing outline
            boxFillPaint.color = withAlpha(accent, 34)
            canvas.drawRoundRect(rect, radius, radius, boxFillPaint)

            boxStrokePaint.color = withAlpha(accent, 235)
            canvas.drawRoundRect(rect, radius, radius, boxStrokePaint)

            val label = ann.label?.takeIf { it.isNotBlank() } ?: return
            val padX = 8f * density
            val padY = 4f * density
            val textW = badgeTextPaint.measureText(label)
            val fm = badgeTextPaint.fontMetrics
            val pillW = textW + padX * 2f
            val pillH = (fm.descent - fm.ascent) + padY * 2f
            val pillLeft = rect.left.coerceIn(8f * density, (screenW - pillW - 8f * density).coerceAtLeast(8f * density))
            val pillTop = if (rect.top - pillH - 6f * density >= 8f * density) {
                rect.top - pillH - 6f * density
            } else {
                (rect.top + 6f * density).coerceAtMost((screenH - pillH - 8f * density).coerceAtLeast(8f * density))
            }

            badgeBgPaint.color = withAlpha(accent, 240)
            canvas.drawRoundRect(
                RectF(pillLeft, pillTop, pillLeft + pillW, pillTop + pillH),
                pillH / 2f,
                pillH / 2f,
                badgeBgPaint
            )
            badgeTextPaint.color = if (isLightColor(accent)) 0xFF0E1116.toInt() else Color.WHITE
            canvas.drawText(label, pillLeft + padX, pillTop + padY - fm.ascent, badgeTextPaint)
        }

        private fun drawArrow(canvas: Canvas, ann: ScreenAnnotation, accent: Int, screenW: Int, screenH: Int) {
            val targetX = ann.x ?: ann.bounds?.centerX?.toFloat() ?: return
            val targetY = ann.y ?: ann.bounds?.centerY?.toFloat() ?: return
            val (startX, startY) = computeArrowStart(
                targetX = targetX,
                targetY = targetY,
                explicitFromX = ann.fromX,
                explicitFromY = ann.fromY,
                screenW = screenW,
                screenH = screenH,
                offsetPx = 120f * density
            )

            // Quadratic bezier curve with slight arc for elegance
            val midX = (startX + targetX) / 2f
            val midY = (startY + targetY) / 2f
            val perpX = -(targetY - startY) * 0.14f
            val perpY = (targetX - startX) * 0.14f
            val ctrlX = midX + perpX
            val ctrlY = midY + perpY

            val path = Path().apply {
                moveTo(startX, startY)
                quadTo(ctrlX, ctrlY, targetX, targetY)
            }
            arrowStrokePaint.color = withAlpha(accent, 235)
            canvas.drawPath(path, arrowStrokePaint)

            // Filled arrowhead aligned to end tangent
            val angle = atan2((targetY - ctrlY).toDouble(), (targetX - ctrlX).toDouble())
            val headLen = 14f * density
            val spread = Math.toRadians(28.0)
            val x1 = targetX - (headLen * cos(angle - spread)).toFloat()
            val y1 = targetY - (headLen * sin(angle - spread)).toFloat()
            val x2 = targetX - (headLen * cos(angle + spread)).toFloat()
            val y2 = targetY - (headLen * sin(angle + spread)).toFloat()

            val head = Path().apply {
                moveTo(targetX, targetY)
                lineTo(x1, y1)
                lineTo(x2, y2)
                close()
            }
            arrowHeadPaint.color = withAlpha(accent, 245)
            canvas.drawPath(head, arrowHeadPaint)

            ann.label?.takeIf { it.isNotBlank() }?.let { label ->
                drawCallout(canvas, startX, startY, label, accent, screenW, screenH)
            }
        }

        private fun drawPulse(canvas: Canvas, ann: ScreenAnnotation, accent: Int, screenW: Int, screenH: Int) {
            val cx = ann.x ?: ann.bounds?.centerX?.toFloat() ?: return
            val cy = ann.y ?: ann.bounds?.centerY?.toFloat() ?: return

            for (i in 0..1) {
                val t = (animProgress + i * 0.5f) % 1f
                val r = (10f + 34f * t) * density
                val alpha = ((1f - t) * 210f).toInt().coerceIn(0, 255)
                pulseRingPaint.color = withAlpha(accent, alpha)
                canvas.drawCircle(cx, cy, r, pulseRingPaint)
            }
            pulseDotPaint.color = withAlpha(accent, 235)
            canvas.drawCircle(cx, cy, 7f * density, pulseDotPaint)

            ann.label?.takeIf { it.isNotBlank() }?.let { label ->
                drawCallout(canvas, cx, cy - 18f * density, label, accent, screenW, screenH)
            }
        }

        private fun drawCallout(
            canvas: Canvas,
            anchorX: Float,
            anchorY: Float,
            label: String,
            accent: Int,
            screenW: Int,
            screenH: Int
        ) {
            val theme = hudState.theme
            val maxTextW = (screenW * 0.68f).toInt().coerceAtLeast((140f * density).toInt())
            calloutTextPaint.color = theme.onSurfaceArgb
            val layout = StaticLayout.Builder
                .obtain(label, 0, label.length, calloutTextPaint, maxTextW)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setMaxLines(3)
                .build()

            var longestLine = 0f
            for (i in 0 until layout.lineCount) {
                longestLine = maxOf(longestLine, layout.getLineWidth(i))
            }
            val padX = 12f * density
            val padY = 8f * density
            val boxW = longestLine + padX * 2f
            val boxH = layout.height + padY * 2f
            val box = clampCalloutPosition(
                anchorX = anchorX,
                anchorY = anchorY,
                boxW = boxW,
                boxH = boxH,
                screenW = screenW,
                screenH = screenH,
                marginPx = 12f * density,
                gapPx = 10f * density,
                preferAbove = true
            )

            val rect = RectF(box.left, box.top, box.right, box.bottom)
            val corner = 14f * density

            badgeBgPaint.color = withAlpha(theme.surfaceHighArgb, 244)
            canvas.drawRoundRect(rect, corner, corner, badgeBgPaint)

            badgeBorderPaint.color = withAlpha(accent, 195)
            canvas.drawRoundRect(rect, corner, corner, badgeBorderPaint)

            canvas.save()
            canvas.translate(box.left + padX, box.top + padY)
            layout.draw(canvas)
            canvas.restore()
        }

        private fun withAlpha(argb: Int, alpha: Int): Int {
            return (argb and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
        }

        private fun isLightColor(argb: Int): Boolean {
            val r = (argb shr 16) and 0xFF
            val g = (argb shr 8) and 0xFF
            val b = argb and 0xFF
            val lum = (0.299 * r + 0.587 * g + 0.114 * b)
            return lum > 165.0
        }
    }
}
