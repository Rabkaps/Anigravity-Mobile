package com.hambalapps.agymobile.ui.sheets

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ClearAll
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.hambalapps.agymobile.ui.desktop.AdaptiveSheetContainer
import com.hambalapps.agymobile.ui.theme.M3ExpressiveShape

@Composable
fun OverlayControlSheet(
    accessibilityEnabled: Boolean,
    mcpConnected: Boolean = false,
    mcpToolCalls: Int = 0,
    hudVisible: Boolean,
    pausedByUser: Boolean,
    hudCaption: String,
    activeAnnotationCount: Int,
    autoShowHud: Boolean,
    edgeAuraEnabled: Boolean,
    tapRippleEnabled: Boolean,
    voiceRepliesEnabled: Boolean,
    onLaunchHud: (goHome: Boolean) -> Unit,
    onHideHud: () -> Unit,
    onPreviewOverlay: () -> Unit,
    onTogglePause: () -> Unit,
    onClearAnnotations: () -> Unit,
    onToggleAutoShowHud: (Boolean) -> Unit,
    onToggleEdgeAura: (Boolean) -> Unit,
    onToggleTapRipple: (Boolean) -> Unit,
    onToggleVoiceReplies: (Boolean) -> Unit,
    fastHudSessionEnabled: Boolean = true,
    onToggleFastHudSession: (Boolean) -> Unit = {},
    onOpenAccessibilitySettings: () -> Unit,
    onOpenAppInfoSettings: () -> Unit,
    onDismiss: () -> Unit,
    isDesktop: Boolean = false
) {
    AdaptiveSheetContainer(
        isDesktop = isDesktop,
        onDismiss = onDismiss
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = M3ExpressiveShape.Large,
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Layers,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                    Column {
                        Text("Floating HUD & Overlays", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = "Rootless voice, controls & screen highlights",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Hero Readiness & Launch Card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = M3ExpressiveShape.ExtraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(
                    width = 1.dp,
                    color = if (hudVisible) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                    } else {
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    }
                )
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StatusBadgePill(
                            label = if (accessibilityEnabled) "Accessibility Ready" else "Accessibility Off",
                            active = accessibilityEnabled
                        )
                        StatusBadgePill(
                            label = when {
                                hudVisible && pausedByUser -> "Paused"
                                hudVisible -> "HUD Active"
                                else -> "HUD Hidden"
                            },
                            active = hudVisible && !pausedByUser
                        )
                        StatusBadgePill(
                            label = if (mcpConnected) "MCP · $mcpToolCalls" else "MCP Ready",
                            active = mcpConnected
                        )
                    }

                    if (!accessibilityEnabled) {
                        Text(
                            text = "Enable Antigravity ARTEMIS Control in Accessibility Settings to float the HUD over other apps, draw screen highlights, and use voice controls — no root or API key needed.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            onClick = onOpenAccessibilitySettings,
                            shape = M3ExpressiveShape.Full,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Enable in Accessibility Settings")
                        }
                        OutlinedButton(
                            onClick = onOpenAppInfoSettings,
                            shape = M3ExpressiveShape.Full,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("App Info (Android 13+ Restricted Settings)")
                        }
                    } else {
                        Text(
                            text = "Runs directly on your signed-in Antigravity session — no extra API key required. Tap the pill caption for quick controls, or long-press to dock it to the screen edge.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (hudVisible) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilledTonalButton(
                                    onClick = onTogglePause,
                                    shape = M3ExpressiveShape.Full,
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Icon(
                                        imageVector = if (pausedByUser) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.size(6.dp))
                                    Text(if (pausedByUser) "Resume" else "Take Over")
                                }
                                OutlinedButton(
                                    onClick = onHideHud,
                                    shape = M3ExpressiveShape.Full,
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Text("Hide HUD")
                                }
                            }
                        } else {
                            Button(
                                onClick = {
                                    onLaunchHud(true)
                                    onDismiss()
                                },
                                shape = M3ExpressiveShape.Full,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                            ) {
                                Icon(Icons.Rounded.Home, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.size(8.dp))
                                Text("Launch HUD & Go to Home")
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilledTonalButton(
                                    onClick = { onLaunchHud(false) },
                                    shape = M3ExpressiveShape.Full,
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = 46.dp)
                                ) {
                                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.size(6.dp))
                                    Text("Show Here")
                                }
                                OutlinedButton(
                                    onClick = onPreviewOverlay,
                                    shape = M3ExpressiveShape.Full,
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = 46.dp)
                                ) {
                                    Icon(Icons.Rounded.Visibility, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.size(6.dp))
                                    Text("Preview")
                                }
                            }
                        }
                    }
                }
            }

            if (hudVisible || activeAnnotationCount > 0) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = M3ExpressiveShape.Large,
                    color = MaterialTheme.colorScheme.surfaceContainerLow
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = hudCaption.ifBlank { "Ready" },
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = "$activeAnnotationCount active screen drawing${if (activeAnnotationCount == 1) "" else "s"}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        FilledTonalButton(
                            onClick = onClearAnnotations,
                            enabled = activeAnnotationCount > 0,
                            shape = M3ExpressiveShape.Full
                        ) {
                            Icon(Icons.Rounded.ClearAll, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(6.dp))
                            Text("Clear")
                        }
                    }
                }
            }

            // Behavior & Visuals Preferences
            Text(
                text = "BEHAVIOR & VISUALS",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = M3ExpressiveShape.LargeIncreased,
                color = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    HudToggleRow(
                        title = "Fast HUD session (Flash)",
                        subtitle = "Runs Floating HUD tasks in a clean low-latency side session with live screen pre-loading and auto-selected Flash/low thinking (uses your Antigravity sign-in).",
                        checked = fastHudSessionEnabled,
                        onCheckedChange = onToggleFastHudSession
                    )
                    HudToggleRow(
                        title = "Auto-show HUD when agent acts",
                        subtitle = "Display the floating pill automatically whenever Antigravity inspects or controls the screen.",
                        checked = autoShowHud,
                        onCheckedChange = onToggleAutoShowHud
                    )
                    HudToggleRow(
                        title = "Voice replies (Read aloud)",
                        subtitle = "Speak concise reply summaries via Android TTS while using other apps.",
                        checked = voiceRepliesEnabled,
                        onCheckedChange = onToggleVoiceReplies
                    )
                    HudToggleRow(
                        title = "Screen edge aura",
                        subtitle = "Subtle animated perimeter glow synced with your theme (including Solar phases).",
                        checked = edgeAuraEnabled,
                        onCheckedChange = onToggleEdgeAura
                    )
                    HudToggleRow(
                        title = "Tap ripple indicator",
                        subtitle = "Show a brief visual ring where the agent taps or swipes.",
                        checked = tapRippleEnabled,
                        onCheckedChange = onToggleTapRipple
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusBadgePill(
    label: String,
    active: Boolean
) {
    val bg = if (active) {
        MaterialTheme.colorScheme.tertiaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val fg = if (active) {
        MaterialTheme.colorScheme.onTertiaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(shape = CircleShape, color = bg) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(fg)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = fg
            )
        }
    }
}

@Composable
private fun HudToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
