using Microsoft.Win32;
using System.Diagnostics;
using System.IO;
using System.Reflection;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Data;
using System.Windows.Documents;
using System.Windows.Input;
using System.Windows.Markup;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Media.Effects;
using System.Windows.Media.Imaging;
using System.Windows.Shell;

namespace Hub;

using static Hub.HubText;

internal sealed partial class HubWindow : Window
{
    private static readonly Brush BackgroundColor = Art.Brush("#11141A");
    private static readonly Brush Rail = Art.Brush("#161A21");
    private static readonly Brush Panel = Art.Brush("#1C212A");
    private static readonly Brush Raised = Art.Brush("#262C37");
    private static readonly Brush BorderColor = Art.Brush("#343C49");
    private static readonly Brush Ink = Art.Brush("#F2F4F7");
    private static readonly Brush Muted = Art.Brush("#A9B3C1");
    private static readonly Brush Accent = Art.Brush("#F1C676");
    private static readonly Brush Green = Art.Brush("#CBEE9C");
    private static readonly Brush GreenInk = Art.Brush("#222D18");
    private static readonly Brush Danger = Art.Brush("#FFAAA7");
    private static readonly Brush Transparent = Brushes.Transparent;
    private static readonly BitmapImage Logo = Art.Load("logo.png");
    private static readonly BitmapImage LauncherIcon = Art.Load("launcher-icon.png");
    private static readonly BitmapImage DefaultImage = Art.Load("icon.png");
    private readonly HubPaths paths;
    private readonly HubStorage storage;
    private readonly SourceBuilder builder;
    private readonly ReleaseCatalog catalog;
    private readonly Grid content = new() { ClipToBounds = true };
    private readonly Dictionary<Page, Button> tabs = [];
    private readonly Border statusBox;
    private readonly Border syncLoadingBox;
    private readonly StackPanel statusControls = new() { Orientation = Orientation.Horizontal };
    private readonly TextBlock statusText = Label("", 13);
    private readonly ProgressBar buildProgress = new() { Height = 4, Margin = new(0, 8, 0, 0),
        Foreground = Green, Background = BorderColor, Minimum = 0, Maximum = 100 };
    private readonly CancellationTokenSource lifetime = new();
    private CancellationTokenSource? currentBuild;
    private Profile? launching;
    private Page currentPage;
    private bool closeRequested;
    private bool localOperation;
    private bool editing;
    private Task? catalogRequest;
    private event Action? LanguageChanged;
    private event Action? OperationChanged;
    private bool OperationInProgress => currentBuild is not null || localOperation;

    private enum Page { Home, Profiles, Users, Settings }

    public HubWindow(HubPaths paths, bool checkUpdates = true)
    {
        this.paths = paths;
        storage = new(paths);
        catalog = new(paths.Catalog);
        builder = new(paths);
        github = new(paths);
        Title = LauncherUpdate.Version > 0 ? $"{AppName} v{LauncherUpdate.Version}" : AppName;
        Icon = LauncherIcon;
        Width = 1110;
        Height = 740;
        WindowStartupLocation = WindowStartupLocation.CenterScreen;
        WindowStyle = WindowStyle.None;
        ResizeMode = ResizeMode.CanResize;
        Background = BackgroundColor;
        Language = XmlLanguage.GetLanguage(HubText.Current.Code);
        FontFamily = new("Global User Interface");
        Resources.MergedDictionaries.Add(new()
        {
            Source = new Uri("ScrollBars.xaml", UriKind.Relative)
        });
        UseLayoutRounding = true;
        SnapsToDevicePixels = true;
        SetValue(TextOptions.TextFormattingModeProperty, TextFormattingMode.Display);
        WindowChrome.SetWindowChrome(this, new WindowChrome
        {
            CaptionHeight = 43, ResizeBorderThickness = new(7), GlassFrameThickness = new(0),
            CornerRadius = new(14), UseAeroCaptionButtons = false
        });

        var shell = new Grid { Background = BackgroundColor };
        shell.RowDefinitions.Add(new() { Height = new(44) });
        shell.RowDefinitions.Add(new());
        shell.ColumnDefinitions.Add(new() { Width = new(64) });
        shell.ColumnDefinitions.Add(new());
        var title = TitleBar();
        Grid.SetColumnSpan(title, 2);
        shell.Children.Add(title);
        var rail = Sidebar();
        Grid.SetRow(rail, 1);
        shell.Children.Add(rail);

        var screen = new Grid();
        screen.Children.Add(content);

        var notices = new StackPanel
        {
            HorizontalAlignment = HorizontalAlignment.Right,
            VerticalAlignment = VerticalAlignment.Bottom,
            MaxWidth = 440,
            Margin = new(14)
        };
        var shadow = new DropShadowEffect { BlurRadius = 22, ShadowDepth = 3, Direction = 270, Opacity = .45 };
        shadow.Freeze();
        syncLoadingBox = Frame(LoadingSkeleton(Tr("SyncLoading"), 1), Panel, BorderColor, 10);
        syncLoadingBox.Padding = new(12, 8, 12, 8);
        syncLoadingBox.Margin = new(0, 0, 0, 8);
        syncLoadingBox.Visibility = Visibility.Collapsed;
        syncLoadingBox.IsHitTestVisible = false;
        syncLoadingBox.Effect = shadow;
        notices.Children.Add(syncLoadingBox);
        statusBox = Frame(StatusBar(), Panel, BorderColor, 10);
        statusBox.Visibility = Visibility.Collapsed;
        statusBox.Effect = shadow;
        notices.Children.Add(statusBox);
        screen.Children.Add(notices);

        Grid.SetRow(screen, 1);
        Grid.SetColumn(screen, 1);
        shell.Children.Add(screen);
        var startup = new StartupScreen();
        var root = new Grid { Background = Brushes.Black };
        shell.Visibility = Visibility.Collapsed;
        root.Children.Add(shell);
        root.Children.Add(startup);
        Content = root;
        WireGitHub();
        Loaded += Start;

        async void Start(object sender, RoutedEventArgs args)
        {
            Loaded -= Start;
            var visible = Task.Delay(650, lifetime.Token);
            try
            {
                await System.Windows.Threading.Dispatcher.Yield(System.Windows.Threading.DispatcherPriority.Background);
                if (!lifetime.IsCancellationRequested && checkUpdates && LauncherUpdate.Version > 0)
                    await CheckReleaseAsync(startup: startup, reveal: Reveal);
                await Reveal();
            }
            catch (OperationCanceledException) when (lifetime.IsCancellationRequested) { }

            async Task Reveal()
            {
                await visible;
                if (lifetime.IsCancellationRequested || shell.Visibility == Visibility.Visible) return;
                Navigate(Page.Home);
                root.Children.Remove(startup);
                shell.Visibility = Visibility.Visible;
                _ = SyncGitHubAsync(false);
            }
        }
        Closing += (_, e) =>
        {
            if (currentBuild is null && !localOperation) return;
            e.Cancel = true;
            closeRequested = true;
            currentBuild?.Cancel();
        };
        Closed += (_, _) => { lifetime.Cancel(); currentBuild?.Cancel(); };
    }

    private UIElement TitleBar()
    {
        var bar = new DockPanel { Background = Rail, LastChildFill = true };
        var controls = new StackPanel { Orientation = Orientation.Horizontal };
        var minimize = Button(IconShape("minimize", 15), Tr("Minimize"), Transparent, 6);
        var maximize = Button(IconShape("maximize", 15), Tr("Maximize"), Transparent, 6);
        var close = Button(IconShape("close", 15), Tr("Close"), Transparent, 6, Art.Brush("#A73B40"));
        foreach (var button in new[] { minimize, maximize, close })
        {
            button.Width = 47;
            button.Padding = new(0);
            button.BorderThickness = new(0);
            button.Focusable = false;
            WindowChrome.SetIsHitTestVisibleInChrome(button, true);
            controls.Children.Add(button);
        }
        minimize.Click += (_, _) => WindowState = WindowState.Minimized;
        maximize.Click += (_, _) => WindowState = WindowState == WindowState.Maximized ? WindowState.Normal : WindowState.Maximized;
        StateChanged += (_, _) =>
        {
            maximize.Content = IconShape(WindowState == WindowState.Maximized ? "restore" : "maximize", 15);
            NameCaptionButtons();
        };
        LanguageChanged += NameCaptionButtons;
        NameCaptionButtons();
        close.Click += (_, _) => Close();
        DockPanel.SetDock(controls, Dock.Right);
        bar.Children.Add(controls);
        var brand = Row(new Image { Source = LauncherIcon, Width = 19, Height = 19, Margin = new(17, 0, 9, 0) },
            Label(Title, 13, Ink, FontWeights.SemiBold));
        brand.VerticalAlignment = VerticalAlignment.Center;
        bar.Children.Add(brand);
        return Frame(bar, Rail, BorderColor, 0, new Thickness(0, 0, 0, 1));

        void NameCaptionButtons()
        {
            AutomationProperties.SetName(minimize, Tr("Minimize"));
            AutomationProperties.SetName(maximize, Tr(WindowState == WindowState.Maximized ? "Restore" : "Maximize"));
            AutomationProperties.SetName(close, Tr("Close"));
        }
    }

    private UIElement Sidebar()
    {
        var rail = new DockPanel { LastChildFill = false, Background = Rail, Margin = new(0, 10, 0, 10) };
        AddTab(Page.Home, "Home", "home", Dock.Top);
        AddTab(Page.Profiles, "Profiles", "profiles", Dock.Top);
        AddTab(Page.Users, "Users", "user", Dock.Top);
        AddTab(Page.Settings, "Settings", "settings", Dock.Bottom);
        return Frame(rail, Rail, BorderColor, 0, new Thickness(0, 0, 1, 0));

        void AddTab(Page page, string nameKey, string glyph, Dock dock)
        {
            var tab = Button(IconShape(glyph, 23), Tr(nameKey), Transparent, 8, animate: true);
            tab.Height = 46;
            tab.Padding = new(0);
            tab.Margin = new(8, 2, 8, 4);
            tab.ToolTip = Tr(nameKey);
            LanguageChanged += () =>
            {
                tab.ToolTip = Tr(nameKey);
                AutomationProperties.SetName(tab, (string)tab.ToolTip);
            };
            DockPanel.SetDock(tab, dock);
            tab.Click += (_, _) => Navigate(page);
            tabs.Add(page, tab);
            rail.Children.Add(tab);
        }
    }

    private void Navigate(Page page)
    {
        currentPage = page;
        foreach (var (key, button) in tabs)
        {
            button.Background = key == page ? Raised : Transparent;
            button.BorderBrush = key == page ? Accent : Transparent;
            button.BorderThickness = new(key == page ? 1 : 0);
        }
        Replace(page switch
        {
            Page.Home => Home(), Page.Profiles => Profiles(), Page.Users => UsersPage(), _ => Settings()
        });
    }

    private void Replace(UIElement view, bool editor = false)
    {
        editing = editor;
        content.Children.Clear();
        content.Children.Add(view);
    }

    private void RefreshPage(Page page)
    {
        if (currentPage == page && !editing) Navigate(page);
    }

    private Action GuardOperation(Button button, Func<bool>? available = null)
    {
        void Refresh() => button.IsEnabled = !OperationInProgress && (available?.Invoke() ?? true);
        button.Loaded += (_, _) =>
        {
            OperationChanged += Refresh;
            Refresh();
        };
        button.Unloaded += (_, _) => OperationChanged -= Refresh;
        Refresh();
        return Refresh;
    }

    private void SetBuild(CancellationTokenSource? build)
    {
        currentBuild = build;
        OperationChanged?.Invoke();
    }

    private UIElement Home()
    {
        var home = new Grid { Background = BackgroundColor };
        home.Children.Add(new FlyingMenu(storage.State.AnimatedMenu && SystemParameters.ClientAreaAnimation));
        var center = new StackPanel
        {
            MaxWidth = 446, VerticalAlignment = VerticalAlignment.Top,
            HorizontalAlignment = HorizontalAlignment.Stretch, Margin = new(18, 103, 18, 18)
        };
        home.SizeChanged += (_, e) =>
            center.Margin = new(18, Math.Clamp((e.NewSize.Height - 245) / 2, 16, 103), 18, 18);
        var logo = new Image { Source = Logo, Stretch = Stretch.Uniform, Margin = new(0, 0, 0, 24) };
        RenderOptions.SetBitmapScalingMode(logo, BitmapScalingMode.HighQuality);
        AutomationProperties.SetName(logo, "Mindustry");
        center.Children.Add(logo);
        var last = storage.State.Profiles.FirstOrDefault(p => p.Id == storage.State.LastPlayed);
        var text = new StackPanel { HorizontalAlignment = HorizontalAlignment.Center };
        var primary = Row(IconShape("play", 21), Label(Tr("ContinueGame"), 23, Ink, FontWeights.SemiBold));
        ((FrameworkElement)primary.Children[0]).Margin = new(0, 0, 10, 0);
        primary.HorizontalAlignment = HorizontalAlignment.Center;
        text.Children.Add(primary);
        var lastName = Label(last is null ? Tr("NoLastProfile") : $"{last.Name}  ·  {last.Tag}", 13, Ink);
        lastName.HorizontalAlignment = HorizontalAlignment.Center;
        lastName.TextTrimming = TextTrimming.CharacterEllipsis;
        lastName.MaxWidth = 382;
        lastName.Margin = new(0, 4, 0, 0);
        text.Children.Add(lastName);
        var play = Button(text, Tr("ContinueGame"), Art.Brush("#80000000"), 13, Art.Brush("#B51F222B"));
        play.MinHeight = 82;
        play.Padding = new(13, 8, 13, 8);
        play.BorderBrush = Art.Brush("#66E8E4D8");
        GuardOperation(play, () => last is not null);
        if (last is not null) play.Click += async (_, _) => await PlayAsync(last);
        center.Children.Add(play);
        home.Children.Add(VerticalScroll(center));
        home.Children.Add(HomeGitHub());
        return home;
    }

    private UIElement Profiles()
    {
        var page = PageStack(Tr("Profiles"), out var body);
        var wrap = new WrapPanel { Orientation = Orientation.Horizontal };
        foreach (var profile in storage.State.Profiles) wrap.Children.Add(ProfileCard(profile));
        wrap.Children.Add(NewCard());
        body.Children.Add(wrap);
        return page;
    }

    private UIElement ProfileCard(Profile profile)
    {
        Grid card = CardGrid();
        var picture = new Grid { Background = ProfileBackdrop(), ClipToBounds = true };
        bool custom = profile.ImageFile is not null;
        ImageSource source = DefaultImage;
        if (custom)
        {
            try { source = ReadImage(paths.Image(profile), 580); }
            catch (IOException) { custom = false; }
            catch (FileFormatException) { custom = false; }
            catch (NotSupportedException) { custom = false; }
        }
        var image = new Image { Source = source, Stretch = custom ? Stretch.UniformToFill : Stretch.Uniform,
            Width = custom ? double.NaN : 99, Height = custom ? double.NaN : 99 };
        if (!custom) image.Margin = new(0, 0, 0, 31);
        picture.Children.Add(image);
        var name = new StackPanel { VerticalAlignment = VerticalAlignment.Bottom, Margin = new(12, 0, 12, 11) };
        var title = Label(profile.Name, 17, Ink, FontWeights.SemiBold);
        title.TextTrimming = TextTrimming.CharacterEllipsis;
        name.Children.Add(title);
        var version = Label(profile.Tag, 12, Muted, FontWeights.Medium);
        version.Margin = new(0, 2, 0, 0);
        name.Children.Add(version);
        picture.Children.Add(new Border { Height = 88, VerticalAlignment = VerticalAlignment.Bottom,
            Background = new LinearGradientBrush(Colors.Transparent, Color.FromArgb(227, 10, 12, 16), 90) });
        picture.Children.Add(name);
        picture.ToolTip = string.IsNullOrWhiteSpace(profile.Description)
            ? $"{profile.Name} · {profile.Tag}" : profile.Description;
        card.Children.Add(picture);

        var controls = new Grid { Margin = new(8) };
        controls.ColumnDefinitions.Add(new() { Width = new(3, GridUnitType.Star) });
        controls.ColumnDefinitions.Add(new() { Width = new(1, GridUnitType.Star) });
        var play = ButtonWithIcon("play", Tr("Play"), Green, GreenInk, 7);
        AutomationProperties.SetName(play, Tr("PlayNamed", profile.Name));
        play.Margin = new(0, 0, 5, 0);
        play.BorderThickness = new(0);
        GuardOperation(play);
        play.Click += async (_, _) => await PlayAsync(profile);
        controls.Children.Add(play);
        var edit = Button(IconShape("settings", 17), Tr("NamedProfileSettings", profile.Name), Raised, 7);
        edit.Padding = new(0);
        edit.ToolTip = Tr("ProfileSettings");
        edit.Click += (_, _) => EditProfile(profile);
        Grid.SetColumn(edit, 1);
        controls.Children.Add(edit);
        Grid.SetRow(controls, 1);
        card.Children.Add(controls);
        return CardFrame(card);
    }

    private UIElement NewCard()
    {
        var card = CardGrid();
        var plus = new Grid { Background = ProfileBackdrop() };
        var button = Button(IconShape("plus", 36, Accent), Tr("NewProfileImageArea"), Transparent, 0);
        button.BorderThickness = new(0);
        button.Focusable = false;
        button.Click += (_, _) => EditProfile(null);
        plus.Children.Add(button);
        card.Children.Add(plus);
        var create = ButtonWithIcon("plus", Tr("NewProfile"), Raised, Ink, 7);
        create.Margin = new(8);
        create.Click += (_, _) => EditProfile(null);
        Grid.SetRow(create, 1);
        card.Children.Add(create);
        return CardFrame(card);
    }

    private static Grid CardGrid()
    {
        var grid = new Grid { ClipToBounds = true };
        grid.RowDefinitions.Add(new() { Height = new(210) });
        grid.RowDefinitions.Add(new() { Height = new(58) });
        return grid;
    }

    private static UIElement CardFrame(Grid content)
    {
        var frame = Frame(content, Panel, BorderColor, 14);
        frame.Width = 212;
        frame.Margin = new(0, 0, 16, 16);
        content.SizeChanged += (_, _) =>
        {
            double w = content.ActualWidth, h = content.ActualHeight;
            if (w > 0 && h > 0) content.Clip = new RectangleGeometry(new Rect(0, 0, w, h), 13, 13);
        };
        return frame;
    }

    private void EditProfile(Profile? profile)
    {
        var page = PageStack(profile is null ? Tr("NewProfile") : Tr("ProfileSettings"), out var body, 810);
        Replace(page, editor: true);
        var form = new StackPanel();
        body.Children.Add(form);
        var image = new Image { Source = DefaultImage, Width = 85, Height = 85, Stretch = Stretch.Uniform };
        var picture = new Grid { Clip = new RectangleGeometry(new Rect(0, 0, 132, 132), 10, 10) };
        picture.Children.Add(image);
        var badge = Frame(IconShape("plus", 13), Raised, BorderColor, 6);
        badge.Width = 24;
        badge.Height = 24;
        badge.Margin = new(0, 0, 6, 6);
        badge.HorizontalAlignment = HorizontalAlignment.Right;
        badge.VerticalAlignment = VerticalAlignment.Bottom;
        picture.Children.Add(badge);
        var pick = Button(picture, Tr("PickProfileImage"), ProfileBackdrop(), 10);
        pick.ToolTip = Tr("PickProfileImage");
        pick.Width = pick.Height = 134;
        pick.Padding = new(0);
        pick.HorizontalAlignment = HorizontalAlignment.Left;
        var reset = Button(Tr("DefaultImage"), Tr("DefaultImage"), Transparent, 7);
        reset.Margin = new(10, 0, 0, 0);
        reset.VerticalAlignment = VerticalAlignment.Bottom;
        reset.MinHeight = 36;
        var images = new WrapPanel();
        images.Children.Add(pick);
        images.Children.Add(reset);
        form.Children.Add(images);

        BitmapSource? chosen = null;
        bool useDefault = profile?.ImageFile is null;
        if (!useDefault)
        {
            try { SetImage(ReadImage(paths.Image(profile!), 1024)); }
            catch (Exception ex) when (ex is IOException or NotSupportedException or FileFormatException)
            { useDefault = true; }
        }
        reset.IsEnabled = !useDefault;
        var validation = Label("", 13, Danger);
        validation.TextWrapping = TextWrapping.Wrap;
        pick.Click += (_, _) =>
        {
            var dialog = new OpenFileDialog { Title = Tr("PickProfileImage"),
                Filter = $"{Tr("ImageFiles")}|*.png;*.jpg;*.jpeg;*.bmp;*.gif;*.tif;*.tiff|{Tr("AllFiles")}|*.*" };
            if (dialog.ShowDialog(this) != true) return;
            try
            {
                chosen = ReadImage(dialog.FileName, 1024);
                SetImage(chosen);
                validation.Text = "";
                useDefault = false;
                reset.IsEnabled = true;
            }
            catch (Exception ex) when (ex is IOException or NotSupportedException or FileFormatException or ArgumentException)
            { validation.Text = Tr("ImageReadFailed"); }
        };
        reset.Click += (_, _) =>
        {
            useDefault = true;
            chosen = null;
            image.Source = DefaultImage;
            image.Width = image.Height = 85;
            image.Stretch = Stretch.Uniform;
            reset.IsEnabled = false;
        };
        void SetImage(BitmapSource bitmap)
        {
            image.Width = image.Height = 132;
            image.Stretch = Stretch.UniformToFill;
            image.Source = bitmap;
        }

        var name = Input(profile?.Name ?? "", Tr("Name"), 60);
        var description = Input(profile?.Description ?? "", Tr("Description"), 500);
        IReadOnlyList<Release> all = catalog.All;
        var selected = all.FirstOrDefault(x => x.Tag == profile?.Tag) ??
            (profile is null ? all.FirstOrDefault() : new Release(profile.Tag, profile.Tag, default, false));
        if (selected is not null && all.All(x => x.Tag != selected.Tag))
            all = all.Append(selected).ToArray();
        var userPicker = new ProfileUserPicker(this, page, profile?.UserId);
        userPicker.ShowFamily(selected?.Group);
        var nameField = new StackPanel();
        nameField.Children.Add(FieldLabel(Tr("NameRequired")));
        nameField.Children.Add(name);
        var userField = new StackPanel();
        userField.Children.Add(FieldLabel(Tr("UserOptional")));
        userField.Children.Add(userPicker.View);
        form.Children.Add(ResponsiveColumns(nameField, userField, new(1, GridUnitType.Star)));
        AddField(Tr("DescriptionOptional"), description);
        form.Children.Add(FieldLabel(Tr("VersionRequired")));
        var groups = new WrapPanel { Margin = new(0, 0, 0, 8) };
        form.Children.Add(groups);
        var versionControls = new StackPanel();
        form.Children.Add(versionControls);
        var versionLoading = LoadingSkeleton(Tr("FetchingReleases"), 3);
        versionLoading.Visibility = profile is null ? Visibility.Visible : Visibility.Collapsed;
        form.Children.Add(versionLoading);
        bool optimizeProfile = profile?.Optimized ?? true;
        string vanillaName = Tr("VanillaEdition"), modifiedName = Tr("LauncherEdition");
        var vanilla = Button(vanillaName, vanillaName, Panel, 8, animate: true);
        var modified = Button(modifiedName, modifiedName, Panel, 8, animate: true);
        vanilla.MinHeight = modified.MinHeight = 40;
        vanilla.Margin = new(0, 0, 8, 0);
        var editions = new UniformGrid { Columns = 2, Margin = new(0, 0, 0, 5) };
        editions.Children.Add(vanilla);
        editions.Children.Add(modified);
        var editionLabel = FieldLabel(Tr("GameEdition"));
        editionLabel.Margin = new(0, 12, 0, 5);
        form.Children.Add(editionLabel);
        form.Children.Add(editions);
        var editionUnavailable = Label(Tr("PerformanceUnavailable"), 12, Muted);
        editionUnavailable.TextWrapping = TextWrapping.Wrap;
        form.Children.Add(editionUnavailable);
        vanilla.Click += (_, _) => { optimizeProfile = false; DrawEdition(); };
        modified.Click += (_, _) => { optimizeProfile = true; DrawEdition(); };
        if (profile is null) groups.Visibility = versionControls.Visibility = Visibility.Collapsed;

        var drop = Button("", Tr("ChooseRelease"), Panel, 8);
        drop.HorizontalContentAlignment = HorizontalAlignment.Stretch;
        drop.MinHeight = 44;
        versionControls.Children.Add(drop);
        var dropList = new ListBox
        {
            Background = Panel, Foreground = Ink, BorderBrush = BorderColor, BorderThickness = new(0),
            Padding = new(4), SelectionMode = SelectionMode.Single
        };
        ScrollViewer.SetHorizontalScrollBarVisibility(dropList, ScrollBarVisibility.Disabled);
        ScrollViewer.SetVerticalScrollBarVisibility(dropList, ScrollBarVisibility.Auto);
        dropList.ItemContainerStyle = VersionItemStyle();
        var versionName = new FrameworkElementFactory(typeof(TextBlock));
        versionName.SetBinding(TextBlock.TextProperty, new Binding(nameof(Release.Name)));
        versionName.SetValue(TextBlock.TextWrappingProperty, TextWrapping.Wrap);
        dropList.ItemTemplate = new DataTemplate { VisualTree = versionName };
        AutomationProperties.SetName(dropList, Tr("VersionList"));
        var listFrame = Frame(dropList, Panel, BorderColor, 8);
        listFrame.Margin = new(0, 4, 0, 0);
        listFrame.Visibility = Visibility.Collapsed;
        LimitInlineList(page, listFrame, 222);
        versionControls.Children.Add(listFrame);
        drop.Click += (_, _) => ToggleVersionList(listFrame.Visibility != Visibility.Visible);
        void ToggleVersionList(bool open) => ShowInlineList(page, listFrame, dropList, open);
        dropList.PreviewKeyDown += (_, e) =>
        {
            if (e.Key == Key.Escape || e.Key == Key.Enter)
            {
                ToggleVersionList(false);
                drop.Focus();
                e.Handled = true;
            }
        };
        dropList.PreviewMouseLeftButtonUp += (sender, e) =>
        {
            if (e.OriginalSource is DependencyObject child && ItemsControl.ContainerFromElement(dropList, child) is ListBoxItem)
            { ToggleVersionList(false); drop.Focus(); }
        };
        dropList.SelectionChanged += (_, _) =>
        {
            if (dropList.SelectedItem is Release choice)
            { selected = choice; DrawDropdown(); }
        };

        var groupButtons = new Dictionary<string, Button>();
        BuildTabs();
        void BuildTabs()
        {
            groups.Children.Clear();
            groupButtons.Clear();
            string[] groupNames = all.Select(release => release.Group).Distinct()
                .OrderBy(group => group switch { "Classic" => 0, "v4–v5" => 4,
                    _ => int.TryParse(group[1..], out int number) ? number : int.MaxValue }).ToArray();
            foreach (string group in groupNames)
            {
                string familyName = FamilyName(group);
                var button = Button(familyName, Tr("VersionChoice", familyName), Panel, 7);
                button.Margin = new(0, 0, 6, 4);
                button.MinWidth = 65;
                button.MinHeight = 32;
                button.Padding = new(9, 0, 9, 0);
                button.Click += (_, _) => { SetGroup(group); ToggleVersionList(true); };
                groupButtons.Add(group, button);
                groups.Children.Add(button);
            }
            if (selected is not null) SetGroup(selected.Group);
            else DrawDropdown();
        }

        void SetGroup(string group)
        {
            foreach (var (key, button) in groupButtons)
            {
                button.Background = key == group ? Raised : Panel;
                button.Foreground = key == group ? Accent : Ink;
                button.BorderBrush = key == group ? Accent : BorderColor;
            }
            var versions = all.Where(item => item.Group == group).ToList();
            if (selected?.Group != group) selected = versions.FirstOrDefault();
            dropList.ItemsSource = versions;
            dropList.SelectedItem = selected;
            DrawDropdown();
        }
        void DrawEdition()
        {
            bool supported = PerformancePatch.Supports(selected?.Tag);
            bool useModified = supported && optimizeProfile;
            modified.IsEnabled = supported;
            StyleEdition(vanilla, !useModified);
            StyleEdition(modified, useModified);
            editionUnavailable.Visibility = supported ? Visibility.Collapsed : Visibility.Visible;
        }
        void StyleEdition(Button button, bool active)
        {
            button.Background = active ? Raised : Panel;
            button.Foreground = active ? Accent : Ink;
            button.BorderBrush = active ? Accent : BorderColor;
            AutomationProperties.SetItemStatus(button, active ? Tr("Selected") : "");
        }
        void DrawDropdown()
        {
            DrawEdition();
            userPicker.ShowFamily(selected?.Group);
            var line = new DockPanel();
            var chevron = IconShape("chevron", 14, Muted);
            DockPanel.SetDock(chevron, Dock.Right);
            line.Children.Add(chevron);
            var caption = Label(selected?.Name ?? Tr("ChooseRelease"), 14, Ink);
            caption.TextTrimming = TextTrimming.CharacterEllipsis;
            line.Children.Add(caption);
            drop.Content = line;
            AutomationProperties.SetName(drop, Tr("ReleaseSelection", selected?.Name ?? Tr("NoSelection")));
        }

        validation.Margin = new(0, 8, 0, 0);
        form.Children.Add(validation);
        var connectionText = Label(Tr("InternetRequired"), 12, Muted);
        connectionText.TextWrapping = TextWrapping.Wrap;
        var retry = Button(Tr("Retry"), Tr("Retry"), Raised, 6);
        retry.MinHeight = 27;
        retry.Margin = new(8, 0, 0, 0);
        retry.Visibility = Visibility.Collapsed;
        var connection = new DockPanel();
        DockPanel.SetDock(retry, Dock.Right);
        connection.Children.Add(retry);
        connection.Children.Add(connectionText);
        connection.Margin = new(0, 7, 0, 0);
        if (profile is null) form.Children.Add(connection);
        var cancel = Button(Tr("Cancel"), Tr("Cancel"), Panel, 8);
        var save = ButtonWithIcon(profile is null ? "plus" : "check", profile is null ? Tr("Create") : Tr("Save"), Green, GreenInk, 8);
        cancel.MinWidth = save.MinWidth = 99;
        cancel.MinHeight = save.MinHeight = 41;
        save.Margin = new(8, 0, 0, 0);
        var primaryActions = new WrapPanel { HorizontalAlignment = HorizontalAlignment.Right, VerticalAlignment = VerticalAlignment.Center };
        primaryActions.Children.Add(cancel);
        primaryActions.Children.Add(save);
        cancel.Click += (_, _) => Navigate(Page.Profiles);
        bool ready = profile is not null;
        var refreshSave = GuardOperation(save, () => ready);
        bool loading = false;
        retry.Click += async (_, _) => await LoadLiveCatalog();
        if (profile is null) page.Loaded += async (_, _) => await LoadLiveCatalog();

        async Task LoadLiveCatalog()
        {
            if (loading) return;
            loading = true;
            ready = false;
            refreshSave();
            retry.Visibility = Visibility.Collapsed;
            connectionText.Visibility = Visibility.Collapsed;
            versionLoading.Visibility = Visibility.Visible;
            try
            {
                await RequestCatalogAsync();
                if (!page.IsLoaded) return;
                all = catalog.All;
                selected = all.FirstOrDefault(item => item.Tag == selected?.Tag) ?? all.FirstOrDefault();
                BuildTabs();
                groups.Visibility = versionControls.Visibility = Visibility.Visible;
                ready = true;
                refreshSave();
                connectionText.Text = Tr("InternetRequired");
            }
            catch (Exception) when (!lifetime.IsCancellationRequested)
            {
                if (!page.IsLoaded) return;
                connectionText.Text = Tr("ReleaseFetchFailed");
                retry.Visibility = Visibility.Visible;
            }
            catch (OperationCanceledException) { }
            finally
            {
                loading = false;
                versionLoading.Visibility = Visibility.Collapsed;
                connectionText.Visibility = Visibility.Visible;
            }
        }

        save.Click += async (_, _) =>
        {
            if (!ready || OperationInProgress) return;
            string trimmed = name.Text.Trim();
            if (trimmed.Length == 0) { validation.Text = Tr("EnterProfileName"); name.Focus(); return; }
            if (selected is null) { validation.Text = Tr("SelectVersion"); return; }
            if (profile is not null && storage.State.Profiles.FirstOrDefault(item => item.Id == profile.Id) != profile)
            {
                validation.Text = Tr("ProfileChangedDuringEdit");
                return;
            }
            var id = profile?.Id ?? Guid.NewGuid();
            var release = selected;
            var original = profile;
            var submittedImage = chosen;
            bool submittedDefault = useDefault;
            string? file = submittedDefault ? null : original?.ImageFile;
            var next = new Profile(id, trimmed, description.Text.Trim(), release.Tag, file, userPicker.Selected,
                PerformancePatch.Supports(release.Tag) && optimizeProfile);
            if (profile is not null && (next.Tag != profile.Tag || next.UserId != profile.UserId ||
                next.Optimized != profile.Optimized) && builder.ProfileRunning(profile))
            {
                validation.Text = Tr("ProfileInUse");
                return;
            }
            using var cancelSource = CancellationTokenSource.CreateLinkedTokenSource(lifetime.Token);
            int? buildStep = null;
            Button? cancelButton = null;
            bool saved = false;
            bool keepEditing = false;
            try
            {
                bool steam = SteamConnection.UseFor(paths, next);
                bool needsFiles = builder.FindBuild(next, steam) is not { } existing
                    || SourceBuilder.HashFile(Path.Combine(paths.BuildDirectory(next, steam), "Mindustry.jar")) != existing.JarHash;
                if (needsFiles)
                {
                    if (builder.ProfileRunning(next))
                    { validation.Text = Tr("CloseGameToRebuild"); return; }
                    SetBuild(cancelSource);
                    if (original is null) form.IsEnabled = false;
                    validation.Text = "";
                    buildStep = 2;
                    cancelButton = ActionButton(Tr("Cancel"), () => cancelSource.Cancel());
                    Notice(Tr("SourceBuildPreparing", release.Tag), cancelButton, buildStep);
                    var progress = new Progress<BuildProgress>(step =>
                    {
                        if (currentBuild != cancelSource) return;
                        buildStep = step.Percent;
                        Notice(Tr("BuildStep", release.Tag, step.Message), cancelButton, buildStep);
                    });
                    if (builder.FindBuild(next, steam) is not null) builder.RemoveBuild(next, steam);
                    await Task.Run(() => builder.BuildAsync(next, release, progress, cancelSource.Token, steam), cancelSource.Token);
                    cancelSource.Token.ThrowIfCancellationRequested();
                }
                if (submittedImage is not null)
                {
                    file = $"image-{Guid.NewGuid():N}.png";
                    Directory.CreateDirectory(paths.ProfileDirectory(id));
                    var encoder = new PngBitmapEncoder();
                    encoder.Frames.Add(BitmapFrame.Create(submittedImage));
                    using var stream = File.Create(Path.Combine(paths.ProfileDirectory(id), file));
                    encoder.Save(stream);
                }
                var committed = next with { ImageFile = file };
                storage.SaveProfile(committed, release.Group);
                saved = true;
                if (original?.ImageFile is not null && original.ImageFile != file)
                    TryDeleteImage(paths.Image(original));
                if (original is not null)
                {
                    bool sameImage = ReferenceEquals(chosen, submittedImage) && useDefault == submittedDefault;
                    keepEditing = !sameImage || name.Text.Trim() != next.Name ||
                        description.Text.Trim() != next.Description || selected?.Tag != next.Tag ||
                        userPicker.Selected != next.UserId ||
                        (PerformancePatch.Supports(selected?.Tag) && optimizeProfile) != next.Optimized;
                    profile = committed;
                    if (sameImage) chosen = null;
                }
                Notice(original is null ? Tr("ProfileCreated", next.Name) : Tr("ProfileSaved", next.Name));
            }
            catch (OperationCanceledException) { Notice(Tr("PreparationCancelled", release.Tag)); }
            catch (Exception ex)
            {
                if (file is not null && file != original?.ImageFile)
                    TryDeleteImage(Path.Combine(paths.ProfileDirectory(id), file));
                validation.Text = Tr("ProfileSaveFailed", ex.Message);
                string log = paths.BuildLog(release.Tag);
                Notice(validation.Text, buildStep is not null && File.Exists(log)
                    ? ActionButton(Tr("BuildLog"), () => RunShell(() => log)) : null);
            }
            finally
            {
                if (currentBuild == cancelSource) SetBuild(null);
                form.IsEnabled = true;
                if (!saved && original is null)
                {
                    try
                    {
                        string directory = paths.ProfileDirectory(id);
                        if (Directory.Exists(directory)) Directory.Delete(directory, true);
                    }
                    catch (IOException) { }
                    catch (UnauthorizedAccessException) { }
                }
                if (closeRequested) Close();
                else if (saved && content.Children.Contains(page) && !keepEditing) Navigate(Page.Profiles);
                else if (saved) RefreshPage(Page.Profiles);
            }
        };
        FrameworkElement actions = primaryActions;
        if (profile is not null)
        {
            var remove = Button(Label(Tr("DeleteProfile"), 13, Danger), Tr("DeleteProfile"), Transparent, 7);
            remove.MinHeight = 40;
            GuardOperation(remove);
            remove.Click += (_, _) => DeleteProfile(profile, validation);
            var directory = ButtonWithIcon("folder", Tr("SaveFolder"), Panel, Ink, 7);
            directory.MinHeight = 40;
            directory.Margin = new(6, 0, 0, 4);
            directory.Click += (_, _) => RunShell(() => Directory.CreateDirectory(builder.GameDirectory(profile)).FullName);
            var secondaryActions = new WrapPanel();
            secondaryActions.Children.Add(remove);
            secondaryActions.Children.Add(directory);
            actions = ResponsiveColumns(secondaryActions, primaryActions, GridLength.Auto);
        }
        actions.Margin = new(0, 10, 0, 12);
        form.Children.Add(actions);

        void AddField(string label, UIElement input)
        { form.Children.Add(FieldLabel(label)); form.Children.Add(input); }
    }

    private UIElement Settings(bool focusLanguage = false)
    {
        var page = PageStack(Tr("Settings"), out var body, 810);
        var settings = new StackPanel();
        body.Children.Add(Frame(settings, Panel, BorderColor, 11));
        if (githubSession is { } session)
        {
            GuardOperation(AddSetting(Tr("GitHubAccount"), $"{session.Account.Login}  ·  {session.Repository}", Tr("Logout"), _ => LogoutGitHub()).Button);
            GuardOperation(AddSetting(Tr("GitHubSync"), Tr("SyncContents"), Tr("Sync"), async _ => await SyncGitHubAsync(true)).Button);
        }
        else
        {
            GuardOperation(AddSetting(Tr("GitHubAccount"), Tr("ConnectSyncRepo"), Tr("GitHubLogin"), async _ => await LoginGitHubAsync()).Button);
        }
        bool steamLinked = SteamConnection.IsLinked(paths);
        var (steamButton, _) = AddSetting(Tr("SteamConnection"), Tr(steamLinked ? "SteamConnected" : "SteamConnectDetail"),
            Tr(steamLinked ? "SteamDisconnect" : "SteamConnect"));
        GuardOperation(steamButton);
        steamButton.Click += async (_, _) =>
        {
            if (OperationInProgress) return;
            using var cancel = CancellationTokenSource.CreateLinkedTokenSource(lifetime.Token);
            try
            {
                bool connect = !SteamConnection.IsLinked(paths);
                if (connect && !SteamConnection.SignedIn())
                    Notice(Tr("SteamOpening"), ActionButton(Tr("Cancel"), cancel.Cancel));
                await RunLocalTaskAsync(async () =>
                {
                    if (connect) await SteamConnection.EnsureSignInAsync(cancel.Token);
                    cancel.Token.ThrowIfCancellationRequested();
                    SteamConnection.SetLinked(paths, connect);
                    return connect;
                });
                RefreshPage(Page.Settings);
                Notice(Tr(connect ? "SteamConnected" : "SteamDisconnected"));
            }
            catch (OperationCanceledException)
            {
                if (!lifetime.IsCancellationRequested) Notice(Tr("SteamConnectionCanceled"));
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or System.ComponentModel.Win32Exception)
            {
                Notice(ex.Message);
            }
        };
        if (LauncherUpdate.Version > 0)
        {
            var (check, _) = AddSetting(Tr("LauncherVersion"), Title, Tr("CheckLauncherUpdate"));
            GuardOperation(check);
            check.Click += async (_, _) => await CheckReleaseAsync(manual: true);
        }
        var languages = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
        foreach (var language in Languages)
        {
            var choice = Button(language.DisplayName, language.DisplayName, Raised, 7);
            choice.Language = XmlLanguage.GetLanguage(language.Code);
            choice.MinHeight = 35;
            choice.Margin = new(4, 0, 0, 0);
            if (language == HubText.Current)
            {
                choice.BorderBrush = choice.Foreground = Accent;
                AutomationProperties.SetItemStatus(choice, Tr("Selected"));
                if (focusLanguage) choice.Loaded += (_, _) => choice.Focus();
            }
            choice.Click += (_, _) =>
            {
                if (language == HubText.Current) return;
                try { HubText.Save(paths, language); }
                catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
                {
                    Notice(Tr("LanguageSaveFailed", ex.Message));
                    return;
                }
                Language = XmlLanguage.GetLanguage(language.Code);
                LanguageChanged?.Invoke();
                if (currentBuild is null) statusBox.Visibility = Visibility.Collapsed;
                Replace(Settings(focusLanguage: true));
            };
            languages.Children.Add(choice);
        }
        AddSettingRow(Tr("Language"), Tr("LanguageDetail"), languages);
        var animation = AddSetting(Tr("BackgroundAnimation"), Tr("BackgroundDetail"),
            storage.State.AnimatedMenu ? Tr("On") : Tr("Off"), button =>
            {
                if (OperationInProgress) return;
                try
                {
                    storage.SetAnimation(!storage.State.AnimatedMenu);
                    button.Content = storage.State.AnimatedMenu ? Tr("On") : Tr("Off");
                    AutomationProperties.SetName(button, (string)button.Content);
                }
                catch (Exception ex) { Notice(ex.Message); }
            });
        GuardOperation(animation.Button);
        var (refresh, releaseDetails) = AddSetting(Tr("GitHubReleases"), Tr("ReleaseCount", catalog.All.Count), Tr("Refresh"));
        refresh.Click += async (_, _) =>
        {
            refresh.IsEnabled = false;
            var finish = BeginSettingLoad(releaseDetails, Tr("FetchingReleases"));
            try
            {
                await RequestCatalogAsync();
                releaseDetails.Text = Tr("ReleaseCount", catalog.All.Count);
                if (currentBuild is null) Notice(Tr("ReleasesLoaded", catalog.All.Count));
            }
            catch (OperationCanceledException) when (lifetime.IsCancellationRequested) { }
            catch (Exception ex)
            {
                releaseDetails.Text = Tr("ReleaseRefreshFailed", ex.Message);
                if (currentBuild is null) Notice(releaseDetails.Text);
            }
            finally
            {
                finish();
                refresh.IsEnabled = true;
            }
        };
        AddSetting(Tr("DataFolder"), Tr("DataFolderDetail"), Tr("Open"),
            _ => RunShell(() => Directory.CreateDirectory(paths.Data).FullName));
        var (delete, helpText) = AddSetting(Tr("ClearCache"), Tr("MeasuringCache"), Tr("Delete"));
        var cache = new BuildCache(paths);
        AutomationProperties.SetName(delete, Tr("ClearCache"));
        long reclaimableBytes = 0;
        bool clearingCache = false;
        var refreshDelete = GuardOperation(delete, () => reclaimableBytes > 0 && !clearingCache);
        var measured = BeginSettingLoad(helpText, Tr("MeasuringCache"));
        page.Loaded += async (_, _) =>
        {
            try
            {
                long bytes = await Task.Run(cache.Measure);
                if (page.IsLoaded) SetCacheSize(bytes);
            }
            catch (Exception ex)
            {
                if (page.IsLoaded) helpText.Text = Tr("CacheMeasureFailed", ex.Message);
            }
            finally { measured(); }
        };
        delete.Click += async (_, _) =>
        {
            if (OperationInProgress) return;
            clearingCache = true;
            refreshDelete();
            delete.Content = Tr("ClearingCache");
            var cleared = BeginSettingLoad(helpText, Tr("ClearingCache"));
            try
            {
                var result = await RunLocalOperationAsync(cache.Delete);
                SetCacheSize(result.Remaining);
                Notice(result.FailedDirectories == 0
                    ? Tr("CacheCleared", BuildCache.FormatSize(result.Removed))
                    : Tr("CachePartlyCleared", BuildCache.FormatSize(result.Removed)));
            }
            catch (Exception ex)
            {
                helpText.Text = Tr("CacheClearFailed", ex.Message);
            }
            finally
            {
                cleared();
                delete.Content = Tr("Delete");
                clearingCache = false;
                refreshDelete();
            }
        };
        var copyright = typeof(HubWindow).Assembly.GetCustomAttribute<AssemblyCopyrightAttribute>()!.Copyright;
        var credits = Label($"{copyright} · ", 12, Muted);
        var license = new Hyperlink(new Run("GPL-3.0")) { Foreground = Accent };
        license.Click += (_, _) => ShowLicense();
        credits.Inlines.Add(license);
        credits.Inlines.Add(new Run("\nMindustry · Anuken and contributors"));
        credits.Margin = new(16, 12, 16, 0);
        credits.TextWrapping = TextWrapping.Wrap;
        body.Children.Add(credits);
        return page;

        void ShowLicense()
        {
            using var stream = typeof(HubWindow).Assembly.GetManifestResourceStream("Hub.License")!;
            using var reader = new StreamReader(stream);
            var text = new TextBox
            {
                Text = reader.ReadToEnd(), IsReadOnly = true, TextWrapping = TextWrapping.Wrap,
                VerticalScrollBarVisibility = ScrollBarVisibility.Auto, Height = 440,
                Foreground = Ink, Background = Panel, BorderBrush = BorderColor, Padding = new(12), Margin = new(16)
            };
            LauncherDialog("GNU General Public License v3.0", text).ShowDialog();
        }

        void SetCacheSize(long bytes)
        {
            helpText.Text = Tr("CacheReclaimable", BuildCache.FormatSize(bytes));
            reclaimableBytes = bytes;
            refreshDelete();
        }

        Action BeginSettingLoad(TextBlock detail, string message)
        {
            var labels = (StackPanel)detail.Parent;
            var skeleton = LoadingSkeleton(message, 1);
            detail.Visibility = Visibility.Collapsed;
            labels.Children.Add(skeleton);
            return () =>
            {
                labels.Children.Remove(skeleton);
                detail.Visibility = Visibility.Visible;
            };
        }

        (Button Button, TextBlock Help) AddSetting(string name, string description, string operation, Action<Button>? action = null)
        {
            var button = Button(operation, operation, Raised, 7);
            button.MinWidth = 105;
            button.MinHeight = 35;
            button.VerticalAlignment = VerticalAlignment.Center;
            if (action is not null) button.Click += (_, _) => action(button);
            return (button, AddSettingRow(name, description, button));
        }

        TextBlock AddSettingRow(string name, string description, FrameworkElement control)
        {
            var row = new DockPanel { Margin = new(16, 12, 16, 12) };
            DockPanel.SetDock(control, Dock.Right);
            row.Children.Add(control);
            var labels = new StackPanel { Margin = new(0, 0, 8, 0) };
            var title = Label(name, 15, Ink, FontWeights.SemiBold);
            title.TextWrapping = TextWrapping.Wrap;
            labels.Children.Add(title);
            var help = Label(description, 12, Muted);
            help.Margin = new(0, 3, 0, 0);
            help.TextWrapping = TextWrapping.Wrap;
            labels.Children.Add(help);
            row.Children.Add(labels);
            settings.Children.Add(row);
            return help;
        }
    }

    private Task<T> RunLocalOperationAsync<T>(Func<T> operation) => RunLocalTaskAsync(() => Task.Run(operation));

    private async Task<T> RunLocalTaskAsync<T>(Func<Task<T>> operation)
    {
        localOperation = true;
        OperationChanged?.Invoke();
        try { return await operation(); }
        finally
        {
            localOperation = false;
            OperationChanged?.Invoke();
            if (closeRequested) _ = Dispatcher.BeginInvoke(System.Windows.Threading.DispatcherPriority.ApplicationIdle, (Action)Close);
        }
    }

    private void DeleteProfile(Profile profile, TextBlock feedback)
    {
        if (OperationInProgress) return;
        if (launching?.Id == profile.Id || builder.ProfileRunning(profile))
        { feedback.Text = Tr("EndProfileBeforeDelete"); return; }
        if (!ConfirmDelete(Tr("DeleteProfile"), Tr("ConfirmDeleteProfile", profile.Name))) return;
        if (OperationInProgress) return;
        try { storage.DeleteProfile(profile.Id); Navigate(Page.Profiles); }
        catch (Exception ex) { feedback.Text = Tr("ProfileDeleteFailed", ex.Message); }
    }

    private bool ConfirmDelete(string title, string message)
    {
        var panel = new StackPanel { Margin = new(20) };
        var dialog = LauncherDialog(title, panel);
        var prompt = Label(message, 15);
        prompt.TextWrapping = TextWrapping.Wrap;
        panel.Children.Add(prompt);
        var cancel = Button(Tr("Cancel"), Tr("Cancel"), Raised, 8);
        cancel.IsCancel = cancel.IsDefault = true;
        var delete = Button(Tr("Delete"), Tr("Delete"), Art.Brush("#A73B40"), 8, Art.Brush("#B9464C"));
        cancel.MinHeight = delete.MinHeight = 36;
        delete.Margin = new(8, 0, 0, 0);
        delete.Click += (_, _) => dialog.DialogResult = true;
        var actions = Row(cancel, delete);
        actions.HorizontalAlignment = HorizontalAlignment.Right;
        actions.Margin = new(0, 16, 0, 0);
        panel.Children.Add(actions);
        dialog.Loaded += (_, _) => cancel.Focus();
        return dialog.ShowDialog() == true;
    }

    private Task RequestCatalogAsync() => catalogRequest is { IsCompleted: false }
        ? catalogRequest : catalogRequest = catalog.RefreshAsync(lifetime.Token);

    private async Task PlayAsync(Profile profile)
    {
        if (OperationInProgress) return;
        using (var current = builder.FindRunning(profile))
        {
            if (current is not null)
            {
                current.Refresh();
                if (current.MainWindowHandle != 0) SetForegroundWindow(current.MainWindowHandle);
                SafeSetLast(profile.Id);
                return;
            }
        }
        if (launching is not null) return;
        launching = profile;
        using var cancel = CancellationTokenSource.CreateLinkedTokenSource(lifetime.Token);
        SetBuild(cancel);
        string tag = profile.Tag;
        try
        {
            bool steam = SteamConnection.UseFor(paths, profile);
            var release = catalog.All.FirstOrDefault(item => item.Tag == tag) ?? new Release(tag, null, default, false);
            SharedUser? user = null;
            if (profile.UserId is Guid userId)
            {
                user = storage.Users.SingleOrDefault(item => item.Id == userId)
                    ?? throw new IOException(Tr("LinkedUserMissing"));
                if (user.Family != release.Group) throw new IOException(Tr("VersionFamilyMismatch"));
            }
            var result = builder.FindBuild(profile, steam);
            if (result is null)
            {
                var stop = ActionButton(Tr("Cancel"), cancel.Cancel);
                Notice(Tr("WindowsBuildPreparing", tag), stop, 1);
                var progress = new Progress<BuildProgress>(step =>
                {
                    if (currentBuild == cancel) Notice(Tr("BuildStep", tag, step.Message), stop, step.Percent);
                });
                result = await builder.BuildAsync(profile, release, progress, cancel.Token, steam);
            }
            if (steam && !SteamConnection.SignedIn())
            {
                Notice(Tr("SteamOpening"), ActionButton(Tr("Cancel"), cancel.Cancel));
                await SteamConnection.EnsureSignInAsync(cancel.Token);
            }
            bool sharing = user is not null &&
                (user.Shares != SharePart.None || ToolInstall.HasUserContent(paths.UserDirectory(user.Id)));
            Notice(sharing ? Tr("PrepareSharedSaves", tag) : Tr("Launching", tag), null, sharing ? 35 : 100);
            using var process = sharing
                ? await SharedSessions.LaunchAsync(paths, profile, user!, cancel.Token, steam)
                : (await Task.Run(() => builder.LaunchAsync(profile, result, cancel.Token), cancel.Token)).Process;
            await WaitForGameAsync(process, cancel.Token);
            SafeSetLast(profile.Id);
            Notice(Tr("ProfileStarted", profile.Name));
        }
        catch (OperationCanceledException)
        { if (!lifetime.IsCancellationRequested) Notice(Tr("LaunchCancelled", tag)); }
        catch (Exception ex)
        {
            string? sharingLog = profile.UserId is Guid id ? SharedSessions.ErrorLog(paths, id) : null;
            string log = sharingLog is not null && File.Exists(sharingLog) ? sharingLog : paths.BuildLog(tag);
            string label = log == sharingLog ? Tr("ShareLog") : Tr("BuildLog");
            Notice($"{tag}  ·  {ex.Message}", File.Exists(log) ? ActionButton(label, () => RunShell(() => log)) : null);
        }
        finally
        {
            SetBuild(null);
            launching = null;
            if (closeRequested) Close();
            else RefreshPage(Page.Home);
        }
    }

    private void SafeSetLast(Guid id)
    {
        try { storage.SetLast(id); }
        catch (Exception ex) { Notice(Tr("LastPlayedSaveFailed", ex.Message)); }
    }

    private static async Task WaitForGameAsync(Process process, CancellationToken token)
    {
        var duration = Stopwatch.StartNew();
        while (duration.Elapsed < TimeSpan.FromSeconds(50))
        {
            process.Refresh();
            if (process.HasExited) throw new IOException(Tr("GameExitedCode", process.ExitCode));
            if (process.MainWindowHandle != 0) return;
            await Task.Delay(325, token);
        }
        throw new IOException(Tr("GameWindowTimeout"));
    }

    [System.Runtime.InteropServices.DllImport("user32.dll")]
    private static extern bool SetForegroundWindow(nint hwnd);

    private UIElement StatusBar()
    {
        var root = new Grid { Margin = new(12, 8, 12, 8) };
        root.ColumnDefinitions.Add(new());
        root.ColumnDefinitions.Add(new() { Width = GridLength.Auto });
        root.RowDefinitions.Add(new() { Height = GridLength.Auto });
        root.RowDefinitions.Add(new() { Height = GridLength.Auto });
        statusText.TextWrapping = TextWrapping.Wrap;
        var message = VerticalScroll(statusText);
        message.MaxHeight = 68;
        message.VerticalAlignment = VerticalAlignment.Center;
        root.Children.Add(message);
        Grid.SetColumn(statusControls, 1);
        statusControls.VerticalAlignment = VerticalAlignment.Center;
        root.Children.Add(statusControls);
        Grid.SetRow(buildProgress, 1);
        Grid.SetColumnSpan(buildProgress, 2);
        root.Children.Add(buildProgress);
        return root;
    }

    private static FrameworkElement LoadingSkeleton(string message, int rows)
    {
        var panel = new StackPanel();
        var label = Label(message, 12, Muted);
        label.TextWrapping = TextWrapping.Wrap;
        AutomationProperties.SetLiveSetting(label, AutomationLiveSetting.Polite);
        panel.Children.Add(label);
        var bars = new StackPanel { Margin = new(0, 2, 0, 0) };
        for (int i = 0; i < rows; i++)
        {
            var track = new Grid { Margin = new(0, 5, 0, 0), IsHitTestVisible = false };
            track.ColumnDefinitions.Add(new() { Width = new(i % 2 == 0 ? 8 : 5, GridUnitType.Star) });
            track.ColumnDefinitions.Add(new() { Width = new(i % 2 == 0 ? 2 : 5, GridUnitType.Star) });
            track.Children.Add(new Border { Height = 8, CornerRadius = new(4), Background = Art.Brush("#454E60") });
            bars.Children.Add(track);
        }
        panel.Children.Add(bars);
        bars.IsVisibleChanged += (_, _) =>
            bars.BeginAnimation(OpacityProperty, bars.IsVisible && SystemParameters.ClientAreaAnimation
                ? new DoubleAnimation(.55, 1, TimeSpan.FromMilliseconds(740)) { AutoReverse = true, RepeatBehavior = RepeatBehavior.Forever }
                : null);
        return panel;
    }

    private void Notice(string message, Button? action = null, int? progress = null)
    {
        statusText.Text = message;
        buildProgress.Visibility = progress is null ? Visibility.Collapsed : Visibility.Visible;
        buildProgress.Value = progress ?? 0;
        statusControls.Children.Clear();
        if (action is not null)
        {
            if (action.Parent is System.Windows.Controls.Panel parent) parent.Children.Remove(action);
            statusControls.Children.Add(action);
        }
        if (progress is null)
        {
            var close = Button(IconShape("close", 12), Tr("DismissNotice"), Transparent, 5);
            close.Width = 25;
            close.Height = 27;
            close.Padding = new(0);
            close.BorderThickness = new(0);
            close.Margin = new(6, 0, 0, 0);
            close.Click += (_, _) => statusBox.Visibility = Visibility.Collapsed;
            statusControls.Children.Add(close);
        }
        statusBox.Visibility = Visibility.Visible;
    }

    private Button ActionButton(string label, Action action)
    {
        var button = Button(label, label, Raised, 6);
        button.MinHeight = 27;
        button.Padding = new(8, 0, 8, 0);
        button.Margin = new(8, 0, 0, 0);
        button.Click += (_, _) => action();
        return button;
    }

    private void RunShell(Func<string> path)
    {
        try { Process.Start(new ProcessStartInfo(path()) { UseShellExecute = true })?.Dispose(); }
        catch (Exception ex) { Notice(ex.Message); }
    }

    private static ScrollViewer PageStack(string title, out StackPanel body, double maxWidth = double.PositiveInfinity)
    {
        body = new StackPanel { Margin = new(29, 22, 16, 25), MaxWidth = maxWidth,
            HorizontalAlignment = HorizontalAlignment.Stretch };
        var heading = Label(title, 34, Ink, FontWeights.SemiBold);
        heading.TextWrapping = TextWrapping.Wrap;
        heading.Margin = new(0, 0, 0, 19);
        body.Children.Add(heading);
        return VerticalScroll(body);
    }

    private static ScrollViewer VerticalScroll(UIElement child) => new()
    {
        Content = child,
        VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
        HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled,
        PanningMode = PanningMode.VerticalOnly
    };

    private static Grid ResponsiveColumns(FrameworkElement first, FrameworkElement second, GridLength secondWidth, double splitAt = 500)
    {
        var grid = new Grid();
        grid.ColumnDefinitions.Add(new());
        var gap = new ColumnDefinition { Width = new(0) };
        var right = new ColumnDefinition { Width = new(0) };
        grid.ColumnDefinitions.Add(gap);
        grid.ColumnDefinitions.Add(right);
        grid.RowDefinitions.Add(new() { Height = GridLength.Auto });
        grid.RowDefinitions.Add(new() { Height = GridLength.Auto });
        grid.Children.Add(first);
        grid.Children.Add(second);
        Grid.SetRow(second, 1);
        grid.SizeChanged += (_, e) =>
        {
            if (!e.WidthChanged) return;
            bool wide = e.NewSize.Width >= splitAt;
            gap.Width = new(wide ? 16 : 0);
            right.Width = wide ? secondWidth : new(0);
            Grid.SetColumn(second, wide ? 2 : 0);
            Grid.SetRow(second, wide ? 0 : 1);
        };
        return grid;
    }

    private static void LimitInlineList(ScrollViewer page, Border frame, double preferredHeight)
    {
        frame.MaxHeight = preferredHeight;
        page.SizeChanged += (_, e) =>
            frame.MaxHeight = Math.Min(preferredHeight, Math.Max(0, e.NewSize.Height - 52));
    }

    private static void ShowInlineList(ScrollViewer page, Border frame, ListBox list, bool open)
    {
        frame.Visibility = open ? Visibility.Visible : Visibility.Collapsed;
        if (!open) return;
        page.Dispatcher.BeginInvoke(System.Windows.Threading.DispatcherPriority.Input, () =>
        {
            if (!frame.IsVisible) return;
            page.UpdateLayout();
            if (list.SelectedItem is { } item) list.ScrollIntoView(item);
            frame.BringIntoView();
        });
    }

    private static TextBox Input(string text, string name, int limit)
    {
        var input = new TextBox { Text = text, Foreground = Ink, Background = Panel, BorderBrush = BorderColor,
            BorderThickness = new(1), CaretBrush = Ink, SelectionBrush = Art.Brush("#795F39"), MaxLength = limit,
            Padding = new(12, 7, 12, 8), FontSize = 15, MinHeight = 44, VerticalContentAlignment = VerticalAlignment.Center };
        input.Resources[SystemColors.ControlBrushKey] = Panel;
        var frame = new FrameworkElementFactory(typeof(Border), "inputFrame");
        frame.SetValue(Border.CornerRadiusProperty, new CornerRadius(9));
        frame.SetValue(Border.BackgroundProperty, new TemplateBindingExtension(Control.BackgroundProperty));
        frame.SetValue(Border.BorderBrushProperty, new TemplateBindingExtension(Control.BorderBrushProperty));
        frame.SetValue(Border.BorderThicknessProperty, new TemplateBindingExtension(Control.BorderThicknessProperty));
        // TextBox already forwards its padding to PART_ContentHost.
        var host = new FrameworkElementFactory(typeof(ScrollViewer), "PART_ContentHost");
        host.SetValue(FrameworkElement.VerticalAlignmentProperty, VerticalAlignment.Center);
        host.SetValue(ScrollViewer.VerticalScrollBarVisibilityProperty, ScrollBarVisibility.Hidden);
        host.SetValue(ScrollViewer.HorizontalScrollBarVisibilityProperty, ScrollBarVisibility.Hidden);
        host.SetValue(UIElement.FocusableProperty, false);
        frame.AppendChild(host);
        var template = new ControlTemplate(typeof(TextBox)) { VisualTree = frame };
        var focus = new Trigger { Property = IsKeyboardFocusWithinProperty, Value = true };
        focus.Setters.Add(new Setter(Border.BorderBrushProperty, Accent, "inputFrame"));
        template.Triggers.Add(focus);
        input.Template = template;
        AutomationProperties.SetName(input, name);
        return input;
    }

    private static TextBlock FieldLabel(string text)
    {
        var label = Label(text, 14, Muted, FontWeights.SemiBold);
        label.Margin = new(0, 13, 0, 6);
        return label;
    }

    private static void TryDeleteImage(string path)
    {
        try { File.Delete(path); }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
    }

    private static BitmapSource ReadImage(string path, int max)
    {
        using var stream = File.OpenRead(path);
        var bitmap = new BitmapImage();
        bitmap.BeginInit();
        bitmap.CacheOption = BitmapCacheOption.OnLoad;
        bitmap.DecodePixelWidth = max;
        bitmap.StreamSource = stream;
        bitmap.EndInit();
        bitmap.Freeze();
        return bitmap;
    }

    private static TextBlock Label(string text, double size, Brush? color = null, FontWeight? weight = null) => new()
    {
        Text = text, FontSize = size, Foreground = color ?? Ink, FontWeight = weight ?? FontWeights.Normal,
        VerticalAlignment = VerticalAlignment.Center
    };

    private static StackPanel Row(params UIElement[] items)
    {
        var row = new StackPanel { Orientation = Orientation.Horizontal };
        foreach (UIElement item in items) row.Children.Add(item);
        return row;
    }

    private static Border Frame(UIElement child, Brush background, Brush border, double radius, Thickness? edges = null) =>
        new() { Child = child, Background = background, BorderBrush = border, BorderThickness = edges ?? new(1),
            CornerRadius = new(radius), SnapsToDevicePixels = true };

    private static Brush ProfileBackdrop() => new RadialGradientBrush(
        (Color)ColorConverter.ConvertFromString("#3B3842"), (Color)ColorConverter.ConvertFromString("#1B2029"))
    { RadiusX = .73, RadiusY = .73, GradientOrigin = new(.5, .37) };

    private static Button ButtonWithIcon(string glyph, string text, Brush background, Brush color, double radius)
    {
        var icon = IconShape(glyph, 16, color);
        icon.Margin = new(0, 0, 7, 0);
        Brush? hover = background == Green ? Art.Brush("#DDF6B9") : null;
        return Button(Row(icon, Label(text, 14, color, FontWeights.SemiBold)), text, background, radius, hover);
    }

    private static Button Button(object content, string label, Brush background, double radius, Brush? hover = null, bool animate = false)
    {
        var control = new Button { Content = content, Background = background, Foreground = Ink,
            BorderBrush = BorderColor, BorderThickness = new(1), Padding = new(13, 0, 13, 0),
            FontSize = 13, FontWeight = FontWeights.SemiBold, Cursor = Cursors.Hand,
            HorizontalContentAlignment = HorizontalAlignment.Center, VerticalContentAlignment = VerticalAlignment.Center,
            RenderTransformOrigin = new(.5, .5), RenderTransform = new ScaleTransform(1, 1) };
        AutomationProperties.SetName(control, label);
        var frame = new FrameworkElementFactory(typeof(Border), "frame");
        frame.SetValue(Border.CornerRadiusProperty, new CornerRadius(radius));
        frame.SetValue(Border.BackgroundProperty, new TemplateBindingExtension(Control.BackgroundProperty));
        frame.SetValue(Border.BorderBrushProperty, new TemplateBindingExtension(Control.BorderBrushProperty));
        frame.SetValue(Border.BorderThicknessProperty, new TemplateBindingExtension(Control.BorderThicknessProperty));
        frame.SetValue(Border.PaddingProperty, new TemplateBindingExtension(Control.PaddingProperty));
        var presenter = new FrameworkElementFactory(typeof(ContentPresenter));
        presenter.SetValue(ContentPresenter.HorizontalAlignmentProperty, new TemplateBindingExtension(Control.HorizontalContentAlignmentProperty));
        presenter.SetValue(ContentPresenter.VerticalAlignmentProperty, new TemplateBindingExtension(Control.VerticalContentAlignmentProperty));
        presenter.SetValue(ContentPresenter.RecognizesAccessKeyProperty, true);
        frame.AppendChild(presenter);
        var template = new ControlTemplate(typeof(Button)) { VisualTree = frame };
        var over = new Trigger { Property = IsMouseOverProperty, Value = true };
        over.Setters.Add(new Setter(Border.BackgroundProperty, hover ?? Raised, "frame"));
        template.Triggers.Add(over);
        var focus = new Trigger { Property = IsKeyboardFocusedProperty, Value = true };
        focus.Setters.Add(new Setter(Border.BorderBrushProperty, Accent, "frame"));
        template.Triggers.Add(focus);
        var disabled = new Trigger { Property = IsEnabledProperty, Value = false };
        disabled.Setters.Add(new Setter(OpacityProperty, .62, "frame"));
        template.Triggers.Add(disabled);
        control.Template = template;
        if (animate) control.Click += (_, _) =>
        {
            if (!SystemParameters.ClientAreaAnimation) return;
            var animation = new DoubleAnimationUsingKeyFrames();
            animation.KeyFrames.Add(new EasingDoubleKeyFrame(.91, KeyTime.FromTimeSpan(TimeSpan.FromMilliseconds(55))));
            animation.KeyFrames.Add(new EasingDoubleKeyFrame(1, KeyTime.FromTimeSpan(TimeSpan.FromMilliseconds(150)),
                new CubicEase { EasingMode = EasingMode.EaseOut }));
            var scale = (ScaleTransform)control.RenderTransform;
            scale.BeginAnimation(ScaleTransform.ScaleXProperty, animation);
            scale.BeginAnimation(ScaleTransform.ScaleYProperty, animation);
        };
        return control;
    }

    private static Style VersionItemStyle()
    {
        var style = new Style(typeof(ListBoxItem));
        style.Setters.Add(new Setter(Control.PaddingProperty, new Thickness(10, 6, 10, 6)));
        style.Setters.Add(new Setter(Control.FontSizeProperty, 14d));
        style.Setters.Add(new Setter(Control.ForegroundProperty, Ink));
        var border = new FrameworkElementFactory(typeof(Border), "row");
        border.SetValue(Border.CornerRadiusProperty, new CornerRadius(5));
        border.SetValue(Border.BackgroundProperty, Transparent);
        border.SetValue(Border.PaddingProperty, new TemplateBindingExtension(Control.PaddingProperty));
        var presenter = new FrameworkElementFactory(typeof(ContentPresenter));
        presenter.SetValue(FrameworkElement.HorizontalAlignmentProperty, HorizontalAlignment.Stretch);
        border.AppendChild(presenter);
        var template = new ControlTemplate(typeof(ListBoxItem)) { VisualTree = border };
        var hover = new Trigger { Property = IsMouseOverProperty, Value = true };
        hover.Setters.Add(new Setter(Border.BackgroundProperty, Raised, "row"));
        template.Triggers.Add(hover);
        var selected = new Trigger { Property = ListBoxItem.IsSelectedProperty, Value = true };
        selected.Setters.Add(new Setter(Border.BackgroundProperty, Art.Brush("#494039"), "row"));
        template.Triggers.Add(selected);
        style.Setters.Add(new Setter(Control.TemplateProperty, template));
        return style;
    }

    private static FrameworkElement IconShape(string name, int size, Brush? color = null)
    {
        string geometry = name switch
        {
            "home" => "M3 11.2 L11 4.5 Q12 3.6 13 4.5 L21 11.2 M5.5 10 V18.5 Q5.5 20 7 20 H10 V15 H14 V20 H17 Q18.5 20 18.5 18.5 V10",
            "profiles" => "M7 16 H5.8 Q4 16 4 14.2 V5.8 Q4 4 5.8 4 H13 Q14.8 4 14.8 5.8 V7 M10.8 8 H18.2 Q20 8 20 9.8 V18.2 Q20 20 18.2 20 H10.8 Q9 20 9 18.2 V9.8 Q9 8 10.8 8 Z",
            "user" => "M12 3 A4 4 0 0 1 16 7 A4 4 0 0 1 12 11 A4 4 0 0 1 8 7 A4 4 0 0 1 12 3 Z M4 20 C4 16 7.8 13.5 12 13.5 C16.2 13.5 20 16 20 20 Z",
            "tools" => "M4.2 16.6 L14 6.8 A4.8 4.8 0 0 1 19.4 3 L16.8 5.6 L18.4 7.2 L21 4.6 A4.8 4.8 0 0 1 17.2 10 L7.4 19.8 Q5.8 21.4 4.2 19.8 Q2.6 18.2 4.2 16.6 Z M4 3 L6.8 4 L11 8.2 M3 4 L4 6.8 L8.2 11 M12.9 15.7 L17.4 20.2 Q18.8 21.6 20.2 20.2 Q21.6 18.8 20.2 17.4 L15.7 12.9",
            "schematic" => "M8 5 H5 Q4 5 4 6 V20 Q4 21 5 21 H19 Q20 21 20 20 V6 Q20 5 19 5 H16 M9 3 H15 Q16 3 16 4 V6 Q16 7 15 7 H9 Q8 7 8 6 V4 Q8 3 9 3 Z M8 11 H8.2 M12 11 H16 M8 16 H8.2 M12 16 H16",
            "map" => "M3 5 L9 3 L15 5 L21 3 V19 L15 21 L9 19 L3 21 Z M9 3 V19 M15 5 V21",
            "mod" => "M9 3 V8 M15 3 V8 M7 8 H17 V12 A5 5 0 0 1 7 12 Z M12 17 V21",
            "search" => "M16 10 A6 6 0 1 1 4 10 A6 6 0 0 1 16 10 Z M14.5 14.5 L20 20",
            "external" => "M14 4 H20 V10 M20 4 L11 13 M11 5 H6 Q4 5 4 7 V18 Q4 20 6 20 H17 Q19 20 19 18 V13",
            "settings" => "M10 3.2 H14 L14.6 5.8 L16.2 6.7 L18.7 5.8 L20.8 8.8 L19.2 10.9 V13.1 L20.8 15.2 L18.7 18.2 L16.2 17.3 L14.6 18.2 L14 20.8 H10 L9.4 18.2 L7.8 17.3 L5.3 18.2 L3.2 15.2 L4.8 13.1 V10.9 L3.2 8.8 L5.3 5.8 L7.8 6.7 L9.4 5.8 Z M12 8.7 A3.3 3.3 0 0 1 12 15.3 A3.3 3.3 0 0 1 12 8.7 Z",
            "play" => "M7 4.2 Q5.8 3.6 5.8 5 V19 Q5.8 20.4 7 19.8 L19 12.8 Q20.2 12 19 11.2 Z",
            "plus" => "M12 4 V20 M4 12 H20",
            "close" => "M5.5 5.5 L18.5 18.5 M18.5 5.5 L5.5 18.5",
            "check" => "M4 12 L9 17 L20 6",
            "chevron" => "M5 9 L12 16 L19 9",
            "collapsed" => "M15 5 L8 12 L15 19",
            "copy" => "M7 15 H6 Q4 15 4 13 V6 Q4 4 6 4 H13 Q15 4 15 6 V7 M11 9 H18 Q20 9 20 11 V18 Q20 20 18 20 H11 Q9 20 9 18 V11 Q9 9 11 9 Z",
            "edit" => "M4 20 L4.8 15.2 L15.7 4.3 Q17.2 2.8 18.7 4.3 L19.7 5.3 Q21.2 6.8 19.7 8.3 L8.8 19.2 Z M14.2 5.8 L18.2 9.8",
            "trash" => "M3.5 6.5 H20.5 M9 6.5 V4.8 Q9 3.6 10.2 3.6 H13.8 Q15 3.6 15 4.8 V6.5 M6.2 6.5 L7 18.7 Q7.1 20 8.6 20 H15.4 Q16.9 20 17 18.7 L17.8 6.5 M10 10 V16.5 M14 10 V16.5",
            "folder" => "M4.5 5 H9.1 Q10 5 10.7 5.7 L12.1 7.1 H19 Q21 7.1 21 9.1 V17 Q21 19 19 19 H5 Q3 19 3 17 V7 Q3 5 4.5 5 Z",
            "minimize" => "M4 13 H20",
            "maximize" => "M6 4 H18 Q20 4 20 6 V18 Q20 20 18 20 H6 Q4 20 4 18 V6 Q4 4 6 4 Z",
            "restore" => "M9 5 H17 Q19 5 19 7 V15 M6 8 H14 Q16 8 16 10 V18 Q16 20 14 20 H6 Q4 20 4 18 V10 Q4 8 6 8 Z",
            _ => throw new ArgumentException(nameof(name))
        };
        Brush ink = color ?? Ink;
        var icon = new System.Windows.Shapes.Path
        {
            Data = Geometry.Parse(geometry), Fill = name == "play" ? ink : null, Stroke = ink,
            StrokeThickness = name == "play" ? 1.2 : 2, StrokeStartLineCap = PenLineCap.Round,
            StrokeEndLineCap = PenLineCap.Round, StrokeLineJoin = PenLineJoin.Round, Stretch = Stretch.None
        };
        var surface = new Canvas { Width = 24, Height = 24 };
        surface.Children.Add(icon);
        return new Viewbox { Child = surface, Width = size, Height = size, Stretch = Stretch.Uniform,
            HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center, IsHitTestVisible = false };
    }
}
