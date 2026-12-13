using System.Collections.ObjectModel;
using System.IO;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace MonetChat.Core;

/// <summary>Application state + business logic (ViewModel-lite).</summary>
public sealed class AppModel
{
    public static AppModel Current { get; } = new();

    public Identity Identity { get; private set; } = null!;
    public Settings Settings { get; private set; } = new();
    public Store Store { get; private set; } = new();
    public SignalingClient? Signal { get; private set; }
    public PeerManager? Peers { get; private set; }

    public ObservableCollection<Chat> Chats { get; } = new();
    public ObservableCollection<Message> Messages { get; } = new();
    public Chat? ActiveChat { get; private set; }

    public event Action? StateChanged;
    public string Status { get => _status; set { _status = value; StateChanged?.Invoke(); } }
    private string _status = "未连接";
    public bool Connected { get => _connected; set { _connected = value; StateChanged?.Invoke(); } }
    private bool _connected;
    public bool HasIdentity { get; set; }
    public string Toast { get => _toast; set { _toast = value; StateChanged?.Invoke(); } }
    private string _toast = "";

    private string FilesDir => Path.Combine(IdentityStore.Dir, "files");

    public void Init()
    {
        Identity = IdentityStore.Load() ?? IdentityStore.Create("Windows 用户", "");
        HasIdentity = true;
        Settings = Settings.Load();
        Store = Store.Load();
        foreach (var c in Store.Data.Chats.OrderBy(c => c.LastTs)) Chats.Add(c);
        // Queued outgoing files from an earlier session without a local source can never be sent.
        foreach (var m in Store.Data.Messages.Values.SelectMany(v => v))
            if (m.FromMe && m.Status == "queued" && m.Type is "file" or "voice" or "image" && string.IsNullOrEmpty(m.File?.Path))
            { m.Status = "failed"; m.FileChanged(); }
    }

    public void UpdateProfile(string name, string bio)
    {
        // Profile signature covers name/bio, so changing them requires re-signing with the same keys.
        try
        {
            var updated = IdentityStore.Resign(Identity, name, bio);
            Identity = updated; IdentityStore.Save(updated);
            Toast = "资料已更新";
        }
        catch (Exception ex) { Toast = $"更新失败：{ex.Message}"; }
    }

    public async Task ConnectAsync()
    {
        if (Signal != null) return;
        Status = "连接中…";
        var signal = new SignalingClient(Settings.Server, Identity);
        Signal = signal;
        var peers = new PeerManager(Identity, signal, Settings.TurnUrl, Settings.TurnUser, Settings.TurnPass, new PeerEvents
        {
            OnStatus = s => Post(() => Status = s),
            OnPeerReady = (id, name) => Post(() => OnPeerReady(id, name)),
            OnMessage = (id, name, room, payload) => Post(() => ReceiveMessage(id, name, room, payload)),
            OnFile = (id, name, file, bytes) => Post(() => ReceiveFile(id, name, file, bytes))
        });
        Peers = peers;
        signal.OnEvent += (ev, data) => Post(() =>
        {
            try
            {
                switch (ev)
                {
                    case "peer-joined" when data.ValueKind == JsonValueKind.Object:
                        {
                            var room = S(data, "room");
                            if (data.TryGetProperty("peer", out var p) && p.ValueKind == JsonValueKind.Object) peers.OnPeerJoined(room, p);
                            break;
                        }
                    case "peer-left":
                        {
                            var room = S(data, "room");
                            var id = data.TryGetProperty("peer", out var pl) && pl.ValueKind == JsonValueKind.Object ? S(pl, "id") : S(data, "id");
                            if (id.Length > 0) { peers.OnPeerLeft(room, id); MarkOffline(id); }
                            break;
                        }
                    case "signal" when data.ValueKind == JsonValueKind.Object:
                        {
                            JsonElement? prof = data.TryGetProperty("profile", out var pr) && pr.ValueKind == JsonValueKind.Object ? pr.Clone() : null;
                            peers.OnSignal(S(data, "room"), S(data, "from"), data.TryGetProperty("data", out var d) ? d.Clone() : default, prof);
                            break;
                        }
                    case "room-updated" or "room-created" or "welcome":
                        break;
                    default:
                        Log.Info("signal", $"event {ev}: {data.ToString()[..Math.Min(120, data.ToString().Length)]}");
                        break;
                }
            }
            catch (Exception ex) { Log.Warn("signal", $"event {ev} failed: {ex}"); }
        });
        signal.OnConnection += ok => Post(() =>
        {
            Connected = ok;
            Status = ok ? "已连接信令" : "信令断开，重连中…";
            if (!ok) _ = ReconnectLoopAsync();
        });
        try
        {
            await signal.ConnectAsync();
            Connected = true;
            Status = "已连接信令";
            foreach (var room in Settings.Rooms.ToList()) await JoinRoomAsync(room, persist: false);
        }
        catch (Exception ex)
        {
            Status = $"连接失败：{ex.Message}";
            _ = ReconnectLoopAsync();
        }
    }

    private async Task ReconnectLoopAsync()
    {
        await Task.Delay(2500);
        var signal = Signal;
        if (signal == null || signal.Connected) return;
        try { await signal.ConnectAsync(); Connected = true; Status = "已连接信令"; }
        catch { Status = "信令断开，重连中…"; _ = ReconnectLoopAsync(); }
    }

    public void ApplyNetworkSettings()
    {
        Signal?.Dispose(); Signal = null;
        Peers?.Shutdown(); Peers = null;
        Connected = false;
        foreach (var c in Chats) c.Online = false;
        Settings.Save();
        _ = ConnectAsync();
    }

    public async Task JoinRoomAsync(string code, bool persist = true)
    {
        code = code.Trim().ToUpperInvariant();
        if (Peers == null || Signal == null) { Toast = "尚未连接服务器"; return; }
        try
        {
            await Peers.JoinRoomAsync(code);
            var chat = EnsureChat("room:" + code, $"对话 {code}", "", code, "room");
            if (persist && !Settings.Rooms.Contains(code)) { Settings.Rooms.Add(code); Settings.Save(); }
            Status = $"已加入 {code}";
            SelectChat(chat);
        }
        catch (Exception ex) { Toast = $"加入失败：{ex.Message}"; }
    }

    public async Task CreateRoomAsync(string name)
    {
        if (Signal == null) { Toast = "尚未连接服务器"; return; }
        try
        {
            var r = await Signal.CreateRoomAsync("dm", name);
            var code = r.TryGetProperty("room", out var rm) ? S(rm, "code") : S(r, "code");
            if (code.Length > 0) await JoinRoomAsync(code);
        }
        catch (Exception ex) { Toast = $"创建失败：{ex.Message}"; }
    }

    /* ------------------------- serverless mode ------------------------- */

    public void ServerlessOffer(Action<string> onCode)
    {
        _ = ConnectAsync();
        if (Peers == null) { Toast = "网络尚未就绪"; return; }
        Peers.CreateServerlessOffer(onCode, err => Post(() => Toast = err));
    }

    public void ServerlessAcceptAnswer(string code)
    {
        if (Peers == null) { Toast = "请先生成邀请码"; return; }
        Peers.AcceptServerlessAnswer(code.Trim(), err => Post(() => Toast = err));
        Toast = "无服务器直连建立中";
    }

    public void ServerlessJoin(string code, Action<string> onCode)
    {
        _ = ConnectAsync();
        if (Peers == null) { Toast = "网络尚未就绪"; return; }
        Peers.CreateServerlessAnswer(code.Trim(), onCode, err => Post(() => Toast = err));
    }

    public string InviteCodeFrom(string text)
    {
        var m = Regex.Match(text ?? "", @"[DG]-[A-Z0-9]{4,6}-[A-Z0-9]{4,6}", RegexOptions.IgnoreCase);
        return m.Success ? m.Value.ToUpperInvariant() : "";
    }

    private Chat EnsureChat(string id, string name, string peerId, string room, string kind)
    {
        var chat = Chats.FirstOrDefault(c => c.Id == id);
        if (chat == null)
        {
            chat = new Chat { Id = id, Name = name, PeerId = peerId, Room = room, Kind = kind };
            Chats.Insert(0, chat);
            Store.Data.Chats.Add(chat);
            Store.Save();
        }
        return chat;
    }

    private void OnPeerReady(string peerId, string name)
    {
        var chat = Chats.FirstOrDefault(c => c.Id == "dm:" + peerId);
        if (chat != null) { chat.Name = name; chat.Online = true; }
        foreach (var c in Chats.Where(c => c.PeerId == peerId)) c.Online = true;
        foreach (var c in Chats.ToList()) ResendQueued(c);
        Store.Save();
    }

    private void MarkOffline(string peerId)
    {
        foreach (var c in Chats.Where(c => c.PeerId == peerId)) c.Online = false;
    }

    public void SelectChat(Chat? chat)
    {
        ActiveChat = chat;
        Messages.Clear();
        if (chat != null)
        {
            chat.Unread = 0;
            if (Store.Data.Messages.TryGetValue(chat.Id, out var list))
                foreach (var m in list.OrderBy(m => m.Ts)) Messages.Add(m);
            else Store.Data.Messages[chat.Id] = new List<Message>();
            if (chat.Kind == "dm" && chat.PeerId.Length > 0 && Peers != null && !Peers.IsReady(chat.PeerId))
            {
                // Make sure the peer's room is joined so a link can be established.
                var room = chat.Room;
                if (room.Length > 0 && !Settings.Rooms.Contains(room[5..])) { Settings.Rooms.Add(room[5..]); Settings.Save(); _ = JoinRoomAsync(room[5..], persist: false); }
            }
        }
        StateChanged?.Invoke();
    }

    public string TargetPeer(Chat chat) => Peers?.TargetPeer(chat.PeerId.Length > 0 ? chat.PeerId : null, RoomCode(chat)) ?? "";

    public void Send(string text)
    {
        var chat = ActiveChat; text = text?.Trim() ?? "";
        if (chat == null || text.Length == 0) return;
        var msg = new Message { Id = NewId(), ChatId = chat.Id, Ts = Now(), FromMe = true, Type = "text", Text = text, Sender = Identity.Name, Status = "queued" };
        Append(chat, msg);
        var target = TargetPeer(chat);
        var delivered = target.Length > 0 && Peers!.SendText(target, RoomCode(chat), msg.Id, text);
        msg.Status = delivered ? "sent" : "queued";
        chat.LastPreview = text; chat.LastTs = msg.Ts;
        SortChats(chat);
        Store.Save();
    }

    public async Task SendFileAsync(string path, string? kindOverride = null)
    {
        var chat = ActiveChat;
        if (chat == null || !File.Exists(path)) return;
        var bytes = await File.ReadAllBytesAsync(path);
        var name = Path.GetFileName(path);
        var mime = GuessMime(name);
        var isImage = mime.StartsWith("image/");
        var kind = kindOverride ?? (isImage ? "image" : "file");
        var meta = new FileMeta { Name = name, Size = bytes.Length, Mime = mime, Kind = kind, Path = path };
        var msg = new Message { Id = NewId(), ChatId = chat.Id, Ts = Now(), FromMe = true, Type = kind, Text = "", Sender = Identity.Name, File = meta };
        Append(chat, msg);
        var target = TargetPeer(chat);
        var sent = target.Length > 0 && Peers!.SendFile(target, RoomCode(chat), msg.Id, name, mime, kind, bytes);
        meta.Status = sent ? "sent" : "queued";
        msg.Status = sent ? "sent" : "queued";
        chat.LastPreview = msg.Preview; chat.LastTs = msg.Ts;
        SortChats(chat);
        Store.Save();
    }

    public void Resend(Message msg)
    {
        var chat = Chats.FirstOrDefault(c => c.Id == msg.ChatId);
        if (chat == null) return;
        var target = TargetPeer(chat);
        if (target.Length == 0) { Toast = "对方不在线"; return; }
        if (msg.Type == "text") { if (Peers!.SendText(target, RoomCode(chat), msg.Id, msg.Text)) msg.Status = "sent"; }
        else if (msg.File?.Path is string p && File.Exists(p))
        {
            var bytes = File.ReadAllBytes(p);
            if (Peers!.SendFile(target, RoomCode(chat), msg.Id, msg.File.Name, msg.File.Mime, msg.Type, bytes)) { msg.Status = "sent"; msg.File.Status = "sent"; }
        }
        Store.Save();
    }

    private void ResendQueued(Chat chat)
    {
        if (!Store.Data.Messages.TryGetValue(chat.Id, out var list)) return;
        var target = TargetPeer(chat);
        if (target.Length == 0) return;
        foreach (var m in list.Where(m => m.FromMe && m.Status == "queued").ToList())
        {
            if (m.Type == "text") { if (Peers!.SendText(target, RoomCode(chat), m.Id, m.Text)) m.Status = "sent"; }
            else if (m.File?.Path is string p && File.Exists(p))
            {
                var bytes = File.ReadAllBytes(p);
                if (Peers!.SendFile(target, RoomCode(chat), m.Id, m.File.Name, m.File.Mime, m.Type, bytes)) { m.Status = "sent"; m.File.Status = "sent"; }
            }
        }
        Store.Save();
    }

    public void AcceptFile(Message msg)
    {
        var chat = Chats.FirstOrDefault(c => c.Id == msg.ChatId);
        if (chat == null || msg.File == null || msg.File.Status == "downloading" || msg.File.Status == "received") return;
        var target = TargetPeer(chat);
        if (target.Length == 0) { Toast = "对方不在线，稍后再试"; return; }
        Peers!.SendControl(target, JsonSerializer.SerializeToElement(new { t = "file-request", msgId = msg.Id }));
        msg.File.Status = "downloading";
        msg.FileChanged();
        StateChanged?.Invoke();
    }

    public void OpenFile(Message msg)
    {
        var p = msg.File?.Path;
        if (string.IsNullOrEmpty(p) || !File.Exists(p)) { Toast = "文件不存在"; return; }
        try { System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo(p) { UseShellExecute = true }); }
        catch (Exception ex) { Toast = $"无法打开：{ex.Message}"; }
    }

    private void ReceiveMessage(string peerId, string name, string room, JsonElement payload)
    {
        var t = S(payload, "t");
        if (t == "call") { RejectCall(peerId, room, payload); return; }
        if (t != "msg") return;
        if (!payload.TryGetProperty("msg", out var m) || m.ValueKind != JsonValueKind.Object) return;
        var chat = ChatForIncoming(peerId, name, room, m);
        var id = S(m, "id"); if (id.Length == 0) return;
        var type = S(m, "type", "text");
        var existing = Store.Data.Messages.TryGetValue(chat.Id, out var list) ? list.FirstOrDefault(x => x.Id == id) : null;
        if (existing != null) return;
        var metaEl = m.TryGetProperty("meta", out var me) ? me : default;
        var msg = new Message
        {
            Id = id, ChatId = chat.Id, Ts = m.TryGetProperty("ts", out var ts) && ts.TryGetInt64(out var l) ? l : Now(),
            FromMe = false, Type = type, Text = S(m, "text"), Sender = name
        };
        if (type is "image" or "file" or "voice")
        {
            msg.File = FileMeta.FromJson(metaEl) ?? new FileMeta { Name = type };
            msg.File.Status = msg.File.RequiresAccept && type == "file" ? "waiting" : "downloading";
        }
        Append(chat, msg);
        chat.LastPreview = (type == "text" ? "" : $"{name}: ") + msg.Preview; chat.LastTs = msg.Ts;
        if (chat != ActiveChat) chat.Unread++;
        SortChats(chat);
        Store.Save();
        try { Peers?.SendControl(peerId, JsonSerializer.SerializeToElement(new { t = "receipt", msgId = id, status = "delivered" })); } catch { }
    }

    private Chat ChatForIncoming(string peerId, string name, string room, JsonElement msg)
    {
        var msgRoom = S(msg, "room", room);
        var code = msgRoom.StartsWith("room:") ? msgRoom[5..] : msgRoom;
        if (code.Length > 0 && Settings.Rooms.Contains(code))
            return EnsureChat("room:" + code, $"对话 {code}", peerId, code, "room");
        return EnsureChat("dm:" + peerId, name, peerId, msgRoom, "dm");
    }

    private void RejectCall(string peerId, string room, JsonElement payload)
    {
        try
        {
            var callId = S(payload, "callId"); var kind = S(payload, "kind", "audio");
            if (S(payload, "action") != "offer") return;
            Peers?.SendControl(peerId, JsonSerializer.SerializeToElement(new { t = "call", callId, kind, action = "reject", reason = "declined" }));
            Toast = "对方发起通话，Windows 版暂不支持通话";
        }
        catch { }
    }

    private void ReceiveFile(string peerId, string name, IncomingFile file, byte[] bytes)
    {
        Message? msg = null; Chat? chat = null;
        foreach (var kv in Store.Data.Messages)
            if (kv.Value.FirstOrDefault(x => x.Id == file.MsgId) is { } found) { msg = found; chat = Chats.FirstOrDefault(c => c.Id == kv.Key); break; }
        if (chat == null) chat = EnsureChat("dm:" + peerId, name, peerId, file.Room, "dm");
        var kind = file.Kind is "image" or "file" or "voice" ? file.Kind : "file";
        var dir = Path.Combine(FilesDir, kind == "file" ? "files" : kind + "s");
        Directory.CreateDirectory(dir);
        var safe = Regex.Replace(file.Name, @"[\\/:*?""<>|]", "_");
        var name2 = Path.Combine(dir, $"{Guid.NewGuid():N}-{safe}");
        try { File.WriteAllBytes(name2, bytes); }
        catch (Exception ex) { Log.Warn("file", $"write failed: {ex.Message}"); return; }
        var list = Store.Data.Messages.TryGetValue(chat.Id, out var l) ? l : Store.Data.Messages[chat.Id] = new List<Message>();
        if (msg == null)
        {
            msg = new Message { Id = file.MsgId, ChatId = chat.Id, Ts = Now(), FromMe = false, Type = kind, Sender = name };
            msg.File = new FileMeta { Name = file.Name, Size = bytes.Length, Mime = file.Mime, Kind = kind };
            Append(chat, msg);
        }
        else
        {
            var live = Messages.FirstOrDefault(x => x.Id == msg.Id);
            if (live != null && !ReferenceEquals(live, msg)) msg = live;
        }
        msg.File!.Path = name2; msg.File.Size = bytes.Length; msg.File.Status = "received";
        msg.FileChanged();
        chat.LastTs = Math.Max(chat.LastTs, msg.Ts);
        StateChanged?.Invoke();
        Store.Save();
    }

    private void Append(Chat chat, Message msg)
    {
        var list = Store.Data.Messages.TryGetValue(chat.Id, out var l) ? l : Store.Data.Messages[chat.Id] = new List<Message>();
        list.Add(msg);
        if (chat == ActiveChat) Messages.Add(msg);
    }

    private void SortChats(Chat chat)
    {
        var i = Chats.IndexOf(chat);
        if (i > 0) { Chats.Move(i, 0); }
    }

    public static string RoomCode(Chat chat) => chat.Room.StartsWith("room:") ? chat.Room[5..] : chat.Room;
    private static long Now() => DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
    private static string NewId() => Guid.NewGuid().ToString("N")[..20];
    private static string S(JsonElement e, string n, string d = "")
    {
        if (e.ValueKind == JsonValueKind.Undefined) return d;
        return e.TryGetProperty(n, out var v) && v.ValueKind == JsonValueKind.String ? v.GetString() ?? d : d;
    }

    public static string GuessMime(string name)
    {
        var ext = Path.GetExtension(name).ToLowerInvariant();
        return ext switch
        {
            ".png" => "image/png", ".jpg" or ".jpeg" => "image/jpeg", ".gif" => "image/gif", ".webp" => "image/webp",
            ".txt" => "text/plain", ".pdf" => "application/pdf", ".zip" => "application/zip", ".mp3" => "audio/mpeg",
            ".mp4" => "video/mp4", ".webm" => "audio/webm", ".json" => "application/json", _ => "application/octet-stream"
        };
    }

    /// <summary>Platform UI hook: runs an action on the UI thread. Null = run inline (caller's thread).</summary>
    public static Action<Action>? UiPost;

    private void Post(Action a)
    {
        void Run() { try { a(); } catch (Exception ex) { Log.Warn("ui", ex.Message); } }
        var post = UiPost;
        if (post == null) Run(); else post(Run);
    }

    public void Shutdown()
    {
        try { Peers?.Shutdown(); Signal?.Dispose(); Store.FlushNow(); } catch { }
    }
}
