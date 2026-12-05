using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace MonetChat.Core;

/// <summary>Profile identity compatible with Monet Chat Web 1.4.3 (P-256 ECDSA + ECDH).</summary>
public sealed class Identity
{
    public string Id { get; init; } = "";
    public string Name { get; set; } = "";
    public string Bio { get; set; } = "";
    public string SigPub { get; init; } = "";      // base64url raw point (65 bytes)
    public string EcdhPub { get; init; } = "";     // base64url raw point
    public string Sig { get; init; } = "";         // base64url raw r||s (64 bytes)
    public string SigPrivate { get; init; } = "";  // base64url PKCS#8
    public string EcdhPrivate { get; init; } = ""; // base64url PKCS#8
    public long CreatedAt { get; init; }

    public ECDiffieHellman EcdhKey()
    {
        var ecdh = ECDiffieHellman.Create();
        ecdh.ImportPkcs8PrivateKey(B64.Decode(EcdhPrivate), out _);
        return ecdh;
    }

    public string PublicJson() =>
        $$"""{"v":1,"id":"{{Id}}","name":"{{Esc(Name)}}","bio":"{{Esc(Bio)}}","sigPub":"{{SigPub}}","ecdhPub":"{{EcdhPub}}","sig":"{{Sig}}","createdAt":{{CreatedAt}}}""";

    private static string Esc(string s) => s.Replace("\\", "\\\\").Replace("\"", "\\\"").Replace("\n", "\\n");
}

public static class IdentityStore
{
    public static string Dir => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "MonetChat");
    private static string Path_ => Path.Combine(Dir, "identity.json");

    public static Identity? Load()
    {
        try
        {
            if (!File.Exists(Path_)) return null;
            return JsonSerializer.Deserialize<Identity>(File.ReadAllText(Path_));
        }
        catch { return null; }
    }

    public static Identity Create(string name, string bio)
    {
        using var sigKey = ECDsa.Create(ECCurve.NamedCurves.nistP256);
        using var ecdhKey = ECDiffieHellman.Create(ECCurve.NamedCurves.nistP256);

        var sigPub = RawPoint(sigKey.ExportParameters(false).Q);
        var ecdhPub = RawPoint(ecdhKey.ExportParameters(false).Q);
        var sigPub64 = B64.Url(sigPub);
        var ecdhPub64 = B64.Url(ecdhPub);
        var id = Convert.ToHexString(SHA256.HashData(sigPub)).ToLowerInvariant()[..40];

        var payload = $"monet-chat-profile-v1\n{id}\n{name}\n{bio ?? ""}\n{ecdhPub64}";
        var sig = SignRaw(sigKey, payload);

        var identity = new Identity
        {
            Id = id,
            Name = name,
            Bio = bio ?? "",
            SigPub = sigPub64,
            EcdhPub = ecdhPub64,
            Sig = B64.Url(sig),
            SigPrivate = B64.Url(sigKey.ExportPkcs8PrivateKey()),
            EcdhPrivate = B64.Url(ecdhKey.ExportPkcs8PrivateKey()),
            CreatedAt = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()
        };
        Save(identity);
        return identity;
    }

    /// <summary>Re-sign name/bio with the existing signing key (id and keys unchanged).</summary>
    public static Identity Resign(Identity current, string name, string bio)
    {
        name = (name ?? "").Trim();
        if (name.Length == 0) name = current.Name;
        if (name.Length > 32) name = name[..32];
        bio ??= "";
        using var sigKey = ECDsa.Create();
        sigKey.ImportPkcs8PrivateKey(B64.Decode(current.SigPrivate), out _);
        var payload = $"monet-chat-profile-v1\n{current.Id}\n{name}\n{bio}\n{current.EcdhPub}";
        var sig = SignRaw(sigKey, payload);
        var updated = new Identity
        {
            Id = current.Id, Name = name, Bio = bio, SigPub = current.SigPub, EcdhPub = current.EcdhPub,
            Sig = B64.Url(sig), SigPrivate = current.SigPrivate, EcdhPrivate = current.EcdhPrivate, CreatedAt = current.CreatedAt
        };
        Save(updated);
        return updated;
    }

    public static void Save(Identity identity)
    {
        Directory.CreateDirectory(Dir);
        File.WriteAllText(Path_, JsonSerializer.Serialize(identity));
    }

    public static string ProfilePayload(string id, string name, string bio, string ecdhPub) =>
        $"monet-chat-profile-v1\n{id}\n{name}\n{bio ?? ""}\n{ecdhPub}";

    /// <summary>WebCrypto-style raw P1363 signature (r||s, 64 bytes) for a P-256 key.</summary>
    public static byte[] SignRaw(ECDsa key, string payload)
    {
        var der = key.SignData(Encoding.UTF8.GetBytes(payload), HashAlgorithmName.SHA256, DSASignatureFormat.Rfc3279DerSequence);
        return SigRaw.FromDer(der);
    }

    public static bool VerifyRaw(ECDsa key, string payload, byte[] rawSig)
    {
        var der = SigRaw.ToDer(rawSig);
        return key.VerifyData(Encoding.UTF8.GetBytes(payload), der, HashAlgorithmName.SHA256, DSASignatureFormat.Rfc3279DerSequence);
    }

    public static byte[] RawPoint(ECPoint q)
    {
        var x = q.X ?? Array.Empty<byte>();
        var y = q.Y ?? Array.Empty<byte>();
        var raw = new byte[65];
        raw[0] = 4;
        Buffer.BlockCopy(x, 0, raw, 1 + (32 - x.Length), x.Length);
        Buffer.BlockCopy(y, 0, raw, 33 + (32 - y.Length), y.Length);
        return raw;
    }
}

/// <summary>ECDSA signature format conversion: DER SEQUENCE(r, s) ⇄ raw r||s (64 bytes for P-256).</summary>
public static class SigRaw
{
    public static byte[] FromDer(byte[] der)
    {
        // 0x30 len 0x02 rlen r 0x02 slen s
        int rLen = der[3];
        var r = new byte[32];
        var s = new byte[32];
        int rStart = 4 + (der[4] == 0 ? 1 : 0); // skip leading zero pad
        int rActual = Math.Min(rLen - (der[4] == 0 ? 1 : 0), 32);
        Buffer.BlockCopy(der, rStart, r, 32 - rActual, rActual);
        int sOff = 4 + rLen + 2;
        int sLen = der[4 + rLen + 1];
        int sStart = sOff + (der[sOff] == 0 ? 1 : 0);
        int sActual = Math.Min(sLen - (der[sOff] == 0 ? 1 : 0), 32);
        Buffer.BlockCopy(der, sStart, s, 32 - sActual, sActual);
        var raw = new byte[64];
        Buffer.BlockCopy(r, 0, raw, 0, 32);
        Buffer.BlockCopy(s, 0, raw, 32, 32);
        return raw;
    }

    public static byte[] ToDer(byte[] raw)
    {
        static byte[] TrimLeadingZeros(byte[] b)
        {
            int i = 0;
            while (i < b.Length - 1 && b[i] == 0) i++;
            var o = new byte[b.Length - i];
            Buffer.BlockCopy(b, i, o, 0, o.Length);
            return o;
        }
        static byte[] IntDer(byte[] b)
        {
            b = TrimLeadingZeros(b);
            if ((b[0] & 0x80) != 0) return new byte[] { 0 }.Concat(b).ToArray();
            return b;
        }
        var r = IntDer(raw[..32]);
        var s = IntDer(raw[32..]);
        var body = new byte[] { 0x02, (byte)r.Length }.Concat(r).Concat(new byte[] { 0x02, (byte)s.Length }).Concat(s).ToArray();
        return new byte[] { 0x30, (byte)body.Length }.Concat(body).ToArray();
    }
}

public static class B64
{
    public static string Url(byte[] bytes) => Convert.ToBase64String(bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_');

    public static byte[] Decode(string s)
    {
        s = s.Replace('-', '+').Replace('_', '/');
        switch (s.Length % 4) { case 2: s += "=="; break; case 3: s += "="; break; }
        return Convert.FromBase64String(s);
    }

    // Legacy alias kept for older call sites.
    public static byte[] Secode(string s) => Decode(s);
}
