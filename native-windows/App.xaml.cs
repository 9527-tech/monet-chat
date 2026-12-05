using Microsoft.UI.Xaml;
using MonetChat.Core;

namespace MonetChat;

public partial class App : Application
{
    public static Window? MainWin { get; private set; }

    public App()
    {
        InitializeComponent();
        UnhandledException += (_, e) =>
        {
            try { Log.Warn("ui", e.Exception?.ToString() ?? "?"); } catch { }
            e.Handled = true;
        };
    }

    protected override void OnLaunched(Microsoft.UI.Xaml.LaunchActivatedEventArgs args)
    {
        var model = AppModel.Current;
        try { model.Init(); }
        catch (Exception ex) { Log.Warn("init", ex.ToString()); }

        var win = new MainWindow();
        MainWin = win;
        win.Closed += (_, _) => model.Shutdown();
        win.Activate();
    }
}
