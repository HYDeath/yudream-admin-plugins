package online.yudream.base.plugin.skin.application.service;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.Random;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class TextureImagesTest {

    static byte[] image(String format, int w, int h, boolean noise) throws Exception {
        BufferedImage image = new BufferedImage(w, h, "png".equals(format) ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Random random = new Random(7);
        for (int x = 0; x < w; x++) for (int y = 0; y < h; y++) {
            image.setRGB(x, y, noise ? random.nextInt() | 0xFF000000 : 0xFF336699);
        }
        var out = new ByteArrayOutputStream();
        ImageIO.write(image, format, out);
        return out.toByteArray();
    }

    static String b64(byte[] bytes) { return Base64.getEncoder().encodeToString(bytes); }

    static String rejected(String base64, boolean cape) {
        return assertThrows(IllegalArgumentException.class, () -> TextureImages.validate(base64, cape)).getMessage();
    }

    @Test void realSkinsAndCapesPass() throws Exception {
        byte[] skin = image("png", 64, 64, false);
        assertArrayEquals(skin, TextureImages.validate(b64(skin), false));
        assertDoesNotThrow(() -> TextureImages.validate(b64(image("png", 64, 32, false)), false));
        assertDoesNotThrow(() -> TextureImages.validate(b64(image("png", 128, 128, false)), false), "已支持的高清皮肤");
        assertDoesNotThrow(() -> TextureImages.validate(b64(image("png", 64, 32, false)), true));
        assertDoesNotThrow(() -> TextureImages.validate(b64(image("png", 22, 17, false)), true), "旧版披风");
        assertDoesNotThrow(() -> TextureImages.validate("data:image/png;base64," + b64(skin), false), "data URL 前缀");
    }

    @Test void nonPngFormatsAreRefusedWithAClearMessage() throws Exception {
        assertTrue(rejected(b64(image("jpg", 64, 64, false)), false).contains("不是 PNG"));
        assertTrue(rejected(b64(image("gif", 64, 64, false)), false).contains("不是 PNG"));
        assertTrue(rejected(b64(image("bmp", 64, 64, false)), false).contains("不是 PNG"));
        assertTrue(rejected(b64("not an image at all".getBytes()), false).contains("不是 PNG"));
    }

    @Test void pngSignatureWithBrokenDataIsRefused() throws Exception {
        byte[] png = image("png", 64, 64, false);
        byte[] broken = java.util.Arrays.copyOf(png, 40);
        assertTrue(rejected(b64(broken), false).contains("已损坏"));
    }

    @Test void nonSkinDimensionsAreRefused() throws Exception {
        assertTrue(rejected(b64(image("png", 100, 100, false)), false).contains("64×64 或 64×32"));
        assertTrue(rejected(b64(image("png", 64, 48, false)), false).contains("当前为 64×48"));
        assertTrue(rejected(b64(image("png", 32, 32, false)), false).contains("不是有效的 Minecraft 皮肤"));
        assertTrue(rejected(b64(image("png", 64, 64, false)), true).contains("披风尺寸必须是 64×32"));
    }

    @Test void filesOver200KbAreRefusedBeforeDecoding() throws Exception {
        byte[] big = image("png", 512, 512, true);
        assertTrue(big.length > TextureImages.MAX_BYTES, "噪声图应超过 200KB: " + big.length);
        assertTrue(rejected(b64(big), false).contains("不能超过 200KB"));
        byte[] padded = java.util.Arrays.copyOf(image("png", 64, 64, false), TextureImages.MAX_BYTES + 1);
        assertTrue(rejected(b64(padded), false).contains("不能超过 200KB"));
    }

    @Test void emptyOrInvalidBase64IsRefused() {
        assertTrue(rejected("", false).contains("请选择"));
        assertTrue(rejected("%%%不是base64%%%", false).contains("数据无效"));
    }
}
