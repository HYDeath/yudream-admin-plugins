package online.yudream.base.plugin.skin.application.service;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.Base64;

/** 用户上传材质的尺寸 / 大小校验（公共皮肤库只收合法的皮肤与披风）。 */
final class TextureImages {

    static final int MAX_BYTES = 1024 * 1024;

    private TextureImages() {
    }

    static void validate(String base64, boolean cape) {
        if (base64 == null || base64.isBlank()) {
            throw new IllegalArgumentException("材质 base64 不能为空");
        }
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(base64.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("材质 base64 无效");
        }
        if (bytes.length > MAX_BYTES) {
            throw new IllegalArgumentException("材质文件不能超过 1MB");
        }
        BufferedImage image;
        try {
            image = ImageIO.read(new ByteArrayInputStream(bytes));
        } catch (Exception e) {
            image = null;
        }
        if (image == null) {
            throw new IllegalArgumentException("材质必须是 PNG 图像");
        }
        int w = image.getWidth();
        int h = image.getHeight();
        boolean skinOk = w % 64 == 0 && w <= 1024 && (h == w || h * 2 == w);
        boolean capeOk = (w % 64 == 0 && w <= 1024 && h * 2 == w) || (w % 22 == 0 && h % 17 == 0 && w / 22 == h / 17 && w <= 1024);
        if (cape ? !capeOk : !skinOk) {
            throw new IllegalArgumentException("尺寸 " + w + "×" + h + " 不是有效的" + (cape ? "披风" : "皮肤"));
        }
    }
}
