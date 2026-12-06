package io.github.tayaxx.mindustrylauncher;

import android.content.Context;
import android.graphics.*;
import android.os.SystemClock;
import android.view.View;
import java.io.IOException;
import java.io.InputStream;

final class HomeScene extends View {
    private static final int COLS = 50, ROWS = 64, TILE = 32, WORLD_TILE = 8;
    private static final int WIDTH = COLS * TILE, HEIGHT = ROWS * TILE;
    private static final float PIXELS_PER_WORLD_UNIT = (float)TILE / WORLD_TILE;
    private static final float FLARE_SIZE = 48, SOFT_SHADOW_SIZE = FLARE_SIZE * 1.6f;
    private static final double START_TICK = 340, FLIGHT_SPEED = 2.7, DIAGONAL = Math.sqrt(.5);
    private static final float FLIGHT_ANGLE = 45;

    // Mindustry v160.8 MenuRenderer's seeded offsets, with a fixed Flare count and starting tick.
    private static final double[] FLIGHT_OFFSETS = {
        -340.575043, -296.103424, -407.179230, -177.540771, -329.108704, -436.797913,
        145.895065, -69.758240, 216.780777, -88.637177, 402.663361, 293.993896,
        -208.209869, -395.660583, -345.256104, 147.231155, -18.190563, 103.382706,
        109.898087
    };
    private static final double[] FLIGHT_WRAP_OFFSETS = {
        222.948761, 112.610611, 42.925625, 448.210480, 185.765717, 358.306702,
        156.442734, 295.231171, 483.737579, 269.121857, 304.449646, 483.298370,
        312.848633, 390.657288, 367.723877, 28.144777
    };
    private static Bitmap terrain, flare, shadow, softShadow;
    private final Paint image = new Paint();
    private final Paint color = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF sprite = new RectF();
    private final boolean animate;
    private final long started = SystemClock.uptimeMillis();

    HomeScene(Context context, boolean animate) {
        super(context);
        this.animate = animate;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (terrain == null) {
            try {
                flare = bitmap(context, "flare");
                shadow = bitmap(context, "flare-shadow");
                softShadow = bitmap(context, "flare-soft-shadow");
                terrain = map(context);
            } catch (IOException error) { terrain = null; }
        }
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility == VISIBLE && animate) invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (terrain == null) return;
        float scale = Math.max(getWidth() / (float)WIDTH, getHeight() / (float)HEIGHT);
        canvas.save();
        canvas.translate((getWidth() - WIDTH * scale) / 2, (getHeight() - HEIGHT * scale) / 2);
        canvas.scale(scale, scale);
        sprite.set(0, 0, WIDTH, HEIGHT);
        canvas.drawBitmap(terrain, null, sprite, image);
        double elapsedTicks = animate ? (SystemClock.uptimeMillis() - started) * .06 : 0;
        double ticks = START_TICK + elapsedTicks;
        double travel = ticks * FLIGHT_SPEED * DIAGONAL;
        float radius = (float)((2.5 + absSin(elapsedTicks, 2, .625)) * PIXELS_PER_WORLD_UNIT);
        float engineOffset = (float)(5.75 * DIAGONAL * PIXELS_PER_WORLD_UNIT);
        float innerOffset = (float)(radius * DIAGONAL / 4);
        for (int i = 0; i < FLIGHT_WRAP_OFFSETS.length; i++) {
            double worldX = (FLIGHT_OFFSETS[i] + travel + absSin(ticks + FLIGHT_OFFSETS[i + 2], 10, 3.4) - 100)
                % ((COLS + 1) * WORLD_TILE + FLIGHT_WRAP_OFFSETS[i]);
            double worldY = (FLIGHT_OFFSETS[i + 1] + travel + absSin(ticks + FLIGHT_OFFSETS[i + 3], 10, 3.4) - 100)
                % ((ROWS + 1) * WORLD_TILE);
            float x = (float)(worldX * PIXELS_PER_WORLD_UNIT + TILE / 2f);
            float y = (float)(HEIGHT - worldY * PIXELS_PER_WORLD_UNIT - TILE / 2f);
            unit(canvas, shadow, x - 12 * PIXELS_PER_WORLD_UNIT, y + 13 * PIXELS_PER_WORLD_UNIT, FLARE_SIZE);
            unit(canvas, softShadow, x, y, SOFT_SHADOW_SIZE);
            float engineX = x - engineOffset, engineY = y + engineOffset;
            color.setColor(0xffffd37f);
            canvas.drawCircle(engineX, engineY, radius, color);
            color.setColor(Color.WHITE);
            canvas.drawCircle(engineX + innerOffset, engineY - innerOffset, radius / 2, color);
            unit(canvas, flare, x, y, FLARE_SIZE);
        }
        canvas.restore();
        canvas.drawColor(0x4d000000);
        if (animate && isShown() && getWindowVisibility() == VISIBLE) postInvalidateOnAnimation();
    }

    private void unit(Canvas canvas, Bitmap bitmap, float x, float y, float size) {
        float half = size / 2;
        sprite.set(x - half, y - half, x + half, y + half);
        canvas.save();
        canvas.rotate(FLIGHT_ANGLE, x, y);
        canvas.drawBitmap(bitmap, null, sprite, image);
        canvas.restore();
    }

    private static double absSin(double time, double scale, double magnitude) {
        return (Math.sin(time / (2 * scale)) + 1) * magnitude / 2;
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
        paint.setColor(Color.BLACK);
        for (int y = 0; y < ROWS; y++) for (int x = 0; x < COLS; x++)
            if (black[y][x]) out.drawRect(x * TILE, y * TILE, (x + 1) * TILE, (y + 1) * TILE, paint);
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
}
