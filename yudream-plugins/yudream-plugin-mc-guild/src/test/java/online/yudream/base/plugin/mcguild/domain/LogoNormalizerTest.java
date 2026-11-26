package online.yudream.base.plugin.mcguild.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import online.yudream.base.plugin.mcguild.domain.valobj.LogoRules;
import online.yudream.base.plugin.mcguild.infrastructure.image.LogoNormalizer;

/** LOGO 上传的体积/类型/分辨率拒绝与统一压缩。 */
class LogoNormalizerTest {

    private static byte[] png(int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D graphics = image.createGraphics();
        graphics.setColor(java.awt.Color.ORANGE);
        graphics.fillRect(0, 0, width, height);
        graphics.dispose();
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        ImageIO.write(image, "png", buffer);
        return buffer.toByteArray();
    }

    @Test
    void acceptsPngAndScalesToMaxEdge() throws Exception {
        byte[] source = png(800, 400);
        LogoRules rules = new LogoRules(2 * 1024 * 1024, 256, 16_000_000L, List.of(LogoRules.PNG));
        LogoNormalizer.NormalizedLogo result = LogoNormalizer.normalize(source, rules);
        assertEquals(256, result.width());
        assertEquals(128, result.height());
        assertEquals(LogoRules.PNG, result.contentType());
        // 输出是真正的 PNG（魔数校验，而不是只信 content type）
        assertEquals(LogoRules.PNG, LogoNormalizer.detectType(result.data()));
    }

    @Test
    void rejectsOversizedBytes() throws Exception {
        byte[] source = png(64, 64);
        LogoRules rules = new LogoRules(32, 256, 16_000_000L, List.of(LogoRules.PNG));
        var error = assertThrows(LogoNormalizer.LogoRejectedException.class,
                () -> LogoNormalizer.normalize(source, rules));
        assertTrue(error.getMessage().contains("体积"));
    }

    @Test
    void rejectsDisallowedType() throws Exception {
        byte[] source = png(32, 32);
        LogoRules pngOnly = new LogoRules(2 * 1024 * 1024, 256, 16_000_000L, List.of(LogoRules.PNG));
        // 伪造 Content-Type 没用：按字节识别为 PNG，但白名单只有 JPEG 时拒绝
        LogoRules jpegOnly = new LogoRules(2 * 1024 * 1024, 256, 16_000_000L, List.of(LogoRules.JPEG));
        var error = assertThrows(LogoNormalizer.LogoRejectedException.class,
                () -> LogoNormalizer.normalize(source, jpegOnly));
        assertTrue(error.getMessage().contains("image/jpeg"));
        // 正常白名单下仍可通过
        assertEquals(LogoRules.PNG, LogoNormalizer.normalize(source, pngOnly).contentType());
    }

    @Test
    void rejectsNonImagePayload() {
        byte[] notImage = "<?php echo 1; ?>".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var error = assertThrows(LogoNormalizer.LogoRejectedException.class,
                () -> LogoNormalizer.normalize(notImage, LogoRules.defaults()));
        assertTrue(error.getMessage().contains("格式"));
    }

    @Test
    void rejectsEmptyUpload() {
        assertThrows(LogoNormalizer.LogoRejectedException.class,
                () -> LogoNormalizer.normalize(new byte[0], LogoRules.defaults()));
        assertThrows(LogoNormalizer.LogoRejectedException.class,
                () -> LogoNormalizer.normalize(null, LogoRules.defaults()));
    }

    @Test
    void rejectsPixelBomb() throws Exception {
        byte[] wide = png(4000, 10);
        // 正常规则下这不是问题；把像素总量上限压到很低时应当拒绝
        LogoRules strict = new LogoRules(2 * 1024 * 1024, 256, 1000L, List.of(LogoRules.PNG));
        var error = assertThrows(LogoNormalizer.LogoRejectedException.class,
                () -> LogoNormalizer.normalize(wide, strict));
        assertTrue(error.getMessage().contains("分辨率"));
    }

    @Test
    void detectTypeRecognisesKnownFormats() throws Exception {
        assertEquals(LogoRules.PNG, LogoNormalizer.detectType(png(8, 8)));
        byte[] jpegHeader = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0x10, 'J', 'F', 'I', 'F', 0, 0};
        assertEquals(LogoRules.JPEG, LogoNormalizer.detectType(jpegHeader));
        byte[] webpHeader = {'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'E', 'B', 'P'};
        assertEquals(LogoRules.WEBP, LogoNormalizer.detectType(webpHeader));
        assertEquals("", LogoNormalizer.detectType(new byte[]{1, 2, 3}));
    }
}
