using System.Diagnostics;
using System.IO;
using System.Windows;
using System.Windows.Media;
using System.Windows.Media.Imaging;

namespace Hub;

using static Hub.HubText;

internal sealed class FlyingMenu : FrameworkElement
{
    private const int Columns = 100, Rows = 50, Tile = 16;
    private static readonly Rect MapBounds = new(0, 0, Columns * Tile, Rows * Tile);
    private static readonly Lazy<ImageSource> Terrain = new(GenerateTerrain);
    private readonly ImageSource flare = Art.Load("flare.png");
    private readonly ImageSource shadow = Art.Load("flare-shadow.png");
    private readonly Stopwatch time = new();
    private readonly Flight[] flights;
    private readonly bool animated;
    private TimeSpan lastFrame;
    private bool rendering;

    private sealed record Flight(double X, double Y, double Speed, double Phase, double Size);

    public FlyingMenu(bool animated)
    {
        this.animated = animated;
        IsHitTestVisible = false;
        ClipToBounds = true;
        RenderOptions.SetBitmapScalingMode(this, BitmapScalingMode.NearestNeighbor);
        var random = new Random(47831);
        flights = Enumerable.Range(0, 18).Select((_, i) => new Flight(
            (i % 6 + random.NextDouble()) * MapBounds.Width / 6,
            (i / 6 + random.NextDouble()) * MapBounds.Height / 3,
            37 + random.NextDouble() * 16, random.NextDouble() * 2 * Math.PI,
            44 + random.NextDouble() * 4)).ToArray();
        Loaded += (_, _) => UpdateRendering();
        Unloaded += (_, _) => StopRendering();
        IsVisibleChanged += (_, _) => UpdateRendering();
    }

    private void UpdateRendering()
    {
        if (animated && IsLoaded && IsVisible)
        {
            if (rendering) return;
            rendering = true;
            lastFrame = TimeSpan.MinValue;
            time.Start();
            CompositionTarget.Rendering += Frame;
        }
        else StopRendering();
    }

    private void StopRendering()
    {
        if (!rendering) return;
        rendering = false;
        CompositionTarget.Rendering -= Frame;
        time.Stop();
    }

    private void Frame(object? sender, EventArgs e)
    {
        TimeSpan now = ((RenderingEventArgs)e).RenderingTime;
        if (lastFrame != TimeSpan.MinValue && now - lastFrame < TimeSpan.FromMilliseconds(24)) return;
        lastFrame = now;
        InvalidateVisual();
    }

    protected override void OnRender(DrawingContext dc)
    {
        var viewport = new Rect(RenderSize);
        if (viewport.Width <= 0 || viewport.Height <= 0) return;
        double zoom = Math.Max(viewport.Width / MapBounds.Width, viewport.Height / MapBounds.Height);
        dc.PushTransform(new TranslateTransform((viewport.Width - MapBounds.Width * zoom) / 2,
            (viewport.Height - MapBounds.Height * zoom) / 2));
        dc.PushTransform(new ScaleTransform(zoom, zoom));
        dc.DrawImage(Terrain.Value, MapBounds);
        double seconds = time.Elapsed.TotalSeconds;
        foreach (Flight flight in flights)
        {
            double x = Wrap(flight.X + seconds * flight.Speed, MapBounds.Width, 66);
            double y = Wrap(flight.Y - seconds * flight.Speed + 3 * Math.Sin(seconds * 3.4 + flight.Phase),
                MapBounds.Height, 66);
            DrawUnit(dc, shadow, x + 13, y + 16, flight.Size);
            double engineX = x - 13, engineY = y + 13;
            double pulse = Math.Sin(seconds * 12 + flight.Phase);
            dc.DrawEllipse(Art.EngineHalo, null, new Point(engineX - 2, engineY + 2), 8 + pulse, 8 + pulse);
            dc.DrawEllipse(Art.EngineOuter, null, new Point(engineX, engineY), 5 + pulse * .9, 5 + pulse * .9);
            dc.DrawEllipse(Art.EngineInner, null, new Point(engineX + 1, engineY - 1), 2.1, 2.1);
            DrawUnit(dc, flare, x, y, flight.Size);
        }
        dc.Pop();
        dc.Pop();
        dc.DrawRectangle(Art.MenuShade, null, viewport);
    }

    private static void DrawUnit(DrawingContext dc, ImageSource image, double x, double y, double size)
    {
        dc.PushTransform(new RotateTransform(45, x, y));
        dc.DrawImage(image, new Rect(x - size / 2, y - size / 2, size, size));
        dc.Pop();
    }

    private static double Wrap(double value, double span, double padding)
    {
        double width = span + 2 * padding;
        return ((value + padding) % width + width) % width - padding;
    }

    private static ImageSource GenerateTerrain()
    {
        var sand = Variants("darksand", 3);
        var wall = Variants("dune-wall", 2);
        var largeWall = Art.Load("dune-wall-large.png");
        var ore = Variants("ore-coal", 3);
        var rock = Variants("basalt-boulder", 2);
        var cliffs = new bool[Columns, Rows];
        var visual = new DrawingVisual();
        RenderOptions.SetBitmapScalingMode(visual, BitmapScalingMode.NearestNeighbor);
        using (var dc = visual.RenderOpen())
        {
            for (int y = 0; y < Rows; y++)
            for (int x = 0; x < Columns; x++)
            {
                var cell = new Rect(x * Tile, y * Tile, Tile, Tile);
                int variant = (int)(Hash(x, y, 19) * sand.Length);
                dc.DrawImage(sand[variant], cell);
                cliffs[x, y] = Field(x, y, 23) > .534;
                if (!cliffs[x, y] && Field(x, y, 112) > .669)
                    dc.DrawImage(ore[variant], cell);
                else if (!cliffs[x, y] && Hash(x, y, 731) > .983)
                    dc.DrawImage(rock[variant % rock.Length], cell);
            }
            for (int y = 0; y < Rows; y++)
            for (int x = 0; x < Columns; x++)
                if (cliffs[x, y])
                    dc.DrawRectangle(Art.WallShadow, null, new Rect(x * Tile + 5, y * Tile + 5, Tile, Tile));
            for (int y = 0; y < Rows; y++)
            for (int x = 0; x < Columns; x++)
            {
                if (!cliffs[x, y]) continue;
                if ((x & 1) == 0 && (y & 1) == 0 && FullWall(x, y) && Hash(x, y, 33) > .36)
                {
                    dc.DrawImage(largeWall, new Rect(x * Tile, y * Tile, Tile * 2, Tile * 2));
                }
                else if (!FullWall(x & ~1, y & ~1) || Hash(x & ~1, y & ~1, 33) <= .36)
                {
                    dc.DrawImage(wall[(int)(Hash(x, y, 31) * wall.Length)], new Rect(x * Tile, y * Tile, Tile, Tile));
                }
            }
        }
        var result = new RenderTargetBitmap((int)MapBounds.Width, (int)MapBounds.Height, 96, 96, PixelFormats.Pbgra32);
        result.Render(visual);
        result.Freeze();
        return result;

        bool FullWall(int x, int y) => x + 1 < Columns && y + 1 < Rows
            && cliffs[x, y] && cliffs[x + 1, y] && cliffs[x, y + 1] && cliffs[x + 1, y + 1];
    }

    private static ImageSource[] Variants(string prefix, int count) =>
        Enumerable.Range(1, count).Select(i => (ImageSource)Art.Load($"{prefix}{i}.png")).ToArray();

    private static double Field(int x, int y, int seed) =>
        .58 * Noise(x / 12d, y / 12d, seed) + .28 * Noise(x / 5d, y / 5d, seed + 1)
        + .14 * Noise(x / 2.5, y / 2.5, seed + 2);

    private static double Noise(double x, double y, int seed)
    {
        int i = (int)x, j = (int)y;
        double s = x - i, t = y - j;
        s = s * s * (3 - 2 * s);
        t = t * t * (3 - 2 * t);
        double a = Hash(i, j, seed) * (1 - s) + Hash(i + 1, j, seed) * s;
        double b = Hash(i, j + 1, seed) * (1 - s) + Hash(i + 1, j + 1, seed) * s;
        return a * (1 - t) + b * t;
    }

    private static double Hash(int x, int y, int seed)
    {
        uint n = unchecked((uint)(x * 472882027 + y * 636413623 + seed * 1442695041));
        n ^= n >> 16; n *= 0x7feb352d; n ^= n >> 15; n *= 0x846ca68b; n ^= n >> 16;
        return n / 4294967296d;
    }
}

internal static class Art
{
    public static readonly Brush EngineHalo = Brush("#40FF9E46");
    public static readonly Brush EngineOuter = Brush("#DBFFA854");
    public static readonly Brush EngineInner = Brush("#FFFFE5A5");
    public static readonly Brush WallShadow = Brush("#9C121218");
    public static readonly Brush MenuShade = Shade();

    public static BitmapImage Load(string name)
    {
        using var stream = typeof(Art).Assembly.GetManifestResourceStream($"Hub.Art.{name}")
            ?? throw new FileNotFoundException(Tr("ImageResourceMissing", name));
        var image = new BitmapImage();
        image.BeginInit();
        image.CacheOption = BitmapCacheOption.OnLoad;
        image.StreamSource = stream;
        image.EndInit();
        image.Freeze();
        return image;
    }

    public static SolidColorBrush Brush(string color)
    {
        var brush = new SolidColorBrush((Color)ColorConverter.ConvertFromString(color));
        brush.Freeze();
        return brush;
    }

    private static Brush Shade()
    {
        var brush = new LinearGradientBrush
        {
            StartPoint = new Point(.5, 0), EndPoint = new Point(.5, 1),
            GradientStops =
            [
                new((Color)ColorConverter.ConvertFromString("#2C090A0E"), 0),
                new((Color)ColorConverter.ConvertFromString("#58090A0E"), .52),
                new((Color)ColorConverter.ConvertFromString("#41090A0E"), 1)
            ]
        };
        brush.Freeze();
        return brush;
    }
}
