using System.Diagnostics;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Animation;

namespace Hub;

using static Hub.HubText;

internal sealed class StartupScreen : Grid
{
    private readonly TextBlock status = new()
    {
        Text = Tr("PreparingStartup"),
        Foreground = Brushes.White,
        FontSize = 14,
        TextAlignment = TextAlignment.Center,
        TextWrapping = TextWrapping.Wrap,
        VerticalAlignment = VerticalAlignment.Center,
        HorizontalAlignment = HorizontalAlignment.Center,
        Margin = new(18, 0, 18, 0),
        RenderTransform = new TranslateTransform(0, 85)
    };

    internal StartupScreen()
    {
        Background = Brushes.Black;
        Children.Add(new FlareSpinner { Width = 120, Height = 120,
            HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center });
        Children.Add(status);
        if (SystemParameters.ClientAreaAnimation)
        {
            Loaded += (_, _) => status.BeginAnimation(OpacityProperty, new DoubleAnimation(1, .56, TimeSpan.FromSeconds(.85))
            {
                AutoReverse = true, RepeatBehavior = RepeatBehavior.Forever, EasingFunction = new SineEase()
            });
            Unloaded += (_, _) => status.BeginAnimation(OpacityProperty, null);
        }
    }

    internal void Report(string message) => status.Text = message;

    private sealed class FlareSpinner : FrameworkElement
    {
        private readonly ImageSource flare = Art.Load("flare.png");
        private readonly Stopwatch time = new();

        internal FlareSpinner()
        {
            RenderOptions.SetBitmapScalingMode(this, BitmapScalingMode.NearestNeighbor);
            if (!SystemParameters.ClientAreaAnimation) return;
            Loaded += (_, _) => { time.Start(); CompositionTarget.Rendering += Frame; };
            Unloaded += (_, _) => { CompositionTarget.Rendering -= Frame; time.Stop(); };
        }

        private void Frame(object? sender, EventArgs args) => InvalidateVisual();

        protected override void OnRender(DrawingContext dc)
        {
            const double size = 78;
            double elapsed = time.Elapsed.TotalSeconds;
            Art.DrawFlare(dc, flare, RenderSize.Width / 2, RenderSize.Height / 2, size,
                elapsed * 225 % 360, Art.FlareEngineRadius(elapsed * 60, size));
        }
    }
}
