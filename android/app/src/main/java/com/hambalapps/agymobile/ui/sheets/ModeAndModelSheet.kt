package com.hambalapps.agymobile.ui.sheets

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hambalapps.agymobile.data.acp.AcpConfigOption
import com.hambalapps.agymobile.data.acp.ModelQuotaInfo
import com.hambalapps.agymobile.data.acp.QuotaBucketInfo
import com.hambalapps.agymobile.data.acp.QuotaSummaryResponse
import com.hambalapps.agymobile.ui.chat.OrchestratorConfig
import com.hambalapps.agymobile.ui.chat.OrchestratorModels
import com.hambalapps.agymobile.ui.components.BridgeConnectionState
import com.hambalapps.agymobile.ui.components.ConnectedButtonGroup
import com.hambalapps.agymobile.ui.components.ExpressiveLoadingIndicator
import com.hambalapps.agymobile.ui.theme.M3ExpressiveMotion
import com.hambalapps.agymobile.ui.desktop.AdaptiveSheetContainer
import com.hambalapps.agymobile.ui.theme.M3ExpressiveShape
import java.time.Duration
import java.time.Instant
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModeAndModelSheet(
    configOptions: List<AcpConfigOption>,
    usedTokens: Int,
    maxTokens: Int,
    quotaSummary: QuotaSummaryResponse? = null,
    isLoadingQuota: Boolean = false,
    quotaLookup: (value: String, name: String) -> ModelQuotaInfo? = { _, _ -> null },
    onRefreshQuota: () -> Unit = {},
    permissionPolicy: String = "request_review",
    onSelectPermissionPolicy: (String) -> Unit = {},
    onSetConfigOption: (configId: String, value: String) -> Unit,
    onOpenAuth: () -> Unit,
    onDismiss: () -> Unit,
    isSignedIn: Boolean = false,
    onLogout: () -> Unit = {},
    connectionState: BridgeConnectionState = BridgeConnectionState.DISCONNECTED,
    profileName: String = "Local",
    onOpenSettings: () -> Unit = {},
    availableModelIds: List<String> = emptyList(),
    orchestratorConfig: OrchestratorConfig = OrchestratorConfig(),
    onUpdateOrchestratorConfig: (plannerModelId: String, executorModelId: String) -> Unit = { _, _ -> },
    isDesktop: Boolean = false
) {
    AdaptiveSheetContainer(
        isDesktop = isDesktop,
        onDismiss = onDismiss
    ) {
        ModeAndModelSheetContent(
            configOptions = configOptions,
            usedTokens = usedTokens,
            maxTokens = maxTokens,
            quotaSummary = quotaSummary,
            isLoadingQuota = isLoadingQuota,
            quotaLookup = quotaLookup,
            onRefreshQuota = onRefreshQuota,
            permissionPolicy = permissionPolicy,
            onSelectPermissionPolicy = onSelectPermissionPolicy,
            onSetConfigOption = onSetConfigOption,
            onOpenAuth = onOpenAuth,
            onDismiss = onDismiss,
            isSignedIn = isSignedIn,
            onLogout = onLogout,
            connectionState = connectionState,
            profileName = profileName,
            onOpenSettings = onOpenSettings,
            availableModelIds = availableModelIds,
            orchestratorConfig = orchestratorConfig,
            onUpdateOrchestratorConfig = onUpdateOrchestratorConfig
        )
    }
}

@Composable
internal fun ModeAndModelSheetContent(
    configOptions: List<AcpConfigOption>,
    usedTokens: Int,
    maxTokens: Int,
    quotaSummary: QuotaSummaryResponse? = null,
    isLoadingQuota: Boolean = false,
    quotaLookup: (value: String, name: String) -> ModelQuotaInfo? = { _, _ -> null },
    onRefreshQuota: () -> Unit = {},
    permissionPolicy: String = "request_review",
    onSelectPermissionPolicy: (String) -> Unit = {},
    onSetConfigOption: (configId: String, value: String) -> Unit,
    onOpenAuth: () -> Unit,
    onDismiss: () -> Unit,
    isSignedIn: Boolean = false,
    onLogout: () -> Unit = {},
    connectionState: BridgeConnectionState = BridgeConnectionState.DISCONNECTED,
    profileName: String = "Local",
    onOpenSettings: () -> Unit = {},
    availableModelIds: List<String> = emptyList(),
    orchestratorConfig: OrchestratorConfig = OrchestratorConfig(),
    onUpdateOrchestratorConfig: (plannerModelId: String, executorModelId: String) -> Unit = { _, _ -> }
) {
    val contextRatio = if (maxTokens > 0) (usedTokens.toFloat() / maxTokens).coerceIn(0f, 1f) else 0f
    val animatedContext by animateFloatAsState(
        targetValue = contextRatio,
        animationSpec = M3ExpressiveMotion.adaptiveEffectsFast(),
        label = "contextRatio"
    )
    val statusDotColor = when (connectionState) {
        BridgeConnectionState.CONNECTED -> MaterialTheme.colorScheme.tertiary
        BridgeConnectionState.CONNECTING -> MaterialTheme.colorScheme.primary
        BridgeConnectionState.ERROR -> MaterialTheme.colorScheme.error
        BridgeConnectionState.DISCONNECTED -> MaterialTheme.colorScheme.outline
    }
    val statusLabel = when (connectionState) {
        BridgeConnectionState.CONNECTED -> "Connected"
        BridgeConnectionState.CONNECTING -> "Connecting…"
        BridgeConnectionState.ERROR -> "Connection error"
        BridgeConnectionState.DISCONNECTED -> "Disconnected"
    }
    val hasNativeThoughtOption = configOptions.any {
        it.category == "thought_level" ||
            it.id.contains("thought", ignoreCase = true) ||
            it.id.contains("effort", ignoreCase = true)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Text(
            text = "Model & Mode",
            style = MaterialTheme.typography.titleLarge
        )

        // Section 1: Permission Mode
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "PERMISSION MODE",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Surface(
                shape = M3ExpressiveShape.LargeIncreased,
                color = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val policyKeys = listOf("request_review", "auto", "turbo")
                    val policyLabels = listOf("Review", "Auto", "Turbo")
                    ConnectedButtonGroup(
                        options = policyLabels,
                        selectedIndex = policyKeys.indexOf(permissionPolicy).coerceAtLeast(0),
                        onSelect = { idx -> onSelectPermissionPolicy(policyKeys[idx]) }
                    )
                    Text(
                        text = when (permissionPolicy) {
                            "turbo" -> "Auto-approves all tool and command requests."
                            "auto" -> "Auto-approves reads; asks before commands or edits."
                            else -> "Asks before every tool or command."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Section 2: Quota & Limits (always visible when signed in or quota loaded/loading)
        if (isSignedIn || quotaSummary != null || isLoadingQuota) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "QUOTA & LIMITS",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                QuotaSummaryCard(
                    quotaSummary = quotaSummary,
                    isLoading = isLoadingQuota,
                    onRefresh = onRefreshQuota
                )
            }
        }

        // Section 3: Model & Session Options
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "MODEL & OPTIONS",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (configOptions.isEmpty()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = M3ExpressiveShape.LargeIncreased,
                    color = MaterialTheme.colorScheme.surfaceContainerLow
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "No session options loaded",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "Connect or sign in to choose models and execution options.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(
                            onClick = onOpenAuth,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp),
                            shape = M3ExpressiveShape.Full
                        ) {
                            Text("Sign in / Account")
                        }
                    }
                }
            } else {
                configOptions.forEach { option ->
                    DynamicConfigOptionBlock(
                        option = option,
                        quotaLookup = quotaLookup,
                        onSelect = { value -> onSetConfigOption(option.id, value) }
                    )
                    val isModelOption = option.category == "model" ||
                        option.id == "model" ||
                        option.isLegacyModel
                    if (isModelOption &&
                        !hasNativeThoughtOption &&
                        OrchestratorModels.isOrchestratorModel(option.currentValue)
                    ) {
                        OrchestratorThinkingBlock(
                            modelOption = option,
                            availableModelIds = availableModelIds,
                            orchestratorConfig = orchestratorConfig,
                            onUpdateOrchestratorConfig = onUpdateOrchestratorConfig
                        )
                    }
                }
            }
        }

        // Section 4: Context & Connection
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "CONTEXT & CONNECTION",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Surface(
                shape = M3ExpressiveShape.LargeIncreased,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Context window", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "${(contextRatio * 100).roundToInt()}% (${usedTokens / 1000}k / ${maxTokens / 1000}k)",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    LinearProgressIndicator(
                        progress = { animatedContext },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(CircleShape),
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(statusDotColor)
                            )
                            Text(
                                text = "$profileName · $statusLabel",
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                        TextButton(
                            onClick = {
                                onDismiss()
                                onOpenSettings()
                            }
                        ) {
                            Text("Settings")
                        }
                    }
                }
            }
        }

        if (isSignedIn) {
            OutlinedButton(
                onClick = {
                    onDismiss()
                    onLogout()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                shape = M3ExpressiveShape.Full
            ) {
                Icon(
                    Icons.AutoMirrored.Rounded.Logout,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.size(8.dp))
                Text("Sign out", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun QuotaSummaryCard(
    quotaSummary: QuotaSummaryResponse?,
    isLoading: Boolean,
    onRefresh: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = M3ExpressiveShape.Large,
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Models & Quota", style = MaterialTheme.typography.titleMedium)
                    val emailText = quotaSummary?.email
                    if (!emailText.isNullOrBlank()) {
                        Text(
                            text = emailText,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (isLoading) {
                    ExpressiveLoadingIndicator(modifier = Modifier.size(24.dp))
                } else {
                    IconButton(onClick = onRefresh, modifier = Modifier.size(40.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh quota"
                        )
                    }
                }
            }

            val buckets = quotaSummary?.buckets.orEmpty()
            when {
                buckets.isNotEmpty() -> {
                    val grouped = buckets.groupBy { it.groupName?.takeIf { g -> g.isNotBlank() } }
                    val entries = grouped.entries.toList()
                    entries.forEachIndexed { idx, (groupName, groupBuckets) ->
                        if (idx > 0) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                        }
                        if (!groupName.isNullOrBlank()) {
                            Text(
                                text = groupName,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        val orderedBuckets = groupBuckets.sortedBy { bucketSortOrder(it) }
                        orderedBuckets.forEach { bucket ->
                            QuotaBucketRow(bucket = bucket)
                        }
                    }
                }
                !quotaSummary?.error.isNullOrBlank() -> {
                    Text(
                        text = quotaSummary?.error.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                else -> {
                    Text(
                        text = if (isLoading) "Loading remaining quota…" else "Tap refresh to check remaining quota.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

private fun bucketSortOrder(bucket: QuotaBucketInfo): Int = when {
    bucket.window.equals("5h", ignoreCase = true) ||
        bucket.bucketId.contains("5h", ignoreCase = true) -> 0
    bucket.window.equals("weekly", ignoreCase = true) ||
        bucket.bucketId.contains("weekly", ignoreCase = true) -> 1
    else -> 2
}

private fun bucketDisplayLabel(bucket: QuotaBucketInfo): Pair<String, Boolean> {
    return when {
        bucket.window.equals("5h", ignoreCase = true) ||
            bucket.bucketId.contains("5h", ignoreCase = true) -> "5-Hour Limit" to false
        bucket.window.equals("weekly", ignoreCase = true) ||
            bucket.bucketId.contains("weekly", ignoreCase = true) -> "Weekly Limit" to false
        else -> bucket.displayName to !bucket.window.isNullOrBlank()
    }
}

@Composable
private fun QuotaBucketRow(bucket: QuotaBucketInfo) {
    val fraction = bucket.remainingFraction?.toFloat()?.coerceIn(0f, 1f)
    val animatedFraction by animateFloatAsState(
        targetValue = fraction ?: 0f,
        animationSpec = M3ExpressiveMotion.adaptiveEffectsFast(),
        label = "bucket_${bucket.bucketId}"
    )
    val resetHint = formatResetCountdown(bucket.resetTime)
    val statusText = when {
        bucket.disabled -> "Disabled"
        fraction != null -> "${(fraction * 100).roundToInt()}%"
        else -> "—"
    }
    val barColor = quotaToneColor(fraction, bucket.disabled)
    val (labelText, showWindowTag) = bucketDisplayLabel(bucket)

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = labelText,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (showWindowTag && !bucket.window.isNullOrBlank()) {
                    Text(
                        text = bucket.window,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(
                text = if (resetHint != null && (fraction == null || fraction < 0.995f)) {
                    "$statusText · $resetHint"
                } else {
                    statusText
                },
                style = MaterialTheme.typography.labelMedium,
                color = barColor
            )
        }
        if (!bucket.disabled && fraction != null) {
            LinearProgressIndicator(
                progress = { animatedFraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(CircleShape),
                color = barColor,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
            )
        }
    }
}

@Composable
private fun OrchestratorThinkingBlock(
    modelOption: AcpConfigOption,
    availableModelIds: List<String>,
    orchestratorConfig: OrchestratorConfig,
    onUpdateOrchestratorConfig: (plannerModelId: String, executorModelId: String) -> Unit
) {
    val plannerFamily = orchestratorConfig.plannerModelId
        .takeIf { it.isNotBlank() }
        ?.let { OrchestratorModels.splitModelAndEffort(it).first }
        ?: OrchestratorModels.defaultPlannerFamilyFor(modelOption.currentValue)
    val plannerEfforts = OrchestratorModels.effortsForFamily(plannerFamily, availableModelIds)
    val rawPlannerEffort = orchestratorConfig.plannerModelId
        .takeIf { it.isNotBlank() }
        ?.let { OrchestratorModels.splitModelAndEffort(it).second }
        ?: "high"
    val plannerEffort = OrchestratorModels.clampEffort(rawPlannerEffort, plannerEfforts)

    val executorChoices = OrchestratorModels.executorFamilyChoices(availableModelIds, modelOption)
    val executorFamily = orchestratorConfig.executorModelId
        .takeIf { it.isNotBlank() }
        ?.let { OrchestratorModels.splitModelAndEffort(it).first }
        ?: OrchestratorModels.defaultExecutorFamily()
    val executorEfforts = OrchestratorModels.effortsForFamily(executorFamily, availableModelIds)
    val rawExecutorEffort = orchestratorConfig.executorModelId
        .takeIf { it.isNotBlank() }
        ?.let { OrchestratorModels.splitModelAndEffort(it).second }
        ?: "high"
    val executorEffort = OrchestratorModels.clampEffort(rawExecutorEffort, executorEfforts)

    val plannerDisplay = OrchestratorModels.displayNameForFamily(plannerFamily, modelOption)
    val executorDisplay = OrchestratorModels.displayNameForFamily(executorFamily, modelOption)
    val plannerEffortLabel = OrchestratorModels.displayLabelForEffort(plannerEffort)
    val executorEffortLabel = OrchestratorModels.displayLabelForEffort(executorEffort)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Thinking Level", style = MaterialTheme.typography.titleMedium)
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer
            ) {
                Text(
                    text = "Orchestrator",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = M3ExpressiveShape.LargeIncreased,
            color = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Planner · $plannerDisplay",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    ConnectedButtonGroup(
                        options = plannerEfforts.map { it.name },
                        selectedIndex = plannerEfforts
                            .indexOfFirst { it.value.equals(plannerEffort, ignoreCase = true) }
                            .coerceAtLeast(0),
                        onSelect = { idx ->
                            val nextPlanner = "$plannerFamily-${plannerEfforts[idx].value}"
                            val curExecutor = "$executorFamily-$executorEffort"
                            onUpdateOrchestratorConfig(nextPlanner, curExecutor)
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Executor · $executorDisplay",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (executorChoices.size > 1) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            executorChoices.forEach { choice ->
                                val selected = choice.value.equals(executorFamily, ignoreCase = true)
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        val nextEfforts = OrchestratorModels.effortsForFamily(
                                            choice.value,
                                            availableModelIds
                                        )
                                        val nextClamped = OrchestratorModels.clampEffort(
                                            executorEffort,
                                            nextEfforts
                                        )
                                        val curPlanner = "$plannerFamily-$plannerEffort"
                                        onUpdateOrchestratorConfig(curPlanner, "${choice.value}-$nextClamped")
                                    },
                                    label = {
                                        Text(
                                            text = choice.name,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                )
                            }
                        }
                    }
                    ConnectedButtonGroup(
                        options = executorEfforts.map { it.name },
                        selectedIndex = executorEfforts
                            .indexOfFirst { it.value.equals(executorEffort, ignoreCase = true) }
                            .coerceAtLeast(0),
                        onSelect = { idx ->
                            val curPlanner = "$plannerFamily-$plannerEffort"
                            val nextExecutor = "$executorFamily-${executorEfforts[idx].value}"
                            onUpdateOrchestratorConfig(curPlanner, nextExecutor)
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                val summaryText = if (
                    plannerFamily.equals(executorFamily, ignoreCase = true) &&
                    plannerEffort.equals(executorEffort, ignoreCase = true)
                ) {
                    "Runs single-agent directly on $plannerDisplay ($plannerEffortLabel) · Saved in settings.json"
                } else {
                    "Plans with $plannerDisplay ($plannerEffortLabel) · Executes with $executorDisplay ($executorEffortLabel) · Saved in settings.json"
                }
                Text(
                    text = summaryText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun DynamicConfigOptionBlock(
    option: AcpConfigOption,
    quotaLookup: (value: String, name: String) -> ModelQuotaInfo?,
    onSelect: (String) -> Unit
) {
    val isModelOption = option.category == "model" || option.id == "model" || option.isLegacyModel

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(option.name, style = MaterialTheme.typography.titleMedium)
        if (option.description.isNotBlank()) {
            Text(
                text = option.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        val choices = option.options
        val hasGroups = choices.any { it.group != null }

        if (!hasGroups && !isModelOption && choices.size in 2..5) {
            val selectedIndex = choices.indexOfFirst { it.value == option.currentValue }.coerceAtLeast(0)
            ConnectedButtonGroup(
                options = choices.map { it.name },
                selectedIndex = selectedIndex,
                onSelect = { idx -> onSelect(choices[idx].value) },
                modifier = Modifier.fillMaxWidth()
            )
            val currentDesc = choices.getOrNull(selectedIndex)?.description.orEmpty()
            if (currentDesc.isNotBlank()) {
                Text(
                    text = currentDesc,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            val grouped = choices.groupBy { it.group }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                grouped.forEach { (groupName, groupChoices) ->
                    if (!groupName.isNullOrBlank()) {
                        Text(
                            text = groupName,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                    groupChoices.forEach { choice ->
                        val selected = option.currentValue == choice.value
                        val quota = if (isModelOption) quotaLookup(choice.value, choice.name) else null
                        val fraction = quota?.remainingFraction?.toFloat()?.coerceIn(0f, 1f)
                        val weeklyFraction = quota?.weeklyRemainingFraction?.toFloat()?.coerceIn(0f, 1f)
                        val badgeFraction = fraction ?: weeklyFraction
                        val animatedQuota by animateFloatAsState(
                            targetValue = fraction ?: 0f,
                            animationSpec = M3ExpressiveMotion.adaptiveEffectsFast(),
                            label = "model_quota_${choice.value}"
                        )
                        val animatedWeekly by animateFloatAsState(
                            targetValue = weeklyFraction ?: 0f,
                            animationSpec = M3ExpressiveMotion.adaptiveEffectsFast(),
                            label = "model_weekly_${choice.value}"
                        )

                        Surface(
                            onClick = { onSelect(choice.value) },
                            shape = M3ExpressiveShape.Large,
                            color = if (selected) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerLow
                            }
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(
                                        selected = selected,
                                        onClick = { onSelect(choice.value) }
                                    )
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(start = 8.dp, end = 8.dp)
                                    ) {
                                        Text(choice.name, style = MaterialTheme.typography.bodyLarge)
                                        if (choice.description.isNotBlank()) {
                                            Text(
                                                text = choice.description,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    if (quota != null && (badgeFraction != null || quota.disabled)) {
                                        ModelQuotaBadge(
                                            fraction = badgeFraction,
                                            disabled = quota.disabled
                                        )
                                    }
                                }
                                if (quota != null && !quota.disabled && (fraction != null || weeklyFraction != null)) {
                                    if (fraction != null) {
                                        val resetHint = formatResetCountdown(quota.resetTime)
                                        val fiveHLabel = buildString {
                                            if (weeklyFraction != null) append("5h")
                                            if (resetHint != null && fraction < 0.995f) {
                                                if (isNotEmpty()) append(" · ")
                                                append(resetHint)
                                            }
                                        }
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = 48.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            LinearProgressIndicator(
                                                progress = { animatedQuota },
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .height(3.dp)
                                                    .clip(CircleShape),
                                                color = quotaToneColor(fraction, false),
                                                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                                            )
                                            if (fiveHLabel.isNotEmpty()) {
                                                Text(
                                                    text = fiveHLabel,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                    if (weeklyFraction != null) {
                                        val weeklyResetHint = formatResetCountdown(quota.weeklyResetTime)
                                        val weeklyLabel = buildString {
                                            append("Weekly ${(weeklyFraction * 100).roundToInt()}%")
                                            if (weeklyResetHint != null && weeklyFraction < 0.995f) {
                                                append(" · ")
                                                append(weeklyResetHint)
                                            }
                                        }
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = 48.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            LinearProgressIndicator(
                                                progress = { animatedWeekly },
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .height(3.dp)
                                                    .clip(CircleShape),
                                                color = quotaToneColor(weeklyFraction, false),
                                                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                                            )
                                            Text(
                                                text = weeklyLabel,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = quotaToneColor(weeklyFraction, false),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelQuotaBadge(fraction: Float?, disabled: Boolean) {
    val containerColor = when {
        disabled -> MaterialTheme.colorScheme.surfaceContainerHighest
        fraction == null -> MaterialTheme.colorScheme.surfaceContainerHighest
        fraction <= 0.10f -> MaterialTheme.colorScheme.errorContainer
        fraction <= 0.30f -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.primaryContainer
    }
    val contentColor = when {
        disabled -> MaterialTheme.colorScheme.onSurfaceVariant
        fraction == null -> MaterialTheme.colorScheme.onSurfaceVariant
        fraction <= 0.10f -> MaterialTheme.colorScheme.onErrorContainer
        fraction <= 0.30f -> MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.onPrimaryContainer
    }
    val label = when {
        disabled -> "Disabled"
        fraction != null -> "${(fraction * 100).roundToInt()}%"
        else -> "—"
    }

    Surface(
        shape = CircleShape,
        color = containerColor
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun quotaToneColor(fraction: Float?, disabled: Boolean): Color {
    return when {
        disabled -> MaterialTheme.colorScheme.onSurfaceVariant
        fraction == null -> MaterialTheme.colorScheme.onSurfaceVariant
        fraction <= 0.10f -> MaterialTheme.colorScheme.error
        fraction <= 0.30f -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }
}

private fun formatResetCountdown(resetTimeIso: String?): String? {
    if (resetTimeIso.isNullOrBlank()) return null
    val resetInstant = runCatching { Instant.parse(resetTimeIso) }.getOrNull() ?: return null
    if (resetInstant.epochSecond <= 0L) return null
    val remaining = Duration.between(Instant.now(), resetInstant)
    val mins = remaining.toMinutes()
    if (mins < 0) return null
    if (mins <= 1) return "Resetting soon"
    val days = mins / (60 * 24)
    val hours = (mins % (60 * 24)) / 60
    val remMins = mins % 60
    return when {
        days > 0 -> "Resets in ${days}d ${hours}h"
        hours > 0 -> "Resets in ${hours}h ${remMins}m"
        else -> "Resets in ${remMins}m"
    }
}
