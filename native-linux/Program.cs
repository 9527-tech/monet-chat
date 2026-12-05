using MonetChat.Core;

namespace MonetChat.Linux;

internal static class Program
{
    private const string AppId = "tech.monet.chat";

    private static int Main(string[] args)
    {
        // Commands that need no GUI window (and must not require a display).
        foreach (var a in args)
            if (a == "--smoke-test") Smoke.Run(args);

        var app = Adw.Application.New(AppId, Gio.ApplicationFlags.NonUnique);
        var model = AppModel.Current;
        app.OnActivate += (_, _) =>
        {
            // Marshal model updates onto the GLib main loop.
            AppModel.UiPost = a => GLib.Functions.IdleAdd(200, () => { a(); return false; });
            var win = MainWindow.Create(app, model, args);
            win.Present();
            foreach (var a in args)
                if (a == "--smoke-test")
                {
                    GLib.Functions.TimeoutAdd(0, 4000, () => { Log.Info("smoke", "window shown, exiting"); win.Destroy(); return false; });
                }
        };
        app.OnShutdown += (_, _) => model.Shutdown();
        return app.Run(args.Length == 0 ? Array.Empty<string>() : args);
    }
}

/// <summary>Headless checks used by CI: verify identity/signature + crypto without opening a window.</summary>
internal static class Smoke
{
    public static void Run(string[] args)
    {
        if (!args.Contains("--headless")) return; // with a display, the smoke test only runs the window
        var id = IdentityStore.Create("Linux 冒烟测试", "smoke");   // not saved
        var pub = id.PublicJson();
        Log.Info("smoke", $"identity {id.Id} name={id.Name}");
        Log.Info("smoke", $"profile verify={MonetCrypto.VerifyProfile(System.Text.Json.JsonSerializer.Deserialize<System.Text.Json.JsonElement>(pub))}");
        using var peerKey = System.Security.Cryptography.ECDiffieHellman.Create(System.Security.Cryptography.ECCurve.NamedCurves.nistP256);
        var key = MonetCrypto.DeriveSessionKey(id, new string('a', 40), B64.Url(IdentityStore.RawPoint(peerKey.ExportParameters(false).Q)));
        var (iv, ct) = MonetCrypto.Encrypt(key, "你好，Monet"u8.ToArray());
        var pt = MonetCrypto.Decrypt(key, iv, ct);
        Log.Info("smoke", $"roundtrip={System.Text.Encoding.UTF8.GetString(pt)}");
        Log.Info("smoke", "OK");
        Environment.Exit(0);
    }
}
