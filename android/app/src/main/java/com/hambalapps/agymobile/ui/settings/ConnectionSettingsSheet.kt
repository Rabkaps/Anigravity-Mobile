package com.hambalapps.agymobile.ui.settings

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.hambalapps.agymobile.BuildConfig
import com.hambalapps.agymobile.data.engine.AgentForegroundService
import com.hambalapps.agymobile.data.local.AppPreferences
import com.hambalapps.agymobile.data.local.ConnectionProfile
import com.hambalapps.agymobile.ui.components.ConnectedButtonGroup
import com.hambalapps.agymobile.ui.components.ExpressiveLoadingIndicator
import com.hambalapps.agymobile.ui.desktop.AdaptiveSheetContainer
import com.hambalapps.agymobile.ui.theme.M3ExpressiveShape
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectionSettingsSheet(
    preferences: AppPreferences?,
    testResult: String?,
    isBootstrapping: Boolean,
    bootstrapStatus: String?,
    standaloneInstalled: Boolean = false,
    standaloneToolchainInstalled: Boolean = false,
    standaloneAndroidSdkInstalled: Boolean = false,
    standaloneProgress: Float? = null,
    detectedAbi: String = "",
    onStartStandaloneEngine: (includeToolchain: Boolean) -> Unit = {},
    onUpdateStandaloneAgy: () -> Unit = {},
    onInstallToolchain: () -> Unit = {},
    onInstallAndroidSdk: () -> Unit = {},
    onSaveProfile: (ConnectionProfile) -> Unit,
    onDeleteProfile: (String) -> Unit,
    onSelectProfile: (String) -> Unit,
    onTestConnection: (ConnectionProfile) -> Unit,
    onToggleAmoled: (Boolean) -> Unit,
    onToggleDynamicColor: (Boolean) -> Unit,
    onSelectThemeMode: (String) -> Unit = {},
    onSelectDesktopLayoutMode: (String) -> Unit = {},
    onToggleNotifyLiveStatus: (Boolean) -> Unit = {},
    onToggleNotifyPermissionAndInput: (Boolean) -> Unit = {},
    onToggleNotifyOnDone: (Boolean) -> Unit = {},
    onToggleNotifyOnlyInBackground: (Boolean) -> Unit = {},
    onOpenAbout: () -> Unit = {},
    isDesktop: Boolean = false,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val active = preferences?.activeProfile
    var editingId by remember(active?.id) { mutableStateOf(active?.id ?: "local-standalone") }
    var name by remember(active?.id) { mutableStateOf(active?.name ?: "Standalone Engine (Built-in)") }
    var host by remember(active?.id) { mutableStateOf(active?.host ?: "127.0.0.1") }
    var portText by remember(active?.id) { mutableStateOf((active?.port ?: 4789).toString()) }
    var token by remember(active?.id) { mutableStateOf(active?.token ?: "") }
    var defaultCwd by remember(active?.id) {
        mutableStateOf(active?.defaultCwd ?: "")
    }
    var useTls by remember(active?.id) { mutableStateOf(active?.useTls ?: false) }
    var isRemote by remember(active?.id) { mutableStateOf(active?.isRemote ?: false) }
    var isStandalone by remember(active?.id) { mutableStateOf(active?.isStandalone ?: true) }

    fun currentDraft(): ConnectionProfile = ConnectionProfile(
        id = editingId,
        name = name.ifBlank { "Bridge Host" },
        host = host.ifBlank { "127.0.0.1" },
        port = portText.toIntOrNull() ?: 4789,
        token = token.trim(),
        useTls = useTls,
        isRemote = isRemote,
        isStandalone = isStandalone,
        defaultCwd = defaultCwd.ifBlank { "/storage/emulated/0" }
    )

    AdaptiveSheetContainer(
        isDesktop = isDesktop,
        onDismiss = onDismiss,
        maxWidth = 720.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("Connections & Theme (/config)", style = MaterialTheme.typography.titleLarge)

            // 1-Tap Standalone + Termux Setup
            Surface(
                shape = M3ExpressiveShape.Large,
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val abiTag = if (detectedAbi.isNotBlank()) " • $detectedAbi" else ""
                    Text(
                        text = "Built-In Standalone Engine$abiTag",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "Runs official agy directly inside Agy Mobile (no Termux required), with optional portable bash/git/node/npm.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (isBootstrapping) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                ExpressiveLoadingIndicator()
                                Text(
                                    text = bootstrapStatus ?: "Bootstrapping…",
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                            standaloneProgress?.let { prog ->
                                LinearProgressIndicator(
                                    progress = { prog.coerceIn(0f, 1f) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(CircleShape),
                                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                                )
                            }
                        }
                    } else if (bootstrapStatus != null) {
                        Text(
                            text = bootstrapStatus,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Button(
                            onClick = { onStartStandaloneEngine(false) },
                            enabled = !isBootstrapping,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp),
                            shape = M3ExpressiveShape.groupLeftShape
                        ) {
                            Text(if (standaloneInstalled) "Start Standalone" else "Install Standalone")
                        }
                        FilledTonalButton(
                            onClick = {
                                if (standaloneInstalled) onInstallToolchain()
                                else onStartStandaloneEngine(true)
                            },
                            enabled = !isBootstrapping,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp),
                            shape = M3ExpressiveShape.groupRightShape
                        ) {
                            Text(if (standaloneToolchainInstalled) "Reinstall Git/Node" else "+ Git & Node/NPM")
                        }
                    }
                    if (standaloneInstalled) {
                        OutlinedButton(
                            onClick = onUpdateStandaloneAgy,
                            enabled = !isBootstrapping,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 44.dp),
                            shape = M3ExpressiveShape.Full
                        ) {
                            Text("Check & Update agy CLI")
                        }
                        OutlinedButton(
                            onClick = onInstallAndroidSdk,
                            enabled = !isBootstrapping,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 44.dp),
                            shape = M3ExpressiveShape.Full
                        ) {
                            Text(
                                if (standaloneAndroidSdkInstalled) {
                                    "Reinstall Android Build SDK (JDK 17 + API 35)"
                                } else {
                                    "Install Android Build SDK (JDK 17 + API 35)"
                                }
                            )
                        }
                    }
                }
            }

            // Theme Controls
            Surface(
                shape = M3ExpressiveShape.Large,
                color = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val modeKeys = listOf("system", "light", "dark", "solar")
                    val modeLabels = listOf("System", "Light", "Dark", "Dynamic")
                    val currentMode = preferences?.themeMode ?: "system"
                    Text("Appearance", style = MaterialTheme.typography.titleMedium)
                    ConnectedButtonGroup(
                        options = modeLabels,
                        selectedIndex = modeKeys.indexOf(currentMode).coerceAtLeast(0),
                        onSelect = { idx -> onSelectThemeMode(modeKeys[idx]) }
                    )
                    if (currentMode == "solar") {
                        Text(
                            text = "Adapts colors from warm morning light to deep night using your location.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    HorizontalDivider()
                    val layoutKeys = listOf("auto", "desktop", "mobile")
                    val layoutLabels = listOf("Auto", "Desktop", "Mobile")
                    val currentLayout = preferences?.desktopLayoutMode ?: "auto"
                    Text("Layout Mode", style = MaterialTheme.typography.titleMedium)
                    ConnectedButtonGroup(
                        options = layoutLabels,
                        selectedIndex = layoutKeys.indexOf(currentLayout).coerceAtLeast(0),
                        onSelect = { idx -> onSelectDesktopLayoutMode(layoutKeys[idx]) }
                    )
                    Text(
                        text = "Auto switches to the 3-pane IDE workspace on Googlebooks, Samsung DeX, and wide windows.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Dynamic Color (Monet)", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Extract Expressive palette from wallpaper (Android 12+)",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = preferences?.dynamicColor ?: true,
                            onCheckedChange = onToggleDynamicColor
                        )
                    }
                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("AMOLED Pure-Black Dark", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "True black OLED surfaces in dark mode",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = preferences?.amoledDark ?: false,
                            onCheckedChange = onToggleAmoled
                        )
                    }
                }
            }

            // Notification Controls
            Surface(
                shape = M3ExpressiveShape.Large,
                color = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Notifications", style = MaterialTheme.typography.titleMedium)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Live Status Notification", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Android 16 Live Updates with ongoing text status and Stop action",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = preferences?.notifyLiveStatus ?: true,
                            onCheckedChange = onToggleNotifyLiveStatus
                        )
                    }
                    if (Build.VERSION.SDK_INT >= 36 && !AgentForegroundService.canPostPromotedNotifications(context)) {
                        FilledTonalButton(
                            onClick = { AgentForegroundService.openLiveUpdatesSettings(context) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = M3ExpressiveShape.Full
                        ) {
                            Text("Allow Live Updates in System Settings")
                        }
                    }
                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Permission & Input Alerts", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Alert with Allow/Deny actions when agent waits on you",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = preferences?.notifyPermissionAndInput ?: true,
                            onCheckedChange = onToggleNotifyPermissionAndInput
                        )
                    }
                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Task Completed Alerts", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Notify when an agent turn finishes or fails",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = preferences?.notifyOnDone ?: true,
                            onCheckedChange = onToggleNotifyOnDone
                        )
                    }
                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Alert Only in Background", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Suppress completion & permission alerts while app is open",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = preferences?.notifyOnlyInBackground ?: false,
                            onCheckedChange = onToggleNotifyOnlyInBackground
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                }
                                context.startActivity(intent)
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 44.dp),
                        shape = M3ExpressiveShape.Full
                    ) {
                        Text("System Notification Settings")
                    }
                }
            }

            // Saved profiles strip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Bridge Profiles", style = MaterialTheme.typography.titleMedium)
                OutlinedButton(
                    onClick = {
                        editingId = UUID.randomUUID().toString()
                        name = "Remote PC"
                        host = "192.168.1."
                        portText = "4789"
                        token = ""
                        useTls = false
                        isRemote = true
                        isStandalone = false
                        defaultCwd = "~"
                    },
                    shape = M3ExpressiveShape.Full
                ) {
                    Text("+ New Remote")
                }
            }

            preferences?.profiles?.forEach { profile ->
                Surface(
                    onClick = {
                        onSelectProfile(profile.id)
                        editingId = profile.id
                        name = profile.name
                        host = profile.host
                        portText = profile.port.toString()
                        token = profile.token
                        useTls = profile.useTls
                        isRemote = profile.isRemote
                        isStandalone = profile.isStandalone
                        defaultCwd = profile.defaultCwd
                    },
                    shape = M3ExpressiveShape.Large,
                    color = if (profile.id == active?.id) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(profile.name, style = MaterialTheme.typography.titleMedium)
                            val modeLabel = when {
                                profile.isStandalone -> "Built-in Standalone"
                                profile.isRemote -> "${profile.httpBaseUrl()} • Remote"
                                else -> "${profile.httpBaseUrl()} • Termux"
                            }
                            Text(
                                modeLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (preferences.profiles.size > 1) {
                            IconButton(onClick = { onDeleteProfile(profile.id) }) {
                                Icon(Icons.Rounded.Delete, contentDescription = "Delete profile")
                            }
                        }
                    }
                }
            }

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Profile Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = M3ExpressiveShape.Large
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text("Host / IP") },
                    singleLine = true,
                    modifier = Modifier.weight(2f),
                    shape = M3ExpressiveShape.Large
                )
                OutlinedTextField(
                    value = portText,
                    onValueChange = { portText = it },
                    label = { Text("Port") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                    shape = M3ExpressiveShape.Large
                )
            }

            OutlinedTextField(
                value = token,
                onValueChange = { token = it },
                label = { Text("Bridge Bearer Token") },
                placeholder = { Text("Printed by agy-bridge on startup") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = M3ExpressiveShape.Large
            )

            OutlinedTextField(
                value = defaultCwd,
                onValueChange = { defaultCwd = it },
                label = { Text("Default Workspace Path") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = M3ExpressiveShape.Large
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Remote Host Mode", style = MaterialTheme.typography.bodyLarge)
                Switch(
                    checked = isRemote,
                    onCheckedChange = {
                        isRemote = it
                        if (it) isStandalone = false
                    }
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Use TLS (https / wss)", style = MaterialTheme.typography.bodyLarge)
                Switch(checked = useTls, onCheckedChange = { useTls = it })
            }

            if (testResult != null) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = M3ExpressiveShape.Large,
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Text(
                        text = testResult,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = { onTestConnection(currentDraft()) },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp),
                    shape = M3ExpressiveShape.groupLeftShape
                ) {
                    Text("Test Health")
                }
                Button(
                    onClick = {
                        onSaveProfile(currentDraft())
                        onDismiss()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp),
                    shape = M3ExpressiveShape.groupRightShape
                ) {
                    Text("Save & Connect")
                }
            }

            HorizontalDivider()

            Surface(
                onClick = onOpenAbout,
                shape = M3ExpressiveShape.Large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "About Antigravity Mobile",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
