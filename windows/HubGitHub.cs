using System.IO;
using System.Security.Cryptography;
using System.Text;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;

namespace Hub;

using static Hub.HubText;

internal sealed partial class HubWindow
{
    private readonly GitHubConnection github;
    private GitHubSession? githubSession;
    private readonly DispatcherTimer syncTimer = new() { Interval = TimeSpan.FromSeconds(2) };
    private bool loginInProgress;
    private bool adoptingCloud;
    private bool showDeferredSyncResult;

    private void WireGitHub()
    {
        githubSession = github.ReadSession();
        Loaded += async (_, _) => await SyncGitHubAsync(false);
        Closed += (_, _) => syncTimer.Stop();
        syncTimer.Tick += async (_, _) =>
        {
            if (localOperation || currentBuild is not null) return;
            syncTimer.Stop();
            await SyncGitHubAsync(false);
        };
        storage.Changed += () =>
        {
            if (adoptingCloud || githubSession is null) return;
            Dispatcher.InvokeAsync(() =>
            {
                if (adoptingCloud || githubSession is null) return;
                syncTimer.Stop();
                syncTimer.Start();
            });
        };
    }

    private FrameworkElement HomeGitHub()
    {
        var session = githubSession;
        if (session is null)
        {
            var login = ButtonWithIcon("user", Tr("GitHubLogin"), Panel, Ink, 8);
            login.Height = 40;
            GuardOperation(login);
            login.Click += async (_, _) => await LoginGitHubAsync();
            login.HorizontalAlignment = HorizontalAlignment.Left;
            login.VerticalAlignment = VerticalAlignment.Top;
            login.Margin = new(20, 16, 0, 0);
            return login;
        }
        var avatar = new Image { Width = 28, Height = 28, Stretch = Stretch.UniformToFill };
        avatar.Clip = new EllipseGeometry(new Point(14, 14), 14, 14);
        if (Uri.TryCreate(session.Account.AvatarUrl, UriKind.Absolute, out var image) &&
            image.Scheme == Uri.UriSchemeHttps && image.Host == "avatars.githubusercontent.com")
        {
            avatar.Source = new BitmapImage(image);
        }
        var name = Label(session.Account.Login, 14, Ink, FontWeights.SemiBold);
        name.Margin = new(9, 0, 9, 0);
        var repo = Label(session.Repository, 11, Muted);
        repo.TextTrimming = TextTrimming.CharacterEllipsis;
        repo.MaxWidth = 260;
        var row = Row(avatar, name, repo);
        var panel = Frame(row, Panel, BorderColor, 9);
        panel.HorizontalAlignment = HorizontalAlignment.Left;
        panel.VerticalAlignment = VerticalAlignment.Top;
        panel.Padding = new(10, 6, 10, 6);
        panel.Margin = new(20, 16, 0, 0);
        return panel;
    }

    private async Task LoginGitHubAsync()
    {
        if (loginInProgress || githubSession is not null || localOperation || currentBuild is not null) return;
        loginInProgress = true;
        using var cancel = CancellationTokenSource.CreateLinkedTokenSource(lifetime.Token);
        try
        {
            string client = github.ClientId;
            var content = new StackPanel { Margin = new(20) };
            var dialog = LauncherDialog(Tr("GitHubLogin"), content);
            if (client.Length == 0)
            {
                var input = Input("", Tr("OAuthClientId"), 100);
                content.Children.Add(FieldLabel(Tr("OAuthClientId")));
                content.Children.Add(input);
                var help = Label(Tr("OAuthClientHint"), 13, Muted);
                help.TextWrapping = TextWrapping.Wrap;
                help.Margin = new(0, 8, 0, 8);
                content.Children.Add(help);
                var next = Button(Tr("Continue"), Tr("Continue"), Raised, 8);
                next.MinHeight = 36;
                next.Click += (_, _) =>
                {
                    try { github.SaveClientId(input.Text.Trim()); dialog.DialogResult = true; }
                    catch (IOException ex) { help.Text = ex.Message; }
                };
                content.Children.Add(next);
                if (dialog.ShowDialog() != true) return;
                client = github.ClientId;
            }

            var device = await GitHubConnection.StartAsync(client, cancel.Token);
            var login = new StackPanel { Margin = new(20) };
            var auth = LauncherDialog(Tr("AuthorizeGitHub"), login);
            login.Children.Add(Label(Tr("EnterDeviceCode"), 15));
            var code = Label(device.UserCode, 28, Accent, FontWeights.SemiBold);
            code.Margin = new(0, 12, 0, 12);
            login.Children.Add(code);
            var open = Button(Tr("OpenGitHub"), Tr("OpenGitHub"), Green, 8);
            var copy = Button(Tr("CopyCode"), Tr("CopyCode"), Raised, 8);
            open.MinHeight = copy.MinHeight = 35;
            copy.Margin = new(8, 0, 0, 0);
            open.Click += (_, _) => RunShell(() => device.VerificationUrl);
            copy.Click += (_, _) =>
            {
                try { Clipboard.SetText(device.UserCode); }
                catch (System.Runtime.InteropServices.ExternalException) { copy.Content = Tr("CopyCodeFailed"); }
            };
            login.Children.Add(Row(open, copy));
            string? token = null;
            Exception? failed = null;
            auth.Loaded += async (_, _) =>
            {
                try
                {
                    token = await GitHubConnection.WaitForTokenAsync(client, device, cancel.Token);
                    if (auth.IsVisible) auth.DialogResult = true;
                }
                catch (OperationCanceledException) { }
                catch (Exception ex)
                {
                    failed = ex;
                    if (auth.IsVisible) auth.DialogResult = false;
                }
            };
            if (auth.ShowDialog() != true || token is null)
            {
                cancel.Cancel();
                if (failed is not null) Notice(failed.Message);
                return;
            }

            var account = await GitHubConnection.GetAccountAsync(token, cancel.Token);
            var names = await GitHubConnection.ListRepositoriesAsync(token, cancel.Token);
            if (names.Count == 0)
            {
                Notice(Tr("NoWritableRepo"));
                return;
            }
            var picker = new StackPanel { Margin = new(20) };
            var choose = LauncherDialog(Tr("SelectSyncRepo"), picker);
            picker.Children.Add(FieldLabel(Tr("PrivateReposFor", account.Login)));
            var list = new ListBox { ItemsSource = names, Background = Panel, Foreground = Ink, MaxHeight = 255,
                ItemContainerStyle = VersionItemStyle(), BorderThickness = new(0) };
            AutomationProperties.SetName(list, Tr("SyncRepo"));
            picker.Children.Add(Frame(list, Panel, BorderColor, 8));
            var connect = Button(Tr("Connect"), Tr("Connect"), Green, 8);
            connect.MinHeight = 36;
            connect.Margin = new(0, 10, 0, 0);
            connect.IsEnabled = false;
            list.SelectionChanged += (_, _) => connect.IsEnabled = list.SelectedItem is not null;
            connect.Click += (_, _) => choose.DialogResult = true;
            picker.Children.Add(connect);
            if (choose.ShowDialog() != true || list.SelectedItem is not string repository) return;
            var session = new GitHubSession(token, account, repository);
            await GitHubConnection.CheckRepositoryAsync(session, cancel.Token);
            github.SaveSession(session);
            githubSession = session;
            Navigate(currentPage);
            await SyncGitHubAsync(true);
        }
        catch (OperationCanceledException) { }
        catch (Exception ex) { Notice(ex.Message); }
        finally { loginInProgress = false; }
    }

    private Window LauncherDialog(string title, FrameworkElement panel) => new()
    {
        Title = title, Owner = this, WindowStartupLocation = WindowStartupLocation.CenterOwner, Width = 460,
        SizeToContent = SizeToContent.Height, ResizeMode = ResizeMode.NoResize, ShowInTaskbar = false,
        Background = BackgroundColor, Foreground = Ink, FontFamily = FontFamily, Language = Language,
        Content = panel
    };

    private void LogoutGitHub()
    {
        if (localOperation || currentBuild is not null || loginInProgress) return;
        try
        {
            github.LogOut();
            githubSession = null;
            showDeferredSyncResult = false;
            syncTimer.Stop();
            Navigate(currentPage);
        }
        catch (IOException ex) { Notice(ex.Message); }
    }

    private async Task SyncGitHubAsync(bool showResult)
    {
        if (githubSession is not { } session || localOperation || currentBuild is not null) return;
        syncTimer.Stop();
        bool showCompletion = showResult || showDeferredSyncResult;
        showDeferredSyncResult = false;
        if (storage.State.Profiles.Any(builder.GameRunning))
        {
            WaitForSave();
            return;
        }
        bool updated = false;
        syncLoadingBox.Child = LoadingSkeleton(Tr("SyncLoading"), 1);
        syncLoadingBox.Visibility = Visibility.Visible;
        try
        {
            var conflicts = await RunLocalTaskAsync<int?>(async () =>
            {
                var token = lifetime.Token;
                bool ready = await Task.Run(() =>
                    SharedSessions.PrepareForSync(paths, builder, storage.State.Profiles, storage.Users, token), token);
                if (!ready) return null;
                string key = Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(session.Repository.ToLowerInvariant())));
                string index = Path.Combine(paths.Data, "GitHub", key + ".json");
                await GitHubConnection.CheckRepositoryAsync(session, token);
                var local = await Task.Run(() => SyncArchive.Capture(paths, storage), token);
                var baseline = AtomicJson.Read<Dictionary<string, string>>(index) ?? [];
                for (int attempt = 0; attempt < 3; attempt++)
                {
                    var file = await GitHubConnection.ReadFileAsync(session, SyncArchive.RemotePath, token);
                    var remote = file.Bytes is null ? [] : SyncArchive.Unpack(file.Bytes);
                    var merged = SyncArchive.Merge(local, remote, baseline, out int conflicts);
                    SyncArchive.Parse(merged);
                    if (!SyncArchive.Matches(remote, merged) && !await GitHubConnection.WriteFileAsync(session,
                        SyncArchive.RemotePath, SyncArchive.Pack(merged), file.Sha, token)) continue;
                    updated = !SyncArchive.Matches(local, merged);
                    if (updated)
                    {
                        adoptingCloud = true;
                        try { SyncArchive.Adopt(paths, storage, local, merged); }
                        finally { adoptingCloud = false; }
                    }
                    AtomicJson.Write(index, SyncArchive.Index(merged));
                    return conflicts;
                }
                throw new IOException(Tr("RemoteChanged"));
            });
            if (conflicts is null)
            {
                if (!closeRequested) WaitForSave();
                return;
            }
            if (updated) RefreshPage(currentPage);
            if (showCompletion || conflicts > 0)
                Notice(conflicts == 0 ? Tr("SyncComplete") : Tr("SyncConflicts", conflicts));
        }
        catch (OperationCanceledException) when (lifetime.IsCancellationRequested) { }
        catch (SharedSessions.RecoveryException ex)
        {
            string log = SharedSessions.ErrorLog(paths, ex.UserId);
            Notice(Tr("SyncFailed", ex.Message), File.Exists(log) ? ActionButton(Tr("ShareLog"), () => RunShell(() => log)) : null);
        }
        catch (Exception ex) { Notice(Tr("SyncFailed", ex.Message)); }
        finally { syncLoadingBox.Visibility = Visibility.Collapsed; }

        void WaitForSave()
        {
            showDeferredSyncResult = showCompletion;
            syncTimer.Start();
            if (showResult) Notice(Tr("FinishBeforeSync"));
        }
    }
}
