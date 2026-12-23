package com.hambalapps.agymobile.ui.desktop

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Difference
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.ViewSidebar
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hambalapps.agymobile.ui.chat.ActiveChatTabUi
import com.hambalapps.agymobile.ui.chat.ActiveSheet
import com.hambalapps.agymobile.ui.chat.BrowserUrlBanner
import com.hambalapps.agymobile.ui.chat.ChatUiState
import com.hambalapps.agymobile.ui.chat.ChatViewModel
import com.hambalapps.agymobile.ui.chat.EmptyChatHero
import com.hambalapps.agymobile.ui.chat.FilePathReference
import com.hambalapps.agymobile.ui.chat.FloatingComposerSection
import com.hambalapps.agymobile.ui.chat.MessageBubbleItem
import com.hambalapps.agymobile.ui.chat.RightDrawerTab
import com.hambalapps.agymobile.ui.chat.SlashCommandPalette
import com.hambalapps.agymobile.ui.chat.SlashCommandSpec
import com.hambalapps.agymobile.ui.chat.StatusNoticeBanner
import com.hambalapps.agymobile.ui.components.BridgeConnectionState
import com.hambalapps.agymobile.ui.sheets.ArtifactReviewContent
import com.hambalapps.agymobile.ui.sheets.DiffViewerContent
import com.hambalapps.agymobile.ui.sheets.FilePreviewContent
import com.hambalapps.agymobile.ui.sheets.SessionsSidebarBody
import com.hambalapps.agymobile.ui.sheets.TasksPaneBody
import com.hambalapps.agymobile.ui.sheets.TerminalPaneContent
import com.hambalapps.agymobile.ui.theme.M3ExpressiveMotion
import com.hambalapps.agymobile.ui.theme.M3ExpressiveShape

enum class DesktopInspectorTab {
    TASKS,
    BTW,
    DIFF,
    ARTIFACTS,
    FILE
}

@Composable
fun DesktopWorkspaceLayout(
    state: ChatUiState,
    viewModel: ChatViewModel,
    listState: LazyListState,
    sessionListKey: String = state.sessionId ?: "__pending_session__",
    showSlashPalette: Boolean,
    filteredCommands: List<SlashCommandSpec>,
    sidebarOpen: Boolean,
    onToggleSidebar: () -> Unit,
    inspectorOpen: Boolean,
    inspectorTab: DesktopInspectorTab,
    onOpenInspector: (DesktopInspectorTab) -> Unit,
    onCloseInspector: () -> Unit,
    terminalDockOpen: Boolean,
    onToggleTerminalDock: () -> Unit,
    previewFileRef: FilePathReference?,
    onFileLinkClick: (FilePathReference) -> Unit,
    onRequestVoice: () -> Unit,
    onAttachImages: () -> Unit,
    onAttachFiles: () -> Unit,
    onPickSystemFolder: ((String) -> Unit) -> Unit
) {
    val density = LocalDensity.current
    var terminalHeightDp by remember { mutableStateOf(260.dp) }
    var inspectorWidthDp by remember { mutableStateOf(380.dp) }

    val activeTaskCount = state.runningTasks.size + state.activeSubagents.count {
        it.status.equals("running", ignoreCase = true) ||
            it.status.equals("in_progress", ignoreCase = true)
    }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val mod = event.isCtrlPressed || event.isMetaPressed
                when {
                    event.key == Key.Escape -> {
                        when {
                            state.activeSheet != ActiveSheet.NONE -> {
                                viewModel.closeSheet()
                                true
                            }
                            showSlashPalette -> {
                                viewModel.updateComposerText("")
                                true
                            }
                            else -> false
                        }
                    }
                    mod && event.key == Key.N -> {
                        viewModel.startFreshChat()
                        true
                    }
                    mod && event.key == Key.B -> {
                        onToggleSidebar()
                        true
                    }
                    mod && (event.key == Key.J || event.key == Key.Grave) -> {
                        onToggleTerminalDock()
                        true
                    }
                    mod && event.isShiftPressed && event.key == Key.D -> {
                        viewModel.refreshDiff()
                        onOpenInspector(DesktopInspectorTab.DIFF)
                        true
                    }
                    mod && event.key == Key.M -> {
                        viewModel.openSheet(ActiveSheet.MODE_MODEL)
                        true
                    }
                    mod && event.key == Key.Comma -> {
                        viewModel.openSheet(ActiveSheet.SETTINGS)
                        true
                    }
                    mod && event.key == Key.K -> {
                        viewModel.updateComposerText("/")
                        true
                    }
                    else -> false
                }
            }
    ) {
        // Left Docked Sessions Sidebar
        AnimatedVisibility(
            visible = sidebarOpen,
            enter = fadeIn() + expandHorizontally(M3ExpressiveMotion.adaptiveSpatialFast()),
            exit = fadeOut() + shrinkHorizontally(M3ExpressiveMotion.adaptiveSpatialFast())
        ) {
            Row(modifier = Modifier.fillMaxHeight()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier
                        .width(296.dp)
                        .fillMaxHeight()
                ) {
                    SessionsSidebarBody(
                        workspaceCwd = state.workspaceCwd,
                        engineHomePath = viewModel.engineHomePath,
                        profiles = state.preferences?.profiles.orEmpty(),
                        activeProfileId = state.activeProfile?.id,
                        sessions = state.filteredSessionsForActiveWorkspace,
                        onNewChat = viewModel::startFreshChat,
                        onForkChat = viewModel::forkConversation,
                        onSelectProfile = viewModel::selectProfile,
                        onChangeWorkspace = viewModel::changeWorkspaceCwd,
                        onLoadSession = { viewModel.loadSavedSession(it) },
                        onOpenSheet = { sheet ->
                            when (sheet) {
                                ActiveSheet.DIFF -> {
                                    viewModel.refreshDiff()
                                    onOpenInspector(DesktopInspectorTab.DIFF)
                                }
                                ActiveSheet.ARTIFACT -> onOpenInspector(DesktopInspectorTab.ARTIFACTS)
                                ActiveSheet.TERMINAL -> onToggleTerminalDock()
                                else -> viewModel.openSheet(sheet)
                            }
                        },
                        onOpenTerminal = onToggleTerminalDock,
                        onCloseDrawer = onToggleSidebar,
                        isSignedIn = state.standaloneSignedIn || state.sessionId != null,
                        onLogout = viewModel::logoutFromAgent,
                        projects = state.preferences?.projects.orEmpty(),
                        activeProjectId = state.preferences?.activeProjectId,
                        onSelectProject = viewModel::selectProject,
                        onSelectNoProject = viewModel::selectNoProject,
                        onSaveProject = viewModel::saveProject,
                        onDeleteProject = viewModel::deleteProject,
                        onPickSystemFolder = onPickSystemFolder,
                        currentSessionId = state.sessionId,
                        activeChatTabs = state.activeChatTabs,
                        onSwitchLiveSession = { viewModel.switchToLiveSession(it) },
                        onCloseLiveSession = viewModel::closeLiveSession,
                        showCloseButton = false
                    )
                }
                VerticalDivider(
                    thickness = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                )
            }
        }

        // Center Column: Top Bar + Chat + Composer + Collapsible Terminal Dock
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        ) {
            DesktopTopBar(
                state = state,
                sidebarOpen = sidebarOpen,
                inspectorOpen = inspectorOpen,
                inspectorTab = inspectorTab,
                terminalDockOpen = terminalDockOpen,
                activeTaskCount = activeTaskCount,
                onToggleSidebar = onToggleSidebar,
                onSelectLiveSession = { viewModel.switchToLiveSession(it) },
                onCloseLiveSession = viewModel::closeLiveSession,
                onNewChat = viewModel::startFreshChat,
                onOpenModeSheet = { viewModel.openSheet(ActiveSheet.MODE_MODEL) },
                onToggleTerminalDock = onToggleTerminalDock,
                onToggleInspector = {
                    if (inspectorOpen) onCloseInspector()
                    else onOpenInspector(DesktopInspectorTab.TASKS)
                },
                onOpenMcpSheet = { viewModel.openSheet(ActiveSheet.AGENTS_MCP) },
                onOpenSettings = { viewModel.openSheet(ActiveSheet.SETTINGS) }
            )

            HorizontalDivider(
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                AnimatedVisibility(
                    visible = state.statusBanner != null,
                    enter = fadeIn() + expandVertically(M3ExpressiveMotion.adaptiveSpatialFast()),
                    exit = fadeOut() + shrinkVertically(M3ExpressiveMotion.adaptiveSpatialFast())
                ) {
                    Box(modifier = Modifier.widthIn(max = 880.dp)) {
                        StatusNoticeBanner(
                            message = state.statusBanner.orEmpty(),
                            showShellAction = state.statusBanner.orEmpty().contains("agy", ignoreCase = true),
                            onReconnect = viewModel::reconnect,
                            onOpenTerminal = onToggleTerminalDock,
                            onOpenSettings = { viewModel.openSheet(ActiveSheet.SETTINGS) }
                        )
                    }
                }

                AnimatedVisibility(
                    visible = state.pendingBrowserUrl != null,
                    enter = fadeIn() + expandVertically(M3ExpressiveMotion.adaptiveSpatialFast()),
                    exit = fadeOut() + shrinkVertically(M3ExpressiveMotion.adaptiveSpatialFast())
                ) {
                    Box(modifier = Modifier.widthIn(max = 880.dp)) {
                        BrowserUrlBanner(
                            url = state.pendingBrowserUrl.orEmpty(),
                            onOpen = {
                                val url = state.pendingBrowserUrl
                                if (!url.isNullOrBlank()) {
                                    viewModel.openUrlInBrowser(url, force = true)
                                }
                                viewModel.dismissPendingBrowserUrl()
                            },
                            onDismiss = viewModel::dismissPendingBrowserUrl
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clipToBounds(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    if (state.messages.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .widthIn(max = 880.dp)
                                .fillMaxSize()
                        ) {
                            EmptyChatHero(
                                state = state,
                                onQuickPrompt = { prompt -> viewModel.sendPrompt(prompt) },
                                onPrefillPrompt = viewModel::updateComposerText,
                                onStartStandaloneEngine = { includeToolchain ->
                                    viewModel.startStandaloneEngine(includeToolchain)
                                },
                                onUpdateStandaloneAgy = viewModel::updateStandaloneAgy,
                                onInstallToolchain = viewModel::installStandaloneToolchain,
                                onOpenAuth = { viewModel.openSheet(ActiveSheet.AUTH) },
                                onOpenMarketplace = { viewModel.openSheet(ActiveSheet.AGENTS_MCP) },
                                onOpenTerminal = onToggleTerminalDock,
                                onOpenSettings = { viewModel.openSheet(ActiveSheet.SETTINGS) }
                            )
                        }
                    } else {
                        key(sessionListKey) {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier
                                    .widthIn(max = 880.dp)
                                    .fillMaxSize(),
                                contentPadding = PaddingValues(
                                    start = 20.dp,
                                    end = 20.dp,
                                    top = 14.dp,
                                    bottom = 18.dp
                                ),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                items(state.messages, key = { it.id }) { msg ->
                                    MessageBubbleItem(
                                        message = msg,
                                        onOpenDiff = {
                                            viewModel.refreshDiff()
                                            onOpenInspector(DesktopInspectorTab.DIFF)
                                        },
                                        onUndo = { viewModel.undoFromMessage(msg.id) },
                                        workspaceCwd = state.workspaceCwd,
                                        engineHome = viewModel.engineHomePath,
                                        onFileLinkClick = onFileLinkClick
                                    )
                                }
                            }
                        }
                    }

                    SlashCommandPalette(
                        visible = showSlashPalette,
                        commands = filteredCommands,
                        onSelect = viewModel::onSlashCommandPicked,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .widthIn(max = 880.dp)
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                    )
                }

                Box(
                    modifier = Modifier
                        .widthIn(max = 880.dp)
                        .fillMaxWidth()
                ) {
                    FloatingComposerSection(
                        state = state,
                        onTextChange = viewModel::updateComposerText,
                        onSend = { viewModel.sendPrompt() },
                        onStop = viewModel::cancelTurn,
                        onSendQueuedMessageNow = viewModel::sendQueuedMessageNow,
                        onRemoveQueuedMessage = viewModel::removeQueuedMessage,
                        onAttachImages = onAttachImages,
                        onAttachFiles = onAttachFiles,
                        onRemoveAttachment = viewModel::removeAttachment,
                        onSlashTap = { viewModel.updateComposerText("/") },
                        onVoiceTap = onRequestVoice,
                        onOpenModeSheet = { viewModel.openSheet(ActiveSheet.MODE_MODEL) },
                        onOpenDiffSheet = {
                            viewModel.refreshDiff()
                            onOpenInspector(DesktopInspectorTab.DIFF)
                        },
                        onOpenArtifactSheet = { onOpenInspector(DesktopInspectorTab.ARTIFACTS) },
                        onOpenTerminal = onToggleTerminalDock,
                        onOpenTasksDrawer = { onOpenInspector(DesktopInspectorTab.TASKS) },
                        isDesktop = true,
                        onSubmitSlashFirst = if (showSlashPalette && filteredCommands.isNotEmpty()) {
                            { viewModel.onSlashCommandPicked(filteredCommands.first()) }
                        } else {
                            null
                        }
                    )
                }
            }

            // Collapsible & Resizable Bottom Terminal Dock
            AnimatedVisibility(
                visible = terminalDockOpen,
                enter = fadeIn() + expandVertically(M3ExpressiveMotion.adaptiveSpatialFast()),
                exit = fadeOut() + shrinkVertically(M3ExpressiveMotion.adaptiveSpatialFast())
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(terminalHeightDp)
                ) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        // Horizontal drag-resize handle
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(10.dp)
                                .pointerInput(Unit) {
                                    detectDragGestures { change, dragAmount ->
                                        change.consume()
                                        val deltaDp = with(density) { dragAmount.y.toDp() }
                                        terminalHeightDp = (terminalHeightDp - deltaDp).coerceIn(180.dp, 520.dp)
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(1.dp)
                                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                            )
                            Box(
                                modifier = Modifier
                                    .width(42.dp)
                                    .height(3.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))
                            )
                        }

                        TerminalPaneContent(
                            ptyClient = viewModel.ptyClient,
                            pendingCommand = state.terminalPendingCommand,
                            openedForAuth = state.openedTerminalForAuth,
                            onConsumedPendingCommand = viewModel::clearTerminalPendingCommand,
                            onDoneAuthReconnect = viewModel::finishTerminalAuthAndReconnect,
                            onOpenUrl = viewModel::openUrlInBrowser,
                            isStandalone = state.activeProfile?.isStandalone ?: false,
                            standaloneToolchainInstalled = state.standaloneToolchainInstalled,
                            onUpdateStandaloneAgy = viewModel::updateStandaloneAgy,
                            onInstallToolchain = viewModel::installStandaloneToolchain,
                            isDocked = true,
                            onClose = onToggleTerminalDock,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 14.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }

        // Right Docked & Resizable Inspector Pane
        AnimatedVisibility(
            visible = inspectorOpen,
            enter = fadeIn() + expandHorizontally(
                animationSpec = M3ExpressiveMotion.adaptiveSpatialFast(),
                expandFrom = Alignment.End
            ),
            exit = fadeOut() + shrinkHorizontally(
                animationSpec = M3ExpressiveMotion.adaptiveSpatialFast(),
                shrinkTowards = Alignment.End
            )
        ) {
            Row(modifier = Modifier.fillMaxHeight()) {
                // Vertical drag-resize handle
                Box(
                    modifier = Modifier
                        .width(6.dp)
                        .fillMaxHeight()
                        .pointerInput(Unit) {
                            detectDragGestures { change, dragAmount ->
                                change.consume()
                                val deltaDp = with(density) { dragAmount.x.toDp() }
                                inspectorWidthDp = (inspectorWidthDp - deltaDp).coerceIn(300.dp, 560.dp)
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    VerticalDivider(
                        thickness = 1.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                    )
                }

                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier
                        .width(inspectorWidthDp)
                        .fillMaxHeight()
                ) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        DesktopInspectorTabStrip(
                            activeTab = inspectorTab,
                            runningTaskCount = activeTaskCount,
                            btwStreaming = state.btwIsStreaming,
                            diffFileCount = state.diffFiles.size,
                            artifactCount = state.artifacts.size,
                            hasPreviewFile = previewFileRef != null,
                            previewFileName = previewFileRef?.basename,
                            onSelectTab = { tab ->
                                if (tab == DesktopInspectorTab.DIFF) viewModel.refreshDiff()
                                if (tab == DesktopInspectorTab.TASKS) viewModel.selectRightDrawerTab(RightDrawerTab.TASKS)
                                if (tab == DesktopInspectorTab.BTW) viewModel.selectRightDrawerTab(RightDrawerTab.BTW)
                                onOpenInspector(tab)
                            },
                            onClose = onCloseInspector
                        )
                        HorizontalDivider(
                            thickness = 1.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                        )

                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                            when (inspectorTab) {
                                DesktopInspectorTab.TASKS -> {
                                    TasksPaneBody(
                                        state = state.copy(rightDrawerTab = RightDrawerTab.TASKS),
                                        onStopTurn = viewModel::cancelTurn,
                                        onOpenDiff = {
                                            viewModel.refreshDiff()
                                            onOpenInspector(DesktopInspectorTab.DIFF)
                                        },
                                        onClose = onCloseInspector,
                                        onSelectTab = { rt ->
                                            viewModel.selectRightDrawerTab(rt)
                                            onOpenInspector(
                                                if (rt == RightDrawerTab.BTW) DesktopInspectorTab.BTW
                                                else DesktopInspectorTab.TASKS
                                            )
                                        },
                                        onBtwInputChange = viewModel::updateBtwInputText,
                                        onSendBtw = viewModel::sendBtwMessage,
                                        onStopBtw = viewModel::stopBtwTurn,
                                        onClearBtw = viewModel::clearBtwChat,
                                        onFileLinkClick = onFileLinkClick,
                                        isDocked = true
                                    )
                                }
                                DesktopInspectorTab.BTW -> {
                                    TasksPaneBody(
                                        state = state.copy(rightDrawerTab = RightDrawerTab.BTW),
                                        onStopTurn = viewModel::cancelTurn,
                                        onOpenDiff = {
                                            viewModel.refreshDiff()
                                            onOpenInspector(DesktopInspectorTab.DIFF)
                                        },
                                        onClose = onCloseInspector,
                                        onSelectTab = { rt ->
                                            viewModel.selectRightDrawerTab(rt)
                                            onOpenInspector(
                                                if (rt == RightDrawerTab.BTW) DesktopInspectorTab.BTW
                                                else DesktopInspectorTab.TASKS
                                            )
                                        },
                                        onBtwInputChange = viewModel::updateBtwInputText,
                                        onSendBtw = viewModel::sendBtwMessage,
                                        onStopBtw = viewModel::stopBtwTurn,
                                        onClearBtw = viewModel::clearBtwChat,
                                        onFileLinkClick = onFileLinkClick,
                                        isDocked = true
                                    )
                                }
                                DesktopInspectorTab.DIFF -> {
                                    DiffViewerContent(
                                        files = state.diffFiles,
                                        onRefresh = viewModel::refreshDiff,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(horizontal = 14.dp, vertical = 12.dp)
                                    )
                                }
                                DesktopInspectorTab.ARTIFACTS -> {
                                    ArtifactReviewContent(
                                        artifacts = state.artifacts,
                                        selectedArtifactId = state.selectedArtifactId,
                                        onDecision = viewModel::approveArtifact,
                                        onFileLinkClick = onFileLinkClick,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(horizontal = 14.dp, vertical = 12.dp)
                                    )
                                }
                                DesktopInspectorTab.FILE -> {
                                    if (previewFileRef != null) {
                                        FilePreviewContent(
                                            fileRef = previewFileRef,
                                            workspaceCwd = state.workspaceCwd,
                                            engineHome = viewModel.engineHomePath,
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .padding(horizontal = 14.dp, vertical = 12.dp)
                                        )
                                    } else {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .padding(18.dp),
                                            verticalArrangement = Arrangement.Center,
                                            horizontalAlignment = Alignment.CenterHorizontally
                                        ) {
                                            Text(
                                                text = "Click a file link in chat to preview it here.",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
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
private fun DesktopTopBar(
    state: ChatUiState,
    sidebarOpen: Boolean,
    inspectorOpen: Boolean,
    inspectorTab: DesktopInspectorTab,
    terminalDockOpen: Boolean,
    activeTaskCount: Int,
    onToggleSidebar: () -> Unit,
    onSelectLiveSession: (String) -> Unit,
    onCloseLiveSession: (String) -> Unit,
    onNewChat: () -> Unit,
    onOpenModeSheet: () -> Unit,
    onToggleTerminalDock: () -> Unit,
    onToggleInspector: () -> Unit,
    onOpenMcpSheet: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val statusDotColor = when (state.connectionState) {
        BridgeConnectionState.CONNECTED -> MaterialTheme.colorScheme.tertiary
        BridgeConnectionState.CONNECTING -> MaterialTheme.colorScheme.primary
        BridgeConnectionState.ERROR -> MaterialTheme.colorScheme.error
        BridgeConnectionState.DISCONNECTED -> MaterialTheme.colorScheme.outline
    }
    val modelPillLabel = state.activeModelLabel
        .takeIf { it != "connect to load" }
        ?: (state.activeProfile?.name ?: "Antigravity")
    val activeProjectName = state.preferences?.activeProject?.name ?: "General"

    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            IconButton(
                onClick = onToggleSidebar,
                modifier = Modifier.size(38.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.ViewSidebar,
                    contentDescription = "Toggle sessions sidebar",
                    tint = if (sidebarOpen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Active project badge
            Surface(
                shape = M3ExpressiveShape.Full,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                )
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Folder,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = activeProjectName,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 140.dp)
                    )
                }
            }

            // Live session tab strip
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                state.activeChatTabs.forEach { tab ->
                    DesktopSessionTabChip(
                        tab = tab,
                        onSelect = { onSelectLiveSession(tab.sessionId) },
                        onClose = { onCloseLiveSession(tab.sessionId) }
                    )
                }
                IconButton(
                    onClick = onNewChat,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "New chat (Ctrl+N)",
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // Model & Mode selector pill
            Surface(
                onClick = onOpenModeSheet,
                shape = M3ExpressiveShape.Full,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                )
            ) {
                Row(
                    modifier = Modifier
                        .defaultMinSize(minHeight = 36.dp)
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(statusDotColor)
                    )
                    Text(
                        text = modelPillLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 180.dp)
                    )
                    Icon(
                        imageVector = Icons.Rounded.ExpandMore,
                        contentDescription = "Select model and mode",
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Quick dock toggles
            IconButton(
                onClick = onToggleTerminalDock,
                modifier = Modifier.size(38.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Terminal,
                    contentDescription = "Toggle terminal (Ctrl+`)",
                    tint = if (terminalDockOpen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Box {
                IconButton(
                    onClick = onToggleInspector,
                    modifier = Modifier.size(38.dp)
                ) {
                    Icon(
                        imageVector = when {
                            inspectorOpen && inspectorTab == DesktopInspectorTab.DIFF -> Icons.Rounded.Difference
                            inspectorOpen && inspectorTab == DesktopInspectorTab.BTW -> Icons.Rounded.Forum
                            else -> Icons.Rounded.Schedule
                        },
                        contentDescription = "Toggle inspector panel",
                        tint = if (inspectorOpen || activeTaskCount > 0 || state.isStreaming) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                if (activeTaskCount > 0) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 6.dp, end = 6.dp)
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                    )
                }
            }

            IconButton(
                onClick = onOpenMcpSheet,
                modifier = Modifier.size(38.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Extension,
                    contentDescription = "Plugins, Agents & MCP",
                    tint = if (state.activeSheet == ActiveSheet.AGENTS_MCP) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }

            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier.size(38.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = "Settings (Ctrl+,)",
                    tint = if (state.activeSheet == ActiveSheet.SETTINGS) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        }
    }
}

@Composable
private fun DesktopSessionTabChip(
    tab: ActiveChatTabUi,
    onSelect: () -> Unit,
    onClose: () -> Unit
) {
    val bgColor = if (tab.isCurrent) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainer
    }
    val fgColor = if (tab.isCurrent) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        onClick = onSelect,
        shape = RoundedCornerShape(10.dp),
        color = bgColor,
        border = BorderStroke(
            width = 1.dp,
            color = if (tab.isCurrent) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
            }
        )
    ) {
        Row(
            modifier = Modifier
                .defaultMinSize(minHeight = 32.dp)
                .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (tab.isStreaming || tab.runningTaskCount > 0 || tab.hasUnreadUpdate) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(
                            if (tab.isStreaming || tab.runningTaskCount > 0) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.tertiary
                            }
                        )
                )
            }
            Text(
                text = tab.title.ifBlank { "Chat" },
                style = MaterialTheme.typography.labelMedium,
                color = fgColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 150.dp)
            )
            IconButton(
                onClick = onClose,
                modifier = Modifier.size(22.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Close tab",
                    modifier = Modifier.size(13.dp),
                    tint = fgColor.copy(alpha = 0.8f)
                )
            }
        }
    }
}

@Composable
private fun DesktopInspectorTabStrip(
    activeTab: DesktopInspectorTab,
    runningTaskCount: Int,
    btwStreaming: Boolean,
    diffFileCount: Int,
    artifactCount: Int,
    hasPreviewFile: Boolean,
    previewFileName: String?,
    onSelectTab: (DesktopInspectorTab) -> Unit,
    onClose: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            InspectorTabPill(
                label = if (runningTaskCount > 0) "Tasks ($runningTaskCount)" else "Tasks",
                selected = activeTab == DesktopInspectorTab.TASKS,
                onClick = { onSelectTab(DesktopInspectorTab.TASKS) }
            )
            InspectorTabPill(
                label = if (btwStreaming) "BTW •" else "BTW",
                selected = activeTab == DesktopInspectorTab.BTW,
                onClick = { onSelectTab(DesktopInspectorTab.BTW) }
            )
            InspectorTabPill(
                label = if (diffFileCount > 0) "Diff ($diffFileCount)" else "Diff",
                selected = activeTab == DesktopInspectorTab.DIFF,
                onClick = { onSelectTab(DesktopInspectorTab.DIFF) }
            )
            if (artifactCount > 0 || activeTab == DesktopInspectorTab.ARTIFACTS) {
                InspectorTabPill(
                    label = "Plan",
                    selected = activeTab == DesktopInspectorTab.ARTIFACTS,
                    onClick = { onSelectTab(DesktopInspectorTab.ARTIFACTS) }
                )
            }
            if (hasPreviewFile || activeTab == DesktopInspectorTab.FILE) {
                InspectorTabPill(
                    label = previewFileName ?: "File",
                    selected = activeTab == DesktopInspectorTab.FILE,
                    icon = Icons.Rounded.Description,
                    onClick = { onSelectTab(DesktopInspectorTab.FILE) }
                )
            }
        }
        IconButton(
            onClick = onClose,
            modifier = Modifier.size(32.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Close inspector",
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun InspectorTabPill(
    label: String,
    selected: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = M3ExpressiveShape.Full,
        color = if (selected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) {
                    MaterialTheme.colorScheme.onSecondaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 120.dp)
            )
        }
    }
}
