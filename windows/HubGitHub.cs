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

internal sealed partial class HubWindow
{
    private readonly GitHubConnection github;
    private GitHubSession? githubSession;
    private readonly DispatcherTimer syncTimer = new() { Interval = TimeSpan.FromSeconds(2) };
    private bool loginInProgress;
    private bool adoptingCloud;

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
            var login = ButtonWithIcon("user", "GitHub 로그인", Panel, Ink, 8);
            login.Height = 40;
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
            var dialog = GitHubDialog("GitHub 로그인", content);
            if (client.Length == 0)
            {
                var input = Input("", "GitHub OAuth Client ID", 100);
                content.Children.Add(FieldLabel("GitHub OAuth Client ID"));
                content.Children.Add(input);
                var help = Label("Device Flow를 켠 OAuth App의 Client ID를 입력해 주세요.", 13, Muted);
                help.TextWrapping = TextWrapping.Wrap;
                help.Margin = new(0, 8, 0, 8);
                content.Children.Add(help);
                var next = Button("계속", "계속", Raised, 8);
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
            var auth = GitHubDialog("GitHub에서 인증", login);
            login.Children.Add(Label("브라우저에서 아래 코드를 입력해 주세요.", 15));
            var code = Label(device.UserCode, 28, Accent, FontWeights.SemiBold);
            code.Margin = new(0, 12, 0, 12);
            login.Children.Add(code);
            var open = Button("GitHub 열기", "GitHub 열기", Green, 8);
            var copy = Button("코드 복사", "코드 복사", Raised, 8);
            open.MinHeight = copy.MinHeight = 35;
            copy.Margin = new(8, 0, 0, 0);
            open.Click += (_, _) => RunShell(() => device.VerificationUrl);
            copy.Click += (_, _) =>
            {
                try { Clipboard.SetText(device.UserCode); }
                catch (System.Runtime.InteropServices.ExternalException) { copy.Content = "복사 실패"; }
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
                Notice("쓰기가 가능한 비공개 GitHub 저장소가 없습니다.");
                return;
            }
            var picker = new StackPanel { Margin = new(20) };
            var choose = GitHubDialog("동기화 저장소 선택", picker);
            picker.Children.Add(FieldLabel($"{account.Login}의 비공개 저장소"));
            var list = new ListBox { ItemsSource = names, Background = Panel, Foreground = Ink, MaxHeight = 255,
                ItemContainerStyle = VersionItemStyle(), BorderThickness = new(0) };
            AutomationProperties.SetName(list, "동기화 저장소");
            picker.Children.Add(Frame(list, Panel, BorderColor, 8));
            var connect = Button("연결", "연결", Green, 8);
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

    private Window GitHubDialog(string title, FrameworkElement panel) => new()
    {
        Title = title, Owner = this, WindowStartupLocation = WindowStartupLocation.CenterOwner, Width = 460,
        SizeToContent = SizeToContent.Height, ResizeMode = ResizeMode.NoResize, ShowInTaskbar = false,
        Background = BackgroundColor, Foreground = Ink, FontFamily = FontFamily,
        Content = panel
    };

    private void LogoutGitHub()
    {
        if (localOperation || currentBuild is not null || loginInProgress) return;
        try
        {
            github.LogOut();
            githubSession = null;
            syncTimer.Stop();
            Navigate(currentPage);
        }
        catch (IOException ex) { Notice(ex.Message); }
    }

    private async Task SyncGitHubAsync(bool showResult)
    {
        if (githubSession is not { } session || localOperation || currentBuild is not null) return;
        if (storage.State.Profiles.Any(builder.ProfileRunning) || storage.Users.Any(user => SharedSessions.UserPending(paths, user.Id)))
        {
            if (showResult) Notice("게임이나 공유 저장이 끝난 뒤 동기화해 주세요.");
            return;
        }
        bool updated = false;
        try
        {
            var conflicts = await RunLocalTaskAsync(async () =>
            {
                var token = lifetime.Token;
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
                throw new IOException("다른 기기에서 저장 데이터가 바뀌었습니다. 잠시 후 다시 동기화해 주세요.");
            });
            if (updated) Navigate(currentPage);
            if (showResult || conflicts > 0)
                Notice(conflicts == 0 ? "GitHub 데이터 동기화가 끝났습니다." : $"동기화 충돌 {conflicts}개에 이 기기의 변경을 적용했습니다.");
        }
        catch (OperationCanceledException) when (lifetime.IsCancellationRequested) { }
        catch (Exception ex) { Notice($"GitHub 동기화 실패 · {ex.Message}"); }
    }
}
