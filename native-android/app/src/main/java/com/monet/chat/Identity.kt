package com.monet.chat

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

@Serializable
data class StoredIdentity(
    val id: String,
    val name: String,
    val bio: String = "",
    val sigPub: String,
    val ecdhPub: String,
    val sig: String,
    val sigPrivate: String,
    val ecdhPrivate: String,
    val createdAt: Long
)

data class Identity(
    val id: String,
    val name: String,
    val bio: String,
    val sigPub: String,
    val ecdhPub: String,
    val sig: String,
    val sigPrivate: PrivateKey,
    val ecdhPrivate: PrivateKey,
    val createdAt: Long
) {
    fun publicJson(): String = buildString {
        append("{\"v\":1,\"id\":\"").append(id)
        append("\",\"name\":\"").append(jsonEscape(name))
        append("\",\"bio\":\"").append(jsonEscape(bio))
        append("\",\"sigPub\":\"").append(sigPub)
        append("\",\"ecdhPub\":\"").append(ecdhPub)
        append("\",\"sig\":\"").append(sig)
        append("\",\"createdAt\":").append(createdAt).append('}')
    }

    fun toStored(): StoredIdentity = StoredIdentity(
        id, name, bio, sigPub, ecdhPub, sig,
        base64Url(sigPrivate.encoded), base64Url(ecdhPrivate.encoded), createdAt
    )
}

private fun jsonEscape(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")

object IdentityStore {
    private const val PREFS = "monet_identity"
    private const val KEY = "identity"
    private val json = Json { ignoreUnknownKeys = true }

    fun load(context: Context): Identity? {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return null
        return runCatching {
            val s = json.decodeFromString<StoredIdentity>(raw)
            val kf = KeyFactory.getInstance("EC")
            val sig = kf.generatePrivate(PKCS8EncodedKeySpec(base64UrlDecode(s.sigPrivate)))
            val ecdh = kf.generatePrivate(PKCS8EncodedKeySpec(base64UrlDecode(s.ecdhPrivate)))
            Identity(s.id, s.name, s.bio, s.sigPub, s.ecdhPub, s.sig, sig, ecdh, s.createdAt)
        }.getOrNull()
    }

    fun save(context: Context, identity: Identity) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY, json.encodeToString(StoredIdentity.serializer(), identity.toStored()))
            .apply()
    }

    fun create(context: Context, name: String, bio: String = ""): Identity {
        val sigPair = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        val ecdhPair = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()

        val sigPub = rawPoint(sigPair.public.encoded)
        val ecdhPub = rawPoint(ecdhPair.public.encoded)
        val sigPub64 = base64Url(sigPub)
        val ecdhPub64 = base64Url(ecdhPub)
        val id = sha256(sigPub).joinToString("") { "%02x".format(it) }.take(40)

        val payload = "monet-chat-profile-v1\n$id\n$name\n${bio.ifBlank { "" }}\n$ecdhPub64"
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(sigPair.private)
        signer.update(payload.toByteArray(Charsets.UTF_8))
        val sig = base64Url(derToRaw(signer.sign()))

        val identity = Identity(
            id = id,
            name = name,
            bio = bio,
            sigPub = sigPub64,
            ecdhPub = ecdhPub64,
            sig = sig,
            sigPrivate = sigPair.private,
            ecdhPrivate = ecdhPair.private,
            createdAt = System.currentTimeMillis()
        )
        save(context, identity)
        return identity
    }

    private fun rawPoint(encoded: ByteArray): ByteArray {
        val offset = encoded.size - 65
        require(offset >= 0 && encoded[offset] == 0x04.toByte()) { "not a P-256 point" }
        return encoded.copyOfRange(offset, encoded.size)
    }

    private fun derToRaw(der: ByteArray): ByteArray {
        var i = 0
        require(der[i++] == 0x30.toByte())
        i++
        require(der[i++] == 0x02.toByte())
        var rLen = der[i++].toInt() and 0xff
        var r = der.copyOfRange(i, i + rLen); i += rLen
        require(der[i++] == 0x02.toByte())
        var sLen = der[i++].toInt() and 0xff
        var s = der.copyOfRange(i, i + sLen)
        r = trimLeadingZeros(r); s = trimLeadingZeros(s)
        val out = ByteArray(64)
        System.arraycopy(r, 0, out, 32 - r.size, r.size)
        System.arraycopy(s, 0, out, 64 - s.size, s.size)
        return out
    }

    private fun trimLeadingZeros(b: ByteArray): ByteArray {
        var i = 0
        while (i < b.size - 1 && b[i] == 0.toByte()) i++
        return b.copyOfRange(i, b.size)
    }
}

fun base64Url(bytes: ByteArray): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

fun base64UrlDecode(s: String): ByteArray =
    Base64.getUrlDecoder().decode(s)

fun sha256(bytes: ByteArray): ByteArray =
    MessageDigest.getInstance("SHA-256").digest(bytes)

fun shortId(id: String): String = id.take(8)
