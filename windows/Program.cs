using System.Windows;

namespace Hub;

public static class Program
{
    [STAThread]
    public static void Main(string[] args)
    {
        var paths = new HubPaths(AppContext.BaseDirectory);
        if (args is ["--shared-session", var id] && Guid.TryParseExact(id, "N", out Guid request))
        {
            SharedSessions.Work(paths, request);
            return;
        }
        using var mutex = paths.CreateMutex();
        bool owns;
        try { owns = mutex.WaitOne(0); }
        catch (AbandonedMutexException) { owns = true; }
        if (!owns)
        {
            MessageBox.Show("이 폴더의 Mindustry Launcher가 이미 실행 중입니다.", "Mindustry Launcher");
            return;
        }
        try
        {
            var app = new Application { ShutdownMode = ShutdownMode.OnMainWindowClose };
            var window = new HubWindow(paths);
            if (args is not ["--skip-launcher-update"]) window.CheckReleaseOnStartup();
            app.Run(window);
        }
        catch (Exception ex)
        {
            MessageBox.Show(ex.Message, "Mindustry Launcher", MessageBoxButton.OK, MessageBoxImage.Error);
        }
        finally { mutex.ReleaseMutex(); }
    }
}
