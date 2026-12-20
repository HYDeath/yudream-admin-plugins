package online.yudream.base.plugin.skin.interfaces.http;

import java.awt.image.BufferedImage;

/** 从像素判断手臂粗细：纤细皮肤不使用右臂最后两列（x=54..55），这里是透明或纯黑。 */
final class SkinArms {

    private SkinArms() {
    }

    static boolean slim(BufferedImage skin) {
        int k = skin.getWidth() / 64;
        if (k < 1 || skin.getHeight() != skin.getWidth()) return false; // 旧版 64x32 只有粗手臂
        return unused(skin, 54 * k, 20 * k, 2 * k, 12 * k) && unused(skin, 46 * k, 52 * k, 2 * k, 12 * k);
    }

    private static boolean unused(BufferedImage skin, int x, int y, int w, int h) {
        int first = skin.getRGB(x, y);
        boolean clear = (first >>> 24) == 0;
        if (!clear && (first & 0xFFFFFF) != 0) return false;
        for (int dy = 0; dy < h; dy++) {
            for (int dx = 0; dx < w; dx++) {
                int rgb = skin.getRGB(x + dx, y + dy);
                if (clear ? (rgb >>> 24) != 0 : rgb != first) return false;
            }
        }
        return true;
    }
}
