using System.Diagnostics;
using System.IO;
using System.Windows;
using System.Windows.Media;
using System.Windows.Media.Imaging;

namespace Hub;

using static Hub.HubText;

internal sealed class FlyingMenu : FrameworkElement
{
    private const int Columns = 100, Rows = 50, Tile = 32, WorldTile = 8;
    private const double PixelsPerWorldUnit = (double)Tile / WorldTile;
    private const double FlareSize = 48, SoftShadowSize = FlareSize * 1.6;
    private const double StartTick = 340, FlightSpeed = 2.7, FlightAngle = 45;
    private static readonly double Diagonal = Math.Sqrt(.5);

    private static readonly Brush MenuShade = Art.Brush("#4D000000");
    private static readonly Rect MapBounds = new(0, 0, Columns * Tile, Rows * Tile);
    private static readonly Lazy<ImageSource> Terrain = new(GenerateTerrain);
    private readonly ImageSource flare = Art.Load("flare.png");
    private readonly ImageSource shadow = Art.Load("flare-shadow.png");
    private readonly ImageSource softShadow = Art.Load("flare-soft-shadow.png");
    private readonly Stopwatch time = new();
    private readonly bool animated;
    private TimeSpan lastFrame;
    private bool rendering;

    // Mindustry v160.8 MenuRenderer's seeded offsets, with a fixed Flare count and starting tick.
    private static readonly double[] FlightOffsets =
    [
        -340.575043, -296.103424, -407.179230, -177.540771, -329.108704, -436.797913,
        145.895065, -69.758240, 216.780777, -88.637177, 402.663361, 293.993896,
        -208.209869, -395.660583, -345.256104, 147.231155, -18.190563, 103.382706,
        109.898087, 150.006775, 460.588684
    ];
    private static readonly double[] FlightWrapOffsets =
    [
        222.948761, 112.610611, 42.925625, 448.210480, 185.765717, 358.306702,
        156.442734, 295.231171, 483.737579, 269.121857, 304.449646, 483.298370,
        312.848633, 390.657288, 367.723877, 28.144777, 22.952616, 493.411377
    ];

    public FlyingMenu(bool animated)
    {
        this.animated = animated;
        IsHitTestVisible = false;
        ClipToBounds = true;
        RenderOptions.SetBitmapScalingMode(this, BitmapScalingMode.Linear);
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
        if (now == lastFrame) return;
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
        double elapsedTicks = time.Elapsed.TotalSeconds * 60;
        double ticks = StartTick + elapsedTicks;
        double travel = ticks * FlightSpeed * Diagonal;
        double radius = Art.FlareEngineRadius(elapsedTicks, FlareSize);
        for (int i = 0; i < FlightWrapOffsets.Length; i++)
        {
            double worldX = (FlightOffsets[i] + travel + AbsSin(ticks + FlightOffsets[i + 2], 10, 3.4) - 100)
                % ((Columns + 1) * WorldTile + FlightWrapOffsets[i]);
            double worldY = (FlightOffsets[i + 1] + travel + AbsSin(ticks + FlightOffsets[i + 3], 10, 3.4) - 100)
                % ((Rows + 1) * WorldTile);
            double x = worldX * PixelsPerWorldUnit + Tile / 2d;
            double y = MapBounds.Height - worldY * PixelsPerWorldUnit - Tile / 2d;
            DrawUnit(dc, shadow, x - 12 * PixelsPerWorldUnit, y + 13 * PixelsPerWorldUnit, FlareSize);
            DrawUnit(dc, softShadow, x, y, SoftShadowSize);
            Art.DrawFlare(dc, flare, x, y, FlareSize, FlightAngle, radius);
        }
        dc.Pop();
        dc.Pop();
        dc.DrawRectangle(MenuShade, null, viewport);
    }

    private static void DrawUnit(DrawingContext dc, ImageSource image, double x, double y, double size)
    {
        dc.PushTransform(new RotateTransform(FlightAngle, x, y));
        dc.DrawImage(image, new Rect(x - size / 2, y - size / 2, size, size));
        dc.Pop();
    }

    private static double AbsSin(double time, double scale, double magnitude) =>
        (Math.Sin(time / (2 * scale)) + 1) * magnitude / 2;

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
                    dc.DrawRectangle(Brushes.Black, null, new Rect(x * Tile, y * Tile, Tile, Tile));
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
    private static readonly Brush EngineOuter = Brush("#FFD37F");

    internal static double FlareEngineRadius(double ticks, double size) =>
        (2.5 + (Math.Sin(ticks / 4) + 1) * .625 / 2) * size / 12;

    internal static void DrawFlare(DrawingContext dc, ImageSource image, double x, double y, double size, double angle, double radius)
    {
        dc.PushTransform(new RotateTransform(angle, x, y));
        double engineY = y + 5.75 * size / 12;
        dc.DrawEllipse(EngineOuter, null, new Point(x, engineY), radius, radius);
        dc.DrawEllipse(Brushes.White, null, new Point(x, engineY - radius / 4), radius / 2, radius / 2);
        dc.DrawImage(image, new Rect(x - size / 2, y - size / 2, size, size));
        dc.Pop();
    }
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
}
