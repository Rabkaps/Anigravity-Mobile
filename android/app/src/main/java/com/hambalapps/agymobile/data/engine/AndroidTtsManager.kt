package com.hambalapps.agymobile.data.engine

import android.content.Context
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

data class TtsVoiceCandidate(
    val name: String,
    val localeTag: String,
    val language: String,
    val country: String,
    val quality: Int,
    val isNetworkConnectionRequired: Boolean,
    val notInstalled: Boolean
)

data class OverlayVoiceOption(
    val name: String,
    val label: String,
    val badge: String,
    val localeTag: String,
    val score: Int
)

/**
 * Pure-Kotlin neural voice ranking & selection logic (unit-testable on JVM without Android framework).
 */
object TtsVoiceSelector {
    const val GOOGLE_TTS_PACKAGE = "com.google.android.tts"

    private val NEURAL_HINTS = listOf(
        "wavenet", "neural", "studio", "journey", "chirp", "-x-", "network", "enhanced"
    )
    private val LEGACY_HINTS = listOf(
        "espeak", "pico", "compact", "legacy"
    )

    fun rankVoices(
        candidates: List<TtsVoiceCandidate>,
        preferredLocale: Locale,
        maxResults: Int = 12
    ): List<OverlayVoiceOption> {
        val installed = candidates.filterNot { it.notInstalled }
        if (installed.isEmpty()) return emptyList()

        val prefLang = preferredLocale.language.lowercase(Locale.ROOT)
        val prefCountry = preferredLocale.country.lowercase(Locale.ROOT)

        val sameLang = installed.filter { it.language.equals(prefLang, ignoreCase = true) }
        val pool = when {
            sameLang.isNotEmpty() -> sameLang
            installed.any { it.language.equals("en", ignoreCase = true) } ->
                installed.filter { it.language.equals("en", ignoreCase = true) }
            else -> installed
        }

        return pool.map { c ->
            val lower = c.name.lowercase(Locale.ROOT)
            var score = 0
            if (c.language.equals(prefLang, ignoreCase = true)) score += 100
            if (prefCountry.isNotEmpty() && c.country.equals(prefCountry, ignoreCase = true)) score += 25

            score += when {
                c.quality >= 500 -> 120 // QUALITY_VERY_HIGH
                c.quality >= 400 -> 85  // QUALITY_HIGH
                c.quality >= 300 -> 35  // QUALITY_NORMAL
                else -> -40
            }

            val looksNeural = NEURAL_HINTS.any { lower.contains(it) }
            if (looksNeural) {
                score += 35
                if (c.quality >= 400 && !c.isNetworkConnectionRequired) {
                    score += 10 // prefer crisp local HD neural voices over high-latency online ones
                }
            }
            if (LEGACY_HINTS.any { lower.contains(it) }) {
                score -= 80
            }

            val badge = when {
                looksNeural && c.isNetworkConnectionRequired -> "Online Neural"
                looksNeural || c.quality >= 500 -> "Neural"
                c.quality >= 400 -> "HD"
                c.isNetworkConnectionRequired -> "Online"
                else -> "Local"
            }

            OverlayVoiceOption(
                name = c.name,
                label = formatVoiceLabel(c),
                badge = badge,
                localeTag = c.localeTag,
                score = score
            )
        }
            .sortedWith(compareByDescending<OverlayVoiceOption> { it.score }.thenBy { it.name })
            .take(maxResults.coerceAtLeast(1))
    }

    fun pickBestVoiceName(
        candidates: List<TtsVoiceCandidate>,
        preferredLocale: Locale,
        requestedVoiceName: String
    ): String? {
        val installed = candidates.filterNot { it.notInstalled }
        if (installed.isEmpty()) return null
        val requested = requestedVoiceName.trim()
        if (requested.isNotEmpty() && installed.any { it.name == requested }) {
            return requested
        }
        return rankVoices(installed, preferredLocale, maxResults = 1).firstOrNull()?.name
    }

    private fun formatVoiceLabel(c: TtsVoiceCandidate): String {
        val locale = Locale.forLanguageTag(c.localeTag.ifBlank { "${c.language}-${c.country}".trimEnd('-') })
        val langName = locale.getDisplayLanguage(Locale.ENGLISH).ifBlank { c.language.uppercase(Locale.ROOT) }
        val region = c.country.uppercase(Locale.ROOT)
        val baseLocale = if (region.isNotEmpty()) "$langName ($region)" else langName

        val suffix = c.name
            .substringAfterLast("-x-", missingDelimiterValue = "")
            .substringBefore('-')
            .ifBlank {
                c.name.substringAfterLast('-', missingDelimiterValue = "")
            }
            .take(8)
            .uppercase(Locale.ROOT)

        return if (suffix.isNotEmpty() && suffix != "NETWORK" && suffix != "LOCAL") {
            "$baseLocale · $suffix"
        } else {
            baseLocale
        }
    }
}

/**
 * Shared smart Android TextToSpeech manager:
 * - Prefers Google Speech Services (`com.google.android.tts`) over robotic OEM defaults when installed
 * - Auto-selects the highest-quality neural voice matching the user's locale
 * - Supports user-selected voice override, speech rate, and live "Test Voice"
 */
object AndroidTtsManager {
    private const val DEFAULT_SPEECH_RATE = 1.05f
    private const val MIN_SPEECH_RATE = 0.75f
    private const val MAX_SPEECH_RATE = 1.50f

    private val mainHandler = Handler(Looper.getMainLooper())

    private var tts: TextToSpeech? = null
    private var ttsReady: Boolean = false
    private var initializing: Boolean = false
    private var rawVoices: List<Voice> = emptyList()
    private var cachedCandidates: List<TtsVoiceCandidate> = emptyList()
    private var pendingSpeech: PendingSpeech? = null

    private val _availableVoices = MutableStateFlow<List<OverlayVoiceOption>>(emptyList())
    val availableVoices: StateFlow<List<OverlayVoiceOption>> = _availableVoices.asStateFlow()

    private val _activeEngineLabel = MutableStateFlow("")
    val activeEngineLabel: StateFlow<String> = _activeEngineLabel.asStateFlow()

    private data class PendingSpeech(
        val text: String,
        val preferredVoiceName: String,
        val speechRate: Float,
        val onStart: () -> Unit,
        val onDone: () -> Unit
    )

    fun warmUp(
        context: Context,
        preferredVoiceName: String = "",
        speechRate: Float = DEFAULT_SPEECH_RATE
    ) {
        val appCtx = context.applicationContext
        mainHandler.post {
            if (ttsReady && tts != null) {
                applyVoiceAndRate(preferredVoiceName, speechRate)
                return@post
            }
            if (initializing) return@post
            initEngine(appCtx, preferGoogle = isGoogleTtsInstalled(appCtx), preferredVoiceName, speechRate)
        }
    }

    fun speak(
        context: Context,
        text: String,
        preferredVoiceName: String = "",
        speechRate: Float = DEFAULT_SPEECH_RATE,
        onStart: () -> Unit = {},
        onDone: () -> Unit = {}
    ) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val appCtx = context.applicationContext
        mainHandler.post {
            if (ttsReady && tts != null) {
                doSpeak(clean, preferredVoiceName, speechRate, onStart, onDone)
            } else {
                pendingSpeech = PendingSpeech(clean, preferredVoiceName, speechRate, onStart, onDone)
                if (!initializing) {
                    initEngine(appCtx, preferGoogle = isGoogleTtsInstalled(appCtx), preferredVoiceName, speechRate)
                }
            }
        }
    }

    fun stop() {
        mainHandler.post {
            pendingSpeech = null
            runCatching { tts?.stop() }
        }
    }

    fun shutdown() {
        mainHandler.post {
            pendingSpeech = null
            runCatching { tts?.stop() }
            runCatching { tts?.shutdown() }
            tts = null
            ttsReady = false
            initializing = false
            rawVoices = emptyList()
            cachedCandidates = emptyList()
        }
    }

    private fun initEngine(
        appCtx: Context,
        preferGoogle: Boolean,
        preferredVoiceName: String,
        speechRate: Float
    ) {
        initializing = true
        val listener = TextToSpeech.OnInitListener { status ->
            mainHandler.post {
                if (status != TextToSpeech.SUCCESS) {
                    if (preferGoogle) {
                        runCatching { tts?.shutdown() }
                        tts = null
                        initEngine(appCtx, preferGoogle = false, preferredVoiceName, speechRate)
                        return@post
                    }
                    initializing = false
                    ttsReady = false
                    pendingSpeech?.onDone?.invoke()
                    pendingSpeech = null
                    return@post
                }

                initializing = false
                ttsReady = true
                val engine = tts ?: return@post
                runCatching {
                    engine.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                }
                val enginePkg = runCatching { engine.defaultEngine }.getOrNull().orEmpty()
                _activeEngineLabel.value = when {
                    preferGoogle || enginePkg == TtsVoiceSelector.GOOGLE_TTS_PACKAGE -> "Google Speech Services"
                    enginePkg.contains("samsung", ignoreCase = true) -> "Samsung TTS"
                    enginePkg.isNotBlank() -> enginePkg.substringAfterLast('.')
                    else -> "System TTS"
                }
                runCatching { engine.language = Locale.getDefault() }
                refreshVoicesLocked(engine)
                applyVoiceAndRate(preferredVoiceName, speechRate)

                val queued = pendingSpeech
                pendingSpeech = null
                if (queued != null) {
                    doSpeak(queued.text, queued.preferredVoiceName, queued.speechRate, queued.onStart, queued.onDone)
                }
            }
        }

        runCatching {
            tts = if (preferGoogle) {
                TextToSpeech(appCtx, listener, TtsVoiceSelector.GOOGLE_TTS_PACKAGE)
            } else {
                TextToSpeech(appCtx, listener)
            }
        }.onFailure {
            if (preferGoogle) {
                initEngine(appCtx, preferGoogle = false, preferredVoiceName, speechRate)
            } else {
                initializing = false
                ttsReady = false
                pendingSpeech?.onDone?.invoke()
                pendingSpeech = null
            }
        }
    }

    private fun refreshVoicesLocked(engine: TextToSpeech) {
        val voices = runCatching { engine.voices?.toList().orEmpty() }.getOrDefault(emptyList())
        rawVoices = voices
        val candidates = voices.map { v ->
            val notInstalled = v.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) == true
            TtsVoiceCandidate(
                name = v.name,
                localeTag = v.locale.toLanguageTag(),
                language = v.locale.language,
                country = v.locale.country,
                quality = v.quality,
                isNetworkConnectionRequired = v.isNetworkConnectionRequired,
                notInstalled = notInstalled
            )
        }
        cachedCandidates = candidates
        _availableVoices.value = TtsVoiceSelector.rankVoices(candidates, Locale.getDefault(), maxResults = 12)
    }

    private fun applyVoiceAndRate(preferredVoiceName: String, speechRate: Float) {
        val engine = tts ?: return
        val chosenName = TtsVoiceSelector.pickBestVoiceName(
            candidates = cachedCandidates,
            preferredLocale = Locale.getDefault(),
            requestedVoiceName = preferredVoiceName
        )
        if (chosenName != null) {
            rawVoices.firstOrNull { it.name == chosenName }?.let { v ->
                runCatching { engine.voice = v }
            }
        }
        runCatching { engine.setPitch(1.0f) }
        runCatching { engine.setSpeechRate(speechRate.coerceIn(MIN_SPEECH_RATE, MAX_SPEECH_RATE)) }
    }

    private fun doSpeak(
        text: String,
        preferredVoiceName: String,
        speechRate: Float,
        onStart: () -> Unit,
        onDone: () -> Unit
    ) {
        val engine = tts ?: return
        applyVoiceAndRate(preferredVoiceName, speechRate)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                mainHandler.post { onStart() }
            }

            override fun onDone(utteranceId: String?) {
                mainHandler.post { onDone() }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                mainHandler.post { onDone() }
            }
        })
        runCatching {
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "agy_hud_${System.currentTimeMillis()}")
        }.onFailure {
            onDone()
        }
    }

    private fun isGoogleTtsInstalled(context: Context): Boolean {
        return runCatching {
            context.packageManager.getPackageInfo(TtsVoiceSelector.GOOGLE_TTS_PACKAGE, 0)
            true
        }.getOrDefault(false)
    }
}
