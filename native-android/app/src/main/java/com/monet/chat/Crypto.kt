package com.monet.chat

import org.json.JSONObject
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Crypto primitives shared with the 1.x web client. */
object MonetCrypto {
    private val random = SecureRandom()
    private val p256: ECParameterSpec by lazy {
        val kp = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        (kp.public as java.security.interfaces.ECPublicKey).params
    }

    fun publicKey(raw: ByteArray): java.security.PublicKey {
        require(raw.size == 65 && raw[0] == 4.toByte()) { "invalid P-256 point" }
        val x = BigInteger(1, raw.copyOfRange(1, 33))
        val y = BigInteger(1, raw.copyOfRange(33, 65))
        return KeyFactory.getInstance("EC").generatePublic(
            ECPublicKeySpec(ECPoint(x, y), p256)
        )
    }

    fun fingerprint(rawSigPub: ByteArray): String =
        sha256(rawSigPub).joinToString("") { "%02x".format(it) }.take(40)

    fun verifyProfile(json: JSONObject): Boolean {
        return runCatching {
            val id = json.getString("id")
            val name = json.optString("name", "")
            val bio = json.optString("bio", "")
            val sigPub = base64UrlDecode(json.getString("sigPub"))
            val ecdhPub = json.getString("ecdhPub")
            val sig = rawToDer(base64UrlDecode(json.getString("sig")))
            if (fingerprint(sigPub) != id) return false
            val payload = "monet-chat-profile-v1\n$id\n$name\n$bio\n$ecdhPub"
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(publicKey(sigPub))
            verifier.update(payload.toByteArray(Charsets.UTF_8))
            verifier.verify(sig)
        }.getOrDefault(false)
    }

    private fun sharedSecret(privateKey: PrivateKey, peerPubB64: String): ByteArray {
        val agreement = KeyAgreement.getInstance("ECDH")
        agreement.init(privateKey)
        agreement.doPhase(publicKey(base64UrlDecode(peerPubB64)), true)
        return agreement.generateSecret()
    }

    fun deriveSessionKey(identity: Identity, peerId: String, peerEcdhPub: String): ByteArray {
        val shared = sharedSecret(identity.ecdhPrivate, peerEcdhPub)
        val ids = listOf(identity.id, peerId).sorted()
        val salt = "monet-chat/salt/v1|${ids.joinToString("|")}".toByteArray(Charsets.UTF_8)
        val info = "monet-chat/e2ee/v1|aes-256-gcm|${ids.joinToString("|")}".toByteArray(Charsets.UTF_8)
        return hkdf(shared, salt, info, 32)
    }

    /** Throwaway ECDH keypair for one connection (fs1 forward secrecy). */
    class Ephemeral(val privateKey: PrivateKey, val pub: String)

    fun createEphemeral(): Ephemeral {
        val kp = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        val w = (kp.public as java.security.interfaces.ECPublicKey).w
        fun coord(v: BigInteger): ByteArray {
            val raw = v.toByteArray()
            return if (raw.size >= 32) raw.copyOfRange(raw.size - 32, raw.size)
            else ByteArray(32 - raw.size) + raw
        }
        val point = byteArrayOf(4) + coord(w.affineX) + coord(w.affineY)
        return Ephemeral(kp.private, base64Url(point))
    }

    /**
     * fs1 traffic key: HKDF over ephemeral||static shared secrets.
     * Must match src/crypto.js deriveEphemeralKey byte for byte.
     */
    fun deriveEphemeralKey(
        identity: Identity, peerId: String, peerEcdhPub: String,
        ephemeral: Ephemeral, peerEphPub: String
    ): ByteArray {
        val ikm = sharedSecret(ephemeral.privateKey, peerEphPub) +
            sharedSecret(identity.ecdhPrivate, peerEcdhPub)
        val ids = listOf(identity.id, peerId).sorted()
        val ephs = listOf(ephemeral.pub, peerEphPub).sorted()
        val salt = "monet-chat/salt/fs1|${ids.joinToString("|")}|${ephs.joinToString("|")}"
            .toByteArray(Charsets.UTF_8)
        val info = "monet-chat/e2ee/fs1|aes-256-gcm|${ids.joinToString("|")}"
            .toByteArray(Charsets.UTF_8)
        return hkdf(ikm, salt, info, 32)
    }

    fun encrypt(key: ByteArray, plain: ByteArray): Pair<ByteArray, ByteArray> {
        val iv = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        return iv to cipher.doFinal(plain)
    }

    fun decrypt(key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        return cipher.doFinal(data)
    }

    fun rawToDer(raw: ByteArray): ByteArray {
        require(raw.size == 64) { "invalid raw signature" }
        val r = BigInteger(1, raw.copyOfRange(0, 32)).toByteArray()
        val s = BigInteger(1, raw.copyOfRange(32, 64)).toByteArray()
        fun integer(v: ByteArray): ByteArray = byteArrayOf(0x02) + derLen(v.size) + v
        val body = integer(r) + integer(s)
        return byteArrayOf(0x30) + derLen(body.size) + body
    }

    private fun trim(v: ByteArray): ByteArray {
        var i = 0
        while (i < v.size - 1 && v[i] == 0.toByte()) i++
        return v.copyOfRange(i, v.size)
    }

    private fun derLen(n: Int): ByteArray = when {
        n < 0x80 -> byteArrayOf(n.toByte())
        n < 0x100 -> byteArrayOf(0x81.toByte(), n.toByte())
        else -> byteArrayOf(0x82.toByte(), (n shr 8).toByte(), n.toByte())
    }

    private fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, size: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(salt, "HmacSHA256"))
        val prk = mac.doFinal(ikm)
        val out = ByteArray(size)
        var t = ByteArray(0)
        var pos = 0
        var counter = 1
        while (pos < size) {
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(t)
            mac.update(info)
            mac.update(counter.toByte())
            t = mac.doFinal()
            val n = minOf(t.size, size - pos)
            System.arraycopy(t, 0, out, pos, n)
            pos += n
            counter++
        }
        return out
    }

    fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    fun aesKeyIdentity(identity: Identity): PrivateKey = identity.ecdhPrivate
}
