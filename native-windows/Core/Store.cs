using System.ComponentModel;
using System.Runtime.CompilerServices;
using System.Text.Json;

namespace MonetChat.Core;

public sealed class Settings
{
    public string Server { get; set; } = "http://127.0.0.1:4177";
    public string TurnUrl { get; set; } = "";
    public string TurnUser { get; set; } = "";
    public string TurnPass { get; set; } = "";
    public List<string> Rooms { get; set; } = new();
    public bool NotifyOnline { get; set; } = true;

    public static string Dir => IdentityStore.Dir;
    private static string Path_ => Path.Combine(Dir, "settings.json");

    public static Settings Load()
    {
        try { return File.Exists(Path_) ? JsonSerializer.Deserialize<Settings>(File.ReadAllText(Path_)) ?? new() : new(); }
        catch { return new(); }
    }

    public void Save()
    {
        Directory.CreateDirectory(Dir);
        File.WriteAllText(Path_, JsonSerializer.Serialize(this, new JsonSerializerOptions { WriteIndented = true }));
    }
}

public sealed class FileMeta
{
    public string Name { get; set; } = "file";
    public long Size { get; set; }
    public string Mime { get; set; } = "application/octet-stream";
    public string Kind { get; set; } = "file";
    public int Duration { get; set; }
    public bool RequiresAccept { get; set; }
    public string? Path { get; set; }
    public string Status { get; set; } = ""; // waiting|downloading|received|failed|queued|sent
    public string Error { get; set; } = "";

    public static FileMeta? FromJson(JsonElement meta)
    {
        if (meta.ValueKind != JsonValueKind.Object) return null;
        var f = new FileMeta
        {
            Name = S(meta, "name", "file"),
            Size = meta.TryGetProperty("size", out var s) && s.TryGetInt64(out var l) ? l : 0,
            Mime = S(meta, "mime", "application/octet-stream"),
            Kind = S(meta, "kind", "file"),
            Duration = meta.TryGetProperty("duration", out var d) && d.TryGetInt32(out var di) ? di : 0,
            RequiresAccept = meta.TryGetProperty("requiresAccept", out var r) && r.ValueKind == JsonValueKind.True
        };
        return f;
    }

    public JsonElement ToJson() => JsonSerializer.SerializeToElement(new { name = Name, size = Size, mime = Mime, kind = Kind, duration = Duration, requiresAccept = RequiresAccept });

    private static string S(JsonElement e, string n, string d) => e.TryGetProperty(n, out var v) && v.ValueKind == JsonValueKind.String ? v.GetString() ?? d : d;

    public static string FormatBytes(long b) => b >= 1048576 ? $"{b / 1048576.0:0.0} MB" : b >= 1024 ? $"{b / 1024.0:0.0} KB" : $"{b} B";
    public static string FormatDuration(int s) => $"{s / 60}:{s % 60:00}";
}

public sealed class Chat : INotifyPropertyChanged
{
    public string Id { get; set; } = "";        // dm:<peerId> or room:<code>
    public string Name { get; set; } = "";
    public string PeerId { get; set; } = "";
    public string Room { get; set; } = "";
    public string Kind { get; set; } = "dm";    // dm | room
    public long LastTs { get; set; }
    public int Unread { get; set; }
    public string LastPreview { get => _preview; set { _preview = value; Raise(); } }
    private string _preview = "";
    public string Initial => string.IsNullOrEmpty(Name) ? "?" : Name[..1].ToUpperInvariant();
    public string LastTime => LastTs == 0 ? "" : DateTimeOffset.FromUnixTimeMilliseconds(LastTs).ToLocalTime().ToString("MM/dd HH:mm");
    public bool Online { get => _online; set { _online = value; Raise(); } }
    private bool _online;

    public event PropertyChangedEventHandler? PropertyChanged;
    private void Raise([CallerMemberName] string? n = null) => PropertyChanged?.Invoke(this, new(n));
}

public sealed class Message : INotifyPropertyChanged
{
    public string Id { get; set; } = "";
    public string ChatId { get; set; } = "";
    public long Ts { get; set; }
    public bool FromMe { get; set; }
    public string Type { get; set; } = "text";  // text|image|file|voice|call
    public string Text { get; set; } = "";
    public string Sender { get; set; } = "";
    public string Status { get => _status; set { _status = value; Raise(); Raise(nameof(StatusText)); } }
    private string _status = "sent";
    public FileMeta? File { get => _file; set { _file = value; Raise(); } }
    private FileMeta? _file;

    public string Time => DateTimeOffset.FromUnixTimeMilliseconds(Ts).ToLocalTime().ToString("HH:mm");
    public string StatusText => Status switch { "queued" => "待发送", "sending" => "发送中…", "waiting" => "等待接收", "downloading" => "正在接收…", "failed" => "发送失败", _ => "" };
    public string Preview => Type switch { "image" => "[图片]", "file" => $"[文件] {File?.Name}", "voice" => "[语音]", "call" => Text, _ => Text };
    public string BubbleText => Type == "text" || Type == "call" ? Text : "";
    /// <summary>Call after mutating File.Status/Path/Error so bound bubbles rebuild.</summary>
    public void FileChanged() => Raise(nameof(File));

    public event PropertyChangedEventHandler? PropertyChanged;
    private void Raise([CallerMemberName] string? n = null) => PropertyChanged?.Invoke(this, new(n));
}

public sealed class StoreData
{
    public List<Chat> Chats { get; set; } = new();
    public Dictionary<string, List<Message>> Messages { get; set; } = new();
}

/// <summary>JSON-file persistence (simple, no native deps). Debounced writes.</summary>
public sealed class Store
{
    private static string Path_ => Path.Combine(IdentityStore.Dir, "store.json");
    private readonly object _gate = new();
    private Timer? _timer;
    public StoreData Data { get; private set; } = new();

    public static Store Load()
    {
        try
        {
            if (!File.Exists(Path_)) return new Store();
            var d = JsonSerializer.Deserialize<StoreData>(File.ReadAllText(Path_));
            return new Store { Data = d ?? new() };
        }
        catch { return new Store(); }
    }

    public void Save() => Save(Data);
    public void Save(StoreData data)
    {
        Data = data;
        lock (_gate)
        {
            _timer?.Dispose();
            _timer = new Timer(_ =>
            {
                try
                {
                    Directory.CreateDirectory(IdentityStore.Dir);
                    File.WriteAllText(Path_, JsonSerializer.Serialize(data));
                }
                catch (Exception ex) { Log.Warn("store", $"save failed: {ex.Message}"); }
            }, null, 600, Timeout.Infinite);
        }
    }

    public void FlushNow()
    {
        lock (_gate)
        {
            _timer?.Dispose(); _timer = null;
            try { Directory.CreateDirectory(IdentityStore.Dir); File.WriteAllText(Path_, JsonSerializer.Serialize(Data)); } catch { }
        }
    }
}
