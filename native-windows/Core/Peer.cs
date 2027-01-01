using System.Collections.Concurrent;
using System.Text;
using System.Text.Json;
using SIPSorcery.Net;

namespace MonetChat.Core;

public sealed class PeerProfile
{
    public string Id { get; init; } = "";
    public string Name { get; init; } = "对方";
    public string EcdhPub { get; init; } = "";
    public JsonElement Raw { get; init; }

    public static PeerProfile From(JsonElement p) => new()
    {
        Id = p.TryGetProperty("id", out var i) ? i.GetString() ?? "" : "",
        Name = p.TryGetProperty("name", out var n) ? n.GetString() ?? "" : "",
        EcdhPub = p.TryGetProperty("ecdhPub", out var e) ? e.GetString() ?? "" : "",
        Raw = p.Clone()
    };
}

public sealed class IncomingFile
{
    public string TransferId = "";
    public string MsgId = "";
    public string Name = "file";
    public string Mime = "application/octet-stream";
    public string Kind = "file";
    public string Room = "";
    public long Size;
    public int Total;
    public byte[]?[] Chunks = Array.Empty<byte[]?>();
}

public sealed class PeerEvents
{
    public Action<string>? OnStatus;
    public Action<string, string>? OnPeerReady;      // peerId, name
    public Action<string, string, string, JsonElement>? OnMessage; // peerId, name, room, payload
    public Action<string, string, IncomingFile, byte[]>? OnFile;   // peerId, name, file, bytes
}

/// <summary>Manages one encrypted DataChannel link per peer. Mirrors native-android Peer.kt.</summary>
public sealed class PeerManager
{
    public const int FileChunk = 48 * 1024;
    private readonly Identity _identity;
    private readonly SignalingClient _signal;
    private readonly PeerEvents _events;
    private readonly string? _turnUrl, _turnUser, _turnPass;

    public readonly ConcurrentDictionary<string, PeerLink> Links = new();
    public readonly ConcurrentDictionary<string, HashSet<string>> Rooms = new();

    public PeerManager(Identity identity, SignalingClient signal, string? turnUrl, string? turnUser, string? turnPass, PeerEvents events)
    {
        _identity = identity;
        _signal = signal;
        _events = events;
        _turnUrl = turnUrl;
        _turnUser = turnUser;
        _turnPass = turnPass;
    }

    public List<RTCIceServer> IceServers()
    {
        var list = new List<RTCIceServer>();
        // Domestic STUN first: Google STUN is unreliable from mainland China.
        foreach (var u in new[] {
            "stun:stun.miwifi.com:3478", "stun:stun.chat.bilibili.com:3478",
            "stun:stun.douyucdn.cn:18000", "stun:stun.cloudflare.com:3478",
            "stun:stun.l.google.com:19302", "stun:stun1.l.google.com:19302" })
            list.Add(new RTCIceServer { urls = u });
        if (!string.IsNullOrWhiteSpace(_turnUrl))
        {
            foreach (var u in _turnUrl.Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries))
                list.Add(new RTCIceServer { urls = u, username = _turnUser ?? "", credential = _turnPass ?? "" });
        }
        return list;
    }

    public void OnPeerJoined(string room, JsonElement peer)
    {
        var id = peer.TryGetProperty("id", out var i) ? i.GetString() ?? "" : "";
        if (id.Length == 0 || id == _identity.Id) return;
        Log.Info("peer", $"peer-joined room={room} id={id[..8]}");
        Rooms.GetOrAdd(room, _ => new HashSet<string>()).Add(id);
        EnsureLink(PeerProfile.From(peer), room);
    }

    public void OnSignal(string room, string from, JsonElement data, JsonElement? profile)
    {
        PeerLink? link = Links.TryGetValue(from, out var l) ? l : null;
        if (link == null && profile.HasValue && PeerProfile.From(profile.Value).Id == from)
            link = EnsureLink(PeerProfile.From(profile.Value), room);
        if (link == null) return;
        var kind = data.TryGetProperty("kind", out var k) ? k.GetString() ?? "" : "";
        switch (kind)
        {
            case "description":
                if (!data.TryGetProperty("description", out var d)) return;
                var type = d.TryGetProperty("type", out var t) ? t.GetString() ?? "" : "";
                var sdp = d.TryGetProperty("sdp", out var s) ? s.GetString() ?? "" : "";
                if (!string.IsNullOrWhiteSpace(sdp)) _ = link.SetRemoteAsync(type, sdp);
                break;
            case "candidate":
                if (!data.TryGetProperty("candidate", out var c)) return;
                var cand = c.TryGetProperty("candidate", out var cs) ? cs.GetString() ?? "" : "";
                if (string.IsNullOrWhiteSpace(cand)) return;
                var mid = c.TryGetProperty("sdpMid", out var m) && m.ValueKind == JsonValueKind.String ? m.GetString() ?? "0" : "0";
                int idx = c.TryGetProperty("sdpMLineIndex", out var mi) && mi.TryGetInt32(out var x) ? x : 0;
                _ = link.AddCandidateAsync(cand, mid, idx);
                break;
        }
    }

    public void OnPeerLeft(string room, string peerId)
    {
        if (Rooms.TryGetValue(room, out var set)) set.Remove(peerId);
        if (!Rooms.Values.Any(s => s.Contains(peerId)) && Links.TryRemove(peerId, out var link)) link.Close();
    }

    public async Task JoinRoomAsync(string code)
    {
        var data = await _signal.JoinRoomAsync(code);
        Rooms.GetOrAdd(code, _ => new HashSet<string>());
        if (data.ValueKind == JsonValueKind.Object && data.TryGetProperty("peers", out var peers) && peers.ValueKind == JsonValueKind.Array)
            foreach (var p in peers.EnumerateArray()) OnPeerJoined(code, p);
    }

    public PeerLink? Link(string peerId) => Links.TryGetValue(peerId, out var l) ? l : null;

    /* ------------------------- serverless mode ------------------------- */

    private PeerLink? _pendingServerless;

    /// <summary>Step 1 (initiator): generate an invite code to send out-of-band.</summary>
    public void CreateServerlessOffer(Action<string> onCode, Action<string> onError)
    {
        try
        {
            var dummy = new PeerProfile { Id = "serverless-pending", Name = "对方", EcdhPub = "" };
            var link = new PeerLink(_identity, _signal, dummy, IceServers(), _events).WithRoom("serverless");
            link.Serverless = true;
            link.ServerlessCodeCallback = onCode;
            _pendingServerless = link;
            link.StartServerlessOffer();
        }
        catch (Exception ex) { onError(ex.Message); }
    }

    /// <summary>Step 3 (initiator): accept the responder's answer code.</summary>
    public void AcceptServerlessAnswer(string code, Action<string> onError)
    {
        try
        {
            var payload = ServerlessCodec.Decode(code);
            if (Str(payload, "kind") != "answer") throw new InvalidOperationException("这不是应答码");
            if (!payload.TryGetProperty("profile", out var profile))
                throw new InvalidOperationException("应答码缺少身份资料");
            if (!MonetCrypto.VerifyProfile(profile))
                throw new InvalidOperationException("对端身份验证失败");
            var link = _pendingServerless ?? throw new InvalidOperationException("请先生成邀请码");
            _pendingServerless = null;
            link.AdoptPeer(PeerProfile.From(profile));
            Links[link.PeerId] = link;
            var sdp = payload.GetProperty("sdp");
            _ = link.SetRemoteAsync(Str(sdp, "type"), Str(sdp, "sdp"));
        }
        catch (Exception ex) { onError(ex.Message); }
    }

    /// <summary>Step 2 (responder): turn an invite code into an answer code.</summary>
    public void CreateServerlessAnswer(string code, Action<string> onCode, Action<string> onError)
    {
        try
        {
            var payload = ServerlessCodec.Decode(code);
            if (Str(payload, "kind") != "offer") throw new InvalidOperationException("这不是发起方的邀请码");
            if (!payload.TryGetProperty("profile", out var profile))
                throw new InvalidOperationException("邀请码缺少身份资料");
            if (!MonetCrypto.VerifyProfile(profile))
                throw new InvalidOperationException("对端身份验证失败");
            var link = new PeerLink(_identity, _signal, PeerProfile.From(profile), IceServers(), _events)
                .WithRoom("serverless");
            link.Serverless = true;
            link.ServerlessCodeCallback = onCode;
            Links[link.PeerId] = link;
            link.StartServerlessAnswer();
            var sdp = payload.GetProperty("sdp");
            _ = link.SetRemoteAsync(Str(sdp, "type"), Str(sdp, "sdp"));
        }
        catch (Exception ex) { onError(ex.Message); }
    }

    private static string Str(JsonElement e, string name) =>
        e.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.String ? v.GetString() ?? "" : "";

    public string? TargetPeer(string? preferred, string? room)
    {
        if (preferred != null && Links.TryGetValue(preferred, out var l) && l.Ready) return preferred;
        if (string.IsNullOrWhiteSpace(room)) return null;
        return Links.Values.FirstOrDefault(x => x.Ready && x.Rooms.Contains(room))?.PeerId;
    }

    public bool IsReady(string peerId) => Links.TryGetValue(peerId, out var l) && l.Ready;

    public bool SendText(string peerId, string room, string msgId, string text)
    {
        if (!Links.TryGetValue(peerId, out var l)) return false;
        var payload = new
        {
            t = "msg",
            room,
            chatType = "dm",
            msg = new { id = msgId, ts = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(), type = "text", text, fromName = _identity.Name }
        };
        return l.SendJson(JsonSerializer.SerializeToElement(payload)) || true;
    }

    public bool SendControl(string peerId, JsonElement payload) =>
        Links.TryGetValue(peerId, out var l) && l.SendJson(payload);

    public bool SendFile(string peerId, string room, string msgId, string name, string mime, string kind, byte[] bytes, int duration = 0, int width = 0, int height = 0)
    {
        if (!Links.TryGetValue(peerId, out var l) || !l.FileReady) return false;
        var ts = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        var meta = new Dictionary<string, object> { ["name"] = name, ["mime"] = mime, ["size"] = bytes.Length, ["kind"] = kind };
        if (duration > 0) meta["duration"] = duration;
        if (width > 0) { meta["width"] = width; meta["height"] = height; }
        var msg = JsonSerializer.SerializeToElement(new { t = "msg", room, chatType = "dm", msg = new { id = msgId, ts, type = kind, text = "", fromName = _identity.Name, meta } });
        var tid = $"{msgId[^Math.Min(10, msgId.Length)..]}-{_identity.Id[..4]}";
        var start = JsonSerializer.SerializeToElement(new
        {
            t = "file-start", transferId = tid, msgId, chatId = $"dm:{peerId}", room, chatType = "dm",
            name, size = bytes.Length, mime, kind, width, height, ts,
            total = (bytes.Length + FileChunk - 1) / FileChunk, chunkSize = FileChunk
        });
        return l.SendFile(start, bytes);
    }

    private PeerLink EnsureLink(PeerProfile peer, string room)
    {
        var link = Links.GetOrAdd(peer.Id, _ => new PeerLink(_identity, _signal, peer, IceServers(), _events)).WithRoom(room);
        link.Start();
        return link;
    }

    public void Shutdown()
    {
        foreach (var l in Links.Values) l.Close();
        Links.Clear();
    }
}

public sealed class PeerLink
{
    private readonly Identity _identity;
    private readonly SignalingClient _signal;
    private readonly PeerEvents _events;
    private readonly List<RTCIceServer> _ice;
    public string PeerId { get; private set; }
    public PeerProfile Profile { get; private set; }
    public bool Serverless { get; set; }
    public Action<string>? ServerlessCodeCallback { get; set; }
    private bool _serverlessCodeSent;

    public void AdoptPeer(PeerProfile profile)
    {
        Profile = profile;
        PeerId = profile.Id;
        _peerName = profile.Name;
    }

    public void StartServerlessOffer() { _initiator = true; Start(); }
    public void StartServerlessAnswer() { _initiator = false; Start(); }

    private void EmitServerlessCode(string kind)
    {
        if (_serverlessCodeSent) return;
        var desc = _pc?.localDescription;
        if (desc == null) return;
        _serverlessCodeSent = true;
        var profile = JsonSerializer.Deserialize<JsonElement>(_identity.PublicJson());
        var code = ServerlessCodec.Encode(kind, desc.type.ToString(), desc.sdp.ToString(), profile);
        ServerlessCodeCallback?.Invoke(code);
    }

    private void ScheduleServerlessCode(string kind) =>
        _ = Task.Run(async () => { await Task.Delay(8000); EmitServerlessCode(kind); });
    public readonly HashSet<string> Rooms = new();
    private RTCPeerConnection? _pc;
    private RTCDataChannel? _channel, _fileChannel;
    private byte[]? _key;
    private byte[]? _staticKey;
    private MonetCrypto.Ephemeral? _ephemeral;
    private string _peerName;
    private volatile bool _ready, _closed, _remoteSet, _announced;
    private bool _initiator;
    private int _reconnectAttempts;
    private CancellationTokenSource? _reconnectCts;
    private readonly ConcurrentQueue<JsonElement> _queue = new();
    private readonly ConcurrentDictionary<string, IncomingFile> _incoming = new();
    private readonly object _lock = new();

    public PeerLink(Identity identity, SignalingClient signal, PeerProfile profile, List<RTCIceServer> ice, PeerEvents events)
    {
        _identity = identity; _signal = signal; _events = events; _ice = ice; Profile = profile;
        PeerId = profile.Id; _peerName = profile.Name;
        _initiator = string.CompareOrdinal(identity.Id, profile.Id) < 0;
        // Do NOT start here: the room is attached right after construction (EnsureLink → WithRoom), and the
        // offer must carry that room or the server rejects it with 不在同一房间.
    }

    public bool Ready => _ready;
    public bool FileReady => _ready && _fileChannel != null && _fileChannel.readyState == RTCDataChannelState.open;
    public string PeerName => _peerName;

    public PeerLink WithRoom(string room) { lock (Rooms) Rooms.Add(room); return this; }

    public void Start()
    {
        if (_pc != null) return;
        _closed = false;
        Log.Info("peer", $"start peer={PeerId[..8]} initiator={_initiator}");
        var pc = new RTCPeerConnection(new RTCConfiguration { iceServers = _ice });
        _pc = pc;
        pc.onicecandidate += c =>
        {
            if (Serverless) return;
            var sdp = c?.candidate;
            if (string.IsNullOrWhiteSpace(sdp)) return;
            _ = _signal.SendSignalAsync(PeerId, FirstRoom(), new { kind = "candidate", candidate = new { candidate = sdp, sdpMid = c.sdpMid, sdpMLineIndex = c.sdpMLineIndex } });
        };
        pc.oniceconnectionstatechange += state =>
        {
            Log.Info("peer", $"ice {state} peer={PeerId[..8]}");
            switch (state)
            {
                case RTCIceConnectionState.connected:
                    _events.OnStatus?.Invoke("P2P 直连");
                    _reconnectAttempts = 0;
                    break;
                case RTCIceConnectionState.failed:
                    _events.OnStatus?.Invoke("P2P 连接中断");
                    ScheduleReconnect("ice-failed");
                    break;
                case RTCIceConnectionState.disconnected:
                    _events.OnStatus?.Invoke("P2P 连接中断");
                    break;
            }
        };
        pc.onicegatheringstatechange += state =>
        {
            if (Serverless && state == RTCIceGatheringState.complete)
                EmitServerlessCode(_initiator ? "offer" : "answer");
        };
        pc.ondatachannel += dc =>
        {
            Log.Info("peer", $"datachannel {dc.label} peer={PeerId[..8]}");
            if (dc.label == "monet-data") { _channel = dc; Hook(dc, isFile: false); }
            else if (dc.label == "monet-file") { _fileChannel = dc; Hook(dc, isFile: true); }
        };
        if (_initiator) _ = InitiateAsync(pc);
    }

    private async Task InitiateAsync(RTCPeerConnection pc)
    {
        try
        {
            var ch = await pc.createDataChannel("monet-data", new RTCDataChannelInit { ordered = true });
            var fc = await pc.createDataChannel("monet-file", new RTCDataChannelInit { ordered = true });
            _channel = ch; _fileChannel = fc;
            Hook(ch, false); Hook(fc, true);
            await CreateOfferAsync(pc);
        }
        catch (Exception ex) { Log.Warn("peer", $"initiate failed: {ex.Message}"); ScheduleReconnect("initiate-failed"); }
    }

    private void Hook(RTCDataChannel dc, bool isFile)
    {
        dc.onopen += () => { Log.Info("peer", $"channel open {dc.label} peer={PeerId[..8]}"); if (!isFile) OnOpen(); };
        dc.onclose += () =>
        {
            Log.Info("peer", $"channel closed {dc.label} peer={PeerId[..8]}");
            if (!isFile && !_closed) { _ready = false; ScheduleReconnect("closed"); }
        };
        dc.onerror += err => Log.Warn("peer", $"channel error {dc.label}: {err}");
        dc.onmessage += (channel, protocol, data) => { if (data != null && data.Length > 0) OnFrame(data); };
        // A channel handed to us by ondatachannel may already be open before the handlers are attached.
        if (dc.readyState == RTCDataChannelState.open) Task.Run(() =>
        {
            Log.Info("peer", $"channel already open {dc.label} peer={PeerId[..8]}");
            if (!isFile) OnOpen();
        });
    }

    private async Task CreateOfferAsync(RTCPeerConnection pc)
    {
        try
        {
            var offer = pc.createOffer(null);
            await pc.setLocalDescription(offer);
            if (Serverless) { ScheduleServerlessCode("offer"); return; }
            var sent = await _signal.SendSignalAsync(PeerId, FirstRoom(), new { kind = "description", description = new { type = "offer", sdp = offer.sdp } });
            Log.Info("peer", $"offer sent={sent} peer={PeerId[..8]}");
            if (!sent && !_ready) ScheduleReconnect("offer-not-delivered");
        }
        catch (Exception ex) { Log.Warn("peer", $"createOffer failed: {ex.Message}"); ScheduleReconnect("offer-failed"); }
    }

    public async Task SetRemoteAsync(string type, string sdp)
    {
        try
        {
            var pc = _pc;
            if (pc == null) { Start(); pc = _pc; }
            if (pc == null) return;
            if (type == "offer" && string.Equals(pc.signalingState.ToString(), "haveLocalOffer", StringComparison.OrdinalIgnoreCase) && !_remoteSet)
            {
                // glare: switch to passive role
                Log.Info("peer", $"glare with {PeerId[..8]} → passive");
                Close();
                _initiator = false; _remoteSet = false; _announced = false;
                Start();
                pc = _pc!;
            }
            var result = pc.setRemoteDescription(new RTCSessionDescriptionInit { type = (type == "offer" ? RTCSdpType.offer : RTCSdpType.answer), sdp = sdp });
            if (result != SetDescriptionResultEnum.OK) Log.Warn("peer", $"setRemote {type} → {result}");
            _remoteSet = true;
            if (type == "offer")
            {
                var answer = pc.createAnswer(null);
                await pc.setLocalDescription(answer);
                if (Serverless) { ScheduleServerlessCode("answer"); return; }
                var sent = await _signal.SendSignalAsync(PeerId, FirstRoom(), new { kind = "description", description = new { type = "answer", sdp = answer.sdp } });
                Log.Info("peer", $"answer sent={sent} peer={PeerId[..8]}");
            }
            else Log.Info("peer", $"remote answer set peer={PeerId[..8]}");
        }
        catch (Exception ex) { _events.OnStatus?.Invoke($"设置远端描述失败: {ex.Message}"); Log.Warn("peer", $"setRemote failed: {ex.Message}"); }
    }

    public async Task AddCandidateAsync(string candidate, string sdpMid, int sdpMLineIndex)
    {
        try
        {
            var pc = _pc;
            if (pc == null) { Start(); pc = _pc; }
            if (pc == null) return;
            pc.addIceCandidate(new RTCIceCandidateInit { candidate = candidate, sdpMid = sdpMid, sdpMLineIndex = (ushort)sdpMLineIndex });
            await Task.CompletedTask;
        }
        catch (Exception ex) { Log.Warn("peer", $"addCandidate failed: {ex.Message}"); }
    }

    private void OnOpen()
    {
        try
        {
            if (_staticKey == null)
            {
                try { _staticKey = MonetCrypto.DeriveSessionKey(_identity, PeerId, Profile.EcdhPub); }
                catch (Exception ex) { Log.Warn("peer", $"key derivation failed: {ex.Message}"); _events.OnStatus?.Invoke("密钥协商失败"); return; }
            }
            _key = _staticKey;
            // fs1: throwaway ECDH keypair; public half rides inside the
            // static-key-encrypted hello (forward secrecy, see Crypto.cs).
            try { _ephemeral?.Dispose(); _ephemeral = MonetCrypto.CreateEphemeral(); }
            catch { _ephemeral = null; }
            var hello = JsonSerializer.SerializeToElement(new
            {
                t = "hello",
                profile = JsonSerializer.Deserialize<JsonElement>(_identity.PublicJson()),
                rooms = Rooms.ToList(),
                caps = new[] { "text", "file", "voice", "call", "reaction", "edit", "receipt", "fs1" },
                eph = _ephemeral?.Pub,
                ts = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()
            });
            Log.Info("peer", $"sending hello rooms={Rooms.Count} peer={PeerId[..8]}");
            var ok = SendJson(hello, force: true);
            Log.Info("peer", $"hello result={ok} peer={PeerId[..8]}");
        }
        catch (Exception ex) { Log.Warn("peer", $"OnOpen failed: {ex}"); }
    }

    private void OnFrame(byte[] bytes)
    {
        if (bytes.Length == 0) return;
        if (_key == null)
        {
            // Passive side: the remote hello can arrive before our own channel's onopen fires.
            try { _staticKey = MonetCrypto.DeriveSessionKey(_identity, PeerId, Profile.EcdhPub); _key = _staticKey; }
            catch { Log.Warn("peer", "key derivation failed"); return; }
        }
        switch (bytes[0])
        {
            case 1:
                {
                    if (bytes.Length < 14) return;
                    byte[] plain;
                    try { plain = MonetCrypto.Decrypt(_key, bytes[1..13], bytes[13..]); }
                    catch
                    {
                        // Frames sent before the fs1 switch use the static key.
                        try { plain = MonetCrypto.Decrypt(_staticKey!, bytes[1..13], bytes[13..]); }
                        catch { Log.Warn("peer", "decrypt failed"); return; }
                    }
                    JsonElement obj;
                    try { obj = JsonDocument.Parse(plain).RootElement.Clone(); } catch { return; }
                    var t = obj.TryGetProperty("t", out var tt) ? tt.GetString() ?? "" : "";
                    switch (t)
                    {
                        case "file-start":
                            {
                                var tid = Str(obj, "transferId"); if (tid.Length == 0) return;
                                long size = obj.TryGetProperty("size", out var sz) ? sz.GetInt64() : 0;
                                int total = obj.TryGetProperty("total", out var tl) && tl.TryGetInt32(out var n) && n > 0 ? n : size > 0 ? (int)((size + PeerManager.FileChunk - 1) / PeerManager.FileChunk) : 1;
                                _incoming[tid] = new IncomingFile
                                {
                                    TransferId = tid, MsgId = Str(obj, "msgId"), Total = total, Size = size,
                                    Mime = Str(obj, "mime", "application/octet-stream"), Name = Str(obj, "name", "file"),
                                    Room = Str(obj, "room", FirstRoom()), Kind = Str(obj, "kind", "file"), Chunks = new byte[]?[total]
                                };
                                return;
                            }
                        case "file-end":
                            {
                                if (!_incoming.TryRemove(Str(obj, "transferId"), out var f) || f.Chunks.Any(c => c == null)) return;
                                var all = new byte[f.Chunks.Sum(c => c!.Length)];
                                var pos = 0; foreach (var c in f.Chunks) { Buffer.BlockCopy(c!, 0, all, pos, c!.Length); pos += c.Length; }
                                _events.OnFile?.Invoke(PeerId, _peerName, f, all);
                                return;
                            }
                        case "hello":
                            {
                                if (!obj.TryGetProperty("profile", out var prof)) return;
                                var verified = MonetCrypto.VerifyProfile(prof);
                                Log.Info("peer", $"verify profile={verified} peer={PeerId[..8]}");
                                if (!verified) { _events.OnStatus?.Invoke("对端身份签名校验失败"); return; }
                                if (Str(prof, "ecdhPub") != Profile.EcdhPub) { _events.OnStatus?.Invoke("对端密钥与信令不一致"); return; }
                                var peerEph = Str(obj, "eph");
                                if (peerEph.Length > 0 && _ephemeral != null)
                                {
                                    try { _key = MonetCrypto.DeriveEphemeralKey(_identity, PeerId, Profile.EcdhPub, _ephemeral, peerEph); }
                                    catch { _key = _staticKey; }
                                }
                                _peerName = Str(prof, "name", _peerName);
                                _ready = true;
                                if (!_announced) { _announced = true; _events.OnPeerReady?.Invoke(PeerId, _peerName); }
                                while (_queue.TryDequeue(out var q)) SendJson(q);
                                return;
                            }
                        case "file-cancel":
                            _incoming.TryRemove(Str(obj, "transferId"), out _);
                            if (_ready) _events.OnMessage?.Invoke(PeerId, _peerName, Str(obj, "room", FirstRoom()), obj);
                            return;
                        default:
                            if (_ready) _events.OnMessage?.Invoke(PeerId, _peerName, Str(obj, "room", FirstRoom()), obj);
                            return;
                    }
                }
            case 2:
                {
                    if (bytes.Length < 20) return;
                    int tidLen = (bytes[1] << 8) | bytes[2];
                    if (bytes.Length < 3 + tidLen + 16) return;
                    var id = Encoding.UTF8.GetString(bytes, 3, tidLen);
                    int o = 3 + tidLen;
                    int index = (bytes[o] << 24) | (bytes[o + 1] << 16) | (bytes[o + 2] << 8) | bytes[o + 3];
                    o += 4;
                    if (!_incoming.TryGetValue(id, out var tf) || index < 0 || index >= tf.Chunks.Length || tf.Chunks[index] != null) return;
                    try { tf.Chunks[index] = MonetCrypto.Decrypt(_key, bytes[o..(o + 12)], bytes[(o + 12)..]); }
                    catch { try { tf.Chunks[index] = MonetCrypto.Decrypt(_staticKey!, bytes[o..(o + 12)], bytes[(o + 12)..]); } catch { } }
                    return;
                }
        }
    }

    private static string Str(JsonElement e, string name, string fallback = "")
    {
        if (e.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.String) return v.GetString() ?? fallback;
        return fallback;
    }

    public bool SendJson(JsonElement obj, bool force = false)
    {
        Log.Info("peer", $"SendJson t={Str(obj, "t")} force={force} thread={Environment.CurrentManagedThreadId}");
        lock (_lock)
        {
            if (!force && (!_ready || _key == null || _channel == null || _channel.readyState != RTCDataChannelState.open))
            {
                if (_queue.Count < 200) _queue.Enqueue(obj);
                Log.Info("peer", $"queued t={Str(obj, "t")} (ready={_ready} state={_channel?.readyState})");
                return false;
            }
            if (_key == null || _channel == null) { Log.Warn("peer", $"send dropped t={Str(obj, "t")} key={_key != null} channel={_channel != null}"); return false; }
            var (iv, ct) = MonetCrypto.Encrypt(_key, JsonSerializer.SerializeToUtf8Bytes(obj));
            var frame = new byte[13 + ct.Length];
            frame[0] = 1; Buffer.BlockCopy(iv, 0, frame, 1, 12); Buffer.BlockCopy(ct, 0, frame, 13, ct.Length);
            try { _channel.send(frame, 0, frame.Length); Log.Info("peer", $"sent t={Str(obj, "t")} {frame.Length}B peer={PeerId[..8]}"); return true; }
            catch (Exception ex) { Log.Warn("peer", $"send failed: {ex.Message}"); return false; }
        }
    }

    public bool SendFile(JsonElement start, byte[] bytes)
    {
        var dc = _fileChannel; var k = _key;
        if (dc == null || k == null || dc.readyState != RTCDataChannelState.open) return false;
        var tid = Str(start, "transferId");
        Task.Run(() =>
        {
            try
            {
                SendJsonOn(dc, k, start);
                // Give the receiver time to register the transfer before chunks race ahead of it.
                Thread.Sleep(250);
                var tidBytes = Encoding.UTF8.GetBytes(tid);
                int total = (bytes.Length + PeerManager.FileChunk - 1) / PeerManager.FileChunk;
                for (int i = 0; i < total; i++)
                {
                    int from = i * PeerManager.FileChunk, to = Math.Min(bytes.Length, from + PeerManager.FileChunk);
                    var chunk = bytes[from..to];
                    var (iv, ct) = MonetCrypto.Encrypt(k, chunk);
                    var frame = new byte[3 + tidBytes.Length + 4 + 12 + ct.Length];
                    frame[0] = 2; frame[1] = (byte)(tidBytes.Length >> 8); frame[2] = (byte)tidBytes.Length;
                    Buffer.BlockCopy(tidBytes, 0, frame, 3, tidBytes.Length);
                    int o = 3 + tidBytes.Length;
                    frame[o] = (byte)(i >> 24); frame[o + 1] = (byte)(i >> 16); frame[o + 2] = (byte)(i >> 8); frame[o + 3] = (byte)i;
                    o += 4;
                    Buffer.BlockCopy(iv, 0, frame, o, 12); Buffer.BlockCopy(ct, 0, frame, o + 12, ct.Length);
                    dc.send(frame, 0, frame.Length);
                    while (dc.bufferedAmount > 2UL * 1024 * 1024) Thread.Sleep(40);
                }
                var end = JsonSerializer.SerializeToElement(new { t = "file-end", transferId = tid, msgId = Str(start, "msgId"), chatId = Str(start, "chatId"), total });
                SendJsonOn(dc, k, end);
                Log.Info("peer", $"file sent {Str(start, "name")} {bytes.Length}B chunks={total} peer={PeerId[..8]}");
            }
            catch (Exception ex) { Log.Warn("peer", $"sendFile failed: {ex.Message}"); }
        });
        return true;
    }

    private static void SendJsonOn(RTCDataChannel dc, byte[] k, JsonElement obj)
    {
        var (iv, ct) = MonetCrypto.Encrypt(k, JsonSerializer.SerializeToUtf8Bytes(obj));
        var frame = new byte[13 + ct.Length];
        frame[0] = 1; Buffer.BlockCopy(iv, 0, frame, 1, 12); Buffer.BlockCopy(ct, 0, frame, 13, ct.Length);
        dc.send(frame, 0, frame.Length);
    }

    private string FirstRoom() { lock (Rooms) return Rooms.FirstOrDefault() ?? ""; }

    private void ScheduleReconnect(string reason)
    {
        if (Serverless) return;
        if (_closed) return;
        var delay = Math.Min(3000L << Math.Min(_reconnectAttempts, 4), 60000L);
        _reconnectAttempts++;
        Log.Info("peer", $"reconnect in {delay}ms ({reason}) attempts={_reconnectAttempts} peer={PeerId[..8]}");
        _events.OnStatus?.Invoke($"P2P 连接中断，{delay / 1000} 秒后重连");
        _reconnectCts?.Cancel();
        var cts = new CancellationTokenSource();
        _reconnectCts = cts;
        _ = Task.Run(async () =>
        {
            try
            {
                await Task.Delay((int)delay, cts.Token);
                if (_closed || _ready || cts.IsCancellationRequested) return;
                Close();
                _initiator = true; _remoteSet = false; _announced = false;
                _incoming.Clear();
                Start();
            }
            catch (TaskCanceledException) { }
        });
    }

    public void Close()
    {
        _closed = true;
        _ready = false;
        _key = null;
        _staticKey = null;
        _ephemeral?.Dispose();
        _ephemeral = null;
        _reconnectCts?.Cancel();
        try { _channel?.close(); } catch { }
        try { _fileChannel?.close(); } catch { }
        try { _pc?.close(); } catch { }
        _channel = null; _fileChannel = null; _pc = null;
    }
}
