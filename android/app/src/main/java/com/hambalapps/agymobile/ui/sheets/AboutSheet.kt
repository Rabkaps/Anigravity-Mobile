package com.hambalapps.agymobile.ui.sheets

import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hambalapps.agymobile.BuildConfig
import com.hambalapps.agymobile.R
import com.hambalapps.agymobile.ui.chat.ChatUiState
import com.hambalapps.agymobile.ui.desktop.AdaptiveSheetContainer
import com.hambalapps.agymobile.ui.theme.M3ExpressiveShape
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AboutSheet(
    state: ChatUiState,
    onOpenUrl: (String) -> Unit,
    isDesktop: Boolean = false,
    onDismiss: () -> Unit
) {
    val clipboardManager = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(2000)
            copied = false
        }
    }

    val agyVersion = state.standaloneAgyVersion?.takeIf { it.isNotBlank() }
        ?: state.health?.agyVersion?.takeIf { it.isNotBlank() }
        ?: state.initializeResult?.agentVersion?.takeIf { it.isNotBlank() }
        ?: if (state.standaloneInstalled) "Installed" else "Not detected"

    val engineMode = "${state.activeProfile?.name ?: "Standalone"} (${
        when {
            state.activeProfile?.isStandalone == true -> "Built-in"
            state.activeProfile?.isRemote == true -> "Remote"
            else -> "Termux Bridge"
        }
    })"

    val protocolLabel = state.initializeResult?.let {
        "ACP v${it.protocolVersion} (${it.agentName})"
    } ?: "Agent Client Protocol (ACP)"

    val deviceAbi = state.detectedAbi.ifBlank {
        Build.SUPPORTED_ABIS.firstOrNull().orEmpty().ifBlank { "unknown" }
    }

    val manufacturer = Build.MANUFACTURER.replaceFirstChar { it.uppercase() }
    val androidLabel = "$manufacturer ${Build.MODEL} • Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"

    val bridgeVersion = state.health?.bridgeVersion?.takeIf { it.isNotBlank() }?.let { "v$it" }

    val diagnosticsText = buildString {
        appendLine("Antigravity Mobile v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})")
        if (BuildConfig.DEBUG) appendLine("Build Type: Debug")
        appendLine("Package: ${BuildConfig.APPLICATION_ID}")
        appendLine("Antigravity CLI (agy): $agyVersion")
        appendLine("Engine Mode: $engineMode")
        appendLine("Protocol: $protocolLabel")
        if (bridgeVersion != null) appendLine("Bridge: $bridgeVersion")
        appendLine("Device ABI: $deviceAbi")
        appendLine("Android: $androidLabel")
        if (state.activeProfile?.isStandalone != false) {
            appendLine("Standalone Engine: ${if (state.standaloneInstalled) "Installed" else "Not installed"}")
            appendLine("Git & Node/NPM: ${if (state.standaloneToolchainInstalled) "Installed" else "Not installed"}")
            appendLine("Android Build SDK: ${if (state.standaloneAndroidSdkInstalled) "Installed" else "Not installed"}")
        }
    }.trimEnd()

    AdaptiveSheetContainer(
        isDesktop = isDesktop,
        onDismiss = onDismiss,
        maxWidth = 600.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Hero Card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = M3ExpressiveShape.ExtraLarge,
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        shape = M3ExpressiveShape.ExtraLarge,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        tonalElevation = 2.dp
                    ) {
                        Box(
                            modifier = Modifier.padding(14.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.ic_antigravity_logo),
                                contentDescription = "Antigravity",
                                modifier = Modifier.size(64.dp)
                            )
                        }
                    }

                    Text(
                        text = "Antigravity Mobile",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AboutBadge(
                            text = "v${BuildConfig.VERSION_NAME}",
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        AboutBadge(
                            text = "Build ${BuildConfig.VERSION_CODE}",
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        if (BuildConfig.DEBUG) {
                            AboutBadge(
                                text = "Debug",
                                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                    }

                    Text(
                        text = "Native Material 3 Expressive Android client for Google Antigravity CLI (agy) over the Agent Client Protocol (ACP).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }

            // Runtime & Environment Card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = M3ExpressiveShape.Large,
                color = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Runtime & Environment",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        FilledTonalButton(
                            onClick = {
                                clipboardManager.setText(AnnotatedString(diagnosticsText))
                                copied = true
                            },
                            shape = M3ExpressiveShape.Full,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.defaultMinSize(minHeight = 36.dp)
                        ) {
                            Icon(
                                imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (copied) "Copied" else "Copy",
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.padding(start = 6.dp)
                            )
                        }
                    }

                    AboutInfoRow(label = "Package", value = BuildConfig.APPLICATION_ID)
                    AboutInfoRow(label = "Antigravity CLI (agy)", value = agyVersion)
                    AboutInfoRow(label = "Engine Mode", value = engineMode)
                    AboutInfoRow(label = "Protocol", value = protocolLabel)
                    if (bridgeVersion != null) {
                        AboutInfoRow(label = "Bridge", value = bridgeVersion)
                    }
                    AboutInfoRow(label = "Device ABI", value = deviceAbi)
                    AboutInfoRow(label = "Android", value = androidLabel)

                    if (state.activeProfile?.isStandalone != false) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(top = 4.dp)
                        ) {
                            ComponentStatusPill(
                                label = "Standalone Engine",
                                installed = state.standaloneInstalled
                            )
                            ComponentStatusPill(
                                label = "Git & Node/NPM",
                                installed = state.standaloneToolchainInstalled
                            )
                            ComponentStatusPill(
                                label = "Android Build SDK",
                                installed = state.standaloneAndroidSdkInstalled
                            )
                        }
                    }
                }
            }

            // Highlights Card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = M3ExpressiveShape.Large,
                color = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Highlights",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    AboutHighlightRow(
                        icon = Icons.Rounded.AutoAwesome,
                        text = "Full agy CLI parity — streaming chat, thinking pills, tool calls, diffs, artifacts, and slash commands."
                    )
                    AboutHighlightRow(
                        icon = Icons.Rounded.Memory,
                        text = "Built-in Standalone Engine, Termux bridge, and Remote PC/Server connectivity."
                    )
                    AboutHighlightRow(
                        icon = Icons.Rounded.Devices,
                        text = "Adaptive phone, tablet, and desktop workspace UI (Samsung DeX & Chromebooks) with Android 16 Live Updates."
                    )
                    AboutHighlightRow(
                        icon = Icons.Rounded.Palette,
                        text = "Material 3 Expressive with Dynamic Color, AMOLED Dark, and Solar Dynamic themes."
                    )
                }
            }

            // Developer Card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = M3ExpressiveShape.Large,
                color = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Developer",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(bottom = 2.dp)
                    )
                    AboutLinkRow(
                        icon = Icons.Rounded.Person,
                        title = "Rabkaps",
                        subtitle = "github.com/Rabkaps",
                        onClick = { onOpenUrl("https://github.com/Rabkaps") }
                    )
                }
            }

            // Links & Project Card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = M3ExpressiveShape.Large,
                color = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Project & Links",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(bottom = 2.dp)
                    )
                    AboutLinkRow(
                        icon = Icons.Rounded.Code,
                        title = "GitHub Repository",
                        subtitle = "Rabkaps/Anigravity-Mobile",
                        onClick = { onOpenUrl("https://github.com/Rabkaps/Anigravity-Mobile") }
                    )
                    AboutLinkRow(
                        icon = Icons.Rounded.NewReleases,
                        title = "Releases & Changelog",
                        subtitle = "View latest builds and release notes",
                        onClick = { onOpenUrl("https://github.com/Rabkaps/Anigravity-Mobile/releases") }
                    )
                    AboutLinkRow(
                        icon = Icons.Rounded.BugReport,
                        title = "Report an Issue",
                        subtitle = "Bugs, feature requests, and feedback",
                        onClick = { onOpenUrl("https://github.com/Rabkaps/Anigravity-Mobile/issues") }
                    )
                }
            }

            // Footer
            Text(
                text = "Built by Rabkaps • Unofficial mobile client wrapping the official Google Antigravity CLI.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp)
            )

            FilledTonalButton(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 46.dp),
                shape = M3ExpressiveShape.Full
            ) {
                Text("Close")
            }
        }
    }
}

@Composable
private fun AboutBadge(
    text: String,
    containerColor: Color,
    contentColor: Color
) {
    Surface(
        shape = M3ExpressiveShape.Full,
        color = containerColor
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun AboutInfoRow(
    label: String,
    value: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 12.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f, fill = false)
        )
    }
}

@Composable
private fun ComponentStatusPill(
    label: String,
    installed: Boolean
) {
    Surface(
        shape = M3ExpressiveShape.Full,
        color = if (installed) {
            MaterialTheme.colorScheme.tertiaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (installed) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.size(14.dp)
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (installed) {
                    MaterialTheme.colorScheme.onTertiaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
    }
}

@Composable
private fun AboutHighlightRow(
    icon: ImageVector,
    text: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Surface(
            shape = M3ExpressiveShape.Medium,
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier
                    .padding(7.dp)
                    .size(18.dp)
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun AboutLinkRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = M3ExpressiveShape.Medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                imageVector = Icons.Rounded.OpenInNew,
                contentDescription = "Open link",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
