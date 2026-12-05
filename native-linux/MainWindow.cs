using System.Collections.ObjectModel;
using System.ComponentModel;
using System.IO;
using MonetChat.Core;

namespace MonetChat.Linux;

/// <summary>Main window: left chat list (libadwaita) + right conversation pane.</summary>
public sealed class MainWindow
{
    public static Adw.ApplicationWindow Create(Adw.Application app, AppModel model, string[] args)
    {
        var w = new MainWindow(app, model, args);
        return w.Window;
    }

    private readonly AppModel _m;
    private readonly Adw.ApplicationWindow _win;
    private readonly string[] _args;
    private bool _suppressSelect;

    private readonly Gtk.ListBox _chatList = Gtk.ListBox.New();
    private readonly Dictionary<string, Gtk.ListBoxRow> _chatRows = new();
    private readonly Gtk.ListBox _msgList = Gtk.ListBox.New();
    private readonly Gtk.ScrolledWindow _msgScroll = Gtk.ScrolledWindow.New();
    private readonly Gtk.Entry _input = Gtk.Entry.New();
    private readonly Gtk.Label _headerName = Gtk.Label.New("");
    private readonly Gtk.Label _headerSub = Gtk.Label.New("");
    private readonly Gtk.Label _status = Gtk.Label.New("");
    private readonly Gtk.Label _meName = Gtk.Label.New("");
    private readonly Gtk.Label _toast = Gtk.Label.New("");
    private readonly Gtk.Button _attach = Gtk.Button.NewFromIconName("mail-attachment-symbolic");
    private Gtk.ListBoxRow? _selectedRow;
    private bool _scrollPending;
    private readonly List<IDisposable> _msgSubs = new();

    public Adw.ApplicationWindow Window => _win;

    private MainWindow(Adw.Application app, AppModel model, string[] args)
    {
        _m = model; _args = args;
        _win = Adw.ApplicationWindow.New(app);
        _win.Title = "Monet Chat";
        _win.SetDefaultSize(1120, 740);
        _win.SetIconName("org.gnome.Chat");

        var toolbar = Adw.ToolbarView.New();
        toolbar.AddTopBar(BuildHeader());
        toolbar.SetContent(BuildBody());
        _win.Content = toolbar;
        Style.Load();

        _win.OnCloseRequest += (_, _) => { _m.Shutdown(); return false; };

        _m.Chats.CollectionChanged += (_, _) => GLib.Functions.IdleAdd(200, () => { RebuildChats(); return false; });
        _m.Messages.CollectionChanged += (_, _) => GLib.Functions.IdleAdd(200, () => { RebuildMessages(); return false; });
        _m.StateChanged += () => GLib.Functions.IdleAdd(200, () => { RefreshState(); return false; });
        foreach (var c in _m.Chats) c.PropertyChanged += OnChatChanged;
        _m.Chats.CollectionChanged += (_, e) =>
        {
            if (e.NewItems != null) foreach (Chat c in e.NewItems) c.PropertyChanged += OnChatChanged;
        };

        RebuildChats(); RebuildMessages(); RefreshState();

        _ = StartupAsync(args);
    }

    private void OnChatChanged(object? s, PropertyChangedEventArgs e) => GLib.Functions.IdleAdd(200, () => { RebuildChats(); return false; });

    private async Task StartupAsync(string[] args)
    {
        try { _m.Init(); } catch (Exception ex) { Log.Warn("init", ex.ToString()); }
        RefreshState();
        _ = _m.ConnectAsync();
        var join = Dialogs.JoinCodeFromArgs(args);
        if (join.Length > 0) await _m.JoinRoomAsync(join);
        else if (_m.Chats.Count == 0) GLib.Functions.IdleAdd(200, () => { ShowJoinDialog(); return false; });
    }

    // ---------- layout ----------

    private Gtk.Widget BuildHeader()
    {
        var bar = Adw.HeaderBar.New();
        var titleBox = Gtk.Box.New(Gtk.Orientation.Horizontal, 8);
        var badge = Gtk.Label.New("M"); badge.AddCssClass("badge");
        titleBox.Append(badge);
        var col = Gtk.Box.New(Gtk.Orientation.Vertical, 0);
        var t = Gtk.Label.New("Monet Chat"); t.AddCssClass("heading"); t.SetXalign(0f);
        _status.AddCssClass("dim"); _status.SetXalign(0f);
        col.Append(t); col.Append(_status);
        titleBox.Append(col);
        bar.TitleWidget = titleBox;
        return bar;
    }

    private Gtk.Widget BuildBody()
    {
        var overlay = Gtk.Overlay.New();
        var paned = Gtk.Paned.New(Gtk.Orientation.Horizontal);
        paned.SetPosition(300);
        paned.StartChild = BuildSidebar();
        paned.EndChild = BuildConversation();
        overlay.Child = paned;

        _toast.AddCssClass("toast"); _toast.Halign = Gtk.Align.Center; _toast.Valign = Gtk.Align.End;
        _toast.SetMarginBottom(24); _toast.SetVisible(false);
        overlay.AddOverlay(_toast);
        return overlay;
    }

    private Gtk.Widget BuildSidebar()
    {
        var box = Gtk.Box.New(Gtk.Orientation.Vertical, 0); box.AddCssClass("sidebar");
        var actions = Gtk.Box.New(Gtk.Orientation.Horizontal, 6); actions.SetMarginTop(8); actions.SetMarginBottom(8);
        actions.SetMarginStart(10); actions.SetMarginEnd(10);
        var bNew = Gtk.Button.NewWithLabel("新建"); bNew.AddCssClass("flat"); bNew.SetHexpand(true);
        var bJoin = Gtk.Button.NewWithLabel("加入"); bJoin.AddCssClass("flat"); bJoin.SetHexpand(true);
        var bSet = Gtk.Button.NewFromIconName("emblem-system-symbolic"); bSet.AddCssClass("flat"); bSet.TooltipText = "设置";
        bNew.OnClicked += (_, _) => Dialogs.ShowCreate(_win, _m);
        bJoin.OnClicked += (_, _) => ShowJoinDialog();
        bSet.OnClicked += (_, _) => Dialogs.ShowSettings(_win, _m);
        actions.Append(bNew); actions.Append(bJoin); actions.Append(bSet);
        box.Append(actions);

        _chatList.SetSelectionMode(Gtk.SelectionMode.Single);
        _chatList.AddCssClass("navigation-sidebar");
        _chatList.OnRowSelected += (_, a) =>
        {
            if (_suppressSelect) return;
            var row = a.Row;
            if (row == null) { Reselect(); return; }
            foreach (var kv in _chatRows) if (kv.Value == row) { _m.SelectChat(_m.Chats.FirstOrDefault(c => c.Id == kv.Key)); return; }
        };
        var scroll = Gtk.ScrolledWindow.New(); scroll.Vexpand = true; scroll.SetPolicy(Gtk.PolicyType.Never, Gtk.PolicyType.Automatic);
        scroll.Child = _chatList;
        box.Append(scroll);

        var sep = Gtk.Separator.New(Gtk.Orientation.Horizontal); box.Append(sep);
        var me = Gtk.Box.New(Gtk.Orientation.Horizontal, 8); me.SetMarginTop(8); me.SetMarginBottom(8); me.SetMarginStart(10); me.SetMarginEnd(10);
        var av = Gtk.Label.New("我"); av.AddCssClass("avatar"); av.SetSizeRequest(28, 28);
        _meName.SetXalign(0f); _meName.AddCssClass("dim");
        me.Append(av); me.Append(_meName);
        box.Append(me);
        return box;
    }

    private Gtk.Widget BuildConversation()
    {
        var box = Gtk.Box.New(Gtk.Orientation.Vertical, 0);
        var header = Gtk.Box.New(Gtk.Orientation.Horizontal, 8); header.SetMarginTop(8); header.SetMarginBottom(8); header.SetMarginStart(14); header.SetMarginEnd(14);
        var hcol = Gtk.Box.New(Gtk.Orientation.Vertical, 0);
        _headerName.AddCssClass("heading"); _headerName.SetXalign(0f);
        _headerSub.AddCssClass("dim"); _headerSub.SetXalign(0f);
        hcol.Append(_headerName); hcol.Append(_headerSub); hcol.SetHexpand(true);
        var bInvite = Gtk.Button.NewFromIconName("mail-send-receive-symbolic"); bInvite.TooltipText = "邀请加入"; bInvite.AddCssClass("flat");
        bInvite.OnClicked += (_, _) => Dialogs.ShowInvite(_win, _m);
        header.Append(hcol); header.Append(bInvite);
        box.Append(header);
        box.Append(Gtk.Separator.New(Gtk.Orientation.Horizontal));

        _msgList.SetSelectionMode(Gtk.SelectionMode.None);
        _msgList.AddCssClass("messages");
        _msgScroll.Vexpand = true; _msgScroll.SetPolicy(Gtk.PolicyType.Never, Gtk.PolicyType.Automatic);
        _msgScroll.Child = _msgList;
        box.Append(_msgScroll);
        box.Append(Gtk.Separator.New(Gtk.Orientation.Horizontal));

        var composer = Gtk.Box.New(Gtk.Orientation.Horizontal, 8); composer.SetMarginTop(8); composer.SetMarginBottom(10); composer.SetMarginStart(12); composer.SetMarginEnd(12);
        _attach.AddCssClass("flat"); _attach.TooltipText = "发送文件";
        _attach.OnClicked += (_, _) => PickFile();
        _input.PlaceholderText = "输入消息，Enter 发送";
        _input.SetHexpand(true); _input.SetSizeRequest(-1, 38);
        _input.OnActivate += (_, _) => SendFromInput();
        var bSend = Gtk.Button.NewFromIconName("document-send-symbolic"); bSend.TooltipText = "发送"; bSend.AddCssClass("suggested-action");
        bSend.OnClicked += (_, _) => SendFromInput();
        composer.Append(_attach); composer.Append(_input); composer.Append(bSend);
        box.Append(composer);
        return box;
    }

    private void SendFromInput()
    {
        var text = _input.GetText(); if (string.IsNullOrWhiteSpace(text)) return;
        _m.Send(text); _input.SetText("");
    }

    private void PickFile()
    {
        try
        {
            var dlg = Gtk.FileChooserNative.New("发送文件", _win, Gtk.FileChooserAction.Open, "发送", "取消");
            var filter = Gtk.FileFilter.New(); filter.SetName("所有文件"); filter.AddPattern("*");
            dlg.AddFilter(filter);
            dlg.OnResponse += (d, a) =>
            {
                if (a.ResponseId != (int)Gtk.ResponseType.Accept) return;
                var file = dlg.GetFile();
                if (file != null) _ = _m.SendFileAsync(file.GetPath() ?? "");
            };
            dlg.Show();
        }
        catch (Exception ex) { Log.Warn("pick", ex.Message); _m.Toast = "无法发送：" + ex.Message; }
    }

    // ---------- binding ----------

    private void Reselect()
    {
        if (_m.ActiveChat != null && _chatRows.TryGetValue(_m.ActiveChat.Id, out var r)) { _suppressSelect = true; _chatList.SelectRow(r); _suppressSelect = false; }
    }

    private void RebuildChats()
    {
        _suppressSelect = true;
        _chatRows.Clear();
        var child = _chatList.GetFirstChild();
        while (child != null) { var next = child.GetNextSibling(); _chatList.Remove(child); child = next; }
        foreach (var c in _m.Chats.OrderByDescending(c => c.LastTs))
        {
            var row = Gtk.ListBoxRow.New(); row.AddCssClass("chat-row"); row.Activatable = true;
            row.SetChild(Rows.ChatRow(c, _m.ActiveChat == c));
            _chatList.Append(row); _chatRows[c.Id] = row;
            if (_m.ActiveChat == c) _selectedRow = row;
        }
        if (_m.ActiveChat != null && _selectedRow != null) _chatList.SelectRow(_selectedRow);
        _suppressSelect = false;
    }

    private void RebuildMessages()
    {
        foreach (var d in _msgSubs) d.Dispose(); _msgSubs.Clear();
        var child = _msgList.GetFirstChild();
        while (child != null) { var next = child.GetNextSibling(); _msgList.Remove(child); child = next; }
        var active = _m.ActiveChat;
        foreach (var msg in _m.Messages.OrderBy(x => x.Ts))
        {
            var row = Gtk.ListBoxRow.New(); row.Activatable = false;
            row.SetChild(Rows.MessageRow(msg, _m));
            _msgList.Append(row);
            msg.PropertyChanged += OnMsgChanged;
        }
        _headerName.SetText(active?.Name ?? ""); _headerSub.SetText(active == null ? "" : SubtitleFor(active));
        ScrollToBottom();
    }

    private void OnMsgChanged(object? s, PropertyChangedEventArgs e) => GLib.Functions.IdleAdd(200, () => { RebuildMessages(); return false; });

    private static string SubtitleFor(Chat c) => c.Online ? "在线 · 端到端加密" : "离线 · 消息会自动送达";

    private void ScrollToBottom()
    {
        GLib.Functions.TimeoutAdd(0, 60, () =>
        {
            try
            {
                var adj = _msgScroll.Vadjustment;
                adj?.SetValue(adj.GetUpper());
            }
            catch (Exception ex) { Log.Warn("scroll", ex.Message); }
            return false;
        });
    }

    private string _lastToast = "";
    private void RefreshState()
    {
        _status.SetText(_m.Status);
        var meName = _m.Identity?.Name;
        _meName.SetText(string.IsNullOrEmpty(meName) ? "未设置昵称" : meName);
        if (_m.ActiveChat != null) { _headerName.SetText(_m.ActiveChat.Name); _headerSub.SetText(SubtitleFor(_m.ActiveChat)); }
        if (_m.Toast != _lastToast && _m.Toast.Length > 0)
        {
            _lastToast = _m.Toast; _toast.SetText(_m.Toast); _toast.SetVisible(true);
            GLib.Functions.TimeoutAdd(0, 2500, () => { if (_m.Toast == _lastToast) _toast.SetVisible(false); return false; });
        }
        RebuildChats();
        if (_m.ActiveChat != null) Reselect();
    }

    public void ShowJoinDialog() => Dialogs.ShowJoin(_win, _m);
}

internal static class Style
{
    private static bool _loaded;
    public static void Load()
    {
        if (_loaded) return; _loaded = true;
        try
        {
            var cssPath = Path.Combine(AppContext.BaseDirectory, "style.css");
            if (!File.Exists(cssPath)) return;
            var provider = Gtk.CssProvider.New();
            provider.LoadFromString(File.ReadAllText(cssPath));
            Gtk.StyleContext.AddProviderForDisplay(Gdk.Display.GetDefault()!, provider, 800 /* GTK_STYLE_PROVIDER_PRIORITY_USER */);
        }
        catch (Exception ex) { Log.Warn("css", ex.Message); }
    }
}
