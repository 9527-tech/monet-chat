package com.monet.chat.data.remote

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import java.util.concurrent.TimeUnit

/**
 * Typed view of the Monet Chat signaling server (server.mjs) used by the native client.
 * Only the REST endpoints the app needs are modelled; realtime traffic stays on the
 * `Signaling` WebSocket.
 */
@Serializable
data class IceServerDto(
    val urls: List<String>? = null,
    val url: String? = null,
    val username: String? = null,
    val credential: String? = null,
) {
    fun toUrls(): List<String> = urls ?: listOfNotNull(url)
}

@Serializable
data class ServerInfoDto(
    val version: String = "",
    val features: List<String> = emptyList(),
    @SerialName("iceServers") val iceServers: List<IceServerDto> = emptyList(),
    @SerialName("maxTextLength") val maxTextLength: Int = 0,
    @SerialName("maxFileSize") val maxFileSize: Long = 0,
)

@Serializable
data class RoomsResponseDto(
    val rooms: List<RoomDto> = emptyList(),
)

@Serializable
data class RoomDto(
    val code: String = "",
    val kind: String = "dm",
    val name: String? = null,
    val createdAt: Long = 0,
    val online: Int = 0,
)

@Serializable
data class RoomEnvelopeDto(
    val room: RoomDto? = null,
)

@Serializable
data class JoinRequestDto(val code: String)

@Serializable
data class CreateRoomRequestDto(val kind: String = "dm", val name: String? = null)

@Serializable
data class PeerDto(
    val id: String = "",
    val name: String = "",
)

@Serializable
data class JoinResponseDto(
    val room: RoomDto? = null,
    val peers: List<PeerDto> = emptyList(),
    val already: Boolean = false,
)

@Serializable
data class ErrorDto(val error: String = "")

interface MonetApi {
    @GET("api/info")
    suspend fun info(): ServerInfoDto

    @GET("api/rooms")
    suspend fun rooms(): RoomsResponseDto

    @POST("api/rooms")
    suspend fun createRoom(@Body body: CreateRoomRequestDto): RoomEnvelopeDto

    @POST("api/join")
    suspend fun join(@Body body: JoinRequestDto): JoinResponseDto
}

object ApiFactory {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var cached: Pair<String, MonetApi>? = null

    /** Returns a client bound to [baseUrl]; rebuilt only when the server URL changes. */
    fun of(baseUrl: String): MonetApi {
        val base = if (baseUrl.endsWith('/')) baseUrl else "$baseUrl/"
        cached?.let { (url, api) -> if (url == base) return api }
        val api = Retrofit.Builder()
            .baseUrl(base)
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(MonetApi::class.java)
        cached = base to api
        return api
    }
}
