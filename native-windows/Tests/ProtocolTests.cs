using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using MonetChat.Core;
using Xunit;

namespace MonetChat.Tests;

/// <summary>
/// Cross-implementation checks: the vectors in vectors.json were produced by the Web 1.4.3
/// code (src/crypto.js via scripts/gen-native-vectors.mjs), so passing means the native
/// clients derive the same keys, verify the same profiles and open the same ciphertexts.
/// </summary>
public class ProtocolTests
{
    private static readonly JsonDocument Vectors = JsonDocument.Parse(
        File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "vectors.json")));

    private static JsonElement Alice => Vectors.RootElement.GetProperty("alice");
    private static JsonElement Bob => Vectors.RootElement.GetProperty("bob");

    private static Identity Load(JsonElement e) => new()
    {
        Id = e.GetProperty("id").GetString()!,
        Name = e.GetProperty("name").GetString()!,
        Bio = e.GetProperty("bio").GetString()!,
        SigPub = e.GetProperty("sigPub").GetString()!,
        EcdhPub = e.GetProperty("ecdhPub").GetString()!,
        Sig = e.GetProperty("sig").GetString()!,
        SigPrivate = e.GetProperty("sigPrivatePkcs8").GetString()!,
        EcdhPrivate = e.GetProperty("ecdhPrivatePkcs8").GetString()!,
        CreatedAt = e.GetProperty("createdAt").GetInt64(),
    };

    [Fact]
    public void WebProfilesVerifyWithNativeCode()
    {
        Assert.True(MonetCrypto.VerifyProfile(Alice.GetProperty("profile")));
        Assert.True(MonetCrypto.VerifyProfile(Bob.GetProperty("profile")));
    }

    [Fact]
    public void TamperedProfileIsRejected()
    {
        var dict = JsonSerializer.Deserialize<Dictionary<string, JsonElement>>(Alice.GetProperty("profile").GetRawText())!;
        dict["name"] = JsonSerializer.SerializeToElement("Mallory");
        var tampered = JsonSerializer.SerializeToElement(dict);
        Assert.False(MonetCrypto.VerifyProfile(tampered));
    }

    [Fact]
    public void NativePublicKeyMatchesWebFormat()
    {
        // The native PublicJson must carry the same fields the Web verifies (id/name/bio/sigPub/ecdhPub/sig).
        var a = Load(Alice);
        using var doc = JsonDocument.Parse(a.PublicJson());
        var root = doc.RootElement;
        Assert.Equal(a.Id, root.GetProperty("id").GetString());
        Assert.Equal(a.SigPub, root.GetProperty("sigPub").GetString());
        Assert.Equal(a.EcdhPub, root.GetProperty("ecdhPub").GetString());
        Assert.Equal(a.Sig, root.GetProperty("sig").GetString());
        Assert.True(MonetCrypto.VerifyProfile(root));
    }

    [Fact]
    public void SessionKeysMatchWebVectorsBothDirections()
    {
        var a = Load(Alice);
        var b = Load(Bob);
        var ab = MonetCrypto.DeriveSessionKey(a, b.Id, b.EcdhPub);
        var ba = MonetCrypto.DeriveSessionKey(b, a.Id, a.EcdhPub);
        Assert.Equal(Vectors.RootElement.GetProperty("keyAliceToBob").GetString(), Convert.ToHexString(ab).ToLowerInvariant());
        Assert.Equal(Vectors.RootElement.GetProperty("keyBobToAlice").GetString(), Convert.ToHexString(ba).ToLowerInvariant());
        Assert.Equal(ab, ba); // symmetric: both sides derive the same pairwise key
    }

    [Fact]
    public void Fs1EphemeralKeysAgreeAndDifferFromStatic()
    {
        var a = Load(Alice);
        var b = Load(Bob);
        using var ephA = MonetCrypto.CreateEphemeral();
        using var ephB = MonetCrypto.CreateEphemeral();
        var ab = MonetCrypto.DeriveEphemeralKey(a, b.Id, b.EcdhPub, ephA, ephB.Pub);
        var ba = MonetCrypto.DeriveEphemeralKey(b, a.Id, a.EcdhPub, ephB, ephA.Pub);
        Assert.Equal(ab, ba);
        var staticKey = MonetCrypto.DeriveSessionKey(a, b.Id, b.EcdhPub);
        Assert.NotEqual(staticKey, ab);
        // A second connection derives a different key (forward secrecy).
        using var ephA2 = MonetCrypto.CreateEphemeral();
        using var ephB2 = MonetCrypto.CreateEphemeral();
        var ab2 = MonetCrypto.DeriveEphemeralKey(a, b.Id, b.EcdhPub, ephA2, ephB2.Pub);
        Assert.NotEqual(ab, ab2);
    }

    [Fact]
    public void ServerlessCodecRoundTrip()
    {
        var a = Load(Alice);
        using var doc = JsonDocument.Parse(a.PublicJson());
        var code = ServerlessCodec.Encode("offer", "offer", "v=0\r\n" + new string('x', 500), doc.RootElement.Clone());
        Assert.StartsWith("MONET1.", code);
        var payload = ServerlessCodec.Decode(code);
        Assert.Equal("offer", payload.GetProperty("kind").GetString());
        Assert.Equal(a.Id, payload.GetProperty("profile").GetProperty("id").GetString());
        Assert.ThrowsAny<Exception>(() => ServerlessCodec.Decode("hello"));
    }

    [Fact]
    public void NativeOpensWebCiphertext()
    {
        var key = Convert.FromHexString(Vectors.RootElement.GetProperty("keyAliceToBob").GetString()!);
        var sample = Vectors.RootElement.GetProperty("sample");
        var plain = MonetCrypto.Decrypt(key, B64.Decode(sample.GetProperty("iv").GetString()!),
            B64.Decode(sample.GetProperty("ct").GetString()!));
        Assert.Equal(sample.GetProperty("plain").GetString(), Encoding.UTF8.GetString(plain));
    }

    [Fact]
    public void AesGcmRoundTripAndTamperDetection()
    {
        var key = RandomNumberGenerator.GetBytes(32);
        var plain = Encoding.UTF8.GetBytes("{\"t\":\"msg\",\"text\":\"你好 ✓\"}");
        var (iv, ct) = MonetCrypto.Encrypt(key, plain);
        Assert.Equal(12, iv.Length);
        Assert.Equal(plain.Length + 16, ct.Length); // ciphertext||tag layout expected by the Web
        Assert.True(plain.AsSpan().SequenceEqual(MonetCrypto.Decrypt(key, iv, ct)));
        ct[0] ^= 1;
        Assert.ThrowsAny<CryptographicException>(() => MonetCrypto.Decrypt(key, iv, ct));
    }

    [Fact]
    public void Base64UrlMatchesWebEncoding()
    {
        // RFC 4648 base64url without padding: Web uses the same alphabet (bytesToB64url).
        var bytes = new byte[] { 0xfb, 0xff, 0xbf, 0x00, 0x3d, 0x2b, 0x2f };
        var s = B64.Url(bytes);
        Assert.DoesNotContain("=", s);
        Assert.DoesNotContain("+", s);
        Assert.DoesNotContain("/", s);
        Assert.Equal("-_-_AD0rLw", s);
        Assert.True(bytes.AsSpan().SequenceEqual(B64.Decode(s)));
        Assert.True(bytes.AsSpan().SequenceEqual(B64.Decode(Convert.ToBase64String(bytes)))); // also accepts padded std base64
    }

    [Fact]
    public void RawAndDerSignaturesAreInterchangeable()
    {
        // ECDSA P-256 r||s (64 bytes) <-> DER, the conversion the Web raw signature format needs.
        using var key = ECDsa.Create(ECCurve.NamedCurves.nistP256);
        var payload = "monet-chat-profile-v1\nabc\nname\nbio\npub";
        var raw = IdentityStore.SignRaw(key, payload);
        Assert.Equal(64, raw.Length);
        Assert.True(IdentityStore.VerifyRaw(key, payload, raw));
        var der = SigRaw.ToDer(raw);
        Assert.True(key.VerifyData(Encoding.UTF8.GetBytes(payload), der, HashAlgorithmName.SHA256, DSASignatureFormat.Rfc3279DerSequence));
        Assert.True(raw.AsSpan().SequenceEqual(SigRaw.FromDer(der)));
        Assert.False(IdentityStore.VerifyRaw(key, payload + "x", raw));
    }
}
