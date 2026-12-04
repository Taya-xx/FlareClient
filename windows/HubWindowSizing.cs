using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Shell;
using System.Windows.Threading;

namespace Hub;

internal sealed partial class HubWindow
{
    private const int AspectWidth = 3;
    private const int AspectHeight = 2;
    private const int MinimumUnits = 340;
    private const int MinimumLayoutWidth = AspectWidth * MinimumUnits;
    private const int MinimumLayoutHeight = AspectHeight * MinimumUnits;
    private const uint NearestMonitor = 2;
    private const uint NoSize = 0x0001, NoMove = 0x0002, NoZOrder = 0x0004, NoActivate = 0x0010;
    private const int GetMinMaxInfoMessage = 0x0024, WindowPosChangingMessage = 0x0046, WindowPosChangedMessage = 0x0047,
        DisplayChangeMessage = 0x007E, SizingMessage = 0x0214, DpiChangedMessage = 0x02E0, SettingChangeMessage = 0x001A;
    private int windowDpi = 96;
    private readonly ScaleTransform minimumLayoutScale = new();

    protected override void OnSourceInitialized(EventArgs e)
    {
        base.OnSourceInitialized(e);
        if (WindowStartupLocation != WindowStartupLocation.CenterScreen) return;
        nint window = new WindowInteropHelper(this).Handle;
        var source = HwndSource.FromHwnd(window);
        int dpi = (int)GetDpiForWindow(window);
        windowDpi = dpi > 0 ? dpi : 96;
        ((FrameworkElement)Content).LayoutTransform = minimumLayoutScale;
        SizeChanged += (_, change) => ScaleMinimumLayout(change.NewSize);
        source.AddHook(KeepWindowAspect);
        if (ReadMonitor(MonitorFromWindow(window, NearestMonitor)) is { } monitor)
        {
            var limits = Limits(monitor);
            int preferred = (int)Math.Round(Height * windowDpi / (96.0 * AspectHeight));
            ResizeWindow(window, CenterIn(monitor.WorkArea, limits.Clamp(preferred)));
        }
    }

    private void ScaleMinimumLayout(Size viewport)
    {
        if (viewport.Width <= 0 || viewport.Height <= 0) return;
        double scale = Math.Min(1, Math.Min(viewport.Width / MinimumLayoutWidth, viewport.Height / MinimumLayoutHeight));
        if (Math.Abs(minimumLayoutScale.ScaleX - scale) < 0.0001) return;
        minimumLayoutScale.ScaleX = minimumLayoutScale.ScaleY = scale;
        WindowChrome.GetWindowChrome(this).CaptionHeight = 43 * scale;
    }

    private nint KeepWindowAspect(nint window, int message, nint wParam, nint lParam, ref bool handled)
    {
        switch (message)
        {
            case GetMinMaxInfoMessage:
                if (ReadMonitor(MonitorFromWindow(window, NearestMonitor)) is { } monitor)
                {
                    var limits = Limits(monitor);
                    var bounds = CenterIn(monitor.WorkArea, limits.Max);
                    var info = Marshal.PtrToStructure<MinMaxInfo>(lParam);
                    info.MinTrackSize = new PixelPoint(AspectWidth * limits.Min, AspectHeight * limits.Min);
                    info.MaxTrackSize = info.MaxSize = new PixelPoint(bounds.Width, bounds.Height);
                    info.MaxPosition = new PixelPoint(bounds.Left - monitor.Bounds.Left, bounds.Top - monitor.Bounds.Top);
                    Marshal.StructureToPtr(info, lParam, false);
                }
                break;
            case SizingMessage:
                var proposal = Marshal.PtrToStructure<PixelRect>(lParam);
                if (ReadMonitor(MonitorFromRect(ref proposal, NearestMonitor)) is { } sizingMonitor)
                {
                    ApplyDragBounds(ref proposal, (int)wParam, Limits(sizingMonitor));
                    Marshal.StructureToPtr(proposal, lParam, false);
                    handled = true;
                    return 1;
                }
                break;
            case WindowPosChangingMessage:
                NormalizeWindowPosition(window, lParam);
                break;
            case WindowPosChangedMessage:
                // Some shell-driven resizes skip WM_WINDOWPOSCHANGING.
                var change = Marshal.PtrToStructure<WindowPosition>(lParam);
                if ((change.Flags & NoSize) == 0 && !MatchesAspect(change.Width, change.Height))
                    RefitWindow(window, onlyIfAspectChanged: true);
                break;
            case DpiChangedMessage:
                int newDpi = (int)wParam & 0xffff;
                if (newDpi > 0) windowDpi = newDpi;
                var suggested = Marshal.PtrToStructure<PixelRect>(lParam);
                if (!IsIconic(window) && ReadMonitor(MonitorFromRect(ref suggested, NearestMonitor)) is { } dpiMonitor)
                {
                    suggested = FitOnMonitor(suggested, dpiMonitor, IsZoomed(window));
                    Marshal.StructureToPtr(suggested, lParam, false);
                }
                break;
            case DisplayChangeMessage:
            case SettingChangeMessage when (int)wParam == 0x002f: // SPI_SETWORKAREA
                RefitWindow(window);
                break;
        }
        return 0;
    }

    private void NormalizeWindowPosition(nint window, nint lParam)
    {
        var change = Marshal.PtrToStructure<WindowPosition>(lParam);
        if ((change.Flags & NoSize) != 0 || change.Width <= 0 || change.Height <= 0 || IsIconic(window)) return;
        bool canMove = (change.Flags & NoMove) == 0;
        var proposed = new PixelRect(change.X, change.Y, change.X + change.Width, change.Y + change.Height);
        nint monitorHandle = canMove ? MonitorFromRect(ref proposed, NearestMonitor) : MonitorFromWindow(window, NearestMonitor);
        if (ReadMonitor(monitorHandle) is not { } monitor) return;
        var limits = Limits(monitor);
        bool maximized = IsZoomed(window);
        if (maximized)
        {
            var centered = CenterIn(monitor.WorkArea, limits.Max);
            change.X = centered.Left;
            change.Y = centered.Top;
            change.Width = centered.Width;
            change.Height = centered.Height;
            change.Flags &= ~NoMove;
        }
        else
        {
            int units = limits.Clamp(FittingUnits(proposed));
            if (proposed.Width == units * AspectWidth && proposed.Height == units * AspectHeight) return;
            change.Width = units * AspectWidth;
            change.Height = units * AspectHeight;
            if (canMove)
            {
                change.X = Math.Clamp(change.X, monitor.WorkArea.Left, monitor.WorkArea.Right - change.Width);
                change.Y = Math.Clamp(change.Y, monitor.WorkArea.Top, monitor.WorkArea.Bottom - change.Height);
            }
        }
        Marshal.StructureToPtr(change, lParam, false);
    }

    private static void ApplyDragBounds(ref PixelRect bounds, int edge, SizeLimits limits)
    {
        bool horizontal = edge is 1 or 2;
        bool vertical = edge is 3 or 6;
        double requested = horizontal ? bounds.Width / (double)AspectWidth :
            vertical ? bounds.Height / (double)AspectHeight :
            (AspectWidth * bounds.Width + AspectHeight * bounds.Height) / (double)(AspectWidth * AspectWidth + AspectHeight * AspectHeight);
        int units = limits.Clamp((int)Math.Round(requested));
        int width = AspectWidth * units, height = AspectHeight * units;
        if (vertical)
            bounds.Left += (bounds.Width - width) / 2;
        else if (edge is 1 or 4 or 7)
            bounds.Left = bounds.Right - width;
        bounds.Right = bounds.Left + width;
        if (horizontal)
            bounds.Top += (bounds.Height - height) / 2;
        else if (edge is 3 or 4 or 5)
            bounds.Top = bounds.Bottom - height;
        bounds.Bottom = bounds.Top + height;
    }

    private SizeLimits Limits(MonitorInfo monitor)
    {
        int maximum = Math.Max(1, FittingUnits(monitor.WorkArea));
        int normalMinimum = (int)Math.Ceiling(MinimumUnits * windowDpi / 96.0);
        return new(Math.Min(normalMinimum, maximum), maximum);
    }

    private PixelRect FitOnMonitor(PixelRect proposed, MonitorInfo monitor, bool maximized)
    {
        SizeLimits limits = Limits(monitor);
        if (maximized) return CenterIn(monitor.WorkArea, limits.Max);
        int units = limits.Clamp(FittingUnits(proposed));
        int width = AspectWidth * units, height = AspectHeight * units;
        var area = monitor.WorkArea;
        int left = Math.Clamp(proposed.Left, area.Left, area.Right - width);
        int top = Math.Clamp(proposed.Top, area.Top, area.Bottom - height);
        return new(left, top, left + width, top + height);
    }

    private static int FittingUnits(PixelRect bounds) => Math.Min(bounds.Width / AspectWidth, bounds.Height / AspectHeight);

    private static bool MatchesAspect(int width, int height) => width * AspectHeight == height * AspectWidth;

    private void RefitWindow(nint window, bool onlyIfAspectChanged = false)
    {
        Dispatcher.BeginInvoke(DispatcherPriority.Loaded, () =>
        {
            if (IsIconic(window) || !GetWindowRect(window, out var bounds) ||
                (onlyIfAspectChanged && MatchesAspect(bounds.Width, bounds.Height))) return;
            if (ReadMonitor(MonitorFromWindow(window, NearestMonitor)) is { } current)
                ResizeWindow(window, FitOnMonitor(bounds, current, IsZoomed(window)));
        });
    }

    private static PixelRect CenterIn(PixelRect area, int units)
    {
        int width = AspectWidth * units, height = AspectHeight * units;
        int left = area.Left + (area.Width - width) / 2;
        int top = area.Top + (area.Height - height) / 2;
        return new(left, top, left + width, top + height);
    }

    private static void ResizeWindow(nint window, PixelRect bounds) =>
        SetWindowPos(window, 0, bounds.Left, bounds.Top, bounds.Width, bounds.Height, NoZOrder | NoActivate);

    private static MonitorInfo? ReadMonitor(nint monitor)
    {
        var info = new MonitorInfo { Size = Marshal.SizeOf<MonitorInfo>() };
        return GetMonitorInfo(monitor, ref info) && FittingUnits(info.WorkArea) > 0 ? info : null;
    }

    private readonly record struct SizeLimits(int Min, int Max)
    {
        public int Clamp(int units) => Math.Clamp(units, Min, Max);
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct PixelRect(int left, int top, int right, int bottom)
    {
        public int Left = left, Top = top, Right = right, Bottom = bottom;
        public readonly int Width => Right - Left;
        public readonly int Height => Bottom - Top;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct PixelPoint(int x, int y)
    {
        public int X = x, Y = y;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct MonitorInfo
    {
        public int Size;
        public PixelRect Bounds, WorkArea;
        public uint Flags;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct MinMaxInfo
    {
        public PixelPoint Reserved, MaxSize, MaxPosition, MinTrackSize, MaxTrackSize;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct WindowPosition
    {
        public nint Window, InsertAfter;
        public int X, Y, Width, Height;
        public uint Flags;
    }

    [DllImport("user32.dll")]
    private static extern nint MonitorFromWindow(nint window, uint flags);

    [DllImport("user32.dll")]
    private static extern nint MonitorFromRect(ref PixelRect bounds, uint flags);

    [DllImport("user32.dll")]
    private static extern uint GetDpiForWindow(nint window);

    [DllImport("user32.dll", EntryPoint = "GetMonitorInfoW")]
    private static extern bool GetMonitorInfo(nint monitor, ref MonitorInfo info);

    [DllImport("user32.dll")]
    private static extern bool GetWindowRect(nint window, out PixelRect bounds);

    [DllImport("user32.dll")]
    private static extern bool SetWindowPos(nint window, nint after, int x, int y, int width, int height, uint flags);

    [DllImport("user32.dll")]
    private static extern bool IsIconic(nint window);

    [DllImport("user32.dll")]
    private static extern bool IsZoomed(nint window);
}
