package io.github.tayaxx.mindustrylauncher;

import android.graphics.*;
import android.graphics.drawable.Drawable;

final class LauncherIcon extends Drawable {
    private final String name;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    LauncherIcon(String name, int color, int size) {
        this.name = name;
        paint.setColor(color);
        paint.setStrokeWidth(1.7f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        setBounds(0, 0, size, size);
    }

    @Override public void draw(Canvas c) {
        c.save();
        c.translate(getBounds().left, getBounds().top);
        c.scale(getBounds().width() / 24f, getBounds().height() / 24f);
        paint.setStyle(Paint.Style.STROKE);
        switch (name) {
            case "home":
                lines(c, 3, 11, 12, 4, 21, 11, 18.5f, 11, 18.5f, 20, 14.5f, 20, 14.5f, 15, 9.5f, 15, 9.5f, 20, 5.5f, 20, 5.5f, 11, 3, 11);
                break;
            case "profiles":
                for (int y : new int[]{4, 14}) for (int x : new int[]{4, 14}) c.drawRoundRect(x, y, x + 6, y + 6, 1, 1, paint);
                break;
            case "user":
                c.drawCircle(12, 7.1f, 3.35f, paint);
                c.drawArc(4.5f, 13, 19.5f, 27, 180, 180, false, paint);
                break;
            case "settings":
                for (int i = 0; i < 8; i++) {
                    c.save(); c.rotate(45 * i, 12, 12); c.drawLine(12, 3.4f, 12, 5.4f, paint); c.restore();
                }
                c.drawCircle(12, 12, 6.6f, paint); c.drawCircle(12, 12, 2.7f, paint);
                break;
            case "play":
                paint.setStyle(Paint.Style.FILL);
                lines(c, 8, 4.2f, 20, 12, 8, 19.8f, 8, 4.2f);
                break;
            case "plus":
                c.drawLine(5, 12, 19, 12, paint); c.drawLine(12, 5, 12, 19, paint);
                break;
            case "chevron":
                lines(c, 6, 9, 12, 15, 18, 9);
                break;
            case "chevron-up":
                lines(c, 6, 15, 12, 9, 18, 15);
                break;
            case "close":
                c.drawLine(6, 6, 18, 18, paint); c.drawLine(18, 6, 6, 18, paint);
                break;
            default:
                c.drawRoundRect(7, 7, 19, 20, 2, 2, paint); lines(c, 4, 16, 4, 4, 15, 4);
                break;
        }
        c.restore();
    }

    private void lines(Canvas canvas, float... points) {
        Path path = new Path(); path.moveTo(points[0], points[1]);
        for (int i = 2; i < points.length; i += 2) path.lineTo(points[i], points[i + 1]);
        canvas.drawPath(path, paint);
    }

    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
