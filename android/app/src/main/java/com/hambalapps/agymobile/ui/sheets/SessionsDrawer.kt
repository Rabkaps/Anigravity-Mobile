package com.hambalapps.agymobile.ui.sheets

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CallSplit
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Login
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hambalapps.agymobile.R
import com.hambalapps.agymobile.data.acp.SessionSummary
import com.hambalapps.agymobile.data.local.ConnectionProfile
import com.hambalapps.agymobile.data.local.LocalProject
import com.hambalapps.agymobile.ui.chat.ActiveChatTabUi
import com.hambalapps.agymobile.ui.chat.ActiveSheet
import com.hambalapps.agymobile.ui.chat.detectTextDirection
import com.hambalapps.agymobile.ui.chat.shortenDisplayPath
import com.hambalapps.agymobile.ui.theme.M3ExpressiveMotion
import com.hambalapps.agymobile.ui.theme.M3ExpressiveShape
import androidx.compose.runtime.produceState
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class FolderPickerTarget {
    WORKSPACE_CWD,
    NEW_PROJECT_ROOT,
    NEW_PROJECT_EXTRA
}

@Composable
fun SessionsDrawerContent(
    workspaceCwd: String,
    engineHomePath: String = "",
    profiles: List<ConnectionProfile>,
    activeProfileId: String?,
    sessions: List<SessionSummary>,
    onNewChat: () -> Unit,
    onForkChat: () -> Unit,
    onSelectProfile: (String) -> Unit,
    onChangeWorkspace: (String) -> Unit,
    onLoadSession: (String) -> Unit,
    onOpenSheet: (ActiveSheet) -> Unit,
    onOpenTerminal: () -> Unit,
    onCloseDrawer: () -> Unit,
    isSignedIn: Boolean = false,
    onLogout: () -> Unit = {},
    projects: List<LocalProject> = emptyList(),
    activeProjectId: String? = null,
    onSelectProject: (String) -> Unit = {},
    onSelectNoProject: () -> Unit = {},
    onSaveProject: (name: String, rootDir: String, extraDirs: List<String>, existingId: String?) -> Unit = { _, _, _, _ -> },
    onDeleteProject: (String) -> Unit = {},
    onPickSystemFolder: ((String) -> Unit) -> Unit = {},
    currentSessionId: String? = null,
    activeChatTabs: List<ActiveChatTabUi> = emptyList(),
    onSwitchLiveSession: (String) -> Unit = {},
    onCloseLiveSession: (String) -> Unit = {}
) {
    ModalDrawerSheet(
        modifier = Modifier.width(312.dp),
        drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        SessionsSidebarBody(
            workspaceCwd = workspaceCwd,
            engineHomePath = engineHomePath,
            profiles = profiles,
            activeProfileId = activeProfileId,
            sessions = sessions,
            onNewChat = onNewChat,
            onForkChat = onForkChat,
            onSelectProfile = onSelectProfile,
            onChangeWorkspace = onChangeWorkspace,
            onLoadSession = onLoadSession,
            onOpenSheet = onOpenSheet,
            onOpenTerminal = onOpenTerminal,
            onCloseDrawer = onCloseDrawer,
            isSignedIn = isSignedIn,
            onLogout = onLogout,
            projects = projects,
            activeProjectId = activeProjectId,
            onSelectProject = onSelectProject,
            onSelectNoProject = onSelectNoProject,
            onSaveProject = onSaveProject,
            onDeleteProject = onDeleteProject,
            onPickSystemFolder = onPickSystemFolder,
            currentSessionId = currentSessionId,
            activeChatTabs = activeChatTabs,
            onSwitchLiveSession = onSwitchLiveSession,
            onCloseLiveSession = onCloseLiveSession,
            showCloseButton = true
        )
    }
}

@Composable
fun SessionsSidebarBody(
    workspaceCwd: String,
    engineHomePath: String = "",
    profiles: List<ConnectionProfile>,
    activeProfileId: String?,
    sessions: List<SessionSummary>,
    onNewChat: () -> Unit,
    onForkChat: () -> Unit,
    onSelectProfile: (String) -> Unit,
    onChangeWorkspace: (String) -> Unit,
    onLoadSession: (String) -> Unit,
    onOpenSheet: (ActiveSheet) -> Unit,
    onOpenTerminal: () -> Unit,
    onCloseDrawer: () -> Unit,
    isSignedIn: Boolean = false,
    onLogout: () -> Unit = {},
    projects: List<LocalProject> = emptyList(),
    activeProjectId: String? = null,
    onSelectProject: (String) -> Unit = {},
    onSelectNoProject: () -> Unit = {},
    onSaveProject: (name: String, rootDir: String, extraDirs: List<String>, existingId: String?) -> Unit = { _, _, _, _ -> },
    onDeleteProject: (String) -> Unit = {},
    onPickSystemFolder: ((String) -> Unit) -> Unit = {},
    currentSessionId: String? = null,
    activeChatTabs: List<ActiveChatTabUi> = emptyList(),
    onSwitchLiveSession: (String) -> Unit = {},
    onCloseLiveSession: (String) -> Unit = {},
    showCloseButton: Boolean = true,
    modifier: Modifier = Modifier
) {
    var workspaceExpanded by remember { mutableStateOf(false) }
    var cwdInput by remember(workspaceCwd) { mutableStateOf(workspaceCwd) }
    var showProjectForm by remember { mutableStateOf(false) }
    var editingProjectId by remember { mutableStateOf<String?>(null) }
    var newProjName by remember { mutableStateOf("") }
    var newProjRoot by remember(workspaceCwd) { mutableStateOf(workspaceCwd) }
    var newProjExtras by remember { mutableStateOf("") }
    var pendingDeleteProject by remember { mutableStateOf<LocalProject?>(null) }
    var sessionSearchQuery by remember { mutableStateOf("") }
    var pickerTarget by remember { mutableStateOf<FolderPickerTarget?>(null) }

    val activeProject = projects.firstOrNull { it.id == activeProjectId }
    val activeWorkspaceTitle = activeProject?.name ?: "General (No project)"
    val activeWorkspaceSubtitle = shortenDisplayPath(workspaceCwd, engineHome = engineHomePath)
    val liveSessionIds = remember(activeChatTabs) { activeChatTabs.map { it.sessionId }.toSet() }
    val filteredSessions = remember(sessions, sessionSearchQuery) {
        val q = sessionSearchQuery.trim().lowercase()
        val deduped = sessions.distinctBy { it.id }
        if (q.isEmpty()) deduped
        else deduped.filter {
            it.title.lowercase().contains(q) || it.cwd.lowercase().contains(q)
        }
    }

    Column(
        modifier = modifier
            .fillMaxHeight()
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
            // Top Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_antigravity_logo),
                        contentDescription = "Antigravity",
                        modifier = Modifier.size(28.dp)
                    )
                    Text(
                        text = "Antigravity",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                if (showCloseButton) {
                    IconButton(onClick = onCloseDrawer, modifier = Modifier.size(44.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close drawer")
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // Primary Action Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = {
                        onNewChat()
                        onCloseDrawer()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp),
                    shape = M3ExpressiveShape.Full
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("New chat")
                }
                FilledTonalIconButton(
                    onClick = {
                        onForkChat()
                        onCloseDrawer()
                    },
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(Icons.Rounded.CallSplit, contentDescription = "Fork chat")
                }
            }

            Spacer(Modifier.height(12.dp))

            // Collapsible Active Workspace Card
            Surface(
                onClick = { workspaceExpanded = !workspaceExpanded },
                modifier = Modifier.fillMaxWidth(),
                shape = M3ExpressiveShape.LargeIncreased,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = if (activeProject != null) Icons.Rounded.Folder else Icons.Rounded.ChatBubbleOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "WORKSPACE",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = activeWorkspaceTitle,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (activeWorkspaceSubtitle.isNotBlank()) {
                            Text(
                                text = activeWorkspaceSubtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Icon(
                        imageVector = if (workspaceExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = if (workspaceExpanded) "Collapse workspace" else "Switch workspace",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // 1-tap horizontal Project selector strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = activeProject == null,
                    onClick = {
                        onSelectNoProject()
                        onCloseDrawer()
                    },
                    label = { Text("General", maxLines = 1) },
                    leadingIcon = {
                        Icon(
                            Icons.Rounded.ChatBubbleOutline,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                )
                projects.forEach { project ->
                    FilterChip(
                        selected = project.id == activeProjectId,
                        onClick = {
                            onSelectProject(project.id)
                            onCloseDrawer()
                        },
                        label = { Text(project.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingIcon = {
                            Icon(
                                Icons.Rounded.Folder,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    )
                }
                AssistChip(
                    onClick = {
                        editingProjectId = null
                        newProjName = ""
                        newProjRoot = workspaceCwd
                        newProjExtras = ""
                        showProjectForm = true
                        workspaceExpanded = true
                    },
                    label = { Text("+ New", maxLines = 1) }
                )
            }

            AnimatedVisibility(
                visible = workspaceExpanded,
                enter = fadeIn() + expandVertically(M3ExpressiveMotion.adaptiveSpatialFast()),
                exit = fadeOut() + shrinkVertically(M3ExpressiveMotion.adaptiveSpatialFast())
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 300.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = cwdInput,
                        onValueChange = { cwdInput = it },
                        label = { Text("Folder path") },
                        singleLine = true,
                        trailingIcon = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { pickerTarget = FolderPickerTarget.WORKSPACE_CWD }) {
                                    Icon(
                                        Icons.Rounded.FolderOpen,
                                        contentDescription = "Browse folder"
                                    )
                                }
                                FilledTonalButton(
                                    onClick = {
                                        onChangeWorkspace(cwdInput)
                                        onCloseDrawer()
                                    },
                                    shape = M3ExpressiveShape.Full,
                                    modifier = Modifier.padding(end = 4.dp)
                                ) {
                                    Text("Set")
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = M3ExpressiveShape.Large
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Projects", style = MaterialTheme.typography.labelLarge)
                        TextButton(
                            onClick = {
                                if (showProjectForm) {
                                    showProjectForm = false
                                    editingProjectId = null
                                } else {
                                    editingProjectId = null
                                    newProjName = ""
                                    newProjRoot = workspaceCwd
                                    newProjExtras = ""
                                    showProjectForm = true
                                }
                            }
                        ) {
                            Text(if (showProjectForm) "Cancel" else "+ New")
                        }
                    }

                    if (showProjectForm) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = M3ExpressiveShape.Large,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = if (editingProjectId != null) "Edit Project" else "New Project",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                OutlinedTextField(
                                    value = newProjName,
                                    onValueChange = { newProjName = it },
                                    label = { Text("Project Name") },
                                    placeholder = { Text("e.g. MyApp") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = M3ExpressiveShape.Large
                                )
                                OutlinedTextField(
                                    value = newProjRoot,
                                    onValueChange = { newProjRoot = it },
                                    label = { Text("Primary Folder") },
                                    singleLine = true,
                                    trailingIcon = {
                                        IconButton(onClick = { pickerTarget = FolderPickerTarget.NEW_PROJECT_ROOT }) {
                                            Icon(
                                                Icons.Rounded.FolderOpen,
                                                contentDescription = "Browse primary folder"
                                            )
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = M3ExpressiveShape.Large
                                )
                                OutlinedTextField(
                                    value = newProjExtras,
                                    onValueChange = { newProjExtras = it },
                                    label = { Text("Extra Folders (--add-dir)") },
                                    placeholder = { Text("Optional, comma-separated") },
                                    singleLine = true,
                                    trailingIcon = {
                                        IconButton(onClick = { pickerTarget = FolderPickerTarget.NEW_PROJECT_EXTRA }) {
                                            Icon(
                                                Icons.Rounded.FolderOpen,
                                                contentDescription = "Browse extra folder"
                                            )
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = M3ExpressiveShape.Large
                                )
                                Button(
                                    onClick = {
                                        val extras = newProjExtras.split(",")
                                            .map { it.trim() }
                                            .filter { it.isNotBlank() }
                                        onSaveProject(newProjName, newProjRoot, extras, editingProjectId)
                                        newProjName = ""
                                        newProjExtras = ""
                                        editingProjectId = null
                                        showProjectForm = false
                                        onCloseDrawer()
                                    },
                                    enabled = newProjName.isNotBlank() && newProjRoot.isNotBlank(),
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = M3ExpressiveShape.Full
                                ) {
                                    Text(if (editingProjectId != null) "Save Changes" else "Create & Open")
                                }
                            }
                        }
                    }

                    NavigationDrawerItem(
                        icon = { Icon(Icons.Rounded.ChatBubbleOutline, contentDescription = null) },
                        label = {
                            Text(
                                "General (No project)",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        selected = activeProject == null,
                        onClick = {
                            onSelectNoProject()
                            onCloseDrawer()
                        },
                        shape = M3ExpressiveShape.Full
                    )

                    projects.forEach { project ->
                        NavigationDrawerItem(
                            icon = { Icon(Icons.Rounded.Folder, contentDescription = null) },
                            label = {
                                Column {
                                    Text(
                                        project.name,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        shortenDisplayPath(project.rootDir, engineHome = engineHomePath),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            },
                            badge = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(
                                        onClick = {
                                            editingProjectId = project.id
                                            newProjName = project.name
                                            newProjRoot = project.rootDir
                                            newProjExtras = project.extraDirs.joinToString(", ")
                                            showProjectForm = true
                                        },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.Edit,
                                            contentDescription = "Edit project",
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    IconButton(
                                        onClick = { pendingDeleteProject = project },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.Delete,
                                            contentDescription = "Delete project",
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            },
                            selected = project.id == activeProjectId,
                            onClick = {
                                onSelectProject(project.id)
                                onCloseDrawer()
                            },
                            shape = M3ExpressiveShape.Full
                        )
                    }

                    if (profiles.isNotEmpty()) {
                        Text("Hosts", style = MaterialTheme.typography.labelLarge)
                        profiles.forEach { profile ->
                            NavigationDrawerItem(
                                label = {
                                    Text(
                                        profile.name,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                badge = {
                                    Text(
                                        if (profile.isStandalone) "Local" else "Remote",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                },
                                selected = profile.id == activeProfileId,
                                onClick = {
                                    onSelectProfile(profile.id)
                                    onCloseDrawer()
                                },
                                shape = M3ExpressiveShape.Full
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // Active Concurrent Chats
            if (activeChatTabs.isNotEmpty()) {
                Text(
                    text = "ACTIVE CHATS (${activeChatTabs.size})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
                Spacer(Modifier.height(6.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 180.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    activeChatTabs.forEach { tab ->
                        Surface(
                            onClick = {
                                onSwitchLiveSession(tab.sessionId)
                                onCloseDrawer()
                            },
                            shape = M3ExpressiveShape.Large,
                            color = if (tab.isCurrent) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                when {
                                    tab.isStreaming -> CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    tab.hasUnreadUpdate -> Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.tertiary)
                                    )
                                    else -> Icon(
                                        Icons.Rounded.ChatBubbleOutline,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp),
                                        tint = if (tab.isCurrent) {
                                            MaterialTheme.colorScheme.onSecondaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = tab.title,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            textDirection = detectTextDirection(tab.title)
                                        ),
                                        color = if (tab.isCurrent) {
                                            MaterialTheme.colorScheme.onSecondaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (tab.runningTaskCount > 0) {
                                        Text(
                                            text = "${tab.runningTaskCount} running",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = { onCloseLiveSession(tab.sessionId) },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = "Close chat",
                                        modifier = Modifier.size(15.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }

            // Scrollable Recent Chats
            Text(
                text = if (activeProject != null) "PROJECT CHATS" else "GENERAL CHATS",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
            if (sessions.size > 5) {
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = sessionSearchQuery,
                    onValueChange = { sessionSearchQuery = it },
                    placeholder = { Text("Search chats…", style = MaterialTheme.typography.bodySmall) },
                    leadingIcon = {
                        Icon(
                            Icons.Rounded.Search,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    trailingIcon = {
                        if (sessionSearchQuery.isNotEmpty()) {
                            IconButton(
                                onClick = { sessionSearchQuery = "" },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.Close,
                                    contentDescription = "Clear search",
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    },
                    singleLine = true,
                    shape = M3ExpressiveShape.Full,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Spacer(Modifier.height(8.dp))

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (filteredSessions.isEmpty()) {
                    item(key = "__empty_sessions__") {
                        Text(
                            text = when {
                                sessionSearchQuery.isNotBlank() -> "No matching chats"
                                activeProject != null -> "No chats in ${activeProject.name} yet"
                                else -> "No general chats yet"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp)
                        )
                    }
                } else {
                    items(filteredSessions, key = { it.id }) { session ->
                        val isCurrent = session.id == currentSessionId
                        val isLive = session.id in liveSessionIds
                        Surface(
                            onClick = {
                                if (isLive) onSwitchLiveSession(session.id)
                                else onLoadSession(session.id)
                                onCloseDrawer()
                            },
                            shape = M3ExpressiveShape.Large,
                            color = if (isCurrent) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = session.title,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        textDirection = detectTextDirection(session.title)
                                    ),
                                    color = if (isCurrent) {
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 8.dp)
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    if (isLive) {
                                        Surface(
                                            shape = M3ExpressiveShape.Full,
                                            color = MaterialTheme.colorScheme.primaryContainer
                                        ) {
                                            Text(
                                                text = "Live",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = session.updatedAt.take(10),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            // Tidy Footer
            NavigationDrawerItem(
                icon = { Icon(Icons.Rounded.Terminal, contentDescription = null) },
                label = { Text("Terminal") },
                selected = false,
                onClick = {
                    onCloseDrawer()
                    onOpenTerminal()
                },
                shape = M3ExpressiveShape.Full
            )
            NavigationDrawerItem(
                icon = { Icon(Icons.Rounded.Extension, contentDescription = null) },
                label = { Text("Plugins & MCP") },
                selected = false,
                onClick = {
                    onCloseDrawer()
                    onOpenSheet(ActiveSheet.AGENTS_MCP)
                },
                shape = M3ExpressiveShape.Full
            )
            NavigationDrawerItem(
                icon = { Icon(Icons.Rounded.Settings, contentDescription = null) },
                label = { Text("Settings") },
                selected = false,
                onClick = {
                    onCloseDrawer()
                    onOpenSheet(ActiveSheet.SETTINGS)
                },
                shape = M3ExpressiveShape.Full
            )
            NavigationDrawerItem(
                icon = { Icon(Icons.Rounded.Info, contentDescription = null) },
                label = { Text("About") },
                selected = false,
                onClick = {
                    onCloseDrawer()
                    onOpenSheet(ActiveSheet.ABOUT)
                },
                shape = M3ExpressiveShape.Full
            )
            if (isSignedIn) {
                NavigationDrawerItem(
                    icon = {
                        Icon(
                            Icons.AutoMirrored.Rounded.Logout,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error
                        )
                    },
                    label = {
                        Text(
                            "Sign out",
                            color = MaterialTheme.colorScheme.error
                        )
                    },
                    selected = false,
                    onClick = {
                        onCloseDrawer()
                        onLogout()
                    },
                    shape = M3ExpressiveShape.Full
                )
            } else {
                NavigationDrawerItem(
                    icon = { Icon(Icons.Rounded.Login, contentDescription = null) },
                    label = { Text("Sign in") },
                    selected = false,
                    onClick = {
                        onCloseDrawer()
                        onOpenSheet(ActiveSheet.AUTH)
                    },
                    shape = M3ExpressiveShape.Full
                )
            }
    }

    pendingDeleteProject?.let { project ->
        AlertDialog(
            onDismissRequest = { pendingDeleteProject = null },
            title = { Text("Delete project?") },
            text = {
                Text("Remove \"${project.name}\" from saved projects? Your files on disk won't be deleted.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteProject(project.id)
                        pendingDeleteProject = null
                    },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    )
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteProject = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    pickerTarget?.let { target ->
        val initialPath = when (target) {
            FolderPickerTarget.WORKSPACE_CWD -> cwdInput.ifBlank { engineHomePath.ifBlank { "/storage/emulated/0" } }
            FolderPickerTarget.NEW_PROJECT_ROOT -> newProjRoot.ifBlank { engineHomePath.ifBlank { "/storage/emulated/0" } }
            FolderPickerTarget.NEW_PROJECT_EXTRA -> newProjRoot.ifBlank { engineHomePath.ifBlank { "/storage/emulated/0" } }
        }
        val applyPickedPath: (String) -> Unit = { picked ->
            when (target) {
                FolderPickerTarget.WORKSPACE_CWD -> cwdInput = picked
                FolderPickerTarget.NEW_PROJECT_ROOT -> {
                    newProjRoot = picked
                    if (newProjName.isBlank()) {
                        newProjName = picked.trimEnd('/').substringAfterLast('/').ifBlank { "Project" }
                    }
                }
                FolderPickerTarget.NEW_PROJECT_EXTRA -> {
                    val existing = newProjExtras.split(",").map { it.trim() }.filter { it.isNotBlank() }
                    if (!existing.contains(picked)) {
                        newProjExtras = (existing + picked).joinToString(", ")
                    }
                }
            }
        }
        DirectoryPickerDialog(
            initialPath = initialPath,
            engineHomePath = engineHomePath,
            onDismiss = { pickerTarget = null },
            onSelect = { picked ->
                applyPickedPath(picked)
                pickerTarget = null
            },
            onOpenSystemPicker = {
                pickerTarget = null
                onPickSystemFolder { picked ->
                    applyPickedPath(picked)
                }
            }
        )
    }
}

private data class DirectoryListingState(
    val isLoading: Boolean = true,
    val subdirs: List<File> = emptyList(),
    val parentPath: String? = null
)

@Composable
private fun DirectoryPickerDialog(
    initialPath: String,
    engineHomePath: String,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
    onOpenSystemPicker: () -> Unit
) {
    var currentPath by remember(initialPath) {
        mutableStateOf(
            initialPath.ifBlank {
                engineHomePath.ifBlank { "/storage/emulated/0" }
            }
        )
    }
    val listing by produceState(
        initialValue = DirectoryListingState(isLoading = true),
        key1 = currentPath,
        key2 = engineHomePath
    ) {
        value = withContext(Dispatchers.IO) {
            val f = File(currentPath)
            val resolved = when {
                f.isDirectory -> f
                f.parentFile?.isDirectory == true -> f.parentFile!!
                engineHomePath.isNotBlank() && File(engineHomePath).isDirectory -> File(engineHomePath)
                else -> File("/storage/emulated/0")
            }
            if (resolved.absolutePath != currentPath) {
                currentPath = resolved.absolutePath
            }
            val dirs = resolved.listFiles()
                ?.filter { it.isDirectory && it.canRead() }
                ?.sortedBy { it.name.lowercase() }
                .orEmpty()
            val parent = resolved.parentFile?.takeIf { it.canRead() }?.absolutePath
            DirectoryListingState(isLoading = false, subdirs = dirs, parentPath = parent)
        }
    }
    val subdirs = listing.subdirs
    val parentPath = listing.parentPath

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Select Folder") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (engineHomePath.isNotBlank()) {
                        AssistChip(
                            onClick = { currentPath = engineHomePath },
                            label = { Text("Home") }
                        )
                    }
                    AssistChip(
                        onClick = { currentPath = "/storage/emulated/0" },
                        label = { Text("Storage") }
                    )
                    AssistChip(
                        onClick = { currentPath = "/storage/emulated/0/Download" },
                        label = { Text("Downloads") }
                    )
                    AssistChip(
                        onClick = onOpenSystemPicker,
                        label = { Text("System Picker") }
                    )
                }

                Surface(
                    shape = M3ExpressiveShape.Medium,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (parentPath != null) {
                            IconButton(
                                onClick = { currentPath = parentPath },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Rounded.ArrowBack,
                                    contentDescription = "Parent folder",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        Text(
                            text = currentPath,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp, max = 280.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (listing.isLoading) {
                        item {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Text(
                                    text = "Loading folders…",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else if (subdirs.isEmpty()) {
                        item {
                            Text(
                                text = "No readable subfolders",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    } else {
                        items(subdirs, key = { it.absolutePath }) { dir ->
                            Surface(
                                onClick = { currentPath = dir.absolutePath },
                                shape = M3ExpressiveShape.Medium,
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Folder,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = dir.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
        confirmButton = {
            Button(onClick = { onSelect(currentPath) }) {
                Text("Select")
            }
        }
    )
}
