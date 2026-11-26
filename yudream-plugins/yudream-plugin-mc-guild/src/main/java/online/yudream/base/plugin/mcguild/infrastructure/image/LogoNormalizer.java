package online.yudream.base.plugin.mcguild.infrastructure.image;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Locale;
import javax.imageio.ImageIO;
import online.yudream.base.plugin.mcguild.domain.valobj.LogoRules;

/**
 * 公会 LOGO 的格式校验与压缩。
 *
 * <p>校验顺序刻意是「先看字节、再解码」：</p>
 * <ol>
 *   <li>长度超过上限直接拒绝（不解码，避免大文件占内存）；</li>
 *   <li>按魔数识别真实格式（不信任 Content-Type 与扩展名）；</li>
 *   <li>解码后用宽高乘积挡住「解压炸弹」；</li>
 *   <li>等比缩放到边长上限并统一输出 PNG，透明通道保留。</li>
 * </ol>
 *
 * <p>输出统一 PNG 的原因：WebP/JPEG 在浏览器端还要再解码一次，而 LOGO 是小图，
 * PNG 无损且体积可控；统一格式也让对象存储里的键名与 Content-Type 一一对应。</p>
 */
public final class LogoNormalizer {

    /** PNG 头：89 50 4E 47 0D 0A 1A 0A。 */
    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
    /** JPEG 头：FF D8 FF。 */
    private static final byte[] JPEG_SIGNATURE = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};

    private LogoNormalizer() {
    }

    /**
     * 预热 AWT 图像子系统。无头环境下解码 PNG/JPEG 仍可用，但首次调用会初始化
     * 图形环境；放在启用阶段一次办好，避免首个上传请求承担初始化延迟。
     */
    public static void warmUp() {
        try {
            java.awt.image.BufferedImage probe = new java.awt.image.BufferedImage(2, 2,
                    java.awt.image.BufferedImage.TYPE_INT_ARGB);
            java.awt.Graphics2D graphics = probe.createGraphics();
            graphics.dispose();
        } catch (Throwable ignored) {
            // 无图形环境时镜像缩放走 ImageIO 原生解码路径，失败不影响后续请求
        }
    }

    /** 上传校验失败：消息直接给到前端。 */
    public static final class LogoRejectedException extends RuntimeException {
        public LogoRejectedException(String message) {
            super(message);
        }
    }

    public record NormalizedLogo(String contentType, byte[] data, int width, int height) {
    }

    /**
     * 识别真实图片类型；无法识别返回空串。
     */
    public static String detectType(byte[] data) {
        if (data == null || data.length < 12) {
            return "";
        }
        if (startsWith(data, PNG_SIGNATURE)) {
            return LogoRules.PNG;
        }
        if (startsWith(data, JPEG_SIGNATURE)) {
            return LogoRules.JPEG;
        }
        // WebP: "RIFF" .... "WEBP"
        if (data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F'
                && data[8] == 'W' && data[9] == 'E' && data[10] == 'B' && data[11] == 'P') {
            return LogoRules.WEBP;
        }
        return "";
    }

    /**
     * 校验并压缩；不合法时抛 {@link LogoRejectedException}，消息是面向用户的中文。
     */
    public static NormalizedLogo normalize(byte[] data, LogoRules rules) {
        LogoRules effective = rules == null ? LogoRules.defaults() : rules;
        if (data == null || data.length == 0) {
            throw new LogoRejectedException("请选择要上传的图片");
        }
        if (data.length > effective.maxBytes()) {
            throw new LogoRejectedException("图片体积超过上限 " + readableSize(effective.maxBytes())
                    + "，请压缩后再上传");
        }
        String type = detectType(data);
        if (type.isEmpty()) {
            throw new LogoRejectedException("只支持 " + effective.allowedTypesText() + " 格式的图片");
        }
        if (!effective.allows(type)) {
            throw new LogoRejectedException("不允许上传 " + type + " 格式，只支持 " + effective.allowedTypesText());
        }
        BufferedImage image;
        try {
            image = ImageIO.read(new ByteArrayInputStream(data));
        } catch (Exception e) {
            throw new LogoRejectedException("图片已损坏或无法解析");
        }
        if (image == null || image.getWidth() <= 0 || image.getHeight() <= 0) {
            throw new LogoRejectedException("图片已损坏或无法解析");
        }
        long pixels = (long) image.getWidth() * image.getHeight();
        if (pixels > effective.maxPixelCount()) {
            throw new LogoRejectedException("图片分辨率过大（" + image.getWidth() + "×" + image.getHeight() + "）");
        }
        BufferedImage scaled = image;
        int longest = Math.max(image.getWidth(), image.getHeight());
        if (longest > effective.maxPixels()) {
            double ratio = (double) effective.maxPixels() / longest;
            int width = Math.max(1, (int) Math.round(image.getWidth() * ratio));
            int height = Math.max(1, (int) Math.round(image.getHeight() * ratio));
            scaled = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            Graphics2D graphics = scaled.createGraphics();
            try {
                graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                        RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                graphics.drawImage(image, 0, 0, width, height, null);
            } finally {
                graphics.dispose();
            }
        }
        // 先画到 ARGB 画布再编码：部分源图是索引色，直接写 PNG 会出现偏色。
        BufferedImage output = new BufferedImage(scaled.getWidth(), scaled.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = output.createGraphics();
        try {
            graphics.drawImage(scaled, 0, 0, null);
        } finally {
            graphics.dispose();
        }
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try {
            ImageIO.write(output, "png", buffer);
        } catch (Exception e) {
            throw new LogoRejectedException("图片处理失败，请更换图片重试");
        }
        return new NormalizedLogo(LogoRules.PNG, buffer.toByteArray(), output.getWidth(), output.getHeight());
    }

    public static String readableSize(int bytes) {
        if (bytes >= 1024 * 1024) {
            return String.format(Locale.ROOT, "%.0f MB", bytes / 1024.0 / 1024.0);
        }
        if (bytes >= 1024) {
            return (bytes / 1024) + " KB";
        }
        return bytes + " 字节";
    }

    private static boolean startsWith(byte[] data, byte[] prefix) {
        if (data.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (data[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }
}
