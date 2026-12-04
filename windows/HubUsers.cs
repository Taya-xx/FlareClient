using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Input;

namespace Hub;

internal sealed partial class HubWindow
{
    private readonly HashSet<Guid> openUsers = [];
    private readonly HashSet<(Guid, string)> openUserGroups = [];

    private UIElement UsersPage()
    {
        var page = UserPageStack("사용자", out var body, 875);
        var add = ButtonWithIcon("plus", "사용자 생성", Green, GreenInk, 8);
        add.HorizontalAlignment = HorizontalAlignment.Left;
        add.MinHeight = 42;
        add.Margin = new(0, 0, 0, 14);
        add.Click += (_, _) => EditUser(null);
        body.Children.Add(add);
        foreach (var user in storage.Users) body.Children.Add(UserCard(user));
        return page;
    }

    private UIElement UserCard(SharedUser user)
    {
        var card = new StackPanel();
        var header = new DockPanel { Margin = new(13, 8, 9, 8) };
        var actions = new StackPanel { Orientation = Orientation.Horizontal };
        var copy = UserIcon("copy", "사용자 복사");
        var edit = UserIcon("edit", "사용자 이름 편집");
        var expand = UserIcon(openUsers.Contains(user.Id) ? "chevron" : "collapsed", "공유 항목 펼치기");
        var delete = UserIcon("trash", "사용자 삭제");
        actions.Children.Add(copy);
        actions.Children.Add(edit);
        actions.Children.Add(expand);
        actions.Children.Add(delete);
        DockPanel.SetDock(actions, Dock.Right);
        header.Children.Add(actions);
        var title = Label(user.Name, 19, Ink, FontWeights.SemiBold);
        title.TextTrimming = TextTrimming.CharacterEllipsis;
        var labels = new StackPanel();
        labels.Children.Add(title);
        labels.Children.Add(Label(user.Family, 12, Muted));
        header.Children.Add(labels);
        card.Children.Add(header);

        var detail = new StackPanel { Margin = new(12, 0, 12, 12) };
        card.Children.Add(detail);
        detail.Visibility = openUsers.Contains(user.Id) ? Visibility.Visible : Visibility.Collapsed;
        expand.Click += (_, _) =>
        {
            bool open = detail.Visibility != Visibility.Visible;
            SetExpanded(expand, open, "공유 항목");
            detail.Visibility = open ? Visibility.Visible : Visibility.Collapsed;
            if (open) openUsers.Add(user.Id);
            else openUsers.Remove(user.Id);
        };
        SetExpanded(expand, detail.Visibility == Visibility.Visible, "공유 항목");
        copy.Click += async (_, _) =>
        {
            if (currentBuild is not null || localOperation) return;
            try
            {
                var duplicate = await RunLocalOperationAsync(() => storage.CopyUser(user.Id));
                openUsers.Add(duplicate.Id);
                Navigate(Page.Users);
                Notice($"{duplicate.Name} 사용자를 만들었습니다.");
            }
            catch (Exception ex) { Notice($"사용자 복사 실패 · {ex.Message}"); }
        };
        edit.Click += (_, _) => EditUser(user);
        delete.Click += (_, _) => DeleteUser(user);

        var switches = new List<(Button Button, SharePart Parts, string Label)>();
        foreach (var group in ShareData.GroupsFor(user.Family))
        {
            var groupPanel = new StackPanel { Margin = new(0, 0, 0, 5) };
            var section = new DockPanel { MinHeight = 40 };
            var groupActions = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center,
                Margin = new(0, 0, 8, 0) };
            DockPanel.SetDock(groupActions, Dock.Right);
            section.Children.Add(groupActions);
            var children = new StackPanel { Margin = new(19, 1, 0, 4) };
            if (group.Options.Length > 1)
            {
                var groupExpand = UserIcon("collapsed", $"{group.Name} 펼치기");
                var key = (user.Id, group.Name);
                children.Visibility = openUserGroups.Contains(key) ? Visibility.Visible : Visibility.Collapsed;
                SetExpanded(groupExpand, children.Visibility == Visibility.Visible, group.Name);
                groupExpand.Click += (_, _) =>
                {
                    bool isOpen = children.Visibility != Visibility.Visible;
                    children.Visibility = isOpen ? Visibility.Visible : Visibility.Collapsed;
                    SetExpanded(groupExpand, isOpen, group.Name);
                    if (isOpen) openUserGroups.Add(key);
                    else openUserGroups.Remove(key);
                };
                groupActions.Children.Add(groupExpand);
            }
            groupActions.Children.Add(MakeSwitch(group.Name, group.Parts));
            var name = Label(group.Name, 14, Ink, FontWeights.SemiBold);
            name.Margin = new(10, 0, 0, 0);
            name.TextWrapping = TextWrapping.Wrap;
            section.Children.Add(name);
            groupPanel.Children.Add(Frame(section, Raised, Transparent, 8, new Thickness(0)));
            if (group.Options.Length > 1)
            {
                foreach (var option in group.Options)
                {
                    var row = new DockPanel { MinHeight = 36 };
                    var toggle = MakeSwitch(option.Name, option.Part);
                    toggle.Margin = new(0, 0, 8, 0);
                    DockPanel.SetDock(toggle, Dock.Right);
                    row.Children.Add(toggle);
                    var optionLabel = Label(option.Name, 13, Ink);
                    optionLabel.Margin = new(10, 0, 0, 0);
                    optionLabel.TextWrapping = TextWrapping.Wrap;
                    row.Children.Add(optionLabel);
                    var wrapped = Frame(row, BackgroundColor, BorderColor, 8);
                    wrapped.Margin = new(0, 3, 0, 0);
                    children.Children.Add(wrapped);
                }
                groupPanel.Children.Add(children);
            }
            detail.Children.Add(groupPanel);
        }
        RefreshSwitches();
        var frame = Frame(card, Panel, BorderColor, 12);
        frame.Margin = new(0, 0, 0, 10);
        return frame;

        Button MakeSwitch(string label, SharePart parts)
        {
            var button = Button("", $"{label} 공유", Transparent, 11);
            button.Width = 60;
            button.Height = 29;
            button.Padding = new(0);
            button.VerticalAlignment = VerticalAlignment.Center;
            button.BorderThickness = new(0);
            switches.Add((button, parts, label));
            button.Click += (_, _) =>
            {
                if (SharedSessions.UserPending(paths, user.Id))
                {
                    Notice("같은 사용자의 게임과 공유 저장을 마친 뒤 설정을 변경해 주세요.");
                    return;
                }
                try
                {
                    bool enabled = (user.Shares & parts) == parts;
                    var updated = user with { Shares = enabled ? user.Shares & ~parts : user.Shares | parts };
                    storage.SaveUser(updated);
                    user = updated;
                    RefreshSwitches();
                }
                catch (Exception ex) { Notice(ex.Message); }
            };
            return button;
        }

        void RefreshSwitches()
        {
            foreach (var (button, parts, label) in switches)
            {
                SharePart shared = user.Shares & parts;
                bool on = shared == parts;
                bool partial = shared != SharePart.None && !on;
                var track = new Grid { Width = 49, Height = 20 };
                var thumb = new Border
                {
                    Width = 13, Height = 13, CornerRadius = new(7), Margin = new(3),
                    Background = on ? GreenInk : Ink,
                    HorizontalAlignment = on ? HorizontalAlignment.Right : partial ? HorizontalAlignment.Center : HorizontalAlignment.Left
                };
                track.Children.Add(thumb);
                button.Content = Frame(track, on ? Green : partial ? Art.Brush("#7D6547") : BorderColor, Transparent, 10, new Thickness(0));
                string state = on ? "켜짐" : partial ? "일부 켜짐" : "꺼짐";
                button.ToolTip = $"{label} 공유 · {state}";
                AutomationProperties.SetName(button, $"{label} 공유 · {state}");
            }
        }
    }

    private void EditUser(SharedUser? user)
    {
        var page = UserPageStack(user is null ? "사용자 생성" : "사용자 설정", out var body, 740);
        Replace(page);
        var input = Input(user?.Name ?? "", "사용자 이름", 60);
        body.Children.Add(FieldLabel("사용자 이름 *"));
        body.Children.Add(input);
        body.Children.Add(FieldLabel("대분류 버전"));
        string family = user?.Family ?? catalog.All.FirstOrDefault()?.Group ?? "v8";
        if (user is null)
        {
            var groups = new WrapPanel();
            var choices = new Dictionary<string, Button>();
            foreach (string item in catalog.All.Select(r => r.Group).Distinct().OrderBy(item => item switch
            { "Classic" => 0, "v4–v5" => 4, _ => int.TryParse(item[1..], out int value) ? value : int.MaxValue }))
            {
                var choice = Button(item, $"{item} 대분류", Panel, 7);
                choice.MinWidth = 72;
                choice.MinHeight = 35;
                choice.Margin = new(0, 0, 6, 5);
                choice.Click += (_, _) => { family = item; SetGroup(); };
                choices.Add(item, choice);
                groups.Children.Add(choice);
            }
            body.Children.Add(groups);
            SetGroup();

            void SetGroup()
            {
                foreach (var (key, button) in choices)
                {
                    button.Foreground = key == family ? Accent : Ink;
                    button.BorderBrush = key == family ? Accent : BorderColor;
                }
            }
        }
        else body.Children.Add(Label(family, 16));
        var validation = Label("", 13, Danger);
        validation.Margin = new(0, 8, 0, 0);
        validation.TextWrapping = TextWrapping.Wrap;
        body.Children.Add(validation);
        var cancel = Button("취소", "취소", Panel, 8);
        var save = ButtonWithIcon(user is null ? "plus" : "check", user is null ? "생성" : "저장", Green, GreenInk, 8);
        var buttons = new WrapPanel();
        buttons.Children.Add(cancel);
        buttons.Children.Add(save);
        buttons.Margin = new(0, 10, 0, 0);
        buttons.HorizontalAlignment = HorizontalAlignment.Right;
        cancel.MinWidth = save.MinWidth = 96;
        cancel.MinHeight = save.MinHeight = 40;
        save.Margin = new(8, 0, 0, 0);
        cancel.Click += (_, _) => Navigate(Page.Users);
        save.Click += (_, _) =>
        {
            string name = input.Text.Trim();
            if (name.Length == 0) { validation.Text = "사용자 이름을 입력해 주세요."; input.Focus(); return; }
            try
            {
                var next = new SharedUser(user?.Id ?? Guid.NewGuid(), name, family, user?.Shares ?? SharePart.None);
                storage.SaveUser(next);
                openUsers.Add(next.Id);
                Navigate(Page.Users);
            }
            catch (Exception ex) { validation.Text = ex.Message; }
        };
        body.Children.Add(buttons);
    }

    private static ScrollViewer UserPageStack(string title, out StackPanel body, double width)
    {
        var page = PageStack(title, out body, width);
        page.Content = null;
        var layout = new Grid();
        layout.ColumnDefinitions.Add(new() { MaxWidth = width + body.Margin.Left + body.Margin.Right });
        layout.Children.Add(body);
        page.Content = layout;
        return page;
    }

    private void DeleteUser(SharedUser user)
    {
        if (SharedSessions.UserPending(paths, user.Id))
        {
            Notice("같은 사용자의 게임과 공유 저장을 마친 뒤 삭제해 주세요.");
            return;
        }
        if (MessageBox.Show(this, $"‘{user.Name}’ 사용자와 이 사용자의 공유 데이터를 삭제하시겠습니까? 연결된 프로필은 자동으로 연결이 해제됩니다.",
            "사용자 삭제", MessageBoxButton.YesNo, MessageBoxImage.Warning, MessageBoxResult.No) != MessageBoxResult.Yes) return;
        try
        {
            storage.DeleteUser(user.Id);
            openUsers.Remove(user.Id);
            openUserGroups.RemoveWhere(item => item.Item1 == user.Id);
            Navigate(Page.Users);
        }
        catch (Exception ex) { Notice(ex.Message); }
    }

    private static Button UserIcon(string glyph, string label)
    {
        var button = Button(IconShape(glyph, 17), label, Transparent, 8);
        button.Width = 34;
        button.Height = 31;
        button.Padding = new(0);
        button.VerticalAlignment = VerticalAlignment.Center;
        button.BorderThickness = new(0);
        button.ToolTip = label;
        return button;
    }

    private static void SetExpanded(Button button, bool expanded, string label)
    {
        button.Content = IconShape(expanded ? "chevron" : "collapsed", 14);
        button.ToolTip = $"{label} {(expanded ? "접기" : "펼치기")}";
        AutomationProperties.SetName(button, (string)button.ToolTip);
    }

    private sealed class ProfileUserPicker
    {
        private readonly HubWindow window;
        private readonly Button button;
        private readonly ListBox choices;
        private readonly Border list;
        private string? family;
        private bool refreshing;
        public StackPanel View { get; } = new();
        public Guid? Selected { get; private set; }

        public ProfileUserPicker(HubWindow window, ScrollViewer page, Guid? selected)
        {
            this.window = window;
            Selected = selected;
            button = Button("", "사용자 선택", Panel, 7);
            button.HorizontalContentAlignment = HorizontalAlignment.Stretch;
            button.MinHeight = 44;
            choices = new ListBox
            {
                Background = Panel, BorderThickness = new(0), Padding = new(4),
                ItemContainerStyle = VersionItemStyle()
            };
            AutomationProperties.SetName(choices, "선택 가능한 사용자");
            ScrollViewer.SetHorizontalScrollBarVisibility(choices, ScrollBarVisibility.Disabled);
            ScrollViewer.SetVerticalScrollBarVisibility(choices, ScrollBarVisibility.Auto);
            list = Frame(choices, Panel, BorderColor, 7);
            list.Margin = new(0, 4, 0, 0);
            list.Visibility = Visibility.Collapsed;
            LimitInlineList(page, list, 178);
            View.Children.Add(button);
            View.Children.Add(list);
            button.Click += (_, _) =>
            {
                ShowInlineList(page, list, choices, list.Visibility != Visibility.Visible);
            };
            choices.SelectionChanged += (_, _) =>
            {
                if (!refreshing && choices.SelectedItem is ListBoxItem item)
                {
                    Selected = item.Tag is Guid id ? id : null;
                    DrawButton();
                }
            };
            choices.PreviewMouseLeftButtonUp += (_, e) =>
            {
                if (e.OriginalSource is DependencyObject child && ItemsControl.ContainerFromElement(choices, child) is ListBoxItem)
                    Close();
            };
            choices.PreviewKeyDown += (_, e) =>
            {
                if (e.Key is not (Key.Enter or Key.Escape)) return;
                Close();
                e.Handled = true;
            };
            DrawButton();
        }

        public void ShowFamily(string? next)
        {
            if (family == next && choices.Items.Count > 0) return;
            family = next;
            list.Visibility = Visibility.Collapsed;
            var compatible = window.storage.Users.Where(user => user.Family == family).ToArray();
            if (compatible.All(user => user.Id != Selected)) Selected = null;
            refreshing = true;
            choices.Items.Clear();
            choices.Items.Add(new ListBoxItem { Content = Label("<선택 없음>", 14, Muted) });
            foreach (var user in compatible)
            {
                var name = Label(user.Name, 14, Ink);
                name.TextWrapping = TextWrapping.Wrap;
                choices.Items.Add(new ListBoxItem { Tag = user.Id, Content = name });
            }
            choices.SelectedItem = choices.Items.OfType<ListBoxItem>()
                .First(item => (item.Tag is Guid id ? id : (Guid?)null) == Selected);
            refreshing = false;
            DrawButton();
        }

        private void Close()
        {
            list.Visibility = Visibility.Collapsed;
            button.Focus();
        }

        private void DrawButton()
        {
            string? name = window.storage.Users.FirstOrDefault(user => user.Id == Selected)?.Name;
            var line = new DockPanel();
            var arrow = IconShape("chevron", 14, Muted);
            DockPanel.SetDock(arrow, Dock.Right);
            line.Children.Add(arrow);
            var caption = Label(name ?? "<선택 없음>", 14, name is null ? Muted : Ink);
            caption.TextTrimming = TextTrimming.CharacterEllipsis;
            line.Children.Add(caption);
            button.Content = line;
            AutomationProperties.SetName(button, $"사용자 선택 · {name ?? "선택 없음"}");
        }
    }
}
