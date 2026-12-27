package com.rus9n.sratim.core.pairing

import com.google.gson.annotations.SerializedName

data class PairingServerEntryDto(
    @SerializedName("name")
    val name: String = "",
    @SerializedName("serverUrl")
    val serverUrl: String = "",
    @SerializedName("username")
    val username: String = "",
    @SerializedName("password")
    val password: String = "",
    @SerializedName("makeActive")
    val makeActive: Boolean = false
)

data class PairingPlaintextPayloadDto(
    @SerializedName("token")
    val token: String = "",
    @SerializedName("servers")
    val servers: List<PairingServerEntryDto> = emptyList()
)

data class PairingEncryptedRequestDto(
    @SerializedName("chunks")
    val chunks: List<String> = emptyList()
)

data class PairingInfoResponseDto(
    @SerializedName("ok")
    val ok: Boolean = true,
    @SerializedName("app")
    val app: String = "sratim-tv",
    @SerializedName("deviceName")
    val deviceName: String = "",
    @SerializedName("publicKey")
    val publicKey: String = "",
    @SerializedName("expiresInSeconds")
    val expiresInSeconds: Long = 0
)

data class PairingSubmitResponseDto(
    @SerializedName("ok")
    val ok: Boolean,
    @SerializedName("error")
    val error: String? = null,
    @SerializedName("savedCount")
    val savedCount: Int = 0,
    @SerializedName("activeLabel")
    val activeLabel: String? = null
)
