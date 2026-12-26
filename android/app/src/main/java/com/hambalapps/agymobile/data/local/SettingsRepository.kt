package com.hambalapps.agymobile.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "agy_mobile_prefs")

@Serializable
data class ConnectionProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val host: String,
    val port: Int = 4789,
    val token: String = "",
    val useTls: Boolean = false,
    val isRemote: Boolean = false,
    val isStandalone: Boolean = false,
    val defaultCwd: String = ""
) {
    fun httpBaseUrl(): String {
        val scheme = if (useTls) "https" else "http"
        return "$scheme://${host.trim()}:$port"
    }

    fun acpWebSocketUrl(): String {
        val scheme = if (useTls) "wss" else "ws"
        return "$scheme://${host.trim()}:$port/acp"
    }

    fun ptyWebSocketUrl(): String {
        val scheme = if (useTls) "wss" else "ws"
        return "$scheme://${host.trim()}:$port/pty"
    }
}

@Serializable
data class LocalProject(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val rootDir: String,
    val extraDirs: List<String> = emptyList()
)

data class AppPreferences(
    val profiles: List<ConnectionProfile>,
    val activeProfileId: String,
    val amoledDark: Boolean,
    val dynamicColor: Boolean,
    val selectedModel: String,
    val selectedEffort: String,
    val selectedMode: String,
    val permissionPolicy: String = "request_review",
    val geminiApiKey: String = "",
    val projects: List<LocalProject> = emptyList(),
    val activeProjectId: String = "",
    val themeMode: String = "system",
    val hiddenSessionIds: Set<String> = emptySet(),
    val notifyLiveStatus: Boolean = true,
    val notifyPermissionAndInput: Boolean = true,
    val notifyOnDone: Boolean = true,
    val notifyOnlyInBackground: Boolean = false,
    val lastSessionId: String = "",
    val desktopLayoutMode: String = "auto",
    val overlayAutoShowHud: Boolean = true,
    val overlayEdgeAura: Boolean = true,
    val overlayTapRipple: Boolean = true,
    val overlayVoiceReplies: Boolean = false,
    val overlayVoiceName: String = "",
    val overlayVoiceRate: Float = 1.05f,
    val overlayFastSession: Boolean = true,
    val overlayAppMemory: Boolean = true,
    val overlayStepLoop: Boolean = false,
    val hasSeenWelcomeNotice: Boolean = false
) {
    val activeProfile: ConnectionProfile
        get() = profiles.firstOrNull { it.id == activeProfileId } ?: profiles.first()

    val activeProject: LocalProject?
        get() = if (activeProjectId.isBlank()) null else projects.firstOrNull { it.id == activeProjectId }
}

class SettingsRepository(private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private object Keys {
        val PROFILES = stringPreferencesKey("connection_profiles_json")
        val ACTIVE_PROFILE_ID = stringPreferencesKey("active_profile_id")
        val AMOLED_DARK = booleanPreferencesKey("amoled_dark")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val SELECTED_MODEL = stringPreferencesKey("selected_model")
        val SELECTED_EFFORT = stringPreferencesKey("selected_effort")
        val SELECTED_MODE = stringPreferencesKey("selected_mode")
        val PERMISSION_POLICY = stringPreferencesKey("permission_policy")
        val GEMINI_API_KEY = stringPreferencesKey("gemini_api_key")
        val PROJECTS = stringPreferencesKey("local_projects_json")
        val ACTIVE_PROJECT_ID = stringPreferencesKey("active_project_id")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val HIDDEN_SESSION_IDS = stringSetPreferencesKey("hidden_session_ids")
        val NOTIFY_LIVE_STATUS = booleanPreferencesKey("notify_live_status")
        val NOTIFY_PERMISSION_INPUT = booleanPreferencesKey("notify_permission_input")
        val NOTIFY_ON_DONE = booleanPreferencesKey("notify_on_done")
        val NOTIFY_ONLY_BACKGROUND = booleanPreferencesKey("notify_only_background")
        val LAST_SESSION_ID = stringPreferencesKey("last_session_id")
        val DESKTOP_LAYOUT_MODE = stringPreferencesKey("desktop_layout_mode")
        val OVERLAY_AUTO_SHOW_HUD = booleanPreferencesKey("overlay_auto_show_hud")
        val OVERLAY_EDGE_AURA = booleanPreferencesKey("overlay_edge_aura")
        val OVERLAY_TAP_RIPPLE = booleanPreferencesKey("overlay_tap_ripple")
        val OVERLAY_VOICE_REPLIES = booleanPreferencesKey("overlay_voice_replies")
        val OVERLAY_VOICE_NAME = stringPreferencesKey("overlay_voice_name")
        val OVERLAY_VOICE_RATE = floatPreferencesKey("overlay_voice_rate")
        val OVERLAY_FAST_SESSION = booleanPreferencesKey("overlay_fast_session")
        val OVERLAY_APP_MEMORY = booleanPreferencesKey("overlay_app_memory")
        val OVERLAY_STEP_LOOP = booleanPreferencesKey("overlay_step_loop")
        val HAS_SEEN_WELCOME_NOTICE = booleanPreferencesKey("has_seen_welcome_notice")
    }

    private val standaloneDefaultCwd = "${context.filesDir.absolutePath}/engine/home"
    private val defaultProject = LocalProject(
        id = "default-project",
        name = "Default Workspace",
        rootDir = standaloneDefaultCwd
    )

    private val defaultStandaloneProfile = ConnectionProfile(
        id = "local-standalone",
        name = "Standalone Engine (Built-in)",
        host = "127.0.0.1",
        port = 0,
        token = "",
        useTls = false,
        isRemote = false,
        isStandalone = true,
        defaultCwd = standaloneDefaultCwd
    )

    private val defaultProfiles = listOf(
        defaultStandaloneProfile
    )

    val preferencesFlow: Flow<AppPreferences> = context.dataStore.data.map { prefs ->
        val decoded = prefs[Keys.PROFILES]?.let { raw ->
            runCatching { json.decodeFromString<List<ConnectionProfile>>(raw) }.getOrNull()
        }?.filterNot { it.id == "local-termux" }?.takeIf { it.isNotEmpty() }

        val decodedProfiles = when {
            decoded == null -> defaultProfiles
            decoded.none { it.isStandalone || it.id == "local-standalone" } ->
                listOf(defaultStandaloneProfile) + decoded
            else -> decoded
        }

        val rawActiveId = prefs[Keys.ACTIVE_PROFILE_ID]
        val activeId = if (rawActiveId.isNullOrBlank() || rawActiveId == "local-termux") {
            decodedProfiles.first().id
        } else {
            rawActiveId
        }
        val decodedProjects = prefs[Keys.PROJECTS]?.let { raw ->
            runCatching { json.decodeFromString<List<LocalProject>>(raw) }.getOrNull()
        } ?: emptyList()
        val activeProjId = prefs[Keys.ACTIVE_PROJECT_ID] ?: ""
        AppPreferences(
            profiles = decodedProfiles,
            activeProfileId = activeId,
            amoledDark = prefs[Keys.AMOLED_DARK] ?: false,
            dynamicColor = prefs[Keys.DYNAMIC_COLOR] ?: true,
            selectedModel = prefs[Keys.SELECTED_MODEL] ?: "default",
            selectedEffort = prefs[Keys.SELECTED_EFFORT] ?: "medium",
            selectedMode = prefs[Keys.SELECTED_MODE] ?: "default",
            permissionPolicy = prefs[Keys.PERMISSION_POLICY] ?: "request_review",
            geminiApiKey = prefs[Keys.GEMINI_API_KEY] ?: "",
            projects = decodedProjects,
            activeProjectId = activeProjId,
            themeMode = prefs[Keys.THEME_MODE] ?: "system",
            hiddenSessionIds = prefs[Keys.HIDDEN_SESSION_IDS] ?: emptySet(),
            notifyLiveStatus = prefs[Keys.NOTIFY_LIVE_STATUS] ?: true,
            notifyPermissionAndInput = prefs[Keys.NOTIFY_PERMISSION_INPUT] ?: true,
            notifyOnDone = prefs[Keys.NOTIFY_ON_DONE] ?: true,
            notifyOnlyInBackground = prefs[Keys.NOTIFY_ONLY_BACKGROUND] ?: false,
            lastSessionId = prefs[Keys.LAST_SESSION_ID] ?: "",
            desktopLayoutMode = prefs[Keys.DESKTOP_LAYOUT_MODE] ?: "auto",
            overlayAutoShowHud = prefs[Keys.OVERLAY_AUTO_SHOW_HUD] ?: true,
            overlayEdgeAura = prefs[Keys.OVERLAY_EDGE_AURA] ?: true,
            overlayTapRipple = prefs[Keys.OVERLAY_TAP_RIPPLE] ?: true,
            overlayVoiceReplies = prefs[Keys.OVERLAY_VOICE_REPLIES] ?: false,
            overlayVoiceName = prefs[Keys.OVERLAY_VOICE_NAME] ?: "",
            overlayVoiceRate = (prefs[Keys.OVERLAY_VOICE_RATE] ?: 1.05f).coerceIn(0.75f, 1.50f),
            overlayFastSession = prefs[Keys.OVERLAY_FAST_SESSION] ?: true,
            overlayAppMemory = prefs[Keys.OVERLAY_APP_MEMORY] ?: true,
            overlayStepLoop = prefs[Keys.OVERLAY_STEP_LOOP] ?: false,
            hasSeenWelcomeNotice = prefs[Keys.HAS_SEEN_WELCOME_NOTICE] ?: false
        )
    }

    suspend fun saveProfile(profile: ConnectionProfile, setActive: Boolean = true) {
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.PROFILES]?.let { raw ->
                runCatching { json.decodeFromString<List<ConnectionProfile>>(raw) }.getOrNull()
            } ?: defaultProfiles

            val updated = if (current.any { it.id == profile.id }) {
                current.map { if (it.id == profile.id) profile else it }
            } else {
                current + profile
            }
            prefs[Keys.PROFILES] = json.encodeToString(updated)
            if (setActive) {
                prefs[Keys.ACTIVE_PROFILE_ID] = profile.id
            }
        }
    }

    suspend fun deleteProfile(profileId: String) {
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.PROFILES]?.let { raw ->
                runCatching { json.decodeFromString<List<ConnectionProfile>>(raw) }.getOrNull()
            } ?: defaultProfiles
            val filtered = current.filterNot { it.id == profileId }.ifEmpty { defaultProfiles }
            prefs[Keys.PROFILES] = json.encodeToString(filtered)
            if (prefs[Keys.ACTIVE_PROFILE_ID] == profileId) {
                prefs[Keys.ACTIVE_PROFILE_ID] = filtered.first().id
            }
        }
    }

    suspend fun setActiveProfile(profileId: String) {
        context.dataStore.edit { prefs -> prefs[Keys.ACTIVE_PROFILE_ID] = profileId }
    }

    suspend fun setAmoledDark(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[Keys.AMOLED_DARK] = enabled }
    }

    suspend fun setDynamicColor(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[Keys.DYNAMIC_COLOR] = enabled }
    }

    suspend fun setThemeMode(mode: String) {
        context.dataStore.edit { prefs -> prefs[Keys.THEME_MODE] = mode }
    }

    suspend fun setDesktopLayoutMode(mode: String) {
        context.dataStore.edit { prefs -> prefs[Keys.DESKTOP_LAYOUT_MODE] = mode }
    }

    suspend fun setSelectedModel(model: String) {
        context.dataStore.edit { prefs -> prefs[Keys.SELECTED_MODEL] = model }
    }

    suspend fun setSelectedEffort(effort: String) {
        context.dataStore.edit { prefs -> prefs[Keys.SELECTED_EFFORT] = effort }
    }

    suspend fun setSelectedMode(mode: String) {
        context.dataStore.edit { prefs -> prefs[Keys.SELECTED_MODE] = mode }
    }

    suspend fun setPermissionPolicy(policy: String) {
        context.dataStore.edit { prefs -> prefs[Keys.PERMISSION_POLICY] = policy }
    }

    suspend fun setGeminiApiKey(apiKey: String) {
        context.dataStore.edit { prefs ->
            if (apiKey.isBlank()) prefs.remove(Keys.GEMINI_API_KEY)
            else prefs[Keys.GEMINI_API_KEY] = apiKey.trim()
        }
    }

    suspend fun saveProject(project: LocalProject, setActive: Boolean = true) {
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.PROJECTS]?.let { raw ->
                runCatching { json.decodeFromString<List<LocalProject>>(raw) }.getOrNull()
            } ?: emptyList()
            val updated = if (current.any { it.id == project.id }) {
                current.map { if (it.id == project.id) project else it }
            } else {
                current + project
            }
            prefs[Keys.PROJECTS] = json.encodeToString(updated)
            if (setActive) {
                prefs[Keys.ACTIVE_PROJECT_ID] = project.id
            }
        }
    }

    suspend fun deleteProject(projectId: String) {
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.PROJECTS]?.let { raw ->
                runCatching { json.decodeFromString<List<LocalProject>>(raw) }.getOrNull()
            } ?: emptyList()
            val filtered = current.filterNot { it.id == projectId }
            prefs[Keys.PROJECTS] = json.encodeToString(filtered)
            if (prefs[Keys.ACTIVE_PROJECT_ID] == projectId) {
                prefs[Keys.ACTIVE_PROJECT_ID] = ""
            }
        }
    }

    suspend fun setActiveProject(projectId: String) {
        context.dataStore.edit { prefs -> prefs[Keys.ACTIVE_PROJECT_ID] = projectId }
    }

    suspend fun addHiddenSessionId(sessionId: String) {
        val clean = sessionId.trim()
        if (clean.isEmpty()) return
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.HIDDEN_SESSION_IDS] ?: emptySet()
            if (clean in current) return@edit
            val updated = (current + clean).let { set ->
                if (set.size > 500) set.toList().takeLast(500).toSet() else set
            }
            prefs[Keys.HIDDEN_SESSION_IDS] = updated
        }
    }

    suspend fun setNotifyLiveStatus(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[Keys.NOTIFY_LIVE_STATUS] = enabled }
    }

    suspend fun setNotifyPermissionAndInput(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[Keys.NOTIFY_PERMISSION_INPUT] = enabled }
    }

    suspend fun setNotifyOnDone(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[Keys.NOTIFY_ON_DONE] = enabled }
    }

    suspend fun setNotifyOnlyInBackground(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[Keys.NOTIFY_ONLY_BACKGROUND] = enabled }
    }

    suspend fun setLastSessionId(sessionId: String) {
        val clean = sessionId.trim()
        context.dataStore.edit { prefs ->
            if (clean.isEmpty()) prefs.remove(Keys.LAST_SESSION_ID)
            else prefs[Keys.LAST_SESSION_ID] = clean
        }
    }

    suspend fun setOverlayAutoShowHud(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[Keys.OVERLAY_AUTO_SHOW_HUD] = enabled }
    }

    suspend fun setOverlayEdgeAura(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[Keys.OVERLAY_EDGE_AURA] = enabled }
    }

    suspend fun setOverlayTapRipple(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[Keys.OVERLAY_TAP_RIPPLE] = enabled }
    }

    suspend fun setOverlayVoiceReplies(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[Keys.OVERLAY_VOICE_REPLIES] = enabled }
    }

    suspend fun setOverlayVoiceName(name: String) {
        context.dataStore.edit { prefs -> prefs[Keys.OVERLAY_VOICE_NAME] = name.trim() }
    }

    suspend fun setOverlayVoiceRate(rate: Float) {
        context.dataStore.edit { prefs ->
            prefs[Keys.OVERLAY_VOICE_RATE] = rate.coerceIn(0.75f, 1.50f)
        }
    }

    suspend fun setOverlayFastSession(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[Keys.OVERLAY_FAST_SESSION] = enabled }
    }

    suspend fun setOverlayAppMemory(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[Keys.OVERLAY_APP_MEMORY] = enabled }
    }

    suspend fun setOverlayStepLoop(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[Keys.OVERLAY_STEP_LOOP] = enabled }
    }

    suspend fun setHasSeenWelcomeNotice(seen: Boolean) {
        context.dataStore.edit { prefs -> prefs[Keys.HAS_SEEN_WELCOME_NOTICE] = seen }
    }
}
