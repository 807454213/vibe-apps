package app.qingping.android;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import java.lang.reflect.Method;

/** Synthetic font fixtures. Does not start an accessibility service or acquire a window. */
public final class ImageCheck {
    static int checks;
    public static void main(String[] args) throws Exception {
        // Standalone app_process does not have the application font map on newer devices.
        if (Typeface.DEFAULT == null) {
            Method init = Typeface.class.getDeclaredMethod("loadPreinstalledSystemFontMap");
            init.setAccessible(true);
            init.invoke(null);
        }
        if (Typeface.DEFAULT == null) throw new AssertionError("No test typeface");
        check("1 跳过广告", 1200, 218, true, true);
        check("5 跳过广告", 1080, 185, true, true);
        check("跳过广告", 1200, 216, false, true);
        check("跳过广告", 1200, 1690, true, false);
        check("开心收下", 1200, 218, true, false);
        check("跳过登录", 1200, 218, true, false);
        check("跳过广告设置", 1200, 218, true, false);
        check("跳过教程", 1200, 218, true, false);
        check("跳转至详情页", 1200, 218, true, false);
        check("1 跳过", 1200, 218, true, false);
        check("携程旅行", 1200, 218, true, false);
        check("", 1200, 218, true, false);
        System.out.println(checks + " local image detection checks passed.");
    }

    private static void check(String text, int width, int centerY, boolean light, boolean expect) {
        Bitmap image = Bitmap.createBitmap(width, width*2670/1200, Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(image);
            canvas.drawColor(light ? 0xffcbc1b2 : 0xfffafafa);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(light ? Color.WHITE : 0xff555555);
            paint.setTextSize(Math.round(width*.035f));
            paint.setTextAlign(Paint.Align.RIGHT);
            canvas.drawText(text, width*.933f, centerY + width*.014f, paint);
            Rect result = SkipImage.find(image);
            checks++;
            if (expect != (result != null) || (result != null && (Math.abs(result.centerY()-centerY)>10
                    || result.centerX() < width*.80 || result.centerX() > width*.92))) {
                throw new AssertionError("Unexpected image result " + checks + ": " + result);
            }
        } finally {
            image.recycle();
        }
    }
}
