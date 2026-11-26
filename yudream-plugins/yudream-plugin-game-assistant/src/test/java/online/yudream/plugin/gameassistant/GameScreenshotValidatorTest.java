package online.yudream.plugin.gameassistant;

import online.yudream.base.plugin.spi.system.render.PluginRenderedImage;
import online.yudream.plugin.gameassistant.infrastructure.GameScreenshotValidator;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

class GameScreenshotValidatorTest {
    static PluginRenderedImage image(Color background, boolean content) {
        var pixels = new BufferedImage(320, 200, BufferedImage.TYPE_INT_ARGB);
        var graphics = pixels.createGraphics();
        graphics.setColor(background); graphics.fillRect(0, 0, 320, 200);
        if (content) {
            graphics.setColor(Color.DARK_GRAY); graphics.fillRect(30, 20, 260, 40);
            graphics.setColor(Color.BLUE); graphics.fillRect(30, 80, 100, 90);
        }
        graphics.dispose();
        try {
            var bytes = new ByteArrayOutputStream(); ImageIO.write(pixels, "png", bytes);
            return new PluginRenderedImage("image/png", bytes.toByteArray(), 320, 200);
        } catch (IOException error) { throw new AssertionError(error); }
    }

    @Test void rejectsBlankLightDarkAndTransparentPages() {
        for (var color : new Color[]{Color.WHITE, Color.BLACK, Color.LIGHT_GRAY, new Color(0, 0, 0, 0)}) {
            assertThrows(IllegalStateException.class, () -> GameScreenshotValidator.requireContent(image(color, false)));
        }
    }

    @Test void acceptsAnImageWithVisibleContent() {
        var screenshot = image(Color.WHITE, true);
        assertSame(screenshot, GameScreenshotValidator.requireContent(screenshot));
    }

    @Test void rejectsCorruptImagesRatherThanTrustingContentTypeOrDimensions() {
        assertThrows(IllegalStateException.class, () -> GameScreenshotValidator.requireContent(new PluginRenderedImage("image/png", new byte[]{1}, 1280, 1080)));
    }
}
