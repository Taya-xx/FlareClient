package io.github.tayaxx.mindustrylauncher;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

final class LoadingSkeleton extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int rows;
    private final float density;
    private ValueAnimator pulse;

    LoadingSkeleton(Context context, int rows) {
        super(context);
        this.rows = rows;
        density = getResources().getDisplayMetrics().density;
        paint.setColor(0xff454e60);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override protected void onMeasure(int width, int height) {
        setMeasuredDimension(MeasureSpec.getSize(width), resolveSize(Math.round(rows * 15 * density), height));
    }

    @Override protected void onDraw(Canvas canvas) {
        for (int row = 0; row < rows; row++) {
            float y = (3 + row * 15) * density;
            float length = getWidth() * (row % 2 == 0 ? .82f : .56f);
            canvas.drawRoundRect(0, y, length, y + 8 * density, 4 * density, 4 * density, paint);
        }
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (!visible) stop();
        else if (pulse == null && ValueAnimator.areAnimatorsEnabled()) {
            pulse = ValueAnimator.ofInt(140, 255);
            pulse.setDuration(720);
            pulse.setRepeatMode(ValueAnimator.REVERSE);
            pulse.setRepeatCount(ValueAnimator.INFINITE);
            pulse.addUpdateListener(animation -> {
                paint.setAlpha((int)animation.getAnimatedValue());
                invalidate();
            });
            pulse.start();
        }
    }

    @Override protected void onDetachedFromWindow() {
        stop();
        super.onDetachedFromWindow();
    }

    private void stop() {
        if (pulse == null) return;
        pulse.cancel();
        pulse = null;
        paint.setAlpha(255);
    }
}
