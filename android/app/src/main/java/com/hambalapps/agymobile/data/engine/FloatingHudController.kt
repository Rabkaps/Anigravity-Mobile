package com.hambalapps.agymobile.data.engine

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewPropertyAnimator
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Manages the draggable Material 3 Expressive Floating HUD (`TYPE_ACCESSIBILITY_OVERLAY`)
 * with 3 morphing states (Docked Edge Orb, Compact Floating Pill, Expanded Quick-Drawer),
 * layered glass-ceramic surfaces, animated active border shimmer, spring physics,
 * Push-to-Talk voice input (`SpeechRecognizer`), and optional spoken replies (`TextToSpeech`).
 */
class FloatingHudController(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager: WindowManager? by lazy {
        context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val density = context.resources.displayMetrics.density
    private val touchSlop = runCatching {
        ViewConfiguration.get(context).scaledTouchSlop
    }.getOrDefault((8 * density).toInt())

    private var isPreviewMode: Boolean = false

    private var rootContainer: LinearLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var stateJob: Job? = null
    private var speakJob: Job? = null

    // Active animators & transition state
    private var edgeSnapAnimator: ValueAnimator? = null
    private var drawerAnimator: ViewPropertyAnimator? = null
    private var lastDocked: Boolean? = null
    private var lastExpanded: Boolean? = null
    private var lastCaptionText: String = ""

    // Views
    private var orbView: HudGlassFrame? = null
    private var orbGraphic: StatusOrbWaveformView? = null
    private var pillContainer: HudGlassLinearLayout? = null
    private var pillOrbWaveform: StatusOrbWaveformView? = null
    private var captionView: TextView? = null
    private var expandChevron: HudChevronView? = null
    private var micButton: HudIconButton? = null
    private var pauseButton: HudIconButton? = null
    private var stopButton: HudIconButton? = null

    private var drawerCard: HudGlassLinearLayout? = null
    private var drawerGrabber: View? = null
    private var drawerPhaseDot: View? = null
    private var drawerHeaderTitle: TextView? = null
    private var drawerAppLabel: TextView? = null
    private var dockChip: TextView? = null
    private var drawerStepsCard: LinearLayout? = null
    private var drawerStepsContainer: LinearLayout? = null
    private var ttsChip: TextView? = null
    private var liveChip: TextView? = null
    private var clearDrawingsChip: TextView? = null
    private var openAppChip: TextView? = null
    private var inputComposerPill: LinearLayout? = null
    private var quickInput: EditText? = null
    private var quickSendButton: HudIconButton? = null

    private var isWindowAttached = false
    private var isFocusableForTyping = false
    private var lastRenderedTheme: OverlayThemeColors? = null
    private var currentState: OverlayHudState = OverlayHudState()

    // Voice I/O
    private var speechRecognizer: SpeechRecognizer? = null
    private var isListening = false
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    fun attach() {
        mainHandler.post {
            if (stateJob != null) return@post
            stateJob = scope.launch {
                OverlayControlBus.state.collectLatest { state ->
                    currentState = state
                    renderState(state)
                }
            }
            speakJob = scope.launch {
                OverlayControlBus.speakEvents.collectLatest { text ->
                    if (currentState.voiceRepliesEnabled) {
                        speakText(text)
                    }
                }
            }
        }
    }

    fun detach() {
        stateJob?.cancel()
        stateJob = null
        speakJob?.cancel()
        speakJob = null
        scope.cancel()
        mainHandler.post {
            stopListening()
            shutdownTts()
            removeWindow()
        }
    }

    fun setHiddenForScreenshot(hidden: Boolean): Boolean {
        if (currentState.docked) return false
        val root = rootContainer ?: return false
        val wasVisible = isWindowAttached && root.visibility == View.VISIBLE
        if (wasVisible || !hidden) {
            mainHandler.post {
                root.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
            }
        }
        return wasVisible
    }

    internal fun createPreviewView(state: OverlayHudState): View {
        isPreviewMode = true
        currentState = state
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
        }
        buildOrbView(container)
        buildPillView(container)
        buildDrawerView(container)
        rootContainer = container
        isWindowAttached = true
        renderState(state.copy(visible = true))
        return container
    }

    private fun animatorsEnabled(): Boolean {
        if (isPreviewMode) return false
        return runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) > 0f
        }.getOrDefault(true)
    }

    private fun ensureWindow() {
        if (isWindowAttached && rootContainer != null) return
        val wm = windowManager ?: return
        val dm = context.resources.displayMetrics
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
        }

        buildOrbView(container)
        buildPillView(container)
        buildDrawerView(container)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            baseWindowFlags(),
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = (dm.heightPixels * 0.13f).toInt().coerceAtLeast(dp(56))
        }

        runCatching {
            wm.addView(container, lp)
            rootContainer = container
            layoutParams = lp
            isWindowAttached = true
            isFocusableForTyping = false
            lastDocked = null
            lastExpanded = null
            lastCaptionText = ""

            if (animatorsEnabled()) {
                container.alpha = 0f
                container.scaleX = 0.90f
                container.scaleY = 0.90f
                container.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(220L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
        }
    }

    private fun removeWindow() {
        if (!isWindowAttached) return
        edgeSnapAnimator?.cancel()
        edgeSnapAnimator = null
        drawerAnimator?.cancel()
        drawerAnimator = null
        orbView?.stopShimmer()
        pillContainer?.stopShimmer()
        drawerCard?.stopShimmer()
        orbGraphic?.stopAnimation()
        pillOrbWaveform?.stopAnimation()
        orbView?.animate()?.cancel()
        pillContainer?.animate()?.cancel()
        captionView?.animate()?.cancel()
        rootContainer?.let { v ->
            v.animate().cancel()
            runCatching { windowManager?.removeViewImmediate(v) }
        }
        rootContainer = null
        layoutParams = null
        isWindowAttached = false
        isFocusableForTyping = false
        lastDocked = null
        lastExpanded = null
        lastCaptionText = ""
    }

    private fun baseWindowFlags(): Int =
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL

    private fun setTypingFocus(enabled: Boolean) {
        if (isFocusableForTyping == enabled) return
        val lp = layoutParams ?: return
        val root = rootContainer ?: return
        isFocusableForTyping = enabled
        lp.flags = if (enabled) {
            (lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv())
        } else {
            (lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        }
        runCatching { windowManager?.updateViewLayout(root, lp) }
        refreshComposerBorder(currentState.theme, currentState.phase)
        if (!enabled) {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(quickInput?.windowToken, 0)
            quickInput?.clearFocus()
        }
    }

    private fun clampWindowIntoBounds(animate: Boolean) {
        val root = rootContainer ?: return
        val lp = layoutParams ?: return
        val dm = context.resources.displayMetrics
        val w = root.width
        val h = root.height
        if (w <= 0 || h <= 0) return

        val padX = dp(10)
        val minY = dp(28)
        val maxX = (dm.widthPixels - w - padX).coerceAtLeast(padX)
        val maxY = (dm.heightPixels - h - dp(24)).coerceAtLeast(minY)
        val targetX = lp.x.coerceIn(padX, maxX)
        val targetY = lp.y.coerceIn(minY, maxY)
        if (targetX == lp.x && targetY == lp.y) return

        edgeSnapAnimator?.cancel()
        if (!animate || !animatorsEnabled()) {
            lp.x = targetX
            lp.y = targetY
            runCatching { windowManager?.updateViewLayout(root, lp) }
            return
        }

        val startX = lp.x
        val startY = lp.y
        edgeSnapAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 240L
            interpolator = DecelerateInterpolator()
            addUpdateListener { va ->
                val f = va.animatedValue as Float
                lp.x = (startX + (targetX - startX) * f).toInt()
                lp.y = (startY + (targetY - startY) * f).toInt()
                runCatching { windowManager?.updateViewLayout(root, lp) }
            }
            start()
        }
    }

    private fun buildOrbView(parent: LinearLayout) {
        val size = dp(52)
        val graphic = StatusOrbWaveformView(context, isCompactOrb = true)
        val frame = HudGlassFrame(context, cornerRadiusPx = size / 2f).apply {
            layoutParams = LinearLayout.LayoutParams(size, size)
            elevation = dp(12).toFloat()
            addView(graphic, FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER))
            visibility = View.GONE
        }
        installDragTouchListener(
            target = frame,
            onTap = {
                frame.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                OverlayControlBus.setDocked(false)
            },
            snapOnRelease = true
        )
        orbView = frame
        orbGraphic = graphic
        parent.addView(frame)
    }

    private fun buildPillView(parent: LinearLayout) {
        val dm = context.resources.displayMetrics
        val pill = HudGlassLinearLayout(context, cornerRadiusPx = dp(999).toFloat()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(7), dp(8), dp(7))
            elevation = dp(12).toFloat()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val orbWave = StatusOrbWaveformView(context, isCompactOrb = false).apply {
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply {
                marginEnd = dp(8)
            }
        }
        pill.addView(orbWave)

        val captionRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(8)
            }
        }

        val maxCapWidth = (dm.widthPixels - dp(216)).coerceIn(dp(92), dp(172))
        val caption = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            letterSpacing = -0.01f
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            maxWidth = maxCapWidth
            minWidth = dp(52)
            text = "Ready"
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(4)
            }
        }
        captionRow.addView(caption)

        val chevron = HudChevronView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(12), dp(12))
        }
        captionRow.addView(chevron)

        installDragTouchListener(
            target = captionRow,
            dragScaleTarget = pill,
            onTap = {
                captionRow.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                val nextExpanded = !currentState.expanded
                if (!nextExpanded) setTypingFocus(false)
                OverlayControlBus.setExpanded(nextExpanded)
            },
            onLongPress = {
                captionRow.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                setTypingFocus(false)
                OverlayControlBus.setDocked(true)
            },
            snapOnRelease = false
        )
        pill.addView(captionRow)

        val micBtn = HudIconButton(context, HudIconType.MIC).apply {
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(5) }
            installPressScaleFeedback(this)
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                toggleVoiceInput()
            }
        }
        pill.addView(micBtn)

        val pauseBtn = HudIconButton(context, HudIconType.PAUSE).apply {
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(5) }
            installPressScaleFeedback(this)
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                stopSpeaking()
                OverlayControlBus.togglePause()
            }
        }
        pill.addView(pauseBtn)

        val stopBtn = HudIconButton(context, HudIconType.CLOSE).apply {
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
            installPressScaleFeedback(this)
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                val active = isListening || currentState.phase in setOf(
                    OverlayHudPhase.OBSERVING,
                    OverlayHudPhase.ACTING,
                    OverlayHudPhase.LISTENING,
                    OverlayHudPhase.SPEAKING
                )
                if (active) {
                    stopListening()
                    stopSpeaking()
                    setTypingFocus(false)
                    OverlayControlBus.clearAnnotations()
                    OverlayControlBus.updateStep(OverlayHudPhase.IDLE, "Stopped", recordHistory = true)
                    OverlayControlBus.emitCommand(OverlayUserCommand.StopAgent)
                } else {
                    setTypingFocus(false)
                    OverlayControlBus.hideHud()
                }
            }
        }
        pill.addView(stopBtn)

        // Allow dragging from the orb/background too
        installDragTouchListener(
            target = pill,
            dragScaleTarget = pill,
            onTap = {
                val nextExpanded = !currentState.expanded
                if (!nextExpanded) setTypingFocus(false)
                OverlayControlBus.setExpanded(nextExpanded)
            },
            onLongPress = {
                setTypingFocus(false)
                OverlayControlBus.setDocked(true)
            },
            snapOnRelease = false
        )

        pillContainer = pill
        pillOrbWaveform = orbWave
        captionView = caption
        expandChevron = chevron
        micButton = micBtn
        pauseButton = pauseBtn
        stopButton = stopBtn
        parent.addView(pill)
    }

    private fun buildDrawerView(parent: LinearLayout) {
        val dm = context.resources.displayMetrics
        val drawerWidth = (dm.widthPixels - dp(24)).coerceIn(dp(288), dp(348))
        val cardRadius = dp(24).toFloat()

        val card = HudGlassLinearLayout(context, cornerRadiusPx = cardRadius).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(14))
            elevation = dp(14).toFloat()
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(drawerWidth, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        }

        // Top centered grabber pill
        val grabber = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(10)
            }
        }
        card.addView(grabber)

        // Header row
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(10)
            }
        }
        val titleStack = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }
        val phaseRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val phaseDot = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(7), dp(7)).apply {
                marginEnd = dp(6)
            }
        }
        val titleTv = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            letterSpacing = 0.08f
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            text = "READY"
        }
        phaseRow.addView(phaseDot)
        phaseRow.addView(titleTv)

        val appTv = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            text = ""
            setPadding(0, dp(2), 0, 0)
        }
        titleStack.addView(phaseRow)
        titleStack.addView(appTv)
        header.addView(titleStack)

        val dockBtn = makeChip("Dock", minHeightDp = 28, horizontalPaddingDp = 12) {
            setTypingFocus(false)
            OverlayControlBus.setDocked(true)
        }
        header.addView(dockBtn)
        card.addView(header)

        // Recessed Recent Steps card
        val stepsCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(9), dp(12), dp(9))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(10)
            }
        }
        val stepsBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        stepsCard.addView(stepsBox)
        card.addView(stepsCard)

        // 2x2 Equal-Width Action Chip Grid (prevents narrow-screen vertical letter wrapping)
        val chipGrid = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(10)
            }
        }

        val row1 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(6)
            }
        }
        val ttsBtn = makeChip("Voice: Off", minHeightDp = 34, horizontalPaddingDp = 10) {
            val next = !currentState.voiceRepliesEnabled
            OverlayControlBus.updatePreferences(
                autoShowHud = currentState.autoShowHud,
                edgeAura = currentState.edgeAuraEnabled,
                tapRipple = currentState.tapRippleEnabled,
                voiceReplies = next,
                stepLoop = currentState.stepLoopEnabled
            )
            if (!next) stopSpeaking()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(34), 1f).apply {
                marginEnd = dp(6)
            }
        }
        val liveBtn = makeChip("Live: Off", minHeightDp = 34, horizontalPaddingDp = 10) {
            val next = !currentState.stepLoopEnabled
            OverlayControlBus.updatePreferences(
                autoShowHud = currentState.autoShowHud,
                edgeAura = currentState.edgeAuraEnabled,
                tapRipple = currentState.tapRippleEnabled,
                voiceReplies = currentState.voiceRepliesEnabled,
                stepLoop = next
            )
            OverlayControlBus.emitCommand(OverlayUserCommand.ToggleStepLoop(next))
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(34), 1f)
        }
        row1.addView(ttsBtn)
        row1.addView(liveBtn)

        val row2 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val clearBtn = makeChip("Reset", minHeightDp = 34, horizontalPaddingDp = 10) {
            OverlayControlBus.clearAnnotations()
            OverlayControlBus.emitCommand(OverlayUserCommand.ResetHudSession)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(34), 1f).apply {
                marginEnd = dp(6)
            }
        }
        val openBtn = makeChip("Open App", minHeightDp = 34, horizontalPaddingDp = 10) {
            setTypingFocus(false)
            OverlayControlBus.setExpanded(false)
            OverlayControlBus.emitCommand(OverlayUserCommand.OpenMainApp)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(34), 1f)
        }
        row2.addView(clearBtn)
        row2.addView(openBtn)

        chipGrid.addView(row1)
        chipGrid.addView(row2)
        card.addView(chipGrid)

        // Integrated Quick-Input Composer pill
        val composerPill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(4), dp(5), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(42)
            )
        }
        val input = EditText(context).apply {
            hint = "Ask about this screen…"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setPadding(0, 0, dp(6), 0)
            setBackgroundColor(Color.TRANSPARENT)
            isCursorVisible = !isPreviewMode
            isSingleLine = true
            maxLines = 1
            includeFontPadding = false
            imeOptions = EditorInfo.IME_ACTION_SEND
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            setOnTouchListener { v, event ->
                if (event.action == MotionEvent.ACTION_DOWN) {
                    setTypingFocus(true)
                    v.requestFocus()
                    v.post {
                        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                        imm?.showSoftInput(v, InputMethodManager.SHOW_IMPLICIT)
                    }
                }
                false
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    submitQuickInput()
                    true
                } else false
            }
        }
        val sendBtn = HudIconButton(context, HudIconType.SEND).apply {
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
            installPressScaleFeedback(this)
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                submitQuickInput()
            }
        }
        composerPill.addView(input)
        composerPill.addView(sendBtn)
        card.addView(composerPill)

        drawerCard = card
        drawerGrabber = grabber
        drawerPhaseDot = phaseDot
        drawerHeaderTitle = titleTv
        drawerAppLabel = appTv
        dockChip = dockBtn
        drawerStepsCard = stepsCard
        drawerStepsContainer = stepsBox
        ttsChip = ttsBtn
        liveChip = liveBtn
        clearDrawingsChip = clearBtn
        openAppChip = openBtn
        inputComposerPill = composerPill
        quickInput = input
        quickSendButton = sendBtn
        parent.addView(card)
    }

    private fun submitQuickInput() {
        val text = quickInput?.text?.toString()?.trim().orEmpty()
        quickInput?.setText("")
        setTypingFocus(false)
        if (text.isBlank()) return
        OverlayControlBus.setExpanded(false)
        OverlayControlBus.updateStep(OverlayHudPhase.OBSERVING, text.take(40), recordHistory = true)
        OverlayControlBus.emitCommand(OverlayUserCommand.SubmitPrompt(text, includeScreenHint = true))
    }

    private fun makeChip(
        label: String,
        minHeightDp: Int = 32,
        horizontalPaddingDp: Int = 12,
        onClick: () -> Unit
    ): TextView {
        return TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            includeFontPadding = false
            minHeight = dp(minHeightDp)
            setPadding(dp(horizontalPaddingDp), dp(4), dp(horizontalPaddingDp), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(minHeightDp)
            )
            installPressScaleFeedback(this)
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                onClick()
            }
        }
    }

    private fun renderState(state: OverlayHudState) {
        if (!state.visible) {
            if (isListening) stopListening()
            removeWindow()
            return
        }
        ensureWindow()
        if (!isWindowAttached) return

        val theme = state.theme
        val accent = accentForPhase(state.phase, theme)
        val isPhaseActive = state.phase in setOf(
            OverlayHudPhase.OBSERVING,
            OverlayHudPhase.ACTING,
            OverlayHudPhase.LISTENING,
            OverlayHudPhase.SPEAKING
        )

        val dockedChanged = lastDocked != null && lastDocked != state.docked
        val expandedChanged = lastExpanded != null && lastExpanded != state.expanded
        lastDocked = state.docked
        lastExpanded = state.expanded

        // Orb <-> Pill transition
        if (state.docked) {
            orbView?.visibility = View.VISIBLE
            pillContainer?.visibility = View.GONE
            drawerAnimator?.cancel()
            drawerCard?.visibility = View.GONE
            if (dockedChanged && animatorsEnabled()) {
                orbView?.apply {
                    animate().cancel()
                    alpha = 0f
                    scaleX = 0.82f
                    scaleY = 0.82f
                    animate()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(200L)
                        .setInterpolator(OvershootInterpolator(0.6f))
                        .start()
                }
            }
            if (dockedChanged) {
                rootContainer?.post { clampWindowIntoBounds(animate = true) }
            }
        } else {
            orbView?.visibility = View.GONE
            pillContainer?.visibility = View.VISIBLE
            if (dockedChanged && animatorsEnabled()) {
                pillContainer?.apply {
                    animate().cancel()
                    alpha = 0f
                    scaleX = 0.88f
                    scaleY = 0.88f
                    animate()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(220L)
                        .setInterpolator(OvershootInterpolator(0.6f))
                        .start()
                }
            }
            if (dockedChanged) {
                rootContainer?.post { clampWindowIntoBounds(animate = true) }
            }
        }

        // Drawer Expand / Collapse animation
        val card = drawerCard
        if (card != null) {
            val shouldShowDrawer = !state.docked && state.expanded
            if (shouldShowDrawer) {
                val wasHidden = card.visibility != View.VISIBLE
                card.visibility = View.VISIBLE
                if ((wasHidden || expandedChanged) && animatorsEnabled()) {
                    drawerAnimator?.cancel()
                    card.alpha = 0f
                    card.translationY = -dp(10).toFloat()
                    card.scaleY = 0.94f
                    card.pivotY = 0f
                    drawerAnimator = card.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .scaleY(1f)
                        .setDuration(220L)
                        .setInterpolator(DecelerateInterpolator())
                        .setListener(null)
                    drawerAnimator?.start()
                } else if (wasHidden) {
                    card.alpha = 1f
                    card.translationY = 0f
                    card.scaleY = 1f
                }
                if (wasHidden || expandedChanged) {
                    rootContainer?.post { clampWindowIntoBounds(animate = true) }
                }
            } else if (card.visibility == View.VISIBLE) {
                if (expandedChanged && animatorsEnabled() && !state.docked) {
                    drawerAnimator?.cancel()
                    card.pivotY = 0f
                    drawerAnimator = card.animate()
                        .alpha(0f)
                        .translationY(-dp(8).toFloat())
                        .scaleY(0.95f)
                        .setDuration(150L)
                        .setInterpolator(DecelerateInterpolator())
                        .setListener(object : AnimatorListenerAdapter() {
                            override fun onAnimationEnd(animation: Animator) {
                                card.visibility = View.GONE
                                card.alpha = 1f
                                card.translationY = 0f
                                card.scaleY = 1f
                            }
                        })
                    drawerAnimator?.start()
                } else {
                    drawerAnimator?.cancel()
                    card.visibility = View.GONE
                }
            }
        }

        // Surface styling & animated border shimmer
        val strokeColor = if (isPhaseActive || state.phase == OverlayHudPhase.PAUSED || state.phase == OverlayHudPhase.ERROR) {
            withAlpha(accent, 210)
        } else {
            withAlpha(theme.outlineVariantArgb, 145)
        }
        val surfaceBg = buildLayeredSurfaceDrawable(
            baseColor = theme.surfaceHighArgb,
            radius = dp(26).toFloat(),
            strokeColor = strokeColor,
            strokeW = 1.2f * density,
            alpha = 244
        )
        val pillBg = buildLayeredSurfaceDrawable(
            baseColor = theme.surfaceHighArgb,
            radius = dp(999).toFloat(),
            strokeColor = strokeColor,
            strokeW = 1.2f * density,
            alpha = 244
        )
        val cardBg = buildLayeredSurfaceDrawable(
            baseColor = theme.surfaceHighArgb,
            radius = dp(24).toFloat(),
            strokeColor = withAlpha(theme.outlineVariantArgb, 155),
            strokeW = 1.1f * density,
            alpha = 248
        )

        orbView?.apply {
            background = surfaceBg
            updateGlassEffect(accent, isPhaseActive, animatorsEnabled())
            applyShadowTint(this, accent, isPhaseActive)
        }
        orbGraphic?.update(state.phase, accent, state.voiceLevel, previewStatic = isPreviewMode)

        pillContainer?.apply {
            background = pillBg
            updateGlassEffect(accent, isPhaseActive, animatorsEnabled())
            applyShadowTint(this, accent, isPhaseActive)
        }
        pillOrbWaveform?.update(state.phase, accent, state.voiceLevel, previewStatic = isPreviewMode)

        expandChevron?.update(state.expanded, theme.onSurfaceVariantArgb)

        captionView?.setTextColor(theme.onSurfaceArgb)
        if (lastCaptionText != state.caption) {
            val shouldPulse = lastCaptionText.isNotEmpty() &&
                state.phase != OverlayHudPhase.LISTENING &&
                animatorsEnabled()
            lastCaptionText = state.caption
            captionView?.text = state.caption
            if (shouldPulse) {
                captionView?.apply {
                    animate().cancel()
                    alpha = 0.6f
                    animate().alpha(1f).setDuration(140L).start()
                }
            }
        }

        // Refined circular buttons with subtle inner ring
        val btnBg = withAlpha(theme.surfaceArgb, 215)
        val btnStroke = withAlpha(theme.outlineVariantArgb, 95)
        micButton?.applyStyle(
            bgColor = if (isListening || state.phase == OverlayHudPhase.LISTENING) withAlpha(theme.tertiaryArgb, 235) else btnBg,
            strokeColor = if (isListening || state.phase == OverlayHudPhase.LISTENING) withAlpha(theme.tertiaryArgb, 255) else btnStroke,
            iconColor = if (isListening || state.phase == OverlayHudPhase.LISTENING) 0xFF071916.toInt() else theme.onSurfaceArgb,
            iconType = HudIconType.MIC
        )
        pauseButton?.applyStyle(
            bgColor = if (state.isPausedByUser) withAlpha(theme.amberArgb, 235) else btnBg,
            strokeColor = if (state.isPausedByUser) withAlpha(theme.amberArgb, 255) else btnStroke,
            iconColor = if (state.isPausedByUser) 0xFF231700.toInt() else theme.onSurfaceArgb,
            iconType = if (state.isPausedByUser) HudIconType.PLAY else HudIconType.PAUSE
        )
        val isActive = isListening || isPhaseActive
        val errorLum = (0.299 * Color.red(theme.errorArgb) +
            0.587 * Color.green(theme.errorArgb) +
            0.114 * Color.blue(theme.errorArgb)) / 255.0
        val stopIconColor = if (errorLum > 0.6) 0xFF5A0A0D.toInt() else Color.WHITE
        stopButton?.applyStyle(
            bgColor = if (isActive) withAlpha(theme.errorArgb, 235) else btnBg,
            strokeColor = if (isActive) withAlpha(theme.errorArgb, 255) else btnStroke,
            iconColor = if (isActive) stopIconColor else theme.onSurfaceVariantArgb,
            iconType = if (isActive) HudIconType.STOP else HudIconType.CLOSE
        )

        // Expanded Drawer visuals
        if (!state.docked && state.expanded) {
            card?.apply {
                background = cardBg
                updateGlassEffect(accent, isPhaseActive, animatorsEnabled())
                applyShadowTint(this, accent, isPhaseActive)
            }
            drawerGrabber?.background = roundedBg(
                fill = withAlpha(theme.onSurfaceVariantArgb, 90),
                radius = dp(999).toFloat(),
                strokeColor = Color.TRANSPARENT,
                strokeW = 0f
            )
            val dotColor = if (state.phase == OverlayHudPhase.IDLE) theme.tertiaryArgb else accent
            drawerPhaseDot?.background = roundedBg(
                fill = dotColor,
                radius = dp(999).toFloat(),
                strokeColor = Color.TRANSPARENT,
                strokeW = 0f
            )
            drawerHeaderTitle?.text = when (state.phase) {
                OverlayHudPhase.PAUSED -> "PAUSED · USER IN CONTROL"
                OverlayHudPhase.OBSERVING -> "OBSERVING SCREEN"
                OverlayHudPhase.ACTING -> "PERFORMING ACTION"
                OverlayHudPhase.LISTENING -> "LISTENING…"
                OverlayHudPhase.SPEAKING -> "SPEAKING"
                OverlayHudPhase.ERROR -> "ERROR"
                OverlayHudPhase.IDLE -> "READY"
            }
            drawerHeaderTitle?.setTextColor(
                if (state.phase == OverlayHudPhase.IDLE) theme.onSurfaceVariantArgb else accent
            )
            drawerAppLabel?.text = state.foregroundApp.substringAfterLast('.').ifBlank { "Home" }
            drawerAppLabel?.setTextColor(theme.onSurfaceArgb)

            val chipBg = withAlpha(theme.surfaceArgb, 215)
            val chipStroke = withAlpha(theme.outlineVariantArgb, 110)

            dockChip?.setTextColor(theme.onSurfaceArgb)
            dockChip?.background = roundedBg(chipBg, dp(999).toFloat(), chipStroke, density)

            drawerStepsCard?.background = roundedBg(
                fill = withAlpha(theme.surfaceArgb, 210),
                radius = dp(14).toFloat(),
                strokeColor = withAlpha(theme.outlineVariantArgb, 85),
                strokeW = density
            )

            ttsChip?.text = if (state.voiceRepliesEnabled) "Voice: On" else "Voice: Off"
            ttsChip?.setTextColor(if (state.voiceRepliesEnabled) theme.onPrimaryArgb else theme.onSurfaceArgb)
            ttsChip?.background = roundedBg(
                if (state.voiceRepliesEnabled) theme.primaryArgb else chipBg,
                dp(999).toFloat(),
                if (state.voiceRepliesEnabled) withAlpha(theme.primaryArgb, 255) else chipStroke,
                density
            )

            liveChip?.text = if (state.stepLoopEnabled) "Live: On" else "Live: Off"
            liveChip?.setTextColor(if (state.stepLoopEnabled) theme.onPrimaryArgb else theme.onSurfaceArgb)
            liveChip?.background = roundedBg(
                if (state.stepLoopEnabled) theme.primaryArgb else chipBg,
                dp(999).toFloat(),
                if (state.stepLoopEnabled) withAlpha(theme.primaryArgb, 255) else chipStroke,
                density
            )

            clearDrawingsChip?.setTextColor(theme.onSurfaceArgb)
            clearDrawingsChip?.background = roundedBg(chipBg, dp(999).toFloat(), chipStroke, density)

            openAppChip?.setTextColor(theme.onSurfaceArgb)
            openAppChip?.background = roundedBg(chipBg, dp(999).toFloat(), chipStroke, density)

            quickInput?.setTextColor(theme.onSurfaceArgb)
            quickInput?.setHintTextColor(withAlpha(theme.onSurfaceVariantArgb, 180))
            refreshComposerBorder(theme, state.phase)
            quickSendButton?.applyStyle(
                bgColor = theme.primaryArgb,
                strokeColor = Color.TRANSPARENT,
                iconColor = theme.onPrimaryArgb,
                iconType = HudIconType.SEND
            )

            drawerStepsContainer?.let { box ->
                box.removeAllViews()
                val shown = state.recentSteps.takeLast(3)
                if (shown.isEmpty()) {
                    val empty = TextView(context).apply {
                        text = "No recent steps yet."
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        isSingleLine = true
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        includeFontPadding = false
                        setTextColor(withAlpha(theme.onSurfaceVariantArgb, 190))
                    }
                    box.addView(empty)
                } else {
                    for ((idx, entry) in shown.withIndex()) {
                        val row = TextView(context).apply {
                            val marker = if (entry.done) "✓  " else "●  "
                            text = marker + entry.text
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                            isSingleLine = true
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            includeFontPadding = false
                            setTextColor(if (entry.done) theme.onSurfaceVariantArgb else theme.onSurfaceArgb)
                            setPadding(0, if (idx == 0) 0 else dp(5), 0, 0)
                        }
                        box.addView(row)
                    }
                }
            }
        }

        lastRenderedTheme = theme
    }

    private fun refreshComposerBorder(theme: OverlayThemeColors, phase: OverlayHudPhase) {
        val pill = inputComposerPill ?: return
        val accent = accentForPhase(phase, theme)
        val stroke = if (isFocusableForTyping) {
            withAlpha(accent, 230)
        } else {
            withAlpha(theme.outlineVariantArgb, 125)
        }
        val strokeW = if (isFocusableForTyping) 1.5f * density else density
        pill.background = roundedBg(
            fill = withAlpha(theme.surfaceArgb, 230),
            radius = dp(999).toFloat(),
            strokeColor = stroke,
            strokeW = strokeW
        )
    }

    private fun applyShadowTint(view: View, accent: Int, isActive: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val tint = if (isActive) withAlpha(accent, 140) else Color.argb(95, 0, 0, 0)
            view.outlineSpotShadowColor = tint
            view.outlineAmbientShadowColor = withAlpha(tint, 80)
        }
    }

    private fun accentForPhase(phase: OverlayHudPhase, theme: OverlayThemeColors): Int = when (phase) {
        OverlayHudPhase.PAUSED -> theme.amberArgb
        OverlayHudPhase.LISTENING, OverlayHudPhase.SPEAKING -> theme.tertiaryArgb
        OverlayHudPhase.ERROR -> theme.errorArgb
        OverlayHudPhase.OBSERVING, OverlayHudPhase.ACTING -> theme.primaryArgb
        OverlayHudPhase.IDLE -> theme.outlineVariantArgb
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun installPressScaleFeedback(target: View, pressedScale: Float = 0.89f) {
        target.setOnTouchListener { v, event ->
            if (!animatorsEnabled()) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    v.animate().scaleX(pressedScale).scaleY(pressedScale).setDuration(90L).start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(180L)
                        .setInterpolator(OvershootInterpolator(0.9f))
                        .start()
                }
            }
            false
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun installDragTouchListener(
        target: View,
        dragScaleTarget: View = target,
        onTap: () -> Unit,
        onLongPress: (() -> Unit)? = null,
        snapOnRelease: Boolean = false
    ) {
        var downRawX = 0f
        var downRawY = 0f
        var startLpX = 0
        var startLpY = 0
        var dragging = false
        var longPressTriggered = false

        val longPressRunnable = Runnable {
            if (!dragging && onLongPress != null) {
                longPressTriggered = true
                onLongPress()
            }
        }

        target.setOnTouchListener { _, event ->
            val lp = layoutParams ?: return@setOnTouchListener false
            val root = rootContainer ?: return@setOnTouchListener false
            val dm = context.resources.displayMetrics
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    edgeSnapAnimator?.cancel()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startLpX = lp.x
                    startLpY = lp.y
                    dragging = false
                    longPressTriggered = false
                    if (onLongPress != null) {
                        mainHandler.postDelayed(longPressRunnable, 480L)
                    }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                        mainHandler.removeCallbacks(longPressRunnable)
                        if (animatorsEnabled()) {
                            dragScaleTarget.animate().cancel()
                            dragScaleTarget.animate().scaleX(0.96f).scaleY(0.96f).setDuration(110L).start()
                        }
                    }
                    if (dragging) {
                        val maxX = (dm.widthPixels - root.width).coerceAtLeast(0)
                        val maxY = (dm.heightPixels - root.height - dp(24)).coerceAtLeast(dp(24))
                        lp.x = (startLpX + dx).toInt().coerceIn(0, maxX)
                        lp.y = (startLpY + dy).toInt().coerceIn(dp(24), maxY)
                        runCatching { windowManager?.updateViewLayout(root, lp) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (dragging && animatorsEnabled()) {
                        dragScaleTarget.animate().cancel()
                        dragScaleTarget.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(200L)
                            .setInterpolator(OvershootInterpolator(0.75f))
                            .start()
                    }
                    if (!dragging && !longPressTriggered && event.actionMasked == MotionEvent.ACTION_UP) {
                        onTap()
                    } else if (dragging && snapOnRelease) {
                        val targetX = snapOrbToHorizontalEdge(
                            currentX = lp.x.toFloat(),
                            orbWidth = root.width.coerceAtLeast(dp(52)),
                            screenW = dm.widthPixels,
                            edgeMarginPx = dp(8)
                        )
                        val startX = lp.x
                        if (animatorsEnabled() && startX != targetX) {
                            edgeSnapAnimator?.cancel()
                            edgeSnapAnimator = ValueAnimator.ofInt(startX, targetX).apply {
                                duration = 320L
                                interpolator = OvershootInterpolator(0.75f)
                                addUpdateListener { va ->
                                    lp.x = va.animatedValue as Int
                                    runCatching { windowManager?.updateViewLayout(root, lp) }
                                }
                                start()
                            }
                        } else {
                            lp.x = targetX
                            runCatching { windowManager?.updateViewLayout(root, lp) }
                        }
                    }
                    true
                }
                else -> false
            }
        }
    }

    // ---- Push-to-Talk (`SpeechRecognizer`) ----

    private fun toggleVoiceInput() {
        stopSpeaking()
        if (isListening) {
            stopListening()
            OverlayControlBus.updateStep(OverlayHudPhase.IDLE, "Ready", recordHistory = false)
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            OverlayControlBus.updateStep(OverlayHudPhase.ERROR, "Mic permission needed", recordHistory = false)
            OverlayControlBus.emitCommand(OverlayUserCommand.RequestMicPermission)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            OverlayControlBus.updateStep(OverlayHudPhase.ERROR, "No speech recognizer", recordHistory = false)
            return
        }
        startListening()
    }

    private fun startListening() {
        mainHandler.post {
            runCatching {
                speechRecognizer?.destroy()
                val sr = SpeechRecognizer.createSpeechRecognizer(context)
                sr.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        isListening = true
                        OverlayControlBus.updateStep(OverlayHudPhase.LISTENING, "Listening…", recordHistory = false)
                    }

                    override fun onBeginningOfSpeech() {}

                    override fun onRmsChanged(rmsdB: Float) {
                        val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                        OverlayControlBus.setVoiceLevel(normalized)
                    }

                    override fun onBufferReceived(buffer: ByteArray?) {}

                    override fun onEndOfSpeech() {
                        OverlayControlBus.setVoiceLevel(0.1f)
                    }

                    override fun onError(error: Int) {
                        isListening = false
                        OverlayControlBus.setVoiceLevel(0f)
                        val msg = if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                            "Didn't catch that"
                        } else {
                            "Voice error"
                        }
                        OverlayControlBus.updateStep(OverlayHudPhase.IDLE, msg, recordHistory = false)
                    }

                    override fun onResults(results: Bundle?) {
                        isListening = false
                        OverlayControlBus.setVoiceLevel(0f)
                        val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                            .orEmpty()
                        if (spoken.isNotBlank()) {
                            OverlayControlBus.updateStep(OverlayHudPhase.OBSERVING, spoken.take(40), recordHistory = true)
                            OverlayControlBus.emitCommand(OverlayUserCommand.SubmitPrompt(spoken, includeScreenHint = true))
                        } else {
                            OverlayControlBus.updateStep(OverlayHudPhase.IDLE, "Ready", recordHistory = false)
                        }
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                        val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                            .orEmpty()
                        if (partial.isNotBlank()) {
                            OverlayControlBus.updateStep(OverlayHudPhase.LISTENING, partial, recordHistory = false)
                        }
                    }

                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                }
                speechRecognizer = sr
                isListening = true
                OverlayControlBus.updateStep(OverlayHudPhase.LISTENING, "Listening…", recordHistory = false)
                sr.startListening(intent)
            }.onFailure {
                isListening = false
                OverlayControlBus.updateStep(OverlayHudPhase.ERROR, "Mic unavailable", recordHistory = false)
            }
        }
    }

    private fun stopListening() {
        isListening = false
        OverlayControlBus.setVoiceLevel(0f)
        mainHandler.post {
            runCatching { speechRecognizer?.stopListening() }
            runCatching { speechRecognizer?.cancel() }
            runCatching { speechRecognizer?.destroy() }
            speechRecognizer = null
        }
    }

    // ---- Optional Spoken Replies (`TextToSpeech`) ----

    private fun speakText(text: String) {
        if (tts == null) {
            tts = TextToSpeech(context) { status ->
                ttsReady = status == TextToSpeech.SUCCESS
                if (ttsReady) {
                    tts?.language = Locale.getDefault()
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            OverlayControlBus.updateStep(OverlayHudPhase.SPEAKING, "Speaking…", recordHistory = false)
                        }

                        override fun onDone(utteranceId: String?) {
                            OverlayControlBus.setVoiceLevel(0f)
                            if (currentState.phase == OverlayHudPhase.SPEAKING) {
                                OverlayControlBus.updateStep(OverlayHudPhase.IDLE, "Done", recordHistory = false)
                            }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            OverlayControlBus.setVoiceLevel(0f)
                            if (currentState.phase == OverlayHudPhase.SPEAKING) {
                                OverlayControlBus.updateStep(OverlayHudPhase.IDLE, "Ready", recordHistory = false)
                            }
                        }
                    })
                    doSpeak(text)
                }
            }
        } else if (ttsReady) {
            doSpeak(text)
        }
    }

    private fun doSpeak(text: String) {
        mainHandler.post {
            runCatching {
                OverlayControlBus.setVoiceLevel(0.65f)
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "agy_hud_${System.currentTimeMillis()}")
            }
        }
    }

    private fun stopSpeaking() {
        runCatching { tts?.stop() }
        if (currentState.phase == OverlayHudPhase.SPEAKING) {
            OverlayControlBus.setVoiceLevel(0f)
            OverlayControlBus.updateStep(OverlayHudPhase.IDLE, "Ready", recordHistory = false)
        }
    }

    private fun shutdownTts() {
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
        ttsReady = false
    }

    private fun buildLayeredSurfaceDrawable(
        baseColor: Int,
        radius: Float,
        strokeColor: Int,
        strokeW: Float,
        alpha: Int
    ): GradientDrawable {
        val topSheen = blendWithWhite(baseColor, 0.085f)
        val bottomRich = blendWithBlack(baseColor, 0.06f)
        return GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(withAlpha(topSheen, alpha), withAlpha(bottomRich, alpha))
        ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            if (strokeW > 0f && strokeColor != Color.TRANSPARENT) {
                setStroke(strokeW.toInt().coerceAtLeast(1), strokeColor)
            }
        }
    }

    private fun roundedBg(fill: Int, radius: Float, strokeColor: Int, strokeW: Float): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(fill)
            if (strokeW > 0f && strokeColor != Color.TRANSPARENT) {
                setStroke(strokeW.toInt().coerceAtLeast(1), strokeColor)
            }
        }
    }

    private fun blendWithWhite(argb: Int, ratio: Float): Int {
        val r = Color.red(argb)
        val g = Color.green(argb)
        val b = Color.blue(argb)
        val nr = (r + (255 - r) * ratio).toInt().coerceIn(0, 255)
        val ng = (g + (255 - g) * ratio).toInt().coerceIn(0, 255)
        val nb = (b + (255 - b) * ratio).toInt().coerceIn(0, 255)
        return Color.rgb(nr, ng, nb)
    }

    private fun blendWithBlack(argb: Int, ratio: Float): Int {
        val r = (Color.red(argb) * (1f - ratio)).toInt().coerceIn(0, 255)
        val g = (Color.green(argb) * (1f - ratio)).toInt().coerceIn(0, 255)
        val b = (Color.blue(argb) * (1f - ratio)).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }

    private fun withAlpha(argb: Int, alpha: Int): Int {
        return (argb and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
    }

    private fun dp(value: Int): Int = (value * density).toInt()

    // ---- Custom Glass Surfaces & Vector Components ----

    private class GlassOverlayPainter(
        private val host: View,
        private val cornerRadiusPx: Float
    ) {
        private val density = host.resources.displayMetrics.density
        private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1f * density
        }
        private val shimmerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * density
        }
        private val rect = RectF()
        private val matrix = Matrix()
        private var shimmerAnimator: ValueAnimator? = null
        private var shimmerAngle = 0f
        private var shimmerActive = false
        private var lastAccent = 0
        private var lastSheenHeight = -1f

        fun update(accent: Int, active: Boolean, allowAnim: Boolean) {
            val shouldRun = active && allowAnim
            if (lastAccent != accent || shimmerActive != shouldRun) {
                lastAccent = accent
                shimmerActive = shouldRun
                if (shouldRun) {
                    val transparent = accent and 0x00FFFFFF
                    val bright = (0xE6 shl 24) or transparent
                    val soft = (0x55 shl 24) or transparent
                    val shader = SweepGradient(
                        host.width / 2f,
                        host.height / 2f,
                        intArrayOf(transparent, soft, bright, soft, transparent),
                        floatArrayOf(0f, 0.14f, 0.25f, 0.36f, 0.55f)
                    )
                    shimmerPaint.shader = shader
                    if (shimmerAnimator?.isRunning != true) {
                        shimmerAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
                            duration = 2400L
                            repeatCount = ValueAnimator.INFINITE
                            interpolator = LinearInterpolator()
                            addUpdateListener {
                                shimmerAngle = it.animatedValue as Float
                                host.invalidate()
                            }
                            start()
                        }
                    }
                } else {
                    stop()
                }
                host.invalidate()
            }
        }

        fun stop() {
            shimmerActive = false
            shimmerAnimator?.cancel()
            shimmerAnimator = null
            shimmerPaint.shader = null
        }

        fun drawForeground(canvas: Canvas) {
            val w = host.width.toFloat()
            val h = host.height.toFloat()
            if (w <= 0f || h <= 0f) return
            val inset = 1.2f * density
            rect.set(inset, inset, w - inset, h - inset)
            val r = cornerRadiusPx.coerceAtMost(minOf(rect.width(), rect.height()) / 2f)

            // Smooth top-dissolving inner glass highlight (no hard horizontal clip line)
            if (lastSheenHeight != h) {
                lastSheenHeight = h
                sheenPaint.shader = LinearGradient(
                    0f, 0f, 0f, h * 0.45f,
                    intArrayOf(Color.argb(58, 255, 255, 255), Color.argb(0, 255, 255, 255)),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRoundRect(rect, r, r, sheenPaint)

            if (shimmerActive && shimmerPaint.shader != null) {
                val shader = shimmerPaint.shader as? SweepGradient ?: return
                matrix.setRotate(shimmerAngle, w / 2f, h / 2f)
                shader.setLocalMatrix(matrix)
                val borderInset = 0.8f * density
                rect.set(borderInset, borderInset, w - borderInset, h - borderInset)
                val br = cornerRadiusPx.coerceAtMost(minOf(rect.width(), rect.height()) / 2f)
                canvas.drawRoundRect(rect, br, br, shimmerPaint)
            }
        }

        fun onSizeChanged(w: Int, h: Int) {
            if (shimmerActive && w > 0 && h > 0) {
                val transparent = lastAccent and 0x00FFFFFF
                val bright = (0xE6 shl 24) or transparent
                val soft = (0x55 shl 24) or transparent
                shimmerPaint.shader = SweepGradient(
                    w / 2f,
                    h / 2f,
                    intArrayOf(transparent, soft, bright, soft, transparent),
                    floatArrayOf(0f, 0.14f, 0.25f, 0.36f, 0.55f)
                )
            }
        }
    }

    private class HudGlassFrame(context: Context, cornerRadiusPx: Float) : FrameLayout(context) {
        private val painter = GlassOverlayPainter(this, cornerRadiusPx)

        init {
            setWillNotDraw(false)
        }

        fun updateGlassEffect(accent: Int, active: Boolean, allowAnim: Boolean) {
            painter.update(accent, active, allowAnim)
        }

        fun stopShimmer() = painter.stop()

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            painter.onSizeChanged(w, h)
        }

        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            painter.drawForeground(canvas)
        }
    }

    private class HudGlassLinearLayout(context: Context, cornerRadiusPx: Float) : LinearLayout(context) {
        private val painter = GlassOverlayPainter(this, cornerRadiusPx)

        init {
            setWillNotDraw(false)
        }

        fun updateGlassEffect(accent: Int, active: Boolean, allowAnim: Boolean) {
            painter.update(accent, active, allowAnim)
        }

        fun stopShimmer() = painter.stop()

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            painter.onSizeChanged(w, h)
        }

        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            painter.drawForeground(canvas)
        }
    }

    private class HudChevronView(context: Context) : View(context) {
        private val density = context.resources.displayMetrics.density
        private var expanded = false
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val path = Path()

        fun update(expanded: Boolean, color: Int) {
            this.expanded = expanded
            paint.color = color
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val s = minOf(width, height) * 0.28f
            path.reset()
            if (expanded) {
                path.moveTo(cx - s, cy + s * 0.45f)
                path.lineTo(cx, cy - s * 0.55f)
                path.lineTo(cx + s, cy + s * 0.45f)
            } else {
                path.moveTo(cx - s, cy - s * 0.45f)
                path.lineTo(cx, cy + s * 0.55f)
                path.lineTo(cx + s, cy - s * 0.45f)
            }
            canvas.drawPath(path, paint)
        }
    }

    private enum class HudIconType { MIC, PAUSE, PLAY, STOP, CLOSE, SEND }

    private class HudIconButton(context: Context, private var iconType: HudIconType) : View(context) {
        private val density = context.resources.displayMetrics.density
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1f * density
        }
        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.85f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fillIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        fun applyStyle(bgColor: Int, strokeColor: Int, iconColor: Int, iconType: HudIconType) {
            this.iconType = iconType
            bgPaint.color = bgColor
            strokePaint.color = strokeColor
            iconPaint.color = iconColor
            fillIconPaint.color = iconColor
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val r = minOf(cx, cy)
            canvas.drawCircle(cx, cy, r - density * 0.5f, bgPaint)
            if (strokePaint.color != Color.TRANSPARENT) {
                canvas.drawCircle(cx, cy, r - density * 0.5f, strokePaint)
            }

            val s = r * 0.40f
            when (iconType) {
                HudIconType.MIC -> {
                    canvas.drawRoundRect(
                        RectF(cx - s * 0.44f, cy - s, cx + s * 0.44f, cy + s * 0.24f),
                        s * 0.44f,
                        s * 0.44f,
                        iconPaint
                    )
                    canvas.drawArc(
                        RectF(cx - s * 0.78f, cy - s * 0.45f, cx + s * 0.78f, cy + s * 0.62f),
                        0f,
                        180f,
                        false,
                        iconPaint
                    )
                    canvas.drawLine(cx, cy + s * 0.62f, cx, cy + s * 1.02f, iconPaint)
                }
                HudIconType.PAUSE -> {
                    canvas.drawLine(cx - s * 0.42f, cy - s * 0.68f, cx - s * 0.42f, cy + s * 0.68f, iconPaint)
                    canvas.drawLine(cx + s * 0.42f, cy - s * 0.68f, cx + s * 0.42f, cy + s * 0.68f, iconPaint)
                }
                HudIconType.PLAY -> {
                    val p = Path().apply {
                        moveTo(cx - s * 0.42f, cy - s * 0.68f)
                        lineTo(cx + s * 0.68f, cy)
                        lineTo(cx - s * 0.42f, cy + s * 0.68f)
                        close()
                    }
                    canvas.drawPath(p, fillIconPaint)
                }
                HudIconType.STOP -> {
                    canvas.drawRoundRect(
                        RectF(cx - s * 0.54f, cy - s * 0.54f, cx + s * 0.54f, cy + s * 0.54f),
                        s * 0.18f,
                        s * 0.18f,
                        fillIconPaint
                    )
                }
                HudIconType.CLOSE -> {
                    val k = s * 0.60f
                    canvas.drawLine(cx - k, cy - k, cx + k, cy + k, iconPaint)
                    canvas.drawLine(cx + k, cy - k, cx - k, cy + k, iconPaint)
                }
                HudIconType.SEND -> {
                    val p = Path().apply {
                        moveTo(cx - s * 0.62f, cy - s * 0.58f)
                        lineTo(cx + s * 0.78f, cy)
                        lineTo(cx - s * 0.62f, cy + s * 0.58f)
                        lineTo(cx - s * 0.24f, cy)
                        close()
                    }
                    canvas.drawPath(p, fillIconPaint)
                }
            }
        }
    }

    /**
     * Morphs smoothly between a jewel idle sparkle orb, breathing orbital shimmer (observing/acting),
     * damped 5-bar reactive audio equalizer (listening/speaking), amber pause glyph, and coral error glyph.
     */
    private class StatusOrbWaveformView(
        context: Context,
        private val isCompactOrb: Boolean
    ) : View(context) {
        private val density = context.resources.displayMetrics.density
        private var phase: OverlayHudPhase = OverlayHudPhase.IDLE
        private var accentColor: Int = 0xFF9EC0FF.toInt()
        private var voiceLevel: Float = 0f
        private var smoothedVoiceLevel: Float = 0f
        private var animTick: Float = 0f
        private var animator: ValueAnimator? = null

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.8f * density
            strokeCap = Paint.Cap.ROUND
        }
        private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f * density
            strokeCap = Paint.Cap.ROUND
        }
        private val sparklePath = Path()
        private val arcRect = RectF()

        fun update(
            phase: OverlayHudPhase,
            accent: Int,
            voiceLevel: Float,
            previewStatic: Boolean = false
        ) {
            this.phase = phase
            this.accentColor = accent
            this.voiceLevel = voiceLevel
            if (previewStatic) {
                stopAnimation()
                animTick = 0.28f
                smoothedVoiceLevel = voiceLevel
                invalidate()
                return
            }
            val shouldAnimate = phase in setOf(
                OverlayHudPhase.OBSERVING,
                OverlayHudPhase.ACTING,
                OverlayHudPhase.LISTENING,
                OverlayHudPhase.SPEAKING
            )
            if (shouldAnimate) {
                if (animator?.isRunning != true) {
                    animator = ValueAnimator.ofFloat(0f, 1f).apply {
                        duration = 1200L
                        repeatCount = ValueAnimator.INFINITE
                        interpolator = LinearInterpolator()
                        addUpdateListener {
                            animTick = it.animatedValue as Float
                            smoothedVoiceLevel += (this@StatusOrbWaveformView.voiceLevel - smoothedVoiceLevel) * 0.28f
                            invalidate()
                        }
                        start()
                    }
                }
            } else {
                stopAnimation()
                smoothedVoiceLevel = 0f
            }
            invalidate()
        }

        fun stopAnimation() {
            animator?.cancel()
            animator = null
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val cx = w / 2f
            val cy = h / 2f
            val baseR = minOf(cx, cy) * (if (isCompactOrb) 0.72f else 0.76f)
            val rgb = accentColor and 0x00FFFFFF

            when (phase) {
                OverlayHudPhase.LISTENING, OverlayHudPhase.SPEAKING -> {
                    val barCount = 5
                    val barW = w / 9.2f
                    val gap = barW * 0.68f
                    val totalW = barCount * barW + (barCount - 1) * gap
                    val startX = cx - totalW / 2f
                    val maxH = h * 0.76f
                    val level = if (phase == OverlayHudPhase.SPEAKING) 0.58f else (0.18f + smoothedVoiceLevel * 0.82f)
                    paint.color = accentColor
                    for (i in 0 until barCount) {
                        val wave = 0.5f + 0.5f * sin((animTick * Math.PI * 2.0) + i * 0.92).toFloat()
                        val weight = 1f - abs(i - 2) * 0.16f
                        val bh = (maxH * (0.18f + level * wave * weight)).coerceIn(barW, maxH)
                        val left = startX + i * (barW + gap)
                        val top = cy - bh / 2f
                        canvas.drawRoundRect(
                            RectF(left, top, left + barW, top + bh),
                            barW / 2f,
                            barW / 2f,
                            paint
                        )
                    }
                }

                OverlayHudPhase.OBSERVING, OverlayHudPhase.ACTING -> {
                    val pulse = 0.5f + 0.5f * sin(animTick * Math.PI * 2.0).toFloat()
                    haloPaint.shader = RadialGradient(
                        cx, cy, baseR * 1.15f,
                        intArrayOf((0x66 shl 24) or rgb, rgb),
                        floatArrayOf(0.1f, 1f),
                        Shader.TileMode.CLAMP
                    )
                    canvas.drawCircle(cx, cy, baseR * (0.95f + 0.14f * pulse), haloPaint)

                    // Orbiting shimmer arc
                    arcRect.set(cx - baseR * 0.82f, cy - baseR * 0.82f, cx + baseR * 0.82f, cy + baseR * 0.82f)
                    ringPaint.color = (0x3D shl 24) or rgb
                    canvas.drawCircle(cx, cy, baseR * 0.82f, ringPaint)
                    ringPaint.color = accentColor
                    canvas.drawArc(arcRect, animTick * 360f, 120f, false, ringPaint)

                    // Breathing luminous core
                    paint.color = accentColor
                    canvas.drawCircle(cx, cy, baseR * (0.34f + 0.12f * pulse), paint)
                }

                OverlayHudPhase.PAUSED -> {
                    ringPaint.color = (0xCC shl 24) or rgb
                    canvas.drawCircle(cx, cy, baseR * 0.82f, ringPaint)
                    glyphPaint.color = accentColor
                    val barH = baseR * 0.34f
                    val dx = baseR * 0.20f
                    canvas.drawLine(cx - dx, cy - barH, cx - dx, cy + barH, glyphPaint)
                    canvas.drawLine(cx + dx, cy - barH, cx + dx, cy + barH, glyphPaint)
                }

                OverlayHudPhase.ERROR -> {
                    ringPaint.color = (0xDD shl 24) or rgb
                    canvas.drawCircle(cx, cy, baseR * 0.82f, ringPaint)
                    glyphPaint.color = accentColor
                    canvas.drawLine(cx, cy - baseR * 0.38f, cx, cy + baseR * 0.10f, glyphPaint)
                    paint.color = accentColor
                    canvas.drawCircle(cx, cy + baseR * 0.36f, density * 1.3f, paint)
                }

                OverlayHudPhase.IDLE -> {
                    // Soft radial halo + crisp jewel ring + 4-point sparkle core
                    haloPaint.shader = RadialGradient(
                        cx, cy, baseR * 1.05f,
                        intArrayOf((0x44 shl 24) or rgb, rgb),
                        floatArrayOf(0f, 1f),
                        Shader.TileMode.CLAMP
                    )
                    canvas.drawCircle(cx, cy, baseR, haloPaint)

                    ringPaint.color = (0xA8 shl 24) or rgb
                    canvas.drawCircle(cx, cy, baseR * 0.78f, ringPaint)

                    val s = baseR * 0.44f
                    val inner = s * 0.30f
                    sparklePath.reset()
                    for (i in 0 until 8) {
                        val angle = i * (Math.PI / 4.0) - Math.PI / 2.0
                        val rad = if (i % 2 == 0) s else inner
                        val px = cx + (cos(angle) * rad).toFloat()
                        val py = cy + (sin(angle) * rad).toFloat()
                        if (i == 0) sparklePath.moveTo(px, py) else sparklePath.lineTo(px, py)
                    }
                    sparklePath.close()
                    paint.color = (0xEE shl 24) or rgb
                    canvas.drawPath(sparklePath, paint)
                }
            }
        }
    }
}
