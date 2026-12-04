package io.github.tayaxx.mindustrylauncher;

import android.content.Context;
import android.graphics.*;
import android.os.SystemClock;
import android.view.View;
import java.io.IOException;
import java.io.InputStream;
import java.util.Random;

final class HomeScene extends View {
    private static final int COLS = 50, ROWS = 64, TILE = 16;
    private static final int WIDTH = COLS * TILE, HEIGHT = ROWS * TILE;
    private static Bitmap terrain, flare, shadow;
    private final Paint image = new Paint();
    private final Paint color = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shade = new Paint();
    private final RectF sprite = new RectF();
    private final Flight[] flights = new Flight[16];
    private final boolean animate;
    private final long started = SystemClock.uptimeMillis();

    HomeScene(Context context, boolean animate) {
        super(context);
        this.animate = animate;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (terrain == null) {
            try {
                terrain = map(context);
                flare = bitmap(context, "flare");
                shadow = bitmap(context, "flare-shadow");
            } catch (IOException error) { terrain = null; }
        }
        Random random = new Random(47831);
        for (int i = 0; i < flights.length; i++) {
            flights[i] = new Flight((i % 4 + random.nextFloat()) * WIDTH / 4, (i / 4 + random.nextFloat()) * HEIGHT / 4,
                37 + random.nextFloat() * 16, random.nextFloat() * 6.2832f, 44 + random.nextFloat() * 5);
        }
    }

    @Override protected void onSizeChanged(int w, int h, int oldWidth, int oldHeight) {
        shade.setShader(new LinearGradient(0, 0, 0, Math.max(1, h), new int[]{0x44090a0e, 0x58090a0e, 0x52090a0e},
            new float[]{0, .52f, 1}, Shader.TileMode.CLAMP));
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility == VISIBLE && animate) invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (terrain == null || flare == null || shadow == null) return;
        float scale = Math.max(getWidth() / (float)WIDTH, getHeight() / (float)HEIGHT);
        canvas.save();
        canvas.translate((getWidth() - WIDTH * scale) / 2, (getHeight() - HEIGHT * scale) / 2);
        canvas.scale(scale, scale);
        canvas.drawBitmap(terrain, 0, 0, image);
        double t = animate ? (SystemClock.uptimeMillis() - started) / 1000.0 : 0;
        for (Flight flight : flights) {
            float x = wrap(flight.x + t * flight.speed, WIDTH);
            float y = wrap(flight.y - t * flight.speed + 3 * Math.sin(t * 3.4 + flight.phase), HEIGHT);
            unit(canvas, shadow, x + 13, y + 16, flight.size);
            float pulse = (float)Math.sin(t * 12 + flight.phase);
            color.setColor(0x55ff9e46); canvas.drawCircle(x - 15, y + 15, 9 + pulse, color);
            color.setColor(0xebffa854); canvas.drawCircle(x - 13, y + 13, 4.8f + .9f * pulse, color);
            color.setColor(0xffffe5a5); canvas.drawCircle(x - 12, y + 12, 2.1f, color);
            unit(canvas, flare, x, y, flight.size);
        }
        canvas.restore();
        canvas.drawRect(0, 0, getWidth(), getHeight(), shade);
        if (animate && isShown() && getWindowVisibility() == VISIBLE) postInvalidateDelayed(25);
    }

    private void unit(Canvas canvas, Bitmap bitmap, float x, float y, float size) {
        float half = size / 2;
        sprite.set(x - half, y - half, x + half, y + half);
        canvas.save();
        canvas.rotate(45, x, y);
        canvas.drawBitmap(bitmap, null, sprite, image);
        canvas.restore();
    }

    private static float wrap(double value, int range) {
        return (float)(((value + 60) % (range + 120) + range + 120) % (range + 120) - 60);
    }

    private static Bitmap map(Context context) throws IOException {
        Bitmap bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
        Canvas out = new Canvas(bitmap);
        Paint paint = new Paint();
        var floor = variants(context, "darksand", 3);
        var walls = variants(context, "dune-wall", 2);
        var ore = variants(context, "ore-coal", 3);
        var rocks = variants(context, "basalt-boulder", 2);
        Bitmap large = bitmap(context, "dune-wall-large");
        Rect tile = new Rect();
        boolean[][] black = new boolean[ROWS][COLS];
        for (int y = 0; y < ROWS; y++) for (int x = 0; x < COLS; x++) {
            int variant = (int)(hash(x, y, 19) * floor.length);
            tile.set(x * TILE, y * TILE, (x + 1) * TILE, (y + 1) * TILE);
            out.drawBitmap(floor[variant], null, tile, paint);
            black[y][x] = field(x, y, 23) > .534;
            if (!black[y][x] && field(x, y, 112) > .669) out.drawBitmap(ore[variant], null, tile, paint);
            else if (!black[y][x] && hash(x, y, 731) > .983) out.drawBitmap(rocks[variant % rocks.length], null, tile, paint);
        }
        paint.setColor(0x9c121218);
        for (int y = 0; y < ROWS; y++) for (int x = 0; x < COLS; x++)
            if (black[y][x]) out.drawRect(x * TILE + 5, y * TILE + 5, (x + 1) * TILE + 5, (y + 1) * TILE + 5, paint);
        paint.setColor(Color.WHITE);
        for (int y = 0; y < ROWS; y++) for (int x = 0; x < COLS; x++) {
            if (!black[y][x]) continue;
            int left = x & ~1, top = y & ~1;
            if (largeWall(black, left, top)) {
                if (x == left && y == top) {
                    tile.set(x * TILE, y * TILE, (x + 2) * TILE, (y + 2) * TILE);
                    out.drawBitmap(large, null, tile, paint);
                }
            } else {
                tile.set(x * TILE, y * TILE, (x + 1) * TILE, (y + 1) * TILE);
                out.drawBitmap(walls[(int)(hash(x, y, 31) * walls.length)], null, tile, paint);
            }
        }
        return bitmap;
    }

    private static boolean largeWall(boolean[][] map, int x, int y) {
        return x + 1 < COLS && y + 1 < ROWS && map[y][x] && map[y][x + 1] && map[y + 1][x]
            && map[y + 1][x + 1] && hash(x, y, 33) > .36;
    }

    private static Bitmap[] variants(Context context, String name, int count) throws IOException {
        Bitmap[] values = new Bitmap[count];
        for (int i = 0; i < count; i++) values[i] = bitmap(context, name + (i + 1));
        return values;
    }

    private static Bitmap bitmap(Context context, String name) throws IOException {
        try (InputStream stream = context.getAssets().open("menu/" + name + ".png")) {
            Bitmap bitmap = BitmapFactory.decodeStream(stream);
            if (bitmap == null) throw new IOException(name);
            return bitmap;
        }
    }

    private static double field(int x, int y, int seed) {
        return .58 * noise(x / 12d, y / 12d, seed) + .28 * noise(x / 5d, y / 5d, seed + 1)
            + .14 * noise(x / 2.5, y / 2.5, seed + 2);
    }

    private static double noise(double x, double y, int seed) {
        int i = (int)x, j = (int)y;
        double s = x - i, t = y - j;
        s = s * s * (3 - 2 * s); t = t * t * (3 - 2 * t);
        double a = hash(i, j, seed) * (1 - s) + hash(i + 1, j, seed) * s;
        double b = hash(i, j + 1, seed) * (1 - s) + hash(i + 1, j + 1, seed) * s;
        return a * (1 - t) + b * t;
    }

    private static double hash(int x, int y, int seed) {
        int n = x * 472882027 + y * 636413623 + seed * 1442695041;
        n ^= n >>> 16; n *= 0x7feb352d; n ^= n >>> 15; n *= 0x846ca68b; n ^= n >>> 16;
        return Integer.toUnsignedLong(n) / 4294967296d;
    }

    private static final class Flight {
        final float x, y, speed, phase, size;
        Flight(float x, float y, float speed, float phase, float size) {
            this.x = x; this.y = y; this.speed = speed; this.phase = phase; this.size = size;
        }
    }
}
