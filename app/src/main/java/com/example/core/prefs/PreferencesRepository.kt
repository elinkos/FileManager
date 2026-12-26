package com.example.core.prefs

import android.content.Context
import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import com.example.core.model.BrowserViewMode
import com.example.core.model.SortField
import com.example.core.model.VerificationLevel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "foliovault_prefs")

data class UserPrefs(
    val showHiddenFiles: Boolean = false,
    val showFileCreatedDate: Boolean = false,
    val foldersFirst: Boolean = true,
    val defaultSortField: SortField = SortField.NAME,
    val defaultSortAscending: Boolean = true,
    val defaultViewMode: BrowserViewMode = BrowserViewMode.LIST,
    val verificationLevel: VerificationLevel = VerificationLevel.SIZE_ONLY,
    val confirmThreshold: Float = 0.80f,
    val pendingThreshold: Float = 0.55f,
    val deviceAlias: String = Build.MODEL ?: "Android 设备",
    val safTreeUris: Set<String> = emptySet(),
    val excludedPaths: Set<String> = setOf("/Android/data", "/Android/obb"),
    val dynamicColor: Boolean = false,
    val trustedPeerFingerprints: Set<String> = emptySet(),
    val renamePresetsJson: String = "[]",
    val autoBackgroundScan: Boolean = true,
    val collectionsEnabled: Boolean = true,
    val collectionScanRoots: Set<String> = emptySet(),
    val aiEnabled: Boolean = false,
    val aiBaseUrl: String = "",
    val aiApiKey: String = "",
    val aiModel: String = "",
    val aiSkillsJson: String = "[]"
)

class PreferencesRepository(private val context: Context) {
    private object Keys {
        val SHOW_HIDDEN = booleanPreferencesKey("show_hidden_files")
        val SHOW_CREATED = booleanPreferencesKey("show_file_created_date")
        val FOLDERS_FIRST = booleanPreferencesKey("folders_first")
        val SORT_FIELD = stringPreferencesKey("sort_field")
        val SORT_ASC = booleanPreferencesKey("sort_asc")
        val VIEW_MODE = stringPreferencesKey("view_mode")
        val VERIFY_LEVEL = stringPreferencesKey("verify_level")
        val CONFIRM_THRESHOLD = floatPreferencesKey("confirm_threshold")
        val PENDING_THRESHOLD = floatPreferencesKey("pending_threshold")
        val DEVICE_ALIAS = stringPreferencesKey("device_alias")
        val SAF_TREES = stringSetPreferencesKey("saf_trees")
        val EXCLUDED_PATHS = stringSetPreferencesKey("excluded_paths")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val TRUSTED_PEERS = stringSetPreferencesKey("trusted_peers")
        val RENAME_PRESETS = stringPreferencesKey("rename_presets")
        val AUTO_BG_SCAN = booleanPreferencesKey("auto_bg_scan")
        val COLLECTIONS_ENABLED = booleanPreferencesKey("collections_enabled")
        val COLLECTION_SCAN_ROOTS = stringSetPreferencesKey("collection_scan_roots")
        val AI_ENABLED = booleanPreferencesKey("ai_enabled")
        val AI_BASE_URL = stringPreferencesKey("ai_base_url")
        val AI_API_KEY = stringPreferencesKey("ai_api_key")
        val AI_MODEL = stringPreferencesKey("ai_model")
        val AI_SKILLS_JSON = stringPreferencesKey("ai_skills_json")
    }

    val prefsFlow: Flow<UserPrefs> = context.dataStore.data.map { p ->
        UserPrefs(
            showHiddenFiles = p[Keys.SHOW_HIDDEN] ?: false,
            showFileCreatedDate = p[Keys.SHOW_CREATED] ?: false,
            foldersFirst = p[Keys.FOLDERS_FIRST] ?: true,
            defaultSortField = p[Keys.SORT_FIELD]?.let { runCatching { SortField.valueOf(it) }.getOrNull() } ?: SortField.NAME,
            defaultSortAscending = p[Keys.SORT_ASC] ?: true,
            defaultViewMode = p[Keys.VIEW_MODE]?.let { runCatching { BrowserViewMode.valueOf(it) }.getOrNull() } ?: BrowserViewMode.LIST,
            verificationLevel = p[Keys.VERIFY_LEVEL]?.let { runCatching { VerificationLevel.valueOf(it) }.getOrNull() } ?: VerificationLevel.SIZE_ONLY,
            confirmThreshold = p[Keys.CONFIRM_THRESHOLD] ?: 0.80f,
            pendingThreshold = p[Keys.PENDING_THRESHOLD] ?: 0.55f,
            deviceAlias = p[Keys.DEVICE_ALIAS] ?: (Build.MODEL ?: "Android 设备"),
            safTreeUris = p[Keys.SAF_TREES] ?: emptySet(),
            excludedPaths = p[Keys.EXCLUDED_PATHS] ?: setOf("/Android/data", "/Android/obb"),
            dynamicColor = p[Keys.DYNAMIC_COLOR] ?: false,
            trustedPeerFingerprints = p[Keys.TRUSTED_PEERS] ?: emptySet(),
            renamePresetsJson = p[Keys.RENAME_PRESETS] ?: "[]",
            autoBackgroundScan = p[Keys.AUTO_BG_SCAN] ?: true,
            collectionsEnabled = p[Keys.COLLECTIONS_ENABLED] ?: true,
            collectionScanRoots = p[Keys.COLLECTION_SCAN_ROOTS] ?: emptySet(),
            aiEnabled = p[Keys.AI_ENABLED] ?: false,
            aiBaseUrl = p[Keys.AI_BASE_URL] ?: "",
            aiApiKey = p[Keys.AI_API_KEY] ?: "",
            aiModel = p[Keys.AI_MODEL] ?: "",
            aiSkillsJson = p[Keys.AI_SKILLS_JSON] ?: "[]"
        )
    }

    suspend fun setShowHiddenFiles(value: Boolean) {
        context.dataStore.edit { it[Keys.SHOW_HIDDEN] = value }
    }

    suspend fun setFoldersFirst(value: Boolean) {
        context.dataStore.edit { it[Keys.FOLDERS_FIRST] = value }
    }

    suspend fun setVerificationLevel(level: VerificationLevel) {
        context.dataStore.edit { it[Keys.VERIFY_LEVEL] = level.name }
    }

    suspend fun setThresholds(confirm: Float, pending: Float) {
        context.dataStore.edit {
            it[Keys.CONFIRM_THRESHOLD] = confirm.coerceIn(0.6f, 0.95f)
            it[Keys.PENDING_THRESHOLD] = pending.coerceIn(0.3f, 0.78f)
        }
    }

    suspend fun setDeviceAlias(alias: String) {
        context.dataStore.edit { it[Keys.DEVICE_ALIAS] = alias.ifBlank { Build.MODEL ?: "Android" } }
    }

    suspend fun addSafTreeUri(uriString: String) {
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.SAF_TREES] ?: emptySet()
            prefs[Keys.SAF_TREES] = current + uriString
        }
    }

    suspend fun removeSafTreeUri(uriString: String) {
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.SAF_TREES] ?: emptySet()
            prefs[Keys.SAF_TREES] = current - uriString
        }
    }

    suspend fun setDynamicColor(enabled: Boolean) {
        context.dataStore.edit { it[Keys.DYNAMIC_COLOR] = enabled }
    }

    suspend fun setShowCreatedDate(enabled: Boolean) {
        context.dataStore.edit { it[Keys.SHOW_CREATED] = enabled }
    }

    suspend fun toggleTrustedPeer(fingerprint: String) {
        context.dataStore.edit { prefs ->
            val cur = prefs[Keys.TRUSTED_PEERS] ?: emptySet()
            prefs[Keys.TRUSTED_PEERS] = if (fingerprint in cur) cur - fingerprint else cur + fingerprint
        }
    }

    suspend fun setRenamePresetsJson(json: String) {
        context.dataStore.edit { it[Keys.RENAME_PRESETS] = json }
    }

    suspend fun setAutoBackgroundScan(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_BG_SCAN] = enabled }
    }

    suspend fun setCollectionsEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.COLLECTIONS_ENABLED] = enabled }
    }

    suspend fun setCollectionScanRoots(roots: Set<String>) {
        context.dataStore.edit { it[Keys.COLLECTION_SCAN_ROOTS] = roots }
    }

    suspend fun setAiEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AI_ENABLED] = enabled }
    }

    suspend fun setAiConfig(baseUrl: String, apiKey: String, model: String) {
        context.dataStore.edit {
            it[Keys.AI_BASE_URL] = baseUrl.trim()
            it[Keys.AI_API_KEY] = apiKey.trim()
            it[Keys.AI_MODEL] = model.trim()
        }
    }

    suspend fun setAiSkillsJson(json: String) {
        context.dataStore.edit { it[Keys.AI_SKILLS_JSON] = json }
    }
}
