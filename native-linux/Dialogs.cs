using System.Text.RegularExpressions;
using MonetChat.Core;

namespace MonetChat.Linux;

/// <summary>libadwaita dialogs: join by code, create room, invite, settings.</summary>
internal static class Dialogs
{
    private static readonly Regex CodeRx = new(@"[DG]-[A-Z0-9]{4,6}-[A-Z0-9]{4,6}", RegexOptions.IgnoreCase);

    public static string JoinCodeFromArgs(string[] args)
    {
        foreach (var a in args)
        {
            var m = CodeRx.Match(a); if (m.Success) return m.Value.ToUpperInvariant();
        }
        return "";
    }

    private static (Adw.MessageDialog dlg, Gtk.Box box) Message(Gtk.Window parent, string heading, string body)
    {
        var dlg = Adw.MessageDialog.New(parent, heading, body);
        var box = Gtk.Box.New(Gtk.Orientation.Vertical, 8); box.SetMarginTop(8);
        dlg.ExtraChild = box;
        return (dlg, box);
    }

    public static void ShowJoin(Gtk.Window parent, AppModel m)
    {
        var (dlg, box) = Message(parent, "加入对话", "输入邀请码，例如 D-7C7H-FM8D");
        var entry = Gtk.Entry.New(); entry.PlaceholderText = "D-XXXX-XXXX"; entry.SetHexpand(true);
        box.Append(entry);
        dlg.AddResponse("join", "加入"); dlg.AddResponse("serverless", "无服务器模式"); dlg.AddResponse("cancel", "取消");
        dlg.SetDefaultResponse("join"); dlg.SetCloseResponse("cancel");
        dlg.SetResponseAppearance("join", Adw.ResponseAppearance.Suggested);
        dlg.OnResponse += (d, a) =>
        {
            if (a.Response == "serverless") { ShowServerless(parent, m); return; }
            if (a.Response != "join") return;
            var code = CodeRx.Match(entry.GetText()).Value.ToUpperInvariant();
            if (code.Length == 0) { m.Toast = "邀请码格式不正确"; return; }
            _ = m.JoinRoomAsync(code);
        };
        dlg.Present();
    }

    public static void ShowServerless(Gtk.Window parent, AppModel m)
    {
        var (dlg, box) = Message(parent, "无服务器模式",
            "不用信令服务器：生成邀请码发给朋友，或粘贴朋友的邀请码生成应答码。");
        var generated = Gtk.Entry.New(); generated.PlaceholderText = "发给对方的码"; generated.SetHexpand(true);
        var input = Gtk.Entry.New(); input.PlaceholderText = "粘贴邀请码 / 应答码"; input.SetHexpand(true);
        box.Append(generated);
        box.Append(input);
        void OnCode(string code) => GLib.Functions.IdleAdd(0, () => { generated.SetText(code); return false; });
        var bOffer = Gtk.Button.NewWithLabel("生成邀请码"); bOffer.AddCssClass("suggested-action");
        bOffer.OnClicked += (_, _) => m.ServerlessOffer(OnCode);
        var bCopy = Gtk.Button.NewWithLabel("复制生成的码");
        bCopy.OnClicked += (_, _) =>
        {
            try { Gdk.Display.GetDefault()!.GetClipboard().SetText(generated.GetText()); m.Toast = "已复制"; }
            catch (Exception ex) { m.Toast = "复制失败：" + ex.Message; }
        };
        var bJoin = Gtk.Button.NewWithLabel("用邀请码生成应答码");
        bJoin.OnClicked += (_, _) => m.ServerlessJoin(input.GetText(), OnCode);
        var bAccept = Gtk.Button.NewWithLabel("粘贴应答码并连接");
        bAccept.OnClicked += (_, _) => { m.ServerlessAcceptAnswer(input.GetText()); dlg.Close(); };
        box.Append(bOffer); box.Append(bCopy); box.Append(bJoin); box.Append(bAccept);
        dlg.AddResponse("close", "关闭"); dlg.SetDefaultResponse("close"); dlg.SetCloseResponse("close");
        dlg.Present();
    }

    public static void ShowCreate(Gtk.Window parent, AppModel m)
    {
        var (dlg, box) = Message(parent, "新建对话", "创建一个私聊房间，把邀请码或链接发给对方即可加入。");
        var entry = Gtk.Entry.New(); entry.PlaceholderText = "名称（可选）"; entry.SetHexpand(true);
        box.Append(entry);
        dlg.AddResponse("ok", "创建"); dlg.AddResponse("cancel", "取消");
        dlg.SetDefaultResponse("ok"); dlg.SetCloseResponse("cancel");
        dlg.SetResponseAppearance("ok", Adw.ResponseAppearance.Suggested);
        dlg.OnResponse += (d, a) => { if (a.Response == "ok") _ = m.CreateRoomAsync(entry.GetText().Trim()); };
        dlg.Present();
    }

    public static void ShowInvite(Gtk.Window parent, AppModel m)
    {
        var chat = m.ActiveChat; if (chat == null) { m.Toast = "请先选择一个对话"; return; }
        var code = AppModel.RoomCode(chat);
        var link = $"{m.Settings.Server.TrimEnd('/')}/?join={code}";
        var (dlg, box) = Message(parent, "邀请加入「" + chat.Name + "」", $"邀请码  {code}\n{link}");
        var copy = Gtk.Button.NewWithLabel("复制链接"); copy.AddCssClass("suggested-action"); copy.SetHexpand(true);
        copy.OnClicked += (_, _) =>
        {
            try { Gdk.Display.GetDefault()!.GetClipboard().SetText(link); m.Toast = "已复制链接"; } catch (Exception ex) { m.Toast = "复制失败：" + ex.Message; }
        };
        box.Append(copy);
        dlg.AddResponse("close", "关闭"); dlg.SetDefaultResponse("close"); dlg.SetCloseResponse("close");
        dlg.Present();
    }

    private static string TextOf(Adw.EntryRow row) { try { return row.GetText(); } catch { return ""; } }

    public static void ShowSettings(Gtk.Window parent, AppModel m)
    {
        var win = Adw.PreferencesWindow.New();
        win.Title = "设置";
        win.SetTransientFor(parent); win.SetDefaultSize(560, 640);
        var page = Adw.PreferencesPage.New();

        var profile = Adw.PreferencesGroup.New(); profile.Title = "资料";
        var name = Adw.EntryRow.New(); name.Title = "昵称"; name.SetText(m.Identity.Name);
        var bio = Adw.EntryRow.New(); bio.Title = "简介"; bio.SetText(m.Identity.Bio);
        profile.Add(name); profile.Add(bio); page.Add(profile);

        var net = Adw.PreferencesGroup.New(); net.Title = "网络"; net.Description = "服务器与 TURN 中继（正式使用请填写自己的 TURN）";
        var server = Adw.EntryRow.New(); server.Title = "服务器地址"; server.SetText(m.Settings.Server);
        var turn = Adw.EntryRow.New(); turn.Title = "TURN 地址"; turn.SetText(m.Settings.TurnUrl);
        var user = Adw.EntryRow.New(); user.Title = "TURN 用户名"; user.SetText(m.Settings.TurnUser);
        var pass = Adw.PasswordEntryRow.New(); pass.Title = "TURN 密码"; pass.SetText(m.Settings.TurnPass);
        net.Add(server); net.Add(turn); net.Add(user); net.Add(pass); page.Add(net);
        win.Add(page);

        var me = m.Identity;
        win.OnHide += (_, _) =>
        {
            try
            {
                var n = TextOf(name).Trim(); var b = TextOf(bio).Trim();
                if (n.Length > 0 && (n != me.Name || b != me.Bio)) m.UpdateProfile(n, b);
                var s = m.Settings;
                var changed = s.Server != TextOf(server).Trim() || s.TurnUrl != TextOf(turn).Trim() || s.TurnUser != TextOf(user).Trim() || s.TurnPass != TextOf(pass);
                s.Server = TextOf(server).Trim(); s.TurnUrl = TextOf(turn).Trim(); s.TurnUser = TextOf(user).Trim(); s.TurnPass = TextOf(pass); s.Save();
                if (changed) m.ApplyNetworkSettings();
            }
            catch (Exception ex) { Log.Warn("settings", ex.Message); }
        };
        win.Present();
    }
}
