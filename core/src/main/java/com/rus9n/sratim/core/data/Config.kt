package com.rus9n.sratim.core.data

import com.google.gson.annotations.SerializedName
import java.util.UUID

data class Config(
    @SerializedName("id")
    val id: String = "",
    @SerializedName("name")
    val name: String = "",
    @SerializedName("serverUrl")
    val serverUrl: String = "",
    @SerializedName("username")
    val username: String = "",
    @SerializedName("password")
    val password: String = "",
    @SerializedName("token")
    val token: String = ""
) {
    val isValid: Boolean
        get() = serverUrl.isNotBlank() && username.isNotBlank() && password.isNotBlank() && token.isNotBlank()

    val cleanHost: String
        get() {
            val trimmed = serverUrl.trim()
                .removePrefix("https://")
                .removePrefix("http://")
                .trimEnd('/')
            return trimmed.ifBlank { "Server" }
        }

    fun withEnsuredId(): Config {
        return if (id.isNotBlank()) this else copy(id = UUID.randomUUID().toString())
    }
}

data class MultiServerState(
    val servers: List<Config> = emptyList(),
    val activeServerId: String = ""
) {
    val activeConfig: Config
        get() = servers.firstOrNull { it.id == activeServerId }
            ?: servers.firstOrNull()
            ?: Config()

    fun displayLabel(config: Config): String {
        val custom = config.name.trim()
        if (custom.isNotEmpty()) return custom

        val host = config.cleanHost
        val sameHostCount = servers.count {
            it.cleanHost.equals(host, ignoreCase = true) && it.name.isBlank()
        }
        return if (sameHostCount > 1 && config.username.isNotBlank()) {
            "${config.username.trim()}@$host"
        } else {
            host
        }
    }
}
