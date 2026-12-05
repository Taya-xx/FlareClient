using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Input;

namespace Hub;

using static Hub.HubText;

internal sealed partial class HubWindow
{
    private readonly HashSet<Guid> openUsers = [];
    private readonly HashSet<(Guid, string)> openUserGroups = [];

    private UIElement UsersPage()
    {
        var page = UserPageStack(Tr("Users"), out var body, 875);
        var add = ButtonWithIcon("plus", Tr("NewUser"), Green, GreenInk, 8);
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
        var copy = UserIcon("copy", Tr("CopyUser"));
        var edit = UserIcon("edit", Tr("EditUserName"));
        var expand = UserIcon("collapsed", Tr("Expand", Tr("ShareItems")));
        var delete = UserIcon("trash", Tr("DeleteUser"));
        GuardOperation(copy);
        GuardOperation(delete);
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
        labels.Children.Add(Label(FamilyName(user.Family), 12, Muted));
        header.Children.Add(labels);
        card.Children.Add(header);

        var detail = new StackPanel { Margin = new(12, 0, 12, 12) };
        card.Children.Add(detail);
        detail.Visibility = openUsers.Contains(user.Id) ? Visibility.Visible : Visibility.Collapsed;
        expand.Click += (_, _) =>
        {
            bool open = detail.Visibility != Visibility.Visible;
            SetExpanded(expand, open, Tr("ShareItems"));
            detail.Visibility = open ? Visibility.Visible : Visibility.Collapsed;
            if (open) openUsers.Add(user.Id);
            else openUsers.Remove(user.Id);
        };
        SetExpanded(expand, detail.Visibility == Visibility.Visible, Tr("ShareItems"));
        copy.Click += async (_, _) =>
        {
            if (OperationInProgress) return;
            try
            {
                var duplicate = await RunLocalOperationAsync(() => storage.CopyUser(user.Id));
                openUsers.Add(duplicate.Id);
                RefreshPage(Page.Users);
                Notice(Tr("UserCopied", duplicate.Name));
            }
            catch (Exception ex) { Notice(Tr("UserCopyFailed", ex.Message)); }
        };
        edit.Click += (_, _) => EditUser(user);
        delete.Click += (_, _) => DeleteUser(user);

        var switches = new List<(Button Button, SharePart Parts, string Label)>();
        foreach (var group in ShareData.GroupsFor(user.Family))
        {
            string groupName = Tr(group.NameKey);
            var groupPanel = new StackPanel { Margin = new(0, 0, 0, 5) };
            var section = new DockPanel { MinHeight = 40 };
            var groupActions = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center,
                Margin = new(0, 0, 8, 0) };
            DockPanel.SetDock(groupActions, Dock.Right);
            section.Children.Add(groupActions);
            var children = new StackPanel { Margin = new(19, 1, 0, 4) };
            if (group.Options.Length > 1)
            {
                var groupExpand = UserIcon("collapsed", Tr("Expand", groupName));
                var key = (user.Id, group.NameKey);
                children.Visibility = openUserGroups.Contains(key) ? Visibility.Visible : Visibility.Collapsed;
                SetExpanded(groupExpand, children.Visibility == Visibility.Visible, groupName);
                groupExpand.Click += (_, _) =>
                {
                    bool isOpen = children.Visibility != Visibility.Visible;
                    children.Visibility = isOpen ? Visibility.Visible : Visibility.Collapsed;
                    SetExpanded(groupExpand, isOpen, groupName);
                    if (isOpen) openUserGroups.Add(key);
                    else openUserGroups.Remove(key);
                };
                groupActions.Children.Add(groupExpand);
            }
            groupActions.Children.Add(MakeSwitch(groupName, group.Parts));
            var name = Label(groupName, 14, Ink, FontWeights.SemiBold);
            name.Margin = new(10, 0, 0, 0);
            name.TextWrapping = TextWrapping.Wrap;
            section.Children.Add(name);
            groupPanel.Children.Add(Frame(section, Raised, Transparent, 8, new Thickness(0)));
            if (group.Options.Length > 1)
            {
                foreach (var option in group.Options)
                {
                    string optionName = Tr(option.NameKey);
                    var row = new DockPanel { MinHeight = 36 };
                    var toggle = MakeSwitch(optionName, option.Part);
                    toggle.Margin = new(0, 0, 8, 0);
                    DockPanel.SetDock(toggle, Dock.Right);
                    row.Children.Add(toggle);
                    var optionLabel = Label(optionName, 13, Ink);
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
            var button = Button("", Tr("ShareNamed", label), Transparent, 11);
            button.Width = 60;
            button.Height = 29;
            button.Padding = new(0);
            button.VerticalAlignment = VerticalAlignment.Center;
            button.BorderThickness = new(0);
            switches.Add((button, parts, label));
            GuardOperation(button);
            button.Click += (_, _) =>
            {
                if (OperationInProgress) return;
                if (SharedSessions.UserPending(paths, user.Id))
                {
                    Notice(Tr("StopBeforeChangingShares"));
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
                string state = on ? Tr("On") : partial ? Tr("Partial") : Tr("Off");
                button.ToolTip = Tr("ShareState", label, state);
                AutomationProperties.SetName(button, Tr("ShareState", label, state));
            }
        }
    }

    private void EditUser(SharedUser? user)
    {
        var page = UserPageStack(user is null ? Tr("NewUser") : Tr("UserSettings"), out var body, 740);
        Replace(page, editor: true);
        var input = Input(user?.Name ?? "", Tr("UserName"), 60);
        body.Children.Add(FieldLabel(Tr("UserNameRequired")));
        body.Children.Add(input);
        body.Children.Add(FieldLabel(Tr("VersionFamily")));
        string family = user?.Family ?? catalog.All.FirstOrDefault()?.Group ?? "v8";
        if (user is null)
        {
            var groups = new WrapPanel();
            var choices = new Dictionary<string, Button>();
            foreach (string item in catalog.All.Select(r => r.Group).Distinct().OrderBy(item => item switch
            { "Classic" => 0, "v4–v5" => 4, _ => int.TryParse(item[1..], out int value) ? value : int.MaxValue }))
            {
                string familyName = FamilyName(item);
                var choice = Button(familyName, Tr("VersionFamilyChoice", familyName), Panel, 7);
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
        else body.Children.Add(Label(FamilyName(family), 16));
        var validation = Label("", 13, Danger);
        validation.Margin = new(0, 8, 0, 0);
        validation.TextWrapping = TextWrapping.Wrap;
        body.Children.Add(validation);
        var cancel = Button(Tr("Cancel"), Tr("Cancel"), Panel, 8);
        var save = ButtonWithIcon(user is null ? "plus" : "check", user is null ? Tr("Create") : Tr("Save"), Green, GreenInk, 8);
        GuardOperation(save);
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
            if (OperationInProgress) return;
            string name = input.Text.Trim();
            if (name.Length == 0) { validation.Text = Tr("EnterUserName"); input.Focus(); return; }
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
        if (OperationInProgress) return;
        if (SharedSessions.UserPending(paths, user.Id))
        {
            Notice(Tr("StopBeforeDeletingUser"));
            return;
        }
        if (!ConfirmDelete(Tr("DeleteUser"), Tr("ConfirmDeleteUser", user.Name))) return;
        if (OperationInProgress) return;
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
        button.ToolTip = Tr(expanded ? "Collapse" : "Expand", label);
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
            button = Button("", Tr("ChooseUser"), Panel, 7);
            button.HorizontalContentAlignment = HorizontalAlignment.Stretch;
            button.MinHeight = 44;
            choices = new ListBox
            {
                Background = Panel, BorderThickness = new(0), Padding = new(4),
                ItemContainerStyle = VersionItemStyle()
            };
            AutomationProperties.SetName(choices, Tr("CompatibleUsers"));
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
            choices.Items.Add(new ListBoxItem { Content = Label(Tr("NoUser"), 14, Muted) });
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
            var caption = Label(name ?? Tr("NoUser"), 14, name is null ? Muted : Ink);
            caption.TextTrimming = TextTrimming.CharacterEllipsis;
            line.Children.Add(caption);
            button.Content = line;
            AutomationProperties.SetName(button, Tr("UserSelection", name ?? Tr("NoSelection")));
        }
    }
}
