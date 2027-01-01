using System.IO.Compression;
using System.Text;
using System.Text.Json;

namespace MonetChat.Core;

/// <summary>
/// Serverless signalling payload codec — byte-compatible with
/// src/serverless.js: "MONET1.g." + base64url(gzip(json)) or
/// "MONET1.j." + base64url(json). The JSON carries the full SDP
/// (ICE already gathered) plus the sender's signed public profile.
/// Shared by native-windows and native-linux (which compiles Core/).
/// </summary>
public static class ServerlessCodec
{
    private const string Prefix = "MONET1.";

    public static string Encode(string kind, string sdpType, string sdp, JsonElement profile)
    {
        var payload = JsonSerializer.SerializeToElement(new
        {
            v = 1,
            kind,
            sdp = new { type = sdpType, sdp },
            profile,
            ts = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()
        });
        var json = JsonSerializer.SerializeToUtf8Bytes(payload);
        var gz = Gzip(json);
        return gz.Length < json.Length
            ? Prefix + "g." + B64.Url(gz)
            : Prefix + "j." + B64.Url(json);
    }

    public static JsonElement Decode(string code)
    {
        var text = code.Trim();
        if (!text.StartsWith(Prefix, StringComparison.Ordinal))
            throw new InvalidOperationException("不是 Monet 无服务器邀请码");
        var rest = text[Prefix.Length..];
        var dot = rest.IndexOf('.');
        if (dot < 0) throw new InvalidOperationException("邀请码内容不完整");
        var kind = rest[..dot];
        var data = B64.Decode(rest[(dot + 1)..]);
        var json = kind == "g" ? Gunzip(data) : data;
        using var doc = JsonDocument.Parse(json);
        var payload = doc.RootElement.Clone();
        if (!payload.TryGetProperty("v", out var v) || v.GetInt32() != 1)
            throw new InvalidOperationException("邀请码版本不支持");
        if (!payload.TryGetProperty("sdp", out var sdp)
            || !sdp.TryGetProperty("sdp", out var s)
            || string.IsNullOrWhiteSpace(s.GetString()))
            throw new InvalidOperationException("邀请码内容不完整");
        return payload;
    }

    private static byte[] Gzip(byte[] bytes)
    {
        using var ms = new MemoryStream();
        using (var gz = new GZipStream(ms, CompressionLevel.Optimal, leaveOpen: true))
            gz.Write(bytes, 0, bytes.Length);
        return ms.ToArray();
    }

    private static byte[] Gunzip(byte[] bytes)
    {
        using var input = new MemoryStream(bytes);
        using var gz = new GZipStream(input, CompressionMode.Decompress);
        using var output = new MemoryStream();
        gz.CopyTo(output);
        return output.ToArray();
    }
}
