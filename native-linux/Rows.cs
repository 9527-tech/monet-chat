using System.IO;
using MonetChat.Core;

namespace MonetChat.Linux;

/// <summary>Widgets for one chat-list row and one message row.</summary>
internal static class Rows
{
    private static Gtk.Label Avatar(string initial, bool own) => Avatar(initial, own ? "me" : "");

    private static Gtk.Label Avatar(string initial, string extra)
    {
        var l = Gtk.Label.New(string.IsNullOrEmpty(initial) ? "?" : initial.ToUpperInvariant());
        l.AddCssClass("avatar"); if (extra.Length > 0) l.AddCssClass(extra);
        l.SetSizeRequest(32, 32); l.Valign = Gtk.Align.Start;
        return l;
    }

    private static Gtk.Label Dim(string text) { var l = Gtk.Label.New(text); l.AddCssClass("dim"); l.SetXalign(0f); return l; }

    public static Gtk.Widget ChatRow(Chat c, bool active)
    {
        var box = Gtk.Box.New(Gtk.Orientation.Horizontal, 10); box.SetMarginTop(6); box.SetMarginBottom(6); box.SetMarginStart(6); box.SetMarginEnd(6);
        box.Append(Avatar(c.Initial, false));
        var col = Gtk.Box.New(Gtk.Orientation.Vertical, 2); col.SetHexpand(true);
        var top = Gtk.Box.New(Gtk.Orientation.Horizontal, 6);
        var name = Gtk.Label.New(c.Name); name.SetXalign(0f); name.SetEllipsize(Pango.EllipsizeMode.End); name.SetHexpand(true);
        if (c.Unread > 0) name.AddCssClass("unread-name");
        top.Append(name);
        var time = Dim(c.LastTime); top.Append(time);
        var bottom = Gtk.Box.New(Gtk.Orientation.Horizontal, 6);
        var preview = Gtk.Label.New(c.LastPreview); preview.AddCssClass("dim"); preview.SetXalign(0f); preview.SetEllipsize(Pango.EllipsizeMode.End); preview.SetHexpand(true);
        bottom.Append(preview);
        if (c.Unread > 0) { var b = Gtk.Label.New(c.Unread > 99 ? "99+" : c.Unread.ToString()); b.AddCssClass("badge-count"); bottom.Append(b); }
        else if (c.Online) { var dot = Gtk.Label.New("●"); dot.AddCssClass("online"); bottom.Append(dot); }
        col.Append(top); col.Append(bottom);
        box.Append(col);
        return box;
    }

    public static Gtk.Widget MessageRow(Message m, AppModel app)
    {
        var outer = Gtk.Box.New(Gtk.Orientation.Horizontal, 10);
        outer.Hexpand = true;
        outer.SetMarginTop(3); outer.SetMarginBottom(3); outer.SetMarginStart(12); outer.SetMarginEnd(12);
        var meName = app.Identity?.Name ?? "";
        var avatar = Avatar(m.FromMe ? (meName.Length > 0 ? meName[..1] : "?") : m.Sender, m.FromMe);
        var col = Gtk.Box.New(Gtk.Orientation.Vertical, 2);
        if (!m.FromMe && !string.IsNullOrEmpty(m.Sender)) col.Append(Dim(m.Sender));
        var bubble = Gtk.Box.New(Gtk.Orientation.Vertical, 4);
        bubble.AddCssClass("bubble");
        if (m.FromMe && m.Type == "text") bubble.AddCssClass("own");
        bubble.Append(BuildBody(m, app));
        var meta = Dim(m.FromMe ? (m.StatusText.Length > 0 ? m.StatusText : m.Time) : m.Time);
        meta.SetHexpand(true); meta.SetXalign(m.FromMe ? 1f : 0f);
        var colWithMeta = Gtk.Box.New(Gtk.Orientation.Vertical, 2);
        colWithMeta.Append(bubble); colWithMeta.Append(meta);
        if (m.FromMe) { col.Halign = Gtk.Align.End; colWithMeta.Halign = Gtk.Align.End; col.Append(colWithMeta); outer.Append(col); outer.Append(avatar); }
        else { outer.Append(avatar); col.Append(colWithMeta); outer.Append(col); }
        return outer;
    }

    private static Gtk.Widget BuildBody(Message m, AppModel app)
    {
        switch (m.Type)
        {
            case "image":
                {
                    var p = m.File?.Path;
                    if (!string.IsNullOrEmpty(p) && File.Exists(p))
                    {
                        var pic = Gtk.Picture.NewForFilename(p); pic.SetCanShrink(true); pic.SetSizeRequest(320, 220); return pic;
                    }
                    return Dim(m.File?.Status == "failed" ? "图片接收失败" : "正在接收图片…");
                }
            case "file":
            case "voice":
                {
                    var f = m.File ?? new FileMeta();
                    var box = Gtk.Box.New(Gtk.Orientation.Horizontal, 10);
                    box.Append(Gtk.Image.NewFromIconName(m.Type == "voice" ? "audio-x-generic-symbolic" : "document-open-symbolic"));
                    var text = Gtk.Box.New(Gtk.Orientation.Vertical, 2); text.SetHexpand(true);
                    var name = Gtk.Label.New(f.Name); name.SetXalign(0f); name.SetEllipsize(Pango.EllipsizeMode.End); name.SetMaxWidthChars(40);
                    text.Append(name);
                    text.Append(Dim(m.Type == "voice" ? FileMeta.FormatDuration(f.Duration) : $"{FileMeta.FormatBytes(f.Size)} · {Ext(f.Name)}"));
                    box.Append(text);
                    var st = f.Status;
                    if (!m.FromMe && st is "waiting" or "downloading")
                    {
                        if (st == "waiting") { var b = Gtk.Button.NewWithLabel("接收"); b.AddCssClass("suggested-action"); b.OnClicked += (_, _) => app.AcceptFile(m); box.Append(b); }
                        else box.Append(Dim("正在接收…"));
                    }
                    else if (!string.IsNullOrEmpty(f.Path) && File.Exists(f.Path))
                    {
                        var b = Gtk.Button.NewWithLabel("打开"); b.OnClicked += (_, _) => app.OpenFile(m); box.Append(b);
                    }
                    else if (!string.IsNullOrEmpty(f.Error)) box.Append(Dim(f.Error));
                    return box;
                }
            default:
                {
                    var l = Gtk.Label.New(m.Text); l.SetWrap(true); l.SetXalign(0f); l.SetMaxWidthChars(52); l.SetSelectable(true);
                    return l;
                }
        }
    }

    private static string Ext(string name) { var e = Path.GetExtension(name).TrimStart('.'); return e.Length == 0 ? "FILE" : e.ToUpperInvariant(); }
}
