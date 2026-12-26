package com.hambalapps.agymobile.ui.chat

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hambalapps.agymobile.data.acp.AcpAuthMethod
import com.hambalapps.agymobile.data.acp.AcpClientEvent
import com.hambalapps.agymobile.data.acp.AcpConfigOption
import com.hambalapps.agymobile.data.acp.AcpElicitationRequest
import com.hambalapps.agymobile.data.acp.AcpParser
import com.hambalapps.agymobile.data.acp.AcpPermissionRequest
import com.hambalapps.agymobile.data.acp.AcpRpcException
import com.hambalapps.agymobile.data.acp.AcpSessionEvent
import com.hambalapps.agymobile.data.acp.AcpSubagentInfo
import com.hambalapps.agymobile.data.acp.AcpWebSocketClient
import com.hambalapps.agymobile.data.acp.BridgeApiClient
import com.hambalapps.agymobile.data.acp.HealthResponse
import com.hambalapps.agymobile.data.acp.PtyWebSocketClient
import com.hambalapps.agymobile.data.engine.AgentForegroundService
import com.hambalapps.agymobile.data.engine.AgentPrompts
import com.hambalapps.agymobile.data.engine.AndroidTtsManager
import com.hambalapps.agymobile.data.engine.ArtemisAccessibilityService
import com.hambalapps.agymobile.data.engine.ArtemisMcpHandler
import com.hambalapps.agymobile.data.engine.FastOverlayCommand
import com.hambalapps.agymobile.data.engine.HudMemoryStore
import com.hambalapps.agymobile.data.engine.LocalAcpClient
import com.hambalapps.agymobile.data.engine.OverlayControlBus
import com.hambalapps.agymobile.data.engine.OverlayHudPhase
import com.hambalapps.agymobile.data.engine.OverlayUserCommand
import com.hambalapps.agymobile.data.engine.PluginHooksReviewRequiredException
import com.hambalapps.agymobile.data.engine.PluginMarketplaceManager
import com.hambalapps.agymobile.data.engine.computeFrameFingerprint
import com.hambalapps.agymobile.data.engine.computeUiTreeSignature
import com.hambalapps.agymobile.data.engine.formatCompactUiTreeForPrompt
import com.hambalapps.agymobile.data.engine.matchFastOverlayCommand
import com.hambalapps.agymobile.data.engine.parseLiveStepDirective
import com.hambalapps.agymobile.data.engine.pickFastestModelChoice
import com.hambalapps.agymobile.data.engine.pickLowestEffortChoice
import com.hambalapps.agymobile.data.engine.QuotaClient
import com.hambalapps.agymobile.data.engine.ShizukuBridge
import com.hambalapps.agymobile.data.engine.StandaloneEngineManager
import com.hambalapps.agymobile.data.engine.StandaloneLoginRunner
import com.hambalapps.agymobile.data.local.ConnectionProfile
import com.hambalapps.agymobile.data.local.LocalProject
import com.hambalapps.agymobile.data.local.SettingsRepository
import com.hambalapps.agymobile.ui.components.BridgeConnectionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap

class ChatViewModel(application: Application) : AndroidViewModel(application) {

    private val settingsRepo = SettingsRepository(application)
    private val acpClient = AcpWebSocketClient()
    val engineManager = StandaloneEngineManager(application)
    private val localAcpClient = LocalAcpClient(engineManager)
    private val loginRunner = StandaloneLoginRunner(engineManager)
    private val pluginManager = PluginMarketplaceManager(engineManager)
    private val quotaClient = QuotaClient()
    private val bridgeApi = BridgeApiClient()
    val ptyClient = PtyWebSocketClient()

    sealed interface UiEffect {
        data object LaunchVoiceInput : UiEffect
        data object RequestMicPermission : UiEffect
        data object OpenSessionsDrawer : UiEffect
        data class OpenRightDrawer(val tab: RightDrawerTab) : UiEffect
    }

    private enum class AgentStreamPhase { IDLE, THINKING, TOOL, RESPONDING }

    private data class LiveChatSession(
        val sessionId: String,
        val title: String,
        val workspaceCwd: String,
        val messages: List<ChatMessageUi> = emptyList(),
        val queuedMessages: List<QueuedMessageUi> = emptyList(),
        val activeSubagents: List<AcpSubagentInfo> = emptyList(),
        val configOptions: List<AcpConfigOption> = emptyList(),
        val isStreaming: Boolean = false,
        val usedTokens: Int = 0,
        val maxTokens: Int = 1_000_000,
        val activeAgentMessageId: String? = null,
        val activeUserMessageId: String? = null,
        val acceptingStreamUpdates: Boolean = false,
        val turnGeneration: Long = 0L,
        val promptJob: Job? = null,
        val hasUnreadUpdate: Boolean = false,
        val updatedAtMs: Long = System.currentTimeMillis(),
        val streamPhase: AgentStreamPhase = AgentStreamPhase.IDLE
    )

    private val _uiState = MutableStateFlow(
        ChatUiState(
            standaloneInstalled = engineManager.isAgyInstalled(),
            standaloneToolchainInstalled = engineManager.isToolchainInstalled(),
            standaloneAndroidSdkInstalled = engineManager.isAndroidSdkInstalled(),
            standaloneSignedIn = engineManager.isSignedIn(),
            standaloneAgyVersion = engineManager.installedAgyVersion(),
            detectedAbi = engineManager.detectArch().abi
        )
    )
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private val _uiEffects = MutableSharedFlow<UiEffect>(extraBufferCapacity = 16)
    val uiEffects: SharedFlow<UiEffect> = _uiEffects.asSharedFlow()

    private var lastConnectedProfileKey: String? = null
    private var activeAgentMessageId: String? = null
    private var activeUserMessageId: String? = null
    private var activePromptJob: Job? = null
    private var sessionLoadJob: Job? = null
    private var sessionCreateJob: Job? = null
    private var btwJob: Job? = null
    private var turnGeneration: Long = 0L
    @Volatile
    private var currentStreamPhase: AgentStreamPhase = AgentStreamPhase.IDLE
    @Volatile
    private var isAppInForeground: Boolean = true
    @Volatile
    private var acceptingStreamUpdates: Boolean = false
    @Volatile
    private var loadingSessionId: String? = null
    @Volatile
    private var btwSessionId: String? = null
    @Volatile
    private var activeBtwAgentMessageId: String? = null
    @Volatile
    private var hudSessionId: String? = null
    private var hudJob: Job? = null
    private var hudTurnCount: Int = 0
    private var hudLastUsedMs: Long = 0L
    private val hudResponseBuffer = StringBuilder()
    private val liveSessions = ConcurrentHashMap<String, LiveChatSession>()

    private val terminalTaskStatuses = setOf("completed", "failed", "error", "cancelled", "done")

    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        if (grantResult == PackageManager.PERMISSION_GRANTED) {
            viewModelScope.launch {
                ShizukuBridge.warmUp(getApplication())
                val priv = engineManager.detectPrivilegeLevel()
                withContext(Dispatchers.IO) { engineManager.ensureMobileEnvRules(priv) }
                if (hudJob?.isActive != true) {
                    hudSessionId = null
                }
                _uiState.update { state ->
                    state.copy(health = state.health?.copy(privilegeLevel = priv))
                }
            }
        }
    }

    private val shizukuBinderListener = Shizuku.OnBinderReceivedListener {
        ShizukuBridge.requestPermissionIfNeeded()
    }

    init {
        runCatching {
            Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
            Shizuku.addBinderReceivedListenerSticky(shizukuBinderListener)
        }
        ShizukuBridge.requestPermissionIfNeeded()
        HudMemoryStore.init(getApplication())
        refreshStandaloneStatus()
        observePreferences()
        observeConnectionState()
        observeAcpEvents()
        viewModelScope.launch {
            HudMemoryStore.state.collect { mem ->
                _uiState.update {
                    it.copy(
                        overlaySessionNoteCount = mem.sessionNoteCount,
                        overlaySavedAppMemory = mem.appNotes
                    )
                }
            }
        }
        viewModelScope.launch {
            AndroidTtsManager.availableVoices.collect { voices ->
                _uiState.update { it.copy(overlayAvailableVoices = voices) }
            }
        }
        viewModelScope.launch {
            AndroidTtsManager.activeEngineLabel.collect { label ->
                _uiState.update { it.copy(overlayTtsEngineLabel = label) }
            }
        }
        viewModelScope.launch {
            loginRunner.state.collect { loginState ->
                _uiState.update { it.copy(googleLoginState = loginState) }
            }
        }
        viewModelScope.launch {
            var wasEnabled = ArtemisAccessibilityService.isConnected.value
            ArtemisAccessibilityService.isConnected.collect { enabled ->
                _uiState.update { it.copy(artemisAccessibilityEnabled = enabled) }
                if (enabled != wasEnabled) {
                    withContext(Dispatchers.IO) {
                        engineManager.ensureMobileEnvRules(engineManager.currentPrivilegeLevel())
                    }
                    if (hudJob?.isActive != true) {
                        hudSessionId = null
                    }
                }
                if (enabled && !wasEnabled &&
                    isStandaloneActive() &&
                    _uiState.value.connectionState == BridgeConnectionState.CONNECTED &&
                    !_uiState.value.isStreaming &&
                    _uiState.value.messages.isEmpty()
                ) {
                    runCatching { createNewSession() }
                }
                wasEnabled = enabled
            }
        }
        viewModelScope.launch {
            ArtemisMcpHandler.telemetry.collect { tel ->
                _uiState.update {
                    it.copy(
                        artemisMcpConnected = tel.connected,
                        artemisMcpToolCalls = tel.toolCallCount,
                        artemisMcpLastTool = tel.lastToolName
                    )
                }
            }
        }
        viewModelScope.launch {
            OverlayControlBus.state.collect { hud ->
                _uiState.update {
                    it.copy(
                        overlayHudVisible = hud.visible,
                        overlayPausedByUser = hud.isPausedByUser,
                        overlayHudCaption = hud.caption,
                        overlayAnnotationCount = hud.annotations.size
                    )
                }
            }
        }
        viewModelScope.launch {
            OverlayControlBus.commands.collect { cmd ->
                when (cmd) {
                    OverlayUserCommand.StopAgent -> {
                        cancelHudJob()
                        cancelTurn()
                        OverlayControlBus.clearAnnotations()
                        OverlayControlBus.updateStep(OverlayHudPhase.IDLE, "Stopped", recordHistory = true)
                    }
                    is OverlayUserCommand.SubmitPrompt -> {
                        val fastCmd = matchFastOverlayCommand(cmd.text)
                        val svc = ArtemisAccessibilityService.instance
                        if (fastCmd != null && svc != null) {
                            viewModelScope.launch(Dispatchers.IO) {
                                when (fastCmd) {
                                    is FastOverlayCommand.GlobalAction -> {
                                        val res = svc.globalAction(fastCmd.name, waitSettleMs = 250L)
                                        OverlayControlBus.updateStep(
                                            phase = if (res.ok) OverlayHudPhase.IDLE else OverlayHudPhase.ERROR,
                                            caption = if (res.ok) fastCmd.label else res.message.take(36),
                                            recordHistory = true
                                        )
                                    }
                                    is FastOverlayCommand.Scroll -> {
                                        val res = svc.scroll(fastCmd.direction, waitSettleMs = 300L)
                                        OverlayControlBus.updateStep(
                                            phase = if (res.ok) OverlayHudPhase.IDLE else OverlayHudPhase.ERROR,
                                            caption = if (res.ok) fastCmd.label else res.message.take(36),
                                            recordHistory = true
                                        )
                                    }
                                    FastOverlayCommand.ClearAnnotations -> {
                                        OverlayControlBus.clearAnnotations()
                                        OverlayControlBus.updateStep(OverlayHudPhase.IDLE, "Cleared drawings", recordHistory = true)
                                    }
                                    FastOverlayCommand.Pause -> OverlayControlBus.setPaused(true)
                                    FastOverlayCommand.Resume -> OverlayControlBus.setPaused(false)
                                }
                            }
                            return@collect
                        }
                        val useFastHudSession = _uiState.value.preferences?.overlayFastSession != false &&
                            isStandaloneActive() &&
                            _uiState.value.connectionState == BridgeConnectionState.CONNECTED
                        if (useFastHudSession) {
                            sendFastHudPrompt(cmd.text)
                        } else {
                            val screenCtx = withContext(Dispatchers.IO) {
                                ArtemisAccessibilityService.instance?.captureUiTree()?.let { snap ->
                                    formatCompactUiTreeForPrompt(snap.foregroundPackage, snap.nodes, maxNodes = 60)
                                }
                            }
                            val prompt = if (!screenCtx.isNullOrBlank() && cmd.includeScreenHint && !isAppInForeground) {
                                val fallbackPrefix = AgentPrompts.buildHudFallbackPrefix(
                                    privilegeLevel = engineManager.currentPrivilegeLevel(),
                                    artemisReady = ArtemisAccessibilityService.isConnected.value
                                )
                                "$screenCtx\n\n$fallbackPrefix\n${cmd.text}"
                            } else {
                                cmd.text
                            }
                            sendPrompt(overridePrompt = prompt)
                        }
                    }
                    OverlayUserCommand.OpenMainApp -> {
                        runCatching {
                            val app = getApplication<Application>()
                            val intent = Intent(app, com.hambalapps.agymobile.MainActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                            }
                            app.startActivity(intent)
                        }
                    }
                    OverlayUserCommand.RequestMicPermission -> {
                        _uiEffects.tryEmit(UiEffect.RequestMicPermission)
                        runCatching {
                            val app = getApplication<Application>()
                            val intent = Intent(app, com.hambalapps.agymobile.MainActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            }
                            app.startActivity(intent)
                        }
                    }
                    OverlayUserCommand.ResetHudSession -> {
                        resetHudSession()
                    }
                    is OverlayUserCommand.ToggleStepLoop -> {
                        setOverlayStepLoop(cmd.enabled)
                    }
                }
            }
        }
        viewModelScope.launch {
            engineManager.lastBrowserUrl.collect { url ->
                if (!url.isNullOrBlank()) {
                    _uiState.update { it.copy(pendingBrowserUrl = url) }
                }
            }
        }
        viewModelScope.launch {
            AgentForegroundService.actions.collect { action ->
                when (action) {
                    AgentForegroundService.NotificationAction.CancelActiveTurn -> cancelTurn()
                    is AgentForegroundService.NotificationAction.RespondPermission -> {
                        val perm = _uiState.value.currentPermission ?: return@collect
                        val optionId = if (action.allow) {
                            perm.options.firstOrNull {
                                it.kind == "allow_once" || it.kind == "allow_always" || !it.kind.startsWith("reject")
                            }?.optionId
                        } else {
                            perm.options.firstOrNull { it.kind.startsWith("reject") }?.optionId
                        }
                        respondPermission(perm, optionId)
                    }
                }
            }
        }
    }

    val engineHomePath: String
        get() = engineManager.homeDir.absolutePath

    private fun isStandaloneActive(): Boolean = _uiState.value.activeProfile?.isStandalone == true

    private suspend fun acpRequest(
        method: String,
        params: JsonObject,
        timeoutMs: Long = 120_000L,
        skipAndroidMcp: Boolean = false,
        skipDevicePrompt: Boolean = skipAndroidMcp
    ): JsonElement = if (isStandaloneActive()) {
        localAcpClient.sendRequest(method, params, timeoutMs, skipAndroidMcp, skipDevicePrompt)
    } else {
        acpClient.sendRequest(method, params, timeoutMs)
    }

    private fun acpNotify(method: String, params: JsonObject) {
        if (isStandaloneActive()) localAcpClient.sendNotification(method, params)
        else acpClient.sendNotification(method, params)
    }

    private fun acpPermissionReply(rpcId: JsonElement, optionId: String?) {
        if (isStandaloneActive()) localAcpClient.sendPermissionReply(rpcId, optionId)
        else acpClient.sendPermissionReply(rpcId, optionId)
    }

    private fun acpElicitationReply(rpcId: JsonElement, action: String, content: Map<String, String>) {
        if (isStandaloneActive()) localAcpClient.sendElicitationReply(rpcId, action, content)
        else acpClient.sendElicitationReply(rpcId, action, content)
    }

    private fun refreshStandaloneStatus() {
        _uiState.update {
            it.copy(
                standaloneInstalled = engineManager.isAgyInstalled(),
                standaloneToolchainInstalled = engineManager.isToolchainInstalled(),
                standaloneSignedIn = engineManager.isSignedIn(),
                standaloneAgyVersion = engineManager.installedAgyVersion(),
                detectedAbi = engineManager.detectArch().abi
            )
        }
    }

    private fun observePreferences() {
        viewModelScope.launch {
            settingsRepo.preferencesFlow.collect { prefs ->
                val profile = prefs.activeProfile
                if (prefs.geminiApiKey.isNotBlank()) {
                    localAcpClient.setEnvOverrides(mapOf("GEMINI_API_KEY" to prefs.geminiApiKey))
                }
                OverlayControlBus.updatePreferences(
                    autoShowHud = prefs.overlayAutoShowHud,
                    edgeAura = prefs.overlayEdgeAura,
                    tapRipple = prefs.overlayTapRipple,
                    voiceReplies = prefs.overlayVoiceReplies,
                    stepLoop = prefs.overlayStepLoop,
                    voiceName = prefs.overlayVoiceName,
                    voiceSpeechRate = prefs.overlayVoiceRate
                )
                HudMemoryStore.setAppMemoryEnabled(prefs.overlayAppMemory)
                _uiState.update { state ->
                    state.copy(
                        preferences = prefs,
                        workspaceCwd = if (state.workspaceCwd.isBlank() || state.workspaceCwd.startsWith("/data/data/com.termux")) {
                            profile.defaultCwd.ifBlank { engineManager.homeDir.absolutePath }
                        } else {
                            state.workspaceCwd
                        }
                    )
                }

                val key = "${profile.id}:${profile.isStandalone}:${profile.host}:${profile.port}:${profile.token}:${profile.useTls}"
                if (key != lastConnectedProfileKey) {
                    lastConnectedProfileKey = key
                    connectToProfile(profile)
                }
            }
        }
    }

    private fun observeConnectionState() {
        viewModelScope.launch {
            acpClient.connectionState.collect { connState ->
                if (!isStandaloneActive()) {
                    _uiState.update { it.copy(connectionState = connState) }
                    when (connState) {
                        BridgeConnectionState.CONNECTED -> initializeAcpSession()
                        BridgeConnectionState.DISCONNECTED, BridgeConnectionState.ERROR -> settleIfTurnActive()
                        BridgeConnectionState.CONNECTING -> Unit
                    }
                }
            }
        }
        viewModelScope.launch {
            localAcpClient.connectionState.collect { connState ->
                if (isStandaloneActive()) {
                    _uiState.update { it.copy(connectionState = connState) }
                    when (connState) {
                        BridgeConnectionState.CONNECTED -> initializeAcpSession()
                        BridgeConnectionState.DISCONNECTED, BridgeConnectionState.ERROR -> settleIfTurnActive()
                        BridgeConnectionState.CONNECTING -> Unit
                    }
                }
            }
        }
    }

    fun setAppInForeground(inForeground: Boolean) {
        isAppInForeground = inForeground
        if (inForeground) {
            AgentForegroundService.clearDone(getApplication())
        }
    }

    fun handleNotificationTap(sessionId: String?) {
        AgentForegroundService.clearDone(getApplication())
        if (!sessionId.isNullOrBlank() && liveSessions.containsKey(sessionId) && sessionId != _uiState.value.sessionId) {
            switchToLiveSession(sessionId)
        }
    }

    private fun settleIfTurnActive() {
        if (_uiState.value.isStreaming || _uiState.value.runningTasks.isNotEmpty() || activePromptJob?.isActive == true) {
            acceptingStreamUpdates = false
            currentStreamPhase = AgentStreamPhase.IDLE
            turnGeneration++
            activePromptJob?.cancel()
            activePromptJob = null
            settleTurnState(finalTaskStatus = "failed")
            if (_uiState.value.permissionQueue.isEmpty() && _uiState.value.elicitationQueue.isEmpty()) {
                AgentForegroundService.clearAttention(getApplication())
            }
            syncLiveNotification(force = true)
        }
    }

    private fun observeAcpEvents() {
        viewModelScope.launch {
            acpClient.events.collect { event ->
                if (!isStandaloneActive()) dispatchAcpEvent(event)
            }
        }
        viewModelScope.launch {
            localAcpClient.events.collect { event ->
                if (isStandaloneActive()) dispatchAcpEvent(event)
            }
        }
    }

    private fun dispatchAcpEvent(event: AcpClientEvent) {
        when (event) {
            is AcpClientEvent.SessionUpdate -> handleSessionUpdate(event.event)
            is AcpClientEvent.PermissionRequested -> {
                val reqSid = event.request.sessionId
                if (btwSessionId != null && reqSid == btwSessionId) {
                    val rejectId = event.request.options.firstOrNull {
                        it.kind.startsWith("reject")
                    }?.optionId
                    acpPermissionReply(event.request.rpcId, rejectId)
                    return
                }
                if (hudSessionId != null && reqSid == hudSessionId) {
                    val allowId = event.request.options.firstOrNull { it.kind == "allow_once" }?.optionId
                        ?: event.request.options.firstOrNull { !it.kind.startsWith("reject") }?.optionId
                    acpPermissionReply(event.request.rpcId, allowId)
                    return
                }
                val curSid = _uiState.value.sessionId
                if (reqSid.isNotEmpty() && curSid != null && reqSid != curSid && !liveSessions.containsKey(reqSid)) return
                val policy = _uiState.value.preferences?.permissionPolicy ?: "request_review"
                val kindLower = event.request.kind.lowercase()
                val autoOptionId = event.request.options.firstOrNull { it.kind == "allow_once" }?.optionId
                    ?: event.request.options.firstOrNull { !it.kind.startsWith("reject") }?.optionId
                val shouldAutoApprove = when (policy) {
                    "turbo" -> autoOptionId != null
                    "auto" -> autoOptionId != null && kindLower in setOf("read", "search", "list", "view", "fetch")
                    else -> false
                }
                if (shouldAutoApprove) {
                    acpPermissionReply(event.request.rpcId, autoOptionId)
                } else {
                    _uiState.update {
                        it.copy(permissionQueue = it.permissionQueue + event.request)
                    }
                    val detail = formatToolTitleForDisplay(
                        event.request.title,
                        _uiState.value.workspaceCwd,
                        engineHomePath
                    ).ifBlank { event.request.title }
                    if (shouldNotifyAttention()) {
                        AgentForegroundService.notifyAttention(
                            context = getApplication(),
                            title = "Permission required",
                            detail = detail,
                            sessionId = event.request.sessionId.ifBlank { _uiState.value.sessionId },
                            silent = isAppInForeground,
                            isPermission = true
                        )
                    }
                    syncLiveNotification(force = true)
                }
            }
            is AcpClientEvent.ElicitationRequested -> {
                val reqSid = event.request.sessionId
                if (btwSessionId != null && reqSid == btwSessionId) {
                    acpElicitationReply(event.request.rpcId, "decline", emptyMap())
                    return
                }
                if (hudSessionId != null && reqSid == hudSessionId) {
                    acpElicitationReply(event.request.rpcId, "decline", emptyMap())
                    return
                }
                val curSid = _uiState.value.sessionId
                if (reqSid.isNotEmpty() && curSid != null && reqSid != curSid && !liveSessions.containsKey(reqSid)) return
                _uiState.update {
                    it.copy(elicitationQueue = it.elicitationQueue + event.request)
                }
                if (shouldNotifyAttention()) {
                    AgentForegroundService.notifyAttention(
                        context = getApplication(),
                        title = "Input required",
                        detail = event.request.message.take(180),
                        sessionId = event.request.sessionId.ifBlank { _uiState.value.sessionId },
                        silent = isAppInForeground,
                        isPermission = false
                    )
                }
                syncLiveNotification(force = true)
            }
            is AcpClientEvent.BridgeNotice -> {
                _uiState.update { it.copy(statusBanner = event.message) }
            }
        }
    }

    fun reconnect() {
        val profile = _uiState.value.activeProfile ?: return
        connectToProfile(profile)
    }

    private fun connectToProfile(profile: ConnectionProfile) {
        btwJob?.cancel()
        btwJob = null
        btwSessionId = null
        activeBtwAgentMessageId = null
        cancelHudJob()
        hudSessionId = null
        hudTurnCount = 0
        clearAllLiveSessions(sendCancel = false)
        _uiState.update { it.copy(statusBanner = null, btwIsStreaming = false, workspaceCwd = profile.defaultCwd.ifBlank { engineManager.homeDir.absolutePath }) }
        if (profile.isStandalone) {
            acpClient.disconnect()
            refreshStandaloneStatus()
            viewModelScope.launch {
                val activeProj = _uiState.value.preferences?.activeProject
                val resolvedCwd = activeProj?.rootDir?.takeIf { it.isNotBlank() }
                    ?: profile.defaultCwd.ifBlank { engineManager.homeDir.absolutePath }
                val projExtras = activeProj?.extraDirs.orEmpty()
                if (engineManager.isAgyInstalled()) {
                    val priv = engineManager.detectPrivilegeLevel()
                    val arch = engineManager.detectArch()
                    _uiState.update {
                        it.copy(
                            health = HealthResponse(
                                ok = true,
                                bridgeVersion = "standalone",
                                agyVersion = engineManager.installedAgyVersion(),
                                platform = "android",
                                arch = arch.abi,
                                isTermux = false,
                                privilegeLevel = priv,
                                defaultWorkspace = engineManager.homeDir.absolutePath
                            ),
                            workspaceCwd = resolvedCwd,
                            extraDirs = projExtras
                        )
                    }
                    localAcpClient.start(resolvedCwd, projExtras)
                } else {
                    localAcpClient.disconnect()
                    _uiState.update {
                        it.copy(
                            connectionState = BridgeConnectionState.DISCONNECTED,
                            health = null
                        )
                    }
                }
            }
            return
        }

        localAcpClient.disconnect()
        viewModelScope.launch {
            bridgeApi.getHealth(profile)
                .onSuccess { health ->
                    _uiState.update {
                        it.copy(
                            health = health,
                            workspaceCwd = health.defaultWorkspace.ifBlank { profile.defaultCwd }
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            health = null,
                            statusBanner = "Bridge unreachable (${err.message}). Start agy-bridge or switch to Standalone Engine."
                        )
                    }
                }
        }
        acpClient.connect(profile)
    }

    private fun initializeAcpSession() {
        viewModelScope.launch {
            runCatching {
                val initRaw = acpRequest(
                    method = "initialize",
                    params = buildJsonObject {
                        put("protocolVersion", 1)
                        put("clientCapabilities", buildJsonObject {
                            put("auth", buildJsonObject {
                                put("terminal", true)
                            })
                            put("elicitation", buildJsonObject {
                                put("form", buildJsonObject { })
                                put("url", buildJsonObject { })
                            })
                            put("fs", buildJsonObject {
                                put("readTextFile", true)
                                put("writeTextFile", true)
                            })
                        })
                        put("clientInfo", buildJsonObject {
                            put("name", "Android Studio")
                            put("title", "Agy Mobile (Android Studio ACP)")
                            put("version", "1.3.0")
                        })
                    }
                )
                val initResult = AcpParser.parseInitializeResult(initRaw)
                _uiState.update { it.copy(initializeResult = initResult) }
                val prefs = settingsRepo.preferencesFlow.first()
                val lastSid = prefs.lastSessionId
                if (initResult.supportsLoadSession && lastSid.isNotBlank() && lastSid !in prefs.hiddenSessionIds) {
                    loadSavedSession(lastSid, fallbackToNewOnFailure = true)
                } else {
                    createNewSession()
                }
            }.onFailure { err ->
                val isAuthErr = (err is AcpRpcException && err.code == -32000) ||
                    (err.message?.contains("auth", ignoreCase = true) == true) ||
                    (err.message?.contains("login", ignoreCase = true) == true)
                if (isAuthErr) {
                    _uiState.update {
                        it.copy(
                            authRequired = true,
                            authError = null,
                            activeSheet = ActiveSheet.AUTH
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(statusBanner = "ACP handshake failed: ${err.message}")
                    }
                }
            }
        }
    }

    private suspend fun createNewSession(
        cwdOverride: String? = null,
        priorContext: String? = null
    ) {
        val cwd = cwdOverride ?: _uiState.value.workspaceCwd
        val params = buildJsonObject {
            put("cwd", cwd)
            put("mcpServers", JsonArray(emptyList()))
            if (!priorContext.isNullOrBlank()) {
                put("_meta", buildJsonObject {
                    put("antigravity", buildJsonObject {
                        put("systemPrompt", buildJsonObject {
                            put(
                                "append",
                                "The user rewound the conversation to this point. Prior conversation context:\n$priorContext"
                            )
                        })
                    })
                })
            }
        }
        val result = acpRequest(
            method = "session/new",
            params = params
        )
        val parsed = AcpParser.parseSessionSetupResult(result)
        if (parsed.sessionId.isNotBlank()) {
            activeUserMessageId = null
            _uiState.update {
                it.copy(
                    sessionId = parsed.sessionId,
                    configOptions = parsed.configOptions,
                    availableModelIds = parsed.availableModelIds.ifEmpty { it.availableModelIds },
                    activeSubagents = emptyList(),
                    authRequired = false,
                    authInProgress = false,
                    authError = null,
                    statusBanner = null
                )
            }
            refreshOrchestratorConfig()
            val savedModel = settingsRepo.preferencesFlow.first().selectedModel
            if (savedModel.isNotBlank() && savedModel != "default") {
                val modelOpt = parsed.configOptions.firstOrNull {
                    it.isLegacyModel || it.category == "model" || it.id == "model"
                }
                if (modelOpt != null &&
                    modelOpt.currentValue != savedModel &&
                    modelOpt.options.any { it.value == savedModel }
                ) {
                    setConfigOption(modelOpt.id, savedModel)
                }
            }
            refreshQuota()
            refreshSessions()
        }
    }

    fun authenticateWithMethod(method: AcpAuthMethod) {
        viewModelScope.launch {
            _uiState.update { it.copy(authInProgress = true, authError = null) }
            runCatching {
                acpRequest(
                    method = "authenticate",
                    params = buildJsonObject {
                        put("methodId", method.id)
                    },
                    timeoutMs = 180_000L
                )
                createNewSession()
                _uiState.update {
                    it.copy(
                        authRequired = false,
                        authInProgress = false,
                        authError = null,
                        activeSheet = ActiveSheet.NONE
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        authInProgress = false,
                        authError = err.message ?: "Authentication failed"
                    )
                }
            }
        }
    }

    fun submitGeminiApiKey(apiKey: String) {
        val profile = _uiState.value.activeProfile ?: return
        val cleanKey = apiKey.trim()
        viewModelScope.launch {
            _uiState.update { it.copy(authInProgress = true, authError = null) }
            if (profile.isStandalone) {
                settingsRepo.setGeminiApiKey(cleanKey)
                engineManager.setModelProviderGemini(true)
                localAcpClient.setEnvOverrides(mapOf("GEMINI_API_KEY" to cleanKey))
                refreshStandaloneStatus()
                _uiState.update {
                    it.copy(
                        authInProgress = false,
                        authRequired = false,
                        activeSheet = ActiveSheet.NONE
                    )
                }
                localAcpClient.start(_uiState.value.workspaceCwd)
                return@launch
            }
            bridgeApi.setEnvAndRestart(profile, buildJsonObject { put("GEMINI_API_KEY", cleanKey) })
                .onSuccess {
                    delay(800)
                    _uiState.update {
                        it.copy(
                            authInProgress = false,
                            authRequired = false,
                            activeSheet = ActiveSheet.NONE
                        )
                    }
                    acpClient.connect(profile)
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(authInProgress = false, authError = "Failed to set key: ${err.message}")
                    }
                }
        }
    }

    fun startGuidedGoogleLogin() {
        val profile = _uiState.value.activeProfile
        if (profile != null && !profile.isStandalone) {
            openTerminalForAuth("SSH_CONNECTION='127.0.0.1 22 127.0.0.1 22' agy acp --login")
            return
        }
        viewModelScope.launch {
            if (!engineManager.isAgyInstalled()) {
                _uiState.update {
                    it.copy(
                        isBootstrapping = true,
                        standaloneProgress = 0.05f,
                        standaloneStatus = "Installing agy CLI before Google sign-in…"
                    )
                }
                val res = engineManager.installOrUpdateAgy { msg, frac ->
                    _uiState.update {
                        it.copy(standaloneProgress = frac, standaloneStatus = msg)
                    }
                }
                refreshStandaloneStatus()
                _uiState.update { it.copy(isBootstrapping = false, standaloneProgress = null) }
                if (res.isFailure) {
                    _uiState.update {
                        it.copy(authError = "Could not install agy: ${res.exceptionOrNull()?.message}")
                    }
                    return@launch
                }
            }
            _uiState.update { it.copy(authError = null) }
            loginRunner.startLogin { onGuidedLoginCompleted() }
        }
    }

    fun submitGoogleAuthCode(code: String) {
        loginRunner.submitCode(code) { onGuidedLoginCompleted() }
    }

    fun cancelGuidedGoogleLogin() {
        loginRunner.cancel()
    }

    private fun onGuidedLoginCompleted() {
        viewModelScope.launch {
            settingsRepo.setGeminiApiKey("")
            settingsRepo.setLastSessionId("")
            localAcpClient.setEnvOverrides(mapOf("GEMINI_API_KEY" to ""))
            engineManager.setModelProviderGemini(false)
            refreshStandaloneStatus()
            _uiState.update {
                it.copy(
                    authRequired = false,
                    authInProgress = false,
                    authError = null,
                    statusBanner = null,
                    activeSheet = ActiveSheet.NONE
                )
            }
            if (isStandaloneActive()) {
                localAcpClient.start(_uiState.value.workspaceCwd)
            }
        }
    }

    fun openTerminalForAuth(command: String) {
        val profile = _uiState.value.activeProfile
        if (profile != null) {
            if (profile.isStandalone) ptyClient.connectLocal(engineManager, _uiState.value.workspaceCwd)
            else ptyClient.connect(profile)
        }
        _uiState.update {
            it.copy(
                terminalPendingCommand = command,
                openedTerminalForAuth = true,
                activeSheet = ActiveSheet.TERMINAL
            )
        }
    }

    fun finishTerminalAuthAndReconnect() {
        ptyClient.disconnect()
        _uiState.update {
            it.copy(
                terminalPendingCommand = null,
                openedTerminalForAuth = false,
                activeSheet = ActiveSheet.NONE
            )
        }
        val profile = _uiState.value.activeProfile ?: return
        viewModelScope.launch {
            if (profile.isStandalone) {
                localAcpClient.start(_uiState.value.workspaceCwd)
            } else {
                bridgeApi.restartAgy(profile)
                delay(600)
                acpClient.connect(profile)
            }
        }
    }

    fun clearTerminalPendingCommand() {
        _uiState.update { it.copy(terminalPendingCommand = null) }
    }

    fun openUrlInBrowser(url: String, force: Boolean = false) {
        engineManager.openUrlInBrowser(url, force)
    }

    fun dismissPendingBrowserUrl() {
        _uiState.update { it.copy(pendingBrowserUrl = null) }
    }

    fun retryAcpHandshake() {
        _uiState.update { it.copy(authError = null) }
        initializeAcpSession()
    }

    fun respondElicitation(request: AcpElicitationRequest, action: String, content: Map<String, String>) {
        acpElicitationReply(request.rpcId, action, content)
        _uiState.update { state ->
            state.copy(elicitationQueue = state.elicitationQueue.filterNot { it.rpcId == request.rpcId })
        }
        syncAttentionNotificationAfterResolve()
        syncLiveNotification(force = true)
    }

    fun updateComposerText(text: String) {
        _uiState.update { it.copy(composerText = text) }
    }

    fun appendVoiceResult(spoken: String) {
        val current = _uiState.value.composerText
        val joined = if (current.isBlank()) spoken else "$current $spoken"
        _uiState.update { it.copy(composerText = joined, voiceListening = false) }
    }

    fun setVoiceListening(listening: Boolean) {
        _uiState.update { it.copy(voiceListening = listening) }
    }

    fun onSlashCommandPicked(spec: SlashCommandSpec) {
        if (spec.command.equals("/btw", ignoreCase = true)) {
            openRightDrawer(RightDrawerTab.BTW)
            return
        }
        when (spec.target) {
            SlashCommandTarget.LOCAL_SHEET -> {
                _uiState.update { it.copy(composerText = "") }
                spec.sheetTrigger?.let { openSheetForTrigger(it) }
            }
            SlashCommandTarget.LOCAL_ACTION -> {
                if (spec.argHint != null) {
                    _uiState.update { it.copy(composerText = "${spec.command} ") }
                } else {
                    _uiState.update { it.copy(composerText = "") }
                    executeLocalAction(spec.command)
                }
            }
            SlashCommandTarget.AGENT_PROMPT -> {
                val suffix = if (spec.argHint != null) " " else ""
                _uiState.update { it.copy(composerText = "${spec.command}$suffix") }
            }
        }
    }

    private fun openSheetForTrigger(trigger: LocalSheetTrigger) {
        when (trigger) {
            LocalSheetTrigger.MODE_MODEL -> openSheet(ActiveSheet.MODE_MODEL)
            LocalSheetTrigger.DIFF -> openSheet(ActiveSheet.DIFF)
            LocalSheetTrigger.ARTIFACT -> openSheet(ActiveSheet.ARTIFACT)
            LocalSheetTrigger.AGENTS_MCP -> openSheet(ActiveSheet.AGENTS_MCP)
            LocalSheetTrigger.SESSIONS -> {
                refreshSessions()
                _uiEffects.tryEmit(UiEffect.OpenSessionsDrawer)
            }
            LocalSheetTrigger.TERMINAL -> openTerminalSheet()
            LocalSheetTrigger.SETTINGS -> openSheet(ActiveSheet.SETTINGS)
            LocalSheetTrigger.OVERLAY_HUD -> openSheet(ActiveSheet.OVERLAY_HUD)
            LocalSheetTrigger.ABOUT -> openSheet(ActiveSheet.ABOUT)
        }
    }

    private fun executeLocalAction(rawCommand: String) {
        val cmd = rawCommand.trim().substringBefore(' ').lowercase()
        when (cmd) {
            "/clear", "/new" -> startFreshChat()
            "/fork", "/branch" -> forkConversation()
            "/voice" -> _uiEffects.tryEmit(UiEffect.LaunchVoiceInput)
            "/logout" -> logoutFromAgent()
            "/add-dir" -> {
                val arg = rawCommand.trim().substringAfter(' ', "").trim()
                if (arg.isNotEmpty()) {
                    addWorkspaceDir(arg)
                }
            }
            "/btw" -> {
                val arg = rawCommand.trim().substringAfter(' ', "").trim()
                if (arg.isNotEmpty()) {
                    sendBtwMessage(arg)
                } else {
                    openRightDrawer(RightDrawerTab.BTW)
                }
            }
        }
    }

    fun selectRightDrawerTab(tab: RightDrawerTab) {
        _uiState.update { it.copy(rightDrawerTab = tab) }
    }

    fun updateBtwInputText(text: String) {
        _uiState.update { it.copy(btwInputText = text) }
    }

    fun openRightDrawer(tab: RightDrawerTab) {
        _uiState.update { it.copy(rightDrawerTab = tab) }
        _uiEffects.tryEmit(UiEffect.OpenRightDrawer(tab))
    }

    fun stopBtwTurn() {
        btwJob?.cancel()
        btwJob = null
        val sid = btwSessionId
        if (sid != null) {
            acpNotify(
                method = "session/cancel",
                params = buildJsonObject { put("sessionId", sid) }
            )
        }
        activeBtwAgentMessageId = null
        _uiState.update { state ->
            state.copy(
                btwIsStreaming = false,
                btwMessages = state.btwMessages.map { msg ->
                    if (msg.isStreaming) msg.copy(isStreaming = false) else msg
                }
            )
        }
    }

    fun clearBtwChat() {
        btwJob?.cancel()
        btwJob = null
        val sid = btwSessionId
        btwSessionId = null
        activeBtwAgentMessageId = null
        if (sid != null) {
            acpNotify(
                method = "session/cancel",
                params = buildJsonObject { put("sessionId", sid) }
            )
        }
        _uiState.update {
            it.copy(
                btwMessages = emptyList(),
                btwIsStreaming = false
            )
        }
    }

    private fun buildLiveMainAgentContextSnapshot(): String {
        val state = _uiState.value
        val runningTools = state.runningTasks
        val allTools = state.allToolCalls
        val completedTools = allTools.filter { it.status.lowercase() in terminalTaskStatuses }
        val activeSubagents = state.activeSubagents.filter { it.status.lowercase() !in terminalTaskStatuses }
        val planSteps = state.latestPlanSteps.take(12)
        val thinking = state.activeThinkingText.trim()

        return buildString {
            appendLine("[Live Main Agent Snapshot]")
            appendLine("Workspace: ${state.workspaceCwd.ifBlank { engineHomePath }}")
            appendLine("Model: ${state.activeModelLabel} | Mode: ${state.activeModeLabel}")
            appendLine(
                "Main agent state: ${if (state.isStreaming) "STREAMING" else "IDLE"} | " +
                    "Running tools: ${runningTools.size} | Active subagents: ${activeSubagents.size} | " +
                    "Completed tools: ${completedTools.size}"
            )

            if (runningTools.isNotEmpty()) {
                appendLine()
                appendLine("Currently running tool calls:")
                runningTools.forEach { tool ->
                    val diffPart = tool.diffPath?.takeIf { it.isNotBlank() }?.let { " (file: $it)" }.orEmpty()
                    appendLine("- [${tool.status}] (${tool.kind}) ${tool.title}$diffPart")
                    val outTail = tool.textOutput.trim().takeLast(400)
                    if (outTail.isNotBlank()) {
                        appendLine("  output tail: ${outTail.replace("\n", "\n  ")}")
                    }
                }
            }

            if (activeSubagents.isNotEmpty()) {
                appendLine()
                appendLine("Active subagents:")
                activeSubagents.forEach { sub ->
                    val rolePart = sub.role.takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty()
                    appendLine("- [${sub.status}] ${sub.name}$rolePart")
                }
            }

            if (planSteps.isNotEmpty()) {
                appendLine()
                appendLine("Current plan steps:")
                planSteps.forEachIndexed { idx, step ->
                    appendLine("${idx + 1}. $step")
                }
            }

            if (thinking.isNotBlank()) {
                appendLine()
                appendLine("Latest reasoning / thinking (tail):")
                appendLine(thinking.takeLast(1200))
            }

            if (completedTools.isNotEmpty()) {
                appendLine()
                appendLine("Recent completed tool calls:")
                completedTools.takeLast(6).forEach { tool ->
                    val diffPart = tool.diffPath?.takeIf { it.isNotBlank() }?.let { " (file: $it)" }.orEmpty()
                    appendLine("- [${tool.status}] (${tool.kind}) ${tool.title}$diffPart")
                    val outTail = tool.textOutput.trim().takeLast(250)
                    if (outTail.isNotBlank()) {
                        appendLine("  output tail: ${outTail.replace("\n", "\n  ")}")
                    }
                }
            }

            if (state.queuedMessages.isNotEmpty()) {
                appendLine()
                appendLine("Queued user messages:")
                state.queuedMessages.forEach { q ->
                    appendLine("- ${q.text.take(200)}")
                }
            }

            if (state.diffFiles.isNotEmpty()) {
                appendLine()
                appendLine("Modified files / diffs:")
                state.diffFiles.take(15).forEach { d ->
                    appendLine("- [${d.status}] ${d.path}")
                }
            }

            val recentMsgs = state.messages.takeLast(6)
            if (recentMsgs.isNotEmpty()) {
                appendLine()
                appendLine("Recent main conversation messages:")
                recentMsgs.forEach { m ->
                    val role = when (m.role) {
                        MessageRole.USER -> "User"
                        MessageRole.AGENT -> "Assistant"
                        MessageRole.SYSTEM -> "System"
                    }
                    val snippet = if (m.isStreaming && m.text.length > 600) {
                        "...${m.text.takeLast(600)}"
                    } else {
                        m.text.take(600)
                    }
                    val toolsSummary = if (m.toolCalls.isNotEmpty()) {
                        val list = m.toolCalls.takeLast(5).joinToString(", ") { "${it.title} [${it.status}]" }
                        " (tools: $list)"
                    } else {
                        ""
                    }
                    appendLine("$role${if (m.isStreaming) " [streaming]" else ""}$toolsSummary: $snippet")
                }
            }
        }.trimEnd()
    }

    fun sendBtwMessage(overrideQuestion: String? = null) {
        val question = (overrideQuestion ?: _uiState.value.btwInputText).trim()
        if (question.isEmpty()) return

        val wasStreaming = btwJob?.isActive == true
        if (wasStreaming) {
            btwJob?.cancel()
            btwJob = null
            val activeSid = btwSessionId
            if (activeSid != null) {
                acpNotify(
                    method = "session/cancel",
                    params = buildJsonObject { put("sessionId", activeSid) }
                )
            }
        }

        val userMsg = BtwMessageUi(role = MessageRole.USER, text = question)
        val agentMsg = BtwMessageUi(role = MessageRole.AGENT, text = "", isStreaming = true)
        activeBtwAgentMessageId = agentMsg.id

        _uiState.update { state ->
            val settledPrev = state.btwMessages.map { msg ->
                if (msg.isStreaming) msg.copy(isStreaming = false) else msg
            }
            state.copy(
                btwInputText = if (overrideQuestion == null) "" else state.btwInputText,
                btwMessages = settledPrev + userMsg + agentMsg,
                btwIsStreaming = true,
                rightDrawerTab = RightDrawerTab.BTW
            )
        }
        _uiEffects.tryEmit(UiEffect.OpenRightDrawer(RightDrawerTab.BTW))

        if (_uiState.value.connectionState != BridgeConnectionState.CONNECTED) {
            activeBtwAgentMessageId = null
            _uiState.update { state ->
                state.copy(
                    btwIsStreaming = false,
                    btwMessages = state.btwMessages.map { msg ->
                        if (msg.id == agentMsg.id) {
                            msg.copy(
                                isStreaming = false,
                                error = "Connect to the engine first to use /btw."
                            )
                        } else {
                            msg
                        }
                    }
                )
            }
            return
        }

        val cwd = _uiState.value.workspaceCwd.ifBlank { engineHomePath }
        val liveSnapshot = buildLiveMainAgentContextSnapshot()
        val fullPrompt = buildString {
            appendLine(liveSnapshot)
            appendLine()
            appendLine("[User /btw message]")
            append(question)
        }

        btwJob = viewModelScope.launch {
            val targetMsgId = agentMsg.id
            var reusedExistingSession = false
            var sessionIdForTurn: String? = btwSessionId
            try {
                if (sessionIdForTurn.isNullOrBlank()) {
                    val res = acpRequest(
                        method = "session/new",
                        params = buildJsonObject {
                            put("cwd", cwd)
                            put("mcpServers", JsonArray(emptyList()))
                            put("_meta", buildJsonObject {
                                put("antigravity", buildJsonObject {
                                    put("systemPrompt", buildJsonObject {
                                        put("append", AgentPrompts.buildBtwSideChatSystemPrompt())
                                    })
                                })
                            })
                        },
                        skipAndroidMcp = true
                    )
                    val setup = AcpParser.parseSessionSetupResult(res)
                    val createdId = setup.sessionId.takeIf { it.isNotBlank() }
                        ?: error("Could not start side-chat session.")
                    sessionIdForTurn = createdId
                    btwSessionId = createdId
                    viewModelScope.launch {
                        settingsRepo.addHiddenSessionId(createdId)
                    }

                    val activeModel = _uiState.value.modelOption?.currentValue.orEmpty()
                    if (activeModel.isNotBlank()) {
                        val btwModelOpt = setup.configOptions.firstOrNull {
                            it.isLegacyModel || it.category == "model" || it.id == "model"
                        }
                        if (btwModelOpt != null &&
                            btwModelOpt.currentValue != activeModel &&
                            btwModelOpt.options.any { it.value == activeModel }
                        ) {
                            runCatching {
                                if (btwModelOpt.isLegacyModel) {
                                    acpRequest(
                                        method = "session/set_model",
                                        params = buildJsonObject {
                                            put("sessionId", createdId)
                                            put("modelId", activeModel)
                                        }
                                    )
                                } else {
                                    acpRequest(
                                        method = "session/set_config_option",
                                        params = buildJsonObject {
                                            put("sessionId", createdId)
                                            put("configId", btwModelOpt.id)
                                            put("value", activeModel)
                                        }
                                    )
                                }
                            }
                        }
                    }
                } else {
                    reusedExistingSession = true
                }

                acpRequest(
                    method = "session/prompt",
                    params = buildJsonObject {
                        put("sessionId", sessionIdForTurn)
                        put(
                            "prompt",
                            buildJsonArray {
                                add(buildJsonObject {
                                    put("type", "text")
                                    put("text", fullPrompt)
                                })
                            }
                        )
                    },
                    timeoutMs = 120_000L
                )
                delay(150L)
                if (activeBtwAgentMessageId == targetMsgId) {
                    activeBtwAgentMessageId = null
                    _uiState.update { state ->
                        state.copy(
                            btwIsStreaming = false,
                            btwMessages = state.btwMessages.map { msg ->
                                if (msg.id == targetMsgId) {
                                    val emptyErr = if (msg.text.isBlank() && msg.error.isNullOrBlank()) {
                                        "No response received for this side message."
                                    } else {
                                        msg.error
                                    }
                                    msg.copy(isStreaming = false, error = emptyErr)
                                } else {
                                    msg
                                }
                            }
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (err: Throwable) {
                if (reusedExistingSession && btwSessionId == sessionIdForTurn) {
                    btwSessionId = null
                }
                if (activeBtwAgentMessageId == targetMsgId) {
                    activeBtwAgentMessageId = null
                    _uiState.update { state ->
                        state.copy(
                            btwIsStreaming = false,
                            btwMessages = state.btwMessages.map { msg ->
                                if (msg.id == targetMsgId) {
                                    msg.copy(
                                        isStreaming = false,
                                        error = err.message ?: "Side chat request failed"
                                    )
                                } else {
                                    msg
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    fun addAttachments(items: List<PendingAttachmentUi>) {
        if (items.isEmpty()) return
        _uiState.update { state ->
            state.copy(pendingAttachments = state.pendingAttachments + items)
        }
    }

    fun removeAttachment(id: String) {
        _uiState.update { state ->
            state.copy(pendingAttachments = state.pendingAttachments.filterNot { it.id == id })
        }
    }

    fun sendPrompt(
        overridePrompt: String? = null,
        overrideAttachments: List<PendingAttachmentUi>? = null
    ) {
        val raw = (overridePrompt ?: _uiState.value.composerText).trim()
        val attachments = overrideAttachments ?: if (overridePrompt == null) {
            _uiState.value.pendingAttachments
        } else {
            emptyList()
        }
        if (raw.isEmpty() && attachments.isEmpty()) return

        if (raw.startsWith("/btw", ignoreCase = true) && (raw.length == 4 || raw[4].isWhitespace())) {
            val query = raw.substring(4).trim()
            if (overridePrompt == null) {
                _uiState.update { it.copy(composerText = "") }
            }
            if (query.isEmpty()) {
                openRightDrawer(RightDrawerTab.BTW)
            } else {
                sendBtwMessage(query)
            }
            return
        }

        val isTurnActive = _uiState.value.isStreaming ||
            activePromptJob?.isActive == true ||
            _uiState.value.runningTasks.isNotEmpty()

        // Handle local slash commands typed manually and submitted
        if (raw.startsWith("/") && !isTurnActive && attachments.isEmpty()) {
            val head = raw.substringBefore(' ').lowercase()
            val matched = SlashCommandCatalog.builtIn.firstOrNull {
                it.command == head || it.aliases.contains(head)
            }
            if (matched != null && matched.target != SlashCommandTarget.AGENT_PROMPT) {
                if (overridePrompt == null) _uiState.update { it.copy(composerText = "") }
                if (matched.target == SlashCommandTarget.LOCAL_SHEET) {
                    matched.sheetTrigger?.let { openSheetForTrigger(it) }
                } else {
                    executeLocalAction(raw)
                }
                return
            }
        }

        if (isTurnActive && overridePrompt == null) {
            if (raw.startsWith("/") && attachments.isEmpty()) return
            val queued = QueuedMessageUi(text = raw, attachments = attachments)
            _uiState.update { state ->
                state.copy(
                    composerText = "",
                    pendingAttachments = emptyList(),
                    queuedMessages = state.queuedMessages + queued
                )
            }
            return
        }

        val sessionId = _uiState.value.sessionId
        if (sessionId == null) {
            _uiState.update { it.copy(statusBanner = "No active ACP session yet. Connect to agy-bridge first.") }
            return
        }

        val displayText = raw.ifBlank {
            "Attached ${attachments.size} file${if (attachments.size == 1) "" else "s"}"
        }
        val userMsg = ChatMessageUi(
            role = MessageRole.USER,
            text = displayText,
            attachmentLabels = attachments.map { it.displayName }
        )
        val agentMsg = ChatMessageUi(role = MessageRole.AGENT, isStreaming = true)
        activeAgentMessageId = agentMsg.id
        acceptingStreamUpdates = true
        currentStreamPhase = AgentStreamPhase.THINKING
        val myGen = ++turnGeneration

        _uiState.update { state ->
            state.copy(
                composerText = if (overridePrompt == null) "" else state.composerText,
                pendingAttachments = if (overridePrompt == null && overrideAttachments == null) {
                    emptyList()
                } else {
                    state.pendingAttachments
                },
                messages = state.messages + userMsg + agentMsg,
                isStreaming = true,
                statusBanner = null
            )
        }
        AgentForegroundService.clearDone(getApplication())
        syncLiveNotification(force = true)

        val promptBlocks = buildJsonArray {
            add(buildJsonObject {
                put("type", "text")
                put("text", raw.ifBlank { "Please inspect the attached file(s)." })
            })
            attachments.forEach { att ->
                when {
                    att.isImage && !att.base64Data.isNullOrBlank() -> {
                        add(buildJsonObject {
                            put("type", "image")
                            put("data", att.base64Data)
                            put("mimeType", att.mimeType)
                        })
                    }
                    !att.textContent.isNullOrBlank() -> {
                        add(buildJsonObject {
                            put("type", "resource")
                            put("resource", buildJsonObject {
                                put("uri", "file://${att.localPath ?: att.displayName}")
                                put("mimeType", att.mimeType)
                                put("text", att.textContent)
                            })
                        })
                    }
                    !att.localPath.isNullOrBlank() -> {
                        add(buildJsonObject {
                            put("type", "text")
                            put(
                                "text",
                                "[Attached file: ${att.displayName} (${att.mimeType}) staged at ${att.localPath}]"
                            )
                        })
                    }
                }
            }
        }

        val targetAgentId = agentMsg.id
        val job = viewModelScope.launch {
            try {
                acpRequest(
                    method = "session/prompt",
                    params = buildJsonObject {
                        put("sessionId", sessionId)
                        put("prompt", promptBlocks)
                    },
                    timeoutMs = 300_000L
                )
                // Allow any trailing session/update chunks already queued in _events to drain into UI.
                delay(80)
                if (_uiState.value.sessionId == sessionId) {
                    if (myGen == turnGeneration) {
                        finalizeAgentTurn()
                    }
                } else {
                    finalizeBackgroundSession(sessionId = sessionId, expectedGen = myGen, targetAgentId = targetAgentId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (err: Throwable) {
                val errMsg = err.message ?: "Prompt failed"
                if (_uiState.value.sessionId == sessionId) {
                    if (myGen == turnGeneration) {
                        appendAgentError(errMsg)
                    }
                } else {
                    finalizeBackgroundSession(
                        sessionId = sessionId,
                        expectedGen = myGen,
                        targetAgentId = targetAgentId,
                        errorText = errMsg
                    )
                }
            }
        }
        activePromptJob = job
        viewModelScope.launch { settingsRepo.setLastSessionId(sessionId) }
        snapshotCurrentForegroundSession()
        publishActiveChatTabs()
    }

    fun cancelTurn() {
        cancelActiveTurnInternal()
    }

    private fun cancelActiveTurnInternal() {
        acceptingStreamUpdates = false
        currentStreamPhase = AgentStreamPhase.IDLE
        turnGeneration++
        activePromptJob?.cancel()
        activePromptJob = null
        val sessionId = _uiState.value.sessionId
        if (sessionId != null) {
            acpNotify(
                method = "session/cancel",
                params = buildJsonObject { put("sessionId", sessionId) }
            )
        }
        settleTurnState(finalTaskStatus = "cancelled")
        snapshotCurrentForegroundSession()
        publishActiveChatTabs()
        if (OverlayControlBus.state.value.visible) {
            OverlayControlBus.updateStep(
                phase = OverlayHudPhase.IDLE,
                caption = "Cancelled",
                recordHistory = true
            )
        }
        syncLiveNotification(force = true)
    }

    fun sendQueuedMessageNow(id: String) {
        val item = _uiState.value.queuedMessages.firstOrNull { it.id == id } ?: return
        _uiState.update { state ->
            state.copy(queuedMessages = state.queuedMessages.filterNot { it.id == id })
        }

        val wasActive = _uiState.value.isStreaming ||
            activePromptJob?.isActive == true ||
            _uiState.value.runningTasks.isNotEmpty() ||
            _uiState.value.activeSubagents.any { it.status.lowercase() !in terminalTaskStatuses }

        if (wasActive) {
            val previousJob = activePromptJob
            cancelActiveTurnInternal()
            viewModelScope.launch {
                // Wait briefly for `agy acp` to unwind the cancelled `session/prompt` before starting the next turn.
                withTimeoutOrNull(1_500L) {
                    previousJob?.join()
                }
                sendPrompt(overridePrompt = item.text, overrideAttachments = item.attachments)
            }
        } else {
            sendPrompt(overridePrompt = item.text, overrideAttachments = item.attachments)
        }
    }

    fun respondPermission(request: AcpPermissionRequest, optionId: String?) {
        acpPermissionReply(request.rpcId, optionId)
        _uiState.update { state ->
            state.copy(permissionQueue = state.permissionQueue.filterNot { it.rpcId == request.rpcId })
        }
        syncAttentionNotificationAfterResolve()
        syncLiveNotification(force = true)
    }

    private fun shouldNotifyAttention(): Boolean {
        val prefs = _uiState.value.preferences
        return (prefs?.notifyPermissionAndInput ?: true) &&
            (!(prefs?.notifyOnlyInBackground ?: false) || !isAppInForeground)
    }

    private fun shouldNotifyDone(): Boolean {
        val prefs = _uiState.value.preferences
        return (prefs?.notifyOnDone ?: true) &&
            (!(prefs?.notifyOnlyInBackground ?: false) || !isAppInForeground)
    }

    private fun syncAttentionNotificationAfterResolve() {
        if (!shouldNotifyAttention()) {
            AgentForegroundService.clearAttention(getApplication())
            return
        }
        val state = _uiState.value
        val nextPerm = state.permissionQueue.firstOrNull()
        val nextElic = state.elicitationQueue.firstOrNull()
        when {
            nextPerm != null -> {
                val detail = formatToolTitleForDisplay(
                    nextPerm.title,
                    state.workspaceCwd,
                    engineHomePath
                ).ifBlank { nextPerm.title }
                AgentForegroundService.notifyAttention(
                    context = getApplication(),
                    title = "Permission required",
                    detail = detail,
                    sessionId = nextPerm.sessionId.ifBlank { state.sessionId },
                    silent = true,
                    isPermission = true
                )
            }
            nextElic != null -> {
                AgentForegroundService.notifyAttention(
                    context = getApplication(),
                    title = "Input required",
                    detail = nextElic.message.take(180),
                    sessionId = nextElic.sessionId.ifBlank { state.sessionId },
                    silent = true,
                    isPermission = false
                )
            }
            else -> AgentForegroundService.clearAttention(getApplication())
        }
    }

    fun removeQueuedMessage(id: String) {
        _uiState.update { state ->
            state.copy(queuedMessages = state.queuedMessages.filterNot { it.id == id })
        }
    }

    private fun deriveSessionTitle(messages: List<ChatMessageUi>, savedTitle: String? = null): String {
        val firstUser = messages.firstOrNull { it.role == MessageRole.USER && it.text.isNotBlank() }?.text
            ?.trim()
            ?.replace(Regex("\\s+"), " ")
        if (!firstUser.isNullOrBlank()) {
            return if (firstUser.length > 48) firstUser.take(45).trimEnd() + "…" else firstUser
        }
        if (!savedTitle.isNullOrBlank()) return savedTitle
        return "New chat"
    }

    private fun snapshotCurrentForegroundSession() {
        val state = _uiState.value
        val sid = state.sessionId ?: return
        val shouldStore = state.messages.isNotEmpty() || state.isStreaming || liveSessions.containsKey(sid)
        if (!shouldStore) return
        val existing = liveSessions[sid]
        val savedTitle = state.savedSessions.firstOrNull { it.id == sid }?.title ?: existing?.title
        liveSessions[sid] = LiveChatSession(
            sessionId = sid,
            title = deriveSessionTitle(state.messages, savedTitle),
            workspaceCwd = state.workspaceCwd,
            messages = state.messages,
            queuedMessages = state.queuedMessages,
            activeSubagents = state.activeSubagents,
            configOptions = state.configOptions,
            isStreaming = state.isStreaming,
            usedTokens = state.usedTokens,
            maxTokens = state.maxTokens,
            activeAgentMessageId = activeAgentMessageId,
            activeUserMessageId = activeUserMessageId,
            acceptingStreamUpdates = acceptingStreamUpdates,
            turnGeneration = turnGeneration,
            promptJob = activePromptJob,
            hasUnreadUpdate = false,
            updatedAtMs = System.currentTimeMillis(),
            streamPhase = if (state.isStreaming) currentStreamPhase else AgentStreamPhase.IDLE
        )
    }

    private fun publishActiveChatTabs() {
        val currentSid = _uiState.value.sessionId
        val tabs = liveSessions.values
            .sortedByDescending { it.updatedAtMs }
            .map { live ->
                val isCurrent = live.sessionId == currentSid
                val displayState = if (isCurrent) _uiState.value else null
                val runningTools = displayState?.runningTasks?.size
                    ?: live.messages.sumOf { m ->
                        m.toolCalls.count { it.status.lowercase() !in terminalTaskStatuses }
                    }
                val runningSubagents = displayState?.activeSubagents?.count {
                    it.status.lowercase() !in terminalTaskStatuses
                } ?: live.activeSubagents.count {
                    it.status.lowercase() !in terminalTaskStatuses
                }
                ActiveChatTabUi(
                    sessionId = live.sessionId,
                    title = if (displayState != null) {
                        deriveSessionTitle(displayState.messages, live.title)
                    } else {
                        live.title
                    },
                    workspaceCwd = displayState?.workspaceCwd ?: live.workspaceCwd,
                    isStreaming = displayState?.isStreaming ?: live.isStreaming,
                    runningTaskCount = runningTools + runningSubagents,
                    hasUnreadUpdate = if (isCurrent) false else live.hasUnreadUpdate,
                    isCurrent = isCurrent
                )
            }
        _uiState.update { it.copy(activeChatTabs = tabs) }
    }

    private fun syncLiveNotification(force: Boolean = false) {
        val state = _uiState.value
        val app = getApplication<Application>()
        if (state.preferences?.notifyLiveStatus == false) {
            AgentForegroundService.stop(app)
            return
        }
        val showStopAction = state.isStreaming || liveSessions.values.any { it.isStreaming }

        // 1. Permission required
        state.permissionQueue.firstOrNull()?.let { perm ->
            val detail = formatToolTitleForDisplay(
                perm.title,
                state.workspaceCwd,
                engineHomePath
            ).ifBlank { perm.title }
            AgentForegroundService.startOrUpdateLive(
                context = app,
                title = "Antigravity · Permission required",
                detail = detail,
                sessionId = perm.sessionId.ifBlank { state.sessionId },
                shortText = "Permission",
                showStopAction = showStopAction,
                force = force
            )
            return
        }

        // 2. Input / elicitation required
        state.elicitationQueue.firstOrNull()?.let { elic ->
            AgentForegroundService.startOrUpdateLive(
                context = app,
                title = "Antigravity · Input required",
                detail = elic.message.take(140),
                sessionId = elic.sessionId.ifBlank { state.sessionId },
                shortText = "Input",
                showStopAction = showStopAction,
                force = force
            )
            return
        }

        // 3. Running tool call (foreground first, then background live sessions)
        val fgRunningTools = state.runningTasks
        val bgRunningEntries = liveSessions.values
            .filter { it.sessionId != state.sessionId }
            .mapNotNull { live ->
                val running = live.messages.flatMap { it.toolCalls }
                    .filter { it.status.lowercase() !in terminalTaskStatuses }
                if (running.isNotEmpty()) live to running else null
            }
        val otherActiveCount = liveSessions.values.count {
            it.sessionId != state.sessionId && it.isStreaming
        }
        if (fgRunningTools.isNotEmpty()) {
            val latestTool = fgRunningTools.last()
            val formatted = formatToolTitleForDisplay(latestTool.title, state.workspaceCwd, engineHomePath)
                .ifBlank { latestTool.title.ifBlank { "Running tool…" } }
            val planSteps = state.latestPlanSteps
            val donePlan = planSteps.count { step ->
                val lower = step.lowercase()
                lower.startsWith("[completed]") || lower.startsWith("[done]")
            }
            val suffix = buildString {
                if (fgRunningTools.size > 1) append(" (${fgRunningTools.size} active)")
                if (otherActiveCount > 0) append(" · +$otherActiveCount chat${if (otherActiveCount == 1) "" else "s"}")
            }
            AgentForegroundService.startOrUpdateLive(
                context = app,
                title = "Antigravity · Doing task",
                detail = formatted + suffix,
                sessionId = state.sessionId,
                shortText = "Working",
                force = force
            )
            return
        }
        bgRunningEntries.firstOrNull()?.let { (live, tools) ->
            val latestTool = tools.last()
            val formatted = formatToolTitleForDisplay(latestTool.title, live.workspaceCwd, engineHomePath)
                .ifBlank { latestTool.title.ifBlank { "Running tool…" } }
            AgentForegroundService.startOrUpdateLive(
                context = app,
                title = "Antigravity · Doing task",
                detail = "${live.title}: $formatted",
                sessionId = live.sessionId,
                shortText = "Working",
                force = force
            )
            return
        }

        // 4. Running subagent (foreground or background)
        val fgSubagent = state.activeSubagents.firstOrNull { it.status.lowercase() !in terminalTaskStatuses }
        if (fgSubagent != null) {
            val label = fgSubagent.name.ifBlank { fgSubagent.role.ifBlank { "Subagent" } }
            AgentForegroundService.startOrUpdateLive(
                context = app,
                title = "Antigravity · Running agent",
                detail = label,
                sessionId = state.sessionId,
                shortText = "Agent",
                force = force
            )
            return
        }
        val bgSubagentEntry = liveSessions.values
            .filter { it.sessionId != state.sessionId }
            .firstNotNullOfOrNull { live ->
                val sub = live.activeSubagents.firstOrNull { it.status.lowercase() !in terminalTaskStatuses }
                if (sub != null) live to sub else null
            }
        if (bgSubagentEntry != null) {
            val (live, sub) = bgSubagentEntry
            val label = sub.name.ifBlank { sub.role.ifBlank { "Subagent" } }
            AgentForegroundService.startOrUpdateLive(
                context = app,
                title = "Antigravity · Running agent",
                detail = "${live.title}: $label",
                sessionId = live.sessionId,
                shortText = "Agent",
                force = force
            )
            return
        }

        // 5. Thinking phase
        val fgLastAgent = state.messages.lastOrNull { it.role == MessageRole.AGENT }
        val fgIsThinking = state.isStreaming && (
            currentStreamPhase == AgentStreamPhase.THINKING ||
                (fgLastAgent?.text.isNullOrBlank())
            )
        if (fgIsThinking) {
            val thoughtSnippet = state.activeThinkingText
                .lineSequence()
                .map { it.trim() }
                .lastOrNull { it.isNotBlank() }
                ?.take(90)
                ?: "Thinking…"
            AgentForegroundService.startOrUpdateLive(
                context = app,
                title = "Antigravity · Thinking",
                detail = thoughtSnippet,
                sessionId = state.sessionId,
                shortText = "Thinking",
                force = force
            )
            return
        }
        val bgThinking = liveSessions.values.firstOrNull { live ->
            live.sessionId != state.sessionId &&
                live.isStreaming &&
                (live.streamPhase == AgentStreamPhase.THINKING ||
                    live.messages.lastOrNull { it.role == MessageRole.AGENT }?.text.isNullOrBlank())
        }
        if (bgThinking != null) {
            val thoughtSnippet = bgThinking.messages
                .lastOrNull { it.role == MessageRole.AGENT && it.thinking.isNotBlank() }
                ?.thinking
                ?.lineSequence()
                ?.map { it.trim() }
                ?.lastOrNull { it.isNotBlank() }
                ?.take(90)
                ?: "Thinking…"
            AgentForegroundService.startOrUpdateLive(
                context = app,
                title = "Antigravity · Thinking",
                detail = "${bgThinking.title}: $thoughtSnippet",
                sessionId = bgThinking.sessionId,
                shortText = "Thinking",
                force = force
            )
            return
        }

        // 6. Responding phase
        if (state.isStreaming) {
            AgentForegroundService.startOrUpdateLive(
                context = app,
                title = "Antigravity · Responding",
                detail = "Writing response…",
                sessionId = state.sessionId,
                shortText = "Replying",
                force = force
            )
            return
        }
        val bgResponding = liveSessions.values.firstOrNull {
            it.sessionId != state.sessionId && it.isStreaming
        }
        if (bgResponding != null) {
            AgentForegroundService.startOrUpdateLive(
                context = app,
                title = "Antigravity · Responding",
                detail = "${bgResponding.title}: Writing response…",
                sessionId = bgResponding.sessionId,
                shortText = "Replying",
                force = force
            )
            return
        }

        // 7. Idle
        AgentForegroundService.stop(app)
    }

    private fun extractReplySnippet(messages: List<ChatMessageUi>): String {
        val lastAgent = messages.lastOrNull { it.role == MessageRole.AGENT && it.text.isNotBlank() }?.text
            ?.trim()
            ?.replace(Regex("\\s+"), " ")
        return if (!lastAgent.isNullOrBlank()) {
            lastAgent.take(140)
        } else {
            "Task completed."
        }
    }

    private fun clearAllLiveSessions(sendCancel: Boolean = false) {
        liveSessions.values.forEach { live ->
            live.promptJob?.cancel()
            if (sendCancel && live.isStreaming) {
                acpNotify(
                    method = "session/cancel",
                    params = buildJsonObject { put("sessionId", live.sessionId) }
                )
            }
        }
        liveSessions.clear()
        _uiState.update { it.copy(activeChatTabs = emptyList()) }
    }

    private fun finalizeBackgroundSession(
        sessionId: String,
        expectedGen: Long,
        targetAgentId: String,
        errorText: String? = null
    ) {
        val existing = liveSessions[sessionId] ?: return
        if (existing.turnGeneration != expectedGen) return
        val finalTaskStatus = if (errorText == null) "completed" else "failed"
        val updatedMessages = existing.messages.map { msg ->
            val settledTools = msg.toolCalls.map { tool ->
                if (tool.status.lowercase() !in terminalTaskStatuses) {
                    tool.copy(status = finalTaskStatus)
                } else {
                    tool
                }
            }
            when {
                msg.id == targetAgentId && errorText != null -> msg.copy(
                    text = (msg.text + "\n\n**Error:** $errorText").trim(),
                    isStreaming = false,
                    toolCalls = settledTools
                )
                msg.id == targetAgentId || msg.isStreaming || settledTools != msg.toolCalls -> msg.copy(
                    isStreaming = false,
                    toolCalls = settledTools
                )
                else -> msg
            }
        }
        val updatedSubagents = existing.activeSubagents.map { agent ->
            if (agent.status.lowercase() !in terminalTaskStatuses) {
                agent.copy(status = finalTaskStatus)
            } else {
                agent
            }
        }
        liveSessions[sessionId] = existing.copy(
            messages = updatedMessages,
            activeSubagents = updatedSubagents,
            isStreaming = false,
            activeAgentMessageId = null,
            acceptingStreamUpdates = false,
            promptJob = null,
            hasUnreadUpdate = true,
            updatedAtMs = System.currentTimeMillis(),
            streamPhase = AgentStreamPhase.IDLE
        )
        publishActiveChatTabs()
        syncLiveNotification(force = true)
        if (shouldNotifyDone()) {
            AgentForegroundService.notifyDone(
                context = getApplication(),
                title = if (errorText == null) "Done · ${existing.title}" else "Task failed · ${existing.title}",
                detail = errorText?.take(180) ?: extractReplySnippet(updatedMessages),
                isError = errorText != null,
                silent = isAppInForeground,
                sessionId = sessionId
            )
        }
    }

    fun switchToLiveSession(sessionId: String, snapshotCurrent: Boolean = true) {
        if (sessionId == _uiState.value.sessionId) return
        if (snapshotCurrent) {
            snapshotCurrentForegroundSession()
        }
        val target = liveSessions[sessionId] ?: return
        val clearedTarget = target.copy(hasUnreadUpdate = false)
        liveSessions[sessionId] = clearedTarget

        sessionLoadJob?.cancel()
        loadingSessionId = null
        activePromptJob = clearedTarget.promptJob
        activeAgentMessageId = clearedTarget.activeAgentMessageId
        activeUserMessageId = clearedTarget.activeUserMessageId
        acceptingStreamUpdates = clearedTarget.acceptingStreamUpdates
        turnGeneration = clearedTarget.turnGeneration
        currentStreamPhase = if (clearedTarget.isStreaming) clearedTarget.streamPhase else AgentStreamPhase.IDLE
        btwJob?.cancel()
        btwJob = null
        btwSessionId = null
        activeBtwAgentMessageId = null
        cancelHudJob()
        hudSessionId = null
        hudTurnCount = 0

        _uiState.update { state ->
            state.copy(
                sessionId = clearedTarget.sessionId,
                workspaceCwd = clearedTarget.workspaceCwd.ifBlank { state.workspaceCwd },
                messages = clearedTarget.messages,
                queuedMessages = clearedTarget.queuedMessages,
                activeSubagents = clearedTarget.activeSubagents,
                configOptions = clearedTarget.configOptions.ifEmpty { state.configOptions },
                isStreaming = clearedTarget.isStreaming,
                btwIsStreaming = false,
                usedTokens = clearedTarget.usedTokens,
                maxTokens = clearedTarget.maxTokens,
                statusBanner = null
            )
        }
        publishActiveChatTabs()
        viewModelScope.launch { settingsRepo.setLastSessionId(clearedTarget.sessionId) }
    }

    fun closeLiveSession(sessionId: String) {
        if (sessionId == _uiState.value.sessionId) {
            if (_uiState.value.isStreaming || activePromptJob?.isActive == true) {
                cancelActiveTurnInternal()
            }
            liveSessions.remove(sessionId)
            val fallback = liveSessions.values.maxByOrNull { it.updatedAtMs }
            if (fallback != null) {
                switchToLiveSession(fallback.sessionId, snapshotCurrent = false)
            } else {
                activePromptJob = null
                activeAgentMessageId = null
                activeUserMessageId = null
                acceptingStreamUpdates = false
                currentStreamPhase = AgentStreamPhase.IDLE
                btwJob?.cancel()
                btwJob = null
                btwSessionId = null
                activeBtwAgentMessageId = null
                _uiState.update {
                    it.copy(
                        sessionId = null,
                        messages = emptyList(),
                        queuedMessages = emptyList(),
                        activeSubagents = emptyList(),
                        isStreaming = false,
                        btwIsStreaming = false,
                        usedTokens = 0,
                        statusBanner = null
                    )
                }
                publishActiveChatTabs()
                syncLiveNotification(force = true)
                viewModelScope.launch { settingsRepo.setLastSessionId("") }
                sessionCreateJob?.cancel()
                sessionCreateJob = viewModelScope.launch {
                    runCatching { createNewSession() }
                }
            }
        } else {
            val removed = liveSessions.remove(sessionId)
            if (removed != null) {
                removed.promptJob?.cancel()
                if (removed.isStreaming) {
                    acpNotify(
                        method = "session/cancel",
                        params = buildJsonObject { put("sessionId", sessionId) }
                    )
                }
            }
            publishActiveChatTabs()
            syncLiveNotification(force = true)
        }
    }

    fun startFreshChat() {
        val cur = _uiState.value
        if (cur.messages.isEmpty() && !cur.isStreaming && cur.sessionId != null) {
            return
        }
        snapshotCurrentForegroundSession()
        sessionLoadJob?.cancel()
        sessionCreateJob?.cancel()
        loadingSessionId = null
        activePromptJob = null
        acceptingStreamUpdates = false
        currentStreamPhase = AgentStreamPhase.IDLE
        turnGeneration = 0L
        activeAgentMessageId = null
        activeUserMessageId = null
        btwJob?.cancel()
        btwJob = null
        btwSessionId = null
        activeBtwAgentMessageId = null
        cancelHudJob()
        hudSessionId = null
        hudTurnCount = 0
        _uiState.update {
            it.copy(
                sessionId = null,
                messages = emptyList(),
                queuedMessages = emptyList(),
                activeSubagents = emptyList(),
                isStreaming = false,
                btwIsStreaming = false,
                usedTokens = 0,
                statusBanner = null
            )
        }
        publishActiveChatTabs()
        viewModelScope.launch { settingsRepo.setLastSessionId("") }
        sessionCreateJob = viewModelScope.launch {
            runCatching { createNewSession() }
        }
    }

    fun undoFromMessage(messageId: String) {
        val currentMsgs = _uiState.value.messages
        val idx = currentMsgs.indexOfFirst { it.id == messageId }
        if (idx < 0) return

        val target = currentMsgs[idx]
        val cutIndex: Int
        val restoredPrompt: String
        when (target.role) {
            MessageRole.USER -> {
                cutIndex = idx
                restoredPrompt = target.text
            }
            MessageRole.AGENT -> {
                if (idx > 0 && currentMsgs[idx - 1].role == MessageRole.USER) {
                    cutIndex = idx - 1
                    restoredPrompt = currentMsgs[idx - 1].text
                } else {
                    cutIndex = idx
                    restoredPrompt = ""
                }
            }
            MessageRole.SYSTEM -> return
        }

        val previousSessionId = _uiState.value.sessionId
        if (_uiState.value.isStreaming || activePromptJob?.isActive == true) {
            cancelActiveTurnInternal()
        }
        if (!previousSessionId.isNullOrBlank()) {
            liveSessions.remove(previousSessionId)
            viewModelScope.launch {
                settingsRepo.addHiddenSessionId(previousSessionId)
            }
        }

        val remaining = currentMsgs.take(cutIndex)
        activeAgentMessageId = null
        activeUserMessageId = null
        acceptingStreamUpdates = false
        currentStreamPhase = AgentStreamPhase.IDLE
        _uiState.update { state ->
            state.copy(
                sessionId = null,
                messages = remaining,
                composerText = if (restoredPrompt.isNotBlank()) restoredPrompt else state.composerText,
                isStreaming = false,
                activeSubagents = emptyList(),
                statusBanner = null,
                savedSessions = if (!previousSessionId.isNullOrBlank()) {
                    state.savedSessions.filterNot { it.id == previousSessionId }
                } else {
                    state.savedSessions
                }
            )
        }
        publishActiveChatTabs()
        syncLiveNotification(force = true)

        if (_uiState.value.connectionState == BridgeConnectionState.CONNECTED) {
            val priorTranscript = remaining
                .filter { it.role != MessageRole.SYSTEM && it.text.isNotBlank() }
                .takeLast(12)
                .joinToString("\n\n") { m ->
                    val role = if (m.role == MessageRole.USER) "User" else "Assistant"
                    "$role: ${m.text.take(600)}"
                }
            sessionCreateJob?.cancel()
            sessionCreateJob = viewModelScope.launch {
                runCatching {
                    createNewSession(priorContext = priorTranscript.takeIf { it.isNotBlank() })
                    if (_uiState.value.messages.isNotEmpty()) {
                        _uiState.value.sessionId?.let { newSid ->
                            settingsRepo.setLastSessionId(newSid)
                        }
                        snapshotCurrentForegroundSession()
                        publishActiveChatTabs()
                    }
                }
            }
        }
    }

    fun forkConversation() {
        snapshotCurrentForegroundSession()
        if (_uiState.value.isStreaming || activePromptJob?.isActive == true) {
            cancelActiveTurnInternal()
        }
        val transcript = _uiState.value.messages
            .takeLast(8)
            .joinToString("\n\n") { m ->
                "${if (m.role == MessageRole.USER) "User" else "Assistant"}: ${m.text.take(600)}"
            }
        activePromptJob = null
        acceptingStreamUpdates = false
        currentStreamPhase = AgentStreamPhase.IDLE
        turnGeneration = 0L
        activeAgentMessageId = null
        activeUserMessageId = null
        _uiState.update {
            it.copy(
                sessionId = null,
                messages = listOf(
                    ChatMessageUi(
                        role = MessageRole.SYSTEM,
                        text = "Branched conversation into a new parallel session."
                    )
                ),
                queuedMessages = emptyList(),
                activeSubagents = emptyList(),
                isStreaming = false
            )
        }
        publishActiveChatTabs()
        sessionCreateJob?.cancel()
        sessionCreateJob = viewModelScope.launch {
            runCatching {
                createNewSession()
                if (transcript.isNotBlank()) {
                    sendPrompt("/compact Continuing in branched thread. Prior context:\n$transcript")
                }
            }
        }
    }

    fun loadSavedSession(sessionId: String, fallbackToNewOnFailure: Boolean = false) {
        if (sessionId == _uiState.value.sessionId) return
        if (liveSessions.containsKey(sessionId)) {
            switchToLiveSession(sessionId)
            return
        }
        val previousSessionId = _uiState.value.sessionId
        val cwd = _uiState.value.savedSessions
            .firstOrNull { it.id == sessionId }
            ?.cwd
            ?.takeIf { it.isNotBlank() }
            ?: _uiState.value.workspaceCwd
        snapshotCurrentForegroundSession()
        turnGeneration = 0L
        acceptingStreamUpdates = false
        currentStreamPhase = AgentStreamPhase.IDLE
        sessionLoadJob?.cancel()
        sessionCreateJob?.cancel()
        activePromptJob = null
        activeAgentMessageId = null
        activeUserMessageId = null
        btwJob?.cancel()
        btwJob = null
        btwSessionId = null
        activeBtwAgentMessageId = null
        cancelHudJob()
        hudSessionId = null
        hudTurnCount = 0
        loadingSessionId = sessionId
        _uiState.update {
            it.copy(
                sessionId = null,
                messages = emptyList(),
                queuedMessages = emptyList(),
                activeSubagents = emptyList(),
                isStreaming = false,
                btwIsStreaming = false,
                statusBanner = null
            )
        }
        publishActiveChatTabs()
        sessionLoadJob = viewModelScope.launch {
            try {
                runCatching {
                    val res = acpRequest(
                        method = "session/load",
                        params = buildJsonObject {
                            put("sessionId", sessionId)
                            put("cwd", cwd)
                            put("mcpServers", JsonArray(emptyList()))
                        }
                    )
                    val parsed = AcpParser.parseSessionSetupResult(res)
                    activeAgentMessageId = null
                    activeUserMessageId = null
                    _uiState.update { state ->
                        val finalizedMessages = state.messages
                            .map { msg ->
                                val settledTools = msg.toolCalls.map { tool ->
                                    if (tool.status.lowercase() !in terminalTaskStatuses) {
                                        tool.copy(status = "completed")
                                    } else {
                                        tool
                                    }
                                }
                                if (msg.isStreaming || settledTools != msg.toolCalls) {
                                    msg.copy(isStreaming = false, toolCalls = settledTools)
                                } else {
                                    msg
                                }
                            }
                            .ifEmpty {
                                listOf(
                                    ChatMessageUi(
                                        role = MessageRole.SYSTEM,
                                        text = "Resumed session $sessionId"
                                    )
                                )
                            }
                        state.copy(
                            sessionId = parsed.sessionId.ifBlank { sessionId },
                            workspaceCwd = cwd,
                            configOptions = if (parsed.configOptions.isNotEmpty()) parsed.configOptions else state.configOptions,
                            availableModelIds = parsed.availableModelIds.ifEmpty { state.availableModelIds },
                            messages = finalizedMessages,
                            isStreaming = false
                        )
                    }
                    refreshQuota()
                    refreshSessions()
                    refreshOrchestratorConfig()
                    val resolvedSid = parsed.sessionId.ifBlank { sessionId }
                    settingsRepo.setLastSessionId(resolvedSid)
                    snapshotCurrentForegroundSession()
                    publishActiveChatTabs()
                }.onFailure { err ->
                    activeAgentMessageId = null
                    activeUserMessageId = null
                    if (fallbackToNewOnFailure) {
                        settingsRepo.setLastSessionId("")
                        _uiState.update { it.copy(isStreaming = false, statusBanner = null) }
                        runCatching { createNewSession() }
                    } else {
                        if (_uiState.value.sessionId == null && previousSessionId != null && liveSessions.containsKey(previousSessionId)) {
                            switchToLiveSession(previousSessionId, snapshotCurrent = false)
                        }
                        _uiState.update {
                            it.copy(
                                isStreaming = false,
                                statusBanner = "Could not load session: ${err.message}"
                            )
                        }
                    }
                }
            } finally {
                if (loadingSessionId == sessionId) {
                    loadingSessionId = null
                }
            }
        }
    }

    fun setPermissionPolicy(policy: String) {
        viewModelScope.launch {
            settingsRepo.setPermissionPolicy(policy)
            if (policy == "turbo") {
                var queued: List<AcpPermissionRequest> = emptyList()
                _uiState.update { state ->
                    queued = state.permissionQueue
                    if (queued.isEmpty()) state else state.copy(permissionQueue = emptyList())
                }
                queued.forEach { req ->
                    val optId = req.options.firstOrNull { it.kind == "allow_once" }?.optionId
                        ?: req.options.firstOrNull { !it.kind.startsWith("reject") }?.optionId
                    acpPermissionReply(req.rpcId, optId)
                }
                if (queued.isNotEmpty()) {
                    syncAttentionNotificationAfterResolve()
                    syncLiveNotification(force = true)
                }
            }
        }
    }

    fun setConfigOption(configId: String, value: String) {
        val sessionId = _uiState.value.sessionId ?: return
        val currentOpt = _uiState.value.configOptions.firstOrNull { it.id == configId }

        viewModelScope.launch {
            runCatching {
                when {
                    currentOpt?.isLegacyMode == true -> {
                        acpRequest(
                            method = "session/set_mode",
                            params = buildJsonObject {
                                put("sessionId", sessionId)
                                put("modeId", value)
                            }
                        )
                        _uiState.update { state ->
                            state.copy(
                                configOptions = state.configOptions.map {
                                    if (it.id == configId) it.copy(currentValue = value) else it
                                }
                            )
                        }
                    }
                    currentOpt?.isLegacyModel == true -> {
                        acpRequest(
                            method = "session/set_model",
                            params = buildJsonObject {
                                put("sessionId", sessionId)
                                put("modelId", value)
                            }
                        )
                        settingsRepo.setSelectedModel(value)
                        _uiState.update { state ->
                            state.copy(
                                configOptions = state.configOptions.map {
                                    if (it.id == configId) it.copy(currentValue = value) else it
                                }
                            )
                        }
                    }
                    else -> {
                        val resp = acpRequest(
                            method = "session/set_config_option",
                            params = buildJsonObject {
                                put("sessionId", sessionId)
                                put("configId", configId)
                                put("value", value)
                            }
                        )
                        val isModelOption = currentOpt?.category == "model" || configId == "model"
                        if (isModelOption) {
                            settingsRepo.setSelectedModel(value)
                        }
                        val updated = AcpParser.parseConfigOptionsArray(resp.jsonObject["configOptions"])
                        _uiState.update { state ->
                            state.copy(
                                configOptions = if (updated.isNotEmpty()) {
                                    updated
                                } else {
                                    state.configOptions.map {
                                        if (it.id == configId) it.copy(currentValue = value) else it
                                    }
                                }
                            )
                        }
                        if (isModelOption && OrchestratorModels.isOrchestratorModel(value)) {
                            val curConfig = _uiState.value.orchestratorConfig
                            if (curConfig.plannerModelId.isNotBlank()) {
                                val (curPlannerFamily, curPlannerEffort) =
                                    OrchestratorModels.splitModelAndEffort(curConfig.plannerModelId)
                                val targetPlannerFamily = OrchestratorModels.defaultPlannerFamilyFor(value)
                                if (!curPlannerFamily.equals(targetPlannerFamily, ignoreCase = true)) {
                                    val efforts = OrchestratorModels.effortsForFamily(
                                        targetPlannerFamily,
                                        _uiState.value.availableModelIds
                                    )
                                    val clamped = OrchestratorModels.clampEffort(curPlannerEffort, efforts)
                                    val nextExecutor = curConfig.executorModelId.ifBlank {
                                        "${OrchestratorModels.defaultExecutorFamily()}-high"
                                    }
                                    updateOrchestratorConfig("$targetPlannerFamily-$clamped", nextExecutor)
                                }
                            }
                        }
                    }
                }
            }.onFailure { err ->
                _uiState.update { it.copy(statusBanner = "Could not update option: ${err.message}") }
            }
        }
    }

    fun updateOrchestratorConfig(plannerModelId: String, executorModelId: String) {
        val trimmedPlanner = plannerModelId.trim()
        val trimmedExecutor = executorModelId.trim()
        if (trimmedPlanner.isEmpty() || trimmedExecutor.isEmpty()) return

        _uiState.update {
            it.copy(
                orchestratorConfig = OrchestratorConfig(
                    plannerModelId = trimmedPlanner,
                    executorModelId = trimmedExecutor
                )
            )
        }

        val profile = _uiState.value.activeProfile
        viewModelScope.launch {
            runCatching {
                if (profile == null || profile.isStandalone) {
                    val formatted = withContext(Dispatchers.IO) {
                        val file = engineManager.cliSettingsFile
                        file.parentFile?.mkdirs()
                        val rootObj = if (file.exists()) {
                            runCatching { org.json.JSONObject(file.readText()) }.getOrDefault(org.json.JSONObject())
                        } else {
                            org.json.JSONObject()
                        }
                        val orchObj = rootObj.optJSONObject("orchestrator") ?: org.json.JSONObject()
                        orchObj.put("planner", trimmedPlanner)
                        orchObj.put("executor", trimmedExecutor)
                        rootObj.put("orchestrator", orchObj)
                        val out = rootObj.toString(2) + "\n"
                        file.writeText(out, Charsets.UTF_8)
                        out
                    }
                    _uiState.update { it.copy(bridgeSettingsJson = formatted) }
                } else {
                    val patch = buildJsonObject {
                        put("orchestrator", buildJsonObject {
                            put("planner", trimmedPlanner)
                            put("executor", trimmedExecutor)
                        })
                    }
                    bridgeApi.patchConfig(profile, patch).onSuccess { cfg ->
                        _uiState.update { it.copy(bridgeSettingsJson = cfg.toString()) }
                    }
                }

                val stateSnapshot = _uiState.value
                val sid = stateSnapshot.sessionId
                val modelOpt = stateSnapshot.modelOption
                if (!sid.isNullOrBlank() &&
                    !stateSnapshot.isStreaming &&
                    modelOpt != null &&
                    !modelOpt.isLegacyModel &&
                    OrchestratorModels.isOrchestratorModel(modelOpt.currentValue)
                ) {
                    runCatching {
                        acpRequest(
                            method = "session/set_config_option",
                            params = buildJsonObject {
                                put("sessionId", sid)
                                put("configId", modelOpt.id)
                                put("value", modelOpt.currentValue)
                            }
                        )
                    }
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(statusBanner = "Could not save orchestrator thinking level: ${err.message}")
                }
            }
        }
    }

    fun logoutFromAgent() {
        val supportsLogout = _uiState.value.initializeResult?.supportsLogout == true
        val standalone = isStandaloneActive()
        if (!supportsLogout && !standalone) {
            openTerminalForAuth("agy /logout")
            return
        }
        viewModelScope.launch {
            runCatching {
                if (supportsLogout) acpRequest(method = "logout", params = buildJsonObject { })
            }
            settingsRepo.setGeminiApiKey("")
            settingsRepo.setLastSessionId("")
            localAcpClient.setEnvOverrides(mapOf("GEMINI_API_KEY" to ""))
            if (standalone) {
                engineManager.setModelProviderGemini(false)
                runCatching { engineManager.oauthTokenFile.delete() }
                localAcpClient.disconnect()
                refreshStandaloneStatus()
            }
            _uiState.update {
                it.copy(
                    sessionId = null,
                    configOptions = emptyList(),
                    authRequired = true,
                    activeSheet = ActiveSheet.AUTH
                )
            }
        }
    }

    fun changeWorkspaceCwd(newCwd: String) {
        val trimmed = newCwd.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            switchWorkspaceInternal(
                targetCwd = trimmed,
                targetExtraDirs = _uiState.value.extraDirs
            )
        }
    }

    fun addWorkspaceDir(dirPath: String) {
        val trimmed = dirPath.trim()
        if (trimmed.isEmpty()) return
        _uiState.update { state ->
            if (trimmed in state.extraDirs) state
            else state.copy(
                extraDirs = state.extraDirs + trimmed,
                messages = state.messages + ChatMessageUi(
                    role = MessageRole.SYSTEM,
                    text = "Added workspace directory: $trimmed"
                )
            )
        }
        val activeProj = _uiState.value.preferences?.activeProject
        if (activeProj != null && trimmed !in activeProj.extraDirs) {
            viewModelScope.launch {
                settingsRepo.saveProject(
                    activeProj.copy(extraDirs = activeProj.extraDirs + trimmed),
                    setActive = true
                )
            }
        }
        if (isStandaloneActive() && engineManager.isAgyInstalled()) {
            localAcpClient.start(_uiState.value.workspaceCwd, _uiState.value.extraDirs)
        }
    }

    fun saveProject(
        name: String,
        rootDir: String,
        extraDirs: List<String>,
        existingId: String? = null
    ) {
        val cleanName = name.trim().ifBlank { "Untitled Project" }
        val cleanRoot = rootDir.trim().ifBlank { engineManager.homeDir.absolutePath }
        val cleanExtras = extraDirs.map { it.trim() }.filter { it.isNotBlank() && it != cleanRoot }.distinct()
        val project = if (existingId != null) {
            LocalProject(id = existingId, name = cleanName, rootDir = cleanRoot, extraDirs = cleanExtras)
        } else {
            LocalProject(name = cleanName, rootDir = cleanRoot, extraDirs = cleanExtras)
        }
        viewModelScope.launch {
            runCatching { java.io.File(cleanRoot).mkdirs() }
            settingsRepo.saveProject(project, setActive = true)
            switchToProject(project)
        }
    }

    fun selectProject(projectId: String) {
        val project = _uiState.value.preferences?.projects?.firstOrNull { it.id == projectId } ?: return
        viewModelScope.launch {
            settingsRepo.setActiveProject(projectId)
            switchToProject(project)
        }
    }

    fun selectNoProject() {
        viewModelScope.launch {
            settingsRepo.setActiveProject("")
            val fallbackCwd = _uiState.value.activeProfile?.defaultCwd?.takeIf { it.isNotBlank() }
                ?: engineManager.homeDir.absolutePath
            switchWorkspaceInternal(
                targetCwd = fallbackCwd,
                targetExtraDirs = emptyList()
            )
        }
    }

    fun deleteProject(projectId: String) {
        val wasActive = _uiState.value.preferences?.activeProjectId == projectId
        viewModelScope.launch {
            settingsRepo.deleteProject(projectId)
            if (wasActive) {
                val fallbackCwd = _uiState.value.activeProfile?.defaultCwd?.takeIf { it.isNotBlank() }
                    ?: engineManager.homeDir.absolutePath
                switchWorkspaceInternal(
                    targetCwd = fallbackCwd,
                    targetExtraDirs = emptyList()
                )
            }
        }
    }

    private suspend fun switchToProject(project: LocalProject) {
        switchWorkspaceInternal(
            targetCwd = project.rootDir,
            targetExtraDirs = project.extraDirs
        )
    }

    private suspend fun switchWorkspaceInternal(
        targetCwd: String,
        targetExtraDirs: List<String>
    ) {
        val extraDirsChanged = targetExtraDirs != _uiState.value.extraDirs
        val canKeepEngineAlive = isStandaloneActive() &&
            _uiState.value.connectionState == BridgeConnectionState.CONNECTED &&
            !extraDirsChanged

        sessionLoadJob?.cancel()
        loadingSessionId = null
        btwJob?.cancel()
        btwJob = null
        btwSessionId = null
        activeBtwAgentMessageId = null
        cancelHudJob()
        hudSessionId = null
        hudTurnCount = 0

        if (canKeepEngineAlive || !isStandaloneActive()) {
            snapshotCurrentForegroundSession()
            activePromptJob = null
            acceptingStreamUpdates = false
            turnGeneration = 0L
            activeAgentMessageId = null
            activeUserMessageId = null
            _uiState.update {
                it.copy(
                    workspaceCwd = targetCwd,
                    extraDirs = targetExtraDirs,
                    sessionId = null,
                    messages = emptyList(),
                    activeSubagents = emptyList(),
                    queuedMessages = emptyList(),
                    isStreaming = false,
                    btwIsStreaming = false,
                    usedTokens = 0,
                    diffFiles = emptyList(),
                    statusBanner = null
                )
            }
            publishActiveChatTabs()
            runCatching { createNewSession(cwdOverride = targetCwd) }
            refreshSessions()
        } else {
            acceptingStreamUpdates = false
            turnGeneration++
            activePromptJob?.cancel()
            activePromptJob = null
            clearAllLiveSessions(sendCancel = true)
            AgentForegroundService.stop(getApplication())
            activeAgentMessageId = null
            activeUserMessageId = null
            _uiState.update {
                it.copy(
                    workspaceCwd = targetCwd,
                    extraDirs = targetExtraDirs,
                    sessionId = null,
                    messages = emptyList(),
                    activeSubagents = emptyList(),
                    queuedMessages = emptyList(),
                    isStreaming = false,
                    btwIsStreaming = false,
                    usedTokens = 0,
                    diffFiles = emptyList(),
                    statusBanner = null
                )
            }
            localAcpClient.start(targetCwd, targetExtraDirs)
        }
    }

    fun openSheet(sheet: ActiveSheet) {
        if (sheet == ActiveSheet.MODE_MODEL) {
            refreshQuota()
            refreshOrchestratorConfig()
        }
        if (sheet == ActiveSheet.DIFF) refreshDiff()
        if (sheet == ActiveSheet.AGENTS_MCP) refreshConfig()
        if (sheet == ActiveSheet.OVERLAY_HUD) {
            val prefs = _uiState.value.preferences
            AndroidTtsManager.warmUp(
                context = getApplication(),
                preferredVoiceName = prefs?.overlayVoiceName.orEmpty(),
                speechRate = prefs?.overlayVoiceRate ?: 1.05f
            )
        }
        _uiState.update { it.copy(activeSheet = sheet) }
    }

    fun closeSheet() {
        if (_uiState.value.activeSheet == ActiveSheet.TERMINAL) {
            ptyClient.disconnect()
        }
        _uiState.update {
            it.copy(
                activeSheet = ActiveSheet.NONE,
                terminalPendingCommand = null,
                openedTerminalForAuth = false
            )
        }
    }

    fun openTerminalSheet() {
        val profile = _uiState.value.activeProfile
        if (profile != null) {
            if (profile.isStandalone) ptyClient.connectLocal(engineManager, _uiState.value.workspaceCwd)
            else ptyClient.connect(profile)
        }
        _uiState.update {
            it.copy(
                terminalPendingCommand = null,
                openedTerminalForAuth = false,
                activeSheet = ActiveSheet.TERMINAL
            )
        }
    }

    fun openTerminalWithCommand(command: String) {
        val profile = _uiState.value.activeProfile
        if (profile != null) {
            if (profile.isStandalone) ptyClient.connectLocal(engineManager, _uiState.value.workspaceCwd)
            else ptyClient.connect(profile)
        }
        _uiState.update {
            it.copy(
                terminalPendingCommand = command,
                openedTerminalForAuth = false,
                activeSheet = ActiveSheet.TERMINAL
            )
        }
    }

    fun refreshQuota() {
        val profile = _uiState.value.activeProfile ?: return
        _uiState.update { it.copy(isLoadingQuota = true) }
        viewModelScope.launch {
            if (profile.isStandalone) {
                val res = quotaClient.fetchQuota(engineManager)
                _uiState.update { it.copy(quotaSummary = res, isLoadingQuota = false) }
            } else {
                bridgeApi.getQuota(profile)
                    .onSuccess { res ->
                        _uiState.update { it.copy(quotaSummary = res, isLoadingQuota = false) }
                    }
                    .onFailure { err ->
                        _uiState.update {
                            it.copy(
                                isLoadingQuota = false,
                                quotaSummary = it.quotaSummary ?: com.hambalapps.agymobile.data.acp.QuotaSummaryResponse(
                                    ok = false,
                                    error = "Quota unavailable (${err.message}). Re-bootstrap bridge if needed."
                                )
                            )
                        }
                    }
            }
        }
    }

    fun refreshDiff() {
        val profile = _uiState.value.activeProfile ?: return
        if (profile.isStandalone) return
        viewModelScope.launch {
            bridgeApi.getDiff(profile, _uiState.value.workspaceCwd).onSuccess { resp ->
                _uiState.update { it.copy(diffFiles = resp.files) }
            }
        }
    }

    fun refreshSessions() {
        val profile = _uiState.value.activeProfile ?: return
        val supportsList = _uiState.value.initializeResult?.supportsSessionList == true
        viewModelScope.launch {
            if (supportsList) {
                val acpRes = runCatching {
                    acpRequest(
                        method = "session/list",
                        params = buildJsonObject {}
                    )
                }
                if (acpRes.isSuccess) {
                    val list = AcpParser.parseSessionList(acpRes.getOrThrow())
                    _uiState.update { it.copy(savedSessions = list) }
                    return@launch
                }
            }
            if (!profile.isStandalone) {
                bridgeApi.getSessions(profile).onSuccess { list ->
                    _uiState.update { it.copy(savedSessions = list) }
                }
            }
        }
    }

    private fun refreshOrchestratorConfig() {
        val profile = _uiState.value.activeProfile
        if (profile == null || profile.isStandalone) {
            viewModelScope.launch {
                val text = withContext(Dispatchers.IO) {
                    val settingsFile = engineManager.cliSettingsFile
                    if (settingsFile.exists()) runCatching { settingsFile.readText() }.getOrDefault("{}") else "{}"
                }
                _uiState.update {
                    it.copy(
                        bridgeSettingsJson = text,
                        orchestratorConfig = OrchestratorModels.parseOrchestratorConfig(text)
                    )
                }
            }
        } else {
            viewModelScope.launch {
                bridgeApi.getConfig(profile).onSuccess { cfg ->
                    val raw = cfg.toString()
                    _uiState.update {
                        it.copy(
                            bridgeSettingsJson = raw,
                            orchestratorConfig = OrchestratorModels.parseOrchestratorConfig(raw)
                        )
                    }
                }
            }
        }
    }

    fun refreshConfig() {
        refreshOrchestratorConfig()
        refreshMarketplaceAndPlugins()
    }

    fun refreshMarketplaceAndPlugins(forceCatalogRefresh: Boolean = false) {
        val cwd = _uiState.value.workspaceCwd
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingPlugins = true) }
            val catalog = pluginManager.fetchCatalog(forceCatalogRefresh)
            val installed = if (isStandaloneActive()) {
                pluginManager.listInstalledPlugins(cwd)
            } else {
                emptyList()
            }
            val globalRules = if (isStandaloneActive()) pluginManager.readGlobalRules() else ""
            val wsRules = if (isStandaloneActive()) pluginManager.readWorkspaceRules(cwd) else ""
            val skills = if (isStandaloneActive()) pluginManager.listSkills(cwd) else emptyList()
            _uiState.update {
                it.copy(
                    marketplaceCatalog = catalog,
                    installedPlugins = installed,
                    globalRulesText = globalRules,
                    workspaceRulesText = wsRules,
                    discoveredSkills = skills,
                    isLoadingPlugins = false
                )
            }
        }
    }

    fun openAccessibilitySettings() {
        runCatching {
            val app = getApplication<Application>()
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            app.startActivity(intent)
        }
    }

    fun openAppInfoSettings() {
        runCatching {
            val app = getApplication<Application>()
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", app.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            app.startActivity(intent)
        }
    }

    fun launchFloatingHud(goHome: Boolean) {
        if (!ArtemisAccessibilityService.isConnected.value) {
            openAccessibilitySettings()
            return
        }
        OverlayControlBus.showHud(caption = "Ready", expanded = false)
        if (goHome) {
            runCatching {
                val app = getApplication<Application>()
                val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                app.startActivity(homeIntent)
            }
        }
    }

    fun hideFloatingHud() {
        OverlayControlBus.hideHud()
    }

    fun previewFloatingOverlay() {
        ArtemisAccessibilityService.instance?.showDemoPreview()
            ?: openAccessibilitySettings()
    }

    fun clearScreenAnnotations() {
        OverlayControlBus.clearAnnotations()
    }

    fun toggleOverlayPause() {
        OverlayControlBus.togglePause()
    }

    fun setOverlayAutoShowHud(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setOverlayAutoShowHud(enabled) }
    }

    fun setOverlayEdgeAura(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setOverlayEdgeAura(enabled) }
    }

    fun setOverlayTapRipple(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setOverlayTapRipple(enabled) }
    }

    fun setOverlayVoiceReplies(enabled: Boolean) {
        if (enabled) {
            val prefs = _uiState.value.preferences
            AndroidTtsManager.warmUp(
                context = getApplication(),
                preferredVoiceName = prefs?.overlayVoiceName.orEmpty(),
                speechRate = prefs?.overlayVoiceRate ?: 1.05f
            )
        } else {
            AndroidTtsManager.stop()
        }
        viewModelScope.launch { settingsRepo.setOverlayVoiceReplies(enabled) }
    }

    fun setOverlayVoiceName(name: String) {
        val clean = name.trim()
        val cur = OverlayControlBus.state.value
        OverlayControlBus.updatePreferences(
            autoShowHud = cur.autoShowHud,
            edgeAura = cur.edgeAuraEnabled,
            tapRipple = cur.tapRippleEnabled,
            voiceReplies = cur.voiceRepliesEnabled,
            stepLoop = cur.stepLoopEnabled,
            voiceName = clean,
            voiceSpeechRate = cur.voiceSpeechRate
        )
        viewModelScope.launch { settingsRepo.setOverlayVoiceName(clean) }
    }

    fun setOverlayVoiceRate(rate: Float) {
        val clamped = rate.coerceIn(0.75f, 1.50f)
        val cur = OverlayControlBus.state.value
        OverlayControlBus.updatePreferences(
            autoShowHud = cur.autoShowHud,
            edgeAura = cur.edgeAuraEnabled,
            tapRipple = cur.tapRippleEnabled,
            voiceReplies = cur.voiceRepliesEnabled,
            stepLoop = cur.stepLoopEnabled,
            voiceName = cur.voiceName,
            voiceSpeechRate = clamped
        )
        viewModelScope.launch { settingsRepo.setOverlayVoiceRate(clamped) }
    }

    fun testOverlayVoice() {
        val cur = OverlayControlBus.state.value
        AndroidTtsManager.speak(
            context = getApplication(),
            text = "Hi, I'm Antigravity. Voice replies are ready.",
            preferredVoiceName = cur.voiceName,
            speechRate = cur.voiceSpeechRate
        )
    }

    fun setOverlayFastSession(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setOverlayFastSession(enabled) }
    }

    fun setOverlayAppMemory(enabled: Boolean) {
        HudMemoryStore.setAppMemoryEnabled(enabled)
        viewModelScope.launch { settingsRepo.setOverlayAppMemory(enabled) }
    }

    fun setOverlayStepLoop(enabled: Boolean) {
        val cur = OverlayControlBus.state.value
        OverlayControlBus.updatePreferences(
            autoShowHud = cur.autoShowHud,
            edgeAura = cur.edgeAuraEnabled,
            tapRipple = cur.tapRippleEnabled,
            voiceReplies = cur.voiceRepliesEnabled,
            stepLoop = enabled
        )
        viewModelScope.launch { settingsRepo.setOverlayStepLoop(enabled) }
    }

    fun dismissWelcomeNotice() {
        viewModelScope.launch { settingsRepo.setHasSeenWelcomeNotice(true) }
    }

    fun clearAppMemory(packageName: String) {
        HudMemoryStore.clearApp(packageName)
    }

    fun clearAllAppMemory() {
        HudMemoryStore.clearAllAppMemory()
    }

    fun resetHudSession() {
        cancelHudJob()
        hudSessionId = null
        hudTurnCount = 0
        hudLastUsedMs = 0L
        HudMemoryStore.clearSession()
        OverlayControlBus.clearAnnotations()
        OverlayControlBus.updateStep(OverlayHudPhase.IDLE, "Session reset", recordHistory = false)
    }

    private fun cancelHudJob() {
        hudJob?.cancel()
        hudJob = null
        val sid = hudSessionId
        if (!sid.isNullOrBlank()) {
            acpNotify(
                method = "session/cancel",
                params = buildJsonObject { put("sessionId", sid) }
            )
        }
    }

    private suspend fun ensureFastHudSession(cwd: String): Pair<String, Boolean> {
        val now = System.currentTimeMillis()
        if (hudSessionId != null && HudMemoryStore.shouldRollOverNow(now)) {
            hudSessionId = null
            hudTurnCount = 0
            HudMemoryStore.resetCountersForRollover(now)
        }
        hudLastUsedMs = now

        val existing = hudSessionId
        if (!existing.isNullOrBlank()) {
            return existing to false
        }

        val privLevel = engineManager.detectPrivilegeLevel()
        val artemisReady = ArtemisAccessibilityService.isConnected.value
        val hudSystemPrompt = AgentPrompts.buildFastHudSystemPrompt(
            privilegeLevel = privLevel,
            artemisReady = artemisReady
        )
        val res = acpRequest(
            method = "session/new",
            params = buildJsonObject {
                put("cwd", cwd)
                put("mcpServers", JsonArray(emptyList()))
                put("_meta", buildJsonObject {
                    put("antigravity", buildJsonObject {
                        put("systemPrompt", buildJsonObject {
                            put("append", hudSystemPrompt)
                        })
                    })
                })
            },
            skipAndroidMcp = false,
            skipDevicePrompt = true
        )
        val setup = AcpParser.parseSessionSetupResult(res)
        val createdId = setup.sessionId.takeIf { it.isNotBlank() }
            ?: error("Could not start fast HUD session.")
        hudSessionId = createdId
        hudTurnCount = 0
        viewModelScope.launch { settingsRepo.addHiddenSessionId(createdId) }

        // Pin fastest Helium/Flash low-effort model on this side session (never affects main chat)
        val modelOpt = setup.configOptions.firstOrNull {
            it.isLegacyModel || it.category == "model" || it.id == "model"
        }
        val fastestModel = modelOpt?.let { opt ->
            pickFastestModelChoice(opt.options.map { it.value to it.name })
        }
        if (modelOpt != null && fastestModel != null && modelOpt.currentValue != fastestModel) {
            runCatching {
                if (modelOpt.isLegacyModel) {
                    acpRequest(
                        method = "session/set_model",
                        params = buildJsonObject {
                            put("sessionId", createdId)
                            put("modelId", fastestModel)
                        }
                    )
                } else {
                    acpRequest(
                        method = "session/set_config_option",
                        params = buildJsonObject {
                            put("sessionId", createdId)
                            put("configId", modelOpt.id)
                            put("value", fastestModel)
                        }
                    )
                }
            }
        }

        val effortOpt = setup.configOptions.firstOrNull {
            it.category == "thought_level" ||
                it.id.contains("thought", ignoreCase = true) ||
                it.id.contains("effort", ignoreCase = true)
        }
        val lowestEffort = effortOpt?.let { opt ->
            pickLowestEffortChoice(opt.options.map { it.value })
        }
        if (effortOpt != null && lowestEffort != null && effortOpt.currentValue != lowestEffort) {
            runCatching {
                acpRequest(
                    method = "session/set_config_option",
                    params = buildJsonObject {
                        put("sessionId", createdId)
                        put("configId", effortOpt.id)
                        put("value", lowestEffort)
                    }
                )
            }
        }
        return createdId to true
    }

    /**
     * Runs Floating HUD voice/text commands in a dedicated, low-latency side session pinned
     * to the fastest Helium/Flash low-effort model. When `stepLoopEnabled` is true, runs an
     * event-driven 1-move-per-frame loop with pause, screen-off, stall, and step-cap guardrails.
     */
    private fun sendFastHudPrompt(rawCommand: String) {
        val text = rawCommand.trim()
        if (text.isEmpty()) return
        cancelHudJob()
        synchronized(hudResponseBuffer) { hudResponseBuffer.setLength(0) }

        val cwd = _uiState.value.workspaceCwd.ifBlank { engineHomePath }
        val liveLoop = OverlayControlBus.state.value.stepLoopEnabled
        OverlayControlBus.updateStep(OverlayHudPhase.OBSERVING, text.take(36), recordHistory = true)

        hudJob = viewModelScope.launch {
            try {
                if (!liveLoop) {
                    val (sid, isFreshSession) = ensureFastHudSession(cwd)
                    val snap = withContext(Dispatchers.IO) {
                        ArtemisAccessibilityService.instance?.captureUiTree()
                    }
                    val liveScreen = snap?.let {
                        formatCompactUiTreeForPrompt(
                            foregroundPackage = it.foregroundPackage,
                            nodes = it.nodes,
                            maxNodes = 60,
                            keyboardOpen = it.keyboardOpen
                        )
                    }
                    val memoryBlock = if (isFreshSession) {
                        HudMemoryStore.formatMemoryForPrompt(snap?.foregroundPackage.orEmpty())
                    } else {
                        ""
                    }
                    val attachedShot = if (snap != null &&
                        snap.nodes.size <= 5 &&
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                    ) {
                        withContext(Dispatchers.IO) {
                            val (shot, _) = ArtemisAccessibilityService.instance?.captureScreenshot(
                                annotateSom = false,
                                nodes = snap.nodes,
                                maxWidth = 540,
                                quality = 65
                            ) ?: (null to null)
                            if (shot != null) {
                                HudMemoryStore.recordScreenshot()
                            }
                            shot
                        }
                    } else {
                        null
                    }

                    val fullPrompt = buildString {
                        if (memoryBlock.isNotBlank()) {
                            append(memoryBlock).append("\n\n")
                        }
                        if (!liveScreen.isNullOrBlank()) {
                            append(liveScreen).append("\n\n")
                        }
                        append("Command: ").append(text)
                    }

                    hudTurnCount++
                    hudLastUsedMs = System.currentTimeMillis()
                    HudMemoryStore.recordTurn(hudLastUsedMs)
                    acpRequest(
                        method = "session/prompt",
                        params = buildJsonObject {
                            put("sessionId", sid)
                            put("prompt", buildJsonArray {
                                if (attachedShot != null) {
                                    add(buildJsonObject {
                                        put("type", "image")
                                        put("data", attachedShot.base64)
                                        put("mimeType", attachedShot.mimeType)
                                    })
                                }
                                add(buildJsonObject {
                                    put("type", "text")
                                    put("text", fullPrompt)
                                })
                            })
                        },
                        timeoutMs = 120_000L
                    )

                    val finalReply = synchronized(hudResponseBuffer) { hudResponseBuffer.toString().trim() }
                    val caption = finalReply.lineSequence().firstOrNull { it.isNotBlank() }?.take(44) ?: "Done"
                    OverlayControlBus.updateStep(OverlayHudPhase.IDLE, caption, recordHistory = true)
                    if (OverlayControlBus.state.value.voiceRepliesEnabled && finalReply.isNotBlank()) {
                        OverlayControlBus.emitSpeak(finalReply)
                    }
                    return@launch
                }

                // Event-driven Live Step Loop (1 inline-image turn per move, max 20 steps)
                val maxSteps = 20
                var prevFingerprint = ""
                var unchangedCount = 0
                val powerManager = getApplication<Application>().getSystemService(Context.POWER_SERVICE) as? PowerManager
                var completedNormally = false

                for (step in 1..maxSteps) {
                    if (OverlayControlBus.state.value.isPausedByUser) {
                        OverlayControlBus.updateStep(OverlayHudPhase.PAUSED, "Paused", recordHistory = true)
                        completedNormally = true
                        break
                    }
                    if (powerManager?.isInteractive == false) {
                        OverlayControlBus.updateStep(OverlayHudPhase.IDLE, "Screen off — stopped", recordHistory = true)
                        completedNormally = true
                        break
                    }

                    val (sid, isFreshSession) = ensureFastHudSession(cwd)
                    val svc = ArtemisAccessibilityService.instance
                    val snap = withContext(Dispatchers.IO) { svc?.captureUiTree() }
                    val liveScreen = snap?.let {
                        formatCompactUiTreeForPrompt(
                            foregroundPackage = it.foregroundPackage,
                            nodes = it.nodes,
                            maxNodes = 60,
                            keyboardOpen = it.keyboardOpen
                        )
                    }
                    val memoryBlock = if (isFreshSession) {
                        HudMemoryStore.formatMemoryForPrompt(snap?.foregroundPackage.orEmpty())
                    } else {
                        ""
                    }
                    val attachedShot = if (snap != null &&
                        snap.nodes.size <= 30 &&
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                    ) {
                        withContext(Dispatchers.IO) {
                            val (shot, _) = svc?.captureScreenshot(
                                annotateSom = false,
                                nodes = snap.nodes,
                                maxWidth = 540,
                                quality = 60
                            ) ?: (null to null)
                            if (shot != null) {
                                HudMemoryStore.recordScreenshot()
                            }
                            shot
                        }
                    } else {
                        null
                    }

                    val fp = computeFrameFingerprint(
                        screenshotBase64 = attachedShot?.base64,
                        uiTreeSignature = computeUiTreeSignature(
                            nodes = snap?.nodes.orEmpty(),
                            foregroundPackage = snap?.foregroundPackage.orEmpty(),
                            keyboardOpen = snap?.keyboardOpen == true
                        )
                    )
                    if (step > 1 && fp == prevFingerprint) {
                        unchangedCount++
                    } else {
                        unchangedCount = 0
                    }
                    prevFingerprint = fp

                    val stepPrompt = buildString {
                        if (memoryBlock.isNotBlank()) {
                            append(memoryBlock).append("\n\n")
                        }
                        if (!liveScreen.isNullOrBlank()) {
                            append(liveScreen).append("\n\n")
                        }
                        append(
                            AgentPrompts.buildLiveStepInstruction(
                                step = step,
                                maxSteps = maxSteps,
                                goal = text,
                                unchangedStreak = unchangedCount
                            )
                        )
                    }

                    synchronized(hudResponseBuffer) { hudResponseBuffer.setLength(0) }
                    hudTurnCount++
                    hudLastUsedMs = System.currentTimeMillis()
                    HudMemoryStore.recordTurn(hudLastUsedMs)
                    acpRequest(
                        method = "session/prompt",
                        params = buildJsonObject {
                            put("sessionId", sid)
                            put("prompt", buildJsonArray {
                                if (attachedShot != null) {
                                    add(buildJsonObject {
                                        put("type", "image")
                                        put("data", attachedShot.base64)
                                        put("mimeType", attachedShot.mimeType)
                                    })
                                }
                                add(buildJsonObject {
                                    put("type", "text")
                                    put("text", stepPrompt)
                                })
                            })
                        },
                        timeoutMs = 120_000L
                    )

                    val finalReply = synchronized(hudResponseBuffer) { hudResponseBuffer.toString().trim() }
                    val decision = parseLiveStepDirective(finalReply)
                    if (!decision.shouldContinue) {
                        OverlayControlBus.updateStep(
                            OverlayHudPhase.IDLE,
                            decision.summary.take(44),
                            recordHistory = true
                        )
                        if (OverlayControlBus.state.value.voiceRepliesEnabled && decision.summary.isNotBlank()) {
                            OverlayControlBus.emitSpeak(decision.summary)
                        }
                        completedNormally = true
                        break
                    }

                    OverlayControlBus.updateStep(
                        OverlayHudPhase.OBSERVING,
                        "Step $step/$maxSteps · ${decision.summary.take(28)}",
                        recordHistory = true
                    )
                    withContext(Dispatchers.IO) {
                        svc?.waitForUiSettle(timeoutMs = 400L, quietWindowMs = 180L)
                    }
                }

                if (!completedNormally) {
                    OverlayControlBus.updateStep(
                        OverlayHudPhase.IDLE,
                        "Reached $maxSteps steps — say continue",
                        recordHistory = true
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (err: Throwable) {
                OverlayControlBus.updateStep(
                    OverlayHudPhase.ERROR,
                    (err.message ?: "HUD task failed").take(40),
                    recordHistory = true
                )
            } finally {
                hudJob = null
            }
        }
    }

    fun installPlugin(specOrUrl: String) {
        val trimmed = specOrUrl.trim()
        if (trimmed.isEmpty()) return
        if (!isStandaloneActive()) {
            openTerminalWithCommand("agy plugin install \"$trimmed\"")
            return
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(pluginActionTarget = trimmed, pluginStatusMessage = "Installing $trimmed…")
            }
            val res = pluginManager.installPlugin(trimmed)
            val hooksReviewEx = res.exceptionOrNull() as? PluginHooksReviewRequiredException
            val installed = pluginManager.listInstalledPlugins(_uiState.value.workspaceCwd)
            _uiState.update {
                it.copy(
                    pluginActionTarget = null,
                    installedPlugins = installed,
                    pluginStatusMessage = res.fold(
                        onSuccess = { msg -> msg },
                        onFailure = { err -> err.message ?: "Install failed" }
                    )
                )
            }
            if (hooksReviewEx != null) {
                openTerminalWithCommand(hooksReviewEx.command)
                return@launch
            }
            if (res.isSuccess && !_uiState.value.isStreaming && _uiState.value.sessionId != null) {
                runCatching { createNewSession() }
            }
        }
    }

    fun setPluginEnabled(name: String, enabled: Boolean) {
        if (!isStandaloneActive()) return
        val hasHooks = _uiState.value.installedPlugins.firstOrNull { it.name == name }?.hasHooks == true
        viewModelScope.launch {
            _uiState.update { it.copy(pluginActionTarget = name) }
            val res = pluginManager.setPluginEnabled(name, enabled, hasHooks = hasHooks)
            val hooksReviewEx = res.exceptionOrNull() as? PluginHooksReviewRequiredException
            val installed = pluginManager.listInstalledPlugins(_uiState.value.workspaceCwd)
            _uiState.update {
                it.copy(
                    pluginActionTarget = null,
                    installedPlugins = installed,
                    pluginStatusMessage = res.fold(
                        onSuccess = { msg -> msg },
                        onFailure = { err -> err.message ?: "Toggle failed" }
                    )
                )
            }
            if (hooksReviewEx != null) {
                openTerminalWithCommand(hooksReviewEx.command)
            }
        }
    }

    fun uninstallPlugin(name: String) {
        if (!isStandaloneActive()) return
        viewModelScope.launch {
            _uiState.update { it.copy(pluginActionTarget = name) }
            val res = pluginManager.uninstallPlugin(name)
            val installed = pluginManager.listInstalledPlugins(_uiState.value.workspaceCwd)
            _uiState.update {
                it.copy(
                    pluginActionTarget = null,
                    installedPlugins = installed,
                    pluginStatusMessage = res.fold(
                        onSuccess = { msg -> msg },
                        onFailure = { err -> err.message ?: "Uninstall failed" }
                    )
                )
            }
        }
    }

    fun saveRules(isGlobal: Boolean, content: String) {
        if (!isStandaloneActive()) return
        val cwd = _uiState.value.workspaceCwd
        viewModelScope.launch {
            val res = if (isGlobal) pluginManager.writeGlobalRules(content)
            else pluginManager.writeWorkspaceRules(cwd, content)
            _uiState.update {
                it.copy(
                    globalRulesText = if (isGlobal) content else it.globalRulesText,
                    workspaceRulesText = if (!isGlobal) content else it.workspaceRulesText,
                    pluginStatusMessage = if (res.isSuccess) {
                        if (isGlobal) "Saved global rules (~/.gemini/config/GEMINI.md)"
                        else "Saved workspace rules (GEMINI.md)"
                    } else {
                        "Failed to save rules: ${res.exceptionOrNull()?.message}"
                    }
                )
            }
        }
    }

    fun createOrSaveSkill(name: String, content: String, isGlobal: Boolean) {
        if (!isStandaloneActive()) return
        val cwd = _uiState.value.workspaceCwd
        viewModelScope.launch {
            val res = pluginManager.saveSkill(name, content, cwd, isGlobal)
            val skills = pluginManager.listSkills(cwd)
            _uiState.update {
                it.copy(
                    discoveredSkills = skills,
                    pluginStatusMessage = if (res.isSuccess) "Saved skill '$name'"
                    else "Failed to save skill: ${res.exceptionOrNull()?.message}"
                )
            }
        }
    }

    fun updateCliSettingBoolean(key: String, enabled: Boolean) {
        if (!isStandaloneActive()) return
        viewModelScope.launch {
            runCatching {
                val formatted = withContext(Dispatchers.IO) {
                    val file = engineManager.cliSettingsFile
                    file.parentFile?.mkdirs()
                    val obj = if (file.exists()) {
                        runCatching { org.json.JSONObject(file.readText()) }.getOrDefault(org.json.JSONObject())
                    } else {
                        org.json.JSONObject()
                    }
                    obj.put(key, enabled)
                    val out = obj.toString(2) + "\n"
                    file.writeText(out, Charsets.UTF_8)
                    out
                }
                _uiState.update {
                    it.copy(
                        bridgeSettingsJson = formatted,
                        pluginStatusMessage = "Updated $key = $enabled in settings.json"
                    )
                }
            }
        }
    }

    fun clearPluginStatus() {
        _uiState.update { it.copy(pluginStatusMessage = null) }
    }

    fun approveArtifact(artifactId: String, approved: Boolean) {
        _uiState.update { state ->
            state.copy(
                artifacts = state.artifacts.map {
                    if (it.id == artifactId) it.copy(approved = approved) else it
                }
            )
        }
        val label = if (approved) "Approved artifact" else "Requested changes on artifact"
        sendPrompt("$label. Please proceed accordingly.")
        closeSheet()
    }

    fun saveProfile(profile: ConnectionProfile, setActive: Boolean = true) {
        viewModelScope.launch { settingsRepo.saveProfile(profile, setActive) }
    }

    fun deleteProfile(profileId: String) {
        viewModelScope.launch { settingsRepo.deleteProfile(profileId) }
    }

    fun selectProfile(profileId: String) {
        viewModelScope.launch { settingsRepo.setActiveProfile(profileId) }
    }

    fun setAmoledDark(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setAmoledDark(enabled) }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setDynamicColor(enabled) }
    }

    fun setThemeMode(mode: String) {
        viewModelScope.launch { settingsRepo.setThemeMode(mode) }
    }

    fun setDesktopLayoutMode(mode: String) {
        viewModelScope.launch { settingsRepo.setDesktopLayoutMode(mode) }
    }

    fun setNotifyLiveStatus(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setNotifyLiveStatus(enabled)
            syncLiveNotification(force = true)
        }
    }

    fun setNotifyPermissionAndInput(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setNotifyPermissionAndInput(enabled)
            if (!enabled) {
                AgentForegroundService.clearAttention(getApplication())
            }
        }
    }

    fun setNotifyOnDone(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setNotifyOnDone(enabled)
            if (!enabled) {
                AgentForegroundService.clearDone(getApplication())
            }
        }
    }

    fun setNotifyOnlyInBackground(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setNotifyOnlyInBackground(enabled) }
    }

    fun testConnection(profile: ConnectionProfile) {
        if (profile.isStandalone) {
            val arch = engineManager.detectArch()
            val ver = engineManager.installedAgyVersion() ?: "not installed yet"
            val tc = if (engineManager.isToolchainInstalled()) "installed" else "not installed"
            _uiState.update {
                it.copy(connectionTestResult = "Standalone (${arch.abi}): agy=$ver, git/node=$tc")
            }
            return
        }
        _uiState.update { it.copy(connectionTestResult = "Testing ${profile.httpBaseUrl()}…") }
        viewModelScope.launch {
            bridgeApi.getHealth(profile)
                .onSuccess { h ->
                    _uiState.update {
                        it.copy(
                            connectionTestResult =
                                "Connected! agy=${h.agyVersion ?: "not found"}, privilege=${h.privilegeLevel}, host=${h.platform}/${h.arch}"
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(connectionTestResult = "Failed: ${err.message}")
                    }
                }
        }
    }

    fun updateStandaloneAgy() {
        startStandaloneEngine(includeToolchain = false, forceUpdateAgy = true)
    }

    fun startStandaloneEngine(includeToolchain: Boolean = false, forceUpdateAgy: Boolean = false) {
        if (_uiState.value.isBootstrapping) return
        viewModelScope.launch {
            localAcpClient.disconnect()
            val standaloneProfile = _uiState.value.preferences?.profiles
                ?.firstOrNull { it.isStandalone || it.id == "local-standalone" }
                ?: ConnectionProfile(
                    id = "local-standalone",
                    name = "Standalone Engine (Built-in)",
                    host = "127.0.0.1",
                    port = 0,
                    isStandalone = true,
                    defaultCwd = engineManager.homeDir.absolutePath
                )
            settingsRepo.saveProfile(standaloneProfile, setActive = true)

            _uiState.update {
                it.copy(
                    isBootstrapping = true,
                    standaloneProgress = 0.02f,
                    standaloneStatus = "Preparing built-in Antigravity engine (${engineManager.detectArch().abi})…",
                    bootstrapStatus = "Preparing standalone engine…"
                )
            }

            val agyRes = engineManager.installOrUpdateAgy(forceUpdate = forceUpdateAgy) { msg, frac ->
                val scaled = if (includeToolchain) frac * 0.4f else frac
                _uiState.update {
                    it.copy(
                        standaloneProgress = scaled,
                        standaloneStatus = msg,
                        bootstrapStatus = msg
                    )
                }
            }
            if (agyRes.isFailure) {
                val errMsg = agyRes.exceptionOrNull()?.message ?: "Download failed"
                _uiState.update {
                    it.copy(
                        isBootstrapping = false,
                        standaloneProgress = null,
                        standaloneStatus = "Standalone setup failed: $errMsg",
                        bootstrapStatus = "Standalone setup failed: $errMsg"
                    )
                }
                return@launch
            }

            if (includeToolchain && !engineManager.isToolchainInstalled()) {
                val tcRes = engineManager.installPortableToolchain { msg, frac ->
                    _uiState.update {
                        it.copy(
                            standaloneProgress = 0.4f + frac * 0.6f,
                            standaloneStatus = msg,
                            bootstrapStatus = msg
                        )
                    }
                }
                if (tcRes.isFailure) {
                    val errMsg = tcRes.exceptionOrNull()?.message ?: "Toolchain install failed"
                    _uiState.update {
                        it.copy(
                            standaloneStatus = "agy ready, toolchain note: $errMsg",
                            bootstrapStatus = "agy ready, toolchain note: $errMsg"
                        )
                    }
                }
            }

            val savedKey = _uiState.value.preferences?.geminiApiKey.orEmpty()
            if (savedKey.isNotBlank()) {
                engineManager.setModelProviderGemini(true)
                localAcpClient.setEnvOverrides(mapOf("GEMINI_API_KEY" to savedKey))
            }

            refreshStandaloneStatus()
            val priv = engineManager.detectPrivilegeLevel()
            val arch = engineManager.detectArch()
            val needsAuth = !engineManager.isSignedIn()
            _uiState.update {
                it.copy(
                    isBootstrapping = false,
                    standaloneProgress = null,
                    health = HealthResponse(
                        ok = true,
                        bridgeVersion = "standalone",
                        agyVersion = engineManager.installedAgyVersion(),
                        platform = "android",
                        arch = arch.abi,
                        isTermux = false,
                        privilegeLevel = priv,
                        defaultWorkspace = engineManager.homeDir.absolutePath
                    ),
                    standaloneStatus = "Standalone engine online (${arch.abi}, privilege=$priv)",
                    bootstrapStatus = "Standalone engine online (${arch.abi}, privilege=$priv)",
                    statusBanner = null,
                    authRequired = needsAuth,
                    activeSheet = if (needsAuth && it.activeSheet == ActiveSheet.NONE) ActiveSheet.AUTH else it.activeSheet
                )
            }
            val activeProj = _uiState.value.preferences?.activeProject
            val startCwd = activeProj?.rootDir?.takeIf { it.isNotBlank() }
                ?: engineManager.homeDir.absolutePath
            localAcpClient.start(startCwd, activeProj?.extraDirs.orEmpty())
        }
    }

    fun installStandaloneToolchain() {
        if (_uiState.value.isBootstrapping) return
        viewModelScope.launch {
            localAcpClient.disconnect()
            _uiState.update {
                it.copy(
                    isBootstrapping = true,
                    standaloneProgress = 0.02f,
                    standaloneStatus = "Installing portable Linux + git + node/npm (${engineManager.detectArch().abi})…",
                    bootstrapStatus = "Installing portable Linux toolchain…"
                )
            }
            val tcRes = engineManager.installPortableToolchain { msg, frac ->
                _uiState.update {
                    it.copy(
                        standaloneProgress = frac,
                        standaloneStatus = msg,
                        bootstrapStatus = msg
                    )
                }
            }
            refreshStandaloneStatus()
            _uiState.update {
                it.copy(
                    isBootstrapping = false,
                    standaloneProgress = null,
                    standaloneStatus = if (tcRes.isSuccess) {
                        "Portable Linux toolchain (bash, git, node, npm) ready!"
                    } else {
                        "Toolchain failed: ${tcRes.exceptionOrNull()?.message}"
                    },
                    bootstrapStatus = if (tcRes.isSuccess) {
                        "Portable Linux toolchain ready!"
                    } else {
                        "Toolchain failed: ${tcRes.exceptionOrNull()?.message}"
                    }
                )
            }
            if (isStandaloneActive() && engineManager.isAgyInstalled()) {
                localAcpClient.start(_uiState.value.workspaceCwd, _uiState.value.extraDirs)
            }
        }
    }

    fun installAndroidBuildSdk() {
        if (_uiState.value.isBootstrapping) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isBootstrapping = true,
                    standaloneProgress = 0f,
                    standaloneStatus = "Installing OpenJDK 17 + Android SDK…",
                    bootstrapStatus = "Installing OpenJDK 17 + Android SDK…"
                )
            }
            val res = engineManager.installAndroidBuildSdk { status, prog ->
                _uiState.update {
                    it.copy(
                        standaloneStatus = status,
                        standaloneProgress = prog,
                        bootstrapStatus = status
                    )
                }
            }
            _uiState.update {
                it.copy(
                    isBootstrapping = false,
                    standaloneToolchainInstalled = engineManager.isToolchainInstalled(),
                    standaloneAndroidSdkInstalled = engineManager.isAndroidSdkInstalled(),
                    standaloneProgress = if (res.isSuccess) 1f else null,
                    standaloneStatus = if (res.isSuccess) {
                        "Android Build SDK (JDK 17 + API 35 + aapt2) ready!"
                    } else {
                        "Android SDK install failed: ${res.exceptionOrNull()?.message}"
                    },
                    bootstrapStatus = if (res.isSuccess) {
                        "Android Build SDK ready!"
                    } else {
                        "Android SDK install failed: ${res.exceptionOrNull()?.message}"
                    }
                )
            }
            if (res.isSuccess && isStandaloneActive() && engineManager.isAgyInstalled()) {
                localAcpClient.start(_uiState.value.workspaceCwd, _uiState.value.extraDirs)
            }
        }
    }

    private fun handleSessionUpdate(event: AcpSessionEvent) {
        if (hudSessionId != null && event.sessionId == hudSessionId) {
            when (event) {
                is AcpSessionEvent.AgentMessageChunk -> {
                    synchronized(hudResponseBuffer) {
                        hudResponseBuffer.append(event.text)
                    }
                }
                is AcpSessionEvent.ToolCallEvent -> {
                    if (event.status == "in_progress" || event.status == "pending") {
                        val cleanTitle = event.title
                            .replace("android_", "")
                            .replace('_', ' ')
                            .take(30)
                        if (cleanTitle.isNotBlank()) {
                            OverlayControlBus.updateStep(
                                phase = OverlayHudPhase.ACTING,
                                caption = cleanTitle,
                                recordHistory = false
                            )
                        }
                    }
                }
                else -> Unit
            }
            return
        }
        if (btwSessionId != null && event.sessionId == btwSessionId) {
            if (event is AcpSessionEvent.AgentMessageChunk) {
                val targetId = activeBtwAgentMessageId
                _uiState.update { state ->
                    val idx = if (targetId != null) {
                        state.btwMessages.indexOfFirst { it.id == targetId }
                    } else {
                        state.btwMessages.indexOfLast { it.role == MessageRole.AGENT }
                    }
                    if (idx < 0) return@update state
                    val updated = state.btwMessages.toMutableList()
                    val current = updated[idx]
                    updated[idx] = current.copy(text = current.text + event.text)
                    state.copy(btwMessages = updated)
                }
            }
            return
        }
        val currentSessionId = _uiState.value.sessionId
        val expectedSessionId = loadingSessionId ?: currentSessionId
        if (!expectedSessionId.isNullOrBlank() && event.sessionId.isNotBlank() && event.sessionId != expectedSessionId) {
            if (liveSessions.containsKey(event.sessionId)) {
                applyBackgroundSessionUpdate(event.sessionId, event)
            }
            return
        }
        when (event) {
            is AcpSessionEvent.UserMessageChunk -> {
                val prevAgentId = activeAgentMessageId
                activeAgentMessageId = null
                val targetUserId = activeUserMessageId ?: ChatMessageUi(role = MessageRole.USER, text = event.text).also {
                    activeUserMessageId = it.id
                    _uiState.update { state ->
                        val settled = if (prevAgentId != null) {
                            state.messages.map { m -> if (m.id == prevAgentId) m.copy(isStreaming = false) else m }
                        } else {
                            state.messages
                        }
                        state.copy(messages = settled + it, isStreaming = false)
                    }
                    return
                }
                _uiState.update { state ->
                    val settled = if (prevAgentId != null) {
                        state.messages.map { m -> if (m.id == prevAgentId) m.copy(isStreaming = false) else m }
                    } else {
                        state.messages
                    }
                    state.copy(
                        messages = settled.map { msg ->
                            if (msg.id == targetUserId) msg.copy(text = msg.text + event.text) else msg
                        },
                        isStreaming = false
                    )
                }
            }
            is AcpSessionEvent.AgentMessageChunk -> {
                if (!acceptingStreamUpdates && loadingSessionId == null) return
                activeUserMessageId = null
                updateActiveAgentMessage { msg ->
                    val newText = msg.text + event.text
                    msg.copy(text = newText, isStreaming = loadingSessionId == null)
                }
                if (loadingSessionId == null) {
                    currentStreamPhase = AgentStreamPhase.RESPONDING
                    syncLiveNotification()
                    maybeCaptureArtifact()
                }
            }
            is AcpSessionEvent.AgentThoughtChunk -> {
                if (!acceptingStreamUpdates && loadingSessionId == null) return
                activeUserMessageId = null
                updateActiveAgentMessage { msg ->
                    msg.copy(thinking = msg.thinking + event.text, isStreaming = loadingSessionId == null)
                }
                if (loadingSessionId == null) {
                    currentStreamPhase = AgentStreamPhase.THINKING
                    syncLiveNotification()
                }
            }
            is AcpSessionEvent.ToolCallEvent -> {
                if (!acceptingStreamUpdates && loadingSessionId == null) return
                activeUserMessageId = null
                updateActiveAgentMessage { msg ->
                    val updatedList = msg.toolCalls.toMutableList()
                    val idx = updatedList.indexOfFirst { it.toolCallId == event.toolCallId }
                    val newTool = ToolCallUi(
                        toolCallId = event.toolCallId,
                        title = event.title,
                        kind = event.kind,
                        status = event.status,
                        textOutput = event.textOutput,
                        diffPath = event.diffPath,
                        diffOld = event.diffOld,
                        diffNew = event.diffNew,
                        imageBase64 = event.imageBase64
                    )
                    if (idx >= 0) {
                        val prev = updatedList[idx]
                        updatedList[idx] = newTool.copy(
                            title = newTool.title.ifBlank { prev.title },
                            textOutput = newTool.textOutput.ifBlank { prev.textOutput },
                            imageBase64 = newTool.imageBase64 ?: prev.imageBase64,
                            diffPath = newTool.diffPath ?: prev.diffPath,
                            diffOld = newTool.diffOld ?: prev.diffOld,
                            diffNew = newTool.diffNew ?: prev.diffNew
                        )
                    } else {
                        updatedList.add(newTool)
                    }
                    msg.copy(toolCalls = updatedList, isStreaming = loadingSessionId == null)
                }
                if (loadingSessionId == null) {
                    currentStreamPhase = if (event.status.lowercase() !in terminalTaskStatuses) {
                        AgentStreamPhase.TOOL
                    } else {
                        AgentStreamPhase.THINKING
                    }
                    syncLiveNotification(force = true)
                }
            }
            is AcpSessionEvent.PlanUpdate -> {
                if (!acceptingStreamUpdates && loadingSessionId == null) return
                activeUserMessageId = null
                updateActiveAgentMessage { msg ->
                    msg.copy(planSteps = event.entries, isStreaming = loadingSessionId == null)
                }
                if (loadingSessionId == null) {
                    syncLiveNotification()
                }
            }
            is AcpSessionEvent.SubagentUpdate -> {
                val allowActive = acceptingStreamUpdates || loadingSessionId != null
                _uiState.update { state ->
                    val merged = state.activeSubagents.toMutableList()
                    event.subagents.forEach { incoming ->
                        val isTerminal = incoming.status.lowercase() in terminalTaskStatuses
                        if (!allowActive && !isTerminal) return@forEach
                        val idx = merged.indexOfFirst { it.id == incoming.id }
                        if (idx >= 0) {
                            val existing = merged[idx]
                            merged[idx] = existing.copy(
                                name = incoming.name.ifBlank { existing.name },
                                role = incoming.role.ifBlank { existing.role },
                                status = incoming.status.ifBlank { existing.status }
                            )
                        } else if (allowActive) {
                            merged.add(incoming)
                        }
                    }
                    state.copy(activeSubagents = merged)
                }
                if (loadingSessionId == null) {
                    syncLiveNotification(force = true)
                }
            }
            is AcpSessionEvent.ModeUpdate -> {
                _uiState.update { state ->
                    state.copy(
                        configOptions = state.configOptions.map { opt ->
                            if (opt.category == "mode" || opt.id == "mode") {
                                opt.copy(currentValue = event.modeId)
                            } else opt
                        }
                    )
                }
            }
            is AcpSessionEvent.ConfigOptionsUpdate -> {
                _uiState.update { it.copy(configOptions = event.configOptions) }
            }
            is AcpSessionEvent.AvailableCommandsUpdate -> {
                val mapped = event.commands.map { c ->
                    val slashName = if (c.name.startsWith("/")) c.name else "/${c.name}"
                    SlashCommandSpec(
                        command = slashName,
                        category = "Agent",
                        description = c.description,
                        target = SlashCommandTarget.AGENT_PROMPT
                    )
                }
                _uiState.update { it.copy(dynamicSlashCommands = mapped) }
            }
            is AcpSessionEvent.UsageUpdate -> {
                _uiState.update {
                    it.copy(usedTokens = event.usedTokens, maxTokens = event.maxTokens)
                }
            }
        }
    }

    private fun applyBackgroundSessionUpdate(sid: String, event: AcpSessionEvent) {
        val existing = liveSessions[sid] ?: return
        var shouldPublish = false
        val updated: LiveChatSession = when (event) {
            is AcpSessionEvent.AgentMessageChunk -> {
                if (!existing.acceptingStreamUpdates) return
                val targetId = existing.activeAgentMessageId
                val (msgs, agentId) = if (targetId == null) {
                    val created = ChatMessageUi(role = MessageRole.AGENT, text = event.text, isStreaming = true)
                    shouldPublish = true
                    (existing.messages + created) to created.id
                } else {
                    existing.messages.map { m ->
                        if (m.id == targetId) m.copy(text = m.text + event.text, isStreaming = true) else m
                    } to targetId
                }
                existing.copy(
                    messages = msgs,
                    activeAgentMessageId = agentId,
                    isStreaming = true,
                    hasUnreadUpdate = true,
                    updatedAtMs = System.currentTimeMillis(),
                    streamPhase = AgentStreamPhase.RESPONDING
                )
            }
            is AcpSessionEvent.AgentThoughtChunk -> {
                if (!existing.acceptingStreamUpdates) return
                val targetId = existing.activeAgentMessageId
                val (msgs, agentId) = if (targetId == null) {
                    val created = ChatMessageUi(role = MessageRole.AGENT, thinking = event.text, isStreaming = true)
                    (existing.messages + created) to created.id
                } else {
                    existing.messages.map { m ->
                        if (m.id == targetId) m.copy(thinking = m.thinking + event.text, isStreaming = true) else m
                    } to targetId
                }
                existing.copy(
                    messages = msgs,
                    activeAgentMessageId = agentId,
                    isStreaming = true,
                    streamPhase = AgentStreamPhase.THINKING
                )
            }
            is AcpSessionEvent.ToolCallEvent -> {
                if (!existing.acceptingStreamUpdates) return
                shouldPublish = true
                val newTool = ToolCallUi(
                    toolCallId = event.toolCallId,
                    title = event.title,
                    kind = event.kind,
                    status = event.status,
                    textOutput = event.textOutput,
                    diffPath = event.diffPath,
                    diffOld = event.diffOld,
                    diffNew = event.diffNew,
                    imageBase64 = event.imageBase64
                )
                val targetId = existing.activeAgentMessageId
                val (msgs, agentId) = if (targetId == null) {
                    val created = ChatMessageUi(role = MessageRole.AGENT, toolCalls = listOf(newTool), isStreaming = true)
                    (existing.messages + created) to created.id
                } else {
                    existing.messages.map { m ->
                        if (m.id != targetId) m
                        else {
                            val list = m.toolCalls.toMutableList()
                            val idx = list.indexOfFirst { it.toolCallId == event.toolCallId }
                            if (idx >= 0) {
                                val prev = list[idx]
                                list[idx] = newTool.copy(
                                    title = newTool.title.ifBlank { prev.title },
                                    textOutput = newTool.textOutput.ifBlank { prev.textOutput },
                                    imageBase64 = newTool.imageBase64 ?: prev.imageBase64,
                                    diffPath = newTool.diffPath ?: prev.diffPath,
                                    diffOld = newTool.diffOld ?: prev.diffOld,
                                    diffNew = newTool.diffNew ?: prev.diffNew
                                )
                            } else {
                                list.add(newTool)
                            }
                            m.copy(toolCalls = list, isStreaming = true)
                        }
                    } to targetId
                }
                existing.copy(
                    messages = msgs,
                    activeAgentMessageId = agentId,
                    isStreaming = true,
                    hasUnreadUpdate = true,
                    updatedAtMs = System.currentTimeMillis(),
                    streamPhase = if (event.status.lowercase() !in terminalTaskStatuses) {
                        AgentStreamPhase.TOOL
                    } else {
                        AgentStreamPhase.THINKING
                    }
                )
            }
            is AcpSessionEvent.PlanUpdate -> {
                if (!existing.acceptingStreamUpdates) return
                val targetId = existing.activeAgentMessageId ?: return
                val msgs = existing.messages.map { m ->
                    if (m.id == targetId) m.copy(planSteps = event.entries, isStreaming = true) else m
                }
                existing.copy(messages = msgs, isStreaming = true)
            }
            is AcpSessionEvent.SubagentUpdate -> {
                shouldPublish = true
                val merged = existing.activeSubagents.toMutableList()
                event.subagents.forEach { incoming ->
                    val isTerminal = incoming.status.lowercase() in terminalTaskStatuses
                    if (!existing.acceptingStreamUpdates && !isTerminal) return@forEach
                    val idx = merged.indexOfFirst { it.id == incoming.id }
                    if (idx >= 0) {
                        val prev = merged[idx]
                        merged[idx] = prev.copy(
                            name = incoming.name.ifBlank { prev.name },
                            role = incoming.role.ifBlank { prev.role },
                            status = incoming.status.ifBlank { prev.status }
                        )
                    } else if (existing.acceptingStreamUpdates) {
                        merged.add(incoming)
                    }
                }
                existing.copy(activeSubagents = merged)
            }
            is AcpSessionEvent.ModeUpdate -> existing.copy(
                configOptions = existing.configOptions.map { opt ->
                    if (opt.category == "mode" || opt.id == "mode") opt.copy(currentValue = event.modeId) else opt
                }
            )
            is AcpSessionEvent.ConfigOptionsUpdate -> existing.copy(configOptions = event.configOptions)
            is AcpSessionEvent.UsageUpdate -> existing.copy(usedTokens = event.usedTokens, maxTokens = event.maxTokens)
            else -> return
        }
        liveSessions[sid] = updated
        if (shouldPublish) publishActiveChatTabs()
        if (event is AcpSessionEvent.ToolCallEvent ||
            event is AcpSessionEvent.SubagentUpdate ||
            event is AcpSessionEvent.AgentThoughtChunk ||
            event is AcpSessionEvent.AgentMessageChunk
        ) {
            syncLiveNotification(force = event is AcpSessionEvent.ToolCallEvent || event is AcpSessionEvent.SubagentUpdate)
        }
    }

    private fun updateActiveAgentMessage(transform: (ChatMessageUi) -> ChatMessageUi) {
        val existingId = activeAgentMessageId
        if (existingId == null) {
            val created = transform(ChatMessageUi(role = MessageRole.AGENT, isStreaming = loadingSessionId == null))
            activeAgentMessageId = created.id
            _uiState.update { state ->
                state.copy(messages = state.messages + created, isStreaming = loadingSessionId == null)
            }
        } else {
            _uiState.update { state ->
                state.copy(
                    messages = state.messages.map { msg ->
                        if (msg.id == existingId) transform(msg) else msg
                    }
                )
            }
        }
    }

    private fun maybeCaptureArtifact() {
        val targetId = activeAgentMessageId ?: return
        val activeMsg = _uiState.value.messages.firstOrNull { it.id == targetId } ?: return
        if (activeMsg.text.contains("## Implementation Plan") || activeMsg.text.contains("# Walkthrough")) {
            val title = if (activeMsg.text.contains("# Walkthrough")) "Walkthrough" else "Implementation Plan"
            _uiState.update { state ->
                val existing = state.artifacts.firstOrNull { it.id == targetId }
                val updatedArtifacts = if (existing != null) {
                    state.artifacts.map {
                        if (it.id == targetId) it.copy(title = title, markdown = activeMsg.text) else it
                    }
                } else {
                    state.artifacts + ArtifactUi(id = targetId, title = title, markdown = activeMsg.text)
                }
                state.copy(artifacts = updatedArtifacts, selectedArtifactId = targetId)
            }
        }
    }

    private fun settleTurnState(
        finalTaskStatus: String,
        popNextQueued: Boolean = false,
        errorText: String? = null
    ) {
        val targetId = activeAgentMessageId
        activeAgentMessageId = null
        _uiState.update { state ->
            state.copy(
                isStreaming = false,
                queuedMessages = if (popNextQueued && state.queuedMessages.isNotEmpty()) {
                    state.queuedMessages.drop(1)
                } else {
                    state.queuedMessages
                },
                activeSubagents = state.activeSubagents.map { agent ->
                    if (agent.status.lowercase() !in terminalTaskStatuses) {
                        agent.copy(status = finalTaskStatus)
                    } else {
                        agent
                    }
                },
                messages = state.messages.map { msg ->
                    val settledTools = msg.toolCalls.map { tool ->
                        if (tool.status.lowercase() !in terminalTaskStatuses) {
                            tool.copy(status = finalTaskStatus)
                        } else {
                            tool
                        }
                    }
                    when {
                        msg.id == targetId && errorText != null -> msg.copy(
                            text = (msg.text + "\n\n**Error:** $errorText").trim(),
                            isStreaming = false,
                            toolCalls = settledTools
                        )
                        msg.id == targetId || msg.isStreaming || settledTools != msg.toolCalls -> msg.copy(
                            isStreaming = false,
                            toolCalls = settledTools
                        )
                        else -> msg
                    }
                }
            )
        }
    }

    private fun finalizeAgentTurn() {
        acceptingStreamUpdates = false
        currentStreamPhase = AgentStreamPhase.IDLE
        activePromptJob = null
        val finishedSessionId = _uiState.value.sessionId
        val nextQueued = _uiState.value.queuedMessages.firstOrNull()
        settleTurnState(finalTaskStatus = "completed", popNextQueued = nextQueued != null)
        snapshotCurrentForegroundSession()
        publishActiveChatTabs()
        refreshDiff()
        refreshQuota()
        if (nextQueued != null) {
            sendPrompt(overridePrompt = nextQueued.text, overrideAttachments = nextQueued.attachments)
        } else {
            val replySnippet = extractReplySnippet(_uiState.value.messages)
            if (OverlayControlBus.state.value.visible) {
                OverlayControlBus.updateStep(
                    phase = OverlayHudPhase.IDLE,
                    caption = replySnippet.take(40).ifBlank { "Done" },
                    recordHistory = true
                )
                if (OverlayControlBus.state.value.voiceRepliesEnabled && !isAppInForeground) {
                    OverlayControlBus.emitSpeak(replySnippet)
                }
            }
            syncLiveNotification(force = true)
            if (shouldNotifyDone()) {
                val state = _uiState.value
                val chatTitle = deriveSessionTitle(
                    state.messages,
                    state.savedSessions.firstOrNull { it.id == finishedSessionId }?.title
                )
                AgentForegroundService.notifyDone(
                    context = getApplication(),
                    title = "Done · $chatTitle",
                    detail = extractReplySnippet(state.messages),
                    isError = false,
                    silent = isAppInForeground,
                    sessionId = finishedSessionId
                )
            }
        }
    }

    private fun appendAgentError(errorText: String) {
        acceptingStreamUpdates = false
        currentStreamPhase = AgentStreamPhase.IDLE
        activePromptJob = null
        val finishedSessionId = _uiState.value.sessionId
        settleTurnState(finalTaskStatus = "failed", errorText = errorText)
        snapshotCurrentForegroundSession()
        publishActiveChatTabs()
        if (OverlayControlBus.state.value.visible) {
            OverlayControlBus.updateStep(
                phase = OverlayHudPhase.ERROR,
                caption = errorText.take(40).ifBlank { "Error" },
                recordHistory = true
            )
        }
        syncLiveNotification(force = true)
        if (shouldNotifyDone()) {
            val state = _uiState.value
            val chatTitle = deriveSessionTitle(
                state.messages,
                state.savedSessions.firstOrNull { it.id == finishedSessionId }?.title
            )
            AgentForegroundService.notifyDone(
                context = getApplication(),
                title = "Task failed · $chatTitle",
                detail = errorText.take(180),
                isError = true,
                silent = isAppInForeground,
                sessionId = finishedSessionId
            )
        }
    }

    override fun onCleared() {
        super.onCleared()
        btwJob?.cancel()
        hudJob?.cancel()
        sessionCreateJob?.cancel()
        clearAllLiveSessions(sendCancel = false)
        AgentForegroundService.clearAttention(getApplication())
        AgentForegroundService.stop(getApplication())
        loginRunner.cancel()
        runCatching {
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
            Shizuku.removeBinderReceivedListener(shizukuBinderListener)
        }
        ptyClient.close()
        acpClient.close()
        localAcpClient.close()
    }
}
