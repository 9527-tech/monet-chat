using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace MonetChat.Core;

/// <summary>Crypto primitives shared with Monet Chat Web 1.4.3 (P-256 ECDH + HKDF-SHA256 + AES-256-GCM).</summary>
public static class MonetCrypto
{
    /// <summary>Verifies the profile signature (raw P1363) and that id == sha256(sigPub)[..40].</summary>
    public static bool VerifyProfile(JsonElement profile)
    {
        try
        {
            if (profile.ValueKind != JsonValueKind.Object) return false;
            var id = profile.GetProperty("id").GetString() ?? "";
            var name = profile.GetProperty("name").GetString() ?? "";
            var bio = profile.TryGetProperty("bio", out var b) ? b.GetString() ?? "" : "";
            var sigPub = B64.Decode(profile.GetProperty("sigPub").GetString() ?? "");
            var ecdhPub = profile.GetProperty("ecdhPub").GetString() ?? "";
            var sig = B64.Decode(profile.GetProperty("sig").GetString() ?? "");
            if (sigPub.Length != 65 || sig.Length != 64) return false;

            var fp = Convert.ToHexString(SHA256.HashData(sigPub)).ToLowerInvariant()[..40];
            if (fp != id) return false;

            using var key = ECDsa.Create();
            key.ImportParameters(Point(sigPub));
            var payload = IdentityStore.ProfilePayload(id, name, bio, ecdhPub);
            return IdentityStore.VerifyRaw(key, payload, sig);
        }
        catch { return false; }
    }

    /// <summary>Session key: ECDH(me private, peer ecdhPub) → HKDF-SHA256 with Monet salt/info (ids sorted).</summary>
    public static byte[] DeriveSessionKey(Identity me, string peerId, string peerEcdhPub)
    {
        using var peerKey = ECDiffieHellman.Create();
        peerKey.ImportParameters(Point(B64.Decode(peerEcdhPub)));
        using var mine = me.EcdhKey();
        var secret = mine.DeriveRawSecretAgreement(peerKey.PublicKey);
        var a = string.CompareOrdinal(me.Id, peerId) < 0 ? me.Id : peerId;
        var b = string.CompareOrdinal(me.Id, peerId) < 0 ? peerId : me.Id;
        var salt = Encoding.UTF8.GetBytes($"monet-chat/salt/v1|{a}|{b}");
        var info = Encoding.UTF8.GetBytes($"monet-chat/e2ee/v1|aes-256-gcm|{a}|{b}");
        return HKDF.DeriveKey(HashAlgorithmName.SHA256, secret, 32, salt, info);
    }

    /// <summary>AES-256-GCM encrypt. Returns (iv[12], ciphertext||tag).</summary>
    public static (byte[] iv, byte[] ct) Encrypt(byte[] key, byte[] plain)
    {
        var iv = RandomNumberGenerator.GetBytes(12);
        var ct = new byte[plain.Length + 16];
        using var gcm = new AesGcm(key, AesGcm.TagByteSizes.MaxSize);
        gcm.Encrypt(iv, plain, ct.AsSpan(0, plain.Length), ct.AsSpan(plain.Length));
        return (iv, ct);
    }

    /// <summary>AES-256-GCM decrypt of (iv[12], ciphertext||tag).</summary>
    public static byte[] Decrypt(byte[] key, byte[] iv, byte[] ct)
    {
        if (ct.Length < 16) throw new CryptographicException("ciphertext too short");
        var plain = new byte[ct.Length - 16];
        using var gcm = new AesGcm(key, AesGcm.TagByteSizes.MaxSize);
        gcm.Decrypt(iv, ct.AsSpan(0, plain.Length), ct.AsSpan(plain.Length), plain);
        return plain;
    }

    private static ECParameters Point(byte[] raw)
    {
        if (raw.Length == 65 && raw[0] == 4)
        {
            return new ECParameters
            {
                Curve = ECCurve.NamedCurves.nistP256,
                Q = new ECPoint { X = raw[1..33], Y = raw[33..] }
            };
        }
        throw new CryptographicException("expected uncompressed P-256 point");
    }
}
