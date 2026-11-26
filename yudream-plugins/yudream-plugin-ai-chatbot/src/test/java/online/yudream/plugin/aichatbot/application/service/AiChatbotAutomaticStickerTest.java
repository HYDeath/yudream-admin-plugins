package online.yudream.plugin.aichatbot.application.service;

import online.yudream.base.plugin.spi.system.ai.*;
import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import online.yudream.plugin.aichatbot.application.dto.AiChatbotMediaSettings;
import online.yudream.plugin.aichatbot.infrastructure.media.AiChatbotRemoteClient;
import org.junit.jupiter.api.Test;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.IntFunction;
import static org.junit.jupiter.api.Assertions.*;

class AiChatbotAutomaticStickerTest {
    @Test void collectsEveryAttachmentWithoutReplyOrReplyRecognitionAndUsesContextualTags() {
        try (var fixture = new Fixture()) {
            var history = List.of(new PluginAiChatMessage("user", "今晚又要加班了"));
            String observations = fixture.media.observe(event(6), fixture.policy(), false, true, null, history);
            assertEquals("", observations); assertEquals(6, fixture.downloads); assertEquals(6, fixture.requests.size());
            var page = fixture.stickers.page("", "", "enabled", 1, 12);
            assertEquals(6, page.total(), "collection must not use the one-image reply limit");
            for (var sticker : page.items()) {
                assertEquals(List.of("微笑", "苦笑", "加班"), sticker.tags());
                assertEquals("LOW", sticker.riskLevel()); assertFalse(sticker.riskReason().isBlank());
                assertEquals("group", sticker.channelId());
            }
            for (var request : fixture.requests) {
                assertTrue(request.userPrompt().contains("今晚又要加班了"));
                assertTrue(request.userPrompt().contains("笑着活下去"));
                assertFalse(request.toolCallingEnabled()); assertTrue(request.executionContext().allowedToolNames().isEmpty());
            }
        }
    }

    @Test void discardsUnsafeUnknownNonStickersAndFailuresWithoutStoppingLaterAttachments() {
        try (var fixture = new Fixture()) {
            fixture.answer = index -> {
                var result = safe();
                switch (index) {
                    case 0 -> result.put("riskLevel", "HIGH");
                    case 1 -> result.put("riskLevel", "UNKNOWN");
                    case 2 -> result.remove("riskLevel");
                    case 3 -> result.remove("riskReason");
                    case 4 -> result.put("sticker", false);
                    case 5 -> result.put("confidence", 0.79);
                    case 6 -> { return "invalid JSON"; }
                    default -> { }
                }
                return ChatbotTestSupport.JSON.valueToTree(result).toString();
            };
            fixture.media.observe(event(8), fixture.policy(), false, true, null);
            assertEquals(8, fixture.requests.size());
            assertEquals(1, fixture.stickers.page("", "", "", 1, 12).total());
            assertEquals(1, fixture.files.bytes.size(), "discarded pictures must not be written to file storage");
        }
    }

    @Test void collectionChecksAllGifFramesEvenWhenReplyRecognitionSamplesOneFrame() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.gif = gif();
            fixture.media.observe(event(1), fixture.policy(), false, true, null);
            assertEquals(3, fixture.requests.getFirst().imageDataUrls().size());
            var sticker = fixture.stickers.page("", "", "enabled", 1, 12).items().getFirst();
            assertEquals(3, sticker.frameCount()); assertTrue(sticker.frameCoverage().contains("3/3"));
            assertArrayEquals(fixture.gif, fixture.stickers.content(sticker.id()));
        }
    }

    @Test void sandboxDoesNotCollectAndOneFailedDownloadDoesNotSkipRemainingPictures() {
        try (var fixture = new Fixture()) {
            fixture.media.observe(event(3), fixture.policy(), false, false, null);
            assertEquals(0, fixture.downloads); assertEquals(0, fixture.files.bytes.size());
            fixture.failFirstDownload = true;
            fixture.media.observe(event(3), fixture.policy(), false, true, null);
            assertEquals(3, fixture.downloads); assertEquals(2, fixture.files.bytes.size());
        }
    }

    private static Map<String, Object> safe() {
        return new LinkedHashMap<>(Map.of("description", "微笑图片，在当前加班聊天中表达苦笑", "tags", List.of("微笑", "苦笑", "加班"),
                "sticker", true, "confidence", 0.95, "riskLevel", "LOW", "riskReason", "普通卡通表情，无敏感画面与文字"));
    }
    private static PluginEvent event(int count) {
        var segments = java.util.stream.IntStream.range(0, count).mapToObj(index -> Map.of("type", "image", "data", Map.of("url", "https://cdn.example/" + index + ".png"))).toList();
        return new PluginEvent("1", "message_receive", "milky", "qq", "group", "笑着活下去", null, null, Map.of(), "message_receive",
                Map.of("segments", segments), "connection", "bot", "message");
    }
    private static byte[] gif() throws Exception {
        var output = new ByteArrayOutputStream(); var writer = ImageIO.getImageWritersByFormatName("gif").next();
        try (var stream = ImageIO.createImageOutputStream(output)) {
            writer.setOutput(stream); writer.prepareWriteSequence(null);
            for (int color : List.of(Color.RED.getRGB(), Color.GREEN.getRGB(), Color.BLUE.getRGB())) {
                var image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB); image.setRGB(0, 0, color);
                writer.writeToSequence(new IIOImage(image, null, null), null);
            }
            writer.endWriteSequence();
        } finally { writer.dispose(); }
        return output.toByteArray();
    }
    private static final class Fixture implements AutoCloseable {
        final ChatbotTestSupport.Documents documents = new ChatbotTestSupport.Documents();
        final ChatbotTestSupport.Files files = new ChatbotTestSupport.Files();
        final AiChatbotStickerService stickers = new AiChatbotStickerService(documents, files);
        final List<PluginAiChatRequest> requests = new ArrayList<>();
        IntFunction<String> answer = ignored -> ChatbotTestSupport.JSON.valueToTree(safe()).toString();
        int downloads; byte[] gif; boolean failFirstDownload;
        final AiChatbotRemoteClient remote = new AiChatbotRemoteClient() {
            @Override public byte[] image(String url) {
                downloads++;
                if (failFirstDownload && downloads == 1) throw new IllegalStateException("download failed");
                return gif != null ? gif : ChatbotTestSupport.png(new Color(downloads * 20, 30, 40));
            }
        };
        final AiChatbotMediaService media;
        Fixture() {
            var ai = ChatbotTestSupport.proxy(PluginAiService.class, (method, args) -> {
                if ("providers".equals(method)) return ChatbotTestSupport.ai().providers();
                if (!"chat".equals(method)) throw new AssertionError(method);
                requests.add((PluginAiChatRequest) args[0]);
                return CompletableFuture.completedFuture(new PluginAiChatResponse(answer.apply(requests.size() - 1), List.of()));
            });
            var settings = new AiChatbotMediaSettingsService(documents, new ChatbotTestSupport.Secrets(), ai);
            settings.save(new AiChatbotMediaSettings(true, "system-vision", "vision", "SAMPLE", 1, 1, false, "commons", ""));
            media = new AiChatbotMediaService(settings, new AiChatbotPolicyService(documents), stickers, remote, null, ai);
        }
        online.yudream.plugin.aichatbot.application.dto.AiChatbotGroupPolicy policy() {
            return ChatbotTestSupport.policy(Map.of("media", Map.of("recognizeImages", false, "collectStickers", true, "stickerReplies", true, "imageSearch", false)));
        }
        @Override public void close() { remote.close(); }
    }
}
