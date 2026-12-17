package cn.bandlink.guard;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** The marker and threshold share the same relative-signal scale. */
final class SignalScale extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp;
    private Integer reading;
    private int threshold;
    SignalScale(Context context) {
        super(context);
        dp = getResources().getDisplayMetrics().density;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }
    void update(Integer reading, int threshold) {
        if (java.util.Objects.equals(this.reading, reading) && this.threshold == threshold) return;
        this.reading = reading;
        this.threshold = threshold;
        invalidate();
    }
    private float x(int value) {
        return 6 * dp + (getWidth() - 12 * dp) * Math.max(0, Math.min(30, value + 30)) / 30f;
    }
    @Override protected void onDraw(Canvas c) {
        float y = 17 * dp;
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(3 * dp);
        paint.setColor(0xff826b88);
        c.drawLine(x(-30), y, x(0), y, paint);
        paint.setColor(0xffff977c);
        c.drawLine(x(-30), y, x(threshold), y, paint);
        paint.setStrokeWidth(dp);
        for (int value = -30; value <= 0; value += 2) {
            paint.setColor(0xffac99ae);
            c.drawLine(x(value), y + 5*dp, x(value), y + (value % 10 == 0 ? 11 : 8)*dp, paint);
        }
        paint.setColor(0xffff977c);
        c.drawLine(x(threshold), y - 9*dp, x(threshold), y + 3*dp, paint);
        if (reading != null) {
            paint.setColor(0xff291d39);
            c.drawCircle(x(reading), y, 6*dp, paint);
            paint.setColor(0xffffd599);
            c.drawCircle(x(reading), y, 4*dp, paint);
        }
    }
}
