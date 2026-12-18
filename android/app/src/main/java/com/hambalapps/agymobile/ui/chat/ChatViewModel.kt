package com.hambalapps.agymobile.ui.chat

import android.app.Application
import android.content.pm.PackageManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hambalapps.agymobile.data.acp.AcpAuthMethod
import com.hambalapps.agymobile.data.acp.AcpClientEvent
import com.hambalapps.agymobile.data.acp.AcpElicitationRequest
import com.hambalapps.agymobile.data.acp.AcpParser
import com.hambalapps.agymobile.data.acp.AcpPermissionRequest
import com.hambalapps.agymobile.data.acp.AcpRpcException
import com.hambalapps.agymobile.data.acp.AcpSessionEvent
import com.hambalapps.agymobile.data.acp.AcpWebSocketClient
import com.hambalapps.agymobile.data.acp.BridgeApiClient
import com.hambalapps.agymobile.data.acp.HealthResponse
import com.hambalapps.agymobile.data.acp.PtyWebSocketClient
import com.hambalapps.agymobile.data.engine.AgentForegroundService
import com.hambalapps.agymobile.data.engine.LocalAcpClient
import com.hambalapps.agymobile.data.engine.PluginMarketplaceManager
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
        data object OpenSessionsDrawer : UiEffect
    }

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
    private var btwJob: Job? = null
    private var turnGeneration: Long = 0L
    @Volatile
    private var acceptingStreamUpdates: Boolean = false
    @Volatile
    private var loadingSessionId: String? = null
    @Volatile
    private var btwSessionId: String? = null

    private val terminalTaskStatuses = setOf("completed", "failed", "error", "cancelled", "done")

    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        if (grantResult == PackageManager.PERMISSION_GRANTED) {
            viewModelScope.launch {
                ShizukuBridge.warmUp(getApplication())
                val priv = engineManager.detectPrivilegeLevel()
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
        refreshStandaloneStatus()
        observePreferences()
        observeConnectionState()
        observeAcpEvents()
        viewModelScope.launch {
            loginRunner.state.collect { loginState ->
                _uiState.update { it.copy(googleLoginState = loginState) }
            }
        }
        viewModelScope.launch {
            engineManager.lastBrowserUrl.collect { url ->
                if (!url.isNullOrBlank()) {
                    _uiState.update { it.copy(pendingBrowserUrl = url) }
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
        skipAndroidMcp: Boolean = false
    ): JsonElement = if (isStandaloneActive()) {
        localAcpClient.sendRequest(method, params, timeoutMs, skipAndroidMcp)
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

    private fun settleIfTurnActive() {
        if (_uiState.value.isStreaming || _uiState.value.runningTasks.isNotEmpty() || activePromptJob?.isActive == true) {
            acceptingStreamUpdates = false
            turnGeneration++
            activePromptJob?.cancel()
            activePromptJob = null
            settleTurnState(finalTaskStatus = "failed")
            AgentForegroundService.stop(getApplication())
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
                val curSid = _uiState.value.sessionId
                if (reqSid.isNotEmpty() && curSid != null && reqSid != curSid) return
                val policy = _uiState.value.preferences?.permissionPolicy ?: "request_review"
                val kindLower = event.request.kind.lowercase()
                val autoOptionId = event.request.options.firstOrNull {
                    it.kind == "allow_always" || it.kind == "allow_once" || !it.kind.startsWith("reject")
                }?.optionId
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
                }
            }
            is AcpClientEvent.ElicitationRequested -> {
                val reqSid = event.request.sessionId
                if (btwSessionId != null && reqSid == btwSessionId) {
                    acpElicitationReply(event.request.rpcId, "decline", emptyMap())
                    return
                }
                val curSid = _uiState.value.sessionId
                if (reqSid.isNotEmpty() && curSid != null && reqSid != curSid) return
                _uiState.update {
                    it.copy(elicitationQueue = it.elicitationQueue + event.request)
                }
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
        _uiState.update { it.copy(statusBanner = null, workspaceCwd = profile.defaultCwd.ifBlank { engineManager.homeDir.absolutePath }) }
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
                createNewSession()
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
            _uiState.update { it.copy(composerText = "/btw ") }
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
                    askBtwSideQuestion(arg)
                }
            }
        }
    }

    fun dismissBtwSideNote() {
        btwJob?.cancel()
        btwJob = null
        val sid = btwSessionId
        btwSessionId = null
        if (sid != null) {
            acpNotify(
                method = "session/cancel",
                params = buildJsonObject { put("sessionId", sid) }
            )
        }
        _uiState.update { it.copy(btwSideNote = null) }
    }

    private fun askBtwSideQuestion(question: String) {
        btwJob?.cancel()
        val prevSid = btwSessionId
        btwSessionId = null
        if (prevSid != null) {
            acpNotify(
                method = "session/cancel",
                params = buildJsonObject { put("sessionId", prevSid) }
            )
        }
        _uiState.update {
            it.copy(btwSideNote = BtwSideNoteUi(question = question, isLoading = true))
        }
        if (_uiState.value.connectionState != BridgeConnectionState.CONNECTED) {
            _uiState.update {
                it.copy(
                    btwSideNote = BtwSideNoteUi(
                        question = question,
                        isLoading = false,
                        error = "Connect to the engine first to use /btw."
                    )
                )
            }
            return
        }
        val cwd = _uiState.value.workspaceCwd.ifBlank { engineHomePath }
        val contextSnippet = _uiState.value.messages
            .takeLast(6)
            .joinToString("\n") { m ->
                val role = if (m.role == MessageRole.USER) "User" else "Assistant"
                "$role: ${m.text.take(500)}"
            }
        val fullPrompt = buildString {
            if (contextSnippet.isNotBlank()) {
                appendLine("Recent conversation context (read-only):")
                appendLine(contextSnippet)
                appendLine()
            }
            append("Side question: ")
            append(question)
        }
        btwJob = viewModelScope.launch {
            var ephemeralId: String? = null
            try {
                val res = acpRequest(
                    method = "session/new",
                    params = buildJsonObject {
                        put("cwd", cwd)
                        put("mcpServers", JsonArray(emptyList()))
                        put("_meta", buildJsonObject {
                            put("antigravity", buildJsonObject {
                                put("systemPrompt", buildJsonObject {
                                    put(
                                        "append",
                                        "You are answering a quick, read-only /btw side question shown in a compact side-note card. Do NOT call tools, run commands, or modify files. Answer directly and concisely using clean Markdown formatting (headings, bullet lists, inline code, or code fences where helpful)."
                                    )
                                })
                            })
                        })
                    },
                    skipAndroidMcp = true
                )
                val setup = AcpParser.parseSessionSetupResult(res)
                ephemeralId = setup.sessionId.takeIf { it.isNotBlank() }
                    ?: error("Could not start side-question session.")
                btwSessionId = ephemeralId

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
                                        put("sessionId", ephemeralId)
                                        put("modelId", activeModel)
                                    }
                                )
                            } else {
                                acpRequest(
                                    method = "session/set_config_option",
                                    params = buildJsonObject {
                                        put("sessionId", ephemeralId)
                                        put("configId", btwModelOpt.id)
                                        put("value", activeModel)
                                    }
                                )
                            }
                        }
                    }
                }

                acpRequest(
                    method = "session/prompt",
                    params = buildJsonObject {
                        put("sessionId", ephemeralId)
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
                if (btwSessionId == ephemeralId) {
                    _uiState.update { state ->
                        val note = state.btwSideNote ?: return@update state
                        val emptyErr = if (note.answer.isBlank() && note.error.isNullOrBlank()) {
                            "No response received for this side question."
                        } else {
                            note.error
                        }
                        state.copy(
                            btwSideNote = note.copy(
                                isLoading = false,
                                error = emptyErr
                            )
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (err: Throwable) {
                if (ephemeralId == null || btwSessionId == ephemeralId) {
                    _uiState.update { state ->
                        state.copy(
                            btwSideNote = state.btwSideNote?.copy(
                                isLoading = false,
                                error = err.message ?: "Side question failed"
                            )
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
            if (query.isEmpty()) {
                _uiState.update {
                    it.copy(
                        statusBanner = "Usage: /btw <side question>",
                        composerText = if (overridePrompt == null) "/btw " else it.composerText
                    )
                }
                return
            }
            if (overridePrompt == null) {
                _uiState.update { it.copy(composerText = "") }
            }
            askBtwSideQuestion(query)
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
        AgentForegroundService.start(getApplication(), "Running task…")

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

        activePromptJob = viewModelScope.launch {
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
                if (myGen == turnGeneration) {
                    finalizeAgentTurn()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (err: Throwable) {
                if (myGen == turnGeneration) {
                    appendAgentError(err.message ?: "Prompt failed")
                }
            }
        }
    }

    fun cancelTurn() {
        cancelActiveTurnInternal()
    }

    private fun cancelActiveTurnInternal() {
        acceptingStreamUpdates = false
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
        AgentForegroundService.stop(getApplication())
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
    }

    fun removeQueuedMessage(id: String) {
        _uiState.update { state ->
            state.copy(queuedMessages = state.queuedMessages.filterNot { it.id == id })
        }
    }

    fun startFreshChat() {
        if (_uiState.value.isStreaming || activePromptJob?.isActive == true) {
            cancelActiveTurnInternal()
        } else {
            acceptingStreamUpdates = false
            turnGeneration++
            activePromptJob?.cancel()
            activePromptJob = null
            AgentForegroundService.stop(getApplication())
        }
        activeAgentMessageId = null
        activeUserMessageId = null
        _uiState.update {
            it.copy(
                messages = emptyList(),
                queuedMessages = emptyList(),
                activeSubagents = emptyList(),
                isStreaming = false,
                usedTokens = 0,
                statusBanner = null
            )
        }
        viewModelScope.launch {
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

        if (_uiState.value.isStreaming || activePromptJob?.isActive == true) {
            cancelActiveTurnInternal()
        }

        val remaining = currentMsgs.take(cutIndex)
        activeAgentMessageId = null
        activeUserMessageId = null
        _uiState.update { state ->
            state.copy(
                messages = remaining,
                composerText = if (restoredPrompt.isNotBlank()) restoredPrompt else state.composerText,
                isStreaming = false,
                activeSubagents = emptyList(),
                statusBanner = null
            )
        }

        if (_uiState.value.connectionState == BridgeConnectionState.CONNECTED) {
            val priorTranscript = remaining
                .filter { it.role != MessageRole.SYSTEM && it.text.isNotBlank() }
                .takeLast(12)
                .joinToString("\n\n") { m ->
                    val role = if (m.role == MessageRole.USER) "User" else "Assistant"
                    "$role: ${m.text.take(600)}"
                }
            viewModelScope.launch {
                runCatching {
                    createNewSession(priorContext = priorTranscript.takeIf { it.isNotBlank() })
                }
            }
        }
    }

    fun forkConversation() {
        if (_uiState.value.isStreaming || activePromptJob?.isActive == true) {
            cancelActiveTurnInternal()
        }
        val transcript = _uiState.value.messages
            .takeLast(8)
            .joinToString("\n\n") { m ->
                "${if (m.role == MessageRole.USER) "User" else "Assistant"}: ${m.text.take(600)}"
            }
        _uiState.update {
            it.copy(
                messages = listOf(
                    ChatMessageUi(
                        role = MessageRole.SYSTEM,
                        text = "Branched conversation into a new parallel session."
                    )
                ),
                isStreaming = false
            )
        }
        viewModelScope.launch {
            runCatching {
                createNewSession()
                if (transcript.isNotBlank()) {
                    sendPrompt("/compact Continuing in branched thread. Prior context:\n$transcript")
                }
            }
        }
    }

    fun loadSavedSession(sessionId: String) {
        val cwd = _uiState.value.savedSessions
            .firstOrNull { it.id == sessionId }
            ?.cwd
            ?.takeIf { it.isNotBlank() }
            ?: _uiState.value.workspaceCwd
        turnGeneration++
        acceptingStreamUpdates = false
        sessionLoadJob?.cancel()
        activePromptJob?.cancel()
        activePromptJob = null
        activeAgentMessageId = null
        activeUserMessageId = null
        loadingSessionId = sessionId
        AgentForegroundService.stop(getApplication())
        _uiState.update {
            it.copy(
                messages = emptyList(),
                queuedMessages = emptyList(),
                activeSubagents = emptyList(),
                isStreaming = false,
                statusBanner = null
            )
        }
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
                    refreshOrchestratorConfig()
                }.onFailure { err ->
                    activeAgentMessageId = null
                    activeUserMessageId = null
                    _uiState.update {
                        it.copy(
                            isStreaming = false,
                            statusBanner = "Could not load session: ${err.message}"
                        )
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
                    val optId = req.options.firstOrNull {
                        it.kind == "allow_always" || it.kind == "allow_once" || !it.kind.startsWith("reject")
                    }?.optionId
                    acpPermissionReply(req.rpcId, optId)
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
        acceptingStreamUpdates = false
        turnGeneration++
        sessionLoadJob?.cancel()
        activePromptJob?.cancel()
        activePromptJob = null
        val prevSessionId = _uiState.value.sessionId
        if (prevSessionId != null && _uiState.value.isStreaming) {
            acpNotify(
                method = "session/cancel",
                params = buildJsonObject { put("sessionId", prevSessionId) }
            )
        }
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
                usedTokens = 0,
                diffFiles = emptyList(),
                statusBanner = null
            )
        }
        if (isStandaloneActive()) {
            localAcpClient.start(targetCwd, targetExtraDirs)
        } else {
            runCatching { createNewSession(cwdOverride = targetCwd) }
            refreshSessions()
        }
    }

    fun openSheet(sheet: ActiveSheet) {
        if (sheet == ActiveSheet.MODE_MODEL) {
            refreshQuota()
            refreshOrchestratorConfig()
        }
        if (sheet == ActiveSheet.DIFF) refreshDiff()
        if (sheet == ActiveSheet.AGENTS_MCP) refreshConfig()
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
            if (res.isSuccess && !_uiState.value.isStreaming && _uiState.value.sessionId != null) {
                runCatching { createNewSession() }
            }
        }
    }

    fun setPluginEnabled(name: String, enabled: Boolean) {
        if (!isStandaloneActive()) return
        viewModelScope.launch {
            _uiState.update { it.copy(pluginActionTarget = name) }
            val res = pluginManager.setPluginEnabled(name, enabled)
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
        if (btwSessionId != null && event.sessionId == btwSessionId) {
            if (event is AcpSessionEvent.AgentMessageChunk) {
                _uiState.update { state ->
                    val current = state.btwSideNote ?: return@update state
                    state.copy(btwSideNote = current.copy(answer = current.answer + event.text))
                }
            }
            return
        }
        val currentSessionId = _uiState.value.sessionId
        val expectedSessionId = loadingSessionId ?: currentSessionId
        if (!expectedSessionId.isNullOrBlank() && event.sessionId.isNotBlank() && event.sessionId != expectedSessionId) {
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
                if (loadingSessionId == null) maybeCaptureArtifact()
            }
            is AcpSessionEvent.AgentThoughtChunk -> {
                if (!acceptingStreamUpdates && loadingSessionId == null) return
                activeUserMessageId = null
                updateActiveAgentMessage { msg ->
                    msg.copy(thinking = msg.thinking + event.text, isStreaming = loadingSessionId == null)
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
            }
            is AcpSessionEvent.PlanUpdate -> {
                if (!acceptingStreamUpdates && loadingSessionId == null) return
                activeUserMessageId = null
                updateActiveAgentMessage { msg ->
                    msg.copy(planSteps = event.entries, isStreaming = loadingSessionId == null)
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
        activePromptJob = null
        val nextQueued = _uiState.value.queuedMessages.firstOrNull()
        settleTurnState(finalTaskStatus = "completed", popNextQueued = nextQueued != null)
        refreshDiff()
        refreshQuota()
        if (nextQueued != null) {
            sendPrompt(overridePrompt = nextQueued.text, overrideAttachments = nextQueued.attachments)
        } else {
            AgentForegroundService.stop(getApplication())
        }
    }

    private fun appendAgentError(errorText: String) {
        acceptingStreamUpdates = false
        activePromptJob = null
        AgentForegroundService.stop(getApplication())
        settleTurnState(finalTaskStatus = "failed", errorText = errorText)
    }

    override fun onCleared() {
        super.onCleared()
        btwJob?.cancel()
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
