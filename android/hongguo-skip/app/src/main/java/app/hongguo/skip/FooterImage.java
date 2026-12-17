package app.hongguo.skip;

/**
 * Recognizes the two in-feed swipe captions and gray chevrons on Hongguo's black
 * ad footer. The masks represent only the shapes of the prompt's text and icon.
 */
final class FooterImage {
    private static final int TEXT_BRIGHTNESS = 185;
    private static final int ICON_BRIGHTNESS = 125;
    private static final double CAPTION_MATCH = .74;
    private static final double ICON_MATCH = .67;
    private static final String[] LEFT_ICON_CAPTION = {
        "...#.........###....#...#....#...#........###...#..............#",
        "...##.....#.#####...#.#.#.#..#.#####..#######..#..#####..####..#",
        "...##.....####..#..#..###.#..#..####....##.....###.......#..#.##",
        "...##.......#.#.#..#.#####..#.######..#######..##..###...####.##",
        "...#####.#########.########.########..########..#.#####..#.#..##",
        "...##.....##....##..#.####...#..####..#######..####...#..#######",
        "...##......#######.##.#.#....#.#.#.....######..########..#######",
        "...##.....#.#...#..#######..###.##....##...##...#..#.#...#.#..##",
        "...##.....#.#####..#..###.#....#####.########...##.#.#...####.##",
        "...##.....#.#####....##.#........#.....######..###.#.#..##..#..#",
        "########..#.#...#..#######..###.####...#....#..#..#####.#.###..#",
        "########....#..##.....#####....#...#...######..#..#####.#.#.#.##"
    };
    private static final String[] LEFT_ICON = {
        ".......##.......",
        ".....######.....",
        "....###..####...",
        "..####.....###..",
        "####........###.",
        "##............##",
        ".......##.......",
        ".....######.....",
        "....###..####...",
        "..####.....###..",
        "####........###.",
        "###...........##"
    };
    private static final String[] RIGHT_ICON_CAPTION = {
        "...#........####....#...#....#.....................##...#...............",
        "...#.....##.#####..#.##.#....#.####..##.#####.#######...#..####..####..#",
        "...#......#.##..#..#.##.##..#..####..####...#....#......##.......#..#.##",
        "...#........#.#.#..###.###..#.#####....##.#.#..######..#.#.####..####.##",
        "...#####.########.########..##.#####.#.##.#.#..#######...#.#..#..#.#..##",
        "...#......##....#..###.###...#.####..##.#.#.#..#######.###.#..#..####.##",
        "...#.......######..#.#.##...#..#.#....#.#.#.#...#####...##.####..####.##",
        "...#......#.#..##..###.###..##.#.#....#.#.#.#..##...#....#.#..#..#.#..##",
        "...#......#.#####....##.##....######..##.##...#######...##.#..#..####.##",
        "...#......#.#####...##..#.......##...#.#.##.#...#####...######...##.#..#",
        "########.##.#...#.####......##.####..#..#.#.#...#...#...#.#####.#.###..#",
        "#........#..#..#......####....##...#...##..##...#####..#..#####...#...##"
    };
    private static final String[] RIGHT_ICON = {
        ".......##.......",
        "......####......",
        "....###..###....",
        "...###....####..",
        "####........###.",
        "##............##",
        "#..............#",
        "......####......",
        ".....##..##.....",
        "...###....###...",
        "..##........##..",
        "###..........###"
    };

    private FooterImage() {}

    static boolean isReady(int[] pixels, int width, int height) {
        return isReady(pixels, width, height, 0);
    }

    /** Reads ARGB pixels for full-width rows firstRow through height - 1. */
    static boolean isReady(int[] pixels, int width, int height, int firstRow) {
        if (width < 320 || height <= width || firstRow < 0 || firstRow >= height
                || pixels.length != (long) width * (height - firstRow)) {
            return false;
        }
        int fromX = width * 18 / 100;
        int toX = width * 82 / 100;
        int lineTop = -1;
        int lineBottom = -1;
        for (int y = Math.max(firstRow, height * 87 / 100); y < height; y++) {
            int count = 0;
            for (int x = fromX; x < toX; x++) {
                if (isInk(pixels[(y - firstRow) * width + x], TEXT_BRIGHTNESS)) {
                    count++;
                }
            }
            if (count >= Math.max(3, width / 200)) {
                if (lineTop < 0) {
                    lineTop = y;
                }
                lineBottom = y;
            } else if (lineTop >= 0 && (y - lineBottom > 1 || y == height - 1)) {
                int lineHeight = lineBottom - lineTop + 1;
                if (lineHeight >= width * .020 && lineHeight <= width * .055
                        && matchesFooter(pixels, width, height, firstRow,
                                fromX, toX, lineTop, lineBottom + 1)) {
                    return true;
                }
                lineTop = -1;
            }
        }
        return false;
    }

    private static boolean matchesFooter(int[] pixels, int width, int height, int firstRow,
            int fromX, int toX, int top, int bottom) {
        int left = -1;
        int previousInk = -1;
        int gapStart = 0;
        int gapEnd = 0;
        for (int x = fromX; x < toX; x++) {
            for (int y = top; y < bottom; y++) {
                if (!isInk(pixels[(y - firstRow) * width + x], ICON_BRIGHTNESS)) {
                    continue;
                }
                if (left < 0) {
                    left = x;
                } else if (x - previousInk - 1 > gapEnd - gapStart) {
                    gapStart = previousInk + 1;
                    gapEnd = x;
                }
                previousInk = x;
                break;
            }
        }
        int right = previousInk + 1;
        if (left < 0 || left + right < width * .86 || left + right > width * 1.14) {
            return false;
        }

        int lineHeight = bottom - top;
        int upperBorder = top - lineHeight;
        int lowerBorder = bottom + lineHeight / 2;
        if (upperBorder < firstRow || lowerBorder >= height) {
            return false;
        }
        for (int x = fromX; x < toX; x += Math.max(1, width / 40)) {
            if (!isDark(pixels[(upperBorder - firstRow) * width + x])
                    || !isDark(pixels[(lowerBorder - firstRow) * width + x])) {
                return false;
            }
        }
        int gap = gapEnd - gapStart;
        int leftWidth = gapStart - left;
        int rightWidth = right - gapEnd;
        return (fitsCaption(width, rightWidth, leftWidth, gap)
                && score(pixels, width, firstRow, left, top, gapStart, bottom,
                    ICON_BRIGHTNESS, LEFT_ICON) >= ICON_MATCH
                && score(pixels, width, firstRow, gapEnd, top, right, bottom,
                    TEXT_BRIGHTNESS, LEFT_ICON_CAPTION) >= CAPTION_MATCH)
                || (fitsCaption(width, leftWidth, rightWidth, gap)
                && score(pixels, width, firstRow, left, top, gapStart, bottom,
                    TEXT_BRIGHTNESS, RIGHT_ICON_CAPTION) >= CAPTION_MATCH
                && score(pixels, width, firstRow, gapEnd, top, right, bottom,
                    ICON_BRIGHTNESS, RIGHT_ICON) >= ICON_MATCH);
    }

    private static boolean fitsCaption(int width, int captionWidth, int iconWidth, int gap) {
        return captionWidth >= width * .185 && captionWidth <= width * .31
                && iconWidth >= captionWidth * .055 && iconWidth <= captionWidth * .145
                && gap >= iconWidth * .38 && gap <= iconWidth * 1.55;
    }

    private static double score(int[] pixels, int width, int firstRow, int left, int top,
            int right, int bottom, int brightness, String[] mask) {
        int inkTop = bottom;
        int inkBottom = top;
        int inkLeft = right;
        int inkRight = left;
        for (int y = top; y < bottom; y++) {
            for (int x = left; x < right; x++) {
                if (isInk(pixels[(y - firstRow) * width + x], brightness)) {
                    inkTop = Math.min(inkTop, y);
                    inkBottom = y + 1;
                    inkLeft = Math.min(inkLeft, x);
                    inkRight = Math.max(inkRight, x + 1);
                }
            }
        }
        if (inkBottom <= inkTop) {
            return 0;
        }

        int maskWidth = mask[0].length();
        int maskHeight = mask.length;
        int agreement = 0;
        int totalInk = 0;
        for (int row = 0; row < maskHeight; row++) {
            int y0 = inkTop + row * (inkBottom - inkTop) / maskHeight;
            int y1 = inkTop + (row + 1) * (inkBottom - inkTop) / maskHeight;
            y1 = Math.max(y0 + 1, y1);
            for (int col = 0; col < maskWidth; col++) {
                int x0 = inkLeft + col * (inkRight - inkLeft) / maskWidth;
                int x1 = inkLeft + (col + 1) * (inkRight - inkLeft) / maskWidth;
                x1 = Math.max(x0 + 1, x1);
                int ink = 0;
                for (int y = y0; y < y1; y++) {
                    for (int x = x0; x < x1; x++) {
                        if (isInk(pixels[(y - firstRow) * width + x], brightness)) {
                            ink++;
                        }
                    }
                }
                boolean actual = ink * 3 >= (x1 - x0) * (y1 - y0);
                boolean expected = mask[row].charAt(col) == '#';
                if (actual) {
                    totalInk++;
                }
                if (expected) {
                    totalInk++;
                    if (actual) {
                        agreement++;
                    }
                }
            }
        }
        return 2.0 * agreement / totalInk;
    }

    private static boolean isInk(int color, int brightness) {
        int red = (color >>> 16) & 255;
        int green = (color >>> 8) & 255;
        int blue = color & 255;
        int minimum = Math.min(red, Math.min(green, blue));
        return minimum >= brightness && Math.max(red, Math.max(green, blue)) - minimum <= 40;
    }

    private static boolean isDark(int color) {
        return ((color >>> 16) & 255) <= 35 && ((color >>> 8) & 255) <= 35
                && (color & 255) <= 35;
    }
}
