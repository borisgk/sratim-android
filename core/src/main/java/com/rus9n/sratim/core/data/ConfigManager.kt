package com.rus9n.sratim.core.data

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.gson.reflect.TypeToken
import com.rus9n.sratim.core.network.NetworkClient
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.UUID

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "config")

class ConfigManager(private val context: Context) {

    companion object {
        private val SERVERS_JSON = stringPreferencesKey("servers_json")
        private val ACTIVE_SERVER_ID = stringPreferencesKey("active_server_id")

        // Legacy single-server keys (migrated seamlessly in-place)
        private val SERVER_URL = stringPreferencesKey("server_url")
        private val USERNAME = stringPreferencesKey("username")
        private val PASSWORD = stringPreferencesKey("password")
        private val TOKEN = stringPreferencesKey("token")

        private val SERVER_LIST_TYPE = object : TypeToken<List<Config>>() {}.type
    }

    val multiServerStateFlow: Flow<MultiServerState> = context.dataStore.data
        .map { preferences -> parseState(preferences) }
        .distinctUntilChanged()

    val configFlow: Flow<Config> = multiServerStateFlow
        .map { state -> state.activeConfig }
        .distinctUntilChanged()

    private fun parseState(preferences: Preferences): MultiServerState {
        val rawJson = preferences[SERVERS_JSON]
        if (rawJson != null) {
            val parsed: List<Config> = try {
                NetworkClient.sharedGson.fromJson<List<Config>>(rawJson, SERVER_LIST_TYPE)
                    ?.map { cfg ->
                        if (cfg.id.isNotBlank()) cfg else cfg.copy(id = deterministicId(cfg))
                    }
                    ?: emptyList()
            } catch (e: Exception) {
                Log.w("ConfigManager", "Failed to parse servers_json, falling back to empty list", e)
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
        preferences[SERVERS_JSON] = NetworkClient.sharedGson.toJson(servers, SERVER_LIST_TYPE)
        preferences[ACTIVE_SERVER_ID] = resolvedActiveId

        // Keep legacy keys cleaned up after migrating to multi-server representation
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
        }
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
        context.dataStore.edit { preferences ->
            val current = parseState(preferences)
            if (current.servers.any { it.id == serverId }) {
                writeState(preferences, current.servers, serverId)
            }
        }
    }

    /**
     * Removes the server with [serverId]. If it was the active server, automatically selects
     * the next remaining server. Returns `true` if at least one valid server remains.
     */
    suspend fun removeServer(serverId: String): Boolean {
        var hasRemaining = false
        context.dataStore.edit { preferences ->
            val current = parseState(preferences)
            val removedIdx = current.servers.indexOfFirst { it.id == serverId }
            if (removedIdx == -1) {
                hasRemaining = current.servers.any { it.isValid }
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
        }
        return hasRemaining
    }

    suspend fun updateToken(newToken: String, serverId: String? = null) {
        Log.d("ConfigManager", "Updating session token (serverId=${serverId ?: "active"})")
        context.dataStore.edit { preferences ->
            val current = parseState(preferences)
            val targetId = serverId?.takeIf { it.isNotBlank() } ?: current.activeServerId
            if (targetId.isBlank()) return@edit
            val updated = current.servers.map { srv ->
                if (srv.id == targetId) srv.copy(token = newToken) else srv
            }
            writeState(preferences, updated, current.activeServerId)
        }
    }
}
