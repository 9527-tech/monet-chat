using System.Net.Http.Json;
using System.Net.WebSockets;
using System.Text;
using System.Text.Json;

namespace MonetChat.Core;

/// <summary>HTTP + WebSocket signalling client for the Monet Chat server.</summary>
public sealed class SignalingClient : IDisposable
{
    private readonly HttpClient _http;
    private ClientWebSocket? _ws;
    private CancellationTokenSource? _cts;
    private readonly TaskCompletionSource _welcome = new(TaskCreationOptions.RunContinuationsAsynchronously);

    public string Base { get; }
    public string Id { get; }
    public bool Connected { get; private set; }
    private string? _sessionToken;
    public event Action<string, JsonElement>? OnEvent;
    public event Action<bool>? OnConnection;

    public SignalingClient(string server, Identity identity)
    {
        Base = server.Trim().TrimEnd('/');
        Id = identity.Id;
        _http = new HttpClient { Timeout = TimeSpan.FromSeconds(20) };
        _identity = identity;
    }

    private readonly Identity _identity;

    public string InviteLink(string code) => $"{Base}/?join={code}";

    public async Task ConnectAsync(CancellationToken ct = default)
    {
        if (_ws != null) return;
        var wsBase = Base.StartsWith("https://") ? "wss://" + Base[8..]
            : Base.StartsWith("http://") ? "ws://" + Base[7..]
            : "wss://" + Base;
        var packed = B64.Url(Encoding.UTF8.GetBytes(_identity.PublicJson()));
        var url = $"{wsBase}/ws?id={Id}&p={packed}";
        var ws = new ClientWebSocket();
        ws.Options.KeepAliveInterval = TimeSpan.FromSeconds(20);
        _cts = new CancellationTokenSource();
        _ws = ws;
        await ws.ConnectAsync(new Uri(url), ct);
        _ = Task.Run(() => ReceiveLoopAsync(ws, _cts.Token));
        await _welcome.Task.WaitAsync(TimeSpan.FromSeconds(15), ct);
    }

    private async Task ReceiveLoopAsync(ClientWebSocket ws, CancellationToken ct)
    {
        var buffer = new byte[64 * 1024];
        var sb = new StringBuilder();
        try
        {
            while (!ct.IsCancellationRequested && ws.State == WebSocketState.Open)
            {
                sb.Clear();
                WebSocketReceiveResult res;
                do
                {
                    res = await ws.ReceiveAsync(new ArraySegment<byte>(buffer), ct);
                    if (res.MessageType == WebSocketMessageType.Close) throw new IOException("closed");
                    sb.Append(Encoding.UTF8.GetString(buffer, 0, res.Count));
                } while (!res.EndOfMessage);
                var text = sb.ToString();
                try
                {
                    string ev;
                    JsonElement data;
                    using (var doc = JsonDocument.Parse(text))
                    {
                        var root = doc.RootElement;
                        ev = root.TryGetProperty("event", out var e) ? e.GetString() ?? "" : "";
                        data = root.TryGetProperty("data", out var d) && d.ValueKind == JsonValueKind.Object ? d.Clone() : default;
                    }
                    if (ev == "welcome")
                    {
                        if (data.ValueKind == JsonValueKind.Object
                            && data.TryGetProperty("sessionToken", out var tok)
                            && tok.ValueKind == JsonValueKind.String)
                            _sessionToken = tok.GetString();
                        Connected = true;
                        _welcome.TrySetResult();
                    }
                    // Handlers may keep the element across awaits, so hand out a detached clone (doc is disposed).
                    OnEvent?.Invoke(ev, data);
                }
                catch (JsonException) { }
            }
        }
        catch (Exception)
        {
            // fall through to disconnect
        }
        finally
        {
            Connected = false;
            if (_ws == ws) _ws = null;
            _welcome.TrySetException(new IOException("signaling closed"));
            OnConnection?.Invoke(false);
        }
    }

    public void Disconnect()
    {
        try { _cts?.Cancel(); _ws?.Abort(); } catch { }
        _ws = null;
        Connected = false;
    }

    public async Task<JsonElement> PostAsync(string path, object body, CancellationToken ct = default)
    {
        using var req = new HttpRequestMessage(HttpMethod.Post, Base + path)
        {
            Content = JsonContent.Create(body),
        };
        if (_sessionToken != null) req.Headers.Add("X-Monet-Session", _sessionToken);
        using var resp = await _http.SendAsync(req, ct);
        var text = await resp.Content.ReadAsStringAsync(ct);
        if (!resp.IsSuccessStatusCode)
        {
            string err = $"HTTP {(int)resp.StatusCode}";
            try { err = JsonDocument.Parse(text).RootElement.GetProperty("error").GetString() ?? err; } catch { }
            throw new InvalidOperationException(err);
        }
        if (string.IsNullOrWhiteSpace(text)) return default;
        using var doc = JsonDocument.Parse(text);
        return doc.RootElement.Clone();
    }

    public Task<JsonElement> JoinRoomAsync(string code) => PostAsync("/api/join", new { id = Id, room = code });
    public Task LeaveRoomAsync(string code) => PostAsync("/api/leave", new { id = Id, room = code });
    public Task<JsonElement> CreateRoomAsync(string kind, string name) => PostAsync("/api/rooms", new { kind, name });

    /// <summary>Never throws: signalling callbacks run on WebRTC threads.</summary>
    public async Task<bool> SendSignalAsync(string to, string room, object data)
    {
        try { await PostAsync("/api/signal", new { from = Id, to, room, data }); return true; }
        catch (Exception ex) { Log.Warn("signal", $"signal to {to[..8]} in {room} failed: {ex.Message}"); return false; }
    }

    public void Dispose()
    {
        Disconnect();
        _http.Dispose();
    }
}

public static class Log
{
    private static readonly string LogPath = Path.Combine(IdentityStore.Dir, "monet.log");
    private static readonly object Gate = new();

    public static void Info(string tag, string msg) => Write("I", tag, msg);
    public static void Warn(string tag, string msg) => Write("W", tag, msg);

    private static void Write(string level, string tag, string msg)
    {
        try
        {
            var line = $"{DateTime.Now:HH:mm:ss.fff} {level}/{tag}: {msg}";
            System.Diagnostics.Debug.WriteLine(line);
            lock (Gate)
            {
                Directory.CreateDirectory(IdentityStore.Dir);
                var fi = new FileInfo(LogPath);
                if (fi.Exists && fi.Length > 2_000_000) File.WriteAllText(LogPath, "");
                File.AppendAllText(LogPath, line + Environment.NewLine);
            }
        }
        catch { }
    }
}
