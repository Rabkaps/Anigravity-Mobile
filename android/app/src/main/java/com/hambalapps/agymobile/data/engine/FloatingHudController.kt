package com.hambalapps.agymobile.data.engine

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
import android.view.WindowManager
import android.view.animation.LinearInterpolator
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
import kotlin.math.sin

/**
 * Manages the draggable Material 3 Expressive Floating HUD (`TYPE_ACCESSIBILITY_OVERLAY`)
 * with 3 morphing states (Docked Edge Orb, Compact Floating Pill, Expanded Quick-Drawer),
 * Push-to-Talk voice input (`SpeechRecognizer`), and optional spoken replies (`TextToSpeech`).
 */
class FloatingHudController(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val density = context.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var rootContainer: LinearLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var stateJob: Job? = null
    private var speakJob: Job? = null

    // Views
    private var orbView: FrameLayout? = null
    private var orbGraphic: StatusOrbWaveformView? = null
    private var pillContainer: LinearLayout? = null
    private var pillOrbWaveform: StatusOrbWaveformView? = null
    private var captionView: TextView? = null
    private var micButton: HudIconButton? = null
    private var pauseButton: HudIconButton? = null
    private var stopButton: HudIconButton? = null

    private var drawerCard: LinearLayout? = null
    private var drawerHeaderTitle: TextView? = null
    private var drawerAppLabel: TextView? = null
    private var drawerStepsContainer: LinearLayout? = null
    private var ttsChip: TextView? = null
    private var liveChip: TextView? = null
    private var clearDrawingsChip: TextView? = null
    private var openAppChip: TextView? = null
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

    private fun ensureWindow() {
        if (isWindowAttached && rootContainer != null) return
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
            y = (dm.heightPixels * 0.14f).toInt().coerceAtLeast(dp(56))
        }

        runCatching {
            windowManager.addView(container, lp)
            rootContainer = container
            layoutParams = lp
            isWindowAttached = true
            isFocusableForTyping = false
        }
    }

    private fun removeWindow() {
        if (!isWindowAttached) return
        rootContainer?.let { v ->
            runCatching { windowManager.removeViewImmediate(v) }
        }
        orbGraphic?.stopAnimation()
        pillOrbWaveform?.stopAnimation()
        rootContainer = null
        layoutParams = null
        isWindowAttached = false
        isFocusableForTyping = false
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
        runCatching { windowManager.updateViewLayout(root, lp) }
        if (!enabled) {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(quickInput?.windowToken, 0)
            quickInput?.clearFocus()
        }
    }

    private fun buildOrbView(parent: LinearLayout) {
        val size = dp(48)
        val graphic = StatusOrbWaveformView(context, isCompactOrb = true)
        val frame = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(size, size)
            elevation = dp(8).toFloat()
            addView(graphic, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER))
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
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            elevation = dp(10).toFloat()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val orbWave = StatusOrbWaveformView(context, isCompactOrb = false).apply {
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply {
                marginEnd = dp(8)
            }
        }
        pill.addView(orbWave)

        val caption = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(164)
            minWidth = dp(64)
            text = "Ready"
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(8)
            }
        }
        installDragTouchListener(
            target = caption,
            onTap = {
                caption.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                val nextExpanded = !currentState.expanded
                if (!nextExpanded) setTypingFocus(false)
                OverlayControlBus.setExpanded(nextExpanded)
            },
            onLongPress = {
                caption.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                setTypingFocus(false)
                OverlayControlBus.setDocked(true)
            },
            snapOnRelease = false
        )
        pill.addView(caption)

        val micBtn = HudIconButton(context, HudIconType.MIC).apply {
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(4) }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                toggleVoiceInput()
            }
        }
        pill.addView(micBtn)

        val pauseBtn = HudIconButton(context, HudIconType.PAUSE).apply {
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(4) }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                stopSpeaking()
                OverlayControlBus.togglePause()
            }
        }
        pill.addView(pauseBtn)

        val stopBtn = HudIconButton(context, HudIconType.CLOSE).apply {
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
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
        micButton = micBtn
        pauseButton = pauseBtn
        stopButton = stopBtn
        parent.addView(pill)
    }

    private fun buildDrawerView(parent: LinearLayout) {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            elevation = dp(10).toFloat()
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(dp(304), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        }

        // Header row
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val titleStack = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleTv = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            text = "AGENT CONTROL"
        }
        val appTv = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            text = ""
        }
        titleStack.addView(titleTv)
        titleStack.addView(appTv)
        header.addView(titleStack)

        val dockChip = makeChip("Dock") {
            setTypingFocus(false)
            OverlayControlBus.setDocked(true)
        }
        header.addView(dockChip)
        card.addView(header)

        // Steps mini-feed
        val stepsBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        card.addView(stepsBox)

        // Quick chips row
        val chipsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(8)
            }
        }
        val ttsBtn = makeChip("Voice: Off") {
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
            (layoutParams as LinearLayout.LayoutParams).marginEnd = dp(5)
        }
        val liveBtn = makeChip("Live: Off") {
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
            (layoutParams as LinearLayout.LayoutParams).marginEnd = dp(5)
        }
        val clearBtn = makeChip("Clear") {
            OverlayControlBus.clearAnnotations()
            OverlayControlBus.emitCommand(OverlayUserCommand.ResetHudSession)
        }.apply {
            (layoutParams as LinearLayout.LayoutParams).marginEnd = dp(5)
        }
        val openBtn = makeChip("App") {
            setTypingFocus(false)
            OverlayControlBus.setExpanded(false)
            OverlayControlBus.emitCommand(OverlayUserCommand.OpenMainApp)
        }
        chipsRow.addView(ttsBtn)
        chipsRow.addView(liveBtn)
        chipsRow.addView(clearBtn)
        chipsRow.addView(openBtn)
        card.addView(chipsRow)

        // Quick Type row
        val inputRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val input = EditText(context).apply {
            hint = "Ask about this screen…"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEND
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                marginEnd = dp(6)
            }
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
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                submitQuickInput()
            }
        }
        inputRow.addView(input)
        inputRow.addView(sendBtn)
        card.addView(inputRow)

        drawerCard = card
        drawerHeaderTitle = titleTv
        drawerAppLabel = appTv
        drawerStepsContainer = stepsBox
        ttsChip = ttsBtn
        liveChip = liveBtn
        clearDrawingsChip = clearBtn
        openAppChip = openBtn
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

    private fun makeChip(label: String, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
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

        // Toggle visibility of Orb vs Pill vs Drawer
        orbView?.visibility = if (state.docked) View.VISIBLE else View.GONE
        pillContainer?.visibility = if (state.docked) View.GONE else View.VISIBLE
        drawerCard?.visibility = if (!state.docked && state.expanded) View.VISIBLE else View.GONE

        // Update Orb visuals
        orbView?.background = roundedBg(withAlpha(theme.surfaceHighArgb, 246), dp(24).toFloat(), withAlpha(accent, 210), dp(2).toFloat())
        orbGraphic?.update(state.phase, accent, state.voiceLevel)

        // Update Pill visuals
        pillContainer?.background = roundedBg(withAlpha(theme.surfaceHighArgb, 245), dp(999).toFloat(), withAlpha(accent, 195), (1.3f * density))
        pillOrbWaveform?.update(state.phase, accent, state.voiceLevel)

        captionView?.setTextColor(theme.onSurfaceArgb)
        if (captionView?.text?.toString() != state.caption) {
            captionView?.text = state.caption
        }

        // Buttons
        val btnBg = withAlpha(theme.surfaceArgb, 200)
        micButton?.applyStyle(
            bgColor = if (isListening || state.phase == OverlayHudPhase.LISTENING) withAlpha(theme.tertiaryArgb, 225) else btnBg,
            iconColor = if (isListening || state.phase == OverlayHudPhase.LISTENING) 0xFF071916.toInt() else theme.onSurfaceArgb,
            iconType = HudIconType.MIC
        )
        pauseButton?.applyStyle(
            bgColor = if (state.isPausedByUser) withAlpha(theme.amberArgb, 230) else btnBg,
            iconColor = if (state.isPausedByUser) 0xFF231700.toInt() else theme.onSurfaceArgb,
            iconType = if (state.isPausedByUser) HudIconType.PLAY else HudIconType.PAUSE
        )
        val isActive = isListening || state.phase in setOf(
            OverlayHudPhase.OBSERVING,
            OverlayHudPhase.ACTING,
            OverlayHudPhase.LISTENING,
            OverlayHudPhase.SPEAKING
        )
        stopButton?.applyStyle(
            bgColor = if (isActive) withAlpha(theme.errorArgb, 210) else btnBg,
            iconColor = if (isActive) Color.WHITE else theme.onSurfaceVariantArgb,
            iconType = if (isActive) HudIconType.STOP else HudIconType.CLOSE
        )

        // Expanded Drawer
        if (!state.docked && state.expanded) {
            drawerCard?.background = roundedBg(withAlpha(theme.surfaceHighArgb, 248), dp(22).toFloat(), withAlpha(theme.outlineVariantArgb, 175), density)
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
            drawerAppLabel?.setTextColor(theme.onSurfaceVariantArgb)

            val chipBg = withAlpha(theme.surfaceArgb, 230)
            ttsChip?.text = if (state.voiceRepliesEnabled) "Voice: On" else "Voice: Off"
            ttsChip?.setTextColor(if (state.voiceRepliesEnabled) theme.onPrimaryArgb else theme.onSurfaceArgb)
            ttsChip?.background = roundedBg(
                if (state.voiceRepliesEnabled) theme.primaryArgb else chipBg,
                dp(999).toFloat(),
                withAlpha(theme.outlineVariantArgb, 120),
                density
            )
            liveChip?.text = if (state.stepLoopEnabled) "Live: On" else "Live: Off"
            liveChip?.setTextColor(if (state.stepLoopEnabled) theme.onPrimaryArgb else theme.onSurfaceArgb)
            liveChip?.background = roundedBg(
                if (state.stepLoopEnabled) theme.primaryArgb else chipBg,
                dp(999).toFloat(),
                withAlpha(theme.outlineVariantArgb, 120),
                density
            )
            clearDrawingsChip?.setTextColor(theme.onSurfaceArgb)
            clearDrawingsChip?.background = roundedBg(chipBg, dp(999).toFloat(), withAlpha(theme.outlineVariantArgb, 120), density)
            openAppChip?.setTextColor(theme.onSurfaceArgb)
            openAppChip?.background = roundedBg(chipBg, dp(999).toFloat(), withAlpha(theme.outlineVariantArgb, 120), density)

            quickInput?.setTextColor(theme.onSurfaceArgb)
            quickInput?.setHintTextColor(theme.onSurfaceVariantArgb)
            quickInput?.background = roundedBg(chipBg, dp(999).toFloat(), withAlpha(theme.outlineVariantArgb, 140), density)
            quickSendButton?.applyStyle(theme.primaryArgb, theme.onPrimaryArgb, HudIconType.SEND)

            drawerStepsContainer?.let { box ->
                box.removeAllViews()
                val shown = state.recentSteps.takeLast(3)
                if (shown.isEmpty()) {
                    val empty = TextView(context).apply {
                        text = "No recent steps yet."
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        setTextColor(theme.onSurfaceVariantArgb)
                    }
                    box.addView(empty)
                } else {
                    for (entry in shown) {
                        val row = TextView(context).apply {
                            val marker = if (entry.done) "✓ " else "● "
                            text = marker + entry.text
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            setTextColor(if (entry.done) theme.onSurfaceVariantArgb else theme.onSurfaceArgb)
                            setPadding(0, dp(2), 0, dp(2))
                        }
                        box.addView(row)
                    }
                }
            }
        }

        lastRenderedTheme = theme
    }

    private fun accentForPhase(phase: OverlayHudPhase, theme: OverlayThemeColors): Int = when (phase) {
        OverlayHudPhase.PAUSED -> theme.amberArgb
        OverlayHudPhase.LISTENING, OverlayHudPhase.SPEAKING -> theme.tertiaryArgb
        OverlayHudPhase.ERROR -> theme.errorArgb
        OverlayHudPhase.OBSERVING, OverlayHudPhase.ACTING -> theme.primaryArgb
        OverlayHudPhase.IDLE -> theme.outlineVariantArgb
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun installDragTouchListener(
        target: View,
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
                    }
                    if (dragging) {
                        val maxX = (dm.widthPixels - root.width).coerceAtLeast(0)
                        val maxY = (dm.heightPixels - root.height - dp(24)).coerceAtLeast(dp(24))
                        lp.x = (startLpX + dx).toInt().coerceIn(0, maxX)
                        lp.y = (startLpY + dy).toInt().coerceIn(dp(24), maxY)
                        runCatching { windowManager.updateViewLayout(root, lp) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    if (!dragging && !longPressTriggered && event.actionMasked == MotionEvent.ACTION_UP) {
                        onTap()
                    } else if (dragging && snapOnRelease) {
                        val targetX = snapOrbToHorizontalEdge(
                            currentX = lp.x.toFloat(),
                            orbWidth = root.width.coerceAtLeast(dp(48)),
                            screenW = dm.widthPixels,
                            edgeMarginPx = dp(8)
                        )
                        lp.x = targetX
                        runCatching { windowManager.updateViewLayout(root, lp) }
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

    private fun roundedBg(fill: Int, radius: Float, strokeColor: Int, strokeW: Float): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(fill)
            setStroke(strokeW.toInt().coerceAtLeast(1), strokeColor)
        }
    }

    private fun withAlpha(argb: Int, alpha: Int): Int {
        return (argb and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
    }

    private fun dp(value: Int): Int = (value * density).toInt()

    // ---- Custom Vector / Canvas Components ----

    private enum class HudIconType { MIC, PAUSE, PLAY, STOP, CLOSE, SEND }

    private class HudIconButton(context: Context, private var iconType: HudIconType) : View(context) {
        private val density = context.resources.displayMetrics.density
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.9f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fillIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        fun applyStyle(bgColor: Int, iconColor: Int, iconType: HudIconType) {
            this.iconType = iconType
            bgPaint.color = bgColor
            iconPaint.color = iconColor
            fillIconPaint.color = iconColor
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val r = minOf(cx, cy)
            canvas.drawCircle(cx, cy, r, bgPaint)

            val s = r * 0.42f
            when (iconType) {
                HudIconType.MIC -> {
                    canvas.drawRoundRect(RectF(cx - s * 0.45f, cy - s, cx + s * 0.45f, cy + s * 0.25f), s * 0.45f, s * 0.45f, iconPaint)
                    canvas.drawArc(RectF(cx - s * 0.8f, cy - s * 0.45f, cx + s * 0.8f, cy + s * 0.65f), 0f, 180f, false, iconPaint)
                    canvas.drawLine(cx, cy + s * 0.65f, cx, cy + s * 1.05f, iconPaint)
                }
                HudIconType.PAUSE -> {
                    canvas.drawLine(cx - s * 0.42f, cy - s * 0.7f, cx - s * 0.42f, cy + s * 0.7f, iconPaint)
                    canvas.drawLine(cx + s * 0.42f, cy - s * 0.7f, cx + s * 0.42f, cy + s * 0.7f, iconPaint)
                }
                HudIconType.PLAY -> {
                    val p = Path().apply {
                        moveTo(cx - s * 0.45f, cy - s * 0.7f)
                        lineTo(cx + s * 0.7f, cy)
                        lineTo(cx - s * 0.45f, cy + s * 0.7f)
                        close()
                    }
                    canvas.drawPath(p, fillIconPaint)
                }
                HudIconType.STOP -> {
                    canvas.drawRoundRect(RectF(cx - s * 0.55f, cy - s * 0.55f, cx + s * 0.55f, cy + s * 0.55f), s * 0.18f, s * 0.18f, fillIconPaint)
                }
                HudIconType.CLOSE -> {
                    val k = s * 0.62f
                    canvas.drawLine(cx - k, cy - k, cx + k, cy + k, iconPaint)
                    canvas.drawLine(cx + k, cy - k, cx - k, cy + k, iconPaint)
                }
                HudIconType.SEND -> {
                    val p = Path().apply {
                        moveTo(cx - s * 0.65f, cy - s * 0.6f)
                        lineTo(cx + s * 0.78f, cy)
                        lineTo(cx - s * 0.65f, cy + s * 0.6f)
                        lineTo(cx - s * 0.25f, cy)
                        close()
                    }
                    canvas.drawPath(p, fillIconPaint)
                }
            }
        }
    }

    /**
     * Morphs smoothly between a breathing status orb (idle/observing/acting), an amber pause glyph,
     * and a live 5-bar reactive audio equalizer (listening/speaking).
     */
    private class StatusOrbWaveformView(
        context: Context,
        private val isCompactOrb: Boolean
    ) : View(context) {
        private var phase: OverlayHudPhase = OverlayHudPhase.IDLE
        private var accentColor: Int = 0xFF9EC0FF.toInt()
        private var voiceLevel: Float = 0f
        private var animTick: Float = 0f
        private var animator: ValueAnimator? = null

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f * context.resources.displayMetrics.density
        }

        fun update(phase: OverlayHudPhase, accent: Int, voiceLevel: Float) {
            this.phase = phase
            this.accentColor = accent
            this.voiceLevel = voiceLevel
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
                            invalidate()
                        }
                        start()
                    }
                }
            } else {
                stopAnimation()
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
            val cx = w / 2f
            val cy = h / 2f

            if (phase == OverlayHudPhase.LISTENING || phase == OverlayHudPhase.SPEAKING) {
                val barCount = 5
                val barW = w / 9f
                val gap = barW * 0.72f
                val totalW = barCount * barW + (barCount - 1) * gap
                val startX = cx - totalW / 2f
                val maxH = h * 0.78f
                val base = if (phase == OverlayHudPhase.SPEAKING) 0.55f else (0.18f + voiceLevel * 0.82f)
                paint.color = accentColor
                for (i in 0 until barCount) {
                    val wave = 0.5f + 0.5f * sin((animTick * Math.PI * 2.0) + i * 0.9).toFloat()
                    val shapeWeight = 1f - abs(i - 2) * 0.16f
                    val bh = (maxH * (0.2f + base * wave * shapeWeight)).coerceIn(barW, maxH)
                    val left = startX + i * (barW + gap)
                    val top = cy - bh / 2f
                    canvas.drawRoundRect(RectF(left, top, left + barW, top + bh), barW / 2f, barW / 2f, paint)
                }
                return
            }

            val pulse = if (phase == OverlayHudPhase.OBSERVING || phase == OverlayHudPhase.ACTING) {
                0.5f + 0.5f * sin(animTick * Math.PI * 2.0).toFloat()
            } else 0.3f

            val baseR = minOf(cx, cy) * (if (isCompactOrb) 0.62f else 0.68f)
            ringPaint.color = (accentColor and 0x00FFFFFF) or (((70 + 130 * pulse).toInt()) shl 24)
            canvas.drawCircle(cx, cy, baseR * (0.85f + 0.2f * pulse), ringPaint)

            paint.color = accentColor
            canvas.drawCircle(cx, cy, baseR * (0.48f + 0.12f * pulse), paint)
        }
    }
}
