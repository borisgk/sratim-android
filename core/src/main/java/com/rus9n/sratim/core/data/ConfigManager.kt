package com.rus9n.sratim.core.data

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.gson.reflect.TypeToken
import com.rus9n.sratim.core.network.NetworkClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "config")

class ConfigManager(private val context: Context) {

    companion object {
        private val SERVERS_JSON = stringPreferencesKey("servers_json")
        private val ACTIVE_SERVER_ID = stringPreferencesKey("active_server_id")
        private val AUTO_PLAY_NEXT_EPISODE = booleanPreferencesKey("auto_play_next_episode")

        // In-app update check throttle, 12-hour snooze, and GitHub ETag cache
        private val UPDATE_LAST_CHECK_MS = longPreferencesKey("update_last_check_ms")
        private val UPDATE_SNOOZED_VERSION = stringPreferencesKey("update_snoozed_version")
        private val UPDATE_SNOOZED_UNTIL_MS = longPreferencesKey("update_snoozed_until_ms")
        private val UPDATE_GITHUB_ETAG = stringPreferencesKey("update_github_etag")
        private val UPDATE_CACHED_LATEST_TAG = stringPreferencesKey("update_cached_latest_tag")
        private val UPDATE_CACHED_PUBLISHED_MS = longPreferencesKey("update_cached_published_ms")

        // Legacy single-server keys (migrated seamlessly in-place)
        private val SERVER_URL = stringPreferencesKey("server_url")
        private val USERNAME = stringPreferencesKey("username")
        private val PASSWORD = stringPreferencesKey("password")
        private val TOKEN = stringPreferencesKey("token")

        private val SERVER_LIST_TYPE = object : TypeToken<List<Config>>() {}.type
        private val migrationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val migrationAttempted = AtomicBoolean(false)
    }

    val multiServerStateFlow: Flow<MultiServerState> = context.dataStore.data
        .map { preferences ->
            val state = parseState(preferences)
            scheduleEncryptionMigrationIfNeeded(preferences, state)
            syncActiveImageAuth(state.activeConfig)
            state
        }
        .distinctUntilChanged()

    val configFlow: Flow<Config> = multiServerStateFlow
        .map { state -> state.activeConfig }
        .distinctUntilChanged()

    val autoPlayNextFlow: Flow<Boolean> = context.dataStore.data
        .map { preferences -> preferences[AUTO_PLAY_NEXT_EPISODE] ?: true }
        .distinctUntilChanged()

    suspend fun setAutoPlayNext(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[AUTO_PLAY_NEXT_EPISODE] = enabled
        }
    }

    data class UpdatePrefs(
        val lastCheckMs: Long = 0L,
        val snoozedVersion: String = "",
        val snoozedUntilMs: Long = 0L,
        val githubEtag: String = "",
        val cachedLatestTag: String = "",
        val cachedPublishedAtMs: Long = 0L
    )

    suspend fun getUpdatePrefs(): UpdatePrefs {
        val prefs = context.dataStore.data.first()
        return UpdatePrefs(
            lastCheckMs = prefs[UPDATE_LAST_CHECK_MS] ?: 0L,
            snoozedVersion = prefs[UPDATE_SNOOZED_VERSION].orEmpty(),
            snoozedUntilMs = prefs[UPDATE_SNOOZED_UNTIL_MS] ?: 0L,
            githubEtag = prefs[UPDATE_GITHUB_ETAG].orEmpty(),
            cachedLatestTag = prefs[UPDATE_CACHED_LATEST_TAG].orEmpty(),
            cachedPublishedAtMs = prefs[UPDATE_CACHED_PUBLISHED_MS] ?: 0L
        )
    }

    suspend fun recordUpdateCheckTime(nowMs: Long) {
        context.dataStore.edit { preferences ->
            preferences[UPDATE_LAST_CHECK_MS] = nowMs
        }
    }

    suspend fun snoozeUpdateVersion(versionKey: String, untilMs: Long) {
        context.dataStore.edit { preferences ->
            preferences[UPDATE_SNOOZED_VERSION] = versionKey
            preferences[UPDATE_SNOOZED_UNTIL_MS] = untilMs
        }
    }

    suspend fun clearUpdateSnooze() {
        context.dataStore.edit { preferences ->
            preferences.remove(UPDATE_SNOOZED_VERSION)
            preferences.remove(UPDATE_SNOOZED_UNTIL_MS)
        }
    }

    suspend fun saveGitHubReleaseCache(etag: String, tagName: String, publishedAtMs: Long) {
        context.dataStore.edit { preferences ->
            if (etag.isNotBlank()) {
                preferences[UPDATE_GITHUB_ETAG] = etag
            }
            preferences[UPDATE_CACHED_LATEST_TAG] = tagName
            preferences[UPDATE_CACHED_PUBLISHED_MS] = publishedAtMs
        }
    }

    private fun scheduleEncryptionMigrationIfNeeded(preferences: Preferences, state: MultiServerState) {
        if (state.servers.isEmpty()) return
        val rawStored = preferences[SERVERS_JSON]
        val hasLegacyKeys = preferences[SERVER_URL] != null || preferences[PASSWORD] != null || preferences[TOKEN] != null
        val needsEncryption = rawStored == null || !SecureConfigCipher.isEncrypted(rawStored) || hasLegacyKeys
        if (needsEncryption && migrationAttempted.compareAndSet(false, true)) {
            val appContext = context.applicationContext
            migrationScope.launch {
                try {
                    appContext.dataStore.edit { mutablePrefs ->
                        val currentRaw = mutablePrefs[SERVERS_JSON]
                        val stillNeedsMigration = currentRaw == null ||
                            !SecureConfigCipher.isEncrypted(currentRaw) ||
                            mutablePrefs[SERVER_URL] != null ||
                            mutablePrefs[PASSWORD] != null ||
                            mutablePrefs[TOKEN] != null
                        if (stillNeedsMigration) {
                            val current = parseState(mutablePrefs)
                            if (current.servers.isNotEmpty()) {
                                writeState(mutablePrefs, current.servers, current.activeServerId)
                                Log.i("ConfigManager", "Migrated server configuration to Keystore-encrypted storage")
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.w("ConfigManager", "Failed to migrate config to encrypted storage", e)
                }
            }
        }
    }

    private fun syncActiveImageAuth(activeConfig: Config) {
        if (activeConfig.isValid) {
            NetworkClient.updateActiveAuth(context.applicationContext, activeConfig)
        } else {
            NetworkClient.clearActiveAuth()
        }
    }

    private fun parseState(preferences: Preferences): MultiServerState {
        val rawStored = preferences[SERVERS_JSON]
        if (rawStored != null) {
            val decryptedJson = SecureConfigCipher.decryptOrPlaintext(rawStored)
            val parsed: List<Config> = if (decryptedJson != null) {
                try {
                    NetworkClient.sharedGson.fromJson<List<Config>>(decryptedJson, SERVER_LIST_TYPE)
                        ?.map { cfg ->
                            if (cfg.id.isNotBlank()) cfg else cfg.copy(id = deterministicId(cfg))
                        }
                        ?: emptyList()
                } catch (e: Exception) {
                    Log.w("ConfigManager", "Failed to parse servers_json, falling back to empty list", e)
                    emptyList()
                }
            } else {
                emptyList()
            }
            val storedActiveId = preferences[ACTIVE_SERVER_ID].orEmpty()
            val resolvedActiveId = when {
                parsed.isEmpty() -> ""
                parsed.any { it.id == storedActiveId } -> storedActiveId
                else -> parsed.first().id
            }
            return MultiServerState(servers = parsed, activeServerId = resolvedActiveId)
        }

        // Legacy migration path
        val legacyUrl = preferences[SERVER_URL].orEmpty()
        val legacyUser = preferences[USERNAME].orEmpty()
        val legacyPass = preferences[PASSWORD].orEmpty()
        val legacyToken = preferences[TOKEN].orEmpty()
        if (legacyUrl.isNotBlank() || legacyUser.isNotBlank()) {
            val legacyConfig = Config(
                id = deterministicId(legacyUrl, legacyUser),
                name = "",
                serverUrl = legacyUrl,
                username = legacyUser,
                password = legacyPass,
                token = legacyToken
            )
            return MultiServerState(
                servers = listOf(legacyConfig),
                activeServerId = legacyConfig.id
            )
        }

        return MultiServerState()
    }

    private fun deterministicId(config: Config): String =
        deterministicId(config.serverUrl, config.username)

    private fun deterministicId(serverUrl: String, username: String): String =
        UUID.nameUUIDFromBytes("legacy|${serverUrl.trim()}|${username.trim()}".toByteArray()).toString()

    private fun writeState(preferences: MutablePreferences, servers: List<Config>, activeId: String) {
        val resolvedActiveId = when {
            servers.isEmpty() -> ""
            servers.any { it.id == activeId } -> activeId
            else -> servers.first().id
        }
        val plainJson = NetworkClient.sharedGson.toJson(servers, SERVER_LIST_TYPE)
        preferences[SERVERS_JSON] = SecureConfigCipher.encrypt(plainJson)
        preferences[ACTIVE_SERVER_ID] = resolvedActiveId

        // Keep legacy keys cleaned up after migrating to multi-server encrypted representation
        preferences.remove(SERVER_URL)
        preferences.remove(USERNAME)
        preferences.remove(PASSWORD)
        preferences.remove(TOKEN)
    }

    /**
     * Adds a new server profile or updates an existing profile matching [Config.id],
     * optionally making it the active server.
     */
    suspend fun saveServer(config: Config, setActive: Boolean = true): Config {
        val ensured = config.withEnsuredId()
        Log.d("ConfigManager", "Saving server '${ensured.cleanHost}' (id=${ensured.id}, active=$setActive)")
        var activeAfterSave: Config = ensured
        context.dataStore.edit { preferences ->
            val current = parseState(preferences)
            val existingIdx = current.servers.indexOfFirst { it.id == ensured.id }
            val updatedList = current.servers.toMutableList().apply {
                if (existingIdx >= 0) {
                    set(existingIdx, ensured)
                } else {
                    add(ensured)
                }
            }
            val nextActiveId = if (setActive || current.activeServerId.isBlank()) {
                ensured.id
            } else {
                current.activeServerId
            }
            writeState(preferences, updatedList, nextActiveId)
            activeAfterSave = updatedList.firstOrNull { it.id == nextActiveId } ?: ensured
        }
        syncActiveImageAuth(activeAfterSave)
        return ensured
    }

    data class PairedServerUpsertEntry(
        val config: Config,
        val makeActive: Boolean
    )

    data class PairedServerUpsertResult(
        val activeConfig: Config,
        val activeDisplayLabel: String
    )

    /**
     * Upserts one or more verified server profiles received via QR pairing.
     * Matching profiles (same case-insensitive [Config.cleanHost] and trimmed [Config.username])
     * are updated in place preserving their [Config.id]; new profiles are appended.
     */
    suspend fun upsertPairedServers(entries: List<PairedServerUpsertEntry>): PairedServerUpsertResult {
        require(entries.isNotEmpty()) { "entries must not be empty" }
        var activatedResult: Config = entries.first().config
        var activeLabelResult: String = activatedResult.cleanHost

        context.dataStore.edit { preferences ->
            val current = parseState(preferences)
            val updatedList = current.servers.toMutableList()
            var primarySaved: Config? = null
            var firstSaved: Config? = null

            for (entry in entries) {
                val incoming = entry.config
                val trimmedUrl = incoming.serverUrl.trim()
                val trimmedUser = incoming.username.trim()
                val trimmedName = incoming.name.trim()
                val incomingHost = incoming.cleanHost

                val existingIdx = updatedList.indexOfFirst { existing ->
                    existing.cleanHost.equals(incomingHost, ignoreCase = true) &&
                        existing.username.trim() == trimmedUser
                }

                val savedConfig = if (existingIdx >= 0) {
                    val existing = updatedList[existingIdx]
                    val mergedName = trimmedName.ifBlank { existing.name }
                    existing.copy(
                        name = mergedName,
                        serverUrl = trimmedUrl,
                        username = trimmedUser,
                        password = incoming.password,
                        token = incoming.token
                    ).also { updatedList[existingIdx] = it }
                } else {
                    incoming.copy(
                        name = trimmedName,
                        serverUrl = trimmedUrl,
                        username = trimmedUser
                    ).withEnsuredId().also { updatedList.add(it) }
                }

                if (firstSaved == null) firstSaved = savedConfig
                if (entry.makeActive) primarySaved = savedConfig
            }

            val chosenActive = primarySaved ?: firstSaved ?: updatedList.first()
            writeState(preferences, updatedList, chosenActive.id)

            val newState = MultiServerState(servers = updatedList, activeServerId = chosenActive.id)
            activatedResult = chosenActive
            activeLabelResult = newState.displayLabel(chosenActive)
        }

        syncActiveImageAuth(activatedResult)
        Log.d(
            "ConfigManager",
            "Upserted ${entries.size} paired server(s); active='${activatedResult.cleanHost}' (id=${activatedResult.id})"
        )
        return PairedServerUpsertResult(
            activeConfig = activatedResult,
            activeDisplayLabel = activeLabelResult
        )
    }

    suspend fun setActiveServer(serverId: String) {
        var nextActive: Config? = null
        context.dataStore.edit { preferences ->
            val current = parseState(preferences)
            val target = current.servers.firstOrNull { it.id == serverId }
            if (target != null) {
                writeState(preferences, current.servers, serverId)
                nextActive = target
            }
        }
        nextActive?.let { syncActiveImageAuth(it) }
    }

    /**
     * Removes the server with [serverId]. If it was the active server, automatically selects
     * the next remaining server. Returns `true` if at least one valid server remains.
     */
    suspend fun removeServer(serverId: String): Boolean {
        var hasRemaining = false
        var nextActiveConfig = Config()
        context.dataStore.edit { preferences ->
            val current = parseState(preferences)
            val removedIdx = current.servers.indexOfFirst { it.id == serverId }
            if (removedIdx == -1) {
                hasRemaining = current.servers.any { it.isValid }
                nextActiveConfig = current.activeConfig
                return@edit
            }
            val remaining = current.servers.filterNot { it.id == serverId }
            val nextActiveId = when {
                remaining.isEmpty() -> ""
                current.activeServerId != serverId -> current.activeServerId
                else -> remaining[removedIdx.coerceAtMost(remaining.lastIndex)].id
            }
            writeState(preferences, remaining, nextActiveId)
            hasRemaining = remaining.any { it.isValid }
            nextActiveConfig = remaining.firstOrNull { it.id == nextActiveId } ?: Config()
        }
        syncActiveImageAuth(nextActiveConfig)
        return hasRemaining
    }

    suspend fun updateToken(newToken: String, serverId: String? = null) {
        Log.d("ConfigManager", "Updating session token (serverId=${serverId ?: "active"})")
        var updatedActive: Config? = null
        context.dataStore.edit { preferences ->
            val current = parseState(preferences)
            val targetId = serverId?.takeIf { it.isNotBlank() } ?: current.activeServerId
            if (targetId.isBlank()) return@edit
            val updated = current.servers.map { srv ->
                if (srv.id == targetId) srv.copy(token = newToken) else srv
            }
            writeState(preferences, updated, current.activeServerId)
            if (targetId == current.activeServerId) {
                updatedActive = updated.firstOrNull { it.id == targetId }
            }
        }
        updatedActive?.let { syncActiveImageAuth(it) }
    }
}
