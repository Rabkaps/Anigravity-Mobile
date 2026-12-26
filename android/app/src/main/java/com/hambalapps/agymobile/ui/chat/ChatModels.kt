package com.hambalapps.agymobile.ui.chat

import com.hambalapps.agymobile.data.acp.AcpConfigChoice
import com.hambalapps.agymobile.data.acp.AcpConfigOption
import com.hambalapps.agymobile.data.acp.AcpElicitationRequest
import com.hambalapps.agymobile.data.acp.AcpInitializeResult
import com.hambalapps.agymobile.data.acp.AcpPermissionRequest
import com.hambalapps.agymobile.data.acp.AcpSubagentInfo
import com.hambalapps.agymobile.data.acp.DiffFileEntry
import com.hambalapps.agymobile.data.acp.HealthResponse
import com.hambalapps.agymobile.data.acp.ModelQuotaInfo
import com.hambalapps.agymobile.data.acp.QuotaBucketInfo
import com.hambalapps.agymobile.data.acp.QuotaSummaryResponse
import com.hambalapps.agymobile.data.acp.SessionSummary
import com.hambalapps.agymobile.data.engine.GoogleLoginState
import com.hambalapps.agymobile.data.engine.InstalledPluginInfo
import com.hambalapps.agymobile.data.engine.MarketplaceCatalogItem
import com.hambalapps.agymobile.data.engine.OverlayVoiceOption
import com.hambalapps.agymobile.data.engine.SkillItemInfo
import com.hambalapps.agymobile.data.local.AppPreferences
import com.hambalapps.agymobile.data.local.ConnectionProfile
import com.hambalapps.agymobile.ui.components.BridgeConnectionState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.UUID

enum class MessageRole {
    USER,
    AGENT,
    SYSTEM
}

data class ToolCallUi(
    val toolCallId: String,
    val title: String,
    val kind: String,
    val status: String,
    val textOutput: String = "",
    val diffPath: String? = null,
    val diffOld: String? = null,
    val diffNew: String? = null,
    val imageBase64: String? = null
)

data class ArtifactUi(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val markdown: String,
    val approved: Boolean? = null
)

data class PendingAttachmentUi(
    val id: String = UUID.randomUUID().toString(),
    val displayName: String,
    val mimeType: String,
    val isImage: Boolean,
    val localPath: String? = null,
    val base64Data: String? = null,
    val textContent: String? = null,
    val sizeBytes: Long = 0L
)

data class ChatMessageUi(
    val id: String = UUID.randomUUID().toString(),
    val role: MessageRole,
    val text: String = "",
    val thinking: String = "",
    val toolCalls: List<ToolCallUi> = emptyList(),
    val planSteps: List<String> = emptyList(),
    val attachmentLabels: List<String> = emptyList(),
    val isStreaming: Boolean = false
)

data class QueuedMessageUi(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val attachments: List<PendingAttachmentUi> = emptyList()
)

enum class ActiveSheet {
    NONE,
    AUTH,
    MODE_MODEL,
    DIFF,
    ARTIFACT,
    AGENTS_MCP,
    TERMINAL,
    SETTINGS,
    OVERLAY_HUD,
    ABOUT
}

enum class RightDrawerTab {
    TASKS,
    BTW
}

data class BtwMessageUi(
    val id: String = UUID.randomUUID().toString(),
    val role: MessageRole,
    val text: String = "",
    val isStreaming: Boolean = false,
    val error: String? = null
)

data class ActiveChatTabUi(
    val sessionId: String,
    val title: String,
    val workspaceCwd: String = "",
    val isStreaming: Boolean = false,
    val runningTaskCount: Int = 0,
    val hasUnreadUpdate: Boolean = false,
    val isCurrent: Boolean = false
)

data class OrchestratorConfig(
    val plannerModelId: String = "",
    val executorModelId: String = ""
)

/**
 * Helpers for Antigravity Orchestrator planner/executor selection and per-role thinking efforts
 * (persisted under `"orchestrator": { "planner": ..., "executor": ... }` in CLI `settings.json`).
 */
object OrchestratorModels {
    val EFFORT_LEVELS: List<Pair<String, String>> = listOf(
        "low" to "Low",
        "medium" to "Medium",
        "high" to "High",
        "xhigh" to "Extra",
        "max" to "Max"
    )

    private val EFFORT_SUFFIX_REGEX = Regex("-(low|medium|high|xhigh|max)$", RegexOption.IGNORE_CASE)
    private val settingsJsonParser = Json { ignoreUnknownKeys = true }

    fun isOrchestratorModel(modelId: String): Boolean =
        modelId.contains("orchestrator", ignoreCase = true)

    fun defaultPlannerFamilyFor(orchestratorModelId: String): String = when {
        orchestratorModelId.contains("neon", ignoreCase = true) -> "gemini-4-neon"
        orchestratorModelId.contains("argon", ignoreCase = true) -> "gemini-4-argon"
        else -> "gemini-4-carbon"
    }

    fun defaultExecutorFamily(): String = "gemini-4-hydrogen"

    fun splitModelAndEffort(fullModelId: String): Pair<String, String> {
        val trimmed = fullModelId.trim()
        val match = EFFORT_SUFFIX_REGEX.find(trimmed) ?: return trimmed to "high"
        val family = trimmed.substring(0, match.range.first)
        val effort = match.groupValues[1].lowercase()
        return family to effort
    }

    fun effortsForFamily(baseFamily: String, availableModelIds: List<String>): List<AcpConfigChoice> {
        val matched = EFFORT_LEVELS.mapNotNull { (effort, label) ->
            val targetId = "$baseFamily-$effort"
            if (availableModelIds.any { it.equals(targetId, ignoreCase = true) }) {
                AcpConfigChoice(value = effort, name = label)
            } else {
                null
            }
        }
        if (matched.isNotEmpty()) return matched

        val fallbackKeys = if (
            baseFamily.contains("neon", ignoreCase = true) ||
            baseFamily.contains("hydrogen", ignoreCase = true)
        ) {
            listOf("low", "medium", "high", "xhigh")
        } else {
            listOf("low", "medium", "high")
        }
        return EFFORT_LEVELS
            .filter { (key, _) -> key in fallbackKeys }
            .map { (key, label) -> AcpConfigChoice(value = key, name = label) }
    }

    fun clampEffort(effort: String, choices: List<AcpConfigChoice>): String {
        val normalized = effort.trim().lowercase()
        choices.firstOrNull { it.value.equals(normalized, ignoreCase = true) }?.let { return it.value }
        choices.firstOrNull { it.value.equals("high", ignoreCase = true) }?.let { return it.value }
        return choices.lastOrNull()?.value ?: "high"
    }

    fun executorFamilyChoices(
        availableModelIds: List<String>,
        modelOption: AcpConfigOption?
    ): List<AcpConfigChoice> {
        val nonOrchestratorOptions = modelOption?.options
            ?.filter { !isOrchestratorModel(it.value) }
            .orEmpty()
        if (nonOrchestratorOptions.isNotEmpty()) return nonOrchestratorOptions

        val derived = availableModelIds
            .filter { it.isNotBlank() && !isOrchestratorModel(it) }
            .map { splitModelAndEffort(it).first }
            .distinct()
            .map { family -> AcpConfigChoice(value = family, name = displayNameForFamily(family, modelOption)) }
        if (derived.isNotEmpty()) return derived

        return listOf(
            AcpConfigChoice("gemini-4-hydrogen", "Gemini 4 Hydrogen"),
            AcpConfigChoice("gemini-4-neon", "Gemini 4 Neon"),
            AcpConfigChoice("gemini-4-carbon", "Gemini 4 Carbon"),
            AcpConfigChoice("claude-sonnet-5-5", "Claude Sonnet 5.5")
        )
    }

    fun displayNameForFamily(family: String, modelOption: AcpConfigOption?): String {
        modelOption?.options
            ?.firstOrNull { it.value.equals(family, ignoreCase = true) }
            ?.name
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }

        val clean = splitModelAndEffort(family).first
        if (clean.isBlank()) return "Model"
        return clean.split("-").joinToString(" ") { part ->
            part.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        }
    }

    fun displayLabelForEffort(effort: String): String =
        EFFORT_LEVELS.firstOrNull { it.first.equals(effort, ignoreCase = true) }?.second
            ?: effort.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }

    fun parseOrchestratorConfig(settingsJson: String): OrchestratorConfig {
        if (settingsJson.isBlank()) return OrchestratorConfig()
        val root = runCatching { settingsJsonParser.parseToJsonElement(settingsJson) }
            .getOrNull() as? JsonObject ?: return OrchestratorConfig()
        val orch = root["orchestrator"] as? JsonObject ?: return OrchestratorConfig()
        val planner = (orch["planner"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val executor = (orch["executor"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        return OrchestratorConfig(plannerModelId = planner, executorModelId = executor)
    }
}

data class ChatUiState(
    val preferences: AppPreferences? = null,
    val connectionState: BridgeConnectionState = BridgeConnectionState.DISCONNECTED,
    val health: HealthResponse? = null,
    val initializeResult: AcpInitializeResult? = null,
    val activeSubagents: List<AcpSubagentInfo> = emptyList(),
    val authRequired: Boolean = false,
    val authInProgress: Boolean = false,
    val authError: String? = null,
    val statusBanner: String? = null,
    val pendingBrowserUrl: String? = null,
    val sessionId: String? = null,
    val workspaceCwd: String = "",
    val extraDirs: List<String> = emptyList(),
    val messages: List<ChatMessageUi> = emptyList(),
    val composerText: String = "",
    val pendingAttachments: List<PendingAttachmentUi> = emptyList(),
    val queuedMessages: List<QueuedMessageUi> = emptyList(),
    val isStreaming: Boolean = false,
    val configOptions: List<AcpConfigOption> = emptyList(),
    val usedTokens: Int = 0,
    val maxTokens: Int = 1_000_000,
    val permissionQueue: List<AcpPermissionRequest> = emptyList(),
    val elicitationQueue: List<AcpElicitationRequest> = emptyList(),
    val dynamicSlashCommands: List<SlashCommandSpec> = emptyList(),
    val savedSessions: List<SessionSummary> = emptyList(),
    val diffFiles: List<DiffFileEntry> = emptyList(),
    val artifacts: List<ArtifactUi> = emptyList(),
    val selectedArtifactId: String? = null,
    val bridgeSettingsJson: String = "{}",
    val activeSheet: ActiveSheet = ActiveSheet.NONE,
    val terminalPendingCommand: String? = null,
    val openedTerminalForAuth: Boolean = false,
    val voiceListening: Boolean = false,
    val connectionTestResult: String? = null,
    val isBootstrapping: Boolean = false,
    val bootstrapStatus: String? = null,
    val quotaSummary: QuotaSummaryResponse? = null,
    val isLoadingQuota: Boolean = false,
    val standaloneInstalled: Boolean = false,
    val standaloneToolchainInstalled: Boolean = false,
    val standaloneAndroidSdkInstalled: Boolean = false,
    val standaloneSignedIn: Boolean = false,
    val artemisAccessibilityEnabled: Boolean = false,
    val artemisMcpConnected: Boolean = false,
    val artemisMcpToolCalls: Int = 0,
    val artemisMcpLastTool: String = "",
    val overlayHudVisible: Boolean = false,
    val overlayPausedByUser: Boolean = false,
    val overlayHudCaption: String = "Ready",
    val overlayAnnotationCount: Int = 0,
    val overlaySessionNoteCount: Int = 0,
    val overlaySavedAppMemory: Map<String, List<String>> = emptyMap(),
    val overlayAvailableVoices: List<OverlayVoiceOption> = emptyList(),
    val overlayTtsEngineLabel: String = "",
    val standaloneAgyVersion: String? = null,
    val standaloneProgress: Float? = null,
    val standaloneStatus: String? = null,
    val detectedAbi: String = "",
    val googleLoginState: GoogleLoginState = GoogleLoginState(),
    val marketplaceCatalog: List<MarketplaceCatalogItem> = emptyList(),
    val installedPlugins: List<InstalledPluginInfo> = emptyList(),
    val isLoadingPlugins: Boolean = false,
    val pluginActionTarget: String? = null,
    val pluginStatusMessage: String? = null,
    val globalRulesText: String = "",
    val workspaceRulesText: String = "",
    val discoveredSkills: List<SkillItemInfo> = emptyList(),
    val btwMessages: List<BtwMessageUi> = emptyList(),
    val btwInputText: String = "",
    val btwIsStreaming: Boolean = false,
    val rightDrawerTab: RightDrawerTab = RightDrawerTab.TASKS,
    val activeChatTabs: List<ActiveChatTabUi> = emptyList(),
    val availableModelIds: List<String> = emptyList(),
    val orchestratorConfig: OrchestratorConfig = OrchestratorConfig()
) {
    val activeProfile: ConnectionProfile?
        get() = preferences?.activeProfile

    val modeOption: AcpConfigOption?
        get() = configOptions.firstOrNull { it.category == "mode" || it.id == "mode" }

    val modelOption: AcpConfigOption?
        get() = configOptions.firstOrNull { it.category == "model" || it.id == "model" }

    val thoughtOption: AcpConfigOption?
        get() = configOptions.firstOrNull {
            it.category == "thought_level" ||
                it.id.contains("thought", ignoreCase = true) ||
                it.id.contains("effort", ignoreCase = true)
        }

    val isOrchestratorSelected: Boolean
        get() = modelOption?.currentValue?.let(OrchestratorModels::isOrchestratorModel) == true

    val activeOrchestratorPlannerFamily: String
        get() = orchestratorConfig.plannerModelId
            .takeIf { it.isNotBlank() }
            ?.let { OrchestratorModels.splitModelAndEffort(it).first }
            ?: OrchestratorModels.defaultPlannerFamilyFor(modelOption?.currentValue.orEmpty())

    val activeOrchestratorPlannerEffort: String
        get() {
            val raw = orchestratorConfig.plannerModelId
                .takeIf { it.isNotBlank() }
                ?.let { OrchestratorModels.splitModelAndEffort(it).second }
                ?: "high"
            val choices = OrchestratorModels.effortsForFamily(activeOrchestratorPlannerFamily, availableModelIds)
            return OrchestratorModels.clampEffort(raw, choices)
        }

    val activeOrchestratorExecutorFamily: String
        get() = orchestratorConfig.executorModelId
            .takeIf { it.isNotBlank() }
            ?.let { OrchestratorModels.splitModelAndEffort(it).first }
            ?: OrchestratorModels.defaultExecutorFamily()

    val activeOrchestratorExecutorEffort: String
        get() {
            val raw = orchestratorConfig.executorModelId
                .takeIf { it.isNotBlank() }
                ?.let { OrchestratorModels.splitModelAndEffort(it).second }
                ?: "high"
            val choices = OrchestratorModels.effortsForFamily(activeOrchestratorExecutorFamily, availableModelIds)
            return OrchestratorModels.clampEffort(raw, choices)
        }

    val activeModeLabel: String
        get() = modeOption?.currentDisplayLabel() ?: "default"

    val activeModelLabel: String
        get() = modelOption?.currentDisplayLabel() ?: "connect to load"

    val activeEffortLabel: String
        get() = thoughtOption?.currentDisplayLabel()
            ?: if (isOrchestratorSelected) {
                OrchestratorModels.displayLabelForEffort(activeOrchestratorPlannerEffort)
            } else {
                ""
            }

    val contextUsageRatio: Float
        get() = if (maxTokens <= 0) 0f else (usedTokens.toFloat() / maxTokens.toFloat()).coerceIn(0f, 1f)

    val currentPermission: AcpPermissionRequest?
        get() = permissionQueue.firstOrNull()

    val currentElicitation: AcpElicitationRequest?
        get() = elicitationQueue.firstOrNull()

    val backgroundStreamingCount: Int
        get() = activeChatTabs.count { !it.isCurrent && it.isStreaming }

    val backgroundUnreadCount: Int
        get() = activeChatTabs.count { !it.isCurrent && it.hasUnreadUpdate }

    val runningTasks: List<ToolCallUi>
        get() = messages.flatMap { it.toolCalls }.filter {
            it.status.lowercase() !in TERMINAL_TASK_STATUSES
        }

    val allToolCalls: List<ToolCallUi>
        get() = messages.flatMap { it.toolCalls }

    val latestPlanSteps: List<String>
        get() = messages.lastOrNull { it.planSteps.isNotEmpty() }?.planSteps.orEmpty()

    val activeThinkingText: String
        get() = messages.lastOrNull { it.role == MessageRole.AGENT && it.thinking.isNotBlank() }?.thinking.orEmpty()

    val filteredSessionsForActiveWorkspace: List<SessionSummary>
        get() {
            val activeProj = preferences?.activeProject
            val allProjects = preferences?.projects.orEmpty()
            val hiddenIds = preferences?.hiddenSessionIds ?: emptySet()
            val projectRoots = allProjects
                .map { normalizeWorkspacePath(it.rootDir) }
                .filter { it.isNotBlank() }

            val visibleSessions = savedSessions
                .filter { session ->
                    session.id !in hiddenIds &&
                        !session.title.trim().startsWith("[Live Main Agent Snapshot]")
                }
                .distinctBy { it.id }

            return if (activeProj != null) {
                val activeRoot = normalizeWorkspacePath(activeProj.rootDir)
                if (activeRoot.isBlank()) emptyList()
                else visibleSessions.filter { session ->
                    val scwd = normalizeWorkspacePath(session.cwd)
                    scwd == activeRoot || scwd.startsWith("$activeRoot/")
                }
            } else {
                // General (No project): show sessions not belonging to any saved project's rootDir
                visibleSessions.filter { session ->
                    val scwd = normalizeWorkspacePath(session.cwd)
                    scwd.isBlank() || projectRoots.none { root ->
                        scwd == root || scwd.startsWith("$root/")
                    }
                }
            }
        }

    fun quotaForModelChoice(choiceValue: String, choiceName: String = ""): ModelQuotaInfo? {
        val summary = quotaSummary ?: return null
        val models = summary.models
        if (models.isEmpty() && summary.buckets.isEmpty()) return null

        val lower = choiceValue.lowercase()
        val lowerName = choiceName.lowercase()
        val stripped = lower.replace(EFFORT_SUFFIX_REGEX, "")
        val isGeminiChoice = lower.startsWith("gemini") || lower.contains("orchestrator")
        val isThreePChoice = lower.startsWith("claude") ||
            lower.startsWith("gpt") ||
            lower.startsWith("o1") ||
            lower.startsWith("o3")

        val direct = models[choiceValue]
            ?: models[lower]
            ?: models[stripped]
            ?: (lowerName.takeIf { it.isNotBlank() }?.let { models[it] })
            ?: models.values.firstOrNull { entry ->
                val dn = entry.displayName?.lowercase().orEmpty()
                (dn.isNotBlank() && lowerName.isNotBlank() &&
                    (dn == lowerName || dn.startsWith(lowerName) || lowerName.startsWith(dn))) ||
                    entry.modelId.lowercase().startsWith(stripped)
            }
            ?: when {
                isGeminiChoice -> models["__gemini_pool__"] ?: models.values.firstOrNull {
                    it.modelId.startsWith("gemini-", ignoreCase = true) &&
                        (it.remainingFraction != null || it.weeklyRemainingFraction != null)
                }
                isThreePChoice -> models["__3p_pool__"] ?: models.values.firstOrNull {
                    (it.modelId.startsWith("claude-", ignoreCase = true) ||
                        it.modelId.startsWith("gpt-", ignoreCase = true)) &&
                        (it.remainingFraction != null || it.weeklyRemainingFraction != null)
                }
                else -> null
            }

        val candidateBuckets = findMatchingBuckets(
            buckets = summary.buckets,
            bucketHint = direct?.quotaBucketName,
            choiceName = choiceName,
            isGeminiChoice = isGeminiChoice,
            isThreePChoice = isThreePChoice
        )
        val fiveHBucket = candidateBuckets.firstOrNull { isFiveHourBucket(it) }
            ?: candidateBuckets.firstOrNull { !isWeeklyBucket(it) }
        val weeklyBucket = candidateBuckets.firstOrNull { isWeeklyBucket(it) }

        if (direct != null) {
            return direct.copy(
                remainingFraction = direct.remainingFraction ?: fiveHBucket?.remainingFraction,
                resetTime = direct.resetTime ?: fiveHBucket?.resetTime,
                weeklyRemainingFraction = direct.weeklyRemainingFraction ?: weeklyBucket?.remainingFraction,
                weeklyResetTime = direct.weeklyResetTime ?: weeklyBucket?.resetTime,
                disabled = direct.disabled ||
                    ((fiveHBucket == null || fiveHBucket.disabled) &&
                        (weeklyBucket == null || weeklyBucket.disabled) &&
                        candidateBuckets.isNotEmpty())
            )
        }

        if (candidateBuckets.isEmpty()) return null
        val primary = fiveHBucket ?: weeklyBucket ?: candidateBuckets.first()
        return ModelQuotaInfo(
            modelId = choiceValue,
            displayName = primary.groupName ?: primary.displayName,
            remainingFraction = fiveHBucket?.remainingFraction,
            resetTime = fiveHBucket?.resetTime,
            weeklyRemainingFraction = weeklyBucket?.remainingFraction,
            weeklyResetTime = weeklyBucket?.resetTime,
            quotaBucketName = primary.groupName ?: primary.displayName,
            disabled = candidateBuckets.all { it.disabled }
        )
    }

    private fun isWeeklyBucket(bucket: QuotaBucketInfo): Boolean =
        bucket.window.equals("weekly", ignoreCase = true) ||
            bucket.bucketId.contains("weekly", ignoreCase = true)

    private fun isFiveHourBucket(bucket: QuotaBucketInfo): Boolean =
        bucket.window.equals("5h", ignoreCase = true) ||
            bucket.bucketId.contains("5h", ignoreCase = true)

    private fun findMatchingBuckets(
        buckets: List<QuotaBucketInfo>,
        bucketHint: String?,
        choiceName: String,
        isGeminiChoice: Boolean,
        isThreePChoice: Boolean
    ): List<QuotaBucketInfo> {
        if (!bucketHint.isNullOrBlank()) {
            val byHint = buckets.filter {
                it.groupName.equals(bucketHint, ignoreCase = true) ||
                    it.displayName.equals(bucketHint, ignoreCase = true) ||
                    it.bucketId.equals(bucketHint, ignoreCase = true)
            }
            if (byHint.isNotEmpty()) return byHint
        }
        val cName = choiceName.trim().lowercase()
        if (cName.isNotBlank()) {
            val byName = buckets.filter { b ->
                val bName = b.displayName.lowercase()
                val gName = b.groupName?.lowercase().orEmpty()
                val gDesc = b.groupDescription?.lowercase().orEmpty()
                (bName.isNotBlank() && (cName.contains(bName) || bName.contains(cName))) ||
                    (gName.isNotBlank() && (cName.contains(gName) || gName.contains(cName))) ||
                    (gDesc.isNotBlank() && gDesc.contains(cName))
            }
            if (byName.isNotEmpty()) return byName
        }
        return when {
            isGeminiChoice -> buckets.filter {
                it.bucketId.startsWith("gemini", ignoreCase = true) ||
                    it.groupName.orEmpty().contains("gemini", ignoreCase = true)
            }
            isThreePChoice -> buckets.filter {
                val hint = "${it.bucketId} ${it.groupName.orEmpty()}".lowercase()
                hint.contains("3p") || hint.contains("claude") || hint.contains("gpt")
            }
            else -> emptyList()
        }
    }

    companion object {
        private val TERMINAL_TASK_STATUSES = setOf("completed", "failed", "error", "cancelled", "done")
        private val EFFORT_SUFFIX_REGEX = Regex("-(minimal|low|medium|high|xhigh|max|none|tiered|sonar)$")

        private fun normalizeWorkspacePath(path: String): String =
            path.trim().replace('\\', '/').trimEnd('/')
    }
}
