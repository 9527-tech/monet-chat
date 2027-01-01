package com.monet.chat

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Serverless signalling payload codec — byte-compatible with
 * src/serverless.js: "MONET1.g." + base64url(gzip(json)) or
 * "MONET1.j." + base64url(json). The JSON carries the full SDP
 * (ICE already gathered) plus the sender's signed public profile.
 */
object ServerlessCodec {
    private const val PREFIX = "MONET1."

    fun encode(kind: String, sdpType: String, sdp: String, profile: JSONObject): String {
        val payload = JSONObject().apply {
            put("v", 1)
            put("kind", kind)
            put("sdp", JSONObject().apply {
                put("type", sdpType)
                put("sdp", sdp)
            })
            put("profile", profile)
            put("ts", System.currentTimeMillis())
        }
        val json = payload.toString().toByteArray(Charsets.UTF_8)
        val gz = gzip(json)
        return if (gz.size < json.size) PREFIX + "g." + base64Url(gz)
        else PREFIX + "j." + base64Url(json)
    }

    fun decode(code: String): JSONObject {
        val text = code.trim()
        require(text.startsWith(PREFIX)) { "不是 Monet 无服务器邀请码" }
        val rest = text.removePrefix(PREFIX)
        val kind = rest.substringBefore('.')
        val data = base64UrlDecode(rest.substringAfter('.'))
        val json = if (kind == "g") gunzip(data) else data
        val payload = JSONObject(String(json, Charsets.UTF_8))
        require(payload.optInt("v") == 1) { "邀请码版本不支持" }
        val sdp = payload.optJSONObject("sdp") ?: error("邀请码内容不完整")
        require(sdp.optString("sdp").isNotBlank()) { "邀请码内容不完整" }
        return payload
    }

    private fun gzip(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(bytes) }
        return out.toByteArray()
    }

    private fun gunzip(bytes: ByteArray): ByteArray =
        GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }
}
