package app.hongguo.skip;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

public final class FooterImageCheck {
    public static void main(String[] args) throws Exception {
        verifyText("上滑继续看短剧", FooterText.State.READY);
        verifyText("⌃ 上滑继续观看短剧", FooterText.State.READY);
        verifyText("上滑继续观看短剧 ⌃", FooterText.State.READY);
        verifyText("7秒后可继续上滑观看短剧", FooterText.State.COUNTDOWN);
        verifyText("１ 秒后可继续上滑观看短剧 ⌃", FooterText.State.COUNTDOWN);
        verifyText("0秒后可继续上滑观看短剧", FooterText.State.COUNTDOWN);
        verifyText("上滑锁定倍速", FooterText.State.NONE);
        verifyText("上滑观看下一集", FooterText.State.NONE);
        verifyText("点击进入游戏", FooterText.State.NONE);
        verifyText("字幕：上滑继续看短剧", FooterText.State.NONE);
        verifyText(null, FooterText.State.NONE);
        BufferedImage countdown = ImageIO.read(new File(args[0]));
        BufferedImage ready = ImageIO.read(new File(args[1]));
        verify("countdown", countdown, false);
        verify("ready", ready, true);
        for (int width : new int[] {480, 720, 1080, 1440}) {
            verify("countdown scaled to " + width, scale(countdown, width), false);
            verify("ready scaled to " + width, scale(ready, width), true);
        }
        verify("ready with top and bottom window insets removed",
                ready.getSubimage(0, 90, ready.getWidth(), ready.getHeight() - 108), true);
        verify("ready with extra navigation space", withBottomPadding(ready), true);
        verify("countdown text with the ready chevrons", countdownWithChevrons(countdown, ready), false);
        verify("ready text without the chevrons", withChevronRemoved(ready), false);
        verify("plain black", new BufferedImage(720, 1600, BufferedImage.TYPE_INT_RGB), false);
        if (args.length == 3) {
            verifyPhoneCaptures(new File(args[2]));
        }
    }

    private static void verifyText(String label, FooterText.State expected) {
        FooterText.State actual = FooterText.classify(label);
        if (actual != expected) {
            throw new AssertionError(label + " should be " + expected + " but is " + actual);
        }
        System.out.println("PASS text " + label);
    }

    private static void verify(String name, BufferedImage image, boolean expected) {
        int width = image.getWidth();
        int height = image.getHeight();
        int firstRow = height * 84 / 100;
        int[] pixels = image.getRGB(0, firstRow, width, height - firstRow, null, 0, width);
        boolean actual = FooterImage.isReady(pixels, width, height, firstRow);
        if (actual != expected) {
            throw new AssertionError(name + " should be " + expected + " but is " + actual);
        }
        System.out.println("PASS " + name);
    }

    private static BufferedImage scale(BufferedImage source, int width) {
        int height = source.getHeight() * width / source.getWidth();
        BufferedImage target = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = target.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        graphics.drawImage(source, 0, 0, width, height, null);
        graphics.dispose();
        return target;
    }

    private static void verifyPhoneCaptures(File captures) throws Exception {
        for (int shot = 1; shot <= 6; shot++) {
            String filename = "shot-" + shot + ".png";
            BufferedImage image = ImageIO.read(new File(captures, filename));
            boolean expected = shot == 3 || shot == 4;
            verify(filename, image, expected);
            for (int width : new int[] {480, 720, 1080}) {
                verify(filename + " scaled to " + width, scale(image, width), expected);
            }
        }
        verify("normal playback", ImageIO.read(new File(captures, "initial.png")), false);
    }

    private static BufferedImage withBottomPadding(BufferedImage ready) {
        BufferedImage image = new BufferedImage(ready.getWidth(), ready.getHeight() + 50,
                BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.drawImage(ready, 0, 0, null);
        graphics.dispose();
        return image;
    }

    private static BufferedImage countdownWithChevrons(BufferedImage countdown, BufferedImage ready) {
        BufferedImage result = new BufferedImage(1200, 2670, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = result.createGraphics();
        graphics.drawImage(ready, 0, 0, null);
        graphics.setColor(Color.BLACK);
        graphics.fillRect(475, 2560, 520, 80);
        graphics.drawImage(countdown.getSubimage(325, 2560, 485, 52), 486, 2586, null);
        graphics.dispose();
        return result;
    }

    private static BufferedImage withChevronRemoved(BufferedImage ready) {
        BufferedImage result = new BufferedImage(ready.getWidth(), ready.getHeight(),
                BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = result.createGraphics();
        graphics.drawImage(ready, 0, 0, null);
        graphics.setColor(Color.BLACK);
        graphics.fillRect(427, 2585, 45, 50);
        graphics.dispose();
        return result;
    }
}
