package online.yudream.plugin.gameassistant.infrastructure;

import online.yudream.base.plugin.spi.system.render.PluginRenderedImage;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.io.IOException;

/** Reject successful render responses that only contain an empty page. */
public final class GameScreenshotValidator {
    private GameScreenshotValidator() {}

    public static PluginRenderedImage requireContent(PluginRenderedImage image) {
        try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(image.content()))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IllegalStateException("截图内容无法识别");
            var reader = readers.next();
            try {
                reader.setInput(input);
                int width = reader.getWidth(0), height = reader.getHeight(0);
                if (width < 200 || height < 120 || (long) width * height > 20_000_000) throw new IllegalStateException("截图尺寸不可用");
                // Subsample before decoding so even very tall screenshots have bounded memory cost.
                var parameters = reader.getDefaultReadParam();
                parameters.setSourceSubsampling(Math.max(1, width / 160), Math.max(1, height / 160), 0, 0);
                var pixels = reader.read(0, parameters);
                int background = visibleColor(pixels.getRGB(0, 0));
                int different = 0, count = pixels.getWidth() * pixels.getHeight();
                for (int y = 0; y < pixels.getHeight(); y++) for (int x = 0; x < pixels.getWidth(); x++) {
                    int color = visibleColor(pixels.getRGB(x, y));
                    int contrast = Math.max(Math.abs((color >> 16 & 255) - (background >> 16 & 255)),
                            Math.max(Math.abs((color >> 8 & 255) - (background >> 8 & 255)), Math.abs((color & 255) - (background & 255))));
                    if (contrast > 24) different++;
                }
                if (different < Math.max(1, count / 1_000)) throw new IllegalStateException("小黑盒页面尚未加载出内容");
                return image;
            } finally { reader.dispose(); }
        } catch (IOException error) { throw new IllegalStateException("截图内容无法识别", error); }
    }

    private static int visibleColor(int color) {
        int alpha = color >>> 24;
        int red = ((color >> 16 & 255) * alpha + 255 * (255 - alpha)) / 255;
        int green = ((color >> 8 & 255) * alpha + 255 * (255 - alpha)) / 255;
        int blue = ((color & 255) * alpha + 255 * (255 - alpha)) / 255;
        return red << 16 | green << 8 | blue;
    }
}
