package app.hongguo.skip;

import java.util.regex.Pattern;

final class FooterText {
    enum State { NONE, COUNTDOWN, READY }

    private static final Pattern SPACING_AND_ARROWS = Pattern.compile("[\\s\\p{Z}↑⌃︿⏫⇧∧^]+");
    private static final Pattern COUNTDOWN = Pattern.compile(
            "[0-9０-９]{1,3}秒后可(?:继续上滑观看|继续上滑看|上滑继续观看|上滑继续看|上滑观看|上滑看)短剧");

    static State classify(CharSequence label) {
        if (label == null || label.length() > 48) return State.NONE;
        String text = SPACING_AND_ARROWS.matcher(label).replaceAll("");
        if (text.equals("上滑继续看短剧") || text.equals("上滑继续观看短剧")) return State.READY;
        if (COUNTDOWN.matcher(text).matches()) return State.COUNTDOWN;
        return State.NONE;
    }

    private FooterText() {}
}
