package app.qingping.android;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;

/** Match four printed Chinese glyphs in a small, high-contrast line. No general-purpose OCR. */
final class SkipImage {
    private static final int COLS = 80, ROWS = 20;
    private static final int[] INK = glyphs();

    private static int[] glyphs() {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setTextSize(64);
        paint.setColor(Color.WHITE);
        String words = "跳过广告";
        Rect box = new Rect();
        paint.getTextBounds(words, 0, words.length(), box);
        Bitmap mask = Bitmap.createBitmap(box.width(), box.height(), Bitmap.Config.ARGB_8888);
        new Canvas(mask).drawText(words, -box.left, -box.top, paint);
        int[] values = new int[COLS * ROWS];
        for (int y = 0; y < ROWS; y++) {
            for (int x = 0; x < COLS; x++) {
                int alpha = Color.alpha(mask.getPixel((2*x+1)*box.width()/(2*COLS), (2*y+1)*box.height()/(2*ROWS)));
                values[y*COLS+x] = alpha >= 165 ? 1 : alpha <= 30 ? -1 : 0;
            }
        }
        mask.recycle();
        return values;
    }

    static Rect find(Bitmap screen) {
        int w = screen.getWidth(), h = screen.getHeight();
        if (w < 320 || w > 4096 || h < w || h > 4*w) return null;
        int left = w * 56 / 100, top = h * 3 / 100;
        int width = w - left, height = h * 21 / 100;
        int[] pixels = new int[width * height];
        Bitmap readable = screen;
        if (screen.getConfig() == Bitmap.Config.HARDWARE) {
            readable = screen.copy(Bitmap.Config.ARGB_8888, false);
            if (readable == null) return null;
        }
        try {
            readable.getPixels(pixels, 0, width, left, top, width, height);
        } finally {
            if (readable != screen) readable.recycle();
        }
        int first = -1, last = -1;
        int[] columns = new int[COLS];
        int bands = 0;
        for (int y = 0; y < height; y++) {
            int edges = 0, previous = 0;
            for (int i = y * width; i < (y+1)*width; i++) {
                int p = pixels[i];
                int value = (((p >> 16) & 255) + 2*((p >> 8) & 255) + (p & 255)) / 4;
                pixels[i] = value;
                if (Math.abs(previous - value) >= 17) edges++;
                previous = value;
            }
            if (edges >= 9) {
                if (first < 0) first = y;
                last = y;
            }
            if (first < 0 || y - last < 3) continue;
            int size = last - first + 1;
            if (size >= w * .018 && size <= w * .060 && ++bands <= 6) {
                Rect hit = findLine(pixels, width, first, size, columns);
                if (hit != null) {
                    hit.offset(left, top);
                    return hit;
                }
            }
            first = -1;
        }
        return null;
    }

    private static Rect findLine(int[] gray, int stride, int y, int h, int[] columns) {
        int step = Math.max(1, h / 22);
        for (int scale : new int[]{425, 415, 435, 405, 445, 455, 465}) {
            int w = (h * scale + 50) / 100;
            for (int i = 0; i < COLS; i++) columns[i] = (2*i+1)*w/(2*COLS);
            for (int x = stride - w - 1; x >= 0; x -= step) {
                if (!matches(gray, stride, x, y, h, columns, 4)) continue;
                if (matches(gray, stride, x, y, h, columns, 1)
                        && clearEnd(gray, stride, x+w, y, h)) return new Rect(x, y, x+w, y+h);
            }
        }
        return null;
    }

    // Reject longer labels, for example 跳过广告设置.
    private static boolean clearEnd(int[] gray, int stride, int right, int y, int h) {
        int start = right + h/7, end = Math.min(stride, right + h/2);
        if (end <= start) return false;
        int changes = 0;
        for (int row = y; row < y + h; row++) {
            for (int col = start; col < end; col++) {
                int i = row*stride + col;
                if (Math.abs(gray[i] - gray[i-1]) >= 17) changes++;
            }
        }
        return changes < h / 2;
    }

    // A match needs independent contrast in each character, with the same polarity.
    private static boolean matches(int[] gray, int stride, int x, int y, int h, int[] columns, int step) {
        int sign = 0;
        for (int glyph = 3; glyph >= 0; glyph--) {
            int a = 0, b = 0, na = 0, nb = 0, square = 0;
            for (int row = 0; row < ROWS; row += step == 1 ? 1 : 2) {
                int pos = (y + (2*row+1)*h/(2*ROWS))*stride + x;
                for (int col = glyph*20 + (step == 1 ? 0 : (row/2)%step); col < (glyph+1)*20; col += step) {
                    int mask = INK[row*COLS+col];
                    if (mask == 0) continue;
                    int value = gray[pos+columns[col]];
                    square += value*value;
                    if (mask > 0) { a += value; na++; }
                    else { b += value; nb++; }
                }
            }
            if (na == 0 || nb == 0) return false;
            double delta = (double) a / na - (double) b / nb;
            if (Math.abs(delta) < (step == 1 ? 15 : 9) || sign * delta < 0) return false;
            sign = delta > 0 ? 1 : -1;
            double n = na + nb;
            double variance = square - (double)(a+b)*(a+b) / n;
            double between = delta * delta * na * nb / n;
            if (between < variance * (step == 1 ? .24 : .08)) return false;
        }
        return true;
    }
}
