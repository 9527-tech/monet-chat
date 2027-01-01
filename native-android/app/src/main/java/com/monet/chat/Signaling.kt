package com.monet.chat

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import android.util.Base64
import android.util.Log
import java.util.concurrent.TimeUnit

class SignalingClient(
    private val identity: Identity,
    private val server: String,
    private val onEvent: (String, JSONObject) -> Unit
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
    private var socket: WebSocket? = null
    private var welcome: CompletableDeferred<Unit>? = null
    @Volatile private var closed = false
    @Volatile private var sessionToken: String? = null
    @Volatile var connected = false
        private set

    private val base: String get() = server.trim().trimEnd('/')

    suspend fun connect() {
        if (socket != null) return
        val done = CompletableDeferred<Unit>()
        welcome = done
        val wsBase = when {
            base.startsWith("https://") -> "wss://${base.removePrefix("https://")}"
            base.startsWith("http://") -> "ws://${base.removePrefix("http://")}"
            else -> "wss://$base"
        }
        val packed = Base64.encodeToString(
            identity.publicJson().toByteArray(Charsets.UTF_8),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
        val url = "$wsBase/ws?id=${identity.id}&p=$packed"
        val request = Request.Builder().url(url).build()
        socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = Unit
            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching {
                    val obj = JSONObject(text)
                    val event = obj.optString("event")
                    val data = obj.optJSONObject("data") ?: JSONObject()
                    if (event == "welcome") {
                        sessionToken = data.optString("sessionToken").ifBlank { sessionToken }
                        connected = true
                        if (done.isCompleted.not()) done.complete(Unit)
                    }
                    onEvent(event, data)
                }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                connected = false
                if (!done.isCompleted) done.completeExceptionally(t)
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                connected = false
                socket = null
                if (!done.isCompleted) done.completeExceptionally(IllegalStateException("信令连接已关闭"))
            }
        })
        try {
            withTimeout(15000) { done.await() }
        } catch (t: Throwable) {
            socket?.close(1000, "timeout")
            socket = null
            throw t
        }
    }

    fun disconnect() {
        closed = true
        socket?.close(1000, "bye")
        socket = null
    }

    fun joinRoom(code: String): JSONObject = post("/api/join", JSONObject().apply {
        put("id", identity.id)
        put("room", code)
    })

    fun leaveRoom(code: String) {
        runCatching { post("/api/leave", JSONObject().apply { put("id", identity.id); put("room", code) }) }
    }

    fun createRoom(kind: String, name: String): JSONObject = post("/api/rooms", JSONObject().apply {
        put("kind", kind)
        put("name", name)
    })

    /** Never throws — signalling callbacks run on WebRTC threads where an exception aborts the process. */
    fun sendSignal(to: String, room: String, data: JSONObject): Boolean = runCatching {
        post("/api/signal", JSONObject().apply {
            put("from", identity.id)
            put("to", to)
            put("room", room)
            put("data", data)
        })
        true
    }.onFailure { Log.w("MonetSignal", "signal to ${to.take(8)} in $room failed: ${it.message}") }
        .getOrDefault(false)

    private fun post(path: String, body: JSONObject): JSONObject {
        val builder = Request.Builder()
            .url(base + path)
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        sessionToken?.let { builder.header("X-Monet-Session", it) }
        val request = builder.build()
        http.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException(
                    runCatching { JSONObject(text).optString("error") }
                        .getOrNull()?.takeIf { it.isNotBlank() } ?: "HTTP ${response.code}"
                )
            }
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        }
    }
}
