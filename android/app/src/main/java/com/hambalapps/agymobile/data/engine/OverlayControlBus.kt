package com.hambalapps.agymobile.data.engine

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

enum class OverlayHudPhase {
    IDLE,
    OBSERVING,
    ACTING,
    LISTENING,
    SPEAKING,
    PAUSED,
    ERROR
}

enum class AnnotationKind {
    BOX,
    ARROW,
    CALLOUT,
    PULSE
}

data class OverlayThemeColors(
    val surfaceArgb: Int = 0xFF1C2029.toInt(),
    val surfaceHighArgb: Int = 0xFF262B35.toInt(),
    val onSurfaceArgb: Int = 0xFFE2E2EA.toInt(),
    val onSurfaceVariantArgb: Int = 0xFFC4C6D0.toInt(),
    val primaryArgb: Int = 0xFF9EC0FF.toInt(),
    val onPrimaryArgb: Int = 0xFF002D70.toInt(),
    val tertiaryArgb: Int = 0xFF7CD6C7.toInt(),
    val outlineVariantArgb: Int = 0xFF44474F.toInt(),
    val amberArgb: Int = 0xFFFFB300.toInt(),
    val errorArgb: Int = 0xFFEF5350.toInt()
)

data class ScreenAnnotation(
    val id: String = UUID.randomUUID().toString(),
    val kind: AnnotationKind,
    val bounds: ArtemisBounds? = null,
    val x: Float? = null,
    val y: Float? = null,
    val fromX: Float? = null,
    val fromY: Float? = null,
    val label: String? = null,
    val colorArgb: Int? = null,
    val durationMs: Long = 6000L,
    val createdAtMs: Long = System.currentTimeMillis()
)

data class OverlayStepEntry(
    val text: String,
    val done: Boolean = true,
    val timestampMs: Long = System.currentTimeMillis()
)

data class OverlayHudState(
    val visible: Boolean = false,
    val docked: Boolean = false,
    val expanded: Boolean = false,
    val phase: OverlayHudPhase = OverlayHudPhase.IDLE,
    val caption: String = "Ready",
    val foregroundApp: String = "",
    val recentSteps: List<OverlayStepEntry> = emptyList(),
    val isPausedByUser: Boolean = false,
    val voiceLevel: Float = 0f,
    val autoShowHud: Boolean = true,
    val edgeAuraEnabled: Boolean = true,
    val tapRippleEnabled: Boolean = true,
    val voiceRepliesEnabled: Boolean = false,
    val voiceName: String = "",
    val voiceSpeechRate: Float = 1.05f,
    val stepLoopEnabled: Boolean = false,
    val annotations: List<ScreenAnnotation> = emptyList(),
    val theme: OverlayThemeColors = OverlayThemeColors()
)

sealed interface OverlayUserCommand {
    data object StopAgent : OverlayUserCommand
    data class SubmitPrompt(val text: String, val includeScreenHint: Boolean = true) : OverlayUserCommand
    data object OpenMainApp : OverlayUserCommand
    data object RequestMicPermission : OverlayUserCommand
    data object ResetHudSession : OverlayUserCommand
    data class ToggleStepLoop(val enabled: Boolean) : OverlayUserCommand
}

/**
 * Shared in-process state and command bus connecting `ArtemisAccessibilityService`,
 * `FloatingHudController`, `ScreenAnnotationOverlay`, `ArtemisBridgeServer`, and Compose UI.
 */
object OverlayControlBus {
    private const val MAX_RECENT_STEPS = 5

    private val _state = MutableStateFlow(OverlayHudState())
    val state: StateFlow<OverlayHudState> = _state.asStateFlow()

    private val _commands = MutableSharedFlow<OverlayUserCommand>(extraBufferCapacity = 32)
    val commands: SharedFlow<OverlayUserCommand> = _commands.asSharedFlow()

    private val _speakEvents = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val speakEvents: SharedFlow<String> = _speakEvents.asSharedFlow()

    fun showHud(caption: String? = null, expanded: Boolean = false) {
        _state.update { current ->
            current.copy(
                visible = true,
                docked = false,
                expanded = expanded,
                caption = caption?.takeIf { it.isNotBlank() } ?: current.caption
            )
        }
    }

    fun hideHud() {
        _state.update { current ->
            current.copy(
                visible = false,
                expanded = false,
                phase = if (current.isPausedByUser) OverlayHudPhase.PAUSED else OverlayHudPhase.IDLE,
                voiceLevel = 0f,
                annotations = emptyList()
            )
        }
    }

    fun setDocked(docked: Boolean) {
        _state.update { it.copy(docked = docked, expanded = if (docked) false else it.expanded) }
    }

    fun setExpanded(expanded: Boolean) {
        _state.update { it.copy(expanded = expanded, docked = if (expanded) false else it.docked) }
    }

    fun setForegroundApp(pkg: String) {
        if (pkg.isBlank()) return
        _state.update { if (it.foregroundApp == pkg) it else it.copy(foregroundApp = pkg) }
    }

    fun togglePause(): Boolean {
        var nowPaused = false
        _state.update { current ->
            nowPaused = !current.isPausedByUser
            val nextPhase = if (nowPaused) OverlayHudPhase.PAUSED else OverlayHudPhase.IDLE
            val nextCaption = if (nowPaused) "You're in control" else "Resumed"
            val updatedSteps = (
                current.recentSteps.map { it.copy(done = true) } +
                    OverlayStepEntry(nextCaption, done = !nowPaused)
                ).takeLast(MAX_RECENT_STEPS)
            current.copy(
                isPausedByUser = nowPaused,
                phase = nextPhase,
                caption = nextCaption,
                recentSteps = updatedSteps,
                voiceLevel = if (nowPaused) 0f else current.voiceLevel
            )
        }
        return nowPaused
    }

    fun setPaused(paused: Boolean) {
        _state.update { current ->
            if (current.isPausedByUser == paused) return@update current
            current.copy(
                isPausedByUser = paused,
                phase = if (paused) OverlayHudPhase.PAUSED else OverlayHudPhase.IDLE,
                caption = if (paused) "You're in control" else "Ready"
            )
        }
    }

    fun updateStep(
        phase: OverlayHudPhase,
        caption: String,
        recordHistory: Boolean = true,
        autoShowIfEnabled: Boolean = false
    ) {
        val clean = caption.trim().ifBlank { return }
        _state.update { current ->
            val nextVisible = current.visible || (autoShowIfEnabled && current.autoShowHud)
            val effectivePhase = if (current.isPausedByUser && phase != OverlayHudPhase.LISTENING && phase != OverlayHudPhase.SPEAKING) {
                OverlayHudPhase.PAUSED
            } else {
                phase
            }
            val nextSteps = if (recordHistory) {
                val marked = current.recentSteps.map { it.copy(done = true) }
                val shouldSkipDup = marked.lastOrNull()?.text == clean
                if (shouldSkipDup) {
                    marked
                } else {
                    (marked + OverlayStepEntry(
                        text = clean,
                        done = effectivePhase == OverlayHudPhase.IDLE || effectivePhase == OverlayHudPhase.ERROR
                    )).takeLast(MAX_RECENT_STEPS)
                }
            } else {
                current.recentSteps
            }
            current.copy(
                visible = nextVisible,
                docked = if (autoShowIfEnabled && current.autoShowHud && !current.visible) false else current.docked,
                phase = effectivePhase,
                caption = clean,
                recentSteps = nextSteps
            )
        }
    }

    fun setVoiceLevel(level: Float) {
        val clamped = level.coerceIn(0f, 1f)
        _state.update { if (it.voiceLevel == clamped) it else it.copy(voiceLevel = clamped) }
    }

    fun setAnnotations(items: List<ScreenAnnotation>, clearPrevious: Boolean = true) {
        _state.update { current ->
            val base = if (clearPrevious) emptyList() else current.annotations
            val merged = (base + items).takeLast(24)
            current.copy(annotations = merged)
        }
    }

    fun clearAnnotations() {
        _state.update { if (it.annotations.isEmpty()) it else it.copy(annotations = emptyList()) }
    }

    fun pruneExpiredAnnotations(nowMs: Long = System.currentTimeMillis()) {
        _state.update { current ->
            if (current.annotations.isEmpty()) return@update current
            val kept = current.annotations.filterNot { isAnnotationExpired(it.createdAtMs, it.durationMs, nowMs) }
            if (kept.size == current.annotations.size) current else current.copy(annotations = kept)
        }
    }

    fun updatePreferences(
        autoShowHud: Boolean,
        edgeAura: Boolean,
        tapRipple: Boolean,
        voiceReplies: Boolean,
        stepLoop: Boolean = _state.value.stepLoopEnabled,
        voiceName: String = _state.value.voiceName,
        voiceSpeechRate: Float = _state.value.voiceSpeechRate
    ) {
        val clampedRate = voiceSpeechRate.coerceIn(0.75f, 1.50f)
        _state.update { current ->
            if (current.autoShowHud == autoShowHud &&
                current.edgeAuraEnabled == edgeAura &&
                current.tapRippleEnabled == tapRipple &&
                current.voiceRepliesEnabled == voiceReplies &&
                current.stepLoopEnabled == stepLoop &&
                current.voiceName == voiceName &&
                current.voiceSpeechRate == clampedRate
            ) {
                current
            } else {
                current.copy(
                    autoShowHud = autoShowHud,
                    edgeAuraEnabled = edgeAura,
                    tapRippleEnabled = tapRipple,
                    voiceRepliesEnabled = voiceReplies,
                    stepLoopEnabled = stepLoop,
                    voiceName = voiceName,
                    voiceSpeechRate = clampedRate
                )
            }
        }
    }

    fun updateTheme(theme: OverlayThemeColors) {
        _state.update { if (it.theme == theme) it else it.copy(theme = theme) }
    }

    fun emitCommand(cmd: OverlayUserCommand) {
        _commands.tryEmit(cmd)
    }

    fun emitSpeak(text: String) {
        val clean = stripMarkdownForSpeech(text)
        if (clean.isNotBlank()) {
            _speakEvents.tryEmit(clean)
        }
    }
}
