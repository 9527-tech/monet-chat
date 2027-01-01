using System.Collections.ObjectModel;
using System.ComponentModel;
using System.Runtime.CompilerServices;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.Windows.AppLifecycle;
using MonetChat.Core;
using Windows.ApplicationModel.DataTransfer;
using Windows.Storage.Pickers;
using WinRT.Interop;

namespace MonetChat;

/// <summary>Wrapper exposing chat-list visuals that x:Bind can consume (Visibility etc.).</summary>
public sealed class ChatRowVm : INotifyPropertyChanged
{
    public Chat Chat { get; }
    public ChatRowVm(Chat chat)
    {
        Chat = chat;
        chat.PropertyChanged += (_, _) => { Online = chat.Online; Unread = chat.Unread; Raise(nameof(Time)); Raise(nameof(Preview)); };
        Online = chat.Online; Unread = chat.Unread;
    }
    public string Name => Chat.Name;
    public string Initial => Chat.Initial;
    public string Preview => Chat.Kind == "room" ? $"#{(Chat.Room.StartsWith("room:") ? Chat.Room[5..] : Chat.Room)} · {Chat.LastPreview}" : Chat.LastPreview;
    public string Time => Chat.LastTime;
    public bool Online { get => _online; set { _online = value; Raise(); Raise(nameof(OnlineVis)); } }
    private bool _online;
    public int Unread { get => _unread; set { _unread = value; Raise(); Raise(nameof(UnreadVis)); Raise(nameof(UnreadText)); } }
    private int _unread;
    public Visibility OnlineVis => Online ? Visibility.Visible : Visibility.Collapsed;
    public Visibility UnreadVis => Unread > 0 ? Visibility.Visible : Visibility.Collapsed;
    public string UnreadText => Unread > 99 ? "99+" : Unread.ToString();

    public event PropertyChangedEventHandler? PropertyChanged;
    private void Raise([CallerMemberName] string? n = null) => PropertyChanged?.Invoke(this, new(n));
}

public sealed class ChatListVm : ObservableCollection<ChatRowVm>
{
    private readonly AppModel _model;
    public ChatListVm(AppModel model)
    {
        _model = model;
        foreach (var c in model.Chats) Add(new ChatRowVm(c));
        model.Chats.CollectionChanged += (_, e) =>
        {
            if (e.Action == System.Collections.Specialized.NotifyCollectionChangedAction.Move && e.NewStartingIndex == 0 && e.OldStartingIndex >= 0)
            {
                var row = this[e.OldStartingIndex];
                Move(e.OldStartingIndex, 0);
                return;
            }
            if (e.NewItems != null) foreach (Chat c in e.NewItems) Insert(e.NewStartingIndex >= 0 && e.NewStartingIndex < Count ? e.NewStartingIndex : Count, new ChatRowVm(c));
            if (e.OldItems != null) foreach (Chat c in e.OldItems) { var r = this.FirstOrDefault(x => x.Chat == c); if (r != null) Remove(r); }
        };
    }
}

public sealed partial class MainWindow : Window
{
    private readonly AppModel _model = AppModel.Current;
    private readonly ChatListVm _chats;
    private readonly DispatcherTimer _toastTimer = new();
    private bool _suppressSelect;

    public MainWindow()
    {
        InitializeComponent();
        Title = "Monet Chat";
        try { SystemBackdrop = new Microsoft.UI.Xaml.Media.MicaBackdrop(); } catch { }

        AppModel.UiPost = a => DispatcherQueue.TryEnqueue(() => a());
        var hwnd = WinRT.Interop.WindowNative.GetWindowHandle(this);
        var winId = Microsoft.UI.Win32Interop.GetWindowIdFromWindow(hwnd);
        AppWindow.SetIcon(Path.Combine(AppContext.BaseDirectory, "Assets", "AppIcon.ico"));
        try
        {
            var w = 1180; var h = 780;
            var area = DisplayArea.GetFromWindowId(AppWindow.Id, DisplayAreaFallback.Nearest).OuterBounds;
            AppWindow.Resize(new Windows.Graphics.SizeInt32(w, h));
            AppWindow.Move(new Windows.Graphics.PointInt32(Math.Max(0, area.X + (area.Width - w) / 2), Math.Max(0, area.Y + (area.Height - h) / 2)));
        }
        catch { }

        _chats = new ChatListVm(_model);
        ChatList.ItemsSource = _chats;
        MessageList.ItemsSource = _model.Messages;
        _model.Messages.CollectionChanged += (_, _) => DispatcherQueue.TryEnqueue(() => { MsgScroller.ChangeView(null, MsgScroller.ScrollableHeight, null); });
        _model.StateChanged += () => DispatcherQueue.TryEnqueue(Refresh);

        BtnNew.Click += (_, _) => _ = _model.CreateRoomAsync($"对话 {DateTime.Now:MM-dd HH:mm}");
        BtnJoin.Click += (_, _) => ShowJoinCard();
        BtnSettings.Click += (_, _) => ShowSettingsCard();
        BtnSend.Click += (_, _) => SendInput();
        BtnInvite.Click += (_, _) => ShowInviteCard();

        _toastTimer.Interval = TimeSpan.FromSeconds(3);
        _toastTimer.Tick += (_, _) => { _toastTimer.Stop(); ToastBar.Visibility = Visibility.Collapsed; };

        // Click outside the card closes the overlay.
        Root.PointerPressed += (_, e) =>
        {
            if (Overlay.Visibility != Visibility.Visible) return;
            var pos = e.GetCurrentPoint(Card);
            if (pos.Position.X < 0 || pos.Position.Y < 0 || pos.Position.X > Card.ActualWidth || pos.Position.Y > Card.ActualHeight)
                CloseOverlay();
        };

        // Join via command line: monetchat.exe --join D-XXXX-XXXX
        var args = Environment.GetCommandLineArgs().Skip(1).ToArray();
        var join = ""; var sendFile = "";
        for (var i = 0; i < args.Length; i++)
        {
            if (args[i] == "--join" && i + 1 < args.Length) join = args[i + 1];
            else if (args[i] == "--sendfile" && i + 1 < args.Length) sendFile = args[i + 1];
            else if (args[i].StartsWith("--join=", StringComparison.OrdinalIgnoreCase)) join = args[i][7..];
            else if (Uri.TryCreate(args[i], UriKind.Absolute, out var u))
            {
                var q = System.Web.HttpUtility.ParseQueryString(u.Query);
                join = q["join"] ?? q["room"] ?? "";
            }
        }
        Refresh();
        _ = _model.ConnectAsync().ContinueWith(_ => DispatcherQueue.TryEnqueue(() =>
        {
            if (_model.Chats.Count == 0 && _model.Store.Data.Chats.Count == 0) ShowJoinCard();
            var code = _model.InviteCodeFrom(join);
            if (code.Length > 0) _ = _model.JoinRoomAsync(code);
            if (sendFile.Length > 0 && _model.ActiveChat != null) _ = _model.SendFileAsync(sendFile);
        }));
    }

    private void Refresh()
    {
        StatusText.Text = _model.Status;
        MeName.Text = _model.Identity?.Name ?? "";
        MeId.Text = _model.Identity != null ? $"  ·  {_model.Identity.Id[..8]}" : "";
        if (!string.IsNullOrEmpty(_model.Toast)) { ToastText.Text = _model.Toast; ToastBar.Visibility = Visibility.Visible; _toastTimer.Stop(); _toastTimer.Start(); }

        var chat = _model.ActiveChat;
        var has = chat != null;
        ChatPane.Visibility = has ? Visibility.Visible : Visibility.Collapsed;
        EmptyPane.Visibility = has ? Visibility.Collapsed : Visibility.Visible;
        if (has)
        {
            HeaderName.Text = chat!.Name;
            HeaderInitial.Text = chat.Initial;
            HeaderSub.Text = chat.Kind == "room" ? $"群组 · {(chat.Room.StartsWith("room:") ? chat.Room[5..] : chat.Room)}" : "私聊 · 端到端加密";
            HeaderDot.Visibility = chat.Online ? Visibility.Visible : Visibility.Collapsed;
        }
        _suppressSelect = true;
        ChatList.SelectedItem = _chats.FirstOrDefault(r => r.Chat == chat);
        _suppressSelect = false;
    }

    private void ChatList_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_suppressSelect) return;
        if (ChatList.SelectedItem is ChatRowVm row) _model.SelectChat(row.Chat);
        else if (_model.ActiveChat != null)
        {
            // Collection change cleared the selection: keep the active chat and restore the row highlight.
            _suppressSelect = true;
            ChatList.SelectedItem = _chats.FirstOrDefault(r => r.Chat == _model.ActiveChat);
            _suppressSelect = false;
        }
        else _model.SelectChat(null);
        Refresh();
    }

    private void SendInput()
    {
        var text = InputBox.Text;
        if (string.IsNullOrWhiteSpace(text)) return;
        _model.Send(text);
        InputBox.Text = "";
    }

    private void InputBox_KeyDown(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key == Windows.System.VirtualKey.Enter && !Microsoft.UI.Input.InputKeyboardSource.GetKeyStateForCurrentThread(Windows.System.VirtualKey.Shift).HasFlag(Windows.UI.Core.CoreVirtualKeyStates.Down))
        {
            e.Handled = true;
            SendInput();
        }
    }

    private async void BtnAttach_Click(object sender, RoutedEventArgs e)
    {
        if (_model.ActiveChat == null) return;
        try
        {
            var picker = new FileOpenPicker { SuggestedStartLocation = PickerLocationId.DocumentsLibrary };
            InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(this));
            picker.FileTypeFilter.Add("*");
            var file = await picker.PickSingleFileAsync();
            if (file != null) await _model.SendFileAsync(file.Path);
        }
        catch (Exception ex) { _model.Toast = $"选择文件失败：{ex.Message}"; }
    }

    // ---------- overlay cards ----------
    private void CloseOverlay() { Overlay.Visibility = Visibility.Collapsed; CardBody.Children.Clear(); }

    private T ShowCard<T>(string title, Func<T> build) where T : UIElement
    {
        CardBody.Children.Clear();
        var titleEl = new TextBlock { Text = title, Style = (Style)Application.Current.Resources["SubtitleTextBlockStyle"] };
        CardBody.Children.Add(titleEl);
        var body = build();
        CardBody.Children.Add(body);
        Overlay.Visibility = Visibility.Visible;
        return body;
    }

    private Button MakeButton(string text, bool accent, Action onClick)
    {
        var b = new Button { Content = text, HorizontalAlignment = HorizontalAlignment.Right };
        if (accent) b.Style = (Style)Application.Current.Resources["AccentButtonStyle"];
        b.Click += (_, _) => onClick();
        return b;
    }

    private void ShowJoinCard()
    {
        ShowCard("加入对话", () =>
        {
            var panel = new StackPanel { Spacing = 10 };
            var code = new TextBox { Header = "邀请码", PlaceholderText = "D-XXXX-XXXX 或邀请链接", Margin = new Thickness(0, 4, 0, 0) };
            var hint = new TextBlock { Text = "也可以在「设置」中修改服务器地址。", Style = (Style)Application.Current.Resources["CaptionTextBlockStyle"] };
            var row = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8, HorizontalAlignment = HorizontalAlignment.Right };
            row.Children.Add(MakeButton("取消", false, CloseOverlay));
            row.Children.Add(MakeButton("加入", true, () =>
            {
                var c = _model.InviteCodeFrom(code.Text);
                if (c.Length == 0) { hint.Text = "无法识别邀请码"; return; }
                CloseOverlay();
                _ = _model.JoinRoomAsync(c);
            }));
            var serverless = MakeButton("无服务器模式", false, ShowServerlessCard);
            panel.Children.Add(code); panel.Children.Add(hint); panel.Children.Add(serverless); panel.Children.Add(row);
            code.KeyDown += (_, e) => { if (e.Key == Windows.System.VirtualKey.Enter) { e.Handled = true; row.Children[1].Focus(FocusState.Programmatic); } };
            return panel;
        });
    }

    private void ShowServerlessCard()
    {
        ShowCard("无服务器模式", () =>
        {
            var panel = new StackPanel { Spacing = 10 };
            panel.Children.Add(new TextBlock
            {
                Text = "不用信令服务器：生成邀请码发给朋友，或粘贴朋友的邀请码生成应答码。",
                TextWrapping = TextWrapping.Wrap
            });
            var generated = new TextBox
            {
                Header = "发给对方的码", IsReadOnly = true, TextWrapping = TextWrapping.Wrap,
                AcceptsReturn = true, Height = 90
            };
            var input = new TextBox
            {
                Header = "粘贴邀请码 / 应答码", TextWrapping = TextWrapping.Wrap,
                AcceptsReturn = true, Height = 90
            };
            void OnCode(string code) => DispatcherQueue.TryEnqueue(() => generated.Text = code);
            panel.Children.Add(generated);
            panel.Children.Add(input);
            var row1 = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
            row1.Children.Add(MakeButton("生成邀请码", true, () => _model.ServerlessOffer(OnCode)));
            row1.Children.Add(MakeButton("复制", false, () =>
            {
                var pkg = new Windows.ApplicationModel.DataTransfer.DataPackage();
                pkg.SetText(generated.Text);
                Windows.ApplicationModel.DataTransfer.Clipboard.SetContent(pkg);
            }));
            panel.Children.Add(row1);
            var row2 = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
            row2.Children.Add(MakeButton("用邀请码生成应答码", false, () => _model.ServerlessJoin(input.Text, OnCode)));
            row2.Children.Add(MakeButton("粘贴应答码并连接", false, () =>
            {
                _model.ServerlessAcceptAnswer(input.Text);
                CloseOverlay();
            }));
            panel.Children.Add(row2);
            var row3 = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8, HorizontalAlignment = HorizontalAlignment.Right };
            row3.Children.Add(MakeButton("关闭", false, CloseOverlay));
            panel.Children.Add(row3);
            return panel;
        });
    }

    private void ShowInviteCard()
    {
        var chat = _model.ActiveChat; if (chat == null) return;
        ShowCard("邀请加入", () =>
        {
            var panel = new StackPanel { Spacing = 10 };
            var code = chat.Room.StartsWith("room:") ? chat.Room[5..] : chat.Room;
            var link = $"{_model.Settings.Server.TrimEnd('/')}/?join={code}";
            panel.Children.Add(new TextBlock { Text = $"邀请码：{code}", IsTextSelectionEnabled = true });
            var box = new TextBox { Text = link, IsReadOnly = true, TextWrapping = TextWrapping.Wrap };
            panel.Children.Add(box);
            var row = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8, HorizontalAlignment = HorizontalAlignment.Right };
            row.Children.Add(MakeButton("关闭", false, CloseOverlay));
            row.Children.Add(MakeButton("复制链接", true, () =>
            {
                var dp = new DataPackage(); dp.SetText(link); Clipboard.SetContent(dp);
                _model.Toast = "已复制邀请链接";
            }));
            panel.Children.Add(row);
            return panel;
        });
    }

    private void ShowSettingsCard()
    {
        ShowCard("设置", () =>
        {
            var panel = new StackPanel { Spacing = 8 };
            var name = new TextBox { Header = "昵称", Text = _model.Identity?.Name ?? "" };
            var bio = new TextBox { Header = "简介", Text = _model.Identity?.Bio ?? "" };
            var server = new TextBox { Header = "服务器", Text = _model.Settings.Server, PlaceholderText = "http://127.0.0.1:4177" };
            var turn = new TextBox { Header = "TURN（可选）", Text = _model.Settings.TurnUrl, PlaceholderText = "turn:host:3478" };
            var user = new TextBox { Header = "TURN 用户名", Text = _model.Settings.TurnUser };
            var pass = new PasswordBox { Header = "TURN 密码", Password = _model.Settings.TurnPass };
            panel.Children.Add(name); panel.Children.Add(bio);
            panel.Children.Add(new Border { Height = 1, Background = (Brush)Application.Current.Resources["CardStrokeColorDefaultBrush"], Margin = new Thickness(0, 6, 0, 6) });
            panel.Children.Add(server); panel.Children.Add(turn); panel.Children.Add(user); panel.Children.Add(pass);
            var idText = new TextBlock { Text = $"ID：{_model.Identity?.Id}\n数据目录：{IdentityStore.Dir}", Style = (Style)Application.Current.Resources["CaptionTextBlockStyle"], IsTextSelectionEnabled = true };
            panel.Children.Add(idText);
            var row = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8, HorizontalAlignment = HorizontalAlignment.Right };
            row.Children.Add(MakeButton("关闭", false, CloseOverlay));
            row.Children.Add(MakeButton("保存并重连", true, () =>
            {
                _model.UpdateProfile(name.Text, bio.Text);
                var net = server.Text.Trim() != _model.Settings.Server || turn.Text.Trim() != _model.Settings.TurnUrl || user.Text.Trim() != _model.Settings.TurnUser || pass.Password != _model.Settings.TurnPass;
                _model.Settings.Server = server.Text.Trim().TrimEnd('/'); if (_model.Settings.Server.Length == 0) _model.Settings.Server = "http://127.0.0.1:4177";
                _model.Settings.TurnUrl = turn.Text.Trim(); _model.Settings.TurnUser = user.Text.Trim(); _model.Settings.TurnPass = pass.Password;
                CloseOverlay();
                if (net) _model.ApplyNetworkSettings(); else _model.Settings.Save();
                Refresh();
            }));
            panel.Children.Add(row);
            return panel;
        });
    }
}
