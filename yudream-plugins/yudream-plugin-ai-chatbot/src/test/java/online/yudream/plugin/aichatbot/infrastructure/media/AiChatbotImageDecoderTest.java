package online.yudream.plugin.aichatbot.infrastructure.media;

import online.yudream.plugin.aichatbot.application.service.ChatbotTestSupport;
import org.junit.jupiter.api.Test;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.metadata.IIOMetadataNode;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class AiChatbotImageDecoderTest {
    @Test void compositesGifFrameOffsetsAndRestorePreviousBeforeVision() throws Exception {
        var decoded = new AiChatbotImageDecoder().decode(gif(), "ALL", 10);
        assertEquals("image/gif", decoded.contentType()); assertEquals(3, decoded.frameCount());
        assertEquals(List.of(1, 2, 3), decoded.frameIndices());
        BufferedImage first = frame(decoded.frames().get(0)), second = frame(decoded.frames().get(1)), third = frame(decoded.frames().get(2));
        assertEquals(Color.RED.getRGB(), first.getRGB(1, 0));
        assertEquals(Color.BLUE.getRGB(), second.getRGB(1, 0));
        assertEquals(Color.RED.getRGB(), second.getRGB(0, 0));
        assertEquals(Color.RED.getRGB(), third.getRGB(1, 0), "restoreToPrevious must remove the second frame's blue pixel");
        assertEquals(Color.GREEN.getRGB(), third.getRGB(0, 1));
    }
    @Test void refusesIncompleteAllFrameAnalysisAndReportsSampling() throws Exception {
        var decoder = new AiChatbotImageDecoder();
        assertThrows(IllegalArgumentException.class, () -> decoder.decode(gif(), "ALL", 2));
        var sampled = decoder.decode(gif(), "SAMPLE", 2);
        assertEquals(3, sampled.frameCount()); assertEquals(List.of(1, 3), sampled.frameIndices());
        assertArrayEquals(gif(), sampled.bytes(), "storage must retain the original animation");
        assertEquals(List.of(0, 3, 6, 9), AiChatbotImageDecoder.selectedFrames(10, 4).stream().toList());
    }
    @Test void rejectsFakeImagesAndOversizedPayloads() {
        var decoder = new AiChatbotImageDecoder();
        assertThrows(IllegalArgumentException.class, () -> decoder.decode("<svg onload='alert(1)'/>".getBytes(), "ALL", 1));
        assertThrows(IllegalArgumentException.class, () -> decoder.decode(new byte[AiChatbotRemoteClient.MAX_IMAGE_BYTES + 1], "ALL", 1));
        assertEquals(1, decoder.decode(ChatbotTestSupport.png(Color.RED), "ALL", 48).frameCount());
    }
    @Test void createsSmallAspectPreservingPngAndKeepsOriginalGifFrames() throws Exception {
        var decoder = new AiChatbotImageDecoder();
        var source = new BufferedImage(1200, 400, BufferedImage.TYPE_INT_RGB);
        var output = new ByteArrayOutputStream(); ImageIO.write(source, "png", output);
        var thumbnail = ImageIO.read(new ByteArrayInputStream(decoder.thumbnail(output.toByteArray(), 160)));
        assertEquals(160, thumbnail.getWidth()); assertEquals(53, thumbnail.getHeight());
        byte[] original = gif();
        var firstFrame = ImageIO.read(new ByteArrayInputStream(decoder.thumbnail(original, 160)));
        assertEquals(Color.RED.getRGB(), firstFrame.getRGB(1, 0));
        assertEquals(3, decoder.decode(original, "ALL", 10).frameCount());
        assertArrayEquals(gif(), original);
        assertThrows(IllegalArgumentException.class, () -> decoder.thumbnail("<svg/>".getBytes(), 160));
        assertThrows(IllegalArgumentException.class, () -> decoder.thumbnail(new byte[AiChatbotRemoteClient.MAX_IMAGE_BYTES + 1], 160));
    }
    private static BufferedImage frame(String data) throws Exception { return ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(data.substring(data.indexOf(',') + 1)))); }
    private static byte[] gif() throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        var writer = ImageIO.getImageWritersByFormatName("gif").next();
        try (var stream = ImageIO.createImageOutputStream(output)) {
            writer.setOutput(stream); writer.prepareWriteSequence(null);
            add(writer, 2, 2, Color.RED, 0, 0, "none");
            add(writer, 1, 1, Color.BLUE, 1, 0, "restoreToPrevious");
            add(writer, 1, 1, Color.GREEN, 0, 1, "none");
            writer.endWriteSequence();
        } finally { writer.dispose(); }
        return output.toByteArray();
    }
    private static void add(javax.imageio.ImageWriter writer, int width, int height, Color color, int left, int top, String disposal) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics(); graphics.setColor(color); graphics.fillRect(0, 0, width, height); graphics.dispose();
        var metadata = writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(image), null);
        IIOMetadataNode root = (IIOMetadataNode) metadata.getAsTree("javax_imageio_gif_image_1.0");
        var descriptor = (IIOMetadataNode) root.getElementsByTagName("ImageDescriptor").item(0);
        descriptor.setAttribute("imageLeftPosition", String.valueOf(left)); descriptor.setAttribute("imageTopPosition", String.valueOf(top));
        var control = (IIOMetadataNode) root.getElementsByTagName("GraphicControlExtension").item(0);
        control.setAttribute("disposalMethod", disposal); control.setAttribute("delayTime", "5"); control.setAttribute("transparentColorFlag", "FALSE");
        metadata.setFromTree("javax_imageio_gif_image_1.0", root);
        writer.writeToSequence(new IIOImage(image, null, metadata), null);
    }
}
