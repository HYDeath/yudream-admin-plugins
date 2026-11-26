package online.yudream.plugin.aichatbot.infrastructure.media;

import org.w3c.dom.Node;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.metadata.IIOMetadata;
import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** GIF 按帧偏移与 disposal 合成，送给视觉模型的是完整画面，库中保留原始动图。 */
public final class AiChatbotImageDecoder {
    private static final long MAX_PIXELS = 16_000_000;
    private static final long MAX_DECODED_PIXELS = 100_000_000;
    public record Image(byte[] bytes, String contentType, int frameCount, List<Integer> frameIndices, List<String> frames) {
        public boolean animated() { return frameCount > 1; }
    }

    /** 管理列表只读首帧并缩小；不遍历 GIF，也不修改供发送和大图预览使用的原件。 */
    public byte[] thumbnail(byte[] bytes, int maxEdge) {
        if (bytes == null || bytes.length == 0 || bytes.length > AiChatbotRemoteClient.MAX_IMAGE_BYTES)
            throw new IllegalArgumentException("图片为空或超过 8 MiB");
        int edge = Math.clamp(maxEdge, 32, 320);
        try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IllegalArgumentException("无法解码表情缩略图");
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, false, false);
                boolean gif = "gif".equalsIgnoreCase(reader.getFormatName());
                int frameWidth = reader.getWidth(0), frameHeight = reader.getHeight(0);
                Node screen = gif ? find(tree(reader.getStreamMetadata(), "javax_imageio_gif_stream_1.0"), "LogicalScreenDescriptor") : null;
                int width = attrInt(screen, "logicalScreenWidth", frameWidth), height = attrInt(screen, "logicalScreenHeight", frameHeight);
                checkPixels(width, height); checkPixels(frameWidth, frameHeight);
                Node descriptor = gif ? find(tree(reader.getImageMetadata(0), "javax_imageio_gif_image_1.0"), "ImageDescriptor") : null;
                int left = attrInt(descriptor, "imageLeftPosition", 0), top = attrInt(descriptor, "imageTopPosition", 0);
                if (left < 0 || top < 0 || (long) left + frameWidth > width || (long) top + frameHeight > height)
                    throw new IllegalArgumentException("GIF 帧越出逻辑画布");
                double scale = Math.min(1d, (double) edge / Math.max(width, height));
                var params = reader.getDefaultReadParam();
                int subsample = Math.max(1, (int) (1d / scale));
                params.setSourceSubsampling(subsample, subsample, 0, 0);
                var frame = reader.read(0, params);
                var small = new BufferedImage(Math.max(1, (int) (width * scale)), Math.max(1, (int) (height * scale)), BufferedImage.TYPE_INT_ARGB);
                var graphics = small.createGraphics();
                try {
                    graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    graphics.drawImage(frame, (int) (left * scale), (int) (top * scale), Math.max(1, (int) (frameWidth * scale)), Math.max(1, (int) (frameHeight * scale)), null);
                } finally { graphics.dispose(); }
                var output = new ByteArrayOutputStream();
                ImageIO.write(small, "png", output);
                return output.toByteArray();
            } finally { reader.dispose(); }
        } catch (java.io.IOException error) { throw new IllegalArgumentException("读取表情缩略图失败", error); }
    }

    public Image decode(byte[] bytes, String strategy, int frameLimit) {
        if (bytes == null || bytes.length == 0 || bytes.length > AiChatbotRemoteClient.MAX_IMAGE_BYTES)
            throw new IllegalArgumentException("图片为空或超过 8 MiB");
        try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IllegalArgumentException("无法解码图片，请使用 PNG、JPEG 或 GIF");
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, false, false);
                boolean gif = "gif".equalsIgnoreCase(reader.getFormatName());
                int count = gif ? reader.getNumImages(true) : 1;
                if (count < 1 || count > 1000) throw new IllegalArgumentException("GIF 帧数超过解码上限 1000");
                if ("ALL".equals(strategy) && count > frameLimit)
                    throw new IllegalArgumentException("GIF 共 " + count + " 帧，超过逐帧识别上限 " + frameLimit + "；可在媒体设置选择采样模式");
                Set<Integer> indices = selectedFrames(count, frameLimit);
                int width = reader.getWidth(0), height = reader.getHeight(0);
                Color background = new Color(0, true);
                if (gif) {
                    Node stream = tree(reader.getStreamMetadata(), "javax_imageio_gif_stream_1.0");
                    Node descriptor = find(stream, "LogicalScreenDescriptor");
                    width = attrInt(descriptor, "logicalScreenWidth", width);
                    height = attrInt(descriptor, "logicalScreenHeight", height);
                    Node palette = find(stream, "GlobalColorTable");
                    int backgroundIndex = attrInt(palette, "backgroundColorIndex", -1);
                    for (Node color = palette == null ? null : palette.getFirstChild(); color != null; color = color.getNextSibling()) {
                        if (attrInt(color, "index", -2) == backgroundIndex)
                            background = new Color(attrInt(color, "red", 0), attrInt(color, "green", 0), attrInt(color, "blue", 0));
                    }
                }
                checkPixels(width, height);
                if ((long) width * height * count > MAX_DECODED_PIXELS)
                    throw new IllegalArgumentException("动图解码总像素超过限制，请压缩后重试");
                List<String> frames = new ArrayList<>();
                long encodedSize = 0;
                BufferedImage canvas = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
                if (gif && !"TRUE".equalsIgnoreCase(attr(find(tree(reader.getImageMetadata(0), "javax_imageio_gif_image_1.0"), "GraphicControlExtension"), "transparentColorFlag", "FALSE"))) {
                    Graphics2D graphics = canvas.createGraphics(); graphics.setColor(background); graphics.fillRect(0, 0, width, height); graphics.dispose();
                }
                for (int index = 0; index < count; index++) {
                    checkPixels(reader.getWidth(index), reader.getHeight(index));
                    Node metadata = gif ? tree(reader.getImageMetadata(index), "javax_imageio_gif_image_1.0") : null;
                    Node descriptor = find(metadata, "ImageDescriptor"), control = find(metadata, "GraphicControlExtension");
                    int left = attrInt(descriptor, "imageLeftPosition", 0), top = attrInt(descriptor, "imageTopPosition", 0);
                    if (left < 0 || top < 0 || (long) left + reader.getWidth(index) > width || (long) top + reader.getHeight(index) > height)
                        throw new IllegalArgumentException("GIF 帧越出逻辑画布");
                    String disposal = attr(control, "disposalMethod", "none");
                    BufferedImage before = "restoreToPrevious".equals(disposal) ? copy(canvas) : null;
                    BufferedImage frame = reader.read(index);
                    Graphics2D graphics = canvas.createGraphics();
                    graphics.drawImage(frame, left, top, null);
                    graphics.dispose();
                    if (indices.contains(index)) {
                        String uri = dataUri(canvas); encodedSize += uri.length();
                        if (encodedSize > 16 * 1024 * 1024) throw new IllegalArgumentException("识别帧总大小超过 16 MiB，请减少采样帧数");
                        frames.add(uri);
                    }
                    if ("restoreToBackgroundColor".equals(disposal)) {
                        graphics = canvas.createGraphics();
                        if ("TRUE".equalsIgnoreCase(attr(control, "transparentColorFlag", "FALSE"))) graphics.setComposite(AlphaComposite.Clear);
                        else { graphics.setComposite(AlphaComposite.Src); graphics.setColor(background); }
                        graphics.fillRect(left, top, frame.getWidth(), frame.getHeight());
                        graphics.dispose();
                    } else if (before != null) canvas = before;
                }
                String format = reader.getFormatName().toLowerCase(java.util.Locale.ROOT);
                return new Image(bytes, gif ? "image/gif" : "jpeg".equals(format) || "jpg".equals(format) ? "image/jpeg" : "image/" + format,
                        count, indices.stream().map(index -> index + 1).toList(), List.copyOf(frames));
            } finally { reader.dispose(); }
        } catch (java.io.IOException error) { throw new IllegalArgumentException("图片或 GIF 数据损坏", error); }
    }

    public static Set<Integer> selectedFrames(int count, int limit) {
        Set<Integer> selected = new LinkedHashSet<>();
        int size = Math.min(count, Math.max(1, limit));
        for (int index = 0; index < size; index++) selected.add(size == 1 ? 0 : (int) Math.round(index * (count - 1.0) / (size - 1)));
        return selected;
    }

    private static String dataUri(BufferedImage image) throws java.io.IOException {
        double scale = Math.min(1d, 768d / Math.max(image.getWidth(), image.getHeight()));
        BufferedImage small = new BufferedImage(Math.max(1, (int) (image.getWidth() * scale)), Math.max(1, (int) (image.getHeight() * scale)), BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = small.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        graphics.drawImage(image, 0, 0, small.getWidth(), small.getHeight(), null);
        graphics.dispose();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ImageIO.write(small, "png", output);
        return "data:image/png;base64," + Base64.getEncoder().encodeToString(output.toByteArray());
    }

    private static BufferedImage copy(BufferedImage source) {
        BufferedImage result = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = result.createGraphics(); graphics.drawImage(source, 0, 0, null); graphics.dispose(); return result;
    }
    private static void checkPixels(int width, int height) {
        if (width < 1 || height < 1 || (long) width * height > MAX_PIXELS) throw new IllegalArgumentException("图片尺寸超过 1600 万像素");
    }
    private static Node tree(IIOMetadata metadata, String name) { return metadata == null ? null : metadata.getAsTree(name); }
    private static Node find(Node node, String name) {
        if (node == null) return null;
        if (name.equals(node.getNodeName())) return node;
        for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling()) { Node found = find(child, name); if (found != null) return found; }
        return null;
    }
    private static String attr(Node node, String name, String fallback) {
        Node value = node == null || node.getAttributes() == null ? null : node.getAttributes().getNamedItem(name);
        return value == null ? fallback : value.getNodeValue();
    }
    private static int attrInt(Node node, String name, int fallback) { return Integer.parseInt(attr(node, name, String.valueOf(fallback))); }
}
