package online.yudream.base.plugin.skin.application.service;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.Base64;
import java.util.Iterator;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

/**
 * 上传材质校验：只接受真正的 Minecraft 皮肤 / 披风 PNG。所有上传入口（官网个人中心 / 衣柜、启动器、管理端）
 * 都经 {@link YuDreamSkinAppService#saveUploadedTexture}，在这里统一校验，按顺序：
 * 大小 ≤ 200KB → PNG 文件头 → 能按 PNG 解码 → 尺寸（皮肤 64×64 / 64×32 及其高清整数倍，披风 64×32 及其整数倍或旧版 22×17 倍数）。
 */
final class TextureImages {

    static final int MAX_BYTES = 200 * 1024;
    static final int MAX_EDGE = 1024;
    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};

    private TextureImages() {
    }

    /** 解码 base64 并校验；返回 PNG 字节。 */
    static byte[] validate(String base64, boolean cape) {
        String kind = cape ? "披风" : "皮肤";
        if (base64 == null || base64.isBlank()) {
            throw new IllegalArgumentException("请选择要上传的" + kind + "文件");
        }
        String text = base64.trim();
        int comma = text.indexOf(',');
        if (text.startsWith("data:") && comma > 0) text = text.substring(comma + 1);
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(text.replaceAll("\\s", ""));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(kind + "文件数据无效，请重新选择文件");
        }
        validate(bytes, cape);
        return bytes;
    }

    static void validate(byte[] bytes, boolean cape) {
        String kind = cape ? "披风" : "皮肤";
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("请选择要上传的" + kind + "文件");
        }
        if (bytes.length > MAX_BYTES) {
            throw new IllegalArgumentException(kind + "文件不能超过 200KB（当前 " + ((bytes.length + 1023) / 1024) + "KB）");
        }
        if (!isPng(bytes)) {
            throw new IllegalArgumentException("只能上传 PNG 格式的" + kind + "文件，该文件不是 PNG 图片");
        }
        BufferedImage image = decodePng(bytes);
        if (image == null) {
            throw new IllegalArgumentException("PNG 文件已损坏或无法解析，请重新导出" + kind);
        }
        int w = image.getWidth();
        int h = image.getHeight();
        boolean hdWidth = w >= 64 && w % 64 == 0 && w <= MAX_EDGE;
        if (cape) {
            boolean capeOk = hdWidth && h * 2 == w
                    || w % 22 == 0 && h % 17 == 0 && w / 22 == h / 17 && w <= MAX_EDGE;
            if (!capeOk) {
                throw new IllegalArgumentException("这不是有效的披风：披风尺寸必须是 64×32（或其整数倍），当前为 " + w + "×" + h);
            }
            return;
        }
        boolean skinOk = hdWidth && (h == w || h * 2 == w);
        if (!skinOk) {
            throw new IllegalArgumentException("这不是有效的 Minecraft 皮肤：皮肤尺寸必须是 64×64 或 64×32（高清皮肤为其整数倍），当前为 " + w + "×" + h);
        }
    }

    static boolean isPng(byte[] bytes) {
        if (bytes == null || bytes.length < PNG_SIGNATURE.length) return false;
        for (int i = 0; i < PNG_SIGNATURE.length; i++) {
            if (bytes[i] != PNG_SIGNATURE[i]) return false;
        }
        return true;
    }

    /** 只用 PNG 解码器（ImageIO.read 会接受 JPEG / GIF / BMP）。 */
    private static BufferedImage decodePng(byte[] bytes) {
        Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName("png");
        if (!readers.hasNext()) return null;
        ImageReader reader = readers.next();
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            reader.setInput(input, true, true);
            if (reader.getWidth(0) > MAX_EDGE || reader.getHeight(0) > MAX_EDGE) {
                return null;
            }
            return reader.read(0);
        } catch (Exception | LinkageError e) {
            return null;
        } finally {
            reader.dispose();
        }
    }
}
