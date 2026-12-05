using System.ComponentModel;
using System.IO;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Microsoft.UI.Xaml.Shapes;
using MonetChat.Core;
using Windows.UI;

namespace MonetChat;

/// <summary>Message row: avatar + bubble, right-aligned for own messages. Built in code to avoid converter sprawl.</summary>
public sealed class MessageBubble : UserControl
{
    private Message? _msg;

    public MessageBubble()
    {
        HorizontalAlignment = HorizontalAlignment.Stretch;
        HorizontalContentAlignment = HorizontalAlignment.Stretch;
        DataContextChanged += (_, _) => Bind(DataContext as Message);
        Unloaded += (_, _) => { if (_msg != null) _msg.PropertyChanged -= OnMsgChanged; };
    }

    private void Bind(Message? m)
    {
        if (ReferenceEquals(m, _msg) && Content != null) return;
        if (_msg != null) _msg.PropertyChanged -= OnMsgChanged;
        _msg = m;
        Content = null;
        if (m == null) return;
        m.PropertyChanged += OnMsgChanged;
        Content = Build(m);
    }

    private void OnMsgChanged(object? s, PropertyChangedEventArgs e)
    {
        if (_msg == null) return;
        if (e.PropertyName is nameof(Message.Status) or nameof(Message.StatusText) or nameof(Message.File))
        {
            // Cheap approach: rebuild on status change (rare, small tree).
            var m = _msg;
            DispatcherQueue.TryEnqueue(() => { if (ReferenceEquals(m, _msg)) Content = Build(m); });
        }
    }

    private static Brush Res(string key) => (Brush)Application.Current.Resources[key];

    private UIElement Build(Message m)
    {
        // Two columns: [avatar][content] for others, [content][avatar] for own. The bubble hugs the avatar.
        var grid = new Grid { Padding = new Thickness(12, 3, 12, 3), ColumnSpacing = 10 };
        var maxW = (double)Application.Current.Resources["MsgMaxWidth"];

        // Avatar (32px circle with initial)
        var avatar = new Grid { Width = 32, Height = 32, VerticalAlignment = VerticalAlignment.Top, Margin = new Thickness(0, 2, 0, 0) };
        avatar.Children.Add(new Ellipse { Fill = Res(m.FromMe ? "AccentFillColorSecondaryBrush" : "AccentFillColorSecondaryBrush") });
        var me = AppModel.Current.Identity?.Name ?? "我";
        avatar.Children.Add(new TextBlock
        {
            Text = m.FromMe ? (me.Length > 0 ? me[..1].ToUpperInvariant() : "我") : (string.IsNullOrEmpty(m.Sender) ? "?" : m.Sender[..1].ToUpperInvariant()),
            FontSize = 12, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
            Foreground = Res("TextFillColorPrimaryBrush"),
            HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center
        });

        // Content column: sender caption (others) + bubble + time/status
        var col = new StackPanel { Spacing = 3, MaxWidth = maxW, HorizontalAlignment = m.FromMe ? HorizontalAlignment.Right : HorizontalAlignment.Left };
        if (!m.FromMe && !string.IsNullOrEmpty(m.Sender))
            col.Children.Add(new TextBlock { Text = m.Sender, FontSize = 12, Foreground = Res("TextFillColorSecondaryBrush"), Margin = new Thickness(2, 0, 0, 0) });

        var isCard = m.Type is "file" or "voice" or "image";
        var bubble = new Border
        {
            CornerRadius = new CornerRadius(8),
            Padding = m.Type == "image" ? new Thickness(4) : isCard ? new Thickness(12, 10, 12, 10) : new Thickness(12, 7, 12, 8),
            Background = Res(!isCard && m.FromMe ? "AccentFillColorDefaultBrush" : "CardBackgroundFillColorDefaultBrush"),
            BorderBrush = Res("CardStrokeColorDefaultBrush"),
            BorderThickness = !isCard && m.FromMe ? new Thickness(0) : new Thickness(1),
            HorizontalAlignment = m.FromMe ? HorizontalAlignment.Right : HorizontalAlignment.Left
        };
        bubble.Child = BuildBody(m, isCard);
        if (m.Type is "file" or "voice") AutomationProperties.SetName(bubble, m.Preview);
        col.Children.Add(bubble);

        var meta = new TextBlock
        {
            Text = m.FromMe && !string.IsNullOrEmpty(m.StatusText) ? m.StatusText : m.Time,
            FontSize = 11, Foreground = Res(m.FromMe && !string.IsNullOrEmpty(m.StatusText) ? "TextFillColorSecondaryBrush" : "TextFillColorTertiaryBrush"),
            HorizontalAlignment = m.FromMe ? HorizontalAlignment.Right : HorizontalAlignment.Left,
            Margin = new Thickness(m.FromMe ? 0 : 2, 0, m.FromMe ? 2 : 0, 0)
        };
        col.Children.Add(meta);

        if (m.FromMe) { grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) }); grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto }); Grid.SetColumn(avatar, 1); Grid.SetColumn(col, 0); }
        else { grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto }); grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) }); Grid.SetColumn(avatar, 0); Grid.SetColumn(col, 1); }
        grid.Children.Add(avatar);
        grid.Children.Add(col);
        return grid;
    }

    private static Button SmallButton(string text)
    {
        var b = new Button { Content = text, Height = 28, Padding = new Thickness(10, 0, 10, 0), FontSize = 12, CornerRadius = new CornerRadius(4) };
        return b;
    }

    private UIElement BuildBody(Message m, bool neutral)
    {
        var fg = Res(!neutral && m.FromMe ? "TextOnAccentFillColorPrimaryBrush" : "TextFillColorPrimaryBrush");
        var fgSec = Res(!neutral && m.FromMe ? "TextOnAccentFillColorSecondaryBrush" : "TextFillColorSecondaryBrush");
        switch (m.Type)
        {
            case "image":
                {
                    var f = m.File;
                    if (f?.Path is string p && File.Exists(p))
                    {
                        try
                        {
                            var img = new BitmapImage(new Uri(p)); img.DecodePixelWidth = 720;
                            return new Image { Source = img, MaxHeight = 360, MaxWidth = 440, Stretch = Stretch.UniformToFill, HorizontalAlignment = HorizontalAlignment.Center };
                        }
                        catch { }
                    }
                    var sp = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
                    sp.Children.Add(new ProgressRing { Width = 16, Height = 16, IsActive = true });
                    sp.Children.Add(new TextBlock { Text = f?.Status == "failed" ? "图片接收失败" : "正在接收图片…", Foreground = fgSec });
                    return sp;
                }
            case "file":
            case "voice":
                {
                    var f = m.File ?? new FileMeta();
                    var filePanel = new StackPanel { Spacing = 8, MinWidth = 230 };
                    var head = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 12 };
                    head.Children.Add(new FontIcon { Glyph = m.Type == "voice" ? "\uE720" : "\uE8A5", FontSize = 24, Foreground = Res("AccentFillColorDefaultBrush"), VerticalAlignment = VerticalAlignment.Center });
                    var texts = new StackPanel { Spacing = 2, VerticalAlignment = VerticalAlignment.Center };
                    texts.Children.Add(new TextBlock { Text = f.Name, Foreground = fg, TextTrimming = TextTrimming.CharacterEllipsis, MaxWidth = 320 });
                    var ext = System.IO.Path.GetExtension(f.Name).TrimStart('.').ToUpperInvariant();
                    var sub = m.Type == "voice" ? FileMeta.FormatDuration(f.Duration) : $"{FileMeta.FormatBytes(f.Size)} · {(ext.Length > 0 ? ext : "文件")}";
                    texts.Children.Add(new TextBlock { Text = sub, FontSize = 12, Foreground = fgSec });
                    head.Children.Add(texts);
                    filePanel.Children.Add(head);

                    var app = AppModel.Current;
                    var acts = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
                    if (!m.FromMe)
                    {
                        if (f.Status == "waiting")
                        {
                            var accept = SmallButton("接收");
                            accept.Click += (_, _) => app.AcceptFile(m);
                            acts.Children.Add(accept);
                        }
                        else if (f.Status == "downloading")
                        {
                            acts.Children.Add(new ProgressRing { Width = 16, Height = 16, IsActive = true, VerticalAlignment = VerticalAlignment.Center });
                            acts.Children.Add(new TextBlock { Text = "正在接收…", FontSize = 12, Foreground = fgSec, VerticalAlignment = VerticalAlignment.Center });
                        }
                    }
                    if (f.Path is string fp && File.Exists(fp))
                    {
                        var open = SmallButton("打开");
                        open.Click += (_, _) => app.OpenFile(m);
                        acts.Children.Add(open);
                    }
                    if (!string.IsNullOrEmpty(f.Error)) acts.Children.Add(new TextBlock { Text = f.Error, FontSize = 12, Foreground = new SolidColorBrush(Color.FromArgb(255, 0xC4, 0x2B, 0x1C)) });
                    if (acts.Children.Count > 0) filePanel.Children.Add(acts);
                    return filePanel;
                }
            default:
                var tb = new TextBlock { Text = m.Text, TextWrapping = TextWrapping.Wrap, Foreground = fg, IsTextSelectionEnabled = true, FontSize = 14, LineHeight = 20 };
                var textPanel = new StackPanel();
                textPanel.Children.Add(tb);
                if (m.Type == "call")
                {
                    var line = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6, Margin = new Thickness(0, 4, 0, 0) };
                    line.Children.Add(new FontIcon { Glyph = "\uE717", FontSize = 12, Foreground = fgSec });
                    line.Children.Add(new TextBlock { Text = "通话记录", FontSize = 11, Foreground = fgSec });
                    textPanel.Children.Add(line);
                }
                return textPanel;
        }
    }
}
